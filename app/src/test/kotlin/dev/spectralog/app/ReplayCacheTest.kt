package dev.spectralog.app

import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ReplayCacheTest {
    @Test
    fun findInRejectsAnEntryWithoutACompleteFooter() {
        val dir = tempDir()
        try {
            val source = sourceKey("a")
            val entry = ReplayCache.entryFile(dir, source)
            entry.writeText("partial cache write")
            assertNull(ReplayCache.findIn(dir, source))

            writeValidSplg(entry)
            assertNotNull(ReplayCache.findIn(dir, source))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun obtainInBuildsOnceAndReusesTheCompleteEntry() {
        val dir = tempDir()
        try {
            val source = sourceKey("b")
            var builds = 0
            val first = ReplayCache.obtainIn(dir, source, 2) { target ->
                builds++
                writeValidSplg(target)
            }
            val second = ReplayCache.obtainIn(dir, source, 2) { target ->
                builds++
                writeValidSplg(target)
            }
            assertEquals(1, builds)
            assertEquals(first.absolutePath, second.absolutePath)
            assertEquals(4L, SplgFiles.requireComplete(second).frameCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun obtainInRejectsAnIncompleteBuildAndCleansOnlyItsOwnTemp() {
        val dir = tempDir()
        try {
            val source = sourceKey("c")
            val unrelatedTemp = File(dir, ".tmp-existing.splg").apply { writeText("from another worker") }
            var failed = false
            try {
                ReplayCache.obtainIn(dir, source, 2) { target ->
                    target.writeText("decoder wrote garbage")
                }
            } catch (t: Throwable) {
                failed = t is FileOperationException && t.kind == FileFailureKind.DAMAGED_SOURCE
            }
            assertTrue(failed)
            assertFalse(ReplayCache.entryFile(dir, source).exists())
            assertTrue(unrelatedTemp.exists())
            assertEquals(listOf(unrelatedTemp.name), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun obtainInReplacesACorruptExistingEntry() {
        val dir = tempDir()
        try {
            val source = sourceKey("d")
            val entry = ReplayCache.entryFile(dir, source)
            entry.writeText("corrupt old entry")

            val built = ReplayCache.obtainIn(dir, source, 2) { target -> writeValidSplg(target) }

            assertEquals(entry.absolutePath, built.absolutePath)
            assertTrue(SplgFiles.hasCompleteFooter(entry))
            assertEquals(4L, SplgFiles.requireComplete(entry).frameCount)
            assertTrue(dir.list()!!.none { it.startsWith(ReplayCache.TMP_PREFIX) })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun obtainInRebuildsAnEntryWithAValidFooterButCorruptBody() {
        val dir = tempDir()
        try {
            val source = sourceKey("corrupt-body")
            val entry = ReplayCache.entryFile(dir, source)
            writeValidSplg(entry)
            // Keep the END1 footer intact but flip a byte in the first block's
            // payload. findIn (footer-only) still accepts it; obtainIn must
            // verify the whole file and rebuild the entry from the source.
            val bytes = entry.readBytes()
            val payloadOffset = SplgFormat.HEADER_SIZE + SplgFormat.BLOCK_HEADER_SIZE
            bytes[payloadOffset] = (bytes[payloadOffset].toInt() xor 0xFF).toByte()
            entry.writeBytes(bytes)
            assertTrue(SplgFiles.hasCompleteFooter(entry))
            assertNotNull(ReplayCache.findIn(dir, source))
            assertEquals(
                FileFailureKind.DAMAGED_SOURCE,
                failureKind { SplgFiles.requireComplete(entry) },
            )

            var builds = 0
            val rebuilt = ReplayCache.obtainIn(dir, source, 2) { target ->
                builds++
                writeValidSplg(target, frames = 6)
            }

            assertEquals(1, builds)
            assertEquals(entry.absolutePath, rebuilt.absolutePath)
            assertEquals(6L, SplgFiles.requireComplete(rebuilt).frameCount)
            assertTrue(dir.list()!!.none { it.startsWith(ReplayCache.TMP_PREFIX) })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun trimInRemovesOldEntriesButProtectsKeepAndOnlySweepsStaleTempsOnRequest() {
        val dir = tempDir()
        try {
            val oldest = entry(dir, "oldest", 1_000L)
            val middle = entry(dir, "middle", 2_000L)
            val newest = entry(dir, "newest", 3_000L)
            val staleTemp = File(dir, ".tmp-stale.splg").apply { writeText("abandoned") }

            ReplayCache.trimIn(dir, 1)

            assertFalse(oldest.exists())
            assertFalse(middle.exists())
            assertTrue(newest.exists())
            assertTrue(staleTemp.exists())

            val keptOld = entry(dir, "kept", 4_000L)
            val otherNew = entry(dir, "other", 5_000L)
            ReplayCache.trimIn(dir, 1, keep = keptOld)
            assertTrue(keptOld.exists())
            assertTrue(otherNew.exists())

            val activeTemp = File(dir, ".tmp-active.splg").apply { writeText("in use") }
            ReplayCache.markActive(activeTemp)
            ReplayCache.trimIn(dir, 5, cleanupTemps = true)
            assertFalse(staleTemp.exists())
            assertTrue(activeTemp.exists())

            ReplayCache.clearActive(activeTemp)
            ReplayCache.trimIn(dir, 5, cleanupTemps = true)
            assertFalse(activeTemp.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun sourceKey(id: String): ReplayCache.SourceKey =
        ReplayCache.SourceKey(identity = "source-$id", size = 100L, modifiedMs = 1_000L)

    private fun entry(dir: File, sourceId: String, modified: Long): File =
        ReplayCache.entryFile(dir, sourceKey(sourceId)).apply {
            writeValidSplg(this, frames = 2)
            setLastModified(modified)
        }

    private fun writeValidSplg(file: File, frames: Int = 4) {
        SplgWriter(file, 48_000, startTimeMillis = 1_000L).use { writer ->
            writer.writePcm16(ShortArray(frames) { index -> (index + 1).toShort() })
        }
    }

    private fun tempDir(): File = Files.createTempDirectory("spectralog-replay").toFile()

    private fun failureKind(block: () -> Unit): FileFailureKind {
        try {
            block()
        } catch (t: Throwable) {
            return FileFailures.classify(t)
        }
        throw AssertionError("expected a failure")
    }
}
