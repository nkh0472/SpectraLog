package dev.spectralog.app

import android.content.Context
import android.os.Environment
import android.os.StatFs
import dev.spectralog.R
import dev.spectralog.core.format.SplgFormat
import java.io.File
import java.util.Locale

/**
 * Platform-free arithmetic and formatting for the storage reference shown in
 * recording settings. Reference sizes and free space use decimal megabytes
 * (1 MB = 1,000,000 bytes); the segment size limit uses MiB (1 MiB =
 * 1,048,576 bytes), matching the limits AnalysisSession gives SegmentRotation.
 */
object StorageEstimate {
    const val BYTES_PER_FRAME = 2L
    const val DECIMAL_MEGABYTE = 1_000_000L
    const val MEBIBYTE = 1024L * 1024L
    const val WRITER_BLOCK_FRAMES = 4096
    const val END_MARKER_BYTES = 12L

    /**
     * A size-limited segment can exceed its limit by up to one flushed PCM16
     * block plus the footer. SplgWriter checks the limit only between hops and
     * holds pending frames until flush/close; Deflate never writes a larger
     * block than raw PCM16.
     */
    const val SIZE_LIMIT_OVERSHOOT_BYTES: Long =
        SplgFormat.BLOCK_HEADER_SIZE + WRITER_BLOCK_FRAMES * BYTES_PER_FRAME + END_MARKER_BYTES

    const val TEN_MINUTES_SECONDS = 600L
    const val HOUR_SECONDS = 3600L

    data class Reference(val tenMinutesBytes: Long, val hourBytes: Long)

    fun referenceBytes(sampleRate: Int, durationSeconds: Long): Long {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(durationSeconds >= 0L) { "durationSeconds must be non-negative" }
        return sampleRate.toLong() * BYTES_PER_FRAME * durationSeconds
    }

    fun references(sampleRate: Int): Reference = Reference(
        tenMinutesBytes = referenceBytes(sampleRate, TEN_MINUTES_SECONDS),
        hourBytes = referenceBytes(sampleRate, HOUR_SECONDS),
    )

    fun formatDecimalMegabytes(bytes: Long, locale: Locale = Locale.getDefault()): String {
        require(bytes >= 0L) { "bytes must be non-negative" }
        return String.format(locale, "%.1f", bytes.toDouble() / DECIMAL_MEGABYTE.toDouble())
    }

    /** Segment size limit in bytes; 0 disables the size limit. */
    fun segmentLimitBytes(limitMiB: Int): Long {
        require(limitMiB >= 0) { "limitMiB must be non-negative" }
        return limitMiB.toLong() * MEBIBYTE
    }

    /** Bytes a size-limited segment may exceed the limit by; 0 when disabled. */
    fun sizeLimitOvershootBytes(limitMiB: Int): Long =
        if (limitMiB > 0) SIZE_LIMIT_OVERSHOOT_BYTES else 0L

    /**
     * Decides which reference lines apply. The caller supplies a null
     * [StorageSnapshot] or null [StorageSnapshot.freeBytes] when the destination
     * volume cannot be read, which yields an explicit unavailable line rather
     * than a guessed capacity.
     */
    fun lines(
        config: AnalysisConfig,
        plan: CaptureOutputPlan,
        storage: StorageSnapshot?,
    ): List<StorageEstimateLine> {
        val lines = ArrayList<StorageEstimateLine>()
        if (!plan.saveSplg) {
            lines += if (plan.saveCsv) StorageEstimateLine.CsvOnly else StorageEstimateLine.NoOutputs
        } else {
            val ref = references(config.sampleRate)
            lines += StorageEstimateLine.Reference(ref.tenMinutesBytes, ref.hourBytes)
            if (plan.triggered) lines += StorageEstimateLine.TriggeredNote
            if (config.codec == SplgFormat.Codec.PCM16_DEFLATE) {
                lines += StorageEstimateLine.DeflateNote
            }
            if (!plan.triggered) {
                when {
                    !plan.segmentLimitsEnabled -> lines += StorageEstimateLine.RetentionInactive
                    plan.keepSegments > 0 ->
                        lines += StorageEstimateLine.RetentionKeep(plan.keepSegments)
                    else -> lines += StorageEstimateLine.RetentionAll
                }
                if (config.segmentMaxMegabytes > 0) {
                    lines += StorageEstimateLine.SizeLimit(
                        limitMiB = config.segmentMaxMegabytes,
                        overshootBytes = sizeLimitOvershootBytes(config.segmentMaxMegabytes),
                    )
                }
            }
        }
        val freeBytes = storage?.freeBytes?.takeIf { it >= 0L }
        if (freeBytes == null) {
            lines += StorageEstimateLine.FreeSpaceUnavailable
        } else if (storage.volume == StorageVolume.INTERNAL_FALLBACK) {
            lines += StorageEstimateLine.FreeSpaceFallback(freeBytes)
        } else {
            lines += StorageEstimateLine.FreeSpace(freeBytes)
        }
        lines += StorageEstimateLine.FreeSpaceNote
        return lines
    }
}

enum class StorageVolume { EXTERNAL, INTERNAL_FALLBACK }

data class StorageSnapshot(val volume: StorageVolume, val freeBytes: Long?)

sealed interface StorageEstimateLine {
    data class Reference(val tenMinutesBytes: Long, val hourBytes: Long) : StorageEstimateLine
    data object DeflateNote : StorageEstimateLine
    data object TriggeredNote : StorageEstimateLine
    data object CsvOnly : StorageEstimateLine
    data object NoOutputs : StorageEstimateLine
    data class RetentionKeep(val segments: Int) : StorageEstimateLine
    data object RetentionAll : StorageEstimateLine
    data object RetentionInactive : StorageEstimateLine
    data class SizeLimit(val limitMiB: Int, val overshootBytes: Long) : StorageEstimateLine
    data class FreeSpace(val bytes: Long) : StorageEstimateLine
    data class FreeSpaceFallback(val bytes: Long) : StorageEstimateLine
    data object FreeSpaceUnavailable : StorageEstimateLine
    data object FreeSpaceNote : StorageEstimateLine
}

/** Resource-backed rendering for [StorageEstimate]; kept separate from the calculations above. */
object StorageEstimateUi {
    fun text(
        context: Context,
        config: AnalysisConfig,
        plan: CaptureOutputPlan,
        storage: StorageSnapshot?,
    ): String = StorageEstimate.lines(config, plan, storage).joinToString("\n") { line ->
        when (line) {
            is StorageEstimateLine.Reference -> context.getString(
                R.string.storage_reference,
                StorageEstimate.formatDecimalMegabytes(line.tenMinutesBytes),
                StorageEstimate.formatDecimalMegabytes(line.hourBytes),
            )
            StorageEstimateLine.DeflateNote -> context.getString(R.string.storage_reference_deflate)
            StorageEstimateLine.TriggeredNote -> context.getString(R.string.storage_triggered_unknown)
            StorageEstimateLine.CsvOnly -> context.getString(R.string.storage_reference_csv_only)
            StorageEstimateLine.NoOutputs -> context.getString(R.string.storage_reference_none)
            is StorageEstimateLine.RetentionKeep -> context.getString(
                R.string.storage_retention_keep,
                line.segments,
            )
            StorageEstimateLine.RetentionAll -> context.getString(R.string.storage_retention_all)
            StorageEstimateLine.RetentionInactive -> context.getString(R.string.storage_retention_inactive)
            is StorageEstimateLine.SizeLimit -> context.getString(
                R.string.storage_size_limit,
                line.limitMiB,
                line.overshootBytes,
            )
            is StorageEstimateLine.FreeSpace -> context.getString(
                R.string.storage_free_space,
                StorageEstimate.formatDecimalMegabytes(line.bytes),
            )
            is StorageEstimateLine.FreeSpaceFallback -> context.getString(
                R.string.storage_free_space_fallback,
                StorageEstimate.formatDecimalMegabytes(line.bytes),
            )
            StorageEstimateLine.FreeSpaceUnavailable ->
                context.getString(R.string.storage_free_space_unavailable)
            StorageEstimateLine.FreeSpaceNote -> context.getString(R.string.storage_free_space_note)
        }
    }
}

/**
 * Reads the volume that capture writes will actually use. This mirrors
 * AppPrefs.capturesDir: the external app files directory when available,
 * otherwise internal app files. A missing external volume is reported as an
 * internal fallback, and any failed query yields a null free-space value so
 * the UI shows "unavailable" instead of guessing.
 */
object DestinationStorage {
    fun snapshot(context: Context): StorageSnapshot {
        val external = runCatching {
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        }.getOrNull()
        val base = external ?: context.filesDir
        val volume = if (external != null) StorageVolume.EXTERNAL else StorageVolume.INTERNAL_FALLBACK
        val freeBytes = runCatching {
            val dir = File(base, "captures")
            if (!dir.isDirectory && !dir.mkdirs()) return@runCatching null
            StatFs(dir.absolutePath).availableBytes
        }.getOrNull()?.takeIf { it >= 0L }
        return StorageSnapshot(volume, freeBytes)
    }
}
