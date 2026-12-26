package dev.spectralog.app

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/**
 * Bounded, self-cleaning cache for decoded replay input.
 *
 * Large files are never buffered in memory: a WAV or compressed source is
 * streamed into an SPLG file in the app cache. The cache directory is owned by
 * Android's storage manager, so clearing app cache also clears these files. On
 * top of that we keep only [AnalysisConfig.cacheFileLimit] completed entries
 * and remove stale temporary files on launch, which bounds the space left
 * behind by a crash.
 *
 * A cache entry's identity includes the source path (or URI), its size and its
 * last-modified time. If the source is replaced, the key changes and the old
 * entry eventually falls out of the bounded cache.
 */
object ReplayCache {
    internal const val PREFIX = "cache-"
    internal const val SUFFIX = ".splg"
    const val TMP_PREFIX = ".tmp-"

    /** Files currently being read or written by an analysis worker. */
    private val active = Collections.synchronizedSet(HashSet<String>())

    data class SourceKey(
        val identity: String,
        val size: Long,
        val modifiedMs: Long,
    ) {
        fun digest(): String {
            val md = MessageDigest.getInstance("SHA-1")
            val text = "v1|$identity|$size|$modifiedMs"
            return md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }

    fun sourceForFile(file: File): SourceKey = SourceKey(
        identity = file.absolutePath,
        size = file.length(),
        modifiedMs = file.lastModified(),
    )

    fun sourceForUri(uri: String, size: Long, modifiedMs: Long): SourceKey =
        SourceKey(identity = uri, size = size, modifiedMs = modifiedMs)

    /** The private cache directory; external cache is preferred for large files. */
    fun cacheDir(context: Context): File {
        val base = context.externalCacheDir ?: context.cacheDir
        return File(base, "replay").apply { mkdirs() }
    }

    internal fun entryFile(dir: File, source: SourceKey): File =
        File(dir, PREFIX + source.digest() + SUFFIX)

    /** Returns an existing cache entry, refreshing its recency, or null. */
    @Synchronized
    fun find(context: Context, source: SourceKey): File? = findIn(cacheDir(context), source)

    @Synchronized
    internal fun findIn(dir: File, source: SourceKey): File? {
        val file = entryFile(dir, source)
        // Only a file with the END1 footer is a finished entry. A partial
        // write left by a crash or a full disk must be rebuilt, never played.
        if (!file.isFile || !SplgFiles.hasCompleteFooter(file)) return null
        file.setLastModified(System.currentTimeMillis())
        return file
    }

    /**
     * Returns a cached SPLG for [source], invoking [build] to create it when
     * missing or invalid. [build] must write a complete SPLG file; on failure
     * the temporary file is removed.
     */
    @Synchronized
    fun obtain(
        context: Context,
        source: SourceKey,
        limit: Int,
        build: (File) -> Unit,
    ): File = obtainIn(cacheDir(context), source, limit, build)

    @Synchronized
    internal fun obtainIn(
        dir: File,
        source: SourceKey,
        limit: Int,
        build: (File) -> Unit,
    ): File {
        findIn(dir, source)?.let { cached ->
            // findIn is only a cheap footer lookup. A crash or damaged media
            // can leave an END1 footer on a file with a corrupt body, so a
            // candidate cache entry must be fully verified before reuse.
            val usable = runCatching {
                SplgFiles.requireComplete(cached).frameCount > 0L
            }.getOrDefault(false)
            if (usable) {
                trimIn(dir, limit)
                return cached
            }
            // Never serve a damaged entry; drop it and rebuild from source.
            cached.delete()
        }
        dir.mkdirs()
        val tmp = File(dir, "$TMP_PREFIX${UUID.randomUUID()}$SUFFIX")
        active.add(tmp.absolutePath)
        try {
            build(tmp)
            val verified = SplgFiles.requireComplete(tmp)
            if (verified.frameCount <= 0L) {
                throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, "decoder produced no audio")
            }
            val dest = entryFile(dir, source)
            AtomicFiles.publishReplace(tmp, dest, TMP_PREFIX)
            dest.setLastModified(System.currentTimeMillis())
            trimIn(dir, limit, keep = dest)
            return dest
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        } finally {
            active.remove(tmp.absolutePath)
        }
    }

    fun markActive(file: File) {
        active.add(file.absolutePath)
    }

    fun clearActive(file: File) {
        active.remove(file.absolutePath)
    }

    /**
     * Keeps the newest [limit] completed cache entries. The currently playing
     * entry and active workers are never deleted. Stale temporary files can be
     * swept when no cache build is running (app launch).
     */
    @Synchronized
    fun trim(context: Context, limit: Int, cleanupTemps: Boolean = false, keep: File? = null) {
        trimIn(cacheDir(context), limit, cleanupTemps, keep)
    }

    @Synchronized
    internal fun trimIn(
        dir: File,
        limit: Int,
        cleanupTemps: Boolean = false,
        keep: File? = null,
    ) {
        val max = limit.coerceAtLeast(1)
        val protected = synchronized(active) { active.toHashSet() }.apply {
            keep?.let { add(it.absolutePath) }
        }
        if (cleanupTemps) {
            dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith(TMP_PREFIX) && it.absolutePath !in protected }
                ?.forEach { it.delete() }
        }
        val files = dir.listFiles { file ->
            file.isFile && file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX)
        }?.sortedByDescending { it.lastModified() } ?: return
        var kept = 0
        for (file in files) {
            if (file.absolutePath in protected) {
                kept++
                continue
            }
            if (kept < max) {
                kept++
            } else {
                file.delete()
            }
        }
    }

    /** Number of completed cache entries currently on disk (for diagnostics). */
    fun entryCount(context: Context): Int =
        cacheDir(context).listFiles { file ->
            file.isFile && file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX)
        }?.size ?: 0
}
