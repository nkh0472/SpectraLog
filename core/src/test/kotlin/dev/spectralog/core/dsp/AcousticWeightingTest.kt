package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticWeightingTest {
    private val sampleRate = 48000

    private fun sine(freqHz: Double, rmsDbfs: Double, seconds: Double): FloatArray {
        val amplitude = sqrt(2.0) * 10.0.pow(rmsDbfs / 20.0)
        val samples = (sampleRate * seconds).toInt()
        return FloatArray(samples) { i ->
            (amplitude * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
        }
    }

    @Test
    fun oneKilohertzSineReadsNearZeroForAllWeightings() {
        val rms = -9.0309
        for (weighting in AcousticWeighting.entries) {
            val stats = WeightingMeter.analyze(sine(1000.0, rms, 3.0), sampleRate, weighting)
            assertEquals("$weighting first window", 3L, stats.windowCount)
            assertEquals(144000L, stats.sampleCount)
            assertEquals("$weighting leq", rms.toFloat(), stats.leqDb, 0.15f)
            // The short filter startup overshoot is real output and can add a few tenths of a dB.
            assertEquals("$weighting crest", 3.01f, stats.crestDb, 0.5f)
            assertEquals("$weighting l10", rms.toFloat(), stats.l10Db!!, 0.15f)
            assertEquals("$weighting l50", rms.toFloat(), stats.l50Db!!, 0.15f)
            assertEquals("$weighting l90", rms.toFloat(), stats.l90Db!!, 0.15f)
            assertEquals("$weighting lra", 0f, stats.lraLikeDb!!, 0.2f)
        }
    }

    @Test
    fun aAndCAttenuateLowFrequenciesLikeIecCurves() {
        val z = WeightingMeter.analyze(sine(100.0, -9.0309, 3.0), sampleRate, AcousticWeighting.Z)
        val a = WeightingMeter.analyze(sine(100.0, -9.0309, 3.0), sampleRate, AcousticWeighting.A)
        val c = WeightingMeter.analyze(sine(100.0, -9.0309, 3.0), sampleRate, AcousticWeighting.C)
        assertEquals(-19.1f, a.leqDb - z.leqDb, 0.25f)
        assertEquals(-0.3f, c.leqDb - z.leqDb, 0.2f)
    }

    @Test
    fun aAndCAttenuateTenKilohertzLikeIecCurves() {
        val z = WeightingMeter.analyze(sine(10000.0, -9.0309, 3.0), sampleRate, AcousticWeighting.Z)
        val a = WeightingMeter.analyze(sine(10000.0, -9.0309, 3.0), sampleRate, AcousticWeighting.A)
        val c = WeightingMeter.analyze(sine(10000.0, -9.0309, 3.0), sampleRate, AcousticWeighting.C)
        assertEquals(-2.5f, a.leqDb - z.leqDb, 0.8f)
        assertEquals(-4.4f, c.leqDb - z.leqDb, 0.8f)
    }

    @Test
    fun percentileLevelsAndLraLikeComeFromOneSecondWeightedWindows() {
        val levels = floatArrayOf(-60f, -50f, -40f, -30f, -20f, -15f, -10f, -6f)
        val samples = FloatArray(levels.size * sampleRate)
        for ((index, level) in levels.withIndex()) {
            val segment = sine(1000.0, level.toDouble(), 1.0)
            segment.copyInto(samples, index * sampleRate)
        }
        val stats = WeightingMeter.analyze(samples, sampleRate, AcousticWeighting.Z)
        assertEquals(8L, stats.windowCount)
        assertEquals(-10f, stats.l10Db!!, 0.11f)
        assertEquals(-30f, stats.l50Db!!, 0.11f)
        assertEquals(-60f, stats.l90Db!!, 0.11f)
        assertEquals(50f, stats.lraLikeDb!!, 0.22f)
        assertEquals(-13.07f, stats.leqDb, 0.1f)
    }

    @Test
    fun partialEmptyAndSilenceWindowsAreHandled() {
        val empty = WeightingMeter(sampleRate, AcousticWeighting.Z).snapshot()
        assertTrue(empty.leqDb.isNaN())
        assertTrue(empty.crestDb.isNaN())
        assertNull(empty.l10Db)
        assertNull(empty.lraLikeDb)
        assertEquals(0L, empty.windowCount)

        val halfSecond = WeightingMeter.analyze(sine(1000.0, -9.0309, 0.5), sampleRate, AcousticWeighting.Z)
        assertEquals(0L, halfSecond.windowCount)
        assertEquals(-9.03f, halfSecond.leqDb, 0.1f)
        assertNull(halfSecond.l10Db)

        val oneAndHalf = WeightingMeter.analyze(sine(1000.0, -9.0309, 1.5), sampleRate, AcousticWeighting.Z)
        assertEquals(1L, oneAndHalf.windowCount)
        assertNotNull(oneAndHalf.l10Db)
        assertEquals(0f, oneAndHalf.lraLikeDb!!, 0.11f)

        val silence = WeightingMeter.analyze(FloatArray(sampleRate * 2), sampleRate, AcousticWeighting.Z)
        assertEquals(-160f, silence.leqDb, 0.001f)
        assertEquals(0f, silence.crestDb, 0.001f)
        assertEquals(-160f, silence.l10Db!!, 0.11f)
        assertEquals(0f, silence.lraLikeDb!!, 0.22f)
    }

    @Test
    fun resetAndNonFiniteSamplesAreRobust() {
        val meter = WeightingMeter(sampleRate, AcousticWeighting.Z)
        meter.add(sine(1000.0, -9.0309, 1.0))
        assertEquals(1L, meter.snapshot().windowCount)
        meter.reset()
        val afterReset = meter.snapshot()
        assertEquals(0L, afterReset.sampleCount)
        assertTrue(afterReset.leqDb.isNaN())

        meter.add(floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f))
        val nonFinite = meter.snapshot()
        assertEquals(4L, nonFinite.sampleCount)
        assertEquals(-160f, nonFinite.leqDb, 0.001f)
        assertEquals(0f, nonFinite.crestDb, 0.001f)
        assertEquals(0L, nonFinite.windowCount)
    }

}
