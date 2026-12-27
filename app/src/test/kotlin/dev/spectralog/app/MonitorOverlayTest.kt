package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the floating statistics window and header gating helpers. */
class MonitorOverlayTest {
    @Test
    fun statsWindowDefaultsToExpandedAndRestoresSavedState() {
        assertFalse(MonitorOverlay.restoreCollapsed(null))
        assertFalse(MonitorOverlay.restoreCollapsed(false))
        assertTrue(MonitorOverlay.restoreCollapsed(true))
    }

    @Test
    fun collapsingHidesOnlyTheRowsNotTheHeaderControls() {
        assertTrue(MonitorOverlay.rowsVisible(collapsed = false))
        assertFalse(MonitorOverlay.rowsVisible(collapsed = true))
        // The pause icon lives in the header, so the collapse flag must not
        // affect its visibility decision.
        assertTrue(MonitorOverlay.pauseIconVisible(showPause = true, footer = true))
        assertFalse(MonitorOverlay.pauseIconVisible(showPause = false, footer = true))
    }

    @Test
    fun statsWindowFollowsTheExistingFooterVisibilityRule() {
        assertTrue(MonitorOverlay.statsWindowVisible(footer = true))
        assertFalse(MonitorOverlay.statsWindowVisible(footer = false))
    }

    @Test
    fun waterfallHostStaysForRecordOnlyNoteRow() {
        // Normal monitoring: plot and host visible.
        assertTrue(MonitorOverlay.waterfallHostVisible(waterfall = true, recordOnlyNote = false))
        // Record-only recording: plot hidden, host kept for the NOTE footer.
        assertTrue(MonitorOverlay.waterfallHostVisible(waterfall = false, recordOnlyNote = true))
        // Tuner mode: neither plot nor host, so the floating window is hidden too.
        assertFalse(MonitorOverlay.waterfallHostVisible(waterfall = false, recordOnlyNote = false))
    }

    @Test
    fun visibilityRulesMatchTunerModeState() {
        val normal = AnalysisConfig(tunerMode = false, recordOnly = false)
        val normalVis = TunerModeState.visibility(normal, recording = false)
        assertTrue(HeaderActionVisibility.quickParamsVisible(normalVis.spectrum, normalVis.normalControls))
        assertTrue(HeaderActionVisibility.normalControlVisible(normalVis.normalControls))
        assertTrue(MonitorOverlay.statsWindowVisible(normalVis.footer))
        assertTrue(
            MonitorOverlay.waterfallHostVisible(
                normalVis.waterfall,
                recordOnlyNote = normal.recordOnly && false,
            ),
        )

        // Record-only recording hides the plot but keeps the host + stats.
        val recordOnly = AnalysisConfig(tunerMode = false, recordOnly = true)
        val recordOnlyVis = TunerModeState.visibility(recordOnly, recording = true)
        assertFalse(recordOnlyVis.spectrum)
        assertFalse(recordOnlyVis.waterfall)
        assertFalse(HeaderActionVisibility.quickParamsVisible(recordOnlyVis.spectrum, recordOnlyVis.normalControls))
        assertTrue(HeaderActionVisibility.normalControlVisible(recordOnlyVis.normalControls))
        assertTrue(
            MonitorOverlay.waterfallHostVisible(
                recordOnlyVis.waterfall,
                recordOnlyNote = recordOnly.recordOnly && true,
            ),
        )
        assertTrue(MonitorOverlay.statsWindowVisible(recordOnlyVis.footer))

        // Tuner mode hides spectrum, waterfall host and all normal controls.
        val tuner = AnalysisConfig(tunerMode = true, recordOnly = false)
        val tunerVis = TunerModeState.visibility(tuner, recording = false)
        assertFalse(HeaderActionVisibility.quickParamsVisible(tunerVis.spectrum, tunerVis.normalControls))
        assertFalse(HeaderActionVisibility.normalControlVisible(tunerVis.normalControls))
        assertFalse(MonitorOverlay.statsWindowVisible(tunerVis.footer))
        assertFalse(MonitorOverlay.waterfallHostVisible(tunerVis.waterfall, false))
    }

    @Test
    fun pauseIconVisibilityRules() {
        // Live monitoring: icon shown.
        assertTrue(
            MonitorOverlay.pauseIconVisible(
                MonitorPause.showsPauseControl(
                    tunerMode = false,
                    replaying = false,
                    recording = false,
                    liveCapturing = true,
                    paused = false,
                ),
                footer = true,
            ),
        )
        // Paused live monitoring: icon stays shown so resume is reachable.
        assertTrue(
            MonitorOverlay.pauseIconVisible(
                MonitorPause.showsPauseControl(
                    tunerMode = false,
                    replaying = false,
                    recording = false,
                    liveCapturing = false,
                    paused = true,
                ),
                footer = true,
            ),
        )
        // Tuner, recording, replay and blackout (caller-side gate) hide it.
        assertFalse(
            MonitorOverlay.pauseIconVisible(
                MonitorPause.showsPauseControl(
                    tunerMode = true,
                    replaying = false,
                    recording = false,
                    liveCapturing = true,
                    paused = false,
                ),
                footer = false,
            ),
        )
        assertFalse(
            MonitorOverlay.pauseIconVisible(
                MonitorPause.showsPauseControl(
                    tunerMode = false,
                    replaying = false,
                    recording = true,
                    liveCapturing = false,
                    paused = false,
                ),
                footer = true,
            ),
        )
        assertFalse(
            MonitorOverlay.pauseIconVisible(
                MonitorPause.showsPauseControl(
                    tunerMode = false,
                    replaying = true,
                    recording = false,
                    liveCapturing = false,
                    paused = false,
                ),
                footer = true,
            ),
        )
        // Blackout is handled in the caller; footer gate also hides it.
        assertFalse(MonitorOverlay.pauseIconVisible(showPause = true, footer = false))
    }

    @Test
    fun scrollHeightIsCappedByDpHardLimitAndHostFraction() {
        val density = 2f
        // Portrait: 300 dp cap = 600 px when host is tall enough.
        assertEquals(600, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 4000, density = density, landscape = false))
        // Landscape: 148 dp cap = 296 px.
        assertEquals(296, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 4000, density = density, landscape = true))
        // Short waterfall host: 45% of the available height wins.
        assertEquals(360, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 800, density = density, landscape = false))
        // Degenerate host never yields a negative cap.
        assertEquals(0, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 0, density = density, landscape = false))
    }
}
