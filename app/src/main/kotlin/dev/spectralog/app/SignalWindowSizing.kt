package dev.spectralog.app

import kotlin.math.roundToInt

/**
 * Pure sizing rules for the floating signal-generator window. The drag math,
 * clamps and stored-size conversions live here (free of Android view types) so
 * they can be unit-tested on the JVM.
 */
internal object SignalWindowSizing {
    /** Smallest window width the user can drag to. */
    const val MIN_WIDTH_DP = 240
    /** Smallest visible panel area the user can drag to (the header comes on top). */
    const val MIN_HEIGHT_DP = 120
    /** First-open panel height cap (before the user drags a height of their own). */
    const val DEFAULT_HEIGHT_CAP_DP = 560
    /** Share of the screen height a first-open panel may fill. */
    const val DEFAULT_HEIGHT_FRACTION = 0.62f
    /** First-open window width: a compact floating panel instead of full width. */
    const val DEFAULT_WIDTH_DP = 320
    const val SIDE_MARGIN_DP = 10
    const val TOP_MARGIN_DP = 56
    const val BOTTOM_MARGIN_DP = 24
    const val HEADER_DP = 44
    const val HANDLE_DP = 32

    fun px(dp: Int, density: Float): Int = (dp * density).toInt()

    fun toDp(px: Int, density: Float): Int =
        if (density > 0f) (px / density).roundToInt() else 0

    fun minHeightPx(density: Float): Int = px(MIN_HEIGHT_DP, density)

    fun maxWidthPx(screenWidthPx: Int, density: Float): Int {
        val minWidth = px(MIN_WIDTH_DP, density)
        return (screenWidthPx - px(SIDE_MARGIN_DP, density) * 2).coerceAtLeast(minWidth)
    }

    fun clampWidthPx(widthPx: Int, screenWidthPx: Int, density: Float): Int {
        val minWidth = px(MIN_WIDTH_DP, density)
        return widthPx.coerceIn(minWidth, maxWidthPx(screenWidthPx, density))
    }

    fun defaultWidthPx(screenWidthPx: Int, density: Float): Int {
        val minWidth = px(MIN_WIDTH_DP, density)
        return minOf(maxWidthPx(screenWidthPx, density), px(DEFAULT_WIDTH_DP, density))
            .coerceAtLeast(minWidth)
    }

    fun initialWidthPx(storedWidthDp: Int, screenWidthPx: Int, density: Float): Int =
        if (storedWidthDp > 0) {
            clampWidthPx(px(storedWidthDp, density), screenWidthPx, density)
        } else {
            defaultWidthPx(screenWidthPx, density)
        }

    /** Tallest panel area that fits below the top margin with the header on top. */
    fun maxPanelHeightPx(screenHeightPx: Int, density: Float): Int {
        val minHeight = minHeightPx(density)
        return (
            screenHeightPx - px(TOP_MARGIN_DP, density) -
                px(HEADER_DP, density) - px(BOTTOM_MARGIN_DP, density)
            ).coerceAtLeast(minHeight)
    }

    fun defaultHeightCapPx(screenHeightPx: Int, density: Float): Int {
        val minHeight = minHeightPx(density)
        val share = (screenHeightPx * DEFAULT_HEIGHT_FRACTION).toInt()
        val cap = minOf(share, px(DEFAULT_HEIGHT_CAP_DP, density))
        return cap.coerceIn(minHeight, maxPanelHeightPx(screenHeightPx, density))
    }

    /**
     * Clamps a dragged (or remembered) panel height. [contentHeightPx] is the
     * full scrollable content height, so growing the window never creates a
     * dead zone beyond the last control; 0 keeps the screen limit.
     */
    fun clampPanelHeightPx(
        heightPx: Int,
        screenHeightPx: Int,
        density: Float,
        contentHeightPx: Int = 0,
    ): Int {
        val minHeight = minHeightPx(density)
        var maxHeight = maxPanelHeightPx(screenHeightPx, density)
        if (contentHeightPx > 0) maxHeight = minOf(maxHeight, contentHeightPx)
        return heightPx.coerceIn(minHeight, maxHeight.coerceAtLeast(minHeight))
    }

    fun initialHeightCapPx(storedHeightDp: Int, screenHeightPx: Int, density: Float): Int =
        if (storedHeightDp > 0) {
            clampPanelHeightPx(px(storedHeightDp, density), screenHeightPx, density)
        } else {
            defaultHeightCapPx(screenHeightPx, density)
        }

    /**
     * Height cap handed to the panel's scroll view for one measure pass:
     * the smaller of the dragged cap and the height offered by the parent, or
     * the cap alone when the parent height is unbounded.
     */
    fun scrollHeightLimitPx(capPx: Int, availablePx: Int, bounded: Boolean): Int =
        if (bounded) minOf(capPx, availablePx.coerceAtLeast(0)) else capPx

    /**
     * Visible panel height: the wrapped panel is as tall as its content, but
     * never taller than the dragged cap or the height the parent offers. A cap
     * below the content height makes the scroll view scroll instead of clipping.
     */
    fun visiblePanelHeightPx(capPx: Int, contentHeightPx: Int, availablePx: Int): Int =
        minOf(capPx, contentHeightPx, availablePx).coerceAtLeast(0)
}
