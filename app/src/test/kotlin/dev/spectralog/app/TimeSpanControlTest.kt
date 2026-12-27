package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeSpanControlTest {
    @Test
    fun clampSecondsKeepsTheSupportedRange() {
        assertEquals(5, TimeSpanControl.clampSeconds(0))
        assertEquals(5, TimeSpanControl.clampSeconds(5))
        assertEquals(30, TimeSpanControl.clampSeconds(30))
        assertEquals(3600, TimeSpanControl.clampSeconds(3600))
        assertEquals(3600, TimeSpanControl.clampSeconds(99999))
    }

    @Test
    fun sliderEndpointsMatchTheSupportedRange() {
        assertEquals(0, TimeSpanControl.secondsToProgress(5))
        assertEquals(TimeSpanControl.SLIDER_STEPS, TimeSpanControl.secondsToProgress(3600))
        assertEquals(5, TimeSpanControl.progressToSeconds(0))
        assertEquals(3600, TimeSpanControl.progressToSeconds(TimeSpanControl.SLIDER_STEPS))
        // Out-of-range input cannot escape the range.
        assertEquals(0, TimeSpanControl.secondsToProgress(-10))
        assertEquals(TimeSpanControl.SLIDER_STEPS, TimeSpanControl.secondsToProgress(99999))
        assertEquals(5, TimeSpanControl.progressToSeconds(-10))
        assertEquals(3600, TimeSpanControl.progressToSeconds(99999))
    }

    @Test
    fun mappingIsLogarithmicAndMonotonic() {
        var previous = -1
        for (seconds in listOf(5, 10, 30, 60, 120, 300, 600, 1800, 3600)) {
            val progress = TimeSpanControl.secondsToProgress(seconds)
            assertTrue("progress must grow for $seconds s", progress > previous)
            previous = progress
        }
        // The geometric middle of 5..3600 is about 134 s, not the arithmetic 1802 s.
        assertEquals(134, TimeSpanControl.progressToSeconds(TimeSpanControl.SLIDER_STEPS / 2))
    }

    @Test
    fun sharedValuesRoundTripThroughTheSlider() {
        for (seconds in listOf(5, 10, 30, 60, 120, 300, 600, 1800, 3600)) {
            val progress = TimeSpanControl.secondsToProgress(seconds)
            // Progress is an integer 0..1000, so the round trip is approximate at long spans.
            val roundTrip = TimeSpanControl.progressToSeconds(progress)
            assertTrue(
                "expected $seconds s but got $roundTrip s (progress $progress)",
                kotlin.math.abs(roundTrip - seconds) <= maxOf(1, seconds / 100),
            )
        }
    }

    @Test
    fun progressAlwaysMapsToTheSameRoundedSeconds() {
        for (progress in 0..TimeSpanControl.SLIDER_STEPS step 7) {
            val seconds = TimeSpanControl.progressToSeconds(progress)
            assertTrue(seconds in TimeSpanControl.MIN_SECONDS..TimeSpanControl.MAX_SECONDS)
            assertEquals(seconds, TimeSpanControl.progressToSeconds(progress))
        }
    }
}
