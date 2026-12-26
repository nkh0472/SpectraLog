package dev.spectralog.app

import android.content.Context
import dev.spectralog.R
import dev.spectralog.core.format.SplgFormat
import java.io.File
import java.util.Locale

/** User-visible outcome categories of one on-demand SPLG integrity check. */
internal enum class IntegrityCategory {
    /** Every audio block and the footer were verified. */
    COMPLETE,

    /** The header is valid and some audio blocks passed, but the file is damaged or incomplete. */
    VERIFIED_PREFIX,

    /** No audio frame passed validation (empty container, damaged header or no valid block). */
    NO_USABLE_AUDIO,

    /** The file could not be read at all (missing, access lost or I/O error). */
    READ_FAILURE,
}

/** State of the END1 footer relative to the verified prefix. */
internal enum class IntegrityFooterStatus {
    /** Footer is present and its totalFrames equals the validated frame count. */
    MATCHING,

    /** Footer is present but its totalFrames disagrees with the validated frame count. */
    MISMATCH,

    /** No complete END1 footer was found at the end of the file. */
    MISSING,

    /** No footer verdict is possible (header unreadable or the file could not be read). */
    UNKNOWN,
}

/**
 * Snapshot of one strict SPLG verification. It only describes the sequential
 * scan result; the original file is never modified.
 */
internal data class IntegrityReport(
    val category: IntegrityCategory,
    val validatedFrames: Long,
    val validatedBlocks: Long,
    val durationMs: Long,
    val footerStatus: IntegrityFooterStatus,
    val footerTotalFrames: Long?,
    val firstInvalidBlockOffset: Long?,
    val truncationOffset: Long?,
    val detail: String?,
) {
    companion object {
        fun from(result: SplgFormat.VerifyResult): IntegrityReport {
            val category = when {
                result.readFailure -> IntegrityCategory.READ_FAILURE
                result.valid && result.frameCount > 0L -> IntegrityCategory.COMPLETE
                result.frameCount > 0L -> IntegrityCategory.VERIFIED_PREFIX
                else -> IntegrityCategory.NO_USABLE_AUDIO
            }
            val footer = when {
                result.readFailure || result.header == null -> IntegrityFooterStatus.UNKNOWN
                !result.endMarkerPresent -> IntegrityFooterStatus.MISSING
                result.endMarkerTotalFrames == null -> IntegrityFooterStatus.UNKNOWN
                result.endMarkerTotalFrames == result.frameCount -> IntegrityFooterStatus.MATCHING
                else -> IntegrityFooterStatus.MISMATCH
            }
            return IntegrityReport(
                category = category,
                validatedFrames = result.frameCount,
                validatedBlocks = result.blockCount,
                durationMs = result.durationMs,
                footerStatus = footer,
                footerTotalFrames = result.endMarkerTotalFrames,
                firstInvalidBlockOffset = result.firstInvalidBlockOffset,
                truncationOffset = result.truncationOffset,
                detail = result.error,
            )
        }

        fun readFailure(detail: String?): IntegrityReport = IntegrityReport(
            category = IntegrityCategory.READ_FAILURE,
            validatedFrames = 0L,
            validatedBlocks = 0L,
            durationMs = 0L,
            footerStatus = IntegrityFooterStatus.UNKNOWN,
            footerTotalFrames = null,
            firstInvalidBlockOffset = null,
            truncationOffset = null,
            detail = detail,
        )
    }
}

/** Pure decision and scan helpers for the Files integrity-check action. */
internal object IntegrityCheck {
    /**
     * Applies the existing active-file/stale-row policy before starting a scan.
     * This is the same recheck used by delete and export actions.
     */
    fun eligibility(
        file: File,
        prepared: FileIdentity?,
        active: ActiveOutputs,
    ): FileActionBlock = FileActionPolicy.check(file, prepared, active)

    /**
     * Runs one sequential strict scan through [SplgFormat.verify]. Callers run
     * this on a background thread; no listing or startup path calls it.
     */
    fun check(file: File): IntegrityReport {
        val result = try {
            SplgFormat.verify(file)
        } catch (t: Exception) {
            return IntegrityReport.readFailure(t.message ?: t.javaClass.simpleName)
        }
        return IntegrityReport.from(result)
    }

    /**
     * Formats milliseconds as seconds with three decimal places using the
     * active locale's decimal separator. The unit is supplied by the string
     * resource so translations can use their own notation.
     */
    fun formatDurationSeconds(durationMs: Long, locale: Locale = Locale.getDefault()): String {
        require(durationMs >= 0L) { "durationMs must be non-negative" }
        return String.format(locale, "%.3f", durationMs / 1000.0)
    }
}

/** Platform-free report lines; resource-backed rendering lives in [IntegrityReportUi]. */
internal sealed interface IntegrityLine {
    data object Complete : IntegrityLine
    data object VerifiedPrefix : IntegrityLine
    data object NoUsableAudio : IntegrityLine
    data object ReadFailure : IntegrityLine
    data class Frames(val frames: Long) : IntegrityLine
    data class Duration(val durationMs: Long) : IntegrityLine
    data class Footer(
        val status: IntegrityFooterStatus,
        val footerTotalFrames: Long?,
        val validatedFrames: Long,
    ) : IntegrityLine
    data class InvalidBlockOffset(val offset: Long) : IntegrityLine
    data class TruncationOffset(val offset: Long) : IntegrityLine
    data class Detail(val message: String) : IntegrityLine
}

internal object IntegrityReportLines {
    fun lines(report: IntegrityReport): List<IntegrityLine> {
        val lines = ArrayList<IntegrityLine>(8)
        lines += when (report.category) {
            IntegrityCategory.COMPLETE -> IntegrityLine.Complete
            IntegrityCategory.VERIFIED_PREFIX -> IntegrityLine.VerifiedPrefix
            IntegrityCategory.NO_USABLE_AUDIO -> IntegrityLine.NoUsableAudio
            IntegrityCategory.READ_FAILURE -> IntegrityLine.ReadFailure
        }
        lines += IntegrityLine.Frames(report.validatedFrames)
        lines += IntegrityLine.Duration(report.durationMs)
        lines += IntegrityLine.Footer(
            status = report.footerStatus,
            footerTotalFrames = report.footerTotalFrames,
            validatedFrames = report.validatedFrames,
        )
        report.firstInvalidBlockOffset?.let { lines += IntegrityLine.InvalidBlockOffset(it) }
        report.truncationOffset?.let { lines += IntegrityLine.TruncationOffset(it) }
        if (!report.detail.isNullOrBlank()) lines += IntegrityLine.Detail(report.detail)
        return lines
    }
}

/** Resource-backed rendering for [IntegrityReport]. */
internal object IntegrityReportUi {
    fun text(context: Context, report: IntegrityReport): String =
        IntegrityReportLines.lines(report).joinToString("\n") { line ->
            when (line) {
                IntegrityLine.Complete -> context.getString(R.string.files_integrity_complete)
                IntegrityLine.VerifiedPrefix -> context.getString(R.string.files_integrity_verified_prefix)
                IntegrityLine.NoUsableAudio -> context.getString(R.string.files_integrity_no_audio)
                IntegrityLine.ReadFailure -> context.getString(R.string.files_integrity_read_failure)
                is IntegrityLine.Frames -> context.getString(R.string.files_integrity_frames, line.frames)
                is IntegrityLine.Duration -> context.getString(
                    R.string.files_integrity_duration,
                    IntegrityCheck.formatDurationSeconds(line.durationMs),
                )
                is IntegrityLine.Footer -> when (line.status) {
                    IntegrityFooterStatus.MATCHING -> context.getString(
                        R.string.files_integrity_footer_matching,
                        line.footerTotalFrames ?: line.validatedFrames,
                    )
                    IntegrityFooterStatus.MISMATCH -> context.getString(
                        R.string.files_integrity_footer_mismatch,
                        line.footerTotalFrames ?: 0L,
                        line.validatedFrames,
                    )
                    IntegrityFooterStatus.MISSING -> context.getString(R.string.files_integrity_footer_missing)
                    IntegrityFooterStatus.UNKNOWN -> context.getString(R.string.files_integrity_footer_unknown)
                }
                is IntegrityLine.InvalidBlockOffset -> context.getString(
                    R.string.files_integrity_invalid_block_offset,
                    line.offset,
                )
                is IntegrityLine.TruncationOffset -> context.getString(
                    R.string.files_integrity_truncation_offset,
                    line.offset,
                )
                is IntegrityLine.Detail -> context.getString(R.string.files_integrity_error, line.message)
            }
        }
}
