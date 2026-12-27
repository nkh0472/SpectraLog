package dev.spectralog.app

import dev.spectralog.R

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.spectralog.BuildConfig
import dev.spectralog.core.dsp.BandPowerIntegrator
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgFormat
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import java.util.Locale
import java.util.UUID

/**
 * Analysis, display and recording preferences. Values are persisted immediately;
 * audio/FFT changes take effect when capture is restarted (MainActivity restarts
 * an active capture when returning from this screen).
 */
class SettingsActivity : LocalizedActivity() {
    private var cfg = AnalysisConfig()
    private var slotLibrary = ConfigSlotLibrary()
    private var slotStatus: TextView? = null
    private var slotList: LinearLayout? = null
    private var loading = true
    private var windowPreview: WindowPreviewView? = null
    private var windowMetrics: TextView? = null
    private var filterPreview: FilterResponseView? = null
    private var filterMetrics: TextView? = null
    private var filterEditButton: Button? = null
    private var colormapPreview: ColormapPreviewView? = null
    private var benchmarkThread: Thread? = null
    private var benchmarkDialog: AlertDialog? = null
    private var micCorrectionStatus: TextView? = null
    private var micWizard: MicCorrectionWizardState? = null
    private var micWizardDialog: AlertDialog? = null
    private var micWizardContent: LinearLayout? = null
    private var micEditor: MicCorrectionEditorState? = null
    private var micEditorDialog: AlertDialog? = null
    private var micEditorContent: LinearLayout? = null
    private var micEditorNotice: String? = null
    private var splWizard: SplOffsetWizardState? = null
    private var splWizardDialog: AlertDialog? = null
    private var splWizardContent: LinearLayout? = null
    private var splWizardConfig: AnalysisConfig? = null
    private var splWizardStatus: TextView? = null
    private var splWizardProgress: ProgressBar? = null
    private var splReferenceField: EditText? = null
    private var splReferenceError: TextView? = null
    private var splWizardNotice: String? = null
    private var pendingSplMeasurement = false
    private var frWizard: FrequencyResponseWizardState? = null
    private var frWizardDialog: AlertDialog? = null
    private var frWizardContent: LinearLayout? = null
    private var frWizardConfig: AnalysisConfig? = null
    private var frWizardStatus: TextView? = null
    private var frWizardProgress: ProgressBar? = null
    private var frWizardNotice: String? = null
    private var frReferenceErrors: MutableList<TextView> = mutableListOf()
    private var frPlayer: FrequencyResponsePlayer? = null
    private var frCaptureActive = false
    private var pendingFrMeasurement = false
    private val frHandler = Handler(Looper.getMainLooper())
    private val frSessionListener = object : AnalysisSession.Listener {
        override fun onFrame(frame: SpectrumFrame, level: LevelSnapshot, sequence: Long) {
            onFrequencyResponseFrame(frame, level)
        }

        override fun onStatus(state: AnalysisSession.State, message: String?) {
            if (state == AnalysisSession.State.ERROR) onFrequencyResponseError(message)
        }
    }
    private val frProgressTask = object : Runnable {
        override fun run() {
            tickFrequencyResponseProgress()
        }
    }
    private val calibrationSessionListener = object : AnalysisSession.Listener {
        override fun onFrame(frame: SpectrumFrame, level: LevelSnapshot, sequence: Long) {
            onCalibrationFrame(level)
        }

        override fun onLoudness(loudness: LoudnessSnapshot) {
            onCalibrationLoudness(loudness)
        }

        override fun onStatus(state: AnalysisSession.State, message: String?) {
            if (state == AnalysisSession.State.ERROR) onCalibrationSessionError(message)
        }
    }
    private var micCorrectionSwitch: Switch? = null
    private var showSplOffsetSwitch: Switch? = null
    private var splOffsetField: EditText? = null
    private var syncingSettingControls = false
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
    private var settingsMode = SettingsMode.SIMPLE
    private var inputDevices: List<InputDeviceInfo> = emptyList()
    private var inputDeviceSpinner: TextView? = null
    private var inputChannelSpinner: TextView? = null
    private var inputChannelNote: TextView? = null
    private val tieredViews = mutableListOf<TieredView>()
    private val sections = mutableListOf<SettingsSection>()
    private data class TieredView(val key: String, val view: View)
    private class SettingsSection(
        val header: TextView,
        val title: String,
        var expanded: Boolean = false,
    ) {
        val children = mutableListOf<View>()
    }
    private val tierKeys: Map<Int, String> = mapOf(
        R.string.pref_language to SettingsTierMap.LANGUAGE,
        R.string.pref_source to SettingsTierMap.SOURCE,
        R.string.pref_input_device to SettingsTierMap.INPUT_DEVICE,
        R.string.pref_input_channel to SettingsTierMap.INPUT_CHANNEL,
        R.string.pref_sample_rate to SettingsTierMap.SAMPLE_RATE,
        R.string.pref_test_signal to SettingsTierMap.TEST_SIGNAL,
        R.string.pref_analysis_mode to SettingsTierMap.ANALYSIS_MODE,
        R.string.pref_fft_size to SettingsTierMap.FFT_SIZE,
        R.string.pref_window to SettingsTierMap.WINDOW,
        R.string.pref_interval to SettingsTierMap.INTERVAL,
        R.string.pref_subtract_dc to SettingsTierMap.SUBTRACT_DC,
        R.string.pref_filter to SettingsTierMap.FILTER,
        R.string.pref_spectrum_averaging to SettingsTierMap.SPECTRUM_AVERAGING,
        R.string.pref_average_frames to SettingsTierMap.AVERAGE_FRAMES,
        R.string.pref_average_tau to SettingsTierMap.AVERAGE_TAU,
        R.string.pref_log_scale to SettingsTierMap.LOG_SCALE,
        R.string.pref_auto_range to SettingsTierMap.AUTO_RANGE,
        R.string.pref_max_hold to SettingsTierMap.MAX_HOLD,
        R.string.pref_max_hold_decay to SettingsTierMap.MAX_HOLD_DECAY,
        R.string.pref_max_hold_decay_rate to SettingsTierMap.MAX_HOLD_DECAY_RATE,
        R.string.pref_smooth_curve to SettingsTierMap.SMOOTH_CURVE,
        R.string.pref_show_peaks to SettingsTierMap.SHOW_PEAKS,
        R.string.pref_show_harmonics to SettingsTierMap.SHOW_HARMONICS,
        R.string.pref_show_loudness to SettingsTierMap.SHOW_LOUDNESS,
        R.string.pref_loudness_method to SettingsTierMap.LOUDNESS_METHOD,
        R.string.pref_show_weighting to SettingsTierMap.SHOW_WEIGHTING,
        R.string.pref_weighting to SettingsTierMap.WEIGHTING,
        R.string.pref_show_spl_offset to SettingsTierMap.SHOW_SPL_OFFSET,
        R.string.pref_spl_offset_db to SettingsTierMap.SPL_OFFSET_DB,
        R.string.pref_mic_correction to SettingsTierMap.MIC_CORRECTION,
        R.string.pref_peak_count to SettingsTierMap.PEAK_COUNT,
        R.string.pref_snap_to_peak to SettingsTierMap.SNAP_TO_PEAK,
        R.string.pref_show_scope to SettingsTierMap.SHOW_SCOPE,
        R.string.pref_show_tuner to SettingsTierMap.SHOW_TUNER,
        R.string.pref_tuner_readout_confidence to SettingsTierMap.TUNER_READOUT_CONFIDENCE,
        R.string.pref_waterfall_time to SettingsTierMap.WATERFALL_TIME,
        R.string.pref_waterfall_guides to SettingsTierMap.WATERFALL_GUIDES,
        R.string.pref_colormap to SettingsTierMap.COLORMAP,
        R.string.pref_keep_screen_on to SettingsTierMap.KEEP_SCREEN_ON,
        R.string.pref_save_capture to SettingsTierMap.SAVE_CAPTURE,
        R.string.pref_save_stats to SettingsTierMap.SAVE_STATS,
        R.string.pref_triggered_recording to SettingsTierMap.TRIGGERED_RECORDING,
        R.string.pref_trigger_threshold to SettingsTierMap.TRIGGER_THRESHOLD,
        R.string.pref_trigger_pre_roll to SettingsTierMap.TRIGGER_PRE_ROLL,
        R.string.pref_trigger_post_roll to SettingsTierMap.TRIGGER_POST_ROLL,
        R.string.pref_segment_duration to SettingsTierMap.SEGMENT_DURATION,
        R.string.pref_segment_size to SettingsTierMap.SEGMENT_SIZE,
        R.string.pref_segment_retention to SettingsTierMap.SEGMENT_RETENTION,
        R.string.pref_extended_stats to SettingsTierMap.EXTENDED_STATS,
        R.string.pref_record_only to SettingsTierMap.RECORD_ONLY,
        R.string.pref_codec to SettingsTierMap.CODEC,
        R.string.pref_cache_files to SettingsTierMap.CACHE_FILES,
        R.string.pref_benchmark to SettingsTierMap.BENCHMARK,
    )
    private val helpMap: Map<Int, Int> = mapOf(
        R.string.pref_source to R.string.help_source,
        R.string.pref_input_device to R.string.help_input_device,
        R.string.pref_input_channel to R.string.help_input_channel,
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
        R.string.pref_tuner_readout_confidence to R.string.help_tuner_readout_confidence,
        R.string.pref_peak_count to R.string.help_peak_count,
        R.string.pref_waterfall_time to R.string.help_waterfall_time,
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
        settingsMode = AppPrefs.storedSettingsMode(this)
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
        buildModeSwitchRow(list)
        list.addView(aboutButton(getString(R.string.settings_first_run_tour)) {
            setResult(
                RESULT_OK,
                Intent().putExtra(EXTRA_ACTION, ACTION_FIRST_RUN_TOUR),
            )
            finish()
        })

        section(list, R.string.section_language)
        val languageLabels = listOf(getString(R.string.language_system_default)) +
            AppLanguages.options.map { it.endonym }
        spinner(
            list,
            R.string.pref_language,
            languageLabels,
            AppLanguages.selectionIndex(AppLocales.effectiveCode(this)),
        ) { index ->
            val code = AppLanguages.codeAtSelection(index)
            if (code != AppLocales.effectiveCode(this)) {
                AppLocales.setLanguage(this, AppLanguages.fromCode(code))
                // Android 13+ recreates activities itself when the per-app
                // locale changes; older releases need this activity to reload.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) recreate()
            }
        }
        list.addView(TextView(this).apply {
            text = getString(R.string.language_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
        })

        section(list, R.string.section_slots)
        val slotStatusView = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
            slotStatus = this
        }
        list.addView(slotStatusView)
        val slotHintView = TextView(this).apply {
            text = getString(R.string.slot_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
        }
        list.addView(slotHintView)
        val saveSlotButton = aboutButton(getString(R.string.action_save_slot)) { showSaveSlotDialog() }
        list.addView(saveSlotButton)
        val restoreDefaultsButton = aboutButton(getString(R.string.slot_action_restore_defaults)) {
            confirmRestoreDefaults()
        }
        list.addView(restoreDefaultsButton)
        val slotListView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            slotList = this
        }
        list.addView(slotListView)
        registerTier(
            SettingsTierMap.SLOTS,
            slotStatusView,
            slotHintView,
            saveSlotButton,
            restoreDefaultsButton,
            slotListView,
        )

        section(list, R.string.section_audio)
        // Inputs the device check proved unusable are hidden; the remaining
        // inputs stay selectable so the user always has a working choice.
        val unavailableSources = AppPrefs.unavailableSources(this)
        val selectableSources = AudioSourceAvailability.selectableSources(
            AppPrefs.sourceOptions,
            unavailableSources,
        )
        val activeSource = AudioSourceAvailability.effectiveSource(
            configured = cfg.source,
            all = AppPrefs.sourceOptions,
            unavailable = unavailableSources,
        )
        // Normally at least one input stays selectable. If every probed input
        // failed, keep the configured one visible so the selector never gets
        // an empty option list.
        val sources = selectableSources.ifEmpty { listOf(activeSource) }
        spinner(
            list,
            R.string.pref_source,
            sources.map { AppPrefs.sourceLabel(this, it) },
            sources.indexOf(activeSource).coerceAtLeast(0),
        ) { index ->
            val picked = sources.getOrNull(index) ?: return@spinner
            update { it.copy(source = picked) }
        }
        if (unavailableSources.isNotEmpty()) {
            val disabled = AppPrefs.sourceOptions
                .filter { AppPrefs.sourcePreset(it) in unavailableSources }
                .map { AppPrefs.sourceLabel(this, it) }
            inputNote(list, SettingsTierMap.SOURCE).apply {
                text = getString(R.string.source_unavailable_note, disabled.joinToString(", "))
            }
        }
        inputDevices = InputDevices.discover(this)
        if (InputSelection.hasRoutes(inputDevices)) {
            inputDeviceSpinner = dynamicSpinner(
                parent = list,
                labelRes = R.string.pref_input_device,
                initialText = inputDeviceLabelText(),
            ) { _ ->
                // Re-discover when opening the chooser so routes connected
                // after this screen was created appear without a restart.
                inputDevices = InputDevices.discover(this)
                val options = buildList {
                    add(getString(R.string.input_system_default))
                    addAll(inputDevices.map { it.label })
                }
                showChoiceDialog(
                    labelRes = R.string.pref_input_device,
                    options = options,
                    selectedIndex = inputDeviceSelectedIndex(),
                ) { index ->
                    val device = inputDevices.getOrNull(index - 1)
                    update { current -> applyInputDevice(current, device) }
                    refreshInputSelectors()
                }
            }
        } else {
            inputNote(list, SettingsTierMap.INPUT_DEVICE).apply {
                text = getString(R.string.input_device_unavailable)
            }
        }
        if (InputSelection.supportsStereo(inputDevices) || cfg.inputChannel != InputChannel.MONO) {
            inputChannelSpinner = dynamicSpinner(
                parent = list,
                labelRes = R.string.pref_input_channel,
                initialText = InputDeviceLabels.channel(this, cfg.inputChannel),
            ) { _ ->
                val options = InputSelection.channelOptions(
                    devices = inputDevices,
                    current = cfg.inputChannel,
                    deviceId = cfg.inputDeviceId,
                )
                showChoiceDialog(
                    labelRes = R.string.pref_input_channel,
                    options = options.map { InputDeviceLabels.channel(this, it) },
                    selectedIndex = options.indexOf(cfg.inputChannel).coerceAtLeast(0),
                ) { index ->
                    val fresh = InputSelection.channelOptions(
                        devices = inputDevices,
                        current = cfg.inputChannel,
                        deviceId = cfg.inputDeviceId,
                    )
                    val channel = fresh.getOrNull(index) ?: InputChannel.MONO
                    update { it.copy(inputChannel = channel) }
                    refreshInputSelectors()
                }
            }
        }
        inputChannelNote = inputNote(list, SettingsTierMap.INPUT_CHANNEL)
        refreshInputSelectors()
        val rates = CapabilityCheckEvaluator.SAMPLE_RATES
        spinner(
            list,
            R.string.pref_sample_rate,
            rates.map { "$it Hz" },
            rates.indexOf(cfg.sampleRate).coerceAtLeast(0),
        ) { index ->
            update { it.copy(sampleRate = rates[index]) }
            refreshFilterPreview()
        }
        toggle(list, R.string.pref_test_signal, cfg.useTestSignal) { v ->
            update { it.copy(useTestSignal = v) }
        }

        section(list, R.string.section_analysis, expanded = true)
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
        val previewView = WindowPreviewView(this)
        windowPreview = previewView
        list.addView(previewView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(100),
        ).apply { topMargin = dp(8) })
        val metricsView = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(6), 0, 0)
        }
        windowMetrics = metricsView
        list.addView(metricsView)
        registerTier(SettingsTierMap.WINDOW, previewView, metricsView)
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
        ) { index ->
            update { it.copy(filter = filters[index]) }
            refreshFilterPreview()
        }
        val filterView = FilterResponseView(this)
        filterPreview = filterView
        list.addView(filterView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(110),
        ).apply { topMargin = dp(8) })
        val filterMetricsView = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(6), 0, 0)
        }
        filterMetrics = filterMetricsView
        list.addView(filterMetricsView)
        val editFilter = Button(this).apply {
            text = getString(R.string.action_edit_filter)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            setOnClickListener { openFilterEditor() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        filterEditButton = editFilter
        list.addView(editFilter)
        registerTier(SettingsTierMap.FILTER, filterView, filterMetricsView, editFilter)
        refreshFilterPreview()
        var averageFramesView: TextView? = null
        var averageTauView: TextView? = null
        fun applyAveragingMode() {
            setControlEnabled(averageFramesView, SettingsRules.spectraAverageFramesEnabled(cfg))
            setControlEnabled(averageTauView, SettingsRules.spectraAverageTauEnabled(cfg))
        }
        val averagingModes = SpectrumAveraging.entries
        spinner(
            list,
            R.string.pref_spectrum_averaging,
            averagingModes.map { UiLabels.spectrumAveraging(this, it) },
            averagingModes.indexOf(cfg.spectrumAveraging).coerceAtLeast(0),
        ) { index ->
            update { it.copy(spectrumAveraging = averagingModes[index]) }
            applyAveragingMode()
        }
        val averageFrames = listOf(2, 4, 8, 16, 32)
        averageFramesView = spinner(
            list,
            R.string.pref_average_frames,
            averageFrames.map { it.toString() },
            averageFrames.indexOf(cfg.spectrumAverageFrames).coerceAtLeast(0),
        ) { index -> update { it.copy(spectrumAverageFrames = averageFrames[index]) } }
        val averageTaus = listOf(50, 100, 250, 500, 1000, 2000, 5000, 10000)
        averageTauView = spinner(
            list,
            R.string.pref_average_tau,
            averageTaus.map { "$it ms" },
            averageTaus.indexOf(cfg.spectrumAverageTauMs).coerceAtLeast(0),
        ) { index -> update { it.copy(spectrumAverageTauMs = averageTaus[index]) } }
        applyAveragingMode()
        val baselineButton = Button(this).apply {
            text = getString(R.string.action_baseline)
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
                setResult(RESULT_OK, Intent().putExtra(EXTRA_ACTION, ACTION_BASELINE))
                finish()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        list.addView(baselineButton)
        val baselineHintView = TextView(this).apply {
            text = getString(R.string.settings_baseline_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
        }
        list.addView(baselineHintView)
        registerTier(SettingsTierMap.BASELINE, baselineButton, baselineHintView)

        section(list, R.string.section_display, expanded = true)
        toggle(list, R.string.pref_log_scale, cfg.logScale) { v -> update { it.copy(logScale = v) } }
        toggle(list, R.string.pref_auto_range, cfg.autoRange) { v ->
            update { it.copy(autoRange = v) }
        }
        var decaySwitch: Switch? = null
        var decayRateField: EditText? = null
        fun applyMaxHoldControls() {
            setToggleEnabled(decaySwitch, SettingsRules.maxHoldDecayEnabled(cfg))
            setControlEnabled(decayRateField, SettingsRules.maxHoldDecayRateEnabled(cfg))
        }
        toggle(list, R.string.pref_max_hold, cfg.maxHold) { v ->
            update { it.copy(maxHold = v) }
            applyMaxHoldControls()
        }
        decaySwitch = toggle(list, R.string.pref_max_hold_decay, cfg.maxHoldDecay) { v ->
            update { it.copy(maxHoldDecay = v) }
            applyMaxHoldControls()
        }
        decayRateField = numberInput(
            list,
            R.string.pref_max_hold_decay_rate,
            cfg.maxHoldDecayDbPerSec,
            0.1f,
            120f,
        ) { v -> update { it.copy(maxHoldDecayDbPerSec = v) } }
        applyMaxHoldControls()
        toggle(list, R.string.pref_smooth_curve, cfg.smoothCurve) { v ->
            update { it.copy(smoothCurve = v) }
        }
        toggle(list, R.string.pref_show_peaks, cfg.showPeaks) { v -> update { it.copy(showPeaks = v) } }
        togglePair(
            list,
            R.string.pref_show_harmonics,
            cfg.showHarmonics,
            { v -> update { it.copy(showHarmonics = v) } },
            R.string.pref_waterfall_guides,
            cfg.showWaterfallGuides,
            { v -> update { it.copy(showWaterfallGuides = v) } },
        )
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
        toggle(list, R.string.pref_tuner_readout_confidence, cfg.tunerReadoutConfidence) { v ->
            update { it.copy(tunerReadoutConfidence = v) }
        }
        toggle(list, R.string.pref_keep_screen_on, cfg.keepScreenOn) { v ->
            update { it.copy(keepScreenOn = v) }
        }

        section(list, R.string.section_levels)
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
        showSplOffsetSwitch = toggle(list, R.string.pref_show_spl_offset, cfg.showSplOffset) { v ->
            update { it.copy(showSplOffset = v) }
        }
        splOffsetField = numberInput(list, R.string.pref_spl_offset_db, cfg.splOffsetDb, -200f, 200f) { v ->
            update { it.copy(splOffsetDb = v) }
        }
        val splWizardButton = Button(this).apply {
            text = getString(R.string.action_spl_offset_wizard)
            isAllCaps = false
            minimumHeight = dp(48)
            setTextColor(color(R.color.accent))
            setOnClickListener { openSplOffsetWizard() }
        }
        list.addView(splWizardButton)
        registerTier(SettingsTierMap.SHOW_SPL_OFFSET, splWizardButton)
        micCorrectionSwitch = toggle(list, R.string.pref_mic_correction, cfg.micCorrectionEnabled) { v ->
            update { it.copy(micCorrectionEnabled = v) }
            updateMicCorrectionStatus()
        }
        val micStatusView = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, 0)
            micCorrectionStatus = this
        }
        list.addView(micStatusView)
        val editCurveButton = Button(this).apply {
            text = getString(R.string.action_edit_frequency_response)
            isAllCaps = false
            minimumHeight = dp(48)
            setTextColor(color(R.color.accent))
            setOnClickListener { openMicCorrectionEditor() }
        }
        list.addView(editCurveButton)
        val micCurveNote = TextView(this).apply {
            text = getString(R.string.calibration_edit_entry_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, 0)
        }
        list.addView(micCurveNote)
        val frWizardButton = Button(this).apply {
            text = getString(R.string.action_frequency_response_guided)
            isAllCaps = false
            minimumHeight = dp(48)
            setTextColor(color(R.color.accent))
            setOnClickListener { openFrequencyResponseWizard() }
        }
        list.addView(frWizardButton)
        registerTier(
            SettingsTierMap.MIC_CORRECTION,
            micStatusView,
            editCurveButton,
            micCurveNote,
            frWizardButton,
        )
        updateMicCorrectionStatus()

        section(list, R.string.section_waterfall)
        timeSpanSlider(list, cfg.waterfallTimeSeconds)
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
        val palettePreview = ColormapPreviewView(this)
        colormapPreview = palettePreview
        list.addView(palettePreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(130),
        ).apply { topMargin = dp(8) })
        palettePreview.setColormap(cfg.colormap)
        registerTier(SettingsTierMap.COLORMAP, palettePreview)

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
        val summaryView = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(10), 0, 0)
            recordingSummary = this
        }
        list.addView(summaryView)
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
        val storageView = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(10), 0, 0)
            storageEstimate = this
        }
        list.addView(storageView)
        registerTier(SettingsTierMap.SAVE_CAPTURE, summaryView, storageView)
        val cacheLimits = AppPrefs.cacheFileOptions
        spinner(
            list,
            R.string.pref_cache_files,
            cacheLimits.map { it.toString() },
            cacheLimits.indexOf(cfg.cacheFileLimit).coerceAtLeast(0),
        ) { index -> update { it.copy(cacheFileLimit = cacheLimits[index]) } }
        val cacheNoteView = TextView(this).apply {
            text = getString(R.string.cache_files_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
        }
        list.addView(cacheNoteView)
        registerTier(SettingsTierMap.CACHE_FILES, cacheNoteView)
        list.addView(TextView(this).apply {
            text = getString(R.string.settings_restart_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(14), 0, dp(4))
        })

        section(list, R.string.section_performance)
        val benchmarkRow = rowLabel(list, R.string.pref_benchmark)
        val benchmarkNoteView = TextView(this).apply {
            text = getString(R.string.benchmark_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(6))
        }
        list.addView(benchmarkNoteView)
        val benchmarkButton = Button(this).apply {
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
        }
        list.addView(benchmarkButton)
        registerTier(SettingsTierMap.BENCHMARK, benchmarkRow, benchmarkNoteView, benchmarkButton)

        section(list, R.string.section_capability)
        val capabilityHintView = TextView(this).apply {
            text = getString(R.string.capability_settings_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(6))
        }
        list.addView(capabilityHintView)
        val capabilityButton = Button(this).apply {
            text = getString(R.string.capability_settings_button)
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
                startActivity(Intent(this@SettingsActivity, CapabilityCheckActivity::class.java))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        list.addView(capabilityButton)
        registerTier(SettingsTierMap.CAPABILITY_CHECK, capabilityHintView, capabilityButton)
        val liveCheckHintView = TextView(this).apply {
            text = getString(R.string.settings_live_check_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(10), 0, dp(6))
        }
        list.addView(liveCheckHintView)
        val liveCheckButton = Button(this).apply {
            text = getString(R.string.live_check_start)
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
                setResult(RESULT_OK, Intent().putExtra(EXTRA_ACTION, ACTION_LIVE_CHECK))
                finish()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        list.addView(liveCheckButton)
        registerTier(SettingsTierMap.LIVE_CHECK, liveCheckHintView, liveCheckButton)

        section(list, R.string.about_title, expanded = true)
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
        list.addView(
            aboutButton(getString(R.string.learning_center_title)) {
                openLearningCenter(null)
            },
        )

        finishSection()
        setContentView(root)
        UiTheme.applySystemBars(this, root)
        loading = false
        updateRecordingSummary(refreshStorage = true)
        refreshSlotUi()
        applySettingsMode()
        maybeOpenRequestedCalibration(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        if (recreateIfLocaleStale()) return
        if (initialResumeDone && !loading) {
            // Re-read the destination when returning to this screen so a
            // volume change before starting a recording is not shown stale.
            updateRecordingSummary(refreshStorage = true)
        }
        initialResumeDone = true
    }

    override fun onPause() {
        super.onPause()
        // A reference measurement runs a foreground capture; never leave the
        // microphone running once this screen is no longer visible.
        if (splWizard?.step == SplOffsetStep.MEASURING) {
            abortSplMeasurement()
            splWizardDialog?.dismiss()
        }
        // The guided frequency-response measurement also plays audio and records;
        // stop both as soon as the screen is left, even during the capture lead-in.
        if (frCaptureActive || frWizard?.step == FrStep.MEASURING) {
            abortFrequencyResponseMeasurement()
            frWizardDialog?.dismiss()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_FR_MEASURE) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            val pending = pendingFrMeasurement
            pendingFrMeasurement = false
            if (!pending) return
            if (granted) {
                startFrequencyResponseMeasurement()
            } else {
                frWizardNotice = getString(R.string.calibration_fr_permission_needed)
                if (frWizardDialog?.isShowing == true) renderFrWizard()
            }
            return
        }
        if (requestCode != REQ_CALIBRATION_MIC) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        val pending = pendingSplMeasurement
        pendingSplMeasurement = false
        if (!pending) return
        if (granted) {
            beginSplMeasurement()
        } else {
            showCalibrationAlert(R.string.calibration_spl_permission_needed)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    /** Disables a dependent control and greys it out, preserving its stored value. */
    private fun setControlEnabled(view: View?, enabled: Boolean) {
        view ?: return
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.4f
    }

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

    private fun filterMaxFrequency(sampleRate: Int): Float =
        (sampleRate.toFloat() * BiquadSpec.MAX_FREQUENCY_RATIO)
            .coerceAtLeast(BiquadSpec.MIN_FREQUENCY_HZ)

    private fun filterHzNumber(hz: Float): String =
        if (hz == hz.roundToInt().toFloat()) {
            hz.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.1f", hz)
        }

    private fun formatSpecNumber(value: Float): String =
        if (value == value.roundToInt().toFloat()) {
            value.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
        }

    private fun refreshFilterPreview() {
        val preview = filterPreview ?: return
        val config = cfg
        preview.setFilter(config.filter, config.customFilterSpec(), config.sampleRate)
        filterEditButton?.visibility =
            if (SettingsTierMap.canEditCustomFilter(config.filter, settingsMode)) {
                View.VISIBLE
            } else {
                View.GONE
            }
        val minHz = BiquadSpec.MIN_FREQUENCY_HZ
        val maxHz = filterMaxFrequency(config.sampleRate)
        val peakText = if (preview.peakGainDb.isFinite()) {
            String.format(Locale.US, "%+.1f dB", preview.peakGainDb)
        } else {
            "—"
        }
        val text = getString(
            R.string.filter_response_metrics,
            peakText,
            AccessibilitySteps.formatFrequency(preview.peakGainFrequencyHz),
            AccessibilitySteps.formatFrequency(minHz),
            AccessibilitySteps.formatFrequency(maxHz),
        )
        filterMetrics?.text = text
        val label = UiLabels.filter(this, config.filter)
        preview.contentDescription =
            "${getString(R.string.filter_response_a11y)} — $label. $text"
    }

    /**
     * Read-only response curve is always visible; only the custom biquad
     * design is editable. Validation keeps the dialog open with an inline
     * message until the values are inside the published ranges.
     */
    private fun openFilterEditor() {
        if (cfg.filter != FilterPreset.CUSTOM) return
        val sampleRate = cfg.sampleRate
        val minHz = BiquadSpec.MIN_FREQUENCY_HZ
        val maxHz = filterMaxFrequency(sampleRate)
        val start = cfg.customFilterSpec()
        var type = start.type
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun addLabel(res: Int) {
            content.addView(TextView(this).apply {
                text = getString(res)
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(10), 0, dp(4))
            })
        }
        addLabel(R.string.filter_type_label)
        val typeView = TextView(this).apply {
            text = "${UiLabels.biquadType(this@SettingsActivity, type)} ▾"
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
        }
        content.addView(typeView)
        addLabel(R.string.filter_frequency_label)
        val freqField = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(color(R.color.text_primary))
            setText(formatSpecNumber(start.frequencyHz))
        }
        content.addView(freqField)
        addLabel(R.string.filter_q_label)
        val qField = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(color(R.color.text_primary))
            setText(formatSpecNumber(start.q))
        }
        content.addView(qField)
        val errorView = TextView(this).apply {
            setTextColor(color(R.color.record_red))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        content.addView(errorView)
        val previewView = FilterResponseView(this)
        content.addView(previewView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(110),
        ).apply { topMargin = dp(8) })
        val previewMetrics = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(6), 0, 0)
        }
        content.addView(previewMetrics)
        val rangeHint = TextView(this).apply {
            text = getString(
                R.string.filter_range_hint,
                filterHzNumber(minHz),
                filterHzNumber(maxHz),
                formatSpecNumber(BiquadSpec.MIN_Q),
                formatSpecNumber(BiquadSpec.MAX_Q),
            )
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(8))
        }
        content.addView(rangeHint)

        fun parseField(field: EditText): Float? =
            field.text.toString().trim().replace(',', '.').toFloatOrNull()

        fun syncPreview() {
            val freq = parseField(freqField) ?: return
            val q = parseField(qField) ?: return
            if (!freq.isFinite() || !q.isFinite()) return
            val sanitized = BiquadSpec(type, freq, q).sanitized(sampleRate)
            previewView.setFilter(FilterPreset.CUSTOM, sanitized, sampleRate)
            val peakText = if (previewView.peakGainDb.isFinite()) {
                String.format(Locale.US, "%+.1f dB", previewView.peakGainDb)
            } else {
                "—"
            }
            val text = getString(
                R.string.filter_response_metrics,
                peakText,
                AccessibilitySteps.formatFrequency(previewView.peakGainFrequencyHz),
                AccessibilitySteps.formatFrequency(minHz),
                AccessibilitySteps.formatFrequency(maxHz),
            )
            previewMetrics.text = text
            val label = UiLabels.filter(this, FilterPreset.CUSTOM)
            previewView.contentDescription =
                "${getString(R.string.filter_response_a11y)} — $label. $text"
        }

        typeView.setOnClickListener {
            val types = BiquadFilter.Type.entries
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle(R.string.filter_type_label)
                .setSingleChoiceItems(
                    types.map { UiLabels.biquadType(this@SettingsActivity, it) }.toTypedArray(),
                    types.indexOf(type).coerceAtLeast(0),
                ) { dialog, which ->
                    type = types[which]
                    typeView.text = "${UiLabels.biquadType(this@SettingsActivity, type)} ▾"
                    errorView.visibility = View.GONE
                    syncPreview()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                errorView.visibility = View.GONE
                syncPreview()
            }
        }
        freqField.addTextChangedListener(watcher)
        qField.addTextChangedListener(watcher)
        syncPreview()

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.filter_edit_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(R.string.slot_action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val freq = parseField(freqField)
                if (freq == null || !freq.isFinite() || freq < minHz || freq > maxHz) {
                    errorView.text = getString(
                        R.string.filter_error_frequency,
                        filterHzNumber(minHz),
                        filterHzNumber(maxHz),
                    )
                    errorView.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                val q = parseField(qField)
                if (q == null || !q.isFinite() ||
                    q < BiquadSpec.MIN_Q || q > BiquadSpec.MAX_Q
                ) {
                    errorView.text = getString(
                        R.string.filter_error_q,
                        formatSpecNumber(BiquadSpec.MIN_Q),
                        formatSpecNumber(BiquadSpec.MAX_Q),
                    )
                    errorView.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                update {
                    it.copy(
                        customFilterType = type,
                        customFilterFrequencyHz = freq,
                        customFilterQ = q,
                    )
                }
                refreshFilterPreview()
                dialog.dismiss()
            }
        }
        dialog.show()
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
            setToggleEnabled(triggeredRecordingSwitch, cfg.saveCapture && !cfg.tunerMode)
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

    /**
     * Reflects a programmatic import result in the switch without re-entering
     * the user-change listener (which would save prefs a second time).
     */
    private fun syncMicCorrectionSwitch() {
        val switch = micCorrectionSwitch ?: return
        if (switch.isChecked == cfg.micCorrectionEnabled) return
        syncingSettingControls = true
        try {
            switch.isChecked = cfg.micCorrectionEnabled
        } finally {
            syncingSettingControls = false
        }
    }

    private fun syncSplOffsetControls() {
        val switch = showSplOffsetSwitch
        val field = splOffsetField
        if (switch == null && field == null) return
        val text = cfg.splOffsetDb.toString()
        if (switch?.isChecked == cfg.showSplOffset &&
            (field == null || field.text?.toString() == text)
        ) {
            return
        }
        syncingSettingControls = true
        try {
            if (switch != null && switch.isChecked != cfg.showSplOffset) {
                switch.isChecked = cfg.showSplOffset
            }
            if (field != null && field.text?.toString() != text) {
                field.setText(text)
                field.setSelection(field.text?.length ?: 0)
            }
        } finally {
            syncingSettingControls = false
        }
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
        if (requestCode == REQ_MIC_CORRECTION_WIZARD) {
            if (resultCode == RESULT_OK) data?.data?.let { handleMicCorrectionWizardFile(it) }
            return
        }
        if (requestCode == REQ_FR_REFERENCE) {
            if (resultCode == RESULT_OK) data?.data?.let { handleFrequencyResponseReferenceFile(it) }
            return
        }
        if (requestCode == REQ_MIC_EDIT_IMPORT) {
            if (resultCode == RESULT_OK) data?.data?.let { handleMicEditorImport(it) }
            return
        }
        if (requestCode == REQ_MIC_EDIT_EXPORT) {
            if (resultCode == RESULT_OK) data?.data?.let { handleMicEditorExport(it) }
            return
        }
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
            // SafUris validates the ACTION_OPEN_DOCUMENT result and constrains
            // the resolved path before opening the provider stream.
            val bytes = SafUris.openInput(contentResolver, uri)?.use { input ->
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
            syncMicCorrectionSwitch()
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

    // --- Optional calibration wizard (TODO K1) --------------------------------

    private fun calibrationText(
        parent: LinearLayout,
        text: String,
        sizeSp: Float = 14f,
        colorRes: Int = R.color.text_primary,
        topPadding: Int = 0,
        bottomPadding: Int = 0,
    ): TextView {
        val view = TextView(this).apply {
            this.text = text
            setTextColor(color(colorRes))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setPadding(0, dp(topPadding), 0, dp(bottomPadding))
            setLineSpacing(0f, 1.1f)
        }
        parent.addView(
            view,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        return view
    }

    private fun calibrationButton(parent: LinearLayout, labelRes: Int, onClick: () -> Unit): Button {
        val button = Button(this).apply {
            text = getString(labelRes)
            isAllCaps = false
            minimumHeight = dp(48)
            setTextColor(color(R.color.accent))
            setOnClickListener { onClick() }
        }
        parent.addView(
            button,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) },
        )
        return button
    }

    /** Formats a frequency value with the dot decimal separator used by the CSV format. */
    private fun calibrationHz(value: Float): String =
        if (value == value.toInt().toFloat()) {
            value.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
        }

    /** Formats a level/gain value; [signed] adds an explicit sign for offsets and gains. */
    private fun calibrationDb(value: Float, signed: Boolean = true): String =
        String.format(Locale.US, if (signed) "%+.2f" else "%.1f", value)

    private fun openMicCorrectionWizard() {
        micWizard = MicCorrectionWizardState()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        micWizardContent = content
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.calibration_mic_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.setOnDismissListener { handleMicWizardDismissed() }
        micWizardDialog = dialog
        renderMicWizard()
    }

    private fun handleMicWizardDismissed() {
        val state = micWizard
        if (state != null && state.step != MicCorrectionWizardState.Step.APPLIED) {
            state.cancel()
        }
        micWizard = null
        micWizardDialog = null
        micWizardContent = null
    }

    private fun renderMicWizard() {
        val content = micWizardContent ?: return
        val state = micWizard ?: return
        content.removeAllViews()
        val preview = state.preview
        if (state.step == MicCorrectionWizardState.Step.PREVIEW && preview != null) {
            renderMicWizardPreview(content, preview)
            return
        }
        calibrationText(content, getString(R.string.calibration_mic_intro))
        calibrationText(content, getString(R.string.calibration_mic_steps), topPadding = 8)
        calibrationText(content, getString(R.string.calibration_mic_format), topPadding = 8)
        calibrationText(
            content,
            getString(R.string.calibration_mic_example_title),
            12f,
            R.color.text_secondary,
            topPadding = 10,
        )
        calibrationText(
            content,
            MicCorrectionCsvValidator.EXAMPLE_CSV.trimEnd(),
            12f,
            R.color.text_secondary,
            topPadding = 4,
        ).apply { typeface = Typeface.MONOSPACE }
        val issue = state.issue
        if (state.step == MicCorrectionWizardState.Step.INVALID && issue != null) {
            calibrationText(content, getString(R.string.calibration_mic_invalid_heading), topPadding = 12)
                .apply { setTextColor(color(R.color.accent)) }
            calibrationText(content, micCorrectionIssueText(issue), 13f, R.color.text_secondary, topPadding = 4)
        }
        calibrationButton(
            content,
            if (state.step == MicCorrectionWizardState.Step.INVALID) {
                R.string.calibration_mic_choose_another
            } else {
                R.string.calibration_mic_choose_file
            },
        ) { pickMicCorrectionWizardFile() }
    }

    private fun renderMicWizardPreview(content: LinearLayout, preview: MicCorrectionCsvPreview) {
        calibrationText(
            content,
            getString(R.string.calibration_mic_preview_heading, preview.displayName),
            15f,
        ).apply { setTypeface(typeface, Typeface.BOLD) }
        calibrationText(
            content,
            getString(R.string.calibration_mic_preview_points, preview.pointCount),
            13f,
            R.color.text_secondary,
            topPadding = 4,
        )
        calibrationText(
            content,
            getString(
                R.string.calibration_mic_preview_range,
                calibrationHz(preview.minFrequencyHz),
                calibrationHz(preview.maxFrequencyHz),
                calibrationDb(preview.minGainDb),
                calibrationDb(preview.maxGainDb),
            ),
            13f,
            R.color.text_secondary,
        )
        val columns = if (preview.frequencyColumn != null && preview.gainColumn != null) {
            getString(
                R.string.calibration_mic_preview_header,
                preview.frequencyColumn,
                preview.gainColumn,
                preview.delimiter.toString(),
            )
        } else {
            getString(R.string.calibration_mic_preview_no_header, preview.delimiter.toString())
        }
        calibrationText(content, columns, 13f, R.color.text_secondary)
        calibrationText(
            content,
            getString(R.string.calibration_mic_preview_sha, preview.sha256),
            11f,
            R.color.text_secondary,
        ).apply { typeface = Typeface.MONOSPACE }
        if (!preview.coversAudibleBand) {
            calibrationText(
                content,
                getString(
                    R.string.calibration_mic_preview_coverage,
                    calibrationHz(preview.minFrequencyHz),
                    calibrationHz(preview.maxFrequencyHz),
                ),
                13f,
                R.color.text_secondary,
                topPadding = 6,
            )
        }
        calibrationText(
            content,
            getString(R.string.calibration_mic_preview_curve_title),
            13f,
            topPadding = 10,
        )
        content.addView(
            CorrectionCurvePreviewView(this).apply { setCurve(preview.curve) },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(150),
            ).apply { topMargin = dp(4) },
        )
        calibrationText(
            content,
            getString(R.string.calibration_mic_preview_table_title),
            13f,
            topPadding = 10,
        )
        val points = preview.previewPoints()
        val table = StringBuilder()
        for (point in points) {
            if (table.isNotEmpty()) table.append('\n')
            table.append(
                getString(
                    R.string.calibration_mic_preview_point,
                    calibrationHz(point.frequencyHz),
                    calibrationDb(point.gainDb),
                ),
            )
        }
        calibrationText(content, table.toString(), 12f, R.color.text_secondary, topPadding = 4)
            .apply { typeface = Typeface.MONOSPACE }
        if (preview.hasHiddenPoints) {
            calibrationText(
                content,
                getString(R.string.calibration_mic_preview_more, preview.pointCount - points.size),
                12f,
                R.color.text_secondary,
                topPadding = 4,
            )
        }
        calibrationButton(content, R.string.calibration_mic_apply) { applyMicCorrectionWizard() }
        calibrationButton(content, R.string.calibration_mic_choose_another) { pickMicCorrectionWizardFile() }
    }

    private fun applyMicCorrectionWizard() {
        val state = micWizard ?: return
        val pending = state.apply() ?: return
        update {
            it.copy(
                micCorrectionEnabled = pending.micCorrectionEnabled,
                micCorrectionCsv = pending.micCorrectionCsv,
                micCorrectionName = pending.micCorrectionName,
            )
        }
        syncMicCorrectionSwitch()
        updateMicCorrectionStatus()
        micWizardDialog?.dismiss()
        Toast.makeText(this, R.string.calibration_mic_applied, Toast.LENGTH_SHORT).show()
    }

    private fun pickMicCorrectionWizardFile() {
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("text/csv", "text/plain", "application/csv", "text/comma-separated-values"),
                ),
            REQ_MIC_CORRECTION_WIZARD,
        )
    }

    private fun handleMicCorrectionWizardFile(uri: Uri) {
        if (micWizard == null) openMicCorrectionWizard()
        val state = micWizard ?: return
        if (!SafUris.isAllowed(uri)) {
            Toast.makeText(
                this,
                getString(R.string.mic_correction_invalid, "unsupported document URI"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        try {
            val bytes = readCalibrationFile(uri)
            val name = queryName(uri) ?: uri.lastPathSegment ?: MicCorrectionCsvValidator.DEFAULT_NAME
            state.load(bytes, name)
            renderMicWizard()
        } catch (t: Throwable) {
            Toast.makeText(
                this,
                getString(R.string.mic_correction_invalid, t.message ?: t.javaClass.simpleName),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** Reads a picked CSV, stopping one byte past the limit so the validator reports it as too large. */
    private fun readCalibrationFile(uri: Uri): ByteArray {
        // SafUris validates the URI and applies the normalized-path guard before
        // opening the provider stream.
        val input = SafUris.openInput(contentResolver, uri)
            ?: throw IllegalArgumentException("no input stream")
        return input.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_MIC_CORRECTION_BYTES) return@use out.toByteArray()
            }
            out.toByteArray()
        }
    }

    private fun micCorrectionIssueText(issue: MicCorrectionIssue): String = when (issue.kind) {
        MicCorrectionIssueKind.EMPTY_FILE -> getString(R.string.calibration_mic_issue_empty)
        MicCorrectionIssueKind.FILE_TOO_LARGE ->
            getString(R.string.calibration_mic_issue_too_large, MAX_MIC_CORRECTION_BYTES / 1_000_000)
        MicCorrectionIssueKind.INVALID_UTF8 -> getString(R.string.calibration_mic_issue_utf8)
        MicCorrectionIssueKind.HEADER_COLUMN_COUNT ->
            getString(R.string.calibration_mic_issue_header_columns, issue.line ?: 1, issue.columnCount)
        MicCorrectionIssueKind.UNKNOWN_FREQUENCY_COLUMN ->
            getString(R.string.calibration_mic_issue_unknown_freq, issue.line ?: 1, issue.columnName)
        MicCorrectionIssueKind.UNSUPPORTED_FREQUENCY_UNIT ->
            getString(R.string.calibration_mic_issue_freq_unit, issue.line ?: 1, issue.columnName)
        MicCorrectionIssueKind.UNKNOWN_GAIN_COLUMN ->
            getString(R.string.calibration_mic_issue_unknown_gain, issue.line ?: 1, issue.columnName)
        MicCorrectionIssueKind.UNSUPPORTED_GAIN_UNIT ->
            getString(R.string.calibration_mic_issue_gain_unit, issue.line ?: 1, issue.columnName)
        MicCorrectionIssueKind.CSV_PARSE_ERROR ->
            getString(R.string.calibration_mic_issue_parse, issue.detail)
        MicCorrectionIssueKind.FREQUENCY_RANGE -> getString(
            R.string.calibration_mic_issue_range,
            calibrationHz(issue.minFrequencyHz),
            calibrationHz(issue.maxFrequencyHz),
            calibrationHz(MicCorrectionCsvValidator.MIN_FREQUENCY_HZ),
            calibrationHz(MicCorrectionCsvValidator.MAX_FREQUENCY_HZ),
        )
    }

    /** Opens the combined view/edit curve screen; CSV import/export lives inside it. */
    private fun openMicCorrectionEditor() {
        if (micEditorDialog != null) return
        val state = MicCorrectionEditorState().apply {
            loadCurrent(cfg.micCorrectionCsv, cfg.micCorrectionName)
        }
        micEditor = state
        micEditorNotice = null
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        micEditorContent = content
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.calibration_edit_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.setOnDismissListener { handleMicEditorDismissed() }
        micEditorDialog = dialog
        renderMicEditor()
    }

    private fun handleMicEditorDismissed() {
        micEditor = null
        micEditorDialog = null
        micEditorContent = null
        micEditorNotice = null
    }

    private fun renderMicEditor() {
        val content = micEditorContent ?: return
        val state = micEditor ?: return
        content.removeAllViews()
        micEditorNotice?.let { notice ->
            calibrationText(content, notice, 13f, R.color.accent, topPadding = 4, bottomPadding = 4)
        }
        state.issue?.let { issue ->
            calibrationText(content, micCorrectionIssueText(issue), 13f, R.color.accent, bottomPadding = 4)
        }
        if (state.isEmpty && state.issue == null) {
            calibrationText(
                content,
                getString(R.string.calibration_edit_empty),
                13f,
                R.color.text_secondary,
                bottomPadding = 4,
            )
        } else {
            calibrationText(
                content,
                getString(R.string.calibration_edit_summary, state.displayName, state.points.size),
                13f,
                R.color.text_secondary,
                bottomPadding = 4,
            )
            val curve = state.curveOrNull()
            if (curve != null) {
                calibrationText(
                    content,
                    getString(R.string.calibration_mic_preview_curve_title),
                    14f,
                    topPadding = 6,
                    bottomPadding = 4,
                )
                content.addView(
                    CorrectionCurvePreviewView(this).apply { setCurve(curve) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)),
                )
                calibrationText(
                    content,
                    getString(
                        R.string.calibration_edit_range,
                        calibrationHz(curve.minFrequencyHz),
                        calibrationHz(curve.maxFrequencyHz),
                    ),
                    12f,
                    R.color.text_secondary,
                    bottomPadding = 4,
                )
            }
            if (state.points.isNotEmpty()) {
                calibrationText(
                    content,
                    getString(R.string.calibration_edit_list_title),
                    14f,
                    topPadding = 6,
                    bottomPadding = 4,
                )
                val shown = minOf(state.points.size, MAX_EDITOR_ROWS)
                for (index in 0 until shown) {
                    val point = state.points[index]
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(44)
                    }
                    row.addView(
                        TextView(this).apply {
                            text = getString(
                                R.string.calibration_edit_point_row,
                                calibrationHz(point.frequencyHz),
                                MicCorrectionEditorState.formatNumber(point.gainDb),
                            )
                            setTextColor(color(R.color.text_primary))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    row.addView(editorRowButton(R.string.calibration_edit_row_edit) {
                        micEditorNotice = null
                        if (micEditor?.beginEdit(index) == true) renderMicEditor()
                    })
                    row.addView(editorRowButton(R.string.calibration_edit_row_delete) {
                        micEditorNotice = null
                        if (micEditor?.removePoint(index) == true) renderMicEditor()
                    })
                    content.addView(row)
                }
                if (state.points.size > shown) {
                    calibrationText(
                        content,
                        getString(R.string.calibration_edit_more, state.points.size - shown),
                        12f,
                        R.color.text_secondary,
                    )
                }
            }
        }
        if (state.editing) {
            renderMicEditorForm(content, state)
        } else {
            calibrationButton(content, R.string.calibration_edit_add) {
                micEditorNotice = null
                if (micEditor?.beginAdd() == true) {
                    renderMicEditor()
                } else {
                    micEditorNotice = getString(R.string.calibration_edit_too_many)
                    renderMicEditor()
                }
            }
        }
        calibrationButton(content, R.string.calibration_edit_import) { pickMicEditorImportFile() }
        calibrationButton(content, R.string.calibration_edit_export) { exportMicEditorCsv() }
        calibrationButton(content, R.string.calibration_edit_apply) { applyMicEditor() }
    }

    private fun renderMicEditorForm(content: LinearLayout, state: MicCorrectionEditorState) {
        val point = state.editingPoint
        calibrationText(
            content,
            getString(
                if (point == null) R.string.calibration_edit_add_title
                else R.string.calibration_edit_edit_title,
            ),
            14f,
            topPadding = 8,
            bottomPadding = 4,
        )
        rowLabel(content, R.string.calibration_edit_frequency_label)
        val hzField = editorField(
            initial = point?.let { MicCorrectionEditorState.formatNumber(it.frequencyHz) } ?: "",
            hint = getString(R.string.calibration_edit_frequency_hint),
            signed = false,
        )
        content.addView(hzField)
        rowLabel(content, R.string.calibration_edit_gain_label)
        val gainField = editorField(
            initial = point?.let { MicCorrectionEditorState.formatNumber(it.gainDb) } ?: "",
            hint = getString(R.string.calibration_edit_gain_hint),
            signed = true,
        )
        content.addView(gainField)
        val error = TextView(this).apply {
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, 0)
            visibility = View.GONE
        }
        content.addView(error)
        calibrationButton(content, R.string.calibration_edit_save) {
            val hz = hzField.text?.toString().orEmpty()
            val gain = gainField.text?.toString().orEmpty()
            if (micEditor?.commit(hz, gain) == true) {
                micEditorNotice = null
                renderMicEditor()
            } else {
                error.text = getString(micEditorErrorRes(micEditor?.editError))
                error.visibility = View.VISIBLE
            }
        }
        calibrationButton(content, R.string.calibration_edit_cancel_point) {
            micEditor?.cancelEdit()
            renderMicEditor()
        }
    }

    private fun editorField(initial: String, hint: String, signed: Boolean): EditText =
        EditText(this).apply {
            setText(initial)
            this.hint = hint
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }

    private fun editorRowButton(labelRes: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = getString(labelRes)
            isAllCaps = false
            minimumHeight = dp(44)
            minimumWidth = dp(48)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setOnClickListener { onClick() }
        }

    private fun micEditorErrorRes(issue: MicCorrectionEditorState.Issue?): Int = when (issue) {
        MicCorrectionEditorState.Issue.FREQUENCY_RANGE -> R.string.calibration_edit_error_frequency
        MicCorrectionEditorState.Issue.GAIN_INVALID -> R.string.calibration_edit_error_gain
        MicCorrectionEditorState.Issue.FREQUENCY_DUPLICATE -> R.string.calibration_edit_error_duplicate
        MicCorrectionEditorState.Issue.TOO_MANY_POINTS -> R.string.calibration_edit_too_many
        null -> R.string.calibration_edit_error_unknown
    }

    private fun applyMicEditor() {
        val state = micEditor ?: return
        val update = state.toUpdate()
        if (update == null) {
            micEditorNotice = getString(
                if (state.points.isEmpty()) R.string.calibration_edit_empty
                else R.string.calibration_edit_need_two_points,
            )
            renderMicEditor()
            return
        }
        update {
            it.copy(
                micCorrectionEnabled = update.micCorrectionEnabled,
                micCorrectionCsv = update.micCorrectionCsv,
                micCorrectionName = update.micCorrectionName,
            )
        }
        syncMicCorrectionSwitch()
        updateMicCorrectionStatus()
        Toast.makeText(this, R.string.calibration_edit_applied, Toast.LENGTH_SHORT).show()
        micEditorDialog?.dismiss()
    }

    @Suppress("DEPRECATION")
    private fun pickMicEditorImportFile() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("text/csv", "text/plain", "application/csv", "text/comma-separated-values"),
                ),
            REQ_MIC_EDIT_IMPORT,
        )
    }

    private fun handleMicEditorImport(uri: Uri) {
        val state = micEditor ?: return
        if (!SafUris.isAllowed(uri)) {
            micEditorNotice = getString(R.string.calibration_edit_import_failed, "unsupported document URI")
            renderMicEditor()
            return
        }
        try {
            val bytes = readCalibrationFile(uri)
            val name = queryName(uri) ?: uri.lastPathSegment ?: MicCorrectionCsvValidator.DEFAULT_NAME
            val loaded = state.loadImport(bytes, name)
            micEditorNotice = if (loaded) {
                null
            } else {
                getString(
                    R.string.calibration_edit_import_failed,
                    state.issue?.let { micCorrectionIssueText(it) } ?: "",
                )
            }
            renderMicEditor()
        } catch (t: Throwable) {
            micEditorNotice = getString(
                R.string.calibration_edit_import_failed,
                t.message ?: t.javaClass.simpleName,
            )
            renderMicEditor()
        }
    }

    @Suppress("DEPRECATION")
    private fun exportMicEditorCsv() {
        val state = micEditor ?: return
        val validation = if (state.canApply) {
            MicCorrectionCsvValidator.validate(state.csvText(), state.displayName)
        } else {
            null
        }
        if (validation !is MicCorrectionValidation.Valid) {
            micEditorNotice = getString(
                if (state.points.isEmpty()) R.string.calibration_edit_empty
                else R.string.calibration_edit_need_two_points,
            )
            renderMicEditor()
            return
        }
        val name = state.displayName.trim().ifEmpty { MicCorrectionCsvValidator.DEFAULT_NAME }
        val title = if (name.endsWith(".csv", ignoreCase = true)) name else "$name.csv"
        try {
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/csv")
                    .putExtra(Intent.EXTRA_TITLE, title),
                REQ_MIC_EDIT_EXPORT,
            )
        } catch (t: Throwable) {
            micEditorNotice = getString(
                R.string.calibration_edit_export_failed,
                t.message ?: t.javaClass.simpleName,
            )
            renderMicEditor()
        }
    }

    private fun handleMicEditorExport(uri: Uri) {
        val state = micEditor ?: return
        if (!SafUris.isAllowed(uri)) {
            micEditorNotice = getString(R.string.calibration_edit_export_failed, "unsupported document URI")
            renderMicEditor()
            return
        }
        try {
            val text = state.csvText()
            val validation = MicCorrectionCsvValidator.validate(text, state.displayName)
            if (validation is MicCorrectionValidation.Invalid) {
                micEditorNotice = getString(
                    R.string.calibration_edit_export_failed,
                    micCorrectionIssueText(validation.issue),
                )
                renderMicEditor()
                return
            }
            val out = SafUris.openOutput(contentResolver, uri)
                ?: throw IllegalArgumentException("no output stream")
            out.bufferedWriter(Charsets.UTF_8).use { writer -> writer.write(text) }
            micEditorNotice = null
            Toast.makeText(this, R.string.calibration_edit_exported, Toast.LENGTH_SHORT).show()
            renderMicEditor()
        } catch (t: Throwable) {
            micEditorNotice = getString(
                R.string.calibration_edit_export_failed,
                t.message ?: t.javaClass.simpleName,
            )
            renderMicEditor()
        }
    }

    private fun openSplOffsetWizard() {
        if (AnalysisSession.isActive()) {
            showCalibrationAlert(R.string.calibration_spl_stop_first)
            return
        }
        if (cfg.useTestSignal) {
            showCalibrationAlert(R.string.calibration_spl_blocked_test_signal)
            return
        }
        if (cfg.tunerMode) {
            showCalibrationAlert(R.string.calibration_spl_blocked_tuner)
            return
        }
        splWizard = SplOffsetWizardState()
        splWizardConfig = cfg
        splWizardNotice = null
        pendingSplMeasurement = false
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        splWizardContent = content
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.calibration_spl_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.setOnDismissListener { handleSplWizardDismissed() }
        splWizardDialog = dialog
        renderSplWizard()
    }

    private fun showCalibrationAlert(messageRes: Int) {
        AlertDialog.Builder(this)
            .setTitle(R.string.calibration_spl_title)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun handleSplWizardDismissed() {
        val state = splWizard
        if (state != null && state.step == SplOffsetStep.MEASURING) abortSplMeasurement()
        if (state != null && state.step != SplOffsetStep.APPLIED) state.cancel()
        splWizard = null
        splWizardDialog = null
        splWizardContent = null
        splWizardConfig = null
        splWizardStatus = null
        splWizardProgress = null
        splReferenceField = null
        splReferenceError = null
        splWizardNotice = null
        pendingSplMeasurement = false
    }

    /** Stops a reference measurement; the microphone must never keep running without a visible wizard. */
    private fun abortSplMeasurement() {
        AnalysisSession.setListener(null)
        AnalysisSession.stopCapture()
        splWizard?.abortMeasurement()
    }

    private fun renderSplWizard() {
        val content = splWizardContent ?: return
        val state = splWizard ?: return
        val config = splWizardConfig ?: cfg
        content.removeAllViews()
        splWizardStatus = null
        splWizardProgress = null
        splReferenceField = null
        splReferenceError = null
        when (state.step) {
            SplOffsetStep.CONFIGURE -> renderSplConfigure(content, state, config)
            SplOffsetStep.MEASURING -> renderSplMeasuring(content, state)
            SplOffsetStep.RESULT -> renderSplResult(content, state, config)
            SplOffsetStep.INVALID -> renderSplInvalid(content, state)
            SplOffsetStep.APPLIED, SplOffsetStep.CANCELLED -> Unit
        }
    }

    private fun splReferenceSourceLabel(source: SplReferenceSource): String = when (source) {
        SplReferenceSource.ACOUSTIC_CALIBRATOR -> getString(R.string.calibration_spl_calibrator)
        SplReferenceSource.EXTERNAL_SPL_METER -> getString(R.string.calibration_spl_meter)
    }

    private fun renderSplConfigure(content: LinearLayout, state: SplOffsetWizardState, config: AnalysisConfig) {
        calibrationText(content, getString(R.string.calibration_spl_intro))
        calibrationText(
            content,
            getString(
                R.string.calibration_spl_config_summary,
                AppPrefs.sourceLabel(this, config.source),
                calibrationHz(config.sampleRate.toFloat()),
                calibrationHz(config.sampleRate / 2f),
                UiLabels.filter(this, config.filter),
                calibrationDb(config.splOffsetDb),
            ),
            13f,
            R.color.text_secondary,
            topPadding = 6,
        )
        calibrationText(
            content,
            getString(R.string.calibration_relation_note),
            12f,
            R.color.text_secondary,
            topPadding = 6,
        )
        splWizardNotice?.let { notice ->
            calibrationText(content, notice, 13f, R.color.accent, topPadding = 8)
        }
        val sources = SplReferenceSource.entries
        calibrationChoice(
            content,
            R.string.calibration_spl_reference,
            sources.map { splReferenceSourceLabel(it) },
            sources.indexOf(state.referenceSource).coerceAtLeast(0),
        ) { index ->
            state.selectReferenceSource(sources[index])
            renderSplWizard()
        }
        if (state.referenceSource == SplReferenceSource.ACOUSTIC_CALIBRATOR) {
            val levels = SplOffsetWizardState.CALIBRATOR_SPL_LEVELS
            calibrationChoice(
                content,
                R.string.calibration_spl_calibrator_level,
                levels.map { getString(R.string.calibration_spl_level_option, calibrationHz(it)) },
                levels.indexOf(state.referenceSplDb).coerceAtLeast(0),
            ) { index -> state.setReferenceSplDb(levels[index]) }
        } else {
            rowLabel(content, R.string.calibration_spl_reference_level)
            val field = EditText(this).apply {
                setText(calibrationHz(state.referenceSplDb))
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setSingleLine(true)
                imeOptions = EditorInfo.IME_ACTION_DONE
                setTextColor(color(R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                hint = getString(R.string.calibration_spl_reference_hint)
            }
            val error = TextView(this).apply {
                setTextColor(color(R.color.accent))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(2), 0, 0)
                visibility = View.GONE
            }
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val parsed = s?.toString()?.trim()?.replace(',', '.')?.toFloatOrNull()
                    if (parsed != null && state.setReferenceSplDb(parsed)) {
                        error.visibility = View.GONE
                    } else {
                        error.text = getString(R.string.calibration_spl_reference_invalid)
                        error.visibility = View.VISIBLE
                    }
                }
            })
            content.addView(
                field,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) },
            )
            content.addView(
                error,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            splReferenceField = field
            splReferenceError = error
        }
        val weightings = AcousticWeighting.entries
        calibrationChoice(
            content,
            R.string.calibration_spl_weighting,
            weightings.map { UiLabels.weighting(this, it) },
            weightings.indexOf(state.weighting).coerceAtLeast(0),
        ) { index -> state.selectWeighting(weightings[index]) }
        calibrationText(
            content,
            getString(R.string.calibration_spl_weighting_note, calibrationHz(config.sampleRate / 2f)),
            12f,
            R.color.text_secondary,
            topPadding = 6,
        )
        calibrationText(
            content,
            getString(R.string.calibration_spl_quality_note),
            12f,
            R.color.text_secondary,
            topPadding = 6,
        )
        calibrationButton(content, R.string.calibration_spl_start) { beginSplMeasurement() }
    }

    private fun beginSplMeasurement() {
        val state = splWizard ?: return
        if (state.step != SplOffsetStep.CONFIGURE) return
        splReferenceField?.let { field ->
            val parsed = field.text?.toString()?.trim()?.replace(',', '.')?.toFloatOrNull()
            if (parsed == null || !state.setReferenceSplDb(parsed)) {
                splReferenceError?.text = getString(R.string.calibration_spl_reference_invalid)
                splReferenceError?.visibility = View.VISIBLE
                return
            }
        }
        val snapshot = splWizardConfig ?: cfg
        if (AnalysisSession.isActive()) {
            showCalibrationAlert(R.string.calibration_spl_stop_first)
            return
        }
        if (snapshot.useTestSignal) {
            showCalibrationAlert(R.string.calibration_spl_blocked_test_signal)
            return
        }
        if (snapshot.tunerMode) {
            showCalibrationAlert(R.string.calibration_spl_blocked_tuner)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingSplMeasurement = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_CALIBRATION_MIC)
            return
        }
        if (!state.startMeasurement(snapshot.sampleRate)) {
            renderSplWizard()
            return
        }
        pendingSplMeasurement = false
        splWizardNotice = null
        AnalysisSession.setListener(calibrationSessionListener)
        // Weighting is read from the config when the capture starts, so the wizard passes a
        // measurement-only copy. Nothing is persisted until the user applies the offset.
        val measurement = if (state.weighting == AcousticWeighting.Z) {
            snapshot
        } else {
            snapshot.copy(showWeighting = true, weighting = state.weighting)
        }
        // recording = false: the wizard only reads levels and never creates files.
        AnalysisSession.startCapture(this, measurement, recording = false)
        renderSplWizard()
    }

    private fun renderSplMeasuring(content: LinearLayout, state: SplOffsetWizardState) {
        calibrationText(content, getString(R.string.calibration_spl_measuring))
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = false
            contentDescription = getString(R.string.calibration_spl_measuring)
        }
        content.addView(
            bar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(12),
            ).apply { topMargin = dp(10) },
        )
        splWizardProgress = bar
        splWizardStatus = calibrationText(content, "", 13f, R.color.text_secondary, topPadding = 6)
        updateSplWizardProgress()
    }

    private fun updateSplWizardProgress() {
        val state = splWizard ?: return
        if (state.step != SplOffsetStep.MEASURING) return
        val elapsed = state.elapsedSeconds()
        val total = ReferenceLevelRecorder.MEASURE_SECONDS
        splWizardProgress?.progress = (100f * elapsed / total).roundToInt().coerceIn(0, 100)
        val level = state.currentLevelDbfs()
        val peak = state.currentPeakDbfs()
        splWizardStatus?.text = if (level == null || peak == null) {
            getString(R.string.calibration_spl_measuring_waiting)
        } else {
            getString(
                R.string.calibration_spl_measuring_status,
                calibrationDb(elapsed, signed = false),
                calibrationDb(total, signed = false),
                calibrationDb(level, signed = false),
                calibrationDb(peak, signed = false),
            )
        }
    }

    private fun renderSplResult(content: LinearLayout, state: SplOffsetWizardState, config: AnalysisConfig) {
        val result = state.result ?: return
        calibrationText(content, getString(R.string.calibration_spl_result_heading), 15f)
            .apply { setTypeface(typeface, Typeface.BOLD) }
        calibrationText(
            content,
            getString(
                R.string.calibration_spl_result_summary,
                calibrationDb(result.referenceSplDb, signed = false),
                calibrationDb(result.measuredDbfs, signed = false),
                UiLabels.weighting(this, result.weighting),
                calibrationDb(result.offsetDb),
            ),
            14f,
            topPadding = 6,
        )
        calibrationText(
            content,
            getString(
                R.string.calibration_spl_result_details,
                calibrationDb(result.peakDbfs, signed = false),
                calibrationDb(result.headroomDb, signed = false),
                calibrationDb(result.stabilitySpreadDb, signed = false),
                calibrationDb(result.durationSeconds, signed = false),
            ),
            13f,
            R.color.text_secondary,
            topPadding = 4,
        )
        result.truePeakDbfs?.let { truePeak ->
            calibrationText(
                content,
                getString(R.string.calibration_spl_result_true_peak, calibrationDb(truePeak, signed = false)),
                13f,
                R.color.text_secondary,
            )
        }
        calibrationText(
            content,
            getString(
                R.string.calibration_spl_caveat,
                AppPrefs.sourceLabel(this, config.source),
                calibrationHz(config.sampleRate.toFloat()),
                calibrationHz(config.sampleRate / 2f),
                UiLabels.weighting(this, result.weighting),
                UiLabels.filter(this, config.filter),
            ),
            12f,
            R.color.text_secondary,
            topPadding = 8,
        )
        calibrationButton(content, R.string.calibration_spl_apply) { confirmSplApply(result, config) }
        calibrationButton(content, R.string.calibration_spl_retry) {
            state.retry()
            renderSplWizard()
        }
    }

    private fun confirmSplApply(result: SplOffsetResult, config: AnalysisConfig) {
        AlertDialog.Builder(this)
            .setTitle(R.string.calibration_spl_confirm_title)
            .setMessage(
                getString(
                    R.string.calibration_spl_confirm_message,
                    calibrationDb(result.offsetDb),
                    AppPrefs.sourceLabel(this, config.source),
                    calibrationHz(config.sampleRate.toFloat()),
                    calibrationDb(config.splOffsetDb),
                ),
            )
            .setPositiveButton(R.string.calibration_spl_confirm_apply) { _, _ -> applySplOffset() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applySplOffset() {
        val state = splWizard ?: return
        val pending = state.confirmApply() ?: return
        update {
            it.copy(
                showSplOffset = pending.showSplOffset,
                splOffsetDb = pending.splOffsetDb,
            )
        }
        syncSplOffsetControls()
        splWizardDialog?.dismiss()
        Toast.makeText(
            this,
            getString(R.string.calibration_spl_applied, calibrationDb(pending.splOffsetDb)),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun renderSplInvalid(content: LinearLayout, state: SplOffsetWizardState) {
        calibrationText(content, getString(R.string.calibration_spl_failure_heading), 15f)
            .apply { setTypeface(typeface, Typeface.BOLD) }
        state.failure?.let { failure ->
            calibrationText(content, splFailureText(failure), 14f, topPadding = 6)
        }
        calibrationButton(content, R.string.calibration_spl_retry) {
            state.retry()
            renderSplWizard()
        }
    }

    private fun splFailureText(failure: SplOffsetFailure): String = when (failure) {
        SplOffsetFailure.INVALID_REFERENCE -> getString(R.string.calibration_spl_failure_invalid_reference)
        SplOffsetFailure.EMPTY -> getString(R.string.calibration_spl_failure_empty)
        SplOffsetFailure.TOO_SHORT -> getString(R.string.calibration_spl_failure_short)
        SplOffsetFailure.TOO_QUIET -> getString(R.string.calibration_spl_failure_quiet)
        SplOffsetFailure.UNSTABLE -> getString(R.string.calibration_spl_failure_unstable)
        SplOffsetFailure.CLIPPED -> getString(R.string.calibration_spl_failure_clipped)
        SplOffsetFailure.LOW_HEADROOM -> getString(R.string.calibration_spl_failure_headroom)
        SplOffsetFailure.NO_WEIGHTED_LEVEL -> getString(R.string.calibration_spl_failure_no_weighted)
        SplOffsetFailure.OFFSET_OUT_OF_RANGE -> getString(R.string.calibration_spl_failure_range)
    }

    private fun onCalibrationFrame(level: LevelSnapshot) {
        val state = splWizard ?: return
        if (state.step != SplOffsetStep.MEASURING) return
        state.addBlock(level.rmsDb, level.peakDb, level.sampleCount)
        if (state.measurementComplete()) {
            completeSplMeasurement()
        } else {
            updateSplWizardProgress()
        }
    }

    private fun onCalibrationLoudness(loudness: LoudnessSnapshot) {
        val state = splWizard ?: return
        if (state.step != SplOffsetStep.MEASURING) return
        state.observeLoudness(loudness.truePeakDb, loudness.weighting?.leqDb)
    }

    private fun completeSplMeasurement() {
        val state = splWizard ?: return
        if (state.step != SplOffsetStep.MEASURING) return
        AnalysisSession.setListener(null)
        AnalysisSession.stopCapture()
        state.finishMeasurement()
        if (splWizardDialog?.isShowing == true) {
            renderSplWizard()
        } else {
            handleSplWizardDismissed()
        }
    }

    private fun onCalibrationSessionError(message: String?) {
        val state = splWizard ?: return
        if (state.step != SplOffsetStep.MEASURING) return
        AnalysisSession.setListener(null)
        AnalysisSession.stopCapture()
        state.abortMeasurement()
        splWizardNotice = getString(R.string.calibration_spl_measure_failed, message ?: "")
        if (splWizardDialog?.isShowing == true) renderSplWizard()
    }

    // --- Guided frequency-response measurement (TODO UX-10) ------------------

    /**
     * Deep link used by the first-run tour. Rotation recreates this activity and
     * re-delivers the intent, so only the initial creation may open the wizard.
     */
    private fun maybeOpenRequestedCalibration(savedInstanceState: Bundle?) {
        if (savedInstanceState != null) return
        val requested = intent.getStringExtra(EXTRA_OPEN_CALIBRATION) ?: return
        if (requested != CALIBRATION_FREQUENCY_RESPONSE) return
        openFrequencyResponseWizard()
    }

    private fun openFrequencyResponseWizard() {
        if (AnalysisSession.isActive()) {
            showFrequencyResponseAlert(R.string.calibration_fr_stop_first)
            return
        }
        if (cfg.useTestSignal) {
            showFrequencyResponseAlert(R.string.calibration_fr_blocked_test_signal)
            return
        }
        if (cfg.tunerMode) {
            showFrequencyResponseAlert(R.string.calibration_fr_blocked_tuner)
            return
        }
        if (!FrequencyResponsePlan.usable(cfg.sampleRate)) {
            showFrequencyResponseAlert(R.string.calibration_fr_blocked_sample_rate)
            return
        }
        frWizard = FrequencyResponseWizardState(cfg.sampleRate, cfg.source)
        frWizardConfig = cfg
        frWizardNotice = null
        pendingFrMeasurement = false
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        frWizardContent = content
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.calibration_fr_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.setOnDismissListener { handleFrWizardDismissed() }
        frWizardDialog = dialog
        renderFrWizard()
    }

    private fun showFrequencyResponseAlert(messageRes: Int) {
        AlertDialog.Builder(this)
            .setTitle(R.string.calibration_fr_title)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun handleFrWizardDismissed() {
        val state = frWizard
        stopFrequencyResponseAudio()
        if (state != null && state.step == FrStep.MEASURING) state.abortMeasurement()
        if (state != null && state.step != FrStep.APPLIED) state.cancel()
        frWizard = null
        frWizardDialog = null
        frWizardContent = null
        frWizardConfig = null
        frWizardStatus = null
        frWizardProgress = null
        frWizardNotice = null
        frReferenceErrors = mutableListOf()
        pendingFrMeasurement = false
        frCaptureActive = false
    }

    /** Stops the stimulus and capture; the microphone and speaker must not run without a visible wizard. */
    private fun stopFrequencyResponseAudio() {
        frHandler.removeCallbacksAndMessages(null)
        frPlayer?.stopAndRelease()
        frPlayer = null
        if (frCaptureActive) {
            AnalysisSession.setListener(null)
            AnalysisSession.stopCapture()
            frCaptureActive = false
        }
    }

    private fun abortFrequencyResponseMeasurement() {
        stopFrequencyResponseAudio()
        frWizard?.abortMeasurement()
    }

    private fun renderFrWizard() {
        val content = frWizardContent ?: return
        val state = frWizard ?: return
        content.removeAllViews()
        frWizardStatus = null
        frWizardProgress = null
        frReferenceErrors = mutableListOf()
        when (state.step) {
            FrStep.SETUP -> renderFrSetup(content, state)
            FrStep.REFERENCE -> renderFrReference(content, state)
            FrStep.MEASURING -> renderFrMeasuring(content, state)
            FrStep.RESULT -> renderFrResult(content, state)
            FrStep.INVALID -> renderFrInvalid(content, state)
            FrStep.APPLIED, FrStep.CANCELLED -> Unit
        }
    }

    private fun bandCentersText(bands: List<FrBand>): String =
        bands.joinToString(", ") { calibrationHz(it.centerHz) }

    private fun renderFrSetup(content: LinearLayout, state: FrequencyResponseWizardState) {
        val config = frWizardConfig ?: cfg
        calibrationText(
            content,
            getString(
                R.string.calibration_fr_reference_config,
                bandCentersText(state.bands),
                calibrationHz(config.sampleRate.toFloat()),
            ),
            13f,
            R.color.text_secondary,
        )
        calibrationText(
            content,
            getString(R.string.calibration_relation_note),
            12f,
            R.color.text_secondary,
            topPadding = 6,
        )
        frWizardNotice?.let { notice ->
            calibrationText(content, notice, 13f, R.color.accent, topPadding = 8)
        }
        frCheckBox(content, R.string.calibration_fr_setup_confirm_reference, state.externalReferenceConfirmed) { }
        frCheckBox(content, R.string.calibration_fr_setup_confirm_placement, state.placementConfirmed) { }
        calibrationButton(content, R.string.calibration_fr_continue) {
            val external = state.externalReferenceConfirmed
            val placement = state.placementConfirmed
            frWizardNotice = null
            if (!state.confirmSetup(external, placement)) {
                frWizardNotice = getString(R.string.calibration_fr_setup_incomplete)
            }
            renderFrWizard()
        }
    }

    /** Checkbox whose state is mirrored into [FrequencyResponseWizardState] as it changes. */
    private fun frCheckBox(
        parent: LinearLayout,
        labelRes: Int,
        checked: Boolean,
        onChanged: (Boolean) -> Unit,
    ): CheckBox {
        val box = CheckBox(this).apply {
            text = getString(labelRes)
            isChecked = checked
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minimumHeight = dp(44)
            setOnCheckedChangeListener { _, value ->
                val state = frWizard ?: return@setOnCheckedChangeListener
                if (state.step != FrStep.SETUP) return@setOnCheckedChangeListener
                // One listener per box would overwrite the other box; this helper is
                // created with the current values, so only the changed one is updated.
                if (labelRes == R.string.calibration_fr_setup_confirm_reference) {
                    state.setSetupConfirmations(value, state.placementConfirmed)
                } else {
                    state.setSetupConfirmations(state.externalReferenceConfirmed, value)
                }
                onChanged(value)
            }
        }
        parent.addView(box)
        return box
    }

    private fun calibrationChoice(
        parent: LinearLayout,
        labelRes: Int,
        options: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ): TextView {
        parent.addView(
            TextView(this).apply {
                text = getString(labelRes)
                setTextColor(color(R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(8), 0, 0)
            },
        )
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
                        dialog.dismiss()
                        onSelected(selected)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        parent.addView(
            view,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )
        return view
    }

    private fun frReferenceModeLabel(mode: FrReferenceMode): String = when (mode) {
        FrReferenceMode.BAND_READINGS -> getString(R.string.calibration_fr_reference_mode_readings)
        FrReferenceMode.CSV_CURVE -> getString(R.string.calibration_fr_reference_mode_csv)
    }

    private fun parseFrNumber(raw: String?): Float? =
        raw?.trim()?.replace(',', '.')?.toFloatOrNull()

    private fun renderFrReference(content: LinearLayout, state: FrequencyResponseWizardState) {
        calibrationText(
            content,
            getString(
                R.string.calibration_fr_reference_config,
                bandCentersText(state.bands),
                calibrationHz(state.sampleRate.toFloat()),
            ),
            13f,
            R.color.text_secondary,
            topPadding = 6,
        )
        frWizardNotice?.let { notice ->
            calibrationText(content, notice, 13f, R.color.accent, topPadding = 8)
        }
        val modes = FrReferenceMode.entries
        calibrationChoice(
            content,
            R.string.calibration_fr_reference_mode,
            modes.map { frReferenceModeLabel(it) },
            modes.indexOf(state.referenceMode).coerceAtLeast(0),
        ) { index ->
            state.selectReferenceMode(modes[index])
            frWizardNotice = null
            renderFrWizard()
        }
        when (state.referenceMode) {
            FrReferenceMode.BAND_READINGS -> renderFrReferenceReadings(content, state)
            FrReferenceMode.CSV_CURVE -> renderFrReferenceCsv(content, state)
        }
        calibrationButton(content, R.string.calibration_fr_start) { beginFrequencyResponseMeasurement() }
        calibrationButton(content, R.string.calibration_fr_back) {
            state.backToSetup()
            frWizardNotice = null
            renderFrWizard()
        }
    }

    private fun renderFrReferenceReadings(content: LinearLayout, state: FrequencyResponseWizardState) {
        calibrationText(
            content,
            getString(R.string.calibration_fr_reference_readings_note),
            12f,
            R.color.text_secondary,
            topPadding = 6,
        )
        val bandCount = state.bands.size
        if (bandCount == 0) return
        val index = state.referenceBandIndex.coerceIn(0, bandCount - 1)
        val band = state.bands[index]
        calibrationText(
            content,
            getString(R.string.calibration_fr_reference_progress, index + 1, bandCount),
            12f,
            R.color.text_secondary,
            topPadding = 8,
        )
        calibrationText(
            content,
            getString(R.string.calibration_fr_reference_band_label, calibrationHz(band.centerHz)),
            14f,
            topPadding = 4,
        )
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            hint = getString(R.string.calibration_fr_reference_band_hint)
            state.referenceReading(index)?.let { setText(calibrationHz(it)) }
        }
        val error = TextView(this).apply {
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, 0)
            visibility = View.GONE
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val parsed = parseFrNumber(s?.toString())
                if (parsed != null && state.setReferenceReading(index, parsed)) {
                    error.visibility = View.GONE
                } else {
                    state.setReferenceReading(index, null)
                    error.text = getString(R.string.calibration_fr_reference_value_invalid)
                    error.visibility = View.VISIBLE
                }
            }
        })
        content.addView(
            field,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )
        content.addView(
            error,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        frReferenceErrors.add(error)
        val previous = calibrationButton(content, R.string.calibration_fr_reference_previous) {
            if (state.previousReferenceBand()) {
                frWizardNotice = null
                renderFrWizard()
            }
        }
        previous.isEnabled = index > 0
        val next = calibrationButton(content, R.string.calibration_fr_reference_next) {
            if (state.nextReferenceBand()) {
                frWizardNotice = null
                renderFrWizard()
            }
        }
        next.isEnabled = index < bandCount - 1
    }

    private fun renderFrReferenceCsv(content: LinearLayout, state: FrequencyResponseWizardState) {
        calibrationText(
            content,
            getString(R.string.calibration_fr_reference_csv_note),
            12f,
            R.color.text_secondary,
            topPadding = 6,
        )
        state.referenceCsvIssue?.let { issue ->
            calibrationText(content, getString(R.string.calibration_fr_reference_csv_invalid), 13f)
                .apply { setTextColor(color(R.color.accent)) }
            calibrationText(
                content,
                micCorrectionIssueText(issue),
                13f,
                R.color.text_secondary,
                topPadding = 4,
            )
        }
        state.referenceCurve?.let { reference ->
            calibrationText(
                content,
                getString(
                    R.string.calibration_fr_reference_csv_loaded,
                    reference.displayName,
                    reference.curve.points.size,
                    calibrationHz(reference.curve.minFrequencyHz),
                    calibrationHz(reference.curve.maxFrequencyHz),
                ),
                13f,
                R.color.text_secondary,
                topPadding = 6,
            )
            val missing = state.referenceCoverageMissingHz
            if (missing.isNotEmpty()) {
                calibrationText(
                    content,
                    getString(
                        R.string.calibration_fr_reference_csv_coverage,
                        bandCentersText(state.bands),
                        missing.joinToString(", ") { calibrationHz(it) },
                    ),
                    13f,
                    R.color.accent,
                    topPadding = 4,
                )
            }
        }
        calibrationButton(content, R.string.calibration_fr_reference_choose_csv) { pickFrequencyResponseReferenceFile() }
    }

    private fun pickFrequencyResponseReferenceFile() {
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("text/csv", "text/plain", "application/csv", "text/comma-separated-values"),
                ),
            REQ_FR_REFERENCE,
        )
    }

    private fun handleFrequencyResponseReferenceFile(uri: Uri) {
        val state = frWizard ?: return
        if (state.step != FrStep.REFERENCE) return
        if (!SafUris.isAllowed(uri)) {
            Toast.makeText(
                this,
                getString(R.string.calibration_fr_reference_file_error, "unsupported document URI"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        try {
            val bytes = readCalibrationFile(uri)
            val name = queryName(uri) ?: uri.lastPathSegment ?: FrReferenceCsv.DEFAULT_NAME
            state.useReferenceCsv(bytes, name)
            frWizardNotice = null
            renderFrWizard()
        } catch (t: Throwable) {
            Toast.makeText(
                this,
                getString(R.string.calibration_fr_reference_file_error, t.message ?: t.javaClass.simpleName),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun beginFrequencyResponseMeasurement() {
        val state = frWizard ?: return
        if (state.step != FrStep.REFERENCE) return
        if (!state.referenceReady()) {
            frWizardNotice = getString(R.string.calibration_fr_reference_incomplete)
            renderFrWizard()
            return
        }
        val snapshot = frWizardConfig ?: cfg
        if (AnalysisSession.isActive()) {
            showFrequencyResponseAlert(R.string.calibration_fr_stop_first)
            return
        }
        if (snapshot.useTestSignal) {
            showFrequencyResponseAlert(R.string.calibration_fr_blocked_test_signal)
            return
        }
        if (snapshot.tunerMode) {
            showFrequencyResponseAlert(R.string.calibration_fr_blocked_tuner)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingFrMeasurement = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_FR_MEASURE)
            return
        }
        startFrequencyResponseMeasurement()
    }

    private fun startFrequencyResponseMeasurement() {
        val state = frWizard ?: return
        if (state.step != FrStep.REFERENCE) return
        val snapshot = frWizardConfig ?: cfg
        pendingFrMeasurement = false
        frWizardNotice = null
        val stimulus = FrequencyResponseStimulus.create(snapshot.sampleRate, state.bands)
        if (stimulus == null) {
            frWizardNotice = getString(R.string.calibration_fr_measure_failed, "no stimulus")
            renderFrWizard()
            return
        }
        // Measurement-only copy: the wizard forces a plain FFT with no filter,
        // averaging, tuner or mic correction so the captured levels describe the
        // raw input. Nothing is persisted until the user confirms the result.
        val measurement = snapshot.copy(
            analysisMode = AnalysisMode.FFT,
            fftSize = FrequencyResponseWizardState.MEASUREMENT_FFT_SIZE,
            window = FrequencyResponseWizardState.MEASUREMENT_WINDOW,
            intervalMs = 25,
            filter = FilterPreset.NONE,
            useTestSignal = false,
            tunerMode = false,
            showTuner = false,
            showWeighting = false,
            micCorrectionEnabled = false,
            spectrumAveraging = SpectrumAveraging.NONE,
            recordOnly = false,
            subtractDc = true,
        )
        stopFrequencyResponseAudio()
        AnalysisSession.setListener(frSessionListener)
        try {
            // recording = false: the wizard only analyses the input and writes no files.
            AnalysisSession.startCapture(this, measurement, recording = false)
            frCaptureActive = true
        } catch (t: Throwable) {
            AnalysisSession.setListener(null)
            frWizardNotice = getString(
                R.string.calibration_fr_measure_failed,
                t.message ?: t.javaClass.simpleName,
            )
            renderFrWizard()
            return
        }
        // Let the capture worker open the microphone before playback starts; the
        // tick anchors the timeline and starts the stimulus once capture is live.
        frHandler.postDelayed({
            val current = frWizard ?: return@postDelayed
            if (!frCaptureActive || current.step != FrStep.REFERENCE) return@postDelayed
            val anchor = SystemClock.elapsedRealtime()
            if (!current.startMeasurement(anchor)) {
                stopFrequencyResponseAudio()
                renderFrWizard()
                return@postDelayed
            }
            val player = FrequencyResponsePlayer()
            val started = player.start(
                sampleRate = snapshot.sampleRate,
                samples = stimulus.samples,
                onError = { message -> onFrequencyResponsePlaybackError(message) },
            )
            if (!started) {
                stopFrequencyResponseAudio()
                current.abortMeasurement()
                frWizardNotice = getString(R.string.calibration_fr_playback_failed, "start failed")
                if (frWizardDialog?.isShowing == true) renderFrWizard()
                return@postDelayed
            }
            frPlayer = player
            if (frWizardDialog?.isShowing == true) renderFrWizard()
            frHandler.post(frProgressTask)
        }, FR_CAPTURE_LEAD_IN_MS)
    }

    private fun renderFrMeasuring(content: LinearLayout, state: FrequencyResponseWizardState) {
        calibrationText(content, getString(R.string.calibration_fr_measuring))
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = false
            contentDescription = getString(R.string.calibration_fr_measuring)
        }
        content.addView(
            bar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(12),
            ).apply { topMargin = dp(10) },
        )
        frWizardProgress = bar
        frWizardStatus = calibrationText(content, "", 13f, R.color.text_secondary, topPadding = 6)
        updateFrequencyResponseProgress()
        calibrationButton(content, R.string.calibration_fr_stop) {
            abortFrequencyResponseMeasurement()
            frWizardNotice = getString(R.string.calibration_fr_stopped)
            renderFrWizard()
        }
    }

    private fun updateFrequencyResponseProgress() {
        val state = frWizard ?: return
        if (state.step != FrStep.MEASURING) return
        val elapsed = state.wallElapsedSeconds(SystemClock.elapsedRealtime())
        val total = state.timeline.totalSeconds
        frWizardProgress?.progress = (100f * elapsed / total).roundToInt().coerceIn(0, 100)
        val bandIndex = state.currentBandIndex(elapsed)
        val phase = when {
            elapsed <= state.timeline.noiseSeconds -> getString(R.string.calibration_fr_measuring_noise)
            bandIndex >= 0 -> getString(
                R.string.calibration_fr_measuring_band,
                calibrationHz(state.bands[bandIndex].centerHz),
            )
            else -> getString(R.string.calibration_fr_measuring_gap)
        }
        frWizardStatus?.text = getString(
            R.string.calibration_fr_measuring_status,
            phase,
            calibrationDb(elapsed, signed = false),
            calibrationDb(total, signed = false),
            calibrationDb(state.currentPeakDbfs(), signed = false),
        )
    }

    private fun tickFrequencyResponseProgress() {
        val state = frWizard ?: return
        if (state.step != FrStep.MEASURING) return
        val elapsed = state.wallElapsedSeconds(SystemClock.elapsedRealtime())
        updateFrequencyResponseProgress()
        if (elapsed > state.timeline.totalSeconds + FR_HANG_GRACE_SECONDS) {
            // Playback finished but the expected frames never arrived.
            onFrequencyResponseError(null)
            return
        }
        frHandler.postDelayed(frProgressTask, 100)
    }

    private fun onFrequencyResponseFrame(frame: SpectrumFrame, level: LevelSnapshot) {
        val state = frWizard ?: return
        if (state.step != FrStep.MEASURING) return
        if (frame.sampleRate != state.sampleRate ||
            frame.fftSize != FrequencyResponseWizardState.MEASUREMENT_FFT_SIZE ||
            frame.analysisMode != AnalysisMode.FFT ||
            !frame.isUniformFft
        ) {
            return
        }
        val bands = state.bands
        val levels = FloatArray(bands.size) { index ->
            val band = bands[index]
            try {
                BandPowerIntegrator.integrateBand(
                    frame,
                    FrequencyResponseWizardState.MEASUREMENT_WINDOW,
                    band.minHz,
                    band.maxHz,
                ).dbfs ?: Float.NaN
            } catch (_: IllegalArgumentException) {
                Float.NaN
            }
        }
        state.addFrame(levels, level.peakDb, frame.timestampMs)
        if (state.measurementComplete()) {
            completeFrequencyResponseMeasurement()
        } else {
            updateFrequencyResponseProgress()
        }
    }

    private fun completeFrequencyResponseMeasurement() {
        val state = frWizard ?: return
        if (state.step != FrStep.MEASURING) return
        stopFrequencyResponseAudio()
        state.finishMeasurement()
        if (frWizardDialog?.isShowing == true) {
            renderFrWizard()
        } else {
            handleFrWizardDismissed()
        }
    }

    private fun onFrequencyResponseError(message: String?) {
        val state = frWizard ?: return
        if (state.step != FrStep.MEASURING) {
            // The capture failed during the lead-in, while the wizard still showed the reference step.
            if (!frCaptureActive) return
            stopFrequencyResponseAudio()
            frWizardNotice = if (message == null) {
                getString(R.string.calibration_fr_no_frames)
            } else {
                getString(R.string.calibration_fr_measure_failed, message)
            }
            if (frWizardDialog?.isShowing == true) renderFrWizard()
            return
        }
        stopFrequencyResponseAudio()
        state.abortMeasurement()
        frWizardNotice = if (message == null) {
            getString(R.string.calibration_fr_no_frames)
        } else {
            getString(R.string.calibration_fr_measure_failed, message)
        }
        if (frWizardDialog?.isShowing == true) renderFrWizard()
    }

    private fun onFrequencyResponsePlaybackError(message: String) {
        val state = frWizard ?: return
        if (state.step != FrStep.MEASURING) return
        stopFrequencyResponseAudio()
        state.abortMeasurement()
        frWizardNotice = getString(R.string.calibration_fr_playback_failed, message)
        if (frWizardDialog?.isShowing == true) renderFrWizard()
    }

    private fun renderFrResult(content: LinearLayout, state: FrequencyResponseWizardState) {
        val result = state.result ?: return
        val bands = result.bands
        val firstHz = calibrationHz(bands.first().centerHz)
        val lastHz = calibrationHz(bands.last().centerHz)
        val sourceLabel = AppPrefs.sourceLabel(this, result.source)
        calibrationText(content, getString(R.string.calibration_fr_result_heading))
        calibrationText(
            content,
            getString(
                R.string.calibration_fr_result_summary,
                bands.size,
                firstHz,
                lastHz,
                sourceLabel,
                calibrationHz(result.sampleRate.toFloat()),
                calibrationDb(result.minCorrectionDb),
                calibrationDb(result.maxCorrectionDb),
            ),
            13f,
            R.color.text_secondary,
            topPadding = 6,
        )
        calibrationText(content, getString(R.string.calibration_fr_result_table_title), 14f, topPadding = 12)
        for (band in bands) {
            val hz = calibrationHz(band.centerHz)
            calibrationText(
                content,
                getString(
                    R.string.calibration_fr_result_band_response,
                    hz,
                    calibrationDb(band.responseDb),
                    calibrationDb(band.correctionDb),
                ),
                13f,
                topPadding = 6,
            )
        }
        calibrationText(content, getString(R.string.calibration_fr_result_curve_title), 14f, topPadding = 12)
        content.addView(
            CorrectionCurvePreviewView(this).apply { setCurve(result.curve) },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(160),
            ).apply { topMargin = dp(6) },
        )
        calibrationButton(content, R.string.calibration_fr_apply) { confirmFrApply() }
        calibrationButton(content, R.string.calibration_fr_retry) {
            state.retry()
            renderFrWizard()
        }
    }

    private fun confirmFrApply() {
        val state = frWizard ?: return
        if (state.step != FrStep.RESULT) return
        val result = state.result ?: return
        val bands = result.bands
        AlertDialog.Builder(this)
            .setTitle(R.string.calibration_fr_confirm_title)
            .setMessage(
                getString(
                    R.string.calibration_fr_confirm_message,
                    bands.size,
                    calibrationHz(bands.first().centerHz),
                    calibrationHz(bands.last().centerHz),
                    calibrationDb(result.minCorrectionDb),
                    calibrationDb(result.maxCorrectionDb),
                    AppPrefs.sourceLabel(this, result.source),
                ),
            )
            .setPositiveButton(R.string.calibration_fr_confirm_apply) { _, _ ->
                applyFrequencyResponseResult()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyFrequencyResponseResult() {
        val state = frWizard ?: return
        val pending = state.confirmApply() ?: return
        update {
            it.copy(
                micCorrectionEnabled = pending.micCorrectionEnabled,
                micCorrectionCsv = pending.micCorrectionCsv,
                micCorrectionName = pending.micCorrectionName,
            )
        }
        frWizardConfig = cfg
        syncMicCorrectionSwitch()
        updateMicCorrectionStatus()
        Toast.makeText(this, R.string.calibration_fr_applied, Toast.LENGTH_SHORT).show()
        frWizardDialog?.dismiss()
    }

    private fun renderFrInvalid(content: LinearLayout, state: FrequencyResponseWizardState) {
        val failure = state.failure ?: return
        calibrationText(content, getString(R.string.calibration_fr_failure_heading))
        calibrationText(
            content,
            frFailureText(failure, state.bands),
            14f,
            topPadding = 6,
        )
        frWizardNotice?.let { notice ->
            calibrationText(content, notice, 13f, R.color.accent, topPadding = 8)
        }
        calibrationButton(content, R.string.calibration_fr_retry) {
            state.retry()
            frWizardNotice = null
            renderFrWizard()
        }
    }

    private fun frFailureBandLabel(failure: FrFailure, bands: List<FrBand>): String {
        val index = failure.bandIndex
        if (index < 0 || index >= bands.size) return ""
        return calibrationHz(bands[index].centerHz)
    }

    private fun frFailureText(failure: FrFailure, bands: List<FrBand>): String {
        val band = frFailureBandLabel(failure, bands)
        val value = failure.valueDb
        val safeValue = if (value.isFinite()) value else 0f
        return when (failure.kind) {
            FrFailureKind.TOO_SHORT -> getString(R.string.calibration_fr_failure_short)
            FrFailureKind.NOISE_UNMEASURED -> getString(R.string.calibration_fr_failure_noise)
            FrFailureKind.MISSING_BAND -> getString(R.string.calibration_fr_failure_missing, band)
            FrFailureKind.QUIET_BAND ->
                getString(R.string.calibration_fr_failure_quiet, band, calibrationDb(safeValue, signed = false))
            FrFailureKind.NOISY_BAND ->
                getString(R.string.calibration_fr_failure_noisy, band, calibrationDb(safeValue, signed = false))
            FrFailureKind.CLIPPED ->
                getString(R.string.calibration_fr_failure_clipped, calibrationDb(safeValue, signed = false))
            FrFailureKind.LOW_HEADROOM ->
                getString(R.string.calibration_fr_failure_headroom, calibrationDb(safeValue, signed = false))
            FrFailureKind.UNSTABLE_BAND ->
                getString(R.string.calibration_fr_failure_unstable, band, calibrationDb(safeValue, signed = false))
            FrFailureKind.NO_REFERENCE -> getString(R.string.calibration_fr_failure_reference)
            FrFailureKind.CORRECTION_OUT_OF_RANGE ->
                getString(R.string.calibration_fr_failure_range, band, calibrationDb(safeValue))
            FrFailureKind.CSV_GENERATION_FAILED -> getString(R.string.calibration_fr_failure_csv)
        }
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
        content.addView(aboutButton(getString(R.string.about_feedback)) {
            runCatching {
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/nkh0472/SpectraLog/issues/new"),
                    ),
                )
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

    private fun buildModeSwitchRow(parent: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
        }
        val label = TextView(this).apply {
            text = getString(R.string.pref_simple_mode)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, dp(8))
        }
        row.addView(
            label,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val switch = Switch(this).apply {
            contentDescription = getString(R.string.pref_simple_mode)
            isChecked = settingsMode == SettingsMode.SIMPLE
            setOnCheckedChangeListener { _, checked ->
                if (loading || syncingSettingControls) return@setOnCheckedChangeListener
                applySettingsModeChoice(if (checked) SettingsMode.SIMPLE else SettingsMode.PROFESSIONAL)
            }
        }
        label.setOnClickListener { if (switch.isEnabled) switch.toggle() }
        row.addView(switch)
        parent.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        parent.addView(TextView(this).apply {
            text = getString(R.string.settings_mode_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(4))
        })
    }

    private fun applySettingsModeChoice(mode: SettingsMode) {
        if (mode == settingsMode) return
        settingsMode = mode
        AppPrefs.storeSettingsMode(this, mode)
        applySettingsMode()
    }

    /** Show tiered views allowed by [settingsMode] and hide sections with nothing visible. */
    private fun applySettingsMode() {
        val tierByView = tieredViews.associate { it.view to it.key }
        for (section in sections) {
            val hasVisibleTier = section.children.any { child ->
                val key = tierByView[child]
                key == null || SettingsTierMap.isVisible(key, settingsMode)
            }
            section.header.visibility = if (hasVisibleTier) View.VISIBLE else View.GONE
            for (child in section.children) {
                val key = tierByView[child]
                val allowed = hasVisibleTier && section.expanded &&
                    (key == null || SettingsTierMap.isVisible(key, settingsMode))
                val selfHidden = key == null && child === recordingValidation && child.text.isEmpty()
                val customFilterEditAllowed = child !== filterEditButton ||
                    SettingsTierMap.canEditCustomFilter(cfg.filter, settingsMode)
                child.visibility = if (allowed && !selfHidden && customFilterEditAllowed) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            }
        }
    }

    private fun registerTier(key: String, vararg views: View) {
        for (view in views) tieredViews += TieredView(key, view)
    }

    private fun tierKeyFor(labelRes: Int): String =
        tierKeys[labelRes] ?: error("No settings tier for ${resources.getResourceEntryName(labelRes)}")

    private fun setToggleEnabled(switch: Switch?, enabled: Boolean) {
        switch ?: return
        (switch.tag as? View)?.let { row ->
            row.isEnabled = enabled
            row.alpha = if (enabled) 1f else 0.4f
        }
        switch.isEnabled = enabled
    }

    private fun confirmRestoreDefaults() {
        AlertDialog.Builder(this)
            .setTitle(R.string.slot_restore_defaults_confirm_title)
            .setMessage(R.string.slot_restore_defaults_confirm_message)
            .setPositiveButton(R.string.slot_action_restore_defaults) { _, _ -> restoreDefaults() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun restoreDefaults() {
        val defaults = AppPrefs.defaultConfig(this)
        val session = SlotSwitchPolicy.session(
            capturing = AnalysisSession.state == AnalysisSession.State.CAPTURING,
            recording = AnalysisSession.recording,
            replaying = AnalysisSession.state == AnalysisSession.State.REPLAYING,
        )
        when (SlotSwitchPolicy.decide(session, cfg.requiresRestart(defaults))) {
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
        val needsRestart = cfg.requiresRestart(defaults)
        cfg = defaults
        AppPrefs.save(this, cfg)
        slotLibrary = slotLibrary.clearActive()
        ConfigSlotStore.save(this, slotLibrary)
        Toast.makeText(
            this,
            if (needsRestart) R.string.slot_defaults_restored_restart else R.string.slot_defaults_restored,
            Toast.LENGTH_LONG,
        ).show()
        recreate()
    }

    private fun section(parent: LinearLayout, titleRes: Int, expanded: Boolean = false) {
        finishSection()
        val title = getString(titleRes)
        val header = TextView(this).apply {
            text = "${if (expanded) "▾" else "▸"} $title"
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(18), 0, dp(6))
            isClickable = true
            isFocusable = true
        }
        val section = SettingsSection(header, title, expanded)
        header.setOnClickListener { toggleSection(section) }
        parent.addView(header)
        sections += section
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
        applySettingsMode()
    }

    private fun rowLabel(parent: LinearLayout, labelRes: Int): LinearLayout {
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
        return row
    }

    private fun spinner(
        parent: LinearLayout,
        labelRes: Int,
        options: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ): TextView {
        val row = rowLabel(parent, labelRes)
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
        registerTier(tierKeyFor(labelRes), row, view)
        return view
    }

    /**
     * Spinner whose options are computed when it is opened. Used for input
     * routes/channels because available routes can change with a device change
     * and channel choices depend on the selected route's stereo capability.
     */
    private fun dynamicSpinner(
        parent: LinearLayout,
        labelRes: Int,
        initialText: String,
        onClick: (TextView) -> Unit,
    ): TextView {
        val row = rowLabel(parent, labelRes)
        val view = TextView(this).apply {
            text = "$initialText ▾"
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
            setOnClickListener { onClick(this) }
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4) }
        parent.addView(view, lp)
        registerTier(tierKeyFor(labelRes), row, view)
        return view
    }

    private fun showChoiceDialog(
        labelRes: Int,
        options: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ) {
        if (options.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(labelRes)
            .setSingleChoiceItems(
                options.toTypedArray(),
                selectedIndex.coerceIn(0, options.size - 1),
            ) { dialog, which ->
                if (!loading) onSelected(which)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun inputNote(parent: LinearLayout, tier: String): TextView {
        val view = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(2))
        }
        parent.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        registerTier(tier, view)
        return view
    }

    private fun inputDeviceLabelText(): String {
        if (cfg.inputDeviceId == InputSelection.SYSTEM_DEFAULT_ID) {
            return getString(R.string.input_system_default)
        }
        val device = inputDevices.firstOrNull { it.id == cfg.inputDeviceId }
        if (device != null) return device.label
        val requested = cfg.inputDeviceName.ifBlank { "#${cfg.inputDeviceId}" }
        return getString(R.string.input_device_missing, requested)
    }

    private fun inputDeviceSelectedIndex(): Int {
        val index = inputDevices.indexOfFirst { it.id == cfg.inputDeviceId }
        return if (index >= 0) index + 1 else 0
    }

    private fun applyInputDevice(current: AnalysisConfig, device: InputDeviceInfo?): AnalysisConfig {
        val id = device?.id ?: InputSelection.SYSTEM_DEFAULT_ID
        return current.copy(
            inputDeviceId = id,
            inputDeviceName = device?.label.orEmpty(),
            inputChannel = InputSelection.reconcileChannel(
                devices = inputDevices,
                deviceId = id,
                requested = current.inputChannel,
            ),
        )
    }

    private fun refreshInputSelectors() {
        inputDeviceSpinner?.text = "${inputDeviceLabelText()} ▾"
        inputChannelSpinner?.text =
            "${InputDeviceLabels.channel(this, cfg.inputChannel)} ▾"
        inputChannelNote?.text = when {
            InputSelection.supportsStereo(inputDevices, cfg.inputDeviceId) -> ""
            cfg.inputChannel != InputChannel.MONO -> getString(
                R.string.input_channel_fallback_note,
                InputDeviceLabels.channel(this, cfg.inputChannel),
            )
            else -> getString(R.string.input_channel_unavailable)
        }
    }

    private fun togglePair(
        parent: LinearLayout,
        leftLabelRes: Int,
        leftChecked: Boolean,
        leftOnChange: (Boolean) -> Unit,
        rightLabelRes: Int,
        rightChecked: Boolean,
        rightOnChange: (Boolean) -> Unit,
    ) {
        val stacked = SettingsLayout.togglePairStacks(
            screenWidthPx = resources.displayMetrics.widthPixels,
            density = resources.displayMetrics.density,
            fontScale = resources.configuration.fontScale,
        )
        val row = LinearLayout(this).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            minimumHeight = dp(48)
        }
        fun addColumn(labelRes: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), if (stacked) 0 else dp(8), dp(4))
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
            }
            val label = TextView(this).apply {
                text = getString(labelRes)
                setTextColor(color(R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = if (stacked) Int.MAX_VALUE else 3
                setPadding(0, dp(4), 0, dp(4))
            }
            header.addView(
                label,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            helpMap[labelRes]?.let { helpRes ->
                header.addView(helpIcon(labelRes, helpRes))
            }
            val switch = Switch(this).apply {
                contentDescription = getString(labelRes)
                isChecked = checked
                tag = column
                minimumHeight = dp(48)
                setOnCheckedChangeListener { _, isChecked ->
                    if (!loading && !syncingSettingControls) onChange(isChecked)
                }
            }
            label.setOnClickListener { if (switch.isEnabled) switch.toggle() }
            header.addView(switch)
            column.addView(
                header,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            row.addView(
                column,
                if (stacked) {
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                } else {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            registerTier(tierKeyFor(labelRes), column)
        }
        addColumn(leftLabelRes, leftChecked, leftOnChange)
        addColumn(rightLabelRes, rightChecked, rightOnChange)
        parent.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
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
            tag = row
            setOnCheckedChangeListener { _, isChecked ->
                if (!loading && !syncingSettingControls) onChange(isChecked)
            }
        }
        label.setOnClickListener { if (switch.isEnabled) switch.toggle() }
        row.addView(switch)
        parent.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        registerTier(tierKeyFor(labelRes), row)
        return switch
    }

    private fun numberInput(
        parent: LinearLayout,
        labelRes: Int,
        value: Float,
        min: Float,
        max: Float,
        onValue: (Float) -> Unit,
    ): EditText {
        val row = rowLabel(parent, labelRes)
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
                if (loading || syncingSettingControls) return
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
        registerTier(tierKeyFor(labelRes), row, field)
        return field
    }

    private fun intInput(
        parent: LinearLayout,
        labelRes: Int,
        value: Int,
        min: Int,
        max: Int,
        onValue: (Int) -> Unit,
    ) {
        val row = rowLabel(parent, labelRes)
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
        registerTier(tierKeyFor(labelRes), row, field)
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
            builder.setNeutralButton(R.string.learning_learn_more) { _, _ ->
                val settingId = resources.getResourceEntryName(titleRes).removePrefix("pref_")
                openLearningCenter(settingId)
            }
            builder.setPositiveButton(android.R.string.ok, null).show()
        }
    }

    /** Opens the offline Learning center, optionally at the chapter for [settingId]. */
    private fun openLearningCenter(settingId: String?) {
        val intent = Intent(this, LearningCenterActivity::class.java)
        if (settingId != null) intent.putExtra(LearningCenterActivity.EXTRA_SETTING_ID, settingId)
        startActivity(intent)
    }

    private fun timeSpanSlider(parent: LinearLayout, seconds: Int) {
        val row = rowLabel(parent, R.string.pref_waterfall_time)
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
        registerTier(tierKeyFor(R.string.pref_waterfall_time), row, value, seek)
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
        if (splWizard?.step == SplOffsetStep.MEASURING) abortSplMeasurement()
        frHandler.removeCallbacksAndMessages(null)
        frPlayer?.stopAndRelease()
        frPlayer = null
        if (frCaptureActive) {
            AnalysisSession.setListener(null)
            AnalysisSession.stopCapture()
            frCaptureActive = false
        }
        micWizardDialog?.dismiss()
        micWizardDialog = null
        micEditorDialog?.dismiss()
        micEditorDialog = null
        splWizardDialog?.dismiss()
        splWizardDialog = null
        frWizardDialog?.dismiss()
        frWizardDialog = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ACTION = "settings_action"
        const val ACTION_LIVE_CHECK = "live_check"
        const val ACTION_BASELINE = "baseline"
        const val ACTION_FIRST_RUN_TOUR = "first_run_tour"
        const val EXTRA_OPEN_CALIBRATION = "settings_open_calibration"
        const val CALIBRATION_FREQUENCY_RESPONSE = "frequency_response"
        private const val SLIDER_STEPS = 1000
        private const val REQ_MIC_CORRECTION = 301
        private const val REQ_MIC_CORRECTION_WIZARD = 302
        private const val REQ_CALIBRATION_MIC = 303
        private const val REQ_FR_MEASURE = 304
        private const val REQ_FR_REFERENCE = 305
        private const val REQ_MIC_EDIT_IMPORT = 306
        private const val REQ_MIC_EDIT_EXPORT = 307
        private const val MAX_EDITOR_ROWS = 100
        private const val FR_CAPTURE_LEAD_IN_MS = 200L
        private const val FR_HANG_GRACE_SECONDS = 2f
        private const val MAX_MIC_CORRECTION_BYTES = 1_000_000
        private val LN_MIN = ln(5.0)
        private val LN_MAX = ln(3600.0)
    }
}
