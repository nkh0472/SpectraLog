package dev.spectralog.core.dsp

import java.util.Arrays
import kotlin.math.floor

/**
 * Streaming per-column background estimator for the waterfall.
 *
 * Each call to [observe] supplies one spectrum row mapped to [columnCount]
 * waterfall columns in dB. Finite levels are kept per column in a bounded ring
 * of at most [historySize] samples; once a column holds [historySize] samples,
 * its oldest sample is evicted by the next finite level. Missing values (NaN
 * and +/-Infinity) are skipped: they neither count as a sample nor evict
 * anything.
 *
 * Every [updateEvery] calls to [observe] the cached background is recomputed
 * from the finite samples currently held for each column. The samples are
 * sorted ascending and the element at index
 * `floor((n - 1) * percentile)` is taken, clamped to `0..n-1`. With the default
 * `percentile = 0.5` this is the median, and the lower median for an even
 * sample count; `0.0` selects the minimum and `1.0` the maximum. A column with
 * no finite sample in its history yields NaN. [backgroundDb] returns a
 * defensive copy of the cached background, so the waterfall can display
 * `current cell - background` without exposing the internal buffers; it
 * returns null until the first recomputation, which happens on observe call
 * number [updateEvery] and every [updateEvery] calls after that.
 *
 * Memory is bounded: `columns * historySize` floats for the ring buffer plus
 * O(`columns + historySize`) floats of working state, independent of stream
 * length. [observe] does not allocate; [backgroundDb] allocates the returned
 * copy. The class is not thread-safe; confine each instance to one thread.
 *
 * @param columns Number of waterfall columns (frequency bins); must be
 *   positive.
 * @param historySize Maximum number of samples kept per column; must be
 *   positive.
 * @param updateEvery Number of [observe] calls between background
 *   recomputations; must be positive.
 * @param percentile Lower-index percentile in `0.0..1.0`; must be finite.
 */
class SpectralBackground(
    private val columns: Int,
    private val historySize: Int = 64,
    private val updateEvery: Int = 16,
    private val percentile: Double = 0.5,
) {
    init {
        require(columns > 0) { "columns must be greater than 0, was $columns" }
        require(historySize > 0) { "historySize must be greater than 0, was $historySize" }
        require(updateEvery > 0) { "updateEvery must be greater than 0, was $updateEvery" }
        require(percentile.isFinite() && percentile in 0.0..1.0) {
            "percentile must be finite and in 0.0..1.0, was $percentile"
        }
    }

    /** Number of waterfall columns (frequency bins) tracked. */
    val columnCount: Int get() = columns

    // Column-major ring buffer: column c owns ring[c * historySize until (c + 1) * historySize].
    private val ring = FloatArray(columns * historySize)
    private val nextSlot = IntArray(columns)
    private val sampleCount = IntArray(columns)
    private val cache = FloatArray(columns) { Float.NaN }
    private val scratch = FloatArray(historySize)
    private var observesSinceUpdate = 0
    private var hasBackground = false

    /**
     * Feeds one spectrum row to the estimator.
     *
     * Finite entries are stored in their column's ring; NaN and +/-Infinity are
     * treated as missing and skipped for that column. Every [updateEvery] calls
     * the cached background is recomputed from the currently held samples.
     *
     * @throws IllegalArgumentException when `levelsDb.size != columnCount`.
     */
    fun observe(levelsDb: FloatArray) {
        require(levelsDb.size == columns) {
            "levelsDb must have $columns entries, was ${levelsDb.size}"
        }
        for (column in 0 until columns) {
            val level = levelsDb[column]
            if (!level.isFinite()) continue
            val base = column * historySize
            val slot = nextSlot[column]
            ring[base + slot] = level
            val next = slot + 1
            if (next == historySize) {
                nextSlot[column] = 0
            } else {
                nextSlot[column] = next
            }
            val count = sampleCount[column]
            if (count < historySize) sampleCount[column] = count + 1
        }
        observesSinceUpdate++
        if (observesSinceUpdate >= updateEvery) {
            observesSinceUpdate = 0
            recompute()
        }
    }

    /**
     * Returns a defensive copy of the cached background, length [columnCount],
     * with NaN for columns that hold no finite sample. Returns null until the
     * first background recomputation (observe call number [updateEvery] after
     * construction or [reset]).
     */
    fun backgroundDb(): FloatArray? = if (hasBackground) cache.copyOf() else null

    /**
     * Clears all samples, the cached background and the update cadence.
     *
     * Only the valid-sample counters are reset: the ring and scratch buffers
     * are overwritten before those counters ever allow them to be read again,
     * so stale values cannot leak into a later recomputation. This keeps a
     * reset O(columns) instead of clearing the whole sample history.
     */
    fun reset() {
        nextSlot.fill(0)
        sampleCount.fill(0)
        cache.fill(Float.NaN)
        observesSinceUpdate = 0
        hasBackground = false
    }

    private fun recompute() {
        for (column in 0 until columns) {
            val count = sampleCount[column]
            if (count == 0) {
                cache[column] = Float.NaN
                continue
            }
            val base = column * historySize
            for (i in 0 until count) {
                scratch[i] = ring[base + i]
            }
            Arrays.sort(scratch, 0, count)
            val index = floor((count - 1) * percentile).toInt().coerceIn(0, count - 1)
            cache[column] = scratch[index]
        }
        hasBackground = true
    }
}
