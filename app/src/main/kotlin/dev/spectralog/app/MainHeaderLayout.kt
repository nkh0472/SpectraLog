package dev.spectralog.app

/**
 * Width predicate for the main-screen header. The record control now lives at
 * the start of the action row, so [actionsWidthPx] already contains it. The
 * single-row toolbar is only used when the title and every action fit side by
 * side at the current font scale and locale; otherwise the narrow header puts
 * the title on its own row and the actions in a full-width horizontally
 * scrollable row below.
 */
internal object MainHeaderLayout {
    fun fitsSingleRow(
        availableWidthPx: Int,
        toolbarPaddingPx: Int,
        titleWidthPx: Int,
        actionsWidthPx: Int,
        slackPx: Int,
    ): Boolean =
        toolbarPaddingPx + titleWidthPx + actionsWidthPx + slackPx <= availableWidthPx

    /**
     * With the record control inside the action row, the title's own row no
     * longer loses width to it: only the toolbar padding is subtracted. When
     * the remaining width is still below [minTitleWidthPx] even the auto-sized
     * minimum title would be clipped, so callers keep the title on its own row.
     */
    fun titleNeedsOwnRow(
        availableWidthPx: Int,
        toolbarPaddingPx: Int,
        minTitleWidthPx: Int,
    ): Boolean =
        availableWidthPx - toolbarPaddingPx < minTitleWidthPx
}

/** Header action visibility gating shared with the main-screen layout. */
internal object HeaderActionVisibility {
    /** Quick parameters follow the spectrum and the normal (non-tuner) controls. */
    fun quickParamsVisible(spectrum: Boolean, normalControls: Boolean): Boolean =
        spectrum && normalControls

    /** Settings, Files, Record and Tuner entry are normal toolbar controls. */
    fun normalControlVisible(normalControls: Boolean): Boolean = normalControls
}
