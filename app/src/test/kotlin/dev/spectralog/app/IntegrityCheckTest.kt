package dev.spectralog.app

import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgWriter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale

/**
 * Pure JVM coverage for the Files integrity-check decision, classification and
 * report formatting logic. Files are built with SplgWriter and one injected
 * fault each, matching the SplgStrictTest fixtures.
 */
class IntegrityCheckTest {
    private val sampleRate = 48_000
    private val blockFrames = 1024
    private val startTime = 1_700_000_000_000L
    private val blockStride = SplgFormat.BLOCK_HEADER_SIZE + blockFrames * 2L
    private val fileFrames = 10_000
    private val fullBlocks = fileFrames / blockFrames // 9
    private val dir: File = Files.createTempDirectory("integrity-check").toFile()

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun writeFile(name: String, frames: Int = fileFrames): File {
        val file = File(dir, name)
        SplgWriter(
            file,
            sampleRate,
            SplgFormat.Codec.PCM16_RAW,
            blockFrames = blockFrames,
            startTimeMillis = startTime,
        ).use { writer ->
            if (frames > 0) writer.writePcm16(ShortArray(frames) { index -> (index % 1000).toShort() })
        }
        return file
    }

    private fun blockOffset(index: Int): Long =
        SplgFormat.HEADER_SIZE + index.toLong() * blockStride

    private fun payloadOffset(index: Int): Long = blockOffset(index) + SplgFormat.BLOCK_HEADER_SIZE

    private fun flipByte(file: File, offset: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            val old = raf.read()
            raf.seek(offset)
            raf.write(old xor 0xff)
        }
    }

    @Test
    fun completeFileReportsFramesDurationAndMatchingFooter() {
        val file = writeFile("complete.splg")
        val report = IntegrityCheck.check(file)

        assertEquals(IntegrityCategory.COMPLETE, report.category)
        assertEquals(fileFrames.toLong(), report.validatedFrames)
        assertEquals(fullBlocks + 1L, report.validatedBlocks)
        assertEquals(208L, report.durationMs)
        assertEquals(IntegrityFooterStatus.MATCHING, report.footerStatus)
        assertEquals(fileFrames.toLong(), report.footerTotalFrames)
        assertNull(report.firstInvalidBlockOffset)
        assertNull(report.truncationOffset)
        assertNull(report.detail)
        assertEquals(
            listOf(
                IntegrityLine.Complete,
                IntegrityLine.Frames(fileFrames.toLong()),
                IntegrityLine.Duration(208L),
                IntegrityLine.Footer(
                    IntegrityFooterStatus.MATCHING,
                    fileFrames.toLong(),
                    fileFrames.toLong(),
                ),
            ),
            IntegrityReportLines.lines(report),
        )
    }

    @Test
    fun failedBlockChecksumIsVerifiedPrefixWithOffsetAndFooterMismatch() {
        val file = writeFile("bad_checksum.splg")
        val badBlock = 2
        flipByte(file, payloadOffset(badBlock) + 7)
        val before = file.readBytes()

        val report = IntegrityCheck.check(file)

        assertEquals(IntegrityCategory.VERIFIED_PREFIX, report.category)
        assertEquals(badBlock * blockFrames.toLong(), report.validatedFrames)
        assertEquals(badBlock.toLong(), report.validatedBlocks)
        assertEquals(blockOffset(badBlock), report.firstInvalidBlockOffset)
        assertNull(report.truncationOffset)
        assertEquals(IntegrityFooterStatus.MISMATCH, report.footerStatus)
        assertEquals(fileFrames.toLong(), report.footerTotalFrames)
        assertTrue(report.detail?.contains("CRC") == true)
        assertTrue("checking must not modify the file", before.contentEquals(file.readBytes()))

        val lines = IntegrityReportLines.lines(report)
        assertTrue(lines.contains(IntegrityLine.VerifiedPrefix))
        assertTrue(lines.contains(IntegrityLine.InvalidBlockOffset(blockOffset(badBlock))))
        assertTrue(
            lines.contains(
                IntegrityLine.Footer(
                    IntegrityFooterStatus.MISMATCH,
                    fileFrames.toLong(),
                    badBlock * blockFrames.toLong(),
                ),
            ),
        )
        assertFalse(lines.any { it is IntegrityLine.TruncationOffset })
        assertTrue(lines.any { it is IntegrityLine.Detail && it.message.contains("CRC") })
    }

    @Test
    fun truncatedPayloadAndMissingFooterAreVerifiedPrefix() {
        val truncated = writeFile("truncated.splg")
        val fullBytes = truncated.readBytes()
        val truncatedLength = fullBytes.size - 12 - 500
        truncated.writeBytes(fullBytes.copyOfRange(0, truncatedLength))
        val truncatedBefore = truncated.readBytes()

        val report = IntegrityCheck.check(truncated)

        assertEquals(IntegrityCategory.VERIFIED_PREFIX, report.category)
        assertEquals(fullBlocks * blockFrames.toLong(), report.validatedFrames)
        assertEquals(blockOffset(fullBlocks), report.firstInvalidBlockOffset)
        assertEquals(truncatedLength.toLong(), report.truncationOffset)
        assertEquals(IntegrityFooterStatus.MISSING, report.footerStatus)
        assertNull(report.footerTotalFrames)
        assertTrue(truncatedBefore.contentEquals(truncated.readBytes()))
        val lines = IntegrityReportLines.lines(report)
        assertTrue(lines.contains(IntegrityLine.TruncationOffset(truncatedLength.toLong())))
        assertTrue(lines.contains(IntegrityLine.InvalidBlockOffset(blockOffset(fullBlocks))))

        val noFooter = writeFile("missing_footer.splg")
        val noFooterBytes = noFooter.readBytes()
        noFooter.writeBytes(noFooterBytes.copyOfRange(0, noFooterBytes.size - 12))
        val noFooterReport = IntegrityCheck.check(noFooter)
        assertEquals(IntegrityCategory.VERIFIED_PREFIX, noFooterReport.category)
        assertEquals(fileFrames.toLong(), noFooterReport.validatedFrames)
        assertNull(noFooterReport.firstInvalidBlockOffset)
        assertEquals((noFooterBytes.size - 12).toLong(), noFooterReport.truncationOffset)
        assertEquals(IntegrityFooterStatus.MISSING, noFooterReport.footerStatus)
    }

    @Test
    fun damagedHeaderAndValidEmptyFileHaveNoUsableAudio() {
        val badHeader = writeFile("bad_header.splg")
        flipByte(badHeader, 28)
        val badReport = IntegrityCheck.check(badHeader)
        assertEquals(IntegrityCategory.NO_USABLE_AUDIO, badReport.category)
        assertEquals(0L, badReport.validatedFrames)
        assertEquals(0L, badReport.durationMs)
        assertEquals(IntegrityFooterStatus.UNKNOWN, badReport.footerStatus)
        assertNull(badReport.footerTotalFrames)
        assertNull(badReport.firstInvalidBlockOffset)
        assertNull(badReport.truncationOffset)
        assertTrue(badReport.detail?.contains("header CRC") == true)

        val garbage = File(dir, "garbage.splg").apply {
            writeBytes(ByteArray(100) { (it * 31).toByte() })
        }
        val garbageReport = IntegrityCheck.check(garbage)
        assertEquals(IntegrityCategory.NO_USABLE_AUDIO, garbageReport.category)
        assertEquals(IntegrityFooterStatus.UNKNOWN, garbageReport.footerStatus)
        assertNotNull(garbageReport.detail)

        // A structurally valid container with zero frames is complete but has no audio.
        val empty = writeFile("valid_empty.splg", frames = 0)
        val emptyReport = IntegrityCheck.check(empty)
        assertEquals(IntegrityCategory.NO_USABLE_AUDIO, emptyReport.category)
        assertEquals(0L, emptyReport.validatedFrames)
        assertEquals(0L, emptyReport.validatedBlocks)
        assertEquals(0L, emptyReport.durationMs)
        assertEquals(IntegrityFooterStatus.MATCHING, emptyReport.footerStatus)
        assertEquals(0L, emptyReport.footerTotalFrames)
        assertNull(emptyReport.firstInvalidBlockOffset)
        assertNull(emptyReport.truncationOffset)
        assertNull(emptyReport.detail)
        val lines = IntegrityReportLines.lines(emptyReport)
        assertTrue(lines.contains(IntegrityLine.NoUsableAudio))
        assertTrue(lines.contains(IntegrityLine.Footer(IntegrityFooterStatus.MATCHING, 0L, 0L)))
    }

    @Test
    fun missingAndUnreadableFilesAreReadFailure() {
        val missing = File(dir, "missing.splg")
        val report = IntegrityCheck.check(missing)
        assertEquals(IntegrityCategory.READ_FAILURE, report.category)
        assertEquals(0L, report.validatedFrames)
        assertEquals(IntegrityFooterStatus.UNKNOWN, report.footerStatus)
        assertNull(report.footerTotalFrames)
        assertNull(report.firstInvalidBlockOffset)
        assertNull(report.truncationOffset)
        assertNotNull(report.detail)
        assertEquals(IntegrityLine.ReadFailure, IntegrityReportLines.lines(report).first())

        val directory = File(dir, "folder.splg").apply { mkdirs() }
        val directoryReport = IntegrityCheck.check(directory)
        assertEquals(IntegrityCategory.READ_FAILURE, directoryReport.category)

        val synthetic = IntegrityReport.readFailure(null)
        assertEquals(IntegrityCategory.READ_FAILURE, synthetic.category)
        assertEquals(IntegrityLine.ReadFailure, IntegrityReportLines.lines(synthetic).first())
        assertEquals(synthetic, IntegrityReport.from(SplgFormat.VerifyResult(readFailure = true)))
    }

    @Test
    fun eligibilityRechecksActiveMissingAndStaleRowsAndAllowsClosedFiles() {
        val closed = writeFile("closed.splg")
        val closedIdentity = FileIdentity.of(closed)
        assertNotNull(closedIdentity)
        val active = writeFile("active.splg")
        val activeIdentity = FileIdentity.of(active)
        assertNotNull(activeIdentity)
        val activeOutputs = ActiveOutputs.of(listOf(active))

        assertEquals(
            FileActionBlock.ACTIVE_OUTPUT,
            IntegrityCheck.eligibility(active, activeIdentity, activeOutputs),
        )
        assertEquals(
            FileActionBlock.ALLOWED,
            IntegrityCheck.eligibility(closed, closedIdentity, activeOutputs),
        )
        assertEquals(
            FileActionBlock.ALLOWED,
            IntegrityCheck.eligibility(closed, closedIdentity, ActiveOutputs.NONE),
        )

        val missing = writeFile("missing.splg")
        val missingIdentity = FileIdentity.of(missing)
        assertNotNull(missingIdentity)
        assertTrue(missing.delete())
        assertEquals(
            FileActionBlock.MISSING,
            IntegrityCheck.eligibility(missing, missingIdentity, ActiveOutputs.NONE),
        )

        assertTrue(closed.delete())
        closed.writeText("newer replacement content")
        assertEquals(
            FileActionBlock.STALE,
            IntegrityCheck.eligibility(closed, closedIdentity, ActiveOutputs.NONE),
        )
    }

    @Test
    fun durationFormattingUsesThreeDecimalsAndLocaleSeparator() {
        assertEquals("1.234", IntegrityCheck.formatDurationSeconds(1_234L, Locale.US))
        assertEquals("0.208", IntegrityCheck.formatDurationSeconds(208L, Locale.US))
        assertEquals("1,234", IntegrityCheck.formatDurationSeconds(1_234L, Locale.GERMANY))
        assertEquals("0.000", IntegrityCheck.formatDurationSeconds(0L, Locale.US))
        assertEquals("3725.123", IntegrityCheck.formatDurationSeconds(3_725_123L, Locale.US))
        assertThrows(IllegalArgumentException::class.java) {
            IntegrityCheck.formatDurationSeconds(-1L, Locale.US)
        }
    }
}
