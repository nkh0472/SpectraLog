package dev.spectralog.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.spectralog.R
import java.io.IOException

/**
 * Shared skeleton of the four standalone acoustic measurement screens: top bar
 * with back/title, scrolling content column, status line, microphone capture
 * thread and SAF CSV export. Subclasses build their controls into [column],
 * drive analysis on the capture thread (never the main thread) and release
 * accumulators in [onDestroyCleanup].
 *
 * Capture runs on one daemon thread reading 16-bit PCM from [AudioRecord] and
 * hands normalized floats to the subclass callback. All UI updates happen on
 * the main thread through [mainHandler]; the status line is updated through
 * [showStatus] / [showActiveStatus] / [showError].
 */
abstract class AcousticMeasurementActivity : LocalizedActivity() {

    protected lateinit var root: LinearLayout
    protected lateinit var column: LinearLayout
    protected lateinit var statusView: TextView
    protected val mainHandler = Handler(Looper.getMainLooper())

    private var backCallback: OnBackInvokedCallback? = null
    private var recorder: AudioRecord? = null
    private var captureThread: Thread? = null

    @Volatile
    private var capturing = false
    private var pendingStart: (() -> Unit)? = null
    private var pendingCsv: String? = null

    /** Title shown in the top bar. */
    protected abstract val titleRes: Int

    /** Builds the screen content inside [column]; call [addStatusLine] once. */
    protected abstract fun buildContent()

    /** Called once after the view tree is ready to seed the initial state. */
    protected open fun onReady() {}

    /**
     * Called on the main thread after capture stopped: [analyze] is true when
     * the capture was interrupted (pause) so recorded samples can be finalized,
     * false for navigation/errors where the subclass only resets its state.
     */
    protected open fun onCaptureStopped(analyze: Boolean) {}

    /** Releases analyzers and accumulators; capture is already stopped here. */
    protected open fun onDestroyCleanup() {}

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            text = getString(titleRes)
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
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
        column = LinearLayout(this).apply {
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
        buildContent()
        setContentView(root)
        UiTheme.applySystemBars(this, root)
        registerBackCallback()
        onReady()
    }

    override fun onResume() {
        super.onResume()
        if (recreateIfAppearanceStale()) return
    }

    override fun onPause() {
        super.onPause()
        if (capturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = true)
        }
    }

    override fun onDestroy() {
        stopAudioCapture()
        mainHandler.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        backCallback = null
        onDestroyCleanup()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) handleBack()
    }

    // --------------------------------------------------------------------- UI

    protected fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    protected fun color(res: Int): Int = UiTheme.color(this, res)

    /**
     * Secondary explanation text at the top of a screen.
     *
     * Plain descriptions must not go through [Resources.getString] with format
     * arguments: a literal percent sign in a translated description would be
     * parsed as a format specifier and crash the screen. Description strings
     * that may be formatted escape literal `%` as `%%`; the plain path
     * unescapes them so both paths render the same text.
     */
    protected fun descriptionView(resId: Int, vararg formatArgs: Any): TextView =
        TextView(this).apply {
            text = if (formatArgs.isEmpty()) {
                getString(resId).replace("%%", "%")
            } else {
                getString(resId, *formatArgs)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(R.color.text_secondary))
            setLineSpacing(dp(2).toFloat(), 1.15f)
            setPadding(0, dp(4), 0, dp(4))
        }.also { column.addView(it) }

    /** Bold section heading with a little space above. */
    protected fun sectionTitle(resId: Int): TextView =
        TextView(this).apply {
            text = getString(resId)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(color(R.color.text_primary))
            setPadding(0, dp(4), 0, 0)
        }.also {
            column.addView(
                it,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(12); bottomMargin = dp(4) },
            )
        }

    /** Adds the shared status line to the column. */
    protected fun addStatusLine() {
        column.addView(
            statusView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6); bottomMargin = dp(4) },
        )
    }

    /** Standard filled/outlined action button sized for the measurement screens. */
    protected fun actionButton(
        labelRes: Int,
        role: UiComponents.ActionRole,
        onClick: () -> Unit,
    ): Button = UiComponents.actionButton(
        this,
        getString(labelRes),
        role = role,
        textSizeSp = 15f,
        paddingHDp = 12,
        paddingVDp = 10,
        minHeightDp = 48,
        onClick = onClick,
    )

    /** Lays out [buttons] as one full-width row of equal-width buttons. */
    protected fun addButtonRow(vararg buttons: Button) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = buttons.size.toFloat()
        }
        buttons.forEachIndexed { index, button ->
            val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (index > 0) params.marginStart = dp(6)
            row.addView(button, params)
        }
        column.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(4) },
        )
    }

    /** A simple vertical list container for result tables and labels. */
    protected fun sectionContainer(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiStyle.controlBackground(
            this@AcousticMeasurementActivity,
            fillRes = R.color.panel,
            strokeRes = R.color.divider,
            radiusDp = 10,
        )
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }.also {
        column.addView(
            it,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )
    }

    protected fun showStatus(message: String) {
        statusView.setTextColor(color(R.color.text_secondary))
        statusView.text = message
    }

    /** Small secondary line inside a result box (decay start, notes, metadata). */
    protected fun metaLine(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(color(R.color.text_secondary))
        setPadding(0, dp(2), 0, dp(2))
    }

    /**
     * Adds one weighted table row to [container]. The first column is
     * left-aligned and the rest right-aligned; header cells are smaller and
     * may wrap to two lines so unit suffixes are not truncated on narrow
     * screens. Unavailable values are expected to be passed already formatted
     * as [AcousticReadout.PLACEHOLDER].
     */
    protected fun addTableRow(
        container: LinearLayout,
        cells: List<String>,
        weights: List<Float>,
        header: Boolean = false,
    ) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cells.forEachIndexed { index, value ->
            val cell = TextView(this).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (header) 11f else 13f)
                setTextColor(color(if (header) R.color.text_secondary else R.color.text_primary))
                if (header) setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = if (index == 0) Gravity.START else Gravity.END
                maxLines = if (header) 2 else 1
                if (!header) ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(2), dp(4), dp(2), dp(4))
            }
            row.addView(
                cell,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    weights.getOrElse(index) { 1f },
                ),
            )
        }
        container.addView(
            row,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    protected fun showActiveStatus(message: String) {
        statusView.setTextColor(color(R.color.accent))
        statusView.text = message
    }

    protected fun showError(message: String) {
        statusView.setTextColor(color(R.color.record_red))
        statusView.text = message
    }

    // ---------------------------------------------------------------- capture

    protected val isCapturing: Boolean get() = capturing

    /**
     * Checks for the microphone permission, requesting it when missing. [action]
     * runs once the permission is granted (immediately when it already is).
     */
    protected fun requestMicrophoneOrStart(action: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action()
            return
        }
        pendingStart = action
        showActiveStatus(getString(R.string.acoustic_permission_starting))
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_RECORD_AUDIO) return
        val action = pendingStart
        pendingStart = null
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            action?.invoke()
        } else {
            showError(getString(R.string.acoustic_permission_denied))
        }
    }

    /**
     * Starts the daemon capture thread. [onBlock] runs on that background thread
     * with normalized samples (PCM16 / 32768) and the number of valid samples
     * in the shared scratch buffer; it must not touch views. Returns false and
     * shows an error when the microphone cannot be opened.
     */
    protected fun startAudioCapture(onBlock: (FloatArray, Int) -> Unit): Boolean {
        if (capturing) return false
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showError(getString(R.string.acoustic_permission_denied))
            return false
        }
        val minBufferBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferBytes <= 0) {
            showError(getString(R.string.acoustic_mic_error))
            return false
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
            showError(getString(R.string.acoustic_mic_error))
            return false
        }
        try {
            record.startRecording()
        } catch (e: Exception) {
            runCatching { record.release() }
            showError(getString(R.string.acoustic_mic_error))
            return false
        }
        recorder = record
        capturing = true
        val thread = Thread({
            val pcm = ShortArray(BLOCK_SAMPLES)
            val floats = FloatArray(BLOCK_SAMPLES)
            try {
                while (capturing) {
                    val read = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                    if (read <= 0) {
                        if (capturing) mainHandler.post { handleCaptureFailure() }
                        return@Thread
                    }
                    for (i in 0 until read) floats[i] = pcm[i] / PCM16_SCALE
                    onBlock(floats, read)
                }
            } catch (e: Exception) {
                if (capturing) mainHandler.post { handleCaptureFailure() }
            }
        }, "AcousticCapture")
        thread.isDaemon = true
        captureThread = thread
        thread.start()
        return true
    }

    /** Stops and releases the microphone, waiting briefly for the capture thread. */
    protected fun stopAudioCapture() {
        if (!capturing && recorder == null && captureThread == null) return
        capturing = false
        val record = recorder
        recorder = null
        val thread = captureThread
        captureThread = null
        runCatching { record?.stop() }
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(STOP_JOIN_MS) }
        }
        runCatching { record?.release() }
    }

    private fun handleCaptureFailure() {
        if (!capturing) return
        stopAudioCapture()
        onCaptureStopped(analyze = false)
        showError(getString(R.string.acoustic_mic_error))
    }

    // ------------------------------------------------------------ CSV export

    /**
     * Asks for a SAF destination and writes [content] as CSV. The suggested
     * file name is `spectralog-<prefix>-<timestamp>.csv`.
     */
    protected fun exportCsv(prefix: String, content: String) {
        val now = System.currentTimeMillis()
        pendingCsv = content
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, AcousticCsv.fileName(prefix, now))
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_EXPORT_CSV)
        } catch (e: ActivityNotFoundException) {
            pendingCsv = null
            Toast.makeText(this, R.string.acoustic_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT_CSV) return
        val csv = pendingCsv
        pendingCsv = null
        if (resultCode != RESULT_OK) return
        val uri = data?.data
        if (csv == null || uri == null || !SafUris.isAllowed(uri)) {
            Toast.makeText(this, R.string.acoustic_export_failed, Toast.LENGTH_SHORT).show()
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
            if (written) R.string.acoustic_export_done else R.string.acoustic_export_failed,
            Toast.LENGTH_SHORT,
        ).show()
    }

    // ------------------------------------------------------------ navigation

    protected fun handleBack() {
        if (capturing) {
            stopAudioCapture()
            onCaptureStopped(analyze = false)
        }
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

    protected companion object {
        const val SAMPLE_RATE = LoudnessSession.DEFAULT_SAMPLE_RATE
        const val BLOCK_SAMPLES = 2048
        const val PCM16_SCALE = 32768f
        private const val REQUEST_RECORD_AUDIO = 4108
        private const val REQUEST_EXPORT_CSV = 4109
        private const val STOP_JOIN_MS = 300L
    }
}
