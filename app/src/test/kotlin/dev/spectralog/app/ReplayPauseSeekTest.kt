package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Covers #25 transport requests on the replay gate: seek wakes a paused worker
 * while keeping it paused, the latest seek wins, speed requests are guarded by
 * the gate lock, and only the current replay's worker clears the gate.
 */
class ReplayPauseSeekTest {
    private class FakeClock(startNanos: Long = 0L) {
        var now: Long = startNanos
    }

    @Test
    fun seekRequestWhilePausedWakesWorkerButKeepsPauseActive() {
        val clock = FakeClock()
        var callbacks = 0
        lateinit var control: ReplayPauseControl
        control = ReplayPauseControl(
            nowNanos = { clock.now },
            waitForSignal = { _ ->
                callbacks++
                if (callbacks == 1) {
                    clock.now += 2_000_000_000L
                    assertTrue(control.requestSeek(5_000L))
                } else {
                    clock.now += 1_000_000_000L
                    assertTrue(control.requestResume())
                }
                true
            },
        )

        assertTrue(control.requestPause())
        val seek = control.awaitPauseBoundary { false }
        assertTrue(seek.shouldContinue)
        assertEquals(5_000L, seek.seekTargetFrames)
        assertEquals(2_000_000_000L, seek.pausedNanos)
        assertTrue("the worker stays paused after applying a seek", control.isPaused)

        val resume = control.awaitPauseBoundary { false }
        assertTrue(resume.shouldContinue)
        assertNull(resume.seekTargetFrames)
        assertEquals(1_000_000_000L, resume.pausedNanos)
        assertFalse(control.isPaused)
    }

    @Test
    fun latestSeekRequestWinsOverEarlierRequests() {
        val control = ReplayPauseControl(nowNanos = { 0L })
        assertTrue(control.requestSeek(1_000L))
        assertTrue(control.requestSeek(2_000L))
        assertTrue(control.requestSeek(-5L)) // negative targets clamp to 0

        val outcome = control.awaitPauseBoundary { false }
        assertTrue(outcome.shouldContinue)
        assertEquals(0L, outcome.seekTargetFrames)
        assertEquals(0L, outcome.pausedNanos)

        val next = control.awaitPauseBoundary { false }
        assertTrue(next.shouldContinue)
        assertNull("a consumed seek is not delivered twice", next.seekTargetFrames)
    }

    @Test
    fun seekWithoutPauseIsDeliveredAtNextBoundary() {
        val control = ReplayPauseControl(nowNanos = { 0L })
        assertTrue(control.requestSeek(777L))
        val outcome = control.awaitPauseBoundary { false }
        assertTrue(outcome.shouldContinue)
        assertEquals(777L, outcome.seekTargetFrames)
        assertEquals(0L, outcome.pausedNanos)
        assertFalse(control.isPaused)
    }

    @Test
    fun speedRequestNormalizesAndIsReadableBeforeBoundary() {
        val control = ReplayPauseControl(nowNanos = { 0L })
        assertEquals(1f, control.currentSpeed, 0f)
        assertTrue(control.requestSpeed(2f))
        assertEquals(2f, control.currentSpeed, 0f)
        assertTrue(control.requestSpeed(99f))
        assertEquals(2f, control.currentSpeed, 0f)
        assertTrue(control.requestSpeed(0.1f))
        assertEquals(0.5f, control.currentSpeed, 0f)
        assertTrue(control.requestSpeed(Float.NaN))
        assertEquals(1f, control.currentSpeed, 0f)
    }

    @Test
    fun releasedControlRejectsSeekAndSpeedRequests() {
        val control = ReplayPauseControl(nowNanos = { 0L })
        control.release()
        assertFalse(control.requestSeek(100L))
        assertFalse(control.requestSpeed(2f))
        assertFalse(control.requestPause())
        assertEquals(1f, control.currentSpeed, 0f)
    }

    @Test
    fun ownerForwardsSeekAndSpeedToCurrentReplayOnly() {
        val owner = ReplayPauseOwner(createControl = { ReplayPauseControl(nowNanos = { 0L }) })
        val first = owner.begin()
        assertTrue(owner.seekTo(1_234L))
        assertTrue(owner.setSpeed(1.5f))
        assertEquals(1.5f, owner.speed, 0f)
        assertEquals(1.5f, first.currentSpeed, 0f)

        // A new source switch resets speed and rejects writes to the old gate.
        val second = owner.begin()
        assertEquals(1f, owner.speed, 0f)
        assertFalse(first.requestSeek(9L))
        assertFalse(first.requestSpeed(2f))
        assertTrue(owner.setSpeed(2f))
        assertEquals(2f, owner.speed, 0f)
        assertEquals(2f, second.currentSpeed, 0f)
    }

    @Test
    fun finishReportsWhetherItClearedTheCurrentGate() {
        val owner = ReplayPauseOwner()
        val old = owner.begin()
        val current = owner.begin()
        old.release()
        assertFalse(owner.finish(old))
        assertTrue(owner.finish(current))
        assertFalse(owner.finish(current))
    }

    @Test
    fun seekWakesPausedWorkerThreadAndStillWaitsForResume() {
        val entered = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        var waitCallbacks = 0
        val control = ReplayPauseControl(
            waitForSignal = { await ->
                waitCallbacks++
                if (waitCallbacks == 1) entered.countDown() else secondEntered.countDown()
                try {
                    await()
                    true
                } catch (_: InterruptedException) {
                    false
                }
            },
        )
        assertTrue(control.requestPause())
        val firstDone = CountDownLatch(1)
        val secondDone = CountDownLatch(1)
        var first: ReplayPauseOutcome? = null
        var second: ReplayPauseOutcome? = null
        val worker = Thread {
            first = control.awaitPauseBoundary { false }
            firstDone.countDown()
            second = control.awaitPauseBoundary { false }
            secondDone.countDown()
        }
        worker.start()
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(control.requestSeek(4_000L))
            assertTrue(firstDone.await(2, TimeUnit.SECONDS))
            assertTrue(secondEntered.await(2, TimeUnit.SECONDS))
            assertEquals(4_000L, checkNotNull(first).seekTargetFrames)
            assertTrue(checkNotNull(first).shouldContinue)
            assertTrue(control.isPaused)

            assertTrue(control.requestResume())
            assertTrue(secondDone.await(2, TimeUnit.SECONDS))
            assertTrue(checkNotNull(second).shouldContinue)
            assertNull(checkNotNull(second).seekTargetFrames)
            assertFalse(control.isPaused)
        } finally {
            control.release()
            worker.join(2_000)
        }
        assertFalse(worker.isAlive)
    }
}
