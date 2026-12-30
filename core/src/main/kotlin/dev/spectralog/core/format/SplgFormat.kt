package dev.spectralog.core.format

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/**
 * SpectraLog's crash-tolerant append-only capture container.
 *
 * Layout (all integers little-endian):
 *   32-byte file header:
 *     "SPLG" | version u16 | codec u16 | sampleRate u32 | channels u16 |
 *     bits u16 | blockFrames u16 | reserved u16 | startTimeMillis u64 | crc32 u32
 *   Optional metadata section (only when the caller supplies metadata):
 *     "META" | version u16 | reserved u16 | payloadLength u32 | crc32 u32 | TLV payload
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
    /** Block starts after a discontinuity (a gap or missing stretch of captured audio). */
    const val FLAG_DISCONTINUITY = 2
    /** Block timestamp is an estimate, not a measured capture time. */
    const val FLAG_TIMESTAMP_ESTIMATED = 4
    /**
     * Default tolerance used by [verify] when comparing a block timestamp with
     * `startTimeMillis + cumulativeFrames * 1000 / sampleRate`.
     *
     * [SplgWriter] emits the formula with integer division (floor), so its blocks deviate by
     * 0 ms; the small 2 ms allowance covers a different rounding convention in other writers
     * without letting a meaningfully wrong timestamp pass.
     */
    const val DEFAULT_TIMESTAMP_TOLERANCE_MS = 2L

    val FILE_MAGIC = byteArrayOf('S'.code.toByte(), 'P'.code.toByte(), 'L'.code.toByte(), 'G'.code.toByte())
    val BLOCK_MAGIC = byteArrayOf('B'.code.toByte(), 'L'.code.toByte(), 'K'.code.toByte(), '1'.code.toByte())
    val END_MAGIC = byteArrayOf('E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), '1'.code.toByte())
    val META_MAGIC = byteArrayOf('M'.code.toByte(), 'E'.code.toByte(), 'T'.code.toByte(), 'A'.code.toByte())

    /** Version of the optional metadata chunk container format. */
    const val META_VERSION = 1
    /** Size of the metadata chunk header (magic + version + reserved + length + CRC). */
    const val META_HEADER_SIZE = 16
    /**
     * Maximum size of the metadata TLV payload. The complete section is
     * [META_HEADER_SIZE] + at most this many bytes.
     */
    const val MAX_METADATA_BYTES = 64 * 1024

    enum class Codec(val id: Int) {
        PCM16_RAW(0),
        PCM16_DEFLATE(1),
        ;

        companion object {
            fun fromId(id: Int): Codec? = entries.firstOrNull { it.id == id }
        }
    }

    /**
     * Result of [verify]. All byte offsets are absolute positions in the file.
     *
     * @property valid true only when the header is valid, the whole file was scanned, every
     *   block passed validation, END1 is present at the end of the file, and its totalFrames
     *   equals [frameCount].
     * @property header decoded header, or null when the header is invalid or truncated.
     * @property blockCount number of complete valid blocks (the valid prefix).
     * @property frameCount PCM frames in the valid prefix (sum of the valid blocks' frames).
     * @property durationMs [frameCount] in milliseconds at the header's sample rate (0 when
     *   the header is invalid).
     * @property encodedPayloadBytes total encoded payload bytes of the valid prefix.
     * @property rawPcmBytes total decoded PCM bytes of the valid prefix ([frameCount] * 2).
     * @property compressionRatio [encodedPayloadBytes] / [rawPcmBytes]; 0.0 when there are
     *   no valid frames.
     * @property firstInvalidBlockOffset byte offset of the first block that failed validation
     *   (bad magic/header, payload CRC, decompression, frame count, or timestamp). Null when
     *   every block validated; footer problems are not attributed to a block.
     * @property truncationOffset file length at which the file ended prematurely (partial
     *   header, block header, payload or END1, or a missing END1). Null when no truncation
     *   was detected.
     * @property endMarkerPresent whether an END1 marker was found. If block validation aborted
     *   early, this is a diagnostic probe of the physical end of the file (the last 12 bytes)
     *   and does not mean the valid prefix reaches that marker.
     * @property endMarkerTotalFrames totalFrames stored in END1 when present, else null.
     * @property error first error message, or null when [valid].
     * @property metadata decoded optional header metadata, or null when absent or invalid.
     * @property readFailure true when the scan could not read the file (missing, unreadable,
     *   access denied or an I/O error) rather than finding invalid content. A missing file and
     *   a file with a damaged header both yield `valid = false`, but only the former is a
     *   read failure; integrity reports use this to offer a retry instead of a damage verdict.
     */
    data class VerifyResult(
        val valid: Boolean = false,
        val header: Header? = null,
        val blockCount: Long = 0,
        val frameCount: Long = 0,
        val durationMs: Long = 0,
        val encodedPayloadBytes: Long = 0,
        val rawPcmBytes: Long = 0,
        val compressionRatio: Double = 0.0,
        val firstInvalidBlockOffset: Long? = null,
        val truncationOffset: Long? = null,
        val endMarkerPresent: Boolean = false,
        val endMarkerTotalFrames: Long? = null,
        val error: String? = null,
        val metadata: SplgMetadata? = null,
        val readFailure: Boolean = false,
    )

    /**
     * Result of [repair].
     *
     * @property output the newly written file (an existing file at this path is replaced).
     * @property sourceWasValid whether the input was already fully valid before repair.
     * @property blockCount valid blocks copied verbatim from the input.
     * @property frameCount frames in the copied blocks; also written into the new END1.
     * @property copiedBytes input bytes copied verbatim (header, optional metadata and valid
     *   block headers and payloads, no re-encoding).
     * @property droppedTailBytes input length minus [copiedBytes]: the bad/truncated tail that
     *   was discarded. For an already-valid input this is the old 12-byte END1, which was
     *   replaced.
     * @property outputBytes size of [output] in bytes ([copiedBytes] + 12-byte END1).
     */
    data class RepairResult(
        val output: File,
        val sourceWasValid: Boolean,
        val blockCount: Long,
        val frameCount: Long,
        val copiedBytes: Long,
        val droppedTailBytes: Long,
        val outputBytes: Long,
    )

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

    /**
     * Encodes [metadata] as the complete optional metadata section (16-byte chunk header plus
     * TLV payload). Throws [IllegalArgumentException] when a field value is out of its
     * documented bounds (for example more than [SplgMetadata.MAX_BOOKMARKS] bookmarks).
     */
    fun encodeMetadata(metadata: SplgMetadata): ByteArray = SplgMetadataCodec.encode(metadata)

    /**
     * Decodes and validates one complete metadata section as produced by [encodeMetadata].
     * Throws [IllegalArgumentException] for a bad magic/version/length/CRC or field bounds.
     */
    fun decodeMetadata(bytes: ByteArray): SplgMetadata = SplgMetadataCodec.decode(bytes)

    /**
     * Strictly scans and validates the whole SPLG file (never trusting END1 alone).
     *
     * Checks, in order: the 32-byte header (via [decodeHeader]), the optional metadata chunk
     * directly after the header (magic, version, bounded length, payload CRC and TLV field
     * bounds), each block's magic, payload length/payload bounds, payload CRC, raw/deflated
     * decoded size == frames * 2, the 16 MiB decompression cap, non-decreasing block
     * timestamps, each timestamp against
     * `startTimeMillis + cumulativeFrames * 1000 / sampleRate` within [timestampToleranceMs],
     * the presence of END1 at the end of the file, and END1's totalFrames == scanned frames.
     * The metadata chunk may appear at most once and only between the header and the first
     * block; a second or later `"META"` chunk is rejected as out of place. The scan stops at
     * the first invalid or truncated block; [VerifyResult] reports how far the valid prefix
     * reaches.
     *
     * Corrupt or truncated content, and files that cannot be read, are reported as
     * `valid = false` with [VerifyResult.error] set; this function does not throw for them.
     * It throws [IllegalArgumentException] only for a negative tolerance.
     */
    fun verify(file: File, timestampToleranceMs: Long = DEFAULT_TIMESTAMP_TOLERANCE_MS): VerifyResult {
        require(timestampToleranceMs >= 0) { "timestampToleranceMs must not be negative" }
        return scan(file, timestampToleranceMs, onValidBlock = null, rethrowIo = false)
    }

    /**
     * Salvages the valid prefix of [file] into a NEW file at [output] (overwrites [output] if
     * it exists; the input file is never modified, and [output] must not resolve to it).
     *
     * The new file contains the original header and, when present, the optional metadata
     * section copied byte-for-byte, every complete valid block before the first
     * invalid/truncated block copied byte-for-byte (payloads are never re-encoded), and a fresh
     * END1 with the scanned frame count. Validation is the same as [verify] with the default
     * timestamp tolerance; blocks that fail it are dropped together with everything after
     * them. The output is written to a temporary file first and then moved into place, so a
     * failed repair never leaves a partial [output].
     *
     * Throws if the input header or optional metadata is invalid/unreadable
     * ([IllegalArgumentException] for a bad or truncated header/metadata, [IOException] for
     * I/O errors), if [output] is the input file ([IllegalArgumentException]), or if writing
     * fails. No output is created before the header (and any metadata section) has been
     * validated.
     */
    fun repair(file: File, output: File): RepairResult {
        val inputCanonical = file.canonicalFile
        val outputCanonical = output.canonicalFile
        require(inputCanonical != outputCanonical) { "repair output must not be the input file" }

        // Validate the header before touching the output path at all.
        val prefix = readValidPrefix(file)
        val parent = outputCanonical.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Cannot create output directory ${parent.path}")
        }
        val temp = File.createTempFile("splg-repair-", ".tmp", parent)
        var copiedInputBytes = 0L
        var scanResult: VerifyResult? = null
        try {
            FileOutputStream(temp).use { out ->
                out.write(prefix.headerBytes)
                copiedInputBytes += prefix.headerBytes.size
                val metadataBytes = prefix.metadataBytes
                if (metadataBytes != null) {
                    out.write(metadataBytes)
                    copiedInputBytes += metadataBytes.size
                }
                scanResult = scan(file, DEFAULT_TIMESTAMP_TOLERANCE_MS, rethrowIo = true, onValidBlock = { blockHeader, payload ->
                    out.write(blockHeader)
                    out.write(payload)
                    copiedInputBytes += blockHeader.size + payload.size
                })
                val end = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                end.put(END_MAGIC)
                end.putLong(scanResult.frameCount)
                out.write(end.array())
                out.flush()
                out.fd.sync()
            }
            if (outputCanonical.exists() && !outputCanonical.delete()) {
                throw IOException("Cannot overwrite existing file ${outputCanonical.path}")
            }
            if (!temp.renameTo(outputCanonical)) {
                temp.copyTo(outputCanonical, overwrite = true)
                if (!temp.delete()) temp.deleteOnExit()
            }
        } catch (t: Throwable) {
            if (temp.exists()) temp.delete()
            throw t
        }
        val inputLength = file.length()
        val outputBytes = copiedInputBytes + 12
        val scanned = scanResult ?: throw IOException("Scan produced no result for ${file.path}")
        return RepairResult(
            output = outputCanonical,
            sourceWasValid = scanned.valid,
            blockCount = scanned.blockCount,
            frameCount = scanned.frameCount,
            copiedBytes = copiedInputBytes,
            droppedTailBytes = (inputLength - copiedInputBytes).coerceAtLeast(0),
            outputBytes = outputBytes,
        )
    }

    private data class ValidPrefix(
        val headerBytes: ByteArray,
        val metadataBytes: ByteArray?,
    )

    /**
     * Reads and validates the header and the optional metadata section directly after it,
     * returning their raw bytes; throws [IllegalArgumentException] when either is invalid or
     * truncated.
     */
    private fun readValidPrefix(file: File): ValidPrefix {
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            val bytes = ByteArray(HEADER_SIZE)
            val headerRead = readUpTo(input, bytes, HEADER_SIZE)
            require(headerRead == HEADER_SIZE) {
                "Truncated SPLG header (got $headerRead of $HEADER_SIZE bytes)"
            }
            decodeHeader(bytes) // throws IllegalArgumentException / IllegalStateException when invalid
            val meta = readSplgMetadataChunk(input, HEADER_SIZE.toLong())
            if (meta.error != null) {
                throw IllegalArgumentException("Invalid SPLG metadata: ${meta.error}")
            }
            return ValidPrefix(bytes, meta.bytes)
        }
    }

    /** Marker used to pass exceptions thrown by the repair copy callback through [scan]. */
    private class CopyFailure(val original: Throwable) : RuntimeException(original)

    /**
     * Shared streaming scanner behind [verify] and [repair]. [onValidBlock] is invoked, in
     * file order, with the 24-byte block header bytes and the payload bytes of every block
     * that passed all checks; exceptions it throws abort the scan and propagate to the caller.
     */
    private fun scan(
        file: File,
        timestampToleranceMs: Long,
        onValidBlock: ((ByteArray, ByteArray) -> Unit)? = null,
        rethrowIo: Boolean = false,
    ): VerifyResult {
        var header: Header? = null
        var blockCount = 0L
        var frameCount = 0L
        var encodedBytes = 0L
        var rawBytes = 0L
        var firstInvalidBlockOffset: Long? = null
        var truncationOffset: Long? = null
        var endPresent = false
        var endTotal: Long? = null
        var error: String? = null
        var metadata: SplgMetadata? = null
        var readFailure = false
        val fileLength = try {
            file.length()
        } catch (_: Exception) {
            0L
        }
        try {
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
                var offset = 0L
                val headerBytes = ByteArray(HEADER_SIZE)
                val headerRead = readUpTo(input, headerBytes, HEADER_SIZE)
                offset += headerRead
                if (headerRead < HEADER_SIZE) {
                    error = if (headerRead == 0) "Empty file" else "Truncated SPLG header (got $headerRead of $HEADER_SIZE bytes)"
                    truncationOffset = fileLength
                    return@use
                }
                val decoded = try {
                    decodeHeader(headerBytes)
                } catch (e: Exception) {
                    error = e.message ?: "Invalid SPLG header"
                    null
                }
                if (decoded == null) return@use
                header = decoded
                val metaRead = readSplgMetadataChunk(input, offset)
                if (metaRead.error != null) {
                    error = metaRead.error
                    if (metaRead.truncated) truncationOffset = fileLength
                    return@use
                }
                if (metaRead.present) {
                    metadata = metaRead.metadata
                    offset += metaRead.consumedBytes
                }
                var lastTimestamp: Long? = null
                var cumulativeFrames = 0L

                while (true) {
                    val blockStart = offset
                    val magic = ByteArray(4)
                    val magicRead = readUpTo(input, magic, 4)
                    offset += magicRead
                    if (magicRead == 0) {
                        error = "Missing END1 footer (file ends after valid blocks at offset $blockStart)"
                        truncationOffset = fileLength
                        break
                    }
                    if (magicRead < 4) {
                        firstInvalidBlockOffset = blockStart
                        truncationOffset = fileLength
                        error = "Truncated block header at offset $blockStart"
                        break
                    }
                    if (END_MAGIC.contentEquals(magic)) {
                        val footer = ByteArray(8)
                        val footerRead = readUpTo(input, footer, 8)
                        offset += footerRead
                        if (footerRead < 8) {
                            truncationOffset = fileLength
                            error = "Truncated END1 footer at offset $blockStart"
                            break
                        }
                        endPresent = true
                        val total = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN).long
                        endTotal = total
                        if (total != frameCount) {
                            error = "END1 totalFrames $total does not match scanned frames $frameCount"
                        } else if (offset < fileLength) {
                            error = "Unexpected ${fileLength - offset} bytes after END1 at offset $offset"
                        }
                        break
                    }
                    if (META_MAGIC.contentEquals(magic)) {
                        firstInvalidBlockOffset = blockStart
                        error = "Metadata chunk out of place at offset $blockStart " +
                            "(only one chunk is allowed directly after the header)"
                        break
                    }
                    if (!BLOCK_MAGIC.contentEquals(magic)) {
                        firstInvalidBlockOffset = blockStart
                        error = "Bad block magic at offset $blockStart"
                        break
                    }
                    val rest = ByteArray(BLOCK_HEADER_SIZE - 4)
                    val restRead = readUpTo(input, rest, rest.size)
                    offset += restRead
                    if (restRead < rest.size) {
                        firstInvalidBlockOffset = blockStart
                        truncationOffset = fileLength
                        error = "Truncated block header at offset $blockStart"
                        break
                    }
                    val b = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN)
                    val payloadLen = b.int
                    val frames = b.short.toInt() and 0xffff
                    val flags = b.short.toInt() and 0xffff
                    val timestamp = b.long
                    val expectedCrc = b.int

                    if (payloadLen <= 0 || payloadLen > MAX_PAYLOAD_BYTES) {
                        firstInvalidBlockOffset = blockStart
                        error = "Invalid payload length $payloadLen in block at offset $blockStart"
                        break
                    }
                    val rawFlag = (flags and FLAG_PAYLOAD_RAW) != 0
                    if (!rawFlag && decoded.codec != Codec.PCM16_DEFLATE) {
                        firstInvalidBlockOffset = blockStart
                        error = "Block at offset $blockStart is compressed but header codec is ${decoded.codec}"
                        break
                    }
                    if (frames <= 0) {
                        firstInvalidBlockOffset = blockStart
                        error = "Block at offset $blockStart declares zero frames"
                        break
                    }
                    val payload = ByteArray(payloadLen)
                    val payloadRead = readUpTo(input, payload, payloadLen)
                    offset += payloadRead
                    if (payloadRead < payloadLen) {
                        firstInvalidBlockOffset = blockStart
                        truncationOffset = fileLength
                        error = "Truncated block payload at offset $blockStart (expected $payloadLen bytes, got $payloadRead)"
                        break
                    }
                    val crc = CRC32()
                    crc.update(payload)
                    if (crc.value.toInt() != expectedCrc) {
                        firstInvalidBlockOffset = blockStart
                        error = "Block payload CRC mismatch at offset $blockStart"
                        break
                    }
                    val expectedRawSize = frames * 2
                    val rawSize = if (rawFlag) {
                        payload.size
                    } else {
                        inflateStrict(payload, MAX_PAYLOAD_BYTES)?.size ?: -1
                    }
                    if (rawSize != expectedRawSize) {
                        firstInvalidBlockOffset = blockStart
                        error = if (rawSize < 0) {
                            "Block decompression failed at offset $blockStart (or output exceeded $MAX_PAYLOAD_BYTES bytes)"
                        } else {
                            "Block frame count mismatch at offset $blockStart: decoded $rawSize bytes, expected $expectedRawSize for $frames frames"
                        }
                        break
                    }
                    val previousTimestamp = lastTimestamp
                    if (previousTimestamp != null && timestamp < previousTimestamp) {
                        firstInvalidBlockOffset = blockStart
                        error = "Block timestamp $timestamp at offset $blockStart is earlier than previous block timestamp $previousTimestamp"
                        break
                    }
                    val expectedTimestamp = decoded.startTimeMillis + cumulativeFrames * 1000L / decoded.sampleRate
                    val delta = timestamp - expectedTimestamp
                    val deviation = if (delta == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(delta)
                    if (deviation > timestampToleranceMs) {
                        firstInvalidBlockOffset = blockStart
                        error = "Block timestamp $timestamp at offset $blockStart deviates by $deviation ms from expected $expectedTimestamp (tolerance $timestampToleranceMs ms)"
                        break
                    }

                    if (onValidBlock != null) {
                        val blockHeader = ByteArray(BLOCK_HEADER_SIZE)
                        System.arraycopy(magic, 0, blockHeader, 0, 4)
                        System.arraycopy(rest, 0, blockHeader, 4, rest.size)
                        try {
                            onValidBlock(blockHeader, payload)
                        } catch (t: Throwable) {
                            throw CopyFailure(t)
                        }
                    }
                    blockCount++
                    frameCount += frames
                    cumulativeFrames += frames
                    encodedBytes += payloadLen
                    rawBytes += expectedRawSize
                    lastTimestamp = timestamp
                }
            }
        } catch (e: CopyFailure) {
            throw e.original
        } catch (e: IOException) {
            if (rethrowIo) throw e
            readFailure = true
            if (error == null) error = e.message ?: "I/O error: ${e.javaClass.simpleName}"
        } catch (e: SecurityException) {
            readFailure = true
            if (error == null) error = e.message ?: e.javaClass.simpleName
        } catch (e: Exception) {
            if (error == null) error = e.message ?: e.javaClass.simpleName
        }

        // Diagnostic only: if block validation aborted before any footer was reached, look at
        // the physical end of the file so END1 presence/total can still be reported.
        if (error != null && !endPresent && header != null && fileLength >= HEADER_SIZE + 12) {
            try {
                RandomAccessFile(file, "r").use { raf ->
                    val tail = ByteArray(12)
                    raf.seek(fileLength - 12)
                    raf.readFully(tail)
                    if (END_MAGIC.contentEquals(tail.copyOfRange(0, 4))) {
                        endPresent = true
                        endTotal = ByteBuffer.wrap(tail, 4, 8).order(ByteOrder.LITTLE_ENDIAN).long
                    }
                }
            } catch (_: Exception) {
                // Diagnostics only; keep the original error.
            }
        }

        val valid = error == null && header != null && endPresent && endTotal == frameCount
        val durationMs = if (header != null) frameCount * 1000L / header.sampleRate else 0L
        val ratio = if (rawBytes > 0) encodedBytes.toDouble() / rawBytes.toDouble() else 0.0
        return VerifyResult(
            valid = valid,
            header = header,
            blockCount = blockCount,
            frameCount = frameCount,
            durationMs = durationMs,
            encodedPayloadBytes = encodedBytes,
            rawPcmBytes = rawBytes,
            compressionRatio = ratio,
            firstInvalidBlockOffset = firstInvalidBlockOffset,
            truncationOffset = truncationOffset,
            endMarkerPresent = endPresent,
            endMarkerTotalFrames = endTotal,
            error = error,
            metadata = metadata,
            readFailure = readFailure,
        )
    }

    /**
     * Inflates one zlib stream, refusing output above [maxBytes] and unconsumed/trailing input.
     * Returns null on malformed data or cap overflow.
     */
    private fun inflateStrict(data: ByteArray, maxBytes: Int): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(data)
            val out = java.io.ByteArrayOutputStream(minOf(data.size * 2, maxBytes).coerceAtLeast(64))
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.finished()) break
                    return null
                }
                if (out.size() + n > maxBytes) return null
                out.write(buf, 0, n)
            }
            if (inflater.remaining != 0) return null
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    /** Reads up to [length] bytes, returning how many were actually read. */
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

data class SplgBlock(
    val timestampMs: Long,
    val pcm16: ShortArray,
    /** Full 16-bit block flags; unknown/high bits are preserved as stored. */
    val flags: Int = 0,
)

class SplgWriter internal constructor(
    val file: File,
    sampleRate: Int,
    val codec: SplgFormat.Codec,
    blockFrames: Int,
    startTimeMillis: Long,
    private val syncIntervalMs: Long,
    val metadata: SplgMetadata?,
    /**
     * Test seam replacing the real fsync. Production uses `null`, which calls
     * [java.io.FileDescriptor.sync].
     */
    private val syncAction: (() -> Unit)?,
) : Closeable {
    constructor(
        file: File,
        sampleRate: Int,
        codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW,
        blockFrames: Int = 4096,
        startTimeMillis: Long = System.currentTimeMillis(),
        syncIntervalMs: Long = 1000L,
        metadata: SplgMetadata? = null,
    ) : this(file, sampleRate, codec, blockFrames, startTimeMillis, syncIntervalMs, metadata, null)

    val header: SplgFormat.Header
    private val metadataBytes: ByteArray? = metadata?.let { SplgFormat.encodeMetadata(it) }
    private val out = FileOutputStream(file, false)
    private val pending = ShortArray(blockFrames)
    private var pendingCount = 0
    private var blockStartFrame = 0L
    private var totalFrames = 0L
    private var closed = false

    /** Completed blocks, and how many of them are covered by a finished fsync. */
    @Volatile
    private var blocksWritten = 0L

    @Volatile
    private var blocksSynced = 0L

    /** Serializes explicit/close fsyncs with the background periodic fsync. */
    private val syncMutex = Any()
    private val syncStateLock = ReentrantLock()
    private val syncWake = syncStateLock.newCondition()

    @Volatile
    private var syncThread: Thread? = null
    private var syncStopped = false

    var bytesWritten: Long = 0
        private set

    val framesWritten: Long get() = totalFrames

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(blockFrames in 1..65535) { "blockFrames out of range" }
        require(syncIntervalMs > 0L) { "syncIntervalMs must be positive" }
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
        val encodedMetadata = metadataBytes
        if (encodedMetadata != null) {
            out.write(encodedMetadata)
            bytesWritten += encodedMetadata.size
        }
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
            if (pendingCount == pending.size) flushBlock()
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
        if (closed) return
        flushBlock()
        if (sync) syncNow()
    }

    private fun flushBlock() {
        if (pendingCount == 0) return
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
        blocksWritten += 1
        // A slow fsync must never run on the thread that produces captures.
        if (!closed) startPeriodicSync()
    }

    private fun startPeriodicSync() {
        if (syncThread != null) return
        syncStateLock.withLock {
            if (syncStopped || syncThread != null) return
            val thread = Thread({ syncLoop() }, "splg-sync-${file.name}")
            thread.isDaemon = true
            syncThread = thread
            thread.start()
        }
    }

    /**
     * Background periodic fsync: wakes every [syncIntervalMs] and syncs only
     * when blocks were written since the last successful sync. A failure is
     * swallowed here (never thrown at the capture thread) and retried on the
     * next tick; [close] performs the authoritative final sync.
     */
    private fun syncLoop() {
        while (true) {
            syncStateLock.withLock {
                if (syncStopped) return
                try {
                    syncWake.await(syncIntervalMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    // Treated as a regular wakeup; stop is signalled via syncStopped.
                }
                if (syncStopped) return
            }
            val target = blocksWritten
            if (target <= blocksSynced) continue
            try {
                syncBlocks(target)
            } catch (_: Exception) {
                // Keep blocksSynced unchanged so the next tick retries.
            }
        }
    }

    /**
     * Runs fsync on the calling thread for everything written up to [target],
     * serialized with the background sync.
     */
    private fun syncBlocks(target: Long) {
        synchronized(syncMutex) {
            val action = syncAction
            if (action != null) action() else out.fd.sync()
            if (target > blocksSynced) blocksSynced = target
        }
    }

    private fun syncNow() {
        syncBlocks(blocksWritten)
    }

    /** Stops the periodic sync thread and waits for an in-flight fsync to finish. */
    private fun stopPeriodicSync() {
        val thread = syncStateLock.withLock {
            syncStopped = true
            syncWake.signalAll()
            syncThread
        }
        if (thread == null || thread === Thread.currentThread()) return
        var interrupted = false
        while (thread.isAlive) {
            try {
                thread.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            flushBlock()
            // Wait for any in-flight background fsync before writing the end
            // marker and closing the descriptor.
            stopPeriodicSync()
            synchronized(syncMutex) {
                val end = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                end.put(SplgFormat.END_MAGIC)
                end.putLong(totalFrames)
                out.write(end.array())
                bytesWritten += 12
                out.flush()
                val action = syncAction
                if (action != null) action() else out.fd.sync()
                blocksSynced = maxOf(blocksSynced, blocksWritten)
            }
        } finally {
            stopPeriodicSync()
            out.close()
        }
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
    /** Decoded optional header metadata, or null when the file has no metadata section. */
    val metadata: SplgMetadata?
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
        val meta = readSplgMetadataChunk(input, SplgFormat.HEADER_SIZE.toLong())
        metadata = meta.metadata
        if (meta.error != null) {
            input.close()
            throw IllegalArgumentException("Invalid SPLG metadata: ${meta.error}")
        }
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
        if (SplgFormat.META_MAGIC.contentEquals(magic)) {
            error = "Metadata chunk out of place (ignored tail)"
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
        return SplgBlock(timestamp, pcm, flags)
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
        /**
         * Fast path for display: if the physical last 12 bytes of the file are an END1 marker
         * with a non-negative totalFrames, that value is returned without reading any block.
         * Otherwise falls back to [scanFrames]. The trailer is NOT verified, so this is only
         * suitable for quick display; use [strictCountFrames] when the exact frame count
         * matters (export, repair, statistics).
         */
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

        /**
         * Strict frame count: validates the whole file with [SplgFormat.verify] (header, every
         * block's bounds/CRC/decompression/frame count/timestamp, END1 presence and total) and
         * returns the scanned frame count. Throws [IllegalStateException] for a corrupt or
         * truncated file, a half block, or a forged/mismatched END1 instead of returning a
         * bogus count. Never trusts the END1 fast path.
         */
        fun strictCountFrames(file: File): Long {
            val result = SplgFormat.verify(file)
            check(result.valid) { "Invalid SPLG file: ${result.error ?: "unknown error"}" }
            return result.frameCount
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
