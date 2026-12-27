package dev.spectralog.app

/**
 * Pure layout math for keeping the selected tuner target button centered in
 * its horizontal scroll view, even when the row is narrower (`WRAP_CONTENT`)
 * than the viewport.
 *
 * The row gets half a viewport of start/end padding so the first and last
 * buttons can also reach the center; for a button spanning [itemLeft,
 * itemRight] the scroll offset that centers it is `(left + right) / 2 -
 * viewport / 2`, clamped to the scrollable range.
 */
object TunerTargetCentering {
    /** Start/end padding (in pixels) that lets edge buttons scroll to center. */
    fun sidePadding(viewportWidth: Int): Int = if (viewportWidth > 0) viewportWidth / 2 else 0

    /**
     * Scroll offset (pixels) that centers an item in a horizontal viewport.
     * [contentWidth] is the full row width including [sidePadding] on both ends.
     * Returns 0 when nothing can scroll or inputs are not laid out yet.
     */
    fun scrollXFor(itemLeft: Int, itemRight: Int, viewportWidth: Int, contentWidth: Int): Int {
        if (viewportWidth <= 0 || contentWidth <= viewportWidth) return 0
        val center = (itemLeft + itemRight) / 2
        return (center - viewportWidth / 2).coerceIn(0, contentWidth - viewportWidth)
    }
}
