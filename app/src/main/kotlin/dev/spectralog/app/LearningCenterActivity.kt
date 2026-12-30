package dev.spectralog.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.spectralog.R
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Offline Learning center: a document library (README, USAGE, ALGORITHMS,
 * ARCHITECTURE, FORMAT and their zh-CN copies) bundled as generated assets at
 * build time, with a compact Markdown reader built from programmatic Views.
 * The library also links to the GitHub repository for the online-only
 * validation, development and work-plan documents. Fully offline otherwise:
 * no WebView, no raw HTML rendering, no network access in the reader.
 */
class LearningCenterActivity : LocalizedActivity() {

    private data class Location(val path: String, var anchor: String?)

    private data class LoadedDoc(val doc: ParsedDocument, val rendered: RenderedDoc)

    private lateinit var root: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var contentsButton: TextView
    private lateinit var contentContainer: FrameLayout

    private var docListView: ListView? = null
    private var docAdapter: DocAdapter? = null
    private var currentDoc: LoadedDoc? = null
    private var currentPath: String? = null
    private var standaloneAsset = false
    private val history = ArrayList<Location>()
    /** Saved first-visible row + top offset per document path. */
    private val positions = HashMap<String, Pair<Int, Int>>()
    private var loadGeneration = 0
    private var backCallback: OnBackInvokedCallback? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var ioExecutor: ExecutorService
    private val imageCache = LruCache<String, Bitmap>(8 * 1024 * 1024)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ioExecutor = Executors.newSingleThreadExecutor()
        buildUi()
        setContentView(root)
        UiTheme.applySystemBars(this, root)
        registerBackCallback()
        if (savedInstanceState != null) {
            val path = savedInstanceState.getString(KEY_PATH)
            if (path != null) {
                val position = if (savedInstanceState.containsKey(KEY_POSITION)) {
                    savedInstanceState.getInt(KEY_POSITION).takeIf { it >= 0 }
                } else {
                    null
                }
                loadDocument(path, savedInstanceState.getString(KEY_ANCHOR), initialPosition = position)
            } else {
                showLibrary()
            }
        } else {
            handleIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        if (recreateIfAppearanceStale()) return
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val path = currentPath
        if (path != null) {
            outState.putString(KEY_PATH, path)
            history.lastOrNull()?.anchor?.let { outState.putString(KEY_ANCHOR, it) }
            val lv = docListView
            if (lv != null && currentDoc != null) {
                outState.putInt(KEY_POSITION, lv.firstVisiblePosition.coerceAtLeast(0))
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        backCallback = null
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) handleBack()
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
            contentDescription = getString(R.string.learning_back)
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener { handleBack() }
        }
        titleView = TextView(this).apply {
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(color(R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        contentsButton = TextView(this).apply {
            text = getString(R.string.learning_contents)
            textSize = 13f
            setTextColor(color(R.color.accent))
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48))
            setOnClickListener { showContents() }
        }
        toolbar.addView(back)
        toolbar.addView(titleView)
        toolbar.addView(contentsButton)
        contentContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(toolbar)
        root.addView(contentContainer)
    }

    private fun setToolbarTitle(text: String, showContents: Boolean) {
        titleView.text = text
        contentsButton.visibility = if (showContents) View.VISIBLE else View.GONE
    }

    private fun showContent(view: View) {
        contentContainer.removeAllViews()
        contentContainer.addView(view)
    }

    private fun showLibrary() {
        loadGeneration++
        currentPath = null
        currentDoc = null
        docAdapter = null
        docListView = null
        history.clear()
        setToolbarTitle(getString(R.string.learning_center_title), showContents = false)

        val scroll = ScrollView(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        column.addView(TextView(this).apply {
            text = getString(R.string.learning_center_subtitle)
            textSize = 13f
            setTextColor(color(R.color.text_secondary))
            setPadding(dp(2), 0, dp(2), dp(12))
        })
        val chinese = isChinese()
        for (item in LearningDocs.libraryItems()) {
            when (item) {
                is LearningLibraryItem.Document -> {
                    val doc = item.doc
                    addLibraryRow(
                        column = column,
                        titleText = getString(titleRes(doc)),
                        descText = getString(descRes(doc)),
                    ) {
                        val path = doc.pathFor(chinese) { assetExists(it) }
                        loadDocument(path, null)
                    }
                }
                is LearningLibraryItem.OnlineRepository -> {
                    addLibraryRow(
                        column = column,
                        titleText = getString(R.string.learning_online_repo_title),
                        descText = getString(R.string.learning_online_repo_desc),
                    ) {
                        openExternal(item.url)
                    }
                }
            }
        }
        scroll.addView(column)
        showContent(scroll)
    }

    private fun addLibraryRow(
        column: LinearLayout,
        titleText: String,
        descText: String,
        onClick: () -> Unit,
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(color(R.color.panel))
                setStroke(dp(1), color(R.color.divider))
            }
            contentDescription = "$titleText. $descText"
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = titleText
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(color(R.color.text_primary))
        })
        row.addView(TextView(this).apply {
            text = descText
            textSize = 12f
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(3), 0, 0)
        })
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = dp(8)
        row.layoutParams = lp
        column.addView(row)
    }

    private fun showError(message: String) {
        val tv = TextView(this).apply {
            text = message
            textSize = 14f
            setTextColor(color(R.color.text_secondary))
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(32), dp(24), dp(32))
            contentDescription = message
        }
        showContent(FrameLayout(this).apply { addView(tv) })
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // ----------------------------------------------------------- navigation

    private fun handleIntent(intent: Intent?) {
        val explicitPath = intent?.getStringExtra(EXTRA_PATH)
        val settingId = intent?.getStringExtra(EXTRA_SETTING_ID)
        val textAsset = intent?.getStringExtra(EXTRA_TEXT_ASSET)
        val anchor = intent?.getStringExtra(EXTRA_ANCHOR)
        when {
            textAsset != null -> {
                standaloneAsset = true
                loadDocument(
                    textAsset,
                    anchor,
                    titleOverrideRes = textAssetTitleRes(textAsset),
                    showContents = false,
                )
            }
            explicitPath != null -> loadDocument(explicitPath, anchor)
            settingId != null -> {
                val target = SettingsHelpLinks.targetFor(settingId)
                val (path, targetAnchor) = SettingsHelpLinks.resolve(target, isChinese()) { assetExists(it) }
                loadDocument(path, anchor ?: targetAnchor)
            }
            else -> showLibrary()
        }
    }

    private fun loadDocument(
        path: String,
        anchor: String?,
        addToHistory: Boolean = true,
        initialPosition: Int? = null,
        titleOverrideRes: Int? = null,
        showContents: Boolean = true,
    ) {
        if (currentPath != null) saveScrollPosition()
        if (addToHistory) {
            val last = history.lastOrNull()
            if (last == null || last.path != path || last.anchor != anchor) history.add(Location(path, anchor))
            else last.anchor = anchor
        }
        currentPath = path
        currentDoc = null
        val doc = LearningDoc.byPath(path)
        setToolbarTitle(
            getString(titleOverrideRes ?: doc?.let { titleRes(it) } ?: R.string.learning_center_title),
            showContents = showContents,
        )

        val generation = ++loadGeneration
        val loading = ProgressBar(this).apply {
            isIndeterminate = true
            contentDescription = getString(R.string.learning_loading)
        }
        val loadingWrap = FrameLayout(this).apply {
            contentDescription = getString(R.string.learning_loading)
            addView(loading, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        showContent(loadingWrap)

        val asset = LearningDocs.assetPath(path)
        ioExecutor.execute {
            val loaded = try {
                val markdown = assets.open(asset).use { input -> String(input.readBytes(), Charsets.UTF_8) }
                val parsed = MarkdownParser.parse(markdown)
                LoadedDoc(parsed, buildLearningRows(parsed))
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (generation != loadGeneration || isFinishing || isDestroyed) return@post
                if (loaded == null) {
                    showError(getString(R.string.learning_doc_missing))
                    return@post
                }
                if (loaded.doc.blocks.isEmpty()) {
                    showError(getString(R.string.learning_empty_doc))
                    return@post
                }
                showReader(loaded, requestedAnchor = anchor, initialPosition = initialPosition)
            }
        }
    }

    private fun showReader(loaded: LoadedDoc, requestedAnchor: String?, initialPosition: Int?) {
        var targetRow: Int? = null
        if (requestedAnchor != null) {
            val slug = LearningDocs.resolveAnchor(loaded.doc.headings, requestedAnchor)
            if (slug != null) {
                targetRow = loaded.rendered.anchorRows[slug]
                history.lastOrNull()?.let { if (it.path == currentPath) it.anchor = slug }
            } else {
                toast(getString(R.string.learning_link_unavailable))
            }
        }
        currentDoc = loaded
        val adapter = DocAdapter(loaded.rendered)
        docAdapter = adapter
        val lv = docListView ?: ListView(this).apply {
            setBackgroundColor(color(R.color.bg))
            setPadding(dp(14), dp(4), dp(14), dp(12))
            clipToPadding = false
            divider = null
            dividerHeight = 0
            selector = ColorDrawable(Color.TRANSPARENT)
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            setOnItemClickListener(null as AdapterView.OnItemClickListener?)
        }.also { docListView = it }
        lv.adapter = adapter
        showContent(lv)
        val row = targetRow
        val saved = currentPath?.let { positions[it] }
        when {
            row != null -> lv.setSelectionFromTop(row, dp(4))
            initialPosition != null -> lv.setSelectionFromTop(initialPosition, 0)
            saved != null -> lv.setSelectionFromTop(saved.first, saved.second)
        }
        lv.requestLayout()
    }

    private fun saveScrollPosition() {
        val path = currentPath ?: return
        val lv = docListView ?: return
        if (currentDoc == null) return
        val first = lv.firstVisiblePosition
        if (first >= 0) positions[path] = first to (lv.getChildAt(0)?.top ?: 0)
    }

    private fun handleBack() {
        if (currentPath == null) {
            finish()
            return
        }
        saveScrollPosition()
        if (history.size > 1) {
            history.removeAt(history.lastIndex)
            val location = history.last()
            loadDocument(location.path, location.anchor, addToHistory = false)
        } else if (standaloneAsset) {
            history.clear()
            finish()
        } else {
            history.clear()
            showLibrary()
        }
    }

    private fun showContents() {
        val loaded = currentDoc ?: return
        val headings = loaded.doc.headings
        if (headings.isEmpty()) {
            toast(getString(R.string.learning_no_contents))
            return
        }
        val titles = headings.map { heading ->
            "  ".repeat((heading.level - 1).coerceIn(0, 4)) + MarkdownInline.plainText(heading.text)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.learning_contents)
            .setItems(titles) { _, which -> jumpToAnchor(headings[which].slug) }
            .setPositiveButton(android.R.string.cancel, null)
            .show()
    }

    private fun jumpToAnchor(anchor: String) {
        val loaded = currentDoc ?: return
        val slug = LearningDocs.resolveAnchor(loaded.doc.headings, anchor)
        if (slug == null) {
            toast(getString(R.string.learning_link_unavailable))
            return
        }
        val row = loaded.rendered.anchorRows[slug] ?: return
        docListView?.setSelectionFromTop(row, dp(4))
    }

    private fun handleLink(href: String) {
        val path = currentPath ?: return
        when (val link = LearningDocs.resolveLink(path, href)) {
            is DocLink.Anchor -> jumpToAnchor(link.anchor)
            is DocLink.Document -> loadDocument(link.path, link.anchor)
            is DocLink.TextAsset -> showTextAsset(link.path)
            is DocLink.External -> openExternal(link.url)
            is DocLink.Image -> showTextAsset(link.path)
            is DocLink.Unresolved -> toast(getString(R.string.learning_link_unavailable))
        }
    }

    private fun showTextAsset(path: String) {
        if (path in LearningDocs.textAssetPaths) {
            loadDocument(
                path,
                null,
                titleOverrideRes = textAssetTitleRes(path),
                showContents = false,
            )
            return
        }
        ioExecutor.execute {
            val text = try {
                assets.open(LearningDocs.assetPath(path)).use { input -> String(input.readBytes(), Charsets.UTF_8) }
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                AlertDialog.Builder(this)
                    .setTitle(path)
                    .setMessage(text ?: getString(R.string.learning_doc_missing))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private fun openExternal(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.learning_external_unavailable))
        } catch (e: Exception) {
            toast(getString(R.string.learning_external_unavailable))
        }
    }

    private fun textAssetTitleRes(path: String): Int? = when (path) {
        "LICENSE" -> R.string.about_license
        "NOTICE" -> R.string.about_notice
        else -> null
    }

    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback { handleBack() }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
    }

    // ------------------------------------------------------------- helpers

    private fun isChinese(): Boolean =
        LearningDocs.isChineseLanguage(resources.configuration.locales[0].toLanguageTag())

    private fun assetExists(path: String): Boolean = try {
        assets.open(LearningDocs.assetPath(path)).use { true }
    } catch (e: IOException) {
        false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private fun titleRes(doc: LearningDoc): Int = when (doc) {
        LearningDoc.OVERVIEW -> R.string.learning_doc_readme_title
        LearningDoc.USAGE -> R.string.learning_doc_usage_title
        LearningDoc.ALGORITHMS -> R.string.learning_doc_algorithms_title
        LearningDoc.ARCHITECTURE -> R.string.learning_doc_architecture_title
        LearningDoc.FORMAT -> R.string.learning_doc_format_title
    }

    private fun descRes(doc: LearningDoc): Int = when (doc) {
        LearningDoc.OVERVIEW -> R.string.learning_doc_readme_desc
        LearningDoc.USAGE -> R.string.learning_doc_usage_desc
        LearningDoc.ALGORITHMS -> R.string.learning_doc_algorithms_desc
        LearningDoc.ARCHITECTURE -> R.string.learning_doc_architecture_desc
        LearningDoc.FORMAT -> R.string.learning_doc_format_desc
    }

    // ---------------------------------------------------- inline rendering

    private fun spannable(text: String): CharSequence {
        val sb = SpannableStringBuilder()
        appendInline(sb, MarkdownInline.parse(text))
        return sb
    }

    private fun appendInline(sb: SpannableStringBuilder, nodes: List<MdInline>) {
        for (node in nodes) {
            when (node) {
                is MdInline.Text -> sb.append(node.text)
                is MdInline.Code -> {
                    val start = sb.length
                    sb.append(node.text)
                    val end = sb.length
                    sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(color(R.color.button_bg)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdInline.Bold -> {
                    val start = sb.length
                    appendInline(sb, node.children)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdInline.Italic -> {
                    val start = sb.length
                    appendInline(sb, node.children)
                    sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdInline.Link -> {
                    val start = sb.length
                    appendInline(sb, node.children)
                    val end = sb.length
                    val href = node.href
                    sb.setSpan(object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            handleLink(href)
                        }

                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = color(R.color.accent)
                            ds.isUnderlineText = true
                        }
                    }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdInline.Image -> sb.append(
                    node.alt.ifEmpty { getString(R.string.learning_image_unavailable) },
                )
                MdInline.LineBreak -> sb.append('\n')
            }
        }
    }

    private fun hasLinks(cs: CharSequence): Boolean {
        if (cs !is Spanned) return false
        return cs.getSpans(0, cs.length, ClickableSpan::class.java).isNotEmpty()
    }

    private fun applyMovement(tv: TextView, cs: CharSequence) {
        tv.movementMethod = if (hasLinks(cs)) LinkMovementMethod.getInstance() else null
    }

    private fun listParams(): AbsListView.LayoutParams =
        AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun rowDividerBackground(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(6).toFloat()
        setColor(color(R.color.panel))
        setStroke(dp(1), color(R.color.divider))
    }

    // ------------------------------------------------------------- Adapter

    private inner class DocAdapter(private val doc: RenderedDoc) : BaseAdapter() {
        override fun getCount(): Int = doc.rows.size

        override fun getItem(position: Int): Any = doc.rows[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = doc.rows[position]
            val view = when (row) {
                is LearningRow.Heading -> headingView(convertView, row)
                is LearningRow.Paragraph -> paragraphView(convertView, row)
                is LearningRow.ListItem -> listItemView(convertView, row)
                is LearningRow.Code -> codeView(convertView, row)
                is LearningRow.TableRow -> tableRowView(convertView, row)
                LearningRow.Rule -> ruleView(convertView)
                is LearningRow.Image -> imageRowView(convertView, row)
            }
            if (view.layoutParams == null) view.layoutParams = listParams()
            return view
        }
    }

    private fun headingView(convertView: View?, row: LearningRow.Heading): View {
        val tv: TextView = if (convertView is TextView && convertView.tag == TAG_HEADING) {
            convertView
        } else {
            TextView(this).apply {
                tag = TAG_HEADING
                layoutParams = listParams()
                setTextColor(color(R.color.text_primary))
                setTypeface(null, Typeface.BOLD)
            }
        }
        tv.textSize = when (row.level) {
            1 -> 20f
            2 -> 17f
            3 -> 15f
            else -> 14f
        }
        tv.setPadding(
            dp(LearningSpacing.BODY_LEFT_DP),
            dp(LearningSpacing.headingTopDp(row.level)),
            dp(2),
            dp(LearningSpacing.HEADING_BOTTOM_DP),
        )
        tv.text = row.text
        tv.movementMethod = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) tv.isAccessibilityHeading = true
        return tv
    }

    private fun paragraphView(convertView: View?, row: LearningRow.Paragraph): View {
        val tv: TextView = if (convertView is TextView && convertView.tag == TAG_PARAGRAPH) {
            convertView
        } else {
            TextView(this).apply {
                tag = TAG_PARAGRAPH
                layoutParams = listParams()
                textSize = 14f
                setLineSpacing(0f, 1.3f)
            }
        }
        val quote = row.style == LearningRow.Paragraph.Style.QUOTE
        tv.setTextColor(color(if (quote) R.color.text_secondary else R.color.text_primary))
        tv.setPadding(
            dp(LearningSpacing.paragraphLeftDp(quote)),
            dp(LearningSpacing.paragraphTopDp(quote)),
            dp(2),
            dp(LearningSpacing.paragraphBottomDp(quote)),
        )
        tv.background = if (quote) {
            GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.panel))
                setStroke(dp(1), color(R.color.divider))
            }
        } else {
            null
        }
        val text = spannable(row.text)
        tv.text = text
        applyMovement(tv, text)
        return tv
    }

    private fun listItemView(convertView: View?, row: LearningRow.ListItem): View {
        val tv: TextView = if (convertView is TextView && convertView.tag == TAG_LIST_ITEM) {
            convertView
        } else {
            TextView(this).apply {
                tag = TAG_LIST_ITEM
                layoutParams = listParams()
                textSize = 14f
                setLineSpacing(0f, 1.2f)
                setTextColor(color(R.color.text_primary))
            }
        }
        tv.setPadding(
            dp(12 + row.depth * 14),
            dp(LearningSpacing.LIST_ITEM_TOP_DP),
            dp(2),
            dp(LearningSpacing.LIST_ITEM_BOTTOM_DP),
        )
        val sb = SpannableStringBuilder()
        sb.append(row.marker).append("  ")
        appendInline(sb, MarkdownInline.parse(row.text))
        tv.text = sb
        applyMovement(tv, sb)
        return tv
    }

    private fun codeView(convertView: View?, row: LearningRow.Code): View {
        val hsv: HorizontalScrollView = if (convertView is HorizontalScrollView && convertView.tag == TAG_CODE) {
            convertView
        } else {
            HorizontalScrollView(this).apply {
                tag = TAG_CODE
                layoutParams = listParams()
                isFillViewport = false
                addView(TextView(this@LearningCenterActivity).apply {
                    tag = TAG_CODE_TEXT
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    typeface = Typeface.MONOSPACE
                    textSize = 12f
                    setTextColor(color(R.color.text_primary))
                    setLineSpacing(0f, 1.15f)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        hsv.setPadding(dp(2), dp(LearningSpacing.CODE_TOP_DP), dp(2), dp(LearningSpacing.CODE_BOTTOM_DP))
        val tv = hsv.getChildAt(0) as TextView
        tv.background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(color(R.color.panel))
            setStroke(dp(1), color(R.color.divider))
        }
        tv.text = row.code
        return hsv
    }

    private fun tableRowView(convertView: View?, row: LearningRow.TableRow): View {
        return when (LearningTable.modeFor(row.columns)) {
            LearningTableMode.COMPACT_GRID -> compactTableRow(convertView, row)
            LearningTableMode.STACKED -> stackedTableRow(convertView, row)
        }
    }

    private fun compactTableRow(convertView: View?, row: LearningRow.TableRow): View {
        val columns = LearningTable.columnCount(row.columns)
        val existing = convertView as? FrameLayout
        val existingCard = existing?.takeIf {
            it.tag == TAG_TABLE_COMPACT && it.childCount == 1 && it.getChildAt(0) is LearningTableRowView
        }?.getChildAt(0) as? LearningTableRowView
        val wrapper: FrameLayout
        val card: LearningTableRowView
        if (existing != null && existingCard != null && existingCard.childCount == columns) {
            wrapper = existing
            card = existingCard
        } else {
            wrapper = FrameLayout(this).apply {
                tag = TAG_TABLE_COMPACT
                layoutParams = listParams()
                setPadding(0, 0, 0, dp(LearningSpacing.TABLE_ROW_GAP_DP))
            }
            card = LearningTableRowView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                for (i in 0 until columns) {
                    addView(TextView(this@LearningCenterActivity).apply {
                        textSize = 13f
                        setLineSpacing(0f, 1.2f)
                        gravity = Gravity.TOP
                        setPadding(dp(8), dp(7), dp(8), dp(7))
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f,
                        )
                    })
                }
            }
            wrapper.addView(card)
        }
        card.setCardStyle(
            fillColor = color(if (row.header) R.color.button_bg else R.color.panel),
            borderColor = color(R.color.divider),
            cornerDp = 6,
            strokeDp = 1,
        )
        val cells = LearningTable.cells(row.cells, columns)
        for (i in 0 until columns) {
            val cell = card.getChildAt(i) as TextView
            val sb = SpannableStringBuilder(spannable(cells[i]))
            if (row.header && sb.isNotEmpty()) {
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            cell.text = sb
            cell.setTextColor(color(R.color.text_primary))
            cell.background = null
            applyMovement(cell, sb)
        }
        return wrapper
    }

    private fun stackedTableRow(convertView: View?, row: LearningRow.TableRow): View {
        val columns = LearningTable.columnCount(row.columns)
        val wrapper: FrameLayout
        val tv: TextView
        if (convertView is FrameLayout && convertView.tag == TAG_TABLE_STACKED && convertView.childCount == 1) {
            wrapper = convertView
            tv = wrapper.getChildAt(0) as TextView
        } else {
            wrapper = FrameLayout(this).apply {
                tag = TAG_TABLE_STACKED
                layoutParams = listParams()
                setPadding(0, 0, 0, dp(LearningSpacing.TABLE_ROW_GAP_DP))
            }
            tv = TextView(this).apply {
                textSize = 13f
                setLineSpacing(0f, 1.2f)
                setTextColor(color(R.color.text_primary))
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            wrapper.addView(
                tv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val cells = LearningTable.cells(row.cells, columns)
        val labels = row.labels
        val sb = SpannableStringBuilder()
        if (row.header) {
            cells.forEachIndexed { index, cell ->
                if (index > 0) sb.append(" · ")
                sb.append(spannable(cell))
            }
            if (sb.isNotEmpty()) {
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            tv.background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.divider))
            }
        } else {
            cells.forEachIndexed { index, cell ->
                if (index > 0) sb.append('\n')
                val label = labels.getOrElse(index) { "" }
                if (label.isNotEmpty()) {
                    sb.append(label).append(": ")
                    val end = sb.length - 2
                    sb.setSpan(
                        StyleSpan(Typeface.BOLD),
                        end - label.length,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                sb.append(spannable(cell))
            }
            tv.background = rowDividerBackground().apply {
                setColor(color(R.color.panel))
            }
        }
        tv.text = sb
        applyMovement(tv, sb)
        return wrapper
    }

    private fun ruleView(convertView: View?): View {
        val wrapper: FrameLayout = if (convertView is FrameLayout && convertView.tag == TAG_RULE) {
            convertView
        } else {
            FrameLayout(this).apply {
                tag = TAG_RULE
                layoutParams = AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(LearningSpacing.RULE_HEIGHT_DP),
                )
                addView(View(this@LearningCenterActivity).apply {
                    setBackgroundColor(color(R.color.divider))
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1), Gravity.CENTER_VERTICAL))
            }
        }
        return wrapper
    }

    private fun imageRowView(convertView: View?, row: LearningRow.Image): View {
        val wrapper: LinearLayout
        val iv: ImageView
        val caption: TextView
        if (convertView is LinearLayout && convertView.tag == TAG_IMAGE) {
            wrapper = convertView
            iv = wrapper.getChildAt(0) as ImageView
            caption = wrapper.getChildAt(1) as TextView
        } else {
            wrapper = LinearLayout(this).apply {
                tag = TAG_IMAGE
                orientation = LinearLayout.VERTICAL
                layoutParams = listParams()
                setPadding(
                    dp(LearningSpacing.BODY_LEFT_DP),
                    dp(LearningSpacing.IMAGE_TOP_DP),
                    dp(2),
                    dp(LearningSpacing.IMAGE_BOTTOM_DP),
                )
            }
            iv = ImageView(this).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            caption = TextView(this).apply {
                textSize = 12f
                setTextColor(color(R.color.text_secondary))
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(4), 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            wrapper.addView(iv)
            wrapper.addView(caption)
        }
        val resolved = currentPath?.let { LearningDocs.resolveLink(it, row.src) }
        if (resolved !is DocLink.Image) {
            iv.setImageDrawable(null)
            iv.visibility = View.GONE
            iv.contentDescription = null
            caption.text = getString(R.string.learning_image_unavailable)
            caption.visibility = View.VISIBLE
            return wrapper
        }
        val asset = LearningDocs.assetPath(resolved.path)
        val unavailable = getString(R.string.learning_image_unavailable)
        iv.contentDescription = row.alt.ifEmpty { unavailable }
        caption.text = row.alt
        caption.visibility = if (row.alt.isEmpty()) View.GONE else View.VISIBLE
        iv.tag = asset
        val cached = imageCache.get(asset)
        if (cached != null) {
            iv.setImageBitmap(cached)
            iv.visibility = View.VISIBLE
            return wrapper
        }
        iv.setImageDrawable(null)
        iv.visibility = View.INVISIBLE
        ioExecutor.execute {
            val bitmap = try {
                assets.open(asset).use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (bitmap != null) imageCache.put(asset, bitmap)
                if (iv.tag != asset) return@post
                if (bitmap != null) {
                    iv.setImageBitmap(bitmap)
                    iv.visibility = View.VISIBLE
                } else {
                    iv.setImageDrawable(null)
                    iv.visibility = View.GONE
                    caption.text = unavailable
                    caption.visibility = View.VISIBLE
                }
            }
        }
        return wrapper
    }

    companion object {
        const val EXTRA_SETTING_ID = "setting_id"
        const val EXTRA_PATH = "doc_path"
        const val EXTRA_ANCHOR = "doc_anchor"
        const val EXTRA_TEXT_ASSET = "text_asset"

        private const val KEY_PATH = "learning_path"
        private const val KEY_ANCHOR = "learning_anchor"
        private const val KEY_POSITION = "learning_position"

        private const val TAG_HEADING = "md_heading"
        private const val TAG_PARAGRAPH = "md_paragraph"
        private const val TAG_LIST_ITEM = "md_list_item"
        private const val TAG_CODE = "md_code"
        private const val TAG_CODE_TEXT = "md_code_text"
        private const val TAG_TABLE_COMPACT = "md_table_compact"
        private const val TAG_TABLE_STACKED = "md_table_stacked"
        private const val TAG_RULE = "md_rule"
        private const val TAG_IMAGE = "md_image"
    }
}
