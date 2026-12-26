package dev.spectralog.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import dev.spectralog.BuildConfig
import dev.spectralog.core.format.ExtendedStatsCsv
import dev.spectralog.core.format.SessionArchive
import dev.spectralog.core.format.SessionArchiveRequest
import dev.spectralog.core.format.WavCodec
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * An export request captured when the user picked an action. It survives
 * Activity recreation so the destination picker result can still be applied.
 */
internal data class PendingExport(
    val requestId: String,
    val sourcePath: String,
    val identity: FileIdentity?,
    val wav: Boolean = false,
    val extendedStats: Boolean = false,
    val archive: Boolean = false,
    val screenshots: List<Uri> = emptyList(),
)

internal data class ExportOutcome(
    val failure: FileFailureKind?,
    val destinationLeftPartial: Boolean = false,
) {
    val succeeded: Boolean get() = failure == null

    companion object {
        val SUCCESS = ExportOutcome(null)
        fun failed(kind: FileFailureKind, partial: Boolean = false) = ExportOutcome(kind, partial)
    }
}

/**
 * Exports always go to a private staging file first. The destination document
 * chosen through SAF is opened only after the complete output has been built
 * and verified, so a failure never presents a partial file as a finished
 * export. On a destination write failure the new document is removed again
 * and the outcome records whether that cleanup succeeded.
 */
internal object Exports {
    fun export(
        context: Context,
        destination: Uri,
        request: PendingExport,
        cfg: AnalysisConfig,
    ): ExportOutcome {
        val source = File(request.sourcePath)
        val cache = context.cacheDir
        val stage = File(cache, ".export-${UUID.randomUUID()}.tmp")
        var screenshotDir: File? = null
        var destinationClaimed = false
        try {
            if (!SafUris.isAllowed(destination)) {
                throw FileOperationException(
                    FileFailureKind.PROVIDER_ERROR,
                    "Unsupported destination URI",
                )
            }
            if (!cache.isDirectory && !cache.mkdirs()) {
                throw FileOperationException(FileFailureKind.PROVIDER_ERROR, "Cache directory is unavailable")
            }
            checkSource(source, request.identity)
            when {
                request.wav -> stageWav(source, stage)
                request.extendedStats -> stageExtendedStats(source, stage, cfg)
                request.archive -> {
                    screenshotDir = File(cache, "export-shots-${UUID.randomUUID()}")
                    stageArchive(context, source, stage, screenshotDir, request.screenshots)
                }
                else -> stageCopy(source, stage)
            }
            // The source may have been modified while the staged output was
            // built; never publish output that no longer matches the source
            // identity the request was prepared for.
            checkSource(source, request.identity)

            destinationClaimed = true
            publish(context.contentResolver, stage, destination)
            return ExportOutcome.SUCCESS
        } catch (t: Throwable) {
            val resolver = context.contentResolver
            val kind = if (t is FileOperationException) t.kind else FileFailures.classify(t)
            val validDestination = SafUris.isAllowed(destination)
            // The create-document picker may have produced a new empty
            // destination before staging failed. Remove it only while it is
            // still empty so a pre-existing destination stays intact.
            val createdEmpty = validDestination && !destinationClaimed &&
                destinationSize(resolver, destination) == 0L
            val removed = if (validDestination && (destinationClaimed || createdEmpty)) {
                deleteDestination(resolver, destination)
            } else {
                true
            }
            val partial = destinationClaimed && !removed
            return ExportOutcome.failed(kind, partial)
        } finally {
            stage.delete()
            screenshotDir?.deleteRecursively()
            request.screenshots.forEach { uri ->
                if (SafUris.isAllowed(uri)) {
                    runCatching {
                        context.contentResolver.releasePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                }
            }
        }
    }

    private fun checkSource(source: File, identity: FileIdentity?) {
        when (FileActionPolicy.check(source, identity, AnalysisSession.activeOutputs)) {
            FileActionBlock.ALLOWED -> Unit
            FileActionBlock.ACTIVE_OUTPUT -> throw FileOperationException(
                FileFailureKind.ACTIVE_OUTPUT,
                "The capture file is still being written",
            )
            FileActionBlock.MISSING, FileActionBlock.STALE -> throw FileOperationException(
                FileFailureKind.SOURCE_CHANGED,
                "The capture file changed or no longer exists",
            )
        }
    }

    private fun stageWav(source: File, stage: File) {
        val verified = SplgFiles.requireComplete(source)
        try {
            FileOutputStream(stage).use { out -> WavCodec.export(source, out) }
        } catch (t: Throwable) {
            throw mapStageFailure(t, FileFailureKind.DAMAGED_SOURCE)
        }
        val info = try {
            WavCodec.info(stage, strict = true)
        } catch (t: Throwable) {
            throw FileOperationException(
                FileFailureKind.DAMAGED_SOURCE,
                "Exported WAV could not be verified",
                t,
            )
        }
        if (info.frames != verified.frameCount) {
            throw FileOperationException(
                FileFailureKind.DAMAGED_SOURCE,
                "Exported WAV frame count does not match",
            )
        }
    }

    private fun stageExtendedStats(source: File, stage: File, cfg: AnalysisConfig) {
        try {
            FileOutputStream(stage).use { out ->
                ExtendedStatsCsv.write(
                    source,
                    out,
                    ExtendedStatsCsv.Options(
                        fftSize = cfg.fftSize,
                        window = cfg.window,
                        subtractDc = cfg.subtractDc,
                        micCorrection = AppPrefs.micCorrectionCurve(cfg),
                    ),
                )
            }
        } catch (t: Throwable) {
            throw mapStageFailure(t, FileFailureKind.DAMAGED_SOURCE)
        }
    }

    private fun stageCopy(source: File, stage: File) {
        try {
            source.inputStream().use { input ->
                stage.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (t: Throwable) {
            throw mapStageFailure(t, FileFailureKind.DAMAGED_SOURCE)
        }
        when (source.extension.lowercase()) {
            "splg" -> SplgFiles.requireComplete(stage)
            "wav" -> {
                val info = try {
                    WavCodec.info(stage, strict = true)
                } catch (t: Throwable) {
                    throw mapStageFailure(t, FileFailureKind.DAMAGED_SOURCE)
                }
                if (info.frames <= 0L) {
                    throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, "WAV file contains no audio")
                }
            }
            else -> Unit
        }
    }

    private fun stageArchive(
        context: Context,
        source: File,
        stage: File,
        screenshotDir: File,
        screenshotUris: List<Uri>,
    ) {
        SplgFiles.requireComplete(source)
        if (screenshotUris.size > SessionArchive.MAX_SCREENSHOTS) {
            throw FileOperationException(FileFailureKind.SCREENSHOT, "Too many screenshots selected")
        }
        val screenshots = if (screenshotUris.isEmpty()) {
            emptyList()
        } else {
            if (!screenshotDir.mkdirs() && !screenshotDir.isDirectory) {
                throw FileOperationException(
                    FileFailureKind.SCREENSHOT,
                    "Could not create the screenshot staging directory",
                )
            }
            var totalBytes = 0L
            screenshotUris.mapIndexed { index, uri ->
                if (!SafUris.isAllowed(uri)) {
                    throw FileOperationException(
                        FileFailureKind.SCREENSHOT,
                        "Unsupported screenshot URI",
                    )
                }
                val name = archiveScreenshotName(
                    queryName(context.contentResolver, uri),
                    context.contentResolver.getType(uri),
                    index,
                )
                val target = File(screenshotDir, name)
                try {
                    // The screenshot came from the ACTION_OPEN_DOCUMENT picker and
                    // was validated above as a well-formed content:// URI. Any
                    // user-chosen document provider is legitimate; Android
                    // enforces this app's access to the provider.
                    // codeql[java/android/unsafe-content-uri-resolution]
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw FileOperationException(
                            FileFailureKind.SCREENSHOT,
                            "The screenshot provider returned no input stream",
                        )
                    copyScreenshot(input, target)
                    totalBytes += target.length()
                    if (totalBytes > SessionArchive.MAX_TOTAL_SCREENSHOT_BYTES) {
                        throw FileOperationException(
                            FileFailureKind.SCREENSHOT,
                            "Screenshots exceed the total size limit",
                        )
                    }
                } catch (t: Throwable) {
                    if (t is FileOperationException) throw t
                    if (FileFailures.isStorageFull(t)) {
                        throw FileOperationException(FileFailureKind.STORAGE_FULL, t.message ?: "Storage is full", t)
                    }
                    throw FileOperationException(
                        FileFailureKind.SCREENSHOT,
                        t.message ?: "Screenshot could not be read",
                        t,
                    )
                }
                target
            }
        }
        val stem = source.nameWithoutExtension
        val dir = source.parentFile
        try {
            FileOutputStream(stage).use { out ->
                SessionArchive.write(
                    SessionArchiveRequest(
                        splgFile = source,
                        statsCsv = dir?.let { File(it, "$stem.csv") }?.takeIf { it.isFile },
                        extendedCsv = dir?.let { File(it, "$stem-extended.csv") }?.takeIf { it.isFile },
                        screenshots = screenshots,
                        appVersion = BuildConfig.VERSION_NAME,
                    ),
                    out,
                )
            }
        } catch (t: Throwable) {
            throw mapStageFailure(t, FileFailureKind.DAMAGED_SOURCE)
        }
    }

    private fun copyScreenshot(input: InputStream, target: File) {
        var written = 0L
        input.use { source ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    written += read
                    if (written > SessionArchive.MAX_SCREENSHOT_BYTES) {
                        throw FileOperationException(
                            FileFailureKind.SCREENSHOT,
                            "Screenshot exceeds the size limit",
                        )
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun publish(resolver: ContentResolver, stage: File, destination: Uri) {
        if (!SafUris.isAllowed(destination)) {
            throw FileOperationException(FileFailureKind.PROVIDER_ERROR, "Unsupported destination URI")
        }
        val expected = stage.length()
        try {
            // The destination was validated as a content:// URI above (SafUris).
            // SAF lets the user pick any document provider, so the authority
            // cannot be allow-listed; Android enforces provider access for this app.
            // codeql[java/android/unsafe-content-uri-resolution]
            val output = resolver.openOutputStream(destination)
                ?: throw FileOperationException(
                    FileFailureKind.PROVIDER_ERROR,
                    "The destination provider returned no output stream",
                )
            output.use { target ->
                stage.inputStream().use { input -> input.copyTo(target) }
            }
        } catch (t: Throwable) {
            if (t is FileOperationException) throw t
            val kind = when (FileFailures.classify(t)) {
                FileFailureKind.STORAGE_FULL -> FileFailureKind.STORAGE_FULL
                FileFailureKind.ACCESS_DENIED -> FileFailureKind.ACCESS_DENIED
                else -> FileFailureKind.PROVIDER_ERROR
            }
            throw FileOperationException(kind, t.message ?: "Could not write the destination", t)
        }
        val actual = destinationSize(resolver, destination)
        if (actual != null && actual != expected) {
            throw FileOperationException(
                FileFailureKind.PROVIDER_ERROR,
                "The destination size does not match the export",
            )
        }
    }

    /** Returns the reported destination size, or null when the provider omits it. */
    private fun destinationSize(resolver: ContentResolver, uri: Uri): Long? {
        if (!SafUris.isAllowed(uri)) return null
        var reported: Long? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && cursor.columnCount > 0 && !cursor.isNull(0)) {
                    reported = cursor.getLong(0)
                }
            }
        }
        reported?.let { if (it >= 0L) return it }
        val fdLength = runCatching {
            // The destination URI came from the SAF picker and was validated by
            // SafUris: only well-formed content:// URIs reach this resolver call.
            // SAF intentionally allows any document provider the user picks, so
            // the authority cannot be allow-listed; Android enforces provider
            // access for this app.
            // codeql[java/android/unsafe-content-uri-resolution]
            resolver.openAssetFileDescriptor(uri, "r")?.use { fd -> fd.length }
        }.getOrNull()
        return fdLength?.takeIf { it >= 0L }
    }

    private fun deleteDestination(resolver: ContentResolver, uri: Uri): Boolean =
        SafUris.isAllowed(uri) &&
            runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)

    /**
     * Removes a destination document that was created by this attempt's
     * picker but never written to. A non-empty document may be an existing
     * destination the user chose to replace, so it is always preserved.
     */
    fun discardUnwrittenDestination(context: Context, destination: Uri) {
        val resolver = context.contentResolver
        if (shouldDiscardUnwrittenDestination(destinationSize(resolver, destination))) {
            deleteDestination(resolver, destination)
        }
    }

    /** Only a destination known to be empty may be removed by cleanup. */
    internal fun shouldDiscardUnwrittenDestination(reportedSize: Long?): Boolean = reportedSize == 0L

    private fun queryName(resolver: ContentResolver, uri: Uri): String? {
        if (!SafUris.isAllowed(uri)) return null
        var name: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) name = cursor.getString(0)
            }
        }
        return name
    }

    private fun mapStageFailure(t: Throwable, defaultKind: FileFailureKind): FileOperationException {
        if (t is FileOperationException) return t
        val kind = when (FileFailures.classify(t)) {
            FileFailureKind.STORAGE_FULL -> FileFailureKind.STORAGE_FULL
            FileFailureKind.ACCESS_DENIED -> FileFailureKind.ACCESS_DENIED
            FileFailureKind.UNSUPPORTED -> FileFailureKind.UNSUPPORTED
            else -> defaultKind
        }
        return FileOperationException(kind, t.message ?: "Export failed", t)
    }
}
