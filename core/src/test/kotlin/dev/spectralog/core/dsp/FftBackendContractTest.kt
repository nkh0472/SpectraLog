package dev.spectralog.core.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class FftBackendContractTest {
    @Test
    fun jtransformsBackendIdentifiesItselfAndKeepsPackedLayout() {
        val backend = JTransformsFft(8)
        assertTrue(backend is FftBackend)
        assertEquals("jtransforms", backend.id)
        assertEquals(8, backend.size)

        val impulse = FloatArray(8).also { it[0] = 1f }
        // Flat real spectrum: DC and Nyquist, then Re/Im of bins 1..3.
        val expected = floatArrayOf(1f, 1f, 1f, 0f, 1f, 0f, 1f, 0f)
        assertArrayEquals(expected, backend.forward(impulse), 1e-6f)
        val out = FloatArray(8)
        backend.forwardInto(impulse, out)
        assertArrayEquals(expected, out, 1e-6f)
    }

    @Test
    fun spectrumAnalyzerAcceptsAnInjectedBackendAndKeepsOutput() {
        val signal = FloatArray(1024) { i ->
            (0.5f * sin(2.0 * Math.PI * 1000.0 * i / 48000.0) +
                0.1f * sin(2.0 * Math.PI * 5000.0 * i / 48000.0)).toFloat()
        }
        val expected = SpectrumAnalyzer(48000, 1024).use { it.analyze(signal, 7L) }

        val recording = RecordingBackend(JTransformsFft(1024))
        val actual = SpectrumAnalyzer(48000, 1024, fftEngine = recording).use { it.analyze(signal, 7L) }
        assertEquals(1, recording.calls)
        assertEquals("recording", recording.id)
        assertArrayEquals(expected.binsDb, actual.binsDb, 1e-6f)
        assertEquals(expected.computedRange, actual.computedRange)
    }

    private class RecordingBackend(private val delegate: FftBackend) : FftBackend {
        var calls = 0
        override val id: String get() = "recording"
        override val size: Int get() = delegate.size

        override fun forward(windowed: FloatArray): FloatArray = delegate.forward(windowed)

        override fun forwardInto(windowed: FloatArray, out: FloatArray) {
            calls++
            delegate.forwardInto(windowed, out)
        }

        override fun close() = delegate.close()
    }
}
