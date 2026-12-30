package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure JVM coverage for the optional single-peak follower (PeakTracker): seeding on the strongest
 * visible peak, frame-by-frame following, the search window, hold / lost / re-acquisition, tap
 * retargeting, non-uniform frames, trail retention and the disabled (off) state.
 */
class PeakTrackerTest {
    private companion object {
        const val SAMPLE_RATE = 48_000
        const val FFT_SIZE = 4096
        const val FLOOR_DB = -100f
        const val FRAME_MS = 25L
        const val BIN_WIDTH = SAMPLE_RATE.toFloat() / FFT_SIZE
    }

    /**
     * Synthetic frame: each peak is a parabola in dB over the bin index, H - 1.5 * (bin - center)²,
     * so the parabolic refinement of the follower recovers the true frequency and level exactly.
     */
    private fun frameAt(
        timestampMs: Long,
        vararg peaks: Pair<Float, Float>,
        floorDb: Float = FLOOR_DB,
    ): SpectrumFrame {
        val bins = FFT_SIZE / 2 + 1
        val db = FloatArray(bins) { floorDb }
        for ((frequency, height) in peaks) {
            val center = frequency / BIN_WIDTH
            val first = max(0, floor(center).toInt() - 24)
            val last = min(bins - 1, ceil(center).toInt() + 24)
            for (b in first..last) {
                val d = b - center
                val level = height - 1.5f * d * d
                if (level > db[b]) db[b] = level
            }
        }
        return SpectrumFrame(sampleRate = SAMPLE_RATE, fftSize = FFT_SIZE, binsDb = db, timestampMs = timestampMs)
    }

    private fun assertFrequency(expected: Float, actual: Float, toleranceHz: Float = 2f) {
        assertTrue("expected $expected Hz, was $actual Hz", abs(expected - actual) <= toleranceHz)
    }

    @Test
    fun locksStrongestVisiblePeakAndIgnoresSubSeedFrequency() {
        val tracker = PeakTracker()
        // 30 Hz hum is far below MIN_SEED_HZ (40 Hz); 1000 Hz is the strongest visible peak.
        val mark = tracker.update(
            frameAt(0, 30f to -10f, 1000f to -30f, 3000f to -50f),
            20f,
            24_000f,
            0,
        )!!
        assertEquals(TrackStatus.TRACKING, mark.status)
        assertTrue(mark.isLocked)
        assertFrequency(1000f, mark.frequencyHz)
        assertEquals(-30f, mark.db, 0.05f)
        assertTrue(mark.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
        assertEquals(mark, tracker.mark)
    }

    @Test
    fun followsMovingPeakFrameByFrameAndReportsPositiveRate() {
        val tracker = PeakTracker()
        // 1000 Hz rising by 20 Hz per 25 ms frame: 800 Hz/s, about 2 % per frame (inside ±3.5 %).
        var last: TrackMark? = null
        for (i in 0..20) {
            val frequency = 1000f + 20f * i
            val t = i * FRAME_MS
            val mark = tracker.update(frameAt(t, frequency to -30f), 20f, 24_000f, t)!!
            assertEquals("frame $i", TrackStatus.TRACKING, mark.status)
            assertFrequency(frequency, mark.frequencyHz)
            last = mark
        }
        assertEquals(800f, last!!.rateHzPerSec, 1f)
        assertEquals(21, tracker.historySize)
    }

    @Test
    fun fallingPeakReportsNegativeRate() {
        val tracker = PeakTracker()
        var last: TrackMark? = null
        for (i in 0..10) {
            val t = i * FRAME_MS
            val frequency = 2000f - 15f * i
            last = tracker.update(frameAt(t, frequency to -30f), 20f, 24_000f, t)!!
            assertFrequency(frequency, last.frequencyHz)
        }
        assertEquals(TrackStatus.TRACKING, last!!.status)
        assertEquals(-600f, last.rateHzPerSec, 2f)
    }

    @Test
    fun keepsNearestPeakEvenWhenANeighbouringPeakIsStronger() {
        val tracker = PeakTracker()
        val first = tracker.update(frameAt(0, 2000f to -20f), 20f, 24_000f, 0)!!
        assertFrequency(2000f, first.frequencyHz)

        // Both peaks are inside the ±3.5 % (70 Hz) window around 2000 Hz and are resolvable
        // (about 8 bins apart): 2050 Hz is stronger (-15 dB) but 1960 Hz is nearer to the
        // previous frequency, so the follower stays on the nearer peak.
        val second = tracker.update(frameAt(25, 1960f to -35f, 2050f to -15f), 20f, 24_000f, 25)!!
        assertEquals(TrackStatus.TRACKING, second.status)
        assertFrequency(1960f, second.frequencyHz)

        val third = tracker.update(frameAt(50, 1960f to -35f, 2050f to -15f), 20f, 24_000f, 50)!!
        assertEquals(TrackStatus.TRACKING, third.status)
        assertFrequency(1960f, third.frequencyHz)
    }

    @Test
    fun peakLeavingTheSearchWindowHoldsInsteadOfJumping() {
        val tracker = PeakTracker()
        tracker.update(frameAt(0, 1000f to -20f), 20f, 24_000f, 0)
        // 1100 Hz is outside 1000 ± 35 Hz: the follower must not jump to it in one frame.
        val mark = tracker.update(frameAt(25, 1100f to -10f), 20f, 24_000f, 25)!!
        assertEquals(TrackStatus.HOLDING, mark.status)
        assertFrequency(1000f, mark.frequencyHz)
        assertTrue(mark.rateHzPerSec.isNaN())
    }

    @Test
    fun holdsBrieflyThenLosesLockAndReacquiresStrongestPeak() {
        val tracker = PeakTracker()
        val locked = tracker.update(frameAt(0, 1000f to -20f), 20f, 24_000f, 0)!!
        assertEquals(TrackStatus.TRACKING, locked.status)

        var t = 0L
        // HOLD_FRAMES = 12 missed frames, 25 ms apart (325 ms < HOLD_MAX_MS).
        for (k in 1..PeakTracker.HOLD_FRAMES) {
            t += FRAME_MS
            val hold = tracker.update(frameAt(t), 20f, 24_000f, t)!!
            assertEquals("frame $k", TrackStatus.HOLDING, hold.status)
            assertFrequency(1000f, hold.frequencyHz)
            assertTrue(hold.rateHzPerSec.isNaN())
        }
        t += FRAME_MS
        val lost = tracker.update(frameAt(t), 20f, 24_000f, t)!!
        assertEquals(TrackStatus.LOST, lost.status)
        assertTrue(lost.rateHzPerSec.isNaN())
        val trailAfterLoss = tracker.historySnapshot()
        assertTrue(trailAfterLoss.last().lost)
        assertFrequency(1000f, trailAfterLoss.last().frequencyHz)

        // LOST persists while no peak can be acquired again.
        t += FRAME_MS
        assertEquals(TrackStatus.LOST, tracker.update(frameAt(t), 20f, 24_000f, t)!!.status)

        // Next frame has a strong peak: automatic re-acquisition in the visible range.
        t += FRAME_MS
        val reacquired = tracker.update(frameAt(t, 2000f to -25f), 20f, 24_000f, t)!!
        assertEquals(TrackStatus.TRACKING, reacquired.status)
        assertFrequency(2000f, reacquired.frequencyHz)
        // The lost sample breaks the rate segment, so the rate is unknown on the first sample.
        assertTrue(reacquired.rateHzPerSec.isNaN())
        assertEquals(false, tracker.historySnapshot().last().lost)
    }

    @Test
    fun holdTimesOutAfterHoldMaxMsForSlowFrames() {
        val tracker = PeakTracker()
        tracker.update(frameAt(0, 1000f to -20f), 20f, 24_000f, 0)
        var t = 0L
        // 100 ms frames: the 12-frame limit would allow 1.2 s, but HOLD_MAX_MS (600 ms) cuts it.
        for (k in 1..7) {
            t += 100
            val mark = tracker.update(frameAt(t), 20f, 24_000f, t)!!
            assertEquals("frame $k at ${t}ms", TrackStatus.HOLDING, mark.status)
        }
        t += 100
        assertEquals(TrackStatus.LOST, tracker.update(frameAt(t), 20f, 24_000f, t)!!.status)
    }

    @Test
    fun recoversFromHoldWhenThePeakReturns() {
        val tracker = PeakTracker()
        tracker.update(frameAt(0, 1000f to -20f), 20f, 24_000f, 0)
        val hold = tracker.update(frameAt(25), 20f, 24_000f, 25)!!
        assertEquals(TrackStatus.HOLDING, hold.status)
        val back = tracker.update(frameAt(50, 1005f to -20f), 20f, 24_000f, 50)!!
        assertEquals(TrackStatus.TRACKING, back.status)
        assertFrequency(1005f, back.frequencyHz)
        // Only 50 ms of contiguous samples exist (< RATE_MIN_SPAN_MS = 100 ms).
        assertTrue(back.rateHzPerSec.isNaN())
        assertEquals(2, tracker.historySize)
        assertEquals(listOf(false, false), tracker.historySnapshot().map { it.lost })
    }

    @Test
    fun flatNoiseDoesNotSeedAndLeavesStatusSearching() {
        val tracker = PeakTracker()
        val flat = tracker.update(frameAt(0), 20f, 24_000f, 0)!!
        assertEquals(TrackStatus.SEARCHING, flat.status)
        assertTrue(flat.frequencyHz.isNaN())
        assertTrue(!flat.isLocked)
        assertEquals(0, tracker.historySize)
        assertEquals(flat, tracker.mark)

        // A tiny ripple (+4 dB) is below MIN_PROMINENCE_DB (6 dB): still no seed.
        val ripple = tracker.update(frameAt(100, 1500f to FLOOR_DB + 4f), 20f, 24_000f, 100)!!
        assertEquals(TrackStatus.SEARCHING, ripple.status)
        assertEquals(0, tracker.historySize)
    }

    @Test
    fun tapRetargetsToNearestLocalPeakAndRestartsTheTrail() {
        val tracker = PeakTracker()
        val t0 = 0L
        tracker.update(frameAt(t0, 500f to -30f, 1500f to -40f), 20f, 24_000f, t0)
        var t = t0
        for (i in 1..4) {
            t += FRAME_MS
            tracker.update(frameAt(t, 500f to -30f, 1500f to -40f), 20f, 24_000f, t)
        }
        assertEquals(5, tracker.historySize)

        // Tap at 1460 Hz snaps to the 1500 Hz peak (not the 1460 Hz bin).
        val mark = tracker.selectFrequency(
            frameAt(t, 500f to -30f, 1500f to -40f),
            1460f,
            20f,
            24_000f,
            t,
        )!!
        assertEquals(TrackStatus.TRACKING, mark.status)
        assertFrequency(1500f, mark.frequencyHz)
        assertEquals(1, tracker.historySize)
        assertTrue(mark.rateHzPerSec.isNaN())

        t += FRAME_MS
        val next = tracker.update(frameAt(t, 500f to -30f, 1500f to -40f), 20f, 24_000f, t)!!
        assertEquals(TrackStatus.TRACKING, next.status)
        assertFrequency(1500f, next.frequencyHz)
        assertEquals(2, tracker.historySize)
    }

    @Test
    fun tapOnFlatSpectrumFallsBackToNearestBin() {
        val tracker = PeakTracker()
        val mark = tracker.selectFrequency(frameAt(0), 1000f, 20f, 24_000f, 0)!!
        assertEquals(TrackStatus.TRACKING, mark.status)
        assertFrequency(1000f, mark.frequencyHz, BIN_WIDTH)
        assertEquals(FLOOR_DB, mark.db, 0.001f)
    }

    @Test
    fun selectionRejectsInvalidInputWithoutTouchingState() {
        val tracker = PeakTracker()
        tracker.update(frameAt(0, 1000f to -20f), 20f, 24_000f, 0)
        val unchanged = tracker.mark
        assertNull(tracker.selectFrequency(frameAt(25, 1000f to -20f), Float.NaN, 20f, 24_000f, 25))
        assertEquals(unchanged, tracker.mark)
    }

    @Test
    fun tracksNonUniformFramesByBinFrequencies() {
        val frequencies = FloatArray(400) { 20f + it * 10f } // 20 Hz .. 4010 Hz, third-octave-like grid
        fun bandFrame(timestampMs: Long, peakHz: Float): SpectrumFrame {
            val db = FloatArray(frequencies.size) { FLOOR_DB }
            val center = (peakHz - 20f) / 10f
            for (b in max(0, floor(center).toInt() - 3)..min(frequencies.size - 1, ceil(center).toInt() + 3)) {
                val d = b - center
                db[b] = -25f - 3f * d * d
            }
            return SpectrumFrame(
                sampleRate = SAMPLE_RATE,
                fftSize = FFT_SIZE,
                binsDb = db,
                timestampMs = timestampMs,
                binFrequenciesHz = frequencies,
            )
        }
        val tracker = PeakTracker()
        val first = tracker.update(bandFrame(0, 1000f), 20f, 24_000f, 0)!!
        assertEquals(TrackStatus.TRACKING, first.status)
        assertEquals(1000f, first.frequencyHz, 0.001f)

        val second = tracker.update(bandFrame(25, 1010f), 20f, 24_000f, 25)!!
        assertEquals(TrackStatus.TRACKING, second.status)
        assertEquals(1010f, second.frequencyHz, 0.001f)
    }

    @Test
    fun zoomKeepsTheTrailWhileTheLockedPeakStaysVisibleButPanClearsIt() {
        val tracker = PeakTracker()
        for (i in 0..3) {
            val t = i * FRAME_MS
            val mark = tracker.update(frameAt(t, 1000f to -20f, 3000f to -30f), 20f, 24_000f, t)!!
            assertEquals(TrackStatus.TRACKING, mark.status)
            assertFrequency(1000f, mark.frequencyHz)
        }
        assertEquals(4, tracker.historySize)

        // Zoom in around the locked peak: lock and trail survive.
        val zoomed = tracker.update(frameAt(100, 1000f to -20f, 3000f to -30f), 900f, 1100f, 100)!!
        assertEquals(TrackStatus.TRACKING, zoomed.status)
        assertFrequency(1000f, zoomed.frequencyHz)
        assertEquals(5, tracker.historySize)

        // Pan away: the lock leaves the visible range, so lock and trail restart on the new range.
        val panned = tracker.update(frameAt(125, 3000f to -30f), 2800f, 3200f, 125)!!
        assertEquals(TrackStatus.TRACKING, panned.status)
        assertFrequency(3000f, panned.frequencyHz)
        assertEquals(1, tracker.historySize)
        assertFrequency(3000f, tracker.historySnapshot().single().frequencyHz)
    }

    @Test
    fun timestampGapOrSeekClearsTheTrailButKeepsTheLock() {
        val tracker = PeakTracker()
        for (i in 0..2) {
            val t = i * FRAME_MS
            tracker.update(frameAt(t, 1000f to -30f), 20f, 24_000f, t)
        }
        val resumed = tracker.update(frameAt(5_000, 1000f to -30f), 20f, 24_000f, 5_000)!!
        assertEquals(TrackStatus.TRACKING, resumed.status)
        assertFrequency(1000f, resumed.frequencyHz)
        assertTrue(resumed.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)

        // A seek backwards also clears the trail.
        tracker.update(frameAt(6_000, 1000f to -30f), 20f, 24_000f, 6_000)
        val seeked = tracker.update(frameAt(1_000, 1000f to -30f), 20f, 24_000f, 1_000)!!
        assertEquals(TrackStatus.TRACKING, seeked.status)
        assertTrue(seeked.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
    }

    @Test
    fun trailRetentionDropsOldSamplesAndWindowSelectionMatchesTheWaterfallSpan() {
        val tracker = PeakTracker()
        tracker.historyRetentionMs = 1_000L
        for (i in 0..40) { // 0..4000 ms at 100 ms
            val t = i * 100L
            tracker.update(frameAt(t, 1000f to -30f), 20f, 24_000f, t)
        }
        val snapshot = tracker.historySnapshot()
        assertEquals(3_000L, snapshot.first().timestampMs)
        assertEquals(4_000L, snapshot.last().timestampMs)
        assertEquals(11, snapshot.size)

        // The overlay asks only for the samples inside its visible time span.
        val visible = tracker.samplesBetween(4_000L - 350L, 4_000L)
        assertEquals(listOf(3_700L, 3_800L, 3_900L, 4_000L), visible.map { it.timestampMs })
        assertTrue(tracker.samplesBetween(4_100L, 4_000L).isEmpty())
    }

    @Test
    fun clearTrailKeepsTheLockButForgetsRateSamples() {
        val tracker = PeakTracker()
        for (i in 0..8) {
            val t = i * FRAME_MS
            tracker.update(frameAt(t, 1000f + 5f * i to -30f), 20f, 24_000f, t)
        }
        assertTrue(tracker.mark!!.rateHzPerSec.isFinite())
        tracker.clearTrail()
        assertEquals(0, tracker.historySize)

        val t = 9 * FRAME_MS
        val mark = tracker.update(frameAt(t, 1045f to -30f), 20f, 24_000f, t)!!
        assertEquals(TrackStatus.TRACKING, mark.status)
        assertTrue(mark.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
    }

    @Test
    fun disabledUpdateReturnsNullAndClearsState() {
        val tracker = PeakTracker()
        assertNull(tracker.update(frameAt(0, 1000f to -20f), 20f, 24_000f, 0, enabled = false))
        assertNull(tracker.mark)
        assertEquals(0, tracker.historySize)

        val active = tracker.update(frameAt(25, 1000f to -20f), 20f, 24_000f, 25, enabled = true)!!
        assertEquals(TrackStatus.TRACKING, active.status)
        assertEquals(1, tracker.historySize)

        // Turning the feature off mid-track produces no mark and drops lock, trail and rate state.
        assertNull(tracker.update(frameAt(50, 1000f to -20f), 20f, 24_000f, 50, enabled = false))
        assertNull(tracker.mark)
        assertEquals(0, tracker.historySize)

        val reenabled = tracker.update(frameAt(75, 1000f to -20f), 20f, 24_000f, 75, enabled = true)!!
        assertEquals(TrackStatus.TRACKING, reenabled.status)
        assertTrue(reenabled.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
    }
}
