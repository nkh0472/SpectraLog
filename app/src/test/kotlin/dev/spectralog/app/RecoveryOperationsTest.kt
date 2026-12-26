package dev.spectralog.app

import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * Pure JVM coverage for the recovered-copy decision and recovery pipeline:
 * eligibility, explanation lines, strict re-verification and decoded-frame
 * validation, collision-free publication, identity/active-output guards,
 * failure classification and temporary-file cleanup.
 */
class RecoveryOperationsTest {
    private val sampleRate = 48_000
    private val blockFrames = 1024
    private val startTime = 1_700_000_000_000L
    private val blockStride = SplgFormat.BLOCK_HEADER_SIZE + blockFrames * 2L
    private val fileFrames = 10_000
    private val dir: File = Files.createTempDirectory("recovery-operations").toFile()
    private val sourceDir = File(dir, "source")
    private val destDir = File(dir, "dest")
    private val tempDir = File(dir, "temp")

    init {
        sourceDir.mkdirs()
        destDir.mkdirs()
    }

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun writeFile(
        file: File,
        frames: Int = fileFrames,
        sampleRate: Int = this.sampleRate,
        blockFrames: Int = this.blockFrames,
    ): File {
        file.parentFile?.mkdirs()
        SplgWriter(
            file,
            sampleRate,
            SplgFormat.Codec.PCM16_RAW,
            blockFrames = blockFrames,
            startTimeMillis = startTime,
        ).use { writer ->
            if (frames > 0) {
                writer.writePcm16(ShortArray(frames) { index -> (index % 1000).toShort() })
            }
        }
        return file
    }

    private fun blockOffset(index: Int): Long =
        SplgFormat.HEADER_SIZE + index.toLong() * blockStride

    private fun payloadOffset(index: Int): Long =
        blockOffset(index) + SplgFormat.BLOCK_HEADER_SIZE

    private fun flipByte(file: File, offset: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            val old = raf.read()
            raf.seek(offset)
            raf.write(old xor 0xff)
        }
    }

    private fun writeFooterTotal(file: File, total: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(file.length() - 8L)
            val bytes = ByteArray(8)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putLong(total)
            raf.write(bytes)
        }
    }

    private fun recover(
        source: File,
        identity: FileIdentity? = FileIdentity.of(source),
        active: ActiveOutputs = ActiveOutputs.NONE,
        destination: File = destDir,
        temp: File = tempDir,
        repair: (File, File) -> SplgFormat.RepairResult = { input, output ->
            SplgFormat.repair(input, output)
        },
    ): RecoveryOutcome = RecoveredCopies.recover(source, identity, active, destination, temp, repair)

    private fun verifiedCopy(file: File): SplgFormat.VerifyResult {
        val result = SplgFormat.verify(file)
        assertTrue("recovered copy must pass strict verification: ${result.error}", result.valid)
        return result
    }

    private fun countDecodedFrames(file: File): Long {
        var frames = 0L
        SplgReader(file).use { reader ->
            while (true) {
                val block = reader.readNext() ?: break
                frames += block.pcm16.size
            }
            assertNull("decoding must not report an error: ${reader.error}", reader.error)
        }
        return frames
    }

    private fun assertNoTempFiles() {
        val leftovers = tempDir.listFiles()?.map { it.name }?.sorted().orEmpty()
        assertTrue("temporary files must be cleaned up: $leftovers", leftovers.isEmpty())
    }

    private fun assertNothingPublished() {
        val published = destDir.listFiles()?.map { it.name }?.sorted().orEmpty()
        assertTrue("nothing may be published: $published", published.isEmpty())
    }

    @Test
    fun corruptMiddleBlockOffersCopyWithVerifiedPrefixAndDiscardsTail() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        val badBlock = 2
        flipByte(source, payloadOffset(badBlock) + 7)
        val before = source.readBytes()

        val report = IntegrityCheck.check(source)
        assertEquals(IntegrityCategory.VERIFIED_PREFIX, report.category)
        assertEquals(badBlock * blockFrames.toLong(), report.validatedFrames)
        assertEquals(badBlock.toLong(), report.validatedBlocks)
        assertEquals(blockOffset(badBlock), report.firstInvalidBlockOffset)
        assertEquals(42L, report.durationMs)

        val plan = RecoveryPlan.of(report)
        assertNotNull(plan)
        plan!!
        assertEquals(RecoveryTailKind.BLOCK_FAILURE, plan.tail)
        assertEquals(badBlock * blockFrames.toLong(), plan.retainedFrames)
        assertEquals(badBlock.toLong(), plan.retainedBlocks)
        assertEquals(42L, plan.durationMs)
        assertEquals(
            listOf(
                RecoveryLine.Retained(2048L, 2L, 42L),
                RecoveryLine.DiscardedTail(blockOffset(badBlock)),
                RecoveryLine.OriginalUntouched,
            ),
            RecoveryLines.lines(plan),
        )

        val outcome = recover(source)

        assertTrue(outcome.succeeded)
        assertNull(outcome.failure)
        assertEquals("capture-recovered.splg", outcome.file?.name)
        assertEquals(2048L, outcome.retainedFrames)
        assertEquals(42L, outcome.retainedDurationMs)
        assertTrue(outcome.discardedTailBytes > 0L)

        val copy = outcome.file!!
        val verified = verifiedCopy(copy)
        assertEquals(2048L, verified.frameCount)
        assertEquals(2L, verified.blockCount)
        assertEquals(42L, verified.durationMs)
        assertEquals(32L + 2L * blockStride + 12L, copy.length())
        assertEquals(2048L, countDecodedFrames(copy))

        assertTrue("the original must be unchanged", before.contentEquals(source.readBytes()))
        assertNoTempFiles()
        assertEquals(
            listOf("capture-recovered.splg"),
            destDir.listFiles()?.map { it.name }?.sorted(),
        )
    }

    @Test
    fun corruptEndBlockKeepsOnlyEarlierCompleteBlocks() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        // Block 9 is the final partial block (784 frames).
        flipByte(source, payloadOffset(9) + 5)
        val before = source.readBytes()

        val report = IntegrityCheck.check(source)
        assertEquals(IntegrityCategory.VERIFIED_PREFIX, report.category)
        assertEquals(9L, report.validatedBlocks)
        assertEquals(9216L, report.validatedFrames)
        assertEquals(blockOffset(9), report.firstInvalidBlockOffset)
        val plan = RecoveryPlan.of(report)!!
        assertEquals(RecoveryTailKind.BLOCK_FAILURE, plan.tail)

        val outcome = recover(source)

        assertTrue(outcome.succeeded)
        val copy = outcome.file!!
        val verified = verifiedCopy(copy)
        assertEquals(9216L, verified.frameCount)
        assertEquals(9L, verified.blockCount)
        assertEquals(9216L, countDecodedFrames(copy))
        assertEquals(32L + 9L * blockStride + 12L, copy.length())
        assertTrue("the original must be unchanged", before.contentEquals(source.readBytes()))
        assertNoTempFiles()
    }

    @Test
    fun missingFooterOnlyIsOfferedButDoesNotClaimLostAudio() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        val fullLength = source.length()
        RandomAccessFile(source, "rw").use { it.setLength(fullLength - 12L) }

        val report = IntegrityCheck.check(source)
        assertEquals(IntegrityCategory.VERIFIED_PREFIX, report.category)
        assertEquals(fileFrames.toLong(), report.validatedFrames)
        assertEquals(10L, report.validatedBlocks)
        assertNull(report.firstInvalidBlockOffset)
        assertEquals(IntegrityFooterStatus.MISSING, report.footerStatus)

        val plan = RecoveryPlan.of(report)!!
        assertEquals(RecoveryTailKind.MISSING_FOOTER, plan.tail)
        val lines = RecoveryLines.lines(plan)
        assertEquals(
            listOf(
                RecoveryLine.Retained(fileFrames.toLong(), 10L, 208L),
                RecoveryLine.MissingFooterOnly,
                RecoveryLine.OriginalUntouched,
            ),
            lines,
        )
        assertTrue(
            "a missing footer alone must not produce a discarded-tail line: $lines",
            lines.none { it is RecoveryLine.DiscardedTail },
        )

        val outcome = recover(source)

        assertTrue(outcome.succeeded)
        assertEquals(0L, outcome.discardedTailBytes)
        val copy = outcome.file!!
        val verified = verifiedCopy(copy)
        assertEquals(fileFrames.toLong(), verified.frameCount)
        assertEquals(10L, verified.blockCount)
        assertEquals(fileFrames.toLong(), verified.endMarkerTotalFrames)
        assertEquals(
            IntegrityFooterStatus.MATCHING,
            IntegrityCheck.check(copy).footerStatus,
        )
        assertEquals(fileFrames.toLong(), countDecodedFrames(copy))
        assertEquals(fullLength, copy.length())
        assertEquals("the original must stay without a footer", fullLength - 12L, source.length())
        assertNoTempFiles()
    }

    @Test
    fun footerTotalMismatchIsExplainedAsFooterOnlyDamage() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        writeFooterTotal(source, 999L)

        val report = IntegrityCheck.check(source)
        assertEquals(IntegrityCategory.VERIFIED_PREFIX, report.category)
        assertEquals(fileFrames.toLong(), report.validatedFrames)
        assertNull(report.firstInvalidBlockOffset)
        assertEquals(IntegrityFooterStatus.MISMATCH, report.footerStatus)
        assertEquals(999L, report.footerTotalFrames)

        val plan = RecoveryPlan.of(report)!!
        assertEquals(RecoveryTailKind.FOOTER_MISMATCH, plan.tail)
        assertEquals(
            listOf(
                RecoveryLine.Retained(fileFrames.toLong(), 10L, 208L),
                RecoveryLine.FooterMismatch(999L, fileFrames.toLong()),
                RecoveryLine.OriginalUntouched,
            ),
            RecoveryLines.lines(plan),
        )

        val outcome = recover(source)

        assertTrue(outcome.succeeded)
        val copy = outcome.file!!
        val verified = verifiedCopy(copy)
        assertEquals(fileFrames.toLong(), verified.frameCount)
        assertEquals(fileFrames.toLong(), verified.endMarkerTotalFrames)
        assertEquals(fileFrames.toLong(), countDecodedFrames(copy))
        assertEquals("the original footer must be unchanged", 999L, footerTotalOf(source))
        assertNoTempFiles()
    }

    @Test
    fun trailingBytesAfterMatchingFooterAreDiscarded() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        val originalLength = source.length()
        FileOutputStream(source, true).use { it.write(byteArrayOf(1, 2, 3, 4)) }

        val report = IntegrityCheck.check(source)
        assertEquals(IntegrityCategory.VERIFIED_PREFIX, report.category)
        assertEquals(fileFrames.toLong(), report.validatedFrames)
        assertEquals(IntegrityFooterStatus.MATCHING, report.footerStatus)
        assertNull(report.firstInvalidBlockOffset)

        val plan = RecoveryPlan.of(report)!!
        assertEquals(RecoveryTailKind.TRAILING_BYTES, plan.tail)
        assertEquals(
            listOf(
                RecoveryLine.Retained(fileFrames.toLong(), 10L, 208L),
                RecoveryLine.TrailingBytes,
                RecoveryLine.OriginalUntouched,
            ),
            RecoveryLines.lines(plan),
        )

        val outcome = recover(source)

        assertTrue(outcome.succeeded)
        val copy = outcome.file!!
        assertEquals(originalLength, copy.length())
        assertEquals(fileFrames.toLong(), verifiedCopy(copy).frameCount)
        assertEquals(fileFrames.toLong(), countDecodedFrames(copy))
        assertEquals(originalLength + 4L, source.length())
        assertNoTempFiles()
    }

    private fun footerTotalOf(file: File): Long {
        val bytes = ByteArray(8)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(file.length() - 8L)
            raf.readFully(bytes)
        }
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).long
    }

    @Test
    fun onlyDamagedFilesWithVerifiedAudioAreOffered() {
        val complete = writeFile(File(sourceDir, "complete.splg"))
        assertNull(RecoveryPlan.of(IntegrityCheck.check(complete)))

        val empty = writeFile(File(sourceDir, "empty.splg"), frames = 0)
        assertNull(RecoveryPlan.of(IntegrityCheck.check(empty)))

        val badHeader = writeFile(File(sourceDir, "bad_header.splg"))
        flipByte(badHeader, 28L)
        assertEquals(IntegrityCategory.NO_USABLE_AUDIO, IntegrityCheck.check(badHeader).category)
        assertNull(RecoveryPlan.of(IntegrityCheck.check(badHeader)))

        val garbage = File(sourceDir, "garbage.splg")
        garbage.writeBytes(ByteArray(64) { 0x7f })
        assertNull(RecoveryPlan.of(IntegrityCheck.check(garbage)))

        val missing = File(sourceDir, "missing.splg")
        assertNull(RecoveryPlan.of(IntegrityCheck.check(missing)))

        assertNull(
            RecoveryPlan.of(
                IntegrityReport(
                    category = IntegrityCategory.VERIFIED_PREFIX,
                    validatedFrames = 100L,
                    validatedBlocks = 0L,
                    durationMs = 2L,
                    footerStatus = IntegrityFooterStatus.MISSING,
                    footerTotalFrames = null,
                    firstInvalidBlockOffset = null,
                    truncationOffset = null,
                    detail = null,
                ),
            ),
        )
        assertNull(
            RecoveryPlan.of(
                IntegrityReport(
                    category = IntegrityCategory.VERIFIED_PREFIX,
                    validatedFrames = 0L,
                    validatedBlocks = 1L,
                    durationMs = 0L,
                    footerStatus = IntegrityFooterStatus.MISSING,
                    footerTotalFrames = null,
                    firstInvalidBlockOffset = null,
                    truncationOffset = null,
                    detail = null,
                ),
            ),
        )
    }

    @Test
    fun headerOnlyOrTruncatedFirstBlockIsNotRecoverable() {
        val headerOnly = writeFile(File(sourceDir, "header_only.splg"))
        RandomAccessFile(headerOnly, "rw").use { it.setLength(SplgFormat.HEADER_SIZE.toLong()) }
        assertNull(RecoveryPlan.of(IntegrityCheck.check(headerOnly)))

        val source = writeFile(File(sourceDir, "capture.splg"))
        RandomAccessFile(source, "rw").use {
            it.setLength(SplgFormat.HEADER_SIZE + SplgFormat.BLOCK_HEADER_SIZE + 10L)
        }
        val report = IntegrityCheck.check(source)
        assertEquals(IntegrityCategory.NO_USABLE_AUDIO, report.category)
        assertNull(RecoveryPlan.of(report))
        var repairCalled = false
        val outcome = recover(source) { input, output ->
            repairCalled = true
            SplgFormat.repair(input, output)
        }
        assertFalse("repair must not run without a complete block", repairCalled)
        assertEquals(FileFailureKind.DAMAGED_SOURCE, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
    }

    @Test
    fun frameCountMismatchFromRepairIsRejectedAndStageIsCleanedUp() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val before = source.readBytes()

        val outcome = recover(source) { input, output ->
            val result = SplgFormat.repair(input, output)
            // Simulate a repair that returns a valid container with the wrong frame count.
            SplgWriter(
                output,
                sampleRate,
                SplgFormat.Codec.PCM16_RAW,
                blockFrames = blockFrames,
                startTimeMillis = startTime,
            ).use { writer -> writer.writePcm16(ShortArray(blockFrames) { 1 }) }
            result
        }

        assertEquals(FileFailureKind.DAMAGED_SOURCE, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
        assertNoTempFiles()
        assertTrue("the original must be unchanged", before.contentEquals(source.readBytes()))
    }

    @Test
    fun validationRejectsFrameCountMismatchAndDifferentHeader() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val header = SplgFormat.verify(source).header!!

        val twoBlocks = writeFile(File(dir, "two-blocks.splg"), frames = 2048)
        val frameMismatch = RecoveryValidation.validate(
            stage = twoBlocks,
            expectedFrames = 1024L,
            expectedBlocks = 2L,
            expectedHeader = header,
            expectedBytes = twoBlocks.length(),
        )
        assertTrue(frameMismatch is CopyValidation.Invalid)
        assertTrue((frameMismatch as CopyValidation.Invalid).reason.contains("frames"))

        val foreign = writeFile(File(dir, "foreign.splg"), frames = 2048, sampleRate = 44_100)
        val headerMismatch = RecoveryValidation.validate(
            stage = foreign,
            expectedFrames = 2048L,
            expectedBlocks = 2L,
            expectedHeader = header,
            expectedBytes = foreign.length(),
        )
        assertTrue(headerMismatch is CopyValidation.Invalid)
        assertTrue((headerMismatch as CopyValidation.Invalid).reason.contains("header"))
    }

    @Test
    fun copyThatFailsVerificationIsDiscardedAndNeverPublished() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val before = source.readBytes()

        val outcome = recover(source) { input, output ->
            val result = SplgFormat.repair(input, output)
            flipByte(output, payloadOffset(0) + 3)
            result
        }

        assertEquals(FileFailureKind.DAMAGED_SOURCE, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
        assertNoTempFiles()
        assertTrue("the original must be unchanged", before.contentEquals(source.readBytes()))
    }

    @Test
    fun storageFailureWhileWritingDiscardsPartialStageAndKeepsOriginal() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val before = source.readBytes()

        val outcome = recover(source) { _, output ->
            output.writeBytes(ByteArray(64) { 1 })
            throw IOException("No space left on device")
        }

        assertEquals(FileFailureKind.STORAGE_FULL, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
        assertNoTempFiles()
        assertTrue("the original must be unchanged", before.contentEquals(source.readBytes()))
    }

    @Test
    fun collisionsUseNewNamesWithoutOverwritingExistingFilesOrCopyingCsv() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val sourceCsv = File(sourceDir, "capture.csv").apply { writeText("frame,value\n0,1\n") }
        val existing = File(destDir, "capture-recovered.splg").apply { writeText("occupied") }
        val unrelated = File(destDir, "notes.txt").apply { writeText("keep") }
        val destCsv = File(destDir, "capture.csv").apply { writeText("foreign") }

        val first = recover(source)
        assertTrue(first.succeeded)
        assertEquals("capture-recovered_1.splg", first.file?.name)

        val second = recover(source)
        assertTrue(second.succeeded)
        assertEquals("capture-recovered_2.splg", second.file?.name)

        assertEquals("occupied", existing.readText())
        assertEquals("keep", unrelated.readText())
        assertEquals("foreign", destCsv.readText())
        assertEquals("frame,value\n0,1\n", sourceCsv.readText())
        assertFalse(File(destDir, "capture-recovered_1.csv").exists())
        assertFalse(File(destDir, "capture-recovered_2.csv").exists())
        assertEquals(2048L, verifiedCopy(first.file!!).frameCount)
        assertEquals(2048L, verifiedCopy(second.file!!).frameCount)
        assertEquals(2048L, countDecodedFrames(first.file))
        assertEquals(2048L, countDecodedFrames(second.file))
        assertNoTempFiles()
    }

    @Test
    fun staleIdentityIsRejectedBeforeRepairRuns() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val prepared = FileIdentity.of(source)
        assertNotNull(prepared)
        FileOutputStream(source, true).use { it.write(byteArrayOf(0)) }
        val before = source.readBytes()
        var repairCalled = false

        val outcome = recover(source, identity = prepared) { input, output ->
            repairCalled = true
            SplgFormat.repair(input, output)
        }

        assertFalse("repair must not run for a stale identity", repairCalled)
        assertEquals(FileFailureKind.SOURCE_CHANGED, outcome.failure)
        assertNull(outcome.file)
        assertTrue(
            "no temporary file should be created",
            !tempDir.exists() || tempDir.listFiles().isNullOrEmpty(),
        )
        assertNothingPublished()
        assertTrue("the source must be unchanged", before.contentEquals(source.readBytes()))
    }

    @Test
    fun missingSourceIsRejectedBeforeRepairRuns() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val prepared = FileIdentity.of(source)
        source.delete()
        var repairCalled = false

        val outcome = recover(source, identity = prepared) { input, output ->
            repairCalled = true
            SplgFormat.repair(input, output)
        }

        assertFalse("repair must not run for a missing source", repairCalled)
        assertEquals(FileFailureKind.SOURCE_CHANGED, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
    }

    @Test
    fun activeOutputIsRejectedBeforeRepairRuns() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val before = source.readBytes()
        var repairCalled = false

        val outcome = recover(source, active = ActiveOutputs.of(listOf(source))) { input, output ->
            repairCalled = true
            SplgFormat.repair(input, output)
        }

        assertFalse("repair must not run for an active output", repairCalled)
        assertEquals(FileFailureKind.ACTIVE_OUTPUT, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
        assertTrue(
            "no temporary file should be created",
            !tempDir.exists() || tempDir.listFiles().isNullOrEmpty(),
        )
        assertTrue("the source must be unchanged", before.contentEquals(source.readBytes()))
    }

    @Test
    fun sourceChangeDuringRepairPreventsPublicationAndCleansUp() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)

        val outcome = recover(source) { input, output ->
            val result = SplgFormat.repair(input, output)
            FileOutputStream(input, true).use { it.write(byteArrayOf(9)) }
            result
        }

        assertEquals(FileFailureKind.SOURCE_CHANGED, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
        assertNoTempFiles()
    }

    @Test
    fun sourceReplacedByCompleteFileDuringRepairIsRejectedAndCleansUp() {
        val source = writeFile(File(sourceDir, "capture.splg"))
        flipByte(source, payloadOffset(2) + 7)
        val replacement = writeFile(File(dir, "replacement.splg"), frames = 9_000)

        val outcome = recover(source) { input, output ->
            val result = SplgFormat.repair(input, output)
            replacement.copyTo(input, overwrite = true)
            result
        }

        assertEquals(FileFailureKind.SOURCE_CHANGED, outcome.failure)
        assertNull(outcome.file)
        assertNothingPublished()
        assertNoTempFiles()
    }
}
