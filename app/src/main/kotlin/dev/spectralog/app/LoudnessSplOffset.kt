package dev.spectralog.app

/**
 * Display-only SPL calibration offset for the simplified loudness meter.
 *
 * A non-null offset means dBFS-referenced levels (RMS, true peak, weighted Leq
 * and percentiles) are shown as approximate dB SPL by adding the offset.
 * Loudness values (LUFS/LU), LRA and level differences such as the crest factor
 * never pass through [shift]. Nothing here touches [LoudnessSession], recordings
 * or exported files.
 */
object LoudnessSplOffset {

    const val MIN_DB = -200f
    const val MAX_DB = 200f

    /**
     * Offset to apply for display, or null when the meter should keep raw
     * dBFS/dBTP units. A non-finite stored offset is treated as zero so the
     * SPL unit is still shown instead of blanking every reading.
     */
    fun displayOffset(enabled: Boolean, splOffsetDb: Float): Float? {
        if (!enabled) return null
        if (!splOffsetDb.isFinite()) return 0f
        return splOffsetDb.coerceIn(MIN_DB, MAX_DB)
    }

    /** Shifts a dBFS-referenced level by [offsetDb]; null/non-finite values stay unchanged. */
    fun shift(levelDb: Float, offsetDb: Float?): Float =
        if (offsetDb != null && offsetDb.isFinite() && levelDb.isFinite()) levelDb + offsetDb else levelDb
}
