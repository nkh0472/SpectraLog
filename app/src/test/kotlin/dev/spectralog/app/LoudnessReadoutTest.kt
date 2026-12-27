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
    }

    @Test
    fun nonFiniteValuesBecomePlaceholder() {
        val values = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in values) {
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.lufs(value))
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.dbtp(value))
            assertEquals(LoudnessReadout.PLACEHOLDER, LoudnessReadout.dbfs(value))
        }
    }
}
