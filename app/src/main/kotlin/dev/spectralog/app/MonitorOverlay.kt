package dev.spectralog.app

/**
 * Pure decisions for the collapsible floating statistics window and for the
 * header action visibility gating.
 */
internal object MonitorOverlay {
    /** The expanded stats rows never take more than this share of the host. */
    const val MAX_SCROLL_HEIGHT_FRACTION = 0.45f
    const val MAX_SCROLL_HEIGHT_DP_PORTRAIT = 300f
    const val MAX_SCROLL_HEIGHT_DP_LANDSCAPE = 148f

    /** Restores the collapse flag; the window defaults to expanded. */
    fun restoreCollapsed(saved: Boolean?): Boolean = saved ?: false

    fun rowsVisible(collapsed: Boolean): Boolean = !collapsed

    /** The window follows the existing footer/HUD visibility rules. */
    fun statsWindowVisible(footer: Boolean): Boolean = footer

    /** The pause icon lives in the heading, so it stays reachable when collapsed. */
    fun pauseIconVisible(showPause: Boolean, footer: Boolean): Boolean = showPause && footer

    /**
     * The waterfall host stays on screen for the record-only NOTE row even
     * though the waterfall plot itself is hidden then.
     */
    fun waterfallHostVisible(waterfall: Boolean, recordOnlyNote: Boolean): Boolean =
        waterfall || recordOnlyNote

    /**
     * Caps the scrollable rows so the floating panel can never cover the whole
     * waterfall. [availableHeightPx] is the host's available height.
     */
    fun maxScrollHeightPx(availableHeightPx: Int, density: Float, landscape: Boolean): Int {
        val dpCap = (if (landscape) {
            MAX_SCROLL_HEIGHT_DP_LANDSCAPE
        } else {
            MAX_SCROLL_HEIGHT_DP_PORTRAIT
        }) * density
        val fractionCap = availableHeightPx * MAX_SCROLL_HEIGHT_FRACTION
        return maxOf(0, minOf(dpCap, fractionCap).toInt())
    }
}
