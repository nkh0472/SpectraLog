package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.WindowFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM coverage for TODO UX-5 quick-parameter state and the
 * retention/invalidation contract:
 *  - FFT size, window and interval changes keep the frequency view (zoom/pan),
 *    the manual dB range, auto-range's current displayed range and waterfall
 *    history.
 *  - Analysis-mode and sample-rate changes keep the existing invalidation
 *    semantics (waterfall cleared, auto-range reset, max-frequency clamp).
 *  - Recording and replay always block the change before it is persisted.
 */
class QuickParamsTest {
    private val base = AnalysisConfig()

    private fun assertKeepsViewAndHistory(retention: QuickParamsRetention) {
        assertTrue("frequency view must be kept", retention.keepFrequencyView)
        assertTrue("manual dB range must be kept", retention.keepDisplayDbRange)
        assertTrue("auto-range display must be kept", retention.keepAutoRangeDisplayRange)
        assertTrue("waterfall history must be kept", retention.keepWaterfallHistory)
        assertFalse("waterfall history must not be cleared", retention.clearWaterfallHistory)
        assertFalse("auto-range must not reset to default", retention.resetAutoRangeRange)
        assertFalse("max frequency must not be clamped by a reset", retention.clampMaxFrequencyToLimit)
    }

    @Test
    fun availabilityBlocksRecordingAndReplayOnly() {
        val recording = QuickParams.availability(SlotSession.RECORDING)
        assertFalse(recording.enabled)
        assertEquals(QuickParamsBlock.RECORDING, recording.block)

        val replaying = QuickParams.availability(SlotSession.REPLAYING)
        assertFalse(replaying.enabled)
        assertEquals(QuickParamsBlock.REPLAYING, replaying.block)

        val idle = QuickParams.availability(SlotSession.IDLE)
        assertTrue(idle.enabled)
        assertNull(idle.block)

        val monitoring = QuickParams.availability(SlotSession.MONITORING)
        assertTrue(monitoring.enabled)
        assertNull(monitoring.block)
    }

    @Test
    fun visibleFieldsFollowSettingsTierMap() {
        val simple = listOf(
            QuickParamField.ANALYSIS_MODE,
            QuickParamField.FFT_SIZE,
            QuickParamField.WINDOW,
            QuickParamField.INTERVAL,
            QuickParamField.WATERFALL_TIME,
            QuickParamField.KEEP_SCREEN_ON,
            QuickParamField.CLEAR_MAX_HOLD,
            QuickParamField.BASELINE,
            QuickParamField.PEAK_TRACKING,
            QuickParamField.PEAK_HARMONICS,
        )
        val professional = listOf(
            QuickParamField.ANALYSIS_MODE,
            QuickParamField.FFT_SIZE,
            QuickParamField.WINDOW,
            QuickParamField.INTERVAL,
            QuickParamField.WATERFALL_TIME,
            QuickParamField.FILTER,
            QuickParamField.KEEP_SCREEN_ON,
            QuickParamField.CLEAR_MAX_HOLD,
            QuickParamField.BASELINE,
            QuickParamField.PEAK_TRACKING,
            QuickParamField.PEAK_HARMONICS,
        )
        assertEquals(simple, QuickParams.visibleFields(SettingsMode.SIMPLE))
        assertEquals(professional, QuickParams.visibleFields(SettingsMode.PROFESSIONAL))
        assertTrue(SettingsTierMap.isVisible(SettingsTierMap.ANALYSIS_MODE, SettingsMode.SIMPLE))
        assertTrue(SettingsTierMap.isVisible(SettingsTierMap.FFT_SIZE, SettingsMode.SIMPLE))
        assertTrue(SettingsTierMap.isVisible(SettingsTierMap.WINDOW, SettingsMode.SIMPLE))
        assertTrue(SettingsTierMap.isVisible(SettingsTierMap.INTERVAL, SettingsMode.SIMPLE))
        assertTrue(SettingsTierMap.isVisible(SettingsTierMap.WATERFALL_TIME, SettingsMode.SIMPLE))
    }

    @Test
    fun optionListsMatchSettings() {
        assertEquals(listOf(512, 1024, 2048, 4096, 8192, 16384, 32768), QuickParams.FFT_SIZES)
        assertEquals(PerformanceThresholds.SUPPORTED_INTERVALS_MS, QuickParams.INTERVALS_MS)
        assertEquals(WindowFunction.entries, QuickParams.WINDOWS)
        assertEquals(AnalysisMode.entries, QuickParams.ANALYSIS_MODES)
        assertTrue(QuickParams.FFT_SIZES.contains(base.fftSize))
        assertTrue(QuickParams.INTERVALS_MS.contains(base.intervalMs))
    }

    @Test
    fun visibleFieldsFollowAnalysisModeAvailability() {
        val bandSimple = listOf(
            QuickParamField.ANALYSIS_MODE,
            QuickParamField.INTERVAL,
            QuickParamField.WATERFALL_TIME,
            QuickParamField.KEEP_SCREEN_ON,
            QuickParamField.CLEAR_MAX_HOLD,
            QuickParamField.BASELINE,
            QuickParamField.PEAK_TRACKING,
            QuickParamField.PEAK_HARMONICS,
        )
        val bandProfessional = listOf(
            QuickParamField.ANALYSIS_MODE,
            QuickParamField.INTERVAL,
            QuickParamField.WATERFALL_TIME,
            QuickParamField.FILTER,
            QuickParamField.KEEP_SCREEN_ON,
            QuickParamField.CLEAR_MAX_HOLD,
            QuickParamField.BASELINE,
            QuickParamField.PEAK_TRACKING,
            QuickParamField.PEAK_HARMONICS,
        )
        // FFT-only rows disappear in band modes; bins per octave is CQT-only
        // and ADVANCED, so it is hidden in Simple mode even for CQT.
        assertEquals(
            bandSimple,
            QuickParams.visibleFields(SettingsMode.SIMPLE, AnalysisMode.THIRD_OCTAVE),
        )
        assertEquals(
            bandProfessional,
            QuickParams.visibleFields(SettingsMode.PROFESSIONAL, AnalysisMode.THIRD_OCTAVE),
        )
        assertEquals(
            bandSimple,
            QuickParams.visibleFields(SettingsMode.SIMPLE, AnalysisMode.CQT),
        )
        val cqtProfessional = QuickParams.visibleFields(SettingsMode.PROFESSIONAL, AnalysisMode.CQT)
        assertTrue(cqtProfessional.contains(QuickParamField.CQT_BINS_PER_OCTAVE))
        assertFalse(cqtProfessional.contains(QuickParamField.FFT_SIZE))
        assertFalse(cqtProfessional.contains(QuickParamField.WINDOW))
        // CQT-only rows are absent from FFT mode at every tier.
        assertFalse(
            QuickParams.visibleFields(SettingsMode.PROFESSIONAL, AnalysisMode.FFT)
                .contains(QuickParamField.CQT_BINS_PER_OCTAVE),
        )
        // The default analysis mode keeps the existing FFT panel.
        assertEquals(
            QuickParams.visibleFields(SettingsMode.PROFESSIONAL, AnalysisMode.FFT),
            QuickParams.visibleFields(SettingsMode.PROFESSIONAL),
        )
        // The options mirror the Settings screen and include the current value.
        assertEquals(listOf(12, 24, 48), QuickParams.CQT_BPO_OPTIONS)
        assertTrue(QuickParams.CQT_BPO_OPTIONS.contains(base.cqtBinsPerOctave))
    }

    @Test
    fun dialogRowsArePrebuiltForEveryAnalysisMode() {
        val prebuilt = QuickParams.prebuiltFields.toSet()
        assertEquals(QuickParamField.entries.toSet(), prebuilt)
        for (mode in SettingsMode.entries) {
            for (analysis in AnalysisMode.entries) {
                val visible = QuickParams.visibleFields(mode, analysis)
                assertTrue(
                    "every visible field needs a prebuilt row for $mode/$analysis",
                    prebuilt.containsAll(visible),
                )
            }
        }
    }

    @Test
    fun switchingAnalysisModeTogglesFftAndCqtRows() {
        val fft = QuickParams.visibleFields(SettingsMode.PROFESSIONAL, AnalysisMode.FFT).toSet()
        val cqt = QuickParams.visibleFields(SettingsMode.PROFESSIONAL, AnalysisMode.CQT).toSet()
        // FFT-only rows are prebuilt but hidden in CQT; bins per octave is
        // prebuilt but hidden in FFT. Switching modes inside the open dialog
        // therefore only needs to flip visibility.
        assertTrue(QuickParamField.FFT_SIZE in fft)
        assertTrue(QuickParamField.WINDOW in fft)
        assertFalse(QuickParamField.CQT_BINS_PER_OCTAVE in fft)
        assertFalse(QuickParamField.FFT_SIZE in cqt)
        assertFalse(QuickParamField.WINDOW in cqt)
        assertTrue(QuickParamField.CQT_BINS_PER_OCTAVE in cqt)
    }

    @Test
    fun noChangeIsNoOp() {
        val decision = QuickParams.decide(SlotSession.MONITORING, base, base.copy())
        assertEquals(QuickParamsOutcome.NO_CHANGE, decision.outcome)
        assertKeepsViewAndHistory(decision.retention)
        assertFalse(decision.retention.resetAutoRangeStats)
    }

    @Test
    fun peakTrackingFieldsAreUiOnlyAndAlwaysVisible() {
        assertEquals(
            setOf(QuickParamField.PEAK_TRACKING, QuickParamField.PEAK_HARMONICS),
            QuickParams.uiOnlyFields,
        )
        for (mode in SettingsMode.entries) {
            for (analysis in AnalysisMode.entries) {
                val visible = QuickParams.visibleFields(mode, analysis)
                for (field in QuickParams.uiOnlyFields) {
                    assertTrue("$field must be visible in $mode/$analysis", field in visible)
                }
            }
        }
        // They live outside AnalysisConfig: no config fields change, no retention
        // change is requested and recording/replay never block them.
        assertEquals(emptySet<QuickParamField>(), QuickParams.changedFields(base, base.copy()))
        // A non quick-only config change is not covered by quickOnlyRetention; the UI-only
        // fields never enter that candidate at all.
        assertNull(
            QuickParams.quickOnlyRetention(
                base,
                base.copy(waterfallTimeSeconds = base.waterfallTimeSeconds + 1),
            ),
        )
        for (session in SlotSession.entries) {
            val decision = QuickParams.decide(session, base, base.copy())
            assertEquals(QuickParamsOutcome.NO_CHANGE, decision.outcome)
            assertKeepsViewAndHistory(decision.retention)
        }
    }

    @Test
    fun changedFieldsDetectsEachField() {
        assertEquals(emptySet<QuickParamField>(), QuickParams.changedFields(base, base.copy()))
        assertEquals(
            setOf(QuickParamField.FFT_SIZE),
            QuickParams.changedFields(base, base.copy(fftSize = 8192)),
        )
        assertEquals(
            setOf(QuickParamField.WINDOW),
            QuickParams.changedFields(base, base.copy(window = WindowFunction.BLACKMAN_HARRIS)),
        )
        assertEquals(
            setOf(QuickParamField.INTERVAL),
            QuickParams.changedFields(base, base.copy(intervalMs = 50)),
        )
        assertEquals(
            setOf(QuickParamField.ANALYSIS_MODE),
            QuickParams.changedFields(base, base.copy(analysisMode = AnalysisMode.THIRD_OCTAVE)),
        )
        assertEquals(
            setOf(QuickParamField.WATERFALL_TIME),
            QuickParams.changedFields(base, base.copy(waterfallTimeSeconds = 120)),
        )
        assertEquals(
            setOf(QuickParamField.FFT_SIZE, QuickParamField.WINDOW, QuickParamField.INTERVAL),
            QuickParams.changedFields(
                base,
                base.copy(
                    fftSize = 1024,
                    window = WindowFunction.HAMMING,
                    intervalMs = 100,
                ),
            ),
        )
        assertEquals(
            setOf(QuickParamField.CQT_BINS_PER_OCTAVE),
            QuickParams.changedFields(base, base.copy(cqtBinsPerOctave = 48)),
        )
    }

    @Test
    fun fftSizeChangeRetainsViewRangeAutoRangeAndWaterfall() {
        val updated = base.copy(fftSize = 8192)
        val decision = QuickParams.decide(SlotSession.MONITORING, base, updated)
        assertEquals(QuickParamsOutcome.APPLY_AND_RESTART_MONITORING, decision.outcome)
        assertKeepsViewAndHistory(decision.retention)
        // Auto-range statistics are rebuilt from the new bins, but the current
        // displayed range is not reset to 0/-120 dB.
        assertTrue(decision.retention.resetAutoRangeStats)
    }

    @Test
    fun windowChangeRetainsViewRangeAutoRangeAndWaterfall() {
        val updated = base.copy(window = WindowFunction.FLAT_TOP)
        val decision = QuickParams.decide(SlotSession.MONITORING, base, updated)
        assertEquals(QuickParamsOutcome.APPLY_AND_RESTART_MONITORING, decision.outcome)
        assertKeepsViewAndHistory(decision.retention)
        assertTrue(decision.retention.resetAutoRangeStats)
    }

    @Test
    fun intervalChangeRetainsEverythingIncludingAutoRangeStats() {
        val updated = base.copy(intervalMs = 100)
        val decision = QuickParams.decide(SlotSession.MONITORING, base, updated)
        assertEquals(QuickParamsOutcome.APPLY_AND_RESTART_MONITORING, decision.outcome)
        assertKeepsViewAndHistory(decision.retention)
        // Interval does not change the dB meaning of frames, so auto-range
        // statistics stay valid.
        assertFalse(decision.retention.resetAutoRangeStats)
    }

    @Test
    fun cqtBinsPerOctaveChangeRebuildsAutoRangeStats() {
        val before = base.copy(analysisMode = AnalysisMode.CQT)
        val updated = before.copy(cqtBinsPerOctave = 48)
        val decision = QuickParams.decide(SlotSession.MONITORING, before, updated)
        assertEquals(QuickParamsOutcome.APPLY_AND_RESTART_MONITORING, decision.outcome)
        assertTrue(decision.retention.keepFrequencyView)
        assertTrue(decision.retention.keepDisplayDbRange)
        assertTrue(decision.retention.keepAutoRangeDisplayRange)
        assertTrue(decision.retention.keepWaterfallHistory)
        assertTrue(decision.retention.resetAutoRangeStats)
        assertFalse(decision.retention.clearWaterfallHistory)
        assertFalse(decision.retention.resetAutoRangeRange)
        assertFalse(decision.retention.clampMaxFrequencyToLimit)
    }

    @Test
    fun combinedFftWindowIntervalChangeKeepsHistory() {
        val updated = base.copy(
            fftSize = 16384,
            window = WindowFunction.HAMMING,
            intervalMs = 50,
        )
        val decision = QuickParams.decide(SlotSession.MONITORING, base, updated)
        assertEquals(QuickParamsOutcome.APPLY_AND_RESTART_MONITORING, decision.outcome)
        assertKeepsViewAndHistory(decision.retention)
        assertTrue(decision.retention.resetAutoRangeStats)
    }

    @Test
    fun analysisModeChangeUsesExistingInvalidation() {
        val updated = base.copy(analysisMode = AnalysisMode.THIRD_OCTAVE)
        val decision = QuickParams.decide(SlotSession.MONITORING, base, updated)
        assertEquals(QuickParamsOutcome.APPLY_AND_RESTART_MONITORING, decision.outcome)
        val retention = decision.retention
        assertTrue("zoom/pan is still preserved by the restart path", retention.keepFrequencyView)
        assertTrue("manual dB range is still preserved", retention.keepDisplayDbRange)
        assertFalse(retention.keepAutoRangeDisplayRange)
        assertFalse(retention.keepWaterfallHistory)
        assertTrue(retention.resetAutoRangeRange)
        assertFalse(retention.resetAutoRangeStats)
        assertTrue(retention.clampMaxFrequencyToLimit)
        assertTrue(retention.clearWaterfallHistory)
    }

    @Test
    fun sampleRateChangeUsesExistingInvalidation() {
        val updated = base.copy(sampleRate = 96_000)
        val decision = QuickParams.decide(SlotSession.MONITORING, base, updated)
        val retention = decision.retention
        assertFalse(retention.keepWaterfallHistory)
        assertTrue(retention.resetAutoRangeRange)
        assertTrue(retention.clampMaxFrequencyToLimit)
        assertTrue(retention.clearWaterfallHistory)
        assertFalse(retention.resetAutoRangeStats)
    }

    @Test
    fun recordingBlocksEveryQuickParamChange() {
        val changes = listOf(
            base.copy(analysisMode = AnalysisMode.CQT),
            base.copy(fftSize = 2048),
            base.copy(window = WindowFunction.BLACKMAN),
            base.copy(intervalMs = 10),
            base.copy(waterfallTimeSeconds = 120),
        )
        for (updated in changes) {
            val decision = QuickParams.decide(SlotSession.RECORDING, base, updated)
            assertEquals(QuickParamsOutcome.BLOCK_RECORDING, decision.outcome)
        }
    }

    @Test
    fun replayBlocksEveryQuickParamChange() {
        val changes = listOf(
            base.copy(analysisMode = AnalysisMode.CQT),
            base.copy(fftSize = 2048),
            base.copy(window = WindowFunction.BLACKMAN),
            base.copy(intervalMs = 10),
            base.copy(waterfallTimeSeconds = 120),
        )
        for (updated in changes) {
            val decision = QuickParams.decide(SlotSession.REPLAYING, base, updated)
            assertEquals(QuickParamsOutcome.BLOCK_REPLAY, decision.outcome)
        }
    }

    @Test
    fun idleChangeAppliesImmediately() {
        val updated = base.copy(window = WindowFunction.WELCH)
        val decision = QuickParams.decide(SlotSession.IDLE, base, updated)
        assertEquals(QuickParamsOutcome.APPLY, decision.outcome)
        assertKeepsViewAndHistory(decision.retention)
    }

    @Test
    fun waterfallTimeChangeKeepsWaterfallAndDoesNotRestartMonitoring() {
        val updated = base.copy(waterfallTimeSeconds = 120)
        val decision = QuickParams.decide(SlotSession.MONITORING, base, updated)
        assertEquals(QuickParamsOutcome.APPLY, decision.outcome)
        assertKeepsViewAndHistory(decision.retention)
        assertFalse(decision.retention.resetAutoRangeStats)
        assertFalse(decision.retention.resetAutoRangeRange)
        assertFalse(decision.retention.clampMaxFrequencyToLimit)
        // The waterfall time is not a restart-requiring analysis parameter.
        assertFalse(base.requiresRestart(updated))
    }

    @Test
    fun waterfallTimeChangeIsAllowedWhenIdleAndSurvivesClampedRange() {
        val longer = base.copy(waterfallTimeSeconds = 3600)
        assertEquals(
            QuickParamsOutcome.APPLY,
            QuickParams.decide(SlotSession.IDLE, base, longer).outcome,
        )
        val shorter = base.copy(waterfallTimeSeconds = 5)
        val decision = QuickParams.decide(SlotSession.MONITORING, base, shorter)
        assertTrue(decision.retention.keepWaterfallHistory)
        assertFalse(decision.retention.clearWaterfallHistory)
    }

    @Test
    fun quickOnlyRetentionCoversOnlyFftWindowAndIntervalChanges() {
        assertNull(QuickParams.quickOnlyRetention(base, base.copy(analysisMode = AnalysisMode.CQT)))
        assertNull(QuickParams.quickOnlyRetention(base, base.copy(sampleRate = 96_000)))
        assertNull(QuickParams.quickOnlyRetention(base, base.copy(fftSize = 2048, source = 7)))

        val fft = QuickParams.quickOnlyRetention(base, base.copy(fftSize = 2048))
        assertTrue(fft != null)
        if (fft != null) {
            assertTrue(fft.keepFrequencyView)
            assertTrue(fft.keepDisplayDbRange)
            assertTrue(fft.keepAutoRangeDisplayRange)
            assertTrue(fft.keepWaterfallHistory)
            assertTrue(fft.resetAutoRangeStats)
            assertFalse(fft.clearWaterfallHistory)
            assertFalse(fft.resetAutoRangeRange)
        }

        val window = QuickParams.quickOnlyRetention(base, base.copy(window = WindowFunction.HAMMING))
        assertTrue(window != null)
        if (window != null) {
            assertTrue(window.resetAutoRangeStats)
            assertFalse(window.clearWaterfallHistory)
        }

        val cqtBpo = QuickParams.quickOnlyRetention(base, base.copy(cqtBinsPerOctave = 48))
        assertTrue(cqtBpo != null)
        if (cqtBpo != null) {
            assertTrue(cqtBpo.resetAutoRangeStats)
            assertTrue(cqtBpo.keepWaterfallHistory)
            assertFalse(cqtBpo.clearWaterfallHistory)
        }

        val interval = QuickParams.quickOnlyRetention(base, base.copy(intervalMs = 50))
        assertTrue(interval != null)
        if (interval != null) {
            assertTrue(interval.keepWaterfallHistory)
            assertFalse(interval.resetAutoRangeStats)
            assertFalse(interval.clearWaterfallHistory)
            assertFalse(interval.resetAutoRangeRange)
        }

        val combined = QuickParams.quickOnlyRetention(
            base,
            base.copy(fftSize = 16384, window = WindowFunction.FLAT_TOP, intervalMs = 100),
        )
        assertTrue(combined != null)
        if (combined != null) {
            assertTrue(combined.keepWaterfallHistory)
            assertTrue(combined.resetAutoRangeStats)
        }
    }

    @Test
    fun slotSessionMapsStateCombinations() {
        assertEquals(SlotSession.IDLE, SlotSwitchPolicy.session(false, false, false))
        assertEquals(SlotSession.MONITORING, SlotSwitchPolicy.session(true, false, false))
        assertEquals(SlotSession.RECORDING, SlotSwitchPolicy.session(true, true, false))
        assertEquals(SlotSession.REPLAYING, SlotSwitchPolicy.session(false, false, true))
        // Replay takes priority over any lingering capture flag.
        assertEquals(SlotSession.REPLAYING, SlotSwitchPolicy.session(true, true, true))
    }
}
