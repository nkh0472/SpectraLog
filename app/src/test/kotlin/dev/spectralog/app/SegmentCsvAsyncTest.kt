package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.format.SplgWriter
import dev.spectralog.core.format.StatsCsvWriter
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the off-thread CSV worker of [SegmentWriter]: a slow disk must never
 * stall the capture thread, rows keep their capture-time timestamps and file
 * order, and close/rotation wait for everything already queued.
 */
class SegmentCsvAsyncTest {
    private val dir: File = java.nio.file.Files.createTempDirectory("spectralog-csv-async").toFile()

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    @Test(timeout = 15_000)
    fun blockedCsvWriteDoesNotBlockAfterHop() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var csvWriter: TestCsvWriter? = null
        var elapsedMs = 0L
        val segments = newCsvOnlySegment(
            createCsv = { file ->
                TestCsvWriter(
                    file,
                    blockFirstWrite = {
                        entered.countDown()
                        release.await()
                    },
                ).also { csvWriter = it }
            },
            wallClockMs = { CAPTURE_START_MS + elapsedMs },
        )

        elapsedMs = 1000
        segments.afterHop(FloatArray(HOP), 1000) { frame(1000) }
        assertTrue("worker must pick up the first row", entered.await(5, TimeUnit.SECONDS))
        assertTrue("row is still blocked in storage", csvWriter!!.rows.isEmpty())
        val worker = Thread.getAllStackTraces().keys.firstOrNull { it.name == CSV_WORKER_NAME }
        assertTrue("CSV worker must exist while rows are pending", worker != null)
        assertTrue("CSV worker must be a daemon thread", worker!!.isDaemon)

        // The capture thread keeps queueing rows while the worker is stuck.
        elapsedMs = 2000
        segments.afterHop(FloatArray(HOP), 2000) { frame(2000) }
        elapsedMs = 3000
        segments.afterHop(FloatArray(HOP), 3000) { frame(3000) }
        assertTrue(csvWriter!!.rows.isEmpty())

        // Timestamps were sampled at enqueue time, not when close finally writes.
        elapsedMs = 999_000
        release.countDown()
        segments.close()

        assertEquals(
            listOf("1000", "2000", "3000"),
            csvWriter!!.rows.map { it.substringBefore(',') },
        )
        assertTrue(csvWriter.closeCalled.get())
    }

    @Test(timeout = 15_000)
    fun queuedRowsKeepOriginalFormatOrderAndCaptureTimestamps() {
        var csvWriter: TestCsvWriter? = null
        var frameCalls = 0
        var elapsedMs = 0L
        val segments = newCsvOnlySegment(
            createCsv = { file -> TestCsvWriter(file).also { csvWriter = it } },
            wallClockMs = { CAPTURE_START_MS + elapsedMs },
        )
        fun hop(atMs: Long, fill: Float = 0f) {
            elapsedMs = atMs
            segments.afterHop(FloatArray(HOP) { fill }, atMs) {
                frameCalls++
                frame(atMs)
            }
        }

        hop(500) // not due: frame() is not evaluated
        hop(1000)
        hop(1999) // 999 ms after the last row: still not due
        hop(2000, fill = 1f)
        hop(3000)
        assertEquals(3, frameCalls)
        segments.close()

        val lines = File(dir, "capture.csv").readLines().filter { it.isNotBlank() }
        assertEquals(
            "timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db",
            lines.first(),
        )
        val rows = lines.drop(1)
        assertEquals(3, rows.size)
        assertEquals(listOf("1000", "2000", "3000"), rows.map { it.substringBefore(',') })
        rows.forEach { assertEquals(6, it.split(',').size) }
        // The worker recorded exactly what reached the file, in the same order.
        assertEquals(rows, csvWriter!!.rows)
        // The second row folds the silent 1999 ms hop and the full-scale 2000 ms
        // hop: half the power plus a full-scale peak.
        val fullScale = rows[1].split(',')
        assertEquals(-3.01f, fullScale[1].toFloat(), 0.02f)
        assertEquals(0f, fullScale[2].toFloat(), 0.01f)
    }

    @Test(timeout = 20_000)
    fun fullQueueDropsNewRowsInsteadOfBlockingCapture() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var csvWriter: TestCsvWriter? = null
        var elapsedMs = 0L
        val segments = newCsvOnlySegment(
            createCsv = { file ->
                TestCsvWriter(
                    file,
                    blockFirstWrite = {
                        entered.countDown()
                        release.await()
                    },
                ).also { csvWriter = it }
            },
            wallClockMs = { CAPTURE_START_MS + elapsedMs },
        )

        elapsedMs = 1000
        segments.afterHop(FloatArray(HOP), elapsedMs) { frame(elapsedMs) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        // Fill the bounded queue exactly, then overflow it by two rows.
        repeat(CSV_ROW_QUEUE_CAPACITY) { index ->
            elapsedMs = 2000L + index * 1000L
            segments.afterHop(FloatArray(HOP), elapsedMs) { frame(elapsedMs) }
        }
        assertEquals(0L, segments.droppedCsvRows)
        repeat(2) { index ->
            elapsedMs = 2000L + (CSV_ROW_QUEUE_CAPACITY + index) * 1000L
            segments.afterHop(FloatArray(HOP), elapsedMs) { frame(elapsedMs) }
        }
        assertEquals(2L, segments.droppedCsvRows)
        assertTrue("nothing may reach storage while the worker is blocked", csvWriter!!.rows.isEmpty())

        release.countDown()
        segments.close()

        val accepted = 1 + CSV_ROW_QUEUE_CAPACITY
        val rows = csvWriter!!.rows
        assertEquals(accepted, rows.size)
        assertEquals(
            (1..accepted).map { (it * 1000).toString() },
            rows.map { it.substringBefore(',') },
        )
    }

    @Test(timeout = 15_000)
    fun closeWaitsForInFlightAndQueuedRowsThenFlushesCsv() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var csvWriter: TestCsvWriter? = null
        var elapsedMs = 0L
        val segments = newCsvOnlySegment(
            createCsv = { file ->
                TestCsvWriter(
                    file,
                    blockFirstWrite = {
                        entered.countDown()
                        release.await()
                    },
                ).also { csvWriter = it }
            },
            wallClockMs = { CAPTURE_START_MS + elapsedMs },
        )

        repeat(3) { index ->
            elapsedMs = (index + 1) * 1000L
            segments.afterHop(FloatArray(HOP), elapsedMs) { frame(elapsedMs) }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        val closer = Thread { segments.close() }
        closer.start()
        closer.join(300)
        assertTrue("close must wait for pending CSV rows", closer.isAlive)
        assertTrue(csvWriter!!.rows.isEmpty())

        release.countDown()
        closer.join(10_000)
        assertFalse(closer.isAlive)
        assertEquals(
            listOf("1000", "2000", "3000"),
            csvWriter.rows.map { it.substringBefore(',') },
        )
        assertTrue(csvWriter.closeCalled.get())
    }

    @Test(timeout = 15_000)
    fun workerWriteFailureDoesNotPropagateAndLaterRowsContinue() {
        var csvWriter: TestCsvWriter? = null
        var elapsedMs = 0L
        val segments = newCsvOnlySegment(
            createCsv = { file -> TestCsvWriter(file, failOnCall = 2).also { csvWriter = it } },
            wallClockMs = { CAPTURE_START_MS + elapsedMs },
        )

        repeat(3) { index ->
            elapsedMs = (index + 1) * 1000L
            segments.afterHop(FloatArray(HOP), elapsedMs) { frame(elapsedMs) }
        }
        segments.close()

        assertEquals(1L, segments.failedCsvRows)
        assertEquals(
            listOf("1000", "3000"),
            csvWriter!!.rows.map { it.substringBefore(',') },
        )
        assertTrue(csvWriter.closeCalled.get())
        val lines = File(dir, "capture.csv").readLines().filter { it.isNotBlank() }
        assertEquals(3, lines.size) // header + surviving rows
    }

    @Test(timeout = 15_000)
    fun workerCloseFailureDoesNotPropagateToCaptureThread() {
        var csvWriter: TestCsvWriter? = null
        val segments = newCsvOnlySegment(
            createCsv = { file -> TestCsvWriter(file, throwOnClose = true).also { csvWriter = it } },
            wallClockMs = { CAPTURE_START_MS + 1000 },
        )
        segments.afterHop(FloatArray(HOP), 1000) { frame(1000) }
        segments.close() // must not throw
        assertTrue(csvWriter!!.closeCalled.get())
        // The handle is still closed even though close() reported an error.
        assertTrue(File(dir, "capture.csv").delete())
    }

    @Test(timeout = 15_000)
    fun valueOverloadQueuesRowsAndKeepsLazyNullSemantics() {
        var csvWriter: TestCsvWriter? = null
        var elapsedMs = 0L
        val segments = newCsvOnlySegment(
            createCsv = { file -> TestCsvWriter(file).also { csvWriter = it } },
            wallClockMs = { CAPTURE_START_MS + elapsedMs },
        )

        elapsedMs = 500
        segments.afterHop(FloatArray(HOP), 500, frame(500))
        elapsedMs = 1000
        segments.afterHop(FloatArray(HOP), 1000, frame(1000))
        // A null frame means "not ready yet": no row, and the partial second
        // is carried over instead of advancing the CSV boundary.
        elapsedMs = 2000
        segments.afterHop(FloatArray(HOP), 2000, null)
        elapsedMs = 3000
        segments.afterHop(FloatArray(HOP), 3000, frame(3000))
        segments.close()

        assertEquals(
            listOf("1000", "3000"),
            csvWriter!!.rows.map { it.substringBefore(',') },
        )
        assertEquals(0L, segments.droppedCsvRows)
    }

    @Test(timeout = 15_000)
    fun closeReleasesCsvHandleAndEndsWorkerThread() {
        var csvWriter: TestCsvWriter? = null
        val segments = newCsvOnlySegment(
            createCsv = { file -> TestCsvWriter(file).also { csvWriter = it } },
            wallClockMs = { CAPTURE_START_MS + 1000 },
        )
        segments.afterHop(FloatArray(HOP), 1000) { frame(1000) }
        segments.close()
        segments.close() // idempotent

        assertTrue(csvWriter!!.closeCalled.get())
        assertTrue("CSV file handle must be released by close", File(dir, "capture.csv").delete())
        assertTrue(
            "CSV worker thread must exit when the capture closes",
            Thread.getAllStackTraces().keys.none { it.name == CSV_WORKER_NAME && it.isAlive },
        )
        assertEquals(0L, segments.droppedCsvRows)
        assertEquals(0L, segments.failedCsvRows)
    }

    @Test(timeout = 15_000)
    fun rotationWaitsForQueuedCsvRowsBeforeClosingTheOldSidecar() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writers = CopyOnWriteArrayList<TestCsvWriter>()
        val wallClock = AtomicLong(CAPTURE_START_MS)
        val segments = SegmentWriter(
            outputDir = dir,
            rate = RATE,
            limits = SegmentLimits(maxFrames = 2L * HOP, keepCount = 2),
            saveCapture = true,
            saveStats = true,
            captureStartMs = CAPTURE_START_MS,
            initialStem = "capture-0",
            uniqueStem = { prefix, atMs -> "$prefix-${atMs - CAPTURE_START_MS}" },
            createWriter = { stem, startMs ->
                SplgWriter(
                    file = File(dir, "$stem.splg"),
                    sampleRate = RATE,
                    blockFrames = HOP,
                    startTimeMillis = startMs,
                    syncIntervalMs = 60_000L,
                )
            },
            createCsv = { file ->
                TestCsvWriter(
                    file,
                    blockFirstWrite = {
                        entered.countDown()
                        release.await()
                    },
                ).also { writers += it }
            },
            wallClockMs = { wallClock.get() },
        )

        try {
            // hop 1 at 1000 ms: the row is queued and the worker blocks on its write.
            segments.writePcm16(ShortArray(HOP))
            wallClock.set(CAPTURE_START_MS + 1000)
            segments.afterHop(FloatArray(HOP), 1000) { frame(1000) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            // hop 2 reaches the frame limit; rotation must wait for the row(s)
            // queued for the old sidecar instead of dropping or leaking them.
            segments.writePcm16(ShortArray(HOP))
            wallClock.set(CAPTURE_START_MS + 2000)
            var rotated = false
            val rotator = Thread {
                segments.afterHop(FloatArray(HOP), 2000) { frame(2000) }
                rotated = true
            }
            rotator.start()
            rotator.join(300)
            assertFalse("rotation must wait for the queued CSV row", rotated)

            release.countDown()
            rotator.join(10_000)
            assertTrue(rotated)

            // The next hop opens the next segment with its own fresh CSV sidecar.
            segments.writePcm16(ShortArray(HOP))
            wallClock.set(CAPTURE_START_MS + 3000)
            segments.afterHop(FloatArray(HOP), 3000) { frame(3000) }
        } finally {
            release.countDown()
            segments.close()
        }

        assertEquals(2, writers.size)
        assertEquals(listOf("1000", "2000"), writers[0].rows.map { it.substringBefore(',') })
        assertTrue(writers[0].closeCalled.get())
        assertEquals(listOf("1000"), writers[1].rows.map { it.substringBefore(',') })
        assertEquals(0L, segments.droppedCsvRows)
        assertEquals(0L, segments.failedCsvRows)
    }

    private fun newCsvOnlySegment(
        createCsv: (File) -> StatsCsvWriter,
        wallClockMs: () -> Long,
    ): SegmentWriter = SegmentWriter(
        outputDir = dir,
        rate = RATE,
        limits = null,
        saveCapture = false,
        saveStats = true,
        captureStartMs = CAPTURE_START_MS,
        initialStem = "capture",
        uniqueStem = { prefix, _ -> prefix },
        createWriter = { _, _ -> error("CSV-only recording must not create a capture writer") },
        createCsv = createCsv,
        wallClockMs = wallClockMs,
    )

    private fun frame(elapsedMs: Long): SpectrumFrame {
        val bins = FloatArray(17) { -100f }
        bins[14] = -20f
        return SpectrumFrame(
            sampleRate = RATE,
            fftSize = 32,
            binsDb = bins,
            timestampMs = CAPTURE_START_MS + elapsedMs,
        )
    }

    private class TestCsvWriter(
        file: File,
        private val blockFirstWrite: (() -> Unit)? = null,
        private val failOnCall: Int = -1,
        private val throwOnClose: Boolean = false,
    ) : StatsCsvWriter(file) {
        val rows = CopyOnWriteArrayList<String>()
        val closeCalled = AtomicBoolean(false)
        private val calls = AtomicInteger(0)

        override fun write(
            timestampMs: Long,
            rmsDb: Float,
            peakDb: Float,
            noiseFloorDb: Float,
            peakFrequencyHz: Float,
            peakDbAtFrequency: Float,
        ) {
            val call = calls.incrementAndGet()
            if (call == 1) blockFirstWrite?.invoke()
            if (call == failOnCall) throw IOException("simulated CSV write failure")
            super.write(timestampMs, rmsDb, peakDb, noiseFloorDb, peakFrequencyHz, peakDbAtFrequency)
            rows.add(
                String.format(
                    Locale.US,
                    "%d,%.2f,%.2f,%.2f,%.2f,%.2f",
                    timestampMs,
                    rmsDb,
                    peakDb,
                    noiseFloorDb,
                    peakFrequencyHz,
                    peakDbAtFrequency,
                ),
            )
        }

        override fun close() {
            closeCalled.set(true)
            if (throwOnClose) {
                super.close()
                throw IOException("simulated CSV close failure after the handle was closed")
            }
            super.close()
        }
    }

    private companion object {
        const val RATE = 100
        const val HOP = 100
        const val CAPTURE_START_MS = 1_000_000L
        const val CSV_WORKER_NAME = "segment-csv-writer"
    }
}
