package dev.spectralog.core.format

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tests for the optional SPLG header metadata section: legacy byte compatibility, field
 * round-trips, bookmarks, forward-compatible field skipping, strict validation, verify,
 * repair preservation and frame-count paths.
 */
class SplgMetadataTest {
    private val sampleRate = 48_000
    private val blockFrames = 1024
    private val startTime = 1_700_000_000_000L
    private val fileFrames = 10_000
    private val blockStride = SplgFormat.BLOCK_HEADER_SIZE + blockFrames * 2
    private val tempFiles = ArrayList<File>()

    @After
    fun cleanupTempFiles() {
        for (file in tempFiles) file.delete()
    }

    private fun tempFile(name: String): File =
        File.createTempFile("spectralog_meta_${name}_", ".splg").also {
            tempFiles.add(it)
            it.deleteOnExit()
        }

    private fun sine(count: Int = fileFrames): ShortArray =
        ShortArray(count) { (12000 * sin(2.0 * PI * 1000.0 * it / sampleRate)).roundToInt().toShort() }

    private fun header(codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW) = SplgFormat.Header(
        version = SplgFormat.VERSION,
        codec = codec,
        sampleRate = sampleRate,
        channels = 1,
        bitsPerSample = 16,
        blockFrames = blockFrames,
        startTimeMillis = startTime,
    )

    /** Builds a raw SPLG file byte-for-byte by hand (the legacy layout, optionally with metadata). */
    private fun buildRawFile(
        frames: Int,
        section: ByteArray? = null,
        codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(SplgFormat.encodeHeader(header(codec)))
        if (section != null) out.write(section)
        val pcm = sine(frames)
        var frameStart = 0
        while (frameStart < pcm.size) {
            val n = minOf(blockFrames, pcm.size - frameStart)
            val raw = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) raw.putShort(pcm[frameStart + i])
            val payload = raw.array()
            val crc = CRC32()
            crc.update(payload)
            val bh = ByteBuffer.allocate(SplgFormat.BLOCK_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            bh.put(SplgFormat.BLOCK_MAGIC)
            bh.putInt(payload.size)
            bh.putShort(n.toShort())
            bh.putShort(SplgFormat.FLAG_PAYLOAD_RAW.toShort())
            bh.putLong(startTime + frameStart * 1000L / sampleRate)
            bh.putInt(crc.value.toInt())
            out.write(bh.array())
            out.write(payload)
            frameStart += n
        }
        val end = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        end.put(SplgFormat.END_MAGIC)
        end.putLong(pcm.size.toLong())
        out.write(end.array())
        return out.toByteArray()
    }

    private fun writeRawFile(name: String, frames: Int, section: ByteArray? = null): File {
        val file = tempFile(name)
        file.writeBytes(buildRawFile(frames, section))
        return file
    }

    private fun writeWithMetadata(
        name: String,
        metadata: SplgMetadata?,
        codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW,
        frames: Int = fileFrames,
    ): File {
        val file = tempFile(name)
        SplgWriter(
            file = file,
            sampleRate = sampleRate,
            codec = codec,
            blockFrames = blockFrames,
            startTimeMillis = startTime,
            metadata = metadata,
        ).use { it.writePcm16(sine(frames)) }
        return file
    }

    private fun patchInt(file: File, offset: Long, value: Int) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            raf.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
        }
    }

    private fun patchShort(file: File, offset: Long, value: Int) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            raf.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array())
        }
    }

    private fun flipByte(file: File, offset: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            val old = raf.read()
            raf.seek(offset)
            raf.write(old xor 0xff)
        }
    }

    private fun u16(value: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()

    private fun u32(value: Long): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt()).array()

    /** Test-side TLV field encoder mirroring the documented layout. */
    private fun tlv(tag: Int, version: Int, payload: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(tag.toShort())
        b.putShort(version.toShort())
        b.putInt(payload.size)
        b.put(payload)
        return b.array()
    }

    /** Test-side metadata chunk builder (CRC computed over the TLV payload). */
    private fun metaChunk(
        fields: List<ByteArray>,
        version: Int = 1,
        reserved: Int = 0,
        declaredPayloadLen: Int? = null,
    ): ByteArray {
        val payload = ByteArrayOutputStream()
        for (field in fields) payload.write(field)
        val payloadBytes = payload.toByteArray()
        val crc = CRC32()
        crc.update(payloadBytes)
        val b = ByteBuffer.allocate(SplgFormat.META_HEADER_SIZE + payloadBytes.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        b.put(SplgFormat.META_MAGIC)
        b.putShort(version.toShort())
        b.putShort(reserved.toShort())
        b.putInt(declaredPayloadLen ?: payloadBytes.size)
        b.putInt(crc.value.toInt())
        b.put(payloadBytes)
        return b.array()
    }

    /** Complete metadata section of a written file (header + chunk header + payload). */
    private fun metadataSection(file: File): ByteArray {
        val bytes = file.readBytes()
        assertEquals("META", String(bytes, SplgFormat.HEADER_SIZE, 4, Charsets.US_ASCII))
        val payloadLen = ByteBuffer.wrap(bytes, SplgFormat.HEADER_SIZE + 8, 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .int
        return bytes.copyOfRange(
            SplgFormat.HEADER_SIZE,
            SplgFormat.HEADER_SIZE + SplgFormat.META_HEADER_SIZE + payloadLen,
        )
    }

    private fun fieldTags(section: ByteArray): List<Int> {
        val payload = section.copyOfRange(SplgFormat.META_HEADER_SIZE, section.size)
        val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val tags = ArrayList<Int>()
        while (b.hasRemaining()) {
            val tag = b.short.toInt() and 0xffff
            b.short
            val len = b.int
            tags.add(tag)
            b.position(b.position() + len)
        }
        return tags
    }

    /** Tags of the nested analysis TLV payload, or an empty list when tag 9 is absent. */
    private fun analysisFieldTags(section: ByteArray): List<Int> {
        val payload = section.copyOfRange(SplgFormat.META_HEADER_SIZE, section.size)
        val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        while (b.hasRemaining()) {
            val tag = b.short.toInt() and 0xffff
            b.short
            val len = b.int
            if (tag == 9) {
                val nested = ByteBuffer.wrap(payload, b.position(), len)
                    .slice().order(ByteOrder.LITTLE_ENDIAN)
                val tags = ArrayList<Int>()
                while (nested.hasRemaining()) {
                    val nestedTag = nested.short.toInt() and 0xffff
                    nested.short
                    val nestedLen = nested.int
                    tags.add(nestedTag)
                    nested.position(nested.position() + nestedLen)
                }
                return tags
            }
            b.position(b.position() + len)
        }
        return emptyList()
    }

    private fun fullMetadata() = SplgMetadata(
        schemaVersion = SplgMetadata.SCHEMA_VERSION,
        audioSource = "built-in microphone",
        sampleRate = sampleRate,
        channels = 1,
        bitsPerSample = 16,
        codec = SplgFormat.Codec.PCM16_DEFLATE,
        blockFrames = blockFrames,
        startTimeMs = startTime,
        analysis = SplgAnalysisMetadata(
            mode = "RTA",
            fftSize = 4096,
            window = "Hann",
            hop = 2048,
            dcRemoval = true,
            filterPreset = "A-weighting",
            averaging = "POWER_AVERAGE",
        ),
        calibrationOffsetDb = -12.5,
        appVersion = "1.4.0 (测试)",
        bookmarks = listOf(
            SplgBookmark(timestampMs = startTime + 1_000, label = "first"),
            SplgBookmark(timestampMs = startTime + 2_000, label = "事件 🔔"),
            SplgBookmark(timestampMs = startTime + 3_000, label = ""),
        ),
        source = SplgSourceMetadata(
            channels = 2,
            bitsPerSample = 24,
            sampleRate = 96_000,
            rf64 = true,
            downmix = "arithmetic_mean",
        ),
        micCorrectionSha256 = "0123456789abcdef".repeat(4),
    )

    @Test
    fun legacyWriterOutputIsByteIdenticalWithoutMetadata() {
        val file = writeWithMetadata("legacy_bytes", metadata = null)
        val expected = buildRawFile(fileFrames, section = null)
        assertTrue("legacy writer output must not contain metadata", file.readBytes().contentEquals(expected))
        // The first bytes after the 32-byte header are still the first block's magic.
        assertEquals("BLK1", String(file.readBytes(), SplgFormat.HEADER_SIZE, 4, Charsets.US_ASCII))
    }

    @Test
    fun oldStyleFileWithoutMetadataReadsVerifiesRepairsAndCounts() {
        val file = writeRawFile("old_style", fileFrames)
        SplgReader(file).use { reader ->
            assertNull(reader.metadata)
            val blocks = generateSequence { reader.readNext() }.toList()
            assertEquals(10, blocks.size)
            assertNull(reader.error)
            assertTrue(blocks.flatMap { it.pcm16.toList() }.toShortArray().contentEquals(sine()))
        }
        assertEquals(fileFrames.toLong(), SplgReader.scanFrames(file))
        assertEquals(fileFrames.toLong(), SplgReader.countFrames(file))
        assertEquals(fileFrames.toLong(), SplgReader.strictCountFrames(file))
        val verified = SplgFormat.verify(file)
        assertTrue(verified.error, verified.valid)
        assertNull(verified.metadata)

        // Legacy repair still works and produces a file without any metadata section.
        val out = tempFile("old_style_repair")
        val repaired = SplgFormat.repair(file, out)
        assertTrue(repaired.sourceWasValid)
        assertEquals(fileFrames.toLong(), repaired.frameCount)
        val repairedVerified = SplgFormat.verify(out)
        assertTrue(repairedVerified.error, repairedVerified.valid)
        assertNull(repairedVerified.metadata)
        assertEquals("BLK1", String(out.readBytes(), SplgFormat.HEADER_SIZE, 4, Charsets.US_ASCII))
    }

    @Test
    fun allMetadataFieldsRoundTrip() {
        val metadata = fullMetadata()
        val encoded = SplgFormat.encodeMetadata(metadata)
        assertEquals(metadata, SplgFormat.decodeMetadata(encoded))

        val file = writeWithMetadata(
            "all_fields",
            metadata = metadata,
            codec = SplgFormat.Codec.PCM16_DEFLATE,
        )
        assertEquals("META", String(file.readBytes(), SplgFormat.HEADER_SIZE, 4, Charsets.US_ASCII))
        SplgReader(file).use { reader ->
            assertEquals(metadata, reader.metadata)
            assertNull(reader.error)
            var frames = 0
            while (true) {
                val block = reader.readNext() ?: break
                frames += block.pcm16.size
            }
            assertEquals(fileFrames, frames)
            assertNull(reader.error)
        }
        val verified = SplgFormat.verify(file)
        assertTrue(verified.error, verified.valid)
        assertEquals(metadata, verified.metadata)
        assertEquals(fileFrames.toLong(), verified.frameCount)
        assertEquals(fileFrames.toLong(), SplgReader.strictCountFrames(file))
    }

    @Test
    fun absentMetadataDefaultsToNullAndDefaultMetadataHasOnlySchemaVersion() {
        val absent = writeWithMetadata("absent", metadata = null)
        SplgReader(absent).use { reader -> assertNull(reader.metadata) }
        assertNull(SplgFormat.verify(absent).metadata)

        // Supplying a default SplgMetadata writes a valid section carrying schema_version only.
        val defaults = SplgMetadata()
        val section = SplgFormat.encodeMetadata(defaults)
        assertEquals(listOf(1), fieldTags(section))
        assertEquals(defaults, SplgFormat.decodeMetadata(section))

        val file = writeWithMetadata("defaults", metadata = defaults, frames = 0)
        SplgReader(file).use { reader ->
            assertEquals(defaults, reader.metadata)
            assertNull(reader.readNext())
            assertNull(reader.error)
        }
        val verified = SplgFormat.verify(file)
        assertTrue(verified.error, verified.valid)
        assertEquals(defaults, verified.metadata)
        assertEquals(0L, verified.frameCount)
        assertEquals(0L, SplgReader.strictCountFrames(file))
    }

    @Test
    fun bookmarksAreOmittedByDefaultAndOmittedWhenEmpty() {
        assertTrue(SplgMetadata().bookmarks.isEmpty())
        val empty = SplgMetadata(audioSource = "line-in", bookmarks = emptyList())
        val section = SplgFormat.encodeMetadata(empty)
        assertFalse("empty bookmarks must not emit tag 12", fieldTags(section).contains(12))
        assertEquals(empty, SplgFormat.decodeMetadata(section))

        val withBookmarks = fullMetadata()
        val bookmarkedSection = SplgFormat.encodeMetadata(withBookmarks)
        assertTrue("non-empty bookmarks emit tag 12", fieldTags(bookmarkedSection).contains(12))
        assertEquals(withBookmarks, SplgFormat.decodeMetadata(bookmarkedSection))
    }

    @Test
    fun bookmarkLimitAndLabelBounds() {
        val maxBookmarks = List(SplgMetadata.MAX_BOOKMARKS) { index ->
            SplgBookmark(timestampMs = startTime + index, label = "b$index")
        }
        val metadata = SplgMetadata(bookmarks = maxBookmarks)
        val encoded = SplgFormat.encodeMetadata(metadata)
        assertEquals(maxBookmarks, SplgFormat.decodeMetadata(encoded).bookmarks)

        val tooMany = List(SplgMetadata.MAX_BOOKMARKS + 1) { index ->
            SplgBookmark(timestampMs = index.toLong(), label = "b")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(bookmarks = tooMany))
        }
        // The writer rejects before touching the output path.
        val untouched = tempFile("too_many").also { it.delete() }
        assertThrows(IllegalArgumentException::class.java) {
            SplgWriter(untouched, sampleRate, metadata = SplgMetadata(bookmarks = tooMany)).use { }
        }
        assertFalse(untouched.exists())

        val maxLabel = "a".repeat(SplgMetadata.MAX_BOOKMARK_LABEL_BYTES)
        val accepted = SplgMetadata(bookmarks = listOf(SplgBookmark(0L, maxLabel)))
        assertEquals(maxLabel, SplgFormat.decodeMetadata(SplgFormat.encodeMetadata(accepted)).bookmarks.single().label)

        val tooLong = "a".repeat(SplgMetadata.MAX_BOOKMARK_LABEL_BYTES + 1)
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(bookmarks = listOf(SplgBookmark(0L, tooLong))))
        }
        // Unicode is measured in encoded UTF-8 bytes, not characters.
        val unicodeOverLimit = "é".repeat(SplgMetadata.MAX_BOOKMARK_LABEL_BYTES / 2 + 1)
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(bookmarks = listOf(SplgBookmark(0L, unicodeOverLimit))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(bookmarks = listOf(SplgBookmark(-1L, "neg"))))
        }
    }

    @Test
    fun invalidFieldValuesAreRejectedOnWrite() {
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(schemaVersion = 2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(sampleRate = 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(channels = 9))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(bitsPerSample = 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(blockFrames = 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(calibrationOffsetDb = Double.NaN))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(calibrationOffsetDb = Double.POSITIVE_INFINITY))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(
                SplgMetadata(audioSource = "x".repeat(SplgMetadata.MAX_AUDIO_SOURCE_BYTES + 1)),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(
                SplgMetadata(appVersion = "x".repeat(SplgMetadata.MAX_APP_VERSION_BYTES + 1)),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(
                SplgMetadata(
                    analysis = SplgAnalysisMetadata(
                        mode = "x".repeat(SplgMetadata.MAX_ANALYSIS_STRING_BYTES + 1),
                    ),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(analysis = SplgAnalysisMetadata(fftSize = -1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(micCorrectionSha256 = "A".repeat(64)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(micCorrectionSha256 = "0".repeat(63)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplgFormat.encodeMetadata(SplgMetadata(micCorrectionSha256 = "g".repeat(64)))
        }
    }

    @Test
    fun unknownFieldTagAndVersionAreSkipped() {
        val section = metaChunk(
            listOf(
                tlv(1, 1, u32(1)),
                tlv(2, 1, "recorder".toByteArray(Charsets.UTF_8)),
                // Known tag with a future version: skipped by a v1 reader.
                tlv(3, 2, u32(96000)),
                tlv(4, 1, u16(2)),
                // Unknown tag: skipped.
                tlv(100, 1, byteArrayOf(1, 2, 3, 4)),
                // Unknown tag with a future version: skipped.
                tlv(200, 9, "future".toByteArray(Charsets.UTF_8)),
            ),
        )
        val expected = SplgMetadata(
            schemaVersion = 1,
            audioSource = "recorder",
            channels = 2,
        )
        assertEquals(expected, SplgFormat.decodeMetadata(section))

        val file = writeRawFile("unknown_fields", 2048, section)
        SplgReader(file).use { reader -> assertEquals(expected, reader.metadata) }
        val verified = SplgFormat.verify(file)
        assertTrue(verified.error, verified.valid)
        assertEquals(expected, verified.metadata)
        assertEquals(2048L, SplgReader.strictCountFrames(file))
        assertEquals(2048L, SplgReader.scanFrames(file))
    }

    @Test
    fun unknownAnalysisSubFieldsAreSkipped() {
        val analysisPayload = ByteArrayOutputStream().apply {
            write(tlv(1, 1, "RTA".toByteArray(Charsets.UTF_8)))
            write(tlv(4, 1, u32(1024)))
            write(tlv(99, 1, byteArrayOf(7, 7, 7)))
            write(tlv(2, 2, u32(8192))) // future version of fft_size: skipped
        }.toByteArray()
        val section = metaChunk(
            listOf(
                tlv(1, 1, u32(1)),
                tlv(9, 1, analysisPayload),
            ),
        )
        val decoded = SplgFormat.decodeMetadata(section)
        assertEquals(SplgAnalysisMetadata(mode = "RTA", hop = 1024), decoded.analysis)
    }

    @Test
    fun metadataChunkHeaderAndCrcAreValidated() {
        val valid = writeWithMetadata("bad_meta", metadata = fullMetadata())

        // CRC mismatch (flip the stored CRC at offset 32 + 12).
        val badCrc = valid.copyTo(tempFile("bad_meta_crc"), overwrite = true)
        flipByte(badCrc, SplgFormat.HEADER_SIZE + 12L)
        val crcResult = SplgFormat.verify(badCrc)
        assertFalse(crcResult.valid)
        assertTrue(crcResult.error ?: "no error", crcResult.error?.contains("Metadata CRC mismatch") == true)
        assertNull(crcResult.metadata)
        assertThrows(IllegalArgumentException::class.java) { SplgReader(badCrc) }
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(badCrc) }

        // Unsupported chunk version (offset 32 + 4).
        val badVersion = valid.copyTo(tempFile("bad_meta_version"), overwrite = true)
        patchInt(badVersion, SplgFormat.HEADER_SIZE + 4L, 2)
        val versionResult = SplgFormat.verify(badVersion)
        assertFalse(versionResult.valid)
        assertTrue(
            versionResult.error ?: "no error",
            versionResult.error?.contains("Unsupported metadata chunk version 2") == true,
        )
        assertThrows(IllegalArgumentException::class.java) { SplgReader(badVersion) }

        // Non-zero reserved field (offset 32 + 6).
        val badReserved = valid.copyTo(tempFile("bad_meta_reserved"), overwrite = true)
        patchShort(badReserved, SplgFormat.HEADER_SIZE + 6L, 1)
        val reservedResult = SplgFormat.verify(badReserved)
        assertFalse(reservedResult.valid)
        assertTrue(
            reservedResult.error ?: "no error",
            reservedResult.error?.contains("reserved field") == true,
        )

        // Absurd declared payload length is rejected without allocating it.
        val oversized = valid.copyTo(tempFile("bad_meta_oversized"), overwrite = true)
        patchInt(oversized, SplgFormat.HEADER_SIZE + 8L, 0x7fffffff)
        val oversizedResult = SplgFormat.verify(oversized)
        assertFalse(oversizedResult.valid)
        assertTrue(
            oversizedResult.error ?: "no error",
            oversizedResult.error?.contains("Invalid metadata payload length") == true,
        )
        assertThrows(IllegalArgumentException::class.java) { SplgReader(oversized) }
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(oversized) }
    }

    @Test
    fun truncatedMetadataIsRejected() {
        val valid = writeWithMetadata("truncated_meta", metadata = fullMetadata())
        val bytes = valid.readBytes()

        // Cut inside the metadata chunk header (header + 4 magic + 4 of the remaining 12).
        val cutHeader = tempFile("meta_cut_header")
        cutHeader.writeBytes(bytes.copyOfRange(0, SplgFormat.HEADER_SIZE + 8))
        val headerResult = SplgFormat.verify(cutHeader)
        assertFalse(headerResult.valid)
        assertTrue(
            headerResult.error ?: "no error",
            headerResult.error?.contains("Truncated metadata chunk header") == true,
        )
        assertEquals(cutHeader.length(), headerResult.truncationOffset)
        assertThrows(IllegalArgumentException::class.java) { SplgReader(cutHeader) }
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(cutHeader) }

        // Cut inside the metadata payload (header + chunk header + 3 payload bytes).
        val cutPayload = tempFile("meta_cut_payload")
        cutPayload.writeBytes(bytes.copyOfRange(0, SplgFormat.HEADER_SIZE + SplgFormat.META_HEADER_SIZE + 3))
        val payloadResult = SplgFormat.verify(cutPayload)
        assertFalse(payloadResult.valid)
        assertTrue(
            payloadResult.error ?: "no error",
            payloadResult.error?.contains("Truncated metadata payload") == true,
        )
        assertEquals(cutPayload.length(), payloadResult.truncationOffset)
        assertThrows(IllegalArgumentException::class.java) { SplgReader(cutPayload) }
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(cutPayload) }
    }

    @Test
    fun malformedFieldStreamsAreRejected() {
        // Missing schema_version.
        val missingSchema = metaChunk(listOf(tlv(2, 1, "recorder".toByteArray())))
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.decodeMetadata(missingSchema) }

        // Unsupported schema_version value.
        val badSchema = metaChunk(listOf(tlv(1, 1, u32(2))))
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.decodeMetadata(badSchema) }

        // Duplicate field tag.
        val duplicate = metaChunk(listOf(tlv(1, 1, u32(1)), tlv(2, 1, "a".toByteArray()), tlv(2, 1, "b".toByteArray())))
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.decodeMetadata(duplicate) }

        // Field length larger than the remaining payload (truncated by the declared length).
        val truncatedField = metaChunk(listOf(tlv(1, 1, u32(1)), tlv(2, 1, "recorder".toByteArray())))
        // Remove the last two bytes of the audio_source payload without fixing the chunk CRC
        // is caught by CRC first, so build a chunk whose CRC covers the truncated payload.
        val chopped = ByteArrayOutputStream().apply {
            write(truncatedField.copyOfRange(SplgFormat.META_HEADER_SIZE, truncatedField.size - 2))
        }.toByteArray()
        val choppedCrc = CRC32().apply { update(chopped) }.value.toInt()
        val choppedChunk = ByteBuffer.allocate(SplgFormat.META_HEADER_SIZE + chopped.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(SplgFormat.META_MAGIC)
            .putShort(1)
            .putShort(0)
            .putInt(chopped.size)
            .putInt(choppedCrc)
            .put(chopped)
            .array()
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.decodeMetadata(choppedChunk) }

        // Malformed nested analysis field.
        val badAnalysis = metaChunk(listOf(tlv(1, 1, u32(1)), tlv(9, 1, byteArrayOf(0, 1, 0))))
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.decodeMetadata(badAnalysis) }

        // Malformed bookmarks field (declares one entry but no entry bytes follow).
        val badBookmarks = metaChunk(listOf(tlv(1, 1, u32(1)), tlv(12, 1, u16(1))))
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.decodeMetadata(badBookmarks) }
    }

    @Test
    fun duplicateAndOutOfPlaceMetadataAreRejected() {
        val section = SplgFormat.encodeMetadata(fullMetadata())

        // Two metadata chunks directly after the header: the second is out of place.
        val duplicateBytes = ByteArrayOutputStream().apply {
            write(SplgFormat.encodeHeader(header()))
            write(section)
            write(section)
            write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).put(SplgFormat.END_MAGIC).putLong(0).array())
        }.toByteArray()
        val duplicate = tempFile("meta_duplicate")
        duplicate.writeBytes(duplicateBytes)
        val duplicateResult = SplgFormat.verify(duplicate)
        assertFalse(duplicateResult.valid)
        assertTrue(
            duplicateResult.error ?: "no error",
            duplicateResult.error?.contains("Metadata chunk out of place") == true,
        )
        assertEquals(
            (SplgFormat.HEADER_SIZE + section.size).toLong(),
            duplicateResult.firstInvalidBlockOffset,
        )
        SplgReader(duplicate).use { reader ->
            assertEquals(fullMetadata(), reader.metadata)
            assertNull(reader.readNext())
            assertTrue(reader.error?.contains("out of place") == true)
        }
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(duplicate) }

        // Metadata after a data block is also out of place and must not be mistaken for data.
        val block0 = buildRawFile(blockFrames, section = null)
        val afterBlock = tempFile("meta_after_block")
        afterBlock.writeBytes(
            ByteArrayOutputStream().apply {
                write(block0.copyOfRange(0, SplgFormat.HEADER_SIZE + blockStride))
                write(section)
                write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).put(SplgFormat.END_MAGIC).putLong(blockFrames.toLong()).array())
            }.toByteArray(),
        )
        val afterBlockResult = SplgFormat.verify(afterBlock)
        assertFalse(afterBlockResult.valid)
        assertTrue(
            afterBlockResult.error ?: "no error",
            afterBlockResult.error?.contains("Metadata chunk out of place") == true,
        )
        assertEquals(SplgFormat.HEADER_SIZE + blockStride.toLong(), afterBlockResult.firstInvalidBlockOffset)
        assertEquals(1L, afterBlockResult.blockCount)
        assertNull(afterBlockResult.metadata)
        SplgReader(afterBlock).use { reader ->
            assertNotNull(reader.readNext())
            assertNull(reader.readNext())
            assertTrue(reader.error?.contains("out of place") == true)
        }
    }

    @Test
    fun verifyAndStrictCountAcceptValidMetadataForBothCodecs() {
        for (codec in SplgFormat.Codec.entries) {
            val metadata = fullMetadata().copy(codec = codec)
            val file = writeWithMetadata("valid_${codec.name}", metadata, codec = codec)
            val verified = SplgFormat.verify(file)
            assertTrue("codec $codec: ${verified.error}", verified.valid)
            assertEquals(metadata, verified.metadata)
            assertEquals(fileFrames.toLong(), verified.frameCount)
            assertEquals(fileFrames.toLong(), verified.endMarkerTotalFrames)
            assertEquals(fileFrames.toLong(), SplgReader.strictCountFrames(file))
            assertEquals(fileFrames.toLong(), SplgReader.scanFrames(file))
            assertEquals(fileFrames.toLong(), SplgReader.countFrames(file))
        }
    }

    @Test
    fun repairPreservesMetadataByteForByteAndRewritesEnd1() {
        val source = writeWithMetadata("repair_meta", metadata = fullMetadata())
        val sourceBytes = source.readBytes()
        val sourceSection = metadataSection(source)
        // Corrupt block 2's payload: blocks 0 and 1 form the valid prefix.
        val payloadOffset = SplgFormat.HEADER_SIZE + sourceSection.size + 2L * blockStride +
            SplgFormat.BLOCK_HEADER_SIZE
        flipByte(source, payloadOffset + 9)

        val out = tempFile("repair_meta_out")
        val result = SplgFormat.repair(source, out)
        assertFalse(result.sourceWasValid)
        assertEquals(2L, result.blockCount)
        assertEquals(2L * blockFrames, result.frameCount)
        val copied = SplgFormat.HEADER_SIZE + sourceSection.size + 2L * blockStride
        assertEquals(copied, result.copiedBytes)
        assertEquals(sourceBytes.size - copied, result.droppedTailBytes)
        assertEquals(copied + 12, result.outputBytes)

        // The metadata section is copied byte-for-byte at the same position.
        assertTrue(sourceSection.contentEquals(metadataSection(out)))
        val outputBytes = out.readBytes()
        assertTrue(sourceSection.contentEquals(outputBytes.copyOfRange(SplgFormat.HEADER_SIZE, SplgFormat.HEADER_SIZE + sourceSection.size)))

        val verified = SplgFormat.verify(out)
        assertTrue(verified.error, verified.valid)
        assertEquals(fullMetadata(), verified.metadata)
        assertEquals(2L, verified.blockCount)
        assertEquals(2L * blockFrames, verified.frameCount)
        assertEquals(2L * blockFrames, verified.endMarkerTotalFrames)
        assertEquals(2L * blockFrames, SplgReader.strictCountFrames(out))

        // Repairing an already valid file preserves all blocks and the metadata section and
        // only replaces the old END1.
        val out2 = tempFile("repair_meta_out2")
        val second = SplgFormat.repair(out, out2)
        assertTrue(second.sourceWasValid)
        assertEquals(2L, second.blockCount)
        assertEquals(12L, second.droppedTailBytes)
        assertTrue(sourceSection.contentEquals(metadataSection(out2)))
        val verifiedSecond = SplgFormat.verify(out2)
        assertTrue(verifiedSecond.error, verifiedSecond.valid)
        assertEquals(fullMetadata(), verifiedSecond.metadata)
    }

    @Test
    fun repairSalvagesTruncatedMetadataFileWithoutEnd1PreservingMetadata() {
        val source = writeWithMetadata("repair_meta_trunc", metadata = fullMetadata())
        val sourceBytes = source.readBytes()
        val section = metadataSection(source)
        // Cut into the tail block's payload (also removes END1).
        source.writeBytes(sourceBytes.copyOfRange(0, sourceBytes.size - 12 - 500))

        val out = tempFile("repair_meta_trunc_out")
        val result = SplgFormat.repair(source, out)
        assertFalse(result.sourceWasValid)
        assertEquals(9L, result.blockCount)
        assertEquals(9L * blockFrames, result.frameCount)
        assertTrue(section.contentEquals(metadataSection(out)))
        val verified = SplgFormat.verify(out)
        assertTrue(verified.error, verified.valid)
        assertEquals(fullMetadata(), verified.metadata)
        assertEquals(9L * blockFrames, verified.frameCount)
    }

    @Test
    fun unknownCodecAndUnknownBlockMagicStillFailAsBefore() {
        // Unknown codec id in the 32-byte header (recompute the header CRC).
        val unknownCodecFile = tempFile("unknown_codec")
        val headerBytes = SplgFormat.encodeHeader(header()).copyOf()
        ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN).putShort(6, 99)
        val crc = CRC32()
        crc.update(headerBytes, 0, 28)
        ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN).putInt(28, crc.value.toInt())
        unknownCodecFile.writeBytes(headerBytes)
        val codecResult = SplgFormat.verify(unknownCodecFile)
        assertFalse(codecResult.valid)
        assertTrue(codecResult.error ?: "no error", codecResult.error?.contains("Unknown SPLG codec") == true)
        assertNull(codecResult.header)
        assertThrows(IllegalStateException::class.java) { SplgReader(unknownCodecFile) }

        // Unknown block magic after a valid metadata section stops as a bad block, not as
        // out-of-place metadata.
        val section = SplgFormat.encodeMetadata(SplgMetadata(audioSource = "line-in"))
        val unknownMagicFile = tempFile("unknown_block_magic")
        unknownMagicFile.writeBytes(
            ByteArrayOutputStream().apply {
                write(SplgFormat.encodeHeader(header()))
                write(section)
                write("XXXX".toByteArray(Charsets.US_ASCII))
                write(ByteArray(SplgFormat.BLOCK_HEADER_SIZE - 4))
                write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).put(SplgFormat.END_MAGIC).putLong(0).array())
            }.toByteArray(),
        )
        val magicResult = SplgFormat.verify(unknownMagicFile)
        assertFalse(magicResult.valid)
        assertTrue(magicResult.error ?: "no error", magicResult.error?.contains("Bad block magic") == true)
        assertEquals(
            (SplgFormat.HEADER_SIZE + section.size).toLong(),
            magicResult.firstInvalidBlockOffset,
        )
        SplgReader(unknownMagicFile).use { reader ->
            assertNotNull(reader.metadata)
            assertNull(reader.readNext())
            assertTrue(reader.error?.contains("Corrupt block magic") == true)
        }
    }

    @Test
    fun countFramesFastPathAndStrictScanAreUnchangedByMetadata() {
        val file = writeWithMetadata("fast_path", metadata = fullMetadata())
        // Forge the END1 totalFrames: the fast path still trusts it; strict mode rejects it.
        val forgedTotal = 777_777L
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(file.length() - 8)
            raf.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(forgedTotal).array())
        }
        assertEquals(forgedTotal, SplgReader.countFrames(file))
        assertEquals(fileFrames.toLong(), SplgReader.scanFrames(file))
        val verified = SplgFormat.verify(file)
        assertFalse(verified.valid)
        assertTrue(verified.error ?: "no error", verified.error?.contains("777777") == true)
        assertEquals(fullMetadata(), verified.metadata)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(file) }
    }

    @Test
    fun readerExposesMetadataAndStillReturnsAllBlocks() {
        val metadata = fullMetadata().copy(
            bookmarks = listOf(
                SplgBookmark(timestampMs = 0L, label = ""),
                SplgBookmark(timestampMs = Long.MAX_VALUE, label = "末"),
            ),
        )
        val file = writeWithMetadata("reader_blocks", metadata = metadata)
        SplgReader(file).use { reader ->
            assertEquals(metadata, reader.metadata)
            assertNull(reader.error)
            var total = 0
            var blocks = 0
            while (true) {
                val block = reader.readNext() ?: break
                total += block.pcm16.size
                blocks++
            }
            assertEquals(fileFrames, total)
            assertEquals(10, blocks)
            assertEquals(10L, reader.blocksReadCount)
            assertNull(reader.error)
        }
    }

    @Test
    fun metadataSectionIsDeterministic() {
        val metadata = fullMetadata()
        val first = SplgFormat.encodeMetadata(metadata)
        val second = SplgFormat.encodeMetadata(metadata)
        assertTrue(first.contentEquals(second))
        // Fields are emitted in ascending tag order.
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14), fieldTags(first))
        // Payload length is stored little-endian and equals the TLV payload size.
        assertEquals(
            first.size - SplgFormat.META_HEADER_SIZE,
            ByteBuffer.wrap(first, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int,
        )
    }

    @Test
    fun unknownSourceSubTagsAreSkipped() {
        val sourcePayload = ByteArrayOutputStream().apply {
            write(tlv(1, 1, u16(2)))
            write(tlv(99, 1, byteArrayOf(1, 2, 3)))
            write(tlv(2, 1, u16(24)))
        }.toByteArray()
        val section = metaChunk(
            listOf(
                tlv(1, 1, u32(SplgMetadata.SCHEMA_VERSION.toLong())),
                tlv(13, 1, sourcePayload),
            ),
        )
        val file = tempFile("unknown_source_tag")
        file.writeBytes(buildRawFile(frames = 1_000, section = section))
        val result = SplgFormat.verify(file)
        assertTrue(result.error ?: "no error", result.valid)
        assertEquals(
            SplgSourceMetadata(channels = 2, bitsPerSample = 24),
            result.metadata?.source,
        )
        SplgReader(file).use { reader ->
            assertEquals(2, reader.metadata?.source?.channels)
            assertEquals(24, reader.metadata?.source?.bitsPerSample)
        }
    }

    @Test
    fun bandAnalysisOmitsFftOnlyFieldsAndRoundTrips() {
        val analysis = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_THIRD_OCTAVE,
            hop = 1200,
            filterPreset = "SPEECH_BAND",
            averaging = "POWER_AVERAGE",
        )
        val section = SplgFormat.encodeMetadata(SplgMetadata(analysis = analysis))

        assertEquals(listOf(1, 4, 6, 7), analysisFieldTags(section))
        assertEquals(analysis, SplgFormat.decodeMetadata(section).analysis)
    }

    @Test
    fun fftAnalysisKeepsExplicitDcRemovalFalse() {
        val analysis = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_FFT,
            fftSize = 2048,
            window = "VON_HANN",
            hop = 512,
            dcRemoval = false,
            filterPreset = "NONE",
            averaging = "NONE",
        )
        val section = SplgFormat.encodeMetadata(SplgMetadata(analysis = analysis))

        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), analysisFieldTags(section))
        val decoded = SplgFormat.decodeMetadata(section).analysis
        assertEquals(analysis, decoded)
        assertEquals(false, decoded?.dcRemoval)
        assertEquals(true, SplgAnalysisMetadata.isFftMode(decoded!!.mode))
    }

    @Test
    fun sparseRecordOnlyFftIsIdentifiedAndCarriesFftFields() {
        val analysis = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_FFT_RECORD_ONLY_SPARSE,
            fftSize = 4096,
            window = "WELCH",
            hop = 1200,
            dcRemoval = true,
            filterPreset = "DC_BLOCK",
            averaging = "EXPONENTIAL",
        )
        val section = SplgFormat.encodeMetadata(SplgMetadata(analysis = analysis))

        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), analysisFieldTags(section))
        assertEquals(analysis, SplgFormat.decodeMetadata(section).analysis)
        val decoded = SplgFormat.decodeMetadata(section).analysis!!
        assertTrue(SplgAnalysisMetadata.isFftMode(decoded.mode))
        assertEquals(
            SplgAnalysisMetadata.MODE_FFT_RECORD_ONLY_SPARSE,
            decoded.mode,
        )
    }

    @Test
    fun recordOnlyWithoutAnalysisCarriesOnlyModeAndHop() {
        val analysis = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_RECORD_ONLY,
            hop = 1200,
        )
        val section = SplgFormat.encodeMetadata(SplgMetadata(analysis = analysis))

        assertEquals(listOf(1, 4), analysisFieldTags(section))
        assertEquals(analysis, SplgFormat.decodeMetadata(section).analysis)
        assertTrue(SplgAnalysisMetadata.omitsFftFields(analysis.mode))
    }

    @Test
    fun emptyAnalysisRoundTripsAsPresentDefaultsWithoutSubfields() {
        val metadata = SplgMetadata(analysis = SplgAnalysisMetadata())
        val section = SplgFormat.encodeMetadata(metadata)

        assertTrue(fieldTags(section).contains(9))
        assertEquals(emptyList<Int>(), analysisFieldTags(section))
        assertEquals(SplgAnalysisMetadata(), SplgFormat.decodeMetadata(section).analysis)
    }

    @Test
    fun bandMetadataGrowthEqualsChunkSizeAndIsSmallerThanFftMetadata() {
        val band = SplgMetadata(
            audioSource = "built-in microphone",
            sampleRate = sampleRate,
            analysis = SplgAnalysisMetadata(
                mode = SplgAnalysisMetadata.MODE_THIRD_OCTAVE,
                hop = 1200,
                filterPreset = "NONE",
                averaging = "NONE",
            ),
        )
        val fft = band.copy(
            analysis = band.analysis!!.copy(
                mode = SplgAnalysisMetadata.MODE_FFT,
                fftSize = 4096,
                window = "VON_HANN",
                dcRemoval = true,
            ),
        )
        val bandSection = SplgFormat.encodeMetadata(band)
        val fftSection = SplgFormat.encodeMetadata(fft)

        assertTrue(bandSection.size < fftSection.size)
        val legacy = writeWithMetadata("legacy_no_meta_for_growth", metadata = null)
        val withBand = writeWithMetadata("band_for_growth", metadata = band)
        assertEquals(bandSection.size.toLong(), withBand.length() - legacy.length())
        val verified = SplgFormat.verify(withBand)
        assertTrue(verified.error ?: "no error", verified.valid)
        assertEquals(fileFrames.toLong(), SplgReader.countFrames(withBand))
        SplgReader(withBand).use { reader ->
            assertEquals(band.analysis, reader.metadata?.analysis)
            var frames = 0L
            while (true) {
                val block = reader.readNext() ?: break
                frames += block.pcm16.size
            }
            assertEquals(fileFrames.toLong(), frames)
        }
    }
}
