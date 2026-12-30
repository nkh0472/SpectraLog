package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

class LoudnessReadoutTest {

    @Test
    fun formatsFiniteValuesWithUnits() {
        assertEquals("-23.4 LUFS", LoudnessReadout.lufs(-23.4f))
        assertEquals("0.0 LUFS", LoudnessReadout.lufs(0f))
        assertEquals("-1.20 dBTP", LoudnessReadout.dbtp(-1.2f))
        assertEquals("-18.0 dBFS", LoudnessReadout.dbfs(-18f))
        assertEquals("-18.0 / -20.0 / -25.0 dBFS", LoudnessReadout.weightedPercentiles(-18f, -20f, -25f, null))
        assertEquals("-12.0 dB / 7.0 dB", LoudnessReadout.weightedCrest(-12f, 7f))
    }

    @Test
    fun splOffsetShiftsDbfsReferencedLevelsAndChangesUnits() {
        assertEquals("12.0 dB SPL", LoudnessReadout.dbfs(-18f, 30f))
        assertEquals("28.80 dB SPL", LoudnessReadout.dbtp(-1.2f, 30f))
        assertEquals("12.0 dB SPL", LoudnessReadout.weightedLeq(-18f, 30f))
        assertEquals(
            "12.0 / 10.0 / 5.0 dB SPL",
            LoudnessReadout.weightedPercentiles(-18f, -20f, -25f, 30f),
        )
        assertEquals("-28.0 / -30.0 / -35.0 dB SPL", LoudnessReadout.weightedPercentiles(-18f, -20f, -25f, -10f))
    }

    @Test
    fun zeroOffsetStillLabelsLevelsAsSpl() {
        assertEquals("-18.0 dB SPL", LoudnessReadout.dbfs(-18f, 0f))
        assertEquals("-1.20 dB SPL", LoudnessReadout.dbtp(-1.2f, 0f))
        assertEquals("-18.0 dB SPL", LoudnessReadout.weightedLeq(-18f, 0f))
        assertEquals("-18.0 / -20.0 / -25.0 dB SPL", LoudnessReadout.weightedPercentiles(-18f, -20f, -25f, 0f))
    }

    @Test
    fun loudnessLraAndCrestAreNotShifted() {
        assertEquals("-23.4 LUFS", LoudnessReadout.lufs(-23.4f))
        assertEquals("-12.0 dB / 7.0 dB", LoudnessReadout.weightedCrest(-12f, 7f))
        assertEquals("-12.0", LoudnessReadout.dbOrPlaceholder(-12f))
        assertEquals("7.0", LoudnessReadout.dbOrPlaceholder(7f))
    }

    @Test
    fun nonFiniteValuesBecomePlaceholder() {
        val values = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in values) {
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.lufs(value))
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.dbtp(value))
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.dbfs(value))
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.dbtp(value, 30f))
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.dbfs(value, 30f))
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.weightedLeq(value, 30f))
        }
    }

    @Test
    fun offsetKeepsMissingValuesAsPlaceholder() {
        assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.weightedLeq(null, 30f))
        assertEquals("— / — / —", LoudnessReadout.weightedPercentiles(null, null, null, 30f))
        assertEquals("— / — / —", LoudnessReadout.weightedPercentiles(null, null, null, null))
        assertEquals("12.0 / — / — dB SPL", LoudnessReadout.weightedPercentiles(-18f, null, null, 30f))
        assertEquals("-18.0 / — / — dBFS", LoudnessReadout.weightedPercentiles(-18f, null, null, null))
        assertEquals("-18.0 / -20.0 / -25.0 dBFS", LoudnessReadout.weightedPercentiles(-18f, -20f, -25f, null))
        assertEquals("-12.0 dB / — dB", LoudnessReadout.weightedCrest(-12f, null))
    }
}
