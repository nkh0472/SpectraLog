package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileListLoaderTest {
    @Test
    fun scanReturnsEmptyForMissingAndEmptyDirectories() {
        val dir = tempDir()
        try {
            assertEquals(emptyList<FileListEntry>(), FileListScanner.scan(File(dir, "missing")))
            assertEquals(emptyList<FileListEntry>(), FileListScanner.scan(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun scanSkipsHiddenUnsupportedAndDirectoryEntries() {
        val dir = tempDir()
        try {
            tempFile(dir, "capture.splg", "splg")
            tempFile(dir, "capture.wav", "wav")
            tempFile(dir, "capture.csv", "csv")
            tempFile(dir, ".hidden.splg", "hidden")
            tempFile(dir, "notes.txt", "text")
            File(dir, "folder.splg").mkdirs()

            val entries = FileListScanner.scan(dir)!!
            assertEquals(setOf("capture.splg", "capture.wav", "capture.csv"), entries.map { it.name }.toSet())
            assertTrue(entries.all { it.identity != null })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun scanSortsNewestFirstAndCarriesIdentityAndMetadata() {
        val dir = tempDir()
        try {
            val oldest = tempFile(dir, "oldest.splg", "a").apply { setLastModified(1_700_000_000_000L) }
            val newest = tempFile(dir, "newest.splg", "newest").apply { setLastModified(1_700_000_005_000L) }
            val middle = tempFile(dir, "middle.wav", "mid").apply { setLastModified(1_700_000_002_000L) }

            val entries = FileListScanner.scan(dir)!!
            assertEquals(listOf("newest.splg", "middle.wav", "oldest.splg"), entries.map { it.name })

            val entry = entries.first()
            assertEquals(newest, entry.file)
            assertEquals("splg", entry.extension)
            assertEquals(newest.length(), entry.size)
            assertEquals(newest.lastModified(), entry.lastModified)
            assertNotNull(entry.identity)
            assertEquals(FileIdentity.of(newest), entry.identity)
            assertEquals(FileIdentity.of(newest)!!.path, entry.key)
            assertEquals(setOf(oldest.name, middle.name, newest.name).size, entries.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun matchingStemsStayDistinctAndKeepIndependentActiveProtection() {
        val dir = tempDir()
        try {
            val splg = tempFile(dir, "capture.splg", "recording")
            val csv = tempFile(dir, "capture.csv", "time,value")
            val entries = FileListScanner.scan(dir)!!
            val splgEntry = entries.first { it.name == "capture.splg" }
            val csvEntry = entries.first { it.name == "capture.csv" }
            assertTrue(splgEntry.key != csvEntry.key)
            assertEquals("splg", splgEntry.extension)
            assertEquals("csv", csvEntry.extension)

            val active = ActiveOutputs.of(listOf(splg))
            assertTrue(FileRowPolicy.isWriting(splgEntry, active))
            assertFalse(FileRowPolicy.isWriting(csvEntry, active))
            assertEquals(
                FileActionBlock.ACTIVE_OUTPUT,
                FileActionPolicy.check(splgEntry.file, splgEntry.identity, active),
            )
            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(csvEntry.file, csvEntry.identity, active),
            )
            assertTrue(active.containsNormalized(splgEntry.key))
            assertFalse(active.containsNormalized(csvEntry.key))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleEntryCannotActAfterDeletionOrReplacementAtSamePath() {
        val dir = tempDir()
        try {
            val first = tempFile(dir, "capture.splg", "old-content")
            val second = tempFile(dir, "other.splg", "other")
            val entries = FileListScanner.scan(dir)!!
            val firstEntry = entries.first { it.name == "capture.splg" }
            val secondEntry = entries.first { it.name == "other.splg" }

            assertTrue(first.delete())
            // The unrelated entry still points at its own file and identity.
            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(secondEntry.file, secondEntry.identity, ActiveOutputs.NONE),
            )
            assertEquals(second, secondEntry.file)
            assertEquals(
                FileActionBlock.MISSING,
                FileActionPolicy.check(firstEntry.file, firstEntry.identity, ActiveOutputs.NONE),
            )

            // A newer file reusing the listed path must not inherit the row action.
            first.writeText("replacement-with-different-size")
            assertEquals(
                FileActionBlock.STALE,
                FileActionPolicy.check(firstEntry.file, firstEntry.identity, ActiveOutputs.NONE),
            )
            val current = FileIdentity.of(first)
            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(first, current, ActiveOutputs.NONE),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancelledScanReturnsNullInsteadOfPartialList() {
        val dir = tempDir()
        try {
            tempFile(dir, "a.splg", "a")
            tempFile(dir, "b.splg", "b")
            tempFile(dir, "c.splg", "c")
            var checks = 0
            val result = FileListScanner.scan(dir) {
                checks++
                // Start check, then one per file: cancel while the second entry is visited.
                checks >= 3
            }
            assertNull(result)

            var immediate = 0
            assertNull(FileListScanner.scan(dir) { immediate++; true })
            assertEquals(1, immediate)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun requestGateRejectsSupersededAndInvalidatedTokens() {
        val gate = FileListRequestGate()
        val first = gate.next()
        assertTrue(gate.isCurrent(first))
        val second = gate.next()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
        gate.invalidate()
        assertFalse(gate.isCurrent(second))
        val third = gate.next()
        assertTrue(gate.isCurrent(third))
    }

    @Test
    fun rowActionsMatchExtensionAndDisableOnlyGuardedActionsWhileWriting() {
        assertEquals(
            listOf(
                FileRowAction.PLAY,
                FileRowAction.COMPARE,
                FileRowAction.EXPORT_WAV,
                FileRowAction.EXPORT_EXTENDED,
                FileRowAction.EXPORT_ARCHIVE,
                FileRowAction.CHECK_INTEGRITY,
                FileRowAction.EXPORT,
                FileRowAction.DELETE,
            ),
            FileRowPolicy.actions("splg", extendedStats = true, writing = false).map { it.action },
        )
        assertEquals(
            listOf(
                FileRowAction.PLAY,
                FileRowAction.COMPARE,
                FileRowAction.EXPORT_WAV,
                FileRowAction.EXPORT_ARCHIVE,
                FileRowAction.CHECK_INTEGRITY,
                FileRowAction.EXPORT,
                FileRowAction.DELETE,
            ),
            FileRowPolicy.actions("splg", extendedStats = false, writing = false).map { it.action },
        )
        assertEquals(
            listOf(FileRowAction.PLAY, FileRowAction.EXPORT, FileRowAction.DELETE),
            FileRowPolicy.actions("wav", extendedStats = true, writing = false).map { it.action },
        )
        assertEquals(
            listOf(FileRowAction.PREVIEW, FileRowAction.EXPORT, FileRowAction.DELETE),
            FileRowPolicy.actions("csv", extendedStats = true, writing = false).map { it.action },
        )

        val writing = FileRowPolicy.actions("splg", extendedStats = true, writing = true)
        assertTrue(writing.all { it.enabled == !it.action.guarded })
        assertTrue(writing.first { it.action == FileRowAction.PLAY }.enabled)
        assertFalse(writing.first { it.action == FileRowAction.DELETE }.enabled)
        assertFalse(writing.first { it.action == FileRowAction.CHECK_INTEGRITY }.enabled)

        val csvWriting = FileRowPolicy.actions("csv", extendedStats = true, writing = true)
        assertTrue(csvWriting.first { it.action == FileRowAction.PREVIEW }.enabled)
        assertFalse(csvWriting.first { it.action == FileRowAction.EXPORT }.enabled)
    }

    private fun tempDir(): File = Files.createTempDirectory("file-list-loader").toFile()

    private fun tempFile(dir: File, name: String, content: String): File =
        File(dir, name).apply { writeText(content) }
}
