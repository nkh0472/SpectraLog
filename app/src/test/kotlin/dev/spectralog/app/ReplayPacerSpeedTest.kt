package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers #25 pacing: speed scales the sample-clock deadline only, speed changes
 * never schedule a catch-up burst or a gap, 1x keeps the exact cumulative
 * formula, and a seek rebases the pacing clock without a skipped-audio backlog.
 */
class ReplayPacerSpeedTest {
    private class FakeClock(startNanos: Long = 0L) {
        var now: Long = startNanos
        val waits = ArrayList<Long>()

        fun nowNanos(): Long = now

        fun advance(nanos: Long) {
            now += nanos
        }

        fun waitNanos(nanos: Long) {
            waits += nanos
            now += nanos
        }
    }

    private fun newPacer(clock: FakeClock, rate: Int) = ReplayPacer(
        sampleRate = rate,
        originNanos = clock.nowNanos(),
        nowNanos = clock::nowNanos,
        waitNanos = clock::waitNanos,
        isInterrupted = { false },
    )

    private fun expectedDeadline(originNanos: Long, samples: Long, rate: Int): Long {
        val wholeSeconds = samples / rate
        val remainder = samples % rate
        return originNanos + wholeSeconds * 1_000_000_000L +
            (remainder * 1_000_000_000L) / rate
    }

    @Test
    fun halfSpeedSpacesHopsAtDoubleDuration() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4_800 // 100 ms of audio
        val pacer = newPacer(clock, rate)
        pacer.setSpeed(0.5f)
        assertEquals(0.5f, pacer.currentSpeed, 0f)

        val times = ArrayList<Long>()
        for (k in 1..4) {
            assertTrue(pacer.awaitSlot(hop) { false })
            times += clock.now
        }
        assertEquals(listOf(200_000_000L, 400_000_000L, 600_000_000L, 800_000_000L), times)
        assertEquals(4L, pacer.report().hops)
        assertEquals(19_200L, pacer.report().analyzedSamples) // every hop is still analyzed
    }

    @Test
    fun doubleSpeedSpacesHopsAtHalfDuration() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4_800
        val pacer = newPacer(clock, rate)
        pacer.setSpeed(2f)

        val times = ArrayList<Long>()
        for (k in 1..4) {
            assertTrue(pacer.awaitSlot(hop) { false })
            times += clock.now
        }
        assertEquals(
            listOf(50_000_000L, 100_000_000L, 150_000_000L, 200_000_000L),
            times,
        )
    }

    @Test
    fun onePointFiveSpeedUsesFloorScaledDeadline() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4_800 // 100 ms -> 66_666_666 ns at 1.5x
        val pacer = newPacer(clock, rate)
        pacer.setSpeed(1.5f)

        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(66_666_666L, clock.now)
        assertTrue(pacer.awaitSlot(hop) { false })
        // Deadlines are computed from the cumulative audio time, not by
        // summing per-hop rounded durations.
        assertEquals(133_333_333L, clock.now)
    }

    @Test
    fun oneXKeepsOriginalExactCumulativeFormula() {
        val clock = FakeClock()
        val rate = 44_100
        val hop = 4_096
        val pacer = newPacer(clock, rate)
        pacer.setSpeed(1f)

        for (k in 1..50) {
            assertTrue(pacer.awaitSlot(hop) { false })
            assertEquals(expectedDeadline(0L, k.toLong() * hop, rate), clock.now)
        }
        assertEquals(1f, pacer.currentSpeed, 0f)
    }

    @Test
    fun outOfRangeAndNonFiniteSpeedsAreNormalized() {
        val pacer = newPacer(FakeClock(), 48_000)
        pacer.setSpeed(3.5f)
        assertEquals(2f, pacer.currentSpeed, 0f)
        pacer.setSpeed(0.01f)
        assertEquals(0.5f, pacer.currentSpeed, 0f)
        pacer.setSpeed(Float.NaN)
        assertEquals(1f, pacer.currentSpeed, 0f)
    }

    @Test
    fun midFileSpeedChangeContinuesFromLastScheduledDeadline() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4_800 // 100 ms of audio
        val pacer = newPacer(clock, rate)

        assertTrue(pacer.awaitSlot(hop) { false })
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(200_000_000L, clock.now)

        // Switching to 2x must not re-schedule the already elapsed audio.
        pacer.setSpeed(2f)
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(250_000_000L, clock.now)
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(300_000_000L, clock.now)

        // Switching to 0.5x spaces the following hop by 200 ms.
        pacer.setSpeed(0.5f)
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(500_000_000L, clock.now)
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(700_000_000L, clock.now)

        // No catch-up burst and no gap anywhere.
        assertTrue(clock.waits.all { it in 50_000_000L..200_000_000L })
    }

    @Test
    fun speedChangeBackToDefaultMatchesUnchangedRun() {
        val rate = 48_000
        val hop = 4_096
        val changedClock = FakeClock()
        val changed = newPacer(changedClock, rate)
        changed.setSpeed(2f)
        assertTrue(changed.awaitSlot(hop) { false })
        changed.setSpeed(1f)
        assertTrue(changed.awaitSlot(hop) { false })
        assertTrue(changed.awaitSlot(hop) { false })

        val plainClock = FakeClock()
        val plain = newPacer(plainClock, rate)
        // First hop at 2x then at 1x: 42_666_666 + 85_333_333 = 128_000_000 -
        // which equals one 2x hop followed by two 1x hops from that point.
        assertEquals(42_666_666L + 2 * 85_333_333L, changedClock.now)
        // A default-speed run has plain cumulative deadlines.
        assertTrue(plain.awaitSlot(hop) { false })
        assertEquals(85_333_333L, plainClock.now)
    }

    @Test
    fun shiftOriginAfterSpeedChangeKeepsRemainingSlack() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4_800
        val pacer = newPacer(clock, rate)
        pacer.setSpeed(2f)

        assertTrue(pacer.awaitSlot(hop) { false })
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(100_000_000L, clock.now)

        clock.advance(5_000_000_000L)
        pacer.shiftOriginBy(5_000_000_000L)
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(5_150_000_000L, clock.now)
        assertEquals(50_000_000L, clock.waits.last())
    }

    @Test
    fun seekRebasesPacingClockWithoutSkippedAudioBacklog() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4_800
        val pacer = newPacer(clock, rate)
        assertTrue(pacer.awaitSlot(hop) { false })
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(200_000_000L, clock.now)

        // The UI seek skips several seconds of audio; wall time passes by the
        // time the worker applies it. The next hop must be paced relative to
        // the seek instant, not to the skipped audio.
        clock.advance(7_000_000_000L)
        pacer.rebaseAfterSeek()
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(7_300_000_000L, clock.now)
        assertEquals(100_000_000L, clock.waits.last())

        // Analyzed-sample accounting keeps counting the hops actually analyzed.
        assertEquals(3L, pacer.report().hops)
        assertEquals(14_400L, pacer.report().analyzedSamples)
    }

    @Test
    fun seekAtNonDefaultSpeedPacesAtThatSpeed() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4_800
        val pacer = newPacer(clock, rate)
        pacer.setSpeed(2f)
        assertTrue(pacer.awaitSlot(hop) { false })
        clock.advance(3_000_000_000L)
        pacer.rebaseAfterSeek(clock.now)
        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(3_100_000_000L, clock.now)
        assertEquals(50_000_000L, clock.waits.last())
    }
}
