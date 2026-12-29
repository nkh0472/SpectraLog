package dev.spectralog.core.signal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SignalToneGeneratorTest {
    private val rate = 48000

    @Test
    fun rejectsInvalidParameters() {
        val cases = listOf<() -> Unit>(
            { SignalToneGenerator(0f) },
            { SignalToneGenerator(19f) },
            { SignalToneGenerator(Float.NaN) },
            { SignalToneGenerator(Float.POSITIVE_INFINITY) },
            { SignalToneGenerator(20001f) },
            { SignalToneGenerator(440f, sampleRate = 0) },
            { SignalToneGenerator(4000f, sampleRate = 8000) },
            { SignalToneGenerator(440f, harmonicCount = 0) },
            { SignalToneGenerator(440f, harmonicCount = 65) },
            { SignalToneGenerator(440f, gain = 0f) },
            { SignalToneGenerator(440f, gain = SignalToneGenerator.MAX_GAIN + 0.01f) },
            { SignalToneGenerator(440f, gain = Float.NaN) },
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
    fun everyWaveformIsAudibleAndNeverClips() {
        for (waveform in SignalWaveform.values()) {
            val generator = SignalToneGenerator(
                frequencyHz = 440f,
                waveform = waveform,
                sampleRate = rate,
                gain = SignalToneGenerator.MAX_GAIN,
            )
            val out = ShortArray(rate)
            assertEquals(rate, generator.render(out, 0, rate))
            val peak = out.maxOf { abs(it.toInt()) }
            assertTrue("$waveform peak $peak", peak > 1000)
            assertTrue(
                "$waveform peak $peak",
                peak <= (SignalToneGenerator.MAX_GAIN * Short.MAX_VALUE).toInt() + 1,
            )
        }
    }

    @Test
    fun maxHarmonicsAtMaxGainStillNeverClips() {
        for (waveform in SignalWaveform.values()) {
            val generator = SignalToneGenerator(
                frequencyHz = 100f,
                waveform = waveform,
                harmonicCount = SignalToneGenerator.MAX_HARMONIC_COUNT,
                decay = HarmonicDecay.NONE,
                sampleRate = rate,
                gain = SignalToneGenerator.MAX_GAIN,
            )
            val out = ShortArray(rate / 2)
            generator.render(out, 0, out.size)
            val peak = out.maxOf { abs(it.toInt()) }
            assertTrue("$waveform peak $peak", peak > 1000)
            assertTrue(
                "$waveform peak $peak",
                peak <= (SignalToneGenerator.MAX_GAIN * Short.MAX_VALUE).toInt() + 1,
            )
        }
    }

    @Test
    fun harmonicsAboveBandLimitAreSkipped() {
        // 5000 Hz: only harmonics 1..4 fit under 20 kHz, so counts 4 and 16 match.
        val a = ShortArray(4096)
        val b = ShortArray(4096)
        SignalToneGenerator(5000f, SignalWaveform.SQUARE, harmonicCount = 4, sampleRate = rate).render(a, 0, a.size)
        SignalToneGenerator(5000f, SignalWaveform.SQUARE, harmonicCount = 16, sampleRate = rate).render(b, 0, b.size)
        assertEquals(a.toList(), b.toList())
        // 8000 Hz sample rate: band limit is 3600 Hz; 1000 Hz fits harmonics 1..3.
        val c = ShortArray(4096)
        val d = ShortArray(4096)
        SignalToneGenerator(1000f, SignalWaveform.SAWTOOTH, harmonicCount = 3, sampleRate = 8000).render(c, 0, c.size)
        SignalToneGenerator(1000f, SignalWaveform.SAWTOOTH, harmonicCount = 12, sampleRate = 8000).render(d, 0, d.size)
        assertEquals(c.toList(), d.toList())
        assertFalse(c.all { it == 0.toShort() })
    }

    @Test
    fun bandLimitRespectsSampleRateAndAudibleCap() {
        assertEquals(20000f, SignalToneGenerator.bandLimitHz(48000), 0f)
        assertEquals(20000f, SignalToneGenerator.bandLimitHz(96000), 0f)
        assertEquals(3600f, SignalToneGenerator.bandLimitHz(8000), 0f)
        assertTrue(SignalToneGenerator.isFrequencyValid(20f))
        assertTrue(SignalToneGenerator.isFrequencyValid(20000f))
        assertFalse(SignalToneGenerator.isFrequencyValid(20000.5f))
        assertFalse(SignalToneGenerator.isFrequencyValid(19.5f))
        assertFalse(SignalToneGenerator.isFrequencyValid(Float.NaN))
        assertFalse(SignalToneGenerator.isFrequencyValid(4000f, sampleRate = 8000))
    }

    @Test
    fun phaseIsContinuousAcrossBlocks() {
        val single = ShortArray(4096)
        SignalToneGenerator(293.66f, SignalWaveform.SAWTOOTH, sampleRate = rate).render(single, 0, single.size)
        val split = ShortArray(4096)
        val generator = SignalToneGenerator(293.66f, SignalWaveform.SAWTOOTH, sampleRate = rate)
        generator.render(split, 0, 1000)
        generator.render(split, 1000, 3096)
        assertEquals(single.toList(), split.toList())
    }

    @Test
    fun attackStartsAtZeroAndReleaseFadesOut() {
        val generator = SignalToneGenerator(440f, SignalWaveform.TRIANGLE, sampleRate = rate)
        val attack = ShortArray(240)
        generator.render(attack, 0, attack.size)
        assertEquals(0, attack[0].toInt())
        assertEquals(240L, generator.renderedSamplesCount)
        val steady = ShortArray(4800)
        generator.render(steady, 0, steady.size)
        val release = ShortArray(4800)
        val written = generator.renderRelease(release, 0)
        assertEquals(240, written)
        assertEquals(240, SignalToneGenerator.releaseSamples(rate))
        assertTrue(abs(release[written - 1].toInt()) <= 15)
        assertTrue(release.copyOfRange(written, release.size).all { it == 0.toShort() })
        assertEquals(240L + 4800 + written, generator.renderedSamplesCount)
    }

    @Test
    fun renderClampsInvalidRequestsAndRespectsOffset() {
        val generator = SignalToneGenerator(440f, sampleRate = rate)
        val out = ShortArray(64)
        assertEquals(10, generator.render(out, 5, 10))
        assertTrue(out.copyOfRange(0, 5).all { it == 0.toShort() })
        assertTrue(out.copyOfRange(15, 64).all { it == 0.toShort() })
        assertTrue(out.copyOfRange(5, 15).any { it != 0.toShort() })
        assertEquals(0, generator.render(out, -1, 4))
        assertEquals(0, generator.render(out, 60, 10))
        assertEquals(0, generator.render(out, 70, 1))
        assertEquals(0, generator.render(out, 10, -1))
        assertEquals(0, generator.renderRelease(out, 5000))
        assertEquals(0, generator.renderRelease(out, -1))
    }

    @Test
    fun distributionFiltersHarmonics() {
        // With a single harmonic only the fundamental (odd) exists: ODD equals
        // ALL and EVEN is silent.
        val all = ShortArray(2048)
        val odd = ShortArray(2048)
        val even = ShortArray(2048)
        SignalToneGenerator(440f, SignalWaveform.SINE, distribution = HarmonicDistribution.ALL).render(all, 0, all.size)
        SignalToneGenerator(440f, SignalWaveform.SINE, distribution = HarmonicDistribution.ODD).render(odd, 0, odd.size)
        SignalToneGenerator(440f, SignalWaveform.SINE, distribution = HarmonicDistribution.EVEN).render(even, 0, even.size)
        assertEquals(all.toList(), odd.toList())
        assertTrue(even.all { it == 0.toShort() })
        // Nothing selected (NONE) is silent too.
        val none = ShortArray(2048)
        SignalToneGenerator(440f, SignalWaveform.SINE, harmonicCount = 8, distribution = HarmonicDistribution.NONE)
            .render(none, 0, none.size)
        assertTrue(none.all { it == 0.toShort() })
        // SINE with more than one harmonic carries both parities.
        val sineAll = ShortArray(2048)
        val sineOdd = ShortArray(2048)
        val sineEven = ShortArray(2048)
        SignalToneGenerator(440f, SignalWaveform.SINE, harmonicCount = 8, distribution = HarmonicDistribution.ALL)
            .render(sineAll, 0, sineAll.size)
        SignalToneGenerator(440f, SignalWaveform.SINE, harmonicCount = 8, distribution = HarmonicDistribution.ODD)
            .render(sineOdd, 0, sineOdd.size)
        SignalToneGenerator(440f, SignalWaveform.SINE, harmonicCount = 8, distribution = HarmonicDistribution.EVEN)
            .render(sineEven, 0, sineEven.size)
        assertFalse(sineAll.toList() == sineOdd.toList())
        assertFalse(sineAll.toList() == sineEven.toList())
        assertFalse(sineOdd.toList() == sineEven.toList())
        assertTrue(sineEven.any { it != 0.toShort() })
        // SAWTOOTH contains both parities, so ALL differs from ODD and EVEN.
        val sawAll = ShortArray(2048)
        val sawOdd = ShortArray(2048)
        val sawEven = ShortArray(2048)
        SignalToneGenerator(440f, SignalWaveform.SAWTOOTH, harmonicCount = 8, distribution = HarmonicDistribution.ALL)
            .render(sawAll, 0, sawAll.size)
        SignalToneGenerator(440f, SignalWaveform.SAWTOOTH, harmonicCount = 8, distribution = HarmonicDistribution.ODD)
            .render(sawOdd, 0, sawOdd.size)
        SignalToneGenerator(440f, SignalWaveform.SAWTOOTH, harmonicCount = 8, distribution = HarmonicDistribution.EVEN)
            .render(sawEven, 0, sawEven.size)
        assertFalse(sawAll.toList() == sawOdd.toList())
        assertFalse(sawAll.toList() == sawEven.toList())
        assertFalse(sawOdd.toList() == sawEven.toList())
        assertTrue(sawEven.any { it != 0.toShort() })
    }

    @Test
    fun decayChangesHarmonicBalanceAndWeightsMatchDefinition() {
        assertEquals(1.0, SignalToneGenerator.decayWeight(HarmonicDecay.NONE, 4), 0.0)
        assertEquals(0.25, SignalToneGenerator.decayWeight(HarmonicDecay.LINEAR, 4), 0.0)
        assertEquals(1.0 / 16.0, SignalToneGenerator.decayWeight(HarmonicDecay.QUADRATIC, 4), 0.0)
        assertEquals(0.125, SignalToneGenerator.decayWeight(HarmonicDecay.EXPONENTIAL, 4), 0.0)
        val outputs = HarmonicDecay.values().map { decay ->
            val out = ShortArray(2048)
            SignalToneGenerator(440f, SignalWaveform.SQUARE, harmonicCount = 8, decay = decay).render(out, 0, out.size)
            out.toList()
        }
        assertEquals(4, outputs.distinct().size)
    }

    @Test
    fun halfWaveformsAreUnipolarWithDcOffset() {
        val halfSine = ShortArray(rate / 2)
        SignalToneGenerator(
            220f,
            SignalWaveform.HALF_SINE,
            harmonicCount = 32,
            decay = HarmonicDecay.NONE,
            sampleRate = rate,
            gain = SignalToneGenerator.DEFAULT_GAIN,
        ).render(halfSine, 0, halfSine.size)
        val sinePeak = halfSine.maxOf { abs(it.toInt()) }
        val sineMean = halfSine.drop(240).sumOf { it.toDouble() } / (halfSine.size - 240)
        assertTrue("mean $sineMean peak $sinePeak", sineMean > 0.1 * sinePeak)
        assertTrue(
            "peak $sinePeak",
            sinePeak <= (SignalToneGenerator.DEFAULT_GAIN * Short.MAX_VALUE).toInt() + 1,
        )

        val halfSquare = ShortArray(rate / 2)
        SignalToneGenerator(
            220f,
            SignalWaveform.HALF_SQUARE,
            harmonicCount = 32,
            decay = HarmonicDecay.NONE,
            sampleRate = rate,
            gain = SignalToneGenerator.DEFAULT_GAIN,
        ).render(halfSquare, 0, halfSquare.size)
        val squarePeak = halfSquare.maxOf { abs(it.toInt()) }
        val squareMean = halfSquare.drop(240).sumOf { it.toDouble() } / (halfSquare.size - 240)
        assertTrue("half-square mean $squareMean peak $squarePeak", squareMean > 0.3 * squarePeak)
        assertTrue("half-square mean $squareMean peak $squarePeak", squareMean < 0.65 * squarePeak)
    }

    @Test
    fun squareAndSawtoothDifferAndAreNotSines() {
        val square = ShortArray(2048)
        val saw = ShortArray(2048)
        val sine = ShortArray(2048)
        SignalToneGenerator(440f, SignalWaveform.SQUARE, harmonicCount = 8).render(square, 0, square.size)
        SignalToneGenerator(440f, SignalWaveform.SAWTOOTH, harmonicCount = 8).render(saw, 0, saw.size)
        SignalToneGenerator(440f, SignalWaveform.SINE, harmonicCount = 8).render(sine, 0, sine.size)
        assertFalse(square.toList() == saw.toList())
        assertFalse(square.toList() == sine.toList())
        assertFalse(saw.toList() == sine.toList())
    }

    @Test
    fun defaultsAreSafelyAudible() {
        assertEquals(0.35f, SignalToneGenerator.DEFAULT_GAIN, 0f)
        assertTrue(SignalToneGenerator.DEFAULT_GAIN in 0.35f..0.5f)
        assertEquals(0.5f, SignalToneGenerator.MAX_GAIN, 0f)
        assertEquals(1, SignalToneGenerator.DEFAULT_HARMONIC_COUNT)
        assertEquals(240L, SignalToneGenerator.attackSamples(rate))
        assertEquals(240, SignalToneGenerator.releaseSamples(rate))
        assertTrue(SignalToneGenerator.MAX_HARMONIC_COUNT >= 16)
    }

    @Test
    fun sineHarmonicsAreSynthesizedAboveOne() {
        // The reported bug: a sine with harmonic count > 1 sounded like a bare
        // fundamental. Higher harmonics must add real energy at k * f.
        val fundamental = ShortArray(4096)
        val rich = ShortArray(4096)
        SignalToneGenerator(440f, SignalWaveform.SINE, harmonicCount = 1, decay = HarmonicDecay.NONE)
            .render(fundamental, 0, fundamental.size)
        SignalToneGenerator(440f, SignalWaveform.SINE, harmonicCount = 5, decay = HarmonicDecay.NONE)
            .render(rich, 0, rich.size)
        assertFalse(fundamental.toList() == rich.toList())
        val base = toneComponent(fundamental, 440f)
        val second = toneComponent(rich, 880f)
        val richBase = toneComponent(rich, 440f)
        assertTrue("base $base rich $richBase", richBase > 0.2 * base)
        // Equal amplitudes before normalisation: the second harmonic matches the
        // fundamental within normalisation.
        assertTrue("second $second base $richBase", second > 0.5 * richBase)
        assertTrue("second $second", second > 1000)
        // Even-only sine keeps the 2nd harmonic and drops the fundamental.
        val even = ShortArray(4096)
        SignalToneGenerator(
            440f,
            SignalWaveform.SINE,
            harmonicCount = 5,
            decay = HarmonicDecay.NONE,
            distribution = HarmonicDistribution.EVEN,
        ).render(even, 0, even.size)
        val evenBase = toneComponent(even, 440f)
        val evenSecond = toneComponent(even, 880f)
        assertTrue("evenBase $evenBase evenSecond $evenSecond", evenBase < 0.05 * evenSecond)
        assertTrue("evenSecond $evenSecond", evenSecond > 1000)
    }

    @Test
    fun oddHarmonicWaveformsSilenceEvenSelection() {
        assertFalse(SignalToneGenerator.supportsEvenHarmonics(SignalWaveform.TRIANGLE))
        assertFalse(SignalToneGenerator.supportsEvenHarmonics(SignalWaveform.SQUARE))
        assertFalse(SignalToneGenerator.supportsEvenHarmonics(SignalWaveform.HALF_SQUARE))
        assertTrue(SignalToneGenerator.supportsEvenHarmonics(SignalWaveform.SINE))
        assertTrue(SignalToneGenerator.supportsEvenHarmonics(SignalWaveform.SAWTOOTH))
        assertTrue(SignalToneGenerator.supportsEvenHarmonics(SignalWaveform.HALF_SINE))
        for (waveform in listOf(SignalWaveform.TRIANGLE, SignalWaveform.SQUARE)) {
            val out = ShortArray(2048)
            SignalToneGenerator(
                440f,
                waveform,
                harmonicCount = 8,
                distribution = HarmonicDistribution.EVEN,
            ).render(out, 0, out.size)
            assertTrue("$waveform even-only must be silent", out.all { it == 0.toShort() })
        }
        // Half square keeps its DC term but has no even harmonics: constant output.
        val halfSquare = ShortArray(2048)
        SignalToneGenerator(
            440f,
            SignalWaveform.HALF_SQUARE,
            harmonicCount = 8,
            distribution = HarmonicDistribution.EVEN,
        ).render(halfSquare, 0, halfSquare.size)
        val steady = halfSquare.copyOfRange(240, halfSquare.size).distinct()
        assertEquals("half square even-only must be DC only", 1, steady.size)
    }

    @Test
    fun halfSineOddSelectionKeepsOnlyTheFundamental() {
        // Half sine has no odd harmonics above k=1 (1.7.1 convention): the odd
        // checkbox still selects the fundamental, while k=3, 5, ... stay silent.
        val odd = ShortArray(4096)
        SignalToneGenerator(
            440f,
            SignalWaveform.HALF_SINE,
            harmonicCount = 9,
            decay = HarmonicDecay.NONE,
            distribution = HarmonicDistribution.ODD,
        ).render(odd, 0, odd.size)
        val base = toneComponent(odd, 440f)
        val third = toneComponent(odd, 1320f)
        val fifth = toneComponent(odd, 2200f)
        assertTrue("base $base", base > 1000)
        assertTrue("third $third base $base", third < 0.05 * base)
        assertTrue("fifth $fifth base $base", fifth < 0.05 * base)

        // Even-only half sine drops the fundamental as documented.
        val even = ShortArray(4096)
        SignalToneGenerator(
            440f,
            SignalWaveform.HALF_SINE,
            harmonicCount = 9,
            decay = HarmonicDecay.NONE,
            distribution = HarmonicDistribution.EVEN,
        ).render(even, 0, even.size)
        val evenBase = toneComponent(even, 440f)
        val evenSecond = toneComponent(even, 880f)
        assertTrue("evenBase $evenBase evenSecond $evenSecond", evenBase < 0.05 * evenSecond)
        assertTrue("evenSecond $evenSecond", evenSecond > 1000)
    }

    /** Amplitude of one frequency component in [samples] (after the attack ramp). */
    private fun toneComponent(samples: ShortArray, frequencyHz: Float): Double {
        val start = SignalToneGenerator.attackSamples(rate).toInt()
        val count = samples.size - start
        var real = 0.0
        var imag = 0.0
        for (i in 0 until count) {
            val angle = 2.0 * Math.PI * frequencyHz * i / rate
            val value = samples[start + i].toDouble()
            real += value * kotlin.math.cos(angle)
            imag += value * kotlin.math.sin(angle)
        }
        return 2.0 * kotlin.math.hypot(real, imag) / count
    }
}
