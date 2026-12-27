package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterfallCursorGeometryTest {
    @Test
    fun flankingLinesAreSymmetricAndLeaveTheCenterClear() {
        val (left, right) = WaterfallCursorGeometry.flankingXs(centerX = 100f, width = 400f, halfGapPx = 12f)
        assertEquals(88f, left, 0f)
        assertEquals(112f, right, 0f)
        assertTrue(left < 100f && right > 100f)
        assertNotEquals(100f, left)
        assertNotEquals(100f, right)
    }

    @Test
    fun leftEdgeClampsLinesInsideTheView() {
        val (left, right) = WaterfallCursorGeometry.flankingXs(centerX = 2f, width = 400f, halfGapPx = 12f)
        assertEquals(0f, left, 0f)
        assertEquals(14f, right, 0f)
        assertTrue(left in 0f..400f && right in 0f..400f)
        assertTrue(left < right)
    }

    @Test
    fun rightEdgeClampsLinesInsideTheView() {
        val (left, right) = WaterfallCursorGeometry.flankingXs(centerX = 398f, width = 400f, halfGapPx = 12f)
        assertEquals(386f, left, 0f)
        assertEquals(400f, right, 0f)
        assertTrue(left in 0f..400f && right in 0f..400f)
        assertTrue(left < right)
    }

    @Test
    fun selectionAtTheExactEdgesStillYieldsTwoVisibleLines() {
        val atLeft = WaterfallCursorGeometry.flankingXs(centerX = 0f, width = 400f, halfGapPx = 12f)
        assertEquals(0f, atLeft.first, 0f)
        assertEquals(12f, atLeft.second, 0f)
        val atRight = WaterfallCursorGeometry.flankingXs(centerX = 400f, width = 400f, halfGapPx = 12f)
        assertEquals(388f, atRight.first, 0f)
        assertEquals(400f, atRight.second, 0f)
    }

    @Test
    fun narrowViewStillKeepsBothLinesWithinBounds() {
        val (left, right) = WaterfallCursorGeometry.flankingXs(centerX = 5f, width = 10f, halfGapPx = 12f)
        assertEquals(0f, left, 0f)
        assertEquals(10f, right, 0f)
    }

    @Test
    fun nonPositiveWidthDoesNotProduceOutOfBoundsValues() {
        assertEquals(0f to 0f, WaterfallCursorGeometry.flankingXs(centerX = 50f, width = 0f, halfGapPx = 12f))
        assertEquals(0f to 0f, WaterfallCursorGeometry.flankingXs(centerX = 50f, width = -10f, halfGapPx = 12f))
        assertEquals(0f to 0f, WaterfallCursorGeometry.flankingXs(centerX = 50f, width = Float.NaN, halfGapPx = 12f))
    }

    @Test
    fun nonFiniteInputsFallBackToFiniteInBoundsPositions() {
        val (left, right) = WaterfallCursorGeometry.flankingXs(centerX = Float.NaN, width = 300f, halfGapPx = 12f)
        assertEquals(138f, left, 0f)
        assertEquals(162f, right, 0f)
        val withBadGap = WaterfallCursorGeometry.flankingXs(centerX = 100f, width = 300f, halfGapPx = Float.NaN)
        assertEquals(100f, withBadGap.first, 0f)
        assertEquals(100f, withBadGap.second, 0f)
        val negativeGap = WaterfallCursorGeometry.flankingXs(centerX = 100f, width = 300f, halfGapPx = -12f)
        assertTrue(negativeGap.first.isFinite() && negativeGap.second.isFinite())
        assertTrue(negativeGap.first in 0f..300f && negativeGap.second in 0f..300f)
    }

    @Test
    fun arrayVariantMatchesPairVariantForEveryInput() {
        val result = FloatArray(2)
        val centers = floatArrayOf(-10f, 0f, 2f, 100f, 250f, 398f, 400f, 420f, Float.NaN)
        val widths = floatArrayOf(0f, -1f, 10f, 400f, Float.NaN)
        val gaps = floatArrayOf(-5f, 0f, 12f, Float.NaN)
        for (center in centers) {
            for (width in widths) {
                for (gap in gaps) {
                    val expected = WaterfallCursorGeometry.flankingXs(center, width, gap)
                    WaterfallCursorGeometry.flankingXs(center, width, gap, result)
                    assertEquals(expected.first, result[0], 0f)
                    assertEquals(expected.second, result[1], 0f)
                }
            }
        }
    }
}
