package dev.spectralog.app

import dev.spectralog.core.acoustics.RoomMode
import dev.spectralog.core.acoustics.RoomModeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the non-blocking weak-excitation hint logic. */
class RoomExcitationHintTest {

    @Test
    fun hintIsFalseWithoutUsableMeasurement() {
        assertFalse(RoomExcitationHint.shouldHint(null))
        assertFalse(
            RoomExcitationHint.shouldHint(
                result(FloatArray(0), modes = emptyList(), segments = 0),
            ),
        )
        assertFalse(
            RoomExcitationHint.shouldHint(
                result(FloatArray(0), modes = emptyList(), segments = 5),
            ),
        )
        assertFalse(
            RoomExcitationHint.shouldHint(
                RoomModeResult(emptyList(), Float.NaN, 5, 0f, FloatArray(10)),
            ),
        )
    }

    @Test
    fun hintIsTrueForFewModesWithWeakLowBand() {
        val binWidth = 2f
        val spectrum = FloatArray(160) { i -> if (i * binWidth < 120f) -70f else -35f }
        val result = RoomModeResult(emptyList(), -70f, 8, binWidth, spectrum)
        assertTrue(RoomExcitationHint.lowBandWeakerThanUpperBand(result))
        assertTrue(RoomExcitationHint.shouldHint(result))
        // A single detected mode is still "few modes"; two or more suppresses the hint.
        val oneMode = RoomModeResult(
            listOf(RoomMode(50f, -50f, 8f, 6f, false)),
            -70f,
            8,
            binWidth,
            spectrum,
        )
        assertTrue(RoomExcitationHint.shouldHint(oneMode))
        val twoModes = RoomModeResult(
            listOf(RoomMode(50f, -50f, 8f, 6f, false), RoomMode(90f, -52f, 8f, 6f, false)),
            -70f,
            8,
            binWidth,
            spectrum,
        )
        assertFalse(RoomExcitationHint.shouldHint(twoModes))
    }

    @Test
    fun hintIsFalseWhenLowBandIsStrong() {
        val binWidth = 2f
        val flat = FloatArray(160) { -40f }
        val flatResult = RoomModeResult(emptyList(), -40f, 8, binWidth, flat)
        assertFalse(RoomExcitationHint.lowBandWeakerThanUpperBand(flatResult))
        assertFalse(RoomExcitationHint.shouldHint(flatResult))
        // Pink-noise style: low band at least as strong as the upper band.
        val pink = FloatArray(160) { i -> if (i * binWidth < 120f) -30f else -45f }
        val pinkResult = RoomModeResult(emptyList(), -45f, 8, binWidth, pink)
        assertFalse(RoomExcitationHint.shouldHint(pinkResult))
    }

    @Test
    fun hintIgnoresNonFiniteBinsAndRequiresBothBands() {
        val binWidth = 2f
        val lowBandOnly = FloatArray(60) { -70f }
        val lowOnly = RoomModeResult(emptyList(), -70f, 4, binWidth, lowBandOnly)
        assertFalse(RoomExcitationHint.lowBandWeakerThanUpperBand(lowOnly))
        val allNaN = RoomModeResult(emptyList(), Float.NaN, 4, binWidth, FloatArray(160) { Float.NaN })
        assertFalse(RoomExcitationHint.shouldHint(allNaN))
        assertNull(RoomExcitationHint.bandMedianDb(FloatArray(0), 2f, 20f, 120f))
        val odd = floatArrayOf(-30f, -50f, -40f)
        assertEquals(-40f, RoomExcitationHint.bandMedianDb(odd, 2f, 0f, 10f)!!, 0.001f)
        val even = floatArrayOf(-30f, -50f, -40f, -60f)
        assertEquals(-45f, RoomExcitationHint.bandMedianDb(even, 2f, 0f, 10f)!!, 0.001f)
        assertNotNull(RoomExcitationHint.bandMedianDb(FloatArray(80) { -40f }, 2f, 20f, 120f))
    }

    private fun result(
        spectrum: FloatArray,
        modes: List<RoomMode>,
        segments: Int,
    ): RoomModeResult = RoomModeResult(modes, -70f, segments, 2f, spectrum)
}
