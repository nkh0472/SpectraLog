package dev.spectralog.app

import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.spectralog.R
import dev.spectralog.core.acoustics.ThdAnalyzer
import dev.spectralog.core.acoustics.ThdOptions
import dev.spectralog.core.acoustics.ThdResult
import dev.spectralog.core.acoustics.ThdSweepPoint
import java.util.Locale
import kotlin.math.ceil

/**
 * THD / THD+N screen. Captures one second of microphone input (48 kHz, 16-bit
 * PCM) while a steady tone is playing, then runs [ThdAnalyzer] with a flat-top
 * window on a one-shot daemon thread for H2–H10. Results can be appended to an
 * in-memory sweep table via [ThdSweepPoint.from] and exported as CSV. The
 * capture thread only copies samples into a fixed buffer; the analysis never
 * touches views and the main thread renders the final table.
 */
class ThdActivity : AcousticMeasurementActivity() {

    override val titleRes: Int = R.string.tools_item_thd

    private val options = ThdOptions()
    private val maxSamples = (CAPTURE_SECONDS * SAMPLE_RATE).toInt()
    private val minSummarySamples = SAMPLE_RATE / 20
    private var samples = FloatArray(maxSamples)

    @Volatile
    private var recorded = 0

    /** Fundamental of the running capture, captured from the text field. */
    private var captureFundamental = 0f
    private var result: ThdResult? = null
    private val sweepPoints = ArrayList<ThdSweepPoint>()
    private var generation = 0

    private lateinit var fundamentalField: EditText
    private lateinit var startButton: Button
    private var resultContainer: LinearLayout? = null
    private var sweepContainer: LinearLayout? = null

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!isCapturing) return
            val elapsed = String.format(Locale.US, "%.1f", recorded.toFloat() / SAMPLE_RATE)
            showActiveStatus(
                getString(
                    R.string.acoustic_thd_capturing,
                    elapsed,
                    String.format(Locale.US, "%.1f", CAPTURE_SECONDS),
                ),
            )
            mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    override fun buildContent() {
        descriptionView(R.string.acoustic_thd_description)
        descriptionView(R.string.acoustic_thd_unmeasurable_note)
        sectionTitle(R.string.acoustic_thd_fundamental_label)
        fundamentalField = UiComponents.numericField(
            this,
            initial = DEFAULT_FUNDAMENTAL,
            hint = null,
            signed = false,
            decimal = true,
        )
        column.addView(
            fundamentalField,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )
        startButton = actionButton(R.string.tools_start, UiComponents.ActionRole.PRIMARY) {
            onStartStop()
        }
        val addSweep = actionButton(
            R.string.acoustic_thd_add_to_sweep,
            UiComponents.ActionRole.SECONDARY,
        ) { addCurrentToSweep() }
        val clear = actionButton(R.string.acoustic_clear, UiComponents.ActionRole.NEUTRAL) {
            clearAll()
        }
        val export = actionButton(R.string.acoustic_export_csv, UiComponents.ActionRole.SECONDARY) {
            exportSweep()
        }
        addButtonRow(startButton, addSweep)
        addButtonRow(clear, export)
        addStatusLine()
        sectionTitle(R.string.acoustic_thd_result_title)
        resultContainer = sectionContainer()
        sectionTitle(R.string.acoustic_thd_sweep_title)
        sweepContainer = sectionContainer()
    }

    override fun onReady() {
        renderSweep()
        showStatus(getString(R.string.acoustic_results_empty))
    }

    private fun onStartStop() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = true)
            return
        }
        val hz = validateFundamental() ?: return
        requestMicrophoneOrStart { beginCapture(hz) }
    }

    /** Parses and validates the field; shows the matching localized error. */
    private fun validateFundamental(): Float? = when (
        val parsed = AcousticInput.parseFundamental(fundamentalField.text.toString(), SAMPLE_RATE)
    ) {
        is FundamentalCheck.Ok -> parsed.hz
        FundamentalCheck.Empty -> {
            showError(getString(R.string.acoustic_thd_invalid_empty))
            null
        }
        FundamentalCheck.NotANumber -> {
            showError(getString(R.string.acoustic_thd_invalid_number))
            null
        }
        is FundamentalCheck.OutOfRange -> {
            showError(
                getString(
                    R.string.acoustic_thd_invalid_range,
                    AcousticReadout.hz(parsed.minHz, 0),
                    AcousticReadout.hz(parsed.maxHz, 0),
                ),
            )
            null
        }
        is FundamentalCheck.AboveNyquist -> {
            showError(
                getString(
                    R.string.acoustic_thd_above_nyquist,
                    AcousticReadout.hz(parsed.nyquistHz, 0),
                ),
            )
            null
        }
    }

    private fun beginCapture(hz: Float) {
        generation++
        recorded = 0
        captureFundamental = hz
        result = null
        renderResult(null)
        fundamentalField.isEnabled = false
        startButton.setText(R.string.tools_stop)
        val started = startAudioCapture { floats, count -> collect(floats, count) }
        if (!started) {
            fundamentalField.isEnabled = true
            startButton.setText(R.string.tools_start)
            return
        }
        showActiveStatus(
            getString(
                R.string.acoustic_thd_capturing,
                "0.0",
                String.format(Locale.US, "%.1f", CAPTURE_SECONDS),
            ),
        )
        mainHandler.postDelayed(progressRunnable, PROGRESS_INTERVAL_MS)
    }

    /** Runs on the capture thread; copies only what fits in the 1 s window. */
    private fun collect(floats: FloatArray, count: Int) {
        val remain = maxSamples - recorded
        if (remain <= 0) return
        val take = minOf(count, remain)
        System.arraycopy(floats, 0, samples, recorded, take)
        recorded += take
        if (recorded >= maxSamples) mainHandler.post { finishCapture() }
    }

    private fun finishCapture() {
        if (!isCapturing) return
        stopAudioCapture()
        onCaptureStopped(analyze = true)
    }

    override fun onCaptureStopped(analyze: Boolean) {
        mainHandler.removeCallbacks(progressRunnable)
        fundamentalField.isEnabled = true
        startButton.setText(R.string.tools_start)
        if (!analyze) {
            recorded = 0
            return
        }
        val count = recorded
        recorded = 0
        if (count <= 0) return
        val hz = captureFundamental
        val minCyclesSamples = ceil(
            (ThdAnalyzer.MIN_CYCLES * SAMPLE_RATE / hz).toDouble(),
        ).toInt()
        if (count < minCyclesSamples || count < minSummarySamples) {
            showError(getString(R.string.acoustic_thd_too_short))
            return
        }
        analyzeCapture(count, hz)
    }

    private fun analyzeCapture(count: Int, hz: Float) {
        val copy = samples.copyOf(count)
        val expected = generation
        showActiveStatus(getString(R.string.acoustic_analyzing))
        val thread = Thread({
            val outcome = try {
                Result.success(ThdAnalyzer.analyze(copy, SAMPLE_RATE, hz, options))
            } catch (e: Exception) {
                Result.failure<ThdResult>(e)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || expected != generation) return@post
                outcome.onSuccess { applyResult(it) }.onFailure {
                    showError(
                        getString(
                            R.string.acoustic_analysis_failed,
                            it.message ?: it.javaClass.simpleName,
                        ),
                    )
                }
            }
        }, "ThdAnalysis")
        thread.isDaemon = true
        thread.start()
    }

    private fun applyResult(value: ThdResult) {
        result = value
        renderResult(value)
        val cycles = (value.fundamentalHz * value.sampleCount / value.sampleRate).toInt()
        showStatus(
            getString(
                R.string.acoustic_thd_summary,
                value.sampleCount,
                value.sampleRate.toString(),
                cycles,
            ),
        )
    }

    private fun renderResult(value: ThdResult?) {
        val box = resultContainer ?: return
        box.removeAllViews()
        if (value == null) {
            box.addView(metaLine(getString(R.string.acoustic_results_empty)))
            return
        }
        box.addView(
            metaLine(
                getString(
                    R.string.acoustic_thd_fundamental_line,
                    AcousticReadout.hz(value.fundamentalHz, 1),
                    AcousticReadout.db(value.fundamentalLevelDb, 1),
                    AcousticReadout.amplitude(value.fundamentalAmplitude, 4),
                ),
            ),
        )
        box.addView(
            metaLine(
                getString(
                    R.string.acoustic_thd_line,
                    "THD",
                    AcousticReadout.thdPercentWithDb(value.thdPercent, value.thdDb),
                ),
            ),
        )
        box.addView(
            metaLine(
                getString(
                    R.string.acoustic_thd_line,
                    "THD+N",
                    AcousticReadout.thdPercentWithDb(value.thdPlusNoisePercent, value.thdPlusNoiseDb),
                ),
            ),
        )
        box.addView(boxHeading(R.string.acoustic_thd_harmonic_title))
        val weights = listOf(0.7f, 1.2f, 1.1f, 1.15f)
        addTableRow(
            box,
            listOf(
                getString(R.string.acoustic_thd_col_harmonic),
                getString(R.string.acoustic_thd_col_frequency),
                getString(R.string.acoustic_room_col_level),
                getString(R.string.acoustic_thd_col_amplitude),
            ),
            weights,
            header = true,
        )
        for (harmonic in value.harmonics) {
            if (harmonic.order < 2) continue
            addTableRow(
                box,
                listOf(
                    getString(R.string.acoustic_thd_harmonic_label, harmonic.order),
                    AcousticReadout.hz(harmonic.frequencyHz, 1),
                    AcousticReadout.db(harmonic.levelDb, 1),
                    AcousticReadout.amplitude(harmonic.amplitude, 5),
                ),
                weights,
            )
        }
    }

    private fun renderSweep() {
        val box = sweepContainer ?: return
        box.removeAllViews()
        if (sweepPoints.isEmpty()) {
            box.addView(metaLine(getString(R.string.acoustic_thd_sweep_empty)))
            return
        }
        box.addView(metaLine(getString(R.string.acoustic_thd_sweep_summary, sweepPoints.size)))
        val weights = listOf(1.3f, 1f, 1f)
        addTableRow(
            box,
            listOf(
                getString(R.string.acoustic_thd_col_frequency),
                getString(R.string.acoustic_thd_sweep_col_thd),
                getString(R.string.acoustic_thd_sweep_col_thdn),
            ),
            weights,
            header = true,
        )
        for (point in sweepPoints) {
            addTableRow(
                box,
                listOf(
                    AcousticReadout.hz(point.frequencyHz, 1),
                    AcousticReadout.percent(point.thdPercent),
                    AcousticReadout.percent(point.thdPlusNoisePercent),
                ),
                weights,
            )
        }
    }

    private fun boxHeading(resId: Int): TextView = TextView(this).apply {
        text = getString(resId)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(null, android.graphics.Typeface.BOLD)
        setTextColor(color(R.color.text_primary))
        setPadding(0, dp(8), 0, 0)
    }

    private fun addCurrentToSweep() {
        val value = result
        if (value == null) {
            showError(getString(R.string.acoustic_thd_need_result))
            return
        }
        if (sweepPoints.size >= MAX_SWEEP_POINTS) {
            showError(getString(R.string.acoustic_thd_sweep_full, MAX_SWEEP_POINTS))
            return
        }
        val point = ThdSweepPoint.from(value)
        sweepPoints.add(point)
        renderSweep()
        showStatus(getString(R.string.acoustic_thd_added, AcousticReadout.hz(point.frequencyHz, 1)))
    }

    private fun clearAll() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = false)
        }
        mainHandler.removeCallbacks(progressRunnable)
        generation++
        recorded = 0
        result = null
        sweepPoints.clear()
        fundamentalField.isEnabled = true
        startButton.setText(R.string.tools_start)
        renderResult(null)
        renderSweep()
        showStatus(getString(R.string.acoustic_thd_cleared))
    }

    private fun exportSweep() {
        if (sweepPoints.isEmpty()) {
            Toast.makeText(this, R.string.acoustic_export_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val csv = AcousticCsv.thdSweep(
            sweepPoints.toList(),
            SAMPLE_RATE,
            options.maxHarmonic,
            System.currentTimeMillis(),
        )
        exportCsv("thd-sweep", csv)
    }

    override fun onDestroyCleanup() {
        mainHandler.removeCallbacks(progressRunnable)
        generation++
        recorded = 0
        result = null
        sweepPoints.clear()
        samples = FloatArray(0)
    }

    private companion object {
        const val CAPTURE_SECONDS = 1.0f
        const val DEFAULT_FUNDAMENTAL = "1000"
        const val MAX_SWEEP_POINTS = 200
        const val PROGRESS_INTERVAL_MS = 100L
    }
}
