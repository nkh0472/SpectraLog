package dev.spectralog.app

import android.os.Handler
import android.os.Looper
import dev.spectralog.core.format.SplgFormat
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.Executors

/** User-visible result categories for file import and export failures. */
internal enum class FileFailureKind {
    STORAGE_FULL,
    ACCESS_DENIED,
    SOURCE_CHANGED,
    ACTIVE_OUTPUT,
    DAMAGED_SOURCE,
    UNSUPPORTED,
    SCREENSHOT,
    PROVIDER_ERROR,
}

internal class FileOperationException(
    val kind: FileFailureKind,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Maps low-level I/O, SAF and decoder exceptions to stable user-visible
 * categories. Messages are only hints; callers that know better wrap the
 * failure in [FileOperationException] with an explicit kind.
 */
internal object FileFailures {
    private val storageMarkers = listOf(
        "enospc",
        "no space left on device",
        "not enough space",
        "not enough free space",
        "insufficient storage",
        "insufficient space",
        "no space left",
        "disk full",
        "storage full",
        "out of space",
        "quota exceeded",
    )
    private val accessMarkers = listOf(
        "permission denial",
        "permission denied",
        "permissionexception",
        "securityexception",
        "not granted",
        "revoked",
        "no persistable permission",
        "eperm",
        "eacces",
        "operation not permitted",
    )
    private val unsupportedMarkers = listOf(
        "unsupported",
        "not supported",
        "only 32-bit float",
        "no audio track",
        "no such decoder",
        "cannot decode",
    )
    private val damagedMarkers = listOf(
        "truncated",
        "corrupt",
        "crc",
        "malformed",
        "damaged",
        "incomplete",
        "not a riff",
        "missing wave marker",
        "no data chunk",
        "no audio",
        "decoder stalled",
        "unexpected end",
        "header too short",
        "invalid splg",
        "invalid wav",
        "audio format changed",
        "decoder returned",
        "exported wav",
    )

    fun isStorageFull(t: Throwable): Boolean =
        chain(t).any { error ->
            (error is FileOperationException && error.kind == FileFailureKind.STORAGE_FULL) ||
                storageMarkers.any { it in message(error) }
        }

    fun classify(t: Throwable): FileFailureKind {
        if (t is FileOperationException) return t.kind
        val errors = chain(t)
        if (errors.any { error ->
                error is FileOperationException && error.kind == FileFailureKind.STORAGE_FULL
            } || errors.any { error -> storageMarkers.any { it in message(error) } }
        ) {
            return FileFailureKind.STORAGE_FULL
        }
        if (errors.any { it is SecurityException } ||
            errors.any { error -> accessMarkers.any { it in message(error) } }
        ) {
            return FileFailureKind.ACCESS_DENIED
        }
        if (errors.any { error -> unsupportedMarkers.any { it in message(error) } }) {
            return FileFailureKind.UNSUPPORTED
        }
        if (errors.any { error -> damagedMarkers.any { it in message(error) } }) {
            return FileFailureKind.DAMAGED_SOURCE
        }
        return FileFailureKind.PROVIDER_ERROR
    }

    private fun chain(t: Throwable): List<Throwable> {
        val result = ArrayList<Throwable>(4)
        var current: Throwable? = t
        while (current != null && result.size < 16 && current !in result) {
            result.add(current)
            current = current.cause
        }
        return result
    }

    private fun message(t: Throwable): String = t.message?.lowercase().orEmpty()
}

/** Pure naming helpers shared by document import and unit tests. */
internal object ImportNames {
    private val INVALID = Regex("[^A-Za-z0-9._-]")

    fun sanitize(displayName: String?): String {
        val name = (displayName ?: "import")
            .substringAfterLast('/')
            .substringAfterLast('\\')
        return name.replace(INVALID, "_")
            .trimStart('.')
            .ifBlank { "import" }
    }

    fun splgName(safe: String): String {
        val stem = safe.substringBeforeLast('.', safe).ifBlank { "import" }
        return "$stem.splg"
    }

    fun uniqueFile(dir: File, name: String): File {
        var file = File(dir, name)
        if (!file.exists()) return file
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var index = 1
        while (file.exists()) {
            file = File(dir, if (ext.isEmpty()) "${stem}_$index" else "${stem}_$index.$ext")
            index++
        }
        return file
    }
}

/**
 * Atomic publish helpers. Existing destinations are never deleted first: in
 * [publishNew] an existing name is skipped, and in [publishReplace] the old
 * entry stays in place until the replacement has been fully staged.
 */
internal object AtomicFiles {
    private const val MAX_NAME_ATTEMPTS = 1000

    /** Publishes [temp] under [desiredName], preserving every existing file. */
    fun publishNew(temp: File, dir: File, desiredName: String): File {
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Cannot create destination directory")
        }
        val name = desiredName.ifBlank { "import.splg" }
        var candidate = File(dir, name)
        var attempt = 0
        while (true) {
            try {
                // Deliberately no REPLACE_EXISTING: a name collision must never
                // overwrite a capture that is already on disk.
                Files.move(temp.toPath(), candidate.toPath())
                return candidate
            } catch (_: FileAlreadyExistsException) {
                attempt++
                if (attempt >= MAX_NAME_ATTEMPTS) {
                    throw IOException("Too many existing files with a similar name")
                }
                candidate = File(dir, indexedName(name, attempt))
            }
        }
    }

    /**
     * Replaces [dest] with [temp] while leaving [dest] intact on failure.
     * The source of [temp] is consumed on success.
     */
    fun publishReplace(temp: File, dest: File, stagingPrefix: String = ".tmp-"): File {
        val parent = dest.parentFile ?: throw IOException("Destination has no parent directory")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Cannot create destination directory")
        }
        val moved = try {
            Files.move(
                temp.toPath(),
                dest.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        } catch (_: AtomicMoveNotSupportedException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        } catch (_: FileSystemException) {
            false
        }
        if (moved) return dest

        // Some filesystems (for example Windows while the destination is open)
        // reject the atomic replace. Stage a complete copy in the same
        // directory and replace from there so [dest] is untouched until the
        // final move.
        val staged = File(parent, "$stagingPrefix${UUID.randomUUID()}-replace.tmp")
        try {
            temp.copyTo(staged, overwrite = false)
            Files.move(staged.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            temp.delete()
            return dest
        } finally {
            staged.delete()
        }
    }

    private fun indexedName(name: String, index: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) {
            "${name}_$index"
        } else {
            "${name.substring(0, dot)}_$index${name.substring(dot)}"
        }
    }
}

/**
 * SPLG completeness checks used before publishing or serving a file. A file
 * without the END1 footer is a partial write, never a finished capture.
 */
internal object SplgFiles {
    const val FOOTER_SIZE = 12

    fun hasCompleteFooter(file: File): Boolean {
        if (!file.isFile || file.length() < SplgFormat.HEADER_SIZE + FOOTER_SIZE) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(file.length() - FOOTER_SIZE)
                val marker = ByteArray(SplgFormat.END_MAGIC.size)
                raf.readFully(marker)
                marker.contentEquals(SplgFormat.END_MAGIC)
            }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** Verifies a complete SPLG and requires at least one audio frame. */
    fun requireComplete(file: File): SplgFormat.VerifyResult {
        if (!file.isFile) {
            throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, "File does not exist")
        }
        val result = try {
            SplgFormat.verify(file)
        } catch (t: SecurityException) {
            throw FileOperationException(FileFailureKind.ACCESS_DENIED, "SPLG file is not accessible", t)
        } catch (t: Throwable) {
            throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, "SPLG file could not be verified", t)
        }
        if (!result.valid) {
            throw FileOperationException(
                FileFailureKind.DAMAGED_SOURCE,
                result.error ?: "SPLG file is incomplete",
            )
        }
        if (result.frameCount <= 0L) {
            throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, "SPLG file contains no audio")
        }
        return result
    }
}

/**
 * Serial file worker shared by all [FilesActivity] instances. Keeping the
 * executor process-wide lets an export finish after rotation or navigation
 * without being duplicated by the recreated Activity.
 */
internal object FileTaskRunner {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "spectralog-file-ops").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    fun <T> submit(task: () -> T, onDone: (Result<T>) -> Unit) {
        executor.execute {
            val result = runCatching(task)
            main.post { onDone(result) }
        }
    }
}
