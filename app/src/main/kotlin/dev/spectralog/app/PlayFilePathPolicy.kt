package dev.spectralog.app

import java.io.File
import java.io.IOException

/**
 * Re-validates a capture path returned by [FilesActivity] before replay.
 *
 * `FilesActivity` is not exported and only returns entries listed from
 * [AppPrefs.capturesDir], but the result intent extra is still untrusted input
 * for this activity. The check resolves both the capture root and the requested
 * path with [File.getCanonicalFile] (which collapses `..` segments and follows
 * symbolic links) and requires a readable regular file strictly below the
 * resolved root. Sibling directories sharing a textual prefix (for example
 * `captures-evil`) are rejected because containment is compared by path
 * components via [File.startsWith]. Any rejection returns null and the caller
 * silently ignores the request, matching the previous `!file.exists()` return.
 */
internal object PlayFilePathPolicy {
    /**
     * Returns the canonical file for [path] when it is a readable regular file
     * strictly inside the canonical [rootDir], otherwise null.
     *
     * [canonical] is injectable so tests can simulate a symbolic-link target on
     * platforms where creating links is not permitted; production always uses
     * [File.getCanonicalFile].
     */
    fun resolveCaptureFile(
        path: String,
        rootDir: File,
        canonical: (File) -> File = File::getCanonicalFile,
    ): File? {
        if (path.isBlank() || hasParentSegment(path) || hasParentSegment(rootDir.path)) return null
        val root = canonicalOrNull(rootDir, canonical) ?: return null
        if (!root.isDirectory) return null
        val candidate = canonicalOrNull(File(path), canonical) ?: return null
        if (candidate == root || !candidate.startsWith(root)) return null
        if (!candidate.isFile || !candidate.canRead()) return null
        return candidate
    }

    private fun hasParentSegment(path: String): Boolean =
        path.split('/', '\\').any { it == ".." }

    private fun canonicalOrNull(file: File, canonical: (File) -> File): File? = try {
        canonical(file)
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }
}
