package dev.spectralog.app

import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.LevelStats
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.SpectrumStatistics
import dev.spectralog.core.format.SplgWriter
import dev.spectralog.core.format.StatsCsvWriter
import java.io.Closeable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Maximum number of CSV rows waiting for the [SegmentWriter] CSV worker. */
internal const val CSV_ROW_QUEUE_CAPACITY = 64

/**
 * Writes the PCM and per-second CSV sidecars of a non-triggered capture,
 * rotating the pair when the configured frame or byte limit is reached.
 *
 * A hop is written and analyzed before [afterHop] decides whether to close the
 * segment. The next segment is opened lazily by the first hop that needs it,
 * so stopping exactly at a limit never creates an empty segment that could
 * evict the last valid recording from retention.
 *
 * CSV rows are expensive (peak search, noise floor, write and flush), so
 * [afterHop] only snapshots the row inputs on the caller thread and hands them
 * to a dedicated daemon worker. The queue is bounded by
 * [CSV_ROW_QUEUE_CAPACITY]: when the worker falls that far behind, the incoming
 * row is dropped and counted instead of blocking the capture thread. [close]
 * and segment rotation wait for the rows already enqueued before returning.
 */
internal class SegmentWriter(
    private val outputDir: File,
    private val rate: Int,
    limits: SegmentLimits?,
    private val saveCapture: Boolean,
    private val saveStats: Boolean,
    private val captureStartMs: Long,
    initialStem: String,
    private val uniqueStem: (prefix: String, atMs: Long) -> String,
    private val createWriter: (stem: String, startMs: Long) -> SplgWriter,
    private val createCsv: (File) -> StatsCsvWriter = { StatsCsvWriter(it) },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val onActiveOutputs: (Set<File>) -> Unit = {},
) : Closeable {
    private val rotation = limits?.let(::SegmentRotation)
    private val secondStats = LevelStats()
    private var writer: SplgWriter? = null
    private var csv: StatsCsvWriter? = null
    private var csvFile: File? = null
    private var segmentBaseFrames = 0L
    private var nextStartMs = captureStartMs
    private var startWallMs = captureStartMs
    private var lastCsvMs = 0L

    private val csvLock = ReentrantLock()
    private val csvNotEmpty = csvLock.newCondition()
    private val csvQueue = ArrayDeque<CsvJob>()
    private var csvWorker: Thread? = null
    private var csvWorkerStopping = false
    private var closed = false

    /** CSV rows dropped because the worker queue was full. */
    internal var droppedCsvRows: Long = 0L
        private set

    /** CSV rows whose calculation or write failed on the worker thread. */
    internal var failedCsvRows: Long = 0L
        private set

    init {
        require(saveCapture || saveStats) { "nothing to write" }
        if (saveCapture) {
            openSegment(initialStem, captureStartMs)
        } else {
            val file = File(outputDir, "$initialStem.csv")
            csv = createCsv(file)
            csvFile = file
            startWallMs = captureStartMs
            publishActiveOutputs()
        }
    }

    fun writePcm16(samples: ShortArray) {
        if (!saveCapture) return
        val current = writer ?: openNextSegment()
        current.writePcm16(samples)
    }

    /**
     * Consumes one hop for the CSV statistics, enqueues any due CSV row and
     * rotates only when the current segment reaches its limit.
     *
     * [frame] is evaluated only when a CSV row is actually due. Returning null
     * means the analysis window is not ready yet; the partial second is kept
     * for the next hop, or discarded if the segment rotates at this boundary.
     * The row timestamp is sampled here on the capture thread, not on the
     * worker that eventually writes it.
     */
    fun afterHop(
        normalized: FloatArray,
        nowElapsedMs: Long,
        frame: () -> SpectrumFrame?,
    ) {
        // RMS/peak accumulation is consumed only by CSV rows. SPLG-only
        // recording still calls afterHop for its segment rotation boundary.
        if (saveStats) secondStats.addNormalized(normalized)
        writeCsvIfDue(nowElapsedMs, frame)
        rotateIfDue(nowElapsedMs)
    }

    /**
     * Value variant of [afterHop] for paths that already have their frame.
     *
     * The capturing `frame` lambda overloading [afterHop] is allocated on
     * every hop by the live capture worker even though it is only invoked once
     * per CSV row. Passing the frame value avoids that per-hop allocation; a
     * null frame keeps the old lazy semantics (no row, partial second kept or
     * discarded at rotation). [afterHop] with a lambda stays for record-only
     * capture, whose frame must still be computed lazily only when due.
     */
    fun afterHop(
        normalized: FloatArray,
        nowElapsedMs: Long,
        frame: SpectrumFrame?,
    ) {
        if (saveStats) secondStats.addNormalized(normalized)
        writeCsvIfDue(nowElapsedMs, frame)
        rotateIfDue(nowElapsedMs)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { writer?.close() }
        writer = null
        closeCsv()
        stopCsvWorker()
        publishActiveOutputs()
    }

    private fun rotateIfDue(nowElapsedMs: Long) {
        val current = writer ?: return
        val rotation = rotation ?: return
        if (!rotation.shouldRotate(current.framesWritten, current.bytesWritten)) return

        // Waits until the worker has closed this segment's CSV so retention
        // can delete the old sidecar without racing an open writer.
        closeCsv()
        if (saveStats) {
            // Start the next CSV at the same boundary as the next segment
            // instead of carrying a partial row across the split.
            secondStats.takeSnapshot()
            lastCsvMs = nowElapsedMs
        }
        current.close()
        writer = null
        rotation.onClosed(current.file)
        publishActiveOutputs()
        segmentBaseFrames += current.framesWritten
        nextStartMs = captureStartMs + segmentBaseFrames * 1000L / rate
    }

    private fun openNextSegment(): SplgWriter {
        val startMs = nextStartMs
        val nextStem = uniqueStem("capture", startMs)
        openSegment(nextStem, startMs)
        return writer!!
    }

    private fun openSegment(stem: String, startMs: Long) {
        var newWriter: SplgWriter? = null
        var newCsv: StatsCsvWriter? = null
        try {
            newWriter = createWriter(stem, startMs)
            val newCsvFile = if (saveStats) File(outputDir, "$stem.csv") else null
            newCsv = if (newCsvFile != null) createCsv(newCsvFile) else null
            rotation?.onOpened(newWriter.file)
            writer = newWriter
            csv = newCsv
            csvFile = newCsvFile
            startWallMs = startMs
            publishActiveOutputs()
        } catch (t: Throwable) {
            runCatching { newCsv?.close() }
            runCatching { newWriter?.close() }
            runCatching { File(outputDir, "$stem.splg").delete() }
            runCatching { File(outputDir, "$stem.csv").delete() }
            publishActiveOutputs()
            throw t
        }
    }

    /**
     * Closes the active CSV after every row already queued for it has been
     * written. Called from the capture thread on rotation and on [close];
     * returns only after the writer is flushed and closed.
     */
    private fun closeCsv() {
        val current = csv ?: return
        csv = null
        csvFile = null
        if (csvWorker == null) {
            runCatching { current.close() }
            return
        }
        val done = CountDownLatch(1)
        if (!enqueueCsv(CloseCsvJob(current, done))) {
            runCatching { current.close() }
            return
        }
        awaitLatch(done)
    }

    private fun stopCsvWorker() {
        val worker = csvLock.withLock {
            val current = csvWorker ?: return
            csvWorkerStopping = true
            csvNotEmpty.signalAll()
            current
        }
        var interrupted = false
        while (worker.isAlive) {
            try {
                worker.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun publishActiveOutputs() {
        val active = ArrayList<File>(2)
        writer?.file?.let { active.add(it) }
        csvFile?.let { active.add(it) }
        onActiveOutputs(active.toSet())
    }

    private fun writeCsvIfDue(nowElapsedMs: Long, frame: () -> SpectrumFrame?) {
        if (!saveStats || closed || nowElapsedMs - lastCsvMs < 1000L) return
        val out = csv ?: return
        val currentFrame = frame() ?: return
        enqueueCsvRow(out, currentFrame, nowElapsedMs)
    }

    private fun writeCsvIfDue(nowElapsedMs: Long, frame: SpectrumFrame?) {
        if (!saveStats || closed || nowElapsedMs - lastCsvMs < 1000L) return
        val out = csv ?: return
        val currentFrame = frame ?: return
        enqueueCsvRow(out, currentFrame, nowElapsedMs)
    }

    private fun enqueueCsvRow(out: StatsCsvWriter, currentFrame: SpectrumFrame, nowElapsedMs: Long) {
        lastCsvMs = nowElapsedMs
        val second = secondStats.takeSnapshot()
        val row = CsvRowJob(
            writer = out,
            frame = currentFrame,
            second = second,
            timestampMs = wallClockMs() - startWallMs,
        )
        enqueueCsv(row)
    }

    private fun writeCsvRow(
        csv: StatsCsvWriter,
        frame: SpectrumFrame,
        second: LevelSnapshot,
        timestampMs: Long,
    ) {
        val peaks = PeakDetector.findPeaks(
            frame,
            minHz = 40f,
            maxHz = rate / 2f,
            maxPeaks = 1,
        )
        csv.write(
            timestampMs = timestampMs,
            rmsDb = second.rmsDb,
            peakDb = second.peakDb,
            noiseFloorDb = SpectrumStatistics.noiseFloorDb(frame, 40f, rate / 2f),
            peakFrequencyHz = peaks.firstOrNull()?.frequencyHz ?: 0f,
            peakDbAtFrequency = peaks.firstOrNull()?.db ?: -160f,
        )
    }

    /**
     * Enqueues a job without blocking. Rows are dropped when the queue is full
     * so a stalled disk never stalls the capture thread; close jobs bypass the
     * limit because at most one is outstanding and a dropped close would leak
     * the file handle.
     */
    private fun enqueueCsv(job: CsvJob): Boolean {
        csvLock.withLock {
            if (csvWorkerStopping) return false
            if (job !is CloseCsvJob && csvQueue.size >= CSV_ROW_QUEUE_CAPACITY) {
                droppedCsvRows++
                return false
            }
            csvQueue.addLast(job)
            if (csvWorker == null) {
                csvWorker = Thread(::runCsvLoop, "segment-csv-writer").apply {
                    isDaemon = true
                    start()
                }
            }
            csvNotEmpty.signalAll()
            return true
        }
    }

    private fun runCsvLoop() {
        while (true) {
            val job = csvLock.withLock {
                while (csvQueue.isEmpty() && !csvWorkerStopping) {
                    try {
                        csvNotEmpty.await()
                    } catch (_: InterruptedException) {
                        // Re-check the queue; the worker is only stopped with
                        // csvWorkerStopping, never by interruption.
                    }
                }
                if (csvQueue.isEmpty()) return
                csvQueue.removeFirst()
            }
            when (job) {
                is CsvRowJob -> {
                    runCatching {
                        writeCsvRow(job.writer, job.frame, job.second, job.timestampMs)
                    }.onFailure {
                        failedCsvRows++
                    }
                }
                is CloseCsvJob -> {
                    runCatching { job.writer.close() }
                    job.done?.countDown()
                }
            }
        }
    }

    private fun awaitLatch(done: CountDownLatch) {
        var interrupted = false
        while (true) {
            try {
                done.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }
}

private sealed interface CsvJob

private class CsvRowJob(
    val writer: StatsCsvWriter,
    val frame: SpectrumFrame,
    val second: LevelSnapshot,
    val timestampMs: Long,
) : CsvJob

private class CloseCsvJob(
    val writer: StatsCsvWriter,
    val done: CountDownLatch?,
) : CsvJob
