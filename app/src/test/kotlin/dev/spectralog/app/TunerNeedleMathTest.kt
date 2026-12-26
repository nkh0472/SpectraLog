package dev.spectralog.app

import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunerNeedleMathTest {
    @Test
    fun zeroCentsIsUprightAndInTune() {
        assertEquals(0f, TunerNeedleMath.deflection(0f), 0f)
        assertEquals(0f, TunerNeedleMath.angleDegrees(0f), 0f)
        assertEquals(50f, TunerNeedleMath.xPosition(0f, 50f, 40f), 0f)
        assertTrue(TunerNeedleMath.isInTune(0f))
        assertTrue(TunerNeedleMath.isInTune(5f))
        assertTrue(TunerNeedleMath.isInTune(-5f))
        assertFalse(TunerNeedleMath.isInTune(5.1f))
        assertFalse(TunerNeedleMath.isInTune(-5.1f))
    }

    @Test
    fun flatDeflectsLeftAndSharpDeflectsRight() {
        assertEquals(-45f, TunerNeedleMath.angleDegrees(-50f), 0.001f)
        assertEquals(45f, TunerNeedleMath.angleDegrees(50f), 0.001f)
        assertEquals(50f, TunerNeedleMath.xPosition(-50f, 100f, 50f), 0f)
        assertEquals(150f, TunerNeedleMath.xPosition(50f, 100f, 50f), 0f)
        assertEquals(TunerNeedleMath.Direction.FLAT, TunerNeedleMath.direction(-0.5f))
        assertEquals(TunerNeedleMath.Direction.SHARP, TunerNeedleMath.direction(0.5f))
        assertEquals(TunerNeedleMath.Direction.NEUTRAL, TunerNeedleMath.direction(0f))
    }

    @Test
    fun centsClampToGaugeRange() {
        assertEquals(50f, TunerNeedleMath.clampCents(200f), 0f)
        assertEquals(-50f, TunerNeedleMath.clampCents(-200f), 0f)
        assertEquals(1f, TunerNeedleMath.deflection(999f), 0f)
        assertEquals(-1f, TunerNeedleMath.deflection(-999f), 0f)
        assertEquals(45f, TunerNeedleMath.angleDegrees(999f), 0.001f)
        val far = TunerNeedleMath.reading(300f, lowConfidence = false)
        assertEquals(50f, far.cents!!, 0f)
        assertEquals(TunerNeedleMath.Direction.SHARP, far.direction)
        assertFalse(far.inTune)
    }

    @Test
    fun chromaticReadingUsesPitchOffsetAndStatus() {
        val ok = PitchResult(440f, 0.9f, PitchStatus.OK)
        val reading = TunerNeedleMath.reading(ok, active = true)
        assertTrue(reading.hasPitch)
        assertEquals(0f, reading.cents!!, 0.01f)
        assertTrue(reading.inTune)
        assertEquals(TunerNeedleMath.Direction.NEUTRAL, reading.direction)
        assertFalse(reading.lowConfidence)
        assertFalse(TunerNeedleMath.reading(ok, active = false).hasPitch)
        assertFalse(TunerNeedleMath.reading(null, active = true).hasPitch)
    }

    @Test
    fun chromaticReadingKeepsSharpSign() {
        // A4 + 12.3 cents.
        val pitch = PitchResult(443.137f, 0.8f, PitchStatus.OK)
        val reading = TunerNeedleMath.reading(pitch, active = true)
        assertEquals(12.3f, reading.cents!!, 0.2f)
        assertEquals(TunerNeedleMath.Direction.SHARP, reading.direction)
        assertFalse(reading.inTune)
        assertFalse(reading.lowConfidence)
    }

    @Test
    fun lowConfidenceNeverShowsInTune() {
        val low = PitchResult(440f, 0.2f, PitchStatus.LOW_CONFIDENCE)
        val reading = TunerNeedleMath.reading(low, active = true)
        assertTrue(reading.hasPitch)
        assertFalse(reading.inTune)
        assertTrue(reading.lowConfidence)
        val sharpLow = PitchResult(443.137f, 0.2f, PitchStatus.LOW_CONFIDENCE)
        val offsetReading = TunerNeedleMath.reading(sharpLow, active = true)
        assertFalse(offsetReading.inTune)
        assertEquals(TunerNeedleMath.Direction.SHARP, offsetReading.direction)
    }

    @Test
    fun notApplicableIsNeutral() {
        val reading = TunerNeedleMath.reading(PitchResult.NOT_APPLICABLE, active = true)
        assertEquals(TunerNeedleMath.NEUTRAL, reading)
        assertFalse(reading.inTune)
        assertFalse(reading.hasPitch)
        assertNull(reading.cents)
    }

    @Test
    fun explicitReadingHonorsTolerance() {
        val sharp = TunerNeedleMath.reading(12.3f, lowConfidence = false)
        assertEquals(12.3f, sharp.cents!!, 0.001f)
        assertFalse(sharp.inTune)
        assertEquals(TunerNeedleMath.Direction.SHARP, sharp.direction)
        val flat = TunerNeedleMath.reading(-30f, lowConfidence = false)
        assertEquals(-30f, flat.cents!!, 0f)
        assertEquals(TunerNeedleMath.Direction.FLAT, flat.direction)
        assertFalse(flat.inTune)
        assertTrue(TunerNeedleMath.reading(4.9f, lowConfidence = false).inTune)
    }

    @Test
    fun ticksCoverGaugeSymmetrically() {
        val ticks = TunerNeedleMath.ticks()
        assertEquals(21, ticks.size)
        assertEquals(-50, ticks.first())
        assertEquals(50, ticks.last())
        assertTrue(ticks.contains(0))
        assertTrue(ticks.contains(25))
        assertTrue(ticks.contains(-25))
        assertEquals(5, ticks[1] - ticks[0])
    }

    @Test
    fun smoothMovesTowardTargetAndHandlesNeutral() {
        assertNull(TunerNeedleMath.smooth(previous = 20f, target = null, factor = 0.25f))
        assertNull(TunerNeedleMath.smooth(previous = null, target = null, factor = 0.25f))
        assertEquals(20f, TunerNeedleMath.smooth(null, 20f, 0.25f)!!, 0f)
        assertEquals(25f, TunerNeedleMath.smooth(20f, 40f, 0.25f)!!, 0.001f)
        // Factors outside 0..1 are clamped instead of overshooting.
        assertEquals(40f, TunerNeedleMath.smooth(20f, 40f, 2f)!!, 0f)
        assertEquals(20f, TunerNeedleMath.smooth(20f, 40f, -1f)!!, 0f)
    }
}
