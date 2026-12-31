package dev.spectralog.app

import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.spectralog.R
import dev.spectralog.core.acoustics.RoomModeOptions
import dev.spectralog.core.acoustics.RoomModeResult
import dev.spectralog.core.acoustics.RoomModeAccumulator
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max

/**
 * Room modes (low-frequency standing waves) screen. Microphone blocks are fed
 * into a [RoomModeAccumulator] on the capture thread, which averages overlapping
 * VON_HANN FFT frames (16384 points, 50 % overlap) without keeping raw samples.
 * Stopping the capture runs [RoomModeAccumulator.analyze] on a daemon thread to
 * list prominent modes below 300 Hz; the averaged spectrum is drawn by
 * [RoomSpectrumView] (20–300 Hz grid with markers at the detected modes).
 */
class RoomModesActivity : AcousticMeasurementActivity() {

    override val titleRes: Int = R.string.tools_item_room_modes

    private val options = RoomModeOptions()
    private var accumulator: RoomModeAccumulator? = null

    @Volatile
    private var segments = 0

    @Volatile
    private var capturedSamples = 0L
    private var generation = 0
    private var busy = false
    private var result: RoomModeResult? = null
    private var resultContainer: LinearLayout? = null
    private var chartView: RoomSpectrumView? = null
    private lateinit var startButton: Button
    private lateinit var excitationButton: Button
    private lateinit var signalButton: Button
    private lateinit var guideStatusView: TextView
    private val excitationPlayer = PcmStreamPlayer(SAMPLE_RATE, "RoomModesExcitation")
    private var excitationSignal = RoomExcitationSignal.PINK_NOISE
    private var pendingWavSignal: RoomExcitationSignal? = null

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!isCapturing) return
            val elapsed = String.format(Locale.US, "%.1f", capturedSamples.toFloat() / SAMPLE_RATE)
            showActiveStatus(getString(R.string.acoustic_room_capturing, segments, elapsed))
            mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    override fun buildContent() {
        descriptionView(R.string.acoustic_room_description)
        addGuidePanel()
        startButton = actionButton(R.string.tools_start, UiComponents.ActionRole.PRIMARY) {
            onStartStop()
        }
        val clear = actionButton(R.string.acoustic_clear, UiComponents.ActionRole.NEUTRAL) {
            clearResults()
        }
        val export = actionButton(R.string.acoustic_export_csv, UiComponents.ActionRole.SECONDARY) {
            exportResult()
        }
        excitationButton = actionButton(R.string.acoustic_room_excitation_play, UiComponents.ActionRole.SECONDARY) {
            onExcitationToggle()
        }
        signalButton = actionButton(R.string.acoustic_room_excitation_signal_pink, UiComponents.ActionRole.NEUTRAL) {
            onSignalToggle()
        }
        val exportWav = actionButton(R.string.acoustic_room_export_wav, UiComponents.ActionRole.SECONDARY) {
            exportExcitationWav()
        }
        addButtonRow(startButton)
        addButtonRow(clear, export)
        addButtonRow(excitationButton, exportWav)
        addButtonRow(signalButton)
        descriptionView(R.string.acoustic_room_excitation_note)
        addStatusLine()
        descriptionView(R.string.acoustic_room_chart_caption)
        val chart = RoomSpectrumView(this).apply {
            background = UiStyle.controlBackground(
                this@RoomModesActivity,
                fillRes = R.color.panel,
                strokeRes = R.color.divider,
                radiusDp = 10,
            )
            contentDescription = getString(R.string.acoustic_room_chart_caption)
        }
        column.addView(
            chart,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(180),
            ).apply { topMargin = dp(4) },
        )
        chartView = chart
        sectionTitle(R.string.acoustic_results_title)
        resultContainer = sectionContainer()
    }

    override fun onReady() {
        showStatus(getString(R.string.acoustic_results_empty))
    }

    override fun onPause() {
        stopExcitation()
        super.onPause()
    }

    /** Prominent prep guidance: phone speakers rarely cover <200 Hz; source/mic placement. */
    private fun addGuidePanel() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiStyle.controlBackground(
                this@RoomModesActivity,
                fillRes = R.color.panel,
                strokeRes = R.color.divider,
                radiusDp = 10,
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val guide = TextView(this).apply {
            text = getString(R.string.acoustic_room_guide)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(R.color.text_primary))
            setLineSpacing(dp(2).toFloat(), 1.15f)
        }
        guideStatusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
            text = getString(R.string.acoustic_room_guide_no_result)
        }
        panel.addView(guide)
        panel.addView(guideStatusView)
        column.addView(
            panel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(6)
            },
        )
    }

    private fun updateGuideStatus(value: RoomModeResult?) {
        guideStatusView.text = if (value == null) {
            getString(R.string.acoustic_room_guide_no_result)
        } else {
            getString(
                R.string.acoustic_room_guide_measured,
                value.modeCount,
                AcousticReadout.db(value.noiseFloorDb),
            )
        }
    }

    private fun onExcitationToggle() {
        if (excitationPlayer.isPlaying) {
            stopExcitation()
        } else {
            startExcitation()
        }
    }

    private fun startExcitation() {
        val played = excitationPlayer.play { RoomExcitation.renderer(excitationSignal, SAMPLE_RATE) }
        if (played) {
            excitationButton.setText(R.string.acoustic_room_excitation_stop)
        } else {
            excitationButton.setText(R.string.acoustic_room_excitation_play)
            Toast.makeText(this, R.string.acoustic_room_excitation_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopExcitation() {
        excitationPlayer.stop()
        excitationButton.setText(R.string.acoustic_room_excitation_play)
    }

    private fun onSignalToggle() {
        excitationSignal = if (excitationSignal == RoomExcitationSignal.PINK_NOISE) {
            RoomExcitationSignal.SWEEP
        } else {
            RoomExcitationSignal.PINK_NOISE
        }
        signalButton.setText(
            if (excitationSignal == RoomExcitationSignal.PINK_NOISE) {
                R.string.acoustic_room_excitation_signal_pink
            } else {
                R.string.acoustic_room_excitation_signal_sweep
            },
        )
        if (excitationPlayer.isPlaying) {
            excitationPlayer.stop()
            startExcitation()
        }
    }

    private fun exportExcitationWav() {
        pendingWavSignal = excitationSignal
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("audio/wav")
            .putExtra(Intent.EXTRA_TITLE, RoomExcitation.wavFileName(System.currentTimeMillis()))
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_EXPORT_WAV)
        } catch (e: ActivityNotFoundException) {
            pendingWavSignal = null
            Toast.makeText(this, R.string.acoustic_room_export_wav_failed, Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT_WAV) return
        val signal = pendingWavSignal
        pendingWavSignal = null
        if (resultCode != RESULT_OK) return
        val uri = data?.data
        if (signal == null || uri == null || !SafUris.isAllowed(uri)) {
            Toast.makeText(this, R.string.acoustic_room_export_wav_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val resolver = contentResolver
        val thread = Thread({
            val written = try {
                val out = SafUris.openOutput(resolver, uri)
                if (out == null) {
                    false
                } else {
                    out.use { RoomExcitation.writeWav(it, signal) }
                    true
                }
            } catch (e: Exception) {
                false
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                Toast.makeText(
                    this@RoomModesActivity,
                    if (written) {
                        R.string.acoustic_room_export_wav_done
                    } else {
                        R.string.acoustic_room_export_wav_failed
                    },
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }, "RoomExcitationWav")
        thread.isDaemon = true
        thread.start()
    }

    private fun onStartStop() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = true)
            return
        }
        if (busy) {
            showActiveStatus(getString(R.string.acoustic_analyzing))
            return
        }
        requestMicrophoneOrStart { beginCapture() }
    }

    private fun beginCapture() {
        generation++
        result = null
        segments = 0
        capturedSamples = 0L
        renderResult(null)
        accumulator = RoomModeAccumulator(SAMPLE_RATE, options)
        startButton.setText(R.string.tools_stop)
        val started = startAudioCapture { floats, count -> onBlock(floats, count) }
        if (!started) {
            startButton.setText(R.string.tools_start)
            discardAccumulator()
            return
        }
        showActiveStatus(getString(R.string.acoustic_room_capturing, 0, "0.0"))
        mainHandler.postDelayed(progressRunnable, PROGRESS_INTERVAL_MS)
    }

    /** Runs on the capture thread; never holds raw samples beyond the block. */
    private fun onBlock(floats: FloatArray, count: Int) {
        capturedSamples += count
        val acc = accumulator ?: return
        val added = acc.feed(floats, 0, count)
        if (added > 0) segments += added
    }

    override fun onCaptureStopped(analyze: Boolean) {
        stopExcitation()
        mainHandler.removeCallbacks(progressRunnable)
        startButton.setText(R.string.tools_start)
        val acc = accumulator
        accumulator = null
        if (!analyze) {
            acc?.close()
            segments = 0
            capturedSamples = 0L
            return
        }
        if (acc == null) return
        if (acc.segmentCount <= 0) {
            acc.close()
            segments = 0
            capturedSamples = 0L
            showError(getString(R.string.acoustic_room_no_data))
            return
        }
        val gen = generation
        busy = true
        showActiveStatus(getString(R.string.acoustic_analyzing))
        val thread = Thread({
            val outcome = try {
                Result.success(acc.analyze())
            } catch (e: Exception) {
                Result.failure<RoomModeResult>(e)
            } finally {
                runCatching { acc.close() }
            }
            mainHandler.post {
                if (gen != generation || isFinishing || isDestroyed) return@post
                busy = false
                outcome.onSuccess { applyResult(it) }.onFailure {
                    showError(
                        getString(
                            R.string.acoustic_analysis_failed,
                            it.message ?: it.javaClass.simpleName,
                        ),
                    )
                }
            }
        }, "RoomModesAnalysis")
        thread.isDaemon = true
        thread.start()
    }

    private fun applyResult(value: RoomModeResult) {
        result = value
        renderResult(value)
        showStatus(getString(R.string.tools_status_stopped))
    }

    private fun renderResult(value: RoomModeResult?) {
        chartView?.update(value, options.searchMinHz, options.searchMaxHz)
        updateGuideStatus(value)
        val box = resultContainer ?: return
        box.removeAllViews()
        if (value == null) return
        val summary = getString(
            R.string.acoustic_room_summary,
            value.segmentCount,
            AcousticReadout.hz(value.binWidthHz, 1),
            AcousticReadout.db(value.noiseFloorDb),
            value.modeCount,
        )
        box.addView(metaLine(summary))
        if (value.modes.isEmpty()) {
            box.addView(metaLine(getString(R.string.acoustic_room_no_modes)))
        } else {
            renderModeTable(box, value)
        }
        if (RoomExcitationHint.shouldHint(value)) {
            val hint = metaLine(getString(R.string.acoustic_room_weak_excitation))
            hint.setTextColor(color(R.color.max_hold))
            box.addView(hint)
        }
    }

    private fun renderModeTable(box: LinearLayout, value: RoomModeResult) {
        val weights = listOf(1f, 1f, 0.7f, 0.9f, 1.1f)
        addTableRow(
            box,
            listOf(
                getString(R.string.acoustic_room_col_hz),
                getString(R.string.acoustic_room_col_level),
                getString(R.string.acoustic_room_col_q),
                getString(R.string.acoustic_room_col_bandwidth),
                getString(R.string.acoustic_room_col_note),
            ),
            weights,
            header = true,
        )
        for (mode in value.modesByLevel()) {
            addTableRow(
                box,
                listOf(
                    AcousticReadout.hz(mode.frequencyHz),
                    AcousticReadout.db(mode.levelDb),
                    AcousticReadout.hz(mode.q),
                    AcousticReadout.hz(mode.bandwidthHz),
                    if (mode.resolutionLimited) {
                        getString(R.string.acoustic_room_res_limited)
                    } else {
                        AcousticReadout.PLACEHOLDER
                    },
                ),
                weights,
            )
        }
    }

    private fun clearResults() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = false)
        }
        mainHandler.removeCallbacks(progressRunnable)
        generation++
        busy = false
        result = null
        renderResult(null)
        showStatus(getString(R.string.tools_status_stopped))
    }

    private fun exportResult() {
        val value = result
        if (value == null) {
            Toast.makeText(this, R.string.acoustic_export_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        exportCsv(
            "room-modes",
            AcousticCsv.roomModes(value, SAMPLE_RATE, options.fftSize, System.currentTimeMillis()),
        )
    }

    private fun discardAccumulator() {
        accumulator?.let { runCatching { it.close() } }
        accumulator = null
    }

    override fun onDestroyCleanup() {
        stopExcitation()
        excitationPlayer.close()
        mainHandler.removeCallbacks(progressRunnable)
        generation++
        busy = false
        result = null
        discardAccumulator()
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 250L
        const val REQUEST_EXPORT_WAV = 4110
    }
}

/**
 * Minimal line chart of the averaged room spectrum: linear 20–300 Hz axis,
 * theme grid, accent trace and peak-coloured markers at each detected mode.
 * Redrawn from the last [RoomModeResult]; clears to an empty grid when null.
 */
private class RoomSpectrumView(context: Context) : View(context) {
    @Suppress("unused")
    constructor(context: Context, attrs: AttributeSet?) : this(context)

    private val density = resources.displayMetrics.density
    private var result: RoomModeResult? = null
    private var searchMinHz = 20f
    private var searchMaxHz = 300f

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.divider)
        strokeWidth = max(1f, density)
        style = Paint.Style.STROKE
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.accent)
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        strokeWidth = max(1f, density)
        style = Paint.Style.STROKE
    }
    private val markerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_secondary)
        textSize = 10f * density
    }
    private val tracePath = Path()

    fun update(value: RoomModeResult?, minHz: Float, maxHz: Float) {
        result = value
        searchMinHz = minHz
        searchMaxHz = maxHz
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val plotLeft = 8f * density
        val plotRight = w - 8f * density
        val plotTop = 8f * density
        val plotBottom = h - 18f * density
        if (plotRight <= plotLeft || plotBottom <= plotTop) return

        fun xOf(freqHz: Float): Float =
            plotLeft + (freqHz - searchMinHz) / (searchMaxHz - searchMinHz) * (plotRight - plotLeft)

        for (freq in GRID_FREQUENCIES) {
            if (freq < searchMinHz || freq > searchMaxHz) continue
            val x = xOf(freq)
            canvas.drawLine(x, plotTop, x, plotBottom, gridPaint)
        }
        for (i in 0..4) {
            val y = plotTop + (plotBottom - plotTop) * i / 4f
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
        }
        canvas.drawText("20 Hz", plotLeft, h - 5f * density, labelPaint)
        val endLabel = "300 Hz"
        canvas.drawText(
            endLabel,
            plotRight - labelPaint.measureText(endLabel),
            h - 5f * density,
            labelPaint,
        )

        val value = result ?: return
        val spectrum = value.averagedSpectrumDb
        if (spectrum.isEmpty() || value.binWidthHz <= 0f) return
        val firstBin = max(0, floor(searchMinHz / value.binWidthHz).toInt())
        val lastBin = minOf(spectrum.size - 1, floor(searchMaxHz / value.binWidthHz).toInt())
        if (lastBin < firstBin) return
        var minDb = Float.MAX_VALUE
        var maxDb = -Float.MAX_VALUE
        for (i in firstBin..lastBin) {
            val v = spectrum[i]
            if (!v.isFinite()) continue
            if (v < minDb) minDb = v
            if (v > maxDb) maxDb = v
        }
        if (maxDb < minDb) return
        val span = max(6f, maxDb - minDb)
        val low = minDb - span * 0.05f
        val high = maxDb + span * 0.05f

        fun yOf(levelDb: Float): Float =
            plotBottom - (levelDb - low) / (high - low) * (plotBottom - plotTop)

        val path = tracePath
        path.reset()
        var started = false
        for (i in firstBin..lastBin) {
            val v = spectrum[i]
            if (!v.isFinite()) {
                started = false
                continue
            }
            val x = xOf(i * value.binWidthHz)
            val y = yOf(v)
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
        canvas.drawPath(path, tracePaint)

        for (mode in value.modes) {
            if (mode.frequencyHz < searchMinHz || mode.frequencyHz > searchMaxHz) continue
            val x = xOf(mode.frequencyHz)
            canvas.drawLine(x, plotTop, x, plotBottom, markerPaint)
            canvas.drawCircle(x, yOf(mode.levelDb), 3f * density, markerFill)
        }
    }

    private companion object {
        val GRID_FREQUENCIES = floatArrayOf(20f, 100f, 200f, 300f)
    }
}
