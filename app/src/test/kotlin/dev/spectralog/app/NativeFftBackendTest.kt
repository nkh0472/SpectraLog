package dev.spectralog.app

import dev.spectralog.core.dsp.FftBackend
import dev.spectralog.core.dsp.JTransformsFft
import dev.spectralog.fft.NativeFft
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/**
 * The native bridge is an [FftBackend]. On a JVM host unit test the JNI
 * library is unavailable, so these tests also exercise the automatic
 * JTransforms fallback path; on device the same assertions check the PFFFT
 * implementation identity.
 */
class NativeFftBackendTest {
    @Test
    fun createReturnsAnFftBackendAndFallsBackToJtransformsWhenJniIsUnavailable() {
        val backend = NativeFft.create(1024)
        try {
            assertTrue(backend is FftBackend)
            assertEquals(1024, backend.size)
            if (NativeFft.isAvailable()) {
                assertTrue(backend is NativeFft)
                assertEquals("pffft", backend.id)
            } else {
                assertTrue(backend is JTransformsFft)
                assertEquals("jtransforms", backend.id)
            }
        } finally {
            backend.close()
        }
    }

    @Test
    fun createFallsBackToJtransformsForSizesOutsideTheNativeRange() {
        val backend = NativeFft.create(128)
        try {
            assertTrue(backend is JTransformsFft)
            assertEquals("jtransforms", backend.id)
            assertEquals(128, backend.size)
        } finally {
            backend.close()
        }
    }

    @Test
    fun createBackendForwardIntoMatchesForward() {
        val backend = NativeFft.create(1024)
        try {
            val input = FloatArray(1024) { i ->
                (0.5f * sin(2.0 * Math.PI * 1000.0 * i / 48000.0) +
                    0.1f * sin(2.0 * Math.PI * 7000.0 * i / 48000.0)).toFloat()
            }
            val packed = backend.forward(input)
            val out = FloatArray(1024)
            backend.forwardInto(input, out)
            assertArrayEquals(packed, out, 0f)
        } finally {
            backend.close()
        }
    }
}
