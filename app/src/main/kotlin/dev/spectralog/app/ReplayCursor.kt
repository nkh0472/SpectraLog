package dev.spectralog.app

import dev.spectralog.core.format.SplgReader
import java.io.Closeable
import java.io.File

/**
 * Frame-level cursor over a non-seekable [SplgReader] (#25).
 *
 * Forward seeks skip frames block by block (the reader already discards the
 * payload of skipped blocks); backward seeks close the reader and reopen the
 * file from the start, because the SPLG reader exposes no seek API. The cursor
 * keeps only the current block, so memory use does not grow with skipped
 * audio. [positionFrames] is the next frame that [readFrames] would return.
 */
internal class ReplayCursor(private val file: File) : Closeable {
    private var reader: SplgReader? = null
    private var block: ShortArray? = null
    private var blockOffset = 0
    private var sampleRate = 0

    /** Index of the next frame to read (frames consumed since the file start). */
    var positionFrames: Long = 0L
        private set

    /** Sample rate from the SPLG header; valid after [open]. */
    val rate: Int
        get() = sampleRate

    /** Truncation/CRC error reported by the reader, if any. */
    val error: String?
        get() = reader?.error

    val isOpen: Boolean
        get() = reader != null

    /**
     * Opens (or reopens) the file at frame 0. The header is read immediately,
     * so [rate] is available afterwards.
     */
    fun open() {
        closeReader()
        val opened = SplgReader(file)
        reader = opened
        sampleRate = opened.header.sampleRate
    }

    /**
     * Reads up to [length] frames into [destination] starting at [offset].
     * Returns the number of frames copied; 0 means end of file (or no reader).
     */
    fun readFrames(destination: ShortArray, offset: Int, length: Int): Int {
        if (length <= 0 || reader == null) return 0
        var copied = 0
        while (copied < length) {
            val current = ensureBlock() ?: break
            val available = current.size - blockOffset
            val take = minOf(available, length - copied)
            System.arraycopy(current, blockOffset, destination, offset + copied, take)
            blockOffset += take
            copied += take
            positionFrames += take
            if (blockOffset >= current.size) {
                block = null
                blockOffset = 0
            }
        }
        return copied
    }

    /**
     * Moves the cursor to [targetFrames] (clamped to 0 and to the end of the
     * readable data). Forward seeks skip frames without decoding; backward
     * seeks reopen the reader. Returns false only when [isCancelled] aborted
     * the seek (the caller should then stop the worker).
     */
    fun seekTo(targetFrames: Long, isCancelled: () -> Boolean = { false }): Boolean {
        val target = targetFrames.coerceAtLeast(0L)
        if (reader == null || target < positionFrames) open()
        var remaining = target - positionFrames
        while (remaining > 0L) {
            if (isCancelled()) return false
            val current = ensureBlock() ?: break
            val available = current.size - blockOffset
            val take = minOf(available.toLong(), remaining).toInt()
            blockOffset += take
            positionFrames += take
            remaining -= take
            if (blockOffset >= current.size) {
                block = null
                blockOffset = 0
            }
        }
        return true
    }

    override fun close() {
        closeReader()
    }

    private fun ensureBlock(): ShortArray? {
        block?.let { return it }
        val current = reader ?: return null
        while (true) {
            val next = current.readNext() ?: return null
            if (next.pcm16.isNotEmpty()) {
                block = next.pcm16
                blockOffset = 0
                return block
            }
        }
    }

    private fun closeReader() {
        runCatching { reader?.close() }
        reader = null
        block = null
        blockOffset = 0
        positionFrames = 0L
    }
}
