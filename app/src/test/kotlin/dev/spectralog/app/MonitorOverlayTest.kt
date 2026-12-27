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
    fun headerTapTogglesCollapseInBothDirections() {
        assertTrue(MonitorOverlay.toggledCollapsed(collapsed = false))
        assertFalse(MonitorOverlay.toggledCollapsed(collapsed = true))
        // Toggling twice returns to the original state.
        assertFalse(MonitorOverlay.toggledCollapsed(MonitorOverlay.toggledCollapsed(false)))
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

    @Test
    fun statsWindowWidthKeepsTheBaselineAtDefaultFontScale() {
        // Same results as the previous min(320 dp, host - 16 dp) with a 160 dp floor.
        assertEquals(608, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 640, density = 2f, fontScale = 1f))
        assertEquals(640, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 720, density = 2f, fontScale = 1f))
        assertEquals(640, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1600, density = 2f, fontScale = 1f))
        assertEquals(160, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 100, density = 1f, fontScale = 1f))
        // Font scales below 100% never shrink the baseline footprint.
        assertEquals(640, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 720, density = 2f, fontScale = 0.85f))
    }

    @Test
    fun statsWindowWidthGrowsOnWideScreensAtLargeFontScale() {
        // 200% font on an 800 dp wide landscape/tablet host: 320 + 120 = 440 dp cap.
        assertEquals(880, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1600, density = 2f, fontScale = 2f))
        // 150% font: 320 + 60 = 380 dp cap.
        assertEquals(760, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1000, density = 2f, fontScale = 1.5f))
        // A 320 dp portrait panel still clamps to the host width.
        assertEquals(608, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 640, density = 2f, fontScale = 2f))
        // Never wider than the host minus the 16 dp side margin (800 - 32 = 768 px).
        assertEquals(768, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 800, density = 2f, fontScale = 2f))
    }

    @Test
    fun rowWidthRemovesTheStatusTableHorizontalPadding() {
        assertEquals(608, MonitorOverlay.rowAvailableWidthPx(windowWidthPx = 640, density = 2f))
        assertEquals(0, MonitorOverlay.rowAvailableWidthPx(windowWidthPx = 20, density = 2f))
    }

    @Test
    fun baselineRowSpecIsUnchangedOnNormalWidthAtDefaultFontScale() {
        // 320 dp phone: 304 dp window minus 16 dp table padding = 288 dp row.
        val baseline = MonitorOverlay.rowSpec(availableRowWidthPx = 576, density = 2f, fontScale = 1f)
        assertEquals(0.36f, baseline.labelWeight)
        assertEquals(0.64f, baseline.valueWeight)
        assertEquals(2, baseline.labelMaxLines)
        assertEquals(3, baseline.valueMaxLines)
        assertEquals(2, baseline.verticalPaddingDp)
        assertEquals(1f, baseline.lineSpacingMultiplier)
        // Exactly at the narrow threshold the default look is still kept.
        assertEquals(
            baseline,
            MonitorOverlay.rowSpec(availableRowWidthPx = 560, density = 2f, fontScale = 1f),
        )
        assertEquals(1f, baseline.labelWeight + baseline.valueWeight)
    }

    @Test
    fun narrowRowSpecWrapsLabelsAndValuesInsteadOfClipping() {
        // 200 dp row at default font: below the baseline width.
        val narrow = MonitorOverlay.rowSpec(availableRowWidthPx = 400, density = 2f, fontScale = 1f)
        assertEquals(0.40f, narrow.labelWeight)
        assertEquals(0.60f, narrow.valueWeight)
        assertEquals(3, narrow.labelMaxLines)
        assertEquals(5, narrow.valueMaxLines)
        assertEquals(2, narrow.verticalPaddingDp)
        assertEquals(1f, narrow.lineSpacingMultiplier)
        assertEquals(1f, narrow.labelWeight + narrow.valueWeight)
    }

    @Test
    fun mediumFontScaleAddsLinesWithoutMovingTheDefaultWeightsMuch() {
        val medium = MonitorOverlay.rowSpec(availableRowWidthPx = 576, density = 2f, fontScale = 1.2f)
        assertEquals(0.40f, medium.labelWeight)
        assertEquals(0.60f, medium.valueWeight)
        assertEquals(3, medium.labelMaxLines)
        assertEquals(5, medium.valueMaxLines)
        assertEquals(2, medium.verticalPaddingDp)
        assertEquals(1.08f, medium.lineSpacingMultiplier)
    }

    @Test
    fun largeFontScaleAllowsWrappingAndSpacingAt320dp() {
        // 320 dp wide host at 200% font: 304 dp window, 288 dp row.
        val window = MonitorOverlay.statsWindowWidthPx(hostWidthPx = 640, density = 2f, fontScale = 2f)
        val rowWidth = MonitorOverlay.rowAvailableWidthPx(window, density = 2f)
        val large = MonitorOverlay.rowSpec(availableRowWidthPx = rowWidth, density = 2f, fontScale = 2f)
        assertEquals(0.40f, large.labelWeight)
        assertEquals(0.60f, large.valueWeight)
        assertEquals(5, large.labelMaxLines)
        assertEquals(10, large.valueMaxLines)
        assertEquals(3, large.verticalPaddingDp)
        assertEquals(1.15f, large.lineSpacingMultiplier)
        assertTrue(large.labelMaxLines > 2)
        assertTrue(large.valueMaxLines > 3)
        assertEquals(1f, large.labelWeight + large.valueWeight)
        // Large font always wins over the narrow/default split.
        assertEquals(large, MonitorOverlay.rowSpec(availableRowWidthPx = 400, density = 2f, fontScale = 2f))
    }
}
