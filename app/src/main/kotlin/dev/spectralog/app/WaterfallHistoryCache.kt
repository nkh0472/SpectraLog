package dev.spectralog.app

/**
 * Bounded store for waterfall histories that were displaced by a change of the
 * capture history key (see [CaptureHistoryKey]).
 *
 * Rows in a [WaterfallHistory] are only valid for the capture grid they were
 * captured under, so rows of another grid are never reinterpreted or mixed
 * into the displayed history. Instead of silently clearing the waterfall when
 * the key changes (analysis mode, sample rate, filter, ...), the history of
 * the outgoing key is parked here and restored when the user switches back.
 *
 * The live history stays in the view and is not part of the cache. With
 * [DEFAULT_MAX_ENTRIES] parked histories the worst case is the live history
 * plus two parked ones (about 3 MiB each).
 */
internal class WaterfallHistoryCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val keys = ArrayList<CaptureHistoryKey>()
    private val histories = ArrayList<Any>()

    val size: Int get() = keys.size

    /**
     * Parks [history] under [key]. A previously parked history of the same key
     * is replaced, and the oldest entries are dropped while the cache exceeds
     * [maxEntries] (at least one entry is always kept so a single switch back
     * restores the rows).
     */
    fun store(key: CaptureHistoryKey, history: Any) {
        val existing = keys.indexOf(key)
        if (existing >= 0) {
            keys.removeAt(existing)
            histories.removeAt(existing)
        }
        keys.add(key)
        histories.add(history)
        val limit = maxEntries.coerceAtLeast(1)
        while (keys.size > limit) {
            keys.removeAt(0)
            histories.removeAt(0)
        }
    }

    /** Removes and returns the history parked under [key], or null. */
    fun take(key: CaptureHistoryKey): Any? {
        val index = keys.indexOf(key)
        if (index < 0) return null
        keys.removeAt(index)
        return histories.removeAt(index)
    }

    fun clear() {
        keys.clear()
        histories.clear()
    }

    companion object {
        /**
         * Two parked histories cover rotation through all three analysis modes
         * (FFT, CQT, 1/3 octave) because the active mode always lives in the
         * view and is never counted against the cache.
         */
        const val DEFAULT_MAX_ENTRIES = 2
    }
}
