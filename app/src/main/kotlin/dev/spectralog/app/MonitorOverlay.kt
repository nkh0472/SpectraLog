package dev.spectralog.app

/**
 * Pure decisions for the collapsible floating statistics window, its adaptive
 * row layout and the header action visibility gating.
 */
internal object MonitorOverlay {
    /** The expanded stats rows never take more than this share of the host. */
    const val MAX_SCROLL_HEIGHT_FRACTION = 0.45f
    const val MAX_SCROLL_HEIGHT_DP_PORTRAIT = 300f
    const val MAX_SCROLL_HEIGHT_DP_LANDSCAPE = 148f

    /** Height of the window header, which holds the collapse and pause icons. */
    const val HEADER_HEIGHT_DP = 48f

    /** Baseline window width and its small-screen floor. */
    const val DEFAULT_STATS_WIDTH_DP = 320f
    const val MIN_STATS_WIDTH_DP = 160f

    /** Total horizontal margin kept free inside the host (8 dp on each side). */
    const val STATS_SCREEN_MARGIN_DP = 16f

    /** Extra width cap per 1.0x font scale above 100%, for wide screens. */
    const val LARGE_FONT_WIDTH_GROWTH_DP = 120f

    /** Horizontal padding of the status table (8 dp left + 8 dp right). */
    const val STATS_TABLE_HORIZONTAL_PADDING_DP = 16f

    /** Row geometry thresholds. */
    const val NARROW_ROW_WIDTH_DP = 280f
    const val MEDIUM_FONT_SCALE = 1.15f
    const val LARGE_FONT_SCALE = 1.5f

    /**
     * Layout parameters of one statistics row. The baseline spec (0.36/0.64
     * weights, 2/3 lines, 2 dp vertical padding, 1.0 line spacing) is the 1.6.1
     * layout and stays unchanged on ordinary phones at 100% font scale.
     */
    data class HudRowSpec(
        val labelWeight: Float,
        val valueWeight: Float,
        val labelMaxLines: Int,
        val valueMaxLines: Int,
        val verticalPaddingDp: Int,
        val lineSpacingMultiplier: Float,
    )

    /** Restores the collapse flag; the window defaults to expanded. */
    fun restoreCollapsed(saved: Boolean?): Boolean = saved ?: false

    /** A header tap flips the collapse flag in both directions. */
    fun toggledCollapsed(collapsed: Boolean): Boolean = !collapsed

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
     * Preferred window width for the host width. At 100% font scale this is the
     * previous min(320 dp, host - 16 dp) with a 160 dp floor, so the default
     * look is unchanged. At larger font scales the cap grows by 120 dp per
     * 1.0x (320 dp -> 440 dp at 200%) so landscape/tablet screens can give
     * wrapped labels and values more room, while narrow phones still clamp to
     * the host width.
     */
    fun statsWindowWidthPx(hostWidthPx: Int, density: Float, fontScale: Float): Int {
        val safeDensity = density.coerceAtLeast(0f)
        val safeScale = fontScale.coerceAtLeast(1f)
        val capDp = DEFAULT_STATS_WIDTH_DP + (safeScale - 1f) * LARGE_FONT_WIDTH_GROWTH_DP
        val availablePx = (hostWidthPx - STATS_SCREEN_MARGIN_DP * safeDensity)
            .coerceAtLeast(MIN_STATS_WIDTH_DP * safeDensity)
        return minOf(capDp * safeDensity, availablePx).toInt()
    }

    /** Row width left after the status table's horizontal padding. */
    fun rowAvailableWidthPx(windowWidthPx: Int, density: Float): Int =
        (windowWidthPx - STATS_TABLE_HORIZONTAL_PADDING_DP * density.coerceAtLeast(0f))
            .coerceAtLeast(0f)
            .toInt()

    /**
     * Chooses row geometry for the available row width and font scale. Narrow
     * rows and large fonts move a little weight from the value column to the
     * label column (0.40/0.60), raise the line limits so localized labels and
     * long values wrap instead of clipping, and add line spacing so wrapped
     * text stays legible.
     */
    fun rowSpec(availableRowWidthPx: Int, density: Float, fontScale: Float): HudRowSpec {
        val widthDp = if (density > 0f) availableRowWidthPx / density else 0f
        val narrow = widthDp < NARROW_ROW_WIDTH_DP
        val mediumFont = fontScale >= MEDIUM_FONT_SCALE
        val largeFont = fontScale >= LARGE_FONT_SCALE
        return when {
            largeFont -> HudRowSpec(
                labelWeight = 0.40f,
                valueWeight = 0.60f,
                labelMaxLines = 5,
                valueMaxLines = 10,
                verticalPaddingDp = 3,
                lineSpacingMultiplier = 1.15f,
            )
            narrow || mediumFont -> HudRowSpec(
                labelWeight = 0.40f,
                valueWeight = 0.60f,
                labelMaxLines = 3,
                valueMaxLines = 5,
                verticalPaddingDp = 2,
                lineSpacingMultiplier = if (mediumFont) 1.08f else 1f,
            )
            else -> HudRowSpec(
                labelWeight = 0.36f,
                valueWeight = 0.64f,
                labelMaxLines = 2,
                valueMaxLines = 3,
                verticalPaddingDp = 2,
                lineSpacingMultiplier = 1f,
            )
        }
    }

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
