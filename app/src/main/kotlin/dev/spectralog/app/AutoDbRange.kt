package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame

internal data class DbRange(val topDb: Float, val bottomDb: Float)

/**
 * Fits the visible dB range to robust level statistics of the visible
 * frequency window. Only bins whose centre lies in [minHz, maxHz] take part;
 * the DC/0 Hz bin and non-finite bins are ignored as before.
 *
 * Strategy:
 *  - The analysers clamp amplitudes at their measurement floor (-140 dBFS by
 *    default). Bins at or below [FLOOR_CLAMP_DB] are treated as floor-clamped
 *    and excluded from the noise-floor/peak estimate, so an all-silent corner
 *    of the spectrum cannot drag the display back down to -120 dB.
 *  - Each frame's noise floor is the 20th percentile of the remaining finite
 *    bins (the same quiet-bin convention as the robust statistics in core),
 *    which follows the noise band rather than a single deep bin. The frame
 *    peak is the largest remaining bin.
 *  - The frame estimates are aggregated over the last [historySize] frames
 *    with a median. A single transient frame or single-frame spike therefore
 *    does not move the display, while a sustained level change takes over
 *    after a majority of the window.
 *  - The displayed range places [marginDb] of headroom above the peak and
 *    below the noise floor. If that is narrower than [minSpanDb], the extra
 *    span is added around the data (centred when there is room), so a steady
 *    signal does not sit against one edge of the plot. [maxSpanDb] and the
 *    -120 dBFS bottom cap still bound the result.
 *  - Once a stable fit has been reached, the upper bound is held at its
 *    historical maximum for the current statistics window, so the top of the
 *    display does not fall back or jitter when peaks fluctuate. The water
 *    mark starts as null (never seeded from the 0 dBFS default), so the first
 *    fit is free to settle below 0 dB. It is cleared together with the
 *    history by [reset], [resetStats] and [resetStatsKeepingRange].
 *
 * Statistics start after [warmupMs] so a transient at stream start is not the
 * only thing observed; changing the frequency window clears the history via
 * [resetStats] without restarting the warm-up, and a double-tap / auto-range
 * toggle uses [reset] to restore the default range and warm up again.
 */
internal class AutoDbRange(
    private val minSpanDb: Float = 30f,
    private val maxSpanDb: Float = 120f,
    private val marginDb: Float = 6f,
    private val warmupMs: Long = 1000L,
    private val historySize: Int = 5,
) {
    private data class FrameLevels(val floorDb: Float, val peakDb: Float)

    init {
        require(historySize >= 1) { "historySize must be at least 1" }
        require(minSpanDb > 0f) { "minSpanDb must be positive" }
        require(maxSpanDb >= minSpanDb) { "maxSpanDb must not be smaller than minSpanDb" }
    }

    var range: DbRange = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
        private set

    private var startedAtMs = 0L
    private var started = false
    private var requireFullHistory = false
    private var topWaterMarkDb: Float? = null
    private val history = ArrayDeque<FrameLevels>()
    private var scratch = FloatArray(0)
    private val medianScratchFloor = FloatArray(historySize)
    private val medianScratchPeak = FloatArray(historySize)

    /** Resets the range and starts a new warm-up period at [nowMs]. */
    fun reset(nowMs: Long = 0L) {
        started = true
        startedAtMs = nowMs
        history.clear()
        requireFullHistory = false
        topWaterMarkDb = null
        range = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
    }

    /** Clears accumulated statistics without restarting the initial warm-up. */
    fun resetStats() {
        history.clear()
        requireFullHistory = false
        topWaterMarkDb = null
    }

    /**
     * Clears bin-dependent statistics (e.g. after an FFT-size or window change)
     * while preserving the currently displayed range until a full fresh
     * statistics window has been collected. This keeps auto-range's on-screen
     * dB range stable across analysis-parameter changes instead of jumping to
     * a fit of the very first new frame.
     */
    fun resetStatsKeepingRange() {
        history.clear()
        requireFullHistory = true
        topWaterMarkDb = null
    }

    /**
     * Adds the finite bins in [minHz, maxHz] to the recent-statistics window
     * and returns the fitted range. Before the warm-up completes, or when the
     * visible window contains no finite bins, the current range is left
     * unchanged.
     */
    fun update(frame: SpectrumFrame, minHz: Float, maxHz: Float, nowMs: Long): DbRange {
        if (!started) {
            started = true
            startedAtMs = nowMs
        }
        if (nowMs - startedAtMs < warmupMs) return range
        val levels = measure(frame, minHz, maxHz) ?: return range
        history.addLast(levels)
        while (history.size > historySize) history.removeFirst()
        if (requireFullHistory && history.size < historySize) return range
        requireFullHistory = false
        val floor = median(history, { it.floorDb }, medianScratchFloor)
        val peak = median(history, { it.peakDb }, medianScratchPeak)
        range = fitWithWaterMark(floor, peak)
        return range
    }

    private fun fitWithWaterMark(floorDb: Float, peakDb: Float): DbRange {
        val fitted = fitRange(floorDb, peakDb)
        val waterMark = topWaterMarkDb
        val top = if (waterMark == null) fitted.topDb else maxOf(fitted.topDb, waterMark)
        var bottom = fitted.bottomDb
        if (top - bottom > maxSpanDb) bottom = top - maxSpanDb
        if (bottom < DEFAULT_BOTTOM_DB) bottom = DEFAULT_BOTTOM_DB
        topWaterMarkDb = top
        return DbRange(top, bottom)
    }

    /** Robust per-frame noise floor and peak, or null when no finite bin is visible. */
    private fun measure(frame: SpectrumFrame, minHz: Float, maxHz: Float): FrameLevels? {
        if (!minHz.isFinite() || !maxHz.isFinite() || maxHz < minHz) return null
        val bins = frame.binsForRange(minHz, maxHz) ?: return null
        val capacity = bins.last - bins.first + 1
        if (capacity <= 0) return null
        if (scratch.size < capacity) scratch = FloatArray(capacity)
        var usable = 0
        var anyFinite = false
        for (index in bins) {
            val frequency = frame.frequencyOfBin(index)
            if (frequency <= 0f || frequency < minHz || frequency > maxHz) continue
            val value = frame.binsDb[index]
            if (!value.isFinite()) continue
            anyFinite = true
            if (value <= FLOOR_CLAMP_DB) continue
            scratch[usable++] = value
        }
        if (!anyFinite) return null
        if (usable == 0) {
            // Everything visible is at the analyser floor: the real signal is
            // below the -120 dBFS display cap, so settle at the floor cap.
            return FrameLevels(DEFAULT_BOTTOM_DB, DEFAULT_BOTTOM_DB)
        }
        scratch.sort(0, usable)
        val floorIndex = (usable * FLOOR_PERCENTILE).toInt().coerceIn(0, usable - 1)
        return FrameLevels(scratch[floorIndex], scratch[usable - 1])
    }

    private inline fun median(
        history: ArrayDeque<FrameLevels>,
        selector: (FrameLevels) -> Float,
        scratch: FloatArray,
    ): Float {
        val size = history.size
        var i = 0
        for (entry in history) scratch[i++] = selector(entry)
        scratch.sort(0, size)
        val mid = size / 2
        return if (size % 2 == 1) scratch[mid] else (scratch[mid - 1] + scratch[mid]) / 2f
    }

    private fun fitRange(floorDb: Float, peakDb: Float): DbRange {
        var top = (peakDb + marginDb).coerceAtMost(MAX_TOP_DB)
        var bottom = floorDb - marginDb
        var span = top - bottom
        if (span < minSpanDb) {
            val extra = minSpanDb - span
            val growTop = (extra / 2f).coerceAtMost(MAX_TOP_DB - top)
            top += growTop
            bottom -= extra - growTop
            span = top - bottom
        }
        if (bottom < DEFAULT_BOTTOM_DB) bottom = DEFAULT_BOTTOM_DB
        if (top > MAX_TOP_DB) top = MAX_TOP_DB
        if (top - bottom < minSpanDb) {
            top = (bottom + minSpanDb).coerceAtMost(MAX_TOP_DB)
        }
        if (top - bottom > maxSpanDb) {
            bottom = top - maxSpanDb
        }
        return DbRange(top, bottom)
    }

    companion object {
        const val DEFAULT_TOP_DB = 0f
        const val DEFAULT_BOTTOM_DB = -120f

        /**
         * Bins at or below this level are treated as floor-clamped. The
         * analysers clamp amplitudes at -140 dBFS by default; within 5 dB of
         * that floor a bin carries no usable level information (it is also
         * below the -120 dBFS display cap).
         */
        const val FLOOR_CLAMP_DB = -135f

        /** Quiet-bin percentile used as the per-frame noise floor. */
        const val FLOOR_PERCENTILE = 0.20f

        /** Upper display bound: full scale in dBFS. */
        const val MAX_TOP_DB = 0f
    }
}
