package dev.spectralog.core.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class BandPowerIntegratorTest {
    @Test
    fun integratedBandLevelMatchesRmsOfToneAcrossWindows() {
        val sampleRate = 48000
        val fftSize = 8192
        val amplitude = 0.5
        val frequencyHz = 1000.0
        val minHz = (1000.0 * 2.0.pow(-1.0 / 6.0)).toFloat()
        val maxHz = (1000.0 * 2.0.pow(1.0 / 6.0)).toFloat()
        val expectedDbfs = 20.0 * log10(amplitude) - 3.0103
        val samples = sineSamples(fftSize, sampleRate, frequencyHz, amplitude)
        for (window in listOf(
            WindowFunction.RECTANGULAR,
            WindowFunction.VON_HANN,
            WindowFunction.HAMMING,
            WindowFunction.BLACKMAN,
            WindowFunction.FLAT_TOP,
        )) {
            val frame = SpectrumAnalyzer(
                sampleRate = sampleRate,
                fftSize = fftSize,
                window = window,
                subtractDc = true,
            ).use { it.analyze(samples, 0L) }
            val level = BandPowerIntegrator.integrateBand(frame, window, minHz, maxHz)
            val label = "window $window"
            assertTrue("$label has a level", level.hasLevel)
            assertNotNull(level.dbfs)
            assertEquals(label, expectedDbfs, level.dbfs!!.toDouble(), 0.15)
            assertEquals(minHz, level.minHz, 0f)
            assertEquals(maxHz, level.maxHz, 0f)
            assertTrue("$label uses bins", level.binCount > 0)
            assertEquals(1000f, level.centerHz, 0.01f)
        }
    }

    @Test
    fun fsIntegratedToneReadsThreeDecibelsBelowRbjMethod() {
        val sampleRate = 48000
        val amplitude = 0.25
        val frequencyHz = 1000f
        val amplitudeDb = 20.0 * log10(amplitude)

        val rbjFrame = ThirdOctave.create(sampleRate).use { rbj ->
            feedSineRbj(rbj, sampleRate, frequencyHz, amplitude, seconds = 2.0)
        }
        val centreIndex = rbjFrame.binFrequenciesHz!!.indexOfFirst { it == 1000f }
        assertTrue(centreIndex >= 0)
        val rbjDb = rbjFrame.binsDb[centreIndex].toDouble()

        val fftSize = 8192
        val fftFrame = SpectrumAnalyzer(
            sampleRate = sampleRate,
            fftSize = fftSize,
            window = WindowFunction.VON_HANN,
            subtractDc = true,
        ).use { it.analyze(sineSamples(fftSize, sampleRate, 1000.0, amplitude), 0L) }
        val band = BandPowerIntegrator
            .thirdOctaveBands(fftFrame, WindowFunction.VON_HANN)
            .first { it.centerHz == 1000f }
        assertTrue(band.hasLevel)
        val fftDb = band.dbfs!!.toDouble()

        assertEquals("RBJ amplitude-style convention", amplitudeDb, rbjDb, 0.35)
        assertEquals("FFT RMS convention", amplitudeDb - 3.0103, fftDb, 0.15)
        assertEquals(
            "RBJ reports the sine 3.01 dB above the FFT-integrated level",
            3.0103,
            rbjDb - fftDb,
            0.5,
        )
    }

    @Test
    fun customBandSumsRmsPowerOverEnbw() {
        // fs=8000, N=8: bin centres are 0, 1000, 2000, 3000, 4000 Hz.
        val bins = floatArrayOf(-200f, -20f, -20f, -80f, -80f)
        val original = bins.copyOf()
        val frame = SpectrumFrame(sampleRate = 8000, fftSize = 8, binsDb = bins, timestampMs = 0L)

        val rectangular = BandPowerIntegrator.integrateBand(
            frame,
            WindowFunction.RECTANGULAR,
            1000f,
            2000f,
        )
        assertEquals(2, rectangular.binCount)
        assertEquals(-20.0, rectangular.dbfs!!.toDouble(), 1e-4)
        assertEquals(sqrt(1000.0 * 2000.0).toFloat(), rectangular.centerHz, 0.01f)

        val vonHann = BandPowerIntegrator.integrateBand(frame, WindowFunction.VON_HANN, 1000f, 2000f)
        val expectedHann = 10.0 * log10(
            (2.0 * (10.0.pow(-20.0 / 10.0) / 2.0)) / enbwBins(WindowFunction.VON_HANN, 8),
        )
        assertEquals(expectedHann, vonHann.dbfs!!.toDouble(), 1e-4)
        assertTrue(rectangular.dbfs > vonHann.dbfs)
        assertArrayEquals(original, frame.binsDb, 0f)
    }

    @Test
    fun thirdOctaveBandsMatchRbjCentreGridAndEdges() {
        val sampleRate = 48000
        val fftSize = 4096
        val frame = SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = FloatArray(fftSize / 2 + 1) { -60f },
            timestampMs = 0L,
        )
        val bands = BandPowerIntegrator.thirdOctaveBands(frame, WindowFunction.VON_HANN)
        val expectedCentres = ThirdOctave.NOMINAL_CENTERS_HZ.toList()
        assertEquals(expectedCentres, bands.map { it.centerHz })
        assertEquals(ThirdOctave.centerFrequencies(sampleRate).toList(), bands.map { it.centerHz })

        val nyquist = sampleRate / 2f
        for (band in bands) {
            val low = (band.centerHz.toDouble() * 2.0.pow(-1.0 / 6.0)).toFloat()
            val high = minOf((band.centerHz.toDouble() * 2.0.pow(1.0 / 6.0)).toFloat(), nyquist)
            assertEquals("minHz for ${band.centerHz}", low, band.minHz, 0.02f)
            assertEquals("maxHz for ${band.centerHz}", high, band.maxHz, 0.02f)
        }

        val hub = bands.first { it.centerHz == 1000f }
        assertTrue(hub.hasLevel)
        assertTrue(hub.binCount > 0)

        // The 20 Hz band has no bin centre at fs=48000, N=4096, so it must report
        // a null level with zero bins instead of -160 dB or an exception.
        val lowest = bands.first { it.centerHz == 20f }
        assertFalse(lowest.hasLevel)
        assertNull(lowest.dbfs)
        assertEquals(0, lowest.binCount)
    }

    @Test
    fun thirdOctaveBandsClipAtNyquistAndSkipBandsAboveIt() {
        val sampleRate = 8000
        val fftSize = 1024
        val frame = SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = FloatArray(fftSize / 2 + 1) { -60f },
            timestampMs = 0L,
        )
        val nyquist = sampleRate / 2f

        val bands = BandPowerIntegrator.thirdOctaveBands(frame, WindowFunction.VON_HANN, maxCenterHz = 5000f)
        assertFalse(bands.any { it.centerHz == 5000f })
        val last = bands.last()
        assertEquals(4000f, last.centerHz, 0f)
        assertEquals(nyquist, last.maxHz, 0f)
        assertEquals((4000.0 * 2.0.pow(-1.0 / 6.0)).toFloat(), last.minHz, 0.05f)

        val defaultBands = BandPowerIntegrator.thirdOctaveBands(frame, WindowFunction.VON_HANN)
        assertEquals(ThirdOctave.centerFrequencies(sampleRate).toList(), defaultBands.map { it.centerHz })
        assertEquals(3150f, defaultBands.last().centerHz, 0f)
    }

    @Test
    fun whiteNoiseBandLevelIsComparableAcrossFftSizeSampleRateAndWindow() {
        val psdLinear = 1e-7
        val minHz = 500f
        val maxHz = 8000f
        val expectedDbfs = 10.0 * log10(psdLinear * (maxHz - minHz).toDouble())
        val random = Random(987654321)
        for (window in listOf(WindowFunction.RECTANGULAR, WindowFunction.VON_HANN)) {
            for (fftSize in intArrayOf(1024, 4096)) {
                for (sampleRate in intArrayOf(48000, 96000)) {
                    val variance = psdLinear * sampleRate / 2.0
                    val frame = averagedNoiseFrame(
                        random = random,
                        sampleRate = sampleRate,
                        fftSize = fftSize,
                        window = window,
                        variance = variance,
                        frames = 16,
                    )
                    val level = BandPowerIntegrator.integrateBand(frame, window, minHz, maxHz)
                    val label = "$window N=$fftSize fs=$sampleRate"
                    assertTrue("has level for $label", level.hasLevel)
                    assertEquals("band level for $label", expectedDbfs, level.dbfs!!.toDouble(), 0.75)
                    assertTrue("uses bins for $label", level.binCount > 0)
                }
            }
        }
    }

    @Test
    fun noBinInBandReturnsNullLevel() {
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 1024,
            binsDb = FloatArray(1024 / 2 + 1) { -60f },
            timestampMs = 0L,
        )
        val aboveNyquist = BandPowerIntegrator.integrateBand(frame, WindowFunction.VON_HANN, 30000f, 40000f)
        assertNull(aboveNyquist.dbfs)
        assertFalse(aboveNyquist.hasLevel)
        assertEquals(0, aboveNyquist.binCount)

        val reversed = BandPowerIntegrator.integrateBand(frame, WindowFunction.VON_HANN, 1000f, 500f)
        assertNull(reversed.dbfs)
        assertEquals(0, reversed.binCount)

        val nanEdges = BandPowerIntegrator.integrateBand(frame, WindowFunction.VON_HANN, Float.NaN, 1000f)
        assertNull(nanEdges.dbfs)
        assertEquals(0, nanEdges.binCount)
    }

    @Test
    fun inclusiveBinCentreEdgesAreRespected() {
        val sampleRate = 48000
        val fftSize = 1024
        val binWidth = sampleRate.toFloat() / fftSize
        val bins = FloatArray(fftSize / 2 + 1) { -100f }
        bins[22] = -10f
        val frame = SpectrumFrame(sampleRate = sampleRate, fftSize = fftSize, binsDb = bins, timestampMs = 0L)
        val centre = 22 * binWidth

        val inclusive = BandPowerIntegrator.integrateBand(
            frame,
            WindowFunction.RECTANGULAR,
            centre,
            centre,
        )
        assertEquals(1, inclusive.binCount)
        assertEquals(
            10.0 * log10(10.0.pow(-10.0 / 10.0) / 2.0),
            inclusive.dbfs!!.toDouble(),
            1e-4,
        )

        val excluding = BandPowerIntegrator.integrateBand(
            frame,
            WindowFunction.RECTANGULAR,
            centre + 0.1f,
            1100f,
        )
        assertEquals(1, excluding.binCount)
        assertEquals(
            10.0 * log10(10.0.pow(-100.0 / 10.0) / 2.0),
            excluding.dbfs!!.toDouble(),
            1e-4,
        )
    }

    @Test
    fun nonFiniteBinsAreSkipped() {
        val bins = FloatArray(513) { index ->
            when (index) {
                22 -> Float.NaN
                23 -> Float.POSITIVE_INFINITY
                else -> -60f
            }
        }
        val frame = SpectrumFrame(sampleRate = 48000, fftSize = 1024, binsDb = bins, timestampMs = 0L)

        // [1000, 1125] Hz covers bin centres 1031.25, 1078.125 and 1125 Hz: bins 22, 23, 24.
        val level = BandPowerIntegrator.integrateBand(frame, WindowFunction.VON_HANN, 1000f, 1125f)
        assertEquals(1, level.binCount)
        val expected = 10.0 * log10(
            (10.0.pow(-60.0 / 10.0) / 2.0) / enbwBins(WindowFunction.VON_HANN, 1024),
        )
        assertEquals(expected, level.dbfs!!.toDouble(), 1e-4)

        val allNonFinite = BandPowerIntegrator.integrateBand(
            frame,
            WindowFunction.VON_HANN,
            22 * (48000f / 1024) - 1f,
            22 * (48000f / 1024) + 1f,
        )
        assertFalse(allNonFinite.hasLevel)
        assertNull(allNonFinite.dbfs)
        assertEquals(0, allNonFinite.binCount)
    }

    @Test
    fun analyzerSilenceReturnsFloorLimitedBandLevel() {
        val sampleRate = 48000
        val fftSize = 4096
        val window = WindowFunction.VON_HANN
        val frame = SpectrumAnalyzer(
            sampleRate = sampleRate,
            fftSize = fftSize,
            window = window,
            subtractDc = true,
        ).use { it.analyze(FloatArray(fftSize), 0L) }
        val level = BandPowerIntegrator.integrateBand(frame, window, 500f, 8000f)
        assertTrue(level.hasLevel)
        assertTrue(level.binCount > 0)
        val expected = 10.0 * log10(
            (level.binCount * (10.0.pow(-140.0 / 10.0) / 2.0)) / enbwBins(window, fftSize),
        )
        assertEquals(expected, level.dbfs!!.toDouble(), 0.05)
    }

    @Test
    fun nonUniformAndInvalidFramesAreRejected() {
        val nonUniform = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-30f, -40f),
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(1000f, 2000f),
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        assertThrows(IllegalArgumentException::class.java) {
            BandPowerIntegrator.integrateBand(nonUniform, WindowFunction.VON_HANN, 500f, 2500f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BandPowerIntegrator.thirdOctaveBands(nonUniform, WindowFunction.VON_HANN)
        }
        val tooSmall = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 1,
            binsDb = floatArrayOf(-60f),
            timestampMs = 0L,
        )
        assertThrows(IllegalArgumentException::class.java) {
            BandPowerIntegrator.integrateBand(tooSmall, WindowFunction.VON_HANN, 0f, 24000f)
        }
    }

    private fun feedSineRbj(
        analyzer: BandSpectrumAnalyzer,
        sampleRate: Int,
        frequency: Float,
        amplitude: Double,
        seconds: Double,
    ): SpectrumFrame {
        val hop = 1200
        val total = (sampleRate * seconds).toInt()
        var sample = 0
        var frame: SpectrumFrame? = null
        while (sample < total) {
            val count = minOf(hop, total - sample)
            val input = FloatArray(count) { i ->
                (amplitude * sin(2.0 * PI * frequency * (sample + i) / sampleRate)).toFloat()
            }
            frame = analyzer.analyze(input, timestampMs = (sample * 1000L) / sampleRate)
            sample += count
        }
        return frame!!
    }

    private fun averagedNoiseFrame(
        random: Random,
        sampleRate: Int,
        fftSize: Int,
        window: WindowFunction,
        variance: Double,
        frames: Int,
    ): SpectrumFrame {
        val binCount = fftSize / 2 + 1
        val accumulatedPower = DoubleArray(binCount)
        SpectrumAnalyzer(
            sampleRate = sampleRate,
            fftSize = fftSize,
            window = window,
            subtractDc = true,
        ).use { analyzer ->
            repeat(frames) { frameIndex ->
                val frame = analyzer.analyze(noiseSamples(random, fftSize, variance), frameIndex.toLong())
                for (bin in frame.binsDb.indices) {
                    accumulatedPower[bin] += 10.0.pow(frame.binsDb[bin] / 10.0)
                }
            }
        }
        return SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = FloatArray(binCount) { bin ->
                (10.0 * log10(accumulatedPower[bin] / frames)).toFloat()
            },
            timestampMs = 0L,
        )
    }

    private fun noiseSamples(random: Random, size: Int, variance: Double): FloatArray {
        val sigma = sqrt(variance)
        return FloatArray(size) { (gaussian(random) * sigma).toFloat() }
    }

    private fun gaussian(random: Random): Double {
        val u1 = 1.0 - random.nextDouble()
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    private fun sineSamples(
        size: Int,
        sampleRate: Int,
        frequencyHz: Double,
        amplitude: Double,
    ): FloatArray = FloatArray(size) { index ->
        (amplitude * sin(2.0 * PI * frequencyHz * index / sampleRate)).toFloat()
    }
}
