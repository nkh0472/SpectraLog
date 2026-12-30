package dev.spectralog.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.spectralog.R
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.LoudnessSnapshot
import java.util.Locale

/**
 * Simplified loudness meter: reads the microphone with [AudioRecord], feeds
 * 16-bit PCM into [LoudnessSession] (core BS.1770 meter) and shows the key
 * Integrated / Momentary / Short-term / True peak / integrated RMS values.
 * This is not a certified sound level meter; raw values are relative to full
 * scale. When the SPL offset option is enabled, dBFS-referenced levels are
 * shown as approximate dB SPL by adding the user-entered calibration offset.
 */
class LoudnessMeterActivity : LocalizedActivity() {

    private lateinit var root: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var startButton: Button
    private lateinit var optionsGrid: LinearLayout
    private lateinit var metricsGrid: LinearLayout
    private lateinit var weightingButton: Button
    private lateinit var chartTitle: TextView
    private lateinit var chartView: LoudnessChartView

    private lateinit var config: AnalysisConfig
    private lateinit var prefs: SharedPreferences
    private lateinit var session: LoudnessSession
    private var weighting = AcousticWeighting.A

    private enum class OptionGroup { LUFS, RMS, TRUE_PEAK, WEIGHTING, SPL_OFFSET }

    private class MetricCell(
        val group: OptionGroup,
        val labelRes: Int,
        val value: (LoudnessSnapshot) -> String,
    )

    private class ChartSeries(
        val group: OptionGroup,
        val labelRes: Int,
        val colorRes: Int,
        val style: LoudnessChartView.LineStyle,
        /** True for dBFS-referenced levels that follow the SPL offset. */
        val splOffset: Boolean = false,
        val value: (LoudnessSnapshot) -> Float,
    )

    private val optionState = LinkedHashMap<OptionGroup, Boolean>()
    private val optionSwitches = HashMap<OptionGroup, Switch>()
    private val metricCells = ArrayList<MetricCell>()
    private val renderedCells = ArrayList<Pair<MetricCell, TextView>>()
    private val chartSeries = listOf(
        ChartSeries(OptionGroup.LUFS, R.string.tools_loudness_integrated, R.color.accent, LoudnessChartView.LineStyle.SOLID) {
            it.integratedLufs
        },
        ChartSeries(OptionGroup.LUFS, R.string.tools_loudness_momentary, R.color.inspect, LoudnessChartView.LineStyle.DASHED) {
            it.momentaryLufs
        },
        ChartSeries(OptionGroup.LUFS, R.string.tools_loudness_short_term, R.color.baseline, LoudnessChartView.LineStyle.DOTTED) {
            it.shortTermLufs
        },
        ChartSeries(OptionGroup.RMS, R.string.tools_loudness_integrated_rms, R.color.trace, LoudnessChartView.LineStyle.SOLID, splOffset = true) {
            it.rmsIntegratedDb
        },
        ChartSeries(OptionGroup.RMS, R.string.tools_loudness_rms_momentary, R.color.peak, LoudnessChartView.LineStyle.DASHED, splOffset = true) {
            it.rmsMomentaryDb
        },
        ChartSeries(OptionGroup.RMS, R.string.tools_loudness_rms_short_term, R.color.chart_rms_short_term, LoudnessChartView.LineStyle.DOTTED, splOffset = true) {
            it.rmsShortTermDb
        },
        ChartSeries(OptionGroup.TRUE_PEAK, R.string.tools_loudness_true_peak, R.color.record_red, LoudnessChartView.LineStyle.SOLID, splOffset = true) {
            it.truePeakDb
        },
        ChartSeries(OptionGroup.WEIGHTING, R.string.tools_loudness_weighted_leq, R.color.harmonic, LoudnessChartView.LineStyle.SOLID, splOffset = true) {
            it.weighting?.leqDb ?: Float.NaN
        },
        ChartSeries(OptionGroup.WEIGHTING, R.string.tools_loudness_l10, R.color.chart_weight_l10, LoudnessChartView.LineStyle.DASHED, splOffset = true) {
            it.weighting?.l10Db ?: Float.NaN
        },
        ChartSeries(OptionGroup.WEIGHTING, R.string.tools_loudness_l50, R.color.chart_weight_l50, LoudnessChartView.LineStyle.DASH_DOT, splOffset = true) {
            it.weighting?.l50Db ?: Float.NaN
        },
        ChartSeries(OptionGroup.WEIGHTING, R.string.tools_loudness_l90, R.color.chart_weight_l90, LoudnessChartView.LineStyle.DOTTED, splOffset = true) {
            it.weighting?.l90Db ?: Float.NaN
        },
        ChartSeries(OptionGroup.WEIGHTING, R.string.hud_row_crest, R.color.chart_weight_crest, LoudnessChartView.LineStyle.DASHED) {
            it.weighting?.crestDb ?: Float.NaN
        },
        ChartSeries(OptionGroup.WEIGHTING, R.string.tools_loudness_lra, R.color.chart_weight_lra, LoudnessChartView.LineStyle.DOTTED) {
            it.weighting?.lraLikeDb ?: Float.NaN
        },
    )

    private var backCallback: OnBackInvokedCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var recorder: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile
    private var running = false
    private var measurementStartMs = 0L

    private val updateRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val snapshot = session.snapshot()
            showSnapshot(snapshot)
            recordHistory(snapshot)
            mainHandler.postDelayed(this, UPDATE_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        config = AppPrefs.load(this)
        weighting = runCatching {
            AcousticWeighting.valueOf(
                prefs.getString(KEY_WEIGHTING, config.weighting.name) ?: config.weighting.name,
            )
        }.getOrDefault(config.weighting)
        session = LoudnessSession(SAMPLE_RATE, weighting)
        optionState[OptionGroup.LUFS] = prefs.getBoolean(KEY_LUFS, true)
        optionState[OptionGroup.RMS] = prefs.getBoolean(KEY_RMS, true)
        optionState[OptionGroup.TRUE_PEAK] = prefs.getBoolean(KEY_TRUE_PEAK, true)
        optionState[OptionGroup.WEIGHTING] = prefs.getBoolean(KEY_WEIGHTING_SHOWN, config.showWeighting)
        optionState[OptionGroup.SPL_OFFSET] = prefs.getBoolean(KEY_SPL_OFFSET, config.showSplOffset)
        buildUi()
        setContentView(root)
        UiTheme.applySystemBars(this, root)
        registerBackCallback()
        clearValues()
        showStopped()
    }

    override fun onResume() {
        super.onResume()
        if (recreateIfAppearanceStale()) return
    }

    override fun onPause() {
        super.onPause()
        if (running || recorder != null || worker != null) stopMeasurement()
    }

    override fun onDestroy() {
        stopMeasurement()
        mainHandler.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        backCallback = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) handleBack()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_RECORD_AUDIO) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startMeasurement()
        } else {
            showError(getString(R.string.tools_loudness_status_permission_denied))
        }
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(8), dp(4))
        }
        val back = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(color(R.color.accent))
            gravity = Gravity.CENTER
            contentDescription = getString(R.string.tools_back)
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener { handleBack() }
        }
        val title = TextView(this).apply {
            text = getString(R.string.tools_item_loudness_meter)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(color(R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        toolbar.addView(back)
        toolbar.addView(title)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        scroll.addView(column)
        root.addView(toolbar)
        root.addView(scroll)

        statusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(R.color.text_secondary))
        }
        column.addView(statusView)

        startButton = Button(this).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = dp(48)
            stateListAnimator = null
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                if (running) {
                    stopMeasurement()
                } else {
                    requestOrStart()
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        }
        column.addView(startButton)

        column.addView(sectionTitle(R.string.tools_loudness_options_title))
        optionsGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(optionsGrid)
        buildOptionSwitches()
        weightingButton = Button(this).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.accent))
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = dp(36)
            stateListAnimator = null
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = controlBackground(filled = false)
            setOnClickListener { cycleWeighting() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
        }
        column.addView(weightingButton)

        column.addView(sectionTitle(R.string.tools_loudness_metrics_title))
        metricsGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(metricsGrid)
        registerMetricCells()
        rebuildMetrics()
        refreshWeightingButton()

        chartTitle = sectionTitle(R.string.tools_loudness_chart_title)
        column.addView(chartTitle)
        chartView = LoudnessChartView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(250),
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        column.addView(chartView)
        refreshChart()

        column.addView(TextView(this).apply {
            text = getString(R.string.tools_loudness_not_certified)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(10), 0, 0)
        })
    }

    private fun sectionTitle(labelRes: Int): TextView = TextView(this).apply {
        text = getString(labelRes)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(null, Typeface.BOLD)
        setTextColor(color(R.color.text_secondary))
        setPadding(0, dp(14), 0, dp(4))
    }

    /** Options are laid out two per row, so the meter settings stay on one page. */
    private fun buildOptionSwitches() {
        val options = listOf(
            OptionGroup.LUFS to R.string.tools_loudness_option_lufs,
            OptionGroup.RMS to R.string.tools_loudness_option_rms,
            OptionGroup.TRUE_PEAK to R.string.tools_loudness_true_peak,
            OptionGroup.WEIGHTING to R.string.pref_show_weighting,
            OptionGroup.SPL_OFFSET to R.string.pref_show_spl_offset,
        )
        var index = 0
        while (index < options.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (column in 0..1) {
                val option = options.getOrNull(index + column)
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                if (option != null) {
                    val switch = Switch(this).apply {
                        text = getString(option.second)
                        textSize = 12f
                        setTextColor(color(R.color.text_primary))
                        isChecked = optionState[option.first] == true
                        setOnCheckedChangeListener { _, checked ->
                            optionState[option.first] = checked
                            prefs.edit().putBoolean(prefsKey(option.first), checked).apply()
                            rebuildMetrics()
                            refreshWeightingButton()
                        }
                    }
                    cell.addView(
                        switch,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    optionSwitches[option.first] = switch
                }
                row.addView(cell)
            }
            optionsGrid.addView(row)
            index += 2
        }
    }

    private fun prefsKey(group: OptionGroup): String = when (group) {
        OptionGroup.LUFS -> KEY_LUFS
        OptionGroup.RMS -> KEY_RMS
        OptionGroup.TRUE_PEAK -> KEY_TRUE_PEAK
        OptionGroup.WEIGHTING -> KEY_WEIGHTING_SHOWN
        OptionGroup.SPL_OFFSET -> KEY_SPL_OFFSET
    }

    private fun registerMetricCells() {
        metricCells.clear()
        metricCells += MetricCell(OptionGroup.LUFS, R.string.tools_loudness_integrated) {
            LoudnessReadout.lufs(it.integratedLufs)
        }
        metricCells += MetricCell(OptionGroup.LUFS, R.string.tools_loudness_momentary) {
            LoudnessReadout.lufs(it.momentaryLufs)
        }
        metricCells += MetricCell(OptionGroup.LUFS, R.string.tools_loudness_short_term) {
            LoudnessReadout.lufs(it.shortTermLufs)
        }
        metricCells += MetricCell(OptionGroup.RMS, R.string.tools_loudness_integrated_rms) {
            LoudnessReadout.dbfs(it.rmsIntegratedDb, displayOffsetDb())
        }
        metricCells += MetricCell(OptionGroup.RMS, R.string.tools_loudness_rms_momentary) {
            LoudnessReadout.dbfs(it.rmsMomentaryDb, displayOffsetDb())
        }
        metricCells += MetricCell(OptionGroup.RMS, R.string.tools_loudness_rms_short_term) {
            LoudnessReadout.dbfs(it.rmsShortTermDb, displayOffsetDb())
        }
        metricCells += MetricCell(OptionGroup.TRUE_PEAK, R.string.tools_loudness_true_peak) {
            LoudnessReadout.dbtp(it.truePeakDb, displayOffsetDb())
        }
        metricCells += MetricCell(OptionGroup.WEIGHTING, R.string.tools_loudness_weighted_leq) {
            LoudnessReadout.weightedLeq(it.weighting?.leqDb, displayOffsetDb())
        }
        metricCells += MetricCell(OptionGroup.WEIGHTING, R.string.tools_loudness_weighted_percentiles) {
            val stats = it.weighting
            if (stats == null) {
                LoudnessReadout.PLACEHOLDER
            } else {
                LoudnessReadout.weightedPercentiles(
                    stats.l10Db,
                    stats.l50Db,
                    stats.l90Db,
                    displayOffsetDb(),
                )
            }
        }
        metricCells += MetricCell(OptionGroup.WEIGHTING, R.string.tools_loudness_weighted_crest) {
            val stats = it.weighting
            if (stats == null) {
                LoudnessReadout.PLACEHOLDER
            } else {
                LoudnessReadout.weightedCrest(stats.crestDb, stats.lraLikeDb)
            }
        }
        metricCells += MetricCell(OptionGroup.SPL_OFFSET, R.string.tools_loudness_spl_offset) {
            String.format(Locale.US, "%+.1f dB", config.splOffsetDb)
        }
    }

    private fun rebuildMetrics() {
        metricsGrid.removeAllViews()
        renderedCells.clear()
        val visibleCells = metricCells.filter { optionState[it.group] == true }
        var index = 0
        while (index < visibleCells.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
            }
            for (column in 0..1) {
                val cell = visibleCells.getOrNull(index + column)
                val cellView = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), dp(6), dp(8), dp(2))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                if (cell != null) {
                    cellView.addView(TextView(this).apply {
                        text = getString(cell.labelRes)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(color(R.color.text_secondary))
                    })
                    val valueView = TextView(this).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(color(R.color.text_primary))
                        setPadding(0, dp(2), 0, 0)
                        text = LoudnessReadout.PLACEHOLDER
                    }
                    cellView.addView(valueView)
                    renderedCells += cell to valueView
                }
                row.addView(cellView)
            }
            metricsGrid.addView(row)
            index += 2
        }
        if (::statusView.isInitialized && renderedCells.isNotEmpty()) {
            if (running) showSnapshot(session.snapshot()) else clearValues()
        }
        if (::chartView.isInitialized) refreshChart()
    }

    /** Display-only offset: non-null while the SPL offset option is enabled. */
    private fun displayOffsetDb(): Float? =
        LoudnessSplOffset.displayOffset(optionState[OptionGroup.SPL_OFFSET] == true, config.splOffsetDb)

    /** Mirrors the visible option groups in the overlay chart and its description. */
    private fun refreshChart() {
        val splOffsetDb = displayOffsetDb()
        val visible = chartSeries.mapIndexedNotNull { index, entry ->
            if (optionState[entry.group] != true) {
                null
            } else {
                LoudnessChartView.Series(
                    label = getString(entry.labelRes),
                    color = color(entry.colorRes),
                    style = entry.style,
                    valueIndex = index,
                    offsetDb = if (entry.splOffset && splOffsetDb != null) splOffsetDb else 0f,
                )
            }
        }
        chartView.setSeries(visible)
        val titleRes = if (splOffsetDb != null) {
            R.string.tools_loudness_chart_title_spl
        } else {
            R.string.tools_loudness_chart_title
        }
        if (::chartTitle.isInitialized) {
            chartTitle.text = getString(titleRes)
        }
        chartView.contentDescription = if (visible.isEmpty()) {
            getString(titleRes)
        } else {
            getString(
                R.string.tools_loudness_chart_a11y,
                visible.joinToString(", ") { it.label },
            )
        }
    }

    private fun recordHistory(snapshot: LoudnessSnapshot) {
        if (!::chartView.isInitialized) return
        val elapsedSec = (SystemClock.elapsedRealtime() - measurementStartMs) / 1000f
        val values = FloatArray(chartSeries.size) { chartSeries[it].value(snapshot) }
        chartView.appendSample(elapsedSec, values)
    }

    private fun cycleWeighting() {
        val values = AcousticWeighting.entries
        weighting = values[(values.indexOf(weighting) + 1) % values.size]
        prefs.edit().putString(KEY_WEIGHTING, weighting.name).apply()
        session.setWeighting(weighting)
        clearValues()
        if (::chartView.isInitialized) chartView.reset()
        refreshWeightingButton()
    }

    private fun refreshWeightingButton() {
        if (!::weightingButton.isInitialized) return
        val enabled = optionState[OptionGroup.WEIGHTING] == true
        weightingButton.text = getString(R.string.tools_loudness_weighting_control, weighting.name)
        weightingButton.isEnabled = enabled
        weightingButton.alpha = if (enabled) 1f else 0.4f
    }

    private fun controlBackground(filled: Boolean): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(6).toFloat()
        if (filled) {
            setColor(color(R.color.accent))
        } else {
            setColor(color(R.color.button_bg))
            setStroke(dp(1), color(R.color.button_stroke))
        }
    }

    private fun clearValues() {
        for ((_, value) in renderedCells) value.text = LoudnessReadout.PLACEHOLDER
    }

    private fun showSnapshot(snapshot: LoudnessSnapshot) {
        for ((cell, value) in renderedCells) value.text = cell.value(snapshot)
    }

    private fun showStopped() {
        statusView.setTextColor(color(R.color.text_secondary))
        statusView.text = getString(R.string.tools_status_stopped)
        updateStartButton()
    }

    private fun showError(message: String) {
        statusView.setTextColor(color(R.color.record_red))
        statusView.text = message
        updateStartButton()
    }

    private fun updateStartButton() {
        if (!::startButton.isInitialized) return
        startButton.text = getString(
            if (running) R.string.tools_stop else R.string.tools_start,
        )
        startButton.setTextColor(color(if (running) R.color.bg else R.color.accent))
        startButton.background = controlBackground(filled = running)
        startButton.isSelected = running
        startButton.setAccessibleLabelAndState(startButton.text, null)
    }

    // ------------------------------------------------------------ capture

    private fun requestOrStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            statusView.setTextColor(color(R.color.text_secondary))
            statusView.text = getString(R.string.tools_loudness_status_starting)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
            return
        }
        startMeasurement()
    }

    private fun startMeasurement() {
        if (running) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showError(getString(R.string.tools_loudness_status_permission_denied))
            return
        }
        val minBufferBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferBytes <= 0) {
            showError(getString(R.string.tools_loudness_status_error))
            return
        }
        val bufferBytes = maxOf(minBufferBytes, BLOCK_SAMPLES * 2 * 4)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.DEFAULT,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        } catch (e: Exception) {
            null
        }
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record?.release() }
            showError(getString(R.string.tools_loudness_status_error))
            return
        }
        try {
            record.startRecording()
        } catch (e: Exception) {
            runCatching { record.release() }
            showError(getString(R.string.tools_loudness_status_error))
            return
        }
        session.reset()
        clearValues()
        if (::chartView.isInitialized) chartView.reset()
        measurementStartMs = SystemClock.elapsedRealtime()
        recorder = record
        running = true
        statusView.setTextColor(color(R.color.accent))
        statusView.text = getString(R.string.tools_loudness_status_running, SAMPLE_RATE.toString())
        updateStartButton()
        val thread = Thread({ readLoop(record) }, "LoudnessMeter")
        thread.isDaemon = true
        worker = thread
        thread.start()
        mainHandler.postDelayed(updateRunnable, UPDATE_INTERVAL_MS)
    }

    private fun readLoop(record: AudioRecord) {
        val buffer = ShortArray(BLOCK_SAMPLES)
        try {
            while (running) {
                val read = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    if (running) mainHandler.post { handleCaptureError() }
                    return
                }
                session.addPcm16(buffer, read)
            }
        } catch (e: Exception) {
            if (running) mainHandler.post { handleCaptureError() }
        }
    }

    private fun handleCaptureError() {
        if (!running) return
        stopMeasurement()
        showError(getString(R.string.tools_loudness_status_error))
    }

    private fun stopMeasurement() {
        if (!::statusView.isInitialized) return
        val wasRunning = running
        running = false
        mainHandler.removeCallbacks(updateRunnable)
        val record = recorder
        recorder = null
        val thread = worker
        worker = null
        runCatching { record?.stop() }
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(STOP_JOIN_MS) }
        }
        runCatching { record?.release() }
        if (wasRunning || statusView.text == getString(R.string.tools_loudness_status_running, SAMPLE_RATE.toString())) {
            statusView.setTextColor(color(R.color.text_secondary))
            statusView.text = getString(R.string.tools_status_stopped)
        }
        updateStartButton()
    }

    // ---------------------------------------------------------- navigation

    private fun handleBack() {
        stopMeasurement()
        finish()
    }

    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback { handleBack() }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private companion object {
        const val SAMPLE_RATE = LoudnessSession.DEFAULT_SAMPLE_RATE
        const val BLOCK_SAMPLES = 2048
        const val REQUEST_RECORD_AUDIO = 4107
        const val UPDATE_INTERVAL_MS = 100L
        const val STOP_JOIN_MS = 300L
        const val PREFS_NAME = "loudness_meter_options"
        const val KEY_LUFS = "show_lufs"
        const val KEY_RMS = "show_rms"
        const val KEY_TRUE_PEAK = "show_true_peak"
        const val KEY_WEIGHTING_SHOWN = "show_weighting"
        const val KEY_SPL_OFFSET = "show_spl_offset"
        const val KEY_WEIGHTING = "weighting"
    }
}
