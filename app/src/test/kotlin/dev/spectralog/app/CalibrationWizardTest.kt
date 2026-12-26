package dev.spectralog.app

import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.MicCorrectionCurve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.math.pow

class CalibrationWizardTest {
    // --- CSV validation ------------------------------------------------------

    @Test
    fun validateAcceptsCommaCsvWithHeader() {
        val text = "frequency_hz,gain_db\n20,-4.5\n1000,0.0\n20000,2.0\n"
        val validation = MicCorrectionCsvValidator.validate(text, "mic.csv")
        assertTrue(validation is MicCorrectionValidation.Valid)
        val preview = (validation as MicCorrectionValidation.Valid).preview
        assertEquals("mic.csv", preview.displayName)
        assertEquals(3, preview.pointCount)
        assertEquals(',', preview.delimiter)
        assertTrue(preview.hasHeader)
        assertEquals("frequency_hz", preview.frequencyColumn)
        assertEquals("gain_db", preview.gainColumn)
        assertEquals(20f, preview.minFrequencyHz, 0f)
        assertEquals(20000f, preview.maxFrequencyHz, 0f)
        assertEquals(-4.5f, preview.minGainDb, 0f)
        assertEquals(2f, preview.maxGainDb, 0f)
        assertTrue(preview.coversAudibleLowEnd)
        assertTrue(preview.coversAudibleHighEnd)
        assertTrue(preview.coversAudibleBand)
        assertEquals(text, preview.csvText)
        assertEquals(sha256Hex(text), preview.sha256)
        // The wizard previews the same curve the app uses for correction.
        val shared = MicCorrectionCurve.parseCsv(text)
        assertEquals(shared.points, preview.curve.points)
        assertEquals(shared.sha256, preview.curve.sha256)
    }

    @Test
    fun validateAcceptsSemicolonCsvAndUnitBracketsInHeader() {
        val text = "Frequency (Hz);Gain (dB)\n50;1.5\n5000;-2.0\n"
        val validation = MicCorrectionCsvValidator.validate(text)
        assertTrue(validation is MicCorrectionValidation.Valid)
        val preview = (validation as MicCorrectionValidation.Valid).preview
        assertEquals(';', preview.delimiter)
        assertTrue(preview.hasHeader)
        assertEquals("Frequency (Hz)", preview.frequencyColumn)
        assertEquals("Gain (dB)", preview.gainColumn)
        assertEquals(2, preview.pointCount)
        assertEquals("mic-correction.csv", preview.displayName)
        assertEquals(text, preview.csvText)
    }

    @Test
    fun validateAcceptsHeaderAliases() {
        for (header in listOf("freq_hz,gain", "frequency,gain_db", "f,dB", "hz,correction", "frequency_hz,gain(dB)")) {
            val text = "$header\n20,-1\n2000,1\n"
            val validation = MicCorrectionCsvValidator.validate(text)
            assertTrue("header $header", validation is MicCorrectionValidation.Valid)
        }
    }

    @Test
    fun validateAcceptsCsvWithoutHeader() {
        val text = "20,-1\n200,-0.5\n2000,0\n"
        val validation = MicCorrectionCsvValidator.validate(text)
        assertTrue(validation is MicCorrectionValidation.Valid)
        val preview = (validation as MicCorrectionValidation.Valid).preview
        assertFalse(preview.hasHeader)
        assertNull(preview.frequencyColumn)
        assertNull(preview.gainColumn)
        assertEquals(3, preview.pointCount)
        assertEquals(text, preview.csvText)
    }

    @Test
    fun validateAcceptsCommentsBlankLinesAndBom() {
        val text = "\uFEFF# measured with reference mic\n\nfrequency_hz,gain_db\n# low end\n20,-4.0\n2000,1.0\n"
        val validation = MicCorrectionCsvValidator.validate(text.toByteArray(), "bom.csv")
        assertTrue(validation is MicCorrectionValidation.Valid)
        val preview = (validation as MicCorrectionValidation.Valid).preview
        assertEquals("bom.csv", preview.displayName)
        assertTrue(preview.hasHeader)
        assertEquals(2, preview.pointCount)
        assertEquals(text, preview.csvText)
        // SHA-256 is over the exact bytes/text, including the BOM.
        assertEquals(sha256Hex(text), preview.sha256)
    }

    @Test
    fun validateRejectsBlankOrCommentOnlyText() {
        assertIssue(MicCorrectionCsvValidator.validate(""), MicCorrectionIssueKind.EMPTY_FILE)
        assertIssue(MicCorrectionCsvValidator.validate("   \n\t\n"), MicCorrectionIssueKind.EMPTY_FILE)
        assertIssue(MicCorrectionCsvValidator.validate("# only a comment\n"), MicCorrectionIssueKind.EMPTY_FILE)
        assertIssue(MicCorrectionCsvValidator.validate(ByteArray(0)), MicCorrectionIssueKind.EMPTY_FILE)
    }

    @Test
    fun validateRejectsInvalidUtf8AndTooLargeFiles() {
        val invalid = MicCorrectionCsvValidator.validate(byteArrayOf(0x66, 0x6F, 0x6F, 0xC3.toByte(), 0x28))
        assertIssue(invalid, MicCorrectionIssueKind.INVALID_UTF8)

        val tooLarge = MicCorrectionCsvValidator.validate(ByteArray(MicCorrectionCsvValidator.MAX_BYTES + 1) { '1'.code.toByte() })
        assertIssue(tooLarge, MicCorrectionIssueKind.FILE_TOO_LARGE)
    }

    @Test
    fun validateRejectsUnsupportedHeaderColumnsAndUnits() {
        val khz = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_khz,gain_db\n1,0\n2,1\n"),
            MicCorrectionIssueKind.UNSUPPORTED_FREQUENCY_UNIT,
        )
        assertEquals(1, khz.line)
        assertEquals("frequency_khz", khz.columnName)

        val freqUnit = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_mhz,gain_db\n1,0\n2,1\n"),
            MicCorrectionIssueKind.UNSUPPORTED_FREQUENCY_UNIT,
        )
        assertEquals("frequency_mhz", freqUnit.columnName)

        val unknownFreq = assertIssue(
            MicCorrectionCsvValidator.validate("foo,gain_db\n20,0\n200,1\n"),
            MicCorrectionIssueKind.UNKNOWN_FREQUENCY_COLUMN,
        )
        assertEquals("foo", unknownFreq.columnName)

        val linearGain = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_linear\n20,0\n200,1\n"),
            MicCorrectionIssueKind.UNSUPPORTED_GAIN_UNIT,
        )
        assertEquals("gain_linear", linearGain.columnName)

        val percentGain = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain (%)\n20,0\n200,1\n"),
            MicCorrectionIssueKind.UNSUPPORTED_GAIN_UNIT,
        )
        assertEquals("gain (%)", percentGain.columnName)

        val unknownGain = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,weight\n20,0\n200,1\n"),
            MicCorrectionIssueKind.UNKNOWN_GAIN_COLUMN,
        )
        assertEquals("weight", unknownGain.columnName)
    }

    @Test
    fun validateRejectsHeaderWithWrongColumnCount() {
        val three = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_db,notes\n20,0,ok\n200,1,ok\n"),
            MicCorrectionIssueKind.HEADER_COLUMN_COUNT,
        )
        assertEquals(1, three.line)
        assertEquals(3, three.columnCount)

        val single = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz\n20,0\n200,1\n"),
            MicCorrectionIssueKind.HEADER_COLUMN_COUNT,
        )
        assertEquals(1, single.columnCount)
    }

    @Test
    fun validateReportsSharedParserErrors() {
        val threeColumns = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_db\n20,0,extra\n200,1\n"),
            MicCorrectionIssueKind.CSV_PARSE_ERROR,
        )
        assertTrue(threeColumns.detail.contains("expected 2 columns"))

        val nonNumeric = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_db\n20,0\n200,loud\n"),
            MicCorrectionIssueKind.CSV_PARSE_ERROR,
        )
        assertTrue(nonNumeric.detail.contains("Line 3"))

        val nonPositive = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_db\n0,0\n100,1\n"),
            MicCorrectionIssueKind.CSV_PARSE_ERROR,
        )
        assertTrue(nonPositive.detail.contains("frequency must be > 0 Hz"))

        val decreasing = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_db\n100,0\n50,1\n"),
            MicCorrectionIssueKind.CSV_PARSE_ERROR,
        )
        assertTrue(decreasing.detail.contains("strictly increasing"))

        val onePoint = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_db\n100,0\n"),
            MicCorrectionIssueKind.CSV_PARSE_ERROR,
        )
        assertTrue(onePoint.detail.contains("at least 2 points"))

        val commaDecimal = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz;gain_db\n100;0,5\n200;1\n"),
            MicCorrectionIssueKind.CSV_PARSE_ERROR,
        )
        assertTrue(commaDecimal.detail.contains("cannot parse"))
    }

    @Test
    fun validateRejectsOutOfRangeFrequencies() {
        val high = assertIssue(
            MicCorrectionCsvValidator.validate("frequency_hz,gain_db\n20,0\n50000,1\n"),
            MicCorrectionIssueKind.FREQUENCY_RANGE,
        )
        assertEquals(20f, high.minFrequencyHz, 0f)
        assertEquals(50000f, high.maxFrequencyHz, 0f)

        val low = assertIssue(
            MicCorrectionCsvValidator.validate("0.5,0\n20,1\n"),
            MicCorrectionIssueKind.FREQUENCY_RANGE,
        )
        assertEquals(0.5f, low.minFrequencyHz, 0f)
        assertEquals(20f, low.maxFrequencyHz, 0f)

        val edgeHigh = assertIssue(
            MicCorrectionCsvValidator.validate("1,0\n48000.5,1\n"),
            MicCorrectionIssueKind.FREQUENCY_RANGE,
        )
        assertEquals(48000.5f, edgeHigh.maxFrequencyHz, 0f)
    }

    @Test
    fun validateAcceptsFrequencyBoundaries() {
        val text = "1,0\n48000,1\n"
        val validation = MicCorrectionCsvValidator.validate(text)
        assertTrue(validation is MicCorrectionValidation.Valid)
        val preview = (validation as MicCorrectionValidation.Valid).preview
        assertEquals(1f, preview.minFrequencyHz, 0f)
        assertEquals(48000f, preview.maxFrequencyHz, 0f)
        assertTrue(preview.coversAudibleBand)
    }

    @Test
    fun previewFlagsPartialAudibleCoverage() {
        val lowOnly = previewOf("20,0\n5000,1\n")
        assertTrue(lowOnly.coversAudibleLowEnd)
        assertFalse(lowOnly.coversAudibleHighEnd)
        assertFalse(lowOnly.coversAudibleBand)

        val highOnly = previewOf("25,0\n20000,1\n")
        assertFalse(highOnly.coversAudibleLowEnd)
        assertTrue(highOnly.coversAudibleHighEnd)

        val narrow = previewOf("100,0\n10000,1\n")
        assertFalse(narrow.coversAudibleBand)
    }

    @Test
    fun previewPointsShowAllOrHeadAndTail() {
        val short = previewOf("20,-1\n2000,1\n")
        assertEquals(2, short.previewPoints().size)
        assertFalse(short.hasHiddenPoints)

        val exactlyLimit = previewOf((1..12).joinToString("\n") { "${it * 10},0" })
        assertEquals(12, exactlyLimit.previewPoints().size)
        assertFalse(exactlyLimit.hasHiddenPoints)

        val long = previewOf((1..20).joinToString("\n") { "${it * 20},0" })
        assertEquals(20, long.pointCount)
        assertTrue(long.hasHiddenPoints)
        val points = long.previewPoints()
        assertEquals(12, points.size)
        assertEquals(20f, points.first().frequencyHz, 0f)
        assertEquals(120f, points[5].frequencyHz, 0f)
        assertEquals(300f, points[6].frequencyHz, 0f)
        assertEquals(400f, points.last().frequencyHz, 0f)

        val four = long.previewPoints(limit = 4)
        assertEquals(4, four.size)
        assertEquals(20f, four.first().frequencyHz, 0f)
        assertEquals(380f, four[2].frequencyHz, 0f)
        assertEquals(400f, four.last().frequencyHz, 0f)
    }

    @Test
    fun exampleCsvIsValid() {
        val validation = MicCorrectionCsvValidator.validate(MicCorrectionCsvValidator.EXAMPLE_CSV, "example.csv")
        assertTrue(validation is MicCorrectionValidation.Valid)
        val preview = (validation as MicCorrectionValidation.Valid).preview
        assertEquals(6, preview.pointCount)
        assertTrue(preview.coversAudibleBand)
        assertEquals(20f, preview.minFrequencyHz, 0f)
        assertEquals(20000f, preview.maxFrequencyHz, 0f)
    }

    // --- Frequency response wizard state flow --------------------------------

    @Test
    fun micWizardStartsAtSelectFile() {
        val state = MicCorrectionWizardState()
        assertEquals(MicCorrectionWizardState.Step.SELECT_FILE, state.step)
        assertNull(state.preview)
        assertNull(state.issue)
        assertFalse(state.canApply())
        assertNull(state.apply())
    }

    @Test
    fun micWizardInvalidFileCanBeReplacedByValidPreview() {
        val state = MicCorrectionWizardState()
        assertFalse(state.load("", "empty.csv"))
        assertEquals(MicCorrectionWizardState.Step.INVALID, state.step)
        assertEquals(MicCorrectionIssueKind.EMPTY_FILE, state.issue?.kind)
        assertFalse(state.canApply())
        assertNull(state.apply())

        val text = "frequency_hz,gain_db\n20,0\n2000,1\n"
        assertTrue(state.load(text, "mic.csv"))
        assertEquals(MicCorrectionWizardState.Step.PREVIEW, state.step)
        assertNull(state.issue)
        assertTrue(state.canApply())
        assertEquals(2, state.preview?.pointCount)
        assertEquals("mic.csv", state.preview?.displayName)

        // A later invalid pick clears the pending preview.
        assertFalse(state.load("frequency_khz,gain_db\n1,0\n2,1\n", "khz.csv"))
        assertEquals(MicCorrectionWizardState.Step.INVALID, state.step)
        assertNull(state.preview)
        assertFalse(state.canApply())
        assertNull(state.apply())
    }

    @Test
    fun micWizardCancelLeavesConfigurationUntouched() {
        val before = AnalysisConfig(
            micCorrectionEnabled = false,
            micCorrectionCsv = "old csv",
            micCorrectionName = "old.csv",
        )
        val state = MicCorrectionWizardState()
        assertTrue(state.load("frequency_hz,gain_db\n20,0\n2000,1\n", "mic.csv"))
        state.cancel()
        assertEquals(MicCorrectionWizardState.Step.CANCELLED, state.step)
        assertNull(state.preview)
        assertFalse(state.canApply())
        assertNull(state.apply())
        assertSame(before, state.applyTo(before))
        assertFalse(before.micCorrectionEnabled)
        assertEquals("old csv", before.micCorrectionCsv)
        assertEquals("old.csv", before.micCorrectionName)
    }

    @Test
    fun micWizardApplyPreservesCsvTextSha256AndMetadata() {
        val text = "  frequency_hz,gain_db  \n20, -4.5\n2000, 1.0\n\n"
        val before = AnalysisConfig(micCorrectionEnabled = false, micCorrectionCsv = "old", micCorrectionName = "old.csv")
        val state = MicCorrectionWizardState()
        assertTrue(state.load(text, "My Mic.csv"))
        val update = state.apply()
        assertNotNull(update)
        assertEquals(MicCorrectionWizardState.Step.APPLIED, state.step)
        // Applying twice is rejected so one preview cannot be committed twice.
        assertNull(state.apply())
        assertSame(before, state.applyTo(before))

        val after = update!!.applyTo(before)
        assertTrue(after.micCorrectionEnabled)
        assertEquals(text, after.micCorrectionCsv)
        assertEquals("My Mic.csv", after.micCorrectionName)
        // Unrelated settings stay unchanged.
        assertEquals(before.sampleRate, after.sampleRate)
        assertEquals(before.splOffsetDb, after.splOffsetDb, 0f)
        assertEquals(before.showSplOffset, after.showSplOffset)

        // Existing import/manual path stays compatible: AppPrefs parses the
        // stored CSV, records the SHA-256 of the exact text and applies it.
        val curve = AppPrefs.micCorrectionCurve(after)
        assertNotNull(curve)
        assertEquals(sha256Hex(text), curve!!.sha256)
        assertEquals(text, after.micCorrectionCsv)
        assertEquals(2, curve.points.size)
        // A curve change still requires a worker restart, as with manual import.
        assertTrue(before.requiresRestart(after))
        // Disabling correction keeps the stored CSV/name for a later re-enable.
        val disabled = after.copy(micCorrectionEnabled = false)
        assertNull(AppPrefs.micCorrectionCurve(disabled))
        assertEquals(text, disabled.micCorrectionCsv)
        assertTrue(MicCorrectionCurve.parseCsv(disabled.micCorrectionCsv!!).points.isNotEmpty())
    }

    @Test
    fun micCorrectionBytesAndTextPathsAgree() {
        val text = "frequency_hz,gain_db\n20,0\n2000,1\n"
        val fromText = MicCorrectionCsvValidator.validate(text, "a.csv") as MicCorrectionValidation.Valid
        val fromBytes = MicCorrectionCsvValidator.validate(text.toByteArray(Charsets.UTF_8), "a.csv") as
            MicCorrectionValidation.Valid
        assertEquals(fromText.preview.sha256, fromBytes.preview.sha256)
        assertEquals(fromText.preview.curve.points, fromBytes.preview.curve.points)
    }

    // --- SPL offset math and gating -----------------------------------------

    @Test
    fun recorderZWeightingComputesOffsetFromUnweightedEnergyAverage() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(recorder, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        val result = validResult(recorder.evaluate(94f))
        assertEquals(94f, result.referenceSplDb, 0f)
        assertEquals(-30f, result.measuredDbfs, 0.01f)
        assertEquals(-30f, result.unweightedDbfs, 0.01f)
        assertEquals(-15f, result.peakDbfs, 0.01f)
        assertNull(result.truePeakDbfs)
        assertEquals(15f, result.headroomDb, 0.01f)
        assertEquals(124f, result.offsetDb, 0.01f)
        assertEquals(AcousticWeighting.Z, result.weighting)
        assertEquals(48_000, result.sampleRate)
        assertEquals(3f, result.durationSeconds, 0.001f)
        assertEquals(0f, result.stabilitySpreadDb, 0.001f)
        assertEquals(6, result.windowLevelsDb.size)
        assertTrue(result.windowLevelsDb.all { kotlin.math.abs(it + 30f) < 0.01f })
    }

    @Test
    fun recorderAWeightingUsesWeightedLeqAndTruePeak() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.A)
        feed(recorder, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        recorder.observeWeightedLeq(-33.5f)
        recorder.observeTruePeak(-6.5f)
        val result = validResult(recorder.evaluate(94f))
        assertEquals(-33.5f, result.measuredDbfs, 0.001f)
        assertEquals(-30f, result.unweightedDbfs, 0.01f)
        assertEquals(94f + 33.5f, result.offsetDb, 0.001f)
        // The true peak (worst case) wins over the block peak for gating and reporting.
        assertEquals(-6.5f, result.peakDbfs, 0.001f)
        assertEquals(-6.5f, result.truePeakDbfs!!, 0.001f)
        assertEquals(6.5f, result.headroomDb, 0.001f)
        assertEquals(AcousticWeighting.A, result.weighting)
    }

    @Test
    fun recorderCWeightingRequiresWeightedLevel() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.C)
        feed(recorder, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        assertEquals(
            SplOffsetFailure.NO_WEIGHTED_LEVEL,
            invalidFailure(recorder.evaluate(94f)),
        )
        recorder.observeWeightedLeq(Float.NaN)
        assertEquals(
            SplOffsetFailure.NO_WEIGHTED_LEVEL,
            invalidFailure(recorder.evaluate(94f)),
        )
        recorder.observeWeightedLeq(ReferenceLevelRecorder.SILENCE_FLOOR_DB)
        assertEquals(
            SplOffsetFailure.NO_WEIGHTED_LEVEL,
            invalidFailure(recorder.evaluate(94f)),
        )
        recorder.observeWeightedLeq(-32f)
        val result = validResult(recorder.evaluate(94f))
        assertEquals(-32f, result.measuredDbfs, 0.001f)
        assertEquals(126f, result.offsetDb, 0.001f)
    }

    @Test
    fun recorderAveragesEnergyOverDifferentBlocks() {
        // 1 s at -20.0 dBFS and 2 s at -21.4 dBFS: energy average, spread 1.4 dB.
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(recorder, rmsDb = -20f, peakDb = -10f, seconds = 1f)
        feed(recorder, rmsDb = -21.4f, peakDb = -10f, seconds = 2f)
        val result = validResult(recorder.evaluate(94f))
        val expectedEnergy = (1.0 * 10.0.pow(-20.0 / 10.0) + 2.0 * 10.0.pow(-21.4 / 10.0)) / 3.0
        val expectedDb = (10.0 * kotlin.math.log10(expectedEnergy)).toFloat()
        assertEquals(expectedDb, result.measuredDbfs, 0.01f)
        assertEquals(expectedDb, result.unweightedDbfs, 0.01f)
        assertEquals(94f - expectedDb, result.offsetDb, 0.01f)
        assertEquals(1.4f, result.stabilitySpreadDb, 0.01f)
        assertEquals(6, result.windowLevelsDb.size)
        assertEquals(1.4f, result.windowLevelsDb.max() - result.windowLevelsDb.min(), 0.01f)
    }

    @Test
    fun recorderSplitsBlocksAcrossStabilityWindows() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        val block = (48_000 * 0.3f).toInt()
        var remaining = 48_000L * 3
        while (remaining > 0) {
            val count = minOf(block.toLong(), remaining)
            recorder.addBlock(-30f, -15f, count)
            remaining -= count
        }
        assertEquals(3f, recorder.elapsedSeconds, 0.001f)
        assertEquals(6, recorder.completedWindowLevels.size)
        val result = validResult(recorder.evaluate(94f))
        assertEquals(0f, result.stabilitySpreadDb, 0.001f)
    }

    @Test
    fun recorderRejectsEmptyAndShortMeasurements() {
        assertEquals(SplOffsetFailure.EMPTY, invalidFailure(ReferenceLevelRecorder(48_000, AcousticWeighting.Z).evaluate(94f)))

        val empty = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        empty.addBlock(-30f, -15f, 0)
        empty.addBlock(-30f, -15f, -10)
        assertEquals(SplOffsetFailure.EMPTY, invalidFailure(empty.evaluate(94f)))

        val short = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(short, rmsDb = -30f, peakDb = -15f, seconds = 1.5f)
        assertEquals(SplOffsetFailure.TOO_SHORT, invalidFailure(short.evaluate(94f)))

        // Exactly 2 s spanning 4 full 0.5 s windows is the accepted minimum.
        val minimum = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(minimum, rmsDb = -30f, peakDb = -15f, seconds = 2f)
        assertEquals(4, minimum.completedWindowLevels.size)
        assertEquals(-30f, validResult(minimum.evaluate(94f)).measuredDbfs, 0.01f)
    }

    @Test
    fun recorderRejectsQuietSignal() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(recorder, rmsDb = -56f, peakDb = -40f, seconds = 3f)
        assertEquals(SplOffsetFailure.TOO_QUIET, invalidFailure(recorder.evaluate(94f)))

        // -55 dBFS is the quietest accepted level.
        val boundary = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(boundary, rmsDb = -55f, peakDb = -40f, seconds = 3f)
        assertEquals(-55f, validResult(boundary.evaluate(94f)).measuredDbfs, 0.01f)
    }

    @Test
    fun recorderRejectsUnstableLevel() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(recorder, rmsDb = -30f, peakDb = -15f, seconds = 1.5f)
        feed(recorder, rmsDb = -28f, peakDb = -15f, seconds = 1.5f)
        assertEquals(SplOffsetFailure.UNSTABLE, invalidFailure(recorder.evaluate(94f)))

        // 1.5 dB variation across windows is still accepted.
        val boundary = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        repeat(3) {
            feed(boundary, rmsDb = -30f, peakDb = -15f, seconds = 0.5f)
            feed(boundary, rmsDb = -28.5f, peakDb = -15f, seconds = 0.5f)
        }
        assertEquals(1.5f, validResult(boundary.evaluate(94f)).stabilitySpreadDb, 0.01f)
    }

    @Test
    fun recorderRejectsClippedAndLowHeadroomSignals() {
        val clipped = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(clipped, rmsDb = -3f, peakDb = -0.05f, seconds = 3f)
        assertEquals(SplOffsetFailure.CLIPPED, invalidFailure(clipped.evaluate(94f)))

        val clippedAtBoundary = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(clippedAtBoundary, rmsDb = -6f, peakDb = -0.1f, seconds = 3f)
        assertEquals(SplOffsetFailure.CLIPPED, invalidFailure(clippedAtBoundary.evaluate(94f)))

        val lowHeadroom = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(lowHeadroom, rmsDb = -6f, peakDb = -5.9f, seconds = 3f)
        assertEquals(SplOffsetFailure.LOW_HEADROOM, invalidFailure(lowHeadroom.evaluate(94f)))

        // Exactly 6 dB of headroom is accepted.
        val boundary = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(boundary, rmsDb = -12f, peakDb = -6f, seconds = 3f)
        assertEquals(6f, validResult(boundary.evaluate(94f)).headroomDb, 0.01f)

        // A clipped true peak overrides an otherwise fine block peak.
        val truePeakClipped = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(truePeakClipped, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        truePeakClipped.observeTruePeak(-0.05f)
        assertEquals(SplOffsetFailure.CLIPPED, invalidFailure(truePeakClipped.evaluate(94f)))

        val truePeakHeadroom = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(truePeakHeadroom, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        truePeakHeadroom.observeTruePeak(-5.5f)
        assertEquals(SplOffsetFailure.LOW_HEADROOM, invalidFailure(truePeakHeadroom.evaluate(94f)))
    }

    @Test
    fun recorderValidatesReferenceLevelAndOffsetRange() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(recorder, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        assertEquals(SplOffsetFailure.INVALID_REFERENCE, invalidFailure(recorder.evaluate(29.9f)))
        assertEquals(SplOffsetFailure.INVALID_REFERENCE, invalidFailure(recorder.evaluate(150.1f)))
        assertEquals(SplOffsetFailure.INVALID_REFERENCE, invalidFailure(recorder.evaluate(Float.NaN)))
        assertEquals(SplOffsetFailure.INVALID_REFERENCE, invalidFailure(recorder.evaluate(Float.POSITIVE_INFINITY)))
        assertEquals(60f, validResult(recorder.evaluate(30f)).offsetDb, 0.01f)
        assertEquals(180f, validResult(recorder.evaluate(150f)).offsetDb, 0.01f)

        // Offset = reference - measured. 150 - (-50) = +200 is the limit.
        val loud = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(loud, rmsDb = -50f, peakDb = -40f, seconds = 3f)
        assertEquals(200f, validResult(loud.evaluate(150f)).offsetDb, 0.01f)

        // 150 - (-54) = +204 exceeds the supported range.
        val outOfRange = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        feed(outOfRange, rmsDb = -54f, peakDb = -40f, seconds = 3f)
        assertEquals(SplOffsetFailure.OFFSET_OUT_OF_RANGE, invalidFailure(outOfRange.evaluate(150f)))
    }

    @Test
    fun recorderTracksLiveReadingsAndSanitisesInput() {
        val recorder = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        assertNull(recorder.currentLevelDbfs)
        assertEquals(ReferenceLevelRecorder.SILENCE_FLOOR_DB, recorder.currentPeakDbfs, 0f)

        recorder.addBlock(-20f, -12f, 48_000)
        assertEquals(1f, recorder.elapsedSeconds, 0.001f)
        assertEquals(-20f, recorder.currentLevelDbfs!!, 0.01f)
        assertEquals(-12f, recorder.currentPeakDbfs, 0.01f)

        // Non-finite or out-of-range values are sanitised to the floor/ceiling.
        recorder.addBlock(Float.NaN, Float.POSITIVE_INFINITY, 1_000)
        assertEquals(-12f, recorder.currentPeakDbfs, 0.01f)
        val nonFinite = ReferenceLevelRecorder(48_000, AcousticWeighting.Z)
        nonFinite.addBlock(Float.NaN, Float.NaN, 48_000)
        assertEquals(ReferenceLevelRecorder.SILENCE_FLOOR_DB, nonFinite.currentPeakDbfs, 0.01f)
        assertEquals(1f, nonFinite.elapsedSeconds, 0.001f)
        assertEquals(ReferenceLevelRecorder.SILENCE_FLOOR_DB, nonFinite.currentLevelDbfs!!, 0.01f)

        // True peaks are ignored when non-finite.
        recorder.observeTruePeak(Float.NaN)
        recorder.observeTruePeak(Float.NEGATIVE_INFINITY)
        assertNull(recorder.evaluate(94f).let { (it as? SplOffsetEvaluation.Valid)?.result?.truePeakDbfs })
    }

    @Test
    fun recorderRequiresValidConstructionParameters() {
        assertTrue(runCatching { ReferenceLevelRecorder(0, AcousticWeighting.Z) }.isFailure)
        assertTrue(runCatching { ReferenceLevelRecorder(-1, AcousticWeighting.Z) }.isFailure)
        assertTrue(runCatching { ReferenceLevelRecorder(48_000, AcousticWeighting.Z, 0f) }.isFailure)
        assertTrue(runCatching { ReferenceLevelRecorder(48_000, AcousticWeighting.Z, Float.NaN) }.isFailure)
    }

    // --- SPL offset wizard state flow ----------------------------------------

    @Test
    fun splWizardDefaultsAndReferenceValidation() {
        val state = SplOffsetWizardState()
        assertEquals(SplOffsetStep.CONFIGURE, state.step)
        assertEquals(SplReferenceSource.ACOUSTIC_CALIBRATOR, state.referenceSource)
        assertEquals(94f, state.referenceSplDb, 0f)
        assertEquals(AcousticWeighting.Z, state.weighting)
        assertTrue(state.referenceIsValid())
        assertNull(state.result)
        assertNull(state.failure)

        // Calibrator mode only accepts the standard 94/114 dB SPL levels.
        assertFalse(state.setReferenceSplDb(100f))
        assertEquals(94f, state.referenceSplDb, 0f)
        assertTrue(state.setReferenceSplDb(114f))
        assertEquals(114f, state.referenceSplDb, 0f)

        // An external SPL meter accepts 30..150 dB SPL.
        state.selectReferenceSource(SplReferenceSource.EXTERNAL_SPL_METER)
        assertEquals(114f, state.referenceSplDb, 0f)
        assertTrue(state.setReferenceSplDb(85.5f))
        assertEquals(85.5f, state.referenceSplDb, 0f)
        assertFalse(state.setReferenceSplDb(29.9f))
        assertFalse(state.setReferenceSplDb(150.1f))
        assertFalse(state.setReferenceSplDb(Float.NaN))
        assertFalse(state.setReferenceSplDb(Float.POSITIVE_INFINITY))
        assertEquals(85.5f, state.referenceSplDb, 0f)
        assertTrue(state.setReferenceSplDb(30f))
        assertTrue(state.setReferenceSplDb(150f))

        // Switching back to a calibrator resets a non-calibrator level to 94.
        state.selectReferenceSource(SplReferenceSource.ACOUSTIC_CALIBRATOR)
        assertEquals(94f, state.referenceSplDb, 0f)
        assertFalse(state.setReferenceSplDb(120f))
        assertTrue(state.setReferenceSplDb(114f))
        state.selectReferenceSource(SplReferenceSource.EXTERNAL_SPL_METER)
        assertEquals(114f, state.referenceSplDb, 0f)

        // Static helpers mirror the same rules.
        assertTrue(SplOffsetWizardState.isCalibratorLevel(94f))
        assertTrue(SplOffsetWizardState.isCalibratorLevel(114f))
        assertFalse(SplOffsetWizardState.isCalibratorLevel(96f))
        assertTrue(SplOffsetWizardState.isReferenceValidFor(SplReferenceSource.ACOUSTIC_CALIBRATOR, 94f))
        assertFalse(SplOffsetWizardState.isReferenceValidFor(SplReferenceSource.ACOUSTIC_CALIBRATOR, 100f))
        assertTrue(SplOffsetWizardState.isReferenceValidFor(SplReferenceSource.EXTERNAL_SPL_METER, 100f))
        assertTrue(SplOffsetWizardState.isReferenceValidFor(SplReferenceSource.EXTERNAL_SPL_METER, 30f))
        assertTrue(SplOffsetWizardState.isReferenceValidFor(SplReferenceSource.EXTERNAL_SPL_METER, 150f))
        assertFalse(SplOffsetWizardState.isReferenceValidFor(SplReferenceSource.EXTERNAL_SPL_METER, 151f))
        assertFalse(SplOffsetWizardState.isReferenceValidFor(SplReferenceSource.EXTERNAL_SPL_METER, Float.NaN))
    }

    @Test
    fun splWizardMeasuresWithMeterReferenceThenConfirmsApply() {
        val state = SplOffsetWizardState()
        state.selectReferenceSource(SplReferenceSource.EXTERNAL_SPL_METER)
        assertTrue(state.setReferenceSplDb(100f))
        assertTrue(state.startMeasurement(48_000))
        assertEquals(SplOffsetStep.MEASURING, state.step)
        // Configuration is locked while measuring and no update is available yet.
        assertFalse(state.startMeasurement(48_000))
        assertFalse(state.setReferenceSplDb(95f))
        state.selectWeighting(AcousticWeighting.A)
        assertEquals(AcousticWeighting.Z, state.weighting)
        assertNull(state.confirmApply())

        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 2.5f)
        assertFalse(state.measurementComplete())
        assertEquals(2.5f, state.elapsedSeconds(), 0.001f)
        assertEquals(-30f, state.currentLevelDbfs()!!, 0.01f)
        assertEquals(-15f, state.currentPeakDbfs()!!, 0.01f)
        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 0.5f)
        assertTrue(state.measurementComplete())
        assertEquals(3f, state.elapsedSeconds(), 0.001f)

        val evaluation = state.finishMeasurement()
        assertTrue(evaluation is SplOffsetEvaluation.Valid)
        assertEquals(SplOffsetStep.RESULT, state.step)
        assertNull(state.failure)
        val result = state.result!!
        assertEquals(100f, result.referenceSplDb, 0f)
        assertEquals(-30f, result.measuredDbfs, 0.01f)
        assertEquals(130f, result.offsetDb, 0.01f)
        assertNull(state.finishMeasurement())

        val before = AnalysisConfig(showSplOffset = false, splOffsetDb = 12.5f)
        val update = state.confirmApply()
        assertNotNull(update)
        assertEquals(SplOffsetStep.APPLIED, state.step)
        assertTrue(update!!.showSplOffset)
        assertEquals(130f, update.splOffsetDb, 0.01f)
        assertNull(state.confirmApply())

        val after = update.applyTo(before)
        assertTrue(after.showSplOffset)
        assertEquals(130f, after.splOffsetDb, 0.01f)
        // The previous config object is untouched and unrelated fields are kept.
        assertFalse(before.showSplOffset)
        assertEquals(12.5f, before.splOffsetDb, 0f)
        assertEquals(before.micCorrectionCsv, after.micCorrectionCsv)
        assertEquals(before.sampleRate, after.sampleRate)
        // Saving the offset does not require a worker restart (same as manual entry).
        assertFalse(before.requiresRestart(after))
    }

    @Test
    fun splWizardCancelDuringMeasurementLeavesPreviousOffset() {
        val before = AnalysisConfig(showSplOffset = true, splOffsetDb = -12.5f)
        val state = SplOffsetWizardState()
        assertTrue(state.startMeasurement(48_000))
        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 1f)
        state.cancel()
        assertEquals(SplOffsetStep.CANCELLED, state.step)
        assertFalse(state.startMeasurement(48_000))
        // Readings arriving after cancel are ignored.
        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 2f)
        assertNull(state.finishMeasurement())
        assertNull(state.confirmApply())
        assertSame(before, state.applyTo(before))
        assertEquals(-12.5f, before.splOffsetDb, 0f)
        assertTrue(before.showSplOffset)
    }

    @Test
    fun splWizardCancelAfterResultLeavesPreviousOffset() {
        val before = AnalysisConfig(showSplOffset = true, splOffsetDb = 7f)
        val state = SplOffsetWizardState()
        assertTrue(state.startMeasurement(48_000))
        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        assertTrue(state.finishMeasurement() is SplOffsetEvaluation.Valid)
        assertNotNull(state.result)
        state.cancel()
        assertEquals(SplOffsetStep.CANCELLED, state.step)
        assertNull(state.result)
        assertNull(state.confirmApply())
        assertSame(before, state.applyTo(before))
        assertEquals(7f, before.splOffsetDb, 0f)
    }

    @Test
    fun splWizardRejectedMeasurementCannotBeAppliedAndCanRetry() {
        val state = SplOffsetWizardState()
        assertTrue(state.startMeasurement(48_000))
        feedStable(state, rmsDb = -2f, peakDb = -0.05f, seconds = 3f)
        assertTrue(state.measurementComplete())
        val evaluation = state.finishMeasurement()
        assertTrue(evaluation is SplOffsetEvaluation.Invalid)
        assertEquals(SplOffsetFailure.CLIPPED, (evaluation as SplOffsetEvaluation.Invalid).failure)
        assertEquals(SplOffsetStep.INVALID, state.step)
        assertEquals(SplOffsetFailure.CLIPPED, state.failure)
        assertNull(state.result)
        assertNull(state.confirmApply())
        val untouched = AnalysisConfig()
        assertSame(untouched, state.applyTo(untouched))

        state.retry()
        assertEquals(SplOffsetStep.CONFIGURE, state.step)
        assertNull(state.failure)
        assertNull(state.result)
        assertTrue(state.startMeasurement(48_000))
        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        assertTrue(state.finishMeasurement() is SplOffsetEvaluation.Valid)
        assertEquals(SplOffsetStep.RESULT, state.step)
        assertNotNull(state.confirmApply())
    }

    @Test
    fun splWizardGatesQuietUnstableAndOutOfRangeResults() {
        val quiet = SplOffsetWizardState()
        assertTrue(quiet.startMeasurement(48_000))
        feedStable(quiet, rmsDb = -70f, peakDb = -60f, seconds = 3f)
        val quietResult = quiet.finishMeasurement()
        assertEquals(SplOffsetFailure.TOO_QUIET, (quietResult as SplOffsetEvaluation.Invalid).failure)
        assertEquals(SplOffsetStep.INVALID, quiet.step)

        val unstable = SplOffsetWizardState()
        assertTrue(unstable.startMeasurement(48_000))
        feedStable(unstable, rmsDb = -30f, peakDb = -15f, seconds = 1.5f)
        feedStable(unstable, rmsDb = -25f, peakDb = -15f, seconds = 1.5f)
        val unstableResult = unstable.finishMeasurement()
        assertEquals(SplOffsetFailure.UNSTABLE, (unstableResult as SplOffsetEvaluation.Invalid).failure)

        val outOfRange = SplOffsetWizardState()
        outOfRange.selectReferenceSource(SplReferenceSource.EXTERNAL_SPL_METER)
        assertTrue(outOfRange.setReferenceSplDb(150f))
        assertTrue(outOfRange.startMeasurement(48_000))
        feedStable(outOfRange, rmsDb = -54f, peakDb = -40f, seconds = 3f)
        val rangeResult = outOfRange.finishMeasurement()
        assertEquals(SplOffsetFailure.OFFSET_OUT_OF_RANGE, (rangeResult as SplOffsetEvaluation.Invalid).failure)
        assertNull(outOfRange.confirmApply())
    }

    @Test
    fun splWizardWeightedMeasurementUsesWeightedSnapshot() {
        val state = SplOffsetWizardState()
        state.selectWeighting(AcousticWeighting.C)
        assertTrue(state.startMeasurement(48_000))
        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        // Business as usual: weighted Leq is fed from the cumulative loudness snapshot.
        state.observeLoudness(-15f, -36.5f)
        val result = validResult(state.finishMeasurement()!!)
        assertEquals(AcousticWeighting.C, result.weighting)
        assertEquals(-36.5f, result.measuredDbfs, 0.001f)
        assertEquals(94f + 36.5f, result.offsetDb, 0.001f)
        assertEquals(-30f, result.unweightedDbfs, 0.01f)
    }

    @Test
    fun splWizardZWeightingIgnoresWeightedSnapshot() {
        val state = SplOffsetWizardState()
        assertTrue(state.startMeasurement(48_000))
        feedStable(state, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        state.observeLoudness(-15f, -36.5f)
        val result = validResult(state.finishMeasurement()!!)
        assertEquals(AcousticWeighting.Z, result.weighting)
        assertEquals(-30f, result.measuredDbfs, 0.01f)
    }

    @Test
    fun splWizardMissingWeightedLevelAndAbortFlow() {
        val weighted = SplOffsetWizardState()
        weighted.selectWeighting(AcousticWeighting.A)
        assertTrue(weighted.startMeasurement(48_000))
        feedStable(weighted, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        val missing = weighted.finishMeasurement()
        assertEquals(SplOffsetFailure.NO_WEIGHTED_LEVEL, (missing as SplOffsetEvaluation.Invalid).failure)
        assertEquals(SplOffsetStep.INVALID, weighted.step)

        val aborted = SplOffsetWizardState()
        assertFalse(aborted.startMeasurement(0))
        assertFalse(aborted.startMeasurement(-48_000))
        assertEquals(SplOffsetStep.CONFIGURE, aborted.step)
        assertTrue(aborted.startMeasurement(48_000))
        feedStable(aborted, rmsDb = -30f, peakDb = -15f, seconds = 1f)
        aborted.abortMeasurement()
        assertEquals(SplOffsetStep.CONFIGURE, aborted.step)
        assertEquals(0f, aborted.elapsedSeconds(), 0f)
        assertNull(aborted.finishMeasurement())
        assertNull(aborted.confirmApply())
        // After an abort the wizard can start a fresh measurement.
        assertTrue(aborted.startMeasurement(48_000))
        feedStable(aborted, rmsDb = -30f, peakDb = -15f, seconds = 3f)
        assertTrue(aborted.finishMeasurement() is SplOffsetEvaluation.Valid)
    }

    @Test
    fun splWizardIgnoresLoudnessOutsideMeasurementAndAfterFinish() {
        val state = SplOffsetWizardState()
        state.observeLoudness(-1f, -1f)
        state.addBlock(-1f, -1f, 48_000)
        assertEquals(SplOffsetStep.CONFIGURE, state.step)
        assertNull(state.finishMeasurement())

        assertTrue(state.startMeasurement(48_000))
        state.selectWeighting(AcousticWeighting.C)
        state.selectReferenceSource(SplReferenceSource.EXTERNAL_SPL_METER)
        assertEquals(AcousticWeighting.Z, state.weighting)
        assertEquals(SplReferenceSource.ACOUSTIC_CALIBRATOR, state.referenceSource)
        assertNull(state.confirmApply())
        val untouched = AnalysisConfig()
        assertSame(untouched, state.applyTo(untouched))
    }

    @Test
    fun splOffsetUpdateAndDefaultsStayCompatible() {
        val base = AnalysisConfig()
        val update = SplOffsetUpdate(splOffsetDb = -3.5f)
        assertTrue(update.showSplOffset)
        val updated = update.applyTo(base)
        assertTrue(updated.showSplOffset)
        assertEquals(-3.5f, updated.splOffsetDb, 0f)
        // Manual entry still uses the same fields and the same -200..200 range.
        val manual = base.copy(showSplOffset = true, splOffsetDb = 200f)
        assertEquals(200f, manual.splOffsetDb, 0f)
        assertEquals(-200f, base.copy(splOffsetDb = -200f).splOffsetDb, 0f)
        assertFalse(base.requiresRestart(updated))
        assertFalse(base.requiresRestart(base.copy(showSplOffset = true, splOffsetDb = 42f)))
    }

    // --- helpers -------------------------------------------------------------

    private fun assertIssue(
        validation: MicCorrectionValidation,
        kind: MicCorrectionIssueKind,
    ): MicCorrectionIssue {
        assertTrue("expected invalid, got $validation", validation is MicCorrectionValidation.Invalid)
        val issue = (validation as MicCorrectionValidation.Invalid).issue
        assertEquals(kind, issue.kind)
        return issue
    }

    private fun previewOf(csv: String): MicCorrectionCsvPreview {
        val validation = MicCorrectionCsvValidator.validate(csv)
        assertTrue("expected valid, got $validation", validation is MicCorrectionValidation.Valid)
        return (validation as MicCorrectionValidation.Valid).preview
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun feed(
        recorder: ReferenceLevelRecorder,
        rmsDb: Float,
        peakDb: Float,
        seconds: Float,
        sampleRate: Int = 48_000,
    ) {
        var remaining = (sampleRate * seconds).toLong().coerceAtLeast(1L)
        val block = (sampleRate / 10).coerceAtLeast(1).toLong()
        while (remaining > 0) {
            val count = minOf(block, remaining)
            recorder.addBlock(rmsDb, peakDb, count)
            remaining -= count
        }
    }

    private fun feedStable(
        state: SplOffsetWizardState,
        rmsDb: Float,
        peakDb: Float,
        seconds: Float,
        sampleRate: Int = 48_000,
    ) {
        var remaining = (sampleRate * seconds).toLong().coerceAtLeast(1L)
        val block = (sampleRate / 10).coerceAtLeast(1).toLong()
        while (remaining > 0) {
            val count = minOf(block, remaining)
            state.addBlock(rmsDb, peakDb, count)
            remaining -= count
        }
    }

    private fun validResult(evaluation: SplOffsetEvaluation): SplOffsetResult {
        assertTrue("expected valid, got $evaluation", evaluation is SplOffsetEvaluation.Valid)
        return (evaluation as SplOffsetEvaluation.Valid).result
    }

    private fun invalidFailure(evaluation: SplOffsetEvaluation): SplOffsetFailure {
        assertTrue("expected invalid, got $evaluation", evaluation is SplOffsetEvaluation.Invalid)
        return (evaluation as SplOffsetEvaluation.Invalid).failure
    }
}
