package dev.spectralog.core.dsp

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

class SpectralNoiseFloorTest {
    @Test
    fun enbwOfRectangularWindowIsExactlyOneBin() {
        for (fftSize in intArrayOf(64, 1024, 4096)) {
            assertEquals(1.0, enbwBins(WindowFunction.RECTANGULAR, fftSize), 1e-9)
        }
    }

    @Test
    fun enbwMatchesKnownValuesForStandardWindows() {
        val fftSize = 4096
        assertEquals(1.5, enbwBins(WindowFunction.VON_HANN, fftSize), 0.01)
        assertEquals(1.3628, enbwBins(WindowFunction.HAMMING, fftSize), 0.01)
        assertEquals(1.7268, enbwBins(WindowFunction.BLACKMAN, fftSize), 0.01)
        assertEquals(2.0044, enbwBins(WindowFunction.BLACKMAN_HARRIS, fftSize), 0.02)
        assertEquals(3.7702, enbwBins(WindowFunction.FLAT_TOP, fftSize), 0.03)
    }

    @Test
    fun enbwRejectsInvalidFftSizes() {
        assertThrows(IllegalArgumentException::class.java) {
            enbwBins(WindowFunction.VON_HANN, 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            enbwBins(WindowFunction.RECTANGULAR, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            enbwBins(WindowFunction.VON_HANN, -16)
        }
    }

    @Test
    fun psdWhiteNoiseIsComparableAcrossFftSizeSampleRateAndWindow() {
        val psdLinear = 1e-7
        val expectedDbfsPerHz = 10.0 * log10(psdLinear)
        val random = Random(20240601)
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
                    val result = psdNoiseFloor(frame, window)
                    val label = "$window N=$fftSize fs=$sampleRate"
                    assertTrue("applicable for $label", result.applicable)
                    assertEquals(
                        "PSD for $label",
                        expectedDbfsPerHz,
                        result.dbfsPerHz!!.toDouble(),
                        0.75,
                    )
                    assertEquals(enbwBins(window, fftSize), result.enbwBins, 1e-6)
                    assertNull(result.reason)
                    assertNull(result.hint)
                    assertTrue("broadband flatness for $label", result.spectralFlatness!! > 0.15f)
                    assertTrue("occupied fraction for $label", result.occupiedFraction!! >= 0.5f)
                }
            }
        }
    }

    @Test
    fun psdFixedSampleVarianceDropsByThreeDecibelsWhenSampleRateDoubles() {
        val variance = 0.01
        val fftSize = 2048
        val window = WindowFunction.VON_HANN
        val random = Random(424242)
        val lowRate = averagedNoiseFrame(random, 48000, fftSize, window, variance, frames = 16)
        val highRate = averagedNoiseFrame(random, 96000, fftSize, window, variance, frames = 16)
        val low = psdNoiseFloor(lowRate, window)
        val high = psdNoiseFloor(highRate, window)
        assertTrue(low.applicable)
        assertTrue(high.applicable)
        val expectedLow = 10.0 * log10(2.0 * variance / 48000.0)
        val expectedHigh = 10.0 * log10(2.0 * variance / 96000.0)
        assertEquals(expectedLow, low.dbfsPerHz!!.toDouble(), 0.75)
        assertEquals(expectedHigh, high.dbfsPerHz!!.toDouble(), 0.75)
        assertEquals(3.0103, low.dbfsPerHz.toDouble() - high.dbfsPerHz.toDouble(), 0.75)
    }

    @Test
    fun singleToneIsNotApplicableWithExplicitHint() {
        val sampleRate = 48000
        val fftSize = 4096
        for (window in listOf(WindowFunction.VON_HANN, WindowFunction.RECTANGULAR)) {
            for (frequency in doubleArrayOf(1000.0, 1013.3, 4000.7)) {
                val samples = sineSamples(fftSize, sampleRate, frequency, amplitude = 0.5)
                val frame = SpectrumAnalyzer(
                    sampleRate = sampleRate,
                    fftSize = fftSize,
                    window = window,
                    subtractDc = true,
                ).use { it.analyze(samples, 0L) }
                val result = psdNoiseFloor(frame, window)
                val label = "$window tone at $frequency Hz"
                assertFalse("not applicable for $label", result.applicable)
                assertNull("no PSD for $label", result.dbfsPerHz)
                assertEquals("reason for $label", PsdNoiseFloorReason.TONAL_SPECTRUM, result.reason)
                assertNotNull("hint for $label", result.hint)
                assertTrue(
                    "hint must explain the tonal rejection for $label: ${result.hint}",
                    result.hint!!.contains("tonal", ignoreCase = true) ||
                        result.hint.contains("tone", ignoreCase = true),
                )
                assertTrue("flatness for $label", result.spectralFlatness!! < 0.15f)
                assertTrue("occupied fraction for $label", result.occupiedFraction!! < 0.5f)
            }
        }
    }

    @Test
    fun nonUniformFrameIsNotApplicableWithHint() {
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-80f, -70f, -90f),
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(1000f, 2000f, 4000f),
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        val result = psdNoiseFloor(frame, WindowFunction.VON_HANN)
        assertFalse(result.applicable)
        assertNull(result.dbfsPerHz)
        assertEquals(PsdNoiseFloorReason.NOT_UNIFORM_FFT, result.reason)
        assertNotNull(result.hint)
        assertTrue(result.hint!!.contains("uniform FFT", ignoreCase = true))
        assertEquals(0, result.binCount)
        assertEquals(0.0, result.enbwBins, 0.0)
    }

    @Test
    fun invalidFftSizeIsNotApplicable() {
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 1,
            binsDb = floatArrayOf(-80f),
            timestampMs = 0L,
        )
        val result = psdNoiseFloor(frame, WindowFunction.VON_HANN)
        assertFalse(result.applicable)
        assertNull(result.dbfsPerHz)
        assertEquals(PsdNoiseFloorReason.INVALID_FFT_SIZE, result.reason)
        assertNotNull(result.hint)
        assertTrue(result.hint!!.contains("FFT size", ignoreCase = true))
    }

    @Test
    fun rangesWithNoBinCentreAreNotApplicable() {
        val frame = uniformFrame(
            sampleRate = 48000,
            fftSize = 1024,
            binsDb = FloatArray(1024 / 2 + 1) { -80f },
        )
        val ranges = listOf(
            24000f to 23999f,
            30000f to 40000f,
            Float.NaN to 1000f,
            40f to Float.NaN,
            0.01f to 0.02f,
        )
        for ((minHz, maxHz) in ranges) {
            val result = psdNoiseFloor(frame, WindowFunction.VON_HANN, minHz, maxHz)
            assertFalse("range $minHz..$maxHz", result.applicable)
            assertNull(result.dbfsPerHz)
            assertEquals(PsdNoiseFloorReason.NO_BINS, result.reason)
            assertNotNull(result.hint)
            assertTrue(result.hint!!.contains("no FFT bin centre", ignoreCase = true))
            assertEquals(0, result.binCount)
        }
    }

    @Test
    fun nonFiniteBinsAreIgnored() {
        val sampleRate = 48000
        val fftSize = 1024
        val window = WindowFunction.VON_HANN
        val clean = FloatArray(fftSize / 2 + 1) { -80f }
        val dirty = clean.copyOf()
        dirty[5] = Float.NaN
        dirty[6] = Float.POSITIVE_INFINITY
        dirty[7] = Float.NEGATIVE_INFINITY
        val cleanResult = psdNoiseFloor(uniformFrame(sampleRate, fftSize, clean), window)
        val dirtyResult = psdNoiseFloor(uniformFrame(sampleRate, fftSize, dirty), window)
        assertTrue(cleanResult.applicable)
        assertTrue(dirtyResult.applicable)
        assertEquals(cleanResult.dbfsPerHz!!.toDouble(), dirtyResult.dbfsPerHz!!.toDouble(), 1e-4)
        assertEquals(cleanResult.binCount - 3, dirtyResult.binCount)
        assertEquals(cleanResult.spectralFlatness!!, dirtyResult.spectralFlatness!!, 1e-3f)
    }

    @Test
    fun allNonFiniteBinsAreNotApplicable() {
        val bins = FloatArray(513) { if (it % 2 == 0) Float.NaN else Float.NEGATIVE_INFINITY }
        val result = psdNoiseFloor(uniformFrame(48000, 1024, bins), WindowFunction.VON_HANN)
        assertFalse(result.applicable)
        assertNull(result.dbfsPerHz)
        assertEquals(PsdNoiseFloorReason.NO_FINITE_BINS, result.reason)
        assertNotNull(result.hint)
        assertTrue(result.hint!!.contains("no finite", ignoreCase = true))
        assertEquals(0, result.binCount)
    }

    @Test
    fun zeroPowerBinsAreNotApplicable() {
        val frame = uniformFrame(48000, 1024, FloatArray(513) { -4000f })
        val result = psdNoiseFloor(frame, WindowFunction.VON_HANN)
        assertFalse(result.applicable)
        assertNull(result.dbfsPerHz)
        assertEquals(PsdNoiseFloorReason.ZERO_POWER, result.reason)
        assertTrue(result.binCount > 0)
        assertNotNull(result.hint)
        assertTrue(result.hint!!.contains("zero power", ignoreCase = true))
    }

    @Test
    fun analyzerSilenceIsFloorLimitedButApplicable() {
        val sampleRate = 48000
        val fftSize = 2048
        val window = WindowFunction.VON_HANN
        val frame = SpectrumAnalyzer(
            sampleRate = sampleRate,
            fftSize = fftSize,
            window = window,
            subtractDc = true,
        ).use { it.analyze(FloatArray(fftSize), 0L) }
        val result = psdNoiseFloor(frame, window)
        assertTrue(result.applicable)
        assertNotNull(result.dbfsPerHz)
        val enbw = enbwBins(window, fftSize)
        val floorAmplitudeDb = -140.0
        val expected = 10.0 * log10(
            0.5 * 10.0.pow(floorAmplitudeDb / 10.0) / (enbw * sampleRate.toDouble() / fftSize),
        )
        assertEquals(expected, result.dbfsPerHz!!.toDouble(), 0.05)
        assertTrue(result.spectralFlatness!! > 0.99f)
        assertTrue(result.occupiedFraction!! > 0.99f)
        assertNull(result.reason)
        assertNull(result.hint)
    }

    @Test
    fun resultInvariantsRejectInconsistentState() {
        assertThrows(IllegalArgumentException::class.java) {
            PsdNoiseFloorResult(dbfsPerHz = null, applicable = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PsdNoiseFloorResult(dbfsPerHz = -60f, applicable = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PsdNoiseFloorResult(
                dbfsPerHz = null,
                applicable = false,
                reason = PsdNoiseFloorReason.NO_BINS,
                hint = null,
            )
        }
    }

    private fun uniformFrame(
        sampleRate: Int,
        fftSize: Int,
        binsDb: FloatArray,
        timestampMs: Long = 0L,
    ): SpectrumFrame = SpectrumFrame(
        sampleRate = sampleRate,
        fftSize = fftSize,
        binsDb = binsDb,
        timestampMs = timestampMs,
    )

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
