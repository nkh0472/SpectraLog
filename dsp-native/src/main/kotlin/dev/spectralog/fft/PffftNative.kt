package dev.spectralog.fft

/**
 * Raw JNI binding to the bundled PFFFT shared library (`libspectralog_fft.so`).
 *
 * Loading the library happens in the object initializer; if the native library
 * is missing or fails to load, any access to this object throws a
 * [LinkageError]. Callers that need to degrade gracefully should use
 * [NativeFft.isAvailable] / [NativeFft.create] instead of touching this object
 * directly.
 *
 * All functions are thin wrappers around [PffftNative.nativeCreate] /
 * [PffftNative.nativeForward] / [PffftNative.nativeDestroy]. The returned handle is
 * an opaque pointer to a native struct; it becomes invalid after
 * [PffftNative.nativeDestroy] and must not be used afterwards.
 */
object PffftNative {
    init {
        System.loadLibrary("spectralog_fft")
    }

    /** Creates a PFFFT_REAL setup for [size]; returns 0 if the size is invalid or allocation fails. */
    external fun nativeCreate(size: Int): Long

    /** Releases a handle returned by [nativeCreate]. A zero handle is ignored. */
    external fun nativeDestroy(handle: Long)

    /**
     * Runs an ordered real forward FFT of [input] into [output].
     * Both arrays must be exactly `size` floats long; [input] is not modified.
     * Returns false on any invalid handle or dimension.
     */
    external fun nativeForward(handle: Long, input: FloatArray, output: FloatArray): Boolean
}
