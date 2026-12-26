package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgAnalysisMetadata
import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgMetadata
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RecordOnlyDataEquivalenceTest {
    private val dirs = ArrayList<File>()

    @After
    fun cleanup() {
        dirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("spectralog_record_only_").toFile().also { dirs.add(it) }

    private val captureConfig = AnalysisConfig(
        sampleRate = 48_000,
        fftSize = 4096,
        window = WindowFunction.VON_HANN,
        analysisMode = AnalysisMode.FFT,
        intervalMs = 25,
        subtractDc = true,
        filter = FilterPreset.SPEECH_BAND,
        recordOnly = true,
        saveCapture = true,
        saveStats = false,
    )

    @Test
    fun rawAndDeflateRecordOnlyOutputsDecodeToIdenticalPcmAndMetadata() {
        val dir = tempDir()
        val pcm = ShortArray(4_096 + 700) { i ->
            ((i * 37 % 2_001) - 1_000).toShort()
        }
        val decoded = ArrayList<Decoded>()
        for (codec in listOf(SplgFormat.Codec.PCM16_RAW, SplgFormat.Codec.PCM16_DEFLATE)) {
            val file = File(dir, "record-${codec.id}.splg")
            val expectedMetadata = metadata(
                config = captureConfig,
                codec = codec,
                startMs = START_MS,
                recordOnly = true,
                saveCsv = false,
            )
            SplgWriter(
                file = file,
                sampleRate = 48_000,
                codec = codec,
                blockFrames = 512,
                startTimeMillis = START_MS,
                metadata = expectedMetadata,
            ).use { writer ->
                writer.writePcm16(pcm, 0, 1_000)
                writer.writePcm16(pcm, 1_000, pcm.size - 1_000)
            }
            val result = decode(file)
            assertNull(result.error)
            assertEquals(codec, result.header.codec)
            assertEquals(expectedMetadata, result.metadata)
            assertArrayEquals(pcm, result.pcm)
            assertEquals(SplgAnalysisMetadata.MODE_RECORD_ONLY, result.metadata!!.analysis!!.mode)
            decoded += result
        }

        val raw = decoded[0]
        val deflate = decoded[1]
        assertArrayEquals(raw.pcm, deflate.pcm)
        assertArrayEquals(raw.timestamps.toLongArray(), deflate.timestamps.toLongArray())
        assertEquals(raw.metadata!!.copy(codec = null), deflate.metadata!!.copy(codec = null))
    }

    @Test
    fun triggeredRecordOnlyOutputsDecodeToEventPcmAndRecordOnlyMetadata() {
        val config = AnalysisConfig(
            sampleRate = TRIGGER_RATE,
            fftSize = 128,
            intervalMs = 25,
            filter = FilterPreset.SPEECH_BAND,
            recordOnly = true,
            saveCapture = true,
            saveStats = true,
            triggeredRecording = true,
            triggerThresholdDbfs = -20f,
            triggerPreRollSeconds = 2,
            triggerPostRollSeconds = 1,
        )
        assertTrue(CaptureOutputPlan.of(config, recording = true).triggered)
        assertFalse(CaptureOutputPlan.of(config, recording = true).saveCsv)

        for (codec in listOf(SplgFormat.Codec.PCM16_RAW, SplgFormat.Codec.PCM16_DEFLATE)) {
            val dir = tempDir()
            val gate = TriggeredCaptureGate(
                sampleRate = TRIGGER_RATE,
                thresholdDbfs = -20f,
                preRollSeconds = 2,
                postRollSeconds = 1,
            )
            repeat(25) { index ->
                val chunk = gate.process(ShortArray(TRIGGER_HOP) { 1 })
                assertTrue("pre-roll hop $index must not open a segment", chunk is TriggeredChunk.Skip)
            }
            val begin = gate.process(ShortArray(TRIGGER_HOP) { 32_767 }) as TriggeredChunk.Begin
            assertEquals(2_000, begin.preRoll.size)
            assertEquals(TRIGGER_HOP, begin.current.size)
            assertEquals(1.toShort(), begin.preRoll.first())
            assertEquals(1.toShort(), begin.preRoll.last())
            assertEquals(32_767.toShort(), begin.current.first())
            assertFalse(begin.closeAfterCurrent)
            assertTrue(gate.isActive)

            val startMs = WRITE_CLOCK_MS -
                (begin.preRoll.size + begin.current.size) * 1000L / TRIGGER_RATE
            val file = File(dir, "trigger-${codec.id}.splg")
            val expectedMetadata = metadata(
                config = config,
                codec = codec,
                startMs = startMs,
                recordOnly = true,
                saveCsv = false,
            )
            SplgWriter(
                file = file,
                sampleRate = TRIGGER_RATE,
                codec = codec,
                blockFrames = 4_096,
                startTimeMillis = startMs,
                metadata = expectedMetadata,
            ).use { writer ->
                writer.writePcm16(begin.preRoll)
                writer.writePcm16(begin.current)
                for (hop in 1..10) {
                    val chunk = gate.process(ShortArray(TRIGGER_HOP)) as TriggeredChunk.Continue
                    writer.writePcm16(chunk.samples)
                    assertEquals("closed early at hop $hop", hop == 10, chunk.closesSegment)
                }
            }
            assertFalse(gate.isActive)
            assertTrue("triggered capture must not create CSV files", dir.listFiles()!!.none { it.extension == "csv" })

            val expected = ShortArray(2_000 + TRIGGER_HOP + 1_000)
            for (i in 0 until 2_000) expected[i] = 1
            for (i in 2_000 until 2_000 + TRIGGER_HOP) expected[i] = 32_767

            val result = decode(file)
            assertNull(result.error)
            assertArrayEquals(expected, result.pcm)
            assertEquals(expectedMetadata, result.metadata)
            assertEquals(startMs, result.header.startTimeMillis)
            assertEquals(SplgAnalysisMetadata.MODE_RECORD_ONLY, result.metadata!!.analysis!!.mode)
        }
    }

    @Test
    fun segmentedRecordOnlySplgOnlyCaptureRotatesWithoutCsvWorkAndPreservesPcm() {
        val dir = tempDir()
        val pcm = ShortArray(5 * SEGMENT_HOP) { i -> ((i * 53 % 4_001) - 2_000).toShort() }
        val expectedStarts = listOf(
            START_MS,
            START_MS + 2 * SEGMENT_HOP * 1000L / 48_000,
            START_MS + 4 * SEGMENT_HOP * 1000L / 48_000,
        )
        val opened = ArrayList<File>()
        var wallClockMs = START_MS
        val segments = SegmentWriter(
            outputDir = dir,
            rate = 48_000,
            limits = SegmentLimits(maxFrames = 2L * SEGMENT_HOP),
            saveCapture = true,
            saveStats = false,
            captureStartMs = START_MS,
            initialStem = "capture-0",
            uniqueStem = { prefix, atMs -> "$prefix-${atMs - START_MS}" },
            createWriter = { stem, startMs ->
                val file = File(dir, "$stem.splg")
                opened += file
                SplgWriter(
                    file = file,
                    sampleRate = 48_000,
                    codec = SplgFormat.Codec.PCM16_DEFLATE,
                    blockFrames = SEGMENT_HOP,
                    startTimeMillis = startMs,
                    metadata = metadata(
                        config = captureConfig,
                        codec = SplgFormat.Codec.PCM16_DEFLATE,
                        startMs = startMs,
                        recordOnly = true,
                        saveCsv = false,
                    ),
                )
            },
            wallClockMs = { wallClockMs },
        )
        try {
            for (index in 0 until 5) {
                val hopPcm = pcm.copyOfRange(index * SEGMENT_HOP, (index + 1) * SEGMENT_HOP)
                val elapsedMs = (index + 1L) * SEGMENT_HOP * 1000L / 48_000
                segments.writePcm16(hopPcm)
                wallClockMs = START_MS + elapsedMs
                var frameEvaluated = false
                segments.afterHop(
                    FloatArray(SEGMENT_HOP) { hopPcm[it] / 32768f },
                    elapsedMs,
                ) {
                    frameEvaluated = true
                    error("record-only SPLG capture must not request a CSV frame")
                }
                assertFalse("CSV frame requested on hop $index", frameEvaluated)
            }
        } finally {
            segments.close()
        }

        assertEquals(3, opened.size)
        assertEquals(
            listOf("capture-0.splg", "capture-10.splg", "capture-21.splg"),
            opened.map { it.name },
        )
        assertTrue("record-only SPLG capture must not create CSV files", dir.listFiles()!!.none { it.extension == "csv" })
        val decodedPcm = ArrayList<Short>()
        for ((index, file) in opened.withIndex()) {
            val result = decode(file)
            assertNull(result.error)
            assertEquals(expectedStarts[index], result.header.startTimeMillis)
            assertEquals(
                metadata(
                    config = captureConfig,
                    codec = SplgFormat.Codec.PCM16_DEFLATE,
                    startMs = expectedStarts[index],
                    recordOnly = true,
                    saveCsv = false,
                ),
                result.metadata,
            )
            for (sample in result.pcm) decodedPcm += sample
        }
        assertArrayEquals(pcm, decodedPcm.toShortArray())
    }

    private fun metadata(
        config: AnalysisConfig,
        codec: SplgFormat.Codec,
        startMs: Long,
        recordOnly: Boolean,
        saveCsv: Boolean,
    ): SplgMetadata = SplgMetadata(
        audioSource = "built-in microphone",
        sampleRate = config.sampleRate,
        channels = 1,
        bitsPerSample = 16,
        codec = codec,
        blockFrames = 4_096,
        startTimeMs = startMs,
        analysis = CaptureMetadata.analysis(config, recordOnly, saveCsv),
    )

    private data class Decoded(
        val header: SplgFormat.Header,
        val metadata: SplgMetadata?,
        val pcm: ShortArray,
        val timestamps: List<Long>,
        val error: String?,
    )

    private fun decode(file: File): Decoded {
        val samples = ArrayList<Short>()
        val timestamps = ArrayList<Long>()
        SplgReader(file).use { reader ->
            while (true) {
                val block = reader.readNext() ?: break
                timestamps += block.timestampMs
                for (sample in block.pcm16) samples += sample
            }
            return Decoded(
                header = reader.header,
                metadata = reader.metadata,
                pcm = samples.toShortArray(),
                timestamps = timestamps,
                error = reader.error,
            )
        }
    }

    private companion object {
        const val START_MS = 1_700_000_000_000L
        const val WRITE_CLOCK_MS = 1_700_000_500_000L
        const val TRIGGER_RATE = 1_000
        const val TRIGGER_HOP = 100
        const val SEGMENT_HOP = 256
    }
}
