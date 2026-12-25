package dev.spectralog.core.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectralBackgroundTest {
    @Test
    fun constructorRejectsInvalidArguments() {
        assertThrows(IllegalArgumentException::class.java) { SpectralBackground(0) }
        assertThrows(IllegalArgumentException::class.java) { SpectralBackground(-4) }
        assertThrows(IllegalArgumentException::class.java) {
            SpectralBackground(columns = 4, historySize = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpectralBackground(columns = 4, historySize = -3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpectralBackground(columns = 4, updateEvery = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpectralBackground(columns = 4, updateEvery = -1)
        }
        for (percentile in doubleArrayOf(
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            -0.001,
            1.001,
        )) {
            assertThrows("percentile $percentile", IllegalArgumentException::class.java) {
                SpectralBackground(columns = 4, percentile = percentile)
            }
        }
    }

    @Test
    fun constructorAcceptsBoundaryPercentilesAndReportsColumnCount() {
        assertEquals(1, SpectralBackground(columns = 1, historySize = 1, updateEvery = 1, percentile = 0.0).columnCount)
        assertEquals(1, SpectralBackground(columns = 1, historySize = 1, updateEvery = 1, percentile = 1.0).columnCount)
        assertEquals(512, SpectralBackground(columns = 512).columnCount)
    }

    @Test
    fun observeRejectsWrongLengthWithoutAdvancingState() {
        val background = SpectralBackground(columns = 3, historySize = 4, updateEvery = 1)
        assertThrows(IllegalArgumentException::class.java) { background.observe(FloatArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { background.observe(FloatArray(2)) }
        assertThrows(IllegalArgumentException::class.java) { background.observe(FloatArray(4)) }
        assertNull(background.backgroundDb())

        background.observe(floatArrayOf(1f, 2f, 3f))
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), background.backgroundDb()!!, 0f)
    }

    @Test
    fun backgroundIsNullUntilFirstUpdate() {
        val background = SpectralBackground(columns = 2, historySize = 8, updateEvery = 5)
        assertNull(background.backgroundDb())
        repeat(4) { index ->
            background.observe(floatArrayOf(-10f - index, -20f - index))
            assertNull(background.backgroundDb())
        }
        background.observe(floatArrayOf(-50f, -60f))
        assertNotNull(background.backgroundDb())
    }

    @Test
    fun medianOfOddCountColumns() {
        val background = SpectralBackground(columns = 2, historySize = 8, updateEvery = 1)
        background.observe(floatArrayOf(30f, 7f))
        background.observe(floatArrayOf(10f, 9f))
        background.observe(floatArrayOf(20f, 8f))
        val result = background.backgroundDb()!!
        assertEquals(20f, result[0], 0f) // 10, 20, 30
        assertEquals(8f, result[1], 0f) // 7, 8, 9
    }

    @Test
    fun medianOfEvenCountIsLowerMedian() {
        val background = SpectralBackground(columns = 2, historySize = 8, updateEvery = 1)
        background.observe(floatArrayOf(40f, 100f))
        background.observe(floatArrayOf(10f, 10f))
        background.observe(floatArrayOf(30f, 30f))
        background.observe(floatArrayOf(20f, 20f))
        val result = background.backgroundDb()!!
        // col0 sorted 10, 20, 30, 40 -> index floor(3 * 0.5) = 1 -> 20
        assertEquals(20f, result[0], 0f)
        // col1 sorted 10, 20, 30, 100 -> index 1 -> 20
        assertEquals(20f, result[1], 0f)

        // Two samples also pick the smaller one: index floor(1 * 0.5) = 0.
        val pair = SpectralBackground(columns = 1, historySize = 4, updateEvery = 1)
        pair.observe(floatArrayOf(100f))
        pair.observe(floatArrayOf(10f))
        assertEquals(10f, pair.backgroundDb()!![0], 0f)
    }

    @Test
    fun p20UsesLowerIndexPercentile() {
        val background = SpectralBackground(
            columns = 1,
            historySize = 16,
            updateEvery = 1,
            percentile = 0.2,
        )
        for (level in floatArrayOf(10f, 1f, 7f, 3f, 9f, 5f, 2f, 8f, 4f, 6f)) {
            background.observe(floatArrayOf(level))
        }
        // n = 10, sorted 1..10, index floor(9 * 0.2) = floor(1.8...) = 1 -> 2
        assertEquals(2f, background.backgroundDb()!![0], 0f)

        // n = 1 always yields the single sample.
        val single = SpectralBackground(columns = 1, historySize = 4, updateEvery = 1, percentile = 0.2)
        single.observe(floatArrayOf(-77.5f))
        assertEquals(-77.5f, single.backgroundDb()!![0], 0f)
    }

    @Test
    fun percentileBoundsSelectMinimumAndMaximum() {
        val minimum = SpectralBackground(columns = 1, historySize = 4, updateEvery = 1, percentile = 0.0)
        val maximum = SpectralBackground(columns = 1, historySize = 4, updateEvery = 1, percentile = 1.0)
        for (level in floatArrayOf(5f, -10f, 9f, 3f)) {
            minimum.observe(floatArrayOf(level))
            maximum.observe(floatArrayOf(level))
        }
        assertEquals(-10f, minimum.backgroundDb()!![0], 0f)
        assertEquals(9f, maximum.backgroundDb()!![0], 0f)
    }

    @Test
    fun missingValuesAreSkippedAndDoNotCountAsSamples() {
        val background = SpectralBackground(columns = 4, historySize = 3, updateEvery = 1)
        background.observe(floatArrayOf(10f, Float.POSITIVE_INFINITY, 1f, Float.NEGATIVE_INFINITY))
        background.observe(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 5f))
        background.observe(floatArrayOf(30f, Float.NaN, 2f, Float.NaN))
        background.observe(floatArrayOf(20f, Float.NaN, Float.NaN, Float.POSITIVE_INFINITY))
        val result = background.backgroundDb()!!
        // col0: only 10, 30, 20 are samples -> median 20 (counting NaN would yield 30).
        assertEquals(20f, result[0], 0f)
        // col1: never received a finite value.
        assertTrue(result[1].isNaN())
        // col2: samples 1, 2 -> lower median 1 (counting +Infinity would yield 2).
        assertEquals(1f, result[2], 0f)
        // col3: sample 5 only.
        assertEquals(5f, result[3], 0f)

        // Missing values must not evict samples either.
        val tight = SpectralBackground(columns = 1, historySize = 2, updateEvery = 1, percentile = 0.0)
        tight.observe(floatArrayOf(1f))
        tight.observe(floatArrayOf(Float.NaN))
        tight.observe(floatArrayOf(Float.POSITIVE_INFINITY))
        tight.observe(floatArrayOf(2f))
        // Samples are still {1, 2}; the minimum is 1. Storing missing values would evict 1.
        assertEquals(1f, tight.backgroundDb()!![0], 0f)
    }

    @Test
    fun missingSampleStillAdvancesObserveCadence() {
        val background = SpectralBackground(columns = 1, historySize = 4, updateEvery = 2)
        background.observe(floatArrayOf(12f))
        assertNull(background.backgroundDb())
        background.observe(floatArrayOf(Float.NaN))
        assertEquals(12f, background.backgroundDb()!![0], 0f)
    }

    @Test
    fun noDataColumnsRemainNaN() {
        val background = SpectralBackground(columns = 4, historySize = 4, updateEvery = 2)
        background.observe(floatArrayOf(Float.NaN, 1f, 5f, Float.NaN))
        background.observe(floatArrayOf(Float.NEGATIVE_INFINITY, 3f, Float.POSITIVE_INFINITY, Float.NaN))
        val result = background.backgroundDb()!!
        assertEquals(4, result.size)
        assertTrue(result[0].isNaN())
        assertEquals(1f, result[1], 0f) // samples 1, 3 -> lower median 1
        assertEquals(5f, result[2], 0f)
        assertTrue(result[3].isNaN())

        // A column that had no data starts reporting once it receives a sample.
        background.observe(floatArrayOf(7f, 1f, 5f, Float.NaN))
        background.observe(floatArrayOf(9f, 3f, 5f, Float.NaN))
        val later = background.backgroundDb()!!
        assertEquals(7f, later[0], 0f) // samples 7, 9 -> lower median 7
        assertTrue(later[3].isNaN())
    }

    @Test
    fun firstUpdateWithOnlyMissingValuesProducesAllNaNBackground() {
        val background = SpectralBackground(columns = 2, historySize = 4, updateEvery = 2)
        background.observe(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY))
        background.observe(floatArrayOf(Float.POSITIVE_INFINITY, Float.NaN))
        val result = background.backgroundDb()
        assertNotNull(result)
        assertTrue(result!!.all { it.isNaN() })
    }

    @Test
    fun boundedHistoryEvictsOldestSample() {
        val background = SpectralBackground(columns = 1, historySize = 3, updateEvery = 1)
        background.observe(floatArrayOf(10f))
        assertEquals(10f, background.backgroundDb()!![0], 0f)
        background.observe(floatArrayOf(20f))
        assertEquals(10f, background.backgroundDb()!![0], 0f) // sorted 10, 20 -> index 0
        background.observe(floatArrayOf(30f))
        assertEquals(20f, background.backgroundDb()!![0], 0f) // 10, 20, 30
        background.observe(floatArrayOf(40f))
        assertEquals(30f, background.backgroundDb()!![0], 0f) // 20, 30, 40 (10 evicted)
        background.observe(floatArrayOf(50f))
        assertEquals(40f, background.backgroundDb()!![0], 0f) // 30, 40, 50 (20 evicted)
    }

    @Test
    fun longStreamKeepsOnlyLastHistorySizeSamples() {
        val background = SpectralBackground(columns = 1, historySize = 4, updateEvery = 1)
        for (level in 1..100) {
            background.observe(floatArrayOf(level.toFloat()))
        }
        // Last four samples 97, 98, 99, 100 -> index floor(3 * 0.5) = 1 -> 98.
        assertEquals(98f, background.backgroundDb()!![0], 0f)

        val wrapped = SpectralBackground(columns = 1, historySize = 4, updateEvery = 1)
        repeat(50) { wrapped.observe(floatArrayOf(1000f)) }
        for (level in floatArrayOf(4f, 1f, 3f, 2f)) {
            wrapped.observe(floatArrayOf(level))
        }
        // Sorted 1, 2, 3, 4 -> index 1 -> 2.
        assertEquals(2f, wrapped.backgroundDb()!![0], 0f)
    }

    @Test
    fun historySizeOneKeepsOnlyLastValue() {
        val background = SpectralBackground(columns = 2, historySize = 1, updateEvery = 1)
        background.observe(floatArrayOf(1f, 10f))
        background.observe(floatArrayOf(2f, 20f))
        background.observe(floatArrayOf(3f, 30f))
        assertArrayEquals(floatArrayOf(3f, 30f), background.backgroundDb()!!, 0f)
    }

    @Test
    fun perColumnRingsEvictIndependently() {
        val background = SpectralBackground(columns = 2, historySize = 2, updateEvery = 1)
        background.observe(floatArrayOf(1f, 100f))
        background.observe(floatArrayOf(2f, Float.NaN))
        background.observe(floatArrayOf(3f, 200f))
        val result = background.backgroundDb()!!
        assertEquals(2f, result[0], 0f) // 1 evicted -> 2, 3 -> lower median 2
        assertEquals(100f, result[1], 0f) // 100, 200 -> lower median 100
    }

    @Test
    fun updateEveryControlsRecomputeCadence() {
        val background = SpectralBackground(columns = 1, historySize = 8, updateEvery = 4)
        assertNull(background.backgroundDb())
        background.observe(floatArrayOf(0f))
        assertNull(background.backgroundDb())
        background.observe(floatArrayOf(10f))
        assertNull(background.backgroundDb())
        background.observe(floatArrayOf(20f))
        assertNull(background.backgroundDb())
        background.observe(floatArrayOf(30f))
        assertEquals(10f, background.backgroundDb()!![0], 0f) // 0, 10, 20, 30 -> index 1 -> 10

        // Observations 5..7 change the samples but must not change the cached background.
        background.observe(floatArrayOf(100f))
        background.observe(floatArrayOf(110f))
        background.observe(floatArrayOf(120f))
        assertEquals(10f, background.backgroundDb()!![0], 0f)
        background.observe(floatArrayOf(130f)) // 8th call -> recompute
        assertEquals(30f, background.backgroundDb()!![0], 0f) // sorted 0,10,20,30,100,110,120,130 -> index 3

        // The cadence repeats: the next recompute happens on the 12th call.
        background.observe(floatArrayOf(200f))
        background.observe(floatArrayOf(210f))
        background.observe(floatArrayOf(220f))
        assertEquals(30f, background.backgroundDb()!![0], 0f)
        background.observe(floatArrayOf(230f)) // 12th call
        // Last eight samples 100,110,120,130,200,210,220,230 -> index 3 -> 130.
        assertEquals(130f, background.backgroundDb()!![0], 0f)
    }

    @Test
    fun resetClearsSamplesAndCachedBackground() {
        val background = SpectralBackground(columns = 2, historySize = 3, updateEvery = 2)
        background.observe(floatArrayOf(100f, 1000f))
        background.observe(floatArrayOf(200f, 2000f))
        assertEquals(100f, background.backgroundDb()!![0], 0f)

        background.reset()
        assertNull(background.backgroundDb())

        // The cadence restarts: the first post-reset observe does not recompute.
        background.observe(floatArrayOf(5f, 50f))
        assertNull(background.backgroundDb())
        background.observe(floatArrayOf(7f, 70f))
        val afterReset = background.backgroundDb()!!
        assertEquals(5f, afterReset[0], 0f) // only 5, 7 -> lower median 5
        assertEquals(50f, afterReset[1], 0f) // only 50, 70 -> lower median 50

        // Old samples are gone: history now holds only post-reset observations.
        background.observe(floatArrayOf(9f, 90f)) // no update
        background.observe(floatArrayOf(11f, 110f)) // 4th post-reset call -> recompute
        val later = background.backgroundDb()!!
        assertEquals(9f, later[0], 0f) // 5 evicted -> 7, 9, 11 -> median 9
        assertEquals(90f, later[1], 0f) // 50 evicted -> 70, 90, 110 -> median 90
    }

    @Test
    fun backgroundDbReturnsDefensiveCopy() {
        val background = SpectralBackground(columns = 3, historySize = 4, updateEvery = 1)
        background.observe(floatArrayOf(1f, 2f, 3f))
        val first = background.backgroundDb()!!
        val second = background.backgroundDb()!!
        assertEquals(3, first.size)
        assertNotSame(first, second)
        first[0] = 42f
        first[1] = Float.NaN
        val third = background.backgroundDb()!!
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), third, 0f)
    }

    @Test
    fun observeCopiesFiniteSamplesFromCallerArray() {
        val background = SpectralBackground(columns = 1, historySize = 4, updateEvery = 2)
        val row = floatArrayOf(10f)
        background.observe(row)
        row[0] = -999f
        background.observe(floatArrayOf(20f))
        // The second call triggers the recompute; it must use the 10f captured earlier.
        assertEquals(10f, background.backgroundDb()!![0], 0f)
    }

    @Test
    fun defaultParametersMatchDocumentedDefaults() {
        val background = SpectralBackground(columns = 2)
        assertNull(background.backgroundDb())
        repeat(15) { index ->
            background.observe(floatArrayOf((index + 1).toFloat(), (100 - index).toFloat()))
            assertNull(background.backgroundDb())
        }
        background.observe(floatArrayOf(16f, 84f)) // 16th call = default updateEvery
        val first = background.backgroundDb()!!
        // Default percentile 0.5, n = 16: index floor(15 * 0.5) = 7.
        assertEquals(8f, first[0], 0f) // sorted 1..16 -> 8
        assertEquals(92f, first[1], 0f) // sorted 85..100 -> 92

        // Default updateEvery 16: calls 17..31 leave the cached background alone.
        repeat(15) { index ->
            background.observe(floatArrayOf((17 + index).toFloat(), 0f))
            assertEquals(8f, background.backgroundDb()!![0], 0f)
        }
        background.observe(floatArrayOf(32f, -32f)) // 32nd call -> recompute
        val second = background.backgroundDb()!!
        assertEquals(16f, second[0], 0f) // sorted 1..32, index floor(31 * 0.5) = 15 -> 16
        assertEquals(0f, second[1], 0f) // -32 followed by fifteen 0s, index 15 -> 0

        // Default historySize 64: after 80 calls only the last 64 samples remain.
        val evicting = SpectralBackground(columns = 1)
        for (level in 1..64) evicting.observe(floatArrayOf(1000f + level))
        for (level in 1..16) evicting.observe(floatArrayOf(level.toFloat()))
        // Sorted 1..16 then 1017..1064 (n = 64), index floor(63 * 0.5) = 31 -> 1032.
        assertEquals(1032f, evicting.backgroundDb()!![0], 0f)
    }
}
