package dev.spectralog.app

import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class TunerTargetsTest {
    private fun cents(frequency: Double, target: Double): Double =
        1200.0 * ln(frequency / target) / ln(2.0)

    @Test
    fun violinOpenStringsMatchStandardTuning() {
        assertEquals(196.00f, ViolinString.G.frequencyHz, 0.001f)
        assertEquals(293.66f, ViolinString.D.frequencyHz, 0.001f)
        assertEquals(440.00f, ViolinString.A.frequencyHz, 0.001f)
        assertEquals(659.26f, ViolinString.E.frequencyHz, 0.001f)
        assertEquals(listOf("G", "D", "A", "E"), ViolinString.entries.map { it.letter })
        assertEquals(listOf("G3", "D4", "A4", "E5"), ViolinString.entries.map { it.noteName })
    }

    @Test
    fun centsFromFrequencyUsesEqualTemperament() {
        assertEquals(0f, TunerTargets.centsFromFrequency(440f, 440f), 0.001f)
        assertEquals(1200f, TunerTargets.centsFromFrequency(880f, 440f), 0.1f)
        assertEquals(-1200f, TunerTargets.centsFromFrequency(220f, 440f), 0.1f)
        assertEquals(100f, TunerTargets.centsFromFrequency(466.1638f, 440f), 0.02f)
    }

    @Test
    fun autoModeSelectsNearestOpenString() {
        assertEquals(ViolinString.G, TunerTargets.nearestString(196f))
        assertEquals(ViolinString.D, TunerTargets.nearestString(293.66f))
        assertEquals(ViolinString.A, TunerTargets.nearestString(440f))
        assertEquals(ViolinString.E, TunerTargets.nearestString(659.26f))
        // Between G3 and D4 but closer to G3.
        assertEquals(ViolinString.G, TunerTargets.nearestString(215f))
        // Manual selection overrides nearest-string detection.
        assertEquals(ViolinString.G, TunerTargets.resolveTarget(440f, ViolinStringChoice.G))
        assertEquals(ViolinString.A, TunerTargets.resolveTarget(440f, ViolinStringChoice.AUTO))
        assertEquals(ViolinString.E, TunerTargets.resolveTarget(659.26f, ViolinStringChoice.E))
    }

    @Test
    fun violinReadingComputesCentsRelativeToTarget() {
        // A4 + 12.3 cents.
        val pitch = PitchResult(443.137f, 0.8f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.AUTO)!!
        assertEquals(ViolinString.A, reading.target)
        assertEquals(12.3f, reading.cents, 0.2f)
        assertFalse(reading.inTune)
        assertFalse(reading.offTarget)
        assertEquals(TunerNeedleMath.Direction.SHARP, reading.direction)
        assertEquals(12.3f, reading.needle.cents!!, 0.2f)
    }

    @Test
    fun violinReadingIsInTuneAtTargetFrequency() {
        val pitch = PitchResult(196f, 0.9f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.AUTO)!!
        assertEquals(ViolinString.G, reading.target)
        assertTrue(reading.inTune)
        assertEquals(0f, reading.cents, 0.1f)
        assertTrue(reading.needle.inTune)
    }

    @Test
    fun automaticChoiceUsesNearestStringNotNearestSemitone() {
        // 215 Hz is nearest the chromatic note A3, but nearest the violin G3 string.
        val pitch = PitchResult(215f, 0.9f, PitchStatus.OK)
        val auto = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.AUTO)!!
        assertEquals(ViolinString.G, auto.target)
        assertEquals(cents(215.0, 196.0), auto.cents.toDouble(), 0.2)
        assertFalse(auto.inTune)
        val manual = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.D)!!
        assertEquals(ViolinString.D, manual.target)
        assertTrue(manual.cents < -400f)
        assertEquals(TunerNeedleMath.Direction.FLAT, manual.direction)
    }

    @Test
    fun farPitchClampsNeedleButIsReportedAsOffTarget() {
        // 880 Hz is an octave above A4; auto mode picks E5 as the nearest string.
        val pitch = PitchResult(880f, 0.9f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.AUTO)!!
        assertEquals(ViolinString.E, reading.target)
        assertEquals(cents(880.0, 659.26), reading.cents.toDouble(), 0.5)
        assertTrue(reading.cents > 400f)
        assertTrue(reading.offTarget)
        assertFalse(reading.inTune)
        assertEquals(50f, reading.needle.cents!!, 0f)
        assertEquals(TunerNeedleMath.Direction.SHARP, reading.needle.direction)
        assertFalse(reading.needle.inTune)
        // A manual target far away is still clamped for the gauge.
        val manual = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.G)!!
        assertEquals(ViolinString.G, manual.target)
        assertTrue(manual.cents > 2000f)
        assertEquals(50f, manual.needle.cents!!, 0f)
        assertEquals(TunerNeedleMath.Direction.SHARP, manual.needle.direction)
    }

    @Test
    fun lowConfidenceEstimateIsNotInTune() {
        val pitch = PitchResult(440f, 0.2f, PitchStatus.LOW_CONFIDENCE)
        val reading = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.A)!!
        assertEquals(0f, reading.cents, 0.1f)
        assertTrue(reading.lowConfidence)
        assertFalse(reading.inTune)
        assertFalse(reading.needle.inTune)
        assertTrue(reading.needle.lowConfidence)
    }

    @Test
    fun noPitchOrInactiveReturnsNull() {
        assertNull(TunerTargets.reading(null, active = true, choice = ViolinStringChoice.AUTO))
        assertNull(
            TunerTargets.reading(
                PitchResult(440f, 0.9f, PitchStatus.OK),
                active = false,
                choice = ViolinStringChoice.AUTO,
            ),
        )
        assertNull(
            TunerTargets.reading(
                PitchResult.NOT_APPLICABLE,
                active = true,
                choice = ViolinStringChoice.G,
            ),
        )
    }

    @Test
    fun manualSelectionShowsDeviationAgainstChosenString() {
        val pitch = PitchResult(441f, 0.9f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, choice = ViolinStringChoice.A)!!
        assertEquals(ViolinString.A, reading.target)
        assertTrue(reading.inTune)
        assertEquals(cents(441.0, 440.0), reading.cents.toDouble(), 0.2)
    }

    @Test
    fun preferencesRoundTripAndFallBackSafely() {
        assertEquals(TunerInstrument.CHROMATIC, TunerInstrument.fromPref(null))
        assertEquals(TunerInstrument.CHROMATIC, TunerInstrument.fromPref("unknown"))
        assertEquals(TunerInstrument.CHROMATIC, TunerInstrument.fromPref("chromatic"))
        assertEquals(TunerInstrument.VIOLIN, TunerInstrument.fromPref("violin"))
        for (instrument in TunerInstrument.entries) {
            assertEquals(instrument, TunerInstrument.fromPref(instrument.prefValue))
        }

        assertEquals(ViolinStringChoice.AUTO, ViolinStringChoice.fromPref(null))
        assertEquals(ViolinStringChoice.AUTO, ViolinStringChoice.fromPref("nope"))
        assertEquals(ViolinStringChoice.G, ViolinStringChoice.fromPref("g"))
        assertEquals(ViolinStringChoice.D, ViolinStringChoice.fromPref("d"))
        assertEquals(ViolinStringChoice.A, ViolinStringChoice.fromPref("a"))
        assertEquals(ViolinStringChoice.E, ViolinStringChoice.fromPref("e"))
        for (choice in ViolinStringChoice.entries) {
            assertEquals(choice, ViolinStringChoice.fromPref(choice.prefValue))
        }
    }
}
