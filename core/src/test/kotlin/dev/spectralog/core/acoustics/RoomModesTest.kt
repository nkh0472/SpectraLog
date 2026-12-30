package dev.spectralog.core.acoustics

import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

class RoomModesTest {
    private val sampleRate = 48000

    private fun noise(n: Int, rms: Float, seed: Long): FloatArray {
        val random = Random(seed)
        return FloatArray(n) { (random.nextGaussian() * rms).toFloat() }
    }

    private fun resonate(input: FloatArray, frequencyHz: Float, q: Float): FloatArray {
        val filter = BiquadFilter(BiquadFilter.Type.BAND_PASS, frequencyHz, q, sampleRate)
        return FloatArray(input.size) { filter.process(input[it]) }
    }

    private fun mix(vararg sources: FloatArray): FloatArray {
        val n = sources.maxOf { it.size }
        val out = FloatArray(n)
        for (source in sources) {
            for (i in 0 until source.size) out[i] += source[i]
        }
        return out
    }

    private data class Peak(val f0: Float, val q: Float, val peakDb: Float)

    private fun lorentzianFrame(
        fftSize: Int,
        peaks: List<Peak>,
        floorDb: Float = -60f,
    ): SpectrumFrame {
        val bins = FloatArray(fftSize / 2 + 1)
        val binWidth = sampleRate.toFloat() / fftSize
        val floorPower = 10.0.pow(floorDb / 10.0)
        for (k in bins.indices) {
            val f = k * binWidth
            var power = floorPower
            if (f > 0f) {
                for (p in peaks) {
                    val x = p.q * (f / p.f0 - p.f0 / f)
                    power += 10.0.pow(p.peakDb / 10.0) / (1.0 + x * x)
                }
            }
            bins[k] = (10.0 * log10(power)).toFloat()
        }
        return SpectrumFrame(sampleRate, fftSize, bins, 0L)
    }

    // Dominant noise reading per FFT bin for white noise with variance v and a Hann window:
    // E[amp^2] = 4 * ENBW * (v / N) = 6 v / N, so the level is 10*log10(6 v / N) dBFS.
    private fun whiteNoiseBinDb(variance: Float, fftSize: Int): Float =
        (10.0 * log10(6.0 * variance / fftSize)).toFloat()

    @Test
    fun recoversResonancesWithFrequencyLevelAndQ() {
        val seconds = 20
        val n = seconds * sampleRate
        val signal = mix(
            resonate(noise(n, 0.1f, 1L), 60f, 8f),
            resonate(noise(n, 0.05f, 2L), 120f, 10f),
            resonate(noise(n, 0.025f, 3L), 190f, 10f),
            noise(n, 0.005f, 4L),
        )
        val result = RoomModes.analyze(signal, sampleRate, RoomModeOptions(fftSize = 32768))
        assertEquals("mode count", 3, result.modeCount)
        assertTrue("segment count ${result.segmentCount}", result.segmentCount > 40)
        val expectedHz = floatArrayOf(60f, 120f, 190f)
        val expectedQ = floatArrayOf(8f, 10f, 10f)
        for (i in 0..2) {
            val mode = result.modes[i]
            assertTrue(
                "freq ${mode.frequencyHz} vs ${expectedHz[i]}",
                abs(mode.frequencyHz - expectedHz[i]) <= 2f * result.binWidthHz,
            )
            val q = mode.q
            assertNotNull("Q of ${mode.frequencyHz}", q)
            assertTrue(
                "Q ${mode.frequencyHz}: $q vs ${expectedQ[i]}",
                abs(q!! - expectedQ[i]) <= expectedQ[i] * 0.25f,
            )
            val bandwidth = mode.bandwidthHz
            assertNotNull(bandwidth)
            val expectedBandwidth = expectedHz[i] / expectedQ[i]
            assertTrue(
                "bandwidth ${mode.frequencyHz}: $bandwidth vs $expectedBandwidth",
                abs(bandwidth!! - expectedBandwidth) <= expectedBandwidth * 0.25f,
            )
            assertFalse("resolutionLimited at ${mode.frequencyHz}", mode.resolutionLimited)
        }
        // Peak amplitude per bin of a band-pass filtered white noise equals the unfiltered
        // per-bin level of the same source, so the 2x and 4x lower source levels show up as
        // 6 dB steps, and 0.1 rms in a 32768-point Hann bin sits at 10*log10(6*0.01/32768).
        val topDb = whiteNoiseBinDb(0.01f, 32768)
        assertEquals("top level", topDb, result.modes[0].levelDb, 3f)
        assertEquals("level step 1", 6.02f, result.modes[0].levelDb - result.modes[1].levelDb, 3f)
        assertEquals("level step 2", 6.02f, result.modes[1].levelDb - result.modes[2].levelDb, 3f)
        // The resonance skirts lift the low percentile above the pure white-noise level
        // (whiteNoiseBinDb(0.005^2, 32768) = -83.4 dBFS), so only a range is asserted.
        assertTrue(
            "noise floor ${result.noiseFloorDb}",
            result.noiseFloorDb in -83f..-78f,
        )
    }

    @Test
    fun pureNoiseHasNoModes() {
        val signal = noise(15 * sampleRate, 0.1f, 7L)
        val result = RoomModes.analyze(signal, sampleRate, RoomModeOptions(fftSize = 16384))
        assertEquals("modes in white noise", 0, result.modeCount)
        assertEquals(
            "noise floor",
            whiteNoiseBinDb(0.01f, 16384),
            result.noiseFloorDb,
            2.5f,
        )
        assertEquals(8193, result.averagedSpectrumDb.size)
    }

    @Test
    fun lowProminenceBumpIsFilteredUnlessThresholdIsLowered() {
        val n = 16 * sampleRate
        val signal = mix(
            // Broad pedestal (Q = 1 at 100 Hz) with a narrow resonance (Q = 60) sitting ~3 dB
            // on top, so the merged bump is dominated by the narrow resonance's main lobe.
            resonate(noise(n, 0.1f, 11L), 100f, 1f),
            resonate(noise(n, 0.1414f, 12L), 100f, 60f),
            noise(n, 0.001f, 13L),
        )
        val base = RoomModeOptions(fftSize = 32768, minLevelAboveNoiseDb = 0f)
        val strict = RoomModes.analyze(signal, sampleRate, base.copy(minProminenceDb = 8f))
        val relaxed = RoomModes.analyze(signal, sampleRate, base.copy(minProminenceDb = 3f))
        assertTrue(
            "strict should reject the merged 100 Hz bump: ${strict.modes}",
            strict.modes.none { abs(it.frequencyHz - 100f) <= 4f },
        )
        val bump = relaxed.modes.firstOrNull { abs(it.frequencyHz - 100f) <= 4f }
        assertNotNull("relaxed should keep the 100 Hz bump: ${relaxed.modes}", bump)
        // Pedestal (variance 0.01) + narrow resonance (variance 0.02) both peak at their
        // per-bin broadband level, so the combined peak reads the level of variance 0.03.
        val combinedDb = whiteNoiseBinDb(0.03f, 32768)
        assertEquals("bump level", combinedDb, bump!!.levelDb, 3f)
    }

    @Test
    fun peakBelowNoiseFloorMarginIsFiltered() {
        val n = 12 * sampleRate
        val signal = mix(
            resonate(noise(n, 0.1f, 21L), 60f, 8f),
            resonate(noise(n, 0.012f, 22L), 150f, 10f),
            noise(n, 0.005f, 23L),
        )
        val strict = RoomModes.analyze(signal, sampleRate, RoomModeOptions(fftSize = 32768))
        assertEquals("default options keep only the loud mode", 1, strict.modeCount)
        assertTrue(abs(strict.modes[0].frequencyHz - 60f) <= 2f * strict.binWidthHz)
        val relaxed = RoomModes.analyze(
            signal,
            sampleRate,
            RoomModeOptions(
                fftSize = 32768,
                minLevelAboveNoiseDb = 4f,
                minProminenceDb = 3f,
            ),
        )
        assertEquals("relaxed options keep both modes: ${relaxed.modes}", 2, relaxed.modeCount)
        assertTrue(abs(relaxed.modes[1].frequencyHz - 150f) <= 2f * relaxed.binWidthHz)
    }

    @Test
    fun interpolatesPeakFrequencyBetweenBins() {
        val fftSize = 16384
        val frame = lorentzianFrame(fftSize, listOf(Peak(f0 = 100.35f, q = 6f, peakDb = -6f)))
        val accumulator = RoomModeAccumulator(sampleRate, RoomModeOptions(fftSize = fftSize))
        try {
            assertTrue(accumulator.addSpectrum(frame))
            val result = accumulator.analyze()
            assertEquals("one mode: ${result.modes}", 1, result.modeCount)
            val mode = result.modes[0]
            val binWidth = result.binWidthHz
            assertTrue(
                "refined frequency ${mode.frequencyHz} vs 100.35",
                abs(mode.frequencyHz - 100.35f) <= 0.7f,
            )
            assertTrue(
                "frequency must move off the nearest bin ${100.35f / binWidth}",
                abs(mode.frequencyHz - 99.609f) >= 0.3f,
            )
            assertEquals("vertex level", -6f, mode.levelDb, 1f)
            assertNotNull(mode.q)
            assertTrue("Q=${mode.q} vs 6", abs(mode.q!! - 6f) <= 1.5f)
            assertNotNull(mode.bandwidthHz)
            val expectedBandwidth = 100.35f / 6f
            assertTrue(
                "bandwidth ${mode.bandwidthHz} vs $expectedBandwidth",
                abs(mode.bandwidthHz!! - expectedBandwidth) <= expectedBandwidth * 0.25f,
            )
            assertFalse("16.7 Hz is wider than 3 bins", mode.resolutionLimited)
            // The Lorentzian 1/f^2 tails lift the band percentile well above the -60 dB floor.
            assertTrue(
                "noise floor ${result.noiseFloorDb}",
                result.noiseFloorDb in -36f..-26f,
            )
        } finally {
            accumulator.close()
        }
    }

    @Test
    fun flagsResolutionLimitedHighQPeaks() {
        val fftSize = 32768
        val frame = lorentzianFrame(
            fftSize,
            listOf(
                Peak(f0 = 100f, q = 5f, peakDb = -10f),
                Peak(f0 = 150f, q = 40f, peakDb = -6f),
            ),
        )
        val accumulator = RoomModeAccumulator(sampleRate, RoomModeOptions(fftSize = fftSize))
        try {
            assertTrue(accumulator.addSpectrum(frame))
            val result = accumulator.analyze()
            assertEquals("two modes: ${result.modes}", 2, result.modeCount)
            val broad = result.modes[0]
            val narrow = result.modes[1]
            assertTrue("broad Q=${broad.q}", abs(broad.q!! - 5f) <= 1.25f)
            assertFalse("broad mode is not resolution limited", broad.resolutionLimited)
            assertTrue("narrow Q=${narrow.q}", abs(narrow.q!! - 40f) <= 10f)
            assertTrue("narrow mode bandwidth is 2.6 bins", narrow.resolutionLimited)
        } finally {
            accumulator.close()
        }
    }

    @Test
    fun addSpectrumRejectsNonUniformMismatchedAndPartialFrames() {
        val fftSize = 16384
        val binCount = fftSize / 2 + 1
        val accumulator = RoomModeAccumulator(sampleRate, RoomModeOptions(fftSize = fftSize))
        try {
            val nonUniform = SpectrumFrame(
                sampleRate = sampleRate,
                fftSize = 0,
                binsDb = FloatArray(10) { -80f },
                timestampMs = 0L,
                binFrequenciesHz = FloatArray(10) { 20f + it * 10f },
            )
            assertFalse("non-uniform", accumulator.addSpectrum(nonUniform))
            val otherRate = SpectrumFrame(44100, fftSize, FloatArray(binCount), 0L)
            assertFalse("different sample rate", accumulator.addSpectrum(otherRate))
            val otherSize = SpectrumFrame(sampleRate, 8192, FloatArray(4097), 0L)
            assertFalse("different fft size", accumulator.addSpectrum(otherSize))
            val shortBins = SpectrumFrame(sampleRate, fftSize, FloatArray(100), 0L)
            assertFalse("wrong bin count", accumulator.addSpectrum(shortBins))
            val partial = SpectrumFrame(
                sampleRate = sampleRate,
                fftSize = fftSize,
                binsDb = FloatArray(binCount) { -80f },
                timestampMs = 0L,
                computedRange = 4..(binCount - 5),
            )
            assertFalse("partial frame", accumulator.addSpectrum(partial))
            assertEquals("nothing accumulated", 0, accumulator.segmentCount)
            val valid = SpectrumFrame(sampleRate, fftSize, FloatArray(binCount) { -80f }, 0L)
            assertTrue("valid frame", accumulator.addSpectrum(valid))
            assertEquals(1, accumulator.segmentCount)
        } finally {
            accumulator.close()
        }
    }

    @Test
    fun feedAndAddFrameProduceTheSameAverage() {
        val n = 4 * sampleRate
        val signal = noise(n, 0.05f, 31L)
        val options = RoomModeOptions(fftSize = 16384)
        val expected = RoomModeAccumulator(sampleRate, options)
        try {
            val segments = expected.addFrame(signal)
            assertEquals("batch segments", 22, segments)
            val batch = expected.analyze()
            for (chunk in intArrayOf(1000, 777, 16384)) {
                val streamed = RoomModeAccumulator(sampleRate, options)
                try {
                    var total = 0
                    var offset = 0
                    while (offset < signal.size) {
                        val count = minOf(chunk, signal.size - offset)
                        total += streamed.feed(signal, offset, count)
                        offset += count
                    }
                    assertEquals("segments with chunk $chunk", segments, total)
                    val result = streamed.analyze()
                    assertEquals(segments, result.segmentCount)
                    for (k in batch.averagedSpectrumDb.indices) {
                        assertEquals(
                            "bin $k with chunk $chunk",
                            batch.averagedSpectrumDb[k],
                            result.averagedSpectrumDb[k],
                            1e-3f,
                        )
                    }
                } finally {
                    streamed.close()
                }
            }
            // feed(offset, count) matches addFrame on the same slice.
            val sliced = RoomModeAccumulator(sampleRate, options)
            try {
                val fromFeed = sliced.feed(signal, 100, 50000)
                val fromSlice = expected.addFrame(signal.copyOfRange(100, 50100))
                assertEquals(5, fromFeed)
                assertEquals(fromFeed, fromSlice)
            } finally {
                sliced.close()
            }
        } finally {
            expected.close()
        }
    }

    @Test
    fun averagesFramesFromDifferentPositions() {
        val n = 8 * sampleRate
        val positionA = mix(resonate(noise(n, 0.1f, 41L), 60f, 10f), noise(n, 0.005f, 42L))
        val positionB = mix(resonate(noise(n, 0.1f, 43L), 100f, 10f), noise(n, 0.005f, 44L))
        val accumulator = RoomModeAccumulator(sampleRate, RoomModeOptions(fftSize = 32768))
        try {
            assertEquals(22, accumulator.addFrame(positionA))
            assertEquals(22, accumulator.addFrame(positionB))
            assertEquals(44, accumulator.segmentCount)
            val result = accumulator.analyze()
            assertEquals("modes from both positions: ${result.modes}", 2, result.modeCount)
            assertTrue(abs(result.modes[0].frequencyHz - 60f) <= 2f * result.binWidthHz)
            assertTrue(abs(result.modes[1].frequencyHz - 100f) <= 2f * result.binWidthHz)
            // Each position contributes half the power, so peaks and noise floor drop 3 dB.
            val peak = whiteNoiseBinDb(0.01f, 32768) - 3.01f
            assertEquals("averaged peak", peak, result.modes[0].levelDb, 3f)
            assertEquals(
                "averaged noise floor",
                whiteNoiseBinDb(0.005f * 0.005f, 32768),
                result.noiseFloorDb,
                2.5f,
            )
            assertTrue("Q(60)=${result.modes[0].q}", abs(result.modes[0].q!! - 10f) <= 2.5f)
            assertTrue("Q(100)=${result.modes[1].q}", abs(result.modes[1].q!! - 10f) <= 2.5f)
        } finally {
            accumulator.close()
        }
    }

    @Test
    fun analyzeWithoutSegmentsIsEmptyAndResetClears() {
        val accumulator = RoomModeAccumulator(sampleRate, RoomModeOptions(fftSize = 16384))
        try {
            val empty = accumulator.analyze()
            assertEquals(0, empty.modeCount)
            assertTrue("noise floor is NaN", empty.noiseFloorDb.isNaN())
            assertEquals(0, empty.segmentCount)
            assertEquals(0, empty.averagedSpectrumDb.size)
            accumulator.addFrame(noise(2 * sampleRate, 0.1f, 51L))
            assertTrue(accumulator.segmentCount > 0)
            accumulator.reset()
            assertEquals(0, accumulator.segmentCount)
            assertEquals(0, accumulator.analyze().modeCount)
            assertTrue(accumulator.analyze().averagedSpectrumDb.isEmpty())
        } finally {
            accumulator.close()
        }
    }

    @Test
    fun rejectsShortFramesAndInvalidFeedRanges() {
        val accumulator = RoomModeAccumulator(sampleRate, RoomModeOptions(fftSize = 16384))
        try {
            try {
                accumulator.addFrame(FloatArray(16383))
                fail("addFrame should require at least fftSize samples")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
            assertEquals(0, accumulator.feed(FloatArray(0)))
            assertEquals(0, accumulator.feed(FloatArray(100), 10, 50))
            assertEquals(0, accumulator.segmentCount)
            try {
                accumulator.feed(FloatArray(100), 60, 50)
                fail("offset + count past the end must be rejected")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
            try {
                accumulator.feed(FloatArray(100), -1, 10)
                fail("negative offset must be rejected")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        } finally {
            accumulator.close()
        }
    }

    @Test
    fun optionsAndAccumulatorAreValidated() {
        val invalid = listOf<() -> Unit>(
            { RoomModeOptions(fftSize = 1000) },
            { RoomModeOptions(fftSize = 4) },
            { RoomModeOptions(overlapFraction = 0.95f) },
            { RoomModeOptions(overlapFraction = -0.1f) },
            { RoomModeOptions(searchMinHz = 0f) },
            { RoomModeOptions(searchMinHz = 200f, searchMaxHz = 200f) },
            { RoomModeOptions(minProminenceDb = -1f) },
            { RoomModeOptions(prominenceNeighborhoodHz = 0f) },
            { RoomModeOptions(minLevelAboveNoiseDb = -1f) },
            { RoomModeOptions(maxModes = 0) },
            { RoomModeAccumulator(0) },
            { RoomModeAccumulator(480, RoomModeOptions(searchMaxHz = 300f)) },
        )
        for (block in invalid) {
            try {
                block()
                fail("expected IllegalArgumentException for $block")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun capsModeCountAndOrdersByFrequencyAndLevel() {
        val fftSize = 16384
        val frame = lorentzianFrame(
            fftSize,
            listOf(
                Peak(40f, 8f, -10f),
                Peak(100f, 8f, -14f),
                Peak(160f, 8f, -8f),
                Peak(220f, 8f, -12f),
                Peak(280f, 8f, -16f),
            ),
        )
        val accumulator = RoomModeAccumulator(
            sampleRate,
            RoomModeOptions(
                fftSize = fftSize,
                maxModes = 3,
                minProminenceDb = 1f,
                prominenceNeighborhoodHz = 25f,
                minLevelAboveNoiseDb = 0f,
            ),
        )
        try {
            assertTrue(accumulator.addSpectrum(frame))
            val result = accumulator.analyze()
            assertEquals("capped mode count", 3, result.modeCount)
            val freqs = result.modes.map { it.frequencyHz }
            assertTrue("frequency ascending: $freqs", freqs.zipWithNext().all { it.first < it.second })
            val expected = listOf(40f, 160f, 220f)
            for (i in 0..2) {
                assertTrue(
                    "selected mode ${freqs[i]} vs ${expected[i]}",
                    abs(freqs[i] - expected[i]) <= 1f,
                )
            }
            val byLevel = result.modesByLevel()
            assertEquals(
                "level descending",
                listOf(160f, 40f, 220f),
                byLevel.map { Math.round(it.frequencyHz / 10f) * 10f },
            )
            assertTrue(byLevel[0].levelDb >= byLevel[1].levelDb)
            assertTrue(byLevel[1].levelDb >= byLevel[2].levelDb)
            assertEquals(fftSize / 2 + 1, result.averagedSpectrumDb.size)
            assertEquals(sampleRate.toFloat() / fftSize, result.binWidthHz, 1e-6f)
        } finally {
            accumulator.close()
        }
    }
}
