package dev.spectralog.app

import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import dev.spectralog.R
import dev.spectralog.core.acoustics.Rt60Analyzer
import dev.spectralog.core.acoustics.Rt60Options
import dev.spectralog.core.acoustics.Rt60Result
import java.util.Locale

/**
 * RT60 reverberation time screen. Records up to [Rt60Options.maxAnalysisSeconds]
 * of microphone input (10 s) while the user makes a short excitation sound and
 * then stays quiet; [Rt60Analyzer] detects the decay start and fits EDT, T20
 * and T30 for the 125 Hz–4 kHz octave bands. Recording runs on the shared
 * daemon capture thread, the band analysis on a one-shot daemon thread, and
 * only the final table is rendered on the main thread.
 */
class Rt60Activity : AcousticMeasurementActivity() {

    override val titleRes: Int = R.string.tools_item_rt60

    private val options = Rt60Options()
    private val maxSamples = (options.maxAnalysisSeconds * SAMPLE_RATE).toInt()
    private val minSamples = SAMPLE_RATE / 2
    private var samples = FloatArray(maxSamples)

    @Volatile
    private var recorded = 0
    private var result: Rt60Result? = null
    private var resultContainer: LinearLayout? = null
    private lateinit var startButton: Button

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!isCapturing) return
            val elapsed = String.format(Locale.US, "%.1f", recorded.toFloat() / SAMPLE_RATE)
            showActiveStatus(
                getString(
                    R.string.acoustic_rt60_capturing,
                    elapsed,
                    options.maxAnalysisSeconds.toInt(),
                ),
            )
            mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    override fun buildContent() {
        descriptionView(R.string.acoustic_rt60_description)
        descriptionView(R.string.acoustic_rt60_note)
        descriptionView(
            R.string.acoustic_rt60_low_confidence_note,
            AcousticReadout.rSquared(Rt60Readout.MIN_R_SQUARED),
        )
        startButton = actionButton(R.string.tools_start, UiComponents.ActionRole.PRIMARY) {
            onStartStop()
        }
        val clear = actionButton(R.string.acoustic_clear, UiComponents.ActionRole.NEUTRAL) {
            clearResults()
        }
        val export = actionButton(R.string.acoustic_export_csv, UiComponents.ActionRole.SECONDARY) {
            exportResult()
        }
        addButtonRow(startButton)
        addButtonRow(clear, export)
        addStatusLine()
        sectionTitle(R.string.acoustic_results_title)
        resultContainer = sectionContainer()
    }

    override fun onReady() {
        showStatus(getString(R.string.acoustic_results_empty))
    }

    private fun onStartStop() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = true)
            return
        }
        requestMicrophoneOrStart { beginCapture() }
    }

    private fun beginCapture() {
        recorded = 0
        result = null
        renderResult(null)
        startButton.setText(R.string.tools_stop)
        val started = startAudioCapture { floats, count -> collect(floats, count) }
        if (!started) {
            startButton.setText(R.string.tools_start)
            return
        }
        showActiveStatus(
            getString(
                R.string.acoustic_rt60_capturing,
                "0.0",
                options.maxAnalysisSeconds.toInt(),
            ),
        )
        mainHandler.postDelayed(progressRunnable, PROGRESS_INTERVAL_MS)
    }

    /** Runs on the capture thread; copies only what fits in the 10 s window. */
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
        startButton.setText(R.string.tools_start)
        if (!analyze) {
            recorded = 0
            return
        }
        if (recorded < minSamples) {
            recorded = 0
            showError(getString(R.string.acoustic_rt60_too_short))
            return
        }
        analyzeCapture()
    }

    private fun analyzeCapture() {
        val count = recorded
        recorded = 0
        val copy = samples.copyOf(count)
        showActiveStatus(getString(R.string.acoustic_analyzing))
        val thread = Thread({
            val outcome = try {
                Result.success(Rt60Analyzer.analyze(copy, SAMPLE_RATE, options = options))
            } catch (e: Exception) {
                Result.failure<Rt60Result>(e)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                outcome.onSuccess { applyResult(it, count) }.onFailure {
                    showError(
                        getString(
                            R.string.acoustic_analysis_failed,
                            it.message ?: it.javaClass.simpleName,
                        ),
                    )
                }
            }
        }, "Rt60Analysis")
        thread.isDaemon = true
        thread.start()
    }

    private fun applyResult(value: Rt60Result, analyzedSamples: Int) {
        result = value
        renderResult(value)
        showStatus(
            getString(
                R.string.acoustic_rt60_summary,
                analyzedSamples,
                SAMPLE_RATE.toString(),
                value.bands.size,
            ),
        )
    }

    private fun renderResult(value: Rt60Result?) {
        val box = resultContainer ?: return
        box.removeAllViews()
        if (value == null) return
        val startSeconds = AcousticReadout.seconds(
            value.startSample.toFloat() / value.sampleRate,
            3,
        )
        val startLine = if (value.startDetected) {
            getString(R.string.acoustic_rt60_decay_start, startSeconds)
        } else {
            getString(R.string.acoustic_rt60_decay_start_fallback, startSeconds)
        }
        box.addView(metaLine(startLine))
        val weights = listOf(1.4f, 1f, 1f, 1f, 0.9f, 1.15f)
        addTableRow(
            box,
            listOf(
                getString(R.string.acoustic_rt60_col_band),
                getString(R.string.acoustic_rt60_col_edt),
                getString(R.string.acoustic_rt60_col_t20),
                getString(R.string.acoustic_rt60_col_t30),
                getString(R.string.acoustic_rt60_col_r2),
                getString(R.string.acoustic_rt60_col_range),
            ),
            weights,
            header = true,
        )
        for (band in value.bands) {
            // Show the R² of the longest available fit (T30 preferred).
            val r2 = band.t30RSquared ?: band.t20RSquared ?: band.edtRSquared
            addTableRow(
                box,
                listOf(
                    AcousticReadout.bandLabel(band.centerHz),
                    Rt60Readout.seconds(band.edtSeconds, band.edtRSquared),
                    Rt60Readout.seconds(band.t20Seconds, band.t20RSquared),
                    Rt60Readout.seconds(band.t30Seconds, band.t30RSquared),
                    AcousticReadout.rSquared(r2),
                    AcousticReadout.db(band.decayRangeDb),
                ),
                weights,
            )
        }
        val lowConfidence = Rt60Readout.lowConfidenceBands(value)
        if (lowConfidence.isNotEmpty()) {
            box.addView(
                metaLine(
                    getString(
                        R.string.acoustic_rt60_low_confidence_bands,
                        AcousticReadout.rSquared(Rt60Readout.MIN_R_SQUARED),
                        lowConfidence.joinToString(", ") { AcousticReadout.bandLabel(it.centerHz) },
                    ),
                ),
            )
        }
    }

    private fun clearResults() {
        if (isCapturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = false)
        }
        mainHandler.removeCallbacks(progressRunnable)
        recorded = 0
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
        exportCsv("rt60", AcousticCsv.rt60(value, System.currentTimeMillis()))
    }

    override fun onDestroyCleanup() {
        mainHandler.removeCallbacks(progressRunnable)
        result = null
        samples = FloatArray(0)
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 100L
    }
}
