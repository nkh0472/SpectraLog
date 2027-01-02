package dev.spectralog.bands

import dev.spectralog.core.dsp.BandBackend
import dev.spectralog.core.dsp.ReferenceBandBackend
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android/JNI [BandBackend] backed by the native NEON/scalar band kernel.
 *
 * It implements the same contract as [ReferenceBandBackend]: only the active
 * band subset is processed and written, unprimed bands seed smoothing from the
 * hop's mean power, and outDb entries outside the active range stay untouched.
 * One JNI call covers a whole hop; sample, alpha and output slices are copied
 * per hop.
 *
 * [create] always validates the layout first and transparently returns a
 * [ReferenceBandBackend] when the native library cannot be loaded or the native
 * handle cannot be created, so callers never need a separate fallback path.
 * The backend is not shared between threads; entry points are synchronized as
 * a defensive guard.
 */
class NativeBandBackend private constructor(
    override val internalSampleRate: Int,
    override val bandCount: Int,
    private val handle: Long,
) : BandBackend {
    private val closed = AtomicBoolean(false)

    @Synchronized
    override fun resetBands(bands: IntRange) {
        check(!closed.get()) { "NativeBandBackend is closed" }
        if (bands.isEmpty()) return
        requireValidBands(bands)
        BandNative.nativeReset(handle, bands.first, bands.last)
    }

    @Synchronized
    override fun warmup(bands: IntRange, samples: FloatArray, offset: Int, length: Int) {
        check(!closed.get()) { "NativeBandBackend is closed" }
        requireValidBands(bands)
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) {
            "warmup range is outside samples"
        }
        if (bands.isEmpty() || length == 0) return
        BandNative.nativeWarmup(handle, bands.first, bands.last, samples, offset, length)
    }

    @Synchronized
    override fun analyzeHop(
        samples: FloatArray,
        offset: Int,
        hopSamples: Int,
        activeBands: IntRange,
        alpha: FloatArray,
        outDb: FloatArray,
    ) {
        check(!closed.get()) { "NativeBandBackend is closed" }
        requireValidBands(activeBands)
        require(hopSamples > 0) { "hopSamples must be positive" }
        require(offset >= 0 && offset + hopSamples <= samples.size) { "range is outside samples" }
        require(alpha.size >= bandCount) { "alpha must have at least $bandCount entries" }
        require(outDb.size >= bandCount) { "outDb must have at least $bandCount entries" }
        require(outDb !== samples && outDb !== alpha) { "outDb must be a separate output buffer" }
        if (activeBands.isEmpty()) return
        BandNative.nativeAnalyze(
            handle,
            samples,
            offset,
            hopSamples,
            activeBands.first,
            activeBands.last,
            alpha,
            outDb,
        )
    }

    @Synchronized
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            BandNative.nativeDestroy(handle)
        }
    }

    private fun requireValidBands(bands: IntRange) {
        if (bands.isEmpty()) return
        require(bands.first >= 0 && bands.last < bandCount) {
            "Band range $bands is outside 0 until $bandCount"
        }
    }

    companion object {
        /**
         * Creates a native backend for the layout, or a [ReferenceBandBackend]
         * with identical semantics when the native library/handle is not
         * available. Parameters must match [ReferenceBandBackend]'s rules:
         * positive sample rate and q, at least one centre, ascending centres
         * inside (0, Nyquist).
         */
        fun create(
            sampleRate: Int,
            centerFrequenciesHz: FloatArray,
            q: Float,
            floorDb: Float = -140f,
        ): BandBackend {
            validateLayout(sampleRate, centerFrequenciesHz, q)
            if (!BandNative.isAvailable) {
                return ReferenceBandBackend(sampleRate, centerFrequenciesHz, q, floorDb)
            }
            val handle = try {
                BandNative.nativeCreate(sampleRate, centerFrequenciesHz, q, floorDb)
            } catch (e: LinkageError) {
                0L
            } catch (e: RuntimeException) {
                0L
            }
            if (handle == 0L) {
                return ReferenceBandBackend(sampleRate, centerFrequenciesHz, q, floorDb)
            }
            return NativeBandBackend(sampleRate, centerFrequenciesHz.size, handle)
        }

        internal fun validateLayout(sampleRate: Int, centers: FloatArray, q: Float) {
            require(sampleRate > 0) { "sampleRate must be positive" }
            require(centers.isNotEmpty()) { "At least one band is required" }
            require(q > 0f) { "q must be positive" }
            for (i in centers.indices) {
                require(centers[i] > 0f && centers[i] < sampleRate / 2f) {
                    "Band centre ${centers[i]} Hz must be inside (0, Nyquist)"
                }
                if (i > 0) require(centers[i] > centers[i - 1]) { "Band centres must be ascending" }
            }
        }
    }
}
