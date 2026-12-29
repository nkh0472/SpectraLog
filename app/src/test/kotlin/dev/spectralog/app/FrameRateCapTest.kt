package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRateCapTest {
    @Test
    fun unlimitedIsTheDefaultAndLivesAtTheRightEnd() {
        assertEquals(FrameRateCap.PROGRESS_MAX, FrameRateCap.progressForStored(0, 120))
        assertEquals(0, FrameRateCap.capForProgress(FrameRateCap.PROGRESS_MAX, 120))
        assertEquals(0, FrameRateCap.capForProgress(FrameRateCap.LIMITED_MAX_PROGRESS + 1, 120))
        assertEquals(0L, FrameRateCap.minIntervalNanos(0))
    }

    @Test
    fun firstThreeQuartersMapLinearlyFromFifteenToDeviceMax() {
        for (max in intArrayOf(60, 90, 120, 144)) {
            assertEquals(FrameRateCap.MIN_FPS, FrameRateCap.capForProgress(0, max))
            assertEquals(max, FrameRateCap.capForProgress(FrameRateCap.LIMITED_MAX_PROGRESS, max))
            var previous = FrameRateCap.MIN_FPS - 1
            for (progress in 0..FrameRateCap.LIMITED_MAX_PROGRESS) {
                val fps = FrameRateCap.capForProgress(progress, max)
                assertTrue(fps in FrameRateCap.MIN_FPS..max)
                assertTrue("fps must not decrease", fps >= previous)
                previous = fps
            }
        }
        assertEquals(45, FrameRateCap.capForProgress(50, 60))
    }

    @Test
    fun storedCapsRoundTripWithinTheLimitedRange() {
        for (max in intArrayOf(60, 120)) {
            for (fps in intArrayOf(15, 24, 30, 48, 60, max)) {
                val progress = FrameRateCap.progressForFps(fps, max)
                assertTrue(progress in 0..FrameRateCap.LIMITED_MAX_PROGRESS)
                val stored = FrameRateCap.capForProgress(progress, max)
                assertEquals(
                    progress,
                    FrameRateCap.progressForStored(stored, max),
                )
            }
        }
    }

    @Test
    fun deviceMaxFallsBackToSixtyAndKeepsTheHighestMode() {
        assertEquals(60, FrameRateCap.deviceMaxFps(null))
        assertEquals(60, FrameRateCap.deviceMaxFps(0f, listOf(0f, -1f, Float.NaN)))
        assertEquals(60, FrameRateCap.deviceMaxFps(59.94f))
        assertEquals(120, FrameRateCap.deviceMaxFps(60f, listOf(60f, 90f, 120f)))
        assertEquals(15, FrameRateCap.deviceMaxFps(8f))
        assertEquals(15, FrameRateCap.capForProgress(0, 8))
        assertEquals(15, FrameRateCap.capForProgress(FrameRateCap.LIMITED_MAX_PROGRESS, 8))
        assertEquals(0, FrameRateCap.capForProgress(FrameRateCap.PROGRESS_MAX, 8))
    }

    @Test
    fun throttleIntervalMatchesTheCap() {
        assertEquals(16_666_666L, FrameRateCap.minIntervalNanos(60))
        assertEquals(20_000_000L, FrameRateCap.minIntervalNanos(50))
        assertTrue(FrameRateCap.minIntervalNanos(30) > FrameRateCap.minIntervalNanos(60))
    }
}
