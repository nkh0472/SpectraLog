package dev.spectralog.app

import android.content.Context
import dev.spectralog.R
import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgReader
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * What the damaged tail of a verified prefix means for the user. A block failure
 * is the only case where audio beyond the verified prefix may exist in the
 * discarded tail; a missing footer is container damage and cannot by itself
 * establish lost audio.
 */
internal enum class RecoveryTailKind {
    BLOCK_FAILURE,
    MISSING_FOOTER,
    FOOTER_MISMATCH,
    TRAILING_BYTES,
}

/** Pure recovered-copy offer derived from one [IntegrityReport]. */
internal data class RecoveryPlan(
    val retainedFrames: Long,
    val retainedBlocks: Long,
    val durationMs: Long,
    val tail: RecoveryTailKind,
    val firstInvalidBlockOffset: Long?,
    val footerTotalFrames: Long?,
) {
    companion object {
        fun of(report: IntegrityReport): RecoveryPlan? {
            if (report.category != IntegrityCategory.VERIFIED_PREFIX) return null
            if (report.validatedBlocks <= 0L || report.validatedFrames <= 0L) return null
            val tail = when {
                report.firstInvalidBlockOffset != null -> RecoveryTailKind.BLOCK_FAILURE
                report.footerStatus == IntegrityFooterStatus.MISSING -> RecoveryTailKind.MISSING_FOOTER
                report.footerStatus == IntegrityFooterStatus.MISMATCH -> RecoveryTailKind.FOOTER_MISMATCH
                report.footerStatus == IntegrityFooterStatus.MATCHING -> RecoveryTailKind.TRAILING_BYTES
                else -> return null
            }
            return RecoveryPlan(
                retainedFrames = report.validatedFrames,
                retainedBlocks = report.validatedBlocks,
                durationMs = report.durationMs,
                tail = tail,
                firstInvalidBlockOffset = report.firstInvalidBlockOffset,
                footerTotalFrames = report.footerTotalFrames,
            )
        }
    }
}

internal sealed interface RecoveryLine {
    data class Retained(val frames: Long, val blocks: Long, val durationMs: Long) : RecoveryLine
    data class DiscardedTail(val firstInvalidBlockOffset: Long) : RecoveryLine
    data object MissingFooterOnly : RecoveryLine
    data class FooterMismatch(val footerTotalFrames: Long, val retainedFrames: Long) : RecoveryLine
    data object TrailingBytes : RecoveryLine
    data object OriginalUntouched : RecoveryLine
}

internal object RecoveryLines {
    fun lines(plan: RecoveryPlan): List<RecoveryLine> {
        val lines = ArrayList<RecoveryLine>(3)
        lines += RecoveryLine.Retained(plan.retainedFrames, plan.retainedBlocks, plan.durationMs)
        when (plan.tail) {
            RecoveryTailKind.BLOCK_FAILURE -> lines += RecoveryLine.DiscardedTail(
                plan.firstInvalidBlockOffset
                    ?: throw IllegalArgumentException("A block failure requires an offset"),
            )
            RecoveryTailKind.MISSING_FOOTER -> lines += RecoveryLine.MissingFooterOnly
            RecoveryTailKind.FOOTER_MISMATCH -> lines += RecoveryLine.FooterMismatch(
                plan.footerTotalFrames ?: 0L,
                plan.retainedFrames,
            )
            RecoveryTailKind.TRAILING_BYTES -> lines += RecoveryLine.TrailingBytes
        }
        lines += RecoveryLine.OriginalUntouched
        return lines
    }
}

internal object RecoveryUi {
    fun text(context: Context, plan: RecoveryPlan): String =
        RecoveryLines.lines(plan).joinToString("\n") { line ->
            when (line) {
                is RecoveryLine.Retained -> context.getString(
                    R.string.files_recovery_retained,
                    line.frames,
                    line.blocks,
                    IntegrityCheck.formatDurationSeconds(line.durationMs),
                )
                is RecoveryLine.DiscardedTail -> context.getString(
                    R.string.files_recovery_tail_corrupt,
                    line.firstInvalidBlockOffset,
                )
                RecoveryLine.MissingFooterOnly ->
                    context.getString(R.string.files_recovery_tail_missing_footer)
                is RecoveryLine.FooterMismatch -> context.getString(
                    R.string.files_recovery_tail_footer_mismatch,
                    line.footerTotalFrames,
                    line.retainedFrames,
                )
                RecoveryLine.TrailingBytes ->
                    context.getString(R.string.files_recovery_tail_trailing_bytes)
                RecoveryLine.OriginalUntouched ->
                    context.getString(R.string.files_recovery_original_untouched)
            }
        }
}

internal sealed interface CopyValidation {
    data class Valid(val frames: Long, val blocks: Long) : CopyValidation
    data class Invalid(val reason: String) : CopyValidation
}

/**
 * Strict validation of an exclusively created recovered copy before publication:
 * [SplgFormat.verify] must accept it, its header, block count and frame count must
 * match the prefix verified from the source, and decoding through [SplgReader] must
 * yield exactly the same number of PCM frames without any reader error.
 */
internal object RecoveryValidation {
    fun validate(
        stage: File,
        expectedFrames: Long,
        expectedBlocks: Long,
        expectedHeader: SplgFormat.Header,
        expectedBytes: Long,
    ): CopyValidation {
        val verified = try {
            SplgFormat.verify(stage)
        } catch (t: Exception) {
            return CopyValidation.Invalid(t.message ?: t.javaClass.simpleName)
        }
        if (!verified.valid) {
            return CopyValidation.Invalid(verified.error ?: "Recovered copy failed strict verification")
        }
        if (verified.header != expectedHeader) {
            return CopyValidation.Invalid("Recovered copy header differs from the verified prefix")
        }
        if (verified.blockCount != expectedBlocks) {
            return CopyValidation.Invalid(
                "Recovered copy has ${verified.blockCount} blocks, expected $expectedBlocks",
            )
        }
        if (verified.frameCount != expectedFrames) {
            return CopyValidation.Invalid(
                "Recovered copy has ${verified.frameCount} frames, expected $expectedFrames",
            )
        }
        if (stage.length() != expectedBytes) {
            return CopyValidation.Invalid(
                "Recovered copy is ${stage.length()} bytes, expected $expectedBytes",
            )
        }
        val decoded = try {
            SplgReader(stage).use { reader ->
                var frames = 0L
                var blocks = 0L
                while (true) {
                    val block = reader.readNext() ?: break
                    frames += block.pcm16.size
                    blocks++
                }
                DecodedCopy(frames, blocks, reader.error)
            }
        } catch (t: Exception) {
            DecodedCopy(0L, 0L, t.message ?: t.javaClass.simpleName)
        }
        decoded.error?.let { return CopyValidation.Invalid("Recovered copy decode failed: $it") }
        if (decoded.blocks != expectedBlocks) {
            return CopyValidation.Invalid(
                "Recovered copy decoded ${decoded.blocks} blocks, expected $expectedBlocks",
            )
        }
        if (decoded.frames != expectedFrames) {
            return CopyValidation.Invalid(
                "Recovered copy decoded ${decoded.frames} frames, expected $expectedFrames",
            )
        }
        return CopyValidation.Valid(verified.frameCount, verified.blockCount)
    }

    private data class DecodedCopy(val frames: Long, val blocks: Long, val error: String?)
}

internal data class RecoveryOutcome(
    val file: File?,
    val failure: FileFailureKind?,
    val retainedFrames: Long,
    val retainedDurationMs: Long,
    val discardedTailBytes: Long,
) {
    val succeeded: Boolean get() = file != null && failure == null
}

/**
 * Creates a validated recovered copy of a damaged SPLG file with a valid header
 * and at least one complete audio block. The source is never modified, no CSV is
 * carried over, and the recovered copy is published under a collision-free new
 * name only after strict verification and decoded-frame validation pass.
 */
internal object RecoveredCopies {
    fun desiredName(source: File): String {
        val stem = source.nameWithoutExtension.ifBlank { "recording" }
        return "$stem-recovered.splg"
    }

    fun recover(
        source: File,
        prepared: FileIdentity?,
        active: ActiveOutputs,
        destinationDir: File,
        tempDir: File,
        repair: (File, File) -> SplgFormat.RepairResult = { input, output ->
            SplgFormat.repair(input, output)
        },
    ): RecoveryOutcome {
        var stage: File? = null
        try {
            requireAllowed(FileActionPolicy.check(source, prepared, active))
            val sourceResult = SplgFormat.verify(source)
            if (sourceResult.readFailure) {
                val detail = sourceResult.error ?: "SPLG file could not be read"
                val kind = if (FileFailures.classify(IOException(detail)) == FileFailureKind.ACCESS_DENIED) {
                    FileFailureKind.ACCESS_DENIED
                } else {
                    FileFailureKind.SOURCE_CHANGED
                }
                throw FileOperationException(kind, detail)
            }
            if (sourceResult.valid) {
                // The file is no longer damaged; do not present a recovered copy of a complete file.
                throw FileOperationException(
                    FileFailureKind.SOURCE_CHANGED,
                    "SPLG file is no longer damaged",
                )
            }
            val header = sourceResult.header
            if (header == null || sourceResult.frameCount <= 0L || sourceResult.blockCount <= 0L) {
                throw FileOperationException(
                    FileFailureKind.DAMAGED_SOURCE,
                    sourceResult.error ?: "No recoverable audio prefix",
                )
            }
            val expectedFrames = sourceResult.frameCount
            val expectedBlocks = sourceResult.blockCount

            if (!tempDir.isDirectory && !tempDir.mkdirs() && !tempDir.isDirectory) {
                throw IOException("Cannot create temporary directory")
            }
            stage = Files.createTempFile(tempDir.toPath(), "splg-recover-", ".tmp").toFile()
            val repairResult = repair(source, stage)
            if (repairResult.sourceWasValid) {
                throw FileOperationException(
                    FileFailureKind.SOURCE_CHANGED,
                    "Source became complete before it could be repaired",
                )
            }
            if (repairResult.frameCount != expectedFrames || repairResult.blockCount != expectedBlocks) {
                throw FileOperationException(
                    FileFailureKind.DAMAGED_SOURCE,
                    "Recovered copy does not match the verified prefix",
                )
            }
            val validation = RecoveryValidation.validate(
                stage = stage,
                expectedFrames = expectedFrames,
                expectedBlocks = expectedBlocks,
                expectedHeader = header,
                expectedBytes = repairResult.outputBytes,
            )
            if (validation is CopyValidation.Invalid) {
                throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, validation.reason)
            }
            requireAllowed(FileActionPolicy.check(source, prepared, active))
            val published = AtomicFiles.publishNew(stage, destinationDir, desiredName(source))
            stage = null
            return RecoveryOutcome(
                file = published,
                failure = null,
                retainedFrames = expectedFrames,
                retainedDurationMs = sourceResult.durationMs,
                discardedTailBytes = repairResult.droppedTailBytes,
            )
        } catch (t: Exception) {
            val kind = if (t is FileOperationException) t.kind else FileFailures.classify(t)
            return RecoveryOutcome(
                file = null,
                failure = kind,
                retainedFrames = 0L,
                retainedDurationMs = 0L,
                discardedTailBytes = 0L,
            )
        } finally {
            stage?.let { leftover ->
                if (leftover.exists() && !leftover.delete()) leftover.deleteOnExit()
            }
        }
    }

    private fun requireAllowed(block: FileActionBlock) {
        when (block) {
            FileActionBlock.ALLOWED -> Unit
            FileActionBlock.ACTIVE_OUTPUT ->
                throw FileOperationException(FileFailureKind.ACTIVE_OUTPUT, "Source is still being written")
            FileActionBlock.MISSING, FileActionBlock.STALE ->
                throw FileOperationException(FileFailureKind.SOURCE_CHANGED, "Source file changed or disappeared")
        }
    }
}
