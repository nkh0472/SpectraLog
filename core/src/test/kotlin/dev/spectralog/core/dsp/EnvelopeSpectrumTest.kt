package dev.spectralog.core.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class EnvelopeSpectrumTest {

    private val fs = 48_000

    /** AM signal: carrierAmp * (1 + depth * sin(2*pi*modHz*t)) * sin(2*pi*carrierHz*t). */
    private fun am(
        count: Int,
        carrierHz: Float,
        modHz: Float,
        depth: Float,
        carrierAmp: Float = 0.5f,
    ): FloatArray = amWithModulation(count, carrierHz, carrierAmp, listOf(modHz to depth))

    /** AM signal whose envelope carries several sinusoidal modulations: 1 + sum(depth_k * sin(2*pi*modHz_k*t)). */
    private fun amWithModulation(
        count: Int,
        carrierHz: Float,
        carrierAmp: Float,
        modulations: List<Pair<Float, Float>>,
    ): FloatArray {
        val out = FloatArray(count)
        val wc = 2.0 * PI * carrierHz / fs
        val wm = DoubleArray(modulations.size) { 2.0 * PI * modulations[it].first / fs }
        val depth = DoubleArray(modulations.size) { modulations[it].second.toDouble() }
        for (i in 0 until count) {
            val t = i.toDouble()
            var mod = 0.0
            for (k in wm.indices) mod += depth[k] * sin(wm[k] * t)
            out[i] = (carrierAmp * (1.0 + mod) * sin(wc * t)).toFloat()
        }
        return out
    }

    @Test
    fun amModulationProducesDominantPeakAtModulationFrequency() {
        val signal = am(COUNT, carrierHz = 1000f, modHz = 10f, depth = 0.5f)
        val result = EnvelopeSpectrum.analyze(signal, fs)!!
        assertEquals(200, result.envelopeSampleRate)
        assertEquals(50f, result.envelopeBandwidthHz, 1e-6f)
        assertEquals(240, result.decimationFactor)
        assertEquals(4096, result.fftSize)
        assertEquals(2049, result.binCount)
        assertTrue("levels must be finite", result.levelsDb.all { it.isFinite() })

        val peaks = EnvelopeSpectrum.topPeaks(result, maxPeaks = 5)
        assertTrue("expected at least one modulation peak, got $peaks", peaks.isNotEmpty())
        val top = peaks.first()
        assertEquals("top modulation frequency", 10f, top.frequencyHz, 0.1f)
        assertTrue("10 Hz level ${top.db} dBFS should be about -16 dBFS", top.db > -20f && top.db < -13f)
        assertTrue(
            "peak at 10 Hz must stand above neighbouring bins",
            result.dbAtFrequency(10f) > result.dbAtFrequency(8f) + 20f &&
                result.dbAtFrequency(10f) > result.dbAtFrequency(12f) + 20f,
        )
        // The analyzer subtracts the windowed mean, so the rectified carrier DC is gone.
        assertTrue("DC bin ${result.dbAtFrequency(0f)} dBFS", result.dbAtFrequency(0f) < -100f)
        // A pure AM envelope is linear in the modulation: any other reported peak must be numerical residue.
        assertTrue("unexpected strong peaks: $peaks", peaks.drop(1).all { it.db < -70f })
    }

    @Test
    fun beatBetweenTwoCarriersProducesPeakAtBeatFrequency() {
        val signal = FloatArray(COUNT) { i ->
            val t = i.toDouble() / fs
            (0.5 * sin(2.0 * PI * 1000.0 * t) + 0.5 * sin(2.0 * PI * 1020.0 * t)).toFloat()
        }
        val result = EnvelopeSpectrum.analyze(signal, fs)!!
        val peaks = EnvelopeSpectrum.topPeaks(result, maxPeaks = 5, maxHz = 60f)
        assertTrue("expected beat peaks, got $peaks", peaks.isNotEmpty())
        val top = peaks.first()
        assertEquals("beat frequency", 20f, top.frequencyHz, 0.15f)
        assertTrue("beat level ${top.db} dBFS should be about -11 dBFS", top.db > -15f && top.db < -8f)
        assertTrue(
            "20 Hz must be far above the 10 Hz region",
            result.dbAtFrequency(20f) > result.dbAtFrequency(10f) + 30f,
        )
        // |cos(pi * beat * t)| has even harmonics: the next envelope line is at 40 Hz.
        val second = peaks.getOrNull(1)
        assertNotNull("expected the 40 Hz envelope harmonic, got $peaks", second)
        assertEquals("second envelope line", 40f, second!!.frequencyHz, 0.15f)
        assertTrue("40 Hz must be well below 20 Hz: ${second.db} vs ${top.db}", second.db < top.db - 8f)
    }

    @Test
    fun selectedBandIsolatesInBandModulation() {
        val count = 1_000_000
        val inBand = am(count, carrierHz = 1000f, modHz = 12f, depth = 0.5f, carrierAmp = 0.3f)
        val outOfBand = am(count, carrierHz = 300f, modHz = 25f, depth = 0.5f, carrierAmp = 0.5f)
        val signal = FloatArray(count) { inBand[it] + outOfBand[it] }

        val total = EnvelopeSpectrum.analyze(signal, fs)!!
        val band = EnvelopeSpectrum.analyze(
            signal,
            fs,
            EnvelopeOptions(bandLowHz = 900f, bandHighHz = 1100f),
        )!!
        assertEquals(900f, band.bandLowHz!!)
        assertEquals(1100f, band.bandHighHz!!)
        assertEquals(50f, band.envelopeBandwidthHz, 1e-6f)

        val totalPeaks = EnvelopeSpectrum.topPeaks(total, maxPeaks = 10, maxHz = 60f)
        assertEquals(
            "total mode should be dominated by the strong out-of-band 25 Hz modulation: $totalPeaks",
            25f,
            totalPeaks.first().frequencyHz,
            0.2f,
        )
        assertTrue(
            "total mode should also show the 12 Hz modulation: $totalPeaks",
            totalPeaks.any { abs(it.frequencyHz - 12f) < 0.2f },
        )

        val bandPeaks = EnvelopeSpectrum.topPeaks(band, maxPeaks = 10, maxHz = 60f)
        assertTrue(
            "band mode should show the 12 Hz modulation: $bandPeaks",
            bandPeaks.any { abs(it.frequencyHz - 12f) < 0.2f },
        )
        assertEquals(
            "band mode should be dominated by the in-band 12 Hz modulation: $bandPeaks",
            12f,
            bandPeaks.first().frequencyHz,
            0.2f,
        )
        // The out-of-band 25 Hz modulation may survive only as a heavily suppressed residual.
        val band25 = bandPeaks.filter { abs(it.frequencyHz - 25f) < 0.5f }
        assertTrue("band mode must leave no strong 25 Hz peak: $band25", band25.all { it.db < -50f })
        assertTrue("band-mode 25 Hz level ${band.dbAtFrequency(25f)} dBFS", band.dbAtFrequency(25f) < -50f)
        assertTrue(
            "band mode should suppress 25 Hz by > 25 dB relative to total mode",
            total.dbAtFrequency(25f) - band.dbAtFrequency(25f) > 25f,
        )
    }

    @Test
    fun modulationAboveEnvelopeBandwidthIsAttenuatedAndDoesNotAlias() {
        val count = 1_700_000
        val options = EnvelopeOptions(envelopeBandwidthHz = 30f)
        val lowMod = EnvelopeSpectrum.analyze(am(count, 1000f, 10f, 0.5f), fs, options)!!
        val highMod = EnvelopeSpectrum.analyze(am(count, 1000f, 80f, 0.5f), fs, options)!!

        // 30 Hz cutoff on a 48 kHz stream: decimate by 400 to 120 Hz, Nyquist 60 Hz.
        assertEquals(120, lowMod.envelopeSampleRate)
        assertEquals(30f, lowMod.envelopeBandwidthHz, 1e-6f)
        assertEquals(400, lowMod.decimationFactor)
        assertEquals(4096, lowMod.fftSize)

        val lowPeak = EnvelopeSpectrum.topPeaks(lowMod, maxPeaks = 3, maxHz = 55f).first()
        assertEquals("in-band modulation", 10f, lowPeak.frequencyHz, 0.15f)
        assertTrue("in-band 10 Hz level ${lowPeak.db} dBFS", lowPeak.db > -20f && lowPeak.db < -12f)

        // 80 Hz lies above the 60 Hz envelope Nyquist frequency. Without the
        // anti-alias low-pass it would fold to 120 - 80 = 40 Hz at full strength.
        var maxAliasRegion = Float.NEGATIVE_INFINITY
        var maxUsableBand = Float.NEGATIVE_INFINITY
        for (b in 0 until highMod.binCount) {
            val f = highMod.modulationFrequenciesHz[b]
            if (f >= 35f && f <= 45f) maxAliasRegion = maxOf(maxAliasRegion, highMod.levelsDb[b])
            if (f >= 5f && f <= 55f) maxUsableBand = maxOf(maxUsableBand, highMod.levelsDb[b])
        }
        assertTrue("80 Hz modulation folded to 40 Hz at $maxAliasRegion dBFS", maxAliasRegion < -55f)
        assertTrue("80 Hz modulation not sufficiently attenuated: $maxUsableBand dBFS", maxUsableBand < -40f)
        assertTrue("10 Hz reference must be far above the 80 Hz residue", lowPeak.db > maxUsableBand + 20f)
        assertTrue(
            "80 Hz modulation must not be reported as a usable peak",
            EnvelopeSpectrum.topPeaks(highMod, maxPeaks = 5, maxHz = 55f).none { it.db > -40f && abs(it.frequencyHz - 40f) < 1f },
        )
    }

    @Test
    fun invalidInputsReturnNull() {
        val valid = am(1_000_000, 1000f, 10f, 0.5f)
        assertNull("empty input", EnvelopeSpectrum.analyze(FloatArray(0), fs))
        assertNull("zero sample rate", EnvelopeSpectrum.analyze(FloatArray(1000) { 0f }, 0))
        assertNull("negative sample rate", EnvelopeSpectrum.analyze(FloatArray(1000) { 0f }, -48_000))
        assertNull("too short for one frame", EnvelopeSpectrum.analyze(FloatArray(5000) { 0f }, fs))

        assertNull("zero bandwidth", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(envelopeBandwidthHz = 0f)))
        assertNull("negative bandwidth", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(envelopeBandwidthHz = -10f)))
        assertNull("NaN bandwidth", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(envelopeBandwidthHz = Float.NaN)))
        assertNull(
            "infinite bandwidth",
            EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(envelopeBandwidthHz = Float.POSITIVE_INFINITY)),
        )

        assertNull("fftSize 0", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(fftSize = 0)))
        assertNull("fftSize 4", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(fftSize = 4)))
        assertNull("fftSize not a power of two", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(fftSize = 1000)))
        assertNull("fftSize just off a power of two", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(fftSize = 4097)))

        assertNull("band low only", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandLowHz = 900f)))
        assertNull("band high only", EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandHighHz = 1100f)))
        assertNull(
            "reversed band",
            EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandLowHz = 1100f, bandHighHz = 900f)),
        )
        assertNull(
            "empty band",
            EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandLowHz = 900f, bandHighHz = 900f)),
        )
        assertNull(
            "band low at DC",
            EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandLowHz = 0f, bandHighHz = 1100f)),
        )
        assertNull(
            "band high at Nyquist",
            EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandLowHz = 900f, bandHighHz = fs / 2f)),
        )
        assertNull(
            "band high above Nyquist",
            EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandLowHz = 900f, bandHighHz = 50_000f)),
        )
        assertNull(
            "NaN band edge",
            EnvelopeSpectrum.analyze(valid, fs, EnvelopeOptions(bandLowHz = Float.NaN, bandHighHz = 1100f)),
        )

        val withNan = valid.copyOf()
        withNan[123_456] = Float.NaN
        assertNull("NaN sample", EnvelopeSpectrum.analyze(withNan, fs))
        val withInf = valid.copyOf()
        withInf[withInf.size - 1] = Float.POSITIVE_INFINITY
        assertNull("infinite sample", EnvelopeSpectrum.analyze(withInf, fs))
    }

    @Test
    fun minimalFftSizeAndBandwidthClamp() {
        val small = am(10_000, 1000f, 10f, 0.5f)
        val result = EnvelopeSpectrum.analyze(small, fs, EnvelopeOptions(fftSize = 8))!!
        assertEquals(200, result.envelopeSampleRate)
        assertEquals(240, result.decimationFactor)
        assertEquals(5, result.binCount)
        assertArrayEquals(floatArrayOf(0f, 25f, 50f, 75f, 100f), result.modulationFrequenciesHz, 1e-3f)
        assertEquals(25f, result.binWidthHz, 1e-6f)
        assertTrue(result.levelsDb.all { it.isFinite() })

        // The frame view keeps the modulation frequency axis (envelope sample rate).
        val frame = result.toSpectrumFrame(timestampMs = 1234L)
        assertEquals(200, frame.sampleRate)
        assertEquals(8, frame.fftSize)
        assertEquals(5, frame.binCount)
        assertEquals(1234L, frame.timestampMs)
        assertArrayEquals(result.levelsDb, frame.binsDb, 0f)

        // A requested bandwidth above 0.45 * sampleRate is clamped; no decimation is done.
        val clamped = EnvelopeSpectrum.analyze(
            small.copyOf(5000),
            fs,
            EnvelopeOptions(envelopeBandwidthHz = 1e9f),
        )!!
        assertEquals(0.45f * fs, clamped.envelopeBandwidthHz, 1e-3f)
        assertEquals(fs, clamped.envelopeSampleRate)
        assertEquals(1, clamped.decimationFactor)
        assertEquals(2049, clamped.binCount)
        assertTrue("clamped cutoff must stay below the envelope Nyquist", clamped.envelopeBandwidthHz < clamped.envelopeSampleRate / 2f)
    }

    @Test
    fun inputArrayIsNotMutated() {
        val signal = am(1_000_000, 1000f, 10f, 0.5f)
        val copy = signal.copyOf()
        EnvelopeSpectrum.analyze(signal, fs)!!
        assertArrayEquals(copy, signal, 0f)
        EnvelopeSpectrum.analyze(
            signal,
            fs,
            EnvelopeOptions(bandLowHz = 900f, bandHighHz = 1100f),
        )!!
        assertArrayEquals(copy, signal, 0f)
    }

    @Test
    fun modulationSidebandsAroundCenterTone() {
        val signal = amWithModulation(
            1_000_000,
            carrierHz = 1000f,
            carrierAmp = 0.5f,
            modulations = listOf(10f to 0.4f, 7f to 0.1f, 13f to 0.1f),
        )
        val result = EnvelopeSpectrum.analyze(signal, fs)!!
        val sidebands = EnvelopeSpectrum.sidebands(result, centerHz = 10f, maxOffsetHz = 5f)
        val offsets = sidebands.map { it.offsetHz }.sorted()
        assertEquals("expected sidebands at -3 and +3 Hz, got $sidebands", 2, offsets.size)
        assertEquals("lower sideband", -3f, offsets[0], 0.15f)
        assertEquals("upper sideband", 3f, offsets[1], 0.15f)
        assertTrue(
            "sideband levels ${sidebands.map { it.db }} should be about -30 dBFS",
            sidebands.all { it.db > -36f && it.db < -24f },
        )
        assertTrue("sidebands must echo the center frequency", sidebands.all { it.centerFrequencyHz == 10f })
        assertTrue(
            "sideband frequency must equal center + offset",
            sidebands.all { abs(it.frequencyHz - (it.centerFrequencyHz + it.offsetHz)) < 1e-4f },
        )
        assertTrue("sideband prominence must be positive", sidebands.all { it.prominenceDb > 6f })
    }

    @Test
    fun pureAmHasNoReportedSidebands() {
        val result = EnvelopeSpectrum.analyze(am(1_000_000, 1000f, 10f, 0.5f), fs)!!
        assertTrue(
            "a single 10 Hz modulation must not produce sidebands",
            EnvelopeSpectrum.sidebands(result, centerHz = 10f, maxOffsetHz = 5f).isEmpty(),
        )
        val peaks = EnvelopeSpectrum.topPeaks(result, maxPeaks = 5, maxHz = 60f)
        assertTrue("expected the 10 Hz peak", peaks.isNotEmpty())
        assertEquals(10f, peaks.first().frequencyHz, 0.1f)
        assertTrue(
            "window sidelobes of the 10 Hz tone must be rejected: $peaks",
            peaks.drop(1).all { it.db < -70f },
        )
    }

    companion object {
        /** 48 kHz: 50 Hz cutoff needs 7084 settle + 4095 * 240 + 1 = 989885 samples. */
        private const val COUNT = 1_000_000
    }
}
