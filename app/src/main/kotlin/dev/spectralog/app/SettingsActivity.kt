package dev.spectralog.app

import dev.spectralog.R

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.spectralog.BuildConfig
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgFormat
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import java.util.UUID

/**
 * Analysis, display and recording preferences. Values are persisted immediately;
 * audio/FFT changes take effect when capture is restarted (MainActivity restarts
 * an active capture when returning from this screen).
 */
class SettingsActivity : Activity() {
    private var cfg = AnalysisConfig()
    private var slotLibrary = ConfigSlotLibrary()
    private var slotStatus: TextView? = null
    private var slotList: LinearLayout? = null
    private var loading = true
    private var windowPreview: WindowPreviewView? = null
    private var windowMetrics: TextView? = null
    private var colormapPreview: ColormapPreviewView? = null
    private var benchmarkThread: Thread? = null
    private var benchmarkDialog: AlertDialog? = null
    private var micCorrectionStatus: TextView? = null
    private var recordingSummary: TextView? = null
    private var storageEstimate: TextView? = null
    private var recordingValidation: TextView? = null
    private var triggeredRecordingSwitch: Switch? = null
    private var storageSnapshot: StorageSnapshot? = null
    private var storageSnapshotKey: StorageConfigKey? = null
    private var initialResumeDone = false
    private var activeSection: SettingsSection? = null
    private var activeSectionParent: LinearLayout? = null
    private var activeSectionStart = 0
    private class SettingsSection(val header: TextView, val title: String) {
        val children = mutableListOf<View>()
        var expanded = true
    }
    private val helpMap: Map<Int, Int> = mapOf(
        R.string.pref_source to R.string.help_source,
        R.string.pref_sample_rate to R.string.help_sample_rate,
        R.string.pref_test_signal to R.string.help_test_signal,
        R.string.pref_analysis_mode to R.string.help_analysis_mode,
        R.string.pref_fft_size to R.string.help_fft_size,
        R.string.pref_window to R.string.help_window,
        R.string.pref_interval to R.string.help_interval,
        R.string.pref_subtract_dc to R.string.help_subtract_dc,
        R.string.pref_filter to R.string.help_filter,
        R.string.pref_spectrum_averaging to R.string.help_spectrum_averaging,
        R.string.pref_average_frames to R.string.help_average_frames,
        R.string.pref_average_tau to R.string.help_average_tau,
        R.string.pref_log_scale to R.string.help_log_scale,
        R.string.pref_auto_range to R.string.help_auto_range,
        R.string.pref_max_hold to R.string.help_max_hold,
        R.string.pref_max_hold_decay to R.string.help_max_hold,
        R.string.pref_max_hold_decay_rate to R.string.help_max_hold,
        R.string.pref_snap_to_peak to R.string.help_show_peaks,
        R.string.pref_waterfall_guides to R.string.help_waterfall_guides,
        R.string.pref_smooth_curve to R.string.help_smooth_curve,
        R.string.pref_show_peaks to R.string.help_show_peaks,
        R.string.pref_show_harmonics to R.string.help_show_harmonics,
        R.string.pref_show_loudness to R.string.help_show_loudness,
        R.string.pref_loudness_method to R.string.help_loudness_method,
        R.string.pref_show_weighting to R.string.help_show_weighting,
        R.string.pref_weighting to R.string.help_show_weighting,
        R.string.pref_show_spl_offset to R.string.help_spl_offset,
        R.string.pref_spl_offset_db to R.string.help_spl_offset,
        R.string.pref_mic_correction to R.string.help_mic_correction,
        R.string.pref_show_scope to R.string.help_show_scope,
        R.string.pref_show_tuner to R.string.help_show_tuner,
        R.string.pref_tuner_mode to R.string.help_tuner_mode,
        R.string.pref_peak_count to R.string.help_peak_count,
        R.string.pref_waterfall_size to R.string.help_waterfall_size,
        R.string.pref_waterfall_time to R.string.help_waterfall_time,
        R.string.pref_waterfall_subtract_background to R.string.help_waterfall_subtract_background,
        R.string.pref_colormap to R.string.help_colormap,
        R.string.pref_keep_screen_on to R.string.help_keep_screen_on,
        R.string.pref_save_capture to R.string.help_save_capture,
        R.string.pref_save_stats to R.string.help_save_stats,
        R.string.pref_triggered_recording to R.string.help_triggered_recording,
        R.string.pref_trigger_threshold to R.string.help_triggered_recording,
        R.string.pref_trigger_pre_roll to R.string.help_triggered_recording,
        R.string.pref_trigger_post_roll to R.string.help_triggered_recording,
        R.string.pref_segment_duration to R.string.help_segment_recording,
        R.string.pref_segment_size to R.string.help_segment_recording,
        R.string.pref_segment_retention to R.string.help_segment_recording,
        R.string.pref_extended_stats to R.string.help_extended_stats,
        R.string.pref_record_only to R.string.help_record_only,
        R.string.pref_codec to R.string.help_codec,
        R.string.pref_cache_files to R.string.help_cache_files,
        R.string.pref_benchmark to R.string.help_benchmark,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = AppPrefs.load(this)
        slotLibrary = ConfigSlotStore.load(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
        }
        toolbar.addView(TextView(this).apply {
            text = getString(R.string.title_settings)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toolbar.addView(Button(this).apply {
            text = getString(R.string.action_done)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = null
            stateListAnimator = null
            setOnClickListener { finish() }
        })
        root.addView(toolbar)

        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(20))
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        list.addView(TextView(this).apply {
            text = getString(R.string.settings_help_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, 0)
        })

        section(list, R.string.section_slots)
        list.addView(TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
            slotStatus = this
        })
        list.addView(TextView(this).apply {
            text = getString(R.string.slot_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
        })
        aboutButton(getString(R.string.action_save_slot)) { showSaveSlotDialog() }
        list.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            slotList = this
        })

        section(list, R.string.section_audio)
        val sources = AppPrefs.sourceOptions
        spinner(
            list,
            R.string.pref_source,
            sources.map { AppPrefs.sourceLabel(this, it) },
            sources.indexOf(cfg.source).coerceAtLeast(0),
        ) { index -> update { it.copy(source = sources[index]) } }
        val rates = CapabilityCheckEvaluator.SAMPLE_RATES
        spinner(
            list,
            R.string.pref_sample_rate,
            rates.map { "$it Hz" },
            rates.indexOf(cfg.sampleRate).coerceAtLeast(0),
        ) { index -> update { it.copy(sampleRate = rates[index]) } }
        toggle(list, R.string.pref_test_signal, cfg.useTestSignal) { v ->
            update { it.copy(useTestSignal = v) }
        }

        section(list, R.string.section_analysis)
        val analysisModes = AnalysisMode.entries
        spinner(
            list,
            R.string.pref_analysis_mode,
            analysisModes.map { UiLabels.analysisMode(this, it) },
            analysisModes.indexOf(cfg.analysisMode).coerceAtLeast(0),
        ) { index -> update { it.copy(analysisMode = analysisModes[index]) } }
        val fftSizes = listOf(512, 1024, 2048, 4096, 8192, 16384, 32768)
        spinner(
            list,
            R.string.pref_fft_size,
            fftSizes.map { it.toString() },
            fftSizes.indexOf(cfg.fftSize).coerceAtLeast(0),
        ) { index ->
            update { it.copy(fftSize = fftSizes[index]) }
            refreshWindowPreview()
        }
        val windows = WindowFunction.entries
        spinner(
            list,
            R.string.pref_window,
            windows.map { UiLabels.window(this, it) },
            windows.indexOf(cfg.window).coerceAtLeast(0),
        ) { index ->
            update { it.copy(window = windows[index]) }
            refreshWindowPreview()
        }
        windowPreview = WindowPreviewView(this)
        list.addView(windowPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(100),
        ).apply { topMargin = dp(8) })
        windowMetrics = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(6), 0, 0)
        }
        list.addView(windowMetrics)
        refreshWindowPreview()
        val intervals = PerformanceThresholds.SUPPORTED_INTERVALS_MS
        spinner(
            list,
            R.string.pref_interval,
            intervals.map { "$it ms" },
            intervals.indexOf(cfg.intervalMs).coerceAtLeast(0),
        ) { index -> update { it.copy(intervalMs = intervals[index]) } }
        toggle(list, R.string.pref_subtract_dc, cfg.subtractDc) { v ->
            update { it.copy(subtractDc = v) }
        }
        val filters = FilterPreset.entries
        spinner(
            list,
            R.string.pref_filter,
            filters.map { UiLabels.filter(this, it) },
            filters.indexOf(cfg.filter).coerceAtLeast(0),
        ) { index -> update { it.copy(filter = filters[index]) } }
        var averageTauView: TextView? = null
        val averagingModes = SpectrumAveraging.entries
        spinner(
            list,
            R.string.pref_spectrum_averaging,
            averagingModes.map { UiLabels.spectrumAveraging(this, it) },
            averagingModes.indexOf(cfg.spectrumAveraging).coerceAtLeast(0),
        ) { index ->
            update { it.copy(spectrumAveraging = averagingModes[index]) }
            averageTauView?.let { view ->
                val enabled = averagingModes[index] == SpectrumAveraging.EXPONENTIAL
                view.isEnabled = enabled
                view.alpha = if (enabled) 1f else 0.4f
            }
        }
        val averageFrames = listOf(2, 4, 8, 16, 32)
        spinner(
            list,
            R.string.pref_average_frames,
            averageFrames.map { it.toString() },
            averageFrames.indexOf(cfg.spectrumAverageFrames).coerceAtLeast(0),
        ) { index -> update { it.copy(spectrumAverageFrames = averageFrames[index]) } }
        val averageTaus = listOf(50, 100, 250, 500, 1000, 2000, 5000, 10000)
        val averageTauSpinner = spinner(
            list,
            R.string.pref_average_tau,
            averageTaus.map { "$it ms" },
            averageTaus.indexOf(cfg.spectrumAverageTauMs).coerceAtLeast(0),
        ) { index -> update { it.copy(spectrumAverageTauMs = averageTaus[index]) } }
        averageTauView = averageTauSpinner
        val tauEnabled = cfg.spectrumAveraging == SpectrumAveraging.EXPONENTIAL
        averageTauSpinner.isEnabled = tauEnabled
        averageTauSpinner.alpha = if (tauEnabled) 1f else 0.4f

        section(list, R.string.section_display)
        toggle(list, R.string.pref_log_scale, cfg.logScale) { v -> update { it.copy(logScale = v) } }
        toggle(list, R.string.pref_auto_range, cfg.autoRange) { v ->
            update { it.copy(autoRange = v) }
        }
        toggle(list, R.string.pref_max_hold, cfg.maxHold) { v -> update { it.copy(maxHold = v) } }
        toggle(list, R.string.pref_max_hold_decay, cfg.maxHoldDecay) { v ->
            update { it.copy(maxHoldDecay = v) }
        }
        numberInput(
            list,
            R.string.pref_max_hold_decay_rate,
            cfg.maxHoldDecayDbPerSec,
            0.1f,
            120f,
        ) { v -> update { it.copy(maxHoldDecayDbPerSec = v) } }
        toggle(list, R.string.pref_smooth_curve, cfg.smoothCurve) { v ->
            update { it.copy(smoothCurve = v) }
        }
        toggle(list, R.string.pref_show_peaks, cfg.showPeaks) { v -> update { it.copy(showPeaks = v) } }
        toggle(list, R.string.pref_show_harmonics, cfg.showHarmonics) { v ->
            update { it.copy(showHarmonics = v) }
        }
        toggle(list, R.string.pref_show_loudness, cfg.showLoudness) { v ->
            update { it.copy(showLoudness = v) }
        }
        val loudnessMethods = LoudnessMethod.entries
        spinner(
            list,
            R.string.pref_loudness_method,
            loudnessMethods.map { UiLabels.loudnessMethod(this, it) },
            loudnessMethods.indexOf(cfg.loudnessMethod).coerceAtLeast(0),
        ) { index -> update { it.copy(loudnessMethod = loudnessMethods[index]) } }
        toggle(list, R.string.pref_show_weighting, cfg.showWeighting) { v ->
            update { it.copy(showWeighting = v) }
        }
        val weightings = AcousticWeighting.entries
        spinner(
            list,
            R.string.pref_weighting,
            weightings.map { UiLabels.weighting(this, it) },
            weightings.indexOf(cfg.weighting).coerceAtLeast(0),
        ) { index -> update { it.copy(weighting = weightings[index]) } }
        toggle(list, R.string.pref_show_spl_offset, cfg.showSplOffset) { v ->
            update { it.copy(showSplOffset = v) }
        }
        numberInput(list, R.string.pref_spl_offset_db, cfg.splOffsetDb, -200f, 200f) { v ->
            update { it.copy(splOffsetDb = v) }
        }
        toggle(list, R.string.pref_mic_correction, cfg.micCorrectionEnabled) { v ->
            update { it.copy(micCorrectionEnabled = v) }
            updateMicCorrectionStatus()
        }
        micCorrectionStatus = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, 0)
        }
        list.addView(micCorrectionStatus)
        list.addView(Button(this).apply {
            text = getString(R.string.action_import_mic_correction)
            isAllCaps = false
            setTextColor(color(R.color.accent))
            setOnClickListener { pickMicCorrectionFile() }
        })
        updateMicCorrectionStatus()
        val peakCounts = listOf(0, 2, 4, 6, 8, 10, 12)
        spinner(
            list,
            R.string.pref_peak_count,
            peakCounts.map { it.toString() },
            peakCounts.indexOf(cfg.maxPeaks).coerceAtLeast(0),
        ) { index -> update { it.copy(maxPeaks = peakCounts[index]) } }
        toggle(list, R.string.pref_snap_to_peak, cfg.snapToPeak) { v ->
            update { it.copy(snapToPeak = v) }
        }
        toggle(list, R.string.pref_show_scope, cfg.showScope) { v -> update { it.copy(showScope = v) } }
        toggle(list, R.string.pref_show_tuner, cfg.showTuner) { v -> update { it.copy(showTuner = v) } }
        toggle(list, R.string.pref_tuner_mode, cfg.tunerMode) { v -> update { it.copy(tunerMode = v) } }
        val fractions = listOf(0.3f, 0.4f, 0.45f, 0.5f, 0.6f)
        spinner(
            list,
            R.string.pref_waterfall_size,
            fractions.map { "${(it * 100).toInt()}%" },
            fractions.indexOfFirst { kotlin.math.abs(it - cfg.waterfallFraction) < 0.02f }.coerceAtLeast(0),
        ) { index -> update { it.copy(waterfallFraction = fractions[index]) } }
        timeSpanSlider(list, cfg.waterfallTimeSeconds)
        toggle(
            list,
            R.string.pref_waterfall_subtract_background,
            cfg.waterfallSubtractBackground,
        ) { v -> update { it.copy(waterfallSubtractBackground = v) } }
        toggle(list, R.string.pref_waterfall_guides, cfg.showWaterfallGuides) { v ->
            update { it.copy(showWaterfallGuides = v) }
        }
        val colormaps = Colormap.all.toList()
        spinner(
            list,
            R.string.pref_colormap,
            colormaps.map { UiLabels.colormap(this, it) },
            colormaps.indexOf(cfg.colormap).coerceAtLeast(0),
        ) { index ->
            update { it.copy(colormap = colormaps[index]) }
            colormapPreview?.setColormap(cfg.colormap)
        }
        colormapPreview = ColormapPreviewView(this)
        list.addView(colormapPreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(130),
        ).apply { topMargin = dp(8) })
        colormapPreview?.setColormap(cfg.colormap)
        toggle(list, R.string.pref_keep_screen_on, cfg.keepScreenOn) { v ->
            update { it.copy(keepScreenOn = v) }
        }

        section(list, R.string.section_recording)
        toggle(list, R.string.pref_save_capture, cfg.saveCapture) { v ->
            update { current ->
                current.copy(
                    saveCapture = v,
                    triggeredRecording = if (v) current.triggeredRecording else false,
                )
            }
            if (!v) triggeredRecordingSwitch?.isChecked = false
        }
        toggle(list, R.string.pref_save_stats, cfg.saveStats) { v ->
            update { it.copy(saveStats = v) }
        }
        triggeredRecordingSwitch = toggle(list, R.string.pref_triggered_recording, cfg.triggeredRecording) { v ->
            update { it.copy(triggeredRecording = v) }
        }
        numberInput(
            list,
            R.string.pref_trigger_threshold,
            cfg.triggerThresholdDbfs,
            -120f,
            0f,
        ) { v -> update { it.copy(triggerThresholdDbfs = v) } }
        intInput(list, R.string.pref_trigger_pre_roll, cfg.triggerPreRollSeconds, 0, 60) { v ->
            update { it.copy(triggerPreRollSeconds = v) }
        }
        intInput(list, R.string.pref_trigger_post_roll, cfg.triggerPostRollSeconds, 0, 60) { v ->
            update { it.copy(triggerPostRollSeconds = v) }
        }
        intInput(list, R.string.pref_segment_duration, cfg.segmentDurationSeconds, 0, 86_400) { v ->
            update { it.copy(segmentDurationSeconds = v) }
        }
        intInput(list, R.string.pref_segment_size, cfg.segmentMaxMegabytes, 0, 65_535) { v ->
            update { it.copy(segmentMaxMegabytes = v) }
        }
        intInput(list, R.string.pref_segment_retention, cfg.segmentRetentionCount, 0, 10_000) { v ->
            update { it.copy(segmentRetentionCount = v) }
        }
        toggle(list, R.string.pref_extended_stats, cfg.extendedStats) { v ->
            update { it.copy(extendedStats = v) }
        }
        toggle(list, R.string.pref_record_only, cfg.recordOnly) { v ->
            update { it.copy(recordOnly = v) }
        }
        list.addView(TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(10), 0, 0)
            recordingSummary = this
        })
        list.addView(TextView(this).apply {
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
            recordingValidation = this
        })
        val codecs = SplgFormat.Codec.entries
        spinner(
            list,
            R.string.pref_codec,
            codecs.map { UiLabels.codec(this, it) },
            codecs.indexOf(cfg.codec).coerceAtLeast(0),
        ) { index -> update { it.copy(codec = codecs[index]) } }
        list.addView(TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(10), 0, 0)
            storageEstimate = this
        })
        val cacheLimits = AppPrefs.cacheFileOptions
        spinner(
            list,
            R.string.pref_cache_files,
            cacheLimits.map { it.toString() },
            cacheLimits.indexOf(cfg.cacheFileLimit).coerceAtLeast(0),
        ) { index -> update { it.copy(cacheFileLimit = cacheLimits[index]) } }
        list.addView(TextView(this).apply {
            text = getString(R.string.cache_files_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
        })
        list.addView(TextView(this).apply {
            text = getString(R.string.settings_restart_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(14), 0, dp(4))
        })

        section(list, R.string.section_performance)
        rowLabel(list, R.string.pref_benchmark)
        list.addView(TextView(this).apply {
            text = getString(R.string.benchmark_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(6))
        })
        list.addView(Button(this).apply {
            text = getString(R.string.benchmark_run)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            setOnClickListener { runBenchmark() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        })

        section(list, R.string.section_capability)
        list.addView(TextView(this).apply {
            text = getString(R.string.capability_settings_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(6))
        })
        list.addView(Button(this).apply {
            text = getString(R.string.capability_settings_button)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, CapabilityCheckActivity::class.java))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        })

        section(list, R.string.about_title)
        list.addView(Button(this).apply {
            text = getString(R.string.about_button)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            setOnClickListener {
                showAboutDialog()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        })

        finishSection()
        setContentView(root)
        UiTheme.applySystemBars(this, root)
        loading = false
        updateRecordingSummary(refreshStorage = true)
        refreshSlotUi()
    }

    override fun onResume() {
        super.onResume()
        if (initialResumeDone && !loading) {
            // Re-read the destination when returning to this screen so a
            // volume change before starting a recording is not shown stale.
            updateRecordingSummary(refreshStorage = true)
        }
        initialResumeDone = true
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private fun refreshWindowPreview() {
        val preview = windowPreview ?: return
        preview.setWindow(cfg.window)
        var sum = 0.0
        var sumSquares = 0.0
        for (i in 0 until cfg.fftSize) {
            val c = cfg.window.coefficient(i, cfg.fftSize).toDouble()
            sum += c
            sumSquares += c * c
        }
        val coherentGain = if (sum == 0.0) 0.0 else sum / cfg.fftSize
        val enbw = if (sum == 0.0) 0.0 else cfg.fftSize * sumSquares / (sum * sum)
        windowMetrics?.text = getString(R.string.window_metrics, coherentGain, enbw)
    }

    private fun update(transform: (AnalysisConfig) -> AnalysisConfig) {
        if (loading) return
        val previous = cfg
        cfg = transform(cfg)
        AppPrefs.save(this, cfg)
        updateRecordingSummary(refreshStorage = storageKey(previous) != storageKey(cfg))
        refreshSlotUi()
    }

    private fun updateRecordingSummary(refreshStorage: Boolean = false) {
        val previewConfig = if (cfg.tunerMode) cfg.copy(tunerMode = false) else cfg
        val plan = CaptureOutputPlan.of(previewConfig, recording = true)
        recordingSummary?.text =
            SessionStatusUi.outputSummary(this, previewConfig, plan, SessionPhase.IDLE)
        val validation = SessionStatusUi.validationMessage(this, previewConfig)
        recordingValidation?.let { view ->
            if (validation == null) {
                view.text = ""
                view.visibility = View.GONE
            } else {
                view.text = validation
                view.visibility = View.VISIBLE
            }
        }
        triggeredRecordingSwitch?.isEnabled = cfg.saveCapture && !cfg.tunerMode
        updateStorageEstimate(previewConfig, plan, refreshStorage)
    }

    private fun updateStorageEstimate(
        config: AnalysisConfig,
        plan: CaptureOutputPlan,
        refreshStorage: Boolean,
    ) {
        val view = storageEstimate ?: return
        val key = storageKey(config)
        if (refreshStorage || key != storageSnapshotKey) {
            storageSnapshotKey = key
            storageSnapshot = DestinationStorage.snapshot(this)
        }
        view.text = StorageEstimateUi.text(this, config, plan, storageSnapshot)
    }

    private fun storageKey(config: AnalysisConfig): StorageConfigKey = StorageConfigKey(
        sampleRate = config.sampleRate,
        saveCapture = config.saveCapture,
        saveStats = config.saveStats,
        triggered = config.triggeredRecording,
        triggerPreRollSeconds = config.triggerPreRollSeconds,
        triggerPostRollSeconds = config.triggerPostRollSeconds,
        codec = config.codec,
        segmentDurationSeconds = config.segmentDurationSeconds,
        segmentMaxMegabytes = config.segmentMaxMegabytes,
        segmentRetentionCount = config.segmentRetentionCount,
    )

    private data class StorageConfigKey(
        val sampleRate: Int,
        val saveCapture: Boolean,
        val saveStats: Boolean,
        val triggered: Boolean,
        val triggerPreRollSeconds: Int,
        val triggerPostRollSeconds: Int,
        val codec: SplgFormat.Codec,
        val segmentDurationSeconds: Int,
        val segmentMaxMegabytes: Int,
        val segmentRetentionCount: Int,
    )

    private fun updateMicCorrectionStatus() {
        val view = micCorrectionStatus ?: return
        val csv = cfg.micCorrectionCsv
        if (csv == null) {
            view.text = getString(R.string.mic_correction_none)
            return
        }
        val curve = runCatching { MicCorrectionCurve.parseCsv(csv) }
            .getOrElse { error ->
                view.text = getString(
                    R.string.mic_correction_invalid,
                    error.message ?: error.javaClass.simpleName,
                )
                return
            }
        val name = cfg.micCorrectionName ?: getString(R.string.pref_mic_correction)
        view.text = getString(
            R.string.mic_correction_status,
            name,
            curve.points.size,
            curve.sha256.take(12),
        )
    }

    private fun pickMicCorrectionFile() {
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("text/csv", "text/plain", "application/csv", "text/comma-separated-values"),
                ),
            REQ_MIC_CORRECTION,
        )
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_MIC_CORRECTION || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (!SafUris.isAllowed(uri)) {
            Toast.makeText(
                this,
                getString(R.string.mic_correction_invalid, "unsupported document URI"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        try {
            // The ACTION_OPEN_DOCUMENT result was validated as a well-formed
            // content:// URI by SafUris. SAF allows any user-chosen document
            // provider, so the authority cannot be allow-listed; Android enforces
            // this app's access to the provider.
            val bytes = contentResolver.openInputStream(uri)?.use { input -> // lgtm[java/android/unsafe-content-uri-resolution]
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_MIC_CORRECTION_BYTES) {
                        throw IllegalArgumentException("file is too large")
                    }
                }
                out.toByteArray()
            } ?: throw IllegalArgumentException("no input stream")
            val text = String(bytes, Charsets.UTF_8)
            MicCorrectionCurve.parseCsv(text)
            cfg = cfg.copy(
                micCorrectionEnabled = true,
                micCorrectionCsv = text,
                micCorrectionName = queryName(uri) ?: uri.lastPathSegment ?: "mic-correction.csv",
            )
            AppPrefs.save(this, cfg)
            updateMicCorrectionStatus()
            Toast.makeText(this, R.string.mic_correction_imported, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(
                this,
                getString(R.string.mic_correction_invalid, t.message ?: t.javaClass.simpleName),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun queryName(uri: Uri): String? {
        if (!SafUris.isAllowed(uri)) return null
        var name: String? = null
        runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) name = cursor.getString(0)
                }
        }
        return name
    }

    private fun showAboutDialog() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        content.addView(TextView(this).apply {
            text = getString(
                R.string.about_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.BUILD_DATE,
                BuildConfig.GIT_HASH,
            )
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
        })
        content.addView(TextView(this).apply {
            text = getString(R.string.about_message)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(10), 0, dp(4))
        })
        content.addView(aboutButton("GitHub · nkh0472/SpectraLog") {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/nkh0472/SpectraLog")))
            }
        })
        content.addView(aboutButton(getString(R.string.about_license)) {
            showTextAsset("LICENSE", R.string.about_license)
        })
        content.addView(aboutButton(getString(R.string.about_notice)) {
            showTextAsset("NOTICE", R.string.about_notice)
        })
        AlertDialog.Builder(this)
            .setTitle(R.string.about_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun refreshSlotUi() {
        val status = slotStatus ?: return
        val active = slotLibrary.activeSlot
        status.text = when {
            active == null -> getString(R.string.slot_status_none)
            slotLibrary.isDirty(cfg) -> getString(R.string.slot_status_active_dirty, active.name)
            else -> getString(R.string.slot_status_active, active.name)
        }
        val container = slotList ?: return
        container.removeAllViews()
        if (slotLibrary.slots.isEmpty()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.slot_empty)
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(8), 0, 0)
            })
            return
        }
        for (slot in slotLibrary.slots) {
            container.addView(slotRow(slot))
        }
    }

    private fun slotRow(slot: ConfigSlot): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        column.addView(TextView(this).apply {
            text = if (slot.id == slotLibrary.activeSlotId) {
                getString(R.string.slot_active_badge, slot.name)
            } else {
                slot.name
            }
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        })
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
            addView(slotButton(R.string.action_apply_slot) { applySlot(slot.id) })
            addView(slotButton(R.string.action_rename_slot) { showRenameSlotDialog(slot) })
            addView(slotButton(R.string.action_delete) { confirmDeleteSlot(slot) })
        })
        return column
    }

    private fun slotButton(labelRes: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = getString(labelRes)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = dp(6) }
        }

    private fun slotNameInput(initial: String): EditText =
        EditText(this).apply {
            hint = getString(R.string.slot_name_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(color(R.color.text_primary))
            setHintTextColor(color(R.color.text_secondary))
            setText(initial)
            if (initial.isNotEmpty()) setSelection(initial.length)
        }

    private fun showSlotNameDialog(
        titleRes: Int,
        initialName: String,
        onConfirm: (String, AlertDialog) -> Unit,
    ) {
        val input = slotNameInput(initialName)
        val dialog = AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(input)
            })
            .setPositiveButton(R.string.slot_action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()
        dialog.setOnShowListener {
            // Override the positive button so a refused name (blank, too long
            // or duplicate) leaves the dialog open for correction.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                onConfirm(input.text.toString(), dialog)
            }
        }
        dialog.show()
    }

    private fun showSaveSlotDialog() {
        showSlotNameDialog(R.string.slot_save_dialog_title, "") { name, dialog ->
            when (val result = slotLibrary.saveAsNew(name, cfg, UUID.randomUUID().toString())) {
                is SlotEditResult.Success -> {
                    persistSlotLibrary(result.library)
                    dialog.dismiss()
                    Toast.makeText(
                        this,
                        getString(R.string.slot_saved, result.slot.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                is SlotEditResult.Failure -> showSlotError(result.error)
            }
        }
    }

    private fun showRenameSlotDialog(slot: ConfigSlot) {
        showSlotNameDialog(R.string.slot_rename_dialog_title, slot.name) { name, dialog ->
            when (val result = slotLibrary.rename(slot.id, name)) {
                is SlotEditResult.Success -> {
                    persistSlotLibrary(result.library)
                    dialog.dismiss()
                    Toast.makeText(
                        this,
                        getString(R.string.slot_renamed, result.slot.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                is SlotEditResult.Failure -> showSlotError(result.error)
            }
        }
    }

    private fun confirmDeleteSlot(slot: ConfigSlot) {
        AlertDialog.Builder(this)
            .setTitle(R.string.slot_delete_confirm_title)
            .setMessage(getString(R.string.slot_delete_confirm_message, slot.name))
            .setPositiveButton(R.string.action_delete) { _, _ ->
                when (val result = slotLibrary.delete(slot.id)) {
                    is SlotEditResult.Success -> {
                        persistSlotLibrary(result.library)
                        Toast.makeText(
                            this,
                            getString(R.string.slot_deleted, slot.name),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    is SlotEditResult.Failure -> showSlotError(result.error)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun applySlot(id: String) {
        val target = slotLibrary.slot(id)
        if (target == null) {
            refreshSlotUi()
            showSlotError(SlotError.NOT_FOUND)
            return
        }
        val session = SlotSwitchPolicy.session(
            capturing = AnalysisSession.state == AnalysisSession.State.CAPTURING,
            recording = AnalysisSession.recording,
            replaying = AnalysisSession.state == AnalysisSession.State.REPLAYING,
        )
        val decision = SlotSwitchPolicy.decide(session, cfg.requiresRestart(target.config))
        when (decision) {
            SlotSwitchDecision.BLOCK_RECORDING -> {
                showSlotMessage(R.string.slot_apply_blocked_title, R.string.slot_apply_blocked_recording)
                return
            }
            SlotSwitchDecision.BLOCK_REPLAY -> {
                showSlotMessage(R.string.slot_apply_blocked_title, R.string.slot_apply_blocked_replay)
                return
            }
            SlotSwitchDecision.APPLY_NOW, SlotSwitchDecision.APPLY_AND_RESTART_MONITORING -> Unit
        }
        val apply = {
            when (val result = slotLibrary.apply(id)) {
                is SlotApplyResult.Applied -> {
                    cfg = result.config
                    AppPrefs.save(this, cfg)
                    slotLibrary = result.library
                    ConfigSlotStore.save(this, slotLibrary)
                    val messageRes = if (decision == SlotSwitchDecision.APPLY_AND_RESTART_MONITORING) {
                        R.string.slot_applied_restart
                    } else {
                        R.string.slot_applied
                    }
                    Toast.makeText(
                        this,
                        getString(messageRes, result.slot.name),
                        Toast.LENGTH_LONG,
                    ).show()
                    // Rebuild the screen so every control reflects the applied
                    // values. The configuration and library are reloaded from
                    // storage and the dirty indicator starts clean.
                    recreate()
                }
                is SlotApplyResult.Rejected -> {
                    refreshSlotUi()
                    showSlotError(result.error)
                }
            }
        }
        if (cfg != target.config) {
            AlertDialog.Builder(this)
                .setTitle(R.string.slot_apply_confirm_title)
                .setMessage(R.string.slot_apply_confirm_message)
                .setPositiveButton(R.string.action_apply_slot) { _, _ -> apply() }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        } else {
            apply()
        }
    }

    private fun persistSlotLibrary(library: ConfigSlotLibrary) {
        slotLibrary = library
        ConfigSlotStore.save(this, library)
        refreshSlotUi()
    }

    private fun showSlotError(error: SlotError) {
        val message = when (error) {
            SlotError.BLANK_NAME -> getString(R.string.slot_error_blank_name)
            SlotError.NAME_TOO_LONG -> getString(
                R.string.slot_error_name_too_long,
                ConfigSlotLibrary.MAX_NAME_LENGTH,
            )
            SlotError.DUPLICATE_NAME -> getString(R.string.slot_error_duplicate_name)
            SlotError.DUPLICATE_ID -> getString(R.string.slot_error_failed)
            SlotError.NOT_FOUND -> getString(R.string.slot_error_not_found)
            SlotError.INVALID_CALIBRATION -> getString(R.string.slot_error_invalid_calibration)
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun showSlotMessage(titleRes: Int, messageRes: Int) {
        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun aboutButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }

    private fun showTextAsset(assetName: String, titleRes: Int) {
        val text = runCatching {
            assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: getString(R.string.about_message)
        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun section(parent: LinearLayout, titleRes: Int) {
        finishSection()
        val title = getString(titleRes)
        val header = TextView(this).apply {
            text = "▾ $title"
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(18), 0, dp(6))
            isClickable = true
            isFocusable = true
        }
        val section = SettingsSection(header, title)
        header.setOnClickListener { toggleSection(section) }
        parent.addView(header)
        activeSection = section
        activeSectionParent = parent
        activeSectionStart = parent.childCount
    }

    private fun finishSection() {
        val section = activeSection ?: return
        val parent = activeSectionParent ?: return
        for (index in activeSectionStart until parent.childCount) {
            section.children.add(parent.getChildAt(index))
        }
        activeSection = null
        activeSectionParent = null
    }

    private fun toggleSection(section: SettingsSection) {
        section.expanded = !section.expanded
        section.header.text = "${if (section.expanded) "▾" else "▸"} ${section.title}"
        for (child in section.children) {
            child.visibility = if (section.expanded) View.VISIBLE else View.GONE
        }
    }

    private fun rowLabel(parent: LinearLayout, labelRes: Int) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        row.addView(
            TextView(this).apply {
                text = getString(labelRes)
                setTextColor(color(R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        helpMap[labelRes]?.let { helpRes ->
            row.addView(helpIcon(labelRes, helpRes))
        }
        parent.addView(row)
    }

    private fun spinner(
        parent: LinearLayout,
        labelRes: Int,
        options: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ): TextView {
        rowLabel(parent, labelRes)
        var selected = selectedIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        val view = TextView(this).apply {
            text = if (options.isEmpty()) "" else "${options[selected]} ▾"
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            setOnClickListener {
                if (options.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(labelRes)
                    .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, which ->
                        selected = which
                        text = "${options[selected]} ▾"
                        if (!loading) onSelected(selected)
                        dialog.dismiss()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4) }
        parent.addView(view, lp)
        return view
    }

    private fun toggle(
        parent: LinearLayout,
        labelRes: Int,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ): Switch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
        }
        val label = TextView(this).apply {
            text = getString(labelRes)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, dp(8))
        }
        row.addView(
            label,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        helpMap[labelRes]?.let { helpRes ->
            row.addView(helpIcon(labelRes, helpRes))
        }
        val switch = Switch(this).apply {
            contentDescription = getString(labelRes)
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> if (!loading) onChange(isChecked) }
        }
        label.setOnClickListener { switch.toggle() }
        row.addView(switch)
        parent.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        return switch
    }

    private fun numberInput(
        parent: LinearLayout,
        labelRes: Int,
        value: Float,
        min: Float,
        max: Float,
        onValue: (Float) -> Unit,
    ) {
        rowLabel(parent, labelRes)
        val field = EditText(this).apply {
            setText(value.toString())
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (loading) return
                val parsed = s?.toString()?.trim()?.replace(',', '.')?.toFloatOrNull() ?: return
                if (!parsed.isFinite()) return
                onValue(parsed.coerceIn(min, max))
            }
        })
        field.setOnEditorActionListener { view, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                view.clearFocus()
                true
            } else {
                false
            }
        }
        field.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus || loading) return@setOnFocusChangeListener
            val parsed = field.text?.toString()?.trim()?.replace(',', '.')?.toFloatOrNull()
            val clamped = (parsed ?: value).takeIf { it.isFinite() }?.coerceIn(min, max) ?: min
            field.setText(clamped.toString())
            field.setSelection(field.text?.length ?: 0)
        }
        parent.addView(
            field,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )
    }

    private fun intInput(
        parent: LinearLayout,
        labelRes: Int,
        value: Int,
        min: Int,
        max: Int,
        onValue: (Int) -> Unit,
    ) {
        rowLabel(parent, labelRes)
        val field = EditText(this).apply {
            setText(value.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (loading) return
                val parsed = s?.toString()?.trim()?.toIntOrNull() ?: return
                onValue(parsed.coerceIn(min, max))
            }
        })
        field.setOnEditorActionListener { view, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                view.clearFocus()
                true
            } else {
                false
            }
        }
        field.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus || loading) return@setOnFocusChangeListener
            val parsed = field.text?.toString()?.trim()?.toIntOrNull()
            val clamped = (parsed ?: value).coerceIn(min, max)
            field.setText(clamped.toString())
            field.setSelection(field.text?.length ?: 0)
        }
        parent.addView(
            field,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )
    }

    private fun helpIcon(titleRes: Int, helpRes: Int): TextView = TextView(this).apply {
        text = "?"
        contentDescription = getString(R.string.action_help)
        setTextColor(color(R.color.accent))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(4), dp(4), dp(4))
        isClickable = true
        isFocusable = true
        setOnClickListener {
            val diagram = HelpDiagramView.forHelp(this@SettingsActivity, helpRes)
            val builder = AlertDialog.Builder(this@SettingsActivity).setTitle(titleRes)
            if (diagram == null) {
                builder.setMessage(helpRes)
            } else {
                val content = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), dp(8))
                }
                content.addView(TextView(this@SettingsActivity).apply {
                    text = getString(helpRes)
                    setTextColor(color(R.color.text_primary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                })
                content.addView(
                    diagram,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(116),
                    ).apply { topMargin = dp(10) },
                )
                val scroll = ScrollView(this@SettingsActivity).apply {
                    addView(content)
                }
                builder.setView(scroll)
            }
            builder.setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun timeSpanSlider(parent: LinearLayout, seconds: Int) {
        rowLabel(parent, R.string.pref_waterfall_time)
        val value = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            text = formatTimeSpan(seconds)
        }
        parent.addView(value)
        val seek = SeekBar(this).apply {
            max = SLIDER_STEPS
            progress = secondsToProgress(seconds)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (loading || !fromUser) return
                    val next = progressToSeconds(progress)
                    value.text = formatTimeSpan(next)
                    update { it.copy(waterfallTimeSeconds = next) }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        parent.addView(seek, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }

    private fun formatTimeSpan(seconds: Int): String = when {
        seconds < 60 -> getString(R.string.time_seconds, seconds)
        seconds < 3600 -> getString(R.string.time_minutes, seconds / 60f)
        else -> getString(R.string.time_hours, seconds / 3600f)
    }

    private fun secondsToProgress(seconds: Int): Int {
        val t = (ln(seconds.toDouble()) - LN_MIN) / (LN_MAX - LN_MIN)
        return (t.coerceIn(0.0, 1.0) * SLIDER_STEPS).roundToInt()
    }

    private fun progressToSeconds(progress: Int): Int {
        val t = progress.toDouble() / SLIDER_STEPS
        return exp(LN_MIN + t * (LN_MAX - LN_MIN)).roundToInt().coerceIn(5, 3600)
    }

    private fun runBenchmark() {
        if (AnalysisSession.isActive()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.pref_benchmark)
                .setMessage(R.string.benchmark_stop_first)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (benchmarkThread?.isAlive == true) return
        val c = cfg
        val snapshot = Benchmark.Settings.fromConfig(c)
        val progressView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            addView(ProgressBar(this@SettingsActivity))
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.benchmark_wait)
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.benchmark_running)
            .setView(progressView)
            .setCancelable(false)
            .create()
        benchmarkDialog = dialog
        dialog.show()
        var result: Benchmark.Result? = null
        var error: String? = null
        val thread = Thread {
            try {
                result = Benchmark.run(
                    settings = snapshot,
                    isCancelled = { Thread.currentThread().isInterrupted },
                )
            } catch (_: InterruptedException) {
                // The activity is going away; there is no result to show.
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            runOnUiThread {
                benchmarkDialog?.dismiss()
                benchmarkDialog = null
                benchmarkThread = null
                if (isFinishing || isDestroyed) return@runOnUiThread
                val res = result
                val message = error
                when {
                    res != null -> showBenchmarkResult(res)
                    message != null -> AlertDialog.Builder(this@SettingsActivity)
                        .setTitle(R.string.benchmark_result_title)
                        .setMessage(getString(R.string.benchmark_error, message))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
        benchmarkThread = thread
        thread.start()
    }

    private fun showBenchmarkResult(result: Benchmark.Result) {
        val text = StringBuilder()
        text.append(getString(R.string.benchmark_result_scope, result.sampleRate))
        text.append("\n\n")
        for (entry in result.cases) {
            val baseLabel = if (entry.analysisMode == AnalysisMode.FFT) {
                "FFT ${entry.fftSize}"
            } else {
                UiLabels.analysisMode(this, entry.analysisMode)
            }
            val label = if (entry.selected) {
                getString(R.string.benchmark_selected_label, baseLabel)
            } else {
                baseLabel
            }
            text.append(label).append('\n')
            if (entry.analysisMode == AnalysisMode.FFT) {
                text.append(
                    getString(
                        R.string.benchmark_case_fft_settings,
                        UiLabels.window(this, entry.window),
                        getString(if (entry.subtractDc) R.string.diagram_on else R.string.diagram_off),
                    ),
                ).append('\n')
                text.append(
                    getString(
                        R.string.benchmark_case_timing_fft,
                        entry.effectiveIntervalMs.toFloat(),
                        entry.updatesPerSecond.toFloat(),
                        (entry.binSpacingHz ?: 0.0).toFloat(),
                        (entry.frameDurationMs ?: 0.0).toFloat(),
                    ),
                ).append('\n')
            } else {
                text.append(
                    getString(
                        R.string.benchmark_case_timing_band,
                        entry.effectiveIntervalMs.toFloat(),
                        entry.updatesPerSecond.toFloat(),
                    ),
                ).append('\n')
            }
            if (entry.hopSamples != Benchmark.requestedHop(entry.sampleRate, entry.intervalMs)) {
                text.append(
                    getString(
                        R.string.benchmark_interval_capped,
                        entry.intervalMs,
                        entry.hopSamples,
                        entry.effectiveIntervalMs.toFloat(),
                        entry.updatesPerSecond.toFloat(),
                    ),
                ).append('\n')
            }
            if (entry.analysisMode == AnalysisMode.FFT) {
                val engine = when (entry.backend) {
                    Benchmark.FftBackend.NATIVE -> getString(R.string.benchmark_backend_native)
                    Benchmark.FftBackend.JVM -> getString(R.string.benchmark_backend_jvm)
                    Benchmark.FftBackend.NONE -> null
                }
                if (engine != null) {
                    text.append(getString(R.string.benchmark_backend, engine)).append('\n')
                }
            }
            text.append(
                getString(
                    R.string.benchmark_result_line,
                    entry.averageMs.toFloat(),
                    entry.budgetMs.toFloat(),
                    entry.loadPercent,
                ),
            ).append("\n\n")
        }
        text.append(getString(R.string.benchmark_unmeasured_title)).append('\n')
        for (stage in result.omittedStages) {
            text.append(
                getString(R.string.benchmark_unmeasured_item, benchmarkStageLabel(stage, result.settings)),
            ).append('\n')
        }
        text.append('\n')
        text.append(getString(R.string.benchmark_result_footer))
        val view = TextView(this).apply {
            this.text = text.toString()
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val scroll = ScrollView(this).apply { addView(view) }
        AlertDialog.Builder(this)
            .setTitle(R.string.benchmark_result_title)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun benchmarkStageLabel(stage: Benchmark.Stage, settings: Benchmark.Settings): String = when (stage) {
        Benchmark.Stage.AUDIO_INPUT -> getString(R.string.benchmark_stage_audio_input)
        Benchmark.Stage.FILTER -> getString(
            R.string.benchmark_stage_with_detail,
            getString(R.string.pref_filter),
            UiLabels.filter(this, settings.filter),
        )
        Benchmark.Stage.SPECTRUM_AVERAGING -> getString(
            R.string.benchmark_stage_with_detail,
            getString(R.string.pref_spectrum_averaging),
            UiLabels.spectrumAveraging(this, settings.spectrumAveraging),
        )
        Benchmark.Stage.MIC_CORRECTION -> getString(R.string.pref_mic_correction)
        Benchmark.Stage.WEIGHTING -> getString(R.string.pref_show_weighting)
        Benchmark.Stage.TUNER_PITCH -> getString(R.string.pref_show_tuner)
        Benchmark.Stage.WAVEFORM -> getString(R.string.scope_label)
        Benchmark.Stage.TRIGGERED_GATE -> getString(R.string.pref_triggered_recording)
        Benchmark.Stage.FILE_IO -> getString(R.string.benchmark_stage_file_io)
        Benchmark.Stage.RENDERING -> getString(R.string.benchmark_stage_rendering)
    }

    override fun onDestroy() {
        benchmarkThread?.interrupt()
        benchmarkThread = null
        benchmarkDialog?.dismiss()
        benchmarkDialog = null
        super.onDestroy()
    }

    private companion object {
        const val SLIDER_STEPS = 1000
        const val REQ_MIC_CORRECTION = 301
        const val MAX_MIC_CORRECTION_BYTES = 1_000_000
        val LN_MIN = ln(5.0)
        val LN_MAX = ln(3600.0)
    }
}
