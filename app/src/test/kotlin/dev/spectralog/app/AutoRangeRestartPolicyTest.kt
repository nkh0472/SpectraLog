package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM coverage for how a capture restart touches the automatic dB range. */
class AutoRangeRestartPolicyTest {
    @Test
    fun recordingStartAndStopKeepTheAutoRangeState() {
        // toggleRun stops/restarts recording while the analyzer keeps the same
        // frequency grid: the range, damping progress and hint must survive.
        assertEquals(
            AutoRangeRestart.KEEP,
            AutoRangeRestartPolicy.forBeginCapture(keepDisplayRange = false, sameCaptureGrid = true),
        )
    }

    @Test
    fun returningToTheForegroundKeepsTheDisplayedRangeButRefitsStats() {
        assertEquals(
            AutoRangeRestart.HOLD_RANGE_RESET_STATS,
            AutoRangeRestartPolicy.forBeginCapture(keepDisplayRange = true, sameCaptureGrid = true),
        )
        assertEquals(
            AutoRangeRestart.HOLD_RANGE_RESET_STATS,
            AutoRangeRestartPolicy.forBeginCapture(keepDisplayRange = true, sameCaptureGrid = false),
        )
    }

    @Test
    fun gridOrAnalyzerChangesResetTheRange() {
        // First capture, replay exit, tuner mode or a mode/filter change: the
        // capture history key differs, so the auto range starts over.
        assertEquals(
            AutoRangeRestart.RESET,
            AutoRangeRestartPolicy.forBeginCapture(keepDisplayRange = false, sameCaptureGrid = false),
        )
    }

    @Test
    fun recordingToggleKeepsTheSameCaptureHistoryKey() {
        // The policy mirrors CaptureWaterfallPolicy: recording-only changes are
        // not part of the key, so the waterfall history and the auto range are
        // kept or reset together for analyzer changes.
        val base = AnalysisConfig()
        val key = CaptureWaterfallPolicy.key(base)
        val recordingOnly = base.copy(saveCapture = true, saveStats = true)
        assertEquals(key, CaptureWaterfallPolicy.key(recordingOnly))
        assertEquals(
            AutoRangeRestart.KEEP,
            AutoRangeRestartPolicy.forBeginCapture(
                keepDisplayRange = false,
                sameCaptureGrid = !CaptureWaterfallPolicy.shouldClear(
                    key,
                    CaptureWaterfallPolicy.key(recordingOnly),
                ),
            ),
        )
        assertEquals(
            AutoRangeRestart.RESET,
            AutoRangeRestartPolicy.forBeginCapture(
                keepDisplayRange = false,
                sameCaptureGrid = !CaptureWaterfallPolicy.shouldClear(
                    key,
                    CaptureWaterfallPolicy.key(base.copy(analysisMode = AnalysisMode.CQT)),
                ),
            ),
        )
    }
}
