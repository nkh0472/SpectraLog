package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RealtimeAdvancedStatsTest {
    private fun assertClose(expected: Float, actual: Float?, tolerance: Float = 0.05f) {
        assertNotNull(actual)
        assertTrue("expected $expected but was $actual", abs(expected - actual!!) <= tolerance)
    }

    @Test
    fun emptySnapshotHasNoValues() {
        val snapshot = RealtimeAdvancedStats().snapshot()
        assertNull(snapshot.leqDbfs)
        assertNull(snapshot.crestDb)
        assertNull(snapshot.l10Dbfs)
        assertNull(snapshot.l50Dbfs)
        assertNull(snapshot.l90Dbfs)
        assertNull(snapshot.maxPeakDbfs)
        assertEquals(0, snapshot.completedWindows)
        assertEquals("—", AdvancedStatsText.level(snapshot.leqDbfs))
        assertEquals("—", AdvancedStatsText.crest(snapshot.crestDb))
        assertEquals("— / — / —", AdvancedStatsText.percentiles(snapshot))
    }

    @Test
    fun leqIntegratesMeanSquarePowerOverTime() {
        val stats = RealtimeAdvancedStats()
        stats.add(rmsDb = -20f, peakDbfs = -10f, elapsedMs = 1000L)
        stats.add(rmsDb = -40f, peakDbfs = -30f, elapsedMs = 1000L)
        val snapshot = stats.snapshot()
        // 10*log10((10^-2 + 10^-4) / 2) = -22.97 dBFS
        assertClose(-22.97f, snapshot.leqDbfs)
    }

    @Test
    fun crestIsHighestPeakMinusLeq() {
        val stats = RealtimeAdvancedStats()
        stats.add(rmsDb = -20f, peakDbfs = -10f, elapsedMs = 1000L)
        assertClose(10f, stats.snapshot().crestDb)
        stats.add(rmsDb = -20f, peakDbfs = -3f, elapsedMs = 1000L)
        assertClose(17f, stats.snapshot().crestDb)
    }

    @Test
    fun percentilesUseCompletedOneSecondWindowsLikeTheCsv() {
        val stats = RealtimeAdvancedStats()
        val first = stats.add(rmsDb = -30f, peakDbfs = -20f, elapsedMs = 1000L)
        assertEquals(1, first.completedWindows)
        assertClose(-30f, first.l10Dbfs)
        stats.add(rmsDb = -10f, peakDbfs = 0f, elapsedMs = 1000L)
        stats.add(rmsDb = -50f, peakDbfs = -40f, elapsedMs = 1000L)
        val snapshot = stats.snapshot()
        assertEquals(3, snapshot.completedWindows)
        // Sorted levels [-50, -30, -10]; CSV index floor((n-1)*(1-p/100)).
        assertClose(-30f, snapshot.l10Dbfs)
        assertClose(-30f, snapshot.l50Dbfs)
        assertClose(-50f, snapshot.l90Dbfs)
        assertEquals("-30.0 dBFS", AdvancedStatsText.level(snapshot.l10Dbfs))
        assertEquals("-30.0 dBFS / -30.0 dBFS / -50.0 dBFS", AdvancedStatsText.percentiles(snapshot))
    }

    @Test
    fun partialWindowStillCountsTowardLeqButNotPercentiles() {
        val stats = RealtimeAdvancedStats()
        val snapshot = stats.add(rmsDb = -25f, peakDbfs = -5f, elapsedMs = 600L)
        assertClose(-25f, snapshot.leqDbfs)
        assertClose(20f, snapshot.crestDb)
        assertEquals(0, snapshot.completedWindows)
        assertNull(snapshot.l50Dbfs)
    }

    @Test
    fun nonFiniteSamplesAndNonPositiveElapsedAreIgnored() {
        val stats = RealtimeAdvancedStats()
        stats.add(rmsDb = Float.NaN, peakDbfs = 0f, elapsedMs = 1000L)
        stats.add(rmsDb = -20f, peakDbfs = Float.NEGATIVE_INFINITY, elapsedMs = 0L)
        stats.add(rmsDb = -20f, peakDbfs = -10f, elapsedMs = 0L)
        val snapshot = stats.snapshot()
        assertNull(snapshot.leqDbfs)
        assertNull(snapshot.crestDb)
        assertNull(snapshot.maxPeakDbfs)
        assertEquals(0, snapshot.completedWindows)
    }

    @Test
    fun resetStartsAFreshMonitoringPeriod() {
        val stats = RealtimeAdvancedStats()
        stats.add(rmsDb = -20f, peakDbfs = -10f, elapsedMs = 1000L)
        stats.reset()
        val snapshot = stats.snapshot()
        assertNull(snapshot.leqDbfs)
        assertNull(snapshot.crestDb)
        assertEquals(0, snapshot.completedWindows)
    }

    @Test
    fun percentileMatchesTheCsvIndexForEveryCount() {
        val sorted = listOf(-70f, -60f, -50f, -40f, -30f, -20f, -10f)
        for (n in 1..sorted.size) {
            val sample = sorted.take(n)
            val l10 = RealtimeAdvancedStats.percentile(sample, 10)!!
            val l50 = RealtimeAdvancedStats.percentile(sample, 50)!!
            val l90 = RealtimeAdvancedStats.percentile(sample, 90)!!
            assertTrue(l10 >= l50)
            assertTrue(l50 >= l90)
            assertEquals(
                sample[((n - 1) * 0.9).toInt()],
                l10,
            )
        }
    }
}
