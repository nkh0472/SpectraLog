package dev.spectralog.app

import java.io.File

/** Limits for splitting a normal SPLG capture into consecutive files. */
internal data class SegmentLimits(
    val maxFrames: Long = 0L,
    val maxBytes: Long = 0L,
    val keepCount: Int = 0,
) {
    val enabled: Boolean get() = maxFrames > 0L || maxBytes > 0L
}

/**
 * Tracks the files produced by one segmented capture session. Retention only
 * considers completed segments, so the currently open segment is never deleted.
 */
internal class SegmentRotation(private val limits: SegmentLimits) {
    private val completed = ArrayDeque<File>()

    var currentFile: File? = null
        private set

    fun onOpened(file: File) {
        currentFile = file
        // The active file is separate from `completed`, so keeping N total
        // segments means keeping at most N - 1 completed segments while open.
        val keepCompleted = if (limits.keepCount > 0) limits.keepCount - 1 else Int.MAX_VALUE
        while (completed.size > keepCompleted) {
            val old = completed.removeFirst()
            old.delete()
            File(old.parentFile, "${old.nameWithoutExtension}.csv").delete()
        }
    }

    fun shouldRotate(framesWritten: Long, bytesWritten: Long): Boolean {
        if (!limits.enabled) return false
        if (limits.maxFrames > 0L && framesWritten >= limits.maxFrames) return true
        if (limits.maxBytes > 0L && bytesWritten >= limits.maxBytes) return true
        return false
    }

    fun onClosed(file: File) {
        if (currentFile == file) currentFile = null
        completed.addLast(file)
    }
}
