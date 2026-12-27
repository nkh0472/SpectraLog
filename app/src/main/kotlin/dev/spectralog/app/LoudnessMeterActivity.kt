package dev.spectralog.app

import android.Manifest
import android.annotation.SuppressLint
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
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.spectralog.R
import dev.spectralog.core.dsp.LoudnessSnapshot

/**
 * Simplified loudness meter: reads the microphone with [AudioRecord], feeds
 * 16-bit PCM into [LoudnessSession] (core BS.1770 meter) and shows the key
 * Integrated / Momentary / Short-term / True peak / integrated RMS values.
 * This is not a certified sound level meter; all values are relative to full scale.
 */
class LoudnessMeterActivity : LocalizedActivity() {

    private lateinit var root: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var startButton: Button
    private lateinit var integratedValue: TextView
    private lateinit var momentaryValue: TextView
    private lateinit var shortTermValue: TextView
    private lateinit var truePeakValue: TextView
    private lateinit var rmsValue: TextView

    private var backCallback: OnBackInvokedCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val session = LoudnessSession(SAMPLE_RATE)

    private var recorder: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile
    private var running = false

    private val updateRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            showSnapshot(session.snapshot())
            mainHandler.postDelayed(this, UPDATE_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        setContentView(root)
        UiTheme.applySystemBars(this, root)
        registerBackCallback()
        clearValues()
        showStopped()
    }

    override fun onResume() {
        super.onResume()
        if (recreateIfLocaleStale()) return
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

        integratedValue = addMetric(column, R.string.tools_loudness_integrated)
        momentaryValue = addMetric(column, R.string.tools_loudness_momentary)
        shortTermValue = addMetric(column, R.string.tools_loudness_short_term)
        truePeakValue = addMetric(column, R.string.tools_loudness_true_peak)
        rmsValue = addMetric(column, R.string.tools_loudness_integrated_rms)

        column.addView(TextView(this).apply {
            text = getString(R.string.tools_loudness_not_certified)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(10), 0, 0)
        })
    }

    private fun addMetric(column: LinearLayout, labelRes: Int): TextView {
        column.addView(TextView(this).apply {
            text = getString(labelRes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(14), 0, 0)
        })
        val value = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(color(R.color.text_primary))
            setPadding(0, dp(2), 0, 0)
        }
        column.addView(value)
        return value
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
        integratedValue.text = LoudnessReadout.PLACEHOLDER
        momentaryValue.text = LoudnessReadout.PLACEHOLDER
        shortTermValue.text = LoudnessReadout.PLACEHOLDER
        truePeakValue.text = LoudnessReadout.PLACEHOLDER
        rmsValue.text = LoudnessReadout.PLACEHOLDER
    }

    private fun showSnapshot(snapshot: LoudnessSnapshot) {
        integratedValue.text = LoudnessReadout.lufs(snapshot.integratedLufs)
        momentaryValue.text = LoudnessReadout.lufs(snapshot.momentaryLufs)
        shortTermValue.text = LoudnessReadout.lufs(snapshot.shortTermLufs)
        truePeakValue.text = LoudnessReadout.dbtp(snapshot.truePeakDb)
        rmsValue.text = LoudnessReadout.dbfs(snapshot.rmsIntegratedDb)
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
    }
}
