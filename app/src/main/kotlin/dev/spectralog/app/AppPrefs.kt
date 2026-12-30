package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.media.MediaRecorder
import android.os.Environment
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.FilterChain
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgFormat
import java.io.File

enum class LoudnessMethod { LUFS, RMS }

data class AnalysisConfig(
    val sampleRate: Int = 48000,
    val fftSize: Int = 4096,
    val window: WindowFunction = WindowFunction.VON_HANN,
    val analysisMode: AnalysisMode = AnalysisMode.FFT,
    /** Constant-Q bins per octave; lower values trade resolution for fewer bands. */
    val cqtBinsPerOctave: Int = ConstantQ.BINS_PER_OCTAVE,
    /** A4 reference (Hz) for Constant-Q note-name axis labels; display-only. */
    val cqtA4ReferenceHz: Int = 440,
    val intervalMs: Int = 25,
    val source: Int = MediaRecorder.AudioSource.DEFAULT,
    val subtractDc: Boolean = true,
    val filter: FilterPreset = FilterPreset.NONE,
    /** Editable single-biquad design used when [filter] is [FilterPreset.CUSTOM]. */
    val customFilterType: BiquadFilter.Type = BiquadFilter.Type.LOW_PASS,
    val customFilterFrequencyHz: Float = BiquadSpec.DEFAULT_FREQUENCY_HZ,
    val customFilterQ: Float = BiquadSpec.DEFAULT_Q,
    val useTestSignal: Boolean = false,
    val logScale: Boolean = true,
    val maxHold: Boolean = true,
    val maxHoldDecay: Boolean = false,
    val maxHoldDecayDbPerSec: Float = 6f,
    val showPeaks: Boolean = true,
    val showHarmonics: Boolean = false,
    val snapToPeak: Boolean = true,
    val showLoudness: Boolean = false,
    val loudnessMethod: LoudnessMethod = LoudnessMethod.LUFS,
    val showWeighting: Boolean = false,
    val weighting: AcousticWeighting = AcousticWeighting.A,
    val showSplOffset: Boolean = false,
    val splOffsetDb: Float = 0f,
    val maxPeaks: Int = 6,
    val autoRange: Boolean = true,
    val waterfallFraction: Float = 0.45f,
    val waterfallTimeSeconds: Int = 30,
    val showWaterfallGuides: Boolean = false,
    val colormap: Int = Colormap.ROSEUS,
    val showScope: Boolean = false,
    val showTuner: Boolean = false,
    /** Dedicated tuner-only mode: simplified UI and lightweight pitch analysis. Independent of [showTuner]. */
    val tunerMode: Boolean = false,
    /**
     * When true, the spectrum tuner readout ([showTuner]) computes and shows
     * pitch confidence. Off by default to avoid the spectral confidence work
     * outside tuner mode; tuner mode always computes confidence for its needle
     * and clarity readout.
     */
    val tunerReadoutConfidence: Boolean = false,
    val scopeTimePerDivMs: Float = 2f,
    val scopeRange: ScopeRange = ScopeRange.AUTO,
    val scopeTriggerLevel: Float = 0f,
    val scopeTriggerRising: Boolean = true,
    val scopeCursors: Boolean = false,
    val codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_DEFLATE,
    val keepScreenOn: Boolean = true,
    val cacheFileLimit: Int = 1,
    val recordOnly: Boolean = false,
    val saveCapture: Boolean = true,
    val saveStats: Boolean = true,
    val triggeredRecording: Boolean = false,
    val triggerThresholdDbfs: Float = -30f,
    val triggerPreRollSeconds: Int = 5,
    val triggerPostRollSeconds: Int = 5,
    val segmentDurationSeconds: Int = 0,
    val segmentMaxMegabytes: Int = 0,
    val segmentRetentionCount: Int = 0,
    val extendedStats: Boolean = false,
    val micCorrectionEnabled: Boolean = false,
    val micCorrectionCsv: String? = null,
    val micCorrectionName: String? = null,
    val smoothCurve: Boolean = true,
    val spectrumAveraging: SpectrumAveraging = SpectrumAveraging.NONE,
    val spectrumAverageFrames: Int = 8,
    val spectrumAverageTauMs: Int = 500,
    /** Logical input channel; stereo selections request left/right deinterleaving into mono. */
    val inputChannel: InputChannel = InputChannel.MONO,
    /** Preferred `AudioDeviceInfo` id for capture, or 0 for the system default route. */
    val inputDeviceId: Int = InputSelection.SYSTEM_DEFAULT_ID,
    /** Last known label for [inputDeviceId]; empty when no explicit route was chosen. */
    val inputDeviceName: String = "",
) {
    companion object {
        const val CQT_A4_REFERENCE_MIN_HZ = 400
        const val CQT_A4_REFERENCE_MAX_HZ = 480
        const val CQT_A4_REFERENCE_DEFAULT_HZ = 440
    }

    /** Custom biquad design clamped to the editable range for this config. */
    fun customFilterSpec(): BiquadSpec =
        BiquadSpec(customFilterType, customFilterFrequencyHz, customFilterQ).sanitized(sampleRate)

    /**
     * Builds the analysis filter chain for [sampleRate] (which for replay is
     * the source file's rate). System presets are unchanged; CUSTOM sanitises
     * its design for the actual rate so a stored value can never crash a
     * worker with an out-of-Nyquist cutoff.
     */
    fun createFilter(sampleRate: Int): FilterChain =
        filter.create(
            sampleRate,
            if (filter == FilterPreset.CUSTOM) {
                BiquadSpec(customFilterType, customFilterFrequencyHz, customFilterQ)
                    .sanitized(sampleRate)
            } else {
                null
            },
        )

    /**
     * Value stored in capture metadata/comparison for the filter: the preset
     * name for system presets, or a canonical description of the custom design
     * so a changed type/cutoff/Q is detected as a different filter.
     */
    fun filterMetadataValue(sampleRate: Int = this.sampleRate): String {
        if (filter != FilterPreset.CUSTOM) return filter.name
        val spec = BiquadSpec(customFilterType, customFilterFrequencyHz, customFilterQ)
            .sanitized(sampleRate)
        return "CUSTOM:${spec.type.name}:${spec.frequencyHz}:${spec.q}"
    }

    /**
     * Audio/FFT/recording settings require a new worker. Display-only settings
     * (palette, waterfall geometry, scope, harmonics, max hold, axis style) can
     * be applied live without splitting a long capture.
     */
    fun requiresRestart(other: AnalysisConfig): Boolean =
        sampleRate != other.sampleRate ||
            fftSize != other.fftSize ||
            window != other.window ||
            analysisMode != other.analysisMode ||
            cqtBinsPerOctave != other.cqtBinsPerOctave ||
            intervalMs != other.intervalMs ||
            source != other.source ||
            inputChannel != other.inputChannel ||
            inputDeviceId != other.inputDeviceId ||
            subtractDc != other.subtractDc ||
            filter != other.filter ||
            (filter == FilterPreset.CUSTOM &&
                (customFilterType != other.customFilterType ||
                    customFilterFrequencyHz != other.customFilterFrequencyHz ||
                    customFilterQ != other.customFilterQ)) ||
            useTestSignal != other.useTestSignal ||
            codec != other.codec ||
            recordOnly != other.recordOnly ||
            spectrumAveraging != other.spectrumAveraging ||
            spectrumAverageFrames != other.spectrumAverageFrames ||
            spectrumAverageTauMs != other.spectrumAverageTauMs ||
            triggeredRecording != other.triggeredRecording ||
            triggerThresholdDbfs != other.triggerThresholdDbfs ||
            triggerPreRollSeconds != other.triggerPreRollSeconds ||
            triggerPostRollSeconds != other.triggerPostRollSeconds ||
            segmentDurationSeconds != other.segmentDurationSeconds ||
            segmentMaxMegabytes != other.segmentMaxMegabytes ||
            segmentRetentionCount != other.segmentRetentionCount ||
            micCorrectionEnabled != other.micCorrectionEnabled ||
            micCorrectionCsv != other.micCorrectionCsv ||
            tunerMode != other.tunerMode
}

/**
 * Display defaults and their one-time upgrade migration.
 *
 * [AnalysisConfig.snapToPeak] and [AnalysisConfig.smoothCurve] default to true
 * for fresh installs. Existing installs persisted the old `false` value under
 * those keys, so on first load a marker flag forces both on exactly once. Once
 * the marker is stored, later manual changes are never overwritten.
 */
object DisplayDefaults {
    const val KEY_SNAP_TO_PEAK = "snapToPeak"
    const val KEY_SMOOTH_CURVE = "smoothCurve"
    const val KEY_V2_APPLIED = "displayDefaultsV2Applied"

    /** Preference entries to write when the migration has not run yet, else null. */
    fun pendingEdits(applied: Boolean): Map<String, Boolean>? =
        if (applied) {
            null
        } else {
            mapOf(
                KEY_SNAP_TO_PEAK to true,
                KEY_SMOOTH_CURVE to true,
                KEY_V2_APPLIED to true,
            )
        }
}

object AppPrefs {
    private const val FILE = "analysis_prefs"
    private const val KEY_GESTURE_GUIDE_SEEN = "gestureGuideSeen"
    private const val KEY_CAPABILITY_CHECK_SEEN = "capabilityCheckSeen"
    private const val KEY_ONBOARDING_SEEN = "onboardingSeen"
    private const val KEY_UNAVAILABLE_SOURCES = "unavailableSources"
    private const val KEY_UNAVAILABLE_INPUT_DEVICES = "unavailableInputDevices"
    private const val KEY_TUNER_INSTRUMENT = "tunerInstrument"
    private const val KEY_TUNER_VIOLIN_STRING = "tunerViolinString"
    private const val KEY_TUNER_PRESET = "tunerPreset"
    private const val KEY_TUNER_TARGET = "tunerTarget"
    private const val KEY_APP_LANGUAGE = "appLanguage"
    private const val KEY_APP_THEME = "appTheme"
    private const val KEY_SETTINGS_MODE = "settingsMode"
    private const val KEY_SHOW_ADVANCED_STATS = "showAdvancedStats"
    private const val KEY_PEAK_TRACKING = "peakTrackingEnabled"
    private const val KEY_PEAK_HARMONICS = "peakHarmonicsEnabled"
    private const val KEY_STATS_WINDOW_WIDTH_DP = "statsWindowWidthDp"
    private const val KEY_STATS_WINDOW_HEIGHT_DP = "statsWindowHeightDp"
    private const val KEY_STATS_WINDOW_COLLAPSED = "statsWindowCollapsed"
    private const val KEY_SIGNAL_WINDOW_WIDTH_DP = "signalWindowWidthDp"
    private const val KEY_SIGNAL_WINDOW_HEIGHT_DP = "signalWindowHeightDp"
    private const val KEY_MAX_FRAME_RATE_HZ = "maxFrameRateHz"

    fun capturesDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
        return File(base, "captures").apply { mkdirs() }
    }

    /** Selectable microphone sources, best audio quality first. */
    val sourceOptions: List<Int> = listOf(
        MediaRecorder.AudioSource.UNPROCESSED,
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.DEFAULT,
        MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.CAMCORDER,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
    )

    /** Maps a persisted Android source integer to a known preset, or UNKNOWN. */
    fun sourcePreset(source: Int): AudioSourcePreset = when (source) {
        MediaRecorder.AudioSource.UNPROCESSED -> AudioSourcePreset.UNPROCESSED
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> AudioSourcePreset.VOICE_RECOGNITION
        MediaRecorder.AudioSource.DEFAULT -> AudioSourcePreset.DEFAULT
        MediaRecorder.AudioSource.MIC -> AudioSourcePreset.MIC
        MediaRecorder.AudioSource.CAMCORDER -> AudioSourcePreset.CAMCORDER
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> AudioSourcePreset.VOICE_COMMUNICATION
        else -> AudioSourcePreset.UNKNOWN
    }

    fun sourceLabel(context: Context, source: Int): String = when (source) {
        MediaRecorder.AudioSource.UNPROCESSED -> context.getString(R.string.source_unprocessed)
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> context.getString(R.string.source_voice_recognition)
        MediaRecorder.AudioSource.MIC -> context.getString(R.string.source_microphone)
        MediaRecorder.AudioSource.CAMCORDER -> context.getString(R.string.source_camcorder)
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> context.getString(R.string.source_voice_communication)
        else -> context.getString(R.string.source_default)
    }

    /** Label for an initialized source preset, including an unknown persisted value. */
    fun sourceLabel(context: Context, preset: AudioSourcePreset): String = when (preset) {
        AudioSourcePreset.UNPROCESSED -> context.getString(R.string.source_unprocessed)
        AudioSourcePreset.VOICE_RECOGNITION -> context.getString(R.string.source_voice_recognition)
        AudioSourcePreset.MIC -> context.getString(R.string.source_microphone)
        AudioSourcePreset.CAMCORDER -> context.getString(R.string.source_camcorder)
        AudioSourcePreset.VOICE_COMMUNICATION -> context.getString(R.string.source_voice_communication)
        AudioSourcePreset.DEFAULT -> context.getString(R.string.source_default)
        AudioSourcePreset.UNKNOWN -> context.getString(R.string.source_unknown)
    }

    /**
     * Preferred input route from config, or null for the system default.
     * [fallbackLabel] is used when the persisted label is blank (for example a
     * slot created before the device was named).
     */
    fun inputRoute(cfg: AnalysisConfig, fallbackLabel: String): InputRoute? =
        cfg.inputDeviceId.takeIf { it > InputSelection.SYSTEM_DEFAULT_ID }?.let { id ->
            InputRoute(id, cfg.inputDeviceName.ifBlank { fallbackLabel })
        }

    /** Number of decoded replay files kept in the system-managed app cache. */
    val cacheFileOptions: List<Int> = listOf(1, 2, 4, 8)

    fun load(context: Context): AnalysisConfig {
        val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        DisplayDefaults.pendingEdits(p.getBoolean(DisplayDefaults.KEY_V2_APPLIED, false))
            ?.let { edits ->
                val editor = p.edit()
                for ((key, value) in edits) editor.putBoolean(key, value)
                editor.apply()
            }
        val defaults = AnalysisConfig()
        val codec = runCatching {
            SplgFormat.Codec.valueOf(p.getString("codec", defaults.codec.name)!!)
        }.getOrDefault(defaults.codec)
        val window = runCatching {
            WindowFunction.valueOf(p.getString("window", defaults.window.name)!!)
        }.getOrDefault(defaults.window)
        val analysisMode = runCatching {
            AnalysisMode.valueOf(p.getString("analysisMode", defaults.analysisMode.name)!!)
        }.getOrDefault(defaults.analysisMode)
        val filter = runCatching {
            FilterPreset.valueOf(p.getString("filter", defaults.filter.name)!!)
        }.getOrDefault(defaults.filter)
        val customFilterType = runCatching {
            BiquadFilter.Type.valueOf(
                p.getString("customFilterType", defaults.customFilterType.name)!!,
            )
        }.getOrDefault(defaults.customFilterType)
        val storedCustomSpec = BiquadSpec(
            customFilterType,
            p.getFloat("customFilterFrequencyHz", defaults.customFilterFrequencyHz),
            p.getFloat("customFilterQ", defaults.customFilterQ),
        )
        val sampleRate = p.getInt("sampleRate", defaults.sampleRate)
        val customFilter = storedCustomSpec.sanitized(sampleRate)
        val loudnessMethod = runCatching {
            LoudnessMethod.valueOf(p.getString("loudnessMethod", defaults.loudnessMethod.name)!!)
        }.getOrDefault(defaults.loudnessMethod)
        val weighting = runCatching {
            AcousticWeighting.valueOf(p.getString("weighting", defaults.weighting.name)!!)
        }.getOrDefault(defaults.weighting)
        val spectrumAveraging = runCatching {
            SpectrumAveraging.valueOf(
                p.getString("spectrumAveraging", defaults.spectrumAveraging.name)!!,
            )
        }.getOrDefault(defaults.spectrumAveraging)
        val scopeRange = runCatching {
            ScopeRange.valueOf(p.getString("scopeRange", defaults.scopeRange.name)!!)
        }.getOrDefault(defaults.scopeRange)
        val input = InputSelection.fromPersisted(
            channelName = p.getString("inputChannel", defaults.inputChannel.name),
            deviceId = p.getInt("inputDeviceId", defaults.inputDeviceId),
            deviceName = p.getString("inputDeviceName", defaults.inputDeviceName),
        )
        val defaultColormap = defaultColormap(context)
        return AnalysisConfig(
            sampleRate = sampleRate,
            fftSize = p.getInt("fftSize", defaults.fftSize),
            window = window,
            analysisMode = analysisMode,
            cqtBinsPerOctave = p.getInt("cqtBinsPerOctave", defaults.cqtBinsPerOctave),
            cqtA4ReferenceHz = p.getInt("cqtA4ReferenceHz", defaults.cqtA4ReferenceHz),
            intervalMs = p.getInt("intervalMs", defaults.intervalMs),
            source = p.getInt("source", defaults.source),
            inputChannel = input.channel,
            inputDeviceId = input.deviceId,
            inputDeviceName = input.deviceName,
            subtractDc = p.getBoolean("subtractDc", defaults.subtractDc),
            filter = filter,
            customFilterType = customFilter.type,
            customFilterFrequencyHz = customFilter.frequencyHz,
            customFilterQ = customFilter.q,
            useTestSignal = p.getBoolean("useTestSignal", defaults.useTestSignal),
            logScale = p.getBoolean("logScale", defaults.logScale),
            maxHold = p.getBoolean("maxHold", defaults.maxHold),
            maxHoldDecay = p.getBoolean("maxHoldDecay", defaults.maxHoldDecay),
            maxHoldDecayDbPerSec = p.getFloat(
                "maxHoldDecayDbPerSec",
                defaults.maxHoldDecayDbPerSec,
            ),
            showPeaks = p.getBoolean("showPeaks", defaults.showPeaks),
            showHarmonics = p.getBoolean("showHarmonics", defaults.showHarmonics),
            snapToPeak = p.getBoolean(DisplayDefaults.KEY_SNAP_TO_PEAK, defaults.snapToPeak),
            showLoudness = p.getBoolean("showLoudness", defaults.showLoudness),
            loudnessMethod = loudnessMethod,
            showWeighting = p.getBoolean("showWeighting", defaults.showWeighting),
            weighting = weighting,
            showSplOffset = p.getBoolean("showSplOffset", defaults.showSplOffset),
            splOffsetDb = p.getFloat("splOffsetDb", defaults.splOffsetDb),
            maxPeaks = p.getInt("maxPeaks", defaults.maxPeaks),
            autoRange = p.getBoolean("autoRange", defaults.autoRange),
            waterfallFraction = p.getFloat("waterfallFraction", defaults.waterfallFraction),
            waterfallTimeSeconds = p.getInt("waterfallTimeSeconds", defaults.waterfallTimeSeconds),
            showWaterfallGuides = p.getBoolean(
                "showWaterfallGuides",
                defaults.showWaterfallGuides,
            ),
            colormap = p.getInt("colormap", defaultColormap),
            showScope = p.getBoolean("showScope", defaults.showScope),
            showTuner = p.getBoolean("showTuner", defaults.showTuner),
            tunerMode = p.getBoolean("tunerMode", defaults.tunerMode),
            tunerReadoutConfidence = p.getBoolean(
                "tunerReadoutConfidence",
                defaults.tunerReadoutConfidence,
            ),
            scopeTimePerDivMs = p.getFloat("scopeTimePerDivMs", defaults.scopeTimePerDivMs),
            scopeRange = scopeRange,
            scopeTriggerLevel = p.getFloat("scopeTriggerLevel", defaults.scopeTriggerLevel),
            scopeTriggerRising = p.getBoolean("scopeTriggerRising", defaults.scopeTriggerRising),
            scopeCursors = p.getBoolean("scopeCursors", defaults.scopeCursors),
            codec = codec,
            keepScreenOn = p.getBoolean("keepScreenOn", defaults.keepScreenOn),
            cacheFileLimit = p.getInt("cacheFileLimit", defaults.cacheFileLimit),
            recordOnly = p.getBoolean("recordOnly", defaults.recordOnly),
            saveCapture = p.getBoolean("saveCapture", defaults.saveCapture),
            saveStats = p.getBoolean("saveStats", defaults.saveStats),
            triggeredRecording = p.getBoolean("triggeredRecording", defaults.triggeredRecording),
            triggerThresholdDbfs = p.getFloat("triggerThresholdDbfs", defaults.triggerThresholdDbfs),
            triggerPreRollSeconds = p.getInt("triggerPreRollSeconds", defaults.triggerPreRollSeconds),
            triggerPostRollSeconds = p.getInt("triggerPostRollSeconds", defaults.triggerPostRollSeconds),
            segmentDurationSeconds = p.getInt(
                "segmentDurationSeconds",
                defaults.segmentDurationSeconds,
            ),
            segmentMaxMegabytes = p.getInt("segmentMaxMegabytes", defaults.segmentMaxMegabytes),
            segmentRetentionCount = p.getInt(
                "segmentRetentionCount",
                defaults.segmentRetentionCount,
            ),
            extendedStats = p.getBoolean("extendedStats", defaults.extendedStats),
            micCorrectionEnabled = p.getBoolean("micCorrectionEnabled", defaults.micCorrectionEnabled),
            micCorrectionCsv = p.getString("micCorrectionCsv", defaults.micCorrectionCsv),
            micCorrectionName = p.getString("micCorrectionName", defaults.micCorrectionName),
            smoothCurve = p.getBoolean(DisplayDefaults.KEY_SMOOTH_CURVE, defaults.smoothCurve),
            spectrumAveraging = spectrumAveraging,
            spectrumAverageFrames = p.getInt(
                "spectrumAverageFrames",
                defaults.spectrumAverageFrames,
            ),
            spectrumAverageTauMs = p.getInt("spectrumAverageTauMs", defaults.spectrumAverageTauMs),
        ).let { cfg ->
            cfg.copy(
                sampleRate = cfg.sampleRate.coerceIn(8000, 192000),
                source = AudioSourceAvailability.effectiveSource(
                    configured = cfg.source,
                    all = sourceOptions,
                    unavailable = unavailableSources(context),
                ),
                fftSize = cfg.fftSize.coerceIn(256, 32768),
                cqtBinsPerOctave = if (cfg.cqtBinsPerOctave in ConstantQ.SUPPORTED_BINS_PER_OCTAVE) {
                    cfg.cqtBinsPerOctave
                } else {
                    defaults.cqtBinsPerOctave
                },
                cqtA4ReferenceHz = cfg.cqtA4ReferenceHz.coerceIn(
                    AnalysisConfig.CQT_A4_REFERENCE_MIN_HZ,
                    AnalysisConfig.CQT_A4_REFERENCE_MAX_HZ,
                ),
                intervalMs = cfg.intervalMs.coerceIn(10, 500),
                maxPeaks = cfg.maxPeaks.coerceIn(0, 12),
                waterfallFraction = cfg.waterfallFraction.coerceIn(0.2f, 0.7f),
                waterfallTimeSeconds = cfg.waterfallTimeSeconds.coerceIn(5, 3600),
                colormap = if (cfg.colormap in Colormap.all) cfg.colormap else defaultColormap,
                cacheFileLimit = if (cfg.cacheFileLimit in cacheFileOptions) cfg.cacheFileLimit else 1,
                scopeTimePerDivMs = cfg.scopeTimePerDivMs.coerceIn(0.2f, 10f),
                scopeTriggerLevel = cfg.scopeTriggerLevel.coerceIn(-1f, 1f),
                splOffsetDb = if (cfg.splOffsetDb.isFinite()) {
                    cfg.splOffsetDb.coerceIn(-200f, 200f)
                } else {
                    0f
                },
                maxHoldDecayDbPerSec = if (cfg.maxHoldDecayDbPerSec.isFinite()) {
                    cfg.maxHoldDecayDbPerSec.coerceIn(0.1f, 120f)
                } else {
                    defaults.maxHoldDecayDbPerSec
                },
                spectrumAverageFrames = cfg.spectrumAverageFrames.coerceIn(2, 32),
                spectrumAverageTauMs = cfg.spectrumAverageTauMs.coerceIn(50, 10000),
                triggerThresholdDbfs = if (cfg.triggerThresholdDbfs.isFinite()) {
                    cfg.triggerThresholdDbfs.coerceIn(-120f, 0f)
                } else {
                    -30f
                },
                triggerPreRollSeconds = cfg.triggerPreRollSeconds.coerceIn(0, 60),
                triggerPostRollSeconds = cfg.triggerPostRollSeconds.coerceIn(0, 60),
                segmentDurationSeconds = cfg.segmentDurationSeconds.coerceIn(0, 86_400),
                segmentMaxMegabytes = cfg.segmentMaxMegabytes.coerceIn(0, 65_535),
                segmentRetentionCount = cfg.segmentRetentionCount.coerceIn(0, 10_000),
            )
        }
    }

    fun save(context: Context, cfg: AnalysisConfig) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt("sampleRate", cfg.sampleRate)
            .putInt("fftSize", cfg.fftSize)
            .putString("window", cfg.window.name)
            .putString("analysisMode", cfg.analysisMode.name)
            .putInt("cqtBinsPerOctave", cfg.cqtBinsPerOctave)
            .putInt("cqtA4ReferenceHz", cfg.cqtA4ReferenceHz)
            .putInt("intervalMs", cfg.intervalMs)
            .putInt("source", cfg.source)
            .putString("inputChannel", cfg.inputChannel.name)
            .putInt("inputDeviceId", cfg.inputDeviceId)
            .putString("inputDeviceName", cfg.inputDeviceName)
            .putBoolean("subtractDc", cfg.subtractDc)
            .putString("filter", cfg.filter.name)
            .putString(
                "customFilterType",
                cfg.customFilterSpec().type.name,
            )
            .putFloat("customFilterFrequencyHz", cfg.customFilterSpec().frequencyHz)
            .putFloat("customFilterQ", cfg.customFilterSpec().q)
            .putBoolean("useTestSignal", cfg.useTestSignal)
            .putBoolean("logScale", cfg.logScale)
            .putBoolean("maxHold", cfg.maxHold)
            .putBoolean("maxHoldDecay", cfg.maxHoldDecay)
            .putFloat("maxHoldDecayDbPerSec", cfg.maxHoldDecayDbPerSec)
            .putBoolean("showPeaks", cfg.showPeaks)
            .putBoolean("showHarmonics", cfg.showHarmonics)
            .putBoolean(DisplayDefaults.KEY_SNAP_TO_PEAK, cfg.snapToPeak)
            .putBoolean("showLoudness", cfg.showLoudness)
            .putString("loudnessMethod", cfg.loudnessMethod.name)
            .putBoolean("showWeighting", cfg.showWeighting)
            .putString("weighting", cfg.weighting.name)
            .putBoolean("showSplOffset", cfg.showSplOffset)
            .putFloat("splOffsetDb", cfg.splOffsetDb)
            .putInt("maxPeaks", cfg.maxPeaks)
            .putBoolean("autoRange", cfg.autoRange)
            .putFloat("waterfallFraction", cfg.waterfallFraction)
            .putInt("waterfallTimeSeconds", cfg.waterfallTimeSeconds)
            .putBoolean("showWaterfallGuides", cfg.showWaterfallGuides)
            .putInt("colormap", cfg.colormap)
            .putBoolean("showScope", cfg.showScope)
            .putBoolean("showTuner", cfg.showTuner)
            .putBoolean("tunerMode", cfg.tunerMode)
            .putBoolean("tunerReadoutConfidence", cfg.tunerReadoutConfidence)
            .putFloat("scopeTimePerDivMs", cfg.scopeTimePerDivMs)
            .putString("scopeRange", cfg.scopeRange.name)
            .putFloat("scopeTriggerLevel", cfg.scopeTriggerLevel)
            .putBoolean("scopeTriggerRising", cfg.scopeTriggerRising)
            .putBoolean("scopeCursors", cfg.scopeCursors)
            .putString("codec", cfg.codec.name)
            .putBoolean("keepScreenOn", cfg.keepScreenOn)
            .putInt("cacheFileLimit", cfg.cacheFileLimit)
            .putBoolean("recordOnly", cfg.recordOnly)
            .putBoolean("saveCapture", cfg.saveCapture)
            .putBoolean("saveStats", cfg.saveStats)
            .putBoolean("triggeredRecording", cfg.triggeredRecording)
            .putFloat("triggerThresholdDbfs", cfg.triggerThresholdDbfs)
            .putInt("triggerPreRollSeconds", cfg.triggerPreRollSeconds)
            .putInt("triggerPostRollSeconds", cfg.triggerPostRollSeconds)
            .putInt("segmentDurationSeconds", cfg.segmentDurationSeconds)
            .putInt("segmentMaxMegabytes", cfg.segmentMaxMegabytes)
            .putInt("segmentRetentionCount", cfg.segmentRetentionCount)
            .putBoolean("extendedStats", cfg.extendedStats)
            .putBoolean("micCorrectionEnabled", cfg.micCorrectionEnabled)
            .putString("micCorrectionCsv", cfg.micCorrectionCsv)
            .putString("micCorrectionName", cfg.micCorrectionName)
            .putBoolean(DisplayDefaults.KEY_SMOOTH_CURVE, cfg.smoothCurve)
            .putString("spectrumAveraging", cfg.spectrumAveraging.name)
            .putInt("spectrumAverageFrames", cfg.spectrumAverageFrames)
            .putInt("spectrumAverageTauMs", cfg.spectrumAverageTauMs)
            .apply()
    }

    /** True when a recording would produce at least one file. */
    fun hasRecordingOutput(cfg: AnalysisConfig): Boolean =
        cfg.saveCapture || (!cfg.triggeredRecording && cfg.saveStats)

    /** Parsed curve for display/statistics use, or null when disabled/unavailable/invalid. */
    fun micCorrectionCurve(cfg: AnalysisConfig): MicCorrectionCurve? {
        if (!cfg.micCorrectionEnabled) return null
        val csv = cfg.micCorrectionCsv ?: return null
        return runCatching { MicCorrectionCurve.parseCsv(csv) }.getOrNull()
    }

    fun gestureGuideSeen(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_GESTURE_GUIDE_SEEN, false)

    fun markGestureGuideSeen(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_GESTURE_GUIDE_SEEN, true)
            .apply()
    }

    /** True once the one-time capability-check prompt was answered (run or skip). */
    fun capabilityCheckSeen(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_CAPABILITY_CHECK_SEEN, false)

    fun markCapabilityCheckSeen(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_CAPABILITY_CHECK_SEEN, true)
            .apply()
    }

    /**
     * True once the combined first-run tour was finished, skipped or dismissed.
     * Installs that already answered either legacy first-run prompt
     * (`gestureGuideSeen` or `capabilityCheckSeen`) also count as seen so the
     * upgrade does not show a second tour; see [FirstRunOnboarding.migratedSeen].
     */
    fun onboardingSeen(context: Context): Boolean {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        // Once the combined tour writes its own key, legacy prompts must not
        // override it: starting the device check from the tour marks the legacy
        // capability flag, which would otherwise end the running tour.
        if (prefs.contains(KEY_ONBOARDING_SEEN)) {
            return prefs.getBoolean(KEY_ONBOARDING_SEEN, false)
        }
        return FirstRunOnboarding.migratedSeen(
            onboardingSeen = false,
            legacyGestureGuideSeen = prefs.getBoolean(KEY_GESTURE_GUIDE_SEEN, false),
            legacyCapabilityCheckSeen = prefs.getBoolean(KEY_CAPABILITY_CHECK_SEEN, false),
        )
    }

    /** Marks the combined first-run tour as handled; legacy keys are left untouched for rollback. */
    fun markOnboardingSeen(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ONBOARDING_SEEN, true)
            .apply()
    }

    /**
     * Records that the combined tour is in progress. Writing the explicit key
     * keeps legacy first-run flags (written when the user runs the device check
     * from the tour) from marking the unfinished tour as seen.
     * Only a fresh install gets the explicit key: a replay of an already
     * answered tour must keep its stored answer if it is interrupted.
     */
    fun claimOnboardingTour(context: Context) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_ONBOARDING_SEEN)) return
        prefs.edit().putBoolean(KEY_ONBOARDING_SEEN, false).apply()
    }

    /**
     * Presets that the last completed device check proved unusable on this
     * device. They are hidden from source selection and skipped when loading
     * the configuration.
     */
    fun unavailableSources(context: Context): Set<AudioSourcePreset> =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getStringSet(KEY_UNAVAILABLE_SOURCES, emptySet())
            .orEmpty()
            .mapNotNull { name -> runCatching { AudioSourcePreset.valueOf(name) }.getOrNull() }
            .filter { it != AudioSourcePreset.UNKNOWN }
            .toSet()

    fun storeUnavailableSources(context: Context, presets: Set<AudioSourcePreset>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_UNAVAILABLE_SOURCES, presets.map { it.name }.toSet())
            .apply()
    }

    /**
     * Input routes that the last device check proved unusable (failed or timed
     * out). They are hidden from the device selector and the saved selection
     * falls back to the system default route.
     */
    fun unavailableInputDevices(context: Context): Set<Int> =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getStringSet(KEY_UNAVAILABLE_INPUT_DEVICES, emptySet())
            .orEmpty()
            .mapNotNull { it.toIntOrNull() }
            .toSet()

    fun storeUnavailableInputDevices(context: Context, deviceIds: Set<Int>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_UNAVAILABLE_INPUT_DEVICES, deviceIds.map { it.toString() }.toSet())
            .apply()
    }

    /**
     * Tuner preset (chromatic or a string-instrument tuning), kept outside
     * [AnalysisConfig]. Migrates the old violin-specific instrument/string
     * keys so an existing violin selection survives the upgrade.
     */
    fun tunerPreset(context: Context): TunerPreset {
        val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        p.getString(KEY_TUNER_PRESET, null)?.let { return TunerPreset.fromPref(it) }
        return if (p.getString(KEY_TUNER_INSTRUMENT, null) == "violin") {
            TunerPreset.VIOLIN
        } else {
            TunerPreset.CHROMATIC
        }
    }

    /** Persisted target note name, or null for automatic nearest-target mode. */
    fun tunerTargetNote(context: Context): String? {
        val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (p.contains(KEY_TUNER_TARGET)) {
            return p.getString(KEY_TUNER_TARGET, null)?.takeIf { it.isNotEmpty() }
        }
        if (p.getString(KEY_TUNER_INSTRUMENT, null) != "violin") return null
        return when (p.getString(KEY_TUNER_VIOLIN_STRING, null)) {
            "g" -> "G3"
            "d" -> "D4"
            "a" -> "A4"
            "e" -> "E5"
            else -> null
        }
    }

    fun saveTunerSelection(context: Context, preset: TunerPreset, targetNote: String?) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_TUNER_PRESET, preset.prefValue)
            .putString(KEY_TUNER_TARGET, targetNote.orEmpty())
            .remove(KEY_TUNER_INSTRUMENT)
            .remove(KEY_TUNER_VIOLIN_STRING)
            .apply()
    }

    /** Persisted display-language code; empty means follow the system language. */
    fun storedLanguageCode(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_APP_LANGUAGE, AppLanguages.SYSTEM_CODE)
            .orEmpty()

    fun storeLanguageCode(context: Context, code: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_APP_LANGUAGE, code)
            .apply()
    }

    /** Persisted theme choice; a missing or unknown value follows the system theme. */
    fun storedAppTheme(context: Context): AppTheme =
        ThemeResolution.decode(
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getString(KEY_APP_THEME, AppTheme.SYSTEM.code),
        )

    fun storeAppTheme(context: Context, theme: AppTheme) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_APP_THEME, ThemeResolution.encode(theme))
            .apply()
    }

    /** Simple mode for fresh installs; an unknown stored value falls back to it. */
    fun storedSettingsMode(context: Context): SettingsMode {
        val stored = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_SETTINGS_MODE, SettingsMode.SIMPLE.name)
        return SettingsMode.entries.firstOrNull { it.name == stored } ?: SettingsMode.SIMPLE
    }

    fun storeSettingsMode(context: Context, mode: SettingsMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_SETTINGS_MODE, mode.name)
            .apply()
    }

    /**
     * Realtime advanced-statistics HUD rows toggle. Kept outside
     * [AnalysisConfig] because it is a pure UI preference: it must not alter
     * configuration slots, history retention or clear the waterfall.
     */
    fun showAdvancedStats(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_ADVANCED_STATS, false)

    fun storeShowAdvancedStats(context: Context, show: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SHOW_ADVANCED_STATS, show)
            .apply()
    }

    /**
     * Optional peak-tracking overlay toggle (default off). Kept outside
     * [AnalysisConfig] because it is a pure observation preference: it must not
     * alter configuration slots, analysis restarts, history retention or clear
     * the waterfall, and it is never written to recordings, CSV or diagnostics.
     */
    fun peakTrackingEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_PEAK_TRACKING, false)

    fun storePeakTrackingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PEAK_TRACKING, enabled)
            .apply()
    }

    /**
     * Optional 2×–5× harmonic markers for the tracked peak (default off). UI-only
     * preference like [peakTrackingEnabled]; the markers are drawn only while
     * peak tracking itself is on.
     */
    fun peakHarmonicsEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_PEAK_HARMONICS, false)

    fun storePeakHarmonicsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PEAK_HARMONICS, enabled)
            .apply()
    }

    /** User-dragged size of the main-screen statistics window, in dp; 0 = automatic. */
    fun statsWindowWidthDp(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_STATS_WINDOW_WIDTH_DP, 0)

    fun statsWindowHeightDp(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_STATS_WINDOW_HEIGHT_DP, 0)

    fun storeStatsWindowSizeDp(context: Context, widthDp: Int, heightDp: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt(KEY_STATS_WINDOW_WIDTH_DP, widthDp)
            .putInt(KEY_STATS_WINDOW_HEIGHT_DP, heightDp)
            .apply()
    }

    /**
     * Last-exit collapsed state of the main-screen statistics window, or null
     * when the user has never toggled it (fresh install or cleared data); the
     * window then starts as the compact icon instead of the expanded panel.
     * Kept outside [AnalysisConfig] because it is a pure UI preference.
     */
    fun statsWindowCollapsed(context: Context): Boolean? {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_STATS_WINDOW_COLLAPSED)) return null
        return prefs.getBoolean(KEY_STATS_WINDOW_COLLAPSED, true)
    }

    fun storeStatsWindowCollapsed(context: Context, collapsed: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_STATS_WINDOW_COLLAPSED, collapsed)
            .apply()
    }

    fun signalWindowWidthDp(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_SIGNAL_WINDOW_WIDTH_DP, 0)

    fun signalWindowHeightDp(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_SIGNAL_WINDOW_HEIGHT_DP, 0)

    fun storeSignalWindowSizeDp(context: Context, widthDp: Int, heightDp: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt(KEY_SIGNAL_WINDOW_WIDTH_DP, widthDp)
            .putInt(KEY_SIGNAL_WINDOW_HEIGHT_DP, heightDp)
            .apply()
    }

    /**
     * Main-screen draw cap selected in the device check, in fps; 0 = unlimited
     * (follow the display). Stored outside [AnalysisConfig] because it is a
     * pure display preference: it must not clear the waterfall or alter slots.
     */
    fun maxFrameRateHz(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_MAX_FRAME_RATE_HZ, 0)
            .coerceAtLeast(0)

    fun storeMaxFrameRateHz(context: Context, hz: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt(KEY_MAX_FRAME_RATE_HZ, hz.coerceAtLeast(0))
            .apply()
    }

    /** Fresh-install defaults, also used by Restore defaults; palette follows day/night. */
    fun defaultConfig(context: Context): AnalysisConfig =
        ConfigDefaults.restore(defaultColormap(context))

    private fun defaultColormap(context: Context): Int =
        if (UiTheme.isNight(context)) Colormap.ROSEUS else Colormap.ROSEUS_REVERSED
}
