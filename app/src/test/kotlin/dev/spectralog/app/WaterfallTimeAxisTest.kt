package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the waterfall time-axis tick layout and palette lookup. */
class WaterfallTimeAxisTest {
    @Test
    fun ticksCoverTheWholeSpanFromNowToTheBottomEdge() {
        val ticks = WaterfallTimeAxis.tickSeconds(30f)
        assertEquals(0f, ticks.first(), 0f)
        assertEquals(30f, ticks.last(), 0f)
        // 30 s span -> 10 s spacing -> 0, 10, 20, 30.
        assertEquals(listOf(0f, 10f, 20f, 30f), ticks.toList())
    }

    @Test
    fun longSpansPickLargerNiceStepsAndKeepTickCountBounded() {
        for (span in floatArrayOf(5f, 15f, 60f, 300f, 3600f)) {
            val ticks = WaterfallTimeAxis.tickSeconds(span)
            assertTrue("span=$span", ticks.size in 2..6)
            assertEquals(span, ticks.last(), 0f)
            assertTrue("span=$span", ticks.first() == 0f)
        }
        assertEquals(900f, WaterfallTimeAxis.stepSeconds(3600f), 0f)
        assertTrue(WaterfallTimeAxis.tickSeconds(0f).isEmpty())
    }

    @Test
    fun paletteIndexMatchesTheWaterfallDbMapping() {
        assertEquals(0, Palettes.waterfallColorIndex(-120f, topDb = 0f, bottomDb = -120f))
        assertEquals(255, Palettes.waterfallColorIndex(0f, topDb = 0f, bottomDb = -120f))
        assertEquals(0, Palettes.waterfallColorIndex(-200f, topDb = 0f, bottomDb = -120f))
        assertEquals(255, Palettes.waterfallColorIndex(20f, topDb = 0f, bottomDb = -120f))
        assertTrue(Palettes.waterfallColorIndex(-60f, 0f, -120f) in 126..129)
    }
}
