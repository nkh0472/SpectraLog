package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeakLabelLayoutTest {
    private data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private fun overlaps(a: Rect, b: Rect): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

    private fun place(
        layout: PeakLabelLayout,
        width: Float,
        height: Float,
        density: Float,
        ascent: Float,
        descent: Float,
        topInset: Float,
        xs: FloatArray,
        ys: FloatArray,
        widths: FloatArray,
    ) {
        layout.place(
            width = width,
            height = height,
            density = density,
            textAscent = ascent,
            textDescent = descent,
            topInset = topInset,
            peakXs = xs,
            peakYs = ys,
            peakWidths = widths,
            peakCount = xs.size,
        )
    }

    private fun placedRects(
        layout: PeakLabelLayout,
        widths: FloatArray,
        ascent: Float,
        descent: Float,
    ): List<Rect> {
        val result = ArrayList<Rect>()
        for (i in 0 until widths.size) {
            if (!layout.labelPlaced[i]) continue
            val left = layout.labelLefts[i]
            val baseline = layout.labelBaselines[i]
            result.add(Rect(left, baseline - ascent, left + widths[i], baseline + descent))
        }
        return result
    }

    private fun assertNoOverlap(rects: List<Rect>, obstacles: List<Rect>) {
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                assertFalse("labels $i and $j overlap: ${rects[i]} ${rects[j]}", overlaps(rects[i], rects[j]))
            }
            for (obstacle in obstacles) {
                assertFalse("label $i overlaps obstacle $obstacle: ${rects[i]}", overlaps(rects[i], obstacle))
            }
        }
    }

    @Test
    fun strongestPeakGetsItsPreferredSpotAboveTheDot() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(300f)
        val ys = floatArrayOf(200f)
        val widths = floatArrayOf(120f)
        place(layout, 640f, 400f, 1f, 10f, 3f, 16f, xs, ys, widths)
        assertTrue(layout.labelPlaced[0])
        assertEquals(304f, layout.labelLefts[0], 0.001f)
        assertEquals(200f - 2.5f - 1.5f - 3f, layout.labelBaselines[0], 0.001f)
    }

    @Test
    fun peakNearTheTopPlacesItsLabelBelowTheDot() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(100f)
        val ys = floatArrayOf(20f)
        val widths = floatArrayOf(100f)
        place(layout, 640f, 400f, 1f, 10f, 3f, 16f, xs, ys, widths)
        assertTrue(layout.labelPlaced[0])
        assertEquals(20f + 2.5f + 1.5f + 10f, layout.labelBaselines[0], 0.001f)
        assertTrue(layout.labelBaselines[0] - 10f >= 16f)
    }

    @Test
    fun labelsAvoidAxisLabelsFloatingButtonsAndTheTopInset() {
        val layout = PeakLabelLayout()
        val obstacle = Rect(580f, 12f, 628f, 108f) // 48 dp range button at 2x
        layout.addObstacle(obstacle.left, obstacle.top, obstacle.right, obstacle.bottom)
        val xs = floatArrayOf(80f, 200f, 540f)
        val ys = floatArrayOf(92f, 118f, 96f)
        val widths = floatArrayOf(300f, 300f, 300f)
        val ascent = 37f
        val descent = 10f
        val topInset = 38f
        place(layout, 640f, 320f, 2f, ascent, descent, topInset, xs, ys, widths)
        assertEquals(3, layout.placedCount)
        val rects = placedRects(layout, widths, ascent, descent)
        assertNoOverlap(rects, listOf(obstacle))
        for (rect in rects) {
            assertTrue(rect.left >= 4f - 0.001f)
            assertTrue(rect.right <= 640f - 4f + 0.001f)
            assertTrue(rect.top >= topInset - 0.001f)
            assertTrue(rect.bottom <= 320f - 4f + 0.001f)
        }
    }

    @Test
    fun sixPeaksOnANarrowPlotAtTwoHundredPercentFontNeverOverlap() {
        val layout = PeakLabelLayout()
        val obstacles = listOf(
            Rect(580f, 12f, 628f, 108f),   // range/zoom button (top-end)
            Rect(580f, 212f, 628f, 308f),  // band power / stats corner (bottom-end)
            Rect(12f, 212f, 60f, 308f),    // trigger preview (bottom-start)
        )
        for (o in obstacles) layout.addObstacle(o.left, o.top, o.right, o.bottom)
        val xs = floatArrayOf(70f, 180f, 300f, 420f, 520f, 560f)
        val ys = floatArrayOf(70f, 110f, 150f, 190f, 230f, 280f)
        val widths = floatArrayOf(360f, 340f, 380f, 350f, 370f, 360f)
        val ascent = 37.1f
        val descent = 9.8f
        val topInset = 37.8f
        place(layout, 640f, 320f, 2f, ascent, descent, topInset, xs, ys, widths)
        assertTrue("expected most labels to fit, placed=${layout.placedCount}", layout.placedCount >= 3)
        val rects = placedRects(layout, widths, ascent, descent)
        assertNoOverlap(rects, obstacles)
        for (rect in rects) {
            assertTrue(rect.left >= 4f - 0.001f)
            assertTrue(rect.right <= 640f - 4f + 0.001f)
            assertTrue(rect.top >= topInset - 0.001f)
            assertTrue(rect.bottom <= 320f - 4f + 0.001f)
        }
    }

    @Test
    fun labelsAreSkippedWhenThePlotHasNoVerticalRoom() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(100f)
        val ys = floatArrayOf(20f)
        val widths = floatArrayOf(100f)
        place(layout, 640f, 30f, 1f, 10f, 3f, 16f, xs, ys, widths)
        assertEquals(0, layout.placedCount)
        assertFalse(layout.labelPlaced[0])
    }

    @Test
    fun oversizedLabelsAreSkippedWithoutBlockingOthers() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(50f, 50f)
        val ys = floatArrayOf(200f, 200f)
        val widths = floatArrayOf(999f, 100f)
        place(layout, 200f, 400f, 1f, 10f, 3f, 10f, xs, ys, widths)
        assertEquals(1, layout.placedCount)
        assertFalse(layout.labelPlaced[0])
        assertTrue(layout.labelPlaced[1])
    }

    @Test
    fun nonFinitePeaksAreSkippedAndDoNotBlockOthers() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(Float.NaN, 200f, 300f)
        val ys = floatArrayOf(100f, Float.NaN, 200f)
        val widths = floatArrayOf(100f, 100f, 100f)
        place(layout, 640f, 400f, 1f, 10f, 3f, 16f, xs, ys, widths)
        assertEquals(1, layout.placedCount)
        assertFalse(layout.labelPlaced[0])
        assertFalse(layout.labelPlaced[1])
        assertTrue(layout.labelPlaced[2])
    }

    @Test
    fun invalidViewGeometryPlacesNothing() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(100f)
        val ys = floatArrayOf(100f)
        val widths = floatArrayOf(50f)
        place(layout, Float.NaN, 400f, 1f, 10f, 3f, 10f, xs, ys, widths)
        assertEquals(0, layout.placedCount)
        place(layout, 0f, 400f, 1f, 10f, 3f, 10f, xs, ys, widths)
        assertEquals(0, layout.placedCount)
        place(layout, 640f, 400f, 1f, Float.NaN, 3f, 10f, xs, ys, widths)
        assertEquals(0, layout.placedCount)
    }

    @Test
    fun resultsAreDeterministicAndResetBetweenCalls() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(100f, 200f, 300f)
        val ys = floatArrayOf(150f, 160f, 170f)
        val widths = floatArrayOf(150f, 150f, 150f)
        place(layout, 640f, 400f, 1f, 10f, 3f, 16f, xs, ys, widths)
        val firstLefts = layout.labelLefts.copyOf()
        val firstBaselines = layout.labelBaselines.copyOf()
        val firstPlaced = layout.labelPlaced.copyOf()
        place(layout, 640f, 400f, 1f, 10f, 3f, 16f, xs, ys, widths)
        for (i in xs.indices) {
            assertEquals(firstLefts[i], layout.labelLefts[i], 0f)
            assertEquals(firstBaselines[i], layout.labelBaselines[i], 0f)
            assertEquals(firstPlaced[i], layout.labelPlaced[i])
        }
        place(layout, 640f, 400f, 1f, 10f, 3f, 16f, floatArrayOf(100f), floatArrayOf(150f), floatArrayOf(150f))
        assertEquals(1, layout.placedCount)
        assertFalse(layout.labelPlaced[1])
        assertFalse(layout.labelPlaced[2])
    }

    @Test
    fun addObstaclesCopiesOnlyTheRequestedCountAndClearEmptiesThem() {
        val layout = PeakLabelLayout()
        layout.addObstacles(
            floatArrayOf(0f, 100f, 200f),
            floatArrayOf(0f, 100f, 200f),
            floatArrayOf(50f, 150f, 250f),
            floatArrayOf(50f, 150f, 250f),
            2,
        )
        assertEquals(2, layout.obstacleCount)
        // A peak label inside the third (unused) rectangle is still placed.
        val xs = floatArrayOf(200f)
        val ys = floatArrayOf(200f)
        val widths = floatArrayOf(40f)
        place(layout, 640f, 400f, 1f, 10f, 3f, 10f, xs, ys, widths)
        assertTrue(layout.labelPlaced[0])
        layout.clearObstacles()
        assertEquals(0, layout.obstacleCount)
    }

    @Test
    fun labelLimitKeepsOnlyTheStrongestLabelsOnNarrowPlots() {
        // 420 dp freeform window: the spectrum view is about 340 dp wide.
        assertEquals(3, PeakLabelLayout.labelLimit(plotWidthPx = 745f, density = 2.2f, requested = 6))
        // 320 dp phone portrait: two labels.
        assertEquals(2, PeakLabelLayout.labelLimit(plotWidthPx = 640f, density = 2f, requested = 6))
        // Wide plots keep every requested label.
        assertEquals(6, PeakLabelLayout.labelLimit(plotWidthPx = 1422f, density = 2f, requested = 6))
        assertEquals(4, PeakLabelLayout.labelLimit(plotWidthPx = 1000f, density = 2.25f, requested = 6))
        assertEquals(0, PeakLabelLayout.labelLimit(plotWidthPx = 745f, density = 2.2f, requested = 0))
        assertEquals(1, PeakLabelLayout.labelLimit(plotWidthPx = 745f, density = 2.2f, requested = 1))
        assertEquals(2, PeakLabelLayout.labelLimit(plotWidthPx = Float.NaN, density = 2f, requested = 6))
    }

    @Test
    fun peaksBeyondTheLabelLimitKeepTheirDotButNoLabel() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(80f, 200f, 320f, 440f, 560f)
        val ys = floatArrayOf(100f, 120f, 140f, 160f, 180f)
        val widths = floatArrayOf(100f, 100f, 100f, 100f, 100f)
        layout.place(
            width = 640f,
            height = 400f,
            density = 1f,
            textAscent = 10f,
            textDescent = 3f,
            topInset = 16f,
            peakXs = xs,
            peakYs = ys,
            peakWidths = widths,
            peakCount = xs.size,
            labelLimit = 2,
        )
        assertEquals(2, layout.placedCount)
        assertTrue(layout.labelPlaced[0])
        assertTrue(layout.labelPlaced[1])
        assertFalse(layout.labelPlaced[2])
        assertFalse(layout.labelPlaced[3])
        assertFalse(layout.labelPlaced[4])
        assertEquals(5, layout.labelPlaced.size)
    }

    @Test
    fun leaderIsOnlyNeededWhenTheLabelLeavesTheAdjacentRow() {
        val layout = PeakLabelLayout()
        val xs = floatArrayOf(300f)
        val ys = floatArrayOf(200f)
        val widths = floatArrayOf(120f)
        place(layout, 640f, 400f, 2f, 20f, 6f, 32f, xs, ys, widths)
        assertTrue(layout.labelPlaced[0])
        val baseline = layout.labelBaselines[0]
        val top = baseline - 20f
        val bottom = baseline + 6f
        // 2.5 dp dot radius and 1.5 dp label gap at density 2.
        assertFalse(PeakLabelLayout.needsLeader(200f, top, bottom, dotRadius = 5f, labelGap = 3f))
        // The row above the preferred one is far enough to need a leader.
        assertTrue(PeakLabelLayout.needsLeader(200f, top - 20f, bottom - 20f, dotRadius = 5f, labelGap = 3f))
        assertFalse(PeakLabelLayout.needsLeader(Float.NaN, top, bottom, dotRadius = 5f, labelGap = 3f))
    }

    @Test
    fun leaderAnchorClampsToTheLabelBox() {
        assertEquals(100f, PeakLabelLayout.leaderAnchorX(dotX = 10f, labelLeft = 100f, labelRight = 200f), 0f)
        assertEquals(150f, PeakLabelLayout.leaderAnchorX(dotX = 150f, labelLeft = 100f, labelRight = 200f), 0f)
        assertEquals(200f, PeakLabelLayout.leaderAnchorX(dotX = 300f, labelLeft = 100f, labelRight = 200f), 0f)
        assertEquals(60f, PeakLabelLayout.leaderAnchorY(dotY = 10f, labelTop = 60f, labelBottom = 90f), 0f)
        assertEquals(75f, PeakLabelLayout.leaderAnchorY(dotY = 75f, labelTop = 60f, labelBottom = 90f), 0f)
        assertEquals(90f, PeakLabelLayout.leaderAnchorY(dotY = 200f, labelTop = 60f, labelBottom = 90f), 0f)
    }

    @Test
    fun peakDotObstaclesKeepALabelOffANeighbouringMarker() {
        val layout = PeakLabelLayout()
        // A neighbouring marker sitting next to the second peak's preferred row.
        val dot = Rect(140f, 180f, 150f, 190f)
        layout.addObstacle(dot.left, dot.top, dot.right, dot.bottom)
        val xs = floatArrayOf(145f, 300f)
        val ys = floatArrayOf(185f, 200f)
        val widths = floatArrayOf(100f, 100f)
        place(layout, 640f, 400f, 2f, 20f, 6f, 32f, xs, ys, widths)
        assertEquals(2, layout.placedCount)
        val rects = placedRects(layout, widths, 20f, 6f)
        assertNoOverlap(rects, listOf(dot))
    }
}
