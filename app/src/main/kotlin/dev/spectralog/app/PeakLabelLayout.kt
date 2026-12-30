package dev.spectralog.app

/**
 * Pure collision-free layout for spectrum peak readouts.
 *
 * Peaks arrive ordered by strength (strongest first), so the greedy placement
 * keeps the most important labels visible. Each label first tries its
 * preferred side of the peak dot and then alternates rows above/below it until
 * it finds a spot that overlaps neither an obstacle (axis labels, floating
 * buttons, statistics window corner) nor a previously placed label. Labels
 * that cannot fit anywhere are skipped rather than drawn on top of something.
 *
 * All coordinates are pixels. [place] is allocation-free so it can run on every
 * frame of the spectrum view. [labelLimit] caps how many peaks are even offered
 * a label: a narrow plot keeps only the strongest few readouts so the trace
 * stays visible, while [needsLeader] tells the caller when a label ended up
 * more than one row away from its dot and needs a leader line to stay
 * unambiguous.
 */
internal class PeakLabelLayout {
    private var obstacleLefts = FloatArray(0)
    private var obstacleTops = FloatArray(0)
    private var obstacleRights = FloatArray(0)
    private var obstacleBottoms = FloatArray(0)
    var obstacleCount = 0
        private set

    private var placedLefts = FloatArray(0)
    private var placedTops = FloatArray(0)
    private var placedRights = FloatArray(0)
    private var placedBottoms = FloatArray(0)
    private val baselineScratch = FloatArray(MAX_ROW_OFFSETS * 2 + 4)
    var placedCount = 0
        private set

    /** Result per input peak: left edge and text baseline, valid when [labelPlaced] is true. */
    var labelLefts = FloatArray(0)
        private set
    var labelBaselines = FloatArray(0)
        private set
    var labelPlaced = BooleanArray(0)
        private set

    fun clearObstacles() {
        obstacleCount = 0
    }

    fun addObstacle(left: Float, top: Float, right: Float, bottom: Float) {
        ensureObstacleCapacity(obstacleCount + 1)
        obstacleLefts[obstacleCount] = left
        obstacleTops[obstacleCount] = top
        obstacleRights[obstacleCount] = right
        obstacleBottoms[obstacleCount] = bottom
        obstacleCount++
    }

    fun addObstacles(
        lefts: FloatArray,
        tops: FloatArray,
        rights: FloatArray,
        bottoms: FloatArray,
        count: Int,
    ) {
        val n = minOf(count, lefts.size, tops.size, rights.size, bottoms.size)
        ensureObstacleCapacity(obstacleCount + n)
        for (i in 0 until n) {
            obstacleLefts[obstacleCount] = lefts[i]
            obstacleTops[obstacleCount] = tops[i]
            obstacleRights[obstacleCount] = rights[i]
            obstacleBottoms[obstacleCount] = bottoms[i]
            obstacleCount++
        }
    }

    /**
     * Places up to [peakCount] labels. [textAscent] and [textDescent] are
     * positive pixel magnitudes; [topInset] is the first y coordinate labels
     * may occupy (below the frequency-axis strip). Results are written to
     * [labelLefts], [labelBaselines] and [labelPlaced]. Only the first
     * [labelLimit] peaks (the strongest ones) are offered a label; the rest
     * keep their dot but are marked as not placed.
     */
    fun place(
        width: Float,
        height: Float,
        density: Float,
        textAscent: Float,
        textDescent: Float,
        topInset: Float,
        peakXs: FloatArray,
        peakYs: FloatArray,
        peakWidths: FloatArray,
        peakCount: Int,
        labelLimit: Int = peakCount,
    ) {
        val count = minOf(peakCount, peakXs.size, peakYs.size, peakWidths.size)
        ensureLabelCapacity(count)
        for (i in labelPlaced.indices) labelPlaced[i] = false
        placedCount = 0
        val attempts = minOf(count, labelLimit.coerceAtLeast(0))
        if (count <= 0 || !width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return
        if (!textAscent.isFinite() || !textDescent.isFinite()) return
        if (textAscent <= 0f && textDescent <= 0f) return
        val d = if (density.isFinite() && density > 0f) density else 1f
        val edgeMargin = EDGE_MARGIN_DP * d
        val labelGap = LABEL_GAP_DP * d
        val dotRadius = DOT_RADIUS_DP * d
        val textAscentSafe = textAscent.coerceAtLeast(0f)
        val textDescentSafe = textDescent.coerceAtLeast(0f)
        val labelHeight = textAscentSafe + textDescentSafe
        if (labelHeight <= 0f) return
        val inset = if (topInset.isFinite()) topInset.coerceAtLeast(0f) else 0f
        val minBaseline = inset + textAscentSafe
        val maxBaseline = height - edgeMargin - textDescentSafe
        if (maxBaseline < minBaseline) return
        val rowStep = labelHeight + 2f * d
        val sideOffset = 4f * d
        val maxLeft = width - edgeMargin
        val baselines = baselineScratch
        for (i in 0 until attempts) {
            val textWidth = peakWidths[i]
            if (!textWidth.isFinite() || textWidth <= 0f || textWidth > width - 2f * edgeMargin) continue
            val dotX = peakXs[i]
            val dotY = peakYs[i]
            if (!dotX.isFinite() || !dotY.isFinite()) continue
            val rightLeft = (dotX + sideOffset).coerceIn(edgeMargin, maxLeft - textWidth)
            val leftLeft = (dotX - sideOffset - textWidth).coerceIn(edgeMargin, maxLeft - textWidth)
            val preferBelow = dotY < inset + textAscentSafe + 3f * d
            val preferredBaseline = if (preferBelow) {
                dotY + dotRadius + labelGap + textAscentSafe
            } else {
                dotY - dotRadius - labelGap - textDescentSafe
            }
            val baselineCount = buildBaselines(baselines, preferredBaseline, minBaseline, maxBaseline, rowStep)
            var placed = false
            var chosenLeft = 0f
            var chosenBaseline = 0f
            for (b in 0 until baselineCount) {
                val baseline = baselines[b]
                val top = baseline - textAscentSafe
                val bottom = baseline + textDescentSafe
                for (side in 0..1) {
                    if (side == 1 && leftLeft == rightLeft) break
                    val left = if (side == 0) rightLeft else leftLeft
                    val right = left + textWidth
                    if (!collides(left - labelGap, top - labelGap, right + labelGap, bottom + labelGap)) {
                        chosenLeft = left
                        chosenBaseline = baseline
                        placed = true
                        break
                    }
                }
                if (placed) break
            }
            if (!placed) continue
            labelLefts[i] = chosenLeft
            labelBaselines[i] = chosenBaseline
            labelPlaced[i] = true
            placedLefts[placedCount] = chosenLeft
            placedTops[placedCount] = chosenBaseline - textAscentSafe
            placedRights[placedCount] = chosenLeft + textWidth
            placedBottoms[placedCount] = chosenBaseline + textDescentSafe
            placedCount++
        }
    }

    private fun buildBaselines(
        out: FloatArray,
        preferred: Float,
        min: Float,
        max: Float,
        step: Float,
    ): Int {
        var n = 0
        out[n++] = preferred.coerceIn(min, max)
        for (k in 1..MAX_ROW_OFFSETS) {
            val up = preferred - k * step
            if (up >= min && n < out.size) out[n++] = up
            val down = preferred + k * step
            if (down <= max && n < out.size) out[n++] = down
            if (n >= out.size) break
        }
        // Boundaries fill any leftover space when the dot-anchored rows do not
        // line up with the edges of the plot.
        if (n < out.size) out[n++] = min
        if (n < out.size && max != min) out[n++] = max
        return n
    }

    private fun collides(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        for (i in 0 until obstacleCount) {
            if (left < obstacleRights[i] && right > obstacleLefts[i] &&
                top < obstacleBottoms[i] && bottom > obstacleTops[i]
            ) {
                return true
            }
        }
        for (i in 0 until placedCount) {
            if (left < placedRights[i] && right > placedLefts[i] &&
                top < placedBottoms[i] && bottom > placedTops[i]
            ) {
                return true
            }
        }
        return false
    }

    private fun ensureObstacleCapacity(required: Int) {
        if (obstacleLefts.size >= required) return
        val capacity = maxOf(required, maxOf(OBSTACLE_INITIAL_CAPACITY, obstacleLefts.size * 2))
        obstacleLefts = obstacleLefts.copyOf(capacity)
        obstacleTops = obstacleTops.copyOf(capacity)
        obstacleRights = obstacleRights.copyOf(capacity)
        obstacleBottoms = obstacleBottoms.copyOf(capacity)
    }

    private fun ensureLabelCapacity(required: Int) {
        if (labelLefts.size >= required) return
        val capacity = maxOf(required, 4)
        labelLefts = labelLefts.copyOf(capacity)
        labelBaselines = labelBaselines.copyOf(capacity)
        labelPlaced = labelPlaced.copyOf(capacity)
        placedLefts = placedLefts.copyOf(capacity)
        placedTops = placedTops.copyOf(capacity)
        placedRights = placedRights.copyOf(capacity)
        placedBottoms = placedBottoms.copyOf(capacity)
    }

    companion object {
        const val EDGE_MARGIN_DP = 2f
        const val LABEL_GAP_DP = 1.5f
        const val DOT_RADIUS_DP = 2.5f
        private const val MAX_ROW_OFFSETS = 6
        private const val OBSTACLE_INITIAL_CAPACITY = 24

        /** Horizontal budget per peak label: about one and a half label widths. */
        const val PLOT_WIDTH_DP_PER_LABEL = 110f

        /** Even the narrowest plot keeps the two strongest readouts. */
        const val MIN_LABELS = 2

        /** Pixel slack so float rounding never turns an adjacent row into a leader. */
        private const val LEADER_SLACK_PX = 0.25f

        /**
         * Number of peak labels a plot of [plotWidthPx] should show. Labels are
         * about 70 dp wide; on a 420 dp freeform window the spectrum is roughly
         * 340 dp wide, where six labels crowded the trace, so the budget drops
         * to the strongest three. Full-width plots keep every requested label.
         */
        fun labelLimit(plotWidthPx: Float, density: Float, requested: Int): Int {
            if (requested <= 0) return 0
            if (!plotWidthPx.isFinite() || plotWidthPx <= 0f) return minOf(requested, MIN_LABELS)
            val safeDensity = if (density.isFinite() && density > 0f) density else 1f
            val widthDp = plotWidthPx / safeDensity
            val fit = (widthDp / PLOT_WIDTH_DP_PER_LABEL).toInt().coerceAtLeast(MIN_LABELS)
            return minOf(requested, fit)
        }

        /**
         * True when the placed label box sits further from the dot than the
         * adjacent preferred row (by more than [dotRadius] + [labelGap]), so a
         * leader line is needed to tie the readout to its peak.
         */
        fun needsLeader(
            dotY: Float,
            labelTop: Float,
            labelBottom: Float,
            dotRadius: Float,
            labelGap: Float,
        ): Boolean {
            if (!dotY.isFinite() || !labelTop.isFinite() || !labelBottom.isFinite()) return false
            if (!dotRadius.isFinite() || !labelGap.isFinite()) return false
            val gap = when {
                dotY < labelTop -> labelTop - dotY
                dotY > labelBottom -> dotY - labelBottom
                else -> 0f
            }
            return gap > dotRadius + labelGap + LEADER_SLACK_PX
        }

        /** Nearest x on the label box to the dot, the leader line endpoint. */
        fun leaderAnchorX(dotX: Float, labelLeft: Float, labelRight: Float): Float =
            dotX.coerceIn(labelLeft, labelRight)

        /** Nearest y on the label box to the dot, the leader line endpoint. */
        fun leaderAnchorY(dotY: Float, labelTop: Float, labelBottom: Float): Float =
            dotY.coerceIn(labelTop, labelBottom)
    }
}
