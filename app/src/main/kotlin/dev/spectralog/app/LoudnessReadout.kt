package dev.spectralog.app

import java.util.Locale

/** Pure formatting of loudness values for the simplified loudness meter screen. */
object LoudnessReadout {

    const val PLACEHOLDER = "—"

    fun lufs(value: Float): String =
        if (value.isFinite()) String.format(Locale.US, "%.1f LUFS", value) else PLACEHOLDER

    fun dbtp(value: Float): String =
        if (value.isFinite()) String.format(Locale.US, "%.2f dBTP", value) else PLACEHOLDER

    fun dbfs(value: Float): String =
        if (value.isFinite()) String.format(Locale.US, "%.1f dBFS", value) else PLACEHOLDER

    fun dbOrPlaceholder(value: Float?): String =
        if (value != null && value.isFinite()) String.format(Locale.US, "%.1f", value) else PLACEHOLDER
}
