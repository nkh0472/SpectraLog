package dev.spectralog.bands

/**
 * JNI bridge for the native band-power kernel in `spectrum_bands.c`.
 *
 * The native library is the same `libspectralog_fft.so` that carries the PFFFT
 * wrapper. Every method is a thin call into the C API, and a single
 * [nativeAnalyze] covers a whole hop for the active band subset.
 */
internal object BandNative {
    private const val LIBRARY_NAME = "spectralog_fft"

    /** True when the shared library loaded and the JNI symbols can be resolved. */
    val isAvailable: Boolean = try {
        System.loadLibrary(LIBRARY_NAME)
        true
    } catch (e: LinkageError) {
        false
    } catch (e: SecurityException) {
        false
    }

    external fun nativeCreate(
        sampleRate: Int,
        centers: FloatArray,
        q: Float,
        floorDb: Float,
    ): Long

    external fun nativeDestroy(handle: Long)

    external fun nativeReset(handle: Long, first: Int, last: Int)

    external fun nativeWarmup(
        handle: Long,
        first: Int,
        last: Int,
        samples: FloatArray,
        offset: Int,
        length: Int,
    )

    external fun nativeAnalyze(
        handle: Long,
        samples: FloatArray,
        offset: Int,
        hopSamples: Int,
        first: Int,
        last: Int,
        alpha: FloatArray,
        outDb: FloatArray,
    )
}
