package dev.spectralog.core.format

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32

/**
 * One timestamped bookmark stored in the optional SPLG header metadata section.
 *
 * @property timestampMs Unix timestamp in milliseconds; must be non-negative.
 * @property label optional short UTF-8 label (at most
 *   [SplgMetadata.MAX_BOOKMARK_LABEL_BYTES] encoded bytes). Empty labels are allowed.
 */
data class SplgBookmark(
    val timestampMs: Long,
    val label: String = "",
)

/**
 * Analysis settings captured alongside a recording in the optional SPLG header metadata.
 * All properties are informational; absent sub-fields decode to these defaults.
 */
data class SplgAnalysisMetadata(
    val mode: String = "",
    val fftSize: Int = 0,
    val window: String = "",
    val hop: Int = 0,
    val dcRemoval: Boolean = false,
    val filterPreset: String = "",
    val averaging: String = "",
) {
    companion object {
        /** Normal per-hop FFT analysis. */
        const val MODE_FFT = "FFT"

        /** Normal 1/3-octave band analysis; FFT-only fields do not apply. */
        const val MODE_THIRD_OCTAVE = "THIRD_OCTAVE"

        /** Normal constant-Q band analysis; FFT-only fields do not apply. */
        const val MODE_CQT = "CQT"

        /**
         * Record-only capture with CSV: a sparse FFT is run only when a CSV row is
         * due (roughly once per second), with the FFT parameters below.
         */
        const val MODE_FFT_RECORD_ONLY_SPARSE = "FFT_RECORD_ONLY_SPARSE"

        /** Record-only capture without CSV: no spectrum analysis is run. */
        const val MODE_RECORD_ONLY = "RECORD_ONLY"

        /** True for modes that actually run an FFT and therefore use FFT fields. */
        fun isFftMode(mode: String): Boolean =
            mode == MODE_FFT || mode == MODE_FFT_RECORD_ONLY_SPARSE

        /** True for band modes whose records deliberately omit FFT-only fields. */
        fun isBandMode(mode: String): Boolean =
            mode == MODE_THIRD_OCTAVE || mode == MODE_CQT

        /**
         * True for known modes that do not use the FFT-only fields at all. Unknown
         * legacy mode names keep any FFT fields they carry because their meaning
         * cannot be inferred from the string alone.
         */
        fun omitsFftFields(mode: String): Boolean =
            isBandMode(mode) || mode == MODE_RECORD_ONLY
    }
}

/**
 * Optional source-file context for a converted recording.
 *
 * This describes the file before conversion to mono SPLG (for example, a WAV/RF64
 * import): the original channel count, bit depth and sample rate, whether it was
 * RF64, and how channels were downmixed. It is informational and never changes
 * how the stored mono PCM is decoded.
 */
data class SplgSourceMetadata(
    val channels: Int? = null,
    val bitsPerSample: Int? = null,
    val sampleRate: Int? = null,
    val rf64: Boolean? = null,
    val downmix: String? = null,
)

/**
 * Optional, versioned header metadata for an SPLG v1 file.
 *
 * A `null` property (and an empty [bookmarks] list) means "field omitted" from the encoded
 * section; [schemaVersion] is always encoded. Writers only emit the documented fields and
 * never any device, timezone, location or network identifiers.
 *
 * Bookmark export/import is opt-in: callers that do not supply bookmarks write no bookmarks
 * field. The writer rejects more than [MAX_BOOKMARKS] bookmarks, labels longer than
 * [MAX_BOOKMARK_LABEL_BYTES] encoded bytes, and negative bookmark timestamps.
 */
data class SplgMetadata(
    val schemaVersion: Int = SCHEMA_VERSION,
    val audioSource: String? = null,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val bitsPerSample: Int? = null,
    val codec: SplgFormat.Codec? = null,
    val blockFrames: Int? = null,
    val startTimeMs: Long? = null,
    val analysis: SplgAnalysisMetadata? = null,
    val calibrationOffsetDb: Double? = null,
    val appVersion: String? = null,
    val bookmarks: List<SplgBookmark> = emptyList(),
    val source: SplgSourceMetadata? = null,
    val micCorrectionSha256: String? = null,
) {
    companion object {
        /** Current metadata schema version (the `schema_version` field). */
        const val SCHEMA_VERSION = 1

        /** Maximum number of bookmarks carried in one metadata section. */
        const val MAX_BOOKMARKS = 256

        /** Maximum encoded UTF-8 length of one bookmark label. */
        const val MAX_BOOKMARK_LABEL_BYTES = 128

        /** Maximum encoded UTF-8 length of `audio_source`. */
        const val MAX_AUDIO_SOURCE_BYTES = 256

        /** Maximum encoded UTF-8 length of `app_version`. */
        const val MAX_APP_VERSION_BYTES = 64

        /** Maximum encoded UTF-8 length of one `analysis` string field. */
        const val MAX_ANALYSIS_STRING_BYTES = 128

        /** Maximum encoded UTF-8 length of `source.downmix`. */
        const val MAX_SOURCE_STRING_BYTES = 64

        /** Length of the lowercase hexadecimal SHA-256 of an imported microphone curve. */
        const val MAX_MIC_CORRECTION_HASH_BYTES = 64
    }
}

/**
 * Result of peeking at the byte right after the 32-byte file header in a stream.
 *
 * @property present true when a `"META"` magic was found at the current stream position.
 *   When false the stream is reset to its original position.
 * @property metadata decoded metadata when present and valid, else null.
 * @property bytes the complete chunk (16-byte chunk header + TLV payload) when valid.
 * @property error validation error when a metadata chunk was present but invalid or truncated.
 * @property truncated true when [error] was caused by the file ending prematurely.
 * @property consumedBytes bytes consumed from the stream (0 when [present] is false).
 */
internal data class SplgMetadataRead(
    val present: Boolean,
    val metadata: SplgMetadata? = null,
    val bytes: ByteArray? = null,
    val error: String? = null,
    val truncated: Boolean = false,
    val consumedBytes: Int = 0,
)

/**
 * Reads the optional SPLG metadata chunk from [input] when its `"META"` magic is present at
 * the current position, leaving the stream positioned right after the chunk. When no metadata
 * chunk is present the stream is reset to its original position.
 */
internal fun readSplgMetadataChunk(input: InputStream, offset: Long): SplgMetadataRead {
    input.mark(16)
    val magic = ByteArray(4)
    val magicRead = readUpTo(input, magic, 4)
    if (magicRead < 4 || !SplgFormat.META_MAGIC.contentEquals(magic)) {
        input.reset()
        return SplgMetadataRead(present = false)
    }
    var consumed = 4
    val rest = ByteArray(12)
    val restRead = readUpTo(input, rest, 12)
    consumed += restRead
    if (restRead < 12) {
        return SplgMetadataRead(
            present = true,
            error = "Truncated metadata chunk header at offset $offset",
            truncated = true,
            consumedBytes = consumed,
        )
    }
    val b = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN)
    val version = b.getShort(0).toInt() and 0xffff
    val reserved = b.getShort(2).toInt() and 0xffff
    val payloadLenLong = b.getInt(4).toLong() and 0xffffffffL
    val expectedCrc = b.getInt(8)
    if (version != SplgFormat.META_VERSION) {
        return SplgMetadataRead(
            present = true,
            error = "Unsupported metadata chunk version $version at offset $offset",
            consumedBytes = consumed,
        )
    }
    if (reserved != 0) {
        return SplgMetadataRead(
            present = true,
            error = "Invalid metadata reserved field $reserved at offset $offset",
            consumedBytes = consumed,
        )
    }
    if (payloadLenLong <= 0 || payloadLenLong > SplgFormat.MAX_METADATA_BYTES) {
        return SplgMetadataRead(
            present = true,
            error = "Invalid metadata payload length $payloadLenLong at offset $offset",
            consumedBytes = consumed,
        )
    }
    val payloadLen = payloadLenLong.toInt()
    val payload = ByteArray(payloadLen)
    val payloadRead = readUpTo(input, payload, payloadLen)
    consumed += payloadRead
    if (payloadRead < payloadLen) {
        return SplgMetadataRead(
            present = true,
            error = "Truncated metadata payload at offset $offset (expected $payloadLen bytes, got $payloadRead)",
            truncated = true,
            consumedBytes = consumed,
        )
    }
    val crc = CRC32()
    crc.update(payload)
    if (crc.value.toInt() != expectedCrc) {
        return SplgMetadataRead(
            present = true,
            error = "Metadata CRC mismatch at offset $offset",
            consumedBytes = consumed,
        )
    }
    val metadata = try {
        SplgMetadataCodec.decodePayload(payload)
    } catch (e: Exception) {
        return SplgMetadataRead(
            present = true,
            error = "Invalid metadata at offset $offset: ${e.message ?: e.javaClass.simpleName}",
            consumedBytes = consumed,
        )
    }
    val chunk = ByteArray(SplgFormat.META_HEADER_SIZE + payloadLen)
    System.arraycopy(SplgFormat.META_MAGIC, 0, chunk, 0, 4)
    System.arraycopy(rest, 0, chunk, 4, 12)
    System.arraycopy(payload, 0, chunk, SplgFormat.META_HEADER_SIZE, payloadLen)
    return SplgMetadataRead(
        present = true,
        metadata = metadata,
        bytes = chunk,
        consumedBytes = consumed,
    )
}

private fun readUpTo(input: InputStream, buffer: ByteArray, length: Int): Int {
    var off = 0
    while (off < length) {
        val n = input.read(buffer, off, length - off)
        if (n < 0) break
        off += n
    }
    return off
}

/**
 * Binary codec for the optional SPLG metadata section.
 *
 * Section layout (all integers little-endian):
 * ```
 * 0  "META" magic (4 ASCII bytes)
 * 4  format version u16 (currently 1)
 * 6  reserved u16 (must be 0)
 * 8  payload length u32 (TLV payload bytes, 1..[SplgFormat.MAX_METADATA_BYTES])
 * 12 CRC-32 u32 over the payload bytes only
 * 16 payload: sequence of TLV fields (tag u16, field version u16, length u32, payload)
 * ```
 * Writers emit fields in ascending tag order and omit fields whose value is absent/empty.
 * Readers skip fields with an unknown tag or an unsupported field version; duplicate tags,
 * truncated entries and out-of-range lengths are rejected.
 */
internal object SplgMetadataCodec {
    private const val FIELD_VERSION = 1
    private const val FIELD_HEADER_SIZE = 8

    private const val TAG_SCHEMA_VERSION = 1
    private const val TAG_AUDIO_SOURCE = 2
    private const val TAG_SAMPLE_RATE = 3
    private const val TAG_CHANNELS = 4
    private const val TAG_BITS_PER_SAMPLE = 5
    private const val TAG_CODEC = 6
    private const val TAG_BLOCK_FRAMES = 7
    private const val TAG_START_TIME_MS = 8
    private const val TAG_ANALYSIS = 9
    private const val TAG_CALIBRATION_OFFSET_DB = 10
    private const val TAG_APP_VERSION = 11
    private const val TAG_BOOKMARKS = 12
    private const val TAG_SOURCE = 13
    private const val TAG_MIC_CORRECTION_SHA256 = 14

    private const val ANALYSIS_TAG_MODE = 1
    private const val ANALYSIS_TAG_FFT_SIZE = 2
    private const val ANALYSIS_TAG_WINDOW = 3
    private const val ANALYSIS_TAG_HOP = 4
    private const val ANALYSIS_TAG_DC_REMOVAL = 5
    private const val ANALYSIS_TAG_FILTER_PRESET = 6
    private const val ANALYSIS_TAG_AVERAGING = 7

    private const val SOURCE_TAG_CHANNELS = 1
    private const val SOURCE_TAG_BITS_PER_SAMPLE = 2
    private const val SOURCE_TAG_SAMPLE_RATE = 3
    private const val SOURCE_TAG_RF64 = 4
    private const val SOURCE_TAG_DOWNMIX = 5

    /** Encodes [metadata] as a complete metadata section (chunk header + TLV payload). */
    fun encode(metadata: SplgMetadata): ByteArray {
        val payload = encodePayload(metadata)
        require(payload.size <= SplgFormat.MAX_METADATA_BYTES) {
            "SPLG metadata payload too large (${payload.size} > ${SplgFormat.MAX_METADATA_BYTES} bytes)"
        }
        val out = ByteBuffer.allocate(SplgFormat.META_HEADER_SIZE + payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        out.put(SplgFormat.META_MAGIC)
        out.putShort(SplgFormat.META_VERSION.toShort())
        out.putShort(0)
        out.putInt(payload.size)
        val crc = CRC32()
        crc.update(payload)
        out.putInt(crc.value.toInt())
        out.put(payload)
        return out.array()
    }

    /** Decodes and validates a complete metadata section produced by [encode]. */
    fun decode(bytes: ByteArray): SplgMetadata {
        require(bytes.size >= SplgFormat.META_HEADER_SIZE) { "SPLG metadata chunk too short" }
        require(SplgFormat.META_MAGIC.contentEquals(bytes.copyOfRange(0, 4))) {
            "Not an SPLG metadata chunk"
        }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val version = b.getShort(4).toInt() and 0xffff
        require(version == SplgFormat.META_VERSION) { "Unsupported SPLG metadata version $version" }
        val reserved = b.getShort(6).toInt() and 0xffff
        require(reserved == 0) { "Invalid SPLG metadata reserved field $reserved" }
        val payloadLen = b.getInt(8).toLong() and 0xffffffffL
        require(payloadLen in 1L..SplgFormat.MAX_METADATA_BYTES.toLong()) {
            "Invalid SPLG metadata payload length $payloadLen"
        }
        require(bytes.size.toLong() == SplgFormat.META_HEADER_SIZE + payloadLen) {
            "SPLG metadata length $payloadLen does not match " +
                "${bytes.size - SplgFormat.META_HEADER_SIZE} available bytes"
        }
        val payload = bytes.copyOfRange(SplgFormat.META_HEADER_SIZE, bytes.size)
        val crc = CRC32()
        crc.update(payload)
        require(crc.value.toInt() == b.getInt(12)) { "SPLG metadata CRC mismatch" }
        return decodePayload(payload)
    }

    /** Decodes a TLV payload (without the 16-byte chunk header). */
    fun decodePayload(payload: ByteArray): SplgMetadata {
        require(payload.isNotEmpty()) { "Empty metadata payload" }
        val reader = PayloadReader(payload)
        var schemaVersion: Int? = null
        var audioSource: String? = null
        var sampleRate: Int? = null
        var channels: Int? = null
        var bitsPerSample: Int? = null
        var codec: SplgFormat.Codec? = null
        var blockFrames: Int? = null
        var startTimeMs: Long? = null
        var analysis: SplgAnalysisMetadata? = null
        var calibrationOffsetDb: Double? = null
        var appVersion: String? = null
        var bookmarks: List<SplgBookmark> = emptyList()
        var source: SplgSourceMetadata? = null
        var micCorrectionSha256: String? = null
        val seenTags = HashSet<Int>()
        while (reader.hasRemaining()) {
            require(reader.remaining >= FIELD_HEADER_SIZE) { "Truncated metadata field header" }
            val tag = reader.u16()
            val version = reader.u16()
            val length = reader.u32()
            require(length <= reader.remaining.toLong()) {
                "Metadata field $tag length $length exceeds remaining ${reader.remaining} bytes"
            }
            require(seenTags.add(tag)) { "Duplicate metadata field tag $tag" }
            val field = reader.slice(length.toInt())
            if (version != FIELD_VERSION) continue // unknown field version: skip
            when (tag) {
                TAG_SCHEMA_VERSION -> {
                    require(length == 4L) { "schema_version must be 4 bytes, got $length" }
                    val value = field.u32()
                    require(value == SplgMetadata.SCHEMA_VERSION.toLong()) {
                        "Unsupported metadata schema_version $value"
                    }
                    schemaVersion = value.toInt()
                }
                TAG_AUDIO_SOURCE -> audioSource = field.readUtf8(
                    SplgMetadata.MAX_AUDIO_SOURCE_BYTES,
                    "audio_source",
                )
                TAG_SAMPLE_RATE -> {
                    require(length == 4L) { "sample_rate must be 4 bytes, got $length" }
                    val value = field.u32()
                    require(value in 1..Int.MAX_VALUE.toLong()) { "Invalid metadata sample_rate $value" }
                    sampleRate = value.toInt()
                }
                TAG_CHANNELS -> {
                    require(length == 2L) { "channels must be 2 bytes, got $length" }
                    val value = field.u16()
                    require(value in 1..8) { "Invalid metadata channels $value" }
                    channels = value
                }
                TAG_BITS_PER_SAMPLE -> {
                    require(length == 2L) { "bits_per_sample must be 2 bytes, got $length" }
                    val value = field.u16()
                    require(value > 0) { "Invalid metadata bits_per_sample $value" }
                    bitsPerSample = value
                }
                TAG_CODEC -> {
                    require(length == 2L) { "codec must be 2 bytes, got $length" }
                    val id = field.u16()
                    codec = SplgFormat.Codec.fromId(id)
                        ?: throw IllegalArgumentException("Unknown SPLG codec $id in metadata")
                }
                TAG_BLOCK_FRAMES -> {
                    require(length == 2L) { "block_frames must be 2 bytes, got $length" }
                    val value = field.u16()
                    require(value > 0) { "Invalid metadata block_frames $value" }
                    blockFrames = value
                }
                TAG_START_TIME_MS -> {
                    require(length == 8L) { "start_time_ms must be 8 bytes, got $length" }
                    startTimeMs = field.u64()
                }
                TAG_ANALYSIS -> analysis = decodeAnalysis(field)
                TAG_CALIBRATION_OFFSET_DB -> {
                    require(length == 8L) { "calibration_offset_db must be 8 bytes, got $length" }
                    val value = java.lang.Double.longBitsToDouble(field.u64())
                    require(value.isFinite()) { "Invalid metadata calibration_offset_db" }
                    calibrationOffsetDb = value
                }
                TAG_APP_VERSION -> appVersion = field.readUtf8(
                    SplgMetadata.MAX_APP_VERSION_BYTES,
                    "app_version",
                )
                TAG_BOOKMARKS -> bookmarks = decodeBookmarks(field)
                TAG_SOURCE -> source = decodeSource(field)
                TAG_MIC_CORRECTION_SHA256 -> {
                    val value = field.readUtf8(
                        SplgMetadata.MAX_MIC_CORRECTION_HASH_BYTES,
                        "mic_correction_sha256",
                    )
                    require(SHA256_HEX.matches(value)) {
                        "Invalid mic_correction_sha256"
                    }
                    micCorrectionSha256 = value
                }
                else -> {
                    // Unknown tag: skip it (reader.slice already consumed its bytes).
                }
            }
        }
        val schema = schemaVersion ?: throw IllegalArgumentException("Metadata is missing schema_version")
        return SplgMetadata(
            schemaVersion = schema,
            audioSource = audioSource,
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            codec = codec,
            blockFrames = blockFrames,
            startTimeMs = startTimeMs,
            analysis = analysis,
            calibrationOffsetDb = calibrationOffsetDb,
            appVersion = appVersion,
            bookmarks = bookmarks,
            source = source,
            micCorrectionSha256 = micCorrectionSha256,
        )
    }

    private fun encodePayload(metadata: SplgMetadata): ByteArray {
        require(metadata.schemaVersion == SplgMetadata.SCHEMA_VERSION) {
            "Unsupported metadata schemaVersion ${metadata.schemaVersion}"
        }
        val out = ByteArrayOutputStream()
        fun field(tag: Int, payload: ByteArray) {
            out.write(encodeField(tag, payload))
        }
        field(TAG_SCHEMA_VERSION, u32(metadata.schemaVersion.toLong()))
        metadata.audioSource?.let { value ->
            field(
                TAG_AUDIO_SOURCE,
                utf8(value, SplgMetadata.MAX_AUDIO_SOURCE_BYTES, "audio_source"),
            )
        }
        metadata.sampleRate?.let { value ->
            require(value > 0) { "metadata sampleRate must be positive" }
            field(TAG_SAMPLE_RATE, u32(value.toLong()))
        }
        metadata.channels?.let { value ->
            require(value in 1..8) { "metadata channels must be in 1..8" }
            field(TAG_CHANNELS, u16(value))
        }
        metadata.bitsPerSample?.let { value ->
            require(value in 1..0xffff) { "metadata bitsPerSample must be in 1..65535" }
            field(TAG_BITS_PER_SAMPLE, u16(value))
        }
        metadata.codec?.let { value ->
            field(TAG_CODEC, u16(value.id))
        }
        metadata.blockFrames?.let { value ->
            require(value in 1..0xffff) { "metadata blockFrames must be in 1..65535" }
            field(TAG_BLOCK_FRAMES, u16(value))
        }
        metadata.startTimeMs?.let { value ->
            field(TAG_START_TIME_MS, u64(value))
        }
        metadata.analysis?.let { value ->
            field(TAG_ANALYSIS, encodeAnalysis(value))
        }
        metadata.calibrationOffsetDb?.let { value ->
            require(value.isFinite()) { "metadata calibrationOffsetDb must be finite" }
            field(TAG_CALIBRATION_OFFSET_DB, f64(value))
        }
        metadata.appVersion?.let { value ->
            field(TAG_APP_VERSION, utf8(value, SplgMetadata.MAX_APP_VERSION_BYTES, "app_version"))
        }
        if (metadata.bookmarks.isNotEmpty()) {
            field(TAG_BOOKMARKS, encodeBookmarks(metadata.bookmarks))
        }
        metadata.source?.let { value ->
            field(TAG_SOURCE, encodeSource(value))
        }
        metadata.micCorrectionSha256?.let { value ->
            require(SHA256_HEX.matches(value)) {
                "micCorrectionSha256 must be 64 lowercase hexadecimal characters"
            }
            field(
                TAG_MIC_CORRECTION_SHA256,
                utf8(
                    value,
                    SplgMetadata.MAX_MIC_CORRECTION_HASH_BYTES,
                    "mic_correction_sha256",
                ),
            )
        }
        return out.toByteArray()
    }

    private fun encodeAnalysis(analysis: SplgAnalysisMetadata): ByteArray {
        require(analysis.fftSize >= 0) { "analysis fftSize must not be negative" }
        require(analysis.hop >= 0) { "analysis hop must not be negative" }
        val out = ByteArrayOutputStream()
        fun field(tag: Int, payload: ByteArray) {
            out.write(encodeField(tag, payload))
        }
        // Default/empty values mean "not recorded"; omitted fields decode to the same
        // defaults, so old readers remain compatible and inapplicable fields take no space.
        if (analysis.mode.isNotEmpty()) {
            field(
                ANALYSIS_TAG_MODE,
                utf8(analysis.mode, SplgMetadata.MAX_ANALYSIS_STRING_BYTES, "analysis.mode"),
            )
        }
        if (analysis.fftSize != 0) {
            field(ANALYSIS_TAG_FFT_SIZE, u32(analysis.fftSize.toLong()))
        }
        if (analysis.window.isNotEmpty()) {
            field(
                ANALYSIS_TAG_WINDOW,
                utf8(analysis.window, SplgMetadata.MAX_ANALYSIS_STRING_BYTES, "analysis.window"),
            )
        }
        if (analysis.hop != 0) {
            field(ANALYSIS_TAG_HOP, u32(analysis.hop.toLong()))
        }
        // In FFT modes dc_removal is applicable even when off, so keep the explicit
        // false value; band/record-only records omit it entirely.
        if (analysis.dcRemoval || SplgAnalysisMetadata.isFftMode(analysis.mode)) {
            field(ANALYSIS_TAG_DC_REMOVAL, u8(if (analysis.dcRemoval) 1 else 0))
        }
        if (analysis.filterPreset.isNotEmpty()) {
            field(
                ANALYSIS_TAG_FILTER_PRESET,
                utf8(
                    analysis.filterPreset,
                    SplgMetadata.MAX_ANALYSIS_STRING_BYTES,
                    "analysis.filterPreset",
                ),
            )
        }
        if (analysis.averaging.isNotEmpty()) {
            field(
                ANALYSIS_TAG_AVERAGING,
                utf8(analysis.averaging, SplgMetadata.MAX_ANALYSIS_STRING_BYTES, "analysis.averaging"),
            )
        }
        return out.toByteArray()
    }

    private fun encodeBookmarks(bookmarks: List<SplgBookmark>): ByteArray {
        require(bookmarks.size <= SplgMetadata.MAX_BOOKMARKS) {
            "Too many bookmarks: ${bookmarks.size} > ${SplgMetadata.MAX_BOOKMARKS}"
        }
        val out = ByteArrayOutputStream()
        out.write(bookmarks.size and 0xff)
        out.write((bookmarks.size ushr 8) and 0xff)
        for (bookmark in bookmarks) {
            require(bookmark.timestampMs >= 0) {
                "Bookmark timestampMs must not be negative: ${bookmark.timestampMs}"
            }
            val label = bookmark.label.toByteArray(Charsets.UTF_8)
            require(label.size <= SplgMetadata.MAX_BOOKMARK_LABEL_BYTES) {
                "Bookmark label too long: ${label.size} > " +
                    "${SplgMetadata.MAX_BOOKMARK_LABEL_BYTES} bytes"
            }
            out.write(u64(bookmark.timestampMs))
            out.write(label.size and 0xff)
            out.write((label.size ushr 8) and 0xff)
            out.write(label)
        }
        return out.toByteArray()
    }

    private fun decodeAnalysis(reader: PayloadReader): SplgAnalysisMetadata {
        var mode = ""
        var fftSize = 0
        var window = ""
        var hop = 0
        var dcRemoval = false
        var filterPreset = ""
        var averaging = ""
        val seenTags = HashSet<Int>()
        while (reader.hasRemaining()) {
            require(reader.remaining >= FIELD_HEADER_SIZE) { "Truncated analysis field header" }
            val tag = reader.u16()
            val version = reader.u16()
            val length = reader.u32()
            require(length <= reader.remaining.toLong()) {
                "Analysis field $tag length $length exceeds remaining ${reader.remaining} bytes"
            }
            require(seenTags.add(tag)) { "Duplicate analysis field tag $tag" }
            val field = reader.slice(length.toInt())
            if (version != FIELD_VERSION) continue // unknown field version: skip
            when (tag) {
                ANALYSIS_TAG_MODE -> mode = field.readUtf8(
                    SplgMetadata.MAX_ANALYSIS_STRING_BYTES,
                    "analysis.mode",
                )
                ANALYSIS_TAG_FFT_SIZE -> {
                    require(length == 4L) { "analysis fft_size must be 4 bytes, got $length" }
                    val value = field.u32()
                    require(value <= Int.MAX_VALUE.toLong()) { "Invalid analysis fft_size $value" }
                    fftSize = value.toInt()
                }
                ANALYSIS_TAG_WINDOW -> window = field.readUtf8(
                    SplgMetadata.MAX_ANALYSIS_STRING_BYTES,
                    "analysis.window",
                )
                ANALYSIS_TAG_HOP -> {
                    require(length == 4L) { "analysis hop must be 4 bytes, got $length" }
                    val value = field.u32()
                    require(value <= Int.MAX_VALUE.toLong()) { "Invalid analysis hop $value" }
                    hop = value.toInt()
                }
                ANALYSIS_TAG_DC_REMOVAL -> {
                    require(length == 1L) { "analysis dc_removal must be 1 byte, got $length" }
                    val value = field.u8()
                    require(value == 0 || value == 1) { "Invalid analysis dc_removal $value" }
                    dcRemoval = value == 1
                }
                ANALYSIS_TAG_FILTER_PRESET -> filterPreset = field.readUtf8(
                    SplgMetadata.MAX_ANALYSIS_STRING_BYTES,
                    "analysis.filterPreset",
                )
                ANALYSIS_TAG_AVERAGING -> averaging = field.readUtf8(
                    SplgMetadata.MAX_ANALYSIS_STRING_BYTES,
                    "analysis.averaging",
                )
                else -> {
                    // Unknown analysis tag: skip it.
                }
            }
        }
        return SplgAnalysisMetadata(
            mode = mode,
            fftSize = fftSize,
            window = window,
            hop = hop,
            dcRemoval = dcRemoval,
            filterPreset = filterPreset,
            averaging = averaging,
        )
    }

    private fun decodeBookmarks(reader: PayloadReader): List<SplgBookmark> {
        require(reader.remaining >= 2) { "Truncated bookmarks field" }
        val count = reader.u16()
        require(count <= SplgMetadata.MAX_BOOKMARKS) {
            "Too many bookmarks: $count > ${SplgMetadata.MAX_BOOKMARKS}"
        }
        val bookmarks = ArrayList<SplgBookmark>(count)
        repeat(count) {
            require(reader.remaining >= 10) { "Truncated bookmark entry" }
            val timestampMs = reader.u64()
            require(timestampMs >= 0) {
                "Bookmark timestampMs must not be negative: $timestampMs"
            }
            val labelLen = reader.u16()
            require(labelLen <= SplgMetadata.MAX_BOOKMARK_LABEL_BYTES) {
                "Bookmark label too long: $labelLen > " +
                    "${SplgMetadata.MAX_BOOKMARK_LABEL_BYTES} bytes"
            }
            val label = reader.slice(labelLen).readUtf8(
                SplgMetadata.MAX_BOOKMARK_LABEL_BYTES,
                "bookmark.label",
            )
            bookmarks.add(SplgBookmark(timestampMs, label))
        }
        require(!reader.hasRemaining()) {
            "Trailing bytes in bookmarks field: ${reader.remaining}"
        }
        return bookmarks
    }

    private fun encodeSource(source: SplgSourceMetadata): ByteArray {
        val out = ByteArrayOutputStream()
        fun field(tag: Int, payload: ByteArray) {
            out.write(encodeField(tag, payload))
        }
        source.channels?.let { value ->
            require(value in 1..0xffff) { "source channels must be in 1..65535" }
            field(SOURCE_TAG_CHANNELS, u16(value))
        }
        source.bitsPerSample?.let { value ->
            require(value in 1..0xffff) { "source bitsPerSample must be in 1..65535" }
            field(SOURCE_TAG_BITS_PER_SAMPLE, u16(value))
        }
        source.sampleRate?.let { value ->
            require(value > 0) { "source sampleRate must be positive" }
            field(SOURCE_TAG_SAMPLE_RATE, u32(value.toLong()))
        }
        source.rf64?.let { value ->
            field(SOURCE_TAG_RF64, u8(if (value) 1 else 0))
        }
        source.downmix?.let { value ->
            field(
                SOURCE_TAG_DOWNMIX,
                utf8(value, SplgMetadata.MAX_SOURCE_STRING_BYTES, "source.downmix"),
            )
        }
        return out.toByteArray()
    }

    private fun decodeSource(reader: PayloadReader): SplgSourceMetadata {
        var channels: Int? = null
        var bitsPerSample: Int? = null
        var sampleRate: Int? = null
        var rf64: Boolean? = null
        var downmix: String? = null
        val seenTags = HashSet<Int>()
        while (reader.hasRemaining()) {
            require(reader.remaining >= FIELD_HEADER_SIZE) { "Truncated source field header" }
            val tag = reader.u16()
            val version = reader.u16()
            val length = reader.u32()
            require(length <= reader.remaining.toLong()) {
                "Source field $tag length $length exceeds remaining ${reader.remaining} bytes"
            }
            require(seenTags.add(tag)) { "Duplicate source field tag $tag" }
            val field = reader.slice(length.toInt())
            if (version != FIELD_VERSION) continue
            when (tag) {
                SOURCE_TAG_CHANNELS -> {
                    require(length == 2L) { "source channels must be 2 bytes, got $length" }
                    val value = field.u16()
                    require(value in 1..0xffff) { "Invalid source channels $value" }
                    channels = value
                }
                SOURCE_TAG_BITS_PER_SAMPLE -> {
                    require(length == 2L) {
                        "source bits_per_sample must be 2 bytes, got $length"
                    }
                    val value = field.u16()
                    require(value > 0) { "Invalid source bits_per_sample $value" }
                    bitsPerSample = value
                }
                SOURCE_TAG_SAMPLE_RATE -> {
                    require(length == 4L) { "source sample_rate must be 4 bytes, got $length" }
                    val value = field.u32()
                    require(value in 1..Int.MAX_VALUE.toLong()) {
                        "Invalid source sample_rate $value"
                    }
                    sampleRate = value.toInt()
                }
                SOURCE_TAG_RF64 -> {
                    require(length == 1L) { "source rf64 must be 1 byte, got $length" }
                    val value = field.u8()
                    require(value == 0 || value == 1) { "Invalid source rf64 $value" }
                    rf64 = value == 1
                }
                SOURCE_TAG_DOWNMIX -> downmix = field.readUtf8(
                    SplgMetadata.MAX_SOURCE_STRING_BYTES,
                    "source.downmix",
                )
                else -> {
                    // Unknown source tag: skip it.
                }
            }
        }
        return SplgSourceMetadata(
            channels = channels,
            bitsPerSample = bitsPerSample,
            sampleRate = sampleRate,
            rf64 = rf64,
            downmix = downmix,
        )
    }

    private fun encodeField(tag: Int, payload: ByteArray): ByteArray {
        require(tag in 0..0xffff) { "metadata tag out of u16 range: $tag" }
        val out = ByteBuffer.allocate(FIELD_HEADER_SIZE + payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(tag.toShort())
        out.putShort(FIELD_VERSION.toShort())
        out.putInt(payload.size)
        out.put(payload)
        return out.array()
    }

    private val SHA256_HEX = Regex("[0-9a-f]{64}")

    private fun u8(value: Int): ByteArray {
        require(value in 0..0xff) { "value out of u8 range: $value" }
        return byteArrayOf(value.toByte())
    }

    private fun u16(value: Int): ByteArray {
        require(value in 0..0xffff) { "value out of u16 range: $value" }
        return ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(value.toShort())
            .array()
    }

    private fun u32(value: Long): ByteArray {
        require(value in 0L..0xffffffffL) { "value out of u32 range: $value" }
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(value.toInt())
            .array()
    }

    private fun u64(value: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()

    private fun f64(value: Double): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(java.lang.Double.doubleToRawLongBits(value))
            .array()

    private fun utf8(value: String, maxBytes: Int, field: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= maxBytes) {
            "metadata field $field is too long (${bytes.size} > $maxBytes bytes)"
        }
        return bytes
    }

    /** Bounded little-endian cursor over a metadata payload or one TLV field. */
    private class PayloadReader(
        private val bytes: ByteArray,
        start: Int,
        length: Int,
    ) {
        constructor(bytes: ByteArray) : this(bytes, 0, bytes.size)

        private var position = start
        private val end = start + length

        val remaining: Int get() = end - position

        fun hasRemaining(): Boolean = position < end

        fun u8(): Int {
            require(remaining >= 1) { "Truncated metadata field" }
            val value = bytes[position].toInt() and 0xff
            position += 1
            return value
        }

        fun u16(): Int {
            require(remaining >= 2) { "Truncated metadata field" }
            val value = (bytes[position].toInt() and 0xff) or
                ((bytes[position + 1].toInt() and 0xff) shl 8)
            position += 2
            return value
        }

        fun u32(): Long {
            require(remaining >= 4) { "Truncated metadata field" }
            var value = 0L
            for (i in 0 until 4) {
                value = value or ((bytes[position + i].toLong() and 0xffL) shl (8 * i))
            }
            position += 4
            return value
        }

        fun u64(): Long {
            require(remaining >= 8) { "Truncated metadata field" }
            var value = 0L
            for (i in 0 until 8) {
                value = value or ((bytes[position + i].toLong() and 0xffL) shl (8 * i))
            }
            position += 8
            return value
        }

        fun slice(length: Int): PayloadReader {
            require(length in 0..remaining) { "Truncated metadata field" }
            val slice = PayloadReader(bytes, position, length)
            position += length
            return slice
        }

        fun readUtf8(maxBytes: Int, field: String): String {
            val length = remaining
            require(length <= maxBytes) {
                "Metadata field $field is too long ($length > $maxBytes bytes)"
            }
            val slice = bytes.copyOfRange(position, end)
            position = end
            return try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(slice))
                    .toString()
            } catch (e: CharacterCodingException) {
                throw IllegalArgumentException("Metadata field $field is not valid UTF-8", e)
            }
        }
    }
}
