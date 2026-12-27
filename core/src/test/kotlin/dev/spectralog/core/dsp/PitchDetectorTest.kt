package dev.spectralog.core.dsp

import java.util.Random
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic acceptance tests for [PitchDetector]. All signals are
 * synthesized in memory; noise uses fixed-seed [Random] instances.
 */
class PitchDetectorTest {
    private val sampleRate = 48_000

    // ----- helpers -----

    private fun detect(samples: FloatArray, rate: Int = sampleRate): PitchResult =
        PitchDetector(rate).use { it.detect(samples) }

    private fun sine(
        frequencyHz: Double,
        size: Int = 4096,
        amplitude: Double = 0.5,
        phase: Double = 0.0,
        rate: Int = sampleRate,
    ): FloatArray {
        val out = FloatArray(size)
        val step = 2.0 * Math.PI * frequencyHz / rate
        for (i in 0 until size) out[i] = (amplitude * sin(step * i + phase)).toFloat()
        return out
    }

    private fun sawtooth(
        f0: Double,
        size: Int = 4096,
        amplitude: Double = 0.5,
        rate: Int = sampleRate,
    ): FloatArray {
        val out = DoubleArray(size)
        val step = 2.0 * Math.PI * f0 / rate
        var harmonic = 1
        while (harmonic * f0 < rate / 2.0) {
            val gain = amplitude / harmonic
            for (i in 0 until size) out[i] += gain * sin(step * harmonic * i)
            harmonic++
        }
        return FloatArray(size) { out[it].toFloat() }
    }

    private fun square(
        f0: Double,
        size: Int = 4096,
        amplitude: Double = 0.5,
        rate: Int = sampleRate,
    ): FloatArray {
        val out = DoubleArray(size)
        val step = 2.0 * Math.PI * f0 / rate
        var harmonic = 1
        while (harmonic * f0 < rate / 2.0) {
            val gain = amplitude / harmonic
            for (i in 0 until size) out[i] += gain * sin(step * harmonic * i)
            harmonic += 2
        }
        return FloatArray(size) { out[it].toFloat() }
    }

    private fun add(a: FloatArray, b: FloatArray): FloatArray {
        require(a.size == b.size) { "arrays must have the same size" }
        return FloatArray(a.size) { a[it] + b[it] }
    }

    private fun centsError(estimatedHz: Float, referenceHz: Double): Double =
        1200.0 * log2(estimatedHz.toDouble() / referenceHz)

    // ----- tests -----

    @Test
    fun a4PureSineIsDetectedWithHighConfidence() {
        val result = detect(sine(440.0))

        assertEquals(PitchStatus.OK, result.status)
        assertTrue("confidence ${result.confidence}", result.confidence >= 0.95f)

        val frequency = result.frequencyHz
        assertNotNull(frequency)
        assertEquals("frequency", 440.0, frequency!!.toDouble(), 0.25)
        assertTrue("cents error ${centsError(frequency, 440.0)}", abs(centsError(frequency, 440.0)) <= 2.0)

        assertEquals("A4", result.noteName)
        assertEquals(69, result.midiNote)
        assertNotNull(result.centsOffset)
        assertTrue("cents offset ${result.centsOffset}", abs(result.centsOffset!!) <= 2f)
    }

    @Test
    fun standardNotesAreDetected() {
        val cases = listOf(261.63 to "C4", 659.25 to "E5", 82.41 to "E2")
        for ((hz, expectedNote) in cases) {
            val result = detect(sine(hz))
            assertEquals("$hz Hz status", PitchStatus.OK, result.status)
            assertEquals("$hz Hz note", expectedNote, result.noteName)
            assertTrue("$hz Hz confidence ${result.confidence}", result.confidence >= 0.9f)
            assertTrue("$hz Hz frequency ${result.frequencyHz}", abs(centsError(result.frequencyHz!!, hz)) <= 5.0)
        }
    }

    @Test
    fun lowEightyHertzToneIsStable() {
        val result = detect(sine(80.0))
        assertEquals(PitchStatus.OK, result.status)
        assertEquals("frequency", 80.0, result.frequencyHz!!.toDouble(), 0.05)
        assertTrue("confidence ${result.confidence}", result.confidence >= 0.9f)
        // 80 Hz is 48.68 cents above D#2 (77.78 Hz) and 51.32 cents below E2 (82.41 Hz).
        assertEquals("D#2", result.noteName)
        assertEquals("cents offset", 48.68, result.centsOffset!!.toDouble(), 0.15)
    }

    @Test
    fun detunedA4CentsSignFollowsFrequency() {
        val sharpHz = 440.0 * 2.0.pow(20.0 / 1200.0)
        val sharp = detect(sine(sharpHz))
        assertEquals(PitchStatus.OK, sharp.status)
        assertEquals("A4", sharp.noteName)
        assertTrue("sharp frequency ${sharp.frequencyHz}", sharp.frequencyHz!! > 440f)
        assertEquals("sharp cents", 20.0, sharp.centsOffset!!.toDouble(), 0.25)

        val flatHz = 440.0 * 2.0.pow(-35.0 / 1200.0)
        val flat = detect(sine(flatHz))
        assertEquals(PitchStatus.OK, flat.status)
        assertEquals("A4", flat.noteName)
        assertTrue("flat frequency ${flat.frequencyHz}", flat.frequencyHz!! < 440f)
        assertEquals("flat cents", -35.0, flat.centsOffset!!.toDouble(), 0.25)
    }

    @Test
    fun whiteNoiseIsNotAConfidentPitch() {
        for (seed in 0L until 5L) {
            val random = Random(seed)
            val noise = FloatArray(4096) { (random.nextGaussian() * 0.2).toFloat() }
            val result = detect(noise)
            assertNotEquals("seed $seed status", PitchStatus.OK, result.status)
            assertTrue("seed $seed confidence ${result.confidence}", result.confidence < 0.2f)
        }
    }

    @Test
    fun silenceAndConstantFramesAreNotApplicable() {
        for (samples in listOf(FloatArray(4096), FloatArray(4096) { 0.25f })) {
            val result = detect(samples)
            assertEquals(PitchStatus.NOT_APPLICABLE, result.status)
            assertNull(result.frequencyHz)
            assertNull(result.midiNote)
            assertNull(result.noteName)
            assertNull(result.centsOffset)
            assertTrue(!result.hasPitch)
            assertEquals(0f, result.confidence, 0f)
        }
    }

    @Test
    fun sawtoothAndSquareReportFundamentalNotHarmonic() {
        for (f0 in listOf(80.0, 220.0, 440.0)) {
            val waves = listOf("sawtooth" to sawtooth(f0), "square" to square(f0))
            for ((name, wave) in waves) {
                val result = detect(wave)
                assertEquals("$name $f0 Hz status", PitchStatus.OK, result.status)
                assertTrue("$name $f0 Hz confidence ${result.confidence}", result.confidence >= 0.85f)
                val frequency = result.frequencyHz
                assertNotNull("$name $f0 Hz frequency", frequency)
                assertTrue(
                    "$name $f0 Hz frequency $frequency (cents ${centsError(frequency!!, f0)})",
                    abs(centsError(frequency, f0)) <= 5.0,
                )
            }
        }
    }

    @Test
    fun nonHarmonicTwoToneMixIsNotAConfidentPitch() {
        val mixtures = listOf(
            440.0 to 660.0,
            440.0 to 600.0,
            440.0 to 450.0,
            440.0 to 890.0,
            440.0 to 1000.0,
            220.0 to 330.0,
        )
        for ((f1, f2) in mixtures) {
            for (size in listOf(4096, 8192)) {
                val mix = add(sine(f1, size), sine(f2, size))
                val result = detect(mix)
                assertNotEquals("$f1+$f2 N=$size status", PitchStatus.OK, result.status)
                assertTrue(
                    "$f1+$f2 N=$size confidence ${result.confidence}",
                    result.confidence < PitchDetector.OK_CONFIDENCE_THRESHOLD,
                )
            }
        }
    }

    @Test
    fun exactHarmonicTwoToneMixIsDocumentedLimitation() {
        // 440 + 880 Hz is literally the first two partials of a harmonic series
        // at 440 Hz. It is indistinguishable from one tone whose second harmonic
        // is as strong as its fundamental, so it is reported as 440 Hz.
        val result = detect(add(sine(440.0), sine(880.0)))
        assertEquals(PitchStatus.OK, result.status)
        assertEquals("frequency", 440.0, result.frequencyHz!!.toDouble(), 0.5)
    }

    @Test
    fun veryShortFramesAreNotApplicable() {
        val minimum = PitchDetector.minimumFrameSize(sampleRate)
        assertEquals(2403, minimum)
        for (size in listOf(0, 1, 100, 2048, minimum - 1)) {
            val result = detect(sine(440.0, size))
            assertEquals("size $size status", PitchStatus.NOT_APPLICABLE, result.status)
            assertNull("size $size frequency", result.frequencyHz)
            assertEquals("size $size confidence", 0f, result.confidence, 0f)
        }
        val atMinimum = detect(sine(440.0, minimum))
        assertEquals(PitchStatus.OK, atMinimum.status)
        assertEquals("frequency", 440.0, atMinimum.frequencyHz!!.toDouble(), 0.25)
    }

    @Test
    fun outOfRangeFrequenciesAreNotApplicable() {
        val outOfRange = listOf(20.0, 35.0, 39.9, 2001.0, 2500.0, 3000.0, 6000.0)
        for (hz in outOfRange) {
            val result = detect(sine(hz))
            assertEquals("$hz Hz status", PitchStatus.NOT_APPLICABLE, result.status)
            assertNull("$hz Hz frequency", result.frequencyHz)
        }
        // The guard edges are inclusive (small interpolation slack at the edge).
        assertEquals("40 Hz", PitchStatus.OK, detect(sine(40.0)).status)
        assertEquals("2000 Hz", PitchStatus.OK, detect(sine(2000.0)).status)
    }

    @Test
    fun maximumFrequencyIsLimitedBySampleRate() {
        assertEquals(2000f, PitchDetector.maxFrequencyFor(48_000), 0f)
        assertEquals(2000f, PitchDetector.maxFrequencyFor(8_000), 0f)
        assertEquals(1800f, PitchDetector.maxFrequencyFor(4_000), 0f)
        assertEquals(900f, PitchDetector.maxFrequencyFor(2_000), 0f)

        // 1900 Hz is below Nyquist at 4 kHz but above the 0.45 * fs guard.
        val outOfRange = detect(sine(1900.0, 1024, rate = 4_000), 4_000)
        assertEquals(PitchStatus.NOT_APPLICABLE, outOfRange.status)
        assertNull(outOfRange.frequencyHz)

        // 440 Hz at 8 kHz is inside the guard and has enough samples per period.
        val inRange = detect(sine(440.0, 2048, rate = 8_000), 8_000)
        assertEquals(PitchStatus.OK, inRange.status)
        assertEquals("440 Hz", 440.0, inRange.frequencyHz!!.toDouble(), 1.0)
    }

    @Test
    fun confidenceDecreasesAsNoiseIncreases() {
        val signal = sine(440.0)
        val signalPower = 0.5 * 0.5 / 2.0 // RMS^2 of a 0.5-amplitude sine
        fun noisy(snrDb: Double, seed: Long): PitchResult {
            val random = Random(seed)
            val sigma = sqrt(signalPower / 10.0.pow(snrDb / 10.0))
            val mix = FloatArray(signal.size) { (signal[it] + random.nextGaussian() * sigma).toFloat() }
            return detect(mix)
        }
        val clean = detect(signal)
        val snr20 = noisy(20.0, 1L)
        val snr15 = noisy(15.0, 2L)
        val snr6 = noisy(6.0, 3L)

        assertTrue("clean ${clean.confidence} >= 0.99", clean.confidence >= 0.99f)
        assertTrue(
            "clean ${clean.confidence} >= 20 dB ${snr20.confidence}",
            clean.confidence >= snr20.confidence,
        )
        assertTrue(
            "20 dB ${snr20.confidence} > 15 dB ${snr15.confidence}",
            snr20.confidence > snr15.confidence,
        )
        assertTrue(
            "15 dB ${snr15.confidence} > 6 dB ${snr6.confidence}",
            snr15.confidence > snr6.confidence,
        )
        assertTrue("6 dB ${snr6.confidence} < 0.95", snr6.confidence < 0.95f)
        assertEquals(PitchStatus.OK, clean.status)
        assertEquals(PitchStatus.OK, snr20.status)
        assertEquals(PitchStatus.OK, snr15.status)
    }

    @Test
    fun otherSampleRatesAreSupported() {
        for (rate in listOf(8_000, 16_000, 44_100, 96_000)) {
            val size = (rate * 0.096).toInt()
            val result = detect(sine(440.0, size, rate = rate), rate)
            assertEquals("rate $rate status", PitchStatus.OK, result.status)
            assertEquals("rate $rate frequency", 440.0, result.frequencyHz!!.toDouble(), 0.5)
            assertEquals("rate $rate note", "A4", result.noteName)
            assertTrue("rate $rate confidence ${result.confidence}", result.confidence >= 0.9f)
        }
    }

    @Test
    fun nonFiniteSamplesAreNotApplicable() {
        val nan = sine(440.0).also { it[100] = Float.NaN }
        assertEquals(PitchStatus.NOT_APPLICABLE, detect(nan).status)
        val inf = sine(440.0).also { it[200] = Float.POSITIVE_INFINITY }
        assertEquals(PitchStatus.NOT_APPLICABLE, detect(inf).status)
    }

    @Test
    fun skippingConfidenceStillReturnsFrequencyEstimate() {
        val samples = sine(440.0)
        val withConfidence = PitchDetector(sampleRate).use { it.detect(samples) }
        val skipped = PitchDetector(sampleRate).use {
            it.detect(samples, computeConfidence = false)
        }
        assertEquals(PitchStatus.ESTIMATE, skipped.status)
        assertEquals(0f, skipped.confidence, 0f)
        assertEquals(withConfidence.frequencyHz!!, skipped.frequencyHz!!, 0.01f)
        assertEquals("A4", skipped.noteName)
        assertTrue(skipped.hasPitch)
        // No pitch still means NOT_APPLICABLE, independent of the flag.
        val silent = PitchDetector(sampleRate).use {
            it.detect(FloatArray(4096), computeConfidence = false)
        }
        assertEquals(PitchStatus.NOT_APPLICABLE, silent.status)
        assertNull(silent.frequencyHz)
        // Explicitly requesting confidence keeps the existing behaviour.
        val requested = PitchDetector(sampleRate).use {
            it.detect(samples, computeConfidence = true)
        }
        assertEquals(withConfidence, requested)
    }

    @Test
    fun noteAndCentsHelpersFollowEqualTemperament() {
        assertEquals(69, PitchDetector.midiNoteNumber(440f))
        assertEquals(60, PitchDetector.midiNoteNumber(261.6256f))
        assertEquals(76, PitchDetector.midiNoteNumber(659.2551f))
        assertEquals("A4", PitchDetector.noteName(69))
        assertEquals("C4", PitchDetector.noteName(60))
        assertEquals("C#4", PitchDetector.noteName(61))
        assertEquals("A0", PitchDetector.noteName(21))
        assertEquals("C8", PitchDetector.noteName(108))
        assertEquals(0f, PitchDetector.centsOffset(440f), 0.01f)
        assertEquals(20f, PitchDetector.centsOffset(440f * 2f.pow(20f / 1200f)), 0.05f)
        assertEquals(-35f, PitchDetector.centsOffset(440f * 2f.pow(-35f / 1200f)), 0.05f)
    }
}
