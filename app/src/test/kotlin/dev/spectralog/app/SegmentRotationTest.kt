package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SegmentRotationTest {
    @Test
    fun disabledLimitsNeverRotate() {
        val rotation = SegmentRotation(SegmentLimits())

        assertFalse(rotation.shouldRotate(1_000_000L, 1_000_000_000L))
    }

    @Test
    fun rotatesAtFrameLimit() {
        val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L))

        assertFalse(rotation.shouldRotate(99L, 0L))
        assertTrue(rotation.shouldRotate(100L, 0L))
    }

    @Test
    fun rotatesAtByteLimit() {
        val rotation = SegmentRotation(SegmentLimits(maxBytes = 4096L))

        assertFalse(rotation.shouldRotate(0L, 4095L))
        assertTrue(rotation.shouldRotate(0L, 4096L))
    }

    @Test
    fun whicheverLimitIsReachedFirstRotates() {
        val rotation = SegmentRotation(
            SegmentLimits(maxFrames = 100L, maxBytes = 4096L, keepCount = 3),
        )

        assertTrue(rotation.shouldRotate(100L, 100L))
        assertTrue(rotation.shouldRotate(1L, 4096L))
    }

    @Test
    fun retentionDeletesOldestCompletedButNeverCurrent() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val b = tempFile(dir, "b.splg")
            val c = tempFile(dir, "c.splg")
            val d = tempFile(dir, "d.splg")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 2))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)
            rotation.onClosed(b)
            rotation.onOpened(c)
            assertFalse(a.exists())
            assertTrue(b.exists())
            assertTrue(c.exists())
            assertEquals(c, rotation.currentFile)

            rotation.onClosed(c)
            rotation.onOpened(d)
            assertFalse(b.exists())
            assertTrue(c.exists())
            assertTrue(d.exists())
            assertEquals(d, rotation.currentFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun zeroRetentionKeepsAllSegments() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val b = tempFile(dir, "b.splg")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 0))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)

            assertTrue(a.exists())
            assertTrue(b.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun retentionOfOneKeepsOnlyCurrentSegment() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val b = tempFile(dir, "b.splg")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 1))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)

            assertFalse(a.exists())
            assertTrue(b.exists())
            assertEquals(b, rotation.currentFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun retentionDeletesMatchingCsvSidecar() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val aCsv = tempFile(dir, "a.csv")
            val b = tempFile(dir, "b.splg")
            val bCsv = tempFile(dir, "b.csv")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 1))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)

            assertFalse(a.exists())
            assertFalse(aCsv.exists())
            assertTrue(b.exists())
            assertTrue(bCsv.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun tempFile(dir: File, name: String): File =
        File(dir, name).apply { writeText("splg") }
}
