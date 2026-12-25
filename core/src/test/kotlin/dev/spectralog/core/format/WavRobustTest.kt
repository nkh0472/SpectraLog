package dev.spectralog.core.format

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class WavRobustTest {
    private fun tempFile(name: String): File =
        File.createTempFile("spectralog_wav_${name}_", ".tmp").also { it.deleteOnExit() }

    private fun sine(count: Int, fs: Int = 48000): ShortArray =
        ShortArray(count) { (12000 * sin(2.0 * PI * 1000.0 * it / fs)).roundToInt().toShort() }

    private fun le16(v: Int): ByteArray =
        byteArrayOf((v and 0xff).toByte(), ((v ushr 8) and 0xff).toByte())

    private fun le32(v: Long): ByteArray = byteArrayOf(
        (v and 0xff).toByte(),
        ((v ushr 8) and 0xff).toByte(),
        ((v ushr 16) and 0xff).toByte(),
        ((v ushr 24) and 0xff).toByte(),
    )

    private fun u32(bytes: ByteArray, off: Int): Long =
        (bytes[off].toLong() and 0xff) or
            ((bytes[off + 1].toLong() and 0xff) shl 8) or
            ((bytes[off + 2].toLong() and 0xff) shl 16) or
            ((bytes[off + 3].toLong() and 0xff) shl 24)

    private fun u64(bytes: ByteArray, off: Int): Long =
        ByteBuffer.wrap(bytes, off, 8).order(ByteOrder.LITTLE_ENDIAN).long

    private fun ascii(bytes: ByteArray, off: Int, len: Int): String =
        String(bytes, off, len, Charsets.US_ASCII)

    private fun chunk(id: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(le32(body.size.toLong()))
        out.write(body)
        if (body.size and 1 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun pcmFmtBody(
        channels: Int,
        sampleRate: Int,
        bits: Int,
        formatTag: Int = WavCodec.FORMAT_PCM,
    ): ByteArray {
        val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(formatTag.toShort())
        b.putShort(channels.toShort())
        b.putInt(sampleRate)
        b.putInt(sampleRate * channels * (bits / 8))
        b.putShort((channels * (bits / 8)).toShort())
        b.putShort(bits.toShort())
        return b.array()
    }

    private val pcmGuid = byteArrayOf(
        0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
        0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71,
    )

    private val floatGuid = byteArrayOf(
        0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
        0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71,
    )

    /** WAVEFORMATEXTENSIBLE fmt body, truncated to [size] bytes (40 = complete). */
    private fun extensibleFmtBody(
        channels: Int,
        sampleRate: Int,
        bits: Int,
        guid: ByteArray,
        size: Int = 40,
    ): ByteArray {
        val b = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(WavCodec.FORMAT_EXTENSIBLE.toShort())
        b.putShort(channels.toShort())
        b.putInt(sampleRate)
        b.putInt(sampleRate * channels * (bits / 8))
        b.putShort((channels * (bits / 8)).toShort())
        b.putShort(bits.toShort())
        b.putShort(22) // cbSize
        b.putShort(bits.toShort()) // wValidBitsPerSample
        b.putInt(0x4) // dwChannelMask: front center
        b.put(guid)
        return b.array().copyOf(size)
    }

    private fun buildWav(
        fmtBody: ByteArray,
        data: ByteArray,
        extraBeforeData: ByteArray = ByteArray(0),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(le32(0))
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write(chunk("fmt ", fmtBody))
        out.write(extraBeforeData)
        out.write(chunk("data", data))
        val bytes = out.toByteArray()
        System.arraycopy(le32((bytes.size - 8).toLong()), 0, bytes, 4, 4)
        return bytes
    }

    private fun buildRf64(
        declaredDataSize: Long,
        payload: ByteArray,
        includeDs64: Boolean = true,
        dataSizeSentinel: Boolean = true,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RF64".toByteArray(Charsets.US_ASCII))
        out.write(le32(0xffffffffL))
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        if (includeDs64) {
            val ds = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
            ds.putLong(72L + payload.size) // riffSize
            ds.putLong(declaredDataSize) // dataSize
            ds.putLong(payload.size / 2L) // sampleCount
            ds.putInt(0) // tableLength
            out.write(chunk("ds64", ds.array()))
        }
        out.write(chunk("fmt ", pcmFmtBody(1, 8000, 16)))
        out.write("data".toByteArray(Charsets.US_ASCII))
        out.write(le32(if (dataSizeSentinel) 0xffffffffL else declaredDataSize))
        out.write(payload)
        if (payload.size and 1 == 1) out.write(0)
        return out.toByteArray()
    }

    private inline fun assertFailsWithIae(block: () -> Unit): IllegalArgumentException {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return e
        }
        fail("Expected IllegalArgumentException")
        throw AssertionError("unreachable")
    }

    // ---------------------------------------------------------------- extensible

    @Test
    fun extensiblePcmGuidAccepted() {
        val wav = tempFile("ext_pcm")
        val shorts = ShortArray(100) { (it * 13).toShort() }
        val b = ByteBuffer.allocate(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in shorts) b.putShort(s)
        wav.writeBytes(buildWav(extensibleFmtBody(1, 8000, 16, pcmGuid), b.array()))
        val info = WavCodec.info(wav)
        assertEquals(WavCodec.FORMAT_PCM, info.formatTag)
        assertEquals(1, info.channels)
        assertEquals(8000, info.sampleRate)
        assertEquals(16, info.bitsPerSample)
        assertEquals(100L, info.frames)
        assertFalse(info.truncated)
    }

    @Test
    fun extensibleIeeeFloatGuidAccepted() {
        val wav = tempFile("ext_float")
        wav.writeBytes(buildWav(extensibleFmtBody(1, 48000, 32, floatGuid), ByteArray(64)))
        val info = WavCodec.info(wav)
        assertEquals(WavCodec.FORMAT_IEEE_FLOAT, info.formatTag)
        assertEquals(32, info.bitsPerSample)
        assertEquals(16L, info.frames)
        assertFalse(info.truncated)
    }

    @Test
    fun extensibleWrongGuidWithPcmLookingFirstU16IsRejected() {
        val bad = pcmGuid.copyOf()
        // Byte 0/1 still look like KSDATAFORMAT_SUBTYPE_BASE; the rest of the GUID differs.
        bad[10] = 0x01
        assertEquals(1, bad[0].toInt() and 0xff)
        val wav = tempFile("ext_bad_guid")
        wav.writeBytes(buildWav(extensibleFmtBody(1, 8000, 16, bad), ByteArray(32)))
        val ex = assertFailsWithIae { WavCodec.info(wav) }
        assertTrue("message: ${ex.message}", ex.message!!.contains("SubFormat GUID"))
    }

    @Test
    fun extensibleFloatGuidWithWrongTailIsRejected() {
        val bad = floatGuid.copyOf()
        bad[15] = 0x00
        val wav = tempFile("ext_bad_float_guid")
        wav.writeBytes(buildWav(extensibleFmtBody(1, 48000, 32, bad), ByteArray(64)))
        assertFailsWithIae { WavCodec.info(wav) }
    }

    @Test
    fun extensibleTooShortFmtChunkIsRejected() {
        // 26 bytes is what the old parser accepted (only the first u16 of the GUID was read);
        // 39 bytes is one byte short of a complete 40-byte WAVEFORMATEXTENSIBLE.
        for (fmtSize in intArrayOf(26, 39)) {
            val wav = tempFile("ext_short_$fmtSize")
            wav.writeBytes(buildWav(extensibleFmtBody(1, 8000, 16, pcmGuid, fmtSize), ByteArray(32)))
            val ex = assertFailsWithIae { WavCodec.info(wav) }
            assertTrue("size $fmtSize: ${ex.message}", ex.message!!.contains("WAVE_FORMAT_EXTENSIBLE"))
        }
    }

    // ---------------------------------------------------------------- RF64 truncation

    @Test
    fun rf64TruncatedIsClampedByDefaultAndThrowsInStrictMode() {
        val wav = tempFile("rf64_trunc")
        val payload = ByteArray(100) { it.toByte() }
        wav.writeBytes(buildRf64(1000L, payload))

        val info = WavCodec.info(wav)
        assertTrue(info.rf64)
        assertTrue(info.truncated)
        assertEquals(80L, info.dataOffset)
        assertEquals(100L, info.dataSize)
        assertEquals(50L, info.frames)

        // default strict=false still salvages
        assertTrue(WavCodec.info(wav, strict = false).truncated)

        val ex = assertFailsWithIae { WavCodec.info(wav, strict = true) }
        assertTrue("message: ${ex.message}", ex.message!!.contains("1000"))
        assertTrue("message: ${ex.message}", ex.message!!.contains("100"))
    }

    @Test
    fun rf64ValidIsNotTruncatedInEitherMode() {
        val wav = tempFile("rf64_ok")
        val payload = ByteArray(200) { (it * 3).toByte() }
        wav.writeBytes(buildRf64(200L, payload))

        val info = WavCodec.info(wav)
        assertTrue(info.rf64)
        assertFalse(info.truncated)
        assertEquals(200L, info.dataSize)
        assertEquals(100L, info.frames)

        val strictInfo = WavCodec.info(wav, strict = true)
        assertFalse(strictInfo.truncated)
        assertEquals(200L, strictInfo.dataSize)
    }

    @Test
    fun rf64DataSizeSentinelWithoutDs64FallsBackToAvailableBytes() {
        val wav = tempFile("rf64_nods64")
        val payload = ByteArray(120) { it.toByte() }
        wav.writeBytes(buildRf64(0L, payload, includeDs64 = false))

        val info = WavCodec.info(wav)
        assertTrue(info.rf64)
        assertFalse(info.truncated)
        assertEquals(120L, info.dataSize)
        // The "rest of file" fallback is not a truncated declared size, even in strict mode.
        assertEquals(120L, WavCodec.info(wav, strict = true).dataSize)
    }

    @Test
    fun standardRiffTruncatedDataIsClampedAndFlagged() {
        val wav = tempFile("riff_trunc")
        val bytes = buildWav(pcmFmtBody(1, 8000, 16), ByteArray(60))
        // Declare 100 data bytes while only 60 are present.
        System.arraycopy(le32(136L), 0, bytes, 4, 4)
        System.arraycopy(le32(100L), 0, bytes, 40, 4)
        wav.writeBytes(bytes)

        val info = WavCodec.info(wav)
        assertFalse(info.rf64)
        assertTrue(info.truncated)
        assertEquals(44L, info.dataOffset)
        assertEquals(60L, info.dataSize)
        assertEquals(30L, info.frames)

        val ex = assertFailsWithIae { WavCodec.info(wav, strict = true) }
        assertTrue("message: ${ex.message}", ex.message!!.contains("100"))
        assertTrue("message: ${ex.message}", ex.message!!.contains("60"))
    }

    // ---------------------------------------------------------------- export LIST/INFO

    @Test
    fun exportWithListInfoStandardWavIsParseableAndSized() {
        val splg = tempFile("wav_list_src")
        val input = sine(500, 8000)
        SplgWriter(splg, 8000, blockFrames = 128).use { it.writePcm16(input) }

        val listInfo = WavCodec.ListInfo(software = "SpectraLog", comment = "hi!", date = "2026-12-25")
        val expectedList = WavCodec.buildListChunk(listInfo)
        val out = ByteArrayOutputStream()
        WavCodec.export(splg, out, listInfo = listInfo)
        val bytes = out.toByteArray()

        val dataBytes = 500 * 2
        // Header(36) + LIST + data header(8) + PCM data.
        assertEquals(36 + expectedList.size + 8 + dataBytes, bytes.size)
        assertEquals((bytes.size - 8).toLong(), u32(bytes, 4))

        // LIST precedes data, type INFO, subchunks ISFT/ICMT/ICRD with even padding.
        assertEquals("LIST", ascii(bytes, 36, 4))
        val listPayloadSize = u32(bytes, 40).toInt()
        assertEquals(expectedList.size - 8, listPayloadSize)
        assertEquals("INFO", ascii(bytes, 44, 4))

        assertEquals("ISFT", ascii(bytes, 48, 4))
        assertEquals(10L, u32(bytes, 52))
        assertEquals("SpectraLog", ascii(bytes, 56, 10))

        assertEquals("ICMT", ascii(bytes, 66, 4))
        assertEquals(3L, u32(bytes, 70))
        assertEquals("hi!", ascii(bytes, 74, 3))
        assertEquals(0, bytes[77].toInt()) // odd-length value zero-padded

        assertEquals("ICRD", ascii(bytes, 78, 4))
        assertEquals(10L, u32(bytes, 82))
        assertEquals("2026-12-25", ascii(bytes, 86, 10))

        val listChunkBytes = 8 + listPayloadSize
        assertEquals(listChunkBytes, expectedList.size)
        val dataHeaderOff = 36 + listChunkBytes
        assertEquals(96, dataHeaderOff)
        assertEquals("data", ascii(bytes, dataHeaderOff, 4))
        assertEquals(dataBytes.toLong(), u32(bytes, dataHeaderOff + 4))

        // PCM payload is unchanged and little-endian.
        for (i in input.indices) {
            val expected = le16(input[i].toInt())
            assertEquals("sample $i low", expected[0], bytes[dataHeaderOff + 8 + i * 2])
            assertEquals("sample $i high", expected[1], bytes[dataHeaderOff + 8 + i * 2 + 1])
        }

        // WavCodec.parse finds the data chunk after skipping LIST.
        val wav = tempFile("wav_list_out")
        wav.writeBytes(bytes)
        val info = WavCodec.info(wav)
        assertEquals(WavCodec.FORMAT_PCM, info.formatTag)
        assertEquals(8000, info.sampleRate)
        assertEquals(1, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals(500L, info.frames)
        assertEquals((dataHeaderOff + 8).toLong(), info.dataOffset)
        assertEquals(dataBytes.toLong(), info.dataSize)
        assertFalse(info.truncated)

        // Exported header is exactly buildHeader for the same inputs.
        assertArrayEquals(
            WavCodec.buildHeader(8000, 1, 500, dataBytes.toLong(), listInfo),
            bytes.copyOfRange(0, dataHeaderOff + 8),
        )
    }

    @Test
    fun exportListInfoWritesOnlyNonNullSubchunks() {
        val splg = tempFile("wav_list_partial")
        SplgWriter(splg, 8000).use { it.writePcm16(sine(16, 8000)) }
        val out = ByteArrayOutputStream()
        WavCodec.export(splg, out, listInfo = WavCodec.ListInfo(software = null, comment = "c"))
        val bytes = out.toByteArray()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text.contains("LIST"))
        assertTrue(text.contains("INFO"))
        assertFalse(text.contains("ISFT"))
        assertTrue(text.contains("ICMT"))
        assertFalse(text.contains("ICRD"))
        // LIST chunk size: INFO(4) + ICMT(8 + 1 + 1 pad) = 14.
        assertEquals(14L, u32(bytes, 40))
        assertEquals(36 + 8 + 14 + 8 + 32, bytes.size)
        assertEquals((bytes.size - 8).toLong(), u32(bytes, 4))
        val wav = tempFile("wav_list_partial_out")
        wav.writeBytes(bytes)
        assertEquals(16L, WavCodec.info(wav).frames)
    }

    @Test
    fun exportWithoutListInfoKeepsLegacyLayout() {
        val splg = tempFile("wav_nolist")
        SplgWriter(splg, 8000).use { it.writePcm16(sine(500, 8000)) }
        val out = ByteArrayOutputStream()
        WavCodec.export(splg, out)
        val bytes = out.toByteArray()
        assertEquals(44 + 500 * 2, bytes.size)
        assertEquals("data", ascii(bytes, 36, 4))
        assertEquals("RIFF", ascii(bytes, 0, 4))
        assertEquals((36 + 500 * 2).toLong(), u32(bytes, 4))
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("LIST"))
        assertArrayEquals(
            WavCodec.buildHeader(8000, 1, 500, 1000L, null),
            bytes.copyOfRange(0, 44),
        )
    }

    // ---------------------------------------------------------------- RF64 header with LIST

    @Test
    fun rf64HeaderWithListInfoHasExactDs64Sizes() {
        val dataBytes = 0x1_0000_0000L + 4096L
        val frames = dataBytes / 2
        val listInfo = WavCodec.ListInfo(comment = "odd")
        val listChunk = WavCodec.buildListChunk(listInfo)
        val header = WavCodec.buildHeader(48000, 1, frames, dataBytes, listInfo)

        assertEquals("RF64", ascii(header, 0, 4))
        assertEquals(0xffffffffL, u32(header, 4))
        assertEquals("WAVE", ascii(header, 8, 4))
        assertEquals("ds64", ascii(header, 12, 4))
        assertEquals(28L, u32(header, 16))
        assertEquals(72L + listChunk.size + dataBytes, u64(header, 20)) // ds64.riffSize
        assertEquals(dataBytes, u64(header, 28)) // ds64.dataSize
        assertEquals(frames, u64(header, 36)) // ds64.sampleCount
        assertEquals(0L, u32(header, 44)) // ds64.tableLength
        assertEquals(80 + listChunk.size, header.size)

        assertEquals("fmt ", ascii(header, 48, 4))
        assertEquals("LIST", ascii(header, 72, 4))
        val listPayloadSize = u32(header, 76).toInt()
        assertEquals(listChunk.size - 8, listPayloadSize)
        assertEquals("INFO", ascii(header, 80, 4))
        val dataHeaderOff = 72 + 8 + listPayloadSize
        assertEquals("data", ascii(header, dataHeaderOff, 4))
        assertEquals(0xffffffffL, u32(header, dataHeaderOff + 4)) // RF64 data size sentinel
        assertEquals(header.size, dataHeaderOff + 8)
        // ds64.riffSize covers every byte after the leading 8-byte RIFF size field:
        // file size = header + dataBytes, so riffSize = header.size - 8 + dataBytes.
        assertEquals(header.size - 8 + dataBytes, u64(header, 20))
        // Offsets in ds64.riffSize: 72 bytes of RF64/ds64/fmt + LIST + data header + payload.
        assertEquals(72L + listChunk.size + dataBytes, u64(header, 20))
    }

    @Test
    fun rf64HeaderWithoutListInfoMatchesLegacyLayout() {
        val dataBytes = 0x1_0000_0000L
        val header = WavCodec.buildHeader(48000, 1, dataBytes / 2, dataBytes, null)
        assertEquals("RF64", ascii(header, 0, 4))
        assertEquals(80, header.size)
        assertEquals(72L + dataBytes, u64(header, 20))
        assertEquals(dataBytes, u64(header, 28))
        assertEquals("data", ascii(header, 72, 4))
        assertEquals(0xffffffffL, u32(header, 76))
    }

    @Test
    fun rf64SelectedWhenRiffSizeOverflowsDueToListChunk() {
        // dataSize itself still fits the u32 sentinel, but RIFF size (header + LIST + data) does not.
        val dataBytes = 0xffff_ffc0L
        val listInfo = WavCodec.ListInfo(comment = "x".repeat(100))
        val listChunk = WavCodec.buildListChunk(listInfo)
        assertTrue(36L + listChunk.size + dataBytes > 0xffffffffL)

        val header = WavCodec.buildHeader(48000, 1, dataBytes / 2, dataBytes, listInfo)
        assertEquals("RF64", ascii(header, 0, 4))
        assertEquals(80 + listChunk.size, header.size)
        assertEquals(72L + listChunk.size + dataBytes, u64(header, 20))
        assertEquals(dataBytes, u64(header, 28))
        assertEquals(0xffffffffL, u32(header, 72 + listChunk.size + 4))
    }

    @Test
    fun importAttachesSourceMetadataToSplg() {
        val frames = 480
        val data = ByteArray(frames * 2 * 3)
        val wav = tempFile("stereo24")
        wav.writeBytes(buildWav(extensibleFmtBody(2, 48000, 24, pcmGuid), data))
        val out = tempFile("stereo24_splg")
        val metadata = SplgMetadata(
            audioSource = "wav",
            sampleRate = 48000,
            channels = 1,
            bitsPerSample = 16,
            codec = SplgFormat.Codec.PCM16_RAW,
            source = SplgSourceMetadata(
                channels = 2,
                bitsPerSample = 24,
                sampleRate = 48000,
                rf64 = false,
                downmix = "arithmetic_mean",
            ),
        )
        WavCodec.import(wav, out, SplgFormat.Codec.PCM16_RAW, metadata = metadata)
        SplgReader(out).use { reader ->
            assertEquals(metadata, reader.metadata)
            assertEquals(48000, reader.header.sampleRate)
            assertEquals(1, reader.header.channels)
            assertEquals(frames.toLong(), SplgReader.scanFrames(out))
        }
        val verify = SplgFormat.verify(out)
        assertTrue(verify.error ?: "no error", verify.valid)
        assertEquals(metadata.source, verify.metadata?.source)
    }
}
