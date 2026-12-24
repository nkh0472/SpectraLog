package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

class SpectrumAveragerTest {
    private fun frame(
        vararg db: Float,
        timestampMs: Long = 0L,
        fftSize: Int = 4096,
        binFrequenciesHz: FloatArray? = null,
        analysisMode: AnalysisMode = AnalysisMode.FFT,
    ): SpectrumFrame = SpectrumFrame(
        sampleRate = 48000,
        fftSize = fftSize,
        binsDb = db.copyOf(),
        timestampMs = timestampMs,
        binFrequenciesHz = binFrequenciesHz,
        analysisMode = analysisMode,
    )

    private fun powerAverageDb(vararg db: Float): Float =
        (10.0 * log10(db.sumOf { 10.0.pow(it / 10.0) } / db.size)).toFloat()

    @Test
    fun noneReturnsOriginalFrame() {
        val averager = SpectrumAverager(SpectrumAveraging.NONE)
        val input = frame(-12f, -30f)
        assertSame(input, averager.process(input))
    }

    @Test
    fun powerAverageUsesSlidingWindowInPowerDomain() {
        val averager = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        val first = averager.process(frame(-0f, -20f, timestampMs = 10L))
        assertEquals(0f, first.binsDb[0], 1e-3f)
        assertEquals(-20f, first.binsDb[1], 1e-3f)

        val second = averager.process(frame(-10f, -10f, timestampMs = 20L))
        assertEquals(powerAverageDb(0f, -10f), second.binsDb[0], 1e-3f)
        assertEquals(powerAverageDb(-20f, -10f), second.binsDb[1], 1e-3f)

        val third = averager.process(frame(-20f, 0f, timestampMs = 30L))
        assertEquals(powerAverageDb(-10f, -20f), third.binsDb[0], 1e-3f)
        assertEquals(powerAverageDb(-10f, 0f), third.binsDb[1], 1e-3f)
        assertEquals(30L, third.timestampMs)
        assertEquals(48000, third.sampleRate)
        assertEquals(4096, third.fftSize)
    }

    @Test
    fun exponentialUsesTimeConstant() {
        val averager = SpectrumAverager(
            SpectrumAveraging.EXPONENTIAL,
            timeConstantMs = 100f,
        )
        val first = averager.process(frame(0f, timestampMs = 0L))
        assertEquals(0f, first.binsDb[0], 1e-3f)

        val second = averager.process(frame(-10f, timestampMs = 100L))
        val alpha = 1.0 - kotlin.math.exp(-1.0)
        val expectedPower = 1.0 * (1.0 - alpha) + 0.1 * alpha
        assertEquals((10.0 * log10(expectedPower)).toFloat(), second.binsDb[0], 1e-3f)
    }

    @Test
    fun resetStartsExponentialFresh() {
        val averager = SpectrumAverager(
            SpectrumAveraging.EXPONENTIAL,
            timeConstantMs = 100f,
        )
        averager.process(frame(0f, timestampMs = 0L))
        averager.process(frame(-6f, timestampMs = 100L))
        averager.reset()
        val afterReset = averager.process(frame(-20f, timestampMs = 0L))
        assertEquals(-20f, afterReset.binsDb[0], 1e-3f)
    }

    @Test
    fun preservesNonUniformFrameMetadata() {
        val freqs = floatArrayOf(123f, 456f)
        val averager = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        val input = frame(
            -6f,
            -12f,
            fftSize = 0,
            binFrequenciesHz = freqs,
            analysisMode = AnalysisMode.CQT,
        )
        val output = averager.process(input)
        assertEquals(freqs, output.binFrequenciesHz)
        assertEquals(AnalysisMode.CQT, output.analysisMode)
        assertEquals(0, output.fftSize)
        assertEquals(123f, output.frequencyOfBin(0))
        assertEquals(456f, output.frequencyOfBin(1))
    }
}
