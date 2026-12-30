package dev.spectralog.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import dev.spectralog.R
import dev.spectralog.core.dsp.AnalysisMode

/**
 * Runs the synthetic analysis benchmark and shows its progress and results.
 *
 * Extracted from Settings so the benchmark button can live inside the device
 * check screen without that screen needing the settings configuration.
 */
class BenchmarkRunner(private val activity: Activity) {
    private var thread: Thread? = null
    private var dialog: AlertDialog? = null

    fun start() {
        if (AnalysisSession.isActive()) {
            UiComponents.builder(activity)
                .setTitle(R.string.pref_benchmark)
                .setMessage(R.string.benchmark_stop_first)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        if (thread?.isAlive == true) return
        val snapshot = Benchmark.Settings.fromConfig(AppPrefs.load(activity))
        val progressView = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            addView(ProgressBar(activity))
            addView(TextView(activity).apply {
                text = activity.getString(R.string.benchmark_wait)
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
        }
        val progressDialog = UiComponents.builder(activity)
            .setTitle(R.string.benchmark_running)
            .setView(progressView)
            .setCancelable(false)
            .create()
        dialog = progressDialog
        progressDialog.show()
        var result: Benchmark.Result? = null
        var error: String? = null
        val worker = Thread({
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
            activity.runOnUiThread {
                dialog?.dismiss()
                dialog = null
                thread = null
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val res = result
                val message = error
                when {
                    res != null -> showResult(res)
                    message != null -> UiComponents.builder(activity)
                        .setTitle(R.string.benchmark_result_title)
                        .setMessage(activity.getString(R.string.benchmark_error, message))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }, "analysis-benchmark")
        thread = worker
        worker.start()
    }

    fun destroy() {
        thread?.interrupt()
        thread = null
        dialog?.dismiss()
        dialog = null
    }

    private fun showResult(result: Benchmark.Result) {
        val text = StringBuilder()
        text.append(activity.getString(R.string.benchmark_result_scope, result.sampleRate))
        text.append("\n\n")
        for (entry in result.cases) {
            val baseLabel = if (entry.analysisMode == AnalysisMode.FFT) {
                "FFT ${entry.fftSize}"
            } else {
                UiLabels.analysisMode(activity, entry.analysisMode)
            }
            val label = if (entry.selected) {
                activity.getString(R.string.benchmark_selected_label, baseLabel)
            } else {
                baseLabel
            }
            text.append(label).append('\n')
            if (entry.analysisMode == AnalysisMode.FFT) {
                text.append(
                    activity.getString(
                        R.string.benchmark_case_fft_settings,
                        UiLabels.window(activity, entry.window),
                        activity.getString(if (entry.subtractDc) R.string.diagram_on else R.string.diagram_off),
                    ),
                ).append('\n')
                text.append(
                    activity.getString(
                        R.string.benchmark_case_timing_fft,
                        entry.effectiveIntervalMs.toFloat(),
                        entry.updatesPerSecond.toFloat(),
                        (entry.binSpacingHz ?: 0.0).toFloat(),
                        (entry.frameDurationMs ?: 0.0).toFloat(),
                    ),
                ).append('\n')
            } else {
                text.append(
                    activity.getString(
                        R.string.benchmark_case_timing_band,
                        entry.effectiveIntervalMs.toFloat(),
                        entry.updatesPerSecond.toFloat(),
                    ),
                ).append('\n')
            }
            if (entry.hopSamples != Benchmark.requestedHop(entry.sampleRate, entry.intervalMs)) {
                text.append(
                    activity.getString(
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
                    Benchmark.FftBackend.NATIVE -> activity.getString(R.string.benchmark_backend_native)
                    Benchmark.FftBackend.JVM -> activity.getString(R.string.benchmark_backend_jvm)
                    Benchmark.FftBackend.NONE -> null
                }
                if (engine != null) {
                    text.append(activity.getString(R.string.benchmark_backend, engine)).append('\n')
                }
            }
            text.append(
                activity.getString(
                    R.string.benchmark_result_line,
                    entry.averageMs.toFloat(),
                    entry.budgetMs.toFloat(),
                    entry.loadPercent,
                ),
            ).append("\n\n")
        }
        text.append(activity.getString(R.string.benchmark_unmeasured_title)).append('\n')
        for (stage in result.omittedStages) {
            text.append(
                activity.getString(
                    R.string.benchmark_unmeasured_item,
                    stageLabel(stage, result.settings),
                ),
            ).append('\n')
        }
        text.append('\n')
        text.append(activity.getString(R.string.benchmark_result_footer))
        val view = TextView(activity).apply {
            this.text = text.toString()
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val scroll = ScrollView(activity).apply { addView(view) }
        UiComponents.builder(activity)
            .setTitle(R.string.benchmark_result_title)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun stageLabel(stage: Benchmark.Stage, settings: Benchmark.Settings): String =
        when (stage) {
            Benchmark.Stage.AUDIO_INPUT -> activity.getString(R.string.benchmark_stage_audio_input)
            Benchmark.Stage.FILTER -> activity.getString(
                R.string.benchmark_stage_with_detail,
                activity.getString(R.string.pref_filter),
                UiLabels.filter(activity, settings.filter),
            )
            Benchmark.Stage.SPECTRUM_AVERAGING -> activity.getString(
                R.string.benchmark_stage_with_detail,
                activity.getString(R.string.pref_spectrum_averaging),
                UiLabels.spectrumAveraging(activity, settings.spectrumAveraging),
            )
            Benchmark.Stage.MIC_CORRECTION -> activity.getString(R.string.pref_mic_correction)
            Benchmark.Stage.WEIGHTING -> activity.getString(R.string.pref_show_weighting)
            Benchmark.Stage.TUNER_PITCH -> activity.getString(R.string.pref_show_tuner)
            Benchmark.Stage.WAVEFORM -> activity.getString(R.string.scope_label)
            Benchmark.Stage.TRIGGERED_GATE -> activity.getString(R.string.pref_triggered_recording)
            Benchmark.Stage.FILE_IO -> activity.getString(R.string.benchmark_stage_file_io)
            Benchmark.Stage.RENDERING -> activity.getString(R.string.benchmark_stage_rendering)
        }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(activity, res)
}
