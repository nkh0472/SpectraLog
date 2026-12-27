package dev.spectralog.app

import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * Realtime equivalents of the offline [dev.spectralog.core.format.ExtendedStatsCsv]
 * level columns, fed at the existing 200 ms footer cadence (never per frame).
 *
 * - Leq integrates the RMS power over time (10 * log10(mean square), floored at
 *   -160 dBFS), matching the CSV `leq_dbfs` definition.
 * - crest is the highest observed peak level minus the realtime Leq, matching
 *   the CSV `crest_db` definition (Peak − RMS).
 * - L10/L50/L90 are percentiles over one sample per completed 1000 ms window,
 *   mirroring the CSV's non-overlapping 1 s RMS windows. Empty data -> null
 *   (rendered as an em dash), exactly like the CSV's empty fields.
 */
internal data class AdvancedStatsSnapshot(
    val leqDbfs: Float?,
    val crestDb: Float?,
    val l10Dbfs: Float?,
    val l50Dbfs: Float?,
    val l90Dbfs: Float?,
    val completedWindows: Int,
    val maxPeakDbfs: Float?,
)

internal class RealtimeAdvancedStats {
    private val windowLevels = ArrayList<Float>()
    private var windowEnergy = 0.0
    private var windowMs = 0L
    private var totalEnergy = 0.0
    private var totalMs = 0L
    private var maxPeakDbfs: Float? = null

    fun reset() {
        windowLevels.clear()
        windowEnergy = 0.0
        windowMs = 0L
        totalEnergy = 0.0
        totalMs = 0L
        maxPeakDbfs = null
    }

    /**
     * Integrates one measurement covering [elapsedMs] since the previous sample.
     * Non-finite levels are ignored; a zero/negative elapsed time adds nothing.
     */
    fun add(rmsDb: Float, peakDbfs: Float, elapsedMs: Long): AdvancedStatsSnapshot {
        if (rmsDb.isFinite() && elapsedMs > 0L) {
            val power = powerFromDb(rmsDb)
            val weighted = power * elapsedMs
            windowEnergy += weighted
            windowMs += elapsedMs
            totalEnergy += weighted
            totalMs += elapsedMs
            if (windowMs >= SAMPLE_WINDOW_MS) {
                windowLevels.add(dbFromPower(windowEnergy / windowMs))
                windowEnergy = 0.0
                windowMs = 0L
            }
            // Only a sample that actually contributed time may contribute its peak.
            if (peakDbfs.isFinite()) {
                val peak = peakDbfs.coerceAtLeast(FLOOR_DB)
                val current = maxPeakDbfs
                maxPeakDbfs = if (current == null) peak else maxOf(current, peak)
            }
        }
        return snapshot()
    }

    fun snapshot(): AdvancedStatsSnapshot {
        val leq = if (totalMs > 0L) dbFromPower(totalEnergy / totalMs) else null
        val peak = maxPeakDbfs
        val crest = if (leq != null && peak != null) (peak - leq).coerceAtLeast(0f) else null
        // Sorting a small list only when the footer snapshot is built keeps the
        // work at the 200 ms cadence; the window count is bounded by runtime.
        val sorted = windowLevels.sorted()
        return AdvancedStatsSnapshot(
            leqDbfs = leq,
            crestDb = crest,
            l10Dbfs = percentile(sorted, 10),
            l50Dbfs = percentile(sorted, 50),
            l90Dbfs = percentile(sorted, 90),
            completedWindows = sorted.size,
            maxPeakDbfs = peak,
        )
    }

    companion object {
        const val FLOOR_DB = -160f
        const val SAMPLE_WINDOW_MS = 1000L

        fun powerFromDb(db: Float): Double = 10.0.pow(db.coerceAtLeast(FLOOR_DB) / 10.0)

        fun dbFromPower(power: Double): Float {
            val safe = if (power.isFinite() && power > 0.0) power else 10.0.pow(FLOOR_DB / 10.0)
            return (10.0 * log10(safe)).toFloat().coerceAtLeast(FLOOR_DB)
        }

        /**
         * CSV-compatible percentile: sorted ascending, index
         * `floor((n - 1) * (1 - p / 100))`, no interpolation. Null for empty data.
         */
        fun percentile(sortedAscending: List<Float>, percentile: Int): Float? {
            if (sortedAscending.isEmpty()) return null
            val clamped = percentile.coerceIn(0, 100)
            val index = floor((sortedAscending.size - 1) * (1.0 - clamped / 100.0)).toInt()
            return sortedAscending[index.coerceIn(0, sortedAscending.lastIndex)]
        }
    }
}

/** Locale-independent text for the realtime advanced statistics rows. */
internal object AdvancedStatsText {
    fun level(value: Float?): String =
        if (value == null || !value.isFinite()) "—" else String.format(Locale.US, "%.1f dBFS", value)

    fun crest(value: Float?): String =
        if (value == null || !value.isFinite()) "—" else String.format(Locale.US, "%.1f dB", value)

    fun percentiles(snapshot: AdvancedStatsSnapshot): String =
        "${level(snapshot.l10Dbfs)} / ${level(snapshot.l50Dbfs)} / ${level(snapshot.l90Dbfs)}"
}
