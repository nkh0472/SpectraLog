package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LoudnessMeterTest {

    private fun sine(sampleRate: Int, amplitude: Double, start: Int, count: Int): FloatArray {
        val out = FloatArray(count)
        for (i in 0 until count) {
            val n = start + i
            out[i] = (amplitude * sin(2.0 * PI * 1000.0 * n / sampleRate)).toFloat()
        }
        return out
    }

    @Test
    fun mono1kSineCalibratesAgainstRms() {
        // For a mono 1 kHz sine the K-weighting gain (+0.691 dB at 1 kHz) and the
        // -0.691 LUFS offset cancel, so LUFS equals unweighted RMS dBFS.
        val sampleRate = 48000
        val amplitude = 0.5
        val meter = LoudnessMeter(sampleRate)
        val expectedDb = 10.0 * kotlin.math.log10(amplitude * amplitude / 2.0)
        var start = 0
        repeat(8 * sampleRate / 1024 + 1) {
            val block = sine(sampleRate, amplitude, start, 1024)
            meter.add(block)
            start += 1024
        }
        val snapshot = meter.snapshot()
        assertEquals(expectedDb.toFloat(), snapshot.integratedLufs, 0.2f)
        assertEquals(expectedDb.toFloat(), snapshot.momentaryLufs, 0.1f)
        assertEquals(expectedDb.toFloat(), snapshot.shortTermLufs, 0.1f)
        assertEquals(expectedDb.toFloat(), snapshot.rmsIntegratedDb, 0.05f)
        assertEquals(expectedDb.toFloat(), snapshot.rmsMomentaryDb, 0.05f)
        assertEquals(expectedDb.toFloat(), snapshot.rmsShortTermDb, 0.05f)
    }

    @Test
    fun calibrationHoldsAt44100() {
        val sampleRate = 44100
        val amplitude = 0.25
        val meter = LoudnessMeter(sampleRate)
        val expectedDb = 10.0 * kotlin.math.log10(amplitude * amplitude / 2.0)
        var start = 0
        repeat(7 * sampleRate / 512 + 1) {
            meter.add(sine(sampleRate, amplitude, start, 512))
            start += 512
        }
        val snapshot = meter.snapshot()
        assertEquals(expectedDb.toFloat(), snapshot.integratedLufs, 0.2f)
        assertEquals(expectedDb.toFloat(), snapshot.shortTermLufs, 0.1f)
    }

    @Test
    fun absoluteGateIgnoresSilence() {
        val sampleRate = 48000
        val amplitude = 0.5
        val expectedDb = 10.0 * kotlin.math.log10(amplitude * amplitude / 2.0)
        val meter = LoudnessMeter(sampleRate)
        var start = 0
        repeat(5 * sampleRate / 1024 + 1) {
            meter.add(sine(sampleRate, amplitude, start, 1024))
            start += 1024
        }
        val tone = meter.snapshot().integratedLufs
        assertEquals(expectedDb.toFloat(), tone, 0.1f)

        val silence = FloatArray(1024)
        repeat(8 * sampleRate / 1024 + 1) {
            meter.add(silence)
        }
        val after = meter.snapshot()
        assertEquals(tone, after.integratedLufs, 0.3f)
        assertTrue(after.momentaryLufs.isNaN())
        assertTrue(after.shortTermLufs.isNaN())
        // A bounded histogram must still hold the earlier tone, not grow with silence.
        assertTrue(after.integratedLufs > -12f)
    }

    @Test
    fun resetClearsMeasurements() {
        val sampleRate = 48000
        val meter = LoudnessMeter(sampleRate)
        var start = 0
        repeat(3 * sampleRate / 1024 + 1) {
            meter.add(sine(sampleRate, 0.5, start, 1024))
            start += 1024
        }
        meter.reset()
        val snapshot = meter.snapshot()
        assertTrue(snapshot.integratedLufs.isNaN())
        assertTrue(snapshot.momentaryLufs.isNaN())
        assertTrue(snapshot.shortTermLufs.isNaN())
        assertTrue(snapshot.rmsIntegratedDb.isNaN())
    }
}
