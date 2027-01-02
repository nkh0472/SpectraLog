package dev.spectralog.fft

import dev.spectralog.core.dsp.FftBackend
import dev.spectralog.core.dsp.FftEngine
import dev.spectralog.core.dsp.JTransformsFft
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real forward FFT backed by the native PFFFT library.
 *
 * Output layout matches [FftBackend] / [FftEngine]: `out[0]` DC, `out[1]` Nyquist, and
 * `out[2k]` / `out[2k + 1]` = Re / Im of bin `k` for `1 <= k < size / 2`.
 *
 * Supported sizes are powers of two in 256..32768. Use [create] to obtain a
 * native engine when the library is loadable and fall back to [JTransformsFft]
 * otherwise.
 *
 * Instances are thread-safe for concurrent [forward] calls (they serialize on
 * the shared native work buffer) and [close] may be called more than once.
 */
class NativeFft(override val size: Int) : FftBackend, AutoCloseable {
    override val id: String get() = "pffft"
    private val handle: Long
    private val closed = AtomicBoolean(false)

    init {
        require(isValidSize(size)) {
            "NativeFft size must be a power of two in $MIN_SIZE..$MAX_SIZE, got $size"
        }
        handle = PffftNative.nativeCreate(size)
        check(handle != 0L) { "Failed to create native PFFFT setup for size $size" }
    }

    override fun forward(windowed: FloatArray): FloatArray {
        require(windowed.size == size) { "Expected $size samples, got ${windowed.size}" }
        check(!closed.get()) { "NativeFft($size) is already closed" }
        val out = FloatArray(size)
        forwardInto(windowed, out)
        return out
    }

    @Synchronized
    override fun forwardInto(windowed: FloatArray, out: FloatArray) {
        require(windowed.size == size && out.size == size) {
            "Expected $size samples, got ${windowed.size}/${out.size}"
        }
        check(!closed.get()) { "NativeFft($size) is already closed" }
        check(PffftNative.nativeForward(handle, windowed, out)) {
            "Native PFFFT forward transform failed for size $size"
        }
    }

    /** Releases the native PFFFT setup. Safe to call multiple times. */
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            PffftNative.nativeDestroy(handle)
        }
    }

    companion object {
        const val MIN_SIZE: Int = 256
        const val MAX_SIZE: Int = 32768

        /** True when the size is a power of two in [MIN_SIZE]..[MAX_SIZE]. */
        @JvmStatic
        fun isValidSize(size: Int): Boolean =
            size in MIN_SIZE..MAX_SIZE && (size and (size - 1)) == 0

        /** True when `libspectralog_fft.so` can be loaded on this device. */
        @JvmStatic
        @Suppress("UNUSED_EXPRESSION")
        fun isAvailable(): Boolean =
            try {
                // Force class initialization of the object, which loads the library.
                PffftNative
                true
            } catch (e: LinkageError) {
                false
            } catch (e: SecurityException) {
                false
            }

        /**
         * Returns a [NativeFft] when the library is available and [size] is valid,
         * otherwise falls back to [JTransformsFft].
         */
        @JvmStatic
        fun create(size: Int): FftBackend {
            if (isValidSize(size) && isAvailable()) {
                try {
                    return NativeFft(size)
                } catch (e: LinkageError) {
                    // Fall through to the JVM engine.
                } catch (e: RuntimeException) {
                    // Native setup failed (e.g. allocation failure): fall back.
                }
            }
            return JTransformsFft(size)
        }
    }
}
