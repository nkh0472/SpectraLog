package dev.spectralog.app

import dev.spectralog.core.acoustics.Rt60BandResult
import dev.spectralog.core.acoustics.Rt60Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the RT60 low-confidence display policy. */
class Rt60ReadoutTest {

    private fun band(
        centerHz: Float,
        edt: Float? = null,
        edtR2: Float? = null,
        t20: Float? = null,
        t20R2: Float? = null,
        t30: Float? = null,
        t30R2: Float? = null,
        rangeDb: Float = 40f,
    ) = Rt60BandResult(
        centerHz = centerHz,
        lowerHz = centerHz / 1.414f,
        upperHz = centerHz * 1.414f,
        edtSeconds = edt,
        t20Seconds = t20,
        t30Seconds = t30,
        edtRSquared = edtR2,
        t20RSquared = t20R2,
        t30RSquared = t30R2,
        decayRangeDb = rangeDb,
        noiseFloorDb = null,
    )

    @Test
    fun reliableFitsAreShownWithTheExistingPrecision() {
        assertTrue(Rt60Readout.isReliable(0.5f))
        assertTrue(Rt60Readout.isReliable(0.97f))
        assertEquals("1.25", Rt60Readout.seconds(1.25f, 0.9f))
        assertEquals("0.42", Rt60Readout.seconds(0.42f, 0.5f))
    }

    @Test
    fun lowConfidenceFitsRenderAsPlaceholder() {
        assertFalse(Rt60Readout.isReliable(0.49f))
        assertFalse(Rt60Readout.isReliable(0.25f))
        assertEquals("—", Rt60Readout.seconds(35.36f, 0.25f))
        assertEquals("—", Rt60Readout.seconds(34.06f, 0.0f))
        assertEquals("—", Rt60Readout.seconds(2f, -0.3f))
    }

    @Test
    fun missingOrNonFiniteFitAndRSquaredRenderAsPlaceholder() {
        assertEquals("—", Rt60Readout.seconds(null, null))
        assertEquals("—", Rt60Readout.seconds(1.5f, null))
        assertEquals("—", Rt60Readout.seconds(null, 0.95f))
        assertEquals("—", Rt60Readout.seconds(1.5f, Float.NaN))
        assertEquals("—", Rt60Readout.seconds(1.5f, Float.POSITIVE_INFINITY))
        assertFalse(Rt60Readout.isReliable(null))
        assertFalse(Rt60Readout.isReliable(Float.NaN))
    }

    @Test
    fun bandIsLowConfidenceWhenAnyFitIsBelowTheThreshold() {
        val tabletShortDecay = band(2000f, edt = 35.36f, edtR2 = 0.25f)
        assertTrue(Rt60Readout.isLowConfidence(tabletShortDecay))

        val partlyReliable = band(500f, edt = 0.4f, edtR2 = 0.9f, t20 = 3.2f, t20R2 = 0.3f)
        assertTrue(Rt60Readout.isLowConfidence(partlyReliable))

        val clean = band(1000f, edt = 0.4f, edtR2 = 0.95f, t20 = 0.42f, t20R2 = 0.97f)
        assertFalse(Rt60Readout.isLowConfidence(clean))

        val unavailable = band(4000f)
        assertFalse(Rt60Readout.isLowConfidence(unavailable))
    }

    @Test
    fun lowConfidenceBandsKeepResultOrderAndSkipCleanBands() {
        val result = Rt60Result(
            bands = listOf(
                band(125f, edt = 0.5f, edtR2 = 0.9f),
                band(1000f, edt = 35.36f, edtR2 = 0.25f),
                band(2000f),
                band(4000f, edt = 34.06f, edtR2 = 0.25f),
            ),
            startSample = 0,
            sampleRate = 48000,
            startDetected = true,
        )
        assertEquals(listOf(1000f, 4000f), Rt60Readout.lowConfidenceBands(result).map { it.centerHz })
    }

    @Test
    fun perFitValuesAreHiddenIndependentlyWhileTheReliableOneStays() {
        val mixed = band(500f, edt = 0.4f, edtR2 = 0.92f, t20 = 0.6f, t20R2 = 0.45f, t30 = null, t30R2 = null)
        assertEquals("0.40", Rt60Readout.seconds(mixed.edtSeconds, mixed.edtRSquared))
        assertEquals("—", Rt60Readout.seconds(mixed.t20Seconds, mixed.t20RSquared))
        assertEquals("—", Rt60Readout.seconds(mixed.t30Seconds, mixed.t30RSquared))
        assertTrue(Rt60Readout.isLowConfidence(mixed))
    }
}
