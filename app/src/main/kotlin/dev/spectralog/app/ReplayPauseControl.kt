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
 *
 * The same gate also carries the transport requests of one replay (#25):
 * [requestSeek] wakes a paused worker so the seek position is applied at the
 * next hop boundary while the pause stays in effect, and [requestSpeed] is
 * read by the worker at the next hop boundary. Both are guarded by the gate
 * lock so a released gate rejects late requests from the UI.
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
    private var speed = ReplaySpeeds.DEFAULT
    private var pendingSeekFrames: Long? = null

    /** True while a pause is requested and the gate has not been released. */
    val isPaused: Boolean
        get() = lock.withLock { pauseRequested && !released }

    /** Speed requested for the replay; read by the worker at hop boundaries. */
    val currentSpeed: Float
        get() = lock.withLock { speed }

    /**
     * Requests a playback speed for the next hop boundary. The speed is only
     * applied to pacing, never to the analyzed samples. Returns false once the
     * gate has been released.
     */
    fun requestSpeed(newSpeed: Float): Boolean = lock.withLock {
        if (released) return@withLock false
        speed = ReplaySpeeds.normalize(newSpeed)
        true
    }

    /**
     * Requests a seek to [frames]. The latest request wins; a paused worker
     * wakes to apply it and then keeps waiting for the pause to be resumed
     * (or released). Returns false once the gate has been released.
     */
    fun requestSeek(frames: Long): Boolean = lock.withLock {
        if (released) return@withLock false
        pendingSeekFrames = frames.coerceAtLeast(0L)
        signal.signalAll()
        true
    }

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
            var pauseStartedNanos = -1L
            while (true) {
                val seek = pendingSeekFrames
                if (seek != null) {
                    pendingSeekFrames = null
                    val paused = if (pauseStartedNanos >= 0L) {
                        (nowNanos() - pauseStartedNanos).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    return ReplayPauseOutcome(
                        shouldContinue = true,
                        pausedNanos = paused,
                        seekTargetFrames = seek,
                    )
                }
                if (!pauseRequested) {
                    val paused = if (pauseStartedNanos >= 0L) {
                        (nowNanos() - pauseStartedNanos).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    return ReplayPauseOutcome(shouldContinue = true, pausedNanos = paused)
                }
                if (pauseStartedNanos < 0L) pauseStartedNanos = nowNanos()
                val woke = signalWaiter { signal.await() }
                if (!woke) return ReplayPauseOutcome.STOP
                if (isCancelled()) return ReplayPauseOutcome.STOP
                if (released) return ReplayPauseOutcome.STOP
            }
        } finally {
            lock.unlock()
        }
    }
}

internal data class ReplayPauseOutcome(
    val shouldContinue: Boolean,
    val pausedNanos: Long = 0L,
    /** Non-null when a seek request was consumed at this boundary. */
    val seekTargetFrames: Long? = null,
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

    /** Requests a seek to [frames] on the current replay gate. */
    fun seekTo(frames: Long): Boolean = synchronized(lock) { current }?.requestSeek(frames) == true

    /** Requests a speed change on the current replay gate. */
    fun setSpeed(speed: Float): Boolean = synchronized(lock) { current }?.requestSpeed(speed) == true

    /** Speed requested on the current replay gate (1x when none is active). */
    val speed: Float
        get() = synchronized(lock) { current }?.currentSpeed ?: ReplaySpeeds.DEFAULT

    /** Releases the current gate, e.g. from stop/source switch. */
    fun release() {
        val control = synchronized(lock) {
            val old = current
            current = null
            old
        }
        control?.release()
    }

    /**
     * Clears and releases [control] if it is still the current gate. Returns
     * true when it was still current, so the worker can avoid clobbering the
     * progress of a newer replay.
     */
    fun finish(control: ReplayPauseControl): Boolean {
        val wasCurrent = synchronized(lock) {
            val same = current === control
            if (same) current = null
            same
        }
        control.release()
        return wasCurrent
    }
}
