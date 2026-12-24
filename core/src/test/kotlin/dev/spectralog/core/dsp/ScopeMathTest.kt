package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ScopeMathTest {
    private fun sine(
        frequencyHz: Double,
        amplitude: Float,
        sampleRate: Int,
        count: Int,
        phase: Double = 0.0,
    ): FloatArray = FloatArray(count) { i ->
        (amplitude * sin(2.0 * PI * frequencyHz * i / sampleRate + phase)).toFloat()
    }

    @Test
    fun measuresSineAmplitudeRmsAndFrequency() {
        val rate = 48000
        val samples = sine(1000.0, 0.5f, rate, 8192)
        val trace = ScopeMath.analyze(
            samples = samples,
            sampleRate = rate,
            timePerDivisionMs = 2f,
            triggerLevel = 0f,
            slope = TriggerSlope.RISING,
        )
        assertTrue(trace.triggered)
        assertEquals(768, trace.samples.size)
        assertEquals(1.0f, trace.measurements.peakToPeak, 0.02f)
        assertEquals(0.3535f, trace.measurements.rms, 0.01f)
        assertEquals(1000f, trace.measurements.frequencyHz, 5f)
    }

    @Test
    fun risingAndFallingTriggersChooseDifferentCrossings() {
        val rate = 8000
        val samples = sine(200.0, 0.5f, rate, 4096)
        val rising = ScopeMath.analyze(
            samples,
            rate,
            4f,
            0f,
            TriggerSlope.RISING,
        )
        val falling = ScopeMath.analyze(
            samples,
            rate,
            4f,
            0f,
            TriggerSlope.FALLING,
        )
        assertTrue(rising.triggered)
        assertTrue(falling.triggered)
        assertEquals(rising.samples.size, falling.samples.size)
        // The rising and falling trigger points are half a period apart, so
        // the first sample around the trigger has the opposite slope.
        val risingStart = rising.samples[1] - rising.samples[0]
        val fallingStart = falling.samples[1] - falling.samples[0]
        assertTrue(risingStart > 0f)
        assertTrue(fallingStart < 0f)
    }

    @Test
    fun noTriggerFallsBackToLatestWindow() {
        val rate = 48000
        val dc = FloatArray(4096) { 0.5f }
        val trace = ScopeMath.analyze(
            samples = dc,
            sampleRate = rate,
            timePerDivisionMs = 1f,
            triggerLevel = 0f,
            slope = TriggerSlope.RISING,
        )
        assertFalse(trace.triggered)
        assertEquals(384, trace.samples.size)
        assertEquals(0f, trace.measurements.peakToPeak, 0.0001f)
        assertTrue(trace.measurements.frequencyHz.isNaN())
    }

    @Test
    fun availableTimebasesRespectWaveformBuffer() {
        assertTrue(ScopeMath.availableTimePerDivisionMs(48000).any { it == 10f })
        assertFalse(ScopeMath.availableTimePerDivisionMs(192000).any { it == 10f })
        assertTrue(ScopeMath.availableTimePerDivisionMs(192000).any { it == 5f })
        assertTrue(ScopeMath.windowSamples(48000, 2f) == 768)
    }
}
