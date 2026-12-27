package dev.spectralog.app

/**
 * Geometry for the waterfall frequency cursor. The selected frequency is marked
 * by two thin lines that flank it instead of one line drawn on top of it, so the
 * waterfall content at and around the selected frequency stays visible.
 */
internal object WaterfallCursorGeometry {
    /**
     * Returns the x positions of the left and right cursor lines around
     * [centerX] in a view of [width] pixels. Both lines sit [halfGapPx] from the
     * selected frequency and are clamped to the view, so they stay visible and
     * in bounds when the selection is near either edge.
     */
    fun flankingXs(centerX: Float, width: Float, halfGapPx: Float): Pair<Float, Float> {
        val result = FloatArray(2)
        flankingXs(centerX, width, halfGapPx, result)
        return result[0] to result[1]
    }

    /**
     * Allocation-free variant of [flankingXs] that writes the left and right
     * x positions into [result] at indices 0 and 1.
     */
    fun flankingXs(centerX: Float, width: Float, halfGapPx: Float, result: FloatArray) {
        if (!width.isFinite() || width <= 0f) {
            result[0] = 0f
            result[1] = 0f
            return
        }
        val gap = if (halfGapPx.isFinite()) halfGapPx.coerceAtLeast(0f) else 0f
        val center = if (centerX.isFinite()) centerX.coerceIn(0f, width) else width / 2f
        result[0] = (center - gap).coerceIn(0f, width)
        result[1] = (center + gap).coerceIn(0f, width)
    }
}
