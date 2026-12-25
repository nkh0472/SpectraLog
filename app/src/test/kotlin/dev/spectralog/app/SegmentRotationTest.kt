package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files

class SegmentRotationTest {
    @Test
    fun disabledLimitsNeverRotate() {
        val rotation = SegmentRotation(SegmentLimits())

        assertFalse(rotation.shouldRotate(1_000_000L, 1_000_000_000L))
    }

    @Test
    fun rotatesAtFrameLimit() {
        val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L))

        assertFalse(rotation.shouldRotate(99L, 0L))
        assertTrue(rotation.shouldRotate(100L, 0L))
    }

    @Test
    fun rotatesAtByteLimit() {
        val rotation = SegmentRotation(SegmentLimits(maxBytes = 4096L))

        assertFalse(rotation.shouldRotate(0L, 4095L))
        assertTrue(rotation.shouldRotate(0L, 4096L))
    }

    @Test
    fun whicheverLimitIsReachedFirstRotates() {
        val rotation = SegmentRotation(
            SegmentLimits(maxFrames = 100L, maxBytes = 4096L, keepCount = 3),
        )

        assertTrue(rotation.shouldRotate(100L, 100L))
        assertTrue(rotation.shouldRotate(1L, 4096L))
    }

    @Test
    fun retentionDeletesOldestCompletedButNeverCurrent() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val b = tempFile(dir, "b.splg")
            val c = tempFile(dir, "c.splg")
            val d = tempFile(dir, "d.splg")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 2))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)
            rotation.onClosed(b)
            rotation.onOpened(c)
            assertFalse(a.exists())
            assertTrue(b.exists())
            assertTrue(c.exists())
            assertEquals(c, rotation.currentFile)

            rotation.onClosed(c)
            rotation.onOpened(d)
            assertFalse(b.exists())
            assertTrue(c.exists())
            assertTrue(d.exists())
            assertEquals(d, rotation.currentFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun zeroRetentionKeepsAllSegments() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val b = tempFile(dir, "b.splg")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 0))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)

            assertTrue(a.exists())
            assertTrue(b.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun retentionOfOneKeepsOnlyCurrentSegment() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val b = tempFile(dir, "b.splg")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 1))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)

            assertFalse(a.exists())
            assertTrue(b.exists())
            assertEquals(b, rotation.currentFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun retentionDeletesMatchingCsvSidecar() {
        val dir = Files.createTempDirectory("segments").toFile()
        try {
            val a = tempFile(dir, "a.splg")
            val aCsv = tempFile(dir, "a.csv")
            val b = tempFile(dir, "b.splg")
            val bCsv = tempFile(dir, "b.csv")
            val rotation = SegmentRotation(SegmentLimits(maxFrames = 100L, keepCount = 1))

            rotation.onOpened(a)
            rotation.onClosed(a)
            rotation.onOpened(b)

            assertFalse(a.exists())
            assertFalse(aCsv.exists())
            assertTrue(b.exists())
            assertTrue(bCsv.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writerOrderDurationLimitRotatesAfterThreeHops() {
        assertWriterOrder(SegmentLimits(maxFrames = 3L * HOP, keepCount = 2))
    }

    @Test
    fun writerOrderByteLimitRotatesAfterThreeHops() {
        // 32-byte header + three (16-byte block header + 200-byte PCM) blocks.
        assertWriterOrder(SegmentLimits(maxBytes = 680L, keepCount = 2))
    }

    @Test
    fun writerOrderSimultaneousLimitsRotateAfterThreeHops() {
        assertWriterOrder(
            SegmentLimits(maxFrames = 3L * HOP, maxBytes = 680L, keepCount = 2),
        )
    }

    @Test
    fun boundaryDropsPartialSecondWithoutWritingARow() {
        val dir = Files.createTempDirectory("segment-writer-partial").toFile()
        val hop = 50
        val silence = ShortArray(hop)
        val impulse = ShortArray(hop).also { it[3] = 32767 }
        val harness = CaptureHarness(
            dir,
            SegmentLimits(maxFrames = 3L * hop, keepCount = 2),
            blockFrames = hop,
        )
        try {
            harness.hop(silence, 500)
            harness.hop(silence, 1_000)
            harness.hop(impulse, 1_500)
            harness.hop(silence, 2_000)
            harness.hop(silence, 2_500)
        } finally {
            harness.close()
        }
        try {
            val firstRows = csvRows(File(dir, "capture-0.csv"))
            val secondRows = csvRows(File(dir, "capture-1500.csv"))
            assertEquals(1, firstRows.size)
            assertEquals("1000", firstRows[0][0])
            assertEquals(1, secondRows.size)
            assertEquals("1000", secondRows[0][0])
            assertEquals("partial second leaked into next segment", "-160.00", secondRows[0][2])
            assertArrayEquals(
                concat(silence, silence, impulse),
                readPcm(File(dir, "capture-0.splg")),
            )
            assertArrayEquals(concat(silence, silence), readPcm(File(dir, "capture-1500.splg")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stoppingAtLimitKeepsOnlyValidRecordingWithRetentionOne() {
        val dir = Files.createTempDirectory("segment-writer-stop").toFile()
        val harness = CaptureHarness(
            dir,
            SegmentLimits(maxFrames = 3L * HOP, keepCount = 1),
        )
        try {
            harness.hop(ShortArray(HOP), 1_000)
            harness.hop(ShortArray(HOP), 2_000)
            harness.hop(ShortArray(HOP).also { it[4] = 32767 }, 3_000)
        } finally {
            harness.close()
        }
        try {
            val splgFiles = dir.listFiles { file -> file.extension == "splg" }.orEmpty()
            assertEquals(1, splgFiles.size)
            assertEquals("capture-0.splg", splgFiles[0].name)
            assertEquals(3 * HOP, readPcm(splgFiles[0]).size)
            assertEquals(3, csvRows(File(dir, "capture-0.csv")).size)
            assertFalse(File(dir, "capture-3000.splg").exists())
            assertFalse(File(dir, "capture-3000.csv").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun retentionOfOneKeepsNewNonEmptySegmentWhenRotationContinues() {
        val dir = Files.createTempDirectory("segment-writer-retain").toFile()
        val harness = CaptureHarness(
            dir,
            SegmentLimits(maxFrames = 3L * HOP, keepCount = 1),
        )
        val silence = ShortArray(HOP)
        try {
            harness.hop(silence, 1_000)
            harness.hop(silence, 2_000)
            harness.hop(ShortArray(HOP).also { it[7] = 32767 }, 3_000)
            harness.hop(silence, 4_000)
        } finally {
            harness.close()
        }
        try {
            assertEquals(
                listOf("capture-3000.splg"),
                dir.listFiles { file -> file.extension == "splg" }!!.map { it.name },
            )
            assertArrayEquals(silence, readPcm(File(dir, "capture-3000.splg")))
            val rows = csvRows(File(dir, "capture-3000.csv"))
            assertEquals(1, rows.size)
            assertEquals("1000", rows[0][0])
            assertEquals("-160.00", rows[0][2])
            assertFalse(File(dir, "capture-0.csv").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failureToOpenNextSegmentKeepsPreviousRecording() {
        val dir = Files.createTempDirectory("segment-writer-failure").toFile()
        var calls = 0
        val harness = CaptureHarness(
            dir,
            SegmentLimits(maxFrames = 3L * HOP, keepCount = 1),
        ) { _, startMs, file ->
            calls++
            if (calls > 1) throw IOException("cannot open next segment")
            SplgWriter(
                file = file,
                sampleRate = RATE,
                blockFrames = HOP,
                startTimeMillis = startMs,
            )
        }
        val silence = ShortArray(HOP)
        try {
            harness.hop(silence, 1_000)
            harness.hop(silence, 2_000)
            harness.hop(silence, 3_000)
            assertEquals("next segment must not open at the limit", 1, calls)
            assertThrows(IOException::class.java) {
                harness.writePcm16(silence)
            }
        } finally {
            harness.close()
        }
        try {
            val splgFiles = dir.listFiles { file -> file.extension == "splg" }.orEmpty()
            assertEquals(1, splgFiles.size)
            assertEquals("capture-0.splg", splgFiles[0].name)
            assertEquals(3 * HOP, readPcm(splgFiles[0]).size)
            assertEquals(3, csvRows(File(dir, "capture-0.csv")).size)
            assertFalse(File(dir, "capture-3000.splg").exists())
            assertFalse(File(dir, "capture-3000.csv").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun activeOutputsFollowTheOpenSegmentAndItsCsvSidecar() {
        val dir = Files.createTempDirectory("segment-active-outputs").toFile()
        val harness = CaptureHarness(
            dir,
            SegmentLimits(maxFrames = 3L * HOP, keepCount = 2),
        )
        val silence = ShortArray(HOP)
        try {
            assertEquals(
                setOf("capture-0.splg", "capture-0.csv"),
                harness.activeOutputs.last(),
            )
            harness.hop(silence, 1_000)
            harness.hop(silence, 2_000)
            harness.hop(ShortArray(HOP).also { it[4] = 32767 }, 3_000)
            assertTrue(
                "closing the rotated segment must clear its active outputs",
                harness.activeOutputs.any { it.isEmpty() },
            )
            harness.hop(silence, 4_000)
            assertEquals(
                setOf("capture-3000.splg", "capture-3000.csv"),
                harness.activeOutputs.last(),
            )
        } finally {
            harness.close()
        }
        try {
            assertEquals(emptySet<String>(), harness.activeOutputs.last())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun csvOnlyCapturePublishesItsActiveSidecarAndClearsOnClose() {
        val dir = Files.createTempDirectory("segment-csv-active").toFile()
        val harness = CaptureHarness(
            dir,
            limits = null,
            saveCapture = false,
            saveStats = true,
        )
        try {
            assertEquals(setOf("capture-0.csv"), harness.activeOutputs.last())
            harness.hop(ShortArray(HOP), 1_000)
            harness.hop(ShortArray(HOP), 2_000)
            assertEquals(setOf("capture-0.csv"), harness.activeOutputs.last())
            assertFalse(File(dir, "capture-0.splg").exists())
        } finally {
            harness.close()
        }
        try {
            assertEquals(emptySet<String>(), harness.activeOutputs.last())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertWriterOrder(limits: SegmentLimits) {
        val dir = Files.createTempDirectory("segment-writer-order").toFile()
        val silence = ShortArray(HOP)
        val impulse = ShortArray(HOP).also { it[7] = 32767 }
        val harness = CaptureHarness(dir, limits)
        try {
            harness.hop(silence, 1_000)
            harness.hop(silence, 2_000)
            harness.hop(impulse, 3_000)
            harness.hop(silence, 4_000)
        } finally {
            harness.close()
        }
        try {
            assertEquals(listOf("capture-0.splg", "capture-3000.splg"), harness.openedFiles.map { it.name })
            val firstPcm = readPcm(harness.openedFiles[0])
            val secondPcm = readPcm(harness.openedFiles[1])
            assertArrayEquals(concat(silence, silence, impulse), firstPcm)
            assertArrayEquals(silence, secondPcm)
            assertArrayEquals(
                concat(silence, silence, impulse, silence),
                concat(firstPcm, secondPcm),
            )

            val firstRows = csvRows(File(dir, "capture-0.csv"))
            val secondRows = csvRows(File(dir, "capture-3000.csv"))
            assertEquals(3, firstRows.size)
            assertEquals(1, secondRows.size)
            assertEquals(listOf("1000", "2000", "3000"), firstRows.map { it[0] })
            assertEquals("1000", secondRows[0][0])
            assertTrue(
                "hop three impulse must belong to the closed segment",
                firstRows[2][2].toDouble() > -1.0,
            )
            assertEquals(
                "old impulse leaked into next segment",
                "-160.00",
                secondRows[0][2],
            )
            SplgReader(harness.openedFiles[1]).use { reader ->
                val block = reader.readNext()
                assertTrue(block != null)
                assertEquals(CAPTURE_START_MS + 3_000L, block!!.timestampMs)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun tempFile(dir: File, name: String): File =
        File(dir, name).apply { writeText("splg") }
}

private const val RATE = 100
private const val HOP = 100
private const val CAPTURE_START_MS = 1_000_000L

private class CaptureHarness(
    private val dir: File,
    limits: SegmentLimits?,
    blockFrames: Int = HOP,
    saveCapture: Boolean = true,
    saveStats: Boolean = true,
    createWriter: ((String, Long, File) -> SplgWriter)? = null,
) : Closeable {
    val openedFiles = mutableListOf<File>()
    val activeOutputs = mutableListOf<Set<String>>()
    var wallClockMs = CAPTURE_START_MS

    private val segments = SegmentWriter(
        outputDir = dir,
        rate = RATE,
        limits = limits,
        saveCapture = saveCapture,
        saveStats = saveStats,
        captureStartMs = CAPTURE_START_MS,
        initialStem = "capture-0",
        uniqueStem = { prefix, atMs -> "$prefix-${atMs - CAPTURE_START_MS}" },
        createWriter = { stem, startMs ->
            val file = File(dir, "$stem.splg")
            openedFiles += file
            createWriter?.invoke(stem, startMs, file) ?: SplgWriter(
                file = file,
                sampleRate = RATE,
                blockFrames = blockFrames,
                startTimeMillis = startMs,
            )
        },
        wallClockMs = { wallClockMs },
        onActiveOutputs = { files ->
            activeOutputs.add(files.mapTo(LinkedHashSet()) { it.name })
        },
    )

    fun hop(pcm: ShortArray, elapsedMs: Long) {
        segments.writePcm16(pcm)
        wallClockMs = CAPTURE_START_MS + elapsedMs
        val normalized = FloatArray(pcm.size) { pcm[it] / 32768f }
        segments.afterHop(normalized, elapsedMs) { frame(elapsedMs) }
    }

    fun writePcm16(pcm: ShortArray) = segments.writePcm16(pcm)

    override fun close() = segments.close()
}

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

private fun readPcm(file: File): ShortArray {
    val samples = ArrayList<Short>()
    SplgReader(file).use { reader ->
        while (true) {
            val block = reader.readNext() ?: break
            for (sample in block.pcm16) samples += sample
        }
    }
    return samples.toShortArray()
}

private fun csvRows(file: File): List<List<String>> {
    val lines = file.readLines().filter { it.isNotBlank() }
    assertEquals(
        "timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db",
        lines.first(),
    )
    return lines.drop(1).map { line ->
        line.split(",").also { assertEquals(6, it.size) }
    }
}

private fun concat(vararg arrays: ShortArray): ShortArray {
    val out = ShortArray(arrays.sumOf { it.size })
    var offset = 0
    for (array in arrays) {
        array.copyInto(out, offset)
        offset += array.size
    }
    return out
}
