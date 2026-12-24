package dev.spectralog.app

import dev.spectralog.R

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.ScopeMath
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.ThirdOctave
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : Activity(), AnalysisSession.Listener {
    private lateinit var spectrum: SpectrumView
    private lateinit var scope: ScopeView
    private lateinit var divider: View
    private lateinit var waterfallHolder: FrameLayout
    private lateinit var waterfallView: View
    private lateinit var waterfall: WaterfallSink
    private lateinit var waterfallOverlay: WaterfallGestureOverlay
    private lateinit var waterfallTimeLabel: TextView
    private lateinit var statusText: TextView
    private lateinit var perfWarning: TextView
    private lateinit var blackoutButton: Button
    private lateinit var blackoutOverlay: View
    private lateinit var rootContainer: FrameLayout
    private lateinit var rootView: LinearLayout
    private lateinit var startButton: Button
    private lateinit var settingsButton: Button
    private lateinit var filesButton: Button
    private lateinit var scopeControls: LinearLayout
    private lateinit var scopeSettingsButton: Button
    private lateinit var scopeHoldButton: Button
    private lateinit var scopeCursorButton: Button
    private var config = AnalysisConfig()
    private var appliedConfig: AnalysisConfig? = null
    private var viewMap = DisplayMap()
    private var inspectFrequency = 1000f
    private var inspectDb = Float.NaN
    private var lastLevel: LevelSnapshot? = null
    private var lastLoudness: LoudnessSnapshot? = null
    private var lastPerformance: AnalysisSession.PerformanceSnapshot? = null
    private var blackoutActive = false
    private var savedStatusBarColor = 0
    private var savedNavigationBarColor = 0
    private var savedScreenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var lastFooterUpdate = 0L
    private var resetRangeOnNextFrame = true
    private var timeGestureActive = false
    private var pendingTimeSpanSeconds = 30f
    private var backCallback: Any? = null
    private var recordingUi = false
    private var pendingRecording = false
    private var autoPermissionRequested = false
    private var permissionRequestInFlight = false
    private var resumeMonitorAfterReplay = false
    private var gestureGuideShowing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = AppPrefs.load(this)
        ReplayCache.trim(this, config.cacheFileLimit, cleanupTemps = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback {
                if (blackoutActive) exitBlackout() else finish()
            }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }
        buildUi()
        appliedConfig = config
        applyConfig()
        updateRunState()
        updateFooter()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
        }
        rootView = root

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        toolbar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        settingsButton = toolButton(R.string.action_settings) {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        }
        filesButton = toolButton(R.string.action_files) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(this@MainActivity, FilesActivity::class.java), REQ_FILES)
        }
        startButton = toolButton(R.string.action_start, accent = true) { toggleRun() }
        toolbar.addView(settingsButton)
        toolbar.addView(filesButton)
        toolbar.addView(startButton)
        root.addView(toolbar)

        val limit = minOf(24000f, config.sampleRate / 2f)
        spectrum = SpectrumView(this).apply {
            maxHzLimit = limit
        }
        val spectrumLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            (1f - config.waterfallFraction).coerceAtLeast(0.3f) * 1000f,
        )
        root.addView(spectrum, spectrumLp)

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

        divider = FrameLayout(this).apply {
            contentDescription = getString(R.string.divider_gesture)
            isClickable = true
            setBackgroundColor(color(R.color.divider))
        }
        val handle = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(color(R.color.accent))
            }
        }
        (divider as FrameLayout).addView(
            handle,
            FrameLayout.LayoutParams(dp(44), dp(4), Gravity.CENTER),
        )
        root.addView(
            divider,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)),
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
        waterfallTimeLabel = TextView(this).apply {
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(6), dp(3), dp(6), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(color(R.color.panel))
            }
        }
        waterfallHolder.addView(
            waterfallTimeLabel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply { marginStart = dp(6); bottomMargin = dp(6) },
        )

        statusText = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(6), dp(10), dp(8))
            maxLines = 5
            text = getString(R.string.hint_gestures)
        }
        root.addView(statusText)
        perfWarning = TextView(this).apply {
            setTextColor(color(R.color.peak))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), 0, dp(10), dp(6))
            visibility = View.GONE
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }
        root.addView(perfWarning)
        blackoutButton = Button(this).apply {
            text = getString(R.string.action_black_screen)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            visibility = View.GONE
            setOnClickListener { enterBlackout() }
        }
        root.addView(
            blackoutButton,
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
        viewMap = DisplayMap(
            logScale = config.logScale,
            minHz = 20f,
            maxHz = minOf(24000f, config.sampleRate / 2f),
            topDb = 0f,
            bottomDb = -120f,
        )
        spectrum.onMapChanged = { newMap ->
            viewMap = newMap
            waterfall.setDisplayMap(newMap)
        }
        spectrum.onInspect = { freq, db ->
            inspectFrequency = freq
            inspectDb = db
            updateFooter()
        }
        spectrum.updateMap(viewMap)
        wireDivider()
        waterfallOverlay.onTimeSpanScale = { ratio, finished ->
            onWaterfallTimeScale(ratio, finished)
        }
    }

    private fun toolButton(labelRes: Int, accent: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            text = getString(labelRes)
            setTextColor(color(if (accent) R.color.accent else R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
            setOnClickListener { onClick() }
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
        scopeHoldButton.text = getString(
            if (scope.isHeld()) R.string.scope_run else R.string.scope_hold,
        )
        scopeHoldButton.setTextColor(
            color(if (scope.isHeld()) R.color.accent else R.color.text_primary),
        )
        scopeCursorButton.setTextColor(
            color(if (config.scopeCursors) R.color.accent else R.color.text_primary),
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
        fun dialogButton(text: String): Button = Button(this@MainActivity).apply {
            this.text = text
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            stateListAnimator = null
        }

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
            val defaultIndex = available.indices.minByOrNull { abs(available[it] - 2f) } ?: 0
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
        }
        container.addView(
            resetButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )

        AlertDialog.Builder(this)
            .setTitle(R.string.scope_settings)
            .setView(container)
            .setPositiveButton(R.string.scope_close, null)
            .show()
    }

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
                    val fraction = (startFraction + (event.rawY - startY) / area).coerceIn(0.2f, 0.7f)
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
        val slp = spectrum.layoutParams as LinearLayout.LayoutParams
        slp.weight = (1f - fractionClamped) * 1000f
        spectrum.layoutParams = slp
        val wlp = waterfallHolder.layoutParams as LinearLayout.LayoutParams
        wlp.weight = fractionClamped * 1000f
        waterfallHolder.layoutParams = wlp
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
        }
        if (finished) {
            timeGestureActive = false
            AppPrefs.save(this, config)
        }
    }

    private fun formatTimeSpan(seconds: Int): String = when {
        seconds < 60 -> getString(R.string.time_seconds, seconds)
        seconds < 3600 -> getString(R.string.time_minutes, seconds / 60f)
        else -> getString(R.string.time_hours, seconds / 3600f)
    }

    private fun updateWaterfallTimeLabel() {
        waterfallTimeLabel.text = getString(
            R.string.waterfall_time_current,
            formatTimeSpan(config.waterfallTimeSeconds),
        )
    }

    private fun toggleRun() {
        when (AnalysisSession.state) {
            AnalysisSession.State.REPLAYING -> {
                AnalysisSession.stop()
                updateRunState()
            }
            AnalysisSession.State.CAPTURING -> {
                if (AnalysisSession.recording) {
                    // Stop saving but keep the live monitor running in the same
                    // foreground service.
                    beginCapture(recording = false)
                } else {
                    startRecordingWithPermission()
                }
            }
            else -> startRecordingWithPermission()
        }
    }

    private fun startRecordingWithPermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingRecording = true
            requestCapturePermissions()
            return
        }
        beginCapture(recording = true)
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

    private fun beginCapture(recording: Boolean) {
        if (AnalysisSession.state == AnalysisSession.State.REPLAYING) AnalysisSession.stop()
        resumeMonitorAfterReplay = false
        resetRangeOnNextFrame = true
        lastLevel = null
        lastLoudness = null
        lastPerformance = null
        inspectDb = Float.NaN
        recordingUi = recording
        waterfall.clear()
        applyConfig()
        CaptureService.start(this, recording)
        statusText.text = getString(R.string.status_starting)
        updateRunState()
        updateFooter()
    }

    private fun stopEverything() {
        AnalysisSession.stopCapture()
        stopService(Intent(this, CaptureService::class.java))
        recordingUi = false
        applyConfig()
        updateRunState()
        updateFooter()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        permissionRequestInFlight = false
        val audioIndex = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
        // When only the notification permission was requested, the audio
        // permission is already granted; don't make notification access block
        // live monitoring or recording.
        val granted = audioIndex < 0 ||
            grantResults.getOrElse(audioIndex) { PackageManager.PERMISSION_DENIED } ==
            PackageManager.PERMISSION_GRANTED
        val recording = pendingRecording
        pendingRecording = false
        if (granted) {
            beginCapture(recording)
            maybeShowGestureGuide()
        } else {
            Toast.makeText(this, R.string.status_permission_required, Toast.LENGTH_LONG).show()
            updateRunState()
        }
    }

    override fun onResume() {
        super.onResume()
        AnalysisSession.setListener(this)
        lastPerformance = null
        waterfall.onHostResume()
        val oldConfig = appliedConfig
        val newConfig = AppPrefs.load(this)
        config = newConfig
        ReplayCache.trim(this, newConfig.cacheFileLimit)
        if (oldConfig != null && oldConfig.sampleRate != newConfig.sampleRate) {
            viewMap = viewMap.copy(maxHz = minOf(24000f, newConfig.sampleRate / 2f))
        }
        val recording = AnalysisSession.state == AnalysisSession.State.CAPTURING &&
            AnalysisSession.recording
        recordingUi = recording
        applyConfig()
        if (oldConfig != null && oldConfig.requiresRestart(newConfig) &&
            AnalysisSession.state == AnalysisSession.State.CAPTURING
        ) {
            AnalysisSession.stopCapture()
            resetRangeOnNextFrame = true
            waterfall.clear()
            CaptureService.start(this, recording)
        }
        appliedConfig = newConfig
        // Live monitoring starts automatically whenever the analyzer is in the
        // foreground. A permission prompt is shown once; recording is still
        // explicit through the toolbar button.
        if (AnalysisSession.state == AnalysisSession.State.IDLE && !permissionRequestInFlight) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                beginCapture(recording = false)
            } else if (!autoPermissionRequested) {
                autoPermissionRequested = true
                pendingRecording = false
                requestCapturePermissions()
            }
        }
        updateRunState()
        updateFooter()
        updatePerformanceWarning()
        maybeShowGestureGuide()
    }

    private fun maybeShowGestureGuide() {
        if (gestureGuideShowing || blackoutActive || AppPrefs.gestureGuideSeen(this)) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        gestureGuideShowing = true
        AlertDialog.Builder(this)
            .setTitle(R.string.gesture_guide_title)
            .setMessage(R.string.gesture_guide_message)
            .setPositiveButton(R.string.gesture_guide_ok) { _, _ ->
                AppPrefs.markGestureGuideSeen(this)
            }
            .setCancelable(false)
            .setOnDismissListener {
                gestureGuideShowing = false
            }
            .show()
    }

    private fun applyConfig() {
        val limit = minOf(24000f, config.sampleRate / 2f)
        val recordOnly = config.recordOnly && recordingUi
        spectrum.visibility = if (recordOnly) View.GONE else View.VISIBLE
        divider.visibility = if (recordOnly) View.GONE else View.VISIBLE
        waterfallHolder.visibility = if (recordOnly) View.GONE else View.VISIBLE
        spectrum.maxHzLimit = limit
        spectrum.maxHoldEnabled = config.maxHold
        spectrum.showPeaks = config.showPeaks
        spectrum.maxPeaks = config.maxPeaks
        spectrum.showHarmonics = config.showHarmonics
        spectrum.smoothCurve = config.smoothCurve
        val scopeVisible = !recordOnly && config.showScope
        scope.visibility = if (scopeVisible) View.VISIBLE else View.GONE
        scopeControls.visibility = if (scopeVisible) View.VISIBLE else View.GONE
        if (!scopeVisible) {
            scope.setHold(false)
            scope.clear()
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
        waterfall.colormap = config.colormap
        waterfall.intervalMs = config.intervalMs
        waterfall.timeSpanSeconds = config.waterfallTimeSeconds.toFloat()
        val updated = viewMap.copy(
            logScale = config.logScale,
            maxHz = viewMap.maxHz.coerceAtMost(limit),
        )
        viewMap = updated
        spectrum.updateMap(updated)
        waterfall.setDisplayMap(updated)
        applyWeights(config.waterfallFraction)
        updateWaterfallTimeLabel()
        rootKeepScreenOn(config.keepScreenOn)
        updateScopeButtons()
        updateFooter()
        updatePerformanceWarning()
    }

    private fun rootKeepScreenOn(enabled: Boolean) {
        if (enabled) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun enterBlackout() {
        if (blackoutActive) return
        blackoutActive = true
        blackoutOverlay.visibility = View.VISIBLE
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Dropping this window's brightness to zero makes the remaining system
        // icons and gesture handle visually disappear, without hiding the bars
        // (which would trigger the system immersive confirmation dialog).
        savedScreenBrightness = window.attributes.screenBrightness
        val attrs = window.attributes
        attrs.screenBrightness = 0f
        window.attributes = attrs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Do not hide the bars: the system's immersive confirmation dialog
            // would break the "any tap wakes" behaviour. The black overlay covers
            // the transparent bar backgrounds and dark icons make them invisible.
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(mask, mask)
        } else {
            savedStatusBarColor = window.statusBarColor
            savedNavigationBarColor = window.navigationBarColor
            window.statusBarColor = 0xFF000000.toInt()
            window.navigationBarColor = 0xFF000000.toInt()
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }

    private fun exitBlackout() {
        if (!blackoutActive) return
        blackoutActive = false
        blackoutOverlay.visibility = View.GONE
        val attrs = window.attributes
        attrs.screenBrightness = savedScreenBrightness
        window.attributes = attrs
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            window.statusBarColor = savedStatusBarColor
            window.navigationBarColor = savedNavigationBarColor
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility and
                (View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE).inv()
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
        UiTheme.applySystemBars(this, rootView)
        rootKeepScreenOn(config.keepScreenOn)
    }

    override fun onPause() {
        if (blackoutActive) exitBlackout()
        AnalysisSession.setListener(null)
        lastPerformance = null
        waterfall.onHostPause()
        super.onPause()
    }

    override fun onStop() {
        // Live monitoring is a foreground-only convenience. A recording is
        // owned by the foreground service and keeps running in the background.
        if (AnalysisSession.state == AnalysisSession.State.CAPTURING && !AnalysisSession.recording) {
            stopEverything()
        }
        super.onStop()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILES && resultCode == RESULT_OK) {
            val path = data?.getStringExtra(FilesActivity.EXTRA_PLAY_PATH) ?: return
            val file = File(path)
            if (!file.exists()) return
            if (AnalysisSession.state == AnalysisSession.State.CAPTURING) stopEverything()
            resumeMonitorAfterReplay = true
            resetRangeOnNextFrame = true
            waterfall.clear()
            AnalysisSession.playFile(this, file, config)
            updateRunState()
        }
    }

    private fun updateRunState() {
        val capturing = AnalysisSession.state == AnalysisSession.State.CAPTURING
        val recording = capturing && recordingUi
        blackoutButton.visibility = if (recording) View.VISIBLE else View.GONE
        if (!recording && blackoutActive) exitBlackout()
        startButton.text = when (AnalysisSession.state) {
            AnalysisSession.State.REPLAYING -> getString(R.string.action_stop_playback)
            AnalysisSession.State.CAPTURING -> if (recording) {
                getString(R.string.action_stop)
            } else {
                getString(R.string.action_start)
            }
            else -> getString(R.string.action_start)
        }
        updatePerformanceWarning()
    }

    override fun onDestroy() {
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
        if (blackoutActive) {
            exitBlackout()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onStatus(state: AnalysisSession.State, message: String?) {
        // Status callbacks are posted to the main queue, so a newer state may
        // already be active when an older one is delivered.
        val current = AnalysisSession.state
        val wasRecording = recordingUi
        recordingUi = current == AnalysisSession.State.CAPTURING && AnalysisSession.recording
        if (!AnalysisSession.isActive()) {
            lastLevel = null
            lastLoudness = null
            lastPerformance = null
            inspectDb = Float.NaN
        }
        if (wasRecording != recordingUi) applyConfig()
        if (resumeMonitorAfterReplay && current != AnalysisSession.State.REPLAYING) {
            resumeMonitorAfterReplay = false
            if (current == AnalysisSession.State.IDLE &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ) {
                beginCapture(recording = false)
            }
        }
        updateRunState()
        updateFooter()
    }

    override fun onFrame(frame: SpectrumFrame, level: LevelSnapshot) {
        val limit = minOf(24000f, frame.sampleRate / 2f)
        if (spectrum.maxHzLimit != limit) spectrum.maxHzLimit = limit
        if (resetRangeOnNextFrame) {
            resetRangeOnNextFrame = false
            viewMap = viewMap.copy(maxHz = limit)
            spectrum.updateMap(viewMap)
            waterfall.setDisplayMap(viewMap)
        } else if (viewMap.maxHz > limit) {
            viewMap = viewMap.copy(maxHz = limit)
            spectrum.updateMap(viewMap)
            waterfall.setDisplayMap(viewMap)
        }
        lastLevel = level
        spectrum.setFrame(frame)
        inspectFrequency = spectrum.inspectedFrequency
        inspectDb = spectrum.inspectedDb
        waterfall.pushFrame(frame)
        val now = System.currentTimeMillis()
        if (now - lastFooterUpdate >= 200) {
            lastFooterUpdate = now
            updateFooter()
        }
    }

    override fun onWaveform(samples: FloatArray) {
        if (config.showScope) scope.setSamples(samples)
    }

    override fun onLoudness(loudness: LoudnessSnapshot) {
        lastLoudness = loudness
        val now = System.currentTimeMillis()
        if (now - lastFooterUpdate >= 200) {
            lastFooterUpdate = now
            updateFooter()
        }
    }

    override fun onPerformance(performance: AnalysisSession.PerformanceSnapshot) {
        lastPerformance = performance
        updatePerformanceWarning()
    }

    private fun updatePerformanceWarning() {
        if (!::perfWarning.isInitialized) return
        val perf = lastPerformance
        val show = perf != null &&
            perf.overloaded &&
            AnalysisSession.state == AnalysisSession.State.CAPTURING &&
            !(config.recordOnly && recordingUi)
        if (!show) {
            perfWarning.visibility = View.GONE
            return
        }
        val textRes = if (config.analysisMode == AnalysisMode.FFT) {
            R.string.perf_warning_fft
        } else {
            R.string.perf_warning_band
        }
        perfWarning.text = getString(textRes, perf.analysisLoadPercent, perf.fps)
        perfWarning.visibility = View.VISIBLE
    }

    private fun updateFooter() {
        val base = when (config.analysisMode) {
            AnalysisMode.FFT -> getString(
                R.string.footer_params,
                config.sampleRate / 1000f,
                config.fftSize,
                UiLabels.window(this, config.window),
                config.sampleRate.toFloat() / config.fftSize,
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
                ConstantQ.centerFrequencies(config.sampleRate).size,
            )
        }
        val level = lastLevel
        val levelLine = if (level != null && !inspectDb.isNaN()) {
            getString(
                R.string.footer_level,
                level.rmsDb,
                level.peakDb,
                inspectFrequency,
                inspectDb,
            )
        } else if (inspectDb.isNaN()) {
            "${inspectFrequency.toInt()} Hz: —"
        } else {
            getString(
                R.string.footer_inspect,
                inspectFrequency,
                inspectDb,
            )
        }
        val message = AnalysisSession.statusMessage ?: when (AnalysisSession.state) {
            AnalysisSession.State.CAPTURING -> getString(R.string.status_capturing_generic)
            AnalysisSession.State.REPLAYING -> getString(R.string.status_replaying)
            else -> getString(R.string.status_idle)
        }
        statusText.text = if (config.recordOnly && recordingUi) {
            "$message\n${getString(R.string.record_only_note)}"
        } else {
            val loudnessLine = if (config.showLoudness) loudnessLine(lastLoudness) else ""
            buildString {
                append(message).append('\n')
                append(base).append('\n')
                append(levelLine)
                if (loudnessLine.isNotEmpty()) append('\n').append(loudnessLine)
            }
        }
    }

    private fun loudnessLine(loudness: LoudnessSnapshot?): String {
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

    private fun formatDecimal(value: Float): String =
        if (value.isNaN()) "—" else String.format(Locale.getDefault(), "%.1f", value)

    companion object {
        private const val REQ_PERMISSIONS = 100
        private const val REQ_FILES = 101
    }
}
