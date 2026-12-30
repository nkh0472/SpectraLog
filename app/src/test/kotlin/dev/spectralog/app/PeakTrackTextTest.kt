package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM coverage for the tracking readout formatting and the 2×–5× harmonic markers. */
class PeakTrackTextTest {
    @Test
    fun noteNamesFollowTheA4Reference() {
        assertEquals("A4", PeakTrackText.noteName(440f, 440f))
        assertEquals("A5", PeakTrackText.noteName(880f, 440f))
        assertEquals("C4", PeakTrackText.noteName(261.63f, 440f))
        assertEquals("A#4", PeakTrackText.noteName(466.16f, 440f))
        // Same frequency, lower reference: the note is one semitone higher.
        assertEquals("G#4", PeakTrackText.noteName(440f, 466.16f))
        // A slightly different reference still names the same note.
        assertEquals("A4", PeakTrackText.noteName(440f, 432f))
    }

    @Test
    fun invalidFrequenciesHaveNoNoteName() {
        assertNull(PeakTrackText.noteName(0f, 440f))
        assertNull(PeakTrackText.noteName(-100f, 440f))
        assertNull(PeakTrackText.noteName(Float.NaN, 440f))
        assertNull(PeakTrackText.noteName(Float.POSITIVE_INFINITY, 440f))
    }

    @Test
    fun rateIsSignedWithOneDecimalAndUnit() {
        assertEquals("+12.3 Hz/s", PeakTrackText.formatRate(12.34f))
        assertEquals("-5.1 Hz/s", PeakTrackText.formatRate(-5.06f))
        assertEquals("+0.0 Hz/s", PeakTrackText.formatRate(0f))
        assertEquals("—", PeakTrackText.formatRate(Float.NaN))
        assertEquals("—", PeakTrackText.formatRate(Float.POSITIVE_INFINITY))
    }

    @Test
    fun negativeZeroRateIsNormalizedToPositiveZero() {
        assertEquals("+0.0 Hz/s", PeakTrackText.formatRate(-0.0f))
        // Values that round to 0.0 must not print as "-0.0 Hz/s".
        assertEquals("+0.0 Hz/s", PeakTrackText.formatRate(-0.04f))
        assertEquals("+0.0 Hz/s", PeakTrackText.formatRate(-0.001f))
        assertFalse(PeakTrackText.formatRate(-0.04f).startsWith("-"))
        // A value that actually rounds away from zero keeps its sign.
        assertEquals("-0.1 Hz/s", PeakTrackText.formatRate(-0.06f))
    }

    @Test
    fun harmonicOrdersTwoToFiveAreClippedToTheVisibleRange() {
        assertEquals(listOf(2, 3, 4, 5), PeakTrackHarmonics.visibleOrders(440f, 20f, 24_000f))
        assertEquals(listOf(2, 3), PeakTrackHarmonics.visibleOrders(440f, 20f, 1_500f))
        assertEquals(listOf(2), PeakTrackHarmonics.visibleOrders(1_000f, 20f, 2_400f))
        assertEquals(listOf(3, 4), PeakTrackHarmonics.visibleOrders(1_000f, 2_500f, 4_000f))
        assertTrue(PeakTrackHarmonics.visibleOrders(1_000f, 20f, 1_000f).isEmpty())
        assertTrue(PeakTrackHarmonics.visibleOrders(1_000f, 2_000f, 1_000f).isEmpty())
        assertTrue(PeakTrackHarmonics.visibleOrders(0f, 20f, 24_000f).isEmpty())
        assertTrue(PeakTrackHarmonics.visibleOrders(Float.NaN, 20f, 24_000f).isEmpty())
    }

    @Test
    fun harmonicFrequenciesAreIntegerMultiples() {
        assertEquals(listOf(880f, 1_320f, 1_760f, 2_200f), PeakTrackHarmonics.frequencies(440f, 20f, 24_000f))
        assertEquals(listOf(1_760f, 2_200f), PeakTrackHarmonics.frequencies(440f, 1_700f, 24_000f))
        // Orders are exactly 2..5: never the fundamental (1×) and never the 6th harmonic.
        assertTrue(PeakTrackHarmonics.frequencies(440f, 0f, 24_000f).none { it == 440f || it == 2_640f })
    }
}
