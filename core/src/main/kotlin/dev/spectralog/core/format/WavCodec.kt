package dev.spectralog.core.format

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavCodec {
    const val FORMAT_PCM = 1
    const val FORMAT_IEEE_FLOAT = 3
    const val FORMAT_EXTENSIBLE = 0xFFFE

    /** On-disk (little-endian GUID layout) bytes of KSDATAFORMAT_SUBTYPE_PCM. */
    private val KSDATAFORMAT_SUBTYPE_PCM = byteArrayOf(
        0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
        0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71,
    )

    /** On-disk (little-endian GUID layout) bytes of KSDATAFORMAT_SUBTYPE_IEEE_FLOAT. */
    private val KSDATAFORMAT_SUBTYPE_IEEE_FLOAT = byteArrayOf(
        0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
        0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71,
    )

    /** Optional RIFF LIST/INFO metadata written by [export]. Non-null fields become ISFT/ICMT/ICRD subchunks. */
    data class ListInfo(
        val software: String? = "SpectraLog",
        val comment: String? = null,
        val date: String? = null,
    )

    data class WavInfo(
        val formatTag: Int,
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long,
        val rf64: Boolean,
        /**
         * True when the declared data chunk size exceeded the bytes available in the file
         * and was clamped to the remaining bytes. Always false when parsed with strict = true
         * (a truncated file throws instead).
         */
        val truncated: Boolean = false,
    ) {
        val blockAlign: Int get() = channels * ((bitsPerSample + 7) / 8)
        val frames: Long get() = if (blockAlign > 0) dataSize / blockAlign else 0L
    }

    /**
     * Parse a WAV/RF64 header.
     *
     * @param strict when true, a declared data chunk size larger than the available file bytes
     *   throws [IllegalArgumentException] instead of being clamped (salvage mode).
     */
    fun parse(raf: RandomAccessFile, strict: Boolean = false): WavInfo {
        raf.seek(0)
        val head = ByteArray(12)
        raf.readFully(head)
        val riff = String(head, 0, 4, Charsets.US_ASCII)
        require(riff == "RIFF" || riff == "RF64") { "Not a RIFF/WAVE file" }
        require(String(head, 8, 4, Charsets.US_ASCII) == "WAVE") { "Missing WAVE marker" }
        val rf64 = riff == "RF64"
        var formatTag = 0
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var ds64DataSize = -1L
        var dataOffset = -1L
        var dataSize = -1L
        var truncated = false
        val chunkHeader = ByteArray(8)
        while (true) {
            if (raf.filePointer + 8 > raf.length()) break
            raf.readFully(chunkHeader)
            val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
            val sizeU32 = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            when (id) {
                "ds64" -> {
                    val body = ByteArray(sizeU32.toInt().coerceAtMost(1024 * 1024))
                    raf.readFully(body)
                    // riffSize, dataSize, sampleCount, tableLength
                    if (body.size >= 24) {
                        ds64DataSize = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getLong(8)
                    }
                    // The whole chunk body (including any 12-byte table entries) was read above.
                    val skip = sizeU32 - body.size
                    if (skip > 0) raf.seek(raf.filePointer + skip)
                    if (sizeU32 and 1L != 0L) raf.seek(raf.filePointer + 1)
                }
                "fmt " -> {
                    val body = ByteArray(sizeU32.toInt().coerceAtMost(1024 * 1024))
                    raf.readFully(body)
                    val b = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
                    require(body.size >= 16) { "Truncated WAV fmt chunk" }
                    formatTag = b.short.toInt() and 0xffff
                    channels = b.short.toInt() and 0xffff
                    sampleRate = b.int
                    b.int // byte rate
                    b.short // block align
                    bits = b.short.toInt() and 0xffff
                    if (formatTag == FORMAT_EXTENSIBLE) {
                        require(body.size >= 40) {
                            "Truncated WAVE_FORMAT_EXTENSIBLE fmt chunk: ${body.size} bytes, " +
                                "need at least 40 bytes for the SubFormat GUID"
                        }
                        val subFormat = body.copyOfRange(24, 40)
                        val subFormatHex = subFormat.joinToString(" ") { "%02X".format(it.toInt() and 0xff) }
                        formatTag = when {
                            subFormat.contentEquals(KSDATAFORMAT_SUBTYPE_PCM) -> FORMAT_PCM
                            subFormat.contentEquals(KSDATAFORMAT_SUBTYPE_IEEE_FLOAT) -> FORMAT_IEEE_FLOAT
                            else -> throw IllegalArgumentException(
                                "Unsupported WAVE_FORMAT_EXTENSIBLE SubFormat GUID: $subFormatHex"
                            )
                        }
                    }
                    val pad = (sizeU32 and 1L)
                    if (pad != 0L) raf.seek(raf.filePointer + 1)
                }
                "data" -> {
                    dataOffset = raf.filePointer
                    val available = raf.length() - dataOffset
                    // Declared size: ds64.dataSize for RF64 with the 0xFFFFFFFF placeholder,
                    // otherwise the chunk's own u32 size. A 0xFFFFFFFF size without a usable
                    // ds64 value is treated as "rest of file" (legacy streaming sentinel).
                    val declared: Long = when {
                        rf64 && sizeU32 == 0xffffffffL && ds64DataSize >= 0 -> ds64DataSize
                        sizeU32 == 0xffffffffL -> -1L
                        else -> sizeU32
                    }
                    if (declared < 0) {
                        dataSize = available
                    } else if (declared > available) {
                        if (strict) {
                            throw IllegalArgumentException(
                                "WAV data chunk declares $declared bytes but only $available bytes are available"
                            )
                        }
                        dataSize = available
                        truncated = true
                    } else {
                        dataSize = declared
                    }
                    break
                }
                else -> {
                    raf.seek(raf.filePointer + sizeU32 + (sizeU32 and 1L))
                }
            }
        }
        require(formatTag != 0 && channels in 1..8 && sampleRate > 0 && bits in 8..32 && bits % 8 == 0) {
            "Unsupported WAV format"
        }
        require(formatTag == FORMAT_PCM || formatTag == FORMAT_IEEE_FLOAT) { "Unsupported WAV encoding $formatTag" }
        require(dataOffset >= 0 && dataSize >= 0) { "WAV has no data chunk" }
        require(formatTag != FORMAT_IEEE_FLOAT || bits == 32) { "Only 32-bit float WAV is supported" }
        return WavInfo(formatTag, channels, sampleRate, bits, dataOffset, dataSize, rf64, truncated)
    }

    fun info(file: File, strict: Boolean = false): WavInfo =
        RandomAccessFile(file, "r").use { parse(it, strict) }

    /**
     * Write an in-memory mono PCM16 WAV file (RIFF, or RF64 when the payload exceeds 4 GiB).
     * The header reuses [buildHeader] so the layout matches [export]; samples are streamed in
     * small little-endian blocks. The caller keeps ownership of [out] (not closed here).
     */
    fun writePcm16Mono(
        out: OutputStream,
        sampleRate: Int,
        samples: ShortArray,
        listInfo: ListInfo? = null,
    ) {
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
        val dataBytes = samples.size.toLong() * 2L
        val buffered = BufferedOutputStream(out, 64 * 1024)
        buffered.write(buildHeader(sampleRate, 1, samples.size.toLong(), dataBytes, listInfo))
        val chunk = ByteArray(PCM16_CHUNK_SAMPLES * 2)
        var offset = 0
        while (offset < samples.size) {
            val n = minOf(PCM16_CHUNK_SAMPLES, samples.size - offset)
            for (i in 0 until n) {
                val value = samples[offset + i].toInt()
                chunk[i * 2] = (value and 0xff).toByte()
                chunk[i * 2 + 1] = ((value ushr 8) and 0xff).toByte()
            }
            buffered.write(chunk, 0, n * 2)
            offset += n
        }
        buffered.flush()
    }

    private const val PCM16_CHUNK_SAMPLES = 8192

    /**
     * Write a PCM16 WAV (or RF64 when the payload or, with [listInfo], the RIFF size would
     * exceed 4 GiB). Streams blocks from the SPLG file; the input is never loaded completely
     * into memory.
     *
     * @param listInfo when non-null, a `LIST`/`INFO` chunk (ISFT/ICMT/ICRD for the non-null
     *   fields) is written between `fmt ` and `data`, and the RIFF/ds64 size fields include it.
     *   When null the output bytes are identical to the legacy layout.
     */
    fun export(
        splgFile: File,
        out: OutputStream,
        onProgress: ((Long, Long) -> Unit)? = null,
        listInfo: ListInfo? = null,
    ) {
        val frames = SplgReader.countFrames(splgFile)
        val sampleRate: Int
        val channels: Int
        SplgReader(splgFile).use { reader ->
            sampleRate = reader.header.sampleRate
            channels = reader.header.channels
        }
        require(channels == 1) { "Only mono SPLG is supported" }
        val dataBytes = frames * channels * 2L
        val buffered = BufferedOutputStream(out, 64 * 1024)
        val header = buildHeader(sampleRate, channels, frames, dataBytes, listInfo)
        buffered.write(header)
        var written = 0L
        SplgReader(splgFile).use { reader ->
            while (true) {
                val block = reader.readNext() ?: break
                val payload = ByteBuffer.allocate(block.pcm16.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (s in block.pcm16) payload.putShort(s)
                buffered.write(payload.array())
                written += block.pcm16.size
                onProgress?.invoke(written, frames)
            }
        }
        buffered.flush()
    }

    /**
     * Build the WAV/RF64 header (through the `data` chunk header). Exposed internally so tests
     * can verify RF64 size arithmetic without materializing a multi-gigabyte payload.
     */
    internal fun buildHeader(
        sampleRate: Int,
        channels: Int,
        frames: Long,
        dataBytes: Long,
        listInfo: ListInfo?,
    ): ByteArray {
        val listChunk = buildListChunk(listInfo)
        val riffSize = 36L + listChunk.size + dataBytes
        val rf64 = dataBytes > 0xffffffffL || riffSize > 0xffffffffL
        return if (rf64) {
            val b = ByteBuffer.allocate(80 + listChunk.size).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RF64".toByteArray(Charsets.US_ASCII))
            b.putInt(0xffffffff.toInt())
            b.put("WAVE".toByteArray(Charsets.US_ASCII))
            b.put("ds64".toByteArray(Charsets.US_ASCII))
            b.putInt(28)
            b.putLong(72L + listChunk.size + dataBytes)
            b.putLong(dataBytes)
            b.putLong(frames)
            b.putInt(0)
            putFmt(b, sampleRate, channels, 16)
            b.put(listChunk)
            b.put("data".toByteArray(Charsets.US_ASCII))
            b.putInt(0xffffffff.toInt())
            b.array()
        } else {
            val b = ByteBuffer.allocate(44 + listChunk.size).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray(Charsets.US_ASCII))
            b.putInt((36L + listChunk.size + dataBytes).toInt())
            b.put("WAVE".toByteArray(Charsets.US_ASCII))
            putFmt(b, sampleRate, channels, 16)
            b.put(listChunk)
            b.put("data".toByteArray(Charsets.US_ASCII))
            b.putInt(dataBytes.toInt())
            b.array()
        }
    }

    /**
     * Build a complete RIFF `LIST`/`INFO` chunk (id + size + payload, including the trailing pad
     * byte if the payload is odd), or an empty array when [listInfo] is null. Subchunks are
     * written for non-null fields only: ISFT (software), ICMT (comment), ICRD (date), UTF-8
     * encoded, each zero-padded to an even length.
     */
    internal fun buildListChunk(listInfo: ListInfo?): ByteArray {
        if (listInfo == null) return ByteArray(0)
        val payload = ByteArrayOutputStream()
        payload.write("INFO".toByteArray(Charsets.US_ASCII))
        fun putSubChunk(id: String, value: String?) {
            if (value == null) return
            val data = value.toByteArray(Charsets.UTF_8)
            payload.write(id.toByteArray(Charsets.US_ASCII))
            payload.write(le32(data.size.toLong()))
            payload.write(data)
            if (data.size and 1 == 1) payload.write(0)
        }
        putSubChunk("ISFT", listInfo.software)
        putSubChunk("ICMT", listInfo.comment)
        putSubChunk("ICRD", listInfo.date)
        val body = payload.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("LIST".toByteArray(Charsets.US_ASCII))
        out.write(le32(body.size.toLong()))
        out.write(body)
        if (body.size and 1 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun le32(value: Long): ByteArray =
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value ushr 8) and 0xff).toByte(),
            ((value ushr 16) and 0xff).toByte(),
            ((value ushr 24) and 0xff).toByte(),
        )

    private fun putFmt(b: ByteBuffer, sampleRate: Int, channels: Int, bits: Int) {
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(FORMAT_PCM.toShort())
        b.putShort(channels.toShort())
        b.putInt(sampleRate)
        b.putInt(sampleRate * channels * (bits / 8))
        b.putShort((channels * (bits / 8)).toShort())
        b.putShort(bits.toShort())
    }

    /**
     * Convert a WAV file to SPLG mono PCM16, downmixing multi-channel input.
     * Supports PCM 8/16/24/32 and IEEE float 32.
     */
    fun import(
        wavFile: File,
        outSplg: File,
        codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW,
        onProgress: ((Long) -> Unit)? = null,
        metadata: SplgMetadata? = null,
    ) {
        RandomAccessFile(wavFile, "r").use { raf ->
            val info = parse(raf)
            val frames = info.frames
            val bytesPerFrame = info.blockAlign
            SplgWriter(outSplg, info.sampleRate, codec, metadata = metadata).use { writer ->
                raf.seek(info.dataOffset)
                val framesPerChunk = 8192
                val raw = ByteArray(framesPerChunk * bytesPerFrame)
                if (info.formatTag == FORMAT_PCM && info.bitsPerSample == 16 && info.channels == 1) {
                    val pcm = ShortArray(framesPerChunk)
                    var done = 0L
                    while (done < frames) {
                        val n = minOf(framesPerChunk.toLong(), frames - done).toInt()
                        val byteCount = n * 2
                        val chunk = if (byteCount == raw.size) raw else ByteArray(byteCount)
                        raf.readFully(chunk)
                        ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm, 0, n)
                        writer.writePcm16(pcm, 0, n)
                        done += n
                        onProgress?.invoke(done)
                    }
                } else {
                    val mono = FloatArray(framesPerChunk)
                    var done = 0L
                    while (done < frames) {
                        val n = minOf(framesPerChunk.toLong(), frames - done).toInt()
                        val byteCount = n * bytesPerFrame
                        raf.readFully(raw, 0, byteCount)
                        for (f in 0 until n) {
                            var acc = 0.0
                            val base = f * bytesPerFrame
                            for (c in 0 until info.channels) {
                                acc += decodeSample(raw, base + c * (info.bitsPerSample / 8), info)
                            }
                            mono[f] = (acc / info.channels).toFloat()
                        }
                        writer.writeNormalized(mono, 0, n)
                        done += n
                        onProgress?.invoke(done)
                    }
                }
            }
        }
    }

    private fun decodeSample(raw: ByteArray, off: Int, info: WavInfo): Double {
        return if (info.formatTag == FORMAT_IEEE_FLOAT) {
            val bits = (raw[off].toInt() and 0xff) or
                ((raw[off + 1].toInt() and 0xff) shl 8) or
                ((raw[off + 2].toInt() and 0xff) shl 16) or
                ((raw[off + 3].toInt() and 0xff) shl 24)
            Float.fromBits(bits).toDouble()
        } else {
            when (info.bitsPerSample) {
                8 -> ((raw[off].toInt() and 0xff) - 128) / 128.0
                16 -> {
                    val v = (raw[off].toInt() and 0xff) or ((raw[off + 1].toInt() and 0xff) shl 8)
                    v.toShort() / 32768.0
                }
                24 -> {
                    var v = (raw[off].toInt() and 0xff) or
                        ((raw[off + 1].toInt() and 0xff) shl 8) or
                        ((raw[off + 2].toInt() and 0xff) shl 16)
                    if (v and 0x800000 != 0) v = v or -0x1000000
                    v / 8388608.0
                }
                32 -> {
                    val v = (raw[off].toInt() and 0xff) or
                        ((raw[off + 1].toInt() and 0xff) shl 8) or
                        ((raw[off + 2].toInt() and 0xff) shl 16) or
                        ((raw[off + 3].toInt() and 0xff) shl 24)
                    v / 2147483648.0
                }
                else -> error("Unsupported PCM width")
            }
        }
    }
}
