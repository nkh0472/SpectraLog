package dev.spectralog.app

import dev.spectralog.R

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.spectralog.core.format.SplgAnalysisComparison
import dev.spectralog.core.format.SplgAnalysisComparisonRow
import dev.spectralog.core.format.SplgAnalysisMetadata
import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SessionArchive
import java.io.File
import java.text.DateFormat
import java.util.Collections
import java.util.Date
import java.util.LinkedHashSet
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future

class FilesActivity : LocalizedActivity() {
    private lateinit var listView: ListView
    private lateinit var emptyText: TextView
    private lateinit var fileListAdapter: FileListAdapter
    private val executor = Executors.newSingleThreadExecutor()
    private val scanExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "spectralog-file-list").apply { isDaemon = true }
    }
    private val refreshGate = FileListRequestGate()
    private var pendingScan: Future<*>? = null
    private var focusRestoreListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var resumed = false
    private val dateFormat: DateFormat =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    private var pendingExport: PendingExport? = null
    private var integrityCheckInProgress = false
    private var integrityDialog: AlertDialog? = null
    private var recoveryInProgress = false
    private var activeToast: Toast? = null
    private val outputObserver: () -> Unit = {
        if (!isFinishing && !isDestroyed) refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingExport = savedInstanceState?.let { restorePending(it) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(8), dp(8))
        }
        // Same back control as the other secondary screens (acoustic tools,
        // loudness meter, signal generator): 48 dp touch target, accent "←".
        toolbar.addView(TextView(this).apply {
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
            setOnClickListener { finish() }
        })
        toolbar.addView(TextView(this).apply {
            text = getString(R.string.files_title)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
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
            if (!startPicker(intent, REQ_IMPORT)) toast(R.string.files_picker_unavailable)
        })
        root.addView(toolbar)

        fileListAdapter = FileListAdapter()
        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            setSelector(ColorDrawable(Color.TRANSPARENT))
            itemsCanFocus = true
            clipToPadding = false
            setPadding(dp(12), 0, dp(12), dp(16))
            adapter = fileListAdapter
        }
        emptyText = TextView(this).apply {
            text = getString(R.string.files_empty)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(16), dp(24), dp(16), dp(4))
            visibility = View.GONE
        }
        val listFrame = FrameLayout(this).apply {
            addView(listView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            addView(emptyText, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        root.addView(listFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        UiTheme.applySystemBars(this, root)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val pending = pendingExport ?: return
        outState.putString(KEY_PENDING_ID, pending.requestId)
        outState.putString(KEY_PENDING_PATH, pending.sourcePath)
        outState.putBoolean(KEY_PENDING_WAV, pending.wav)
        outState.putBoolean(KEY_PENDING_EXTENDED, pending.extendedStats)
        outState.putBoolean(KEY_PENDING_ARCHIVE, pending.archive)
        outState.putStringArrayList(
            KEY_PENDING_SCREENSHOTS,
            ArrayList(pending.screenshots.map { it.toString() }),
        )
        outState.putBoolean(KEY_PENDING_HAS_IDENTITY, pending.identity != null)
        pending.identity?.let { identity ->
            outState.putString(KEY_PENDING_IDENTITY_PATH, identity.path)
            outState.putString(KEY_PENDING_FILE_KEY, identity.fileKey)
            outState.putLong(KEY_PENDING_SIZE, identity.size)
            outState.putLong(KEY_PENDING_LAST_MODIFIED, identity.lastModified)
            outState.putLong(KEY_PENDING_CREATED, identity.created)
        }
    }

    private fun restorePending(state: Bundle): PendingExport? {
        val requestId = state.getString(KEY_PENDING_ID) ?: return null
        val sourcePath = state.getString(KEY_PENDING_PATH) ?: return null
        val identity = if (state.getBoolean(KEY_PENDING_HAS_IDENTITY)) {
            val path = state.getString(KEY_PENDING_IDENTITY_PATH) ?: return null
            FileIdentity(
                path = path,
                fileKey = state.getString(KEY_PENDING_FILE_KEY),
                size = state.getLong(KEY_PENDING_SIZE),
                lastModified = state.getLong(KEY_PENDING_LAST_MODIFIED),
                created = state.getLong(KEY_PENDING_CREATED),
            )
        } else {
            null
        }
        val screenshots = state.getStringArrayList(KEY_PENDING_SCREENSHOTS)
            ?.map { Uri.parse(it) }
            ?: emptyList()
        return PendingExport(
            requestId = requestId,
            sourcePath = sourcePath,
            identity = identity,
            wav = state.getBoolean(KEY_PENDING_WAV),
            extendedStats = state.getBoolean(KEY_PENDING_EXTENDED),
            archive = state.getBoolean(KEY_PENDING_ARCHIVE),
            screenshots = screenshots,
        )
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private fun smallButton(text: String, onClick: () -> Unit): Button =
        UiComponents.compactButton(
            this,
            text,
            UiComponents.ActionRole.NEUTRAL,
            onClick = onClick,
        ).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(6) }
        }

    override fun onResume() {
        super.onResume()
        if (recreateIfAppearanceStale()) return
        resumed = true
        AnalysisSession.addOutputObserver(outputObserver)
        refresh()
    }

    override fun onPause() {
        resumed = false
        AnalysisSession.removeOutputObserver(outputObserver)
        cancelPendingScan()
        removeFocusRestoreListener()
        super.onPause()
    }

    private fun refresh() {
        if (!resumed || isFinishing || isDestroyed || scanExecutor.isShutdown) return
        val token = refreshGate.next()
        pendingScan?.cancel(true)
        val appContext = applicationContext
        pendingScan = scanExecutor.submit {
            if (Thread.currentThread().isInterrupted || !refreshGate.isCurrent(token)) return@submit
            val capturesDir = AppPrefs.capturesDir(appContext)
            val entries = FileListScanner.scan(capturesDir) {
                Thread.currentThread().isInterrupted || !refreshGate.isCurrent(token)
            } ?: return@submit
            runOnUiThread {
                if (!resumed || isFinishing || isDestroyed) return@runOnUiThread
                if (!refreshGate.isCurrent(token)) return@runOnUiThread
                pendingScan = null
                applyEntries(entries)
            }
        }
    }

    private fun cancelPendingScan() {
        refreshGate.invalidate()
        pendingScan?.cancel(true)
        pendingScan = null
    }

    private fun applyEntries(entries: List<FileListEntry>) {
        val focusRequests = captureFocusRequests()
        val active = AnalysisSession.activeOutputs
        val extendedStats = AppPrefs.load(this).extendedStats
        fileListAdapter.submit(entries, active, extendedStats)
        emptyText.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        if (focusRequests.isNotEmpty()) scheduleFocusRestore(focusRequests)
    }

    private fun showToast(context: Context, message: CharSequence, duration: Int) {
        activeToast?.cancel()
        activeToast = Toast.makeText(context, message, duration).also { it.show() }
    }

    private fun toast(message: Int) {
        showToast(this, getString(message), Toast.LENGTH_SHORT)
    }

    private fun toast(message: String) {
        showToast(this, message, Toast.LENGTH_LONG)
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

    /** Launches a document picker, reporting a missing/unusable picker instead of crashing. */
    private fun startPicker(intent: Intent, requestCode: Int): Boolean {
        return try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, requestCode)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun releaseScreenshotPermissions(uris: List<Uri>) {
        uris.forEach { uri ->
            if (SafUris.isAllowed(uri)) {
                runCatching {
                    contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }
    }

    /**
     * Prepares one export request and opens the create-document picker. The
     * request (including the source identity and the generated id that dedupes
     * the picker result) is retained across Activity recreation.
     */
    private fun launchExportPicker(
        file: File,
        identity: FileIdentity?,
        wav: Boolean = false,
        extendedStats: Boolean = false,
        archive: Boolean = false,
        screenshots: List<Uri> = emptyList(),
        title: String,
        mime: String,
        requestId: String = UUID.randomUUID().toString(),
    ) {
        if (pendingExport != null) {
            releaseScreenshotPermissions(screenshots)
            toast(R.string.files_operation_in_progress)
            return
        }
        pendingExport = PendingExport(
            requestId = requestId,
            sourcePath = file.absolutePath,
            identity = identity,
            wav = wav,
            extendedStats = extendedStats,
            archive = archive,
            screenshots = screenshots,
        )
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime)
            .putExtra(Intent.EXTRA_TITLE, title)
        if (!startPicker(intent, REQ_EXPORT)) {
            pendingExport = null
            releaseScreenshotPermissions(screenshots)
            toast(R.string.files_picker_unavailable)
        }
    }

    /** Lays action buttons left to right and wraps them onto new rows as needed. */
    private class ActionFlowLayout(
        context: Context,
        private val gap: Int,
    ) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val widthMode = MeasureSpec.getMode(widthMeasureSpec)
            val widthSize = MeasureSpec.getSize(widthMeasureSpec)
            val maxWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
                Int.MAX_VALUE
            } else {
                (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
            }
            var rowWidth = 0
            var rowHeight = 0
            var totalHeight = 0
            var contentWidth = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                measureChild(child, widthMeasureSpec, 0)
                val childWidth = child.measuredWidth
                val childHeight = child.measuredHeight
                val widthWithGap = if (rowWidth == 0) childWidth else rowWidth + gap + childWidth
                if (rowWidth > 0 && widthWithGap > maxWidth) {
                    totalHeight += rowHeight + gap
                    contentWidth = maxOf(contentWidth, rowWidth)
                    rowWidth = childWidth
                    rowHeight = childHeight
                } else {
                    rowWidth = widthWithGap
                    rowHeight = maxOf(rowHeight, childHeight)
                }
            }
            if (rowWidth > 0) {
                totalHeight += rowHeight
                contentWidth = maxOf(contentWidth, rowWidth)
            }
            val measuredWidth = when (widthMode) {
                MeasureSpec.EXACTLY -> widthSize
                MeasureSpec.AT_MOST -> minOf(widthSize, contentWidth + paddingLeft + paddingRight)
                else -> contentWidth + paddingLeft + paddingRight
            }
            setMeasuredDimension(
                measuredWidth,
                resolveSize(totalHeight + paddingTop + paddingBottom, heightMeasureSpec),
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val rightLimit = r - l - paddingRight
            var x = paddingLeft
            var y = paddingTop
            var rowHeight = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val childWidth = child.measuredWidth
                val childHeight = child.measuredHeight
                if (x > paddingLeft) {
                    if (x + gap + childWidth > rightLimit) {
                        x = paddingLeft
                        y += rowHeight + gap
                        rowHeight = 0
                    } else {
                        x += gap
                    }
                }
                child.layout(x, y, x + childWidth, y + childHeight)
                x += childWidth
                rowHeight = maxOf(rowHeight, childHeight)
            }
        }
    }

    private class RowViewHolder(
        val root: LinearLayout,
        val name: TextView,
        val meta: TextView,
        val actions: ActionFlowLayout,
    ) {
        var rowKey: String = ""
        val views = HashMap<String, View>()
    }

    private data class FocusRequest(
        val rowKey: String,
        val viewKey: String,
        val accessibility: Boolean,
    )

    /**
     * Platform ListView adapter that recycles row Views. Each recycled row is
     * rebound with the current [FileListEntry]; click listeners capture that
     * entry's File and prepared identity, never an adapter position.
     */
    private inner class FileListAdapter : BaseAdapter() {
        private var entries: List<FileListEntry> = emptyList()
        private var active: ActiveOutputs = ActiveOutputs.NONE
        private var extendedStats: Boolean = false

        fun submit(
            newEntries: List<FileListEntry>,
            newActive: ActiveOutputs,
            newExtendedStats: Boolean,
        ) {
            entries = newEntries
            active = newActive
            extendedStats = newExtendedStats
            notifyDataSetChanged()
        }

        override fun getCount(): Int = entries.size

        override fun getItem(position: Int): FileListEntry = entries[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val entry = entries[position]
            val holder = convertView?.tag as? RowViewHolder
                ?: createRowHolder().also { it.root.tag = it }
            bindRow(holder, entry, active, extendedStats)
            return holder.root
        }
    }

    private fun createRowHolder(): RowViewHolder {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
        }
        val name = TextView(this).apply {
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.MONOSPACE
        }
        val meta = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        val actions = ActionFlowLayout(this, dp(6)).apply {
            setPadding(dp(6), dp(6), 0, 0)
        }
        column.addView(name)
        column.addView(meta)
        column.addView(actions)
        return RowViewHolder(column, name, meta, actions)
    }

    private fun bindRow(
        holder: RowViewHolder,
        entry: FileListEntry,
        active: ActiveOutputs,
        extendedStats: Boolean,
    ) {
        holder.rowKey = entry.key
        holder.views.clear()
        holder.views[VIEW_KEY_ROW] = holder.root
        holder.views[VIEW_KEY_NAME] = holder.name
        holder.views[VIEW_KEY_META] = holder.meta
        holder.name.tag = VIEW_KEY_NAME
        holder.meta.tag = VIEW_KEY_META
        holder.name.text = entry.name
        val writing = FileRowPolicy.isWriting(entry, active)
        holder.meta.text = buildRowMeta(entry, writing)
        holder.name.contentDescription = getString(
            R.string.a11y_file_summary,
            entry.name,
            holder.meta.text,
        )
        // Folded into the file name's description above; keep it visible but out of TalkBack.
        holder.meta.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        holder.actions.removeAllViews()
        for (button in FileRowPolicy.actions(entry.extension, extendedStats, writing)) {
            val view = createActionButton(entry, button.action, button.enabled)
            view.tag = button.action.name
            holder.views[button.action.name] = view
            holder.actions.addView(view)
        }
    }

    private fun buildRowMeta(entry: FileListEntry, writing: Boolean): String = buildString {
        append(formatSize(entry.size))
        append(" · ")
        append(dateFormat.format(Date(entry.lastModified)))
        if (writing) {
            append(" · ")
            append(getString(R.string.files_writing))
        }
    }

    private fun createActionButton(
        entry: FileListEntry,
        action: FileRowAction,
        enabled: Boolean,
    ): Button {
        val file = entry.file
        val identity = entry.identity
        val ext = entry.extension
        fun guarded(text: String, onClick: () -> Unit): Button =
            smallButton(text) {
                if (revalidate(file, identity)) onClick()
            }.apply { isEnabled = enabled }
        fun plain(text: String, onClick: () -> Unit): Button =
            smallButton(text) { onClick() }.apply { isEnabled = enabled }
        val button = when (action) {
            FileRowAction.PLAY -> plain(getString(R.string.action_play)) {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_PLAY_PATH, file.absolutePath))
                finish()
            }
            FileRowAction.COMPARE -> guarded(getString(R.string.action_compare_analysis)) {
                compareAnalysis(file)
            }
            FileRowAction.EXPORT_WAV -> guarded(getString(R.string.action_export_wav)) {
                launchExportPicker(
                    file = file,
                    identity = identity,
                    wav = true,
                    title = file.nameWithoutExtension + ".wav",
                    mime = "audio/wav",
                )
            }
            FileRowAction.EXPORT_EXTENDED -> guarded(getString(R.string.action_export_extended_stats)) {
                launchExportPicker(
                    file = file,
                    identity = identity,
                    extendedStats = true,
                    title = file.nameWithoutExtension + "-extended.csv",
                    mime = "text/csv",
                )
            }
            FileRowAction.EXPORT_ARCHIVE -> guarded(getString(R.string.action_export_archive)) {
                UiComponents.builder(this)
                    .setTitle(R.string.archive_screenshot_title)
                    .setItems(
                        arrayOf(
                            getString(R.string.archive_screenshot_none),
                            getString(R.string.archive_screenshot_pick),
                        ),
                    ) { _, which ->
                        if (which == 0) {
                            startArchiveExport(file, identity, emptyList())
                        } else {
                            pickArchiveScreenshots(file, identity)
                        }
                    }
                    .show()
            }
            FileRowAction.CHECK_INTEGRITY -> guarded(getString(R.string.action_check_integrity)) {
                startIntegrityCheck(file, identity)
            }
            FileRowAction.PREVIEW -> plain(getString(R.string.action_preview)) {
                previewCsv(file)
            }
            FileRowAction.EXPORT -> guarded(
                getString(if (ext == "splg") R.string.action_export_splg else R.string.action_export),
            ) {
                launchExportPicker(
                    file = file,
                    identity = identity,
                    title = file.name,
                    mime = when (ext) {
                        "wav" -> "audio/wav"
                        "csv" -> "text/csv"
                        else -> "application/octet-stream"
                    },
                )
            }
            FileRowAction.DELETE -> guarded(getString(R.string.action_delete)) {
                UiComponents.builder(this)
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
            }
        }
        button.contentDescription = getString(
            R.string.a11y_file_action,
            button.text.toString(),
            file.name,
        )
        return button
    }

    private fun captureFocusRequests(): List<FocusRequest> {
        val requests = ArrayList<FocusRequest>(2)
        val focused = listView.findFocus()
        if (focused != null) {
            val holder = findRowHolder(focused)
            if (holder != null) {
                requests.add(
                    FocusRequest(
                        rowKey = holder.rowKey,
                        viewKey = (focused.tag as? String) ?: VIEW_KEY_ROW,
                        accessibility = false,
                    ),
                )
            }
        }
        val accessibilityFocused = findAccessibilityFocused(listView)
        if (accessibilityFocused != null) {
            val holder = findRowHolder(accessibilityFocused)
            if (holder != null) {
                requests.add(
                    FocusRequest(
                        rowKey = holder.rowKey,
                        viewKey = (accessibilityFocused.tag as? String) ?: VIEW_KEY_ROW,
                        accessibility = true,
                    ),
                )
            }
        }
        return requests
    }

    private fun findRowHolder(view: View): RowViewHolder? {
        var current: View? = view
        while (current != null) {
            if (current.parent === listView) return current.tag as? RowViewHolder
            current = current.parent as? View
        }
        return null
    }

    private fun findAccessibilityFocused(view: View): View? {
        if (view.isAccessibilityFocused) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findAccessibilityFocused(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun scheduleFocusRestore(requests: List<FocusRequest>) {
        removeFocusRestoreListener()
        val observer = listView.viewTreeObserver
        if (!observer.isAlive) return
        val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                removeFocusRestoreListener()
                if (isFinishing || isDestroyed) return
                restoreFocus(requests)
            }
        }
        focusRestoreListener = listener
        observer.addOnGlobalLayoutListener(listener)
    }

    private fun removeFocusRestoreListener() {
        val listener = focusRestoreListener ?: return
        focusRestoreListener = null
        val observer = listView.viewTreeObserver
        if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
    }

    private fun restoreFocus(requests: List<FocusRequest>) {
        for (request in requests) {
            val holder = findVisibleHolder(request.rowKey) ?: continue
            val target = holder.views[request.viewKey] ?: continue
            if (!target.isEnabled) continue
            if (request.accessibility) {
                val focused = target.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
                    null,
                )
                if (!focused && target.isFocusable) {
                    target.requestFocus()
                }
            } else if (target.isFocusable) {
                target.requestFocus()
            }
        }
    }

    private fun findVisibleHolder(rowKey: String): RowViewHolder? {
        for (i in 0 until listView.childCount) {
            val holder = listView.getChildAt(i).tag as? RowViewHolder
            if (holder != null && holder.rowKey == rowKey) return holder
        }
        return null
    }

    /**
     * Starts one background sequential integrity check for a closed SPLG.
     * The row button is disabled while writing and revalidates the identity
     * before this runs; late or post-destruction results are dropped.
     */
    private fun startIntegrityCheck(file: File, identity: FileIdentity?) {
        if (integrityCheckInProgress) {
            toast(R.string.files_operation_in_progress)
            return
        }
        if (!revalidate(file, identity)) return
        integrityCheckInProgress = true
        toast(R.string.files_integrity_checking)
        FileTaskRunner.submit({ IntegrityCheck.check(file) }) { result ->
            integrityCheckInProgress = false
            if (isFinishing || isDestroyed) return@submit
            val report = result.getOrElse {
                IntegrityReport.readFailure(it.message ?: it.javaClass.simpleName)
            }
            val block = IntegrityCheck.eligibility(
                file,
                identity,
                AnalysisSession.activeOutputs,
            )
            // A read failure is the report we want to show for a vanished file.
            // Any other category produced for a file that changed underneath us
            // must not be presented as the current state of the row.
            if (block == FileActionBlock.ACTIVE_OUTPUT ||
                (report.category != IntegrityCategory.READ_FAILURE &&
                    block != FileActionBlock.ALLOWED)
            ) {
                revalidate(file, identity)
                return@submit
            }
            showIntegrityReport(file, identity, report)
        }
    }

    private fun showIntegrityReport(file: File, identity: FileIdentity?, report: IntegrityReport) {
        if (isFinishing || isDestroyed) return
        integrityDialog?.dismiss()
        val recoveryPlan = RecoveryPlan.of(report)
        val builder = UiComponents.builder(this)
            .setTitle(file.name)
            .setMessage(IntegrityReportUi.text(this, report))
        if (report.category == IntegrityCategory.READ_FAILURE) {
            builder.setPositiveButton(R.string.action_retry) { _, _ ->
                startIntegrityCheck(file, identity)
            }
            builder.setNegativeButton(R.string.action_close, null)
        } else if (recoveryPlan != null) {
            builder.setPositiveButton(R.string.action_save_recovered_copy) { _, _ ->
                confirmRecovery(file, identity, recoveryPlan)
            }
            builder.setNegativeButton(R.string.action_close, null)
        } else {
            builder.setPositiveButton(android.R.string.ok, null)
        }
        integrityDialog = builder.show()
    }

    /**
     * Explains what a recovered copy would retain and what it would discard
     * before starting the background recovery. The original and any CSV are
     * never changed or copied.
     */
    private fun confirmRecovery(file: File, identity: FileIdentity?, plan: RecoveryPlan) {
        if (isFinishing || isDestroyed) return
        if (!revalidate(file, identity)) return
        integrityDialog?.dismiss()
        val builder = UiComponents.builder(this)
            .setTitle(R.string.files_recovery_title)
            .setMessage(RecoveryUi.text(this, plan))
            .setPositiveButton(R.string.action_save_recovered_copy) { _, _ ->
                startRecovery(file, identity)
            }
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                toast(R.string.files_recovery_cancelled)
            }
        integrityDialog = builder.show()
    }

    private fun startRecovery(file: File, identity: FileIdentity?) {
        if (recoveryInProgress) {
            toast(R.string.files_operation_in_progress)
            return
        }
        if (!revalidate(file, identity)) return
        recoveryInProgress = true
        toast(R.string.files_recovery_saving)
        val appContext = applicationContext
        val destinationDir = AppPrefs.capturesDir(appContext)
        val tempDir = File(appContext.cacheDir, "recovery")
        val active = AnalysisSession.activeOutputs
        FileTaskRunner.submit({
            RecoveredCopies.recover(
                source = file,
                prepared = identity,
                active = active,
                destinationDir = destinationDir,
                tempDir = tempDir,
            )
        }) { result ->
            recoveryInProgress = false
            val outcome = result.getOrElse {
                RecoveryOutcome(
                    file = null,
                    failure = FileFailures.classify(it),
                    retainedFrames = 0L,
                    retainedDurationMs = 0L,
                    discardedTailBytes = 0L,
                )
            }
            showRecoveryOutcome(outcome, appContext)
            if (!isFinishing && !isDestroyed) refresh()
        }
    }

    private fun showRecoveryOutcome(outcome: RecoveryOutcome, appContext: android.content.Context) {
        val message = when {
            outcome.succeeded -> appContext.getString(
                R.string.files_recovery_done,
                outcome.file?.name.orEmpty(),
                outcome.retainedFrames,
                IntegrityCheck.formatDurationSeconds(outcome.retainedDurationMs),
            )
            else -> when (outcome.failure) {
                FileFailureKind.STORAGE_FULL -> appContext.getString(R.string.files_recovery_failed_storage)
                FileFailureKind.ACCESS_DENIED -> appContext.getString(R.string.files_recovery_failed_access)
                FileFailureKind.SOURCE_CHANGED -> appContext.getString(R.string.files_recovery_failed_source)
                FileFailureKind.ACTIVE_OUTPUT -> appContext.getString(R.string.files_active_blocked)
                FileFailureKind.DAMAGED_SOURCE, FileFailureKind.UNSUPPORTED ->
                    appContext.getString(R.string.files_recovery_failed_damaged)
                FileFailureKind.SCREENSHOT, FileFailureKind.PROVIDER_ERROR, null ->
                    appContext.getString(R.string.files_recovery_failed_provider)
            }
        }
        showToast(appContext, message, Toast.LENGTH_LONG)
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
                    UiComponents.builder(this)
                        .setTitle(file.name)
                        .setView(scroll)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }.onFailure {
                    UiComponents.builder(this)
                        .setTitle(file.name)
                        .setMessage(R.string.csv_preview_error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    /** Shows recorded analysis metadata next to current preferences without changing either. */
    private fun compareAnalysis(file: File) {
        val config = AppPrefs.load(this)
        executor.execute {
            val result = runCatching {
                val verified = SplgFormat.verify(file)
                if (!verified.valid) {
                    throw IllegalArgumentException(verified.error ?: "invalid SPLG file")
                }
                verified.metadata?.analysis
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { recorded ->
                    val rows = CaptureMetadata.compare(recorded, config)
                    val text = TextView(this).apply {
                        text = formatAnalysisComparison(rows)
                        typeface = Typeface.MONOSPACE
                        setTextColor(color(R.color.text_primary))
                        setTextIsSelectable(true)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setPadding(dp(16), dp(8), dp(16), dp(8))
                    }
                    UiComponents.builder(this)
                        .setTitle(R.string.analysis_compare_title)
                        .setView(ScrollView(this).apply { addView(text) })
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }.onFailure {
                    UiComponents.builder(this)
                        .setTitle(R.string.analysis_compare_title)
                        .setMessage(R.string.analysis_compare_error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun formatAnalysisComparison(rows: List<SplgAnalysisComparisonRow>): String = buildString {
        append(getString(R.string.analysis_compare_legend))
        append("\n\n")
        if (rows.isEmpty()) {
            append(getString(R.string.analysis_value_unknown))
            append("\n")
        }
        for (row in rows) {
            append(
                getString(
                    R.string.analysis_compare_row,
                    fieldLabel(row.field),
                    displayRecorded(row),
                    displayCurrent(row),
                ),
            )
            append("\n")
        }
        append("\n")
        append(getString(R.string.analysis_compare_note))
    }

    private fun fieldLabel(field: String): String = getString(
        when (field) {
            SplgAnalysisComparison.FIELD_MODE -> R.string.analysis_label_mode
            SplgAnalysisComparison.FIELD_FFT_SIZE -> R.string.analysis_label_fft_size
            SplgAnalysisComparison.FIELD_WINDOW -> R.string.analysis_label_window
            SplgAnalysisComparison.FIELD_HOP -> R.string.analysis_label_hop
            SplgAnalysisComparison.FIELD_DC_REMOVAL -> R.string.analysis_label_dc_removal
            SplgAnalysisComparison.FIELD_FILTER_PRESET -> R.string.analysis_label_filter_preset
            SplgAnalysisComparison.FIELD_AVERAGING -> R.string.analysis_label_averaging
            else -> R.string.analysis_label_mode
        },
    )

    private fun displayRecorded(row: SplgAnalysisComparisonRow): String =
        displayValue(row.field, row.recorded)
            ?: getString(R.string.analysis_value_unknown)

    private fun displayCurrent(row: SplgAnalysisComparisonRow): String =
        displayValue(row.field, row.current)
            ?: getString(R.string.analysis_value_not_applicable)

    private fun displayValue(field: String, value: String?): String? {
        if (value == null) return null
        return when (field) {
            SplgAnalysisComparison.FIELD_MODE -> when (value) {
                SplgAnalysisMetadata.MODE_FFT -> getString(R.string.analysis_mode_fft)
                SplgAnalysisMetadata.MODE_THIRD_OCTAVE -> getString(R.string.analysis_mode_third_octave)
                SplgAnalysisMetadata.MODE_CQT -> getString(R.string.analysis_mode_cqt)
                SplgAnalysisMetadata.MODE_FFT_RECORD_ONLY_SPARSE ->
                    getString(R.string.analysis_mode_fft_record_only_sparse)
                SplgAnalysisMetadata.MODE_RECORD_ONLY -> getString(R.string.analysis_mode_record_only)
                else -> value
            }
            SplgAnalysisComparison.FIELD_DC_REMOVAL -> when (value) {
                "true" -> getString(R.string.analysis_value_on)
                "false" -> getString(R.string.analysis_value_off)
                else -> value
            }
            else -> value
        }
    }

    private fun pickArchiveScreenshots(file: File, identity: FileIdentity?) {
        if (pendingExport != null) {
            toast(R.string.files_operation_in_progress)
            return
        }
        if (!revalidate(file, identity)) return
        pendingExport = PendingExport(
            requestId = UUID.randomUUID().toString(),
            sourcePath = file.absolutePath,
            identity = identity,
            archive = true,
        )
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        if (!startPicker(intent, REQ_ARCHIVE_SCREENSHOTS)) {
            pendingExport = null
            toast(R.string.files_picker_unavailable)
        }
    }

    private fun startArchiveExport(
        file: File,
        identity: FileIdentity?,
        screenshots: List<Uri>,
        requestId: String? = null,
    ) {
        if (!revalidate(file, identity)) {
            pendingExport = null
            releaseScreenshotPermissions(screenshots)
            return
        }
        launchExportPicker(
            file = file,
            identity = identity,
            archive = true,
            screenshots = screenshots,
            title = file.nameWithoutExtension + "-session.zip",
            mime = "application/zip",
            requestId = requestId ?: UUID.randomUUID().toString(),
        )
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_IMPORT -> handleImportResult(resultCode, data)
            REQ_ARCHIVE_SCREENSHOTS -> handleScreenshotResult(resultCode, data)
            REQ_EXPORT -> handleExportResult(resultCode, data)
        }
    }

    private fun handleImportResult(resultCode: Int, data: Intent?) {
        val uri = if (resultCode == RESULT_OK) data?.data else null
        if (uri == null) {
            toast(R.string.files_import_cancelled)
            return
        }
        if (!SafUris.isAllowed(uri)) {
            toast(R.string.files_import_failed_provider)
            return
        }
        val name = queryName(uri)
        toast(R.string.files_importing)
        val appContext = applicationContext
        FileTaskRunner.submit({ Imports.importDocument(appContext, uri, name) }) { result ->
            val outcome = result.getOrElse { ImportOutcome.Failed(FileFailures.classify(it)) }
            val message = when (outcome) {
                is ImportOutcome.Imported -> appContext.getString(R.string.files_import_done, outcome.file.name)
                is ImportOutcome.Failed -> when (outcome.kind) {
                    FileFailureKind.STORAGE_FULL -> appContext.getString(R.string.files_import_failed_storage)
                    FileFailureKind.ACCESS_DENIED -> appContext.getString(R.string.files_import_failed_access)
                    FileFailureKind.DAMAGED_SOURCE, FileFailureKind.UNSUPPORTED ->
                        appContext.getString(R.string.files_import_failed_bad_file)
                    else -> appContext.getString(R.string.files_import_failed_provider)
                }
            }
            showToast(appContext, message, Toast.LENGTH_LONG)
            if (!isFinishing && !isDestroyed) refresh()
        }
    }

    private fun handleScreenshotResult(resultCode: Int, data: Intent?) {
        val request = pendingExport
        if (resultCode != RESULT_OK) {
            pendingExport = null
            request?.let { releaseScreenshotPermissions(it.screenshots) }
            toast(R.string.files_export_cancelled)
            return
        }
        val uris = ArrayList<Uri>()
        data?.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { uris.add(it) }
            }
        }
        if (uris.isEmpty()) data?.data?.let { uris.add(it) }
        if (uris.isEmpty()) {
            pendingExport = null
            request?.let { releaseScreenshotPermissions(it.screenshots) }
            toast(R.string.files_export_cancelled)
            return
        }
        if (uris.size > SessionArchive.MAX_SCREENSHOTS) {
            pendingExport = null
            request?.let { releaseScreenshotPermissions(it.screenshots) }
            toast(getString(R.string.files_export_failed_too_many_screenshots, SessionArchive.MAX_SCREENSHOTS))
            return
        }
        if (request == null) {
            // Activity state was lost before the screenshot picker returned.
            // Do not guess which capture was meant to be archived.
            toast(R.string.files_export_failed_source)
            return
        }
        if (uris.any { !SafUris.isAllowed(it) }) {
            pendingExport = null
            releaseScreenshotPermissions(request.screenshots)
            toast(R.string.files_export_failed_screenshots)
            return
        }
        for (uri in uris) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        pendingExport = null
        startArchiveExport(File(request.sourcePath), request.identity, uris, request.requestId)
    }

    private fun handleExportResult(resultCode: Int, data: Intent?) {
        val request = pendingExport
        pendingExport = null
        if (resultCode != RESULT_OK || data?.data == null) {
            if (request != null) {
                releaseScreenshotPermissions(request.screenshots)
                toast(R.string.files_export_cancelled)
            }
            return
        }
        val uri = data.data!!
        if (!SafUris.isAllowed(uri)) {
            if (request != null) {
                releaseScreenshotPermissions(request.screenshots)
                toast(R.string.files_export_failed_provider)
            }
            return
        }
        if (request == null) {
            // The picker returned a new document but the request was not
            // restored (for example after process death). Never guess. A
            // repeated delivery for a destination already handled by this
            // process is ignored silently; a first delivery cleans up the
            // empty document the picker created before reporting the loss.
            if (rememberExportDestination(uri)) {
                Exports.discardUnwrittenDestination(applicationContext, uri)
                showToast(
                    applicationContext,
                    getString(R.string.files_export_failed_source),
                    Toast.LENGTH_LONG,
                )
            }
            return
        }
        if (!claimExport(request.requestId)) {
            releaseScreenshotPermissions(request.screenshots)
            return
        }
        rememberExportDestination(uri)
        val file = File(request.sourcePath)
        if (!revalidate(file, request.identity)) {
            releaseScreenshotPermissions(request.screenshots)
            // The create-document picker may already have made an empty
            // destination. Remove it only if it is still empty, so an
            // existing destination is preserved.
            Exports.discardUnwrittenDestination(applicationContext, uri)
            return
        }
        val cfg = AppPrefs.load(this)
        toast(R.string.files_exporting)
        val appContext = applicationContext
        FileTaskRunner.submit({
            Exports.export(appContext, uri, request, cfg)
        }) { result ->
            val outcome = result.getOrElse { ExportOutcome.failed(FileFailures.classify(it)) }
            showExportOutcome(outcome, appContext)
            if (!isFinishing && !isDestroyed) refresh()
        }
    }

    private fun showExportOutcome(outcome: ExportOutcome, appContext: android.content.Context) {
        // Use the application context: the Activity may have been recreated
        // while the background export was finishing.
        val message = when {
            outcome.succeeded -> appContext.getString(R.string.files_export_done)
            outcome.destinationLeftPartial -> appContext.getString(R.string.files_export_failed_partial)
            else -> when (outcome.failure) {
                FileFailureKind.STORAGE_FULL -> appContext.getString(R.string.files_export_failed_storage)
                FileFailureKind.ACCESS_DENIED -> appContext.getString(R.string.files_export_failed_access)
                FileFailureKind.SOURCE_CHANGED -> appContext.getString(R.string.files_export_failed_source)
                FileFailureKind.ACTIVE_OUTPUT -> appContext.getString(R.string.files_active_blocked)
                FileFailureKind.DAMAGED_SOURCE, FileFailureKind.UNSUPPORTED ->
                    appContext.getString(R.string.files_export_failed_damaged)
                FileFailureKind.SCREENSHOT -> appContext.getString(R.string.files_export_failed_screenshots)
                FileFailureKind.PROVIDER_ERROR, null ->
                    appContext.getString(R.string.files_export_failed_provider)
            }
        }
        showToast(appContext, message, Toast.LENGTH_LONG)
    }

    private fun queryName(uri: Uri): String? {
        if (!SafUris.isAllowed(uri)) return null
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
        if (isFinishing) pendingExport?.let { releaseScreenshotPermissions(it.screenshots) }
        integrityDialog?.dismiss()
        integrityDialog = null
        resumed = false
        cancelPendingScan()
        removeFocusRestoreListener()
        scanExecutor.shutdownNow()
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PLAY_PATH = "play_path"
        private const val VIEW_KEY_ROW = "row"
        private const val VIEW_KEY_NAME = "name"
        private const val VIEW_KEY_META = "meta"
        private const val REQ_IMPORT = 201
        private const val REQ_EXPORT = 202
        private const val REQ_ARCHIVE_SCREENSHOTS = 203
        private const val CSV_PREVIEW_MAX_LINES = 200
        private const val CSV_PREVIEW_MAX_CHARS = 120_000
        private const val RESULT_MEMORY_LIMIT = 64

        private const val KEY_PENDING_ID = "files.pending.id"
        private const val KEY_PENDING_PATH = "files.pending.path"
        private const val KEY_PENDING_WAV = "files.pending.wav"
        private const val KEY_PENDING_EXTENDED = "files.pending.extended"
        private const val KEY_PENDING_ARCHIVE = "files.pending.archive"
        private const val KEY_PENDING_SCREENSHOTS = "files.pending.screenshots"
        private const val KEY_PENDING_HAS_IDENTITY = "files.pending.has_identity"
        private const val KEY_PENDING_IDENTITY_PATH = "files.pending.identity.path"
        private const val KEY_PENDING_FILE_KEY = "files.pending.identity.file_key"
        private const val KEY_PENDING_SIZE = "files.pending.identity.size"
        private const val KEY_PENDING_LAST_MODIFIED = "files.pending.identity.last_modified"
        private const val KEY_PENDING_CREATED = "files.pending.identity.created"

        /** Request ids that already started an export in this process. */
        private val startedExports = Collections.synchronizedSet(LinkedHashSet<String>())

        /** Destinations whose export result was already handled in this process. */
        private val handledDestinations = Collections.synchronizedSet(LinkedHashSet<String>())

        /** Returns true the first time [uri] is seen, false for a repeated delivery. */
        private fun rememberExportDestination(uri: Uri): Boolean = synchronized(handledDestinations) {
            val fresh = handledDestinations.add(uri.toString())
            while (handledDestinations.size > RESULT_MEMORY_LIMIT) {
                val oldest = handledDestinations.iterator()
                if (!oldest.hasNext()) break
                oldest.next()
                oldest.remove()
            }
            fresh
        }

        private fun claimExport(requestId: String): Boolean = synchronized(startedExports) {
            val claimed = startedExports.add(requestId)
            while (startedExports.size > RESULT_MEMORY_LIMIT) {
                val oldest = startedExports.iterator()
                if (!oldest.hasNext()) break
                oldest.next()
                oldest.remove()
            }
            claimed
        }
    }
}
