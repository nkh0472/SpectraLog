package dev.spectralog.core.dsp

import org.jtransforms.fft.FloatFFT_1D

/**
 * Real forward FFT engine.
 *
 * Input is a real array of [size] samples. Output uses the same packed layout as
 * JTransforms realForward and PFFFT ordered real forward:
 *
 * - out[0] = DC (real)
 * - out[1] = Nyquist (real)
 * - out[2k], out[2k + 1] = real/imag of bin k, for 1 <= k < size / 2
 *
 * This lets the JVM and native engines be swapped without an extra reorder pass.
 */
interface FftEngine : AutoCloseable {
    val size: Int

    fun forward(windowed: FloatArray): FloatArray

    /**
     * Transforms [windowed] into [out] without allocating a new result array.
     * Engines may override this to reuse their native scratch memory.
     */
    fun forwardInto(windowed: FloatArray, out: FloatArray) {
        require(windowed.size == size && out.size == size) {
            "Expected $size samples, got ${windowed.size}/${out.size}"
        }
        val packed = forward(windowed)
        System.arraycopy(packed, 0, out, 0, size)
    }

    /** Releases any native resources held by the engine. */
    override fun close() {}
}

class JTransformsFft(override val size: Int) : FftEngine {
    private val fft = FloatFFT_1D(size.toLong())

    init {
        require(size >= 8 && size and (size - 1) == 0) { "FFT size must be a power of two >= 8" }
    }

    override fun forward(windowed: FloatArray): FloatArray {
        require(windowed.size == size) { "Expected $size samples, got ${windowed.size}" }
        val packed = windowed.copyOf()
        fft.realForward(packed)
        return packed
    }

    override fun forwardInto(windowed: FloatArray, out: FloatArray) {
        require(windowed.size == size && out.size == size) {
            "Expected $size samples, got ${windowed.size}/${out.size}"
        }
        System.arraycopy(windowed, 0, out, 0, size)
        fft.realForward(out)
    }
}
