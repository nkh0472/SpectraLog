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

internal sealed class ImportOutcome {
    data class Imported(val file: File) : ImportOutcome()
    data class Failed(val kind: FileFailureKind) : ImportOutcome()
}

object Imports {
    /**
     * Copies a user-selected document into the app captures directory. WAV files are
     * converted to SPLG, and compressed audio (MP3, AAC, M4A, MP4, FLAC, Ogg,
     * …) is decoded with the platform media stack. Everything is streamed; no
     * source audio is held in memory or copied wholesale except a bounded
     * temporary file for WAV parsing.
     *
     * The import is written to a hidden temporary file and validated before it
     * is published. Existing captures are never overwritten and a failed
     * attempt removes only the temporary files it created itself.
     */
    internal fun importDocument(context: Context, uri: Uri, displayName: String?): ImportOutcome {
        if (!SafUris.isAllowed(uri)) return ImportOutcome.Failed(FileFailureKind.PROVIDER_ERROR)
        val dir = try {
            AppPrefs.capturesDir(context)
        } catch (t: Throwable) {
            return ImportOutcome.Failed(FileFailures.classify(t))
        }
        val stage = File(dir, ".import-${UUID.randomUUID()}.tmp")
        var wavTemp: File? = null
        return try {
            val safe = ImportNames.sanitize(displayName)
            val lower = safe.lowercase()
            val magic = readMagic(context, uri)
            when {
                magic == "SPLG" -> {
                    // Containers can be huge; stream-copy instead of buffering.
                    copyInput(context, uri, stage)
                    SplgFiles.requireComplete(stage)
                }
                magic == "RIFF" || magic == "RF64" || lower.endsWith(".wav") -> {
                    val temp = File(
                        ReplayCache.cacheDir(context),
                        "${ReplayCache.TMP_PREFIX}import-${UUID.randomUUID()}.wav",
                    )
                    wavTemp = temp
                    ReplayCache.markActive(temp)
                    copyInput(context, uri, temp)
                    val info = try {
                        WavCodec.info(temp, strict = true)
                    } catch (t: Throwable) {
                        throw mapWavFailure(t)
                    }
                    if (info.frames <= 0L) {
                        throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, "WAV file contains no audio")
                    }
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
                    try {
                        WavCodec.import(
                            temp,
                            stage,
                            SplgFormat.Codec.PCM16_RAW,
                            metadata = metadata,
                        )
                    } catch (t: Throwable) {
                        throw mapWavFailure(t)
                    }
                    SplgFiles.requireComplete(stage)
                }
                else -> {
                    // Let the platform handle MP3, AAC in MP4/M4A/ADTS, FLAC,
                    // Ogg/Vorbis/Opus and any other decoder the device ships.
                    try {
                        AudioDecode.decodeUriToSplg(context, uri, stage)
                    } catch (t: Throwable) {
                        throw mapDecodeFailure(t)
                    }
                    SplgFiles.requireComplete(stage)
                }
            }
            val dest = AtomicFiles.publishNew(stage, dir, ImportNames.splgName(safe))
            ImportOutcome.Imported(dest)
        } catch (t: Throwable) {
            ImportOutcome.Failed(if (t is FileOperationException) t.kind else FileFailures.classify(t))
        } finally {
            stage.delete()
            wavTemp?.let { temp ->
                ReplayCache.clearActive(temp)
                temp.delete()
            }
        }
    }

    private fun readMagic(context: Context, uri: Uri): String = try {
        // The import URI came from ACTION_OPEN_DOCUMENT and was validated by
        // SafUris in importDocument. SAF allows any user-chosen document
        // provider, so the authority cannot be allow-listed; Android enforces
        // this app's access to the provider.
        // codeql[java/android/unsafe-content-uri-resolution]
        val input = context.contentResolver.openInputStream(uri)
            ?: throw FileOperationException(
                FileFailureKind.PROVIDER_ERROR,
                "The document provider returned no input stream",
            )
        input.use { stream ->
            val bytes = ByteArray(4)
            var total = 0
            while (total < bytes.size) {
                val read = stream.read(bytes, total, bytes.size - total)
                if (read < 0) break
                total += read
            }
            if (total == bytes.size) String(bytes, Charsets.US_ASCII) else ""
        }
    } catch (t: Throwable) {
        throw inputFailure(t)
    }

    private fun copyInput(context: Context, uri: Uri, out: File) {
        try {
            // Validated by SafUris in importDocument before any resolver call.
            // codeql[java/android/unsafe-content-uri-resolution]
            val input = context.contentResolver.openInputStream(uri)
                ?: throw FileOperationException(
                    FileFailureKind.PROVIDER_ERROR,
                    "The document provider returned no input stream",
                )
            input.use { source ->
                FileOutputStream(out).use { target -> source.copyTo(target) }
            }
        } catch (t: Throwable) {
            throw inputFailure(t)
        }
    }

    private fun inputFailure(t: Throwable): FileOperationException {
        if (t is FileOperationException) return t
        val kind = when (FileFailures.classify(t)) {
            FileFailureKind.STORAGE_FULL -> FileFailureKind.STORAGE_FULL
            FileFailureKind.ACCESS_DENIED -> FileFailureKind.ACCESS_DENIED
            else -> FileFailureKind.PROVIDER_ERROR
        }
        return FileOperationException(kind, t.message ?: "Could not read the selected file", t)
    }

    private fun mapWavFailure(t: Throwable): FileOperationException {
        if (t is FileOperationException) return t
        val kind = when (FileFailures.classify(t)) {
            FileFailureKind.STORAGE_FULL -> FileFailureKind.STORAGE_FULL
            FileFailureKind.ACCESS_DENIED -> FileFailureKind.ACCESS_DENIED
            FileFailureKind.UNSUPPORTED -> FileFailureKind.UNSUPPORTED
            else -> FileFailureKind.DAMAGED_SOURCE
        }
        return FileOperationException(kind, t.message ?: "WAV import failed", t)
    }

    private fun mapDecodeFailure(t: Throwable): FileOperationException {
        if (t is FileOperationException) return t
        val kind = when (FileFailures.classify(t)) {
            FileFailureKind.STORAGE_FULL -> FileFailureKind.STORAGE_FULL
            FileFailureKind.ACCESS_DENIED -> FileFailureKind.ACCESS_DENIED
            FileFailureKind.UNSUPPORTED -> FileFailureKind.UNSUPPORTED
            else -> FileFailureKind.DAMAGED_SOURCE
        }
        return FileOperationException(kind, t.message ?: "Audio decode failed", t)
    }

    fun uniqueFile(dir: File, name: String): File = ImportNames.uniqueFile(dir, name)
}
