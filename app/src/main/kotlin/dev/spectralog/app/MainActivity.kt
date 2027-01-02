package dev.spectralog.app

import dev.spectralog.R

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.BaselineCheck
import dev.spectralog.core.dsp.BaselineCompatibility
import dev.spectralog.core.dsp.BaselineMismatch
import dev.spectralog.core.dsp.BaselineSnapshot
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import dev.spectralog.core.dsp.ScopeMath
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.SpectrumPeak
import dev.spectralog.core.dsp.ThirdOctave
import dev.spectralog.core.dsp.WeightingStats
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : LocalizedComponentActivity(), AnalysisSession.Listener {
    private data class DisplayFrame(val frame: SpectrumFrame, val level: LevelSnapshot, val sequence: Long)

    private val viewModel: MainViewModel by viewModels()
    private lateinit var spectrum: SpectrumView
    private lateinit var spectrumHolder: FrameLayout
    private lateinit var zoomSelectionButton: RangeSelectButtonView
    private lateinit var quickParamsButton: Button
    private lateinit var quickParamsAction: View
    private lateinit var settingsAction: View
    private lateinit var filesAction: View
    private lateinit var toolsAction: View
    private lateinit var recordControlAction: View
    private lateinit var actionRowScroll: HorizontalScrollView
    private lateinit var actionRowPrimary: LinearLayout
    private lateinit var actionRowSecondary: LinearLayout
    private var actionRowsAssignment: List<List<View>> = emptyList()
    private lateinit var pausedOverlay: TextView
    private lateinit var autoRangeHint: TextView
    /** Compact readout of the tracked peak (frequency, note, dB, Hz/s); gone while tracking is off. */
    private lateinit var peakTrackerReadout: TextView
    private lateinit var scope: ScopeView
    private lateinit var divider: FrameLayout
    private lateinit var dividerPeakFrequency: TextView
    private lateinit var dividerCursorReadout: TextView
    private lateinit var waterfallHolder: FrameLayout
    private lateinit var waterfallView: View
    private lateinit var waterfall: WaterfallSink
    private lateinit var waterfallOverlay: WaterfallGestureOverlay
    private lateinit var statusTable: LinearLayout
    private lateinit var statusScroll: MaxHeightScrollView
    private lateinit var statsWindow: LinearLayout
    private lateinit var statsResizeHandle: TextView
    /** User-dragged stats window size in pixels; 0 keeps the adaptive default. */
    private var statsCustomWidthPx = 0
    private var statsCustomHeightPx = 0
    private var statsDragStartX = 0f
    private var statsDragStartY = 0f
    private var statsDragStartWidth = 0
    private var statsDragStartScrollHeight = 0
    private lateinit var statsCollapseButton: HudWindowIconView
    private lateinit var statsAdvancedRow: LinearLayout
    private lateinit var statsAdvancedSwitch: Switch
    private var statsCollapsed = false
    private var showAdvancedStats = false
    private val advancedStats = RealtimeAdvancedStats()
    private var advancedStatsLastSampleMs = 0L
    private val hudRowViews = ArrayList<HudRowViews>()
    /** Geometry currently applied to the statistics rows; null until the first render. */
    private var hudRowSpec: MonitorOverlay.HudRowSpec? = null
    private class HudRowViews(val row: LinearLayout, val label: TextView, val value: TextView)
    private data class HudRow(val label: String?, val value: String)
    private lateinit var tunerReadout: TextView
    private lateinit var tunerFormatter: TunerReadoutFormatter
    private lateinit var toolsEntryButton: Button
    private lateinit var tunerPanel: LinearLayout
    private lateinit var tunerNote: TextView
    private lateinit var tunerFrequency: TextView
    private lateinit var tunerCents: TextView
    private lateinit var tunerLevel: TextView
    private lateinit var tunerPanelStatus: TextView
    private lateinit var tunerStartButton: Button
    private lateinit var tunerToneButton: Button
    private lateinit var tunerExitButton: Button
    private lateinit var tunerPanelScroll: ScrollView
    private lateinit var tunerNeedle: TunerNeedleView
    private lateinit var tunerGaugeState: TextView
    private lateinit var tunerTargetReadout: TextView
    private lateinit var tunerClarity: TextView
    private lateinit var tunerPresetButton: Button
    private lateinit var tunerShowReadoutSwitch: Switch
    private lateinit var tunerConfidenceSwitch: Switch
    private lateinit var tunerTargetScroll: HorizontalScrollView
    private lateinit var tunerTargetRow: LinearLayout
    private val tunerTargetButtons = ArrayList<Pair<TunerTarget?, Button>>()
    private lateinit var perfWarning: TextView
    private lateinit var perfWarningRow: LinearLayout
    private lateinit var perfWarningReview: Button
    private lateinit var perfWarningRepeat: Button
    private lateinit var liveCheckStatus: TextView
    private lateinit var triggerPreviewButton: Button
    private lateinit var triggerPreviewStatus: TextView
    private lateinit var triggerPreviewOverlay: LinearLayout
    private lateinit var blackoutButton: Button
    private lateinit var stopRenderingButton: Button
    private lateinit var bandPowerButton: Button
    private lateinit var replayPauseButton: Button
    private lateinit var replayControls: LinearLayout
    private lateinit var replaySeekRow: LinearLayout
    private lateinit var replayProgressBar: SeekBar
    private lateinit var replayTimeText: TextView
    private lateinit var replayBackButton: Button
    private lateinit var replayForwardButton: Button
    private lateinit var replaySpeedButton: Button
    private val replayTickHandler = Handler(Looper.getMainLooper())
    private var replaySeekDragging = false
    private val replayTick = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val state = viewModel.uiState.value
            if (!state.isReplaying || config.tunerMode) return
            syncReplayControls()
            replayTickHandler.postDelayed(this, REPLAY_TICK_MS)
        }
    }
    private lateinit var pauseMonitorButton: HudWindowIconView
    private lateinit var blackoutOverlay: View
    private lateinit var rootContainer: FrameLayout
    private lateinit var rootView: LinearLayout
    private lateinit var titleWatermark: TextView
    private lateinit var recordControl: RecordControlView
    private lateinit var settingsButton: Button
    private lateinit var filesButton: Button
    private lateinit var scopeControls: LinearLayout
    private lateinit var scopeSettingsButton: Button
    private lateinit var scopeHoldButton: Button
    private lateinit var scopeCursorButton: Button
    private var signalGeneratorOverlay: LinearLayout? = null
    private var signalGeneratorPanel: SignalGeneratorPanel? = null
    private var signalGeneratorPanelHost: FrameLayout? = null
    private var signalGeneratorHeader: LinearLayout? = null
    private var signalGeneratorTitle: TextView? = null
    private var signalGeneratorResizeHandle: TextView? = null
    private var signalGeneratorCollapseButton: HudWindowIconView? = null
    private var signalGeneratorCloseButton: TextView? = null
    private var signalGeneratorCollapsed = false
    private var signalGeneratorWidthPx = 0
    private var signalGeneratorHeightCapPx = 0
    private var signalGeneratorDragStartX = 0f
    private var signalGeneratorDragStartY = 0f
    private var signalGeneratorDragStartWidth = 0
    private var signalGeneratorDragStartHeight = 0
    private var config = AnalysisConfig()
    private var slotLibrary = ConfigSlotLibrary()
    private var appliedConfig: AnalysisConfig? = null
    private var monitorPaused = false
    private val recordTickHandler = Handler(Looper.getMainLooper())
    private val recordTick = object : Runnable {
        override fun run() {
            val state = viewModel.uiState.value
            if (state.isRecording) updateRecordControl(state)
        }
    }
    private var viewMap = DisplayMap()
    /** Whether the double-tap reset bubble was already shown since app start. */
    private var resetRangeHintShown = false

    /** True while the baseline dialog is open, so live spectra stay full (#24). */
    private var baselineDialogOpen = false

    /** Set when the user saves a baseline and the newest frame is still partial. */
    private var pendingBaselineSave = false
    private val waterfallHistoryNoticeGate = WaterfallHistoryNoticeGate()
    private var inspectFrequency = 1000f
    private var inspectDb = Float.NaN
    private var lastLevel: LevelSnapshot? = null
    private var lastTunerLevel: LevelSnapshot? = null
    private var lastLoudness: LoudnessSnapshot? = null
    private var lastPitch: PitchResult? = null
    private var lastPerformance: AnalysisSession.PerformanceSnapshot? = null
    /** Evidence window that produced [PerformanceWarningGate.lastAffectedDecision]. */
    private var lastAffectedEvidence: PerformanceActionEvidence? = null
    private var perfWarningDismissed = false
    private val perfWarningGate = PerformanceWarningGate()
    private val perfDrawTracker = PerformanceWindowTracker { SystemClock.elapsedRealtimeNanos() }
    private var perfWindowBaselineSeen = false
    private var blackoutActive = false
    private var renderingSuspended = false
    private var savedStatusBarColor = 0
    private var savedNavigationBarColor = 0
    private var savedScreenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var savedSystemUiVisibility = 0
    private var savedSystemBarsBehavior = 0
    private var savedLayoutInDisplayCutoutMode = 0
    private var tunerPreset = TunerPreset.CHROMATIC
    private var tunerTarget: TunerTarget? = null
    private val tunerTonePlayer = TunerTonePlayer()
    private var lastFooterUpdate = 0L
    private var resetRangeOnNextFrame = true
    private val autoDbRange = AutoDbRange()
    private var spectrumAutoRangeSuspended = false
    private var lastFrame: SpectrumFrame? = null
    /** Optional peak-tracking observation aid; pure UI state, never saved to config/CSV/diagnostics. */
    private val peakTracker = PeakTracker()
    private var peakTrackingEnabled = false
    private var peakHarmonicsEnabled = false
    private val displayFrames = DisplayFrameCoalescer<DisplayFrame>()
    private val displayFrameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        drainDisplayFrame(frameTimeNanos)
    }
    private val scopeFrames = DisplayFrameCoalescer<FloatArray>()
    private val scopeFrameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        drainScopeFrame(frameTimeNanos)
    }
    /** Main-screen draw cap from the device check; 0 = follow the display. */
    private var frameRateCapHz = 0
    private val displayFrameGate = FrameRateGate()
    private val scopeFrameGate = FrameRateGate()
    private var baseline: BaselineSnapshot? = null
    private var baselineWarnSignature: String? = null
    private var timeGestureActive = false
    private var pendingTimeSpanSeconds = 30f
    private var backCallback: Any? = null
    private var pendingRecording = false
    private var autoPermissionRequested = false
    private var permissionRequestInFlight = false
    private var resumeMonitorAfterReplay = false
    /** Analysis history identity the current waterfall rows belong to. */
    private var captureHistoryKey: CaptureHistoryKey? = null
    /** Histories parked on a capture grid change so switching back restores their rows. */
    private val waterfallHistoryCache = WaterfallHistoryCache()
    private val onboardingTour = OnboardingTourState()
    private val onboardingShowing: Boolean get() = onboardingTour.showing
    private var onboardingDialog: AlertDialog? = null
    private var pendingFirstRunTour = false
    private var capabilityBriefInFlight = false
    private var capabilityBriefShown = false
    private var capabilityBriefDialog: AlertDialog? = null
    private var pendingLiveCheck = false
    private var pendingBaseline = false
    private var pendingCurveCsv: String? = null
    private var liveCheck: LiveDisplayCheck? = null
    private var liveCheckConfig: AnalysisConfig? = null
    private var liveCheckSessionId = 0L
    private var liveCheckDisplayRegistered = false
    private var liveCheckDisplayId = Display.INVALID_DISPLAY
    private var liveCheckRefreshHz = 0f
    private var triggerPreview: TriggerPreview? = null
    private var triggerPreviewConfig: AnalysisConfig? = null
    private var triggerPreviewSessionId = 0L
    private val triggerPreviewHandler = Handler(Looper.getMainLooper())
    private val triggerPreviewTick = Runnable { tickTriggerPreview() }
    private val liveTrialTracker = PairedTrialTracker()
    private val liveCheckHandler = Handler(Looper.getMainLooper())
    private val liveCheckTick = Runnable { tickLiveCheck() }
    private val liveCheckDisplayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            checkLiveCheckRefreshRate()
            syncFrameRateGate()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = AppPrefs.load(this)
        frameRateCapHz = AppPrefs.maxFrameRateHz(this)
        syncFrameRateGate()
        tunerPreset = AppPrefs.tunerPreset(this)
        tunerTarget = tunerPreset.target(AppPrefs.tunerTargetNote(this))
        slotLibrary = ConfigSlotStore.load(this)
        tunerFormatter = TunerReadoutFormatter(
            okTemplate = getString(R.string.tuner_ok),
            lowConfidenceTemplate = getString(R.string.tuner_low_confidence),
            notApplicableText = getString(R.string.tuner_not_applicable),
        )
        ReplayCache.trim(this, config.cacheFileLimit, cleanupTemps = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback {
                if (!handleBack()) finish()
            }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }
        statsCustomWidthPx = dp(AppPrefs.statsWindowWidthDp(this))
        statsCustomHeightPx = dp(AppPrefs.statsWindowHeightDp(this))
        buildUi()
        statsCollapsed = MonitorOverlay.restoredCollapsed(
            instanceState = savedInstanceState?.getBoolean(KEY_STATS_COLLAPSED),
            persisted = AppPrefs.statsWindowCollapsed(this),
        )
        pendingCurveCsv = savedInstanceState?.getString(KEY_PENDING_CURVE_CSV)
        applyStatsCollapsed()
        updateTunerSelectorUi()
        appliedConfig = config
        viewModel.syncSession()
        val state = viewModel.uiState.value
        applyConfig(state)
        updateRunState(state)
        updateFooter(state)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { uiState ->
                    applyConfig(uiState)
                    updateRunState(uiState)
                }
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private fun measuredTextWidth(text: String, sizeSp: Float, typeface: Typeface): Int {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                sizeSp,
                resources.displayMetrics,
            )
        }
        return ceil(paint.measureText(text)).toInt()
    }

    private fun actionButtonRequiredWidth(labelRes: Int): Int =
        dp(6) + maxOf(
            dp(48),
            dp(20) + measuredTextWidth(getString(labelRes), 12f, Typeface.DEFAULT) + dp(2),
        )

    private fun quickParamsRequiredWidth(): Int =
        dp(6) + maxOf(
            dp(48),
            dp(20) + measuredTextWidth(getString(R.string.quick_params_button), 12f, Typeface.DEFAULT) + dp(2),
        )

    private fun actionsRequiredWidth(): Int =
        recordControlRequiredWidth() +
            quickParamsRequiredWidth() +
            actionButtonRequiredWidth(R.string.action_settings) +
            actionButtonRequiredWidth(R.string.action_files) +
            actionButtonRequiredWidth(R.string.action_tools)

    /**
     * Splits the visible header actions into one row when they fit and two rows otherwise,
     * preserving the record, quick-params, settings, files, tools order. The required widths
     * are conservative (widest label plus a small slack), so the split is stable before and
     * after the first measure; when even two rows overflow, the second row keeps the remaining
     * actions and the horizontal scroll view reveals them.
     */
    private fun updateActionRows() {
        if (!::actionRowScroll.isInitialized || !::actionRowPrimary.isInitialized) return
        val entries = listOf(
            recordControlAction to recordControlRequiredWidth(),
            quickParamsAction to quickParamsRequiredWidth(),
            settingsAction to actionButtonRequiredWidth(R.string.action_settings),
            filesAction to actionButtonRequiredWidth(R.string.action_files),
            toolsAction to actionButtonRequiredWidth(R.string.action_tools),
        )
        val visible = entries.filter { (view, _) -> view.visibility == View.VISIBLE }
        val padding = actionRowScroll.paddingLeft + actionRowScroll.paddingRight
        val available = actionRowScroll.width.takeIf { it > 0 }?.minus(padding)
            ?: (resources.displayMetrics.widthPixels - padding)
        val rows = HeaderActionLayout.rows(available, visible.map { it.second })
        val rowOfVisible = IntArray(visible.size)
        rows.forEachIndexed { rowIndex, indices ->
            indices.forEach { rowOfVisible[it] = rowIndex }
        }
        val primary = mutableListOf<View>()
        val secondary = mutableListOf<View>()
        var visibleIndex = 0
        for ((view, _) in entries) {
            if (view.visibility != View.VISIBLE) {
                // Hidden actions keep their place in the first row without taking width; they
                // are placed again when applyConfig shows them.
                primary.add(view)
            } else {
                if (rowOfVisible[visibleIndex] == 0) primary.add(view) else secondary.add(view)
                visibleIndex++
            }
        }
        if (listOf(primary, secondary) == actionRowsAssignment) return
        actionRowsAssignment = listOf(primary, secondary)
        actionRowPrimary.removeAllViews()
        actionRowSecondary.removeAllViews()
        primary.forEach { actionRowPrimary.addView(it) }
        secondary.forEach { actionRowSecondary.addView(it) }
        actionRowSecondary.visibility = if (secondary.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun recordControlRequiredWidth(): Int {
        val mono = Typeface.MONOSPACE
        // 4+6 dp padding, 14 dp indicator + 4 dp gap, label, 2 dp slack; the
        // wrapper guarantees at least a 48 dp touch target without making the
        // visible control taller. The widest label keeps the control width fixed
        // across the idle, replaying and recording states.
        return RecordControlLayout.requiredWidthPx(
            minimumWidthPx = dp(48),
            paddingStartPx = dp(4),
            indicatorPx = dp(14),
            indicatorGapPx = dp(4),
            paddingEndPx = dp(6),
            slackPx = dp(2),
            labelWidthsPx = listOf(
                measuredTextWidth(getString(R.string.record_state_not_recording), 12f, mono),
                measuredTextWidth(getString(R.string.record_state_replay), 12f, mono),
                measuredTextWidth("00:00:00", 12f, mono),
            ),
        )
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
        }
        rootView = root

        settingsButton = toolButton(R.string.action_settings) {
            openSettings()
        }
        filesButton = toolButton(R.string.action_files) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(this@MainActivity, FilesActivity::class.java), REQ_FILES)
        }
        toolsEntryButton = toolButton(R.string.action_tools) { showToolsDialog() }
        quickParamsButton = toolButtonText(getString(R.string.quick_params_button)) { openQuickParamsDialog() }.apply {
            contentDescription = getString(R.string.action_quick_params)
        }
        recordControl = RecordControlView(this).apply {
            setOnClickListener { toggleRun() }
            update(
                RecordControlView.Mode.NOT_RECORDING,
                getString(R.string.record_state_not_recording),
                getString(R.string.action_start),
                getString(R.string.record_state_not_recording),
            )
        }
        quickParamsAction = compactTouchTarget(quickParamsButton)
        settingsAction = compactTouchTarget(settingsButton)
        filesAction = compactTouchTarget(filesButton)
        toolsAction = compactTouchTarget(toolsEntryButton)
        recordControlAction = compactTouchTarget(recordControl)
        // The recording control's label changes width between states ("Not recorded" →
        // "0:04"). Pin both the control and its touch-target wrapper to the widest state so
        // the end-aligned action row keeps every button at the same pixel position and the
        // stop button stays under the user's finger.
        val recordWidth = recordControlRequiredWidth()
        recordControlAction.layoutParams =
            (recordControlAction.layoutParams as LinearLayout.LayoutParams).apply {
                width = recordWidth
            }
        recordControl.layoutParams =
            (recordControl.layoutParams as FrameLayout.LayoutParams).apply {
                width = recordWidth
            }
        val primaryActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        val secondaryActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            visibility = View.GONE
        }
        // Record sits at the start of the action row, to the left of the menu. Both rows keep
        // that order; updateActionRows() moves the visible actions between them so narrow
        // windows and long localized labels wrap instead of pushing buttons off-screen.
        listOf(recordControlAction, quickParamsAction, settingsAction, filesAction, toolsAction).forEach {
            primaryActions.addView(it)
        }
        val rowsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        rowsHost.addView(
            primaryActions,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        rowsHost.addView(
            secondaryActions,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        actionRowPrimary = primaryActions
        actionRowSecondary = secondaryActions
        // No title header: the app name lives as a translucent watermark at the
        // bottom-left of the spectrum, and only the action row stays at the top.
        val actionRow = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            setPadding(dp(12), dp(4), dp(8), dp(4))
        }
        actionRowScroll = actionRow
        actionRow.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) updateActionRows()
        }
        actionRow.addView(
            rowsHost,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(
            actionRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        updateActionRows()

        // Replay transport (#25): pause, seek step, speed and a progress bar.
        // The whole panel is hidden unless a replay is active and tuner mode
        // is off; its labels and progress are refreshed on a 200 ms tick that
        // shares the footer cadence instead of touching the publish hot path.
        replayControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val replayButtonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        replayPauseButton = replayButton(getString(R.string.action_pause_replay)) { toggleReplayPause() }
        replayBackButton = replayButton(getString(R.string.replay_seek_back)) {
            seekReplayBy(-ReplayTime.SEEK_STEP_MS)
        }.apply {
            setAccessibleLabelAndState(getString(R.string.replay_seek_back_a11y), null)
        }
        replayForwardButton = replayButton(getString(R.string.replay_seek_forward)) {
            seekReplayBy(ReplayTime.SEEK_STEP_MS)
        }.apply {
            setAccessibleLabelAndState(getString(R.string.replay_seek_forward_a11y), null)
        }
        replaySpeedButton = replayButton(ReplaySpeeds.label(AnalysisSession.replaySpeed)) {
            cycleReplaySpeed()
        }
        listOf(replayPauseButton, replayBackButton, replayForwardButton, replaySpeedButton).forEach {
            replayButtonRow.addView(
                it,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    if (it === replayPauseButton) 1.3f else 0.9f,
                ).apply { marginStart = dp(2); marginEnd = dp(2) },
            )
        }
        replayControls.addView(
            replayButtonRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        replaySeekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        replayProgressBar = SeekBar(this).apply {
            max = ReplayTime.PROGRESS_MAX
            progress = 0
            minimumHeight = dp(48)
            setPadding(dp(4), dp(10), dp(4), dp(10))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser || !replaySeekDragging) return
                    val progress = AnalysisSession.replayProgress
                    if (!progress.hasDuration) return
                    replayTimeText.text = ReplayTime.formatPosition(
                        ReplayTime.permilleToMs(value, progress.totalMs),
                        progress.totalMs,
                    )
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    replaySeekDragging = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    replaySeekDragging = false
                    val progress = AnalysisSession.replayProgress
                    val value = seekBar?.progress ?: 0
                    if (progress.hasDuration) {
                        AnalysisSession.seekReplayToMs(
                            ReplayTime.permilleToMs(value, progress.totalMs),
                        )
                    }
                    syncReplayControls()
                }
            })
        }
        replayTimeText = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            text = "—"
            setPadding(dp(8), 0, 0, 0)
        }
        replaySeekRow.addView(
            replayProgressBar,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        replaySeekRow.addView(
            replayTimeText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        replayControls.addView(
            replaySeekRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(
            replayControls,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
                bottomMargin = dp(8)
            },
        )

        val limit = SpectrumRangePolicy.maxHz(config.analysisMode, config.sampleRate)
        spectrum = SpectrumView(this).apply {
            maxHzLimit = limit
            onFrameDrawn = { sequence -> onSpectrumFrameDrawn(sequence) }
        }
        spectrumHolder = FrameLayout(this)
        val spectrumLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            (1f - config.waterfallFraction).coerceAtLeast(0.3f) * 1000f,
        )
        root.addView(spectrumHolder, spectrumLp)
        // Small status line under the spectrum, shown only while auto range is
        // still settling; see AutoRangeHint.
        autoRangeHint = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(10), dp(2), dp(10), dp(2))
            text = getString(R.string.auto_range_adjusting)
            visibility = View.GONE
        }
        root.addView(
            autoRangeHint,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        // Optional peak-tracking readout between the spectrum and the divider. Waiting / lost
        // prompts are full sentences and wrap on narrow screens; the row always reserves two
        // lines while visible so state changes do not bounce the spectrum and waterfall, and
        // it is GONE while the feature is off, so the existing layout is unchanged by default.
        peakTrackerReadout = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(1), dp(10), dp(2))
            isSingleLine = false
            minLines = 2
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        root.addView(
            peakTrackerReadout,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        spectrumHolder.addView(
            spectrum,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        titleWatermark = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TITLE_MAX_SP.toFloat())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            maxLines = 1
            gravity = Gravity.START
            alpha = 0.12f
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        spectrumHolder.addView(
            titleWatermark,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply { bottomMargin = dp(4) },
        )
        pausedOverlay = TextView(this).apply {
            text = getString(R.string.status_paused)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = UiStyle.controlBackground(
                this@MainActivity,
                fillRes = R.color.panel,
                strokeRes = R.color.button_stroke,
                radiusDp = 10,
            ).apply { alpha = 0xD9 }
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        spectrumHolder.addView(
            pausedOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        // Contextual overlays: Band power only exists while a frequency range is
        // selected, trigger preview only while a trigger is enabled for capture,
        // and the live check shows a compact status pill while it runs.
        bandPowerButton = toolButton(R.string.action_band_power) {
            onBandPowerClick()
        }.apply {
            visibility = View.GONE
        }
        spectrumHolder.addView(
            bandPowerButton,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                bottomMargin = dp(6)
                marginEnd = dp(6)
            },
        )
        triggerPreviewOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        triggerPreviewButton = toolButton(R.string.trigger_preview_start, accent = true) {
            onTriggerPreviewClicked()
        }.apply {
            contentDescription = text
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        triggerPreviewOverlay.addView(triggerPreviewButton)
        triggerPreviewStatus = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(6), dp(3), dp(6), dp(3))
            maxWidth = dp(220)
            background = UiStyle.controlBackground(
                this@MainActivity,
                fillRes = R.color.panel,
                strokeRes = R.color.button_stroke,
                radiusDp = 4,
            )
            visibility = View.GONE
        }
        triggerPreviewOverlay.addView(
            triggerPreviewStatus,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        spectrumHolder.addView(
            triggerPreviewOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply {
                bottomMargin = dp(6)
                marginStart = dp(6)
            },
        )
        liveCheckStatus = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(6), dp(3), dp(6), dp(3))
            maxWidth = dp(320)
            background = UiStyle.controlBackground(
                this@MainActivity,
                fillRes = R.color.panel,
                strokeRes = R.color.button_stroke,
                radiusDp = 4,
            )
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener {
                if (liveCheck != null) {
                    invalidateLiveCheck(LiveCheckInvalidation.CANCELLED_BY_USER, notify = false)
                }
            }
        }
        spectrumHolder.addView(
            liveCheckStatus,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                topMargin = dp(6)
                marginStart = dp(6)
            },
        )

        scope = ScopeView(this).apply { visibility = View.GONE }
        root.addView(
            scope,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)),
        )
        scopeControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            visibility = View.GONE
        }
        scopeSettingsButton = scopeBarButton(R.string.scope_settings) { openScopeSettings() }
        scopeHoldButton = scopeBarButton(R.string.scope_hold) { toggleScopeHold() }
        scopeCursorButton = scopeBarButton(R.string.scope_cursors) { toggleScopeCursors() }
        scopeControls.addView(scopeSettingsButton)
        scopeControls.addView(scopeHoldButton)
        scopeControls.addView(scopeCursorButton)
        root.addView(
            scopeControls,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        tunerReadout = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
        }
        root.addView(
            tunerReadout,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        tunerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        val tunerPresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        tunerPresetButton = toolButton(R.string.tuner_preset_chromatic) {
            showTunerPresetPicker()
        }
        tunerPresetRow.addView(tunerPresetButton)
        tunerTargetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        tunerTargetScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(
                tunerTargetRow,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        tunerTargetScroll.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                tunerTargetScroll.post { centerSelectedTunerTarget() }
            }
        }
        tunerTargetRow.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft || left != oldLeft) {
                tunerTargetScroll.post { centerSelectedTunerTarget() }
            }
        }
        tunerNeedle = TunerNeedleView(this)
        tunerGaugeState = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(2), 0, dp(2))
            text = getString(R.string.tuner_state_no_pitch)
        }
        tunerNote = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 72f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            text = "—"
        }
        tunerFrequency = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.MONOSPACE
            text = getString(R.string.tuner_mode_frequency, "—")
        }
        tunerCents = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.MONOSPACE
            text = getString(R.string.tuner_mode_cents, "—")
        }
        tunerTargetReadout = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(4), 0, 0)
            text = getString(R.string.tuner_mode_target, "—", "—")
            visibility = View.GONE
        }
        tunerClarity = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            text = getString(R.string.tuner_mode_clarity, "0")
        }
        tunerLevel = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(10), 0, dp(4))
            text = getString(R.string.tuner_mode_level, "—", "—")
        }
        tunerPanelStatus = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(16))
            text = getString(R.string.tuner_mode_stopped)
        }
        val tunerButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        tunerStartButton = toolButton(R.string.action_tuner_start) { toggleTunerRun() }
        tunerToneButton = toolButton(R.string.action_tuner_tone_play) { toggleReferenceTone() }
        tunerExitButton = toolButton(R.string.action_exit_tuner_mode) { setTunerMode(false) }
        tunerButtons.addView(tunerStartButton)
        tunerButtons.addView(tunerToneButton)
        tunerButtons.addView(tunerExitButton)
        tunerShowReadoutSwitch = Switch(this).apply {
            text = getString(R.string.pref_show_tuner)
            textSize = 13f
            setTextColor(color(R.color.text_secondary))
            isChecked = config.showTuner
            setOnCheckedChangeListener { _, checked ->
                setTunerPreference(showReadout = checked)
            }
        }
        tunerConfidenceSwitch = Switch(this).apply {
            text = getString(R.string.pref_tuner_readout_confidence)
            textSize = 13f
            setTextColor(color(R.color.text_secondary))
            isChecked = config.tunerReadoutConfidence
            setOnCheckedChangeListener { _, checked ->
                setTunerPreference(confidence = checked)
            }
        }
        tunerPanel.addView(tunerPresetRow)
        tunerPanel.addView(tunerTargetScroll)
        tunerPanel.addView(
            tunerNeedle,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(180),
            ).apply { topMargin = dp(6) },
        )
        tunerPanel.addView(tunerGaugeState)
        tunerPanel.addView(tunerNote)
        tunerPanel.addView(tunerTargetReadout)
        tunerPanel.addView(tunerFrequency)
        tunerPanel.addView(tunerCents)
        tunerPanel.addView(tunerClarity)
        tunerPanel.addView(tunerLevel)
        tunerPanel.addView(tunerPanelStatus)
        tunerPanel.addView(tunerButtons)
        // These switches control overlays drawn on the spectrum plot, not the
        // tuner tool itself; group them under an explicit scope heading.
        tunerPanel.addView(
            TextView(this).apply {
                text = getString(R.string.tuner_spectrum_overlay_title)
                textSize = 12f
                setTextColor(color(R.color.accent))
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(2))
            },
        )
        tunerPanel.addView(tunerShowReadoutSwitch)
        tunerPanel.addView(tunerConfidenceSwitch)
        tunerPanel.addView(
            TextView(this).apply {
                text = getString(R.string.tuner_tone_hint)
                textSize = 12f
                setTextColor(color(R.color.text_secondary))
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            },
        )
        tunerPanelScroll = ScrollView(this).apply {
            visibility = View.GONE
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                tunerPanel,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        root.addView(
            tunerPanelScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        divider = FrameLayout(this).apply {
            contentDescription = getString(R.string.a11y_divider_label)
            isFocusable = true
            // The framework reports the height percentage as the state; the two
            // custom actions mirror the drag gesture without needing a pointer.
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    applyNodeState(
                        info,
                        host.context.getString(R.string.a11y_divider_label),
                        dividerStateText(),
                    )
                    info.addAction(
                        host.accessibilityAction(
                            R.id.a11y_action_taller_waterfall,
                            R.string.a11y_action_taller_waterfall,
                        ),
                    )
                    info.addAction(
                        host.accessibilityAction(
                            R.id.a11y_action_shorter_waterfall,
                            R.string.a11y_action_shorter_waterfall,
                        ),
                    )
                }

                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
                    when (action) {
                        R.id.a11y_action_taller_waterfall -> {
                            adjustWaterfallShare(AccessibilitySteps.WATERFALL_SHARE_STEP)
                            true
                        }
                        R.id.a11y_action_shorter_waterfall -> {
                            adjustWaterfallShare(-AccessibilitySteps.WATERFALL_SHARE_STEP)
                            true
                        }
                        else -> super.performAccessibilityAction(host, action, args)
                    }
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) {
                    false
                } else {
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            adjustWaterfallShare(AccessibilitySteps.WATERFALL_SHARE_STEP)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            adjustWaterfallShare(-AccessibilitySteps.WATERFALL_SHARE_STEP)
                            true
                        }
                        else -> false
                    }
                }
            }
        }
        val dividerLine = View(this).apply {
            setBackgroundColor(color(R.color.divider))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        divider.addView(
            dividerLine,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1),
                Gravity.CENTER_VERTICAL,
            ),
        )
        fun dividerReadout(colorRes: Int, gravity: Int): TextView = TextView(this).apply {
            setTextColor(color(colorRes))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            maxLines = 1
            includeFontPadding = false
            this.gravity = gravity
            ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val dividerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val peakReadout = dividerReadout(R.color.peak, Gravity.START)
        val cursorReadout = dividerReadout(R.color.inspect, Gravity.END)
        dividerPeakFrequency = peakReadout
        dividerCursorReadout = cursorReadout
        dividerRow.addView(peakReadout, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dividerRow.addView(
            cursorReadout,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        divider.addView(
            dividerRow,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL,
            ),
        )
        val handle = View(this).apply {
            background = UiStyle.controlBackground(
                this@MainActivity,
                fillRes = R.color.accent,
                strokeRes = R.color.accent,
                radiusDp = 1,
                strokeDp = 0,
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        divider.addView(
            handle,
            FrameLayout.LayoutParams(dp(28), dp(2), Gravity.CENTER),
        )
        root.addView(
            divider,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)),
        )

        waterfallHolder = FrameLayout(this).apply {
            setBackgroundColor(color(R.color.waterfall_bg))
        }
        val waterfallLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            config.waterfallFraction * 1000f,
        )
        root.addView(waterfallHolder, waterfallLp)

        waterfallView = createWaterfall()
        waterfallHolder.addView(
            waterfallView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        waterfall = waterfallView as WaterfallSink

        waterfallOverlay = WaterfallGestureOverlay(this)
        waterfallHolder.addView(
            waterfallOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        statusTable = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = ColorDrawable(color(R.color.divider))
            dividerPadding = dp(2)
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }
        statusScroll = MaxHeightScrollView(this).apply {
            customHeightPx = statsCustomHeightPx
            narrowHostProvider = { statsNarrowHost() }
            addView(
                statusTable,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val statsWidth = statsWindowWidthPx(resources.displayMetrics.widthPixels)
        statsWindow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // The panel itself consumes touches so waterfall gestures start
            // only outside its bounds; children still receive their touches.
            isClickable = true
            setOnClickListener { }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = statsWindowBackground(statsCollapsed)
        }
        val statsHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(MonitorOverlay.HEADER_HEIGHT_DP.toInt())
            // The whole header bar (including the empty area) toggles the
            // panel; the icon buttons remain their own focusable targets and
            // consume their taps before this listener sees them. The header
            // itself stays out of the accessibility tree so TalkBack does not
            // focus a second, duplicate collapse target.
            isClickable = true
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { toggleStatsCollapsed() }
        }
        statsCollapseButton = HudWindowIconView(this, HudWindowIconView.Kind.CHEVRON_UP).apply {
            setOnClickListener { toggleStatsCollapsed() }
        }
        zoomSelectionButton = RangeSelectButtonView(this).apply {
            contentDescription = getString(R.string.action_select_range)
            setOnClickListener { onZoomSelectionClick() }
        }
        pauseMonitorButton = HudWindowIconView(this, HudWindowIconView.Kind.PAUSE).apply {
            visibility = View.GONE
            setOnClickListener { toggleMonitorPause() }
        }
        statsResizeHandle = TextView(this).apply {
            text = "◢"
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            minimumWidth = dp(32)
            minimumHeight = dp(32)
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.stats_resize_handle)
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        view.isPressed = true
                        statsDragStartX = event.rawX
                        statsDragStartY = event.rawY
                        statsDragStartWidth = statsWindow.width.takeIf { it > 0 } ?: dp(220)
                        statsDragStartScrollHeight = statusScroll.height.takeIf { it > 0 } ?: dp(120)
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        // The window is anchored to the bottom-end corner, so
                        // dragging left/up grows it.
                        val dx = (statsDragStartX - event.rawX).toInt()
                        val dy = (statsDragStartY - event.rawY).toInt()
                        resizeStatsWindow(
                            widthPx = statsDragStartWidth + dx,
                            scrollHeightPx = statsDragStartScrollHeight + dy,
                        )
                        true
                    }
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        view.isPressed = false
                        persistStatsWindowSize()
                        true
                    }
                    else -> false
                }
            }
        }
        statsHeader.addView(
            statsResizeHandle,
            LinearLayout.LayoutParams(dp(32), dp(48)),
        )
        statsHeader.addView(
            statsCollapseButton,
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
        statsHeader.addView(
            zoomSelectionButton,
            LinearLayout.LayoutParams(
                dp(RangeSelectButtonView.SIZE_DP),
                dp(RangeSelectButtonView.SIZE_DP),
            ),
        )
        statsHeader.addView(
            View(this),
            LinearLayout.LayoutParams(0, 1, 1f),
        )
        statsHeader.addView(
            pauseMonitorButton,
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
        showAdvancedStats = AppPrefs.showAdvancedStats(this)
        statsAdvancedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(4), 0, dp(4), 0)
        }
        val advancedLabel = TextView(this).apply {
            text = getString(R.string.stats_show_advanced)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 3
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val advancedHelp = TextView(this).apply {
            text = "?"
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.stats_advanced_help)
            setOnClickListener { showAdvancedStatsHelp() }
        }
        statsAdvancedSwitch = Switch(this).apply {
            isChecked = showAdvancedStats
            contentDescription = getString(R.string.stats_show_advanced)
            setOnCheckedChangeListener { _, checked ->
                setShowAdvancedStats(checked, persist = true)
            }
        }
        advancedLabel.setOnClickListener { statsAdvancedSwitch.toggle() }
        statsAdvancedRow.addView(advancedLabel)
        statsAdvancedRow.addView(advancedHelp)
        statsAdvancedRow.addView(statsAdvancedSwitch)
        // The toggle scrolls with the rows. On landscape phones the waterfall
        // host is short; keeping the toggle outside the scroll area stole a
        // fixed 48 dp and hid the default Cursor/Other peaks rows.
        statusTable.addView(
            statsAdvancedRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        statsWindow.addView(
            statsHeader,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        statsWindow.addView(
            statusScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        waterfallHolder.addView(
            statsWindow,
            FrameLayout.LayoutParams(
                statsWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                marginEnd = dp(8)
                bottomMargin = dp(8)
            },
        )
        // Orientation changes are handled in place (configChanges), so follow
        // the host width instead of keeping the width measured at creation.
        waterfallHolder.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) updateStatsWindowWidth(right - left)
        }
        perfWarning = TextView(this).apply {
            setTextColor(color(R.color.peak))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), 0, dp(10), dp(6))
            setOnClickListener {
                openSettings()
            }
        }
        perfWarningRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val perfWarningHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                perfWarning,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = "×"
                    contentDescription = getString(R.string.action_close)
                    setTextColor(color(R.color.text_secondary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setPadding(dp(12), 0, dp(12), dp(4))
                    setOnClickListener {
                        perfWarningDismissed = true
                        perfWarningRow.visibility = View.GONE
                    }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        perfWarningRow.addView(
            perfWarningHeader,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        val perfWarningActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
        }
        perfWarningReview = toolButton(R.string.perf_action_review_setting, accent = true) {
            openSettings()
        }
        perfWarningRepeat = toolButton(R.string.perf_action_repeat) {
            repeatLiveCheck()
        }
        perfWarningActions.addView(perfWarningReview)
        perfWarningActions.addView(perfWarningRepeat)
        perfWarningRow.addView(
            perfWarningActions,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(perfWarningRow)
        blackoutButton = toolButton(R.string.action_black_screen, accent = true) {
            enterBlackout()
        }.apply {
            visibility = View.GONE
        }
        stopRenderingButton = toolButton(R.string.action_stop_rendering) {
            toggleRenderingSuspended()
        }.apply {
            visibility = View.GONE
        }
        val recordActionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Stop rendering and black screen share the row equally: stop on the
        // left, black screen on the right.
        recordActionBar.addView(
            stopRenderingButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            },
        )
        recordActionBar.addView(
            blackoutButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
            },
        )
        root.addView(
            recordActionBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
                bottomMargin = dp(8)
            },
        )
        rootContainer = FrameLayout(this)
        rootContainer.addView(
            root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        blackoutOverlay = View(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener { exitBlackout() }
        }
        rootContainer.addView(
            blackoutOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(rootContainer)
        // Rotation and other window size changes are handled in place (the
        // activity declares configChanges), so re-clamp the floating signal
        // window here instead of relying on a recreate.
        rootContainer.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                reclampSignalGeneratorOverlay()
            }
        }
        UiTheme.applySystemBars(this, root)
        wireViews()
    }

    private fun createWaterfall(): View {
        val am = getSystemService(ActivityManager::class.java)
        val glVersion = runCatching { am.deviceConfigurationInfo.glEsVersion.toFloat() }.getOrDefault(0f)
        return if (glVersion >= 2f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            runCatching { WaterfallGlView(this) }.getOrElse { WaterfallCanvasView(this) }
        } else {
            WaterfallCanvasView(this)
        }
    }

    private fun wireViews() {
        // A recreated activity (for example while the system file picker is in
        // front) continues the display state of the instance it replaces: the
        // zoom/pan, the max-hold history, the retained waterfall rows and the
        // capture-history key that lets the restarted capture keep them.
        val handoff = DisplayStateHandoffStore.take()
        viewMap = handoff?.viewMap ?: DisplayMap(
            logScale = config.logScale,
            minHz = 20f,
            maxHz = SpectrumRangePolicy.maxHz(config.analysisMode, config.sampleRate),
            topDb = 0f,
            bottomDb = -120f,
        )
        handoff?.captureHistoryKey?.let { captureHistoryKey = it }
        handoff?.waterfall?.let { waterfall.adoptHistory(it) }
        handoff?.hold?.let { spectrum.restoreHoldState(it) }
        spectrum.onMapChanged = { newMap ->
            val xChanged = abs(newMap.minHz - viewMap.minHz) > 0.01f ||
                abs(newMap.maxHz - viewMap.maxHz) > 0.01f ||
                newMap.logScale != viewMap.logScale
            val dbChanged = kotlin.math.abs(newMap.topDb - viewMap.topDb) > 0.05f ||
                kotlin.math.abs(newMap.bottomDb - viewMap.bottomDb) > 0.05f
            viewMap = newMap
            if (dbChanged) spectrumAutoRangeSuspended = true
            if (xChanged) autoDbRange.resetStats()
            applyWaterfallMap(newMap)
            if (xChanged) syncLiveSpectrumCompute()
            if ((xChanged || dbChanged) && !resetRangeHintShown) showResetRangeHint()
        }
        spectrum.onViewReset = {
            autoDbRange.reset(SystemClock.elapsedRealtime())
            spectrumAutoRangeSuspended = false
        }
        spectrum.onInspect = { freq, db ->
            inspectFrequency = freq
            inspectDb = db
            waterfallOverlay.cursorFrequencyHz = freq
            updateWaterfallGuides()
            val now = System.currentTimeMillis()
            if (now - lastFooterUpdate >= 200) {
                lastFooterUpdate = now
                updateFooter()
            }
        }
        spectrum.onLongPress = { copyCurrentReading() }
        spectrum.onBaselineAction = { showBaselineDialog() }
        spectrum.onRangeSelectionChanged = {
            updateZoomSelectionButton()
            updateBandPowerAvailability()
            if (::waterfallOverlay.isInitialized) {
                waterfallOverlay.setSelection(spectrum.selectedRangeHz, spectrum.selectedRangeDb)
            }
        }
        scope.onResetRequest = { resetScopeSettings() }
        spectrum.updateMap(viewMap)
        waterfallOverlay.displayMap = viewMap
        wireDivider()
        waterfallOverlay.onTimeSpanScale = { ratio, finished ->
            onWaterfallTimeScale(ratio, finished)
        }
        waterfallOverlay.onTimeSpanStep = { longer -> stepWaterfallTimeSpan(longer) }
        waterfallOverlay.onFrequencySelect = { frequency ->
            spectrum.selectFrequency(frequency)
            waterfallOverlay.cursorFrequencyHz = spectrum.inspectedFrequency
        }
        waterfallOverlay.onRangeSelectionEdited = { minHz, maxHz, minDb, maxDb ->
            // A box dragged over the waterfall feeds the same selection model as
            // the spectrum, so the zoom button and band-power action apply to it.
            spectrum.setSelectionRange(minHz, maxHz, minDb, maxDb)
        }
        waterfallOverlay.onInteractionChange = { interacting ->
            spectrum.suppressMarkers = interacting
            if (!interacting) {
                waterfallOverlay.cursorFrequencyHz = spectrum.inspectedFrequency
                updateWaterfallGuides()
            }
        }
        updateWaterfallGuides()
        updateZoomSelectionButton()
        updateBandPowerAvailability()
        syncLiveSpectrumCompute()
    }

    /**
     * Publishes the displayed frequency span and whether a full-spectrum
     * consumer is active to the capture worker (#24). Called on the main
     * thread whenever the displayed range or baseline state changes.
     */
    private fun syncLiveSpectrumCompute() {
        AnalysisSession.setLiveDisplayRange(viewMap.minHz, viewMap.maxHz)
        AnalysisSession.setFullSpectrumRequired(
            baseline != null || baselineDialogOpen || pendingBaselineSave,
        )
    }

    /**
     * Applies [map] to the waterfall and keeps the frequency cursor overlay on
     * the same axis. When obsolete rows are discarded because the horizontal
     * mapping changed, show a single coalesced explanation even while a
     * continuous gesture emits many map updates.
     */
    private fun applyWaterfallMap(map: DisplayMap) {
        val invalidated = waterfall.setDisplayMap(map)
        waterfallOverlay.displayMap = map
        if (invalidated && waterfallHistoryNoticeGate.shouldShow(SystemClock.elapsedRealtime())) {
            Toast.makeText(this, R.string.waterfall_history_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    private fun baselineCheck(frame: SpectrumFrame? = lastFrame): BaselineCheck? {
        val baseline = baseline ?: return null
        if (frame == null || !frame.isFullSpectrum) {
            return BaselineCheck(listOf(BaselineMismatch.MISSING_CONTEXT))
        }
        return BaselineCompatibility.check(baseline, frame, AnalysisSession.sessionId)
    }

    private fun baselineHasSettingsMismatch(check: BaselineCheck): Boolean =
        check.mismatches.any {
            it != BaselineMismatch.STALE_FRAME && it != BaselineMismatch.MISSING_CONTEXT
        }

    private fun baselineReasonRes(check: BaselineCheck): Int {
        val gridChanged = check.mismatches.any {
            it == BaselineMismatch.MODE ||
                it == BaselineMismatch.SAMPLE_RATE ||
                it == BaselineMismatch.FFT_SIZE ||
                it == BaselineMismatch.WINDOW ||
                it == BaselineMismatch.DC_REMOVAL ||
                it == BaselineMismatch.GRID
        }
        if (gridChanged) return R.string.baseline_invalid_grid
        val processingChanged = check.mismatches.any {
            it == BaselineMismatch.FILTER ||
                it == BaselineMismatch.HOP ||
                it == BaselineMismatch.AVERAGING ||
                it == BaselineMismatch.MIC_CORRECTION
        }
        if (processingChanged) return R.string.baseline_invalid_processing
        return R.string.baseline_invalid_settings
    }

    private fun maybeWarnBaseline(check: BaselineCheck) {
        if (!baselineHasSettingsMismatch(check)) return
        val signature = check.mismatches.joinToString(",")
        if (baselineWarnSignature != signature) {
            baselineWarnSignature = signature
            Toast.makeText(this, baselineReasonRes(check), Toast.LENGTH_LONG).show()
        }
    }

    private fun updateBaselineDifference(frame: SpectrumFrame) {
        val baseline = baseline
        if (baseline == null) {
            spectrum.setDifferenceFrame(null)
            return
        }
        if (!frame.isFullSpectrum) {
            // A partially computed frame has no real values outside the
            // displayed span; wait for the next full frame.
            spectrum.setDifferenceFrame(null)
            return
        }
        val check = BaselineCompatibility.check(baseline, frame, AnalysisSession.sessionId)
        if (check.compatible) baselineWarnSignature = null
        spectrum.setDifferenceFrame(
            BaselineCompatibility.difference(baseline, frame, AnalysisSession.sessionId),
        )
        maybeWarnBaseline(check)
    }

    private fun refreshBaseline(showWarning: Boolean) {
        val baseline = baseline
        if (baseline == null) {
            spectrum.setDifferenceFrame(null)
            spectrum.baselineStatus = null
            return
        }
        val frame = lastFrame
        val check = baselineCheck(frame)
        if (frame != null && check != null && check.compatible) {
            baselineWarnSignature = null
            spectrum.setDifferenceFrame(
                BaselineCompatibility.difference(baseline, frame, AnalysisSession.sessionId),
            )
            return
        }
        spectrum.setDifferenceFrame(null)
        if (showWarning && check != null) maybeWarnBaseline(check)
    }

    private fun showBaselineDialog() {
        baselineDialogOpen = true
        syncLiveSpectrumCompute()
        val items = arrayOf(
            getString(R.string.baseline_save),
            getString(R.string.baseline_clear),
            getString(R.string.action_cancel),
        )
        UiComponents.builder(this)
            .setTitle(R.string.baseline_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> saveBaseline()
                    1 -> clearBaseline()
                }
            }
            .setOnDismissListener {
                baselineDialogOpen = false
                syncLiveSpectrumCompute()
            }
            .show()
    }

    private fun saveBaseline() {
        val frame = lastFrame
        // Only a frame produced by the active session carries usable provenance;
        // a stale frame left over from a stopped worker is rejected.
        val usable = frame != null &&
            frame.provenance?.sessionToken == AnalysisSession.sessionId
        if (usable && frame != null && !frame.isFullSpectrum) {
            // The worker still has to compute a full frame; finish the save
            // from drainDisplayFrame() as soon as it arrives.
            pendingBaselineSave = true
            syncLiveSpectrumCompute()
            return
        }
        val snapshot = if (usable && frame != null) {
            BaselineSnapshot.from(frame)
        } else {
            null
        }
        if (snapshot == null) {
            pendingBaselineSave = false
            Toast.makeText(this, R.string.baseline_no_spectrum, Toast.LENGTH_SHORT).show()
            return
        }
        pendingBaselineSave = false
        baseline = snapshot
        baselineWarnSignature = null
        refreshBaseline(showWarning = false)
        syncLiveSpectrumCompute()
        updateFooter()
        Toast.makeText(this, R.string.baseline_saved, Toast.LENGTH_SHORT).show()
    }

    private fun clearBaseline() {
        pendingBaselineSave = false
        baseline = null
        baselineWarnSignature = null
        spectrum.setDifferenceFrame(null)
        syncLiveSpectrumCompute()
        updateFooter()
        Toast.makeText(this, R.string.baseline_cleared, Toast.LENGTH_SHORT).show()
    }

    private fun baselineStatusLine(): String {
        if (baseline == null) return ""
        val check = baselineCheck() ?: return ""
        return when {
            check.compatible -> getString(R.string.footer_baseline)
            baselineHasSettingsMismatch(check) -> getString(baselineReasonRes(check))
            else -> getString(R.string.footer_baseline_invalid)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** Panel background for the expanded window or the compact collapsed button. */
    private fun statsWindowBackground(collapsed: Boolean): GradientDrawable {
        val alpha = MonitorOverlay.statsBackgroundAlpha(collapsed)
        return UiStyle.controlBackgroundColors(
            this,
            fillColor = withAlpha(color(R.color.panel), alpha),
            strokeColor = withAlpha(color(R.color.button_stroke), alpha),
            radiusDp = MonitorOverlay.statsCornerRadiusDp(collapsed),
        )
    }

    /**
     * Wraps a compact visual button in a 48 dp touch target. The visible button
     * keeps its wrap-content compact height; a TouchDelegate routes the larger
     * wrapper bounds to the button so the row height is not inflated.
     */
    private fun compactTouchTarget(button: View): FrameLayout {
        val marginStart = (button.layoutParams as? LinearLayout.LayoutParams)?.marginStart ?: 0
        button.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        )
        val wrapper = FrameLayout(this).apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { this.marginStart = marginStart }
        }
        wrapper.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.touchDelegate = TouchDelegate(Rect(0, 0, view.width, view.height), button)
        }
        wrapper.addView(button)
        return wrapper
    }

    /** Header tap (blank area or chevron): flips the panel and confirms once. */
    private fun toggleStatsCollapsed() {
        val next = MonitorOverlay.toggledCollapsed(statsCollapsed)
        if (next == statsCollapsed) return
        if (::statsCollapseButton.isInitialized) {
            statsCollapseButton.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        }
        setStatsCollapsed(next)
    }

    private fun setStatsCollapsed(collapsed: Boolean) {
        val changed = collapsed != statsCollapsed
        statsCollapsed = collapsed
        if (changed) AppPrefs.storeStatsWindowCollapsed(this, collapsed)
        applyStatsCollapsed()
    }

    private fun applyStatsCollapsed() {
        if (!::statusScroll.isInitialized || !::statsCollapseButton.isInitialized) return
        val showRows = MonitorOverlay.rowsVisible(statsCollapsed)
        statusScroll.visibility = if (showRows) View.VISIBLE else View.GONE
        if (::statsAdvancedRow.isInitialized) {
            statsAdvancedRow.visibility =
                if (MonitorOverlay.advancedControlsVisible(statsCollapsed)) View.VISIBLE else View.GONE
        }
        if (::statsWindow.isInitialized) {
            statsWindow.background = statsWindowBackground(statsCollapsed)
        }
        if (::statsResizeHandle.isInitialized) {
            statsResizeHandle.visibility = if (statsCollapsed) View.GONE else View.VISIBLE
        }
        if (::pauseMonitorButton.isInitialized) {
            if (statsCollapsed) {
                pauseMonitorButton.visibility = View.GONE
            } else {
                updatePauseIcon()
            }
        }
        statsCollapseButton.setKind(
            if (statsCollapsed) {
                HudWindowIconView.Kind.CHEVRON_DOWN
            } else {
                HudWindowIconView.Kind.CHEVRON_UP
            },
        )
        // Action label plus a state description: TalkBack reads "Collapse
        // statistics, Expanded" (or the collapsed equivalent) without an extra
        // live announcement. Pre-API 30 merges the state into the label.
        statsCollapseButton.setAccessibleLabelAndState(
            getString(
                if (statsCollapsed) R.string.action_expand_stats else R.string.action_collapse_stats,
            ),
            getString(
                if (statsCollapsed) {
                    R.string.hud_stats_state_collapsed
                } else {
                    R.string.hud_stats_state_expanded
                },
            ),
        )
        if (::statsWindow.isInitialized) {
            val hostWidth = (
                if (::waterfallHolder.isInitialized) waterfallHolder.width else 0
            ).takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            updateStatsWindowWidth(hostWidth)
        }
        updateZoomSelectionVisibility()
    }

    /** Width of the stats window, honouring a remembered user-dragged width. */
    private fun statsWindowWidthPx(hostWidthPx: Int): Int {
        if (statsCollapsed) return dp(MonitorOverlay.COLLAPSED_BUTTON_DP.toInt())
        val density = resources.displayMetrics.density
        val minWidth = MonitorOverlay.minStatsWidthPx(density)
        val maxWidth = MonitorOverlay.maxStatsWidthPx(hostWidthPx, density)
        // A remembered manual width always wins: the adaptive width is only the
        // default for an untouched window, so collapsing and expanding again
        // never rewrites what the user dragged (a narrow 172 dp panel used to
        // jump back to the 260 dp adaptive width here).
        if (statsCustomWidthPx > 0) {
            return MonitorOverlay.statsWindowWidthPx(
                hostWidthPx = hostWidthPx,
                density = density,
                fontScale = resources.configuration.fontScale,
                collapsed = statsCollapsed,
                customWidthPx = statsCustomWidthPx,
            ).coerceIn(minWidth, maxWidth)
        }
        return MonitorOverlay.statsWindowWidthPx(
            hostWidthPx = hostWidthPx,
            density = density,
            fontScale = resources.configuration.fontScale,
            collapsed = statsCollapsed,
        ).coerceIn(minWidth, maxWidth)
    }

    /** True when the stats host is narrow enough for the compact row layout. */
    private fun statsNarrowHost(): Boolean {
        val host = (if (::waterfallHolder.isInitialized) waterfallHolder.width else 0)
            .takeIf { it > 0 }
            ?: return false
        return MonitorOverlay.isNarrowHost(host, resources.displayMetrics.density)
    }

    private fun statsHostHeightPx(): Int =
        (if (::waterfallHolder.isInitialized) waterfallHolder.height else 0)
            .takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

    /** Clamps and applies a dragged stats window size; 0 in either axis keeps auto sizing. */
    private fun resizeStatsWindow(widthPx: Int, scrollHeightPx: Int) {
        if (!::statsWindow.isInitialized || !::statusScroll.isInitialized) return
        val hostWidth = (
            if (::waterfallHolder.isInitialized) waterfallHolder.width else 0
        ).takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val density = resources.displayMetrics.density
        val minWidth = MonitorOverlay.minStatsWidthPx(density)
        val maxWidth = MonitorOverlay.maxStatsWidthPx(hostWidth, density)
        val minScroll = dp(60)
        val maxScroll = (
            statsHostHeightPx() - dp(MonitorOverlay.HEADER_HEIGHT_DP.toInt()) - dp(16)
        ).coerceAtLeast(minScroll)
        val width = widthPx.coerceIn(minWidth, maxWidth)
        val scrollHeight = scrollHeightPx.coerceIn(minScroll, maxScroll)
        statsCustomWidthPx = width
        statsCustomHeightPx = scrollHeight
        val params = statsWindow.layoutParams
        if (params.width != width) {
            params.width = width
            statsWindow.layoutParams = params
        }
        if (statusScroll.customHeightPx != scrollHeight) {
            statusScroll.customHeightPx = scrollHeight
            statusScroll.requestLayout()
        }
        val spec = currentHudRowSpec()
        if (spec != hudRowSpec) {
            hudRowSpec = spec
            applyHudRowSpec(spec)
        }
    }

    private fun persistStatsWindowSize() {
        if (statsCustomWidthPx <= 0 || statsCustomHeightPx <= 0) return
        val density = resources.displayMetrics.density
        AppPrefs.storeStatsWindowSizeDp(
            this,
            (statsCustomWidthPx / density).roundToInt(),
            (statsCustomHeightPx / density).roundToInt(),
        )
    }

    /** Re-applies the adaptive stats window width after the host resizes. */
    private fun updateStatsWindowWidth(hostWidthPx: Int) {
        if (hostWidthPx <= 0 || !::statsWindow.isInitialized) return
        val params = statsWindow.layoutParams ?: return
        val width = statsWindowWidthPx(hostWidthPx)
        if (params.width != width) {
            params.width = width
            statsWindow.layoutParams = params
        }
        // Narrow hosts also change row density, so refresh the spec even when
        // the width itself did not change (e.g. crossing the 480 dp threshold).
        val spec = currentHudRowSpec()
        if (spec != hudRowSpec) {
            hudRowSpec = spec
            applyHudRowSpec(spec)
        }
        if (statsCustomHeightPx > 0 && ::statusScroll.isInitialized) {
            val maxScroll = (
                statsHostHeightPx() - dp(MonitorOverlay.HEADER_HEIGHT_DP.toInt()) - dp(16)
            ).coerceAtLeast(dp(60))
            val clamped = statsCustomHeightPx.coerceAtMost(maxScroll)
            if (statusScroll.customHeightPx != clamped) {
                statusScroll.customHeightPx = clamped
                statusScroll.requestLayout()
            }
        }
    }

    /**
     * Toggles the realtime advanced-statistics rows. This is a pure UI
     * preference stored outside AnalysisConfig, so it neither changes the
     * configuration slot nor clears the waterfall.
     */
    private fun setShowAdvancedStats(enabled: Boolean, persist: Boolean) {
        showAdvancedStats = enabled
        if (persist) AppPrefs.storeShowAdvancedStats(this, enabled)
        if (::statsAdvancedSwitch.isInitialized && statsAdvancedSwitch.isChecked != enabled) {
            statsAdvancedSwitch.isChecked = enabled
        }
        // Start a fresh monitoring-period aggregation instead of mixing old
        // samples into the newly shown statistics.
        advancedStats.reset()
        advancedStatsLastSampleMs = 0L
        updateFooter()
    }

    /** Accessible explanation of every exported extended-statistics column. */
    private fun showAdvancedStatsHelp() {
        UiComponents.builder(this)
            .setTitle(R.string.stats_advanced_help_title)
            .setMessage(R.string.stats_advanced_help_message)
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    /**
     * Applies a waterfall history span chosen in the quick-parameter dialog.
     * The waterfall itself is intentionally preserved: only the history
     * duration changes, so no reset is required.
     */
    private fun applyWaterfallTimeSeconds(next: Int) {
        val clamped = TimeSpanControl.clampSeconds(next)
        if (clamped == config.waterfallTimeSeconds) return
        val updated = config.copy(waterfallTimeSeconds = clamped)
        config = updated
        appliedConfig = updated
        AppPrefs.save(this, updated)
        if (::waterfall.isInitialized) waterfall.timeSpanSeconds = clamped.toFloat()
        updateWaterfallTimeLabel()
        updateFooter()
    }

    /** Applies [spec] to every existing statistics row. */
    private fun applyHudRowSpec(spec: MonitorOverlay.HudRowSpec) {
        for (views in hudRowViews) {
            views.row.setPadding(dp(2), dp(spec.verticalPaddingDp), dp(2), dp(spec.verticalPaddingDp))
            views.label.maxLines = spec.labelMaxLines
            views.label.setLineSpacing(0f, spec.lineSpacingMultiplier)
            views.value.maxLines = spec.valueMaxLines
            views.value.setLineSpacing(0f, spec.lineSpacingMultiplier)
            // A label-less NOTE row lets the value span the full width.
            (views.label.layoutParams as LinearLayout.LayoutParams).weight = spec.labelWeight
            (views.value.layoutParams as LinearLayout.LayoutParams).weight =
                if (views.label.visibility == View.GONE) 1f else spec.valueWeight
        }
    }

    /** Row geometry for the current window width and system font scale. */
    private fun currentHudRowSpec(): MonitorOverlay.HudRowSpec {
        val density = resources.displayMetrics.density
        val windowWidth = if (::statsWindow.isInitialized) {
            statsWindow.layoutParams?.width?.takeIf { it > 0 }
        } else {
            null
        } ?: MonitorOverlay.statsWindowWidthPx(
            hostWidthPx = resources.displayMetrics.widthPixels,
            density = density,
            fontScale = resources.configuration.fontScale,
            collapsed = statsCollapsed,
        )
        return MonitorOverlay.rowSpec(
            availableRowWidthPx = MonitorOverlay.rowAvailableWidthPx(windowWidth, density),
            density = density,
            fontScale = resources.configuration.fontScale,
            narrowHost = statsNarrowHost(),
        )
    }

    /** Refreshes the icon-only live pause/resume control in the stats header. */
    private fun updatePauseIcon(state: MainUiState = viewModel.uiState.value) {
        if (!::pauseMonitorButton.isInitialized) return
        val recording = state.isRecording
        val liveCapturing = state.sessionState == AnalysisSession.State.CAPTURING && !recording
        val showPause = MonitorOverlay.pauseIconVisible(
            showPause = MonitorPause.showsPauseControl(
                tunerMode = config.tunerMode,
                replaying = state.isReplaying,
                recording = recording,
                liveCapturing = liveCapturing,
                paused = monitorPaused,
            ),
            footer = !config.tunerMode,
            collapsed = statsCollapsed,
        ) && !blackoutActive
        pauseMonitorButton.visibility = if (showPause) View.VISIBLE else View.GONE
        if (!showPause) return
        val effectivePaused = monitorPauseEffective(state)
        pauseMonitorButton.setKind(
            if (monitorPaused) HudWindowIconView.Kind.PLAY else HudWindowIconView.Kind.PAUSE,
        )
        val label = getString(
            if (monitorPaused) {
                R.string.action_resume_monitoring
            } else {
                R.string.action_pause_monitoring
            },
        )
        pauseMonitorButton.setAccessibleLabelAndState(
            label,
            getString(if (effectivePaused) R.string.status_paused else R.string.status_phase_monitoring),
        )
    }

    private fun toolButton(labelRes: Int, accent: Boolean = false, onClick: () -> Unit): Button =
        toolButtonText(getString(labelRes), accent, onClick)

    private fun toolButtonText(text: String, accent: Boolean = false, onClick: () -> Unit): Button =
        UiComponents.compactButton(
            this,
            text,
            if (accent) UiComponents.ActionRole.SECONDARY else UiComponents.ActionRole.NEUTRAL,
            onClick = onClick,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(6) }
        }

    private fun scopeBarButton(labelRes: Int, onClick: () -> Unit): Button =
        toolButton(labelRes, onClick = onClick).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            isSingleLine = false
            maxLines = 2
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(5), dp(4), dp(5))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
        }

    private fun updateScopeButtons() {
        if (!::scopeHoldButton.isInitialized) return
        val held = scope.isHeld()
        scopeHoldButton.text = getString(
            if (held) R.string.scope_run else R.string.scope_hold,
        )
        scopeHoldButton.setTextColor(
            color(if (held) R.color.accent else R.color.text_primary),
        )
        scopeHoldButton.setAccessibleLabelAndState(
            getString(if (held) R.string.scope_run else R.string.scope_hold),
            getString(if (held) R.string.a11y_scope_held else R.string.a11y_scope_running),
        )
        scopeCursorButton.setTextColor(
            color(if (config.scopeCursors) R.color.accent else R.color.text_primary),
        )
        // The check mark is a non-colour cue that cursors are enabled.
        scopeCursorButton.text = getString(
            if (config.scopeCursors) R.string.scope_cursors_on else R.string.scope_cursors,
        )
        scopeCursorButton.setAccessibleLabelAndState(
            getString(R.string.scope_cursors),
            getString(if (config.scopeCursors) R.string.a11y_state_on else R.string.a11y_state_off),
        )
    }

    private fun toggleScopeHold() {
        scope.setHold(!scope.isHeld())
        updateScopeButtons()
    }

    private fun toggleScopeCursors() {
        config = config.copy(scopeCursors = !config.scopeCursors)
        AppPrefs.save(this, config)
        applyScopeConfig()
    }

    private fun applyScopeConfig() {
        scope.configure(
            sampleRate = config.sampleRate,
            timePerDivisionMs = config.scopeTimePerDivMs,
            range = config.scopeRange,
            triggerLevel = config.scopeTriggerLevel,
            triggerRising = config.scopeTriggerRising,
            cursorsEnabled = config.scopeCursors,
        )
        updateScopeButtons()
    }

    /** Accessible reset of the oscilloscope settings, also used by the settings dialog. */
    private fun resetScopeSettings() {
        config = config.copy(
            scopeTimePerDivMs = AccessibilitySteps.defaultScopeTimePerDivisionMs(config.sampleRate),
            scopeRange = ScopeRange.AUTO,
            scopeTriggerLevel = 0f,
            scopeTriggerRising = true,
        )
        applyScopeConfig()
        AppPrefs.save(this, config)
        scope.announceAction(getString(R.string.a11y_scope_reset_done))
    }

    private fun openScopeSettings() {
        val available = ScopeMath.availableTimePerDivisionMs(config.sampleRate)
        var timeIndex = if (available.isEmpty()) {
            0
        } else {
            available.indices.minByOrNull { abs(available[it] - config.scopeTimePerDivMs) } ?: 0
        }
        val ranges = ScopeRange.entries
        var rangeIndex = config.scopeRange.ordinal.coerceIn(ranges.indices)
        var triggerLevel = config.scopeTriggerLevel.coerceIn(-1f, 1f)
        var triggerRising = config.scopeTriggerRising
        var suppress = false

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fun addLabel(text: String): TextView = TextView(this@MainActivity).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            this.text = text
            setPadding(0, dp(10), 0, dp(2))
        }
        fun dialogButton(text: String): Button = UiComponents.compactButton(
            this@MainActivity,
            text,
            UiComponents.ActionRole.NEUTRAL,
        ) {}

        val timeLabel = addLabel("")
        val rangeLabel = addLabel("")
        val triggerLabel = addLabel("")
        fun updateTimeLabel() {
            val time = if (available.isNotEmpty()) {
                available[timeIndex.coerceIn(available.indices)]
            } else {
                config.scopeTimePerDivMs
            }
            timeLabel.text = getString(R.string.scope_time_per_div) + ": " +
                getString(R.string.scope_time_value, formatScopeTime(this@MainActivity, time))
        }
        fun updateRangeLabel() {
            rangeLabel.text = getString(R.string.scope_vertical_range) + ": " +
                scopeRangeLabel(this@MainActivity, ranges[rangeIndex])
        }
        fun updateTriggerLabel() {
            triggerLabel.text = getString(R.string.scope_trigger_level) + ": " +
                formatScopeNumber(triggerLevel)
        }

        container.addView(timeLabel)
        val timeBar = SeekBar(this).apply {
            max = (available.size - 1).coerceAtLeast(0)
            progress = timeIndex.coerceAtLeast(0)
            contentDescription = getString(R.string.scope_time_per_div)
        }
        timeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppress || available.isEmpty()) return
                timeIndex = progress.coerceIn(available.indices)
                config = config.copy(scopeTimePerDivMs = available[timeIndex])
                updateTimeLabel()
                applyScopeConfig()
                AppPrefs.save(this@MainActivity, config)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        container.addView(timeBar)
        updateTimeLabel()

        container.addView(rangeLabel)
        val rangeBar = SeekBar(this).apply {
            max = ranges.lastIndex
            progress = rangeIndex
            contentDescription = getString(R.string.scope_vertical_range)
        }
        rangeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppress) return
                rangeIndex = progress.coerceIn(ranges.indices)
                config = config.copy(scopeRange = ranges[rangeIndex])
                updateRangeLabel()
                applyScopeConfig()
                AppPrefs.save(this@MainActivity, config)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        container.addView(rangeBar)
        updateRangeLabel()

        container.addView(triggerLabel)
        val triggerBar = SeekBar(this).apply {
            max = 200
            progress = ((triggerLevel + 1f) * 100f).roundToInt().coerceIn(0, 200)
            contentDescription = getString(R.string.scope_trigger_level)
        }
        triggerBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppress) return
                triggerLevel = progress / 100f - 1f
                config = config.copy(scopeTriggerLevel = triggerLevel)
                updateTriggerLabel()
                applyScopeConfig()
                AppPrefs.save(this@MainActivity, config)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        container.addView(triggerBar)
        updateTriggerLabel()

        container.addView(addLabel(getString(R.string.scope_trigger_slope)))
        val slopeButton = dialogButton(
            getString(
                if (triggerRising) R.string.scope_slope_rising else R.string.scope_slope_falling,
            ),
        )
        slopeButton.setOnClickListener {
            triggerRising = !triggerRising
            slopeButton.text = getString(
                if (triggerRising) R.string.scope_slope_rising else R.string.scope_slope_falling,
            )
            config = config.copy(scopeTriggerRising = triggerRising)
            applyScopeConfig()
            AppPrefs.save(this@MainActivity, config)
        }
        container.addView(
            slopeButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )

        val resetButton = dialogButton(getString(R.string.scope_reset))
        resetButton.setOnClickListener {
            val defaultMs = AccessibilitySteps.defaultScopeTimePerDivisionMs(config.sampleRate)
            val defaultIndex = available.indices.minByOrNull { abs(available[it] - defaultMs) } ?: 0
            timeIndex = defaultIndex
            rangeIndex = ScopeRange.AUTO.ordinal
            triggerLevel = 0f
            triggerRising = true
            suppress = true
            timeBar.progress = timeIndex
            rangeBar.progress = rangeIndex
            triggerBar.progress = 100
            suppress = false
            config = config.copy(
                scopeTimePerDivMs = if (available.isNotEmpty()) {
                    available.getOrElse(timeIndex) { 2f }
                } else {
                    2f
                },
                scopeRange = ScopeRange.AUTO,
                scopeTriggerLevel = 0f,
                scopeTriggerRising = true,
            )
            updateTimeLabel()
            updateRangeLabel()
            updateTriggerLabel()
            slopeButton.text = getString(R.string.scope_slope_rising)
            applyScopeConfig()
            AppPrefs.save(this@MainActivity, config)
            resetButton.announceAction(getString(R.string.a11y_scope_reset_done))
        }
        container.addView(
            resetButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )

        UiComponents.builder(this)
            .setTitle(R.string.scope_settings)
            .setView(container)
            .setPositiveButton(R.string.scope_close, null)
            .show()
    }

    // Divider drags are coordinate-driven; accessibility adjusts height through
    // the taller/shorter custom actions and DPAD events rather than a click.
    @SuppressLint("ClickableViewAccessibility")
    private fun wireDivider() {
        var startY = 0f
        var startFraction = config.waterfallFraction
        var area = 1f
        divider.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    startFraction = config.waterfallFraction
                    area = (spectrum.height + waterfallHolder.height).coerceAtLeast(1).toFloat()
                    v.isPressed = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    // The divider sits above the waterfall: moving it down
                    // grows the spectrum and shrinks the waterfall.
                    val fraction = (startFraction - (event.rawY - startY) / area).coerceIn(0.2f, 0.7f)
                    if (fraction != config.waterfallFraction) {
                        config = config.copy(waterfallFraction = fraction)
                        applyWeights(fraction)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    AppPrefs.save(this, config)
                    true
                }
                else -> false
            }
        }
    }

    private fun applyWeights(fraction: Float) {
        val fractionClamped = fraction.coerceIn(0.2f, 0.7f)
        val slp = spectrumHolder.layoutParams as LinearLayout.LayoutParams
        slp.weight = (1f - fractionClamped) * 1000f
        spectrumHolder.layoutParams = slp
        val wlp = waterfallHolder.layoutParams as LinearLayout.LayoutParams
        wlp.weight = fractionClamped * 1000f
        waterfallHolder.layoutParams = wlp
        val percent = AccessibilitySteps.waterfallPercent(fractionClamped)
        if (::divider.isInitialized) {
            divider.setAccessibleLabelAndState(
                getString(R.string.a11y_divider_label),
                dividerStateText(),
            )
        }
        if (::waterfallOverlay.isInitialized) {
            waterfallOverlay.waterfallSharePercent = percent
        }
    }

    private fun dividerStateText(): String {
        val heightText =
            getString(R.string.a11y_waterfall_height, AccessibilitySteps.waterfallPercent(config.waterfallFraction))
        val peak = currentDisplayPeaks().firstOrNull() ?: return heightText
        return getString(
            R.string.a11y_waterfall_height_peak,
            heightText,
            PeakLabel.format(peak.frequencyHz, peak.db),
        )
    }

    private fun adjustWaterfallShare(delta: Float) {
        val next = AccessibilitySteps.nudgeWaterfallShare(config.waterfallFraction, delta)
        if (next != config.waterfallFraction) {
            config = config.copy(waterfallFraction = next)
            applyWeights(next)
            AppPrefs.save(this, config)
        }
        if (::divider.isInitialized) divider.announceAction(dividerStateText())
    }

    /** Accessible alternative to the two-finger waterfall history pinch. */
    private fun stepWaterfallTimeSpan(longer: Boolean) {
        val next = AccessibilitySteps.stepTimeSpanSeconds(config.waterfallTimeSeconds, longer)
        if (next != config.waterfallTimeSeconds) {
            config = config.copy(waterfallTimeSeconds = next)
            waterfall.timeSpanSeconds = next.toFloat()
            updateWaterfallTimeLabel()
            AppPrefs.save(this, config)
            updateFooter()
        }
        if (::waterfallOverlay.isInitialized) {
            waterfallOverlay.announceAction(
                getString(R.string.waterfall_time_current, formatTimeSpan(config.waterfallTimeSeconds)),
            )
        }
    }

    private fun onWaterfallTimeScale(ratio: Float, finished: Boolean) {
        if (!timeGestureActive) {
            pendingTimeSpanSeconds = config.waterfallTimeSeconds.toFloat()
            timeGestureActive = true
        }
        if (!finished) {
            pendingTimeSpanSeconds = (pendingTimeSpanSeconds / ratio).coerceIn(5f, 3600f)
        }
        val next = pendingTimeSpanSeconds.roundToInt().coerceIn(5, 3600)
        if (next != config.waterfallTimeSeconds) {
            config = config.copy(waterfallTimeSeconds = next)
            waterfall.timeSpanSeconds = next.toFloat()
            updateWaterfallTimeLabel()
            val now = System.currentTimeMillis()
            if (now - lastFooterUpdate >= 200) {
                lastFooterUpdate = now
                updateFooter()
            }
        }
        if (finished) {
            timeGestureActive = false
            AppPrefs.save(this, config)
            updateFooter()
        }
    }

    private fun formatTimeSpan(seconds: Int): String = when {
        seconds < 60 -> getString(R.string.time_seconds, seconds)
        seconds < 3600 -> getString(R.string.time_minutes, seconds / 60f)
        else -> getString(R.string.time_hours, seconds / 3600f)
    }

    private fun updateWaterfallTimeLabel() {
        val span = formatTimeSpan(config.waterfallTimeSeconds)
        if (::waterfallOverlay.isInitialized) {
            waterfallOverlay.timeSpanText = span
            waterfallOverlay.timeSpanSeconds = config.waterfallTimeSeconds.toFloat()
        }
    }

    /**
     * Keeps the bottom-left watermark clear of the spectrum's left dB axis
     * labels by insetting it past their widest label.
     */
    private fun updateTitleWatermarkMargin() {
        val lp = titleWatermark.layoutParams as? FrameLayout.LayoutParams ?: return
        val inset = spectrum.leftAxisInsetPx()
        if (lp.marginStart != inset) {
            lp.marginStart = inset
            titleWatermark.layoutParams = lp
        }
    }

    private fun toggleRun() {
        when (AnalysisSession.state) {
            AnalysisSession.State.REPLAYING -> {
                exitReplay()
            }
            AnalysisSession.State.CAPTURING -> {
                if (AnalysisSession.recording) {
                    if (monitorPaused) {
                        // Recording may start from a paused monitor: stop saving
                        // and restore the paused monitoring state.
                        pauseMonitoring()
                    } else {
                        // Stop saving but keep the live monitor running in the same
                        // foreground service.
                        beginCapture(recording = false)
                    }
                } else {
                    startRecordingWithPermission()
                }
            }
            else -> startRecordingWithPermission()
        }
    }

    private fun toggleReplayPause() {
        if (AnalysisSession.replayPaused) {
            AnalysisSession.resumeReplay()
        } else {
            AnalysisSession.pauseReplay()
        }
        viewModel.syncSession()
        updateRunState()
        updateFooter()
    }

    /** Builds one button of the replay transport row (#25), 48dp touch target. */
    private fun replayButton(label: String, onClick: () -> Unit): Button =
        UiComponents.actionButton(
            this,
            label,
            UiComponents.ActionRole.SECONDARY,
            textSizeSp = 12f,
            paddingHDp = 6,
            paddingVDp = 6,
            minHeightDp = 48,
            minWidthDp = 48,
            onClick = onClick,
        )

    /** Advances the speed preset (0.5x -> 1x -> 1.5x -> 2x -> 0.5x). */
    private fun cycleReplaySpeed() {
        AnalysisSession.setReplaySpeed(ReplaySpeeds.next(AnalysisSession.replaySpeed))
        syncReplayControls()
    }

    /** Jumps the replay by [deltaMs] relative to the current position. */
    private fun seekReplayBy(deltaMs: Long) {
        AnalysisSession.seekReplayByMs(deltaMs)
        syncReplayControls()
    }

    /**
     * Mirrors the replay progress/speed snapshot into the transport controls.
     * Called from the 200 ms replay tick (and immediately after user actions),
     * never from the analysis publish path; snapshots are consistent
     * immutable objects read from [AnalysisSession].
     */
    private fun syncReplayControls() {
        if (!::replayControls.isInitialized) return
        val progress = AnalysisSession.replayProgress
        val speedLabel = ReplaySpeeds.label(AnalysisSession.replaySpeed)
        if (replaySpeedButton.text.toString() != speedLabel) replaySpeedButton.text = speedLabel
        replaySpeedButton.setAccessibleLabelAndState(
            getString(R.string.replay_speed_a11y, speedLabel),
            null,
        )
        if (!progress.hasDuration) {
            replaySeekRow.visibility = View.GONE
            replayProgressBar.setAccessibleLabelAndState(
                getString(R.string.replay_progress_label),
                null,
            )
            return
        }
        replaySeekRow.visibility = View.VISIBLE
        if (!replaySeekDragging) {
            val permille = ReplayTime.fractionToPermille(progress.fraction)
            if (replayProgressBar.progress != permille) replayProgressBar.progress = permille
            val text = ReplayTime.formatPosition(progress.positionMs, progress.totalMs)
            if (replayTimeText.text.toString() != text) replayTimeText.text = text
        }
        replayProgressBar.setAccessibleLabelAndState(
            getString(
                R.string.replay_progress_a11y,
                ReplayTime.format(progress.positionMs),
                ReplayTime.format(progress.totalMs),
            ),
            getString(
                if (AnalysisSession.replayPaused) R.string.a11y_replay_paused
                else R.string.a11y_replay_playing,
            ),
        )
    }

    private fun toggleMonitorPause() {
        val state = viewModel.uiState.value
        if (monitorPaused) {
            // Resume only applies to plain live monitoring; recording, replay
            // and tuner mode keep running and restore the pause afterwards.
            if (!MonitorPause.isEffectivelyPaused(
                    paused = true,
                    tunerMode = config.tunerMode,
                    recording = state.isRecording,
                    replaying = state.isReplaying,
                )
            ) {
                return
            }
            resumeMonitoringFromPause()
            if (::pauseMonitorButton.isInitialized) {
                pauseMonitorButton.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            }
            return
        }
        val canPause = MonitorPause.canPause(
            tunerMode = config.tunerMode,
            capturing = state.sessionState == AnalysisSession.State.CAPTURING,
            recording = state.isRecording,
            replaying = state.isReplaying,
            blackout = blackoutActive,
        )
        if (canPause) {
            pauseMonitoring()
            if (::pauseMonitorButton.isInitialized) {
                pauseMonitorButton.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            }
        }
    }

    /** Shared resume path for the main pause button and the generator overlay. */
    private fun resumeMonitoringFromPause() {
        if (!monitorPaused) return
        monitorPaused = false
        if (AnalysisSession.state == AnalysisSession.State.IDLE) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                beginCapture(recording = false)
            } else if (!permissionRequestInFlight) {
                pendingRecording = false
                requestCapturePermissions()
            }
        }
        viewModel.syncSession()
        updateRunState()
        updateFooter()
    }

    /**
     * Pauses live monitoring by stopping the capture worker and foreground
     * service, then freezing the screen in an explicit paused state. Settings
     * and slot selection stay intact; queued frames are dropped and the next
     * resume starts a fresh session with newly captured audio.
     */
    private fun pauseMonitoring() {
        if (blackoutActive) exitBlackout()
        monitorPaused = true
        AnalysisSession.stopCapture()
        stopService(Intent(this, CaptureService::class.java))
        clearPendingDisplayFrames()
        clearPerformanceEvidence()
        resetAdvancedStats()
        lastLevel = null
        lastLoudness = null
        lastPitch = null
        lastTunerLevel = null
        lastFrame = null
        resetPeakTracking()
        pendingBaselineSave = false
        inspectDb = Float.NaN
        if (liveCheck != null) {
            invalidateLiveCheck(LiveCheckInvalidation.SESSION_CHANGED, notify = false)
        }
        if (triggerPreview != null) {
            invalidateTriggerPreview(TriggerPreviewInvalidation.SESSION_CHANGED, notify = false)
        }
        viewModel.syncSession()
        updateRunState()
        updateFooter()
    }

    /** Pause intent only takes effect for plain live monitoring. */
    private fun monitorPauseEffective(state: MainUiState): Boolean =
        MonitorPause.isEffectivelyPaused(
            paused = monitorPaused,
            tunerMode = config.tunerMode,
            recording = state.isRecording,
            replaying = state.isReplaying,
        )

    /**
     * Frame handlers must keep working for recording, replay and tuner even
     * when a pause intent is remembered from before the transition.
     */
    private fun pauseAllowsFrames(): Boolean = MonitorPause.frameAllowed(
        paused = monitorPaused,
        tunerMode = config.tunerMode,
        recording = AnalysisSession.recording,
        replaying = AnalysisSession.state == AnalysisSession.State.REPLAYING,
        active = AnalysisSession.isActive(),
    )

    private fun startRecordingWithPermission() {
        val validation = SessionStatusUi.validationMessage(this, config)
        if (validation != null) {
            Toast.makeText(this, validation, Toast.LENGTH_LONG).show()
            updateRunState()
            updateFooter()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingRecording = true
            requestCapturePermissions()
            return
        }
        beginCapture(recording = true)
    }

    private fun toggleTunerRun() {
        // The tuner has no Stop control: leaving tuner mode (or backgrounding
        // the app) is the exit path, and tuner capture never records.
        if (AnalysisSession.isActive()) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingRecording = false
            requestCapturePermissions()
            return
        }
        if (!config.tunerMode) monitorPaused = false
        beginCapture(recording = false)
    }

    /**
     * Enters or leaves the dedicated tuner-only mode. The setting is persisted
     * independently of `showTuner`; entering stops any replay/recording so the
     * lightweight tuner path never writes files, and leaving restores the
     * normal screen and live monitoring.
     */
    private fun setTunerMode(enabled: Boolean) {
        if (config.tunerMode == enabled) return
        if (blackoutActive) exitBlackout()
        stopReferenceTone()
        val updated = config.copy(tunerMode = enabled)
        config = updated
        AppPrefs.save(this, updated)
        appliedConfig = updated
        AnalysisSession.stop()
        stopService(Intent(this, CaptureService::class.java))
        lastPitch = null
        lastLevel = null
        lastTunerLevel = null
        lastLoudness = null
        clearPerformanceEvidence()
        resetAdvancedStats()
        clearPendingDisplayFrames()
        lastFrame = null
        resetPeakTracking()
        pendingBaselineSave = false
        inspectDb = Float.NaN
        resetRangeOnNextFrame = true
        switchWaterfallHistory(null)
        spectrum.setDifferenceFrame(null)
        viewModel.syncSession()
        applyConfig(viewModel.uiState.value)
        updateRunState()
        updateFooter()
        // Entering tuner mode always starts the tuner; leaving it restores the
        // previous pause state instead of silently resuming monitoring.
        val shouldRun = updated.tunerMode || !monitorPaused
        if (shouldRun) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                beginCapture(recording = false)
            } else if (!permissionRequestInFlight) {
                pendingRecording = false
                requestCapturePermissions()
            }
        }
    }

    private fun showToolsDialog() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
            background = UiStyle.controlBackground(
                this@MainActivity,
                fillRes = R.color.panel,
                strokeRes = R.color.divider,
                radiusDp = 16,
            )
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        panel.addView(
            TextView(this).apply {
                text = getString(R.string.action_tools)
                setTextColor(color(R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) },
        )
        val dialog = UiComponents.builder(this).setView(panel).create()
        fun addToolRow(label: String, selected: Boolean, onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                isClickable = true
                isFocusable = true
                background = UiStyle.controlBackground(
                    this@MainActivity,
                    fillRes = R.color.bg,
                    strokeRes = R.color.button_stroke,
                    radiusDp = 10,
                )
                setOnClickListener {
                    dialog.dismiss()
                    onClick()
                }
            }
            row.addView(
                TextView(this).apply {
                    text = label
                    setTextColor(color(R.color.text_primary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (selected) {
                row.addView(
                    TextView(this).apply {
                        text = "✓"
                        setTextColor(color(R.color.accent))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    },
                )
            }
            content.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) },
            )
        }
        fun addGroupHeader(label: String) {
            content.addView(
                View(this).apply { setBackgroundColor(color(R.color.divider)) },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(1),
                ).apply { topMargin = dp(14) },
            )
            content.addView(
                TextView(this).apply {
                    text = label
                    setTextColor(color(R.color.accent))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10); bottomMargin = dp(2) },
            )
        }
        addToolRow(getString(R.string.action_tuner_mode), selected = false) {
            setTunerMode(true)
        }
        addToolRow(getString(R.string.tools_item_scope), selected = config.showScope) {
            toggleScopeStrip()
        }
        addToolRow(getString(R.string.tools_item_signal_generator), selected = false) {
            openSignalGeneratorOverlay()
        }
        addToolRow(getString(R.string.tools_item_loudness_meter), selected = false) {
            openLoudnessMeter()
        }
        addToolRow(getString(R.string.learning_center_title), selected = false) {
            openLearningCenterFromTools()
        }
        addGroupHeader(getString(R.string.tools_section_acoustic))
        addToolRow(getString(R.string.tools_item_rt60), selected = false) {
            startActivity(Intent(this, Rt60Activity::class.java))
        }
        addToolRow(getString(R.string.tools_item_room_modes), selected = false) {
            startActivity(Intent(this, RoomModesActivity::class.java))
        }
        addToolRow(getString(R.string.tools_item_thd), selected = false) {
            startActivity(Intent(this, ThdActivity::class.java))
        }
        addToolRow(getString(R.string.tools_item_order), selected = false) {
            startActivity(Intent(this, OrderActivity::class.java))
        }
        val cancelButton = UiComponents.dialogButton(
            this,
            getString(android.R.string.cancel),
            UiComponents.ActionRole.NEUTRAL,
        ) { dialog.dismiss() }
        val scroll = MaxHeightScrollView(this).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            customHeightPx = (resources.displayMetrics.heightPixels * TOOLS_DIALOG_SCROLL_FRACTION).toInt()
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        panel.addView(
            cancelButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )
        dialog.setOnShowListener {
            val window = dialog.window ?: return@setOnShowListener
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = (resources.displayMetrics.widthPixels * 0.88f)
                .toInt()
                .coerceAtMost(dp(420))
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    /** Shows or hides the oscilloscope strip from the tools list (#3). */
    private fun toggleScopeStrip() {
        val updated = config.copy(showScope = !config.showScope)
        config = updated
        AppPrefs.save(this, updated)
        applyConfig(viewModel.uiState.value)
        Toast.makeText(
            this,
            getString(if (updated.showScope) R.string.tools_scope_shown else R.string.tools_scope_hidden),
            Toast.LENGTH_SHORT,
        ).show()
    }

    /** Learning center lives under Tools instead of Settings (#13). */
    private fun openLearningCenterFromTools() {
        startActivity(Intent(this, LearningCenterActivity::class.java))
    }

    /**
     * Floating signal generator on the main screen (#2). It shares
     * [SignalGeneratorPanel] with the standalone activity and adds a
     * pause-listening toggle so the generated tone does not have to feed back
     * into the live spectrum.
     */
    private fun openSignalGeneratorOverlay() {
        val existing = signalGeneratorOverlay
        if (existing != null) {
            existing.bringToFront()
            return
        }
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val density = resources.displayMetrics.density
        val sideMargin = SignalWindowSizing.px(SignalWindowSizing.SIDE_MARGIN_DP, density)
        val topMarginPx = SignalWindowSizing.px(SignalWindowSizing.TOP_MARGIN_DP, density)
        signalGeneratorWidthPx = SignalWindowSizing.initialWidthPx(
            AppPrefs.signalWindowWidthDp(this),
            screenWidth,
            density,
        )
        signalGeneratorHeightCapPx = SignalWindowSizing.initialHeightCapPx(
            AppPrefs.signalWindowHeightDp(this),
            screenHeight,
            density,
        )
        val headerHeight = SignalWindowSizing.px(SignalWindowSizing.HEADER_DP, density)
        signalGeneratorCollapsed = false
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = signalGeneratorBackground()
            elevation = dp(8).toFloat()
            isClickable = true
            setOnClickListener { }
        }
        // The header toggles the collapsed button; child buttons consume their
        // own taps first, like the statistics header.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
            minimumHeight = headerHeight
            isClickable = true
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { toggleSignalGeneratorCollapsed() }
        }
        val title = TextView(this).apply {
            text = getString(R.string.tools_item_signal_generator)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        val resizeHandle = TextView(this).apply {
            text = "◢"
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.signal_resize_handle)
            setOnTouchListener { view, event -> handleSignalGeneratorResizeTouch(view, event) }
        }
        val collapseButton = HudWindowIconView(this, HudWindowIconView.Kind.CHEVRON_UP).apply {
            setOnClickListener { toggleSignalGeneratorCollapsed() }
        }
        val closeButton = TextView(this).apply {
            text = "×"
            contentDescription = getString(R.string.action_close)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { closeSignalGeneratorOverlay() }
        }
        header.addView(
            title,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            collapseButton,
            LinearLayout.LayoutParams(dp(44), headerHeight),
        )
        header.addView(
            closeButton,
            LinearLayout.LayoutParams(dp(44), headerHeight),
        )
        val panel = SignalGeneratorPanel(this, showListeningToggle = true).apply {
            listeningPaused = monitorPaused
            onListeningToggle = { paused -> setGeneratorListeningPaused(paused) }
            setMaxVisibleHeightPx(signalGeneratorHeightCapPx)
        }
        // The drag handle sits on the bottom-right corner of the panel, so the
        // top-left of the window stays put and dragging up/down shortens or
        // grows the window height while the handle follows the finger. Putting
        // it in the top header (the old place) meant only left/right drags did
        // anything useful, because the top edge is pinned below the status bar.
        val handleSize = SignalWindowSizing.px(SignalWindowSizing.HANDLE_DP, density)
        val panelHost = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        panelHost.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        panelHost.addView(
            resizeHandle,
            FrameLayout.LayoutParams(
                handleSize,
                handleSize,
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                marginEnd = dp(2)
                bottomMargin = dp(2)
            },
        )
        // Wrapped height shrinks the panel to its controls instead of
        // reserving a fixed share of the screen with blank space.
        container.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        container.addView(
            panelHost,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        rootContainer.addView(
            container,
            FrameLayout.LayoutParams(
                signalGeneratorWidthPx,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                topMargin = topMarginPx
                marginStart = sideMargin
            },
        )
        signalGeneratorOverlay = container
        signalGeneratorPanel = panel
        signalGeneratorPanelHost = panelHost
        signalGeneratorHeader = header
        signalGeneratorTitle = title
        signalGeneratorResizeHandle = resizeHandle
        signalGeneratorCollapseButton = collapseButton
        signalGeneratorCloseButton = closeButton
        applySignalGeneratorCollapsed()
    }

    private fun closeSignalGeneratorOverlay() {
        val panel = signalGeneratorPanel
        val container = signalGeneratorOverlay
        signalGeneratorCollapsed = false
        signalGeneratorPanel = null
        signalGeneratorPanelHost = null
        signalGeneratorOverlay = null
        signalGeneratorHeader = null
        signalGeneratorTitle = null
        signalGeneratorResizeHandle = null
        signalGeneratorCollapseButton = null
        signalGeneratorCloseButton = null
        if (panel != null) {
            panel.stopPlayback()
            panel.close()
        }
        if (container != null) rootContainer.removeView(container)
        if (monitorPaused) resumeMonitoringFromPause()
    }

    private fun signalGeneratorBackground(): GradientDrawable = UiStyle.controlBackground(
        this,
        fillRes = R.color.panel,
        strokeRes = R.color.button_stroke,
        radiusDp = 10,
    )

    private fun handleSignalGeneratorResizeTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.isPressed = true
                signalGeneratorDragStartX = event.rawX
                signalGeneratorDragStartY = event.rawY
                signalGeneratorDragStartWidth =
                    signalGeneratorOverlay?.width?.takeIf { it > 0 } ?: signalGeneratorWidthPx
                signalGeneratorDragStartHeight =
                    signalGeneratorPanel?.visibleContentHeightPx?.takeIf { it > 0 }
                        ?: signalGeneratorHeightCapPx
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - signalGeneratorDragStartX).toInt()
                val dy = (event.rawY - signalGeneratorDragStartY).toInt()
                resizeSignalGeneratorOverlay(
                    widthPx = signalGeneratorDragStartWidth + dx,
                    heightPx = signalGeneratorDragStartHeight + dy,
                )
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                view.isPressed = false
                persistSignalGeneratorSize()
                return true
            }
            else -> return false
        }
    }

    private fun resizeSignalGeneratorOverlay(widthPx: Int, heightPx: Int) {
        if (signalGeneratorOverlay == null) return
        val metrics = resources.displayMetrics
        // The dragged size is remembered as requested; the applied size is
        // re-clamped against the current screen/content by applySignalGeneratorSize.
        signalGeneratorWidthPx = SignalWindowSizing.clampWidthPx(
            widthPx,
            metrics.widthPixels,
            metrics.density,
        )
        signalGeneratorHeightCapPx = SignalWindowSizing.clampPanelHeightPx(
            heightPx = heightPx,
            screenHeightPx = metrics.heightPixels,
            density = metrics.density,
            contentHeightPx = signalGeneratorPanel?.contentHeightPx ?: 0,
        )
        applySignalGeneratorSize()
    }

    /**
     * Applies the remembered window size, clamped to the current screen and to
     * the panel content height. Only the applied size is adjusted here so a
     * temporary size change (keyboard, rotation) does not overwrite the size the
     * user chose.
     */
    private fun applySignalGeneratorSize() {
        val container = signalGeneratorOverlay ?: return
        val metrics = resources.displayMetrics
        val width = SignalWindowSizing.clampWidthPx(
            signalGeneratorWidthPx,
            metrics.widthPixels,
            metrics.density,
        )
        val height = SignalWindowSizing.clampPanelHeightPx(
            heightPx = signalGeneratorHeightCapPx,
            screenHeightPx = metrics.heightPixels,
            density = metrics.density,
            contentHeightPx = signalGeneratorPanel?.contentHeightPx ?: 0,
        )
        val params = container.layoutParams
        // Collapsed means "one button": the stored width must not expand it.
        if (!signalGeneratorCollapsed && params.width != width) {
            params.width = width
            container.layoutParams = params
        }
        signalGeneratorPanel?.setMaxVisibleHeightPx(height)
    }

    /** Re-clamps the floating panel after a rotation or window size change. */
    private fun reclampSignalGeneratorOverlay() {
        if (signalGeneratorOverlay == null) return
        applySignalGeneratorSize()
    }

    private fun persistSignalGeneratorSize() {
        val density = resources.displayMetrics.density
        if (signalGeneratorWidthPx <= 0 || signalGeneratorHeightCapPx <= 0) return
        AppPrefs.storeSignalWindowSizeDp(
            this,
            SignalWindowSizing.toDp(signalGeneratorWidthPx, density),
            SignalWindowSizing.toDp(signalGeneratorHeightCapPx, density),
        )
    }

    /** Header tap: collapse the panel to its single expand button, or reopen it. */
    private fun toggleSignalGeneratorCollapsed() {
        if (signalGeneratorOverlay == null) return
        signalGeneratorCollapsed = !signalGeneratorCollapsed
        signalGeneratorCollapseButton?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        applySignalGeneratorCollapsed()
    }

    private fun applySignalGeneratorCollapsed() {
        val container = signalGeneratorOverlay ?: return
        val collapsed = signalGeneratorCollapsed
        signalGeneratorPanel?.visibility = if (collapsed) View.GONE else View.VISIBLE
        signalGeneratorPanelHost?.visibility = if (collapsed) View.GONE else View.VISIBLE
        signalGeneratorResizeHandle?.visibility = if (collapsed) View.GONE else View.VISIBLE
        signalGeneratorCloseButton?.visibility = if (collapsed) View.GONE else View.VISIBLE
        signalGeneratorTitle?.visibility = if (collapsed) View.GONE else View.VISIBLE
        signalGeneratorHeader?.setPadding(
            if (collapsed) 0 else dp(12),
            0,
            if (collapsed) 0 else dp(4),
            0,
        )
        signalGeneratorCollapseButton?.let { button ->
            button.setKind(
                if (collapsed) {
                    HudWindowIconView.Kind.CHEVRON_DOWN
                } else {
                    HudWindowIconView.Kind.CHEVRON_UP
                },
            )
            button.setAccessibleLabelAndState(
                getString(
                    if (collapsed) {
                        R.string.action_expand_signal_generator
                    } else {
                        R.string.action_collapse_signal_generator
                    },
                ),
                getString(
                    if (collapsed) {
                        R.string.hud_stats_state_collapsed
                    } else {
                        R.string.hud_stats_state_expanded
                    },
                ),
            )
        }
        val params = container.layoutParams as? FrameLayout.LayoutParams ?: return
        val width = if (collapsed) ViewGroup.LayoutParams.WRAP_CONTENT else signalGeneratorWidthPx
        if (params.width != width) {
            params.width = width
            container.layoutParams = params
        }
    }

    private fun setGeneratorListeningPaused(paused: Boolean) {
        if (paused) {
            val state = viewModel.uiState.value
            val canPause = MonitorPause.canPause(
                tunerMode = config.tunerMode,
                capturing = state.sessionState == AnalysisSession.State.CAPTURING,
                recording = state.isRecording,
                replaying = state.isReplaying,
                blackout = blackoutActive,
            )
            if (monitorPaused) return
            if (canPause) {
                pauseMonitoring()
            } else {
                signalGeneratorPanel?.listeningPaused = false
            }
        } else if (monitorPaused) {
            resumeMonitoringFromPause()
        }
    }

    /**
     * The loudness meter opens its own AudioRecord, so the main monitor's capture
     * (or replay) is stopped first to keep a single microphone client. Leaving the
     * meter lets onResume restart live monitoring when the monitor is not paused.
     */
    private fun openLoudnessMeter() {
        val wasRecording =
            AnalysisSession.state == AnalysisSession.State.CAPTURING && AnalysisSession.recording
        if (AnalysisSession.isActive()) {
            AnalysisSession.stop()
            stopEverything()
        } else if (tunerTonePlayer.isPlaying) {
            stopReferenceTone()
        }
        if (wasRecording) {
            Toast.makeText(this, R.string.tools_recording_stopped, Toast.LENGTH_LONG).show()
        }
        startActivity(Intent(this, LoudnessMeterActivity::class.java))
    }

    private fun tunerPresetLabelRes(preset: TunerPreset): Int = when (preset) {
        TunerPreset.CHROMATIC -> R.string.tuner_preset_chromatic
        TunerPreset.GUITAR -> R.string.tuner_preset_guitar
        TunerPreset.BASS -> R.string.tuner_preset_bass
        TunerPreset.UKULELE -> R.string.tuner_preset_ukulele
        TunerPreset.VIOLIN -> R.string.tuner_preset_violin
        TunerPreset.VIOLA -> R.string.tuner_preset_viola
        TunerPreset.CELLO -> R.string.tuner_preset_cello
    }

    private fun showTunerPresetPicker() {
        val presets = TunerPreset.entries
        val labels = presets.map { getString(tunerPresetLabelRes(it)) }.toTypedArray()
        UiComponents.builder(this)
            .setTitle(R.string.tuner_preset_picker_title)
            .setSingleChoiceItems(labels, presets.indexOf(tunerPreset)) { dialog, which ->
                dialog.dismiss()
                setTunerPreset(presets[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun setTunerPreset(preset: TunerPreset) {
        if (tunerPreset == preset) return
        stopReferenceTone()
        tunerPreset = preset
        tunerTarget = null
        AppPrefs.saveTunerSelection(this, preset, null)
        updateTunerSelectorUi()
        updateTunerPanel()
    }

    private fun setTunerTarget(target: TunerTarget?) {
        if (tunerTarget == target) return
        stopReferenceTone()
        tunerTarget = target
        AppPrefs.saveTunerSelection(this, tunerPreset, target?.noteName)
        updateTunerSelectorUi()
        updateTunerPanel()
    }

    private fun styleTunerChoiceButton(button: Button, label: String, selected: Boolean) {
        button.isSelected = selected
        button.setTextColor(color(if (selected) R.color.accent else R.color.text_primary))
        button.background = UiStyle.controlBackground(
            this,
            fillRes = R.color.button_bg,
            strokeRes = if (selected) R.color.accent else R.color.button_stroke,
        )
        button.setAccessibleLabelAndState(
            label,
            if (selected) getString(R.string.a11y_selected) else null,
        )
    }

    /** Updates the preset/target selector and reference-tone control without touching live readouts. */
    private fun updateTunerSelectorUi() {
        if (!::tunerPresetButton.isInitialized) return
        val presetLabel = getString(tunerPresetLabelRes(tunerPreset))
        tunerPresetButton.text = presetLabel
        tunerPresetButton.setAccessibleLabelAndState(
            getString(R.string.tuner_preset_picker_title),
            presetLabel,
        )
        tunerTargetRow.removeAllViews()
        tunerTargetButtons.clear()
        val targets = tunerPreset.targets
        tunerTargetScroll.visibility = if (targets.isEmpty()) View.GONE else View.VISIBLE
        if (targets.isNotEmpty()) {
            val auto = toolButton(R.string.tuner_string_auto) { setTunerTarget(null) }
            tunerTargetRow.addView(auto)
            tunerTargetButtons.add(null to auto)
            for (target in targets) {
                val button = toolButton(R.string.tuner_string_auto) { setTunerTarget(target) }
                button.text = target.noteName
                tunerTargetRow.addView(button)
                tunerTargetButtons.add(target to button)
            }
            for ((target, button) in tunerTargetButtons) {
                val label = if (target == null) {
                    getString(R.string.tuner_string_auto)
                } else {
                    getString(
                        R.string.tuner_string_a11y,
                        target.noteName,
                        String.format(Locale.US, "%.2f", target.frequencyHz),
                    )
                }
                styleTunerChoiceButton(button, label, target == tunerTarget)
            }
        }
        tunerTargetScroll.post { centerSelectedTunerTarget() }
        updateTunerToneButton()
    }

    /** The two main-screen tuner readout switches live in the tuner panel (#4). */
    private fun setTunerPreference(showReadout: Boolean? = null, confidence: Boolean? = null) {
        val updated = config.copy(
            showTuner = showReadout ?: config.showTuner,
            tunerReadoutConfidence = confidence ?: config.tunerReadoutConfidence,
        )
        if (updated == config) return
        config = updated
        AppPrefs.save(this, updated)
        applyConfig()
        updateTunerPanel()
    }

    /**
     * Keeps the selected target button centered in the horizontal scroll view.
     * The row receives half a viewport of start/end padding so even edge
     * buttons can scroll to the center; see [TunerTargetCentering].
     */
    private fun centerSelectedTunerTarget() {
        if (!::tunerTargetScroll.isInitialized || !::tunerTargetRow.isInitialized) return
        val viewport = tunerTargetScroll.width
        if (viewport <= 0 || tunerTargetRow.childCount == 0) return
        val pad = TunerTargetCentering.sidePadding(viewport)
        if (tunerTargetRow.paddingLeft != pad || tunerTargetRow.paddingRight != pad) {
            tunerTargetRow.setPadding(pad, tunerTargetRow.paddingTop, pad, tunerTargetRow.paddingBottom)
            tunerTargetRow.post { centerSelectedTunerTarget() }
            return
        }
        val button = tunerTargetButtons.firstOrNull { it.second.isSelected }?.second
            ?: tunerTargetRow.getChildAt(0)
            ?: return
        val targetX = TunerTargetCentering.scrollXFor(
            itemLeft = button.left,
            itemRight = button.right,
            viewportWidth = viewport,
            contentWidth = tunerTargetRow.width,
        )
        if (tunerTargetScroll.scrollX != targetX) {
            tunerTargetScroll.scrollTo(targetX, 0)
        }
    }

    private fun referenceToneTarget(): TunerTarget? = TunerTargets.referenceTarget(
        preset = tunerPreset,
        selected = tunerTarget,
        pitch = lastPitch.takeIf { AnalysisSession.isActive() },
    )

    private fun updateTunerToneButton() {
        if (!::tunerToneButton.isInitialized) return
        val playing = tunerTonePlayer.isPlaying
        val label = getString(
            if (playing) R.string.action_tuner_tone_stop else R.string.action_tuner_tone_play,
        )
        tunerToneButton.text = label
        tunerToneButton.isSelected = playing
        tunerToneButton.setTextColor(color(if (playing) R.color.accent else R.color.text_primary))
        tunerToneButton.setAccessibleLabelAndState(label, null)
        val available = playing || referenceToneTarget() != null
        tunerToneButton.isEnabled = available
        tunerToneButton.alpha = if (available) 1f else 0.5f
    }

    private fun toggleReferenceTone() {
        if (!config.tunerMode) return
        if (tunerTonePlayer.isPlaying) {
            stopReferenceTone()
            return
        }
        val target = referenceToneTarget() ?: return
        tunerTonePlayer.play(target.frequencyHz)
        updateTunerToneButton()
    }

    private fun stopReferenceTone() {
        tunerTonePlayer.stop()
        updateTunerToneButton()
    }

    private fun requestCapturePermissions() {
        val needed = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            permissionRequestInFlight = true
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
            return
        }
        val recording = pendingRecording
        pendingRecording = false
        beginCapture(recording)
    }

    /**
     * Switches the waterfall to the history belonging to [nextKey].
     *
     * Rows of different capture grids are never mixed: the outgoing history is
     * parked in [waterfallHistoryCache] under its key, and a previously parked
     * history of [nextKey] is restored (for example after switching FFT -> CQT
     * -> FFT), continuing after the retained rows. Without a parked history a
     * fresh empty history is installed and the waterfall starts over. A null
     * [nextKey] (tuner mode, replay) parks the live history and empties the
     * display. The same key only continues the retained rows.
     */
    private fun switchWaterfallHistory(nextKey: CaptureHistoryKey?) {
        val previous = captureHistoryKey
        if (previous == nextKey) {
            waterfall.continueRetainedHistory()
            return
        }
        val displaced = waterfall.handOffHistory()
        val restored = if (nextKey != null) waterfallHistoryCache.take(nextKey) else null
        if (previous != null && displaced != null && displaced !== restored) {
            waterfallHistoryCache.store(previous, displaced)
        }
        if (restored != null) {
            waterfall.adoptHistory(restored)
            waterfall.continueRetainedHistory()
        } else {
            waterfall.adoptHistory(null)
        }
        captureHistoryKey = nextKey
    }

    /**
     * Starts a capture session.
     *
     * [keepDisplayRange] is used when the capture restarts only because the
     * activity returned to the foreground: the displayed frequency span and
     * the max-hold history drawn against it belong to the same session and
     * must survive the restart. Analyzer settings changes leave it false so
     * the range is reset to the full band on the next frame. A restart that
     * keeps the capture history key (recording start/stop, pause/resume)
     * also keeps the auto range, its damping progress and the adjusting hint
     * ([AutoRangeRestartPolicy]).
     */
    private fun beginCapture(recording: Boolean, keepDisplayRange: Boolean = false) {
        if (recording && !config.tunerMode) {
            val validation = SessionStatusUi.validationMessage(this, config)
            if (validation != null) {
                Toast.makeText(this, validation, Toast.LENGTH_LONG).show()
                updateRunState()
                updateFooter()
                return
            }
        }
        if (AnalysisSession.state == AnalysisSession.State.REPLAYING) AnalysisSession.stop()
        // Tuner mode never records; force the request off even if a caller
        // still passes recording=true (for example after a permission result).
        val effectiveRecording = recording && !config.tunerMode
        resumeMonitorAfterReplay = false
        val historyKey = CaptureWaterfallPolicy.key(config)
        val sameCaptureGrid = !CaptureWaterfallPolicy.shouldClear(captureHistoryKey, historyKey)
        when (AutoRangeRestartPolicy.forBeginCapture(keepDisplayRange, sameCaptureGrid)) {
            AutoRangeRestart.KEEP -> Unit
            AutoRangeRestart.HOLD_RANGE_RESET_STATS -> autoDbRange.resetStatsKeepingRange()
            AutoRangeRestart.RESET -> resetRangeOnNextFrame = true
        }
        lastLevel = null
        lastLoudness = null
        lastPitch = null
        clearPerformanceEvidence()
        resetAdvancedStats()
        clearPendingDisplayFrames()
        lastFrame = null
        resetPeakTracking()
        pendingBaselineSave = false
        spectrum.setDifferenceFrame(null)
        inspectDb = Float.NaN
        if (sameCaptureGrid) {
            waterfall.continueRetainedHistory()
            captureHistoryKey = historyKey
        } else {
            switchWaterfallHistory(historyKey)
        }
        viewModel.syncSession()
        applyConfig()
        CaptureService.start(this, effectiveRecording)
        viewModel.syncSession()
        updateRunState()
        updateFooter()
    }

    private fun stopEverything() {
        stopReferenceTone()
        AnalysisSession.stopCapture()
        stopService(Intent(this, CaptureService::class.java))
        lastPitch = null
        resetAdvancedStats()
        viewModel.syncSession()
        applyConfig()
        updateRunState()
        updateFooter()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        permissionRequestInFlight = false
        // When only the notification permission was requested, the audio
        // permission is already granted; don't make notification access block
        // live monitoring or recording.
        val granted = SessionStatusModel.audioPermissionGranted(
            permissions = permissions,
            grantResults = grantResults,
            audioPermission = Manifest.permission.RECORD_AUDIO,
        )
        val recording = pendingRecording
        pendingRecording = false
        if (granted) {
            if (recording || config.tunerMode || !monitorPaused) {
                beginCapture(recording)
            } else {
                viewModel.syncSession()
                updateRunState()
                updateFooter()
            }
            maybeShowFirstRunPrompts()
        } else {
            Toast.makeText(this, R.string.status_permission_required, Toast.LENGTH_LONG).show()
            updateRunState()
            maybeShowFirstRunPrompts()
        }
    }

    override fun onResume() {
        super.onResume()
        if (recreateIfAppearanceStale()) return
        AnalysisSession.setListener(this)
        clearPerformanceEvidence()
        waterfall.onHostResume()
        val oldConfig = appliedConfig
        val newConfig = AppPrefs.load(this)
        if (oldConfig != null && oldConfig != newConfig) perfWarningDismissed = false
        config = newConfig
        frameRateCapHz = AppPrefs.maxFrameRateHz(this)
        syncFrameRateGate()
        slotLibrary = ConfigSlotStore.load(this)
        ReplayCache.trim(this, newConfig.cacheFileLimit)
        if (newConfig.tunerMode && AnalysisSession.state == AnalysisSession.State.REPLAYING) {
            // Leaving a normal-mode replay behind would keep the full analysis
            // running while the tuner screen is shown.
            AnalysisSession.stop()
        }
        if (oldConfig != null && oldConfig.tunerMode != newConfig.tunerMode) {
            lastPitch = null
            lastTunerLevel = null
            lastLevel = null
            lastLoudness = null
            clearPerformanceEvidence()
            resetAdvancedStats()
            clearPendingDisplayFrames()
            lastFrame = null
            pendingBaselineSave = false
            inspectDb = Float.NaN
        }
        if (oldConfig != null &&
            (oldConfig.sampleRate != newConfig.sampleRate ||
                oldConfig.analysisMode != newConfig.analysisMode)
        ) {
            // FFT now reaches Nyquist, so a faster rate (or a switch from a
            // band mode back to FFT) must also widen the visible range when the
            // policy limit grows; applyConfig() below re-applies the map and
            // clamps shrunk limits.
            viewMap = viewMap.copy(
                maxHz = SpectrumRangePolicy.maxHz(newConfig.analysisMode, newConfig.sampleRate),
            )
        }
        if (oldConfig != null && oldConfig.autoRange != newConfig.autoRange) {
            autoDbRange.reset(SystemClock.elapsedRealtime())
            spectrumAutoRangeSuspended = false
            if (!newConfig.autoRange) {
                viewMap = viewMap.copy(topDb = 0f, bottomDb = -120f)
            }
        }
        val recording = !newConfig.tunerMode &&
            AnalysisSession.state == AnalysisSession.State.CAPTURING &&
            AnalysisSession.recording
        viewModel.syncSession()
        applyConfig()
        refreshBaseline(showWarning = true)
        // TODO UX-5 retention: FFT size / window / interval changes made in
        // Settings preserve zoom/pan, the dB range and the waterfall history;
        // any other restart-requiring change keeps the previous invalidation.
        val quickOnlyRetention = if (oldConfig != null && oldConfig != newConfig) {
            QuickParams.quickOnlyRetention(oldConfig, newConfig)
        } else {
            null
        }
        if (quickOnlyRetention != null && quickOnlyRetention.resetAutoRangeStats) {
            autoDbRange.resetStatsKeepingRange()
        }
        if (oldConfig != null && oldConfig.requiresRestart(newConfig) &&
            AnalysisSession.state == AnalysisSession.State.CAPTURING
        ) {
            AnalysisSession.stopCapture()
            clearPendingDisplayFrames()
            resetPeakTracking()
            val historyKey = CaptureWaterfallPolicy.key(newConfig)
            val clearHistory = quickOnlyRetention == null &&
                CaptureWaterfallPolicy.shouldClear(captureHistoryKey, historyKey)
            if (clearHistory) {
                resetRangeOnNextFrame = true
                switchWaterfallHistory(historyKey)
            } else {
                waterfall.continueRetainedHistory()
                captureHistoryKey = historyKey
            }
            CaptureService.start(this, recording)
            viewModel.syncSession()
        }
        appliedConfig = newConfig
        // Live monitoring starts automatically whenever the analyzer is in the
        // foreground. A permission prompt is shown once; recording is still
        // explicit through the toolbar button.
        if (MonitorPause.shouldAutoStartOnResume(
                tunerMode = newConfig.tunerMode,
                paused = monitorPaused,
                sessionIdle = AnalysisSession.state == AnalysisSession.State.IDLE,
                permissionRequestInFlight = permissionRequestInFlight,
            )
        ) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                beginCapture(
                    recording = false,
                    keepDisplayRange = SpectrumHoldPolicy.keepsDisplayRangeOnResume(
                        settingsChanged = oldConfig != null && oldConfig != newConfig,
                    ),
                )
            } else if (!autoPermissionRequested) {
                autoPermissionRequested = true
                pendingRecording = false
                requestCapturePermissions()
            }
        }
        val state = viewModel.uiState.value
        updateRunState(state)
        updateFooter(state)
        updatePerformanceWarning(state)
        maybeStartPendingLiveCheck()
        maybeShowPendingBaseline()
        maybeShowFirstRunPrompts()
    }

    private fun maybeShowPendingBaseline() {
        if (!pendingBaseline) return
        pendingBaseline = false
        showBaselineDialog()
    }

    private fun maybeStartPendingLiveCheck() {
        if (!pendingLiveCheck) return
        if (viewModel.uiState.value.sessionState != AnalysisSession.State.CAPTURING) return
        pendingLiveCheck = false
        if (liveCheck != null) return
        if (config.tunerMode || blackoutActive) {
            UiComponents.builder(this)
                .setTitle(R.string.live_check_title)
                .setMessage(R.string.live_check_need_live)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        onLiveCheckClicked()
    }

    private data class OnboardingPage(
        val kind: OnboardingIllustrationView.Kind,
        val illustration: Int,
        val title: Int,
        val body: Int,
        val actionLabel: Int? = null,
        val action: OnboardingAction? = null,
    )

    private fun onboardingPage(step: OnboardingStep): OnboardingPage = when (step) {
        OnboardingStep.MODE_CHOICE -> OnboardingPage(
            kind = OnboardingIllustrationView.Kind.MODES,
            illustration = R.string.onboarding_modes_illustration,
            title = R.string.onboarding_choose_mode_title,
            body = R.string.onboarding_choose_mode_body,
        )
        OnboardingStep.SPECTRUM_GESTURES -> OnboardingPage(
            kind = OnboardingIllustrationView.Kind.SPECTRUM,
            illustration = R.string.onboarding_spectrum_illustration,
            title = R.string.onboarding_spectrum_title,
            body = R.string.onboarding_spectrum_body,
        )
        OnboardingStep.WATERFALL_SCOPE -> OnboardingPage(
            kind = OnboardingIllustrationView.Kind.WATERFALL,
            illustration = R.string.onboarding_waterfall_illustration,
            title = R.string.onboarding_waterfall_title,
            body = R.string.onboarding_waterfall_body,
        )
        OnboardingStep.TOOLS -> OnboardingPage(
            kind = OnboardingIllustrationView.Kind.TOOLS,
            illustration = R.string.onboarding_tools_illustration,
            title = R.string.onboarding_tools_title,
            body = R.string.onboarding_tools_body,
        )
        OnboardingStep.CALIBRATION -> OnboardingPage(
            kind = OnboardingIllustrationView.Kind.CALIBRATION,
            illustration = R.string.onboarding_calibration_illustration,
            title = R.string.onboarding_calibration_title,
            body = R.string.onboarding_calibration_body,
            actionLabel = R.string.onboarding_calibration_action,
            action = step.action(),
        )
    }

    private fun maybeShowFirstRunPrompts() {
        if (onboardingShowing || capabilityBriefDialog != null) return
        val prompt = FirstRunOnboardingPrompt(PrefsOnboardingStore(this))
        if (pendingFirstRunTour) {
            // A replay requested from Settings waits for the same display gates as
            // the automatic first run, then stays pending until they clear.
            val ready = prompt.canReplay(
                tunerMode = config.tunerMode,
                blackoutActive = blackoutActive,
                dialogShowing = onboardingShowing || capabilityBriefDialog != null,
                permissionRequestInFlight = permissionRequestInFlight,
            )
            if (!ready) return
            pendingFirstRunTour = false
            showOnboarding()
            return
        }
        val shouldShow = prompt.shouldShow(
            tunerMode = config.tunerMode,
            blackoutActive = blackoutActive,
            dialogShowing = onboardingShowing || capabilityBriefDialog != null,
            permissionRequestInFlight = permissionRequestInFlight,
        )
        if (!shouldShow) return
        if (!capabilityBriefShown) {
            if (!capabilityBriefInFlight) runAutomaticCapabilityCheck()
            return
        }
        showOnboarding()
    }

    /**
     * First-run device check that runs automatically before the onboarding
     * tour. Probes execute off the UI thread (an input route that hangs is
     * bounded by its own timeout) and the result is shown as a compact dialog
     * instead of the full-screen capability screen. Unusable audio routes are
     * disabled and the saved choice falls back to a working one.
     */
    private fun runAutomaticCapabilityCheck() {
        if (capabilityBriefInFlight) return
        capabilityBriefInFlight = true
        Thread({
            val result = runCatching {
                AndroidCapabilityProbes(applicationContext).probe()
            }.getOrNull()
            runOnUiThread {
                capabilityBriefInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result == null) {
                    capabilityBriefShown = true
                    maybeShowFirstRunPrompts()
                    return@runOnUiThread
                }
                applyCapabilityAvailability(this@MainActivity, result)
                showCapabilityBriefDialog(CapabilityCheckEvaluator.evaluate(result))
            }
        }, "first-run-capability-check").apply {
            isDaemon = true
            start()
        }
    }

    private fun showCapabilityBriefDialog(report: CapabilityReport) {
        if (onboardingShowing) return
        capabilityBriefShown = true
        val supported = report.count(CapabilityStatus.SUPPORTED)
        val unsupported = report.count(CapabilityStatus.UNSUPPORTED) +
            report.count(CapabilityStatus.DENIED)
        val other = (report.rows.size - supported - unsupported).coerceAtLeast(0)
        val message = getString(R.string.capability_brief_summary, supported, unsupported, other) +
            "\n\n" + getString(R.string.capability_brief_ok)
        val dialog = UiComponents.builder(this)
            .setTitle(R.string.capability_brief_title)
            .setMessage(message)
            .setPositiveButton(R.string.capability_brief_continue) { _, _ ->
                showOnboarding()
            }
            .setNeutralButton(R.string.capability_brief_details) { _, _ ->
                startActivity(Intent(this, CapabilityCheckActivity::class.java))
            }
            .setOnCancelListener {
                showOnboarding()
            }
            .show()
        capabilityBriefDialog = dialog
        dialog.setOnDismissListener {
            if (capabilityBriefDialog === dialog) capabilityBriefDialog = null
        }
    }

    private fun showOnboarding() {
        if (onboardingTour.showing) return
        onboardingTour.start(
            professional = AppPrefs.storedSettingsMode(this) == SettingsMode.PROFESSIONAL,
        )
        AppPrefs.claimOnboardingTour(this)
        val flow = onboardingTour.flow
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val dialog = UiComponents.builder(this)
            .setView(ScrollView(this).apply { addView(content) })
            .create()
        onboardingDialog = dialog
        dialog.setOnDismissListener {
            // Finish, Skip, Back and outside dismissal all count as handled so the
            // tour stays quiet until the user replays it from Settings.
            if (onboardingDialog === dialog) onboardingDialog = null
            if (onboardingTour.finish()) {
                FirstRunOnboardingPrompt(PrefsOnboardingStore(this)).complete()
            }
        }
        renderOnboardingStep(content, flow, dialog)
        dialog.show()
    }

    private fun renderOnboardingStep(
        content: LinearLayout,
        flow: OnboardingFlow,
        dialog: AlertDialog,
    ) {
        content.removeAllViews()
        val page = onboardingPage(flow.current)
        content.addView(TextView(this).apply {
            text = getString(R.string.onboarding_step_of, flow.index + 1, flow.total)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })

        if (flow.current == OnboardingStep.MODE_CHOICE) {
            // The mode cards are the only icons on the first page: the old
            // sketch duplicated them and was not interactive, so the page now
            // shows one clickable row that only records the choice.
            addOnboardingModeCards(content, flow, dialog)
        } else {
            val illustration = OnboardingIllustrationView(this, page.kind)
            illustration.contentDescription = getString(page.illustration)
            content.addView(
                illustration,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(116),
                ).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(8)
                },
            )
        }

        content.addView(TextView(this).apply {
            text = getString(page.title)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.isHeading = true
                    }
                }
            }
        })
        content.addView(TextView(this).apply {
            text = getString(page.body)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(6), 0, dp(12))
        })

        val action = page.action
        if (action != null && page.actionLabel != null) {
            content.addView(
                onboardingButton(
                    label = getString(page.actionLabel),
                    primary = true,
                ) {
                    // Keep the tour open on this step so the user can read the
                    // result of the action (e.g. the device check) and then
                    // continue or skip.
                    onboardingTour.performAction()?.let { performOnboardingAction(it) }
                },
                onboardingButtonParams(bottomMargin = dp(8)),
            )
        }

        val nextLabel = if (flow.isLast) R.string.onboarding_finish else R.string.onboarding_next
        content.addView(
            onboardingButton(
                label = getString(nextLabel),
                primary = action == null,
            ) {
                if (flow.isLast) {
                    dialog.dismiss()
                } else {
                    val wasModeChoice = flow.current == OnboardingStep.MODE_CHOICE
                    onboardingTour.next()
                    renderOnboardingStep(content, flow, dialog)
                    announceOnboardingStep(content, flow)
                    if (wasModeChoice && flow.professional) {
                        // Defer the detailed device report until Next, so the
                        // first page's choice stays a pure state change.
                        startActivity(Intent(this, CapabilityCheckActivity::class.java))
                    }
                }
            },
            onboardingButtonParams(bottomMargin = dp(8)),
        )

        if (!flow.isFirst || !flow.isLast) {
            val navRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (!flow.isFirst) {
                navRow.addView(
                    onboardingButton(
                        label = getString(R.string.onboarding_back),
                        primary = false,
                    ) {
                        onboardingTour.back()
                        renderOnboardingStep(content, flow, dialog)
                        announceOnboardingStep(content, flow)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (flow.isLast) 0 else dp(8)
                    },
                )
            }
            if (!flow.isLast) {
                val skip = onboardingButton(
                    label = getString(R.string.onboarding_skip),
                    primary = false,
                ) {
                    dialog.dismiss()
                }
                skip.contentDescription = getString(R.string.onboarding_skip_description)
                navRow.addView(
                    skip,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            content.addView(
                navRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun announceOnboardingStep(content: View, flow: OnboardingFlow) {
        val title = getString(onboardingPage(flow.current).title)
        content.announceForAccessibility(
            getString(R.string.onboarding_step_a11y, flow.index + 1, flow.total, title),
        )
    }

    private fun onboardingButton(label: String, primary: Boolean, onClick: () -> Unit): Button =
        UiComponents.actionButton(
            this,
            label,
            if (primary) UiComponents.ActionRole.PRIMARY else UiComponents.ActionRole.SECONDARY,
            textSizeSp = 15f,
            paddingHDp = 12,
            paddingVDp = 10,
            minHeightDp = 48,
            onClick = onClick,
        )

    private fun onboardingButtonParams(bottomMargin: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { this.bottomMargin = bottomMargin }

    private fun performOnboardingAction(action: OnboardingAction) {
        when (action) {
            OnboardingAction.CALIBRATION ->
                openSettings(openCalibration = CalibrationGuide.onboardingDeepLink())
        }
    }

    // ---- first-run mode cards and automatic capability check --------------

    private fun addOnboardingModeCards(content: LinearLayout, flow: OnboardingFlow, dialog: AlertDialog) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        row.addView(
            onboardingModeCard(
                glyph = "◧",
                titleRes = R.string.onboarding_mode_simple,
                descriptionRes = R.string.onboarding_mode_simple_desc,
                selected = !flow.professional,
            ) { selectOnboardingMode(SettingsMode.SIMPLE, content, dialog) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            },
        )
        row.addView(
            onboardingModeCard(
                glyph = "◨",
                titleRes = R.string.onboarding_mode_professional,
                descriptionRes = R.string.onboarding_mode_professional_desc,
                selected = flow.professional,
            ) { selectOnboardingMode(SettingsMode.PROFESSIONAL, content, dialog) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        content.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            },
        )
    }

    private fun onboardingModeCard(
        glyph: String,
        titleRes: Int,
        descriptionRes: Int,
        selected: Boolean,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        minimumHeight = dp(96)
        setPadding(dp(8), dp(10), dp(8), dp(10))
        isClickable = true
        isFocusable = true
        background = UiStyle.controlBackground(
            this@MainActivity,
            fillRes = R.color.button_bg,
            strokeRes = if (selected) R.color.accent else R.color.button_stroke,
            radiusDp = 8,
            strokeDp = if (selected) 2 else 1,
        )
        addView(TextView(this@MainActivity).apply {
            text = glyph
            setTextColor(color(if (selected) R.color.accent else R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        })
        addView(TextView(this@MainActivity).apply {
            text = getString(titleRes)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(2), 0, 0)
        })
        addView(TextView(this@MainActivity).apply {
            text = getString(descriptionRes)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { onClick() }
    }

    private fun selectOnboardingMode(
        mode: SettingsMode,
        content: LinearLayout,
        dialog: AlertDialog,
    ) {
        AppPrefs.storeSettingsMode(this, mode)
        onboardingTour.chooseMode(mode == SettingsMode.PROFESSIONAL)
        val flow = onboardingTour.flow
        // Selecting a mode only updates the highlighted choice; Next advances
        // the tour and, in Professional mode, opens the detailed device report.
        renderOnboardingStep(content, flow, dialog)
        content.announceForAccessibility(
            getString(
                if (mode == SettingsMode.PROFESSIONAL) {
                    R.string.onboarding_mode_professional
                } else {
                    R.string.onboarding_mode_simple
                },
            ),
        )
    }

    private fun applyConfig(state: MainUiState = viewModel.uiState.value) {
        val limit = SpectrumRangePolicy.maxHz(config.analysisMode, config.sampleRate)
        val recordOnly = config.recordOnly && state.isRecording
        val visibility = TunerModeState.visibility(config, state.isRecording)
        spectrumHolder.visibility = if (visibility.spectrum) View.VISIBLE else View.GONE
        updateZoomSelectionVisibility()
        quickParamsAction.visibility = if (
            HeaderActionVisibility.quickParamsVisible(visibility.spectrum, visibility.normalControls)
        ) {
            View.VISIBLE
        } else {
            View.GONE
        }
        divider.visibility = if (visibility.spectrum) View.VISIBLE else View.GONE
        waterfallHolder.visibility = if (
            MonitorOverlay.waterfallHostVisible(visibility.waterfall, recordOnly)
        ) {
            View.VISIBLE
        } else {
            View.GONE
        }
        val waterfallContentVisibility = if (visibility.waterfall) View.VISIBLE else View.GONE
        if (waterfallView.visibility != waterfallContentVisibility) {
            waterfallView.visibility = waterfallContentVisibility
        }
        if (waterfallOverlay.visibility != waterfallContentVisibility) {
            waterfallOverlay.visibility = waterfallContentVisibility
        }
        tunerPanelScroll.visibility = if (visibility.tunerPanel) View.VISIBLE else View.GONE
        val normalVisibility = if (
            HeaderActionVisibility.normalControlVisible(visibility.normalControls)
        ) {
            View.VISIBLE
        } else {
            View.GONE
        }
        settingsAction.visibility = normalVisibility
        filesAction.visibility = normalVisibility
        recordControlAction.visibility = normalVisibility
        toolsAction.visibility = normalVisibility
        updateActionRows()
        statsWindow.visibility = if (MonitorOverlay.statsWindowVisible(visibility.footer)) {
            View.VISIBLE
        } else {
            View.GONE
        }
        if (liveCheck != null) {
            if (liveCheckConfig != null && liveCheckConfig != config) {
                invalidateLiveCheck(LiveCheckInvalidation.SETTINGS_CHANGED, notify = false)
            } else if (!visibility.spectrum || (config.recordOnly && state.isRecording)) {
                invalidateLiveCheck(LiveCheckInvalidation.DISPLAY_HIDDEN, notify = false)
            }
        }
        if (triggerPreview != null) {
            when {
                config.tunerMode -> invalidateTriggerPreview(
                    TriggerPreviewInvalidation.TUNER_MODE,
                    notify = true,
                )
                triggerPreviewConfig != null && triggerPreviewConfig != config ->
                    invalidateTriggerPreview(
                        TriggerPreviewInvalidation.SETTINGS_CHANGED,
                        notify = true,
                    )
                state.isRecording || AnalysisSession.recording -> invalidateTriggerPreview(
                    TriggerPreviewInvalidation.RECORDING_STARTED,
                    notify = true,
                )
            }
        }
        spectrum.maxHzLimit = limit
        spectrum.maxHoldEnabled = config.maxHold
        spectrum.maxHoldDecay = config.maxHoldDecay
        spectrum.maxHoldDecayDbPerSec = config.maxHoldDecayDbPerSec
        spectrum.showPeaks = config.showPeaks
        spectrum.maxPeaks = config.maxPeaks
        spectrum.showHarmonics = config.showHarmonics
        spectrum.snapToPeak = config.snapToPeak
        spectrum.smoothCurve = config.smoothCurve
        if (recordOnly) {
            spectrum.suppressMarkers = false
            if (spectrum.isRangeSelectMode) spectrum.setRangeSelectMode(false)
        }
        val scopeVisible = visibility.scope
        scope.visibility = if (scopeVisible) View.VISIBLE else View.GONE
        scopeControls.visibility = if (scopeVisible) View.VISIBLE else View.GONE
        if (!scopeVisible) {
            scope.setHold(false)
            scope.clear()
            scopeFrames.clear()
        }
        scope.configure(
            sampleRate = config.sampleRate,
            timePerDivisionMs = config.scopeTimePerDivMs,
            range = config.scopeRange,
            triggerLevel = config.scopeTriggerLevel,
            triggerRising = config.scopeTriggerRising,
            cursorsEnabled = config.scopeCursors,
        )
        AnalysisSession.setWaveformEnabled(scopeVisible)
        AnalysisSession.setTunerEnabled(
            enabled = config.showTuner || config.tunerMode,
            computeConfidence = config.tunerMode || config.tunerReadoutConfidence,
        )
        if (!config.showTuner && !config.tunerMode) lastPitch = null
        AnalysisSession.setWeightingEnabled(config.showWeighting)
        AnalysisSession.setWeightingMode(config.weighting)
        AnalysisSession.setMicCorrection(AppPrefs.micCorrectionCurve(config))
        if (!config.showWeighting ||
            lastLoudness?.weighting?.weighting != config.weighting
        ) {
            lastLoudness = lastLoudness?.copy(weighting = null)
        }
        waterfall.colormap = config.colormap
        spectrum.colormap = config.colormap
        spectrum.analysisMode = config.analysisMode
        spectrum.a4ReferenceHz = config.cqtA4ReferenceHz.toFloat()
        waterfall.intervalMs = config.intervalMs
        waterfall.timeSpanSeconds = config.waterfallTimeSeconds.toFloat()
        val updated = viewMap.copy(
            logScale = config.logScale,
            maxHz = viewMap.maxHz.coerceAtMost(limit),
        )
        viewMap = updated
        spectrum.updateMap(updated)
        applyWaterfallMap(updated)
        applyWeights(config.waterfallFraction)
        updateWaterfallTimeLabel()
        updateTitleWatermarkMargin()
        rootKeepScreenOn(config.keepScreenOn)
        updateScopeButtons()
        updateWaterfallGuides()
        updateZoomSelectionButton()
        updateBandPowerAvailability()
        updateTriggerPreviewUi()
        updateFooter(state)
        updatePerformanceWarning(state)
        updateTunerReadout(state)
        updateTunerPanel(state)
        applyPeakTrackingUi()
        syncLiveSpectrumCompute()
    }

    private fun rootKeepScreenOn(enabled: Boolean) {
        if (enabled || blackoutActive) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** Flags that make the legacy (API 26-29) window draw fullscreen and hide the bars. */
    @Suppress("DEPRECATION")
    private fun legacyBlackoutFlags(): Int =
        View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE

    private fun applyLegacyBlackoutImmersive() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = savedSystemUiVisibility or legacyBlackoutFlags()
    }

    private fun enterBlackout() {
        if (blackoutActive) return
        if (config.tunerMode || !AnalysisSession.recording) return
        invalidateLiveCheck(LiveCheckInvalidation.DISPLAY_HIDDEN, notify = false)
        invalidateTriggerPreview(TriggerPreviewInvalidation.BACKGROUNDED, notify = false)
        blackoutActive = true
        blackoutOverlay.visibility = View.VISIBLE
        // Drop any coalesced display or scope frame so no view updates run
        // underneath the opaque overlay.
        clearPendingDisplayFrames()
        // Display work is suspended while the screen is blacked out; the
        // performance window must not count that as dropped frames.
        clearPerformanceEvidence()
        updatePauseIcon()
        updateTriggerPreviewUi()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Dim this window and let the black overlay cover the whole display,
        // including the cutout area, while the system bars are hidden below.
        val attrs = window.attributes
        savedScreenBrightness = attrs.screenBrightness
        attrs.screenBrightness = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            savedLayoutInDisplayCutoutMode = attrs.layoutInDisplayCutoutMode
            attrs.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.attributes = attrs

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Hiding the bars keeps status/navigation icons from long-term burn-in.
            // Transient bars can still appear on an edge swipe; any tap on the
            // overlay exits blackout, so the wake interaction is unchanged.
            val controller = window.insetsController
            if (controller != null) {
                savedSystemBarsBehavior = controller.systemBarsBehavior
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.systemBars())
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                controller.setSystemBarsAppearance(0, mask)
            }
        } else {
            savedStatusBarColor = window.statusBarColor
            savedNavigationBarColor = window.navigationBarColor
            window.statusBarColor = 0xFF000000.toInt()
            window.navigationBarColor = 0xFF000000.toInt()
            @Suppress("DEPRECATION")
            savedSystemUiVisibility = window.decorView.systemUiVisibility
            applyLegacyBlackoutImmersive()
        }
    }

    private fun exitBlackout() {
        if (!blackoutActive) return
        blackoutActive = false
        blackoutOverlay.visibility = View.GONE
        updatePauseIcon()
        val attrs = window.attributes
        attrs.screenBrightness = savedScreenBrightness
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            attrs.layoutInDisplayCutoutMode = savedLayoutInDisplayCutoutMode
        }
        window.attributes = attrs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.show(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior = savedSystemBarsBehavior
            }
        } else {
            window.statusBarColor = savedStatusBarColor
            window.navigationBarColor = savedNavigationBarColor
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = savedSystemUiVisibility
        }
        UiTheme.applySystemBars(this, rootView)
        rootKeepScreenOn(config.keepScreenOn)
        // Rows were not pushed while the screen was blacked out; resume the
        // retained history directly after the last stored row instead of
        // painting the blackout duration as an empty band.
        waterfall.continueRetainedHistory()
        // Start a fresh performance baseline so the blacked-out draws are not
        // compared against the next window.
        clearPerformanceEvidence()
        updateTriggerPreviewUi()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !blackoutActive) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController ?: return
            controller.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsets.Type.systemBars())
        } else {
            applyLegacyBlackoutImmersive()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_STATS_COLLAPSED, statsCollapsed)
        pendingCurveCsv?.let { outState.putString(KEY_PENDING_CURVE_CSV, it) }
    }

    override fun onPause() {
        recordTickHandler.removeCallbacks(recordTick)
        replayTickHandler.removeCallbacks(replayTick)
        stopReferenceTone()
        if (signalGeneratorPanel?.isPlaying == true) {
            signalGeneratorPanel?.stopPlayback()
        }
        invalidateLiveCheck(LiveCheckInvalidation.BACKGROUNDED, notify = false)
        invalidateTriggerPreview(TriggerPreviewInvalidation.BACKGROUNDED, notify = false)
        if (blackoutActive) exitBlackout()
        AnalysisSession.setListener(null)
        clearPendingDisplayFrames()
        clearPerformanceEvidence()
        waterfall.onHostPause()
        super.onPause()
    }

    override fun onStop() {
        // Live monitoring is a foreground-only convenience. A recording is
        // owned by the foreground service and keeps running in the background.
        if (AnalysisSession.state == AnalysisSession.State.CAPTURING && !AnalysisSession.recording) {
            stopEverything()
        } else if (AnalysisSession.state == AnalysisSession.State.REPLAYING &&
            AnalysisSession.replayPaused
        ) {
            // A paused replay has no reason to keep its worker alive after the
            // screen is left; an unpaused replay keeps its existing behavior.
            AnalysisSession.stop()
            viewModel.syncSession()
            updateRunState()
        }
        super.onStop()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_EXPORT_CURVES) {
            val csv = pendingCurveCsv
            pendingCurveCsv = null
            if (resultCode != RESULT_OK) return
            val uri = data?.data
            if (csv == null || uri == null || !SafUris.isAllowed(uri)) {
                Toast.makeText(this, R.string.curve_export_failed, Toast.LENGTH_SHORT).show()
                return
            }
            val written = try {
                val out = SafUris.openOutput(contentResolver, uri)
                if (out == null) {
                    false
                } else {
                    out.bufferedWriter(Charsets.UTF_8).use { it.write(csv) }
                    true
                }
            } catch (e: IOException) {
                false
            }
            Toast.makeText(
                this,
                if (written) R.string.curve_export_done else R.string.curve_export_failed,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        if (requestCode == REQ_SETTINGS && resultCode == RESULT_OK) {
            when (data?.getStringExtra(SettingsActivity.EXTRA_ACTION)) {
                SettingsActivity.ACTION_LIVE_CHECK -> pendingLiveCheck = true
                SettingsActivity.ACTION_BASELINE -> pendingBaseline = true
                SettingsActivity.ACTION_FIRST_RUN_TOUR -> pendingFirstRunTour = true
            }
            return
        }
        if (requestCode == REQ_FILES && resultCode == RESULT_OK && !config.tunerMode) {
            val path = data?.getStringExtra(FilesActivity.EXTRA_PLAY_PATH) ?: return
            val file = PlayFilePathPolicy.resolveCaptureFile(
                path,
                AppPrefs.capturesDir(this),
            ) ?: return
            if (AnalysisSession.state == AnalysisSession.State.CAPTURING) stopEverything()
            resumeMonitorAfterReplay = true
            resetRangeOnNextFrame = true
            lastPitch = null
            clearPendingDisplayFrames()
            lastFrame = null
            resetPeakTracking()
            pendingBaselineSave = false
            spectrum.setDifferenceFrame(null)
            switchWaterfallHistory(null)
            AnalysisSession.playFile(this, file, config)
            viewModel.syncSession()
            updateRunState()
        }
    }

    private fun updateRunState(state: MainUiState = viewModel.uiState.value) {
        val recording = state.isRecording
        val tunerMode = config.tunerMode
        if (triggerPreview != null && (recording || tunerMode)) {
            invalidateTriggerPreview(
                if (tunerMode) {
                    TriggerPreviewInvalidation.TUNER_MODE
                } else {
                    TriggerPreviewInvalidation.RECORDING_STARTED
                },
                notify = true,
            )
        }
        blackoutButton.visibility = if (recording && !tunerMode) View.VISIBLE else View.GONE
        stopRenderingButton.visibility = if (recording && !tunerMode) View.VISIBLE else View.GONE
        if (!recording || tunerMode) {
            if (renderingSuspended) {
                renderingSuspended = false
                clearPendingDisplayFrames()
            }
        }
        updateStopRenderingButton()
        updateTriggerPreviewUi()
        if ((!recording || tunerMode) && blackoutActive) exitBlackout()
        val showReplayPause = state.isReplaying && !tunerMode
        if (::replayControls.isInitialized) {
            replayControls.visibility = if (showReplayPause) View.VISIBLE else View.GONE
        }
        replayTickHandler.removeCallbacks(replayTick)
        if (showReplayPause && ::replayPauseButton.isInitialized) {
            val paused = state.isReplayPaused
            replayPauseButton.text = getString(
                if (paused) R.string.action_resume_replay else R.string.action_pause_replay,
            )
            replayPauseButton.setAccessibleLabelAndState(
                replayPauseButton.text,
                getString(if (paused) R.string.a11y_replay_paused else R.string.a11y_replay_playing),
            )
            syncReplayControls()
            replayTickHandler.postDelayed(replayTick, REPLAY_TICK_MS)
        }
        val liveCapturing = state.sessionState == AnalysisSession.State.CAPTURING && !recording
        val effectivePaused = monitorPauseEffective(state)
        // Overlay only while plain live monitoring is paused; recording, replay
        // and tuner mode own their own surfaces (and blackout owns the screen).
        if (::pausedOverlay.isInitialized) {
            pausedOverlay.visibility = if (effectivePaused) View.VISIBLE else View.GONE
        }
        updatePauseIcon(state)
        updateRecordControl(state)
        updatePerformanceWarning(state)
        updateTunerReadout(state)
        updateTunerPanel(state)
    }

    /**
     * Stops or resumes the on-screen spectrum, waterfall and oscilloscope
     * rendering while recording continues. This lets a slow device keep the
     * recording smooth without entering the black-screen mode.
     */
    private fun toggleRenderingSuspended() {
        if (!AnalysisSession.recording) return
        renderingSuspended = !renderingSuspended
        clearPendingDisplayFrames()
        if (!renderingSuspended) resetRangeOnNextFrame = true
        updateRunState()
        Toast.makeText(
            this,
            if (renderingSuspended) R.string.rendering_stopped else R.string.rendering_resumed,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun updateStopRenderingButton() {
        if (!::stopRenderingButton.isInitialized) return
        stopRenderingButton.text = getString(
            if (renderingSuspended) R.string.action_resume_rendering else R.string.action_stop_rendering,
        )
        stopRenderingButton.setAccessibleLabelAndState(
            stopRenderingButton.text,
            getString(if (renderingSuspended) R.string.rendering_paused else R.string.rendering_active),
        )
    }

    private fun updateRecordControl(state: MainUiState = viewModel.uiState.value) {
        if (!::recordControl.isInitialized) return
        recordTickHandler.removeCallbacks(recordTick)
        when {
            state.isReplaying -> recordControl.update(
                RecordControlView.Mode.REPLAYING,
                getString(R.string.record_state_replay),
                getString(R.string.action_stop_playback),
                getString(if (state.isReplayPaused) R.string.a11y_replay_paused else R.string.a11y_replay_playing),
            )
            state.isRecording -> {
                val elapsed = RecordElapsed.format(AnalysisSession.recordingElapsedMs)
                recordControl.update(
                    RecordControlView.Mode.RECORDING,
                    elapsed,
                    getString(R.string.action_stop),
                    getString(R.string.a11y_recording, elapsed),
                )
                recordTickHandler.postDelayed(recordTick, RECORD_TICK_MS)
            }
            else -> recordControl.update(
                RecordControlView.Mode.NOT_RECORDING,
                getString(R.string.record_state_not_recording),
                getString(R.string.action_start),
                getString(R.string.record_state_not_recording),
            )
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            DisplayStateHandoffStore.clear()
        } else if (::spectrum.isInitialized && ::waterfall.isInitialized) {
            DisplayStateHandoffStore.store(
                DisplayStateHandoff(
                    viewMap = viewMap,
                    hold = spectrum.exportHoldState(),
                    waterfall = waterfall.handOffHistory(),
                    captureHistoryKey = captureHistoryKey,
                ),
            )
        }
        onboardingDialog?.let {
            it.setOnDismissListener(null)
            it.dismiss()
        }
        signalGeneratorPanel?.stopPlayback()
        signalGeneratorPanel?.close()
        signalGeneratorPanel = null
        signalGeneratorOverlay = null
        onboardingDialog = null
        onboardingTour.interrupt()
        recordTickHandler.removeCallbacks(recordTick)
        replayTickHandler.removeCallbacks(replayTick)
        tunerTonePlayer.close()
        if (blackoutActive) exitBlackout()
        liveCheckHandler.removeCallbacks(liveCheckTick)
        if (liveCheck != null || liveCheckDisplayRegistered) stopLiveCheck()
        triggerPreviewHandler.removeCallbacks(triggerPreviewTick)
        if (triggerPreview != null) stopTriggerPreview()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (backCallback as? OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        super.onDestroy()
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!handleBack()) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    /**
     * Consumes a system/toolbar back gesture that should stay in the app:
     * leaving blackout, closing the floating signal generator, leaving replay
     * back to the live monitor, or leaving tuner mode. Returns false when back
     * would exit the activity. The priority lives in [BackNavigation].
     */
    private fun handleBack(): Boolean = when (BackNavigation.decide(
        blackoutActive = blackoutActive,
        signalGeneratorOpen = signalGeneratorOverlay != null,
        replaying = AnalysisSession.state == AnalysisSession.State.REPLAYING,
        tunerMode = config.tunerMode,
    )) {
        BackAction.EXIT_BLACKOUT -> {
            exitBlackout()
            true
        }
        BackAction.CLOSE_SIGNAL_GENERATOR -> {
            closeSignalGeneratorOverlay()
            true
        }
        BackAction.EXIT_REPLAY -> {
            exitReplay()
            true
        }
        BackAction.EXIT_TUNER -> {
            setTunerMode(false)
            true
        }
        BackAction.EXIT_APP -> false
    }

    /** Stops file playback and returns the session to its live idle state. */
    private fun exitReplay() {
        AnalysisSession.stop()
        viewModel.syncSession()
        updateRunState()
    }

    override fun onStatus(state: AnalysisSession.State, message: String?) {
        // Status callbacks are posted to the main queue, so a newer state may
        // already be active when an older one is delivered.
        val current = AnalysisSession.state
        // Session UI state (buttons, record-only layout, footer) is rendered by
        // the StateFlow collector after the observer registered by MainViewModel
        // has published the current session values; onStatus only handles
        // one-shot side effects that touch the views' transient data directly.
        if (!AnalysisSession.isActive()) {
            lastLevel = null
            lastTunerLevel = null
            lastLoudness = null
            lastPitch = null
            clearPerformanceEvidence()
            clearPendingDisplayFrames()
            inspectDb = Float.NaN
            if (::tunerReadout.isInitialized) {
                tunerReadout.visibility = View.GONE
                tunerReadout.text = ""
            }
            updateTunerPanel()
        }
        if (liveCheck != null &&
            (AnalysisSession.sessionId != liveCheckSessionId ||
                current != AnalysisSession.State.CAPTURING)
        ) {
            invalidateLiveCheck(LiveCheckInvalidation.SESSION_CHANGED, notify = true)
        }
        if (triggerPreview != null &&
            (AnalysisSession.sessionId != triggerPreviewSessionId ||
                current != AnalysisSession.State.CAPTURING)
        ) {
            invalidateTriggerPreview(TriggerPreviewInvalidation.SESSION_CHANGED, notify = true)
        }
        if (resumeMonitorAfterReplay && current != AnalysisSession.State.REPLAYING) {
            resumeMonitorAfterReplay = false
            if (MonitorPause.shouldAutoStartOnResume(
                    tunerMode = config.tunerMode,
                    paused = monitorPaused,
                    sessionIdle = current == AnalysisSession.State.IDLE,
                    permissionRequestInFlight = permissionRequestInFlight,
                ) &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ) {
                beginCapture(recording = false)
            }
        }
        updateTriggerPreviewUi()
        maybeStartPendingLiveCheck()
    }

    override fun onFrame(frame: SpectrumFrame, level: LevelSnapshot, sequence: Long) {
        // A stopped worker may still have a frame queued on the main queue.
        // Do not let it repopulate the UI after the IDLE transition cleared it.
        if (!pauseAllowsFrames()) return
        if (renderingSuspended) return
        val provenance = frame.provenance
        if (provenance == null || provenance.sessionToken != AnalysisSession.sessionId) return
        val check = liveCheck
        if (check != null) {
            if (AnalysisSession.sessionId != liveCheckSessionId ||
                AnalysisSession.state != AnalysisSession.State.CAPTURING
            ) {
                invalidateLiveCheck(LiveCheckInvalidation.SESSION_CHANGED, notify = true)
            } else if (sequence > 0L) {
                val before = check.phase
                check.onDelivery(sequence)
                if (check.phase != before) syncLiveCheckState()
            }
        }
        // Replay may use a different sample rate from the configured one, and
        // the FFT range depends on the frame that actually arrived.
        val limit = SpectrumRangePolicy.maxHz(frame.analysisMode, frame.sampleRate)
        if (spectrum.maxHzLimit != limit) spectrum.maxHzLimit = limit
        if (resetRangeOnNextFrame) {
            resetRangeOnNextFrame = false
            autoDbRange.reset(SystemClock.elapsedRealtime())
            spectrumAutoRangeSuspended = false
            viewMap = viewMap.copy(maxHz = limit)
            spectrum.updateMap(viewMap)
            applyWaterfallMap(viewMap)
            syncLiveSpectrumCompute()
        } else if (viewMap.maxHz > limit) {
            viewMap = viewMap.copy(maxHz = limit)
            spectrum.updateMap(viewMap)
            applyWaterfallMap(viewMap)
            syncLiveSpectrumCompute()
        }
        if (config.autoRange && !spectrumAutoRangeSuspended) {
            // Observation stays per delivery so the running extrema are exact;
            // applying the fitted range to the views is display-only and waits
            // for drainDisplayFrame().
            autoDbRange.update(
                frame = frame,
                minHz = viewMap.minHz,
                maxHz = viewMap.maxHz,
                nowMs = SystemClock.elapsedRealtime(),
            )
        }
        // The black-screen overlay hides every view: keep the per-delivery
        // range observation above, but do not push invisible waterfall rows
        // or schedule display work until the overlay is dismissed.
        if (blackoutActive) return
        waterfall.pushFrame(frame)
        if (displayFrames.submit(DisplayFrame(frame, level, sequence))) {
            Choreographer.getInstance().postFrameCallback(displayFrameCallback)
        }
    }

    /**
     * Consumes the newest frame once per display refresh. Waterfall history,
     * live-check delivery timing and auto-range observation remain per
     * delivery; only work whose final visible result depends on the newest
     * frame is deferred to the display cadence.
     */
    private fun drainDisplayFrame(frameTimeNanos: Long) {
        if (!allowFrameDrain(display = true, frameTimeNanos)) return
        val display = displayFrames.take() ?: return
        if (blackoutActive) return
        if (!pauseAllowsFrames()) return
        if (renderingSuspended) return
        val provenance = display.frame.provenance
        if (provenance == null || provenance.sessionToken != AnalysisSession.sessionId) return
        if (config.autoRange && !spectrumAutoRangeSuspended) {
            val range = autoDbRange.range
            if (viewMap.topDb != range.topDb || viewMap.bottomDb != range.bottomDb) {
                viewMap = viewMap.copy(topDb = range.topDb, bottomDb = range.bottomDb)
                spectrum.updateMap(viewMap)
                applyWaterfallMap(viewMap)
            }
        }
        updateAutoRangeHint()
        val frame = display.frame
        val sequence = display.sequence
        lastLevel = display.level
        lastFrame = frame
        if (pendingBaselineSave && frame.isFullSpectrum) {
            pendingBaselineSave = false
            saveBaseline()
        }
        updateBaselineDifference(frame)
        spectrum.setFrame(frame, sequence)
        // Optional peak tracking: one bounded search around the locked frequency per
        // displayed frame; produces no state at all while the preference is off.
        val trackMark = peakTracker.update(
            frame = frame,
            minHz = viewMap.minHz,
            maxHz = viewMap.maxHz,
            timestampMs = frame.timestampMs,
            enabled = peakTrackingEnabled,
        )
        applyTrackMark(trackMark)
        inspectFrequency = spectrum.inspectedFrequency
        inspectDb = spectrum.inspectedDb
        waterfallOverlay.cursorFrequencyHz = inspectFrequency
        updateWaterfallGuides()
        val now = System.currentTimeMillis()
        if (now - lastFooterUpdate >= 200) {
            lastFooterUpdate = now
            recordAdvancedStats(lastLevel, now)
            updateFooter()
        }
    }

    override fun onWaveform(samples: FloatArray) {
        if (!pauseAllowsFrames() || renderingSuspended || blackoutActive ||
            config.tunerMode || !config.showScope
        ) {
            return
        }
        if (scopeFrames.submit(samples)) {
            Choreographer.getInstance().postFrameCallback(scopeFrameCallback)
        }
    }

    private fun drainScopeFrame(frameTimeNanos: Long) {
        if (!allowFrameDrain(display = false, frameTimeNanos)) return
        val samples = scopeFrames.take() ?: return
        if (blackoutActive || !pauseAllowsFrames() || renderingSuspended ||
            config.tunerMode || !config.showScope
        ) {
            return
        }
        scope.setSamples(samples)
    }

    /**
     * Applies the user-selected maximum frame rate to the coalesced
     * spectrum/waterfall and scope drains. When a frame has to wait, the
     * callback is re-posted so the pending value is drawn on the next vblank
     * instead of being dropped. The decision uses the vsync timestamp and the
     * [FrameRateGate] schedule, so a frame near a nominal interval boundary
     * does not slip to an extra vsync. Unlimited (0) leaves the display cadence
     * alone.
     */
    private fun allowFrameDrain(display: Boolean, frameTimeNanos: Long): Boolean {
        val pending = if (display) displayFrames.hasPendingValue else scopeFrames.hasPendingValue
        if (!pending) return true
        val gate = if (display) displayFrameGate else scopeFrameGate
        if (!gate.shouldDrain(frameTimeNanos)) {
            Choreographer.getInstance().postFrameCallback(
                if (display) displayFrameCallback else scopeFrameCallback,
            )
            return false
        }
        return true
    }

    /** Keeps both drain gates on the current cap and display refresh rate. */
    private fun syncFrameRateGate() {
        val refreshHz = displayRefreshRateHz(currentDisplay())
        displayFrameGate.configure(frameRateCapHz, refreshHz)
        scopeFrameGate.configure(frameRateCapHz, refreshHz)
    }

    private fun clearPendingDisplayFrames() {
        displayFrames.clear()
        scopeFrames.clear()
    }

    override fun onPitch(pitch: PitchResult) {
        if (!AnalysisSession.isActive() || (!config.showTuner && !config.tunerMode)) return
        lastPitch = pitch
        if (config.tunerMode) updateTunerPanel() else updateTunerReadout()
    }

    override fun onLevel(level: LevelSnapshot) {
        if (!AnalysisSession.isActive() || !config.tunerMode) return
        lastTunerLevel = level
        updateTunerPanel()
    }

    override fun onLoudness(loudness: LoudnessSnapshot) {
        if (!pauseAllowsFrames() || config.tunerMode || blackoutActive) return
        lastLoudness = loudness
        val now = System.currentTimeMillis()
        if (now - lastFooterUpdate >= 200 && !displayFrames.hasPendingValue) {
            lastFooterUpdate = now
            recordAdvancedStats(lastLevel, now)
            updateFooter()
        }
    }

    override fun onPerformance(performance: AnalysisSession.PerformanceSnapshot) {
        if (!AnalysisSession.isActive()) return
        val windowEndNs = performanceWindowEndNs(performance)
        val draws = perfDrawTracker.finishWindow(performance.windowNs, windowEndNs)
        val drawFps = ratePerSecond(draws.distinctDraws, performance.windowNs).toFloat()
        val enriched = performance.copy(
            drawCount = draws.distinctDraws,
            drawFps = drawFps,
        )
        lastPerformance = enriched
        evaluatePerformanceWindow(enriched, draws, windowEndNs)
        updatePerformanceWarning()
    }

    private fun performanceWindowEndNs(
        performance: AnalysisSession.PerformanceSnapshot,
    ): Long = if (performance.windowEndNs > 0L) {
        performance.windowEndNs
    } else {
        SystemClock.elapsedRealtimeNanos()
    }

    private fun updateTunerReadout(state: MainUiState = viewModel.uiState.value) {
        if (!::tunerReadout.isInitialized) return
        if (config.tunerMode) {
            tunerReadout.visibility = View.GONE
            tunerReadout.text = ""
            return
        }
        if (!config.showTuner || !state.isActive) {
            lastPitch = null
            tunerReadout.visibility = View.GONE
            tunerReadout.text = ""
            return
        }
        tunerReadout.visibility = View.VISIBLE
        val pitch = lastPitch
        if (pitch == null) {
            tunerReadout.text = ""
            tunerReadout.setTextColor(color(R.color.text_secondary))
            return
        }
        tunerReadout.text = tunerFormatter.format(
            pitch,
            showConfidence = config.tunerReadoutConfidence,
        )
        tunerReadout.setTextColor(
            color(
                when (pitch.status) {
                    PitchStatus.OK, PitchStatus.ESTIMATE -> R.color.accent
                    PitchStatus.LOW_CONFIDENCE ->
                        if (config.tunerReadoutConfidence) R.color.peak else R.color.accent
                    PitchStatus.NOT_APPLICABLE -> R.color.text_secondary
                },
            ),
        )
    }

    private fun updateTunerPanel(state: MainUiState = viewModel.uiState.value) {
        if (!::tunerPanelScroll.isInitialized) return
        val visible = config.tunerMode
        tunerPanelScroll.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) {
            if (tunerTonePlayer.isPlaying) stopReferenceTone()
            return
        }
        val active = state.isActive && AnalysisSession.isActive()
        val pitch = if (active) lastPitch else null
        val preset = tunerPreset
        val stringReading = if (!preset.isChromatic) {
            TunerTargets.reading(pitch, active, preset, tunerTarget)
        } else {
            null
        }
        val chromaticReading = if (!preset.isChromatic) TunerNeedleMath.NEUTRAL else TunerNeedleMath.reading(pitch, active)
        val gaugeReading = stringReading?.needle ?: chromaticReading
        val gaugeLabel = if (!preset.isChromatic) {
            stringReading?.target?.noteName ?: tunerTarget?.noteName
        } else {
            pitch?.noteName
        }
        tunerNeedle.setReading(gaugeReading, gaugeLabel)

        if (!preset.isChromatic) {
            val target = stringReading?.target ?: tunerTarget
            tunerNote.text = target?.noteName ?: "—"
            tunerNote.setTextColor(
                color(
                    when {
                        stringReading == null -> R.color.text_secondary
                        stringReading.inTune -> R.color.accent
                        stringReading.lowConfidence -> R.color.peak
                        stringReading.offTarget -> R.color.max_hold
                        else -> R.color.text_primary
                    },
                ),
            )
            tunerTargetReadout.visibility = View.VISIBLE
            tunerTargetReadout.text = getString(
                R.string.tuner_mode_target,
                target?.noteName ?: "—",
                target?.let { String.format(Locale.US, "%.2f", it.frequencyHz) } ?: "—",
            )
        } else {
            tunerNote.text = pitch?.noteName ?: "—"
            tunerNote.setTextColor(
                color(
                    when {
                        pitch == null -> R.color.text_secondary
                        pitch.status == PitchStatus.OK -> R.color.accent
                        pitch.status == PitchStatus.LOW_CONFIDENCE -> R.color.peak
                        else -> R.color.text_secondary
                    },
                ),
            )
            tunerTargetReadout.visibility = View.GONE
        }

        tunerFrequency.text = getString(
            R.string.tuner_mode_frequency,
            pitch?.frequencyHz?.let { String.format(Locale.US, "%.1f", it) } ?: "—",
        )
        val cents = if (!preset.isChromatic) stringReading?.cents else pitch?.centsOffset
        tunerCents.text = getString(
            R.string.tuner_mode_cents,
            cents?.let { String.format(Locale.US, "%+d", it.roundToInt()) } ?: "—",
        )
        val clarity = pitch
            ?.takeIf { it.status == PitchStatus.OK || it.status == PitchStatus.LOW_CONFIDENCE }
            ?.confidence
        tunerClarity.text = getString(
            R.string.tuner_mode_clarity,
            clarity?.let { (it * 100f).roundToInt().coerceIn(0, 100).toString() } ?: "—",
        )
        val level = if (active) lastTunerLevel else null
        tunerLevel.text = getString(
            R.string.tuner_mode_level,
            level?.let { String.format(Locale.US, "%.1f", it.rmsDb) } ?: "—",
            level?.let { String.format(Locale.US, "%.1f", it.peakDb) } ?: "—",
        )

        val stateRes: Int
        val stateColor: Int
        when {
            !active -> {
                stateRes = R.string.tuner_mode_stopped
                stateColor = R.color.text_secondary
            }
            gaugeReading.cents == null -> {
                stateRes = R.string.tuner_state_no_pitch
                stateColor = R.color.text_secondary
            }
            gaugeReading.lowConfidence -> {
                stateRes = R.string.tuner_state_low_confidence
                stateColor = R.color.peak
            }
            gaugeReading.inTune -> {
                stateRes = R.string.tuner_state_in_tune
                stateColor = R.color.accent
            }
            gaugeReading.direction == TunerNeedleMath.Direction.FLAT -> {
                val far = !preset.isChromatic && stringReading?.offTarget == true
                stateRes = if (far) R.string.tuner_state_far_flat else R.string.tuner_state_flat
                stateColor = if (far) R.color.max_hold else R.color.peak
            }
            gaugeReading.direction == TunerNeedleMath.Direction.SHARP -> {
                val far = !preset.isChromatic && stringReading?.offTarget == true
                stateRes = if (far) R.string.tuner_state_far_sharp else R.string.tuner_state_sharp
                stateColor = if (far) R.color.max_hold else R.color.peak
            }
            else -> {
                stateRes = R.string.tuner_state_in_tune
                stateColor = R.color.accent
            }
        }
        tunerGaugeState.text = getString(stateRes)
        tunerGaugeState.setTextColor(color(stateColor))

        tunerPanelStatus.text = if (active) {
            state.statusMessage ?: getString(R.string.tuner_mode_active)
        } else {
            getString(R.string.tuner_mode_stopped)
        }
        // No Stop control: leaving tuner mode is the exit path. Start is only
        // offered when tuner capture is not running yet.
        tunerStartButton.visibility = if (active) View.GONE else View.VISIBLE
        if (::tunerShowReadoutSwitch.isInitialized) {
            tunerShowReadoutSwitch.isChecked = config.showTuner
            tunerConfidenceSwitch.isChecked = config.tunerReadoutConfidence
        }
        updateTunerToneButton()
    }

    /**
     * The ongoing warning uses the same decision function as the live check.
     * Two consecutive affected windows show it and two clear windows hide it.
     * Incomplete measurements leave the hysteresis state untouched. Dismissal
     * keeps the warning hidden until the settings change, as before B3.
     */
    private fun updatePerformanceWarning(state: MainUiState = viewModel.uiState.value) {
        if (!::perfWarningRow.isInitialized) return
        val perf = lastPerformance
        val decision = perfWarningGate.lastAffectedDecision
        val applicable = perf != null &&
            !config.tunerMode &&
            !blackoutActive &&
            state.sessionState == AnalysisSession.State.CAPTURING &&
            !(config.recordOnly && state.isRecording)
        if (perf == null || decision == null || !applicable ||
            !perfWarningGate.warningVisible || perfWarningDismissed
        ) {
            perfWarningRow.visibility = View.GONE
            return
        }
        val textRes = if (config.analysisMode == AnalysisMode.FFT) {
            R.string.perf_warning_fft
        } else {
            R.string.perf_warning_band
        }
        perfWarning.text = buildString {
            append(
                getString(
                    textRes,
                    perf.analysisLoadPercent,
                    perf.deliveryFps,
                    perf.drawFps,
                ),
            )
            append('\n')
            val reason = lastAffectedEvidence?.let { performanceReason(decision, it) }
            if (reason != null) {
                append(getString(R.string.perf_reason_label)).append(": ")
                append(formatPerformanceReason(reason)).append('\n')
            }
            append(getString(R.string.perf_action_label)).append(": ")
            append(formatPerformanceAction(decision)).append('\n')
            append(getString(R.string.perf_tradeoff_label)).append(": ")
            append(formatPerformanceTradeOff(decision))
            if (state.isRecording) {
                append('\n')
                append(getString(R.string.perf_recording_stop_rendering_hint))
            }
        }
        updatePerfWarningButtons(decision)
        perfWarningRow.visibility = View.VISIBLE
    }

    /** Drops all ongoing evidence; used whenever capture state or settings reset. */
    private fun clearPerformanceEvidence() {
        lastPerformance = null
        lastAffectedEvidence = null
        perfWarningGate.reset()
        perfDrawTracker.reset()
        perfWindowBaselineSeen = false
    }

    private fun evaluatePerformanceWindow(
        perf: AnalysisSession.PerformanceSnapshot,
        draws: DrawWindow,
        windowEndNs: Long,
    ) {
        val state = viewModel.uiState.value
        val applicable = state.sessionState == AnalysisSession.State.CAPTURING &&
            !config.tunerMode &&
            !blackoutActive &&
            !(config.recordOnly && state.isRecording)
        if (!applicable) {
            perfWarningGate.reset()
            perfDrawTracker.reset()
            perfWindowBaselineSeen = false
            lastAffectedEvidence = null
            return
        }
        if (!perfWindowBaselineSeen) {
            // The first snapshot's window starts when the performance baseline
            // is set, after capture began; draws seen before that boundary do
            // not belong to this window. Start clean and evaluate from the next
            // snapshot, whose window matches the draws accumulated since now.
            perfWindowBaselineSeen = true
            perfDrawTracker.reset()
            return
        }
        val evidence = performanceEvidence(perf, draws, windowEndNs)
        val decision = decidePerformanceAction(evidence)
        if (decision.affected) lastAffectedEvidence = evidence
        perfWarningGate.onDecision(decision)
    }

    /**
     * Builds the ongoing decision evidence from one performance window. Display
     * draws are counted by the permanent SpectrumView callback over the same
     * window as the producer and delivery counts. Refresh rate 0 means unknown;
     * the shared decision function then reports observed rates without grading.
     */
    private fun performanceEvidence(
        perf: AnalysisSession.PerformanceSnapshot,
        draws: DrawWindow,
        windowEndNs: Long,
    ): PerformanceActionEvidence {
        val displayHz = displayRefreshRateHz(currentDisplay()).takeIf { it > 0f }
        val hopSamples = (config.sampleRate.toLong() * config.intervalMs / 1000L)
            .toInt()
            .coerceIn(64, config.fftSize)
        return PerformanceActionEvidence(
            effectiveHopNs = perf.effectiveIntervalNs,
            windowNs = perf.windowNs,
            producerWindowNs = perf.producerWindowNs,
            hops = perf.hops,
            spectraProduced = perf.spectraProduced,
            deliveries = perf.deliveries,
            distinctDraws = draws.distinctDraws,
            longestDeliveryGapNs = perf.longestDeliveryGapNs,
            longestDrawGapNs = draws.longestGapNs,
            overrunCount = perf.overruns,
            maxConsecutiveOverruns = perf.maxConsecutiveOverruns,
            activeLayers = activeVisualLayers(),
            analysisMode = config.analysisMode,
            recording = AnalysisSession.recording,
            displayHz = displayHz,
            appDrawCapHz = if (frameRateCapHz > 0) frameRateCapHz.toFloat() else null,
            sampleRate = config.sampleRate,
            intervalMs = config.intervalMs,
            fftSize = config.fftSize,
            hopSamples = hopSamples,
            workerOccupancy = perf.analysisLoadPercent / 100.0,
        )
    }

    /** Only features that are actually on may be suggested for disabling. */
    private fun activeVisualLayers(): List<VisualLayer> = visualLayersOf(config)

    private fun formatPerformanceReason(detail: PerformanceReasonDetail): String {
        val res = when (detail.reason) {
            PerformanceReason.WORKER_OVERRUNS -> R.string.perf_reason_worker_overruns
            PerformanceReason.SLOW_WRITES -> R.string.perf_reason_slow_writes
            PerformanceReason.LOW_PRODUCTION -> R.string.perf_reason_low_production
            PerformanceReason.DELIVERY_BELOW_TARGET -> R.string.perf_reason_delivery_below_target
            PerformanceReason.DRAWS_BELOW_TARGET -> R.string.perf_reason_draws_below_target
        }
        return getString(res, *detail.args.toTypedArray())
    }

    /**
     * Appends the trigger line (reason plus measured and target values) when the
     * decision is affected. Takes the same evidence that produced the decision.
     */
    private fun appendPerformanceReason(
        sb: StringBuilder,
        decision: PerformanceDecision,
        evidence: PerformanceActionEvidence,
        trailingNewline: Boolean = true,
    ) {
        val detail = performanceReason(decision, evidence) ?: return
        sb.append(getString(R.string.perf_reason_label)).append(": ")
        sb.append(formatPerformanceReason(detail))
        if (trailingNewline) sb.append('\n')
    }

    private fun formatPerformanceAction(decision: PerformanceDecision): String = when (decision.branch) {
        DecisionBranch.INCOMPLETE -> getString(R.string.perf_action_incomplete)
        DecisionBranch.SLOW_WRITES_WITH_OVERRUNS -> getString(R.string.perf_action_slow_writes)
        DecisionBranch.WORKER_OVERRUNS -> when (decision.hint) {
            ActionHint.FFT_NEXT_INTERVAL -> getString(
                R.string.perf_action_worker_fft_next,
                decision.nextIntervalMs ?: 0,
            )
            ActionHint.FFT_AT_HOP_LIMIT -> getString(R.string.perf_action_worker_fft_limit)
            else -> getString(R.string.perf_action_worker_band)
        }
        DecisionBranch.LOW_PRODUCTION -> getString(R.string.perf_action_low_production)
        DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET -> layerAction(
            decision.suggestedLayer,
            R.string.perf_action_delivery_with_layer,
            R.string.perf_action_delivery_no_layer,
        )
        DecisionBranch.IRREGULAR_VISIBLE_UPDATES -> layerAction(
            decision.suggestedLayer,
            R.string.perf_action_draw_with_layer,
            R.string.perf_action_draw_no_layer,
        )
        DecisionBranch.STABLE -> getString(R.string.perf_action_stable)
    }

    private fun formatPerformanceTradeOff(decision: PerformanceDecision): String = when (decision.branch) {
        DecisionBranch.INCOMPLETE -> getString(R.string.perf_tradeoff_incomplete)
        DecisionBranch.SLOW_WRITES_WITH_OVERRUNS -> getString(R.string.perf_tradeoff_slow_writes)
        DecisionBranch.WORKER_OVERRUNS -> when (decision.hint) {
            ActionHint.FFT_NEXT_INTERVAL -> getString(R.string.perf_tradeoff_worker_fft_next)
            ActionHint.FFT_AT_HOP_LIMIT -> getString(R.string.perf_tradeoff_worker_fft_limit)
            else -> getString(R.string.perf_tradeoff_worker_band)
        }
        DecisionBranch.LOW_PRODUCTION -> getString(R.string.perf_tradeoff_low_production)
        DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET,
        DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
        -> if (decision.suggestedLayer != null) {
            getString(R.string.perf_tradeoff_visual_layer)
        } else {
            getString(R.string.perf_tradeoff_visual_none)
        }
        DecisionBranch.STABLE -> getString(R.string.perf_tradeoff_stable)
    }

    private fun layerAction(layer: VisualLayer?, withLayerRes: Int, withoutLayerRes: Int): String =
        if (layer != null) {
            getString(withLayerRes, getString(layerLabelRes(layer)))
        } else {
            getString(withoutLayerRes)
        }

    private fun layerLabelRes(layer: VisualLayer): Int = when (layer) {
        VisualLayer.SCOPE -> R.string.perf_layer_scope
        VisualLayer.MAX_HOLD -> R.string.perf_layer_max_hold
        VisualLayer.LOUDNESS -> R.string.perf_layer_loudness
        VisualLayer.HARMONICS -> R.string.perf_layer_harmonics
        VisualLayer.PEAKS -> R.string.perf_layer_peaks
    }

    private fun updatePerfWarningButtons(decision: PerformanceDecision) {
        perfWarningReview.setTextColor(
            color(
                if (decision.action == RecommendedAction.REVIEW_SETTING) {
                    R.color.accent
                } else {
                    R.color.text_primary
                },
            ),
        )
        perfWarningRepeat.setTextColor(
            color(
                if (decision.action == RecommendedAction.REPEAT) {
                    R.color.accent
                } else {
                    R.color.text_primary
                },
            ),
        )
    }

    private fun openSettings() {
        openSettings(openCalibration = null)
    }

    private fun openSettings(openCalibration: String?) {
        if (openCalibration == SettingsActivity.CALIBRATION_FREQUENCY_RESPONSE &&
            CalibrationEntry.shouldStopLiveMonitoring(
                capturing = AnalysisSession.state == AnalysisSession.State.CAPTURING,
                recording = AnalysisSession.recording,
                replaying = AnalysisSession.state == AnalysisSession.State.REPLAYING,
            )
        ) {
            // Settings opens before this activity's onStop() can stop plain live
            // monitoring. Stop it here so the calibration wizard sees an idle
            // session; recording and playback are left to the wizard's guards.
            stopEverything()
        }
        val intent = Intent(this, SettingsActivity::class.java)
        if (openCalibration != null) {
            intent.putExtra(SettingsActivity.EXTRA_OPEN_CALIBRATION, openCalibration)
        }
        startActivityForResult(intent, REQ_SETTINGS)
    }

    private fun readingCopyLabels(): ReadingCopyLabels = ReadingCopyLabels(
        cursor = getString(R.string.reading_copy_cursor),
        peak = getString(R.string.reading_copy_peak),
        absolute = getString(R.string.reading_copy_absolute),
        baselineDifference = getString(R.string.reading_copy_baseline),
        lineTemplate = getString(R.string.reading_copy_line),
    )

    private fun copyCurrentReading() {
        val snapshot = ReadingCopy.snapshot(
            frame = lastFrame,
            inspectedFrequencyHz = inspectFrequency,
            baseline = baseline,
            minHz = viewMap.minHz,
            maxHz = viewMap.maxHz,
            maxPeaks = config.maxPeaks,
            active = AnalysisSession.isActive() && !config.tunerMode,
            activeSessionToken = AnalysisSession.sessionId,
        )
        if (snapshot == null) {
            Toast.makeText(this, R.string.reading_copy_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val locale = resources.configuration.locales[0]
        val labels = readingCopyLabels()
        val payloads = snapshot.readings.map { reading ->
            ReadingCopyFormat.payload(
                reading = reading,
                modeLabel = UiLabels.analysisMode(this, reading.mode),
                labels = labels,
                locale = locale,
            )
        }
        val curves = spectrum.displayedCurves()
        var selected = 0
        UiComponents.builder(this)
            .setTitle(R.string.curve_dialog_title)
            .setSingleChoiceItems(payloads.toTypedArray(), selected) { _, which -> selected = which }
            .setPositiveButton(R.string.action_copy_reading) { _, _ ->
                val payload = payloads.getOrNull(selected) ?: return@setPositiveButton
                copyReadingPayload(snapshot, payload)
            }
            .setNeutralButton(R.string.action_export) { _, _ -> exportDisplayedCurves(curves) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** Asks for a destination and writes the displayed current and max-hold curves as CSV. */
    private fun exportDisplayedCurves(curves: DisplayedCurves?) {
        if (curves == null) {
            Toast.makeText(this, R.string.curve_export_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val now = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        pendingCurveCsv = CurveExport.csv(
            curves,
            exportedAtMs = now,
            exportedAtElapsedMs = nowElapsed,
        )
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, CurveExport.fileName(now))
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_EXPORT_CURVES)
        } catch (e: ActivityNotFoundException) {
            pendingCurveCsv = null
            Toast.makeText(this, R.string.curve_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyReadingPayload(snapshot: ReadingSnapshot, payload: String) {
        if (!snapshot.isCurrent(
                active = AnalysisSession.isActive() && !config.tunerMode,
                activeSessionToken = AnalysisSession.sessionId,
            )
        ) {
            Toast.makeText(this, R.string.reading_copy_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.action_copy_reading), payload))
        Toast.makeText(this, R.string.reading_copy_copied, Toast.LENGTH_SHORT).show()
    }

    private fun bandPowerLabels(): BandPowerLabels = BandPowerLabels(
        confirmTemplate = getString(R.string.band_power_confirm_message),
        resultTemplate = getString(R.string.band_power_result_message),
        unavailableNoSelection = getString(R.string.band_power_unavailable_no_selection),
        unavailableNoFrame = getString(R.string.band_power_unavailable_no_frame),
        unavailableBandFrame = getString(R.string.band_power_unavailable_band_frame),
        unavailableEdges = getString(R.string.band_power_unavailable_edges),
        unavailableEmpty = getString(R.string.band_power_unavailable_empty),
        unavailableNoLevel = getString(R.string.band_power_unavailable_no_level),
    )

    private fun updateBandPowerAvailability() {
        if (!::bandPowerButton.isInitialized || !::spectrum.isInitialized) return
        val range = spectrum.selectedRangeHz
        val state = BandPowerQuery.actionState(range, config.tunerMode)
        val visible = state == BandPowerActionState.ENABLED && range != null
        bandPowerButton.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        bandPowerButton.isEnabled = true
        bandPowerButton.alpha = 1f
        val locale = resources.configuration.locales[0]
        val stateText = getString(
            R.string.a11y_band_power_ready,
            BandPowerFormat.frequencyText(range.start, locale),
            BandPowerFormat.frequencyText(range.endInclusive, locale),
        )
        bandPowerButton.setAccessibleLabelAndState(getString(R.string.action_band_power), stateText)
    }

    private fun onBandPowerClick() {
        val labels = bandPowerLabels()
        val planResult = BandPowerQuery.plan(
            frame = lastFrame,
            window = config.window,
            rangeHz = spectrum.selectedRangeHz,
            active = AnalysisSession.isActive() && !config.tunerMode,
            activeSessionToken = AnalysisSession.sessionId,
        )
        when (planResult) {
            is BandPowerPlanResult.Unavailable -> {
                showBandPowerMessage(BandPowerFormat.unavailableMessage(planResult.reason, labels))
                updateBandPowerAvailability()
            }
            is BandPowerPlanResult.Ready -> {
                val plan = planResult.plan
                val locale = resources.configuration.locales[0]
                // The selection already requires an explicit button press, so
                // compute immediately instead of asking for a second confirmation.
                val result = BandPowerQuery.integrate(
                    plan = plan,
                    active = AnalysisSession.isActive() && !config.tunerMode,
                    activeSessionToken = AnalysisSession.sessionId,
                )
                val message = when (result) {
                    is BandPowerResult.Available -> BandPowerFormat.resultMessage(
                        reading = result.reading,
                        labels = labels,
                        locale = locale,
                    )
                    is BandPowerResult.Unavailable -> BandPowerFormat.unavailableMessage(
                        reason = result.reason,
                        labels = labels,
                    )
                }
                showBandPowerMessage(message)
            }
        }
    }

    private fun showBandPowerMessage(message: String) {
        UiComponents.builder(this)
            .setTitle(R.string.action_band_power)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun slotIndicatorText(): String {
        val active = slotLibrary.activeSlot
        return when {
            active == null -> getString(R.string.slot_indicator_none)
            slotLibrary.isDirty(config) -> getString(R.string.slot_indicator_dirty, active.name)
            else -> getString(R.string.slot_indicator_active, active.name)
        }
    }

    private fun currentDisplayPeaks(): List<SpectrumPeak> {
        if (!pauseAllowsFrames() || config.tunerMode) return emptyList()
        val frame = lastFrame ?: return emptyList()
        return PeakDetector.findDisplayPeaks(
            frame,
            minHz = viewMap.minHz,
            maxHz = viewMap.maxHz,
            maxPeaks = 4,
        )
    }

    private fun updateDividerPeak(peaks: List<SpectrumPeak>) {
        if (!::dividerPeakFrequency.isInitialized) return
        val strongest = peaks.firstOrNull()
        if (strongest == null) {
            dividerPeakFrequency.text = ""
        } else {
            dividerPeakFrequency.text = getString(
                R.string.divider_peak_readout,
                PeakLabel.formatFrequency(strongest.frequencyHz),
                PeakLabel.formatLevel(strongest.db),
            )
        }
        updateDividerCursor()
    }

    private fun updateDividerCursor() {
        if (!::dividerCursorReadout.isInitialized || !::spectrum.isInitialized) return
        val cursorDb = spectrum.inspectedDb
        dividerCursorReadout.text = getString(
            R.string.divider_cursor_readout,
            PeakLabel.formatFrequency(spectrum.inspectedFrequency),
            if (cursorDb.isFinite()) PeakLabel.formatLevel(cursorDb) else "—",
        )
    }

    private fun renderHud(rows: List<HudRow>) {
        if (!::statusTable.isInitialized) return
        val spec = currentHudRowSpec()
        val specChanged = spec != hudRowSpec
        hudRowSpec = spec
        while (hudRowViews.size < rows.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(spec.verticalPaddingDp), dp(2), dp(spec.verticalPaddingDp))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
            val label = TextView(this).apply {
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                includeFontPadding = false
                maxLines = spec.labelMaxLines
                setLineSpacing(0f, spec.lineSpacingMultiplier)
                setPadding(0, 0, dp(6), 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val value = TextView(this).apply {
                setTextColor(color(R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.MONOSPACE
                includeFontPadding = false
                maxLines = spec.valueMaxLines
                setLineSpacing(0f, spec.lineSpacingMultiplier)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(
                label,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, spec.labelWeight),
            )
            row.addView(
                value,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, spec.valueWeight),
            )
            // New data rows go before the advanced-statistics toggle that is
            // already attached as the last child of the table.
            statusTable.addView(
                row,
                hudRowViews.size,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            hudRowViews.add(HudRowViews(row, label, value))
        }
        if (specChanged) {
            // Rows may already exist from a previous width/font configuration
            // (orientation changes are handled without recreating the screen).
            applyHudRowSpec(spec)
        }
        for (index in hudRowViews.indices) {
            val views = hudRowViews[index]
            if (index >= rows.size) {
                views.row.visibility = View.GONE
                continue
            }
            val data = rows[index]
            views.row.visibility = View.VISIBLE
            if (data.label == null) {
                views.label.visibility = View.GONE
                (views.value.layoutParams as LinearLayout.LayoutParams).weight = 1f
            } else {
                views.label.visibility = View.VISIBLE
                views.label.text = data.label
                (views.label.layoutParams as LinearLayout.LayoutParams).weight = spec.labelWeight
                (views.value.layoutParams as LinearLayout.LayoutParams).weight = spec.valueWeight
            }
            views.value.text = data.value
            views.row.contentDescription = if (data.label != null) {
                "${data.label}: ${data.value}"
            } else {
                data.value
            }
        }
    }

    /** Shows the "auto range adjusting" hint only while auto range is settling. */
    private fun updateAutoRangeHint() {
        if (!::autoRangeHint.isInitialized) return
        val show = AutoRangeHint.shouldShow(
            autoRangeEnabled = config.autoRange,
            tunerMode = config.tunerMode,
            suspended = spectrumAutoRangeSuspended,
            paused = monitorPaused,
            adjusting = autoDbRange.isAdjusting,
        )
        autoRangeHint.visibility = if (show) View.VISIBLE else View.GONE
    }

    /**
     * Applies the UI-only peak-tracking preferences (AppPrefs) to the spectrum
     * markers, waterfall trail and readout. They never touch AnalysisConfig, so
     * this runs on every applyConfig and after an immediate quick-parameter
     * toggle; turning tracking off resets the tracker and restores the default
     * rendering (no marker, no trail, no readout row).
     */
    private fun applyPeakTrackingUi() {
        if (!::spectrum.isInitialized || !::peakTrackerReadout.isInitialized) return
        peakTrackingEnabled = AppPrefs.peakTrackingEnabled(this)
        peakHarmonicsEnabled = AppPrefs.peakHarmonicsEnabled(this)
        spectrum.showTrackHarmonics = peakTrackingEnabled && peakHarmonicsEnabled
        spectrum.onTrackSelect = if (peakTrackingEnabled) { frequencyHz ->
            val frame = lastFrame
            if (frame != null) {
                applyTrackMark(
                    peakTracker.selectFrequency(
                        frame = frame,
                        frequencyHz = frequencyHz,
                        minHz = viewMap.minHz,
                        maxHz = viewMap.maxHz,
                    ),
                )
            }
        } else {
            null
        }
        if (!peakTrackingEnabled) {
            peakTracker.reset()
            applyTrackMark(null)
        } else {
            // Re-enabled or refreshed: keep the existing lock and trail.
            applyTrackMark(peakTracker.mark)
        }
    }

    /** Pushes the tracker's current mark, trail and readout to the spectrum, waterfall and row. */
    private fun applyTrackMark(mark: TrackMark?) {
        if (!::spectrum.isInitialized || !::waterfallOverlay.isInitialized) return
        spectrum.trackMark = mark
        if (!peakTrackingEnabled || mark == null) {
            waterfallOverlay.trackSamples = emptyList()
            waterfallOverlay.trackAnchorMs = 0L
            updatePeakTrackReadout(null)
            return
        }
        val spanMs = TrackOverlayGeometry.spanMs(waterfallOverlay.timeSpanSeconds)
        waterfallOverlay.trackAnchorMs = mark.timestampMs
        waterfallOverlay.trackSamples = if (spanMs > 0L) {
            peakTracker.samplesBetween(mark.timestampMs - spanMs, mark.timestampMs)
        } else {
            peakTracker.historySnapshot()
        }
        updatePeakTrackReadout(mark)
    }

    private fun updatePeakTrackReadout(mark: TrackMark?) {
        if (!::peakTrackerReadout.isInitialized) return
        if (!peakTrackingEnabled) {
            peakTrackerReadout.visibility = View.GONE
            peakTrackerReadout.contentDescription = null
            return
        }
        val text = if (mark == null || mark.status == TrackStatus.SEARCHING) {
            getString(R.string.peak_tracking_searching)
        } else if (mark.status == TrackStatus.LOST) {
            getString(R.string.peak_tracking_lost)
        } else {
            val note = PeakTrackText.noteName(mark.frequencyHz, spectrum.a4ReferenceHz) ?: "—"
            getString(
                R.string.peak_tracking_readout,
                PeakLabel.formatFrequency(mark.frequencyHz),
                note,
                PeakLabel.formatLevel(mark.db),
                PeakTrackText.formatRate(mark.rateHzPerSec),
            )
        }
        peakTrackerReadout.text = text
        // TalkBack reads the waiting / lost prompt (or the tracking readout) without needing
        // to focus the row; mirrors the visible text so both stay in sync.
        peakTrackerReadout.contentDescription = text
        peakTrackerReadout.visibility = View.VISIBLE
    }

    /** Drops the lock and trail on session/stream resets; the tracking preference stays as set. */
    private fun resetPeakTracking() {
        peakTracker.reset()
        applyTrackMark(null)
    }

    private fun updateFooter(state: MainUiState = viewModel.uiState.value) {
        if (::spectrum.isInitialized) {
            spectrum.baselineStatus = baselineStatusLine().takeIf { it.isNotBlank() }
        }
        updateAutoRangeHint()
        val peaks = currentDisplayPeaks()
        updateDividerPeak(peaks)
        val base = when (config.analysisMode) {
            AnalysisMode.FFT -> getString(
                R.string.footer_params,
                config.sampleRate / 1000f,
                config.fftSize,
                UiLabels.window(this, config.window),
                config.sampleRate / config.fftSize.toFloat(),
            )
            AnalysisMode.THIRD_OCTAVE -> getString(
                R.string.footer_params_bands,
                config.sampleRate / 1000f,
                UiLabels.analysisMode(this, config.analysisMode),
                ThirdOctave.centerFrequencies(config.sampleRate).size,
            )
            AnalysisMode.CQT -> getString(
                R.string.footer_params_cqt,
                config.sampleRate / 1000f,
                UiLabels.analysisMode(this, config.analysisMode),
                ConstantQ.centerFrequencies(
                    config.sampleRate,
                    binsPerOctave = config.cqtBinsPerOctave,
                ).size,
            )
        }
        val level = lastLevel
        val phase = SessionStatusModel.phase(
            state = state.sessionState,
            recording = state.isRecording,
            triggerPhase = state.triggerPhase,
            config = config,
        )
        val phaseLabel = SessionStatusUi.sessionPhaseLabel(this, phase)
        val effectivePaused = monitorPauseEffective(state)
        val isError = phase == SessionPhase.ERROR
        // The idle "Ready — press Start recording" hint is intentionally not
        // shown in the footer table: recording lives in the top-right control.
        // Session status is only rendered for errors (always) and while a
        // recording is actually active; live monitoring shows signals only.
        val headline = when {
            isError -> state.statusMessage ?: phaseLabel
            effectivePaused -> getString(R.string.status_paused)
            else -> phaseLabel
        }
        val hasStatus = isError || state.isRecording
        val detail = state.statusMessage?.takeIf { it != headline && it.isNotEmpty() }
        val validation = SessionStatusUi.validationMessage(this, config)
        val plan = CaptureOutputPlan.of(config, recording = true)
        val outputs = SessionStatusUi.outputSummary(this, config, plan, phase)
        val baselineText = baselineStatusLine()
        val recordOnlyRecording = config.recordOnly && state.isRecording
        val hasCursor = inspectDb.isFinite()
        val input = HudInput(
            tunerMode = config.tunerMode,
            paused = monitorPaused,
            capturing = state.sessionState == AnalysisSession.State.CAPTURING,
            recording = state.isRecording,
            replaying = state.isReplaying,
            hasStatus = hasStatus,
            hasDetail = detail != null,
            error = isError,
            hasValidation = validation != null,
            recordOnlyRecording = recordOnlyRecording,
            hasLevel = level != null,
            hasCursor = hasCursor,
            otherSignalCount = MonitorHud.otherSignalCount(peaks.size),
            hasBaseline = baselineText.isNotEmpty(),
            showSplOffset = config.showSplOffset,
            showLoudness = config.showLoudness,
            showWeighting = config.showWeighting,
            showHistory = true,
            showAdvancedStats = showAdvancedStats,
        )
        val others = MonitorHud.otherSignals(peaks)
        val strongestDb = peaks.firstOrNull()?.db ?: 0f
        val advancedSnapshot = advancedStats.snapshot()
        var otherIndex = 0
        val rows = ArrayList<HudRow>()
        for (key in MonitorHud.visibleRows(input)) {
            when (key) {
                HudRowKey.STATUS -> rows.add(
                    HudRow(
                        null,
                        headline,
                    ),
                )
                HudRowKey.DETAIL -> rows.add(HudRow(null, detail.orEmpty()))
                HudRowKey.VALIDATION -> rows.add(HudRow(null, validation.orEmpty()))
                HudRowKey.OUTPUTS -> rows.add(HudRow(null, outputs))
                HudRowKey.NOTE -> rows.add(HudRow(null, getString(R.string.record_only_note)))
                HudRowKey.PARAMS -> rows.add(HudRow(getString(R.string.hud_row_format), base))
                HudRowKey.HISTORY -> rows.add(
                    HudRow(getString(R.string.hud_row_history), formatTimeSpan(config.waterfallTimeSeconds)),
                )
                HudRowKey.RMS -> rows.add(
                    HudRow(getString(R.string.hud_row_rms), formatLevelValue(level?.rmsDb)),
                )
                HudRowKey.PEAK -> rows.add(
                    HudRow(getString(R.string.hud_row_peak), formatLevelValue(level?.peakDb)),
                )
                HudRowKey.CURSOR -> rows.add(
                    HudRow(
                        getString(R.string.hud_row_cursor),
                        if (hasCursor) PeakLabel.format(inspectFrequency, inspectDb) else "—",
                    ),
                )
                HudRowKey.SIGNALS_HEADER -> rows.add(HudRow(null, getString(R.string.hud_other_signals)))
                HudRowKey.SIGNAL -> {
                    val peak = others.getOrNull(otherIndex++) ?: continue
                    rows.add(
                        HudRow(
                            PeakLabel.formatFrequency(peak.frequencyHz),
                            getString(
                                R.string.hud_signal_rel,
                                formatSignedDecimal(MonitorHud.signalRelativeDb(peak.db, strongestDb)),
                            ),
                        ),
                    )
                }
                HudRowKey.BASELINE -> rows.add(HudRow(null, baselineText))
                HudRowKey.SPL_OFFSET -> rows.add(
                    HudRow(getString(R.string.hud_row_spl), splOffsetValue(level, hasCursor)),
                )
                HudRowKey.LOUDNESS -> rows.add(
                    HudRow(getString(R.string.hud_row_loudness), loudnessValue(lastLoudness)),
                )
                HudRowKey.WEIGHTING -> rows.add(
                    HudRow(getString(R.string.hud_row_weighting), weightingValue(lastLoudness?.weighting)),
                )
                HudRowKey.LEQ -> rows.add(
                    HudRow(getString(R.string.hud_row_leq), AdvancedStatsText.level(advancedSnapshot.leqDbfs)),
                )
                HudRowKey.CREST -> rows.add(
                    HudRow(getString(R.string.hud_row_crest), AdvancedStatsText.crest(advancedSnapshot.crestDb)),
                )
                HudRowKey.PERCENTILES -> rows.add(
                    HudRow(
                        getString(R.string.hud_row_percentiles),
                        AdvancedStatsText.percentiles(advancedSnapshot),
                    ),
                )
                HudRowKey.SLOT -> rows.add(HudRow(null, slotIndicatorText()))
            }
        }
        renderHud(rows)
    }

    /**
     * Feeds the realtime advanced statistics at the existing 200 ms footer
     * cadence. Called only from the footer-update paths, never per frame.
     */
    private fun recordAdvancedStats(level: LevelSnapshot?, nowMs: Long) {
        if (!showAdvancedStats || level == null) {
            if (level == null) advancedStatsLastSampleMs = 0L
            return
        }
        val last = advancedStatsLastSampleMs
        if (last <= 0L) {
            advancedStatsLastSampleMs = nowMs
            return
        }
        val elapsed = nowMs - last
        if (elapsed < 200L) return
        advancedStatsLastSampleMs = nowMs
        advancedStats.add(level.rmsDb, level.peakDb, elapsed)
    }

    private fun resetAdvancedStats() {
        advancedStats.reset()
        advancedStatsLastSampleMs = 0L
    }

    private fun formatLevelValue(db: Float?): String =
        if (db == null || !db.isFinite()) "—" else String.format(Locale.US, "%.1f dBFS", db)

    private fun splOffsetValue(level: LevelSnapshot?, hasCursor: Boolean): String {
        val offset = config.splOffsetDb
        return if (level != null && hasCursor) {
            getString(
                R.string.footer_spl_offset,
                offset,
                level.rmsDb + offset,
                level.peakDb + offset,
                inspectFrequency,
                inspectDb + offset,
            )
        } else {
            getString(R.string.footer_spl_offset_none, offset)
        }
    }

    private fun formatFrequency(frequencyHz: Float): String =
        if (frequencyHz >= 1000f) {
            String.format(Locale.US, "%.2f kHz", frequencyHz / 1000f)
        } else {
            String.format(Locale.US, "%.0f Hz", frequencyHz)
        }

    private fun formatSignedDecimal(value: Float): String =
        if (value.isNaN()) "—" else String.format(Locale.US, "%+.1f", value)

    private fun updateWaterfallGuides() {
        if (!::waterfallOverlay.isInitialized) return
        waterfallOverlay.displayMap = viewMap
        waterfallOverlay.cursorFrequencyHz = spectrum.inspectedFrequency
        val guides = ArrayList<Float>()
        if (config.showWaterfallGuides) {
            val cursor = spectrum.inspectedFrequency
            if (config.showHarmonics && cursor > 0f) {
                for (order in 2..8) {
                    val frequency = cursor * order
                    if (frequency > viewMap.maxHz) break
                    if (frequency >= viewMap.minHz && abs(frequency - cursor) > 1f) {
                        guides.add(frequency)
                    }
                }
            }
            if (config.showPeaks && config.maxPeaks > 0) {
                lastFrame?.let { frame ->
                    val peaks = PeakDetector.findDisplayPeaks(
                        frame,
                        minHz = viewMap.minHz,
                        maxHz = viewMap.maxHz,
                        maxPeaks = config.maxPeaks,
                    )
                    for (peak in peaks) {
                        if (abs(peak.frequencyHz - cursor) > 1f) guides.add(peak.frequencyHz)
                    }
                }
            }
        }
        waterfallOverlay.guideFrequenciesHz = guides
    }

    private fun updateZoomSelectionButton() {
        if (!::zoomSelectionButton.isInitialized) return
        val action = AccessibilitySteps.rangeSelectionAction(
            spectrum.isRangeSelectMode,
            spectrum.hasSelection,
        )
        zoomSelectionButton.setAction(action)
        val labelRes = when (action) {
            RangeSelectionAction.SELECT -> R.string.action_select_range
            RangeSelectionAction.ZOOM -> R.string.action_zoom_selection
            RangeSelectionAction.CANCEL -> R.string.action_cancel_range_selection
        }
        val state = when (action) {
            RangeSelectionAction.ZOOM -> spectrum.selectedRangeHz?.let { range ->
                getString(
                    R.string.a11y_range_selected,
                    AccessibilitySteps.formatFrequency(range.start),
                    AccessibilitySteps.formatFrequency(range.endInclusive),
                )
            } ?: getString(R.string.a11y_no_range_selected)
            RangeSelectionAction.CANCEL -> getString(R.string.a11y_range_selecting)
            RangeSelectionAction.SELECT -> getString(R.string.a11y_no_range_selected)
        }
        zoomSelectionButton.setAccessibleLabelAndState(getString(labelRes), state)
    }

    /** The range-selection button lives in the stats header and hides when collapsed. */
    private fun updateZoomSelectionVisibility() {
        if (!::zoomSelectionButton.isInitialized) return
        val spectrumVisible = ::spectrumHolder.isInitialized && spectrumHolder.visibility == View.VISIBLE
        zoomSelectionButton.visibility = if (spectrumVisible && !statsCollapsed) View.VISIBLE else View.GONE
    }

    private fun onZoomSelectionClick() {
        if (spectrum.hasSelection) {
            if (spectrum.zoomToSelection()) {
                updateZoomSelectionButton()
                updateBandPowerAvailability()
                updateWaterfallGuides()
                showResetRangeHint(force = true)
            }
            return
        }
        val enable = !spectrum.isRangeSelectMode
        spectrum.setRangeSelectMode(enable)
        waterfallOverlay.rangeSelectMode = enable
        if (!enable) waterfallOverlay.setSelection(null)
        updateZoomSelectionButton()
        updateBandPowerAvailability()
        if (enable) {
            Toast.makeText(this, getString(R.string.hint_select_range), Toast.LENGTH_SHORT).show()
        }
    }

    /** Shows the "double-tap to reset" bubble once per start and after each selection zoom. */
    private fun showResetRangeHint(force: Boolean = false) {
        if (resetRangeHintShown && !force) return
        resetRangeHintShown = true
        Toast.makeText(this, R.string.hint_double_tap_reset_range, Toast.LENGTH_SHORT).show()
    }

    /** TODO UX-5: compact on-main-screen panel for common analysis parameters. */
    private fun quickParamsSession(): SlotSession = SlotSwitchPolicy.session(
        capturing = AnalysisSession.state == AnalysisSession.State.CAPTURING,
        recording = AnalysisSession.recording,
        replaying = AnalysisSession.state == AnalysisSession.State.REPLAYING,
    )

    private fun quickParamLabel(field: QuickParamField): String = getString(
        when (field) {
            QuickParamField.ANALYSIS_MODE -> R.string.pref_analysis_mode
            QuickParamField.FFT_SIZE -> R.string.pref_fft_size
            QuickParamField.WINDOW -> R.string.pref_window
        QuickParamField.CQT_BINS_PER_OCTAVE -> R.string.pref_cqt_bins_per_octave
        QuickParamField.INTERVAL -> R.string.pref_interval
        QuickParamField.WATERFALL_TIME -> R.string.pref_waterfall_time
        QuickParamField.FILTER -> R.string.pref_filter
        QuickParamField.KEEP_SCREEN_ON -> R.string.pref_keep_screen_on
        QuickParamField.CLEAR_MAX_HOLD -> R.string.quick_params_clear_max_hold
        QuickParamField.BASELINE -> R.string.baseline_title
        QuickParamField.PEAK_TRACKING -> R.string.quick_params_peak_tracking
        QuickParamField.PEAK_HARMONICS -> R.string.quick_params_peak_harmonics
        },
    )

    private fun quickParamValueLabel(field: QuickParamField): String = when (field) {
        QuickParamField.ANALYSIS_MODE -> UiLabels.analysisMode(this, config.analysisMode)
        QuickParamField.FFT_SIZE -> config.fftSize.toString()
        QuickParamField.WINDOW -> UiLabels.window(this, config.window)
        QuickParamField.CQT_BINS_PER_OCTAVE -> config.cqtBinsPerOctave.toString()
        QuickParamField.INTERVAL -> "${config.intervalMs} ms"
        QuickParamField.WATERFALL_TIME -> formatTimeSpan(config.waterfallTimeSeconds)
        QuickParamField.FILTER -> UiLabels.filter(this, config.filter)
        QuickParamField.KEEP_SCREEN_ON -> getString(
            if (config.keepScreenOn) R.string.quick_params_on else R.string.quick_params_off,
        )
        QuickParamField.PEAK_TRACKING -> getString(
            if (AppPrefs.peakTrackingEnabled(this)) R.string.quick_params_on else R.string.quick_params_off,
        )
        QuickParamField.PEAK_HARMONICS -> getString(
            if (AppPrefs.peakHarmonicsEnabled(this)) R.string.quick_params_on else R.string.quick_params_off,
        )
        QuickParamField.CLEAR_MAX_HOLD, QuickParamField.BASELINE -> ""
    }

    private fun quickParamsBlockMessage(block: QuickParamsBlock?): String = getString(
        when (block) {
            QuickParamsBlock.RECORDING -> R.string.quick_params_blocked_recording
            QuickParamsBlock.REPLAYING -> R.string.quick_params_blocked_replay
            null -> R.string.quick_params_hint
        },
    )

    private fun openQuickParamsDialog() {
        // Pre-build every possible row: refresh() below already hides the rows
        // that are unavailable for the current settings tier / analysis mode,
        // and only visibility is refreshed after an in-dialog mode switch, so
        // rows that were not built up front could never appear until reopening.
        val fields = QuickParams.prebuiltFields
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(2), dp(14), dp(2))
        }
        val hint = TextView(this).apply {
            text = getString(R.string.quick_params_hint)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, dp(2))
        }
        val status = TextView(this).apply {
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, dp(2))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(hint)
        content.addView(status)
        val dropdowns = LinkedHashMap<QuickParamField, TextView>()
        val rows = LinkedHashMap<QuickParamField, View>()
        var waterfallSlider: SeekBar? = null
        var waterfallValue: TextView? = null
        lateinit var refresh: () -> Unit
        refresh = {
            val availability = QuickParams.availability(quickParamsSession())
            status.text = if (availability.enabled) "" else quickParamsBlockMessage(availability.block)
            status.visibility = if (availability.enabled) View.GONE else View.VISIBLE
            // Analysis-mode changes can add or remove rows (FFT size, window,
            // bins per octave). Hide/show them immediately, matching Settings.
            val visible = QuickParams.visibleFields(
                AppPrefs.storedSettingsMode(this),
                config.analysisMode,
            ).toSet()
            rows.forEach { (field, row) ->
                row.visibility = if (field in visible) View.VISIBLE else View.GONE
            }
            dropdowns.forEach { (field, control) ->
                val label = quickParamLabel(field)
                val value = quickParamValueLabel(field)
                control.text = "$value ▾"
                control.isEnabled = availability.enabled
                control.alpha = if (availability.enabled) 1f else 0.5f
                control.isSelected = true
                control.contentDescription = if (availability.enabled) {
                    getString(R.string.quick_params_row_description, label, value)
                } else {
                    getString(
                        R.string.quick_params_row_description_unavailable,
                        label,
                        value,
                        quickParamsBlockMessage(availability.block),
                    )
                }
                control.accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.isSelected = true
                    }
                }
            }
            val slider = waterfallSlider
            if (slider != null) {
                val label = quickParamLabel(QuickParamField.WATERFALL_TIME)
                val value = quickParamValueLabel(QuickParamField.WATERFALL_TIME)
                slider.progress = TimeSpanControl.secondsToProgress(config.waterfallTimeSeconds)
                slider.isEnabled = availability.enabled
                slider.alpha = if (availability.enabled) 1f else 0.5f
                slider.contentDescription = if (availability.enabled) {
                    getString(R.string.quick_params_row_description, label, value)
                } else {
                    getString(
                        R.string.quick_params_row_description_unavailable,
                        label,
                        value,
                        quickParamsBlockMessage(availability.block),
                    )
                }
                waterfallValue?.text = value
            }
        }
        fields.forEach { field ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            rows[field] = row
            content.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            if (field == QuickParamField.CLEAR_MAX_HOLD || field == QuickParamField.BASELINE) {
                val action = TextView(this).apply {
                    text = quickParamLabel(field)
                    setTextColor(color(R.color.accent))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(36)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    background = UiStyle.controlBackground(this@MainActivity)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        if (field == QuickParamField.CLEAR_MAX_HOLD) {
                            spectrum.clearMaxHold()
                            Toast.makeText(this@MainActivity, R.string.quick_params_clear_max_hold_done, Toast.LENGTH_SHORT).show()
                        } else {
                            showBaselineDialog()
                        }
                    }
                }
                row.addView(
                    action,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(4) },
                )
                return@forEach
            }
            if (field == QuickParamField.KEEP_SCREEN_ON) {
                val toggle = android.widget.Switch(this).apply {
                    text = getString(R.string.pref_keep_screen_on)
                    textSize = 12f
                    setTextColor(color(R.color.text_primary))
                    minimumHeight = dp(36)
                    isChecked = config.keepScreenOn
                    setOnCheckedChangeListener { _, checked ->
                        if (checked != config.keepScreenOn) {
                            val updated = config.copy(keepScreenOn = checked)
                            applyQuickParams(updated, QuickParamField.KEEP_SCREEN_ON, quickParamValueLabel(QuickParamField.KEEP_SCREEN_ON))
                            refresh()
                        }
                    }
                }
                row.addView(
                    toggle,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(2) },
                )
                return@forEach
            }
            if (field == QuickParamField.PEAK_TRACKING || field == QuickParamField.PEAK_HARMONICS) {
                // UI-only observation aids stored in AppPrefs: they apply immediately,
                // never touch AnalysisConfig and are not blocked while recording/replaying.
                val isTracking = field == QuickParamField.PEAK_TRACKING
                val toggle = android.widget.Switch(this).apply {
                    text = quickParamLabel(field)
                    textSize = 12f
                    setTextColor(color(R.color.text_primary))
                    minimumHeight = dp(36)
                    isChecked = if (isTracking) {
                        AppPrefs.peakTrackingEnabled(this@MainActivity)
                    } else {
                        AppPrefs.peakHarmonicsEnabled(this@MainActivity)
                    }
                    setOnCheckedChangeListener { _, checked ->
                        if (isTracking) {
                            AppPrefs.storePeakTrackingEnabled(this@MainActivity, checked)
                        } else {
                            AppPrefs.storePeakHarmonicsEnabled(this@MainActivity, checked)
                        }
                        applyPeakTrackingUi()
                        refresh()
                    }
                }
                row.addView(
                    toggle,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(2) },
                )
                return@forEach
            }
            val label = TextView(this).apply {
                text = quickParamLabel(field)
                setTextColor(color(R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(6), 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(label)
            if (field == QuickParamField.WATERFALL_TIME) {
                val value = TextView(this).apply {
                    setTextColor(color(R.color.text_secondary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.MONOSPACE
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val slider = SeekBar(this).apply {
                    max = TimeSpanControl.SLIDER_STEPS
                    minimumHeight = dp(36)
                    setOnSeekBarChangeListener(
                        object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                                if (!fromUser) return
                                applyWaterfallTimeSeconds(TimeSpanControl.progressToSeconds(progress))
                                refresh()
                            }

                            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                        },
                    )
                }
                row.addView(
                    value,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                row.addView(
                    slider,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)),
                )
                waterfallValue = value
                waterfallSlider = slider
            } else {
                val control = TextView(this).apply {
                    setTextColor(color(R.color.text_primary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(36)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    background = UiStyle.controlBackground(this@MainActivity)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { openQuickParamsChoice(field, refresh) }
                }
                row.addView(
                    control,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(2) },
                )
                dropdowns[field] = control
            }
        }
        refresh()
        UiComponents.builder(this)
            .setTitle(R.string.quick_params_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun openQuickParamsChoice(field: QuickParamField, refresh: () -> Unit) {
        val availability = QuickParams.availability(quickParamsSession())
        if (!availability.enabled) {
            Toast.makeText(this, quickParamsBlockMessage(availability.block), Toast.LENGTH_SHORT).show()
            refresh()
            return
        }
        val current = config
        val options: List<String>
        val currentIndex: Int
        val updatedFor: (Int) -> AnalysisConfig
        when (field) {
            QuickParamField.ANALYSIS_MODE -> {
                val values = QuickParams.ANALYSIS_MODES
                options = values.map { UiLabels.analysisMode(this, it) }
                currentIndex = values.indexOf(current.analysisMode).coerceAtLeast(0)
                updatedFor = { index -> current.copy(analysisMode = values[index]) }
            }
            QuickParamField.FFT_SIZE -> {
                val values = QuickParams.FFT_SIZES
                options = values.map { it.toString() }
                currentIndex = values.indexOf(current.fftSize).coerceAtLeast(0)
                updatedFor = { index -> current.copy(fftSize = values[index]) }
            }
            QuickParamField.WINDOW -> {
                val values = QuickParams.WINDOWS
                options = values.map { UiLabels.window(this, it) }
                currentIndex = values.indexOf(current.window).coerceAtLeast(0)
                updatedFor = { index -> current.copy(window = values[index]) }
            }
            QuickParamField.CQT_BINS_PER_OCTAVE -> {
                val values = QuickParams.CQT_BPO_OPTIONS
                options = values.map { it.toString() }
                currentIndex = values.indexOf(current.cqtBinsPerOctave).coerceAtLeast(0)
                updatedFor = { index -> current.copy(cqtBinsPerOctave = values[index]) }
            }
            QuickParamField.INTERVAL -> {
                val values = QuickParams.INTERVALS_MS
                options = values.map { "$it ms" }
                currentIndex = values.indexOf(current.intervalMs).coerceAtLeast(0)
                updatedFor = { index -> current.copy(intervalMs = values[index]) }
            }
            QuickParamField.FILTER -> {
                val values = FilterPreset.entries
                options = values.map { UiLabels.filter(this, it) }
                currentIndex = values.indexOf(current.filter).coerceAtLeast(0)
                updatedFor = { index -> current.copy(filter = values[index]) }
            }
            QuickParamField.WATERFALL_TIME,
            QuickParamField.KEEP_SCREEN_ON,
            QuickParamField.CLEAR_MAX_HOLD,
            QuickParamField.BASELINE,
            QuickParamField.PEAK_TRACKING,
            QuickParamField.PEAK_HARMONICS -> return
        }
        UiComponents.builder(this)
            .setTitle(quickParamLabel(field))
            .setSingleChoiceItems(options.toTypedArray(), currentIndex) { dialog, which ->
                dialog.dismiss()
                applyQuickParams(updatedFor(which), field, options[which])
                refresh()
            }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun applyQuickParams(updated: AnalysisConfig, field: QuickParamField, valueLabel: String) {
        val before = config
        val decision = QuickParams.decide(quickParamsSession(), before, updated)
        when (decision.outcome) {
            QuickParamsOutcome.NO_CHANGE -> return
            QuickParamsOutcome.BLOCK_RECORDING, QuickParamsOutcome.BLOCK_REPLAY -> {
                val block = if (decision.outcome == QuickParamsOutcome.BLOCK_RECORDING) {
                    QuickParamsBlock.RECORDING
                } else {
                    QuickParamsBlock.REPLAYING
                }
                Toast.makeText(this, quickParamsBlockMessage(block), Toast.LENGTH_SHORT).show()
                return
            }
            QuickParamsOutcome.APPLY, QuickParamsOutcome.APPLY_AND_RESTART_MONITORING -> Unit
        }
        val retention = decision.retention
        config = updated
        AppPrefs.save(this, updated)
        appliedConfig = updated
        perfWarningDismissed = false
        clearPerformanceEvidence()
        if (retention.clampMaxFrequencyToLimit) {
            // The policy limit can grow when switching back to FFT (Nyquist is
            // above the legacy 24 kHz cap). applyConfig() only clamps the map,
            // so widen the visible range explicitly.
            viewMap = viewMap.copy(
                maxHz = SpectrumRangePolicy.maxHz(updated.analysisMode, updated.sampleRate),
            )
        }
        applyConfig()
        if (AnalysisSession.state == AnalysisSession.State.CAPTURING) {
            val recording = !updated.tunerMode && AnalysisSession.recording
            AnalysisSession.stopCapture()
            clearPendingDisplayFrames()
            resetPeakTracking()
            if (retention.clearWaterfallHistory) {
                switchWaterfallHistory(CaptureWaterfallPolicy.key(updated))
            } else {
                waterfall.continueRetainedHistory()
                captureHistoryKey = CaptureWaterfallPolicy.key(updated)
            }
            if (retention.resetAutoRangeRange) resetRangeOnNextFrame = true
            if (retention.resetAutoRangeStats) autoDbRange.resetStatsKeepingRange()
            CaptureService.start(this, recording)
            viewModel.syncSession()
        } else if (retention.resetAutoRangeStats) {
            autoDbRange.resetStatsKeepingRange()
        }
        updateRunState()
        Toast.makeText(
            this,
            getString(R.string.quick_params_applied, quickParamLabel(field), valueLabel),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun loudnessValue(loudness: LoudnessSnapshot?): String {
        if (loudness == null) return getString(R.string.footer_loudness_none)
        val level = when (config.loudnessMethod) {
            LoudnessMethod.LUFS -> getString(
                R.string.footer_loudness_lufs,
                formatDecimal(loudness.integratedLufs),
                formatDecimal(loudness.shortTermLufs),
                formatDecimal(loudness.momentaryLufs),
            )
            LoudnessMethod.RMS -> getString(
                R.string.footer_loudness_rms,
                formatDecimal(loudness.rmsIntegratedDb),
                formatDecimal(loudness.rmsShortTermDb),
                formatDecimal(loudness.rmsMomentaryDb),
            )
        }
        return "$level · " + getString(
            R.string.footer_loudness_true_peak,
            formatDecimal(loudness.truePeakDb),
        )
    }

    private fun weightingValue(weighting: WeightingStats?): String {
        if (weighting == null) {
            return getString(R.string.footer_weighting_none)
        }
        return getString(
            R.string.footer_weighting,
            config.weighting.name,
            formatDecimal(weighting.leqDb),
            formatNullableDecimal(weighting.l10Db),
            formatNullableDecimal(weighting.l50Db),
            formatNullableDecimal(weighting.l90Db),
            formatDecimal(weighting.crestDb),
            formatNullableDecimal(weighting.lraLikeDb),
        )
    }

    private fun formatNullableDecimal(value: Float?): String =
        if (value == null) "—" else formatDecimal(value)

    private fun formatDecimal(value: Float): String =
        if (value.isNaN()) "—" else String.format(Locale.getDefault(), "%.1f", value)

    private fun onLiveCheckClicked() {
        if (liveCheck != null) {
            invalidateLiveCheck(LiveCheckInvalidation.CANCELLED_BY_USER, notify = false)
            return
        }
        val state = viewModel.uiState.value
        if (state.sessionState != AnalysisSession.State.CAPTURING) {
            UiComponents.builder(this)
                .setTitle(R.string.live_check_title)
                .setMessage(R.string.live_check_need_live)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (config.tunerMode || blackoutActive) return
        if (config.recordOnly && state.isRecording) {
            UiComponents.builder(this)
                .setTitle(R.string.live_check_title)
                .setMessage(R.string.live_check_record_only)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        startLiveCheck(state)
    }

    private fun startLiveCheck(state: MainUiState) {
        if (liveCheck != null) return
        val check = LiveDisplayCheck(clockNs = SystemClock::elapsedRealtimeNanos)
        val settings = LiveCheckSettings.from(
            config = config,
            recording = state.isRecording,
            spectrumVisible = true,
        )
        val display = currentDisplay()
        liveCheckConfig = config
        liveCheckSessionId = AnalysisSession.sessionId
        liveCheckDisplayId = display?.displayId ?: Display.INVALID_DISPLAY
        liveCheckRefreshHz = displayRefreshRateHz(display)
        liveCheck = check
        AnalysisSession.setLiveCheck(check)
        registerLiveCheckDisplayListener()
        if (!check.start(settings)) {
            syncLiveCheckState()
        } else {
            updateLiveCheckUi()
            scheduleLiveCheckTimer(check)
        }
    }

    private fun onLiveSpectrumDrawn(sequence: Long) {
        val check = liveCheck ?: return
        if (sequence <= 0L) return
        if (AnalysisSession.sessionId != liveCheckSessionId ||
            AnalysisSession.state != AnalysisSession.State.CAPTURING ||
            (config.recordOnly && AnalysisSession.recording)
        ) {
            return
        }
        check.onDraw(sequence)
    }

    /**
     * SpectrumView reports every distinct drawn frame here. The ongoing
     * warning counts draws in the same window as producer/delivery counters,
     * and the live check still observes its own draw events.
     */
    private fun onSpectrumFrameDrawn(sequence: Long) {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        perfDrawTracker.onDraw(sequence, nowNs)
        onLiveSpectrumDrawn(sequence)
    }

    /** Starts a fresh check after cancelling any check already running. */
    private fun repeatLiveCheck() {
        if (liveCheck != null) {
            invalidateLiveCheck(LiveCheckInvalidation.CANCELLED_BY_USER, notify = false)
        }
        onLiveCheckClicked()
    }

    private fun updateLiveCheckUi() {
        if (!::liveCheckStatus.isInitialized) return
        val check = liveCheck
        if (check == null) {
            liveCheckStatus.text = ""
            liveCheckStatus.contentDescription = null
            liveCheckStatus.visibility = View.GONE
            return
        }
        val phaseText = when (check.phase) {
            LiveDisplayCheck.Phase.WAITING_FIRST_FRAME -> getString(R.string.live_check_waiting)
            LiveDisplayCheck.Phase.SETTLING -> getString(R.string.live_check_settling)
            LiveDisplayCheck.Phase.COLLECTING -> getString(R.string.live_check_collecting)
            else -> ""
        }
        if (phaseText.isEmpty()) {
            liveCheckStatus.text = ""
            liveCheckStatus.contentDescription = null
            liveCheckStatus.visibility = View.GONE
            return
        }
        val cancel = getString(R.string.live_check_cancel)
        liveCheckStatus.text = "$phaseText  ·  $cancel ✕"
        liveCheckStatus.setAccessibleLabelAndState(cancel, phaseText)
        liveCheckStatus.visibility = View.VISIBLE
    }

    private fun scheduleLiveCheckTimer(check: LiveDisplayCheck) {
        liveCheckHandler.removeCallbacks(liveCheckTick)
        val deadline = check.nextDeadlineNs() ?: return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val delayMs = ((deadline - nowNs) / 1_000_000L).coerceAtLeast(0L) + 1L
        liveCheckHandler.postDelayed(liveCheckTick, delayMs)
    }

    private fun tickLiveCheck() {
        if (liveCheck == null) return
        checkLiveCheckRefreshRate()
        if (liveCheck == null) return
        syncLiveCheckState()
    }

    private fun syncLiveCheckState(notify: Boolean = true) {
        val check = liveCheck ?: return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        check.tick(nowNs)
        when (check.phase) {
            LiveDisplayCheck.Phase.WAITING_FIRST_FRAME,
            LiveDisplayCheck.Phase.SETTLING,
            LiveDisplayCheck.Phase.COLLECTING,
            -> {
                updateLiveCheckUi()
                scheduleLiveCheckTimer(check)
            }
            LiveDisplayCheck.Phase.DONE -> {
                val outcome = check.outcome()
                val refreshHz = liveCheckRefreshHz
                val checkConfig = liveCheckConfig ?: config
                val displayId = liveCheckDisplayId
                stopLiveCheck()
                val completed = outcome as? LiveCheckOutcome.Completed
                if (completed != null) {
                    showLiveCheckResult(completed.result, refreshHz, checkConfig, displayId)
                }
            }
            LiveDisplayCheck.Phase.INVALID -> {
                val outcome = check.outcome() as? LiveCheckOutcome.Invalidated
                stopLiveCheck()
                liveTrialTracker.onInterrupted()
                when (val reason = outcome?.reason) {
                    LiveCheckInvalidation.NO_FIRST_FRAME -> showLiveCheckIncomplete()
                    null -> Unit
                    else -> if (notify) notifyLiveCheckCancelled(reason)
                }
            }
            LiveDisplayCheck.Phase.IDLE -> Unit
        }
    }

    private fun stopLiveCheck() {
        liveCheckHandler.removeCallbacks(liveCheckTick)
        if (liveCheckDisplayRegistered) {
            getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(liveCheckDisplayListener)
            liveCheckDisplayRegistered = false
        }
        AnalysisSession.setLiveCheck(null)
        liveCheck = null
        liveCheckConfig = null
        liveCheckSessionId = 0L
        liveCheckDisplayId = Display.INVALID_DISPLAY
        liveCheckRefreshHz = 0f
        updateLiveCheckUi()
    }

    private fun invalidateLiveCheck(reason: LiveCheckInvalidation, notify: Boolean) {
        val check = liveCheck ?: return
        check.invalidate(reason)
        stopLiveCheck()
        liveTrialTracker.onInterrupted()
        if (notify) notifyLiveCheckCancelled(reason)
    }

    private fun notifyLiveCheckCancelled(reason: LiveCheckInvalidation) {
        val message = when (reason) {
            LiveCheckInvalidation.SESSION_CHANGED -> R.string.live_check_cancelled_session
            LiveCheckInvalidation.SETTINGS_CHANGED -> R.string.live_check_cancelled_settings
            LiveCheckInvalidation.REFRESH_RATE_CHANGED -> R.string.live_check_cancelled_refresh
            LiveCheckInvalidation.DISPLAY_HIDDEN -> R.string.live_check_cancelled_hidden
            else -> return
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun onTriggerPreviewClicked() {
        if (triggerPreview != null) {
            invalidateTriggerPreview(TriggerPreviewInvalidation.CANCELLED_BY_USER, notify = false)
            return
        }
        val state = viewModel.uiState.value
        if (state.sessionState != AnalysisSession.State.CAPTURING) {
            UiComponents.builder(this)
                .setTitle(R.string.trigger_preview_title)
                .setMessage(R.string.trigger_preview_need_live)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (state.isRecording || AnalysisSession.recording) {
            UiComponents.builder(this)
                .setTitle(R.string.trigger_preview_title)
                .setMessage(R.string.trigger_preview_recording)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (config.tunerMode || blackoutActive) {
            UiComponents.builder(this)
                .setTitle(R.string.trigger_preview_title)
                .setMessage(R.string.trigger_preview_tuner)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        startTriggerPreview()
    }

    private fun startTriggerPreview() {
        if (triggerPreview != null) return
        val preview = TriggerPreview(TriggerPreviewSettings.from(config))
        if (!preview.start()) {
            UiComponents.builder(this)
                .setTitle(R.string.trigger_preview_title)
                .setMessage(R.string.trigger_preview_invalid)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        triggerPreviewConfig = config
        triggerPreviewSessionId = AnalysisSession.sessionId
        triggerPreview = preview
        AnalysisSession.setTriggerPreview(preview)
        updateTriggerPreviewUi()
        scheduleTriggerPreviewTick()
    }

    private fun updateTriggerPreviewUi() {
        if (!::triggerPreviewOverlay.isInitialized) return
        val preview = triggerPreview
        val state = viewModel.uiState.value
        val configured = config.triggeredRecording && config.saveCapture &&
            !config.tunerMode && !blackoutActive &&
            AnalysisSession.state == AnalysisSession.State.CAPTURING &&
            !state.isRecording && !AnalysisSession.recording
        triggerPreviewOverlay.visibility =
            if (preview != null || configured) View.VISIBLE else View.GONE
        if (preview == null) {
            triggerPreviewButton.text = getString(R.string.trigger_preview_start)
            triggerPreviewButton.contentDescription = getString(R.string.trigger_preview_start)
            triggerPreviewStatus.text = ""
            triggerPreviewStatus.visibility = View.GONE
            return
        }
        triggerPreviewButton.text = getString(R.string.trigger_preview_cancel)
        triggerPreviewButton.contentDescription = getString(R.string.trigger_preview_cancel)
        val progress = preview.progress()
        triggerPreviewStatus.text = getString(
            R.string.trigger_preview_progress,
            progress.hopsObserved,
            progress.maxHops,
        )
        triggerPreviewStatus.visibility = View.VISIBLE
    }

    private fun scheduleTriggerPreviewTick() {
        triggerPreviewHandler.removeCallbacks(triggerPreviewTick)
        triggerPreviewHandler.postDelayed(triggerPreviewTick, 200L)
    }

    private fun tickTriggerPreview() {
        val preview = triggerPreview ?: return
        if (checkTriggerPreviewInvalidation()) return
        when (preview.phase) {
            TriggerPreview.Phase.RUNNING -> {
                updateTriggerPreviewUi()
                scheduleTriggerPreviewTick()
            }
            TriggerPreview.Phase.DONE -> {
                val outcome = preview.outcome()
                stopTriggerPreview()
                val completed = outcome as? TriggerPreviewOutcome.Completed
                if (completed != null) showTriggerPreviewResult(completed.result)
            }
            TriggerPreview.Phase.INVALID -> {
                val outcome = preview.outcome() as? TriggerPreviewOutcome.Invalidated
                stopTriggerPreview()
                when (outcome?.reason) {
                    null, TriggerPreviewInvalidation.CANCELLED_BY_USER -> Unit
                    TriggerPreviewInvalidation.INVALID_CONFIG ->
                        Toast.makeText(this, R.string.trigger_preview_invalid, Toast.LENGTH_LONG).show()
                    else -> notifyTriggerPreviewCancelled(outcome.reason)
                }
            }
            TriggerPreview.Phase.IDLE -> Unit
        }
    }

    private fun checkTriggerPreviewInvalidation(): Boolean {
        if (triggerPreview == null) return false
        val reason = when {
            AnalysisSession.sessionId != triggerPreviewSessionId ||
                AnalysisSession.state != AnalysisSession.State.CAPTURING ->
                TriggerPreviewInvalidation.SESSION_CHANGED
            config.tunerMode -> TriggerPreviewInvalidation.TUNER_MODE
            triggerPreviewConfig != null && triggerPreviewConfig != config ->
                TriggerPreviewInvalidation.SETTINGS_CHANGED
            viewModel.uiState.value.isRecording || AnalysisSession.recording ->
                TriggerPreviewInvalidation.RECORDING_STARTED
            else -> null
        }
        if (reason == null) return false
        invalidateTriggerPreview(reason, notify = true)
        return true
    }

    private fun stopTriggerPreview() {
        triggerPreviewHandler.removeCallbacks(triggerPreviewTick)
        AnalysisSession.setTriggerPreview(null)
        triggerPreview = null
        triggerPreviewConfig = null
        triggerPreviewSessionId = 0L
        updateTriggerPreviewUi()
    }

    private fun invalidateTriggerPreview(
        reason: TriggerPreviewInvalidation,
        notify: Boolean,
    ) {
        val preview = triggerPreview ?: return
        preview.invalidate(reason)
        stopTriggerPreview()
        if (notify) notifyTriggerPreviewCancelled(reason)
    }

    private fun notifyTriggerPreviewCancelled(reason: TriggerPreviewInvalidation) {
        val message = when (reason) {
            TriggerPreviewInvalidation.SESSION_CHANGED -> R.string.trigger_preview_cancelled_session
            TriggerPreviewInvalidation.SETTINGS_CHANGED ->
                R.string.trigger_preview_cancelled_settings
            TriggerPreviewInvalidation.RECORDING_STARTED ->
                R.string.trigger_preview_cancelled_recording
            TriggerPreviewInvalidation.BACKGROUNDED ->
                R.string.trigger_preview_cancelled_background
            TriggerPreviewInvalidation.TUNER_MODE -> R.string.trigger_preview_cancelled_tuner
            else -> return
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun showTriggerPreviewResult(result: TriggerPreviewResult) {
        val text = TextView(this).apply {
            text = formatTriggerPreviewResult(result)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val scroll = ScrollView(this).apply { addView(text) }
        UiComponents.builder(this)
            .setTitle(R.string.trigger_preview_title)
            .setView(scroll)
            .setPositiveButton(R.string.perf_action_repeat) { _, _ -> onTriggerPreviewClicked() }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun formatTriggerPreviewResult(result: TriggerPreviewResult): String {
        val s = result.settings
        val sb = StringBuilder()
        sb.append(
            getString(
                R.string.trigger_preview_line_config,
                formatDecimal(s.thresholdDbfs),
                s.preRollSeconds,
                s.postRollSeconds,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.trigger_preview_line_hops,
                result.hopsObserved,
                result.maxHops,
                result.effectiveHopMs,
                s.hopSamples,
                s.sampleRate,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.trigger_preview_line_crossed,
                formatDecimal(s.thresholdDbfs),
                result.crossedHops,
                result.hopsObserved,
                result.fractionAtOrAbove * 100.0,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.trigger_preview_line_any,
                getString(
                    if (result.thresholdCrossed) {
                        R.string.trigger_preview_yes
                    } else {
                        R.string.trigger_preview_no
                    },
                ),
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.trigger_preview_line_background,
                result.belowThresholdHops,
                formatDbfs(result.backgroundMinDbfs),
                formatDbfs(result.backgroundMaxDbfs),
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.trigger_preview_line_overall,
                result.hopsObserved,
                formatDbfs(result.overallMinDbfs),
                formatDbfs(result.overallMaxDbfs),
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.trigger_preview_line_gate,
                result.hypotheticalSegments,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.trigger_preview_line_hypothetical,
                result.hypotheticalAudioSeconds,
                result.hypotheticalSamples,
            ),
        ).append('\n')
        if (result.overlapNote) {
            sb.append('\n').append(getString(R.string.trigger_preview_note_overlap)).append('\n')
        }
        sb.append('\n').append(getString(R.string.trigger_preview_footer))
        return sb.toString()
    }

    private fun formatDbfs(value: Float?): String = when {
        value == null || value.isNaN() -> "—"
        value == Float.NEGATIVE_INFINITY -> "−∞"
        value == Float.POSITIVE_INFINITY -> "+∞"
        else -> formatDecimal(value)
    }

    private fun showLiveCheckIncomplete() {
        UiComponents.builder(this)
            .setTitle(R.string.live_check_incomplete_title)
            .setMessage(
                buildString {
                    append(
                        getString(
                            R.string.live_check_no_frame,
                            LiveDisplayCheck.FIRST_FRAME_TIMEOUT_SECONDS,
                        ),
                    )
                    append("\n\n")
                    append(getString(R.string.perf_action_label)).append(": ")
                    append(getString(R.string.perf_action_incomplete)).append('\n')
                    append(getString(R.string.perf_tradeoff_label)).append(": ")
                    append(getString(R.string.perf_tradeoff_incomplete))
                },
            )
            .setPositiveButton(R.string.perf_action_repeat) { _, _ -> repeatLiveCheck() }
            .setNegativeButton(R.string.perf_action_review_setting) { _, _ -> openSettings() }
            .setNeutralButton(R.string.action_close, null)
            .show()
    }

    private fun showLiveCheckResult(
        result: LiveCheckResult,
        refreshHz: Float,
        checkConfig: AnalysisConfig,
        displayId: Int,
    ) {
        val snapshot = TrialSnapshot(result, checkConfig, displayId, refreshHz)
        when (val outcome = liveTrialTracker.record(snapshot)) {
            is PairedTrialOutcome.Compared -> showPairedTrialResult(outcome)
            is PairedTrialOutcome.Independent -> {
                val decision = snapshot.decision
                val text = TextView(this).apply {
                    text = formatLiveCheckResult(
                        result,
                        refreshHz,
                        decision,
                        notComparedText(outcome.reason),
                    )
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextIsSelectable(true)
                    setPadding(dp(20), dp(12), dp(20), dp(12))
                }
                val scroll = ScrollView(this).apply { addView(text) }
                val builder = UiComponents.builder(this)
                    .setTitle(R.string.live_check_title)
                    .setView(scroll)
                withResultButtons(builder, decision).show()
            }
        }
    }

    private fun withResultButtons(
        builder: AlertDialog.Builder,
        decision: PerformanceDecision,
    ): AlertDialog.Builder {
        when (decision.action) {
            RecommendedAction.REVIEW_SETTING -> builder
                .setPositiveButton(R.string.perf_action_review_setting) { _, _ -> openSettings() }
                .setNegativeButton(R.string.perf_action_repeat) { _, _ -> repeatLiveCheck() }
                .setNeutralButton(R.string.action_close, null)
            RecommendedAction.REPEAT -> builder
                .setPositiveButton(R.string.perf_action_repeat) { _, _ -> repeatLiveCheck() }
                .setNegativeButton(R.string.perf_action_review_setting) { _, _ -> openSettings() }
                .setNeutralButton(R.string.action_close, null)
            RecommendedAction.KEEP_SETTINGS -> builder
                .setPositiveButton(R.string.perf_action_keep_settings, null)
                .setNegativeButton(R.string.perf_action_review_setting) { _, _ -> openSettings() }
                .setNeutralButton(R.string.perf_action_repeat) { _, _ -> repeatLiveCheck() }
        }
        return builder
    }

    private fun notComparedText(reason: TrialNotCompared): String = when (reason) {
        TrialNotCompared.NO_PREVIOUS -> getString(R.string.live_trial_reason_no_previous)
        TrialNotCompared.PREVIOUS_INTERRUPTED -> getString(R.string.live_trial_reason_interrupted)
        TrialNotCompared.NO_OPTION_CHANGED -> getString(R.string.live_trial_reason_no_change)
        TrialNotCompared.MULTIPLE_OPTIONS_CHANGED -> getString(R.string.live_trial_reason_multiple)
        TrialNotCompared.CONDITIONS_CHANGED -> getString(R.string.live_trial_reason_conditions)
    }

    private fun showPairedTrialResult(comparison: PairedTrialOutcome.Compared) {
        val text = TextView(this).apply {
            text = formatPairedTrial(comparison)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                text,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            val restore = toolButton(R.string.live_trial_restore, accent = true) {
                dialogRef[0]?.dismiss()
                confirmRestore(comparison)
            }
            restore.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(20)
                topMargin = dp(4)
                bottomMargin = dp(12)
            }
            addView(restore)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        val builder = UiComponents.builder(this)
            .setTitle(R.string.live_trial_title)
            .setView(scroll)
        withResultButtons(builder, comparison.after.decision)
        val dialog = builder.create()
        dialogRef[0] = dialog
        dialog.show()
    }

    private fun formatPairedTrial(comparison: PairedTrialOutcome.Compared): String {
        val change = comparison.change
        val beforeResult = comparison.before.result
        val afterResult = comparison.after.result
        val beforeSettings = beforeResult.settings
        val afterSettings = afterResult.settings
        val beforeBinHz = beforeSettings.sampleRate.toDouble() / beforeSettings.fftSize.coerceAtLeast(1)
        val afterBinHz = afterSettings.sampleRate.toDouble() / afterSettings.fftSize.coerceAtLeast(1)
        val sb = StringBuilder()
        sb.append(
            getString(
                R.string.live_trial_compared,
                changeLabel(change),
                optionValue(change, previous = true),
                optionValue(change, previous = false),
            ),
        ).append('\n')
        if (comparison.resolutionChanged) {
            sb.append(
                getString(
                    R.string.live_trial_change_resolution,
                    beforeSettings.fftSize,
                    beforeBinHz,
                    afterSettings.fftSize,
                    afterBinHz,
                ),
            )
        } else {
            sb.append(
                getString(
                    R.string.live_trial_change_resolution_unchanged,
                    beforeSettings.fftSize,
                    beforeBinHz,
                ),
            )
        }
        sb.append('\n')
        if (comparison.cadenceChanged) {
            sb.append(
                getString(
                    R.string.live_trial_change_cadence,
                    beforeSettings.hopSamples,
                    beforeResult.effectiveIntervalNs / 1_000_000.0,
                    afterSettings.hopSamples,
                    afterResult.effectiveIntervalNs / 1_000_000.0,
                ),
            )
        } else {
            sb.append(
                getString(
                    R.string.live_trial_change_cadence_unchanged,
                    beforeSettings.hopSamples,
                    beforeResult.effectiveIntervalNs / 1_000_000.0,
                ),
            )
        }
        sb.append('\n')
        val refreshHz = comparison.after.refreshHz
        if (refreshHz > 0f) {
            sb.append(getString(R.string.live_check_line_refresh, refreshHz))
        } else {
            sb.append(getString(R.string.live_check_line_refresh_unknown))
        }
        sb.append('\n')
        appendTrialBlock(
            sb,
            getString(
                R.string.live_trial_before,
                changeLabel(change) + ": " + optionValue(change, previous = true),
            ),
            comparison.before,
        )
        appendTrialBlock(
            sb,
            getString(
                R.string.live_trial_after,
                changeLabel(change) + ": " + optionValue(change, previous = false),
            ),
            comparison.after,
        )
        sb.append('\n').append(getString(R.string.live_check_unmeasured_title)).append('\n')
        sb.append(getString(R.string.live_check_unmeasured_other)).append('\n')
        sb.append('\n').append(getString(R.string.live_check_footer)).append('\n')
        return sb.toString()
    }

    private fun appendTrialBlock(sb: StringBuilder, heading: String, snapshot: TrialSnapshot) {
        val result = snapshot.result
        val settings = result.settings
        val decision = snapshot.decision
        sb.append('\n').append(heading).append('\n')
        sb.append(getString(R.string.perf_action_label)).append(": ")
        sb.append(formatPerformanceAction(decision)).append('\n')
        sb.append(getString(R.string.perf_tradeoff_label)).append(": ")
        sb.append(formatPerformanceTradeOff(decision)).append('\n')
        appendPerformanceReason(
            sb,
            decision,
            result.toActionEvidence(
                displayHz = snapshot.refreshHz.takeIf { it.isFinite() && it > 0f },
                appDrawCapHz = null,
                activeLayers = visualLayersOf(snapshot.config),
            ),
        )
        sb.append(
            getString(
                R.string.live_check_line_timing,
                result.effectiveIntervalNs / 1_000_000.0,
                result.targetUpdatesPerSecond,
                settings.hopSamples,
                settings.sampleRate,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_worker,
                result.hopsCompleted,
                result.hopsPerSecond,
                result.spectraProduced,
                result.producedPerSecond,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_delivered,
                result.deliveries,
                result.deliveredPerSecond,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_drawn,
                result.distinctDraws,
                result.drawnPerSecond,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_gaps,
                result.longestDeliveryGapNs / 1_000_000.0,
                result.longestDrawGapNs / 1_000_000.0,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_processing,
                result.processP95Ns / 1_000_000.0,
                result.overrunCount,
                result.hopsCompleted,
                result.overrunFraction * 100.0,
                result.maxConsecutiveOverruns,
            ),
        ).append('\n')
        val writeP95 = result.writeP95Ns
        val writeMax = result.writeMaxNs
        if (settings.recording && writeP95 != null && writeMax != null) {
            sb.append(
                getString(
                    R.string.live_check_line_writes,
                    writeP95 / 1_000_000.0,
                    writeMax / 1_000_000.0,
                ),
            ).append('\n')
        } else {
            sb.append(getString(R.string.live_check_note_no_recording)).append('\n')
        }
    }

    private fun changeLabel(change: TrialChange): String = when (change) {
        is TrialChange.IntervalMs -> getString(R.string.pref_interval)
        is TrialChange.FftSize -> getString(R.string.pref_fft_size)
        is TrialChange.Layer -> when (change.layer) {
            VisualLayer.SCOPE -> getString(R.string.pref_show_scope)
            VisualLayer.MAX_HOLD -> getString(R.string.pref_max_hold)
            VisualLayer.LOUDNESS -> getString(R.string.pref_show_loudness)
            VisualLayer.HARMONICS -> getString(R.string.pref_show_harmonics)
            VisualLayer.PEAKS -> getString(R.string.pref_show_peaks)
        }
    }

    private fun optionValue(change: TrialChange, previous: Boolean): String = when (change) {
        is TrialChange.IntervalMs -> getString(
            R.string.live_trial_value_ms,
            if (previous) change.before else change.after,
        )
        is TrialChange.FftSize -> getString(
            R.string.live_trial_value_samples,
            if (previous) change.before else change.after,
        )
        is TrialChange.Layer -> getString(
            if (if (previous) change.before else change.after) {
                R.string.live_trial_value_on
            } else {
                R.string.live_trial_value_off
            },
        )
    }

    private fun confirmRestore(comparison: PairedTrialOutcome.Compared) {
        val change = comparison.change
        UiComponents.builder(this)
            .setTitle(R.string.live_trial_restore_title)
            .setMessage(
                getString(
                    R.string.live_trial_restore_message,
                    changeLabel(change),
                    optionValue(change, previous = false),
                    optionValue(change, previous = true),
                ),
            )
            .setPositiveButton(R.string.live_trial_restore_confirm) { _, _ ->
                restorePreviousValue(change)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun restorePreviousValue(change: TrialChange) {
        val oldConfig = config
        val restored = change.restore(oldConfig)
        val label = changeLabel(change)
        val value = optionValue(change, previous = true)
        if (restored != oldConfig) {
            config = restored
            AppPrefs.save(this, restored)
            appliedConfig = restored
            clearPerformanceEvidence()
            applyConfig()
            if (oldConfig.requiresRestart(restored) &&
                AnalysisSession.state == AnalysisSession.State.CAPTURING
            ) {
                val recording = !restored.tunerMode && AnalysisSession.recording
                AnalysisSession.stopCapture()
                resetRangeOnNextFrame = true
                clearPendingDisplayFrames()
                resetPeakTracking()
                switchWaterfallHistory(CaptureWaterfallPolicy.key(restored))
                CaptureService.start(this, recording)
                viewModel.syncSession()
            }
            updateRunState()
        }
        Toast.makeText(
            this,
            getString(R.string.live_trial_restored, label, value),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun formatLiveCheckResult(
        result: LiveCheckResult,
        refreshHz: Float,
        decision: PerformanceDecision,
        note: String? = null,
    ): String {
        val settings = result.settings
        val mode = getString(
            if (settings.recording) {
                R.string.live_check_mode_recording
            } else {
                R.string.live_check_mode_monitor
            },
        )
        val input = if (settings.useTestSignal) {
            getString(R.string.source_test_signal)
        } else {
            AppPrefs.sourceLabel(this, settings.source)
        }
        val sb = StringBuilder()
        if (note != null) {
            sb.append(getString(R.string.live_trial_not_compared, note)).append("\n\n")
        }
        sb.append(getString(R.string.perf_action_label)).append(": ")
        sb.append(formatPerformanceAction(decision)).append('\n')
        sb.append(getString(R.string.perf_tradeoff_label)).append(": ")
        sb.append(formatPerformanceTradeOff(decision)).append('\n')
        appendPerformanceReason(
            sb,
            decision,
            result.toActionEvidence(
                displayHz = refreshHz.takeIf { it.isFinite() && it > 0f },
                appDrawCapHz = null,
                activeLayers = emptyList(),
            ),
        )
        sb.append('\n').append(getString(R.string.perf_details_label)).append('\n')
        sb.append(getString(R.string.live_check_line_session, mode, input)).append('\n')
        if (refreshHz > 0f) {
            sb.append(getString(R.string.live_check_line_refresh, refreshHz)).append('\n')
        } else {
            sb.append(getString(R.string.live_check_line_refresh_unknown)).append('\n')
        }
        sb.append(
            getString(
                R.string.live_check_line_timing,
                result.effectiveIntervalNs / 1_000_000.0,
                result.targetUpdatesPerSecond,
                settings.hopSamples,
                settings.sampleRate,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_worker,
                result.hopsCompleted,
                result.hopsPerSecond,
                result.spectraProduced,
                result.producedPerSecond,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_delivered,
                result.deliveries,
                result.deliveredPerSecond,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_drawn,
                result.distinctDraws,
                result.drawnPerSecond,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_gaps,
                result.longestDeliveryGapNs / 1_000_000.0,
                result.longestDrawGapNs / 1_000_000.0,
            ),
        ).append('\n')
        sb.append(
            getString(
                R.string.live_check_line_processing,
                result.processP95Ns / 1_000_000.0,
                result.overrunCount,
                result.hopsCompleted,
                result.overrunFraction * 100.0,
                result.maxConsecutiveOverruns,
            ),
        ).append('\n')
        sb.append(
            getString(
                if (settings.useTestSignal) {
                    R.string.live_check_line_acquisition_test
                } else {
                    R.string.live_check_line_acquisition_mic
                },
                result.acquisitionP95Ns / 1_000_000.0,
            ),
        ).append('\n')
        val writeP95 = result.writeP95Ns
        val writeMax = result.writeMaxNs
        if (settings.recording && writeP95 != null && writeMax != null) {
            sb.append(
                getString(
                    R.string.live_check_line_writes,
                    writeP95 / 1_000_000.0,
                    writeMax / 1_000_000.0,
                ),
            ).append('\n')
        } else {
            sb.append(getString(R.string.live_check_note_no_recording)).append('\n')
        }
        if (result.samplesTruncated) {
            sb.append(
                getString(R.string.live_check_note_truncated, LiveDisplayCheck.HOP_SAMPLE_CAPACITY),
            ).append('\n')
        }
        sb.append('\n').append(getString(R.string.live_check_unmeasured_title)).append('\n')
        sb.append(getString(R.string.live_check_unmeasured_presentation)).append('\n')
        sb.append(getString(R.string.live_check_unmeasured_waterfall)).append('\n')
        sb.append(getString(R.string.live_check_unmeasured_other)).append('\n')
        sb.append('\n').append(getString(R.string.live_check_footer)).append('\n')
        return sb.toString()
    }

    private fun checkLiveCheckRefreshRate() {
        val check = liveCheck ?: return
        if (!check.isRunning()) return
        val display = currentDisplay()
        val displayId = display?.displayId ?: Display.INVALID_DISPLAY
        val rate = displayRefreshRateHz(display)
        if (displayId != liveCheckDisplayId) {
            invalidateLiveCheck(LiveCheckInvalidation.REFRESH_RATE_CHANGED, notify = true)
            return
        }
        if (rate > 0f) {
            if (liveCheckRefreshHz > 0f && abs(rate - liveCheckRefreshHz) > 0.05f) {
                invalidateLiveCheck(LiveCheckInvalidation.REFRESH_RATE_CHANGED, notify = true)
            } else if (liveCheckRefreshHz <= 0f) {
                liveCheckRefreshHz = rate
            }
        }
    }

    private fun registerLiveCheckDisplayListener() {
        if (liveCheckDisplayRegistered) return
        val manager = getSystemService(DisplayManager::class.java) ?: return
        manager.registerDisplayListener(liveCheckDisplayListener, liveCheckHandler)
        liveCheckDisplayRegistered = true
    }

    private fun currentDisplay(): Display? =
        getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)

    @Suppress("DEPRECATION")
    private fun displayRefreshRateHz(display: Display?): Float {
        if (display == null) return 0f
        return runCatching { display.refreshRate }.getOrDefault(0f)
    }

    companion object {
        private const val REQ_PERMISSIONS = 100
        private const val REQ_FILES = 101
        private const val REQ_SETTINGS = 102
        private const val REQ_EXPORT_CURVES = 103
        private const val RECORD_TICK_MS = 250L
        private const val REPLAY_TICK_MS = 200L
        private const val TITLE_MIN_SP = 12
        private const val TITLE_MAX_SP = 18
        private const val KEY_STATS_COLLAPSED = "stats_window_collapsed"
        private const val KEY_PENDING_CURVE_CSV = "pending_curve_csv"
        /** Share of the screen height the tools list may use before it scrolls. */
        private const val TOOLS_DIALOG_SCROLL_FRACTION = 0.6f
    }
}

/**
 * Caps the floating statistics rows so the overlay never covers the whole
 * waterfall: the rows scroll internally once they reach the smaller of a
 * height cap and a share of the available host height.
 */
private class MaxHeightScrollView(context: Context) : ScrollView(context) {
    private val density = resources.displayMetrics.density
    /** User-dragged maximum height in pixels; 0 keeps the adaptive cap. */
    var customHeightPx = 0
    /** Asked on every measure so the cap follows a narrow/freeform host resize. */
    var narrowHostProvider: (() -> Boolean)? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Activity resources keep the launch orientation when the rotation is
        // handled in place, so use the display rotation instead of the stale
        // resources.configuration.orientation.
        val rotation = display?.rotation
        val landscape = if (rotation != null) {
            rotation == android.view.Surface.ROTATION_90 ||
                rotation == android.view.Surface.ROTATION_270
        } else {
            resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val available = MeasureSpec.getSize(heightMeasureSpec)
        val cap = if (customHeightPx > 0) {
            customHeightPx
        } else {
            MonitorOverlay.maxScrollHeightPx(
                availableHeightPx = available,
                density = density,
                landscape = landscape,
                narrowHost = narrowHostProvider?.invoke() == true,
            )
        }
        val limited = if (mode == MeasureSpec.UNSPECIFIED) cap else minOf(cap, available)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limited, MeasureSpec.AT_MOST))
    }
}
