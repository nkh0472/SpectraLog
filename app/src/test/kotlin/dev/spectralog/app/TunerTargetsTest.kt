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

    private fun violinTarget(noteName: String): TunerTarget =
        TunerPreset.VIOLIN.target(noteName)!!

    @Test
    fun violinPresetKeepsStandardOpenStrings() {
        assertEquals(
            listOf("G3", "D4", "A4", "E5"),
            TunerPreset.VIOLIN.targets.map { it.noteName },
        )
        assertEquals(196.00f, violinTarget("G3").frequencyHz, 0.001f)
        assertEquals(293.66f, violinTarget("D4").frequencyHz, 0.001f)
        assertEquals(440.00f, violinTarget("A4").frequencyHz, 0.001f)
        assertEquals(659.26f, violinTarget("E5").frequencyHz, 0.001f)
    }

    @Test
    fun presetsAreGenericAndValid() {
        assertTrue(TunerPreset.CHROMATIC.isChromatic)
        assertTrue(TunerPreset.CHROMATIC.targets.isEmpty())
        assertTrue(TunerPreset.entries.filterNot { it.isChromatic }.all { it.targets.isNotEmpty() })
        assertEquals(
            listOf("E2", "A2", "D3", "G3", "B3", "E4"),
            TunerPreset.GUITAR.targets.map { it.noteName },
        )
        assertEquals(
            listOf("E1", "A1", "D2", "G2"),
            TunerPreset.BASS.targets.map { it.noteName },
        )
        assertEquals(
            listOf("G4", "C4", "E4", "A4"),
            TunerPreset.UKULELE.targets.map { it.noteName },
        )
        assertEquals(
            listOf("C3", "G3", "D4", "A4"),
            TunerPreset.VIOLA.targets.map { it.noteName },
        )
        assertEquals(
            listOf("C2", "G2", "D3", "A3"),
            TunerPreset.CELLO.targets.map { it.noteName },
        )
        // Preset targets have unique notes and positive frequencies.
        for (preset in TunerPreset.entries) {
            assertEquals(
                preset.targets.map { it.noteName }.distinct().size,
                preset.targets.size,
            )
            assertTrue(preset.targets.all { it.frequencyHz > 0f && it.frequencyHz.isFinite() })
        }
        // Ukulele keeps its re-entrant high-G string order.
        assertEquals(
            listOf(392.00f, 261.63f, 329.63f, 440.00f),
            TunerPreset.UKULELE.targets.map { it.frequencyHz },
        )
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
        assertEquals("G3", TunerTargets.nearestTarget(196f, TunerPreset.VIOLIN)!!.noteName)
        assertEquals("D4", TunerTargets.nearestTarget(293.66f, TunerPreset.VIOLIN)!!.noteName)
        assertEquals("A4", TunerTargets.nearestTarget(440f, TunerPreset.VIOLIN)!!.noteName)
        assertEquals("E5", TunerTargets.nearestTarget(659.26f, TunerPreset.VIOLIN)!!.noteName)
        // Between G3 and D4 but closer to G3.
        assertEquals("G3", TunerTargets.nearestTarget(215f, TunerPreset.VIOLIN)!!.noteName)
        // Manual selection overrides nearest-string detection.
        assertEquals(
            violinTarget("G3"),
            TunerTargets.resolveTarget(440f, TunerPreset.VIOLIN, violinTarget("G3")),
        )
        assertEquals(
            violinTarget("A4"),
            TunerTargets.resolveTarget(440f, TunerPreset.VIOLIN, null),
        )
        assertEquals(
            violinTarget("E5"),
            TunerTargets.resolveTarget(659.26f, TunerPreset.VIOLIN, violinTarget("E5")),
        )
        // Chromatic has no string list, so it resolves the nearest equal-tempered note.
        assertNull(TunerTargets.nearestTarget(440f, TunerPreset.CHROMATIC))
        val chromatic = TunerTargets.resolveTarget(443.137f, TunerPreset.CHROMATIC, null)!!
        assertEquals("A4", chromatic.noteName)
        assertEquals(440f, chromatic.frequencyHz, 0.01f)
    }

    @Test
    fun chromaticTargetMatchesEqualTemperament() {
        val a4 = TunerTargets.chromaticTarget(440f)!!
        assertEquals("A4", a4.noteName)
        assertEquals(440f, a4.frequencyHz, 0.01f)
        val c4 = TunerTargets.chromaticTarget(261.6256f)!!
        assertEquals("C4", c4.noteName)
        assertEquals(261.6256f, c4.frequencyHz, 0.05f)
        assertNull(TunerTargets.chromaticTarget(Float.NaN))
        assertNull(TunerTargets.chromaticTarget(0f))
    }

    @Test
    fun stringReadingComputesCentsRelativeToTarget() {
        // A4 + 12.3 cents.
        val pitch = PitchResult(443.137f, 0.8f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, null)!!
        assertEquals("A4", reading.target.noteName)
        assertEquals(12.3f, reading.cents, 0.2f)
        assertFalse(reading.inTune)
        assertFalse(reading.offTarget)
        assertEquals(TunerNeedleMath.Direction.SHARP, reading.direction)
        assertEquals(12.3f, reading.needle.cents!!, 0.2f)
    }

    @Test
    fun stringReadingIsInTuneAtTargetFrequency() {
        val pitch = PitchResult(196f, 0.9f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, null)!!
        assertEquals("G3", reading.target.noteName)
        assertTrue(reading.inTune)
        assertEquals(0f, reading.cents, 0.1f)
        assertTrue(reading.needle.inTune)
    }

    @Test
    fun chromaticReadingUsesFullPresetSemantics() {
        val pitch = PitchResult(443.137f, 0.8f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, TunerPreset.CHROMATIC, null)!!
        assertEquals("A4", reading.target.noteName)
        assertEquals(12.3f, reading.cents, 0.2f)
        assertEquals(TunerNeedleMath.Direction.SHARP, reading.direction)
    }

    @Test
    fun automaticChoiceUsesNearestStringNotNearestSemitone() {
        // 215 Hz is nearest the chromatic note A3, but nearest the violin G3 string.
        val pitch = PitchResult(215f, 0.9f, PitchStatus.OK)
        val auto = TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, null)!!
        assertEquals("G3", auto.target.noteName)
        assertEquals(cents(215.0, 196.0), auto.cents.toDouble(), 0.2)
        assertFalse(auto.inTune)
        val manual =
            TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, violinTarget("D4"))!!
        assertEquals("D4", manual.target.noteName)
        assertTrue(manual.cents < -400f)
        assertEquals(TunerNeedleMath.Direction.FLAT, manual.direction)
    }

    @Test
    fun farPitchClampsNeedleButIsReportedAsOffTarget() {
        // 880 Hz is an octave above A4; auto mode picks E5 as the nearest string.
        val pitch = PitchResult(880f, 0.9f, PitchStatus.OK)
        val reading = TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, null)!!
        assertEquals("E5", reading.target.noteName)
        assertEquals(cents(880.0, 659.26), reading.cents.toDouble(), 0.5)
        assertTrue(reading.cents > 400f)
        assertTrue(reading.offTarget)
        assertFalse(reading.inTune)
        assertEquals(50f, reading.needle.cents!!, 0f)
        assertEquals(TunerNeedleMath.Direction.SHARP, reading.needle.direction)
        assertFalse(reading.needle.inTune)
        // A manual target far away is still clamped for the gauge.
        val manual =
            TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, violinTarget("G3"))!!
        assertEquals("G3", manual.target.noteName)
        assertTrue(manual.cents > 2000f)
        assertEquals(50f, manual.needle.cents!!, 0f)
        assertEquals(TunerNeedleMath.Direction.SHARP, manual.needle.direction)
    }

    @Test
    fun lowConfidenceEstimateIsNotInTune() {
        val pitch = PitchResult(440f, 0.2f, PitchStatus.LOW_CONFIDENCE)
        val reading =
            TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, violinTarget("A4"))!!
        assertEquals(0f, reading.cents, 0.1f)
        assertTrue(reading.lowConfidence)
        assertFalse(reading.inTune)
        assertFalse(reading.needle.inTune)
        assertTrue(reading.needle.lowConfidence)
    }

    @Test
    fun estimateWithoutConfidenceStillProducesAPitchReading() {
        val pitch = PitchResult(440f, 0f, PitchStatus.ESTIMATE)
        val reading =
            TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, violinTarget("A4"))!!
        assertEquals(0f, reading.cents, 0.1f)
        assertFalse(reading.lowConfidence)
        assertTrue(reading.inTune)
    }

    @Test
    fun noPitchOrInactiveReturnsNull() {
        assertNull(TunerTargets.reading(null, active = true, TunerPreset.VIOLIN, null))
        assertNull(
            TunerTargets.reading(
                PitchResult(440f, 0.9f, PitchStatus.OK),
                active = false,
                TunerPreset.VIOLIN,
                null,
            ),
        )
        assertNull(
            TunerTargets.reading(
                PitchResult.NOT_APPLICABLE,
                active = true,
                TunerPreset.VIOLIN,
                violinTarget("G3"),
            ),
        )
    }

    @Test
    fun manualSelectionShowsDeviationAgainstChosenString() {
        val pitch = PitchResult(441f, 0.9f, PitchStatus.OK)
        val reading =
            TunerTargets.reading(pitch, active = true, TunerPreset.VIOLIN, violinTarget("A4"))!!
        assertEquals("A4", reading.target.noteName)
        assertTrue(reading.inTune)
        assertEquals(cents(441.0, 440.0), reading.cents.toDouble(), 0.2)
    }

    @Test
    fun referenceTargetPrefersSelectionThenNearestTarget() {
        val a4 = violinTarget("A4")
        assertEquals(
            a4,
            TunerTargets.referenceTarget(TunerPreset.VIOLIN, a4, null),
        )
        // Manual selection wins even when off-pitch.
        assertEquals(
            a4,
            TunerTargets.referenceTarget(
                TunerPreset.VIOLIN,
                a4,
                PitchResult(880f, 0.9f, PitchStatus.OK),
            ),
        )
        // Automatic string preset picks the nearest open string.
        assertEquals(
            "G3",
            TunerTargets.referenceTarget(
                TunerPreset.VIOLIN,
                null,
                PitchResult(215f, 0.9f, PitchStatus.OK),
            )!!.noteName,
        )
        // Chromatic picks the equal-tempered note, not the measured frequency.
        val chromatic = TunerTargets.referenceTarget(
            TunerPreset.CHROMATIC,
            null,
            PitchResult(443.137f, 0.9f, PitchStatus.OK),
        )!!
        assertEquals("A4", chromatic.noteName)
        assertEquals(440f, chromatic.frequencyHz, 0.01f)
        // No selection and no usable pitch: nothing to play.
        assertNull(TunerTargets.referenceTarget(TunerPreset.GUITAR, null, null))
        assertNull(
            TunerTargets.referenceTarget(
                TunerPreset.GUITAR,
                null,
                PitchResult.NOT_APPLICABLE,
            ),
        )
    }

    @Test
    fun preferencesRoundTripAndFallBackSafely() {
        assertEquals(TunerPreset.CHROMATIC, TunerPreset.fromPref(null))
        assertEquals(TunerPreset.CHROMATIC, TunerPreset.fromPref("unknown"))
        assertEquals(TunerPreset.CHROMATIC, TunerPreset.fromPref("chromatic"))
        assertEquals(TunerPreset.VIOLIN, TunerPreset.fromPref("violin"))
        assertEquals(TunerPreset.GUITAR, TunerPreset.fromPref("guitar"))
        for (preset in TunerPreset.entries) {
            assertEquals(preset, TunerPreset.fromPref(preset.prefValue))
        }
        // Unknown or missing targets resolve to automatic mode.
        assertNull(TunerPreset.VIOLIN.target(null))
        assertNull(TunerPreset.VIOLIN.target("nope"))
        assertEquals("D4", TunerPreset.VIOLIN.target("D4")!!.noteName)
    }
}
