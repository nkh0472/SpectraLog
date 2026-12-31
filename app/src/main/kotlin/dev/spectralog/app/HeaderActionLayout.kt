package dev.spectralog.app

/**
 * Row packing for the main-screen action row (record, quick parameters, settings,
 * files, tools). The row stays on one line when every visible action fits at the
 * current width, font scale and locale; otherwise the actions wrap onto a second
 * row so long localized labels are not pushed off-screen. When even two rows
 * cannot hold them, the last row keeps the remaining actions and the enclosing
 * horizontal scroll view can reveal the overflow.
 */
internal object HeaderActionLayout {
    const val MAX_ROWS = 2

    /**
     * Splits the visible [actionWidthsPx] (in visual order, each already including
     * its leading margin) into at most [maxRows] rows and returns the action
     * indices of each row in order. Packing is greedy from the start; an action
     * wider than the whole row stays alone on its row instead of being dropped.
     */
    fun rows(
        availableWidthPx: Int,
        actionWidthsPx: List<Int>,
        maxRows: Int = MAX_ROWS,
    ): List<List<Int>> {
        if (actionWidthsPx.isEmpty()) return emptyList()
        val limit = maxRows.coerceAtLeast(1)
        val rows = mutableListOf(mutableListOf(0))
        var used = actionWidthsPx[0]
        for (index in 1 until actionWidthsPx.size) {
            val width = actionWidthsPx[index]
            if (used + width > availableWidthPx && rows.size < limit) {
                rows.add(mutableListOf(index))
                used = width
            } else {
                rows.last().add(index)
                used += width
            }
        }
        return rows
    }
}
