package dev.spectralog.app

import java.util.Locale

/**
 * Inline Markdown tokens. Pure Kotlin so the parser is unit-testable on the JVM.
 * Raw HTML is never kept as markup: `<br>` becomes [LineBreak], `<img>` becomes
 * [Image], and any other tag is dropped (its text content stays as [Text]).
 */
sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Code(val text: String) : MdInline
    data class Bold(val children: List<MdInline>) : MdInline
    data class Italic(val children: List<MdInline>) : MdInline
    data class Link(val children: List<MdInline>, val href: String) : MdInline
    data class Image(val src: String, val alt: String) : MdInline
    data object LineBreak : MdInline
}

/** One item of a bullet or numbered list; [depth] is the 2-space indent level. */
data class MdListItem(val depth: Int, val ordered: Boolean, val marker: String, val text: String)

/** Block-level Markdown nodes. */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String, val slug: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class ListBlock(val ordered: Boolean, val items: List<MdListItem>) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Table(val header: List<String>, val alignments: List<String>, val rows: List<List<String>>) : MdBlock
    data object Rule : MdBlock
    data class ImageBlock(val src: String, val alt: String) : MdBlock
}

/** Result of [MarkdownParser.parse]: every block plus the heading outline (TOC). */
data class ParsedDocument(val blocks: List<MdBlock>, val headings: List<MdBlock.Heading>)

/**
 * Deterministic heading → anchor slugger matching the anchors used by the
 * bundled project docs: lowercase, drop punctuation/symbols except `-`/`_`,
 * turn whitespace characters into `-`; duplicate headings get `-1`, `-2`, …
 */
class Slugger {
    private val seen = HashMap<String, Int>()

    fun slug(text: String): String {
        val base = slugBase(text)
        val count = seen[base] ?: 0
        seen[base] = count + 1
        return if (count == 0) base else "$base-$count"
    }

    companion object {
        private val HTML = Regex("<[A-Za-z/!][^>]*>")

        /** Slug for [text] without duplicate tracking. */
        fun slugBase(text: String): String {
            val plain = MarkdownInline.plainText(text).replace(HTML, " ").trim().lowercase(Locale.ROOT)
            val sb = StringBuilder()
            var i = 0
            while (i < plain.length) {
                val cp = plain.codePointAt(i)
                i += Character.charCount(cp)
                when {
                    Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> sb.append('-')
                    // Hyphens and underscores are preserved, matching the anchors used in the docs.
                    cp == '-'.code || cp == '_'.code -> sb.appendCodePoint(cp)
                    isPunctuationOrSymbol(cp) -> Unit
                    else -> sb.appendCodePoint(cp)
                }
            }
            return sb.toString().ifEmpty { "section" }
        }

        private fun isPunctuationOrSymbol(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.MATH_SYMBOL.toInt(),
            Character.CURRENCY_SYMBOL.toInt(),
            Character.MODIFIER_SYMBOL.toInt(),
            Character.OTHER_SYMBOL.toInt(),
            -> true
            else -> false
        }
    }
}

/** Inline Markdown parser: code spans, emphasis, links, images, safe HTML handling. */
object MarkdownInline {
    fun parse(text: String): List<MdInline> {
        val out = ArrayList<MdInline>()
        val buf = StringBuilder()
        val n = text.length
        fun flush() {
            if (buf.isNotEmpty()) {
                out += MdInline.Text(decodeEntities(buf.toString()))
                buf.setLength(0)
            }
        }
        var i = 0
        while (i < n) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < n -> {
                    buf.append(text[i + 1])
                    i += 2
                }
                c == '`' -> {
                    var run = 1
                    while (i + run < n && text[i + run] == '`') run++
                    val close = findBacktickClose(text, i + run, run)
                    if (close >= 0) {
                        flush()
                        var code = text.substring(i + run, close).replace('\n', ' ')
                        if (code.length >= 2 && code.startsWith(" ") && code.endsWith(" ") && code.any { it != ' ' }) {
                            code = code.substring(1, code.length - 1)
                        }
                        out += MdInline.Code(code)
                        i = close + run
                    } else {
                        buf.append(text, i, i + run)
                        i += run
                    }
                }
                c == '!' && i + 1 < n && text[i + 1] == '[' -> {
                    val link = parseLinkAt(text, i + 1)
                    if (link != null) {
                        flush()
                        out += MdInline.Image(link.second, inlinePlain(parse(link.first)))
                        i = link.third
                    } else {
                        buf.append(c)
                        i++
                    }
                }
                c == '[' -> {
                    val link = parseLinkAt(text, i)
                    if (link != null) {
                        flush()
                        out += MdInline.Link(parse(link.first), link.second)
                        i = link.third
                    } else {
                        buf.append(c)
                        i++
                    }
                }
                c == '<' -> {
                    val end = text.indexOf('>', i + 1)
                    val tag = if (end > i + 1) text.substring(i + 1, end).trim() else ""
                    if (tag.isNotEmpty() && (tag[0].isLetter() || tag[0] == '/' || tag[0] == '!')) {
                        flush()
                        val lower = tag.lowercase(Locale.ROOT)
                        when {
                            lower == "br" || lower.startsWith("br ") || lower.startsWith("br/") ->
                                out += MdInline.LineBreak
                            lower.startsWith("img") && (lower.length == 3 || lower[3].isWhitespace()) -> {
                                val attrs = parseHtmlAttributes(tag.substring(3))
                                val src = attrs["src"].orEmpty()
                                if (src.isNotEmpty()) out += MdInline.Image(src, attrs["alt"].orEmpty())
                            }
                        }
                        i = end + 1
                    } else {
                        buf.append(c)
                        i++
                    }
                }
                c == '\n' -> {
                    flush()
                    out += MdInline.LineBreak
                    i++
                }
                c == '&' -> {
                    val semi = text.indexOf(';', i + 1)
                    if (semi in (i + 2)..(i + 10)) {
                        val decoded = decodeEntity(text.substring(i + 1, semi))
                        if (decoded != null) {
                            buf.append(decoded)
                            i = semi + 1
                        } else {
                            buf.append(c)
                            i++
                        }
                    } else {
                        buf.append(c)
                        i++
                    }
                }
                c == '*' || c == '_' -> {
                    val strong = i + 1 < n && text[i + 1] == c
                    if (strong) {
                        val close = findDelimiter(text, i + 2, "" + c + c)
                        if (close > i + 2) {
                            flush()
                            out += MdInline.Bold(parse(text.substring(i + 2, close)))
                            i = close + 2
                        } else {
                            buf.append(c)
                            i++
                        }
                    } else if (canOpenEmphasis(text, i, c)) {
                        val close = findEmphasisClose(text, i + 1, c)
                        if (close > i + 1) {
                            flush()
                            out += MdInline.Italic(parse(text.substring(i + 1, close)))
                            i = close + 1
                        } else {
                            buf.append(c)
                            i++
                        }
                    } else {
                        buf.append(c)
                        i++
                    }
                }
                else -> {
                    buf.append(c)
                    i++
                }
            }
        }
        flush()
        return out
    }

    /** Plain text of [text] with Markdown/HTML markup removed (used for slugs and labels). */
    fun plainText(text: String): String = inlinePlain(parse(text))

    internal fun inlinePlain(nodes: List<MdInline>): String = buildString {
        for (node in nodes) {
            when (node) {
                is MdInline.Text -> append(node.text)
                is MdInline.Code -> append(node.text)
                is MdInline.Bold -> append(inlinePlain(node.children))
                is MdInline.Italic -> append(inlinePlain(node.children))
                is MdInline.Link -> append(inlinePlain(node.children))
                is MdInline.Image -> append(node.alt)
                MdInline.LineBreak -> append(' ')
            }
        }
    }

    private fun findBacktickClose(text: String, from: Int, run: Int): Int {
        var j = from
        while (j < text.length) {
            if (text[j] == '`') {
                var r = 1
                while (j + r < text.length && text[j + r] == '`') r++
                if (r == run) return j
                j += r
            } else {
                j++
            }
        }
        return -1
    }

    /** Finds [delim] (`**` / `__`) from [from] skipping escaped characters. */
    private fun findDelimiter(text: String, from: Int, delim: String): Int {
        var j = from
        while (j <= text.length - delim.length) {
            if (text[j] == '\\') {
                j += 2
                continue
            }
            if (text.startsWith(delim, j)) return j
            j++
        }
        return -1
    }

    private fun canOpenEmphasis(text: String, i: Int, c: Char): Boolean {
        if (i + 1 >= text.length || text[i + 1].isWhitespace()) return false
        if (c == '_') {
            val prev = if (i == 0) null else text[i - 1]
            if (prev != null && prev.isLetterOrDigit()) return false
        }
        return true
    }

    private fun findEmphasisClose(text: String, from: Int, c: Char): Int {
        var j = from
        while (j < text.length) {
            val ch = text[j]
            if (ch == '\\') {
                j += 2
                continue
            }
            if (ch == c) {
                if (j + 1 < text.length && text[j + 1] == c) {
                    j += 2
                    continue
                }
                if (j == from || text[j - 1].isWhitespace()) {
                    j++
                    continue
                }
                if (c == '_') {
                    val next = if (j + 1 < text.length) text[j + 1] else null
                    if (next != null && next.isLetterOrDigit()) {
                        j++
                        continue
                    }
                }
                return j
            }
            j++
        }
        return -1
    }

    private fun parseLinkAt(text: String, start: Int): Triple<String, String, Int>? {
        if (start >= text.length || text[start] != '[') return null
        var depth = 1
        var j = start + 1
        while (j < text.length) {
            val ch = text[j]
            if (ch == '\\' && j + 1 < text.length) {
                j += 2
                continue
            }
            if (ch == '`') {
                var run = 1
                while (j + run < text.length && text[j + run] == '`') run++
                val close = findBacktickClose(text, j + run, run)
                if (close >= 0) {
                    j = close + run
                    continue
                }
                j += run
                continue
            }
            if (ch == '[') depth++
            if (ch == ']') {
                depth--
                if (depth == 0) break
            }
            j++
        }
        if (j >= text.length || depth != 0) return null
        if (j + 1 >= text.length || text[j + 1] != '(') return null
        val label = text.substring(start + 1, j)
        var k = j + 2
        var parens = 1
        while (k < text.length) {
            val ch = text[k]
            if (ch == '\\' && k + 1 < text.length) {
                k += 2
                continue
            }
            if (ch == '(') parens++
            if (ch == ')') {
                parens--
                if (parens == 0) break
            }
            k++
        }
        if (k >= text.length) return null
        var href = text.substring(j + 2, k).trim()
        if (href.startsWith("<") && href.endsWith(">")) href = href.substring(1, href.length - 1).trim()
        return Triple(label, href, k + 1)
    }

    private val ATTR = Regex("([A-Za-z_:][-A-Za-z0-9_:.]*)\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")

    /** Parses simple `name="value"` HTML attributes; never interprets markup. */
    internal fun parseHtmlAttributes(source: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (m in ATTR.findAll(source)) {
            val name = m.groupValues[1].lowercase(Locale.ROOT)
            val value = m.groupValues[3].ifEmpty { m.groupValues[4] }
            out[name] = value
        }
        return out
    }

    private fun decodeEntities(text: String): String {
        if (!text.contains('&')) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '&') {
                val semi = text.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 10)) {
                    val decoded = decodeEntity(text.substring(i + 1, semi))
                    if (decoded != null) {
                        sb.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun decodeEntity(name: String): String? = when (name) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp" -> "\u00A0"
        else -> when {
            name.startsWith("#x") || name.startsWith("#X") ->
                name.substring(2).toIntOrNull(16)?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }
            name.startsWith("#") ->
                name.substring(1).toIntOrNull()?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }
            else -> null
        }
    }
}

/**
 * Block-level Markdown parser covering the subset used by the bundled docs:
 * ATX headings, paragraphs, flat/nested bullet and numbered lists, fenced code
 * blocks, blockquotes, pipe tables (code-span aware) and horizontal rules.
 * Lines made only of raw HTML tags are dropped; `<img>` lines become image
 * blocks. Text is never rendered as HTML.
 */
object MarkdownParser {
    private val HEADING = Regex("^(#{1,6})[ \\t]+(.+)$")
    private val CLOSING_HASHES = Regex("[ \\t]+#+$")
    private val LIST_ITEM = Regex("^([ \\t]*)([-*+]|\\d{1,3}[.)])[ \\t]+(.*)$")
    private val HTML_TAG = Regex("<[A-Za-z/!][^>]*>")
    private val HTML_IMG_LINE = Regex("^<img\\b([^>]*)>$", RegexOption.IGNORE_CASE)
    private val MD_IMG_LINE = Regex("^!\\[([^\\]]*)\\]\\(([^)\\s]+)\\)$")

    fun parse(markdown: String): ParsedDocument {
        val source = markdown.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val lines = source.split('\n')
        val blocks = ArrayList<MdBlock>()
        val headings = ArrayList<MdBlock.Heading>()
        val slugger = Slugger()
        var i = 0
        val n = lines.size
        while (i < n) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            val fence = fenceStart(trimmed)
            if (fence != null) {
                val code = StringBuilder()
                i++
                while (i < n && !isFenceClose(lines[i].trim(), fence.char, fence.count)) {
                    code.append(lines[i]).append('\n')
                    i++
                }
                if (i < n) i++
                blocks += MdBlock.CodeBlock(fence.language, code.toString().trimEnd('\n'))
                continue
            }

            val heading = parseHeading(trimmed)
            if (heading != null) {
                val node = MdBlock.Heading(heading.first, heading.second, slugger.slug(heading.second))
                blocks += node
                headings += node
                i++
                continue
            }

            if (isHorizontalRule(trimmed)) {
                blocks += MdBlock.Rule
                i++
                continue
            }

            val imageBlock = parseStandaloneImage(trimmed)
            if (imageBlock != null) {
                blocks += imageBlock
                i++
                continue
            }
            if (isTagOnlyLine(trimmed)) {
                i++
                continue
            }

            if (isTableStart(lines, i)) {
                val header = splitTableRow(trimmed)
                val alignments = splitTableRow(lines[i + 1].trim()).map { cell ->
                    val left = cell.startsWith(":")
                    val right = cell.endsWith(":")
                    when {
                        left && right -> "center"
                        right -> "right"
                        left -> "left"
                        else -> ""
                    }
                }
                i += 2
                val rows = ArrayList<List<String>>()
                while (i < n) {
                    val rowLine = lines[i].trim()
                    if (rowLine.isEmpty() || !rowLine.contains('|')) break
                    if (fenceStart(rowLine) != null || parseHeading(rowLine) != null || isHorizontalRule(rowLine)) break
                    if (isTagOnlyLine(rowLine)) break
                    rows += splitTableRow(rowLine)
                    i++
                }
                blocks += MdBlock.Table(header, alignments, rows)
                continue
            }

            if (trimmed.startsWith(">")) {
                val sb = StringBuilder()
                while (i < n) {
                    val q = lines[i].trim()
                    if (!q.startsWith(">")) break
                    var content = q.substring(1)
                    if (content.startsWith(" ")) content = content.substring(1)
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(content.trimEnd())
                    i++
                }
                blocks += MdBlock.Quote(sb.toString())
                continue
            }

            val firstItem = parseListItem(raw)
            if (firstItem != null) {
                val items = ArrayList<MdListItem>()
                val ordered = firstItem.ordered
                while (i < n) {
                    val line = lines[i]
                    val item = parseListItem(line)
                    if (item != null) {
                        if (item.ordered != ordered && item.depth == 0) break
                        val text = StringBuilder(item.text)
                        i++
                        while (i < n) {
                            val next = lines[i]
                            val nt = next.trim()
                            if (nt.isEmpty() || parseListItem(next) != null) break
                            if (fenceStart(nt) != null || parseHeading(nt) != null || isHorizontalRule(nt) ||
                                nt.startsWith(">") || parseStandaloneImage(nt) != null || isTagOnlyLine(nt) ||
                                isTableStart(lines, i)
                            ) break
                            text.append(' ').append(nt)
                            i++
                        }
                        items += item.copy(text = text.toString())
                        continue
                    }
                    if (line.trim().isEmpty()) {
                        var j = i + 1
                        while (j < n && lines[j].trim().isEmpty()) j++
                        val nextItem = if (j < n) parseListItem(lines[j]) else null
                        if (nextItem != null && nextItem.ordered == ordered) {
                            i = j
                            continue
                        }
                    }
                    break
                }
                blocks += MdBlock.ListBlock(ordered, items)
                continue
            }

            val para = StringBuilder()
            while (i < n) {
                val line = lines[i]
                val t = line.trim()
                if (t.isEmpty()) break
                if (para.isNotEmpty()) {
                    if (fenceStart(t) != null || parseHeading(t) != null || isHorizontalRule(t) ||
                        t.startsWith(">") || parseListItem(line) != null ||
                        parseStandaloneImage(t) != null || isTagOnlyLine(t) || isTableStart(lines, i)
                    ) break
                }
                if (para.isNotEmpty()) para.append('\n')
                para.append(t)
                i++
            }
            blocks += MdBlock.Paragraph(para.toString())
        }
        return ParsedDocument(blocks, headings)
    }

    private data class Fence(val char: Char, val count: Int, val language: String)

    private fun fenceStart(trimmed: String): Fence? {
        if (trimmed.length < 3) return null
        val c = trimmed[0]
        if (c != '`' && c != '~') return null
        var count = 0
        while (count < trimmed.length && trimmed[count] == c) count++
        if (count < 3) return null
        val info = trimmed.substring(count).trim()
        if (c == '`' && info.contains('`')) return null
        return Fence(c, count, info.substringBefore(' ').trim())
    }

    private fun isFenceClose(trimmed: String, char: Char, minCount: Int): Boolean {
        if (trimmed.length < minCount) return false
        var count = 0
        while (count < trimmed.length && trimmed[count] == char) count++
        return count == trimmed.length && count >= minCount
    }

    private fun parseHeading(trimmed: String): Pair<Int, String>? {
        val m = HEADING.matchEntire(trimmed) ?: return null
        val text = CLOSING_HASHES.replace(m.groupValues[2].trim(), "").trim()
        if (text.isEmpty()) return null
        return m.groupValues[1].length to text
    }

    private fun isHorizontalRule(trimmed: String): Boolean {
        if (trimmed.isEmpty()) return false
        val c = trimmed[0]
        if (c != '-' && c != '*' && c != '_') return false
        var count = 0
        for (ch in trimmed) {
            when {
                ch == c -> count++
                ch == ' ' || ch == '\t' -> Unit
                else -> return false
            }
        }
        return count >= 3
    }

    private fun isTagOnlyLine(trimmed: String): Boolean {
        if (!trimmed.startsWith("<") || !trimmed.endsWith(">")) return false
        if (!HTML_TAG.containsMatchIn(trimmed)) return false
        return HTML_TAG.replace(trimmed, "").isBlank()
    }

    private fun parseStandaloneImage(trimmed: String): MdBlock.ImageBlock? {
        HTML_IMG_LINE.matchEntire(trimmed)?.let { m ->
            val attrs = MarkdownInline.parseHtmlAttributes(m.groupValues[1])
            val src = attrs["src"].orEmpty().trim()
            if (src.isNotEmpty()) return MdBlock.ImageBlock(src, attrs["alt"].orEmpty())
        }
        MD_IMG_LINE.matchEntire(trimmed)?.let { m ->
            return MdBlock.ImageBlock(m.groupValues[2].trim(), m.groupValues[1])
        }
        return null
    }

    private fun parseListItem(line: String): MdListItem? {
        val m = LIST_ITEM.matchEntire(line.trimEnd()) ?: return null
        val indent = m.groupValues[1].length
        val depth = (indent / 2).coerceIn(0, 4)
        val markerRaw = m.groupValues[2]
        val ordered = markerRaw[0].isDigit()
        val marker = if (ordered) markerRaw.dropLast(1) + "." else markerRaw
        val rest = m.groupValues[3].trim()
        if (rest.isEmpty()) return null
        return MdListItem(depth, ordered, marker, rest)
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean {
        val current = lines[index].trim()
        if (!current.contains('|')) return false
        if (index + 1 >= lines.size) return false
        return isTableSeparator(lines[index + 1])
    }

    private fun isTableSeparator(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.contains('|') && !trimmed.contains('-')) return false
        val cells = splitTableRow(trimmed)
        if (cells.isEmpty()) return false
        return cells.all { it.matches(Regex("^:?-{1,}:?$")) }
    }

    /**
     * Splits a pipe-table row on unescaped `|` outside inline code spans, so
     * cells such as `` `|X[k]|` `` stay intact. Leading/trailing pipes are
     * optional; surrounding whitespace is trimmed.
     */
    internal fun splitTableRow(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.substring(0, s.length - 1)
        val cells = ArrayList<String>()
        val cell = StringBuilder()
        var inCodeRun = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] == '|' && inCodeRun == 0) {
                cell.append('|')
                i += 2
                continue
            }
            if (c == '`') {
                var run = 1
                while (i + run < s.length && s[i + run] == '`') run++
                if (inCodeRun == 0) {
                    inCodeRun = run
                } else if (inCodeRun == run) {
                    inCodeRun = 0
                }
                cell.append(s, i, i + run)
                i += run
                continue
            }
            if (c == '|' && inCodeRun == 0) {
                cells += cell.toString().trim()
                cell.setLength(0)
                i++
                continue
            }
            cell.append(c)
            i++
        }
        cells += cell.toString().trim()
        return cells
    }
}
