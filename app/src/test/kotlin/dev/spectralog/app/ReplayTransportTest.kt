package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Covers the pure speed/progress/time math behind the replay transport (#25). */
class ReplayTransportTest {
    @Test
    fun speedPresetsCycleThroughHalfOneOnePointFiveAndTwo() {
        assertEquals(1f, ReplaySpeeds.next(0.5f), 0f)
        assertEquals(1.5f, ReplaySpeeds.next(1f), 0f)
        assertEquals(2f, ReplaySpeeds.next(1.5f), 0f)
        assertEquals(0.5f, ReplaySpeeds.next(2f), 0f)
        // Near-preset values snap to the nearest preset before advancing.
        assertEquals(1f, ReplaySpeeds.next(0.6f), 0f)
        assertEquals(2f, ReplaySpeeds.next(1.4f), 0f)
    }

    @Test
    fun speedNormalizationClampsRangeAndRejectsNonFiniteValues() {
        assertEquals(0.5f, ReplaySpeeds.normalize(0.1f), 0f)
        assertEquals(2f, ReplaySpeeds.normalize(8f), 0f)
        assertEquals(1f, ReplaySpeeds.normalize(Float.NaN), 0f)
        assertEquals(1f, ReplaySpeeds.normalize(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1.5f, ReplaySpeeds.normalize(1.5f), 0f)
    }

    @Test
    fun speedLabelsUseShortMultiplier() {
        assertEquals("0.5×", ReplaySpeeds.label(0.5f))
        assertEquals("1×", ReplaySpeeds.label(1f))
        assertEquals("1.5×", ReplaySpeeds.label(1.5f))
        assertEquals("2×", ReplaySpeeds.label(2f))
        // Out-of-range values are labelled after normalization.
        assertEquals("2×", ReplaySpeeds.label(9f))
    }

    @Test
    fun progressReportsDurationPositionAndFraction() {
        val progress = ReplayProgress(positionFrames = 48_000L, totalFrames = 96_000L, sampleRate = 48_000)
        assertTrue(progress.hasDuration)
        assertEquals(2_000L, progress.totalMs)
        assertEquals(1_000L, progress.positionMs)
        assertEquals(0.5f, progress.fraction, 0.0001f)
    }

    @Test
    fun progressFractionClampsToSeekBarRange() {
        assertEquals(0f, ReplayProgress(positionFrames = -10L, totalFrames = 100L, sampleRate = 1000).fraction, 0f)
        assertEquals(1f, ReplayProgress(positionFrames = 500L, totalFrames = 100L, sampleRate = 1000).fraction, 0f)
    }

    @Test
    fun progressWithoutKnownDurationIsIndeterminate() {
        assertFalse(ReplayProgress.NONE.hasDuration)
        assertFalse(ReplayProgress(positionFrames = 100L, totalFrames = 0L, sampleRate = 48_000).hasDuration)
        assertFalse(ReplayProgress(positionFrames = 100L, totalFrames = 1000L, sampleRate = 0).hasDuration)
        assertEquals(0f, ReplayProgress(positionFrames = 100L, totalFrames = 0L, sampleRate = 48_000).fraction, 0f)
    }

    @Test
    fun frameAndMillisecondConversionsFloorAndClamp() {
        assertEquals(1000L, ReplayTime.framesToMs(48_000L, 48_000))
        assertEquals(20L, ReplayTime.framesToMs(1_000L, 48_000))
        assertEquals(0L, ReplayTime.framesToMs(-5L, 48_000))
        assertEquals(0L, ReplayTime.framesToMs(100L, 0))
        assertEquals(48_000L, ReplayTime.msToFrames(1_000L, 48_000))
        assertEquals(0L, ReplayTime.msToFrames(-5L, 48_000))
        assertEquals(0L, ReplayTime.msToFrames(100L, 0))
    }

    @Test
    fun timeFormattingHandlesMinutesAndHours() {
        assertEquals("0:00", ReplayTime.format(0L))
        assertEquals("0:05", ReplayTime.format(5_999L))
        assertEquals("1:05", ReplayTime.format(65_000L))
        assertEquals("59:59", ReplayTime.format(3_599_000L))
        assertEquals("1:00:00", ReplayTime.format(3_600_000L))
        assertEquals("1:02:03", ReplayTime.format(3_723_000L))
        assertEquals("0:00", ReplayTime.format(-20L))
        assertEquals("1:05 / 3:20", ReplayTime.formatPosition(65_000L, 200_000L))
    }

    @Test
    fun seekBarValuesMapToPositionsAndFractions() {
        assertEquals(0L, ReplayTime.permilleToMs(0, 200_000L))
        assertEquals(100_000L, ReplayTime.permilleToMs(500, 200_000L))
        assertEquals(200_000L, ReplayTime.permilleToMs(1000, 200_000L))
        // Out-of-range seek values are clamped, not extrapolated.
        assertEquals(200_000L, ReplayTime.permilleToMs(2500, 200_000L))
        assertEquals(0L, ReplayTime.permilleToMs(-10, 200_000L))
        assertEquals(0L, ReplayTime.permilleToMs(500, 0L))
        assertEquals(0, ReplayTime.fractionToPermille(Float.NaN))
        assertEquals(1000, ReplayTime.fractionToPermille(1.5f))
        assertEquals(500, ReplayTime.fractionToPermille(0.5f))
        assertEquals(0.5f, ReplayTime.permilleToFraction(500), 0.0001f)
        assertEquals(1f, ReplayTime.permilleToFraction(5000), 0f)
    }
}
