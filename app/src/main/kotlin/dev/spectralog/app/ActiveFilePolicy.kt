package dev.spectralog.app

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Identifies a capture output at the moment a row, dialog or export request
 * was prepared. Actions capture a fresh identity and compare it again before
 * touching the file, so a stale row cannot act on a newer file that replaced
 * the original at the same path (for example after rotation and retention).
 */
internal data class FileIdentity(
    val path: String,
    val fileKey: String?,
    val size: Long,
    val lastModified: Long,
    val created: Long,
) {
    fun matches(other: FileIdentity?): Boolean {
        if (other == null || path != other.path) return false
        if (fileKey != other.fileKey) return false
        // Reused inode/file-index values are possible, so also compare creation
        // time, size and modification time even when a file key is present.
        return created == other.created &&
            size == other.size &&
            lastModified == other.lastModified
    }

    companion object {
        fun of(file: File): FileIdentity? {
            val path = normalizePath(file)
            return try {
                val attributes = Files.readAttributes(
                    file.toPath(),
                    BasicFileAttributes::class.java,
                )
                if (!attributes.isRegularFile) return null
                FileIdentity(
                    path = path,
                    fileKey = attributes.fileKey()?.toString(),
                    size = attributes.size(),
                    lastModified = attributes.lastModifiedTime().toMillis(),
                    created = attributes.creationTime().toMillis(),
                )
            } catch (_: IOException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }

        fun normalizePath(file: File): String = try {
            file.canonicalPath
        } catch (_: IOException) {
            file.absoluteFile.normalize().path
        } catch (_: SecurityException) {
            file.absoluteFile.normalize().path
        }
    }
}

/**
 * Immutable snapshot of the files whose capture writers are currently open.
 * Published by the capture worker from [AnalysisSession]; it is not a lock,
 * only the identity needed to keep file actions away from live outputs.
 */
internal data class ActiveOutputs(val paths: Set<String> = emptySet()) {
    fun contains(file: File): Boolean = containsNormalized(FileIdentity.normalizePath(file))

    /** Uses an already normalized path, for example one prepared by a scan. */
    fun containsNormalized(path: String): Boolean = paths.contains(path)

    operator fun plus(other: ActiveOutputs): ActiveOutputs = when {
        other.paths.isEmpty() -> this
        paths.isEmpty() -> other
        else -> ActiveOutputs(paths + other.paths)
    }

    companion object {
        val NONE = ActiveOutputs()

        fun of(files: Iterable<File>): ActiveOutputs =
            ActiveOutputs(files.mapTo(LinkedHashSet()) { FileIdentity.normalizePath(it) })
    }
}

internal enum class FileActionBlock { ALLOWED, ACTIVE_OUTPUT, MISSING, STALE }

internal object FileActionPolicy {
    /**
     * Revalidates one destructive/export action against the current writer
     * snapshot and the identity captured when the row or request was prepared.
     */
    fun check(file: File, prepared: FileIdentity?, active: ActiveOutputs): FileActionBlock {
        if (active.contains(file)) return FileActionBlock.ACTIVE_OUTPUT
        val current = FileIdentity.of(file) ?: return FileActionBlock.MISSING
        if (prepared == null || !prepared.matches(current)) return FileActionBlock.STALE
        return FileActionBlock.ALLOWED
    }
}
