package dev.spectralog.app

import java.util.Locale

/** Pure formatting of loudness values for the simplified loudness meter screen. */
object LoudnessReadout {

    const val PLACEHOLDER = "—"
    const val SPL_UNIT = "dB SPL"

    fun lufs(value: Float): String =
        if (value.isFinite()) String.format(Locale.US, "%.1f LUFS", value) else PLACEHOLDER

    /**
     * True-peak readout. A non-null [splOffsetDb] shifts the dBFS-referenced
     * level and labels it as approximate dB SPL instead of raw dBTP.
     */
    fun dbtp(value: Float, splOffsetDb: Float? = null): String = when {
        !value.isFinite() -> PLACEHOLDER
        splOffsetDb == null -> String.format(Locale.US, "%.2f dBTP", value)
        else -> String.format(
            Locale.US,
            "%.2f $SPL_UNIT",
            LoudnessSplOffset.shift(value, splOffsetDb),
        )
    }

    /** RMS-style level: dBFS by default, approximate dB SPL with a non-null [splOffsetDb]. */
    fun dbfs(value: Float, splOffsetDb: Float? = null): String = when {
        !value.isFinite() -> PLACEHOLDER
        splOffsetDb == null -> String.format(Locale.US, "%.1f dBFS", value)
        else -> String.format(
            Locale.US,
            "%.1f $SPL_UNIT",
            LoudnessSplOffset.shift(value, splOffsetDb),
        )
    }

    /** Weighted Leq level: dBFS by default, approximate dB SPL with a non-null [splOffsetDb]. */
    fun weightedLeq(value: Float?, splOffsetDb: Float?): String = when {
        value == null || !value.isFinite() -> PLACEHOLDER
        splOffsetDb == null -> String.format(Locale.US, "%.1f dBFS", value)
        else -> String.format(
            Locale.US,
            "%.1f $SPL_UNIT",
            LoudnessSplOffset.shift(value, splOffsetDb),
        )
    }

    /**
     * Weighted L10 / L50 / L90 trio. The levels shift like other dBFS quantities;
     * the unit is appended once (dBFS when the offset is off, dB SPL when on).
     */
    fun weightedPercentiles(
        l10: Float?,
        l50: Float?,
        l90: Float?,
        splOffsetDb: Float?,
    ): String {
        val parts = listOf(l10, l50, l90).map { value ->
            if (value == null || !value.isFinite()) {
                PLACEHOLDER
            } else {
                String.format(
                    Locale.US,
                    "%.1f",
                    LoudnessSplOffset.shift(value, splOffsetDb ?: 0f),
                )
            }
        }
        val body = parts.joinToString(" / ")
        return when {
            parts.all { it == PLACEHOLDER } -> body
            splOffsetDb != null -> "$body $SPL_UNIT"
            else -> "$body dBFS"
        }
    }

    /** Unitless "%.1f" used for difference-like values such as crest factor and LRA. */
    fun dbOrPlaceholder(value: Float?): String =
        if (value != null && value.isFinite()) String.format(Locale.US, "%.1f", value) else PLACEHOLDER

    /**
     * Weighted crest / LRA cell. Crest is a dB difference and LRA an LU
     * difference, so neither is shifted by the SPL offset.
     */
    fun weightedCrest(crestDb: Float?, lraLikeDb: Float?): String =
        "%s dB / %s dB".format(
            Locale.US,
            dbOrPlaceholder(crestDb),
            dbOrPlaceholder(lraLikeDb),
        )
}
