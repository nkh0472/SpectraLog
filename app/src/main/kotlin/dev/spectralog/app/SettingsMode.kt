package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SpectrumAveraging

/** How much of the Settings screen is shown. Persisted outside [AnalysisConfig]. */
enum class SettingsMode { SIMPLE, PROFESSIONAL }

/**
 * Tier of a Settings control: BASIC controls stay available in Simple mode,
 * ADVANCED controls are shown only in Professional mode.
 */
enum class SettingsTier { BASIC, ADVANCED }

/**
 * Pure tier catalog for the Settings screen, keyed by stable setting ids that
 * mirror the pref_* label strings. Display settings are always BASIC so Simple
 * mode keeps every display control available.
 */
object SettingsTierMap {
    const val LANGUAGE = "language"
    const val THEME = "theme"
    const val SLOTS = "slots"

    const val SOURCE = "source"
    const val INPUT_DEVICE = "input_device"
    const val INPUT_CHANNEL = "input_channel"
    const val SAMPLE_RATE = "sample_rate"
    const val TEST_SIGNAL = "test_signal"

    const val ANALYSIS_MODE = "analysis_mode"
    const val CQT_BINS_PER_OCTAVE = "cqt_bins_per_octave"
    const val CQT_A4_REFERENCE = "cqt_a4_reference"
    const val FFT_SIZE = "fft_size"
    const val WINDOW = "window"
    const val INTERVAL = "interval"
    const val SUBTRACT_DC = "subtract_dc"
    const val FILTER = "filter"
    const val SPECTRUM_AVERAGING = "spectrum_averaging"
    const val AVERAGE_FRAMES = "average_frames"
    const val AVERAGE_TAU = "average_tau"
    const val BASELINE = "baseline"

    const val LOG_SCALE = "log_scale"
    const val AUTO_RANGE = "auto_range"
    const val MAX_HOLD = "max_hold"
    const val MAX_HOLD_DECAY = "max_hold_decay"
    const val MAX_HOLD_DECAY_RATE = "max_hold_decay_rate"
    const val SMOOTH_CURVE = "smooth_curve"
    const val SHOW_PEAKS = "show_peaks"
    const val SHOW_HARMONICS = "show_harmonics"
    const val SHOW_LOUDNESS = "show_loudness"
    const val LOUDNESS_METHOD = "loudness_method"
    const val SHOW_WEIGHTING = "show_weighting"
    const val WEIGHTING = "weighting"
    const val SHOW_SPL_OFFSET = "show_spl_offset"
    const val SPL_OFFSET_DB = "spl_offset_db"
    const val MIC_CORRECTION = "mic_correction"
    const val PEAK_COUNT = "peak_count"
    const val SNAP_TO_PEAK = "snap_to_peak"
    const val SHOW_SCOPE = "show_scope"
    const val SHOW_TUNER = "show_tuner"
    const val TUNER_READOUT_CONFIDENCE = "tuner_readout_confidence"
    const val WATERFALL_TIME = "waterfall_time"
    const val WATERFALL_GUIDES = "waterfall_guides"
    const val COLORMAP = "colormap"
    const val KEEP_SCREEN_ON = "keep_screen_on"

    const val SAVE_CAPTURE = "save_capture"
    const val SAVE_STATS = "save_stats"
    const val TRIGGERED_RECORDING = "triggered_recording"
    const val TRIGGER_THRESHOLD = "trigger_threshold"
    const val TRIGGER_PRE_ROLL = "trigger_pre_roll"
    const val TRIGGER_POST_ROLL = "trigger_post_roll"
    const val SEGMENT_DURATION = "segment_duration"
    const val SEGMENT_SIZE = "segment_size"
    const val SEGMENT_RETENTION = "segment_retention"
    const val EXTENDED_STATS = "extended_stats"
    const val RECORD_ONLY = "record_only"
    const val CODEC = "codec"
    const val CACHE_FILES = "cache_files"

    const val BENCHMARK = "benchmark"
    const val CAPABILITY_CHECK = "capability_check"
    const val LIVE_CHECK = "live_check"

    private val TIERS: Map<String, SettingsTier> = mapOf(
        LANGUAGE to SettingsTier.BASIC,
        THEME to SettingsTier.BASIC,
        SLOTS to SettingsTier.BASIC,
        SOURCE to SettingsTier.ADVANCED,
        INPUT_DEVICE to SettingsTier.ADVANCED,
        INPUT_CHANNEL to SettingsTier.ADVANCED,
        SAMPLE_RATE to SettingsTier.ADVANCED,
        TEST_SIGNAL to SettingsTier.ADVANCED,
        ANALYSIS_MODE to SettingsTier.BASIC,
        CQT_BINS_PER_OCTAVE to SettingsTier.ADVANCED,
        CQT_A4_REFERENCE to SettingsTier.ADVANCED,
        FFT_SIZE to SettingsTier.BASIC,
        WINDOW to SettingsTier.BASIC,
        INTERVAL to SettingsTier.BASIC,
        SUBTRACT_DC to SettingsTier.ADVANCED,
        FILTER to SettingsTier.ADVANCED,
        SPECTRUM_AVERAGING to SettingsTier.ADVANCED,
        AVERAGE_FRAMES to SettingsTier.ADVANCED,
        AVERAGE_TAU to SettingsTier.ADVANCED,
        BASELINE to SettingsTier.ADVANCED,
        LOG_SCALE to SettingsTier.BASIC,
        AUTO_RANGE to SettingsTier.BASIC,
        MAX_HOLD to SettingsTier.BASIC,
        MAX_HOLD_DECAY to SettingsTier.BASIC,
        MAX_HOLD_DECAY_RATE to SettingsTier.BASIC,
        SMOOTH_CURVE to SettingsTier.BASIC,
        SHOW_PEAKS to SettingsTier.BASIC,
        SHOW_HARMONICS to SettingsTier.BASIC,
        SHOW_LOUDNESS to SettingsTier.BASIC,
        LOUDNESS_METHOD to SettingsTier.BASIC,
        SHOW_WEIGHTING to SettingsTier.BASIC,
        WEIGHTING to SettingsTier.BASIC,
        SHOW_SPL_OFFSET to SettingsTier.BASIC,
        SPL_OFFSET_DB to SettingsTier.BASIC,
        MIC_CORRECTION to SettingsTier.BASIC,
        PEAK_COUNT to SettingsTier.BASIC,
        SNAP_TO_PEAK to SettingsTier.BASIC,
        SHOW_SCOPE to SettingsTier.BASIC,
        SHOW_TUNER to SettingsTier.BASIC,
        TUNER_READOUT_CONFIDENCE to SettingsTier.BASIC,
        WATERFALL_TIME to SettingsTier.BASIC,
        WATERFALL_GUIDES to SettingsTier.BASIC,
        COLORMAP to SettingsTier.BASIC,
        KEEP_SCREEN_ON to SettingsTier.BASIC,
        SAVE_CAPTURE to SettingsTier.BASIC,
        SAVE_STATS to SettingsTier.BASIC,
        TRIGGERED_RECORDING to SettingsTier.ADVANCED,
        TRIGGER_THRESHOLD to SettingsTier.ADVANCED,
        TRIGGER_PRE_ROLL to SettingsTier.ADVANCED,
        TRIGGER_POST_ROLL to SettingsTier.ADVANCED,
        SEGMENT_DURATION to SettingsTier.ADVANCED,
        SEGMENT_SIZE to SettingsTier.ADVANCED,
        SEGMENT_RETENTION to SettingsTier.ADVANCED,
        EXTENDED_STATS to SettingsTier.BASIC,
        RECORD_ONLY to SettingsTier.ADVANCED,
        CODEC to SettingsTier.ADVANCED,
        CACHE_FILES to SettingsTier.ADVANCED,
        BENCHMARK to SettingsTier.ADVANCED,
        CAPABILITY_CHECK to SettingsTier.ADVANCED,
        LIVE_CHECK to SettingsTier.ADVANCED,
    )

    /** All setting ids that carry a tier. */
    val ids: Set<String> get() = TIERS.keys

    fun tierOf(id: String): SettingsTier =
        TIERS[id] ?: throw IllegalArgumentException("Unknown settings id: $id")

    /** True when [id] is available in [mode]. Professional mode shows every tier. */
    fun isVisible(id: String, mode: SettingsMode): Boolean =
        mode == SettingsMode.PROFESSIONAL || tierOf(id) == SettingsTier.BASIC

    /**
     * The custom filter editor only applies to the [FilterPreset.CUSTOM] design.
     * System presets stay read-only, and Simple mode keeps the filter hidden.
     */
    fun canEditCustomFilter(filter: FilterPreset, mode: SettingsMode): Boolean =
        filter == FilterPreset.CUSTOM && isVisible(FILTER, mode)

    /** Ids available in [mode], in catalog order. */
    fun visibleIds(mode: SettingsMode): Set<String> =
        ids.filterTo(LinkedHashSet()) { isVisible(it, mode) }
}

/**
 * Analysis-mode dependent row availability on top of the Settings tiers.
 *
 * FFT-only controls (size, window and DC subtraction) do not apply to band
 * modes, and Constant-Q bins-per-octave only applies to Constant-Q mode.
 */
object SettingsAvailability {
    fun appliesToMode(id: String, analysisMode: AnalysisMode): Boolean = when (id) {
        SettingsTierMap.FFT_SIZE,
        SettingsTierMap.WINDOW,
        SettingsTierMap.SUBTRACT_DC -> analysisMode == AnalysisMode.FFT
        SettingsTierMap.CQT_BINS_PER_OCTAVE -> analysisMode == AnalysisMode.CQT
        SettingsTierMap.CQT_A4_REFERENCE -> analysisMode == AnalysisMode.CQT
        else -> true
    }

    fun isVisible(
        id: String,
        settingsMode: SettingsMode,
        analysisMode: AnalysisMode,
    ): Boolean = SettingsTierMap.isVisible(id, settingsMode) &&
        appliesToMode(id, analysisMode)
}

/**
 * Enable/disable dependencies between controls. Values stay persisted when a
 * control is disabled; only its editability follows these rules.
 */
object SettingsRules {
    fun maxHoldDecayEnabled(config: AnalysisConfig): Boolean = config.maxHold

    fun maxHoldDecayRateEnabled(config: AnalysisConfig): Boolean =
        config.maxHold && config.maxHoldDecay

    fun spectraAverageFramesEnabled(config: AnalysisConfig): Boolean =
        config.spectrumAveraging == SpectrumAveraging.POWER_AVERAGE

    fun spectraAverageTauEnabled(config: AnalysisConfig): Boolean =
        config.spectrumAveraging == SpectrumAveraging.EXPONENTIAL
}

/**
 * Layout decisions for Settings rows that can be derived without Android views.
 */
object SettingsLayout {
    /** Narrowest comfortable column for a paired switch label at 100 % font scale. */
    const val MIN_PAIR_COLUMN_DP = 150f

    /**
     * Paired switches (harmonics/waterfall guides) stay side by side when each
     * label gets enough width at the current font scale. Narrow screens and
     * large fonts stack the two rows instead of breaking words mid-label.
     *
     * The 44 dp budget accounts for the 14 dp list padding on both sides and
     * the 8 dp gap after each column; see SettingsActivity.togglePair.
     */
    fun togglePairStacks(screenWidthPx: Int, density: Float, fontScale: Float): Boolean {
        if (screenWidthPx <= 0 || density <= 0f) return true
        val columnDp = (screenWidthPx / density - 44f) / 2f
        return columnDp < MIN_PAIR_COLUMN_DP * fontScale.coerceAtLeast(1f)
    }
}
