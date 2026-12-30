package dev.spectralog.core.format

import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.Locale

/**
 * Per-second capture statistics. Flushed every line so a crash loses at most
 * the current second.
 *
 * Open for test doubles that simulate slow or failing storage.
 */
open class StatsCsvWriter(file: File) : Closeable {
    private val writer = BufferedWriter(OutputStreamWriter(FileOutputStream(file, false), Charsets.UTF_8), 8192)

    init {
        writer.write("timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db")
        writer.newLine()
        writer.flush()
    }

    open fun write(
        timestampMs: Long,
        rmsDb: Float,
        peakDb: Float,
        noiseFloorDb: Float,
        peakFrequencyHz: Float,
        peakDbAtFrequency: Float,
    ) {
        writer.write(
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
        writer.newLine()
        writer.flush()
    }

    override fun close() {
        writer.flush()
        writer.close()
    }
}
