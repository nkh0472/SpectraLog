package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessSplOffsetTest {

    @Test
    fun toggleControlsWhetherOffsetIsShown() {
        assertNull(LoudnessSplOffset.displayOffset(enabled = false, splOffsetDb = 30f))
        assertEquals(30f, LoudnessSplOffset.displayOffset(enabled = true, splOffsetDb = 30f))
        // Enabled with a zero offset still switches the readouts to the SPL unit.
        assertEquals(0f, LoudnessSplOffset.displayOffset(enabled = true, splOffsetDb = 0f))
    }

    @Test
    fun storedOffsetIsClampedAndNonFiniteFallsBackToZero() {
        assertEquals(200f, LoudnessSplOffset.displayOffset(true, 250f))
        assertEquals(-200f, LoudnessSplOffset.displayOffset(true, -250f))
        assertEquals(0f, LoudnessSplOffset.displayOffset(true, Float.NaN))
        assertEquals(0f, LoudnessSplOffset.displayOffset(true, Float.POSITIVE_INFINITY))
        assertNull(LoudnessSplOffset.displayOffset(false, Float.NaN))
    }

    @Test
    fun shiftOnlyAppliesWhenOffsetIsPresent() {
        assertEquals(-18f, LoudnessSplOffset.shift(-18f, null))
        assertEquals(12f, LoudnessSplOffset.shift(-18f, 30f))
        assertEquals(-48f, LoudnessSplOffset.shift(-18f, -30f))
        assertEquals(-18f, LoudnessSplOffset.shift(-18f, Float.NaN))
        assertTrue(LoudnessSplOffset.shift(Float.NaN, 30f).isNaN())
        assertEquals(Float.POSITIVE_INFINITY, LoudnessSplOffset.shift(Float.POSITIVE_INFINITY, 30f))
    }

    @Test
    fun togglingOffsetChangesDbfsReadoutsOnly() {
        val rawLevel = -18f
        val loudness = -23.4f
        val crest = -12f
        val lra = 7f
        val off = LoudnessSplOffset.displayOffset(enabled = false, splOffsetDb = 30f)
        val on = LoudnessSplOffset.displayOffset(enabled = true, splOffsetDb = 30f)

        assertEquals("-18.0 dBFS", LoudnessReadout.dbfs(rawLevel, off))
        assertEquals("12.0 dB SPL", LoudnessReadout.dbfs(rawLevel, on))
        assertEquals("-18.0 / -20.0 / -25.0 dBFS", LoudnessReadout.weightedPercentiles(-18f, -20f, -25f, off))
        assertEquals("12.0 / 10.0 / 5.0 dB SPL", LoudnessReadout.weightedPercentiles(-18f, -20f, -25f, on))

        // Loudness (LUFS/LU), LRA and crest keep their values and units in both modes.
        assertEquals("-23.4 LUFS", LoudnessReadout.lufs(loudness))
        assertEquals("-12.0 dB / 7.0 dB", LoudnessReadout.weightedCrest(crest, lra))
    }

    @Test
    fun chartSamplesShiftByTheSameOffset() {
        val off = LoudnessSplOffset.displayOffset(enabled = false, splOffsetDb = 30f)
        val on = LoudnessSplOffset.displayOffset(enabled = true, splOffsetDb = 30f)
        // LoudnessChartView shifts each plotted sample with LoudnessSplOffset.shift before
        // computing the y range, so curve and axis labels move together.
        assertEquals(-18f, LoudnessSplOffset.shift(-18f, off), 0f)
        assertEquals(12f, LoudnessSplOffset.shift(-18f, on), 0f)
        assertEquals(-1.2f, LoudnessSplOffset.shift(-1.2f, off), 0f)
        assertEquals(28.8f, LoudnessSplOffset.shift(-1.2f, on), 0f)
    }
}
