package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class TunerToneTest {
    @Test
    fun generatorRejectsInvalidParameters() {
        val cases = listOf(
            { TunerToneGenerator(0f) },
            { TunerToneGenerator(-1f) },
            { TunerToneGenerator(Float.NaN) },
            { TunerToneGenerator(Float.POSITIVE_INFINITY) },
            { TunerToneGenerator(440f, sampleRate = 0) },
            { TunerToneGenerator(440f, gain = 0f) },
            { TunerToneGenerator(440f, gain = TunerToneGenerator.MAX_GAIN + 0.01f) },
            { TunerToneGenerator(440f, gain = 1.5f) },
            { TunerToneGenerator(440f, gain = Float.NaN) },
        )
        for (create in cases) {
            var threw = false
            try {
                create()
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("expected IllegalArgumentException", threw)
        }
    }

    @Test
    fun generatorProducesFiniteInRangeSamplesAtSafeLevel() {
        val rate = 48000
        val generator = TunerToneGenerator(440f, sampleRate = rate, gain = 0.15f)
        val out = ShortArray(rate)
        assertEquals(rate, generator.render(out))
        // Explicit gain keeps its peak and RMS, with plenty of headroom.
        val peak = out.maxOf { abs(it.toInt()) }
        assertTrue("peak $peak", peak <= (0.15 * Short.MAX_VALUE).toInt() + 2)
        assertTrue("peak $peak should be audible", peak > 1000)
        // RMS of a sine at gain A is A / sqrt(2) of full scale, measured after the attack.
        val steady = out.copyOfRange(rate / 2, rate)
        val rms = sqrt(steady.sumOf { it.toDouble() * it } / steady.size)
        val expected = 0.15 / sqrt(2.0) * Short.MAX_VALUE
        assertEquals(expected, rms, expected * 0.05)
    }

    @Test
    fun toneFrequencyMatchesRequestedPitch() {
        val rate = 48000
        val frequency = 440f
        val generator = TunerToneGenerator(frequency, sampleRate = rate)
        val out = ShortArray(rate)
        generator.render(out)
        // Count upward zero crossings after the attack ramp.
        val start = rate / 10
        var crossings = 0
        for (i in (start + 1) until out.size) {
            if (out[i - 1] <= 0 && out[i] > 0) crossings++
        }
        val measured = crossings / ((rate - start) / rate.toDouble())
        assertTrue("measured $measured Hz", abs(measured - frequency) <= 2.0)
    }

    @Test
    fun attackStartsAtZeroAndRises() {
        val generator = TunerToneGenerator(440f, sampleRate = 48000)
        val out = ShortArray(240)
        generator.render(out)
        assertEquals(0, out[0].toInt())
        // The attack ramp reaches full gain only at its end; early samples are small.
        val peak = out.maxOf { abs(it.toInt()) }
        assertTrue(peak > 0)
        val tail = out.copyOfRange(120, 240).maxOf { abs(it.toInt()) }
        assertTrue("tail $tail should be louder than early ramp", tail >= peak)
        assertEquals(240L, generator.renderedSamplesCount)
    }

    @Test
    fun phaseIsContinuousAcrossBlocks() {
        val single = ShortArray(4096)
        TunerToneGenerator(293.66f, sampleRate = 48000).render(single)
        val split = ShortArray(4096)
        val generator = TunerToneGenerator(293.66f, sampleRate = 48000)
        generator.render(split, offset = 0, count = 1000)
        generator.render(split, offset = 1000, count = 3096)
        assertEquals(single.toList(), split.toList())
    }

    @Test
    fun renderRespectsOffsetAndClampsInvalidRequests() {
        val generator = TunerToneGenerator(440f)
        val out = ShortArray(64)
        assertEquals(10, generator.render(out, offset = 5, count = 10))
        assertTrue(out.copyOfRange(0, 5).all { it == 0.toShort() })
        assertTrue(out.copyOfRange(15, 64).all { it == 0.toShort() })
        assertTrue(out.copyOfRange(5, 15).any { it != 0.toShort() })
        assertEquals(0, generator.render(out, offset = -1, count = 4))
        assertEquals(0, generator.render(out, offset = 60, count = 10))
        assertEquals(0, generator.render(out, offset = 70, count = 1))
        assertEquals(0, generator.render(out, offset = 10, count = -1))
    }

    @Test
    fun releaseFadesOutAndEndsAtZero() {
        val generator = TunerToneGenerator(440f, sampleRate = 48000)
        val steady = ShortArray(4800)
        generator.render(steady)
        val out = ShortArray(4800)
        val released = generator.renderRelease(out)
        assertEquals(TunerToneGenerator.releaseSamples(48000), released)
        assertEquals(240, released)
        assertTrue(out.copyOfRange(0, released).any { it != 0.toShort() })
        assertTrue(abs(out[released - 1].toInt()) <= 15)
        assertTrue(out.copyOfRange(released, out.size).all { it == 0.toShort() })
        assertEquals(4800L + released, generator.renderedSamplesCount)
        // Release with a bad offset writes nothing.
        assertEquals(0, generator.renderRelease(out, offset = 5000))
        assertEquals(0, generator.renderRelease(out, offset = -1))
    }

    @Test
    fun envelopeConstantsAreShortButNonZero() {
        assertEquals(240L, TunerToneGenerator.attackSamples(48000))
        assertEquals(240, TunerToneGenerator.releaseSamples(48000))
        assertEquals(1L, TunerToneGenerator.attackSamples(1))
        assertEquals(1, TunerToneGenerator.releaseSamples(1))
        assertNotEquals(0, TunerToneGenerator.DEFAULT_GAIN)
        // Default reference tone is clearly audible (about -8 dBFS) and stays
        // inside the safe 0.35..0.5 range recommended for speaker playback.
        assertEquals(0.4f, TunerToneGenerator.DEFAULT_GAIN, 0f)
        assertTrue(TunerToneGenerator.DEFAULT_GAIN in 0.35f..0.5f)
        assertEquals(0.5f, TunerToneGenerator.MAX_GAIN, 0f)
        // The ceiling itself is accepted.
        TunerToneGenerator(440f, gain = TunerToneGenerator.MAX_GAIN)
    }

    @Test
    fun defaultGainIsAudiblyLouderThanOldLevelButStillSafelyBounded() {
        val rate = 48000
        val generator = TunerToneGenerator(440f, sampleRate = rate)
        val out = ShortArray(rate)
        generator.render(out)
        val steady = out.copyOfRange(rate / 2, rate)
        val rms = sqrt(steady.sumOf { it.toDouble() * it } / steady.size)
        val expected = TunerToneGenerator.DEFAULT_GAIN / sqrt(2.0) * Short.MAX_VALUE
        assertEquals(expected, rms, expected * 0.05)
        val peak = out.maxOf { abs(it.toInt()) }
        assertTrue("peak $peak", peak <= (TunerToneGenerator.MAX_GAIN * Short.MAX_VALUE).toInt() + 2)
    }
}
