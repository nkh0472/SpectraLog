package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import kotlin.math.abs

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
 *  - The lower bound uses a robust time-domain estimate: each frame's
 *    20th-percentile noise floor first passes through a short median filter
 *    (the lower median while the window is still filling, so one noisy startup
 *    frame cannot move it), and the filtered samples are collected over a
 *    window. The display bottom is derived from the
 *    [FLOOR_HISTORY_PERCENTILE] (90th) percentile of those samples. Unlike the
 *    historical minimum, a few deep noise dips cannot drag the bottom toward
 *    -120 dBFS, and the bottom does not follow every noisy frame. After
 *    [floorLockMs] (10 s by default) the estimate is frozen so the waterfall
 *    colours and the dB scale stay put; [reset], [resetStats] and
 *    [resetStatsKeepingRange] start a fresh 10 s estimation period (the
 *    double-tap reset and analysis-parameter changes therefore re-estimate on
 *    demand).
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
 *
 * During the first [dampingWindowMs] after the clock starts, every fit after
 * the first moves the displayed top/bottom toward the fitted target by at
 * most [dampingMaxStepDb] per update and ignores changes of
 * [dampingHysteresisDb] or less. Rapid level fluctuations therefore cannot
 * flicker the axis; the step is a rate limit toward the target, so the range
 * still converges (and once the window has passed the full target is applied
 * immediately). The very first fit is not damped because it moves away from
 * the default range rather than oscillating around a fit. [isAdjusting]
 * reports whether the range is still settling so the UI can show its hint.
 */
internal class AutoDbRange(
    private val minSpanDb: Float = 30f,
    private val maxSpanDb: Float = 120f,
    private val marginDb: Float = 6f,
    private val warmupMs: Long = 1000L,
    private val historySize: Int = 5,
    private val floorLockMs: Long = FLOOR_LOCK_MS,
    private val dampingWindowMs: Long = DAMPING_WINDOW_MS,
    private val dampingMaxStepDb: Float = DAMPING_MAX_STEP_DB,
    private val dampingHysteresisDb: Float = DAMPING_HYSTERESIS_DB,
) {
    private data class FrameLevels(val floorDb: Float, val peakDb: Float)

    init {
        require(historySize >= 1) { "historySize must be at least 1" }
        require(minSpanDb > 0f) { "minSpanDb must be positive" }
        require(maxSpanDb >= minSpanDb) { "maxSpanDb must not be smaller than minSpanDb" }
        require(dampingWindowMs >= 0L) { "dampingWindowMs must not be negative" }
        require(dampingMaxStepDb > 0f) { "dampingMaxStepDb must be positive" }
        require(dampingHysteresisDb >= 0f) { "dampingHysteresisDb must not be negative" }
    }

    var range: DbRange = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
        private set

    /**
     * True while the automatic range is still settling: during the initial
     * damping window, or while the last fitted target has not been reached
     * yet. The UI shows its "auto range adjusting" hint while this is true
     * and auto range is active.
     */
    val isAdjusting: Boolean
        get() = started &&
            (lastUpdateMs - startedAtMs < dampingWindowMs || lastTarget != range)

    private var startedAtMs = 0L
    private var started = false
    private var lastUpdateMs = 0L
    private var lastTarget: DbRange? = null
    private var requireFullHistory = false
    private var topWaterMarkDb: Float? = null
    private var floorSamples = FloatArray(0)
    private var floorSampleCount = 0
    private var floorScratch = FloatArray(0)
    private var floorEpochStartMs = -1L
    private var floorLocked = false
    private var lockedFloorDb = 0f
    private val history = ArrayDeque<FrameLevels>()
    private var scratch = FloatArray(0)
    private val medianScratchFloor = FloatArray(historySize)
    private val medianScratchPeak = FloatArray(historySize)

    /** Resets the range and starts a new warm-up period at [nowMs]. */
    fun reset(nowMs: Long = 0L) {
        started = true
        startedAtMs = nowMs
        lastUpdateMs = nowMs
        lastTarget = null
        history.clear()
        requireFullHistory = false
        topWaterMarkDb = null
        resetFloorEstimate()
        range = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
    }

    /** Clears accumulated statistics without restarting the initial warm-up. */
    fun resetStats() {
        history.clear()
        requireFullHistory = false
        topWaterMarkDb = null
        lastTarget = null
        resetFloorEstimate()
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
        lastTarget = null
        resetFloorEstimate()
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
        lastUpdateMs = nowMs
        if (nowMs - startedAtMs < warmupMs) return range
        val levels = measure(frame, minHz, maxHz) ?: return range
        history.addLast(levels)
        while (history.size > historySize) history.removeFirst()
        addFloorSample(robustFloorSample(), nowMs)
        if (requireFullHistory && history.size < historySize) return range
        requireFullHistory = false
        val floor = currentFloorDb()
        val peak = median(history, { it.peakDb }, medianScratchPeak)
        val firstFit = topWaterMarkDb == null
        val target = fitWithWaterMark(floor, peak)
        lastTarget = target
        range = if (!firstFit && nowMs - startedAtMs < dampingWindowMs) {
            dampTowards(range, target)
        } else {
            target
        }
        return range
    }

    /**
     * Moves the displayed range toward [target] with a bounded step and a
     * small hysteresis. Both endpoints move monotonically toward the target, so
     * the result stays between the current and target ranges and cannot
     * oscillate around a fixed target.
     */
    private fun dampTowards(current: DbRange, target: DbRange): DbRange {
        val top = damp(current.topDb, target.topDb)
        val bottom = damp(current.bottomDb, target.bottomDb)
        return if (top == current.topDb && bottom == current.bottomDb) {
            current
        } else {
            DbRange(top, bottom)
        }
    }

    private fun damp(currentDb: Float, targetDb: Float): Float {
        val delta = targetDb - currentDb
        if (abs(delta) <= dampingHysteresisDb) return currentDb
        return currentDb + delta.coerceIn(-dampingMaxStepDb, dampingMaxStepDb)
    }

    private fun fitWithWaterMark(floorDb: Float, peakDb: Float): DbRange {
        val fitted = fitRange(floorDb, peakDb)
        val waterMark = topWaterMarkDb
        var top = if (waterMark == null) fitted.topDb else maxOf(fitted.topDb, waterMark)
        var bottom = if (floorLocked) floorDb - marginDb else fitted.bottomDb
        if (floorLocked) {
            // Keep the frozen bottom; widen upward while there is room.
            if (top - bottom < minSpanDb) {
                top = (bottom + minSpanDb).coerceAtMost(MAX_TOP_DB)
            }
            if (top - bottom < minSpanDb) {
                bottom = top - minSpanDb
            }
        }
        if (top - bottom > maxSpanDb) bottom = top - maxSpanDb
        if (bottom < DEFAULT_BOTTOM_DB) bottom = DEFAULT_BOTTOM_DB
        topWaterMarkDb = top
        return DbRange(top, bottom)
    }

    /**
     * Lower median of the recent per-frame noise floors. Filtering before the
     * 10 s percentile collector keeps a single noisy startup frame from
     * becoming an outlier sample; with a full window this is the ordinary
     * median.
     */
    private fun robustFloorSample(): Float {
        val size = history.size
        var i = 0
        for (entry in history) medianScratchFloor[i++] = entry.floorDb
        medianScratchFloor.sort(0, size)
        return medianScratchFloor[(size - 1) / 2]
    }

    private fun resetFloorEstimate() {
        floorSampleCount = 0
        floorEpochStartMs = -1L
        floorLocked = false
        lockedFloorDb = 0f
    }

    private fun addFloorSample(floorDb: Float, nowMs: Long) {
        if (floorLocked || !floorDb.isFinite()) return
        if (floorEpochStartMs < 0L) floorEpochStartMs = nowMs
        if (floorSampleCount < MAX_FLOOR_SAMPLES) {
            if (floorSamples.size <= floorSampleCount) {
                floorSamples = floorSamples.copyOf(
                    maxOf(64, minOf(MAX_FLOOR_SAMPLES, floorSamples.size * 2)),
                )
            }
            floorSamples[floorSampleCount++] = floorDb
        }
        if (nowMs - floorEpochStartMs >= floorLockMs && floorSampleCount > 0) {
            lockedFloorDb = percentile(floorSamples, floorSampleCount, FLOOR_HISTORY_PERCENTILE)
            floorLocked = true
        }
    }

    private fun currentFloorDb(): Float {
        if (floorLocked) return lockedFloorDb
        if (floorSampleCount <= 0) return DEFAULT_BOTTOM_DB
        return percentile(floorSamples, floorSampleCount, FLOOR_HISTORY_PERCENTILE)
    }

    private fun percentile(source: FloatArray, count: Int, fraction: Float): Float {
        if (floorScratch.size < count) floorScratch = FloatArray(count)
        System.arraycopy(source, 0, floorScratch, 0, count)
        floorScratch.sort(0, count)
        val index = (count * fraction).toInt().coerceIn(0, count - 1)
        return floorScratch[index]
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

        /**
         * High percentile of the per-frame noise-floor samples used for the
         * displayed lower bound: a robust upper estimate of the noise band
         * instead of the historical minimum.
         */
        const val FLOOR_HISTORY_PERCENTILE = 0.90f

        /** How long the lower bound keeps collecting samples before freezing. */
        const val FLOOR_LOCK_MS = 10_000L

        /** Initial period after which fitted range changes are rate-limited. */
        const val DAMPING_WINDOW_MS = 10_000L

        /** Largest change of the displayed range per fit inside the damping window. */
        const val DAMPING_MAX_STEP_DB = 2f

        /** Changes at or below this are ignored inside the damping window. */
        const val DAMPING_HYSTERESIS_DB = 1f

        /** Hard cap on retained noise-floor samples (several minutes at 50 Hz). */
        const val MAX_FLOOR_SAMPLES = 16384

        /** Upper display bound: full scale in dBFS. */
        const val MAX_TOP_DB = 0f
    }
}

/**
 * Pure visibility rule for the "auto range adjusting" hint below the
 * spectrum. The hint is only shown while auto range is enabled, the spectrum
 * is actually being auto-ranged, and the range is still settling.
 */
internal object AutoRangeHint {
    fun shouldShow(
        autoRangeEnabled: Boolean,
        tunerMode: Boolean,
        suspended: Boolean,
        paused: Boolean,
        adjusting: Boolean,
    ): Boolean = autoRangeEnabled && !tunerMode && !suspended && !paused && adjusting
}
