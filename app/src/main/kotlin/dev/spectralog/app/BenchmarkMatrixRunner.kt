package dev.spectralog.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import dev.spectralog.BuildConfig
import dev.spectralog.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Runs the vNext benchmark matrix from the device check screen and saves the
 * TSV result to the app's external files directory (or internal files dir when
 * external storage is unavailable). Like [BenchmarkRunner], it only uses the
 * benchmark path and never runs during a normal analysis session.
 */
class BenchmarkMatrixRunner(private val activity: Activity) {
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
        val meta = BenchmarkMatrix.MatrixMeta(
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            android = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            appVersion = BuildConfig.VERSION_NAME,
            gitHash = BuildConfig.GIT_HASH,
            buildDate = BuildConfig.BUILD_DATE,
            debugBuild = BuildConfig.DEBUG,
            timestampMs = System.currentTimeMillis(),
        )
        val progressView = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            addView(ProgressBar(activity))
            addView(TextView(activity).apply {
                text = activity.getString(R.string.benchmark_matrix_running)
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
        }
        val progressDialog = UiComponents.builder(activity)
            .setTitle(R.string.benchmark_matrix_running)
            .setView(progressView)
            .setCancelable(false)
            .create()
        dialog = progressDialog
        progressDialog.show()
        var result: BenchmarkMatrix.Result? = null
        var error: String? = null
        val worker = Thread({
            try {
                result = BenchmarkMatrix.run(
                    settings = snapshot,
                    isCancelled = { Thread.currentThread().isInterrupted },
                    meta = meta,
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
                        .setTitle(R.string.benchmark_matrix_result_title)
                        .setMessage(activity.getString(R.string.benchmark_matrix_error, message))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }, "analysis-benchmark-matrix")
        thread = worker
        worker.start()
    }

    fun destroy() {
        thread?.interrupt()
        thread = null
        dialog?.dismiss()
        dialog = null
    }

    private fun showResult(result: BenchmarkMatrix.Result) {
        val savedPath = saveTsv(result.text)
        val message = buildString {
            append(activity.getString(R.string.benchmark_matrix_summary, result.entries.size, result.stageEntries.size))
            if (savedPath != null) {
                append('\n')
                append(activity.getString(R.string.benchmark_matrix_saved, savedPath))
            } else {
                append('\n')
                append(activity.getString(R.string.benchmark_matrix_save_failed))
            }
        }
        val view = TextView(activity).apply {
            text = result.text
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val scroll = ScrollView(activity).apply { addView(view) }
        UiComponents.builder(activity)
            .setTitle(R.string.benchmark_matrix_result_title)
            .setMessage(message)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun saveTsv(text: String): String? {
        return try {
            val dir = activity.getExternalFilesDir(null) ?: activity.filesDir
            if (!dir.exists() && !dir.mkdirs()) return null
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "benchmark-matrix-$stamp.tsv")
            file.writeText(text, Charsets.UTF_8)
            file.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(activity, res)
}
