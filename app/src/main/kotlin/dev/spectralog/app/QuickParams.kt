package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.WindowFunction

/**
 * Parameters and actions available from the main screen's quick-parameter
 * panel. [CLEAR_MAX_HOLD] and [BASELINE] are immediate actions; [PEAK_TRACKING]
 * and [PEAK_HARMONICS] are UI-only switches persisted in AppPrefs (they never
 * change [AnalysisConfig], analysis slots or retention); the rest map to an
 * [AnalysisConfig] field.
 */
enum class QuickParamField {
    ANALYSIS_MODE,
    FFT_SIZE,
    WINDOW,
    CQT_BINS_PER_OCTAVE,
    INTERVAL,
    WATERFALL_TIME,
    FILTER,
    KEEP_SCREEN_ON,
    CLEAR_MAX_HOLD,
    BASELINE,
    PEAK_TRACKING,
    PEAK_HARMONICS,
}

/** Reason the quick-parameter panel refuses a change, mirroring [SlotSwitchPolicy]. */
enum class QuickParamsBlock { RECORDING, REPLAYING }

data class QuickParamsAvailability(val enabled: Boolean, val block: QuickParamsBlock?)

/** What the main screen must keep or reset when a quick-parameter change is applied. */
data class QuickParamsRetention(
    /** Keep zoom/pan/frequency range (viewMap minHz/maxHz/logScale); only clamp to the new limit. */
    val keepFrequencyView: Boolean,
    /** Keep the manual display dB range (viewMap topDb/bottomDb). */
    val keepDisplayDbRange: Boolean,
    /** Keep auto-range's current displayed range instead of snapping back to 0/-120 dB. */
    val keepAutoRangeDisplayRange: Boolean,
    /** Keep waterfall rows (they are frequency-addressed, so FFT bin changes are safe). */
    val keepWaterfallHistory: Boolean,
    /** Drop auto-range statistics without changing the currently displayed range. */
    val resetAutoRangeStats: Boolean,
    /** Reset auto-range to the default range and restart its warm-up (existing mode/range semantics). */
    val resetAutoRangeRange: Boolean,
    /** Apply the existing resetRangeOnNextFrame max-frequency clamp. */
    val clampMaxFrequencyToLimit: Boolean,
    /** Clear all waterfall rows (existing analysis-mode/frequency-range invalidation). */
    val clearWaterfallHistory: Boolean,
)

enum class QuickParamsOutcome {
    NO_CHANGE,
    APPLY,
    APPLY_AND_RESTART_MONITORING,
    BLOCK_RECORDING,
    BLOCK_REPLAY,
}

data class QuickParamsDecision(
    val outcome: QuickParamsOutcome,
    val retention: QuickParamsRetention,
)

/**
 * Pure state and invalidation rules for the compact on-main-screen parameter
 * panel. The option lists mirror the Settings screen so both entry points
 * offer exactly the same values.
 *
 * Retention contract: when the frequency range and analysis mode are
 * unchanged, changing the FFT size, window or interval preserves the frequency
 * view (zoom/pan), the manual display dB range, auto-range's current displayed
 * range and the waterfall history. Only auto-range statistics are rebuilt for
 * FFT/window changes because the bins/levels they were measured from changed.
 * An analysis-mode or sample-rate change keeps the existing Settings/onResume
 * invalidation semantics (waterfall cleared, auto-range reset, max-frequency
 * clamp and capture restart).
 */
object QuickParams {
    val FFT_SIZES: List<Int> = listOf(512, 1024, 2048, 4096, 8192, 16384, 32768)

    val INTERVALS_MS: List<Int> = PerformanceThresholds.SUPPORTED_INTERVALS_MS

    val WINDOWS: List<WindowFunction> = WindowFunction.entries

    val CQT_BPO_OPTIONS: List<Int> = ConstantQ.SUPPORTED_BINS_PER_OCTAVE

    val ANALYSIS_MODES: List<AnalysisMode> = AnalysisMode.entries

    /**
     * Every row the quick-parameter dialog must create up front. Visibility is
     * decided per refresh from [visibleFields] using the current analysis mode,
     * so rows for other modes (FFT size/window vs bins per octave) can be shown
     * or hidden while the dialog stays open.
     */
    val prebuiltFields: List<QuickParamField> = QuickParamField.entries

    /**
     * Rows backed by a UI-only preference (AppPrefs) instead of an [AnalysisConfig] field.
     * They never show up in [changedFields], never alter [retention] or [decide] and are not
     * blocked by recording/replay: toggling them only refreshes the overlay, readout and marker
     * drawing, so no capture restart, history loss or configuration slot change is involved.
     */
    val uiOnlyFields: Set<QuickParamField> = setOf(
        QuickParamField.PEAK_TRACKING,
        QuickParamField.PEAK_HARMONICS,
    )

    fun availability(session: SlotSession): QuickParamsAvailability = when (session) {
        SlotSession.RECORDING -> QuickParamsAvailability(false, QuickParamsBlock.RECORDING)
        SlotSession.REPLAYING -> QuickParamsAvailability(false, QuickParamsBlock.REPLAYING)
        SlotSession.IDLE, SlotSession.MONITORING -> QuickParamsAvailability(true, null)
    }

    /**
     * Mirrors the Settings tier map and analysis-mode availability so both
     * entry points hide the same items. FFT-only rows disappear in band modes
     * and bins-per-octave only appears in Constant-Q mode.
     */
    fun visibleFields(
        mode: SettingsMode,
        analysisMode: AnalysisMode = AnalysisMode.FFT,
    ): List<QuickParamField> = QuickParamField.entries.filter { field ->
        when (field) {
            QuickParamField.ANALYSIS_MODE ->
                SettingsAvailability.isVisible(SettingsTierMap.ANALYSIS_MODE, mode, analysisMode)
            QuickParamField.FFT_SIZE ->
                SettingsAvailability.isVisible(SettingsTierMap.FFT_SIZE, mode, analysisMode)
            QuickParamField.WINDOW ->
                SettingsAvailability.isVisible(SettingsTierMap.WINDOW, mode, analysisMode)
            QuickParamField.CQT_BINS_PER_OCTAVE -> SettingsAvailability.isVisible(
                SettingsTierMap.CQT_BINS_PER_OCTAVE,
                mode,
                analysisMode,
            )
            QuickParamField.INTERVAL ->
                SettingsAvailability.isVisible(SettingsTierMap.INTERVAL, mode, analysisMode)
            QuickParamField.WATERFALL_TIME ->
                SettingsAvailability.isVisible(SettingsTierMap.WATERFALL_TIME, mode, analysisMode)
            QuickParamField.FILTER ->
                SettingsAvailability.isVisible(SettingsTierMap.FILTER, mode, analysisMode)
            QuickParamField.KEEP_SCREEN_ON ->
                SettingsAvailability.isVisible(SettingsTierMap.KEEP_SCREEN_ON, mode, analysisMode)
            // Immediate actions have no Settings tier of their own; they are
            // always available from the quick-parameter panel.
            QuickParamField.CLEAR_MAX_HOLD, QuickParamField.BASELINE -> true
            // Optional observation aids (UI-only preferences): offered in both
            // mode tiers and for every analysis mode.
            QuickParamField.PEAK_TRACKING, QuickParamField.PEAK_HARMONICS -> true
        }
    }

    fun changedFields(before: AnalysisConfig, after: AnalysisConfig): Set<QuickParamField> = buildSet {
        if (before.analysisMode != after.analysisMode) add(QuickParamField.ANALYSIS_MODE)
        if (before.fftSize != after.fftSize) add(QuickParamField.FFT_SIZE)
        if (before.window != after.window) add(QuickParamField.WINDOW)
        if (before.cqtBinsPerOctave != after.cqtBinsPerOctave) {
            add(QuickParamField.CQT_BINS_PER_OCTAVE)
        }
        if (before.intervalMs != after.intervalMs) add(QuickParamField.INTERVAL)
        if (before.waterfallTimeSeconds != after.waterfallTimeSeconds) {
            add(QuickParamField.WATERFALL_TIME)
        }
        if (before.filter != after.filter) add(QuickParamField.FILTER)
        if (before.keepScreenOn != after.keepScreenOn) add(QuickParamField.KEEP_SCREEN_ON)
    }

    fun retention(before: AnalysisConfig, after: AnalysisConfig): QuickParamsRetention {
        val modeChanged = before.analysisMode != after.analysisMode
        val frequencyRangeAffecting = before.sampleRate != after.sampleRate
        val statInputsChanged = before.fftSize != after.fftSize ||
            before.window != after.window ||
            before.cqtBinsPerOctave != after.cqtBinsPerOctave
        val filterChanged = before.filter != after.filter
        if (modeChanged || frequencyRangeAffecting) {
            // Existing Settings/onResume restart semantics for a mode or
            // frequency-range change: the waterfall can no longer be
            // interpreted, auto-range returns to its default range, and the
            // visible maximum frequency is clamped. Zoom and the manual dB
            // range were already preserved by that path.
            return QuickParamsRetention(
                keepFrequencyView = true,
                keepDisplayDbRange = true,
                keepAutoRangeDisplayRange = false,
                keepWaterfallHistory = false,
                resetAutoRangeStats = false,
                resetAutoRangeRange = true,
                clampMaxFrequencyToLimit = true,
                clearWaterfallHistory = true,
            )
        }
        return QuickParamsRetention(
            keepFrequencyView = true,
            keepDisplayDbRange = true,
            keepAutoRangeDisplayRange = true,
            keepWaterfallHistory = !filterChanged,
            resetAutoRangeStats = statInputsChanged || filterChanged,
            resetAutoRangeRange = false,
            clampMaxFrequencyToLimit = false,
            clearWaterfallHistory = filterChanged,
        )
    }

    /**
     * Retention for the Settings-return path ([MainActivity.onResume]) when the
     * only differences between the applied and reloaded configuration are the
     * FFT size, window and/or interval. Returns null when anything else changed
     * (analysis mode, sample rate, source, ...), so those callers keep the
     * existing restart invalidation semantics.
     */
    fun quickOnlyRetention(before: AnalysisConfig, after: AnalysisConfig): QuickParamsRetention? {
        val onlyQuick = before.copy(
            fftSize = after.fftSize,
            window = after.window,
            cqtBinsPerOctave = after.cqtBinsPerOctave,
            intervalMs = after.intervalMs,
            filter = after.filter,
            keepScreenOn = after.keepScreenOn,
        ) == after
        return if (onlyQuick) retention(before, after) else null
    }

    fun decide(session: SlotSession, before: AnalysisConfig, after: AnalysisConfig): QuickParamsDecision {
        if (before == after) {
            return QuickParamsDecision(QuickParamsOutcome.NO_CHANGE, retention(before, after))
        }
        val slot = SlotSwitchPolicy.decide(session, requiresRestart = before.requiresRestart(after))
        val outcome = when (slot) {
            SlotSwitchDecision.APPLY_NOW -> QuickParamsOutcome.APPLY
            SlotSwitchDecision.APPLY_AND_RESTART_MONITORING -> QuickParamsOutcome.APPLY_AND_RESTART_MONITORING
            SlotSwitchDecision.BLOCK_RECORDING -> QuickParamsOutcome.BLOCK_RECORDING
            SlotSwitchDecision.BLOCK_REPLAY -> QuickParamsOutcome.BLOCK_REPLAY
        }
        return QuickParamsDecision(outcome, retention(before, after))
    }
}
