package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.AnalysisMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the max-hold retention rules and the recreation handoff. */
class SpectrumHoldPolicyTest {
    private val map = DisplayMap(logScale = true, minHz = 20f, maxHz = 24000f, topDb = 0f, bottomDb = -120f)

    @Test
    fun columnsFollowThePixelStepAndNeverGoNegative() {
        assertEquals(0, SpectrumHoldPolicy.columnsForWidth(0))
        assertEquals(0, SpectrumHoldPolicy.columnsForWidth(-10))
        assertEquals(1, SpectrumHoldPolicy.columnsForWidth(1))
        assertEquals(1, SpectrumHoldPolicy.columnsForWidth(2))
        assertEquals(2, SpectrumHoldPolicy.columnsForWidth(3))
        assertEquals(540, SpectrumHoldPolicy.columnsForWidth(1080))
        assertEquals(1201, SpectrumHoldPolicy.columnsForWidth(2401))
        assertEquals(3, SpectrumHoldPolicy.columnsForWidth(3, pixelStep = 1))
        assertEquals(0, SpectrumHoldPolicy.columnsForWidth(1080, pixelStep = 0))
    }

    @Test
    fun sameMappingAndWidthKeepTheHistory() {
        assertFalse(SpectrumHoldPolicy.resetsHold(map, map.copy(), holdColumns = 540, viewColumns = 540))
        // Auto range tracking only rewrites the dB axis.
        assertFalse(
            SpectrumHoldPolicy.resetsHold(
                map,
                map.copy(topDb = -10f, bottomDb = -90f),
                holdColumns = 540,
                viewColumns = 540,
            ),
        )
    }

    @Test
    fun frequencyMapOrWidthChangesRestartTheHistory() {
        assertTrue(SpectrumHoldPolicy.resetsHold(null, map, holdColumns = 540, viewColumns = 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map.copy(minHz = 100f), 540, 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map.copy(maxHz = 8000f), 540, 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map.copy(logScale = false), 540, 540))
        assertTrue(SpectrumHoldPolicy.resetsHold(map, map, holdColumns = 540, viewColumns = 600))
    }

    @Test
    fun analysisModeChangeRestartsTheHistory() {
        // 1/3-octave bands, CQT and FFT share the same display axis but not
        // the frequency grid or bandwidth their envelopes describe.
        assertTrue(
            SpectrumHoldPolicy.resetsHold(
                map,
                map,
                holdColumns = 540,
                viewColumns = 540,
                holdMode = AnalysisMode.THIRD_OCTAVE,
                frameMode = AnalysisMode.FFT,
            ),
        )
        assertTrue(
            SpectrumHoldPolicy.resetsHold(
                map,
                map,
                540,
                540,
                holdMode = AnalysisMode.FFT,
                frameMode = AnalysisMode.CQT,
            ),
        )
        assertTrue(
            SpectrumHoldPolicy.resetsHold(
                map,
                map,
                540,
                540,
                holdMode = AnalysisMode.CQT,
                frameMode = AnalysisMode.THIRD_OCTAVE,
            ),
        )
        // A hold whose mode was never recorded cannot be continued either.
        assertTrue(
            SpectrumHoldPolicy.resetsHold(
                map,
                map,
                540,
                540,
                holdMode = null,
                frameMode = AnalysisMode.FFT,
            ),
        )
    }

    @Test
    fun sameModeKeepsTheHistoryIncludingCqtReferenceChanges() {
        for (mode in AnalysisMode.values()) {
            assertFalse(
                SpectrumHoldPolicy.resetsHold(
                    map,
                    map.copy(),
                    holdColumns = 540,
                    viewColumns = 540,
                    holdMode = mode,
                    frameMode = mode,
                ),
            )
        }
        // The CQT A4 reference only relabels the note-name axis; it does not
        // change the frequency grid, so the hold is kept.
        assertFalse(
            SpectrumHoldPolicy.resetsHold(
                map,
                map.copy(topDb = -12f),
                holdColumns = 540,
                viewColumns = 540,
                holdMode = AnalysisMode.CQT,
                frameMode = AnalysisMode.CQT,
            ),
        )
    }

    @Test
    fun snapshotRestoresOnlyAgainstTheSameGeometry() {
        val snapshot = snapshot(widthPx = 1080, map = map, columns = 540)
        assertTrue(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080))
        assertTrue(SpectrumHoldPolicy.canRestore(snapshot, map.copy(topDb = -5f), widthPx = 1080))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1000))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map.copy(maxHz = 8000f), widthPx = 1080))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map.copy(logScale = false), widthPx = 1080))
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 0))
    }

    @Test
    fun snapshotRestoresOnlyForTheSameAnalysisMode() {
        val snapshot = snapshot(widthPx = 1080, map = map, columns = 540, analysisMode = AnalysisMode.THIRD_OCTAVE)
        // Default assumes the snapshot's own mode (what the view's mode was set
        // to before the first new-mode frame arrives).
        assertTrue(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080))
        assertTrue(
            SpectrumHoldPolicy.canRestore(
                snapshot,
                map,
                widthPx = 1080,
                analysisMode = AnalysisMode.THIRD_OCTAVE,
            ),
        )
        assertFalse(
            SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080, analysisMode = AnalysisMode.FFT),
        )
    }

    @Test
    fun snapshotWithWrongColumnCountIsNotRestored() {
        val snapshot = snapshot(widthPx = 1080, map = map, columns = 500)
        assertFalse(SpectrumHoldPolicy.canRestore(snapshot, map, widthPx = 1080))
    }

    @Test
    fun returningToTheForegroundKeepsTheDisplayRange() {
        // Exporting a CSV opens the system picker, which backgrounds the
        // activity; the restart on return must not reset the range or the hold.
        assertTrue(SpectrumHoldPolicy.keepsDisplayRangeOnResume(settingsChanged = false))
        assertFalse(SpectrumHoldPolicy.keepsDisplayRangeOnResume(settingsChanged = true))
    }

    @Test
    fun handoffIsConsumedAtMostOnce() {
        DisplayStateHandoffStore.clear()
        assertNull(DisplayStateHandoffStore.take())
        val hold = snapshot(widthPx = 1080, map = map, columns = 540)
        val state = DisplayStateHandoff(
            viewMap = map,
            hold = hold,
            waterfall = "rows",
            captureHistoryKey = null,
        )
        DisplayStateHandoffStore.store(state)
        val first = DisplayStateHandoffStore.take()
        assertSame(state, first)
        assertSame(hold, first?.hold)
        assertNull(DisplayStateHandoffStore.take())
        DisplayStateHandoffStore.store(state)
        DisplayStateHandoffStore.clear()
        assertNull(DisplayStateHandoffStore.take())
    }

    private fun snapshot(
        widthPx: Int,
        map: DisplayMap,
        columns: Int,
        analysisMode: AnalysisMode = AnalysisMode.FFT,
    ): SpectrumHoldSnapshot =
        SpectrumHoldSnapshot(
            widthPx = widthPx,
            map = map,
            analysisMode = analysisMode,
            maxHold = FloatArray(columns) { -60f },
            lastHoldFrameMs = 1234L,
        )
}
