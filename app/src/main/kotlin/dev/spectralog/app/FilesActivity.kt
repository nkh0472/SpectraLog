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
import dev.spectralog.core.format.WavCodec
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class FilesActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var emptyText: TextView
    private val executor = Executors.newSingleThreadExecutor()
    private var pendingExport: File? = null
    private var pendingExportWav = false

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
        refresh()
    }

    private fun refresh() {
        content.removeAllViews()
        val files = AppPrefs.capturesDir(this).listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") && it.extension in setOf("splg", "wav", "csv") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        emptyText.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        content.addView(emptyText)
        for (file in files) content.addView(fileRow(file))
    }

    private fun fileRow(file: File): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
        }
        val meta = "${formatSize(file.length())} · ${
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(file.lastModified()))
        }"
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
        val ext = file.extension.lowercase()
        if (ext == "splg" || ext == "wav") {
            actions.addView(smallButton(getString(R.string.action_play)) {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_PLAY_PATH, file.absolutePath))
                finish()
            })
        }
        if (ext == "splg") {
            actions.addView(smallButton(getString(R.string.action_export_wav)) {
                pendingExport = file
                pendingExportWav = true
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
        }
        if (ext != "csv") {
            actions.addView(smallButton(if (ext == "splg") "SPLG" else getString(R.string.action_export)) {
                pendingExport = file
                pendingExportWav = false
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
            actions.addView(smallButton(getString(R.string.action_export)) {
                pendingExport = file
                pendingExportWav = false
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
        actions.addView(smallButton(getString(R.string.action_delete)) {
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.files_delete_confirm, file.name))
                .setPositiveButton(R.string.action_delete) { _, _ ->
                    file.delete()
                    refresh()
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        })
        column.addView(actions)
        return column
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
            REQ_EXPORT -> {
                val uri = data?.data ?: return
                val file = pendingExport ?: return
                val asWav = pendingExportWav
                Toast.makeText(this, R.string.files_exporting, Toast.LENGTH_SHORT).show()
                executor.execute {
                    val ok = runCatching {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            if (asWav) {
                                WavCodec.export(file, out)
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
    }
}
