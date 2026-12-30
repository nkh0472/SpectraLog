package dev.spectralog.core.acoustics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

class Rt60AnalyzerTest {
    private val sampleRate = 48_000

    private fun decayNoise(
        t60Seconds: Float,
        seconds: Float,
        rate: Int = sampleRate,
        seed: Long = 7L,
        amplitude: Float = 0.1f,
        noiseRms: Float = 0f,
        noiseSeed: Long = 99L,
        n: Int = (seconds * rate).toInt(),
    ): FloatArray {
        val rng = Random(seed)
        val noiseRng = Random(noiseSeed)
        val tau = t60Seconds / (3.0 * ln(10.0))
        val out = FloatArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            var v = rng.nextGaussian() * amplitude * exp(-t / tau)
            if (noiseRms > 0f) v += noiseRng.nextGaussian() * noiseRms
            out[i] = v.toFloat()
        }
        return out
    }

    private fun within(value: Float?, expected: Float, toleranceFraction: Float): Boolean {
        if (value == null) return false
        return abs(value - expected) <= expected * toleranceFraction
    }

    @Test
    fun analyzesKnownBroadbandDecayForAllOctaveBands() {
        val t60 = 0.8f
        val samples = decayNoise(t60, seconds = 4.0f)
        val result = Rt60Analyzer.analyze(samples, sampleRate)

        assertEquals(6, result.bands.size)
        assertEquals(listOf(125f, 250f, 500f, 1000f, 2000f, 4000f), result.bands.map { it.centerHz })
        assertFalse(result.startDetected.not())
        for (band in result.bands) {
            assertTrue("${band.centerHz} Hz should be available", band.available)
            assertNotNull("${band.centerHz} Hz T30", band.t30Seconds)
            assertTrue(
                "${band.centerHz} Hz T30=${band.t30Seconds}",
                within(band.t30Seconds, t60, 0.2f),
            )
            assertTrue(
                "${band.centerHz} Hz T20=${band.t20Seconds}",
                within(band.t20Seconds, t60, 0.2f),
            )
            assertTrue(
                "${band.centerHz} Hz EDT=${band.edtSeconds}",
                within(band.edtSeconds, t60, 0.25f),
            )
            assertTrue("${band.centerHz} Hz R2", (band.t30RSquared ?: 0f) > 0.9f)
            assertTrue("${band.centerHz} Hz EDT R2", (band.edtRSquared ?: 0f) > 0.9f)
            assertTrue("${band.centerHz} Hz range", band.decayRangeDb > 35f)
            assertTrue("${band.centerHz} Hz noise floor", (band.noiseFloorDb ?: -200f) < -40f)
        }
    }

    @Test
    fun reportsBandEdgesAndBandLookup() {
        val result = Rt60Analyzer.analyze(decayNoise(0.6f, 3f), sampleRate, startSample = 0)
        val band = result.band(1000f)
        assertNotNull(band)
        assertEquals(1000f / kotlin.math.sqrt(2f), band!!.lowerHz, 0.01f)
        assertEquals(1000f * kotlin.math.sqrt(2f), band.upperHz, 0.01f)
        assertNull(result.band(123f))
        assertTrue(result.startDetected.not())
        assertEquals(0, result.startSample)
    }

    @Test
    fun explicitStartSampleRecoversDecayAfterLoudBurst() {
        val burstSamples = (0.3f * sampleRate).toInt()
        val burstRng = Random(1234L)
        val burst = FloatArray(burstSamples) { (burstRng.nextGaussian() * 0.3).toFloat() }
        val decay = decayNoise(0.5f, seconds = 2.5f, amplitude = 0.05f)
        val samples = burst + decay

        val result = Rt60Analyzer.analyze(samples, sampleRate, startSample = burstSamples)
        assertEquals(burstSamples, result.startSample)
        assertTrue(result.startDetected.not())
        val band = result.band(1000f)!!
        assertTrue("T30=${band.t30Seconds}", within(band.t30Seconds, 0.5f, 0.2f))
        assertTrue("T20=${band.t20Seconds}", within(band.t20Seconds, 0.5f, 0.2f))
    }

    @Test
    fun autoDetectsEndOfExcitationBurst() {
        val leadInSamples = (0.2f * sampleRate).toInt()
        val burstSamples = (0.25f * sampleRate).toInt()
        val rng = Random(4321L)
        val burst = FloatArray(burstSamples) { (rng.nextGaussian() * 0.25).toFloat() }
        val decay = decayNoise(0.5f, seconds = 2.0f, amplitude = 0.05f)
        val samples = FloatArray(leadInSamples) + burst + decay
        val excitationEnd = leadInSamples + burstSamples

        val result = Rt60Analyzer.analyze(samples, sampleRate)
        assertTrue(result.startDetected)
        // Start should land at the end of the excitation, within a couple of 10 ms blocks.
        assertTrue(
            "start=${result.startSample} expected≈$excitationEnd",
            abs(result.startSample - excitationEnd) <= 2 * (0.01f * sampleRate).toInt(),
        )
        val band = result.band(1000f)!!
        assertTrue("T30=${band.t30Seconds}", within(band.t30Seconds, 0.5f, 0.2f))
        assertTrue("EDT=${band.edtSeconds}", within(band.edtSeconds, 0.5f, 0.25f))
    }

    @Test
    fun silentRecordingYieldsUnavailableBands() {
        val samples = FloatArray(sampleRate)
        val result = Rt60Analyzer.analyze(samples, sampleRate)
        assertEquals(0, result.startSample)
        for (band in result.bands) {
            assertFalse("${band.centerHz} Hz should be unavailable", band.available)
            assertNull(band.t20Seconds)
            assertNull(band.t30Seconds)
            assertNull(band.edtSeconds)
            assertEquals(0f, band.decayRangeDb, 0f)
        }
    }

    @Test
    fun emptyRecordingYieldsUnavailableBands() {
        val result = Rt60Analyzer.analyze(FloatArray(0), sampleRate)
        assertEquals(6, result.bands.size)
        assertEquals(0, result.startSample)
        assertTrue(result.bands.none { it.available })
        assertNull(result.band(500f)!!.t20Seconds)
    }

    @Test
    fun stationaryNoiseIsRejectedAsNoDecay() {
        val rng = Random(555L)
        val samples = FloatArray(sampleRate * 3) { (rng.nextGaussian() * 0.05).toFloat() }
        val result = Rt60Analyzer.analyze(samples, sampleRate, startSample = 0)
        for (band in result.bands) {
            assertFalse("${band.centerHz} Hz should be unavailable", band.available)
            assertNull(band.t30Seconds)
            assertNull(band.t20Seconds)
            assertNull(band.edtSeconds)
            val noise = band.noiseFloorDb
            assertNotNull("${band.centerHz} Hz noise floor", noise)
            assertTrue("${band.centerHz} Hz noise plateau≈0 dB, was $noise", noise!! > -3f)
        }
        // Auto-detected start for stationary noise lands at the end of the recording (no decay).
        val auto = Rt60Analyzer.analyze(samples, sampleRate)
        assertTrue(auto.startSample >= samples.size - (0.011f * sampleRate).toInt())
    }

    @Test
    fun insufficientDynamicRangeRejectsLongFits() {
        val samples = decayNoise(0.4f, seconds = 0.1f)
        val result = Rt60Analyzer.analyze(
            samples,
            sampleRate,
            startSample = 0,
            options = Rt60Options(minSnrAboveNoiseDb = 0f),
        )
        for (band in result.bands) {
            // 0.1 s of a 0.4 s decay is only ~15 dB of dynamic range.
            assertNull("${band.centerHz} Hz T30 needs 35 dB", band.t30Seconds)
            assertNull("${band.centerHz} Hz T20 needs 25 dB", band.t20Seconds)
            assertTrue("${band.centerHz} Hz range=${band.decayRangeDb}", band.decayRangeDb in 1f..20f)
        }
        // EDT may still be available when the first 10 dB are reached; if so it must match the
        // nominal decay.
        val mid = result.band(1000f)!!
        assertTrue(
            "1 kHz EDT=${mid.edtSeconds}",
            mid.edtSeconds == null || within(mid.edtSeconds, 0.4f, 0.35f),
        )
    }

    @Test
    fun highNoiseFloorRejectsFits() {
        // Noise at -46 dB relative to the start adds a plateau that blocks the long fits.
        val samples = decayNoise(0.5f, seconds = 1.2f, amplitude = 0.1f, noiseRms = 0.0005f)
        val result = Rt60Analyzer.analyze(samples, sampleRate, startSample = 0)
        val band = result.band(1000f)!!
        assertNull("noise-limited T30", band.t30Seconds)
        assertNull("noise-limited T20", band.t20Seconds)
        assertNotNull("EDT above the noise plateau", band.edtSeconds)
        assertTrue("EDT=${band.edtSeconds}", within(band.edtSeconds, 0.5f, 0.25f))
        assertNotNull("noise plateau", band.noiseFloorDb)
        assertTrue("range=${band.decayRangeDb}", band.decayRangeDb in 25f..35f)
        val untouched = Rt60Analyzer.analyze(
            samples,
            sampleRate,
            startSample = 0,
            options = Rt60Options(minSnrAboveNoiseDb = 0f),
        )
        val relaxed = untouched.band(1000f)!!
        assertNotNull("relaxed T20", relaxed.t20Seconds)
        assertTrue("relaxed T20=${relaxed.t20Seconds}", within(relaxed.t20Seconds, 0.5f, 0.3f))
    }

    @Test
    fun bandsAboveNyquistAreUnavailable() {
        val lowRate = 8_000
        val samples = decayNoise(0.5f, seconds = 2.0f, rate = lowRate)
        val result = Rt60Analyzer.analyze(samples, lowRate, startSample = 0)
        val band4k = result.band(4000f)!!
        assertFalse(band4k.available)
        assertNull(band4k.t30Seconds)
        val band1k = result.band(1000f)!!
        assertTrue(band1k.available)
        assertTrue(
            "1000 Hz at 8 kHz: T30=${band1k.t30Seconds} T20=${band1k.t20Seconds} EDT=${band1k.edtSeconds}",
            within(band1k.t30Seconds, 0.5f, 0.25f),
        )
    }

    @Test
    fun startSampleIsClampedIntoRecording() {
        val samples = decayNoise(0.5f, seconds = 1.0f)
        val result = Rt60Analyzer.analyze(samples, sampleRate, startSample = samples.size + 100)
        assertEquals(samples.size, result.startSample)
        assertTrue(result.bands.none { it.available })

        val negative = Rt60Analyzer.analyze(samples, sampleRate, startSample = -5)
        assertEquals(0, negative.startSample)
        assertTrue(negative.band(1000f)!!.available)
    }

    @Test
    fun rejectsInvalidSampleRateAndOptions() {
        val badRate = runCatching { Rt60Analyzer.analyze(FloatArray(10), 0) }.exceptionOrNull()
        assertTrue(badRate is IllegalArgumentException)
        val badOptions = runCatching { Rt60Options(noiseTailFraction = 0.9f) }.exceptionOrNull()
        assertTrue(badOptions is IllegalArgumentException)
        val emptyBands = runCatching { Rt60Options(bandCentersHz = emptyList()) }.exceptionOrNull()
        assertTrue(emptyBands is IllegalArgumentException)
    }

    @Test
    fun customBandListIsHonoured() {
        val samples = decayNoise(0.6f, seconds = 3.0f)
        val options = Rt60Options(bandCentersHz = listOf(500f, 2000f))
        val result = Rt60Analyzer.analyze(samples, sampleRate, startSample = 0, options = options)
        assertEquals(listOf(500f, 2000f), result.bands.map { it.centerHz })
        for (band in result.bands) {
            assertTrue("${band.centerHz} Hz T30", within(band.t30Seconds, 0.6f, 0.25f))
        }
    }
}
