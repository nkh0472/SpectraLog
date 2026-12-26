package dev.spectralog.app

import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * One capture-directory entry whose metadata was read off the main thread.
 * [identity] is the snapshot prepared for the row; actions compare it again
 * before touching [file] so a recycled or stale row can never act on a newer
 * file that reused the same path.
 */
internal data class FileListEntry(
    val file: File,
    val identity: FileIdentity?,
    val key: String,
    val name: String,
    val extension: String,
    val size: Long,
    val lastModified: Long,
)

/**
 * Scans, filters, reads metadata and sorts capture files. Callers run this on
 * a lifecycle-bound worker and publish the result only while their request
 * token is still current.
 */
internal object FileListScanner {
    private val LISTED_EXTENSIONS = setOf("splg", "wav", "csv")

    /**
     * Returns the sorted entries, or null when [isCancelled] becomes true so
     * a superseded or exited request never publishes a partial list.
     */
    fun scan(capturesDir: File, isCancelled: () -> Boolean = { false }): List<FileListEntry>? {
        if (isCancelled()) return null
        val files = capturesDir.listFiles() ?: return emptyList()
        val entries = ArrayList<FileListEntry>(files.size)
        for (file in files) {
            if (isCancelled()) return null
            if (!file.isFile || file.name.startsWith(".") || file.extension !in LISTED_EXTENSIONS) {
                continue
            }
            val identity = FileIdentity.of(file)
            entries.add(
                FileListEntry(
                    file = file,
                    identity = identity,
                    key = identity?.path ?: FileIdentity.normalizePath(file),
                    name = file.name,
                    extension = file.extension.lowercase(),
                    size = identity?.size ?: file.length(),
                    lastModified = identity?.lastModified ?: file.lastModified(),
                ),
            )
        }
        if (isCancelled()) return null
        // Stable sort, matching the former sortedByDescending refresh.
        entries.sortByDescending { it.lastModified }
        return entries
    }
}

/** Monotonic request tokens: a newer refresh or exit rejects older results. */
internal class FileListRequestGate {
    private val latest = AtomicLong(0L)

    fun next(): Long = latest.incrementAndGet()

    fun invalidate() {
        latest.incrementAndGet()
    }

    fun isCurrent(token: Long): Boolean = latest.get() == token
}

internal enum class FileRowAction(val guarded: Boolean) {
    PLAY(false),
    COMPARE(true),
    EXPORT_WAV(true),
    EXPORT_EXTENDED(true),
    EXPORT_ARCHIVE(true),
    CHECK_INTEGRITY(true),
    PREVIEW(false),
    EXPORT(true),
    DELETE(true),
}

internal data class FileRowActionButton(
    val action: FileRowAction,
    val enabled: Boolean,
)

/** Pure row decisions shared by the adapter and JVM tests. */
internal object FileRowPolicy {
    fun actions(extension: String, extendedStats: Boolean, writing: Boolean): List<FileRowActionButton> {
        val actions = ArrayList<FileRowAction>(8)
        when (extension) {
            "splg" -> {
                actions.add(FileRowAction.PLAY)
                actions.add(FileRowAction.COMPARE)
                actions.add(FileRowAction.EXPORT_WAV)
                if (extendedStats) actions.add(FileRowAction.EXPORT_EXTENDED)
                actions.add(FileRowAction.EXPORT_ARCHIVE)
                actions.add(FileRowAction.CHECK_INTEGRITY)
                actions.add(FileRowAction.EXPORT)
                actions.add(FileRowAction.DELETE)
            }
            "wav" -> {
                actions.add(FileRowAction.PLAY)
                actions.add(FileRowAction.EXPORT)
                actions.add(FileRowAction.DELETE)
            }
            "csv" -> {
                actions.add(FileRowAction.PREVIEW)
                actions.add(FileRowAction.EXPORT)
                actions.add(FileRowAction.DELETE)
            }
            else -> {
                actions.add(FileRowAction.EXPORT)
                actions.add(FileRowAction.DELETE)
            }
        }
        return actions.map { action ->
            FileRowActionButton(action, enabled = !(writing && action.guarded))
        }
    }

    /** Uses the normalized key captured by the scan, avoiding main-thread I/O. */
    fun isWriting(entry: FileListEntry, active: ActiveOutputs): Boolean =
        active.containsNormalized(entry.key)
}
