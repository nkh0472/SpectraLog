package dev.spectralog.app

import java.util.Locale

/**
 * The project documents bundled offline in the Learning center. Paths are
 * relative to the repository root and mirror the bundled asset layout under
 * [LearningDocs.ASSET_ROOT]. Pure Kotlin (no Android types) so selection,
 * resolution and navigation are unit-testable on the JVM.
 */
enum class LearningDoc(val id: String, val englishPath: String, val chinesePath: String) {
    OVERVIEW("readme", "README.md", "README.zh-CN.md"),
    USAGE("usage", "docs/USAGE.md", "docs/zh-CN/USAGE.md"),
    ALGORITHMS("algorithms", "docs/ALGORITHMS.md", "docs/zh-CN/ALGORITHMS.md"),
    ARCHITECTURE("architecture", "docs/ARCHITECTURE.md", "docs/zh-CN/ARCHITECTURE.md"),
    FORMAT("format", "docs/FORMAT.md", "docs/zh-CN/FORMAT.md");

    /**
     * Path to open for this document in the chosen language: the Chinese copy
     * when Chinese is selected and present, otherwise the English copy (also
     * when a Chinese copy is missing). [exists] is a relative-path predicate.
     */
    fun pathFor(chinese: Boolean, exists: (String) -> Boolean): String =
        if (chinese && exists(chinesePath)) chinesePath else englishPath

    fun isChinesePath(path: String): Boolean = path == chinesePath

    companion object {
        fun byId(id: String): LearningDoc? = entries.firstOrNull { it.id == id }

        fun byPath(path: String): LearningDoc? =
            entries.firstOrNull { it.englishPath == path || it.chinesePath == path }
    }
}

/** One top-level entry of the Learning center library, in display order. */
sealed interface LearningLibraryItem {
    /** Bundled offline document, opened in the reader. */
    data class Document(val doc: LearningDoc) : LearningLibraryItem

    /** Opens the project's GitHub repository in the browser (online-only docs). */
    data class OnlineRepository(val url: String) : LearningLibraryItem
}

/** How a Markdown link resolves inside the offline document library. */
sealed interface DocLink {
    /** Same-document heading anchor (`#anchor`). */
    data class Anchor(val anchor: String) : DocLink

    /** Bundled Markdown document (optionally with a heading anchor). */
    data class Document(val path: String, val anchor: String?) : DocLink

    /** Bundled image asset referenced by a document. */
    data class Image(val path: String) : DocLink

    /** Plain-text asset bundled with the docs (`LICENSE`, `NOTICE`). */
    data class TextAsset(val path: String) : DocLink

    /** External `http`/`https` link, opened outside the app by the caller. */
    data class External(val url: String) : DocLink

    /** Anything that cannot be resolved safely inside the library. */
    data class Unresolved(val href: String) : DocLink
}

/**
 * Catalog, locale selection, link resolution and render-plan flattening for the
 * offline Learning center. All functions are deterministic and Android-free.
 */
object LearningDocs {
    /** Asset directory (under the app's merged assets) holding the bundled docs. */
    const val ASSET_ROOT = "learning"

    /** Canonical GitHub repository, used for documents that stay online only. */
    const val REPOSITORY_URL = "https://github.com/nkh0472/SpectraLog"

    /** Bundled image directory, relative to the repository root. */
    const val IMAGE_DIR = "docs/images/"

    /**
     * Documents that remain in the repository but are not bundled offline.
     * The Learning center links to them on GitHub (see [onlineDocUrl]).
     */
    val onlineOnlyDocPaths: List<String> = listOf(
        "docs/VALIDATION.md",
        "docs/zh-CN/VALIDATION.md",
        "docs/DEVELOPMENT.md",
        "docs/zh-CN/DEVELOPMENT.md",
        "docs/TODO.md",
        "docs/zh-CN/TODO.md",
    )

    /** All Markdown documents bundled as assets, relative to the repository root. */
    val markdownPaths: List<String> =
        (listOf("README.md", "README.zh-CN.md") +
            LearningDoc.entries.flatMap { listOf(it.englishPath, it.chinesePath) }).distinct()

    /** Plain-text assets shipped next to the docs so README links resolve. */
    val textAssetPaths: List<String> = listOf("LICENSE", "NOTICE")

    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif")

    /** Library entries: every bundled document followed by the online repository. */
    fun libraryItems(): List<LearningLibraryItem> =
        LearningDoc.entries.map { LearningLibraryItem.Document(it) } +
            LearningLibraryItem.OnlineRepository(REPOSITORY_URL)

    /** Absolute GitHub blob URL for a repository-relative document path. */
    fun onlineDocUrl(path: String): String = "$REPOSITORY_URL/blob/main/$path"

    /** Asset path for a repo-relative document path (`docs/USAGE.md` → `learning/docs/USAGE.md`). */
    fun assetPath(relative: String): String = "$ASSET_ROOT/$relative"

    /** True when a resource-language tag selects the Chinese documentation. */
    fun isChineseLanguage(languageTag: String?): Boolean {
        val normalized = languageTag?.trim()?.replace('_', '-')?.lowercase(Locale.ROOT).orEmpty()
        return normalized == "zh" || normalized.startsWith("zh-")
    }

    /**
     * Resolves a Markdown link [rawHref] found in the document at [currentPath]
     * (repo-relative, e.g. `docs/zh-CN/USAGE.md`). Never throws: anything that
     * cannot be navigated safely inside the library becomes [DocLink.Unresolved].
     */
    fun resolveLink(currentPath: String, rawHref: String): DocLink {
        val href = rawHref.trim()
        if (href.isEmpty()) return DocLink.Unresolved(rawHref)
        if (href.startsWith("#")) {
            val anchor = percentDecode(href.substring(1)).trim()
            return if (anchor.isEmpty()) DocLink.Unresolved(rawHref) else DocLink.Anchor(anchor)
        }
        val lower = href.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) return DocLink.External(href)
        // Any other URI scheme (javascript:, mailto:, tel:, file:, data:, ...) is not handled.
        if (SCHEME.containsMatchIn(href)) return DocLink.Unresolved(rawHref)

        val withoutFragment = href.substringBefore('#')
        val anchor = if (href.contains('#')) {
            percentDecode(href.substringAfter('#')).trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val cleanPath = percentDecode(withoutFragment.substringBefore('?')).replace('\\', '/')
        val baseDir = currentPath.substringBeforeLast('/', "")
        val normalized = normalizePath(baseDir, cleanPath) ?: return DocLink.Unresolved(rawHref)
        if (normalized.isEmpty()) return DocLink.Unresolved(rawHref)
        val ext = normalized.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext == "md" ->
                if (normalized in markdownPaths) DocLink.Document(normalized, anchor) else DocLink.Unresolved(rawHref)
            ext in IMAGE_EXTS && normalized.startsWith(IMAGE_DIR) -> DocLink.Image(normalized)
            normalized in textAssetPaths -> DocLink.TextAsset(normalized)
            else -> DocLink.Unresolved(rawHref)
        }
    }

    /**
     * Normalizes [relative] against [baseDir] (both slash-separated, repo-relative).
     * Returns null when the path escapes the repository root.
     */
    fun normalizePath(baseDir: String, relative: String): String? {
        val stack = ArrayList<String>()
        if (baseDir.isNotEmpty()) {
            for (part in baseDir.split('/')) if (part.isNotEmpty() && part != ".") stack += part
        }
        for (part in relative.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> {
                    if (stack.isEmpty()) return null
                    stack.removeAt(stack.size - 1)
                }
                else -> stack += part
            }
        }
        return stack.joinToString("/")
    }

    /**
     * Finds the slug of the heading that [anchor] refers to: an exact slug
     * match (as written in the docs) or the slugified form of [anchor] (so
     * `#Quick start` style anchors also work). Returns null when nothing matches.
     */
    fun resolveAnchor(headings: List<MdBlock.Heading>, anchor: String): String? {
        val target = anchor.trim()
        if (target.isEmpty()) return null
        headings.firstOrNull { it.slug == target }?.let { return it.slug }
        val lower = target.lowercase(Locale.ROOT)
        headings.firstOrNull { it.slug == lower }?.let { return it.slug }
        val slugged = Slugger.slugBase(target)
        return headings.firstOrNull { it.slug == slugged }?.slug
    }

    /** Decodes `%XX` UTF-8 escapes; leaves malformed sequences untouched. */
    fun percentDecode(value: String): String {
        if (!value.contains('%')) return value
        val out = StringBuilder()
        val bytes = java.io.ByteArrayOutputStream()
        fun flushBytes() {
            if (bytes.size() > 0) {
                out.append(String(bytes.toByteArray(), Charsets.UTF_8))
                bytes.reset()
            }
        }
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hi = Character.digit(value[i + 1], 16)
                val lo = Character.digit(value[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            flushBytes()
            out.append(c)
            i++
        }
        flushBytes()
        return out.toString()
    }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
}

/** One view row of a rendered Markdown document (flat, recyclable list). */
sealed interface LearningRow {
    /** Heading anchor slug, or null for non-heading rows. */
    val anchor: String? get() = null

    data class Heading(val level: Int, val text: String, val slug: String) : LearningRow {
        override val anchor: String? get() = slug
    }

    data class Paragraph(val text: String, val style: Style = Style.BODY) : LearningRow {
        enum class Style { BODY, QUOTE }
    }

    data class ListItem(val depth: Int, val marker: String, val text: String) : LearningRow

    data class Code(val language: String, val code: String) : LearningRow

    data class TableRow(
        val cells: List<String>,
        val columns: Int,
        val header: Boolean,
        val last: Boolean,
        /** Plain-text column labels (from the table header) for narrow-screen stacking. */
        val labels: List<String> = emptyList(),
    ) : LearningRow

    data object Rule : LearningRow

    data class Image(val src: String, val alt: String) : LearningRow
}

/** Flattened render plan for one document: rows plus anchor → row index. */
data class RenderedDoc(val rows: List<LearningRow>, val anchorRows: Map<String, Int>)

/** Flattens a [ParsedDocument] into recyclable rows and an anchor → row map. */
fun buildLearningRows(doc: ParsedDocument): RenderedDoc {
    val rows = ArrayList<LearningRow>()
    val anchorRows = LinkedHashMap<String, Int>()
    for (block in doc.blocks) {
        when (block) {
            is MdBlock.Heading -> {
                if (block.slug !in anchorRows) anchorRows[block.slug] = rows.size
                rows += LearningRow.Heading(block.level, MarkdownInline.plainText(block.text), block.slug)
            }
            is MdBlock.Paragraph -> rows += LearningRow.Paragraph(block.text)
            is MdBlock.ListBlock -> for (item in block.items) {
                rows += LearningRow.ListItem(item.depth, item.marker, item.text)
            }
            is MdBlock.CodeBlock -> rows += LearningRow.Code(block.language, block.code)
            is MdBlock.Quote -> rows += LearningRow.Paragraph(block.text, LearningRow.Paragraph.Style.QUOTE)
            is MdBlock.Table -> {
                val columns = block.header.size.coerceAtLeast(1)
                fun pad(cells: List<String>): List<String> = List(columns) { idx -> cells.getOrElse(idx) { "" } }
                val hasRows = block.rows.isNotEmpty()
                val labels = pad(block.header).map { MarkdownInline.plainText(it) }
                rows += LearningRow.TableRow(pad(block.header), columns, header = true, last = !hasRows, labels = labels)
                block.rows.forEachIndexed { index, cells ->
                    rows += LearningRow.TableRow(
                        pad(cells),
                        columns,
                        header = false,
                        last = index == block.rows.lastIndex,
                        labels = labels,
                    )
                }
            }
            MdBlock.Rule -> rows += LearningRow.Rule
            is MdBlock.ImageBlock -> rows += LearningRow.Image(block.src, block.alt)
        }
    }
    return RenderedDoc(rows, anchorRows)
}
