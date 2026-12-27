package dev.spectralog.app

import dev.spectralog.core.dsp.MicCorrectionCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicCorrectionEditorTest {
    private fun addPoint(editor: MicCorrectionEditorState, hz: String, gain: String): Boolean {
        assertTrue(editor.beginAdd())
        return editor.commit(hz, gain)
    }

    private fun editorWith(vararg points: Pair<Float, Float>): MicCorrectionEditorState {
        val editor = MicCorrectionEditorState()
        for ((hz, gain) in points) {
            assertTrue(addPoint(editor, hz.toString(), gain.toString()))
        }
        return editor
    }

    // --- empty state & loading ----------------------------------------------

    @Test
    fun emptyEditorCannotApplyAndShowsNoCurve() {
        val editor = MicCorrectionEditorState()
        assertTrue(editor.isEmpty)
        assertFalse(editor.canApply)
        assertNull(editor.curveOrNull())
        assertNull(editor.toUpdate())
        assertEquals(MicCorrectionCsvValidator.DEFAULT_NAME, editor.displayName)
    }

    @Test
    fun nullStoredCsvStartsEmptyWithoutIssue() {
        val editor = MicCorrectionEditorState()
        editor.loadCurrent(null, "nothing")
        assertTrue(editor.isEmpty)
        assertNull(editor.issue)
        assertFalse(editor.dirty)
    }

    @Test
    fun invalidStoredCsvIsReportedAndLeavesEditorEmpty() {
        val editor = MicCorrectionEditorState()
        editor.loadCurrent("frequency_hz,gain_db\n1000,1.5\n", "broken.csv")
        assertTrue(editor.isEmpty)
        assertNotNull(editor.issue)
        assertNull(editor.curveOrNull())
    }

    @Test
    fun loadedCurveIsVisibleAndKeepsExactStoredText() {
        val original = "# my measurement\nfrequency_hz,gain_db\n100,1.50\n1000,-2.25\n"
        val editor = MicCorrectionEditorState()
        editor.loadCurrent(original, "my-curve.csv")
        assertEquals(2, editor.points.size)
        assertEquals(100f, editor.points[0].frequencyHz, 0f)
        assertEquals(-2.25f, editor.points[1].gainDb, 0f)
        assertFalse(editor.dirty)
        assertEquals(original, editor.csvText())
        val update = editor.toUpdate()
        assertNotNull(update)
        assertEquals(original, update?.micCorrectionCsv)
        assertEquals("my-curve.csv", update?.micCorrectionName)
        assertTrue(update?.micCorrectionEnabled == true)
    }

    // --- add & sort ----------------------------------------------------------

    @Test
    fun addingPointsKeepsThemSortedByFrequency() {
        val editor = editorWith(1000f to 0f, 250f to -1f, 8000f to -3f)
        assertEquals(listOf(250f, 1000f, 8000f), editor.points.map { it.frequencyHz })
        assertTrue(editor.dirty)
        assertFalse(editor.editing)
    }

    @Test
    fun commaDecimalSeparatorIsAccepted() {
        val editor = editorWith(1000f to 0f)
        assertTrue(addPoint(editor, "1,5", "-2,5"))
        assertEquals(1.5f, editor.points[0].frequencyHz, 0f)
        assertEquals(-2.5f, editor.points[0].gainDb, 0f)
    }

    @Test
    fun addRequiresEditableForm() {
        val editor = MicCorrectionEditorState()
        assertFalse(editor.commit("1000", "0"))
        assertNull(editor.editError)
    }

    // --- validation ----------------------------------------------------------

    @Test
    fun frequencyOutOfRangeIsRejected() {
        val editor = editorWith(1000f to 0f)
        assertTrue(editor.beginAdd())
        assertFalse(editor.commit("0", "0"))
        assertEquals(MicCorrectionEditorState.Issue.FREQUENCY_RANGE, editor.editError)
        assertFalse(editor.commit("48001", "0"))
        assertEquals(MicCorrectionEditorState.Issue.FREQUENCY_RANGE, editor.editError)
        assertFalse(editor.commit("abc", "0"))
        assertEquals(MicCorrectionEditorState.Issue.FREQUENCY_RANGE, editor.editError)
        assertTrue(editor.editing)
        assertEquals(1, editor.points.size)
    }

    @Test
    fun gainMustBeFiniteAndInRange() {
        val editor = editorWith(1000f to 0f)
        assertTrue(editor.beginAdd())
        assertFalse(editor.commit("2000", "nan"))
        assertEquals(MicCorrectionEditorState.Issue.GAIN_INVALID, editor.editError)
        assertFalse(editor.commit("2000", "121"))
        assertEquals(MicCorrectionEditorState.Issue.GAIN_INVALID, editor.editError)
        assertFalse(editor.commit("2000", ""))
        assertEquals(MicCorrectionEditorState.Issue.GAIN_INVALID, editor.editError)
        assertTrue(editor.commit("2000", "-120"))
        assertEquals(2, editor.points.size)
    }

    @Test
    fun duplicateFrequencyIsRejectedButEditingSamePointKeepsIt() {
        val editor = editorWith(1000f to 0f, 2000f to 0f)
        assertTrue(editor.beginAdd())
        assertFalse(editor.commit("1000", "1"))
        assertEquals(MicCorrectionEditorState.Issue.FREQUENCY_DUPLICATE, editor.editError)
        editor.cancelEdit()

        assertTrue(editor.beginEdit(0))
        assertTrue(editor.commit("1000", "3"))
        assertEquals(2, editor.points.size)
        assertEquals(3f, editor.points[0].gainDb, 0f)
    }

    @Test
    fun cancelEditClosesFormWithoutChangingPoints() {
        val editor = editorWith(1000f to 0f)
        assertTrue(editor.beginAdd())
        editor.cancelEdit()
        assertFalse(editor.editing)
        assertNull(editor.editingIndex)
        assertNull(editor.editError)
        assertEquals(1, editor.points.size)
    }

    // --- edit & remove -------------------------------------------------------

    @Test
    fun editingPointReplacesItAndResorts() {
        val editor = editorWith(1000f to 0f, 2000f to -1f)
        assertTrue(editor.beginEdit(0))
        assertTrue(editor.editingPoint != null)
        assertTrue(editor.commit("3000", "-5"))
        assertEquals(listOf(2000f, 3000f), editor.points.map { it.frequencyHz })
        assertEquals(-5f, editor.points[1].gainDb, 0f)
    }

    @Test
    fun editingInvalidIndexIsRefused() {
        val editor = editorWith(1000f to 0f)
        assertFalse(editor.beginEdit(5))
        assertFalse(editor.beginEdit(-1))
        assertFalse(editor.editing)
    }

    @Test
    fun removingPointUpdatesStateAndIndex() {
        val editor = editorWith(500f to 0f, 1000f to 1f, 2000f to 2f)
        assertTrue(editor.beginEdit(2))
        assertTrue(editor.removePoint(1))
        assertEquals(listOf(500f, 2000f), editor.points.map { it.frequencyHz })
        assertTrue(editor.editing)
        assertEquals(1, editor.editingIndex)
        assertFalse(editor.removePoint(9))
    }

    @Test
    fun removingTheEditedPointClosesTheForm() {
        val editor = editorWith(500f to 0f, 1000f to 1f)
        assertTrue(editor.beginEdit(1))
        assertTrue(editor.removePoint(1))
        assertFalse(editor.editing)
        assertNull(editor.editingIndex)
    }

    @Test
    fun curveNeedsAtLeastTwoPointsToApply() {
        val editor = editorWith(1000f to 0f)
        assertFalse(editor.canApply)
        assertNull(editor.curveOrNull())
        assertNull(editor.toUpdate())
        assertTrue(addPoint(editor, "2000", "0"))
        assertTrue(editor.canApply)
        assertNotNull(editor.toUpdate())
    }

    @Test
    fun applyingRequiresValidInputEvenWhenFormOpenWithInvalidDraft() {
        val editor = editorWith(1000f to 0f, 2000f to 0f)
        assertTrue(editor.beginAdd())
        assertFalse(editor.commit("1000", "0"))
        assertTrue(editor.canAddPoint)
        // The failed draft never leaks into the stored curve, and the form
        // being open does not block applying the points saved so far.
        assertNotNull(editor.toUpdate())
        assertEquals(2, editor.points.size)
        assertTrue(editor.editing)
    }

    // --- CSV round-trip ------------------------------------------------------

    @Test
    fun generatedCsvParsesBackToTheSameCurve() {
        val editor = editorWith(100f to 1.5f, 1000f to -2.25f, 10000f to 0f)
        val text = editor.csvText()
        assertTrue(text.startsWith("frequency_hz,gain_db\n"))
        val curve = MicCorrectionCurve.parseCsv(text)
        assertEquals(3, curve.points.size)
        assertEquals(100f, curve.points[0].frequencyHz, 0f)
        assertEquals(-2.25f, curve.points[1].gainDb, 0f)
        assertEquals(10000f, curve.points[2].frequencyHz, 0f)
    }

    @Test
    fun editedCurveIsRevalidatedByTheExistingValidator() {
        val editor = MicCorrectionEditorState()
        editor.loadCurrent("frequency_hz,gain_db\n100,1\n1000,-2\n", "old.csv")
        assertTrue(editor.beginAdd())
        assertTrue(editor.commit("20000", "-6"))
        val update = editor.toUpdate()
        assertNotNull(update)
        val validation = MicCorrectionCsvValidator.validate(update!!.micCorrectionCsv, update.micCorrectionName)
        assertTrue(validation is MicCorrectionValidation.Valid)
        assertEquals("old.csv", update.micCorrectionName)
        assertEquals(3, (validation as MicCorrectionValidation.Valid).preview.pointCount)
    }

    @Test
    fun editingChangesShaOfStoredText() {
        val editor = MicCorrectionEditorState()
        editor.loadCurrent("frequency_hz,gain_db\n100,1\n1000,-2\n", "curve.csv")
        val before = MicCorrectionCurve.parseCsv(editor.csvText()).sha256
        assertTrue(editor.beginEdit(0))
        assertTrue(editor.commit("100", "1.5"))
        val after = MicCorrectionCurve.parseCsv(editor.csvText()).sha256
        assertTrue(before != after)
    }

    // --- CSV import ----------------------------------------------------------

    @Test
    fun validImportReplacesCurveAndClearsDirty() {
        val editor = editorWith(1000f to 0f)
        val csv = "frequency_hz,gain_db\n125,0.5\n500,-1\n4000,-4\n"
        assertTrue(editor.loadImport(csv, "imported.csv"))
        assertFalse(editor.dirty)
        assertEquals(3, editor.points.size)
        assertEquals("imported.csv", editor.displayName)
        assertEquals(csv, editor.csvText())
        assertNull(editor.issue)
    }

    @Test
    fun invalidImportKeepsCurrentPointsAndReportsIssue() {
        val editor = editorWith(1000f to 0f, 2000f to -1f)
        assertFalse(editor.loadImport("frequency_hz,gain_db\n", "broken.csv"))
        assertEquals(2, editor.points.size)
        assertNotNull(editor.issue)
        // A rejected import leaves the name and the saved points untouched.
        assertEquals(MicCorrectionCsvValidator.DEFAULT_NAME, editor.displayName)
        assertNotNull(editor.toUpdate())
    }

    @Test
    fun importFromBytesUsesTheSameValidator() {
        val editor = MicCorrectionEditorState()
        val csv = "frequency_hz,gain_db\n100,0\n1000,0\n"
        assertTrue(editor.loadImport(csv.toByteArray(Charsets.UTF_8), "bytes.csv"))
        assertEquals(2, editor.points.size)
        assertFalse(editor.loadImport("frequency_hz,gain_db\n1,1\n".toByteArray(), "bad.csv"))
        assertNotNull(editor.issue)
    }

    // --- number formatting ---------------------------------------------------

    @Test
    fun numberFormattingIsLocaleIndependentAndTrimsZeros() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("1000", MicCorrectionEditorState.formatNumber(1000f))
            assertEquals("2.5", MicCorrectionEditorState.formatNumber(2.5f))
            assertEquals("-0.25", MicCorrectionEditorState.formatNumber(-0.25f))
            assertEquals("0", MicCorrectionEditorState.formatNumber(-0.0f))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    @Test
    fun parseDecimalAcceptsCommaAndRejectsBlank() {
        assertEquals(1.5f, MicCorrectionEditorState.parseDecimal(" 1,5 ")!!, 0f)
        assertNull(MicCorrectionEditorState.parseDecimal(""))
        assertNull(MicCorrectionEditorState.parseDecimal(null))
    }
}
