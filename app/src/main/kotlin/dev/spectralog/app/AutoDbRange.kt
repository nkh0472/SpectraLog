package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame

internal data class DbRange(val topDb: Float, val bottomDb: Float)

/**
 * Fits the visible dB range to the extrema observed inside the visible
 * frequency window. Bins whose centre is outside the window (including the
 * DC/0 Hz bin, which an FFT frame floors) are ignored.
 *
 * Statistics start after a short warm-up so a transient at stream start does
 * not permanently widen the range. The running peak and floor inside the
 * current X window are retained until the frequency window changes, which
 * avoids per-frame jumping while keeping slow level changes visible.
 *
 * The fitted bottom never drops below [DEFAULT_BOTTOM_DB] (-120 dB), so
 * floor-clamped FFT bins (around -140 dB) cannot pull the display down to
 * an unreadable range.
 */
internal class AutoDbRange(
    private val minSpanDb: Float = 45f,
    private val maxSpanDb: Float = 120f,
    private val marginDb: Float = 6f,
    private val warmupMs: Long = 1000L,
) {
    var range: DbRange = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
        private set

    private var startedAtMs = 0L
    private var started = false
    private var hasSamples = false
    private var observedPeak = Float.NEGATIVE_INFINITY
    private var observedFloor = Float.POSITIVE_INFINITY

    /** Resets the range and starts a new warm-up period at [nowMs]. */
    fun reset(nowMs: Long = 0L) {
        started = true
        startedAtMs = nowMs
        hasSamples = false
        observedPeak = Float.NEGATIVE_INFINITY
        observedFloor = Float.POSITIVE_INFINITY
        range = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
    }

    /** Clears accumulated extrema without restarting the initial warm-up. */
    fun resetStats() {
        hasSamples = false
        observedPeak = Float.NEGATIVE_INFINITY
        observedFloor = Float.POSITIVE_INFINITY
    }

    /**
     * Adds the finite bins in [minHz, maxHz] to the running extrema and returns
     * the fitted range. Before the warm-up completes, or when the visible window
     * contains no finite bins, the current range is left unchanged.
     */
    fun update(frame: SpectrumFrame, minHz: Float, maxHz: Float, nowMs: Long): DbRange {
        if (!started) {
            started = true
            startedAtMs = nowMs
        }
        if (nowMs - startedAtMs < warmupMs) return range
        val bins = frame.binsForRange(minHz, maxHz) ?: return range
        for (index in bins) {
            val frequency = frame.frequencyOfBin(index)
            if (frequency <= 0f || frequency < minHz || frequency > maxHz) continue
            val value = frame.binsDb[index]
            if (!value.isFinite()) continue
            if (value > observedPeak) observedPeak = value
            if (value < observedFloor) observedFloor = value
            hasSamples = true
        }
        if (!hasSamples) return range

        val peak = observedPeak
        val floor = observedFloor
        val span = (peak - floor + marginDb * 2f).coerceIn(minSpanDb, maxSpanDb)
        var top = (peak + marginDb).coerceAtMost(0f)
        var bottom = (top - span).coerceAtLeast(DEFAULT_BOTTOM_DB)
        if (top - bottom < minSpanDb) {
            top = (bottom + minSpanDb).coerceAtMost(0f)
        }
        if (top - bottom > maxSpanDb) {
            bottom = top - maxSpanDb
        }
        range = DbRange(top, bottom)
        return range
    }

    companion object {
        const val DEFAULT_TOP_DB = 0f
        const val DEFAULT_BOTTOM_DB = -120f
    }
}
