package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Covers TODO A4: pausing file replay at a hop boundary, shifting the pacing
 * origin by the paused duration (no catch-up burst), and releasing a paused
 * worker on cancellation, stop/source switch, without real waits.
 */
class ReplayPauseTest {
    private class FakeClock(startNanos: Long = 0L) {
        var now: Long = startNanos
        val waits = ArrayList<Long>()
        var onWait: (call: Int, requestedNanos: Long) -> Unit = { _, _ -> }

        fun nowNanos(): Long = now

        fun advance(nanos: Long) {
            now += nanos
        }

        fun waitNanos(nanos: Long) {
            waits += nanos
            val call = waits.size
            onWait(call, nanos)
        }
    }

    private fun newPacer(clock: FakeClock, rate: Int) = ReplayPacer(
        sampleRate = rate,
        originNanos = clock.nowNanos(),
        nowNanos = clock::nowNanos,
        waitNanos = { nanos ->
            clock.waitNanos(nanos)
            clock.advance(nanos)
        },
        isInterrupted = { false },
    )

    @Test
    fun pauseAtBoundaryWaitsWithoutAdvancingClockUntilResume() {
        val clock = FakeClock()
        var waits = 0
        lateinit var control: ReplayPauseControl
        control = ReplayPauseControl(
            nowNanos = clock::nowNanos,
            waitForSignal = { _ ->
                // While paused the worker is blocked: the clock only advances
                // by the pause duration, which the gate reports back.
                waits++
                clock.advance(10_000_000_000L)
                control.requestResume()
                true
            },
        )

        assertTrue(control.requestPause())
        val outcome = control.awaitPauseBoundary { false }

        assertTrue(outcome.shouldContinue)
        assertEquals(10_000_000_000L, outcome.pausedNanos)
        assertEquals(1, waits)
        assertFalse(control.isPaused)
        assertEquals(10_000_000_000L, clock.now)
    }

    @Test
    fun cancelWhilePausedStopsInsteadOfContinuing() {
        val clock = FakeClock()
        var cancelled = false
        lateinit var control: ReplayPauseControl
        control = ReplayPauseControl(
            nowNanos = clock::nowNanos,
            waitForSignal = { _ ->
                clock.advance(5_000_000_000L)
                cancelled = true
                control.requestResume()
                true
            },
        )

        assertTrue(control.requestPause())
        val outcome = control.awaitPauseBoundary { cancelled }

        assertFalse(outcome.shouldContinue)
        assertEquals(0L, outcome.pausedNanos)
    }

    @Test
    fun releaseWhilePausedStopsInsteadOfContinuing() {
        val clock = FakeClock()
        lateinit var control: ReplayPauseControl
        control = ReplayPauseControl(
            nowNanos = clock::nowNanos,
            waitForSignal = { _ ->
                clock.advance(1_000_000_000L)
                control.release()
                true
            },
        )

        assertTrue(control.requestPause())
        val outcome = control.awaitPauseBoundary { false }

        assertFalse(outcome.shouldContinue)
        assertFalse(control.requestPause())
        assertFalse(control.requestResume())
    }

    @Test
    fun interruptedWaitWhilePausedStops() {
        val clock = FakeClock()
        val control = ReplayPauseControl(
            nowNanos = clock::nowNanos,
            waitForSignal = { _ ->
                clock.advance(1_000_000_000L)
                false
            },
        )

        assertTrue(control.requestPause())
        assertFalse(control.awaitPauseBoundary { false }.shouldContinue)
    }

    @Test
    fun pauseRequestedAndResumedBeforeBoundaryDoesNotWait() {
        var waits = 0
        val control = ReplayPauseControl(
            waitForSignal = { _ ->
                waits++
                true
            },
        )
        assertTrue(control.requestPause())
        assertTrue(control.requestResume())
        val outcome = control.awaitPauseBoundary { false }
        assertTrue(outcome.shouldContinue)
        assertEquals(0L, outcome.pausedNanos)
        assertEquals(0, waits)
        assertFalse(control.requestResume())
    }

    @Test
    fun shiftOriginMovesNextDeadlineAndReportsPausedTime() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val pacer = newPacer(clock, rate)

        assertTrue(pacer.awaitSlot(hop) { false })
        val firstAccepted = clock.now

        clock.advance(10_000_000_000L)
        pacer.shiftOriginBy(10_000_000_000L)

        assertTrue(pacer.awaitSlot(hop) { false })
        assertEquals(2, clock.waits.size)
        // Deadline after resume = shifted origin + 2 hops of sample time, so
        // only the remaining normal slack is waited, not 10 s of catch-up.
        assertEquals(170_666_666L - firstAccepted, clock.waits[1])
        assertEquals(10_170_666_666L, clock.now)

        val report = pacer.report()
        assertEquals(2L, report.hops)
        assertEquals(8192L, report.analyzedSamples)
        assertEquals(170_666_666L, report.elapsedNanos)
        assertEquals(170_666_666L, report.audioNanos)
        assertEquals(10_000_000_000L, report.pausedNanos)
        assertEquals(0L, report.pacingErrorNanos)
        assertEquals(0L, report.maxPacingErrorNanos)
    }

    @Test
    fun shiftingOriginDoesNotRewriteAcceptedHopReport() {
        val clock = FakeClock()
        val pacer = newPacer(clock, 48_000)
        assertTrue(pacer.awaitSlot(4096) { false })
        val before = pacer.report()
        clock.advance(3_000_000_000L)
        pacer.shiftOriginBy(3_000_000_000L)
        val after = pacer.report()
        assertEquals(before.elapsedNanos, after.elapsedNanos)
        assertEquals(before.pacingErrorNanos, after.pacingErrorNanos)
        assertEquals(3_000_000_000L, after.pausedNanos)
    }

    private class SimResult(
        val hops: Int,
        val timestampsMs: List<Long>,
        val report: ReplayPacingReport,
    )

    /**
     * Mirrors runReplay's hop loop: the pause gate sits at the hop boundary
     * before analysis and before pacing, and a paused duration shifts the
     * pacer origin once. The clock advances processing time before each wait.
     */
    private fun simulateReplayWithPause(
        hops: Int,
        rate: Int,
        hop: Int,
        clock: FakeClock,
        pacer: ReplayPacer,
        control: ReplayPauseControl,
        pauseBeforeHop: Int?,
        processingNanosPerHop: Long,
        timestamps: MutableList<Long> = ArrayList(),
    ): SimResult {
        var ringSamples = 0L
        for (k in 1..hops) {
            if (k == pauseBeforeHop) assertTrue(control.requestPause())
            val gate = control.awaitPauseBoundary { false }
            check(gate.shouldContinue) { "unexpected stop" }
            if (gate.pausedNanos > 0L) pacer.shiftOriginBy(gate.pausedNanos)
            clock.advance(processingNanosPerHop)
            check(pacer.awaitSlot(hop) { false }) { "unexpected pacing stop" }
            ringSamples += hop
            timestamps += ringSamples * 1000L / rate
        }
        return SimResult(hops, timestamps, pacer.report())
    }

    @Test
    fun tenSecondPauseAdvancesNeitherSampleTimeNorWaterfallHistory() {
        val rate = 48_000
        val hop = 4096
        val totalHops = 10
        val processingNanosPerHop = 5_000_000L
        val normalClock = FakeClock()
        val normal = simulateReplayWithPause(
            hops = totalHops,
            rate = rate,
            hop = hop,
            clock = normalClock,
            pacer = newPacer(normalClock, rate),
            control = ReplayPauseControl(),
            pauseBeforeHop = null,
            processingNanosPerHop = processingNanosPerHop,
        )

        val clock = FakeClock()
        val timestamps = ArrayList<Long>()
        var timestampsAtPause = -1
        var timestampsAtResume = -1
        lateinit var control: ReplayPauseControl
        control = ReplayPauseControl(
            nowNanos = clock::nowNanos,
            waitForSignal = { _ ->
                // No hop may be published while the 10 s pause is in effect.
                timestampsAtPause = timestamps.size
                clock.advance(10_000_000_000L)
                control.requestResume()
                timestampsAtResume = timestamps.size
                true
            },
        )
        val paused = simulateReplayWithPause(
            hops = totalHops,
            rate = rate,
            hop = hop,
            clock = clock,
            pacer = newPacer(clock, rate),
            control = control,
            pauseBeforeHop = 4,
            processingNanosPerHop = processingNanosPerHop,
            timestamps = timestamps,
        )
        assertEquals(3, timestampsAtPause)
        assertEquals(3, timestampsAtResume)
        assertEquals(normal.timestampsMs, paused.timestampsMs)
        assertEquals(totalHops, normal.timestampsMs.size)
        assertEquals(normal.report.elapsedNanos, paused.report.elapsedNanos)
        assertEquals(normal.report.audioNanos, paused.report.audioNanos)
        assertEquals(10_000_000_000L, paused.report.pausedNanos)
        assertEquals(0L, paused.report.pacingErrorNanos)
        // Wait is paced normally after resume: no catch-up burst.
        val lastWait = clock.waits.last()
        assertTrue("resume must not burst", lastWait in 1..85_333_334L)
        // The pause shifted wall time by exactly 10 s without changing audio.
        assertEquals(10_000_000_000L, clock.now - normalClock.now)
    }

    @Test
    fun pauseAtFirstHopAlsoPacesNormallyAfterResume() {
        val clock = FakeClock()
        lateinit var control: ReplayPauseControl
        control = ReplayPauseControl(
            nowNanos = clock::nowNanos,
            waitForSignal = { _ ->
                clock.advance(10_000_000_000L)
                control.requestResume()
                true
            },
        )
        val result = simulateReplayWithPause(
            hops = 2,
            rate = 48_000,
            hop = 4096,
            clock = clock,
            pacer = newPacer(clock, 48_000),
            control = control,
            pauseBeforeHop = 1,
            processingNanosPerHop = 0L,
        )
        assertEquals(listOf(85L, 170L), result.timestampsMs)
        assertEquals(10_000_000_000L, result.report.pausedNanos)
        assertEquals(85_333_333L, clock.waits[0])
        assertEquals(85_333_333L, clock.waits[1])
        assertEquals(0L, result.report.pacingErrorNanos)
    }

    @Test
    fun releaseWakesPausedWorkerPromptly() {
        val entered = CountDownLatch(1)
        val control = controlWithAwaiters(entered)
        assertTrue(control.requestPause())
        val done = CountDownLatch(1)
        var outcome: ReplayPauseOutcome? = null
        val worker = Thread {
            outcome = control.awaitPauseBoundary { false }
            done.countDown()
        }
        worker.start()
        // The latch fires inside the blocking wait, so the release below can
        // only race with an actual condition await (no polling, no clock wait).
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        control.release()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertFalse(checkNotNull(outcome).shouldContinue)
        worker.join(2_000)
        assertFalse(worker.isAlive)
    }

    @Test
    fun resumeWakesPausedWorkerWithElapsedPause() {
        val entered = CountDownLatch(1)
        val control = controlWithAwaiters(entered)
        assertTrue(control.requestPause())
        val done = CountDownLatch(1)
        var outcome: ReplayPauseOutcome? = null
        val worker = Thread {
            outcome = control.awaitPauseBoundary { false }
            done.countDown()
        }
        worker.start()
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        assertTrue(control.requestResume())
        assertTrue(done.await(2, TimeUnit.SECONDS))
        val result = checkNotNull(outcome)
        assertTrue(result.shouldContinue)
        assertTrue(result.pausedNanos >= 0L)
        worker.join(2_000)
        assertFalse(worker.isAlive)
    }

    @Test
    fun ownerReleaseUnblocksPausedControlAndForbidsFurtherPause() {
        val entered = CountDownLatch(1)
        val owner = ReplayPauseOwner(createControl = { controlWithAwaiters(entered) })
        val control = owner.begin()
        assertTrue(owner.pause())
        assertTrue(owner.isPaused)
        val done = CountDownLatch(1)
        var outcome: ReplayPauseOutcome? = null
        val worker = Thread {
            outcome = control.awaitPauseBoundary { false }
            done.countDown()
        }
        worker.start()
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        owner.release()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertFalse(checkNotNull(outcome).shouldContinue)
        assertFalse(owner.isPaused)
        assertFalse(owner.pause())
        assertFalse(owner.resume())
        worker.join(2_000)
        assertFalse(worker.isAlive)
    }

    @Test
    fun ownerBeginReleasesPreviousReplayGateOnSourceSwitch() {
        val entered = CountDownLatch(1)
        val owner = ReplayPauseOwner(createControl = { controlWithAwaiters(entered) })
        val oldControl = owner.begin()
        assertTrue(owner.pause())
        val done = CountDownLatch(1)
        var oldOutcome: ReplayPauseOutcome? = null
        val worker = Thread {
            oldOutcome = oldControl.awaitPauseBoundary { false }
            done.countDown()
        }
        worker.start()
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val newControl = owner.begin()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertFalse(checkNotNull(oldOutcome).shouldContinue)
        assertFalse(oldControl.requestPause())
        assertFalse(owner.isPaused)
        assertTrue(owner.pause())
        assertTrue(newControl.isPaused)
        assertFalse(oldControl.isPaused)
        owner.resume()
        worker.join(2_000)
        assertFalse(worker.isAlive)
    }

    @Test
    fun finishingOldWorkerDoesNotReleaseNewReplayGate() {
        val owner = ReplayPauseOwner()
        val oldControl = owner.begin()
        val newControl = owner.begin()
        oldControl.release()
        assertTrue(owner.pause())
        assertTrue(newControl.isPaused)
        owner.finish(oldControl)
        assertTrue(owner.isPaused)
        assertTrue(newControl.isPaused)
        owner.finish(newControl)
        assertFalse(owner.isPaused)
    }

    /**
     * Wraps the real condition await with a latch that fires once the worker
     * is inside the blocking wait, letting tests coordinate wake-ups without
     * sleep-based timing guesses.
     */
    private fun controlWithAwaiters(entered: CountDownLatch): ReplayPauseControl =
        ReplayPauseControl(
            waitForSignal = { await ->
                entered.countDown()
                try {
                    await()
                    true
                } catch (_: InterruptedException) {
                    false
                }
            },
        )
}
