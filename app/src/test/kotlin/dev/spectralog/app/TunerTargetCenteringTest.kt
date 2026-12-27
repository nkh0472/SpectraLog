package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TunerTargetCenteringTest {
    @Test
    fun sidePaddingIsHalfViewport() {
        assertEquals(540, TunerTargetCentering.sidePadding(1080))
        assertEquals(0, TunerTargetCentering.sidePadding(0))
        assertEquals(0, TunerTargetCentering.sidePadding(-10))
        assertEquals(500, TunerTargetCentering.sidePadding(1001))
    }

    @Test
    fun firstButtonCentersWithHalfViewportPadding() {
        val viewport = 1000
        val pad = TunerTargetCentering.sidePadding(viewport)
        val content = pad + 200 + 200 + 200 + 200 + 200 + pad
        // First button: [pad, pad + 200]; scroll = its center - viewport/2 = 100.
        assertEquals(
            100,
            TunerTargetCentering.scrollXFor(pad, pad + 200, viewport, content),
        )
    }

    @Test
    fun middleButtonCentersExactly() {
        val viewport = 1000
        val pad = 500
        val content = 3000
        // Button [1200, 1400] has center 1300, so scroll is 800.
        assertEquals(800, TunerTargetCentering.scrollXFor(1200, 1400, viewport, content))
    }

    @Test
    fun offsetIsClampedToScrollableRange() {
        assertEquals(0, TunerTargetCentering.scrollXFor(0, 100, 1000, 2000))
        assertEquals(1000, TunerTargetCentering.scrollXFor(1400, 1600, 1000, 2000))
        assertEquals(1000, TunerTargetCentering.scrollXFor(2900, 3000, 1000, 2000))
    }

    @Test
    fun nonScrollableContentReturnsZero() {
        assertEquals(0, TunerTargetCentering.scrollXFor(100, 300, 1000, 1000))
        assertEquals(0, TunerTargetCentering.scrollXFor(100, 300, 1000, 800))
        assertEquals(0, TunerTargetCentering.scrollXFor(100, 300, 0, 2000))
        assertEquals(0, TunerTargetCentering.scrollXFor(100, 300, -1, 2000))
    }

    @Test
    fun narrowViewportStillCentersLastButton() {
        val viewport = 320
        val pad = TunerTargetCentering.sidePadding(viewport)
        val content = pad + 150 * 5 + pad
        val lastLeft = pad + 150 * 4
        val scroll = TunerTargetCentering.scrollXFor(lastLeft, lastLeft + 150, viewport, content)
        // Last button center should land at viewport center, clamped at max scroll.
        val maxScroll = content - viewport
        val expected = ((lastLeft + lastLeft + 150) / 2 - viewport / 2).coerceIn(0, maxScroll)
        assertEquals(expected, scroll)
        assertEquals(675, scroll)
    }
}
