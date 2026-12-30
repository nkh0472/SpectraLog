package dev.spectralog.core.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Synchronous fsync inside [SplgWriter.writePcm16] used to stall the capture
 * thread once per second, leaving gaps in the waterfall while recording. These
 * tests drive the internal sync hook so no real file system timing is needed.
 */
class SplgWriterSyncTest {
    private fun tempFile(name: String): File =
        File.createTempFile("spectralog_sync_$name", ".tmp").also { it.deleteOnExit() }

    private fun writer(
        file: File,
        blockFrames: Int = 1024,
        intervalMs: Long = 1000L,
        hook: () -> Unit,
    ): SplgWriter = SplgWriter(
        file,
        48000,
        SplgFormat.Codec.PCM16_RAW,
        blockFrames,
        0L,
        intervalMs,
        null,
        hook,
    )

    private fun countFrames(file: File): Int {
        var frames = 0
        SplgReader(file).use { reader ->
            while (true) {
                val block = reader.readNext() ?: break
                frames += block.pcm16.size
            }
            assertNull(reader.error)
        }
        return frames
    }

    @Test
    fun blockingPeriodicSyncDoesNotBlockWrites() {
        val file = tempFile("async")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val calls = AtomicInteger()
        val hook: () -> Unit = {
            val now = active.incrementAndGet()
            maxActive.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            val n = calls.incrementAndGet()
            try {
                if (n == 1) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            } finally {
                active.decrementAndGet()
            }
        }
        val writer = writer(file, intervalMs = 20L, hook = hook)
        try {
            writer.writePcm16(ShortArray(1024) { it.toShort() })
            assertTrue("periodic sync should start", entered.await(2, TimeUnit.SECONDS))
            val start = System.nanoTime()
            writer.writePcm16(ShortArray(1024) { 7 })
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            assertTrue("writePcm16 blocked for $elapsedMs ms", elapsedMs < 1000)
            assertEquals(2048L, writer.framesWritten)
            release.countDown()
            writer.writePcm16(ShortArray(500) { 9 })
        } finally {
            release.countDown()
            writer.close()
        }
        assertEquals("syncs must never overlap", 1, maxActive.get())
        assertEquals(2548, countFrames(file))
        assertEquals(2548L, SplgReader.countFrames(file))
    }

    @Test
    fun periodicSyncFiresForNewBlocksButNotWhenIdle() {
        val file = tempFile("idle")
        val first = CountDownLatch(1)
        val second = CountDownLatch(1)
        val calls = AtomicInteger()
        val hook: () -> Unit = {
            when (calls.incrementAndGet()) {
                1 -> first.countDown()
                2 -> second.countDown()
            }
        }
        val writer = writer(file, intervalMs = 25L, hook = hook)
        try {
            writer.writePcm16(ShortArray(2048))
            assertTrue(first.await(2, TimeUnit.SECONDS))
            Thread.sleep(150)
            assertEquals("idle writer must not keep syncing", 1, calls.get())
            writer.writePcm16(ShortArray(1024))
            assertTrue(second.await(2, TimeUnit.SECONDS))
            assertEquals(2, calls.get())
        } finally {
            writer.close()
        }
        assertEquals("close performs one final sync", 3, calls.get())
        assertEquals(3072, countFrames(file))
    }

    @Test
    fun closeWaitsForInFlightSyncThenSyncsAfterEndMarker() {
        val file = tempFile("close")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val lengths = CopyOnWriteArrayList<Long>()
        val hook: () -> Unit = {
            lengths.add(file.length())
            val n = calls.incrementAndGet()
            if (n == 1) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        val writer = writer(file, intervalMs = 20L, hook = hook)
        writer.writePcm16(ShortArray(1024) { 1 })
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val closed = CountDownLatch(1)
        val closer = Thread {
            writer.close()
            closed.countDown()
        }
        closer.start()
        assertFalse("close must wait for the in-flight fsync", closed.await(200, TimeUnit.MILLISECONDS))
        release.countDown()
        assertTrue(closed.await(3, TimeUnit.SECONDS))
        assertEquals("one background sync plus one final sync", 2, calls.get())
        val finalLength = file.length()
        assertEquals(finalLength, lengths.last())
        assertTrue("background sync ran before the end marker", lengths.first() < finalLength)
        assertEquals(1024, countFrames(file))
        assertEquals(1024L, SplgReader.countFrames(file))
    }

    @Test
    fun closeWithLongIntervalStillSyncsExactlyOnce() {
        val file = tempFile("long")
        val calls = AtomicInteger()
        val lengths = CopyOnWriteArrayList<Long>()
        val hook: () -> Unit = {
            lengths.add(file.length())
            calls.incrementAndGet()
        }
        val writer = writer(file, intervalMs = 60_000L, hook = hook)
        writer.writePcm16(ShortArray(4096))
        assertEquals("no periodic sync before the interval elapses", 0, calls.get())
        writer.close()
        assertEquals(1, calls.get())
        assertEquals(file.length(), lengths.last())
        assertEquals(4096, countFrames(file))
    }

    @Test
    fun flushSyncsOnlyWhenRequested() {
        val file = tempFile("flush")
        val calls = AtomicInteger()
        val lengths = CopyOnWriteArrayList<Long>()
        val hook: () -> Unit = {
            lengths.add(file.length())
            calls.incrementAndGet()
        }
        val writer = writer(file, intervalMs = 60_000L, hook = hook)
        try {
            writer.writePcm16(ShortArray(1500))
            assertEquals(0, calls.get())
            val before = file.length()
            writer.flush(sync = false)
            assertTrue("flush(false) still writes the pending block", file.length() > before)
            assertEquals(0, calls.get())
            writer.flush(sync = true)
            assertEquals("flush(true) syncs before returning", 1, calls.get())
            assertEquals(file.length(), lengths.last())
        } finally {
            writer.close()
        }
        assertEquals(2, calls.get())
        assertEquals(1500, countFrames(file))
    }

    @Test
    fun periodicSyncFailureIsSwallowedAndRetried() {
        val file = tempFile("fail")
        val retried = CountDownLatch(1)
        val calls = AtomicInteger()
        val hook: () -> Unit = {
            if (calls.incrementAndGet() <= 2) throw IOException("simulated fsync failure")
            retried.countDown()
        }
        val writer = writer(file, intervalMs = 20L, hook = hook)
        try {
            writer.writePcm16(ShortArray(1024))
            assertTrue("periodic sync should retry after failures", retried.await(3, TimeUnit.SECONDS))
            assertTrue(calls.get() >= 3)
            writer.writePcm16(ShortArray(1024))
        } finally {
            writer.close()
        }
        assertEquals(2048, countFrames(file))
    }

    @Test
    fun syncThreadIsDaemonNamedAndStopsOnClose() {
        val file = tempFile("thread")
        val ref = AtomicReference<Thread?>()
        val ran = CountDownLatch(1)
        val hook: () -> Unit = {
            ref.set(Thread.currentThread())
            ran.countDown()
        }
        val writer = writer(file, intervalMs = 20L, hook = hook)
        writer.writePcm16(ShortArray(1024))
        assertTrue(ran.await(2, TimeUnit.SECONDS))
        val thread = ref.get()!!
        assertTrue("sync thread must be daemon", thread.isDaemon)
        assertTrue(thread.name, thread.name.startsWith("splg-sync-"))
        assertTrue(thread.name, thread.name.endsWith(file.name))
        writer.close()
        thread.join(2000)
        assertFalse("sync thread must exit on close", thread.isAlive)
    }

    @Test
    fun repeatedWritersDoNotLeakThreads() {
        val threads = mutableListOf<Thread>()
        repeat(10) { i ->
            val file = tempFile("leak$i")
            val ref = AtomicReference<Thread?>()
            val ran = CountDownLatch(1)
            val hook: () -> Unit = {
                ref.set(Thread.currentThread())
                ran.countDown()
            }
            val writer = writer(file, intervalMs = 10L, hook = hook)
            var syncThread: Thread? = null
            try {
                writer.writePcm16(ShortArray(1024))
                assertTrue(ran.await(2, TimeUnit.SECONDS))
                // Capture before close(): the final sync hook runs on this thread.
                syncThread = ref.get()
            } finally {
                writer.close()
            }
            assertTrue(syncThread != null)
            assertTrue(syncThread!!.name, syncThread.name.startsWith("splg-sync-"))
            threads.add(syncThread)
        }
        for (thread in threads) {
            assertFalse("sync thread ${thread.name} leaked", thread.isAlive)
        }
    }

    @Test
    fun periodicSyncsNeverOverlapWithEachOtherOrClose() {
        val file = tempFile("overlap")
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val syncs = AtomicInteger()
        val hook: () -> Unit = {
            val now = active.incrementAndGet()
            maxActive.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                Thread.sleep(2)
            } finally {
                active.decrementAndGet()
            }
            syncs.incrementAndGet()
        }
        val writer = writer(file, intervalMs = 5L, hook = hook)
        try {
            repeat(60) { writer.writePcm16(ShortArray(1024) { it.toShort() }) }
            Thread.sleep(40)
        } finally {
            writer.close()
        }
        assertEquals("fsync sections must be serialized", 1, maxActive.get())
        assertTrue(syncs.get() >= 1)
        assertEquals(60L * 1024, SplgReader.countFrames(file))
        assertEquals(60 * 1024, countFrames(file))
    }
}
