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

/**
 * Writes the PCM and per-second CSV sidecars of a non-triggered capture,
 * rotating the pair when the configured frame or byte limit is reached.
 *
 * A hop is written and analyzed before [afterHop] decides whether to close the
 * segment. The next segment is opened lazily by the first hop that needs it,
 * so stopping exactly at a limit never creates an empty segment that could
 * evict the last valid recording from retention.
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
     * Consumes one hop for the CSV statistics, writes any due CSV row and
     * rotates only when the current segment reaches its limit.
     *
     * [frame] is evaluated only when a CSV row is actually due. Returning null
     * means the analysis window is not ready yet; the partial second is kept
     * for the next hop, or discarded if the segment rotates at this boundary.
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

    override fun close() {
        runCatching { writer?.close() }
        writer = null
        runCatching { csv?.close() }
        csv = null
        csvFile = null
        publishActiveOutputs()
    }

    private fun rotateIfDue(nowElapsedMs: Long) {
        val current = writer ?: return
        val rotation = rotation ?: return
        if (!rotation.shouldRotate(current.framesWritten, current.bytesWritten)) return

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
        try {
            newWriter = createWriter(stem, startMs)
            val newCsvFile = if (saveStats) File(outputDir, "$stem.csv") else null
            val newCsv = if (newCsvFile != null) createCsv(newCsvFile) else null
            rotation?.onOpened(newWriter.file)
            writer = newWriter
            csv = newCsv
            csvFile = newCsvFile
            startWallMs = startMs
            publishActiveOutputs()
        } catch (t: Throwable) {
            runCatching { newWriter?.close() }
            runCatching { File(outputDir, "$stem.splg").delete() }
            runCatching { File(outputDir, "$stem.csv").delete() }
            publishActiveOutputs()
            throw t
        }
    }

    private fun closeCsv() {
        runCatching { csv?.close() }
        csv = null
        csvFile = null
    }

    private fun publishActiveOutputs() {
        val active = ArrayList<File>(2)
        writer?.file?.let { active.add(it) }
        csvFile?.let { active.add(it) }
        onActiveOutputs(active.toSet())
    }

    private fun writeCsvIfDue(nowElapsedMs: Long, frame: () -> SpectrumFrame?) {
        if (!saveStats || nowElapsedMs - lastCsvMs < 1000L) return
        val out = csv ?: return
        val currentFrame = frame() ?: return
        lastCsvMs = nowElapsedMs
        val second = secondStats.takeSnapshot()
        writeCsvRow(out, currentFrame, second)
    }

    private fun writeCsvRow(
        csv: StatsCsvWriter,
        frame: SpectrumFrame,
        second: LevelSnapshot,
    ) {
        val peaks = PeakDetector.findPeaks(
            frame,
            minHz = 40f,
            maxHz = rate / 2f,
            maxPeaks = 1,
        )
        csv.write(
            timestampMs = wallClockMs() - startWallMs,
            rmsDb = second.rmsDb,
            peakDb = second.peakDb,
            noiseFloorDb = SpectrumStatistics.noiseFloorDb(frame, 40f, rate / 2f),
            peakFrequencyHz = peaks.firstOrNull()?.frequencyHz ?: 0f,
            peakDbAtFrequency = peaks.firstOrNull()?.db ?: -160f,
        )
    }
}
