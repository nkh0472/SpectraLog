package dev.spectralog.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Waits for a detached worker thread off the calling thread.
 *
 * [AnalysisSession] detaches the active worker before stopping it, so the
 * thread join must not run on the caller's thread (often the main thread).
 * The actual join runs on [Dispatchers.IO] inside a coroutine and is bounded
 * by [timeoutMs].
 */
internal class WorkerStopWaiter(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    /**
     * Schedules a wait for [thread] and invokes [onFinished] once afterwards
     * with `true` when the thread terminated, or `false` when [timeoutMs]
     * elapsed. If [scope] itself is cancelled the callback is not invoked.
     *
     * The calling thread never blocks. [onFinished] runs on a background
     * dispatcher; callers are responsible for synchronizing their own state.
     */
    fun await(thread: Thread, onFinished: (terminated: Boolean) -> Unit): Job = scope.launch {
        val terminated = withTimeoutOrNull(timeoutMs) {
            runInterruptible(Dispatchers.IO) { thread.join() }
            true
        } ?: false
        onFinished(terminated)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 2500L
    }
}
