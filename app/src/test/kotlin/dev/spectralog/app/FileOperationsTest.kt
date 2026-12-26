package dev.spectralog.app

import dev.spectralog.core.format.SplgWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class FileOperationsTest {
    @Test
    fun sanitizeKeepsSafeNamesAndNeverLetsTheNameEscapeTheDirectory() {
        assertEquals("recording.splg", ImportNames.sanitize("recording.splg"))
        assertEquals("My_Recording__1_.wav", ImportNames.sanitize("My Recording (1).wav"))
        assertEquals("evil.wav", ImportNames.sanitize("../evil.wav"))
        assertEquals("evil.wav", ImportNames.sanitize("C:\\temp\\evil.wav"))
        assertEquals("hidden.wav", ImportNames.sanitize("..hidden.wav"))
        assertEquals("import", ImportNames.sanitize(null))
        assertEquals("___", ImportNames.sanitize("   "))
        assertEquals("import", ImportNames.sanitize(".."))
    }

    @Test
    fun splgNameUsesTheStemAndFallsBackWhenEmpty() {
        assertEquals("recording.splg", ImportNames.splgName("recording.wav"))
        assertEquals("recording.splg", ImportNames.splgName("recording"))
        assertEquals("import.splg", ImportNames.splgName(".wav"))
    }

    @Test
    fun uniqueFileKeepsExistingFiles() {
        val dir = Files.createTempDirectory("spectralog-names").toFile()
        try {
            assertFalse(File(dir, "capture.splg").exists())
            assertEquals(File(dir, "capture.splg"), ImportNames.uniqueFile(dir, "capture.splg"))
            File(dir, "capture.splg").writeText("existing")
            val second = ImportNames.uniqueFile(dir, "capture.splg")
            assertEquals("capture_1.splg", second.name)
            second.writeText("second")
            assertEquals("capture_2.splg", ImportNames.uniqueFile(dir, "capture.splg").name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun publishNewNeverOverwritesAnExistingCapture() {
        val dir = Files.createTempDirectory("spectralog-publish").toFile()
        try {
            val existing = File(dir, "capture.splg").apply { writeText("original") }
            val temp = File(dir, ".import.tmp").apply { writeText("new") }

            val published = AtomicFiles.publishNew(temp, dir, "capture.splg")

            assertEquals("capture_1.splg", published.name)
            assertEquals("original", existing.readText())
            assertEquals("new", published.readText())
            assertFalse(temp.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun publishReplaceKeepsThePreviousDestinationWhenReplacementFails() {
        val dir = Files.createTempDirectory("spectralog-replace").toFile()
        try {
            val dest = File(dir, "cache.splg").apply { writeText("complete old entry") }
            val missingTemp = File(dir, ".tmp-missing.splg")
            var failed = false
            try {
                AtomicFiles.publishReplace(missingTemp, dest, ".tmp-")
            } catch (_: IOException) {
                failed = true
            }
            assertTrue(failed)
            assertEquals("complete old entry", dest.readText())
            assertEquals(listOf("cache.splg"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun publishReplaceMovesACompleteReplacementIntoPlace() {
        val dir = Files.createTempDirectory("spectralog-replace-ok").toFile()
        try {
            val dest = File(dir, "cache.splg").apply { writeText("old") }
            val temp = File(dir, ".tmp-new.splg").apply { writeText("new complete entry") }

            assertEquals(dest, AtomicFiles.publishReplace(temp, dest, ".tmp-"))
            assertEquals("new complete entry", dest.readText())
            assertFalse(temp.exists())
            assertEquals(listOf("cache.splg"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failuresAreClassifiedIntoUserVisibleCategories() {
        assertEquals(
            FileFailureKind.STORAGE_FULL,
            FileFailures.classify(IOException("write failed: ENOSPC (No space left on device)")),
        )
        assertEquals(
            FileFailureKind.STORAGE_FULL,
            FileFailures.classify(IOException("outer", IOException("No space left on device"))),
        )
        assertEquals(
            FileFailureKind.ACCESS_DENIED,
            FileFailures.classify(SecurityException("Permission denial: writing to provider")),
        )
        assertEquals(
            FileFailureKind.ACCESS_DENIED,
            FileFailures.classify(IOException("No persistable permission grants found")),
        )
        assertEquals(
            FileFailureKind.UNSUPPORTED,
            FileFailures.classify(IOException("Unsupported WAV format")),
        )
        assertEquals(
            FileFailureKind.DAMAGED_SOURCE,
            FileFailures.classify(IOException("SPLG block is truncated")),
        )
        assertEquals(
            FileFailureKind.PROVIDER_ERROR,
            FileFailures.classify(IOException("remote provider closed the pipe")),
        )
        assertEquals(
            FileFailureKind.SCREENSHOT,
            FileFailures.classify(FileOperationException(FileFailureKind.SCREENSHOT, "too large")),
        )
        assertTrue(
            FileFailures.isStorageFull(
                FileOperationException(FileFailureKind.STORAGE_FULL, "custom message"),
            ),
        )
        assertTrue(FileFailures.isStorageFull(IOException("No space left on device")))
        assertFalse(FileFailures.isStorageFull(IOException("Unsupported WAV format")))
    }

    @Test
    fun completeSplgIsAcceptedAndTruncatedSplgIsRejected() {
        val dir = Files.createTempDirectory("spectralog-splg").toFile()
        try {
            val valid = File(dir, "valid.splg")
            SplgWriter(valid, 48_000, startTimeMillis = 1_000L).use { writer ->
                writer.writePcm16(shortArrayOf(1, 2, 3, 4))
            }
            assertTrue(SplgFiles.hasCompleteFooter(valid))
            assertEquals(4L, SplgFiles.requireComplete(valid).frameCount)

            val truncated = File(dir, "truncated.splg")
            val bytes = valid.readBytes()
            truncated.writeBytes(bytes.copyOf(bytes.size - 5))
            assertFalse(SplgFiles.hasCompleteFooter(truncated))
            assertEquals(
                FileFailureKind.DAMAGED_SOURCE,
                failureKind { SplgFiles.requireComplete(truncated) },
            )

            val badFooter = File(dir, "bad-footer.splg")
            val badBytes = valid.readBytes()
            badBytes[badBytes.size - 12] = 'X'.code.toByte()
            badFooter.writeBytes(badBytes)
            assertFalse(SplgFiles.hasCompleteFooter(badFooter))
            assertEquals(
                FileFailureKind.DAMAGED_SOURCE,
                failureKind { SplgFiles.requireComplete(badFooter) },
            )

            val empty = File(dir, "empty.splg")
            SplgWriter(empty, 48_000, startTimeMillis = 1_000L).use { }
            assertEquals(
                FileFailureKind.DAMAGED_SOURCE,
                failureKind { SplgFiles.requireComplete(empty) },
            )

            assertEquals(
                FileFailureKind.DAMAGED_SOURCE,
                failureKind { SplgFiles.requireComplete(File(dir, "missing.splg")) },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun onlyKnownEmptyDestinationsAreDiscardedByCleanup() {
        assertTrue(Exports.shouldDiscardUnwrittenDestination(0L))
        assertFalse(Exports.shouldDiscardUnwrittenDestination(1L))
        assertFalse(Exports.shouldDiscardUnwrittenDestination(4_096L))
        assertFalse(Exports.shouldDiscardUnwrittenDestination(-1L))
        assertFalse(Exports.shouldDiscardUnwrittenDestination(null))
    }

    private fun failureKind(block: () -> Unit): FileFailureKind {
        try {
            block()
        } catch (t: Throwable) {
            return FileFailures.classify(t)
        }
        throw AssertionError("expected a failure")
    }
}
