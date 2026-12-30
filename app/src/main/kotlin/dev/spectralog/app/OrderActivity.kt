package dev.spectralog.app

import android.graphics.Typeface
import android.os.SystemClock
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.spectralog.R
import dev.spectralog.core.acoustics.OrderAnalysisConfig
import dev.spectralog.core.acoustics.OrderFrame
import dev.spectralog.core.acoustics.OrderSpectrumAccumulator
import dev.spectralog.core.acoustics.OrderSpectrumResult
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WindowFunction
import java.util.Locale

/**
 * Order analysis (Beta) screen. Captures microphone audio on the shared daemon
 * capture thread, cuts it into non-overlapping 4096-point frames, converts
 * every frame with [SpectrumAnalyzer] (full uniform FFT, von-Hann window) and
 * feeds the order spectrum to [OrderSpectrumAccumulator] with one static RPM
 * per frame — either the manual RPM typed by the user or the RPM estimated
 * from the strongest peak of 20–500 Hz at the configured engine order.
 *
 * All FFT and order work happens on the capture thread; the main thread only
 * renders the latest frame and the summary. Recording stops automatically
 * after [MAX_FRAMES] frames so memory and CSV size stay bounded.
 */
class OrderActivity : AcousticMeasurementActivity() {

    override val titleRes: Int = R.string.tools_item_order

    private enum class RpmSource { MANUAL, PEAK }

    private val config = OrderAnalysisConfig()

    private var source = RpmSource.MANUAL
    private var captureSource = RpmSource.MANUAL
    private var captureEngineOrder = 1
    private var captureStartMs = 0L
    private var limitReached = false

    private var analyzer: SpectrumAnalyzer? = null
    private var accumulator: OrderSpectrumAccumulator? = null
    private var result: OrderSpectrumResult? = null

    @Volatile
    private var framesAccepted = 0

    @Volatile
    private var framesSkipped = 0

    @Volatile
    private var lastRpm: Float? = null

    private lateinit var sourceRow: LinearLayout
    private lateinit var rpmField: EditText
    private lateinit var engineOrderField: EditText
    private lateinit var startButton: Button
    private var resultContainer: LinearLayout? = null

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!isCapturing) return
            val elapsed = String.format(
                Locale.US,
                "%.1f",
                (SystemClock.elapsedRealtime() - captureStartMs) / 1000f,
            )
            showActiveStatus(
                getString(
                    R.string.acoustic_order_capturing,
                    elapsed,
                    framesAccepted,
                    rpmStatus(lastRpm, captureSource == RpmSource.PEAK),
                ),
            )
            mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    override fun buildContent() {
        descriptionView(R.string.acoustic_order_description)
        val badge = TextView(this).apply {
            text = getString(R.string.acoustic_order_beta_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(color(R.color.accent))
            background = UiStyle.controlBackground(
                this@OrderActivity,
                fillRes = R.color.button_bg,
                strokeRes = R.color.accent,
                radiusDp = 10,
            )
            setPadding(dp(10), dp(2), dp(10), dp(2))
        }
        column.addView(
            badge,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4); bottomMargin = dp(2) },
        )
        descriptionView(R.string.acoustic_order_beta_note)

        sectionTitle(R.string.acoustic_order_rpm_source_title)
        sourceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 2f
        }
        column.addView(
            sourceRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(2) },
        )
        fieldLabel(R.string.acoustic_order_rpm_label)
        rpmField = UiComponents.numericField(
            this,
            initial = DEFAULT_RPM,
            signed = false,
            decimal = true,
        )
        column.addView(
            rpmField,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        fieldLabel(R.string.acoustic_order_engine_order_label)
        engineOrderField = UiComponents.numericField(
            this,
            initial = DEFAULT_ENGINE_ORDER,
            signed = false,
            decimal = false,
        )
        column.addView(
            engineOrderField,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        startButton = actionButton(R.string.tools_start, UiComponents.ActionRole.PRIMARY) {
            onStartStop()
        }
        val clear = actionButton(R.string.acoustic_clear, UiComponents.ActionRole.NEUTRAL) {
            clearAll()
        }
        val export = actionButton(R.string.acoustic_export_csv, UiComponents.ActionRole.SECONDARY) {
            exportResult()
        }
        addButtonRow(startButton, clear)
        addButtonRow(export)
        addStatusLine()

        sectionTitle(R.string.acoustic_order_spectrum_title)
        resultContainer = sectionContainer()
    }

    override fun onReady() {
        renderSourceButtons(true)
        updateFields(true)
        renderResult(null)
        showStatus(getString(R.string.acoustic_results_empty))
    }

    private fun fieldLabel(resId: Int): TextView = TextView(this).apply {
        text = getString(resId)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(color(R.color.text_secondary))
        setPadding(0, dp(8), 0, dp(2))
    }.also { column.addView(it) }

    private fun smallActionButton(
        labelRes: Int,
        role: UiComponents.ActionRole,
        onClick: () -> Unit,
    ): Button = UiComponents.actionButton(
        this,
        getString(labelRes),
        role = role,
        textSizeSp = 13f,
        paddingHDp = 8,
        paddingVDp = 10,
        minHeightDp = 48,
        onClick = onClick,
    )

    private fun renderSourceButtons(enabled: Boolean) {
        sourceRow.removeAllViews()
        val manual = smallActionButton(
            R.string.acoustic_order_source_manual,
            if (source == RpmSource.MANUAL) UiComponents.ActionRole.PRIMARY else UiComponents.ActionRole.SECONDARY,
        ) { selectSource(RpmSource.MANUAL) }
        val peak = smallActionButton(
            R.string.acoustic_order_source_peak,
            if (source == RpmSource.PEAK) UiComponents.ActionRole.PRIMARY else UiComponents.ActionRole.SECONDARY,
        ) { selectSource(RpmSource.PEAK) }
        manual.isEnabled = enabled
        peak.isEnabled = enabled
        sourceRow.addView(
            manual,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        sourceRow.addView(
            peak,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            },
        )
    }

    private fun selectSource(value: RpmSource) {
        if (isCapturing || source == value) return
        source = value
        updateFields(true)
        renderSourceButtons(true)
    }

    private fun updateFields(enabled: Boolean) {
        rpmField.isEnabled = enabled && source == RpmSource.MANUAL
        engineOrderField.isEnabled = enabled && source == RpmSource.PEAK
        rpmField.alpha = if (rpmField.isEnabled) 1f else DISABLED_ALPHA
        engineOrderField.alpha = if (engineOrderField.isEnabled) 1f else DISABLED_ALPHA
    }

    private fun rpmStatus(rpm: Float?, estimated: Boolean): String = getString(
        R.string.acoustic_order_rpm_status,
        AcousticReadout.rpm(rpm),
        getString(
            if (estimated) {
                R.string.acoustic_order_rpm_estimated_tag
            } else {
                R.string.acoustic_order_rpm_manual_tag
            },
        ),
    )

    private fun onStartStop() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = true)
            return
        }
        var manualRpm = 0f
        var engineOrder = 1
        when (source) {
            RpmSource.MANUAL -> {
                val parsed = AcousticInput.parseRpm(rpmField.text.toString())
                if (parsed == null) {
                    showError(
                        getString(
                            R.string.acoustic_order_rpm_invalid,
                            AcousticReadout.rpm(AcousticInput.MIN_RPM),
                            AcousticReadout.rpm(AcousticInput.MAX_RPM),
                        ),
                    )
                    return
                }
                manualRpm = parsed
            }
            RpmSource.PEAK -> {
                val parsed = AcousticInput.parseEngineOrder(engineOrderField.text.toString())
                if (parsed == null) {
                    showError(
                        getString(
                            R.string.acoustic_order_engine_order_invalid,
                            AcousticInput.MIN_ENGINE_ORDER,
                            AcousticInput.MAX_ENGINE_ORDER,
                        ),
                    )
                    return
                }
                engineOrder = parsed
            }
        }
        requestMicrophoneOrStart { beginCapture(manualRpm, engineOrder) }
    }

    private fun beginCapture(manualRpm: Float, engineOrder: Int) {
        val sourceForCapture = source
        captureSource = sourceForCapture
        captureEngineOrder = engineOrder
        framesAccepted = 0
        framesSkipped = 0
        lastRpm = if (sourceForCapture == RpmSource.MANUAL) manualRpm else null
        limitReached = false
        result = null
        accumulator = null
        renderResult(null)

        val an = analyzer ?: SpectrumAnalyzer(SAMPLE_RATE, FFT_SIZE, WindowFunction.VON_HANN)
            .also { analyzer = it }
        val acc = OrderSpectrumAccumulator(config)
        accumulator = acc
        val frameBuffer = FloatArray(FFT_SIZE)
        val scratch = FloatArray(FFT_SIZE)
        var fill = 0

        updateFields(false)
        renderSourceButtons(false)
        startButton.setText(R.string.tools_stop)
        captureStartMs = SystemClock.elapsedRealtime()
        val started = startAudioCapture { floats, count ->
            fill = onAudio(
                floats = floats,
                count = count,
                startFill = fill,
                buffer = frameBuffer,
                scratch = scratch,
                acc = acc,
                an = an,
                source = sourceForCapture,
                manualRpm = manualRpm,
                engineOrder = engineOrder,
            )
        }
        if (!started) {
            accumulator = null
            updateFields(true)
            renderSourceButtons(true)
            startButton.setText(R.string.tools_start)
            return
        }
        showActiveStatus(
            getString(
                R.string.acoustic_order_capturing,
                "0.0",
                0,
                rpmStatus(lastRpm, sourceForCapture == RpmSource.PEAK),
            ),
        )
        mainHandler.postDelayed(progressRunnable, PROGRESS_INTERVAL_MS)
    }

    /**
     * Runs on the capture thread: packs samples into non-overlapping FFT
     * frames and processes every complete frame. Returns the new fill level
     * of [buffer].
     */
    private fun onAudio(
        floats: FloatArray,
        count: Int,
        startFill: Int,
        buffer: FloatArray,
        scratch: FloatArray,
        acc: OrderSpectrumAccumulator,
        an: SpectrumAnalyzer,
        source: RpmSource,
        manualRpm: Float,
        engineOrder: Int,
    ): Int {
        var fill = startFill
        if (framesAccepted + framesSkipped >= MAX_FRAMES) return fill
        var offset = 0
        while (offset < count) {
            val take = minOf(count - offset, FFT_SIZE - fill)
            System.arraycopy(floats, offset, buffer, fill, take)
            fill += take
            offset += take
            if (fill == FFT_SIZE) {
                fill = 0
                val accepted = processFrame(buffer, scratch, acc, an, source, manualRpm, engineOrder)
                if (accepted) framesAccepted++ else framesSkipped++
                if (framesAccepted + framesSkipped >= MAX_FRAMES) {
                    limitReached = true
                    mainHandler.post { finishCapture() }
                    return fill
                }
            }
        }
        return fill
    }

    private fun processFrame(
        buffer: FloatArray,
        scratch: FloatArray,
        acc: OrderSpectrumAccumulator,
        an: SpectrumAnalyzer,
        source: RpmSource,
        manualRpm: Float,
        engineOrder: Int,
    ): Boolean {
        val timestamp = SystemClock.elapsedRealtime() - captureStartMs
        return try {
            System.arraycopy(buffer, 0, scratch, 0, FFT_SIZE)
            val frame: SpectrumFrame = an.analyze(scratch, timestamp)
            val row: OrderFrame? = if (source == RpmSource.MANUAL) {
                acc.addFrame(frame, manualRpm, timestampMs = timestamp, rpmEstimated = false)
            } else {
                acc.addFrameFromPeak(frame, engineOrder, timestampMs = timestamp)
            }
            if (row == null) {
                false
            } else {
                lastRpm = row.rpm
                true
            }
        } catch (e: Exception) {
            mainHandler.post { handleAnalysisError(e) }
            false
        }
    }

    private fun handleAnalysisError(e: Exception) {
        if (!isCapturing) return
        stopAudioCapture()
        onCaptureStopped(analyze = false)
        showError(
            getString(
                R.string.acoustic_analysis_failed,
                e.message ?: e.javaClass.simpleName,
            ),
        )
    }

    private fun finishCapture() {
        if (!isCapturing) return
        stopAudioCapture()
        onCaptureStopped(analyze = true)
    }

    override fun onCaptureStopped(analyze: Boolean) {
        mainHandler.removeCallbacks(progressRunnable)
        startButton.setText(R.string.tools_start)
        updateFields(true)
        renderSourceButtons(true)
        if (!analyze) {
            accumulator = null
            return
        }
        val acc = accumulator ?: return
        val snapshot = try {
            acc.result()
        } catch (e: Exception) {
            showError(
                getString(
                    R.string.acoustic_analysis_failed,
                    e.message ?: e.javaClass.simpleName,
                ),
            )
            return
        }
        result = snapshot
        renderResult(snapshot)
        if (snapshot.frameCount == 0) {
            showError(getString(R.string.acoustic_order_no_frames))
            return
        }
        if (limitReached) {
            showStatus(getString(R.string.acoustic_order_max_frames, MAX_FRAMES))
            return
        }
        val summary = getString(
            R.string.acoustic_order_summary,
            snapshot.frameCount,
            snapshot.orders.size,
            rpmStatus(lastRpm, captureSource == RpmSource.PEAK),
        )
        if (framesSkipped > 0) {
            showStatus(
                summary + " " +
                    getString(
                        R.string.acoustic_order_skipped,
                        framesSkipped,
                        framesAccepted + framesSkipped,
                    ),
            )
        } else {
            showStatus(summary)
        }
    }

    private fun renderResult(value: OrderSpectrumResult?) {
        val box = resultContainer ?: return
        box.removeAllViews()
        val chartView = OrderSpectrumChart(
            this,
            color(R.color.accent),
            color(R.color.peak),
            color(R.color.divider),
            color(R.color.text_secondary),
        )
        box.addView(
            chartView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(CHART_HEIGHT_DP),
            ),
        )
        val frame = value?.frames?.lastOrNull()
        if (value == null || frame == null) {
            chartView.show(null, config.firstOrder, config.orderStep)
            chartView.contentDescription = getString(R.string.acoustic_order_no_data)
            box.addView(metaLine(getString(R.string.acoustic_order_no_data)))
            return
        }
        chartView.show(frame.levelsDb, config.firstOrder, config.orderStep)
        val caption = getString(
            R.string.acoustic_order_chart_caption,
            AcousticReadout.order(config.firstOrder),
            AcousticReadout.order(config.lastOrder),
            AcousticReadout.rpm(frame.rpm),
        )
        chartView.contentDescription = caption
        box.addView(metaLine(caption))
        box.addView(
            metaLine(
                getString(
                    R.string.acoustic_order_summary,
                    value.frameCount,
                    value.orders.size,
                    rpmStatus(frame.rpm, frame.rpmEstimated),
                ),
            ),
        )
        val weights = listOf(1f, 1.25f, 1.25f)
        addTableRow(
            box,
            listOf(
                getString(R.string.acoustic_order_col_order),
                getString(R.string.acoustic_thd_col_frequency),
                getString(R.string.acoustic_room_col_level),
            ),
            weights,
            header = true,
        )
        value.orders.forEachIndexed { index, order ->
            val frequency = order * frame.rpm / 60f
            val level = frame.levelsDb.getOrNull(index) ?: Float.NaN
            addTableRow(
                box,
                listOf(
                    AcousticReadout.order(order),
                    AcousticReadout.hz(frequency, 1),
                    AcousticReadout.db(level, 1),
                ),
                weights,
            )
        }
    }

    private fun clearAll() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = false)
        }
        mainHandler.removeCallbacks(progressRunnable)
        accumulator = null
        result = null
        framesAccepted = 0
        framesSkipped = 0
        lastRpm = null
        limitReached = false
        startButton.setText(R.string.tools_start)
        updateFields(true)
        renderSourceButtons(true)
        renderResult(null)
        showStatus(getString(R.string.acoustic_results_empty))
    }

    private fun exportResult() {
        val value = result
        if (value == null || value.frameCount == 0) {
            Toast.makeText(this, R.string.acoustic_export_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val sourceKey = if (captureSource == RpmSource.MANUAL) {
            AcousticCsv.RPM_SOURCE_MANUAL
        } else {
            AcousticCsv.RPM_SOURCE_PEAK
        }
        exportCsv(
            "order-analysis",
            AcousticCsv.orderAnalysis(
                result = value,
                rpmSource = sourceKey,
                engineOrder = captureEngineOrder,
                sampleRate = SAMPLE_RATE,
                fftSize = FFT_SIZE,
                generatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    override fun onDestroyCleanup() {
        mainHandler.removeCallbacks(progressRunnable)
        accumulator?.reset()
        accumulator = null
        analyzer?.close()
        analyzer = null
        result = null
    }

    private companion object {
        const val FFT_SIZE = 4096
        const val MAX_FRAMES = 600
        const val PROGRESS_INTERVAL_MS = 100L
        const val CHART_HEIGHT_DP = 160
        const val DEFAULT_RPM = "3000"
        const val DEFAULT_ENGINE_ORDER = "1"
        const val DISABLED_ALPHA = 0.5f
    }
}
