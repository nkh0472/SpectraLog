package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

class TruePeakTest {
    private fun peakDb(sampleRate: Int, frequency: Double, amplitude: Double, start: Int, count: Int): Pair<Float, Float> {
        val meter = LoudnessMeter(sampleRate)
        val samples = FloatArray(count)
        for (i in 0 until count) {
            val n = start + i
            samples[i] = (amplitude * sin(2.0 * PI * frequency * n / sampleRate)).toFloat()
        }
        meter.add(samples)
        return meter.snapshot().truePeakDb to (20.0 * log10(amplitude)).toFloat()
    }

    @Test
    fun truePeakFindsInterSamplePeakAtQuarterSampleRate() {
        // A fs/4 sine at phase 45 degrees has a sample peak 3.01 dB below its
        // continuous peak, so a sample-only peak meter would fail this.
        val sampleRate = 48000
        val frequency = sampleRate / 4.0
        val amplitude = 0.5
        val meter = LoudnessMeter(sampleRate)
        val phase = PI / 4.0
        val samples = FloatArray(sampleRate) { i ->
            (amplitude * sin(2.0 * PI * frequency * i / sampleRate + phase)).toFloat()
        }
        meter.add(samples)
        val snapshot = meter.snapshot()
        val expected = (20.0 * log10(amplitude)).toFloat()
        assertEquals(expected, snapshot.truePeakDb, 0.2f)
        assertTrue(snapshot.truePeakDb > -9.0f)
    }

    @Test
    fun truePeakIncludesRawSampleAndResets() {
        val meter = LoudnessMeter(48000)
        meter.add(floatArrayOf(0f, 0.25f, -0.5f, 0f))
        assertEquals(-6.0206f, meter.snapshot().truePeakDb, 0.1f)
        meter.reset()
        assertTrue(meter.snapshot().truePeakDb.isNaN())
    }

    @Test
    fun multiChannelWeightsSumBS1770Channels() {
        val sampleRate = 48000
        val amplitude = 0.5
        val toneRmsDb = 10.0 * log10(amplitude * amplitude / 2.0)
        val frames = 8 * sampleRate
        val leftOnly = FloatArray(frames * 2)
        val stereo = FloatArray(frames * 2)
        for (n in 0 until frames) {
            val v = (amplitude * sin(2.0 * PI * 1000.0 * n / sampleRate)).toFloat()
            leftOnly[2 * n] = v
            leftOnly[2 * n + 1] = v
            stereo[2 * n] = v
            stereo[2 * n + 1] = v
        }
        val single = LoudnessMeter(sampleRate, doubleArrayOf(1.0, 0.0))
        single.addInterleaved(leftOnly)
        val singleSnapshot = single.snapshot()
        assertEquals(toneRmsDb.toFloat(), singleSnapshot.integratedLufs, 0.2f)
        assertEquals(toneRmsDb.toFloat(), singleSnapshot.rmsIntegratedDb, 0.05f)

        val both = LoudnessMeter(sampleRate, doubleArrayOf(1.0, 1.0))
        both.addInterleaved(stereo)
        val bothSnapshot = both.snapshot()
        assertEquals((toneRmsDb + 10.0 * log10(2.0)).toFloat(), bothSnapshot.integratedLufs, 0.2f)
        assertEquals(toneRmsDb.toFloat(), bothSnapshot.rmsIntegratedDb, 0.05f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun monoAddRejectsMultiChannelMeter() {
        val meter = LoudnessMeter(48000, doubleArrayOf(1.0, 1.0))
        meter.add(FloatArray(16))
    }
}
