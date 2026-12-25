package dev.spectralog.app

import dev.spectralog.R

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.HorizontalScrollView
import dev.spectralog.BuildConfig
import dev.spectralog.core.format.ExtendedStatsCsv
import dev.spectralog.core.format.SessionArchive
import dev.spectralog.core.format.SessionArchiveRequest
import dev.spectralog.core.format.WavCodec
import java.io.File
import java.io.InputStream
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class FilesActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var emptyText: TextView
    private val executor = Executors.newSingleThreadExecutor()
    private var pendingExport: File? = null
    private var pendingExportIdentity: FileIdentity? = null
    private var pendingExportWav = false
    private var pendingExportExtendedStats = false
    private var pendingExportArchive = false
    private var pendingArchiveScreenshots: List<Uri> = emptyList()
    private val outputObserver: () -> Unit = {
        if (!isFinishing && !isDestroyed) refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
        }
        toolbar.addView(TextView(this).apply {
            text = getString(R.string.files_title)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toolbar.addView(smallButton(getString(R.string.action_import)) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf(
                        "audio/wav",
                        "audio/x-wav",
                        "audio/mpeg",
                        "audio/mp3",
                        "audio/mp4",
                        "audio/x-m4a",
                        "audio/aac",
                        "audio/flac",
                        "audio/ogg",
                        "audio/opus",
                        "audio/webm",
                        "video/mp4",
                        "application/octet-stream",
                    ),
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_IMPORT)
        })
        root.addView(toolbar)

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(16))
        }
        emptyText = TextView(this).apply {
            text = getString(R.string.files_empty)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(4), dp(24), dp(4), dp(4))
        }
        content.addView(emptyText)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        UiTheme.applySystemBars(this, root)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private fun smallButton(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        setTextColor(color(R.color.text_primary))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(8), dp(4), dp(8), dp(4))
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

    override fun onResume() {
        super.onResume()
        AnalysisSession.addOutputObserver(outputObserver)
        refresh()
    }

    override fun onPause() {
        AnalysisSession.removeOutputObserver(outputObserver)
        super.onPause()
    }

    private fun refresh() {
        if (isFinishing || isDestroyed) return
        content.removeAllViews()
        val active = AnalysisSession.activeOutputs
        val files = AppPrefs.capturesDir(this).listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") && it.extension in setOf("splg", "wav", "csv") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        emptyText.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        content.addView(emptyText)
        for (file in files) content.addView(fileRow(file, active))
    }

    private fun toast(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    /**
     * Rechecks the live writer snapshot and the identity prepared for [file]
     * right before an action touches it. Rotation, retention or a dialog left
     * open can make a rendered row stale in the meantime.
     */
    private fun revalidate(file: File, prepared: FileIdentity?): Boolean =
        when (FileActionPolicy.check(file, prepared, AnalysisSession.activeOutputs)) {
            FileActionBlock.ALLOWED -> true
            FileActionBlock.ACTIVE_OUTPUT -> {
                toast(R.string.files_active_blocked)
                false
            }
            FileActionBlock.MISSING, FileActionBlock.STALE -> {
                toast(R.string.files_action_stale)
                refresh()
                false
            }
        }

    private fun fileRow(file: File, active: ActiveOutputs): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
        }
        val identity = FileIdentity.of(file)
        val writing = active.contains(file)
        val meta = buildString {
            append(formatSize(file.length()))
            append(" · ")
            append(
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(file.lastModified())),
            )
            if (writing) {
                append(" · ")
                append(getString(R.string.files_writing))
            }
        }
        column.addView(TextView(this).apply {
            text = file.name
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.MONOSPACE
        })
        column.addView(TextView(this).apply {
            text = meta
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        fun guardedButton(text: String, onClick: () -> Unit): Button =
            smallButton(text) {
                if (revalidate(file, identity)) onClick()
            }.apply { isEnabled = !writing }
        val ext = file.extension.lowercase()
        if (ext == "splg" || ext == "wav") {
            actions.addView(smallButton(getString(R.string.action_play)) {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_PLAY_PATH, file.absolutePath))
                finish()
            })
        }
        if (ext == "splg") {
            actions.addView(guardedButton(getString(R.string.action_export_wav)) {
                pendingExport = file
                pendingExportIdentity = identity
                pendingExportWav = true
                pendingExportExtendedStats = false
                pendingExportArchive = false
                val name = file.nameWithoutExtension + ".wav"
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("audio/wav")
                        .putExtra(Intent.EXTRA_TITLE, name),
                    REQ_EXPORT,
                )
            })
            if (AppPrefs.load(this).extendedStats) {
                actions.addView(guardedButton(getString(R.string.action_export_extended_stats)) {
                    pendingExport = file
                    pendingExportIdentity = identity
                    pendingExportWav = false
                    pendingExportExtendedStats = true
                    pendingExportArchive = false
                    val name = file.nameWithoutExtension + "-extended.csv"
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("text/csv")
                            .putExtra(Intent.EXTRA_TITLE, name),
                        REQ_EXPORT,
                    )
                })
            }
            actions.addView(guardedButton(getString(R.string.action_export_archive)) {
                pendingExport = file
                pendingExportIdentity = identity
                pendingExportWav = false
                pendingExportExtendedStats = false
                pendingExportArchive = true
                pendingArchiveScreenshots = emptyList()
                AlertDialog.Builder(this)
                    .setTitle(R.string.archive_screenshot_title)
                    .setItems(
                        arrayOf(
                            getString(R.string.archive_screenshot_none),
                            getString(R.string.archive_screenshot_pick),
                        ),
                    ) { _, which ->
                        if (which == 0) {
                            startArchiveExport(file, identity, emptyList())
                        } else if (revalidate(file, identity)) {
                            @Suppress("DEPRECATION")
                            startActivityForResult(
                                Intent(Intent.ACTION_OPEN_DOCUMENT)
                                    .addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("image/*")
                                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true),
                                REQ_ARCHIVE_SCREENSHOTS,
                            )
                        }
                    }
                    .show()
            })
        }
        if (ext != "csv") {
            actions.addView(guardedButton(if (ext == "splg") "SPLG" else getString(R.string.action_export)) {
                pendingExport = file
                pendingExportIdentity = identity
                pendingExportWav = false
                pendingExportExtendedStats = false
                pendingExportArchive = false
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(if (ext == "wav") "audio/wav" else "application/octet-stream")
                        .putExtra(Intent.EXTRA_TITLE, file.name),
                    REQ_EXPORT,
                )
            })
        } else {
            actions.addView(smallButton(getString(R.string.action_preview)) {
                previewCsv(file)
            })
            actions.addView(guardedButton(getString(R.string.action_export)) {
                pendingExport = file
                pendingExportIdentity = identity
                pendingExportWav = false
                pendingExportExtendedStats = false
                pendingExportArchive = false
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/csv")
                        .putExtra(Intent.EXTRA_TITLE, file.name),
                    REQ_EXPORT,
                )
            })
        }
        actions.addView(guardedButton(getString(R.string.action_delete)) {
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.files_delete_confirm, file.name))
                .setPositiveButton(R.string.action_delete) { _, _ ->
                    if (revalidate(file, identity)) {
                        val deleted = file.delete()
                        if (!deleted && file.exists()) {
                            toast(R.string.files_delete_failed)
                        }
                    }
                    refresh()
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        })
        column.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(actions)
        })
        return column
    }

    private fun previewCsv(file: File) {
        executor.execute {
            val result = runCatching {
                val lines = ArrayList<String>()
                var truncated = false
                var chars = 0
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (lines.size < CSV_PREVIEW_MAX_LINES) {
                        val line = reader.readLine() ?: break
                        if (lines.isNotEmpty() && chars + line.length > CSV_PREVIEW_MAX_CHARS) {
                            truncated = true
                            break
                        }
                        lines.add(line)
                        chars += line.length + 1
                    }
                    if (!truncated && lines.size >= CSV_PREVIEW_MAX_LINES &&
                        reader.readLine() != null
                    ) {
                        truncated = true
                    }
                }
                lines to truncated
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { (lines, truncated) ->
                    val body = buildString {
                        append(lines.joinToString("\n"))
                        if (truncated) {
                            if (isNotEmpty()) append("\n\n")
                            append(getString(R.string.csv_preview_truncated, lines.size))
                        }
                    }
                    val text = TextView(this).apply {
                        text = body.ifEmpty { getString(R.string.files_empty) }
                        typeface = Typeface.MONOSPACE
                        setTextColor(color(R.color.text_primary))
                        setTextIsSelectable(true)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setPadding(dp(16), dp(8), dp(16), dp(8))
                    }
                    val scroll = ScrollView(this).apply {
                        addView(text)
                    }
                    AlertDialog.Builder(this)
                        .setTitle(file.name)
                        .setView(scroll)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }.onFailure {
                    AlertDialog.Builder(this)
                        .setTitle(file.name)
                        .setMessage(R.string.csv_preview_error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun startArchiveExport(file: File, identity: FileIdentity?, screenshots: List<Uri>) {
        if (!revalidate(file, identity)) return
        pendingExport = file
        pendingExportIdentity = identity
        pendingExportWav = false
        pendingExportExtendedStats = false
        pendingExportArchive = true
        pendingArchiveScreenshots = screenshots
        val name = file.nameWithoutExtension + "-session.zip"
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, name),
            REQ_EXPORT,
        )
    }

    private fun screenshotFileName(uri: Uri, index: Int): String =
        archiveScreenshotName(queryName(uri), contentResolver.getType(uri), index)

    private fun copyScreenshot(input: InputStream, target: File) {
        var written = 0L
        input.use { source ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    written += read
                    if (written > SessionArchive.MAX_SCREENSHOT_BYTES) {
                        error("Screenshot exceeds size limit")
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_IMPORT -> {
                val uri = data?.data ?: return
                val name = queryName(uri)
                Toast.makeText(this, R.string.files_importing, Toast.LENGTH_SHORT).show()
                executor.execute {
                    val imported = Imports.importDocument(applicationContext, uri, name)
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (imported != null) getString(R.string.files_import_done, imported.name)
                            else getString(R.string.files_import_failed),
                            Toast.LENGTH_LONG,
                        ).show()
                        refresh()
                    }
                }
            }
            REQ_ARCHIVE_SCREENSHOTS -> {
                val uris = ArrayList<Uri>()
                data?.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { uris.add(it) }
                    }
                }
                if (uris.isEmpty()) data?.data?.let { uris.add(it) }
                if (uris.isEmpty()) return
                if (uris.size > SessionArchive.MAX_SCREENSHOTS) {
                    Toast.makeText(this, R.string.files_export_failed, Toast.LENGTH_SHORT).show()
                    return
                }
                for (uri in uris) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                val file = pendingExport ?: return
                startArchiveExport(file, pendingExportIdentity, uris)
            }
            REQ_EXPORT -> {
                val uri = data?.data ?: return
                val file = pendingExport ?: return
                val identity = pendingExportIdentity
                val asWav = pendingExportWav
                val asExtendedStats = pendingExportExtendedStats
                val asArchive = pendingExportArchive
                val archiveScreenshots = if (asArchive) pendingArchiveScreenshots else emptyList()
                pendingArchiveScreenshots = emptyList()
                if (!revalidate(file, identity)) return
                val cfg = AppPrefs.load(this)
                Toast.makeText(this, R.string.files_exporting, Toast.LENGTH_SHORT).show()
                executor.execute {
                    val ok = runCatching {
                        if (FileActionPolicy.check(
                                file,
                                identity,
                                AnalysisSession.activeOutputs,
                            ) != FileActionBlock.ALLOWED
                        ) {
                            error("capture file is no longer available")
                        }
                        contentResolver.openOutputStream(uri)?.use { out ->
                            if (asWav) {
                                WavCodec.export(file, out)
                            } else if (asExtendedStats) {
                                ExtendedStatsCsv.write(
                                    file,
                                    out,
                                    ExtendedStatsCsv.Options(
                                        fftSize = cfg.fftSize,
                                        window = cfg.window,
                                        subtractDc = cfg.subtractDc,
                                        micCorrection = AppPrefs.micCorrectionCurve(cfg),
                                    ),
                                )
                            } else if (asArchive) {
                                val stem = file.nameWithoutExtension
                                val dir = file.parentFile
                                val tempDir = if (archiveScreenshots.isEmpty()) {
                                    null
                                } else {
                                    File(cacheDir, "archive-shots-${System.nanoTime()}").apply { mkdirs() }
                                }
                                try {
                                    val screenshots = if (tempDir == null) {
                                        emptyList()
                                    } else {
                                        var totalBytes = 0L
                                        archiveScreenshots.mapIndexed { index, screenshotUri ->
                                            val target = File(tempDir, screenshotFileName(screenshotUri, index))
                                            val input = contentResolver.openInputStream(screenshotUri)
                                                ?: error("No screenshot input stream")
                                            copyScreenshot(input, target)
                                            totalBytes += target.length()
                                            if (totalBytes > SessionArchive.MAX_TOTAL_SCREENSHOT_BYTES) {
                                                error("Screenshots exceed total size limit")
                                            }
                                            target
                                        }
                                    }
                                    SessionArchive.write(
                                        SessionArchiveRequest(
                                            splgFile = file,
                                            statsCsv = dir?.let { File(it, "$stem.csv") }
                                                ?.takeIf { sidecar -> sidecar.isFile },
                                            extendedCsv = dir?.let { File(it, "$stem-extended.csv") }
                                                ?.takeIf { sidecar -> sidecar.isFile },
                                            screenshots = screenshots,
                                            appVersion = BuildConfig.VERSION_NAME,
                                        ),
                                        out,
                                    )
                                } finally {
                                    tempDir?.deleteRecursively()
                                    archiveScreenshots.forEach { screenshotUri ->
                                        runCatching {
                                            contentResolver.releasePersistableUriPermission(
                                                screenshotUri,
                                                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                            )
                                        }
                                    }
                                }
                            } else {
                                file.inputStream().use { input -> input.copyTo(out) }
                            }
                        } ?: error("no output stream")
                    }.isSuccess
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (ok) R.string.files_export_done else R.string.files_export_failed,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    private fun queryName(uri: Uri): String? {
        var name: String? = null
        runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) name = cursor.getString(0)
                }
        }
        return name
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PLAY_PATH = "play_path"
        private const val REQ_IMPORT = 201
        private const val REQ_EXPORT = 202
        private const val REQ_ARCHIVE_SCREENSHOTS = 203
        private const val CSV_PREVIEW_MAX_LINES = 200
        private const val CSV_PREVIEW_MAX_CHARS = 120_000
    }
}
