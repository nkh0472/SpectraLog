package dev.spectralog.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgWriter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Streaming decoder from Android's platform media stack to mono PCM16 SPLG.
 *
 * Nothing is loaded completely into memory: the extractor feeds compressed
 * access units, MediaCodec decodes them, and each output buffer is downmixed
 * and appended to the SPLG writer. Platform decoders cover MP3, AAC in
 * MP4/M4A, ADTS AAC, FLAC, Ogg/Vorbis and Opus where the device provides them.
 */
object AudioDecode {
    private const val TIMEOUT_US = 10_000L
    private const val IDLE_LIMIT = 1_000

    /** Decodes a SAF document into [out]. Throws when the platform cannot decode it. */
    fun decodeUriToSplg(
        context: Context,
        uri: Uri,
        out: File,
        codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW,
    ) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            decodeExtractor(extractor, out, codec)
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** Decodes a file path (used for cached replays). Throws when unsupported. */
    fun decodeFileToSplg(
        file: File,
        out: File,
        codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW,
    ) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            decodeExtractor(extractor, out, codec)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeExtractor(
        extractor: MediaExtractor,
        out: File,
        codec: SplgFormat.Codec,
    ) {
        var track = -1
        var mime: String? = null
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val m = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("audio/")) {
                track = i
                mime = m
                break
            }
        }
        require(track >= 0 && mime != null) { "No audio track found" }
        extractor.selectTrack(track)
        val inputFormat = extractor.getTrackFormat(track)
        var sampleRate = inputFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44100)
        var channels = inputFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

        val decoder = MediaCodec.createDecoderByType(mime)
        decoder.configure(inputFormat, null, null, 0)
        decoder.start()
        var writer: SplgWriter? = null
        var framesWritten = 0L
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var idleLoops = 0

        try {
            while (!outputDone) {
                var progressed = false
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                            ?: error("Decoder returned no input buffer")
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(
                                inputIndex, 0, size,
                                extractor.sampleTime.coerceAtLeast(0L), 0,
                            )
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                val outputIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = decoder.outputFormat
                        val newRate = outputFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                        val newChannels = outputFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                        val newEncoding = outputFormat.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                        if (writer != null && (newRate != sampleRate || newChannels != channels || newEncoding != pcmEncoding)) {
                            error("Audio format changed mid-stream")
                        }
                        sampleRate = newRate
                        channels = newChannels
                        pcmEncoding = newEncoding
                        progressed = true
                    }
                    outputIndex >= 0 -> {
                        if (info.size > 0) {
                            if (writer == null) {
                                writer = SplgWriter(out, sampleRate, codec = codec, blockFrames = 4096)
                            }
                            val outputBuffer = decoder.getOutputBuffer(outputIndex)
                                ?: error("Decoder returned no output buffer")
                            if (info.offset < 0 || info.size < 0 || info.offset + info.size > outputBuffer.capacity()) {
                                error("Decoder returned an invalid output range")
                            }
                            outputBuffer.position(info.offset)
                            outputBuffer.limit(info.offset + info.size)
                            framesWritten += convert(
                                outputBuffer,
                                channels.coerceAtLeast(1),
                                pcmEncoding,
                                writer,
                            )
                        }
                        progressed = true
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (eos) outputDone = true
                    }
                }
                if (progressed) {
                    idleLoops = 0
                } else {
                    idleLoops++
                    if (idleLoops >= IDLE_LIMIT) error("Decoder stalled")
                }
            }
            requireNotNull(writer) { "No audio decoded" }
            require(framesWritten > 0) { "No audio decoded" }
            writer.close()
        } finally {
            runCatching { if (writer != null && framesWritten >= 0) writer.close() }
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
        }
    }

    /**
     * Converts one decoder output buffer to mono PCM16 and appends it. Returns
     * the number of PCM frames written. Only a small reusable chunk is held.
     */
    private fun convert(
        source: ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
        writer: SplgWriter,
    ): Long {
        source.order(ByteOrder.LITTLE_ENDIAN)
        var frames = 0L
        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val shorts = source.asShortBuffer()
                val totalFrames = shorts.remaining() / channels
                val out = ShortArray(minOf(totalFrames, CHUNK_FRAMES))
                var remaining = totalFrames
                while (remaining > 0) {
                    val n = minOf(remaining, out.size)
                    for (f in 0 until n) {
                        if (channels == 1) {
                            out[f] = shorts.get()
                        } else {
                            var sum = 0f
                            for (c in 0 until channels) sum += shorts.get()
                            out[f] = (sum / channels).roundToInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                                .toShort()
                        }
                    }
                    writer.writePcm16(out, 0, n)
                    remaining -= n
                    frames += n
                }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = source.asFloatBuffer()
                val totalFrames = floats.remaining() / channels
                val out = ShortArray(minOf(totalFrames, CHUNK_FRAMES))
                var remaining = totalFrames
                while (remaining > 0) {
                    val n = minOf(remaining, out.size)
                    for (f in 0 until n) {
                        var sum = 0f
                        for (c in 0 until channels) sum += floats.get()
                        val v = (sum / channels).coerceIn(-1f, 1f)
                        out[f] = (v * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    }
                    writer.writePcm16(out, 0, n)
                    remaining -= n
                    frames += n
                }
            }
            else -> error("Unsupported decoder PCM encoding $pcmEncoding")
        }
        return frames
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(default) else default

    private const val CHUNK_FRAMES = 4096
}
