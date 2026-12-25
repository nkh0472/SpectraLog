package dev.spectralog.app

import android.content.Context
import android.net.Uri
import dev.spectralog.BuildConfig
import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgMetadata
import dev.spectralog.core.format.SplgSourceMetadata
import dev.spectralog.core.format.WavCodec
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

object Imports {
    /**
     * Copies a user-selected document into the app captures directory. WAV files are
     * converted to SPLG, and compressed audio (MP3, AAC, M4A, MP4, FLAC, Ogg,
     * …) is decoded with the platform media stack. Everything is streamed; no
     * source audio is held in memory or copied wholesale except a bounded
     * temporary file for WAV parsing. Returns the resulting file, or null when
     * the document has an unsupported format.
     */
    fun importDocument(context: Context, uri: Uri, displayName: String?): File? {
        val dir = AppPrefs.capturesDir(context)
        val name = (displayName ?: "import").substringAfterLast('/').substringAfterLast('\\')
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "import" }
        val magic = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = ByteArray(4)
                val read = input.read(bytes)
                if (read == 4) String(bytes, Charsets.US_ASCII) else ""
            }
        }.getOrNull().orEmpty()
        val lower = safe.lowercase()
        val splgName = splgName(safe)
        val out = uniqueFile(dir, splgName)
        return try {
            when {
                magic == "SPLG" -> {
                    // Containers can be huge; stream-copy instead of buffering.
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(out).use { output -> input.copyTo(output) }
                    } ?: error("no input stream")
                    out
                }
                magic == "RIFF" || magic == "RF64" || lower.endsWith(".wav") -> {
                    val temp = File(
                        ReplayCache.cacheDir(context),
                        "${ReplayCache.TMP_PREFIX}import-${UUID.randomUUID()}.wav",
                    )
                    ReplayCache.markActive(temp)
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(temp).use { output -> input.copyTo(output) }
                        } ?: error("no input stream")
                        val info = WavCodec.info(temp)
                        val metadata = SplgMetadata(
                            audioSource = "wav",
                            sampleRate = info.sampleRate,
                            channels = 1,
                            bitsPerSample = 16,
                            codec = SplgFormat.Codec.PCM16_RAW,
                            blockFrames = 4096,
                            startTimeMs = System.currentTimeMillis(),
                            appVersion = BuildConfig.VERSION_NAME,
                            micCorrectionSha256 = AppPrefs.micCorrectionCurve(
                                AppPrefs.load(context),
                            )?.sha256,
                            source = SplgSourceMetadata(
                                channels = info.channels,
                                bitsPerSample = info.bitsPerSample,
                                sampleRate = info.sampleRate,
                                rf64 = info.rf64,
                                downmix = if (info.channels > 1) "arithmetic_mean" else "none",
                            ),
                        )
                        WavCodec.import(
                            temp,
                            out,
                            SplgFormat.Codec.PCM16_RAW,
                            metadata = metadata,
                        )
                        out
                    } finally {
                        ReplayCache.clearActive(temp)
                        temp.delete()
                    }
                }
                else -> {
                    // Let the platform handle MP3, AAC in MP4/M4A/ADTS, FLAC,
                    // Ogg/Vorbis/Opus and any other decoder the device ships.
                    AudioDecode.decodeUriToSplg(context, uri, out)
                    out
                }
            }
        } catch (e: Exception) {
            out.delete()
            null
        }
    }

    private fun splgName(safe: String): String {
        val stem = safe.substringBeforeLast('.', safe)
        return "$stem.splg"
    }

    fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "${stem}_$i" else "${stem}_$i.$ext")
            i++
        }
        return f
    }
}
