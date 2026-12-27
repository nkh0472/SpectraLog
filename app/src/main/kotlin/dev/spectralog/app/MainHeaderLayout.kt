package dev.spectralog.app

/**
 * Width predicate for the main-screen header. The single-row toolbar is only
 * used when the title, every action button and the recording control fit side
 * by side at the current font scale and locale; otherwise the narrow two-row
 * header puts the actions in a horizontally scrollable row.
 */
internal object MainHeaderLayout {
    fun fitsSingleRow(
        availableWidthPx: Int,
        toolbarPaddingPx: Int,
        titleWidthPx: Int,
        actionsWidthPx: Int,
        recordWidthPx: Int,
        recordGapPx: Int,
        slackPx: Int,
    ): Boolean =
        toolbarPaddingPx + titleWidthPx + actionsWidthPx + recordGapPx + recordWidthPx + slackPx <=
            availableWidthPx

    /**
     * The narrow header shares its first row between the title and the record
     * control, with the action row below. When the record control leaves less
     * than [minTitleWidthPx] for the title, the title needs its own full-width
     * row so the app name stays on one readable line instead of wrapping.
     */
    fun titleNeedsOwnRow(
        availableWidthPx: Int,
        toolbarPaddingPx: Int,
        recordGapPx: Int,
        recordWidthPx: Int,
        minTitleWidthPx: Int,
    ): Boolean =
        availableWidthPx - toolbarPaddingPx - recordGapPx - recordWidthPx < minTitleWidthPx
}
