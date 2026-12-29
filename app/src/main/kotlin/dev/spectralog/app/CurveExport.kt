package dev.spectralog.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Snapshot of the two curves shown in the spectrum: the current trace (yellow)
 * and the max-hold trace (red), aligned column by column.
 */
internal data class DisplayedCurves(
    val frequenciesHz: FloatArray,
    val currentDb: FloatArray,
    val maxHoldDb: FloatArray,
    val maxHoldEnabled: Boolean,
    val smoothCurve: Boolean,
    val frameTimestampMs: Long,
)

/** Formats the displayed spectrum curves as a CSV document with readable timestamps. */
internal object CurveExport {
    private const val TIMESTAMP_PATTERN = "yyyy-MM-dd HH:mm:ss"
    private const val FILE_TIMESTAMP_PATTERN = "yyyyMMdd-HHmmss"

    /** Human-readable local timestamp, e.g. `2026-12-29 20:30:00`. */
    fun timestamp(epochMs: Long): String =
        SimpleDateFormat(TIMESTAMP_PATTERN, Locale.US).format(Date(epochMs))

    /** Suggested file name carrying the export timestamp. */
    fun fileName(epochMs: Long): String =
        "spectralog-curves-" +
            SimpleDateFormat(FILE_TIMESTAMP_PATTERN, Locale.US).format(Date(epochMs)) +
            ".csv"

    /**
     * Builds a CSV with a metadata header (readable export/frame timestamps) and
     * one row per spectrum column: frequency, current trace, max hold.
     */
    fun csv(curves: DisplayedCurves, exportedAtMs: Long, newline: String = "\n"): String {
        val columns = minOf(
            curves.frequenciesHz.size,
            curves.currentDb.size,
            curves.maxHoldDb.size,
        )
        val text = StringBuilder(128 + columns * 32)
        text.append("# SpectraLog spectrum curves").append(newline)
        text.append("# exported_at: ").append(timestamp(exportedAtMs)).append(newline)
        if (curves.frameTimestampMs > 0L) {
            text.append("# frame_time: ").append(timestamp(curves.frameTimestampMs)).append(newline)
        }
        text.append("# current_curve: ")
            .append(if (curves.smoothCurve) "smoothed trace" else "trace")
            .append(newline)
        text.append("# max_hold_curve: ")
            .append(if (curves.maxHoldEnabled) "enabled" else "disabled")
            .append(newline)
        text.append("frequency_hz,current_db,max_hold_db").append(newline)
        for (i in 0 until columns) {
            text.append(formatFrequency(curves.frequenciesHz[i])).append(',')
            text.append(formatDb(curves.currentDb[i])).append(',')
            text.append(formatDb(curves.maxHoldDb[i]))
            text.append(newline)
        }
        return text.toString()
    }

    private fun formatFrequency(value: Float): String =
        if (value.isFinite()) String.format(Locale.US, "%.2f", value) else ""

    private fun formatDb(value: Float): String =
        if (value.isFinite()) String.format(Locale.US, "%.2f", value) else ""
}
