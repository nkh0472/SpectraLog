package dev.spectralog.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the offline Learning center: Markdown parsing, heading slugs,
 * document catalog and locale fallback, relative link resolution, and the
 * settings-key → documentation chapter mapping. The mapping and link tests are
 * validated against the actual bundled project docs on disk.
 */
class LearningCenterTest {

    // ------------------------------------------------------------- helpers

    private val repoRoot: File by lazy {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "docs/USAGE.md").isFile && File(dir, "README.md").isFile) return@lazy dir
            dir = dir.parentFile
        }
        error("Could not locate the repository root from ${System.getProperty("user.dir")}")
    }

    private fun docFile(path: String): File = File(repoRoot, path)

    private fun readDoc(path: String): String = docFile(path).readText(Charsets.UTF_8)

    private fun parsed(path: String): ParsedDocument = MarkdownParser.parse(readDoc(path))

    /** All Markdown links and images (hrefs) in a parsed document, in document order. */
    private fun linksOf(doc: ParsedDocument): List<String> {
        val hrefs = ArrayList<String>()
        fun visit(nodes: List<MdInline>) {
            for (node in nodes) {
                when (node) {
                    is MdInline.Link -> {
                        hrefs += node.href
                        visit(node.children)
                    }
                    is MdInline.Image -> hrefs += node.src
                    is MdInline.Bold -> visit(node.children)
                    is MdInline.Italic -> visit(node.children)
                    is MdInline.Text, is MdInline.Code, MdInline.LineBreak -> Unit
                }
            }
        }
        fun inline(text: String) = visit(MarkdownInline.parse(text))
        for (block in doc.blocks) {
            when (block) {
                is MdBlock.Heading -> inline(block.text)
                is MdBlock.Paragraph -> inline(block.text)
                is MdBlock.ListBlock -> for (item in block.items) inline(item.text)
                is MdBlock.Quote -> inline(block.text)
                is MdBlock.Table -> {
                    for (cell in block.header) inline(cell)
                    for (row in block.rows) for (cell in row) inline(cell)
                }
                is MdBlock.CodeBlock -> Unit
                MdBlock.Rule -> Unit
                is MdBlock.ImageBlock -> hrefs += block.src
            }
        }
        return hrefs
    }

    private fun plainTextOf(row: LearningRow): String = when (row) {
        is LearningRow.Heading -> row.text
        is LearningRow.Paragraph -> MarkdownInline.plainText(row.text)
        is LearningRow.ListItem -> MarkdownInline.plainText(row.text)
        is LearningRow.Code -> row.code
        is LearningRow.TableRow -> row.cells.joinToString(" ") { MarkdownInline.plainText(it) }
        LearningRow.Rule -> ""
        is LearningRow.Image -> row.alt
    }

    // ---------------------------------------------------- heading slugs/TOC

    @Test
    fun sluggerMatchesDocumentAnchorConventions() {
        val slugger = Slugger()
        assertEquals("1-window-functions", slugger.slug("1. Window functions"))
        assertEquals("wav--rf64", slugger.slug("WAV / RF64"))
        assertEquals("四--需要使用证据的候选功能", slugger.slug("四 · 需要使用证据的候选功能"))
        assertEquals(
            "44-d-triggered-recording-with-pre-roll-and-post-roll",
            slugger.slug("4.4 (d) Triggered recording with pre-roll and post-roll"),
        )
        assertEquals(
            "13-octave-and-constant-q-band-analysis",
            slugger.slug("1/3-octave and Constant-Q band analysis"),
        )
        assertEquals("a-bold-move", Slugger.slugBase("A <b>bold</b> move"))
        assertEquals("section", Slugger.slugBase("***"))
        assertEquals("under_score-dash", Slugger.slugBase("under_score-dash"))
    }

    @Test
    fun sluggerSuffixesDuplicateHeadings() {
        val slugger = Slugger()
        assertEquals("example", slugger.slug("Example"))
        assertEquals("example-1", slugger.slug("Example"))
        assertEquals("example-2", slugger.slug("Example"))
        assertEquals("其他", slugger.slug("其他"))
        assertEquals("其他-1", slugger.slug("其他"))
    }

    @Test
    fun parserExtractsHeadingsButIgnoresFencedCodeComments() {
        val markdown = """
            # Title

            ```sh
            # not a heading
            ./gradlew test
            ```

            ## Same

            ## Same

            ### With `code` and [link](USAGE.md)
        """.trimIndent()
        val doc = MarkdownParser.parse(markdown)
        assertEquals(listOf("Title", "Same", "Same", "With `code` and [link](USAGE.md)"), doc.headings.map { it.text })
        assertEquals(listOf("title", "same", "same-1", "with-code-and-link"), doc.headings.map { it.slug })
        assertTrue(doc.blocks.any { it is MdBlock.CodeBlock && it.code.contains("not a heading") })
    }

    @Test
    fun everyBundledDocumentParsesWithUniqueHeadingSlugs() {
        assertEquals(16, LearningDocs.markdownPaths.size)
        for (path in LearningDocs.markdownPaths) {
            val doc = parsed(path)
            assertTrue("$path should have headings", doc.headings.isNotEmpty())
            assertEquals("$path first heading should be level 1", 1, doc.headings.first().level)
            assertEquals(
                "$path should have unique heading slugs",
                doc.headings.size,
                doc.headings.map { it.slug }.distinct().size,
            )
            assertTrue("$path should use fenced code blocks as blocks, not headings", doc.blocks.isNotEmpty())
        }
    }

    // ---------------------------------------------------------- catalog

    @Test
    fun catalogCoversTheProjectDocumentsInBothLanguages() {
        val ids = LearningDoc.entries.map { it.id }.toSet()
        assertEquals(
            setOf("readme", "usage", "algorithms", "architecture", "format", "validation", "development", "todo"),
            ids,
        )
        for (doc in LearningDoc.entries) {
            assertTrue("${doc.englishPath} missing", docFile(doc.englishPath).isFile)
            assertTrue("${doc.chinesePath} missing", docFile(doc.chinesePath).isFile)
            assertTrue(doc.englishPath in LearningDocs.markdownPaths)
            assertTrue(doc.chinesePath in LearningDocs.markdownPaths)
        }
        for (asset in LearningDocs.textAssetPaths) {
            assertTrue("$asset missing", docFile(asset).isFile)
        }
        assertEquals("learning/docs/USAGE.md", LearningDocs.assetPath("docs/USAGE.md"))
        assertEquals(LearningDoc.USAGE, LearningDoc.byPath("docs/USAGE.md"))
        assertEquals(LearningDoc.USAGE, LearningDoc.byPath("docs/zh-CN/USAGE.md"))
        assertEquals(LearningDoc.OVERVIEW, LearningDoc.byId("readme"))
        assertNull(LearningDoc.byPath("docs/UNKNOWN.md"))
    }

    @Test
    fun languageSelectionUsesChineseOnlyWhenSelectedAndPresent() {
        for (doc in LearningDoc.entries) {
            assertEquals(doc.chinesePath, doc.pathFor(chinese = true) { true })
            assertEquals(doc.englishPath, doc.pathFor(chinese = true) { false })
            assertEquals(doc.englishPath, doc.pathFor(chinese = false) { true })
        }
        for (tag in listOf("zh", "zh-CN", "zh-TW", "zh_CN", "zh-Hans-CN", "ZH-cn")) {
            assertTrue(tag, LearningDocs.isChineseLanguage(tag))
        }
        for (tag in listOf("en", "en-US", "de", "ja", "pt-BR", "", null)) {
            assertFalse(tag ?: "null", LearningDocs.isChineseLanguage(tag))
        }
    }

    @Test
    fun helpTargetResolutionSelectsChineseOrEnglishWithFallback() {
        val target = SettingsHelpLinks.targetFor("pref_window")
        assertEquals(LearningDoc.ALGORITHMS, target.doc)
        assertEquals(
            "docs/zh-CN/ALGORITHMS.md" to "1-窗函数",
            SettingsHelpLinks.resolve(target, chinese = true) { true },
        )
        assertEquals(
            "docs/ALGORITHMS.md" to "1-window-functions",
            SettingsHelpLinks.resolve(target, chinese = true) { false },
        )
        assertEquals(
            "docs/ALGORITHMS.md" to "1-window-functions",
            SettingsHelpLinks.resolve(target, chinese = false) { true },
        )
        val fallback = SettingsHelpLinks.targetFor("unknown_setting")
        assertEquals(SettingsHelpLinks.FALLBACK, fallback)
        assertEquals("docs/USAGE.md" to null, SettingsHelpLinks.resolve(fallback, chinese = false) { true })
        assertEquals("docs/zh-CN/USAGE.md" to null, SettingsHelpLinks.resolve(fallback, chinese = true) { true })
        assertEquals("docs/USAGE.md" to null, SettingsHelpLinks.resolve(fallback, chinese = true) { false })
    }

    // --------------------------------------------------- link resolution

    @Test
    fun relativeLinksResolveInsideTheLibraryAndExternalLinksStayExternal() {
        assertEquals(
            DocLink.Document("docs/ALGORITHMS.md", "1-window-functions"),
            LearningDocs.resolveLink("docs/USAGE.md", "ALGORITHMS.md#1-window-functions"),
        )
        assertEquals(
            DocLink.Document("docs/USAGE.md", null),
            LearningDocs.resolveLink("docs/zh-CN/USAGE.md", "../USAGE.md"),
        )
        assertEquals(
            DocLink.Document("docs/zh-CN/ALGORITHMS.md", null),
            LearningDocs.resolveLink("docs/zh-CN/USAGE.md", "ALGORITHMS.md"),
        )
        assertEquals(
            DocLink.Document("docs/zh-CN/USAGE.md", "31-分析与显示"),
            LearningDocs.resolveLink("README.md", "docs/zh-CN/USAGE.md#31-分析与显示"),
        )
        assertEquals(
            DocLink.Document("README.zh-CN.md", null),
            LearningDocs.resolveLink("docs/USAGE.md", "../README.zh-CN.md"),
        )
        assertEquals(
            DocLink.Document("docs/USAGE.md", null),
            LearningDocs.resolveLink("docs/USAGE.md", "USAGE.md"),
        )
        assertEquals(
            DocLink.Anchor("31-analysis-and-display"),
            LearningDocs.resolveLink("docs/USAGE.md", "#31-analysis-and-display"),
        )
        assertEquals(
            DocLink.External("https://example.org/docs"),
            LearningDocs.resolveLink("docs/USAGE.md", "https://example.org/docs"),
        )
        assertEquals(
            DocLink.TextAsset("LICENSE"),
            LearningDocs.resolveLink("README.md", "LICENSE"),
        )
        assertEquals(
            DocLink.TextAsset("NOTICE"),
            LearningDocs.resolveLink("docs/zh-CN/USAGE.md", "../../NOTICE"),
        )
        assertEquals(
            DocLink.Image("docs/images/readme/monitor.png"),
            LearningDocs.resolveLink("README.md", "docs/images/readme/monitor.png"),
        )
    }

    @Test
    fun unsafeOrUnresolvableLinksFailSafely() {
        val cases = listOf(
            "",
            "#",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "file:///etc/passwd",
            "mailto:someone@example.org",
            "../../../outside/README.md",
            "../app/src/main/kotlin/dev/spectralog/core/dsp/WindowFunction.kt",
            "NOT-A-DOC.md",
            "docs/images/../../secret.png",
            "docs/images/readme/missing.png.ext",
        )
        for (href in cases) {
            val link = LearningDocs.resolveLink("docs/USAGE.md", href)
            assertTrue("$href should be Unresolved but was $link", link is DocLink.Unresolved)
        }
        assertEquals("a b", LearningDocs.percentDecode("a%20b"))
        assertEquals("中文", LearningDocs.percentDecode("%E4%B8%AD%E6%96%87"))
        assertEquals("100%", LearningDocs.percentDecode("100%"))
    }

    @Test
    fun everyInternalLinkInTheRealDocsResolvesToABundledTarget() {
        val parsedCache = HashMap<String, ParsedDocument>()
        fun parsedCached(path: String): ParsedDocument = parsedCache.getOrPut(path) { parsed(path) }

        var checked = 0
        for (path in LearningDocs.markdownPaths) {
            val doc = parsedCached(path)
            for (href in linksOf(doc)) {
                checked++
                when (val link = LearningDocs.resolveLink(path, href)) {
                    is DocLink.External ->
                        assertTrue("$path -> $href", href.startsWith("http://") || href.startsWith("https://"))
                    is DocLink.Document -> {
                        assertTrue("$path -> $href", link.path in LearningDocs.markdownPaths)
                        assertTrue("$path -> $href", docFile(link.path).isFile)
                        if (link.anchor != null) {
                            assertEquals(
                                "$path -> $href anchor should resolve",
                                true,
                                LearningDocs.resolveAnchor(parsedCached(link.path).headings, link.anchor) != null,
                            )
                        }
                    }
                    is DocLink.Anchor -> assertTrue(
                        "$path -> $href anchor should resolve",
                        LearningDocs.resolveAnchor(doc.headings, link.anchor) != null,
                    )
                    is DocLink.TextAsset -> assertTrue("$path -> $href", link.path in LearningDocs.textAssetPaths)
                    is DocLink.Image -> assertTrue("$path -> $href image missing", docFile(link.path).isFile)
                    is DocLink.Unresolved -> {
                        val clean = href.substringBefore('#').substringBefore('?')
                        assertFalse("$path -> $href should not be an unresolved markdown link", clean.endsWith(".md"))
                        assertFalse("$path -> $href should not be an unresolved anchor", href.startsWith("#"))
                    }
                }
            }
        }
        assertTrue("expected to check many links, checked $checked", checked > 100)
    }

    // -------------------------------------------- Markdown parser details

    @Test
    fun parserHandlesBlocksListsQuotesTablesCodeAndRules() {
        val markdown = """
            # Heading

            A paragraph with
            a continuation.

            - first
              - nested
            - second

            1. one
            2. two

            > quoted text

            ---

            ```kotlin
            val x = "# not heading"
            ```

            | Name | Value |
            | --- | ---: |
            | `a | b` | 42 |
        """.trimIndent()
        val doc = MarkdownParser.parse(markdown)
        assertTrue(doc.blocks[0] is MdBlock.Heading)
        val paragraph = doc.blocks.filterIsInstance<MdBlock.Paragraph>().first()
        assertEquals("A paragraph with\na continuation.", paragraph.text)
        val lists = doc.blocks.filterIsInstance<MdBlock.ListBlock>()
        assertEquals(2, lists.size)
        assertFalse(lists[0].ordered)
        assertEquals(listOf(0, 1, 0), lists[0].items.map { it.depth })
        assertEquals("nested", lists[0].items[1].text)
        assertTrue(lists[1].ordered)
        assertEquals(listOf("1.", "2."), lists[1].items.map { it.marker })
        assertTrue(doc.blocks.any { it is MdBlock.Quote && it.text == "quoted text" })
        assertTrue(doc.blocks.any { it is MdBlock.Rule })
        val code = doc.blocks.filterIsInstance<MdBlock.CodeBlock>().single()
        assertEquals("kotlin", code.language)
        assertEquals("val x = \"# not heading\"", code.code)
        val table = doc.blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf("Name", "Value"), table.header)
        assertEquals(listOf("`a | b`", "42"), table.rows.single())
        assertEquals(1, doc.headings.size)
    }

    @Test
    fun inlineParserHandlesCodeEmphasisLinksLineBreaksAndHtmlSafely() {
        val nodes = MarkdownInline.parse(
            "Use `a <b> c` and [docs](USAGE.md#1-window-functions) *em* **strong**<br>" +
                "x <script>bad</script> <img src=\"docs/images/readme/monitor.png\" alt=\"shot\">",
        )
        val code = nodes.filterIsInstance<MdInline.Code>().single()
        assertEquals("a <b> c", code.text)
        val link = nodes.filterIsInstance<MdInline.Link>().single()
        assertEquals("USAGE.md#1-window-functions", link.href)
        assertEquals("docs", MarkdownInline.inlinePlain(link.children))
        assertEquals(1, nodes.filterIsInstance<MdInline.Italic>().size)
        assertEquals(1, nodes.filterIsInstance<MdInline.Bold>().size)
        assertEquals(1, nodes.count { it is MdInline.LineBreak })
        val image = nodes.filterIsInstance<MdInline.Image>().single()
        assertEquals("docs/images/readme/monitor.png", image.src)
        assertEquals("shot", image.alt)
        val textNodes = nodes.filterIsInstance<MdInline.Text>().joinToString(" ") { it.text }
        assertFalse(textNodes.contains("<script"))
        assertFalse(textNodes.contains("<img"))
        assertTrue(textNodes.contains("bad"))
        assertEquals("Use a <b> c and docs em strong x bad", MarkdownInline.plainText(
            "Use `a <b> c` and [docs](USAGE.md) *em* **strong**<br>x <script>bad</script>",
        ))
    }

    @Test
    fun realDocsRenderWithoutRawHtmlOrMarkdownImages() {
        val forbidden = listOf("<div", "<img", "<details", "<summary", "<br>", "<script", "<p ", "</p>", "</div>", "![" )
        for (path in LearningDocs.markdownPaths) {
            val rendered = buildLearningRows(parsed(path))
            assertTrue("$path should render rows", rendered.rows.isNotEmpty())
            for (row in rendered.rows) {
                val text = plainTextOf(row)
                for (token in forbidden) {
                    assertFalse("$path rendered raw '$token' in: ${text.take(80)}", text.contains(token, ignoreCase = true))
                }
            }
        }
    }

    @Test
    fun learningRowsMapAnchorsToHeadingRowsAndPadTablesWithLabels() {
        val doc = MarkdownParser.parse(
            """
            # Title

            Intro

            > quote

            ## Same

            | A | B |
            | --- | --- |
            | 1 |

            ## Same

            ---

            ![alt](docs/images/readme/monitor.png)
        """.trimIndent(),
        )
        val rendered = buildLearningRows(doc)
        assertEquals(0, rendered.anchorRows["title"])
        val sameIndex = rendered.anchorRows.getValue("same")
        val sameSecondIndex = rendered.anchorRows.getValue("same-1")
        assertTrue(sameSecondIndex > sameIndex)
        assertEquals("same-1", (rendered.rows[sameSecondIndex] as LearningRow.Heading).slug)
        assertTrue(rendered.rows[sameIndex] is LearningRow.Heading)
        assertEquals("same", (rendered.rows[sameIndex] as LearningRow.Heading).slug)
        assertTrue(rendered.rows[1] is LearningRow.Paragraph)
        assertEquals(
            LearningRow.Paragraph.Style.BODY,
            (rendered.rows[1] as LearningRow.Paragraph).style,
        )
        assertEquals(
            LearningRow.Paragraph.Style.QUOTE,
            (rendered.rows[2] as LearningRow.Paragraph).style,
        )
        val tableRows = rendered.rows.filterIsInstance<LearningRow.TableRow>()
        assertEquals(2, tableRows.size)
        assertTrue(tableRows[0].header)
        assertEquals(listOf("A", "B"), tableRows[0].labels)
        assertTrue(tableRows[1].last)
        assertEquals(listOf("1", ""), tableRows[1].cells)
        assertEquals(listOf("A", "B"), tableRows[1].labels)
        assertTrue(rendered.rows.last() is LearningRow.Image)
        assertTrue(rendered.rows.any { it is LearningRow.Rule })
        for ((slug, index) in rendered.anchorRows) {
            val heading = rendered.rows[index] as LearningRow.Heading
            assertEquals(slug, heading.slug)
        }
    }

    // ---------------------------------------- settings help mapping validity

    @Test
    fun everySettingsIdHasAValidDocumentationTarget() {
        val expectedIds = SettingsTierMap.ids
        assertTrue(SettingsHelpLinks.settingIds.containsAll(expectedIds))
        assertEquals(expectedIds, SettingsHelpLinks.settingIds)
        fun parseDoc(path: String): ParsedDocument = MarkdownParser.parse(readDoc(path))
        val enDocs = HashMap<LearningDoc, ParsedDocument>()
        val zhDocs = HashMap<LearningDoc, ParsedDocument>()
        for (doc in LearningDoc.entries) {
            enDocs[doc] = parseDoc(doc.englishPath)
            zhDocs[doc] = parseDoc(doc.chinesePath)
        }
        val seen = HashSet<LearningTarget>()
        for (id in expectedIds) {
            assertTrue("missing help link for $id", SettingsHelpLinks.hasMapping(id))
            val target = SettingsHelpLinks.targetFor(id)
            assertEquals("pref_ prefix should be optional for $id", target, SettingsHelpLinks.targetFor("pref_$id"))
            assertEquals(target, SettingsHelpLinks.targetFor(id.uppercase()))
            seen += target
            if (id == SettingsTierMap.SOURCE || id == SettingsTierMap.FFT_SIZE) {
                // sanity: selected targets are anchored chapters, not fallbacks
                assertNotNull(target.englishAnchor)
                assertNotNull(target.chineseAnchor)
            }
            val enHeadings = enDocs.getValue(target.doc).headings
            val zhHeadings = zhDocs.getValue(target.doc).headings
            if (target.englishAnchor != null) {
                assertEquals(
                    "EN anchor for $id (${target.doc.englishPath})",
                    true,
                    LearningDocs.resolveAnchor(enHeadings, target.englishAnchor) != null,
                )
                assertEquals(target.englishAnchor, LearningDocs.resolveAnchor(enHeadings, target.englishAnchor))
            }
            if (target.chineseAnchor != null) {
                assertEquals(
                    "ZH anchor for $id (${target.doc.chinesePath})",
                    true,
                    LearningDocs.resolveAnchor(zhHeadings, target.chineseAnchor) != null,
                )
                assertEquals(target.chineseAnchor, LearningDocs.resolveAnchor(zhHeadings, target.chineseAnchor))
            }
        }
        assertEquals(58, expectedIds.size)
        assertTrue("at least some settings should share targets", seen.isNotEmpty())
    }

    @Test
    fun settingsActivityHelpKeysAreAllMappedToValidDocs() {
        val source = File(
            repoRoot,
            "app/src/main/kotlin/dev/spectralog/app/SettingsActivity.kt",
        ).readText(Charsets.UTF_8)
        fun block(startMarker: String): String {
            val start = source.indexOf(startMarker)
            assertTrue("missing $startMarker", start >= 0)
            val end = source.indexOf("\n    )", start)
            assertTrue("unterminated $startMarker", end > start)
            return source.substring(start, end)
        }
        val helpKeys = Regex("R\\.string\\.(pref_\\w+)")
            .findAll(block("private val helpMap"))
            .map { it.groupValues[1] }
            .toList()
        assertTrue("expected the existing helpMap entries, found ${helpKeys.size}", helpKeys.size >= 50)
        val tierKeys = Regex("R\\.string\\.(pref_\\w+)")
            .findAll(block("private val tierKeys"))
            .map { it.groupValues[1] }
            .toList()
        assertTrue("expected the existing tierKeys entries, found ${tierKeys.size}", tierKeys.size >= 50)
        for (key in (helpKeys + tierKeys).distinct()) {
            val id = key.removePrefix("pref_")
            assertTrue("$key should be a SettingsTierMap id", id in SettingsTierMap.ids)
            assertTrue("$key should have a learning center destination", SettingsHelpLinks.hasMapping(id))
        }
    }

    @Test
    fun localizedStringsContainEveryLearningCenterKeyInAllLocales() {
        val resRoot = File(repoRoot, "app/src/main/res")
        val required = listOf(
            "learning_center_title",
            "learning_center_subtitle",
            "learning_learn_more",
            "learning_contents",
            "learning_back",
            "learning_loading",
            "learning_doc_missing",
            "learning_empty_doc",
            "learning_link_unavailable",
            "learning_external_unavailable",
            "learning_image_unavailable",
            "learning_no_contents",
        ) + LearningDoc.entries.flatMap { doc ->
            val suffix = when (doc) {
                LearningDoc.OVERVIEW -> "readme"
                LearningDoc.USAGE -> "usage"
                LearningDoc.ALGORITHMS -> "algorithms"
                LearningDoc.ARCHITECTURE -> "architecture"
                LearningDoc.FORMAT -> "format"
                LearningDoc.VALIDATION -> "validation"
                LearningDoc.DEVELOPMENT -> "development"
                LearningDoc.TODO -> "todo"
            }
            listOf("learning_doc_${suffix}_title", "learning_doc_${suffix}_desc")
        }
        val localeDirs = resRoot.listFiles { file -> file.isDirectory && file.name.startsWith("values") }
            ?.filter { File(it, "strings.xml").isFile }
            ?: emptyList()
        assertEquals(10, localeDirs.size)
        val keyCounts = HashMap<Int, Int>()
        for (dir in localeDirs) {
            val text = File(dir, "strings.xml").readText(Charsets.UTF_8)
            val names = Regex("<string name=\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toList()
            assertEquals("${dir.name} duplicate keys", names.size, names.distinct().size)
            for (key in required) {
                assertTrue("${dir.name} missing $key", key in names)
            }
            keyCounts[names.size] = (keyCounts[names.size] ?: 0) + 1
            assertFalse("${dir.name} should use LF", text.contains("\r\n"))
        }
        assertEquals("all locale files should have the same key count", 1, keyCounts.size)
    }
}
