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
 * Pure JVM coverage for the optional single-peak follower (PeakTracker) with manual target
 * selection: waiting without a target, never auto-locking or auto-reacquiring, tap-to-select
 * with a snap window, frame-by-frame following, the search window, hold / lost / re-select,
 * non-uniform frames, trail retention and the disabled (off) state.
 */
class PeakTrackerTest {
    private companion object {
        const val SAMPLE_RATE = 48_000
        const val FFT_SIZE = 4096
        const val FLOOR_DB = -100f
        const val FRAME_MS = 25L
        const val BIN_WIDTH = SAMPLE_RATE.toFloat() / FFT_SIZE
        const val MIN_HZ = 20f
        const val MAX_HZ = 24_000f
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

    /** Selects [frequencyHz] on [frame] and asserts the follower locked onto a target. */
    private fun PeakTracker.select(
        frame: SpectrumFrame,
        frequencyHz: Float,
        timestampMs: Long = frame.timestampMs,
    ): TrackMark {
        val mark = selectFrequency(frame, frequencyHz, MIN_HZ, MAX_HZ, timestampMs)
        assertTrue("expected a lock at $frequencyHz Hz, was $mark", mark != null && mark.status == TrackStatus.TRACKING)
        return mark!!
    }

    @Test
    fun enabledUpdateNeverAutoLocksAStrongPeak() {
        val tracker = PeakTracker()
        // 30 Hz hum is below the audible target range; 1000 Hz is the strongest visible peak.
        val mark = tracker.update(
            frameAt(0, 30f to -10f, 1000f to -30f, 3000f to -50f),
            MIN_HZ,
            MAX_HZ,
            0,
        )!!
        assertEquals(TrackStatus.SEARCHING, mark.status)
        assertTrue(!mark.isLocked)
        assertTrue(mark.frequencyHz.isNaN())
        assertTrue(mark.rateHzPerSec.isNaN())
        assertEquals(0, tracker.historySize)
        assertEquals(mark, tracker.mark)

        // Even repeated frames with a dominant peak stay in the waiting state.
        for (i in 1..5) {
            val t = i * FRAME_MS
            val waiting = tracker.update(frameAt(t, 1000f to -5f), MIN_HZ, MAX_HZ, t)!!
            assertEquals("frame $i", TrackStatus.SEARCHING, waiting.status)
            assertTrue(waiting.frequencyHz.isNaN())
            assertTrue(!waiting.isLocked)
        }
        assertEquals(0, tracker.historySize)
    }

    @Test
    fun selectFrequencyLocksAndFollowsMovingPeakWithPositiveRate() {
        val tracker = PeakTracker()
        // A stronger 3000 Hz peak is present, but the user chose 1000 Hz; the choice wins.
        val locked = tracker.select(frameAt(0, 1000f to -30f, 3000f to -20f), 1000f)
        assertFrequency(1000f, locked.frequencyHz)
        assertEquals(-30f, locked.db, 0.05f)
        assertTrue(locked.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
        assertEquals(locked, tracker.mark)

        // 1000 Hz rising by 20 Hz per 25 ms frame: 800 Hz/s, about 2 % per frame (inside ±3.5 %).
        var last: TrackMark? = null
        for (i in 1..20) {
            val frequency = 1000f + 20f * i
            val t = i * FRAME_MS
            val mark = tracker.update(frameAt(t, frequency to -30f), MIN_HZ, MAX_HZ, t)!!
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
        tracker.select(frameAt(0, 2000f to -30f), 2000f)
        var last: TrackMark? = null
        for (i in 1..10) {
            val t = i * FRAME_MS
            val frequency = 2000f - 15f * i
            last = tracker.update(frameAt(t, frequency to -30f), MIN_HZ, MAX_HZ, t)!!
            assertFrequency(frequency, last.frequencyHz)
        }
        assertEquals(TrackStatus.TRACKING, last!!.status)
        assertEquals(-600f, last.rateHzPerSec, 2f)
    }

    @Test
    fun keepsNearestPeakEvenWhenANeighbouringPeakIsStronger() {
        val tracker = PeakTracker()
        val first = tracker.select(frameAt(0, 2000f to -20f), 2000f)
        assertFrequency(2000f, first.frequencyHz)

        // Both peaks are inside the ±3.5 % (70 Hz) window around 2000 Hz and are resolvable
        // (about 8 bins apart): 2050 Hz is stronger (-15 dB) but 1960 Hz is nearer to the
        // previous frequency, so the follower stays on the nearer peak.
        val second = tracker.update(frameAt(25, 1960f to -35f, 2050f to -15f), MIN_HZ, MAX_HZ, 25)!!
        assertEquals(TrackStatus.TRACKING, second.status)
        assertFrequency(1960f, second.frequencyHz)

        val third = tracker.update(frameAt(50, 1960f to -35f, 2050f to -15f), MIN_HZ, MAX_HZ, 50)!!
        assertEquals(TrackStatus.TRACKING, third.status)
        assertFrequency(1960f, third.frequencyHz)
    }

    @Test
    fun peakLeavingTheSearchWindowHoldsInsteadOfJumping() {
        val tracker = PeakTracker()
        tracker.select(frameAt(0, 1000f to -20f), 1000f)
        // 1100 Hz is outside 1000 ± 35 Hz: the follower must not jump to it in one frame.
        val mark = tracker.update(frameAt(25, 1100f to -10f), MIN_HZ, MAX_HZ, 25)!!
        assertEquals(TrackStatus.HOLDING, mark.status)
        assertFrequency(1000f, mark.frequencyHz)
        assertTrue(mark.rateHzPerSec.isNaN())
    }

    @Test
    fun holdsBrieflyThenLosesLockWithoutAutoReacquireAndTapRestores() {
        val tracker = PeakTracker()
        // A stronger 2000 Hz peak is visible from the start but the target is 1000 Hz.
        val locked = tracker.select(frameAt(0, 1000f to -20f, 2000f to -10f), 1000f)
        assertEquals(TrackStatus.TRACKING, locked.status)
        assertFrequency(1000f, locked.frequencyHz)

        var t = 0L
        // HOLD_FRAMES = 12 missed frames, 25 ms apart (325 ms < HOLD_MAX_MS).
        for (k in 1..PeakTracker.HOLD_FRAMES) {
            t += FRAME_MS
            val hold = tracker.update(frameAt(t, 2000f to -10f), MIN_HZ, MAX_HZ, t)!!
            assertEquals("frame $k", TrackStatus.HOLDING, hold.status)
            assertFrequency(1000f, hold.frequencyHz)
            assertTrue(hold.rateHzPerSec.isNaN())
        }
        t += FRAME_MS
        val lost = tracker.update(frameAt(t, 2000f to -10f), MIN_HZ, MAX_HZ, t)!!
        assertEquals(TrackStatus.LOST, lost.status)
        assertTrue(!lost.isLocked)
        assertTrue(lost.rateHzPerSec.isNaN())
        val trailAfterLoss = tracker.historySnapshot()
        assertTrue(trailAfterLoss.last().lost)
        assertFrequency(1000f, trailAfterLoss.last().frequencyHz)
        assertEquals(2, trailAfterLoss.size)

        // A dominant peak elsewhere is NOT picked up automatically after the loss.
        for (k in 1..3) {
            t += FRAME_MS
            val stillLost = tracker.update(frameAt(t, 2000f to -10f, 3000f to -5f), MIN_HZ, MAX_HZ, t)!!
            assertEquals("frame $k", TrackStatus.LOST, stillLost.status)
            assertTrue(stillLost.frequencyHz.isNaN())
            assertTrue(!stillLost.isLocked)
            assertEquals(2, tracker.historySize)
        }
        // Even the old target returning does not re-lock without a new tap.
        t += FRAME_MS
        val oldTargetBack = tracker.update(frameAt(t, 1000f to -20f), MIN_HZ, MAX_HZ, t)!!
        assertEquals(TrackStatus.LOST, oldTargetBack.status)
        assertTrue(oldTargetBack.frequencyHz.isNaN())
        assertEquals(2, tracker.historySize)

        // A new tap restores tracking on a freshly chosen target and starts a fresh trail.
        t += FRAME_MS
        val restored = tracker.select(frameAt(t, 2000f to -10f, 3000f to -5f), 2000f, t)
        assertFrequency(2000f, restored.frequencyHz)
        assertTrue(restored.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
        t += FRAME_MS
        val follow = tracker.update(frameAt(t, 2000f to -10f, 3000f to -5f), MIN_HZ, MAX_HZ, t)!!
        assertEquals(TrackStatus.TRACKING, follow.status)
        assertFrequency(2000f, follow.frequencyHz)
        assertEquals(2, tracker.historySize)
        assertEquals(false, tracker.historySnapshot().last().lost)
    }

    @Test
    fun holdTimesOutAfterHoldMaxMsForSlowFrames() {
        val tracker = PeakTracker()
        tracker.select(frameAt(0, 1000f to -20f), 1000f)
        var t = 0L
        // 100 ms frames: the 12-frame limit would allow 1.2 s, but HOLD_MAX_MS (600 ms) cuts it.
        for (k in 1..7) {
            t += 100
            val mark = tracker.update(frameAt(t), MIN_HZ, MAX_HZ, t)!!
            assertEquals("frame $k at ${t}ms", TrackStatus.HOLDING, mark.status)
        }
        t += 100
        assertEquals(TrackStatus.LOST, tracker.update(frameAt(t), MIN_HZ, MAX_HZ, t)!!.status)
    }

    @Test
    fun recoversFromHoldWhenThePeakReturns() {
        val tracker = PeakTracker()
        tracker.select(frameAt(0, 1000f to -20f), 1000f)
        val hold = tracker.update(frameAt(25), MIN_HZ, MAX_HZ, 25)!!
        assertEquals(TrackStatus.HOLDING, hold.status)
        val back = tracker.update(frameAt(50, 1005f to -20f), MIN_HZ, MAX_HZ, 50)!!
        assertEquals(TrackStatus.TRACKING, back.status)
        assertFrequency(1005f, back.frequencyHz)
        // Only 50 ms of contiguous samples exist (< RATE_MIN_SPAN_MS = 100 ms).
        assertTrue(back.rateHzPerSec.isNaN())
        assertEquals(2, tracker.historySize)
        assertEquals(listOf(false, false), tracker.historySnapshot().map { it.lost })
    }

    @Test
    fun flatNoiseAndVisiblePeaksWithoutSelectionLeaveStatusSearching() {
        val tracker = PeakTracker()
        val flat = tracker.update(frameAt(0), MIN_HZ, MAX_HZ, 0)!!
        assertEquals(TrackStatus.SEARCHING, flat.status)
        assertTrue(flat.frequencyHz.isNaN())
        assertTrue(!flat.isLocked)
        assertEquals(0, tracker.historySize)
        assertEquals(flat, tracker.mark)

        // A tiny ripple (+4 dB) is below MIN_PROMINENCE_DB (6 dB): still waiting.
        val ripple = tracker.update(frameAt(100, 1500f to FLOOR_DB + 4f), MIN_HZ, MAX_HZ, 100)!!
        assertEquals(TrackStatus.SEARCHING, ripple.status)
        assertEquals(0, tracker.historySize)

        // A prominent peak without a user selection is also ignored.
        val peak = tracker.update(frameAt(200, 1500f to -20f), MIN_HZ, MAX_HZ, 200)!!
        assertEquals(TrackStatus.SEARCHING, peak.status)
        assertTrue(peak.frequencyHz.isNaN())
        assertEquals(0, tracker.historySize)
    }

    @Test
    fun tapRetargetsToNearestLocalPeakAndRestartsTheTrail() {
        val tracker = PeakTracker()
        var t = 0L
        val first = tracker.select(frameAt(t, 500f to -30f, 1500f to -40f), 500f, t)
        assertFrequency(500f, first.frequencyHz)
        for (i in 1..4) {
            t += FRAME_MS
            val mark = tracker.update(frameAt(t, 500f to -30f, 1500f to -40f), MIN_HZ, MAX_HZ, t)!!
            assertEquals(TrackStatus.TRACKING, mark.status)
            assertFrequency(500f, mark.frequencyHz)
        }
        assertEquals(5, tracker.historySize)

        // Tap at 1460 Hz snaps to the 1500 Hz peak (inside the ±5 % snap window, not the bin).
        val mark = tracker.select(frameAt(t, 500f to -30f, 1500f to -40f), 1460f, t)
        assertFrequency(1500f, mark.frequencyHz)
        assertEquals(1, tracker.historySize)
        assertTrue(mark.rateHzPerSec.isNaN())

        t += FRAME_MS
        val next = tracker.update(frameAt(t, 500f to -30f, 1500f to -40f), MIN_HZ, MAX_HZ, t)!!
        assertEquals(TrackStatus.TRACKING, next.status)
        assertFrequency(1500f, next.frequencyHz)
        assertEquals(2, tracker.historySize)
    }

    @Test
    fun tapOnFlatSpectrumFallsBackToNearestBin() {
        val tracker = PeakTracker()
        val mark = tracker.select(frameAt(0), 1000f, 0)
        assertFrequency(1000f, mark.frequencyHz, BIN_WIDTH)
        assertEquals(FLOOR_DB, mark.db, 0.001f)
    }

    @Test
    fun tapOutsideSnapWindowLocksTheTappedBinInsteadOfAnotherPeak() {
        val tracker = PeakTracker()
        // Peaks at 500 and 1500 Hz; a tap at 800 Hz is far from both (±5 % => [760, 840]).
        val mark = tracker.select(frameAt(0, 500f to -30f, 1500f to -40f), 800f)
        assertFrequency(800f, mark.frequencyHz, BIN_WIDTH)
        assertEquals(FLOOR_DB, mark.db, 0.001f)
        // The follower then holds on this bin and never jumps to either distant peak.
        val next = tracker.update(frameAt(25, 500f to -30f, 1500f to -40f), MIN_HZ, MAX_HZ, 25)!!
        assertEquals(TrackStatus.HOLDING, next.status)
        assertFrequency(800f, next.frequencyHz, BIN_WIDTH + 1f)
    }

    @Test
    fun selectionRejectsInvalidInputWithoutTouchingState() {
        val tracker = PeakTracker()
        val locked = tracker.select(frameAt(0, 1000f to -20f), 1000f, 0)
        assertEquals(TrackStatus.TRACKING, locked.status)
        val unchanged = tracker.mark
        assertNull(tracker.selectFrequency(frameAt(25, 1000f to -20f), Float.NaN, MIN_HZ, MAX_HZ, 25))
        assertEquals(unchanged, tracker.mark)
        // An unusable visible range also leaves the state untouched.
        assertNull(tracker.selectFrequency(frameAt(25, 1000f to -20f), 1000f, 500f, 500f, 25))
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
        // No automatic lock on a non-uniform frame either.
        val waitingTracker = PeakTracker()
        val waiting = waitingTracker.update(bandFrame(0, 1000f), MIN_HZ, MAX_HZ, 0)!!
        assertEquals(TrackStatus.SEARCHING, waiting.status)
        assertTrue(waiting.frequencyHz.isNaN())

        val tracker = PeakTracker()
        val first = tracker.select(bandFrame(0, 1000f), 1000f, 0)
        assertEquals(1000f, first.frequencyHz, 0.001f)

        val second = tracker.update(bandFrame(25, 1010f), MIN_HZ, MAX_HZ, 25)!!
        assertEquals(TrackStatus.TRACKING, second.status)
        assertEquals(1010f, second.frequencyHz, 0.001f)
    }

    @Test
    fun zoomKeepsTheTrailWhileTheLockedPeakStaysVisibleButPanDropsToLost() {
        val tracker = PeakTracker()
        val t0 = 0L
        val first = tracker.select(frameAt(t0, 1000f to -20f, 3000f to -30f), 1000f, t0)
        assertEquals(TrackStatus.TRACKING, first.status)
        for (i in 1..3) {
            val t = i * FRAME_MS
            val mark = tracker.update(frameAt(t, 1000f to -20f, 3000f to -30f), MIN_HZ, MAX_HZ, t)!!
            assertEquals(TrackStatus.TRACKING, mark.status)
            assertFrequency(1000f, mark.frequencyHz)
        }
        assertEquals(4, tracker.historySize)

        // Zoom in around the locked peak: lock and trail survive.
        val zoomed = tracker.update(frameAt(100, 1000f to -20f, 3000f to -30f), 900f, 1100f, 100)!!
        assertEquals(TrackStatus.TRACKING, zoomed.status)
        assertFrequency(1000f, zoomed.frequencyHz)
        assertEquals(5, tracker.historySize)

        // Pan away: the lock leaves the visible range, so lock and trail reset to LOST.
        val panned = tracker.update(frameAt(125, 3000f to -30f), 2800f, 3200f, 125)!!
        assertEquals(TrackStatus.LOST, panned.status)
        assertTrue(panned.frequencyHz.isNaN())
        assertTrue(!panned.isLocked)
        assertEquals(0, tracker.historySize)

        // Later frames with the 3000 Hz peak visible do not auto-lock; a tap restores tracking.
        val waiting = tracker.update(frameAt(150, 3000f to -30f), 2800f, 3200f, 150)!!
        assertEquals(TrackStatus.LOST, waiting.status)
        assertEquals(0, tracker.historySize)
        val picked = tracker.select(frameAt(175, 3000f to -30f), 3000f, 175)
        assertFrequency(3000f, picked.frequencyHz)
        assertEquals(1, tracker.historySize)
        assertFrequency(3000f, tracker.historySnapshot().single().frequencyHz)
    }

    @Test
    fun timestampGapOrSeekClearsTheTrailButKeepsTheLock() {
        val tracker = PeakTracker()
        tracker.select(frameAt(0, 1000f to -30f), 1000f, 0)
        for (i in 1..2) {
            val t = i * FRAME_MS
            tracker.update(frameAt(t, 1000f to -30f), MIN_HZ, MAX_HZ, t)
        }
        val resumed = tracker.update(frameAt(5_000, 1000f to -30f), MIN_HZ, MAX_HZ, 5_000)!!
        assertEquals(TrackStatus.TRACKING, resumed.status)
        assertFrequency(1000f, resumed.frequencyHz)
        assertTrue(resumed.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)

        // A seek backwards also clears the trail.
        tracker.update(frameAt(6_000, 1000f to -30f), MIN_HZ, MAX_HZ, 6_000)
        val seeked = tracker.update(frameAt(1_000, 1000f to -30f), MIN_HZ, MAX_HZ, 1_000)!!
        assertEquals(TrackStatus.TRACKING, seeked.status)
        assertTrue(seeked.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
    }

    @Test
    fun trailRetentionDropsOldSamplesAndWindowSelectionMatchesTheWaterfallSpan() {
        val tracker = PeakTracker()
        tracker.historyRetentionMs = 1_000L
        tracker.select(frameAt(0, 1000f to -30f), 1000f, 0)
        for (i in 1..40) { // 100..4000 ms at 100 ms
            val t = i * 100L
            val mark = tracker.update(frameAt(t, 1000f to -30f), MIN_HZ, MAX_HZ, t)!!
            assertEquals(TrackStatus.TRACKING, mark.status)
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
        tracker.select(frameAt(0, 1000f to -30f), 1000f, 0)
        for (i in 1..8) {
            val t = i * FRAME_MS
            tracker.update(frameAt(t, 1000f + 5f * i to -30f), MIN_HZ, MAX_HZ, t)
        }
        assertTrue(tracker.mark!!.rateHzPerSec.isFinite())
        tracker.clearTrail()
        assertEquals(0, tracker.historySize)

        val t = 9 * FRAME_MS
        val mark = tracker.update(frameAt(t, 1045f to -30f), MIN_HZ, MAX_HZ, t)!!
        assertEquals(TrackStatus.TRACKING, mark.status)
        assertTrue(mark.rateHzPerSec.isNaN())
        assertEquals(1, tracker.historySize)
    }

    @Test
    fun disabledUpdateReturnsNullAndClearsState() {
        val tracker = PeakTracker()
        assertNull(tracker.update(frameAt(0, 1000f to -20f), MIN_HZ, MAX_HZ, 0, enabled = false))
        assertNull(tracker.mark)
        assertEquals(0, tracker.historySize)

        // Enabled with no target: waiting only, nothing is locked automatically.
        val waiting = tracker.update(frameAt(25, 1000f to -20f), MIN_HZ, MAX_HZ, 25, enabled = true)!!
        assertEquals(TrackStatus.SEARCHING, waiting.status)
        assertTrue(waiting.frequencyHz.isNaN())
        assertEquals(0, tracker.historySize)

        // Manual selection locks; turning the feature off mid-track drops everything.
        tracker.select(frameAt(50, 1000f to -20f), 1000f, 50)
        assertNull(tracker.update(frameAt(75, 1000f to -20f), MIN_HZ, MAX_HZ, 75, enabled = false))
        assertNull(tracker.mark)
        assertEquals(0, tracker.historySize)

        // Re-enabled: the user must select a target again.
        val reenabled = tracker.update(frameAt(100, 1000f to -20f), MIN_HZ, MAX_HZ, 100, enabled = true)!!
        assertEquals(TrackStatus.SEARCHING, reenabled.status)
        assertTrue(reenabled.frequencyHz.isNaN())
        assertEquals(0, tracker.historySize)
    }

    @Test
    fun resetReturnsToWaitingAndClearsTheLock() {
        val tracker = PeakTracker()
        tracker.select(frameAt(0, 1000f to -20f), 1000f, 0)
        tracker.update(frameAt(25, 1000f to -20f), MIN_HZ, MAX_HZ, 25)
        assertEquals(2, tracker.historySize)
        tracker.reset()
        assertNull(tracker.mark)
        assertEquals(0, tracker.historySize)
        val waiting = tracker.update(frameAt(50, 1000f to -20f), MIN_HZ, MAX_HZ, 50)!!
        assertEquals(TrackStatus.SEARCHING, waiting.status)
        assertTrue(waiting.frequencyHz.isNaN())
        assertTrue(!waiting.isLocked)
    }
}
