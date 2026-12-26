package dev.spectralog.app

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Blocking pause gate for one file-analysis replay worker (TODO A4).
 *
 * The worker calls [awaitPauseBoundary] at a hop boundary. A pause request
 * blocks it there on a condition variable until [requestResume], [release] or
 * an interrupt wakes it: there is no polling. The returned [ReplayPauseOutcome]
 * carries the time spent waiting so the caller can shift the replay pacing
 * origin, and tells the worker to stop when the gate was released or the
 * caller's cancellation check fired.
 *
 * The clock and the blocking wait are injectable so tests can drive pause
 * durations and wake-ups deterministically without real waits. The wait
 * callback runs while the gate lock is held; the default callback delivers
 * the condition await that releases the lock while blocked.
 */
internal class ReplayPauseControl(
    private val nowNanos: () -> Long = { System.nanoTime() },
    waitForSignal: ((await: () -> Unit) -> Boolean)? = null,
) {
    private val lock = ReentrantLock()
    private val signal = lock.newCondition()
    private val signalWaiter: (() -> Unit) -> Boolean = waitForSignal ?: { await ->
        try {
            await()
            true
        } catch (_: InterruptedException) {
            false
        }
    }

    private var pauseRequested = false
    private var released = false

    /** True while a pause is requested and the gate has not been released. */
    val isPaused: Boolean
        get() = lock.withLock { pauseRequested && !released }

    /** Requests a pause; the worker blocks the next time it reaches a boundary. */
    fun requestPause(): Boolean = lock.withLock {
        if (released) return@withLock false
        pauseRequested = true
        true
    }

    /** Wakes a paused worker to continue; true when a pause was cancelled. */
    fun requestResume(): Boolean = lock.withLock {
        if (released || !pauseRequested) return@withLock false
        pauseRequested = false
        signal.signalAll()
        true
    }

    /** Releases the gate permanently, waking a paused worker so it exits. */
    fun release(): Boolean = lock.withLock {
        val wasPaused = pauseRequested && !released
        released = true
        pauseRequested = false
        signal.signalAll()
        wasPaused
    }

    /**
     * Blocks while a pause is requested. Returns immediately when no pause is
     * pending (or the gate is released/cancelled) so the worker can publish
     * the hop it just assembled.
     */
    fun awaitPauseBoundary(isCancelled: () -> Boolean): ReplayPauseOutcome {
        lock.lock()
        try {
            if (released || isCancelled()) return ReplayPauseOutcome.STOP
            if (!pauseRequested) return ReplayPauseOutcome.CONTINUE
            val pauseStartedNanos = nowNanos()
            while (pauseRequested && !released) {
                val woke = signalWaiter { signal.await() }
                if (!woke) return ReplayPauseOutcome.STOP
                if (isCancelled()) return ReplayPauseOutcome.STOP
            }
            val pausedNanos = (nowNanos() - pauseStartedNanos).coerceAtLeast(0L)
            if (released || isCancelled()) return ReplayPauseOutcome.STOP
            return ReplayPauseOutcome(shouldContinue = true, pausedNanos = pausedNanos)
        } finally {
            lock.unlock()
        }
    }
}

internal data class ReplayPauseOutcome(
    val shouldContinue: Boolean,
    val pausedNanos: Long = 0L,
) {
    companion object {
        val CONTINUE = ReplayPauseOutcome(shouldContinue = true)
        val STOP = ReplayPauseOutcome(shouldContinue = false)
    }
}

/**
 * Session-side owner of the current replay's [ReplayPauseControl]. Starting a
 * new replay or stopping the worker releases the previous gate, so a source
 * switch or stop wakes a paused worker promptly; [finish] lets a worker clear
 * only its own control, never a newer replay's.
 */
internal class ReplayPauseOwner(
    private val createControl: () -> ReplayPauseControl = { ReplayPauseControl() },
) {
    private val lock = Any()
    private var current: ReplayPauseControl? = null

    val isPaused: Boolean
        get() = synchronized(lock) { current }?.isPaused == true

    /** Installs a new gate for a new replay, releasing any previous one. */
    fun begin(): ReplayPauseControl {
        val control = createControl()
        val previous = synchronized(lock) {
            val old = current
            current = control
            old
        }
        previous?.release()
        return control
    }

    fun pause(): Boolean = synchronized(lock) { current }?.requestPause() == true

    fun resume(): Boolean = synchronized(lock) { current }?.requestResume() == true

    /** Releases the current gate, e.g. from stop/source switch. */
    fun release() {
        val control = synchronized(lock) {
            val old = current
            current = null
            old
        }
        control?.release()
    }

    /** Clears and releases [control] if it is still the current gate. */
    fun finish(control: ReplayPauseControl) {
        synchronized(lock) {
            if (current === control) current = null
        }
        control.release()
    }
}
