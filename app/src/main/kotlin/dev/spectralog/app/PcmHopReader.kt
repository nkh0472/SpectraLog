package dev.spectralog.app

/**
 * Assembles one full hop of mono PCM16 samples from a capture source.
 *
 * Partial positive reads are accumulated at the next offset until exactly
 * [hop] samples are available; nothing is padded with fabricated silence. The
 * caller must only use [readHop]'s target buffer when it returns true.
 *
 * Stop policy: if capture is cancelled or interrupted while a hop is still
 * incomplete, the buffered tail is dropped (the method returns false) and is
 * never submitted as a full analysis hop. Previously completed hops have
 * already been handed to the caller.
 *
 * Zero-length reads (AudioRecord may return 0 when no data is available) wait
 * in short interruptible slices while checking cancellation; after
 * [zeroReadTimeoutMs] of consecutive zeros the capture is ended with an error
 * instead of spinning or blocking forever. Negative reads are AudioRecord
 * error codes and end capture with [IllegalStateException].
 */
internal class PcmHopReader(
    private val hop: Int,
    private val read: (buffer: ShortArray, offset: Int, length: Int) -> Int,
    private val isCancelled: () -> Boolean,
    private val isInterrupted: () -> Boolean = { Thread.currentThread().isInterrupted },
    private val waitMs: (Long) -> Unit = { Thread.sleep(it) },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val zeroReadTimeoutMs: Long = DEFAULT_ZERO_READ_TIMEOUT_MS,
    private val zeroReadWaitMs: Long = DEFAULT_ZERO_READ_WAIT_MS,
) {
    init {
        require(hop > 0) { "hop must be positive" }
        require(zeroReadTimeoutMs > 0L) { "zero-read timeout must be positive" }
        require(zeroReadWaitMs in 1..zeroReadTimeoutMs) { "invalid zero-read wait slice" }
    }

    /**
     * Fills [target] with the next [hop] samples.
     *
     * Returns true with a complete hop in `target[0 until hop]`. Returns false
     * when cancelled or interrupted (any partial tail is left in `target` but
     * must not be used). Throws [IllegalStateException] on a negative read
     * (Android AudioRecord error code) or when consecutive zero reads exceed
     * the bounded timeout; a partial hop in `target` must then be discarded.
     */
    fun readHop(target: ShortArray): Boolean {
        require(target.size >= hop) { "target buffer smaller than hop" }
        var offset = 0
        var zeroSinceMs = -1L
        while (offset < hop) {
            if (isCancelled() || isInterrupted()) return false
            val wanted = hop - offset
            val count = read(target, offset, wanted)
            if (count < 0) throw IllegalStateException("AudioRecord read error $count")
            if (count > wanted) {
                throw IllegalStateException(
                    "AudioRecord read returned $count samples for a $wanted request",
                )
            }
            if (count == 0) {
                val now = nowMs()
                if (zeroSinceMs < 0L) zeroSinceMs = now
                val waitedMs = now - zeroSinceMs
                if (waitedMs >= zeroReadTimeoutMs) {
                    throw IllegalStateException(
                        "AudioRecord returned no samples for $waitedMs ms",
                    )
                }
                val sliceMs = minOf(zeroReadWaitMs, zeroReadTimeoutMs - waitedMs)
                try {
                    waitMs(sliceMs)
                } catch (_: InterruptedException) {
                    return false
                }
                continue
            }
            offset += count
            zeroSinceMs = -1L
        }
        return true
    }

    companion object {
        const val DEFAULT_ZERO_READ_TIMEOUT_MS = 1_000L
        const val DEFAULT_ZERO_READ_WAIT_MS = 5L
    }
}
