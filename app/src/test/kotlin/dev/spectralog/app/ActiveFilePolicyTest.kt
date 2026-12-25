package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ActiveFilePolicyTest {
    @Test
    fun activeSplgAndSidecarBlockDeleteAndExport() {
        val dir = tempDir()
        try {
            val splg = tempFile(dir, "capture-0.splg", "splg")
            val csv = tempFile(dir, "capture-0.csv", "csv")
            val active = ActiveOutputs.of(listOf(splg, csv))

            assertEquals(
                FileActionBlock.ACTIVE_OUTPUT,
                FileActionPolicy.check(splg, FileIdentity.of(splg), active),
            )
            assertEquals(
                FileActionBlock.ACTIVE_OUTPUT,
                FileActionPolicy.check(csv, FileIdentity.of(csv), active),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unrelatedClosedHistoryStaysAvailableWhileOneFileIsWriting() {
        val dir = tempDir()
        try {
            val activeFile = tempFile(dir, "capture-0.splg", "splg")
            val history = tempFile(dir, "capture-old.splg", "closed")
            val active = ActiveOutputs.of(listOf(activeFile))

            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(history, FileIdentity.of(history), active),
            )
            assertEquals(
                FileActionBlock.ACTIVE_OUTPUT,
                FileActionPolicy.check(activeFile, FileIdentity.of(activeFile), active),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun closedFileRegainsActionsAfterActiveOutputsClear() {
        val dir = tempDir()
        try {
            val file = tempFile(dir, "capture-0.splg", "splg")
            val identity = FileIdentity.of(file)
            val active = ActiveOutputs.of(listOf(file))

            assertEquals(
                FileActionBlock.ACTIVE_OUTPUT,
                FileActionPolicy.check(file, identity, active),
            )
            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(file, identity, ActiveOutputs.NONE),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun armedStateHasNoActiveOutputsSoClosedHistoryRemainsAvailable() {
        val dir = tempDir()
        try {
            val oldEvent = tempFile(dir, "trigger-old.splg", "old event")
            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(oldEvent, FileIdentity.of(oldEvent), ActiveOutputs.NONE),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writingEventProtectsOnlyTheOpenEventFile() {
        val dir = tempDir()
        try {
            val oldEvent = tempFile(dir, "trigger-old.splg", "old event")
            val openEvent = tempFile(dir, "trigger-now.splg", "open event")
            val active = ActiveOutputs.of(listOf(openEvent))

            assertEquals(
                FileActionBlock.ACTIVE_OUTPUT,
                FileActionPolicy.check(openEvent, FileIdentity.of(openEvent), active),
            )
            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(oldEvent, FileIdentity.of(oldEvent), active),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stoppedOrFailedStateProtectsNothingOnceOutputsAreReleased() {
        val dir = tempDir()
        try {
            val splg = tempFile(dir, "capture-0.splg", "splg")
            val csv = tempFile(dir, "capture-0.csv", "csv")
            val released = ActiveOutputs.NONE

            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(splg, FileIdentity.of(splg), released),
            )
            assertEquals(
                FileActionBlock.ALLOWED,
                FileActionPolicy.check(csv, FileIdentity.of(csv), released),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingFileIsBlocked() {
        val dir = tempDir()
        try {
            val file = tempFile(dir, "capture-0.splg", "splg")
            val prepared = FileIdentity.of(file)
            assertNotNull(prepared)
            assertTrue(file.delete())

            assertEquals(
                FileActionBlock.MISSING,
                FileActionPolicy.check(file, prepared, ActiveOutputs.NONE),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun replacementFileAtTheSamePathIsStale() {
        val dir = tempDir()
        try {
            val file = tempFile(dir, "capture-0.splg", "old")
            val prepared = FileIdentity.of(file)
            assertNotNull(prepared)
            assertTrue(file.delete())
            file.writeText("newer replacement content")

            assertEquals(
                FileActionBlock.STALE,
                FileActionPolicy.check(file, prepared, ActiveOutputs.NONE),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleRowCannotDeleteNewerSegmentReusingTheSameName() {
        val dir = tempDir()
        try {
            // A stale row was rendered from the old closed segment.
            val path = tempFile(dir, "capture-0.splg", "old segment")
            val staleRow = FileIdentity.of(path)
            assertNotNull(staleRow)

            // Rotation + retention removes the old segment, then a later
            // recording reuses the same timestamp-derived name.
            assertTrue(path.delete())
            path.writeText("new segment with different length")
            val newerSegment = FileIdentity.of(path)
            val active = ActiveOutputs.of(listOf(path))

            assertEquals(
                FileActionBlock.ACTIVE_OUTPUT,
                FileActionPolicy.check(path, staleRow, active),
            )
            assertEquals(
                FileActionBlock.STALE,
                FileActionPolicy.check(path, staleRow, ActiveOutputs.NONE),
            )
            assertFalse(staleRow!!.matches(newerSegment))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun identityComparisonUsesFileKeyThenSizeAndModificationTime() {
        val original = FileIdentity("C:/captures/a.splg", "key-1", 10, 100, 50)
        assertTrue(original.matches(original.copy()))
        // Any changed identity field marks the row stale.
        assertFalse(original.matches(original.copy(size = 20)))
        assertFalse(original.matches(original.copy(lastModified = 200)))
        assertFalse(original.matches(original.copy(created = 51)))
        // A new file at the same path has a different key.
        assertFalse(original.matches(original.copy(fileKey = "key-2")))
        assertFalse(original.matches(original.copy(path = "C:/captures/b.splg")))
        assertFalse(original.matches(null))

        // When the filesystem exposes no file key, metadata still distinguishes.
        val fallback = FileIdentity("C:/captures/a.splg", null, 10, 100, 50)
        assertTrue(fallback.matches(fallback.copy()))
        assertFalse(fallback.matches(fallback.copy(size = 11)))
        assertFalse(fallback.matches(fallback.copy(lastModified = 101)))
        assertFalse(fallback.matches(fallback.copy(created = 51)))
        assertFalse(fallback.matches(original))
        assertFalse(original.matches(fallback))
    }

    @Test
    fun activeOutputsMatchPathsIndependentlyOfFileInstanceAndMergeWorkers() {
        val dir = tempDir()
        try {
            val file = tempFile(dir, "capture-0.splg", "splg")
            val other = tempFile(dir, "capture-1.splg", "splg")
            val first = ActiveOutputs.of(listOf(file))
            val second = ActiveOutputs.of(listOf(other))

            assertTrue(first.contains(File(file.absolutePath)))
            assertTrue(first.contains(File(file.canonicalPath)))
            assertFalse(first.contains(other))

            val merged = first + second
            assertTrue(merged.contains(file))
            assertTrue(merged.contains(other))
            assertEquals(first, first + ActiveOutputs.NONE)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun tempDir(): File = Files.createTempDirectory("active-files").toFile()

    private fun tempFile(dir: File, name: String, content: String): File =
        File(dir, name).apply { writeText(content) }
}
