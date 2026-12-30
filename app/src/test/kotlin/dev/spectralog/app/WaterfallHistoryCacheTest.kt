package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterfallHistoryCacheTest {
    private val base = AnalysisConfig()
    private val fftKey = CaptureWaterfallPolicy.key(base)
    private val cqtKey = CaptureWaterfallPolicy.key(base.copy(analysisMode = AnalysisMode.CQT))
    private val thirdOctaveKey = CaptureWaterfallPolicy.key(base.copy(analysisMode = AnalysisMode.THIRD_OCTAVE))

    @Test
    fun parkedHistoryIsRestoredWhenSwitchingBack() {
        val cache = WaterfallHistoryCache()
        val fftHistory = Any()
        cache.store(fftKey, fftHistory)
        assertEquals(1, cache.size)
        assertSame(fftHistory, cache.take(fftKey))
        assertEquals(0, cache.size)
        assertNull(cache.take(fftKey))
    }

    @Test
    fun otherGridHistoryIsNeverReturnedForADifferentKey() {
        val cache = WaterfallHistoryCache()
        val fftHistory = Any()
        cache.store(fftKey, fftHistory)
        // A different analysis mode has its own grid: it must not adopt rows
        // captured under FFT, and the parked FFT rows must stay recoverable.
        assertNull(cache.take(cqtKey))
        assertEquals(1, cache.size)
        assertSame(fftHistory, cache.take(fftKey))
    }

    @Test
    fun storingTheSameKeyReplacesTheParkedHistory() {
        val cache = WaterfallHistoryCache()
        val first = Any()
        val second = Any()
        cache.store(fftKey, first)
        cache.store(fftKey, second)
        assertEquals(1, cache.size)
        assertSame(second, cache.take(fftKey))
    }

    @Test
    fun oldestParkedHistoryIsEvictedBeyondCapacity() {
        val cache = WaterfallHistoryCache(maxEntries = 2)
        val fftHistory = Any()
        val cqtHistory = Any()
        val thirdOctaveHistory = Any()
        cache.store(fftKey, fftHistory)
        cache.store(cqtKey, cqtHistory)
        cache.store(thirdOctaveKey, thirdOctaveHistory)
        assertEquals(2, cache.size)
        assertNull(cache.take(fftKey))
        assertSame(cqtHistory, cache.take(cqtKey))
        assertSame(thirdOctaveHistory, cache.take(thirdOctaveKey))
    }

    @Test
    fun replacingAnEntryKeepsItAliveAndCapacityIsAtLeastOne() {
        val cache = WaterfallHistoryCache(maxEntries = 2)
        val first = Any()
        val cqtHistory = Any()
        val replacement = Any()
        cache.store(fftKey, first)
        cache.store(cqtKey, cqtHistory)
        // Refreshing the oldest entry must not evict it as if it were the oldest.
        cache.store(fftKey, replacement)
        assertEquals(2, cache.size)
        assertSame(replacement, cache.take(fftKey))
        assertSame(cqtHistory, cache.take(cqtKey))

        val single = WaterfallHistoryCache(maxEntries = 0)
        single.store(fftKey, first)
        single.store(cqtKey, cqtHistory)
        assertEquals(1, single.size)
        assertSame(cqtHistory, single.take(cqtKey))
    }

    @Test
    fun clearDropsEveryParkedHistory() {
        val cache = WaterfallHistoryCache()
        cache.store(fftKey, Any())
        cache.store(cqtKey, Any())
        cache.clear()
        assertEquals(0, cache.size)
        assertNull(cache.take(fftKey))
        assertNull(cache.take(cqtKey))
    }

    @Test
    fun switchingThroughAllThreeModesWithTwoSlotsRestoresEveryHistory() {
        // Mirrors MainActivity.switchWaterfallHistory: the live history stays in
        // the view, the outgoing one is parked and the target key restores its
        // parked rows or starts with a fresh empty history.
        val cache = WaterfallHistoryCache()
        val original = mapOf(fftKey to Any(), cqtKey to Any(), thirdOctaveKey to Any())
        var currentKey = fftKey
        var current: Any = original.getValue(fftKey)

        fun switchTo(nextKey: CaptureHistoryKey) {
            val displaced = current
            val restored = cache.take(nextKey)
            if (displaced !== restored) cache.store(currentKey, displaced)
            current = restored ?: Any()
            currentKey = nextKey
        }

        switchTo(cqtKey)
        assertTrue("CQT starts fresh instead of reusing the FFT rows", current !== original.getValue(fftKey))
        val firstCqt = current
        switchTo(thirdOctaveKey)
        val firstThirdOctave = current
        switchTo(fftKey)
        assertSame(original.getValue(fftKey), current)
        switchTo(cqtKey)
        assertSame(firstCqt, current)
        switchTo(thirdOctaveKey)
        assertSame(firstThirdOctave, current)
        switchTo(fftKey)
        assertSame(original.getValue(fftKey), current)
    }
}
