package dev.spectralog.app

/** How a Markdown table is laid out in the Learning center reader. */
enum class LearningTableMode {
    /** Up to three columns: every row is a grid card with equal-width cells. */
    COMPACT_GRID,

    /** Wider tables: every row becomes label/value lines so it fits narrow screens. */
    STACKED,
}

/**
 * Pure layout rules for Markdown tables, kept Android-free so they can be
 * unit-tested on the JVM. The Activity and its row view use these same rules.
 */
object LearningTable {
    /** Tables with at most this many columns use the compact grid. */
    const val MAX_COMPACT_COLUMNS = 3

    fun modeFor(columns: Int): LearningTableMode =
        if (columns in 1..MAX_COMPACT_COLUMNS) LearningTableMode.COMPACT_GRID else LearningTableMode.STACKED

    /** Number of cells rendered for a row (a table always has at least one column). */
    fun columnCount(columns: Int): Int = columns.coerceAtLeast(1)

    /** Cell texts padded to [columns] so every grid row has the same cell count. */
    fun cells(texts: List<String>, columns: Int): List<String> =
        List(columnCount(columns)) { index -> texts.getOrElse(index) { "" } }

    /**
     * Display lines for a stacked row: the cell value, or `label: value` when
     * the table header provides a non-empty label for that column.
     */
    fun stackedLines(texts: List<String>, labels: List<String>, columns: Int): List<String> =
        cells(texts, columns).mapIndexed { index, value ->
            val label = labels.getOrElse(index) { "" }
            if (label.isEmpty()) value else "$label: $value"
        }
}

/**
 * Vertical rhythm for the Learning center reader. All values are in dp and
 * resolved against display density by the Activity, so spacing scales with
 * small screens and large font settings instead of using fixed pixels.
 */
object LearningSpacing {
    const val HEADING_LEVEL_1_TOP_DP = 14
    const val HEADING_LEVEL_2_TOP_DP = 18
    const val HEADING_LEVEL_3_TOP_DP = 14
    const val HEADING_DEFAULT_TOP_DP = 12
    const val HEADING_BOTTOM_DP = 6

    const val PARAGRAPH_TOP_DP = 6
    const val PARAGRAPH_BOTTOM_DP = 8
    const val QUOTE_TOP_DP = 6
    const val QUOTE_BOTTOM_DP = 6
    const val QUOTE_LEFT_DP = 12
    const val BODY_LEFT_DP = 2

    const val LIST_ITEM_TOP_DP = 3
    const val LIST_ITEM_BOTTOM_DP = 6

    const val CODE_TOP_DP = 6
    const val CODE_BOTTOM_DP = 6

    const val TABLE_ROW_GAP_DP = 4

    const val IMAGE_TOP_DP = 10
    const val IMAGE_BOTTOM_DP = 10

    const val RULE_HEIGHT_DP = 21

    fun headingTopDp(level: Int): Int = when (level) {
        1 -> HEADING_LEVEL_1_TOP_DP
        2 -> HEADING_LEVEL_2_TOP_DP
        3 -> HEADING_LEVEL_3_TOP_DP
        else -> HEADING_DEFAULT_TOP_DP
    }

    fun paragraphTopDp(quote: Boolean): Int = if (quote) QUOTE_TOP_DP else PARAGRAPH_TOP_DP

    fun paragraphBottomDp(quote: Boolean): Int = if (quote) QUOTE_BOTTOM_DP else PARAGRAPH_BOTTOM_DP

    fun paragraphLeftDp(quote: Boolean): Int = if (quote) QUOTE_LEFT_DP else BODY_LEFT_DP
}
