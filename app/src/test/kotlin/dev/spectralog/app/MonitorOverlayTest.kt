package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the floating statistics window and header gating helpers. */
class MonitorOverlayTest {
    @Test
    fun statsWindowDefaultsToCollapsedAndRestoresSavedState() {
        assertTrue(MonitorOverlay.restoreCollapsed(null))
        assertFalse(MonitorOverlay.restoreCollapsed(false))
        assertTrue(MonitorOverlay.restoreCollapsed(true))
    }

    @Test
    fun startPrefersInstanceStateThenPersistedThenCollapsedDefault() {
        // Fresh install: no instance state and no persisted record.
        assertTrue(MonitorOverlay.restoredCollapsed(instanceState = null, persisted = null))
        // The persisted last-exit state is used when there is no instance state.
        assertTrue(MonitorOverlay.restoredCollapsed(instanceState = null, persisted = true))
        assertFalse(MonitorOverlay.restoredCollapsed(instanceState = null, persisted = false))
        // Instance state (rotation / process recreation) is the freshest.
        assertFalse(MonitorOverlay.restoredCollapsed(instanceState = false, persisted = true))
        assertTrue(MonitorOverlay.restoredCollapsed(instanceState = true, persisted = false))
    }

    @Test
    fun toggleRoundTripsThroughPersistenceAndRestores() {
        // First run has no record, so the window starts as the compact icon.
        var persisted: Boolean? = null
        var collapsed = MonitorOverlay.restoredCollapsed(instanceState = null, persisted = persisted)
        assertTrue(collapsed)
        // Expanding immediately persists the new state for the next launch.
        collapsed = MonitorOverlay.toggledCollapsed(collapsed)
        persisted = collapsed
        assertFalse(collapsed)
        assertFalse(
            "next launch follows the saved expanded state",
            MonitorOverlay.restoredCollapsed(instanceState = null, persisted = persisted),
        )
        // Collapsing again persists as well and restores the compact icon.
        collapsed = MonitorOverlay.toggledCollapsed(collapsed)
        persisted = collapsed
        assertTrue(collapsed)
        assertTrue(MonitorOverlay.restoredCollapsed(instanceState = null, persisted = persisted))
    }

    @Test
    fun headerTapTogglesCollapseInBothDirections() {
        assertTrue(MonitorOverlay.toggledCollapsed(collapsed = false))
        assertFalse(MonitorOverlay.toggledCollapsed(collapsed = true))
        // Toggling twice returns to the original state.
        assertFalse(MonitorOverlay.toggledCollapsed(MonitorOverlay.toggledCollapsed(false)))
    }

    @Test
    fun collapsingHidesRowsPauseIconAndAdvancedControls() {
        assertTrue(MonitorOverlay.rowsVisible(collapsed = false))
        assertFalse(MonitorOverlay.rowsVisible(collapsed = true))
        assertTrue(MonitorOverlay.advancedControlsVisible(collapsed = false))
        assertFalse(MonitorOverlay.advancedControlsVisible(collapsed = true))
        // Expanded keeps the existing pause icon gating.
        assertTrue(MonitorOverlay.pauseIconVisible(showPause = true, footer = true))
        assertFalse(MonitorOverlay.pauseIconVisible(showPause = false, footer = true))
        // Collapsed shows only the single expand button, never the pause icon.
        assertFalse(MonitorOverlay.pauseIconVisible(showPause = true, footer = true, collapsed = true))
        assertFalse(MonitorOverlay.pauseIconVisible(showPause = true, footer = false, collapsed = false))
    }

    @Test
    fun collapsedPanelHasCompactGeometryAndMoreTransparentBackground() {
        assertEquals(96, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1600, density = 2f, fontScale = 1f, collapsed = true))
        assertEquals(96, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 640, density = 2f, fontScale = 2f, collapsed = true))
        assertEquals(MonitorOverlay.EXPANDED_BACKGROUND_ALPHA, MonitorOverlay.statsBackgroundAlpha(collapsed = false))
        assertEquals(MonitorOverlay.COLLAPSED_BACKGROUND_ALPHA, MonitorOverlay.statsBackgroundAlpha(collapsed = true))
        assertTrue(MonitorOverlay.statsBackgroundAlpha(collapsed = true) < MonitorOverlay.statsBackgroundAlpha(collapsed = false))
        assertEquals(8f, MonitorOverlay.statsCornerRadiusDp(collapsed = false))
        assertEquals(24f, MonitorOverlay.statsCornerRadiusDp(collapsed = true))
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
        // Landscape: 240 dp cap = 480 px.
        assertEquals(480, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 4000, density = density, landscape = true))
        // Portrait: 45% of the available height wins on a short host.
        assertEquals(360, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 800, density = density, landscape = false))
        // Degenerate host never yields a negative cap.
        assertEquals(0, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 0, density = density, landscape = false))
    }

    @Test
    fun landscape1080PxHeightNoLongerClipsTheDefaultRows() {
        // 2400x1080 landscape device at 420 dpi (2.625x): the helper's input
        // is the full host height in this unit case, so the 240 dp cap wins.
        val height = MonitorOverlay.maxScrollHeightPx(availableHeightPx = 1080, density = 2.625f, landscape = true)
        assertEquals(630, height)
        assertTrue(height > 148f * 2.625f)
        assertTrue(height >= 180f * 2.625f)
        // A taller host keeps the 240 dp hard cap.
        assertEquals(630, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 2000, density = 2.625f, landscape = true))
        // Portrait keeps its own cap at the same height.
        assertEquals(486, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 1080, density = 2.625f, landscape = false))
        // A short landscape host (the real view receives only the space left
        // after the 48 dp header) uses all of that space so the default rows
        // fit; the 45% share must not be applied a second time.
        assertEquals(480, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 600, density = 2f, landscape = true))
        assertEquals(300, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 300, density = 2f, landscape = true))
        assertEquals(405, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 900, density = 2f, landscape = false))
    }

    @Test
    fun statsWindowWidthKeepsTheBaselineAtDefaultFontScale() {
        // New baseline is min(260 dp, host - 16 dp) with a 160 dp floor.
        assertEquals(520, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 640, density = 2f, fontScale = 1f))
        assertEquals(520, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 720, density = 2f, fontScale = 1f))
        assertEquals(520, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1600, density = 2f, fontScale = 1f))
        assertEquals(160, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 100, density = 1f, fontScale = 1f))
        // Font scales below 100% never shrink the baseline footprint.
        assertEquals(520, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 720, density = 2f, fontScale = 0.85f))
    }

    @Test
    fun statsWindowWidthGrowsOnWideScreensAtLargeFontScale() {
        // 200% font on an 800 dp wide landscape/tablet host: 260 + 120 = 380 dp cap.
        assertEquals(760, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1600, density = 2f, fontScale = 2f))
        // 150% font: 260 + 60 = 320 dp cap.
        assertEquals(640, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1000, density = 2f, fontScale = 1.5f))
        // A 200% portrait panel clamps to the host width (304 dp).
        assertEquals(608, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 640, density = 2f, fontScale = 2f))
        // Never wider than the host minus the 16 dp side margin (800 - 32 = 768 px).
        assertEquals(760, MonitorOverlay.statsWindowWidthPx(hostWidthPx = 800, density = 2f, fontScale = 2f))
    }

    @Test
    fun rowWidthRemovesTheStatusTableHorizontalPadding() {
        assertEquals(608, MonitorOverlay.rowAvailableWidthPx(windowWidthPx = 640, density = 2f))
        assertEquals(0, MonitorOverlay.rowAvailableWidthPx(windowWidthPx = 20, density = 2f))
    }

    @Test
    fun baselineRowSpecIsUnchangedOnNormalWidthAtDefaultFontScale() {
        // 288 dp row (e.g. a 304 dp window minus 16 dp table padding).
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

    @Test
    fun narrowHostIsDetectedFromTheHostWidth() {
        // 420 dp freeform window and a 360 dp phone portrait are narrow hosts.
        assertTrue(MonitorOverlay.isNarrowHost(hostWidthPx = 840, density = 2f))
        assertTrue(MonitorOverlay.isNarrowHost(hostWidthPx = 720, density = 2f))
        // A tablet portrait (711 dp) and a landscape phone (960 dp) are not.
        assertFalse(MonitorOverlay.isNarrowHost(hostWidthPx = 1600, density = 2.25f))
        assertFalse(MonitorOverlay.isNarrowHost(hostWidthPx = 1920, density = 2f))
        // Exactly at the threshold the wide baseline still applies.
        assertFalse(MonitorOverlay.isNarrowHost(hostWidthPx = 960, density = 2f))
        assertFalse(MonitorOverlay.isNarrowHost(hostWidthPx = 0, density = 2f))
        assertFalse(MonitorOverlay.isNarrowHost(hostWidthPx = 840, density = 0f))
    }

    @Test
    fun narrowHostRowsUseMostOfTheHostHeightInsteadOfFortyFivePercent() {
        // 420x747 dp freeform: the waterfall host is about 173 dp tall, leaving
        // about 117 dp (234 px at 2x) for the rows after the header and the
        // 8 dp bottom margin: 105 dp vs the old 52 dp (three rows).
        assertEquals(210, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 234, density = 2f, landscape = false, narrowHost = true))
        assertEquals(105, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 234, density = 2f, landscape = false))
        // The 300 dp portrait cap still applies on a taller narrow host.
        assertEquals(600, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 800, density = 2f, landscape = false, narrowHost = true))
        // Landscape already used the full height and ignores the narrow flag.
        assertEquals(
            MonitorOverlay.maxScrollHeightPx(availableHeightPx = 400, density = 2f, landscape = true),
            MonitorOverlay.maxScrollHeightPx(availableHeightPx = 400, density = 2f, landscape = true, narrowHost = true),
        )
        assertEquals(0, MonitorOverlay.maxScrollHeightPx(availableHeightPx = 0, density = 2f, landscape = false, narrowHost = true))
    }

    @Test
    fun narrowHostRowsGetCompactVerticalPaddingButKeepLargeFontScales() {
        val compact = MonitorOverlay.rowSpec(
            availableRowWidthPx = 488,
            density = 2f,
            fontScale = 1f,
            narrowHost = true,
        )
        assertEquals(0.40f, compact.labelWeight)
        assertEquals(0.60f, compact.valueWeight)
        assertEquals(3, compact.labelMaxLines)
        assertEquals(5, compact.valueMaxLines)
        assertEquals(1, compact.verticalPaddingDp)
        assertEquals(1f, compact.lineSpacingMultiplier)
        // The wide baseline keeps its 2 dp padding.
        assertEquals(
            2,
            MonitorOverlay.rowSpec(availableRowWidthPx = 488, density = 2f, fontScale = 1f)
                .verticalPaddingDp,
        )
        // Large fonts keep their extra line spacing and padding on a narrow host.
        val large = MonitorOverlay.rowSpec(
            availableRowWidthPx = 488,
            density = 2f,
            fontScale = 2f,
            narrowHost = true,
        )
        assertEquals(3, large.verticalPaddingDp)
        assertEquals(1.15f, large.lineSpacingMultiplier)
    }

    @Test
    fun rememberedCustomWidthIsClampedToTheDragFloorAndCeiling() {
        // 420 dp freeform host at 2x density: the drag resize clamps to
        // 160 dp .. host - 16 dp, and the window must use the same bounds.
        assertEquals(320, MonitorOverlay.minStatsWidthPx(density = 2f))
        assertEquals(808, MonitorOverlay.maxStatsWidthPx(hostWidthPx = 840, density = 2f))
        // A narrower width (e.g. 172 dp = 344 px dragged on this host) is kept.
        assertEquals(
            344,
            MonitorOverlay.statsWindowWidthPx(
                hostWidthPx = 840,
                density = 2f,
                fontScale = 1f,
                customWidthPx = 344,
            ),
        )
        // Below the 160 dp floor it clamps up to the floor, never to the 260 dp
        // adaptive default.
        assertEquals(
            320,
            MonitorOverlay.statsWindowWidthPx(840, 2f, 1f, customWidthPx = 200),
        )
        // Above host - 16 dp it clamps to the same ceiling the drag uses.
        assertEquals(
            808,
            MonitorOverlay.statsWindowWidthPx(840, 2f, 1f, customWidthPx = 2000),
        )
        assertEquals(
            808,
            MonitorOverlay.statsWindowWidthPx(840, 2f, 1f, customWidthPx = 808),
        )
    }

    @Test
    fun adaptiveWidthIsOnlyTheDefaultWithoutACustomWidth() {
        // The 420 dp narrow host keeps the 260 dp adaptive default when the
        // window has never been dragged.
        assertEquals(
            520,
            MonitorOverlay.statsWindowWidthPx(hostWidthPx = 840, density = 2f, fontScale = 1f),
        )
        // Collapsing shrinks to the 48 dp expand button (96 px) and expanding
        // again returns the remembered 172 dp width (344 px), not the default.
        assertEquals(
            96,
            MonitorOverlay.statsWindowWidthPx(840, 2f, 1f, collapsed = true, customWidthPx = 344),
        )
        assertEquals(
            344,
            MonitorOverlay.statsWindowWidthPx(840, 2f, 1f, collapsed = false, customWidthPx = 344),
        )
        // Large font growth still applies when there is no custom width.
        assertEquals(
            760,
            MonitorOverlay.statsWindowWidthPx(hostWidthPx = 1600, density = 2f, fontScale = 2f),
        )
    }
}
