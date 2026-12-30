package dev.spectralog.app

/**
 * Pure decisions for the collapsible floating statistics window, its adaptive
 * row layout and the header action visibility gating.
 */
internal object MonitorOverlay {
    /** The expanded stats rows never take more than this share of the host. */
    const val MAX_SCROLL_HEIGHT_FRACTION = 0.45f
    const val MAX_SCROLL_HEIGHT_DP_PORTRAIT = 300f
    /**
     * Landscape phones have enough vertical room for the default rows (about
     * five lines plus the collapsed/advanced controls) without clipping the
     * last row; 148 dp used to cut the cursor row off at 1080 px height.
     */
    const val MAX_SCROLL_HEIGHT_DP_LANDSCAPE = 240f

    /** Height of the window header, which holds the collapse and pause icons. */
    const val HEADER_HEIGHT_DP = 48f

    /** Baseline window width and its small-screen floor. */
    const val DEFAULT_STATS_WIDTH_DP = 260f
    const val MIN_STATS_WIDTH_DP = 160f

    /** Total horizontal margin kept free inside the host (8 dp on each side). */
    const val STATS_SCREEN_MARGIN_DP = 16f

    /** Extra width cap per 1.0x font scale above 100%, for wide screens. */
    const val LARGE_FONT_WIDTH_GROWTH_DP = 120f

    /** Collapsed panel is only a compact 48 dp round button. */
    const val COLLAPSED_BUTTON_DP = 48f

    /** Panel background alpha: near-opaque expanded, clearly translucent collapsed. */
    const val EXPANDED_BACKGROUND_ALPHA = 0xE0
    const val COLLAPSED_BACKGROUND_ALPHA = 0x66
    const val EXPANDED_CORNER_RADIUS_DP = 8f
    const val COLLAPSED_CORNER_RADIUS_DP = 24f

    /** Horizontal padding of the status table (8 dp left + 8 dp right). */
    const val STATS_TABLE_HORIZONTAL_PADDING_DP = 16f

    /** Row geometry thresholds. */
    const val NARROW_ROW_WIDTH_DP = 280f
    const val MEDIUM_FONT_SCALE = 1.15f
    const val LARGE_FONT_SCALE = 1.5f

    /**
     * Hosts narrower than this (a 420 dp freeform window) are treated as narrow:
     * the expanded stats window then uses compact row padding and most of the
     * host height. The adaptive width stays the default for an untouched
     * window; a width the user dragged is kept whatever the host width is.
     * Normal phones, tablets and landscape stay on the baseline.
     */
    const val NARROW_HOST_WIDTH_DP = 480f

    /** Compact vertical padding of one statistics row on a narrow host. */
    const val NARROW_ROW_VERTICAL_PADDING_DP = 1

    /**
     * Share of the remaining host height the rows may use on a narrow host.
     * The 0.45 share only fit three rows in a 420x747 dp freeform window; most
     * of the host keeps the default rows visible while the top of the waterfall
     * (and the panel's bottom margin) stays on screen.
     */
    const val NARROW_HOST_MAX_SCROLL_FRACTION = 0.9f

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

    /** Restores the collapse flag; with no saved value the window starts collapsed. */
    fun restoreCollapsed(saved: Boolean?): Boolean = saved ?: true

    /**
     * Resolves the collapse flag when the screen starts. The instance state
     * (rotation / process recreation) is the freshest, then the persisted
     * last-exit state; with neither, a fresh install starts collapsed as the
     * compact icon.
     */
    fun restoredCollapsed(instanceState: Boolean?, persisted: Boolean?): Boolean =
        restoreCollapsed(instanceState ?: persisted)

    /** A header tap flips the collapse flag in both directions. */
    fun toggledCollapsed(collapsed: Boolean): Boolean = !collapsed

    fun rowsVisible(collapsed: Boolean): Boolean = !collapsed

    /** The window follows the existing footer/HUD visibility rules. */
    fun statsWindowVisible(footer: Boolean): Boolean = footer

    /**
     * Collapsed only shows the single expand button: rows, the pause icon and
     * the advanced toggle all hide until the panel is expanded again.
     */
    fun pauseIconVisible(showPause: Boolean, footer: Boolean, collapsed: Boolean = false): Boolean =
        showPause && footer && !collapsed

    /** Advanced statistics rows/toggle live inside the expanded rows. */
    fun advancedControlsVisible(collapsed: Boolean): Boolean = !collapsed

    /** Background alpha for the expanded or collapsed panel. */
    fun statsBackgroundAlpha(collapsed: Boolean): Int =
        if (collapsed) COLLAPSED_BACKGROUND_ALPHA else EXPANDED_BACKGROUND_ALPHA

    /** Corner radius in dp: rounded pill/button when collapsed, panel corners expanded. */
    fun statsCornerRadiusDp(collapsed: Boolean): Float =
        if (collapsed) COLLAPSED_CORNER_RADIUS_DP else EXPANDED_CORNER_RADIUS_DP

    /**
     * The waterfall host stays on screen for the record-only NOTE row even
     * though the waterfall plot itself is hidden then.
     */
    fun waterfallHostVisible(waterfall: Boolean, recordOnlyNote: Boolean): Boolean =
        waterfall || recordOnlyNote

    /** True when the stats host is as narrow as a freeform or split-screen window. */
    fun isNarrowHost(hostWidthPx: Int, density: Float): Boolean {
        if (hostWidthPx <= 0 || !density.isFinite() || density <= 0f) return false
        return hostWidthPx / density < NARROW_HOST_WIDTH_DP
    }

    /**
     * Preferred window width for the host width. At 100% font scale the cap is
     * 260 dp, clearly narrower than the former 320 dp panel while still fitting
     * the compact rows, and never wider than host - 16 dp with a 160 dp floor.
     * Only larger font scales grow the cap (260 dp -> 380 dp at 200%),
     * proportionally per 1.0x so wrapped labels and values stay readable.
     * Collapsed the window shrinks to the single 48 dp expand button. A positive
     * [customWidthPx] is a width the user dragged: it is clamped to the same
     * floor and ceiling as [minStatsWidthPx]/[maxStatsWidthPx] and returned
     * instead of the adaptive width, so collapsing and expanding the window
     * never rewrites the manual size.
     */
    fun statsWindowWidthPx(
        hostWidthPx: Int,
        density: Float,
        fontScale: Float,
        collapsed: Boolean = false,
        customWidthPx: Int = 0,
    ): Int {
        val safeDensity = density.coerceAtLeast(0f)
        val safeScale = fontScale.coerceAtLeast(1f)
        val availablePx = (hostWidthPx - STATS_SCREEN_MARGIN_DP * safeDensity)
            .coerceAtLeast(MIN_STATS_WIDTH_DP * safeDensity)
        if (!collapsed && customWidthPx > 0) {
            val clamped = customWidthPx.coerceAtLeast((MIN_STATS_WIDTH_DP * safeDensity).toInt())
            return minOf(clamped.toFloat(), availablePx).toInt()
        }
        val capDp = if (collapsed) {
            COLLAPSED_BUTTON_DP
        } else {
            DEFAULT_STATS_WIDTH_DP + (safeScale - 1f) * LARGE_FONT_WIDTH_GROWTH_DP
        }
        return minOf(capDp * safeDensity, availablePx).toInt()
    }

    /** Smallest expanded window width (the same floor the drag resize clamps to). */
    fun minStatsWidthPx(density: Float): Int =
        (MIN_STATS_WIDTH_DP * density.coerceAtLeast(0f)).toInt()

    /** Largest expanded window width for a host (host - 16 dp, never below the floor). */
    fun maxStatsWidthPx(hostWidthPx: Int, density: Float): Int {
        val safeDensity = density.coerceAtLeast(0f)
        return (hostWidthPx - STATS_SCREEN_MARGIN_DP * safeDensity)
            .coerceAtLeast(MIN_STATS_WIDTH_DP * safeDensity)
            .toInt()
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
    fun rowSpec(
        availableRowWidthPx: Int,
        density: Float,
        fontScale: Float,
        narrowHost: Boolean = false,
    ): HudRowSpec {
        val widthDp = if (density > 0f) availableRowWidthPx / density else 0f
        val narrow = widthDp < NARROW_ROW_WIDTH_DP
        val mediumFont = fontScale >= MEDIUM_FONT_SCALE
        val largeFont = fontScale >= LARGE_FONT_SCALE
        val spec = when {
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
        return if (narrowHost && !largeFont && spec.verticalPaddingDp > NARROW_ROW_VERTICAL_PADDING_DP) {
            spec.copy(verticalPaddingDp = NARROW_ROW_VERTICAL_PADDING_DP)
        } else {
            spec
        }
    }

    /**
     * Caps the scrollable expanded content. [availableHeightPx] is the height
     * left for the scroll view after the header, as passed by the parent.
     *
     * Portrait keeps the 45% share so the panel cannot cover the whole
     * waterfall. Landscape must use the full remaining height: its waterfall
     * host is only about 160 dp tall at 1080 px height, so another 45% cut left
     * room for just three rows and clipped Cursor / Other peaks below the fold.
     * A narrow host (420 dp freeform window, whose waterfall host is about
     * 170 dp tall) uses most of the remaining height instead, which shows the
     * default rows without scrolling; wide hosts keep the 45% share.
     */
    fun maxScrollHeightPx(
        availableHeightPx: Int,
        density: Float,
        landscape: Boolean,
        narrowHost: Boolean = false,
    ): Int {
        val dpCap = (if (landscape) {
            MAX_SCROLL_HEIGHT_DP_LANDSCAPE
        } else {
            MAX_SCROLL_HEIGHT_DP_PORTRAIT
        }) * density
        val fraction = when {
            landscape -> 1f
            narrowHost -> NARROW_HOST_MAX_SCROLL_FRACTION
            else -> MAX_SCROLL_HEIGHT_FRACTION
        }
        val fractionCap = availableHeightPx * fraction
        return maxOf(0, minOf(dpCap, fractionCap).toInt())
    }
}
