package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.ScopeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityStepsTest {
    private val logMap = DisplayMap(logScale = true, minHz = 20f, maxHz = 24000f)
    private val linearMap = DisplayMap(logScale = false, minHz = 0f, maxHz = 1000f)

    @Test
    fun rangeSelectionActionFollowsSelectionState() {
        assertEquals(RangeSelectionAction.SELECT, AccessibilitySteps.rangeSelectionAction(false, false))
        assertEquals(RangeSelectionAction.ZOOM, AccessibilitySteps.rangeSelectionAction(false, true))
        assertEquals(RangeSelectionAction.CANCEL, AccessibilitySteps.rangeSelectionAction(true, false))
        assertEquals(RangeSelectionAction.ZOOM, AccessibilitySteps.rangeSelectionAction(true, true))
    }

    @Test
    fun stepFrequencyMovesAndClampsOnLogAndLinearMaps() {
        val up = AccessibilitySteps.stepFrequency(1000f, logMap, 1)
        assertTrue("expected upward move, got $up", up > 1000f)
        val down = AccessibilitySteps.stepFrequency(1000f, logMap, -1)
        assertTrue("expected downward move, got $down", down < 1000f)

        assertEquals(logMap.maxHz, AccessibilitySteps.stepFrequency(logMap.maxHz, logMap, 1), 0.01f)
        assertEquals(logMap.minHz, AccessibilitySteps.stepFrequency(logMap.minHz, logMap, -1), 0.01f)
        // An unknown frequency starts at the low edge, then takes the step.
        assertEquals(logMap.minHz, AccessibilitySteps.stepFrequency(Float.NaN, logMap, 0), 0.01f)
        assertTrue(AccessibilitySteps.stepFrequency(Float.NaN, logMap, 1) > logMap.minHz)
        assertEquals(500f, AccessibilitySteps.stepFrequency(500f, logMap, 0), 0.01f)

        assertEquals(1000f, AccessibilitySteps.stepFrequency(980f, linearMap, 1), 0.01f)
        assertEquals(0f, AccessibilitySteps.stepFrequency(0f, linearMap, -1), 0.01f)
    }

    @Test
    fun zoomFrequencyNarrowsAroundAnchorAndZoomsBackOut() {
        val anchor = 2000f
        val zoomedIn = AccessibilitySteps.zoomFrequency(logMap, 24000f, anchor, zoomIn = true)
        assertTrue(zoomedIn.minHz > logMap.minHz)
        assertTrue(zoomedIn.maxHz < logMap.maxHz)
        assertTrue(anchor in zoomedIn.minHz..zoomedIn.maxHz)
        assertEquals(logMap.topDb, zoomedIn.topDb, 0.001f)
        assertEquals(logMap.bottomDb, zoomedIn.bottomDb, 0.001f)

        val zoomedOut = AccessibilitySteps.zoomFrequency(zoomedIn, 24000f, anchor, zoomIn = false)
        assertEquals(logMap.minHz, zoomedOut.minHz, logMap.minHz * 0.01f)
        assertEquals(logMap.maxHz, zoomedOut.maxHz, logMap.maxHz * 0.01f)
    }

    @Test
    fun repeatedZoomInNeverWidensTheView() {
        var map = logMap
        repeat(12) {
            val next = AccessibilitySteps.zoomFrequency(map, 24000f, 1000f, zoomIn = true)
            assertTrue(next.minHz >= map.minHz)
            assertTrue(next.maxHz <= map.maxHz)
            assertTrue(next.minHz < next.maxHz)
            map = next
        }
    }

    @Test
    fun defaultSelectionContainsAnchorAndStaysInsideTheMap() {
        val (low, high) = AccessibilitySteps.defaultSelection(1000f, logMap)
        assertTrue(low <= 1000f && 1000f <= high)
        assertTrue(low >= logMap.minHz && high <= logMap.maxHz)
        assertTrue(high - low >= 1f)

        val (nanLow, nanHigh) = AccessibilitySteps.defaultSelection(Float.NaN, logMap)
        assertTrue(nanLow < nanHigh)
        assertTrue(nanLow >= logMap.minHz && nanHigh <= logMap.maxHz)

        val narrow = DisplayMap(logScale = true, minHz = 100f, maxHz = 100.5f)
        val (fallbackLow, fallbackHigh) = AccessibilitySteps.defaultSelection(100.2f, narrow)
        assertEquals(narrow.minHz, fallbackLow, 0.01f)
        assertEquals(narrow.maxHz, fallbackHigh, 0.01f)
    }

    @Test
    fun cursorFractionStepsClampAtEdges() {
        assertEquals(0.3f, AccessibilitySteps.stepCursorFraction(0.25f, 0.05f), 0.0001f)
        assertEquals(0f, AccessibilitySteps.stepCursorFraction(0.01f, -0.05f), 0.0001f)
        assertEquals(1f, AccessibilitySteps.stepCursorFraction(0.98f, 0.05f), 0.0001f)
        assertEquals(0f, AccessibilitySteps.stepCursorFraction(Float.NaN, 0f), 0.0001f)
        assertEquals(0.05f, AccessibilitySteps.stepCursorFraction(Float.NaN, 0.05f), 0.0001f)
    }

    @Test
    fun timeSpanStepsDoubleAndHalveWithinLimits() {
        assertEquals(20, AccessibilitySteps.stepTimeSpanSeconds(10, longer = true))
        assertEquals(5, AccessibilitySteps.stepTimeSpanSeconds(10, longer = false))
        assertEquals(3600, AccessibilitySteps.stepTimeSpanSeconds(3600, longer = true))
        assertEquals(1800, AccessibilitySteps.stepTimeSpanSeconds(3600, longer = false))
        assertEquals(5, AccessibilitySteps.stepTimeSpanSeconds(5, longer = false))
        assertEquals(5, AccessibilitySteps.stepTimeSpanSeconds(1, longer = false))
        assertEquals(3600, AccessibilitySteps.stepTimeSpanSeconds(9999, longer = true))
    }

    @Test
    fun waterfallShareStaysWithinTwentyToSeventyPercent() {
        assertEquals(0.55f, AccessibilitySteps.nudgeWaterfallShare(0.5f, 0.05f), 0.0001f)
        assertEquals(0.7f, AccessibilitySteps.nudgeWaterfallShare(0.68f, 0.05f), 0.0001f)
        assertEquals(0.2f, AccessibilitySteps.nudgeWaterfallShare(0.21f, -0.05f), 0.0001f)
        assertEquals(0.5f, AccessibilitySteps.nudgeWaterfallShare(Float.NaN, 0f), 0.0001f)
        assertEquals(50, AccessibilitySteps.waterfallPercent(0.5f))
        assertEquals(70, AccessibilitySteps.waterfallPercent(0.7f))
        assertEquals(20, AccessibilitySteps.waterfallPercent(0.1f))
        assertEquals(50, AccessibilitySteps.waterfallPercent(Float.NaN))
    }

    @Test
    fun defaultScopeTimeBaseIsAnAvailableOptionNearTwoMilliseconds() {
        for (rate in intArrayOf(8000, 44100, 48000, 96000, 192000)) {
            val available = ScopeMath.availableTimePerDivisionMs(rate)
            val chosen = AccessibilitySteps.defaultScopeTimePerDivisionMs(rate)
            assertTrue("rate $rate chose $chosen", available.any { it == chosen })
            val nearest = available.minOf { kotlin.math.abs(it - 2f) }
            assertEquals(nearest, kotlin.math.abs(chosen - 2f), 0.0001f)
        }
    }

    @Test
    fun frequencyAndLevelFormattingShareSpokenUnits() {
        assertEquals("—", AccessibilitySteps.formatFrequency(Float.NaN))
        assertEquals("—", AccessibilitySteps.formatFrequency(0f))
        assertEquals("—", AccessibilitySteps.formatFrequency(Float.POSITIVE_INFINITY))
        assertEquals("500 Hz", AccessibilitySteps.formatFrequency(500f))
        assertEquals("1.0 kHz", AccessibilitySteps.formatFrequency(1000f))
        assertEquals("2.5 kHz", AccessibilitySteps.formatFrequency(2500f))
        assertEquals("—", AccessibilitySteps.formatLevel(Float.NaN))
        assertEquals("-40 dB", AccessibilitySteps.formatLevel(-40f))
    }
}
