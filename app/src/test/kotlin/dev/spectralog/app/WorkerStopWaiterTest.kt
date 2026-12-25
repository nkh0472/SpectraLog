package dev.spectralog.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class WorkerStopWaiterTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val release = CountDownLatch(1)
    private val worker = Thread({ release.await() }, "retiring-worker").apply {
        isDaemon = true
        start()
    }

    @After
    fun tearDown() {
        release.countDown()
        worker.join(1000)
        scope.cancel()
    }

    @Test
    fun awaitReturnsImmediatelyAndReportsTermination() {
        val finished = CountDownLatch(1)
        val terminated = AtomicBoolean(false)
        val waiter = WorkerStopWaiter(scope, timeoutMs = 5_000)

        val startNs = System.nanoTime()
        waiter.await(worker) { ended ->
            terminated.set(ended)
            finished.countDown()
        }
        val scheduleMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue("await() blocked the caller for $scheduleMs ms", scheduleMs < 500)
        assertFalse(
            "callback ran while the worker was still alive",
            finished.await(100, TimeUnit.MILLISECONDS),
        )
        assertTrue(worker.isAlive)

        release.countDown()
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertTrue(terminated.get())
        assertFalse(worker.isAlive)
    }

    @Test
    fun reportsTimeoutWhenWorkerDoesNotTerminate() {
        val finished = CountDownLatch(1)
        val timedOut = AtomicBoolean(false)
        val waiter = WorkerStopWaiter(scope, timeoutMs = 200)

        val startNs = System.nanoTime()
        waiter.await(worker) { ended ->
            if (!ended) timedOut.set(true)
            finished.countDown()
        }

        assertTrue(finished.await(2, TimeUnit.SECONDS))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue(timedOut.get())
        assertTrue("timeout fired too early: $elapsedMs ms", elapsedMs >= 150)
        assertTrue(worker.isAlive)
        release.countDown()
    }
}
