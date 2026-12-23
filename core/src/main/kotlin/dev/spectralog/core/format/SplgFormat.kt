package dev.spectralog.core.format

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToInt

/**
 * SpectraLog's crash-tolerant append-only capture container.
 *
 * Layout (all integers little-endian):
 *   32-byte file header:
 *     "SPLG" | version u16 | codec u16 | sampleRate u32 | channels u16 |
 *     bits u16 | blockFrames u16 | reserved u16 | startTimeMillis u64 | crc32 u32
 *   Zero or more blocks:
 *     "BLK1" | payloadLen u32 | frames u16 | flags u16 | timestampMillis u64 | crc32 u32 | payload
 *   12-byte footer written on graceful close:
 *     "END1" | totalFrames u64
 *
 * A crash leaves a partial final block or footer. Readers verify CRC and stop
 * at the last complete valid block, so a capture can always be salvaged.
 */
object SplgFormat {
    const val VERSION = 1
    const val HEADER_SIZE = 32
    const val BLOCK_HEADER_SIZE = 24
    const val MAX_PAYLOAD_BYTES = 16 * 1024 * 1024
    const val FLAG_PAYLOAD_RAW = 1

    val FILE_MAGIC = byteArrayOf('S'.code.toByte(), 'P'.code.toByte(), 'L'.code.toByte(), 'G'.code.toByte())
    val BLOCK_MAGIC = byteArrayOf('B'.code.toByte(), 'L'.code.toByte(), 'K'.code.toByte(), '1'.code.toByte())
    val END_MAGIC = byteArrayOf('E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), '1'.code.toByte())

    enum class Codec(val id: Int) {
        PCM16_RAW(0),
        PCM16_DEFLATE(1),
        ;

        companion object {
            fun fromId(id: Int): Codec? = entries.firstOrNull { it.id == id }
        }
    }

    data class Header(
        val version: Int,
        val codec: Codec,
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val blockFrames: Int,
        val startTimeMillis: Long,
    )

    fun encodeHeader(header: Header): ByteArray {
        val b = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.put(FILE_MAGIC)
        b.putShort(header.version.toShort())
        b.putShort(header.codec.id.toShort())
        b.putInt(header.sampleRate)
        b.putShort(header.channels.toShort())
        b.putShort(header.bitsPerSample.toShort())
        b.putShort(header.blockFrames.toShort())
        b.putShort(0)
        b.putLong(header.startTimeMillis)
        val crc = CRC32()
        crc.update(b.array(), 0, 28)
        b.putInt(crc.value.toInt())
        return b.array()
    }

    fun decodeHeader(bytes: ByteArray): Header {
        require(bytes.size >= HEADER_SIZE) { "SPLG header too short" }
        require(FILE_MAGIC.contentEquals(bytes.copyOfRange(0, 4))) { "Not an SPLG file" }
        val crc = CRC32()
        crc.update(bytes, 0, 28)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val expected = b.getInt(28)
        require(crc.value.toInt() == expected) { "SPLG header CRC mismatch" }
        val version = b.getShort(4).toInt() and 0xffff
        require(version == VERSION) { "Unsupported SPLG version $version" }
        val codec = Codec.fromId(b.getShort(6).toInt() and 0xffff) ?: error("Unknown SPLG codec")
        val sampleRate = b.getInt(8)
        val channels = b.getShort(12).toInt() and 0xffff
        val bits = b.getShort(14).toInt() and 0xffff
        val blockFrames = b.getShort(16).toInt() and 0xffff
        val start = b.getLong(20)
        require(sampleRate > 0 && channels in 1..8 && bits == 16 && blockFrames > 0) { "Invalid SPLG header" }
        return Header(version, codec, sampleRate, channels, bits, blockFrames, start)
    }
}

data class SplgBlock(
    val timestampMs: Long,
    val pcm16: ShortArray,
)

class SplgWriter(
    val file: File,
    sampleRate: Int,
    val codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW,
    blockFrames: Int = 4096,
    startTimeMillis: Long = System.currentTimeMillis(),
    private val syncIntervalMs: Long = 1000L,
) : Closeable {
    val header: SplgFormat.Header
    private val out = FileOutputStream(file, false)
    private val pending = ShortArray(blockFrames)
    private var pendingCount = 0
    private var blockStartFrame = 0L
    private var totalFrames = 0L
    private var lastSyncMs = 0L
    private var closed = false

    var bytesWritten: Long = 0
        private set

    val framesWritten: Long get() = totalFrames

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(blockFrames in 1..65535) { "blockFrames out of range" }
        header = SplgFormat.Header(
            version = SplgFormat.VERSION,
            codec = codec,
            sampleRate = sampleRate,
            channels = 1,
            bitsPerSample = 16,
            blockFrames = blockFrames,
            startTimeMillis = startTimeMillis,
        )
        val bytes = SplgFormat.encodeHeader(header)
        out.write(bytes)
        bytesWritten += bytes.size
        lastSyncMs = System.currentTimeMillis()
    }

    fun writePcm16(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset) {
        check(!closed) { "writer closed" }
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) { "bad slice" }
        var done = 0
        while (done < length) {
            if (pendingCount == 0) blockStartFrame = totalFrames
            val n = minOf(length - done, pending.size - pendingCount)
            System.arraycopy(samples, offset + done, pending, pendingCount, n)
            pendingCount += n
            totalFrames += n
            done += n
            if (pendingCount == pending.size) flushBlock(sync = false)
        }
    }

    fun writeNormalized(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset) {
        check(!closed) { "writer closed" }
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) { "bad slice" }
        val pcm = ShortArray(length)
        for (i in 0 until length) {
            pcm[i] = (samples[offset + i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        writePcm16(pcm)
    }

    fun flush(sync: Boolean = true) {
        if (!closed) flushBlock(sync)
    }

    private fun flushBlock(sync: Boolean) {
        if (pendingCount == 0) {
            if (sync) out.fd.sync()
            return
        }
        val raw = ByteBuffer.allocate(pendingCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until pendingCount) raw.putShort(pending[i])
        val rawBytes = raw.array()
        var payload = rawBytes
        var flags = SplgFormat.FLAG_PAYLOAD_RAW
        if (codec == SplgFormat.Codec.PCM16_DEFLATE) {
            val compressed = deflate(rawBytes)
            if (compressed.size < rawBytes.size) {
                payload = compressed
                flags = 0
            }
        }
        val crc = CRC32()
        crc.update(payload)
        val timestamp = header.startTimeMillis + blockStartFrame * 1000L / header.sampleRate
        val blockHeader = ByteBuffer.allocate(SplgFormat.BLOCK_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        blockHeader.put(SplgFormat.BLOCK_MAGIC)
        blockHeader.putInt(payload.size)
        blockHeader.putShort(pendingCount.toShort())
        blockHeader.putShort(flags.toShort())
        blockHeader.putLong(timestamp)
        blockHeader.putInt(crc.value.toInt())
        out.write(blockHeader.array())
        out.write(payload)
        bytesWritten += SplgFormat.BLOCK_HEADER_SIZE + payload.size
        pendingCount = 0
        val now = System.currentTimeMillis()
        if (sync || now - lastSyncMs >= syncIntervalMs) {
            out.fd.sync()
            lastSyncMs = now
        }
    }

    override fun close() {
        if (closed) return
        flushBlock(sync = true)
        val end = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        end.put(SplgFormat.END_MAGIC)
        end.putLong(totalFrames)
        out.write(end.array())
        bytesWritten += 12
        out.flush()
        out.fd.sync()
        out.close()
        closed = true
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_SPEED)
        deflater.setInput(data)
        deflater.finish()
        val outBytes = java.io.ByteArrayOutputStream(data.size)
        val buf = ByteArray(2048)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) outBytes.write(buf, 0, n)
        }
        deflater.end()
        return outBytes.toByteArray()
    }
}

class SplgReader(val file: File) : Closeable {
    val header: SplgFormat.Header
    private val input: BufferedInputStream
    var error: String? = null
        private set
    private var ended = false
    private var blocksRead = 0L

    init {
        input = BufferedInputStream(FileInputStream(file), 64 * 1024)
        val headerBytes = ByteArray(SplgFormat.HEADER_SIZE)
        if (!readFully(input, headerBytes)) {
            input.close()
            throw IllegalArgumentException("Truncated SPLG header")
        }
        header = SplgFormat.decodeHeader(headerBytes)
    }

    val blocksReadCount: Long get() = blocksRead

    fun readNext(): SplgBlock? {
        if (ended) return null
        val magic = ByteArray(4)
        val magicRead = readUpTo(input, magic, 4)
        if (magicRead == 0) {
            ended = true
            return null
        }
        if (magicRead < 4) {
            error = "Truncated block header (ignored tail)"
            ended = true
            return null
        }
        if (SplgFormat.END_MAGIC.contentEquals(magic)) {
            val footer = ByteArray(8)
            if (!readFully(input, footer)) {
                error = "Truncated end marker"
            }
            ended = true
            return null
        }
        if (!SplgFormat.BLOCK_MAGIC.contentEquals(magic)) {
            error = "Corrupt block magic (ignored tail)"
            ended = true
            return null
        }
        val bh = ByteArray(SplgFormat.BLOCK_HEADER_SIZE - 4)
        if (!readFully(input, bh)) {
            error = "Truncated block header (ignored tail)"
            ended = true
            return null
        }
        val b = ByteBuffer.wrap(bh).order(ByteOrder.LITTLE_ENDIAN)
        val payloadLen = b.int
        val frames = b.short.toInt() and 0xffff
        val flags = b.short.toInt() and 0xffff
        val timestamp = b.long
        val expectedCrc = b.int
        if (payloadLen <= 0 || payloadLen > SplgFormat.MAX_PAYLOAD_BYTES || (flags and SplgFormat.FLAG_PAYLOAD_RAW) == 0 &&
            header.codec != SplgFormat.Codec.PCM16_DEFLATE
        ) {
            error = "Invalid block header (ignored tail)"
            ended = true
            return null
        }
        val payload = ByteArray(payloadLen)
        if (!readFully(input, payload)) {
            error = "Truncated block payload (ignored tail)"
            ended = true
            return null
        }
        val crc = CRC32()
        crc.update(payload)
        if (crc.value.toInt() != expectedCrc) {
            error = "Block CRC mismatch (ignored tail)"
            ended = true
            return null
        }
        val raw: ByteArray = if ((flags and SplgFormat.FLAG_PAYLOAD_RAW) != 0) {
            payload
        } else {
            val inflated = inflate(payload)
            if (inflated == null) {
                error = "Block decompression failed (ignored tail)"
                ended = true
                return null
            }
            inflated
        }
        if (raw.size != frames * 2) {
            error = "Block frame count mismatch (ignored tail)"
            ended = true
            return null
        }
        val pcm = ShortArray(frames)
        val rb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) pcm[i] = rb.short
        blocksRead++
        return SplgBlock(timestamp, pcm)
    }

    override fun close() {
        input.close()
    }

    private fun inflate(data: ByteArray): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(data)
            val out = java.io.ByteArrayOutputStream(data.size * 2)
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && inflater.needsInput()) return null
                out.write(buf, 0, n)
                if (out.size() > SplgFormat.MAX_PAYLOAD_BYTES) return null
            }
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    companion object {
        /** Fast path: footer written at close. Falls back to scanning valid blocks. */
        fun countFrames(file: File): Long {
            try {
                RandomAccessFile(file, "r").use { raf ->
                    val len = raf.length()
                    if (len >= SplgFormat.HEADER_SIZE + 12) {
                        val tail = ByteArray(12)
                        raf.seek(len - 12)
                        raf.readFully(tail)
                        if (SplgFormat.END_MAGIC.contentEquals(tail.copyOfRange(0, 4))) {
                            val b = ByteBuffer.wrap(tail, 4, 8).order(ByteOrder.LITTLE_ENDIAN)
                            val n = b.long
                            if (n >= 0) return n
                        }
                    }
                }
            } catch (_: Exception) {
                // fall through
            }
            return scanFrames(file)
        }

        fun scanFrames(file: File): Long {
            var total = 0L
            SplgReader(file).use { reader ->
                while (true) {
                    val block = reader.readNext() ?: break
                    total += block.pcm16.size
                }
            }
            return total
        }

        private fun readFully(input: BufferedInputStream, buffer: ByteArray): Boolean =
            readUpTo(input, buffer, buffer.size) == buffer.size

        private fun readUpTo(input: BufferedInputStream, buffer: ByteArray, length: Int): Int {
            var off = 0
            while (off < length) {
                val n = input.read(buffer, off, length - off)
                if (n < 0) break
                off += n
            }
            return off
        }
    }
}
