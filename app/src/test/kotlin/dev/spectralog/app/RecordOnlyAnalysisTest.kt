package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.LevelStats
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SignalFilter
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumAverager
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.SpectrumStatistics
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class RecordOnlyAnalysisTest {
    private val config = AnalysisConfig(
        sampleRate = RATE,
        fftSize = FFT_SIZE,
        window = WindowFunction.VON_HANN,
        analysisMode = AnalysisMode.FFT,
        intervalMs = 8,
        subtractDc = true,
        filter = FilterPreset.SPEECH_BAND,
        recordOnly = true,
        saveCapture = true,
        saveStats = true,
        spectrumAveraging = SpectrumAveraging.POWER_AVERAGE,
        spectrumAverageFrames = 4,
        spectrumAverageTauMs = 500,
    )

    @Test
    fun splgOnlyCreatesNoFilterOrAnalyzerAndPerformsNoWork() {
        var filterCreates = 0
        var analyzerCreates = 0
        val analysis = RecordOnlyAnalysis(
            cfg = config,
            rate = RATE,
            saveStats = false,
            createFilter = {
                filterCreates++
                error("record-only SPLG must not create a filter")
            },
            createAnalyzer = {
                analyzerCreates++
                error("record-only SPLG must not create an FFT analyzer")
            },
            micCorrection = { null },
        )
        val samples = FloatArray(FFT_SIZE) { ((it % 31) - 15) / 16f }
        val original = samples.copyOf()

        repeat(5) { analysis.processHop(samples, samples.size) }

        assertFalse(analysis.hasStatistics)
        assertEquals(0, filterCreates)
        assertEquals(0, analyzerCreates)
        assertEquals(0L, analysis.ringSamples)
        assertArrayEquals(original, samples, 0f)
        assertNull(analysis.analyze(1_000L))
        analysis.close()
    }

    @Test
    fun csvModeCreatesOneAnalyzerAndAdvancesFilterOnEveryHop() {
        val filter = CountingFilter(FilterPreset.SPEECH_BAND.create(RATE))
        var analyzerCreates = 0
        val analysis = RecordOnlyAnalysis(
            cfg = config,
            rate = RATE,
            saveStats = true,
            createFilter = { filter },
            createAnalyzer = {
                analyzerCreates++
                SpectrumAnalyzer(RATE, FFT_SIZE, config.window, config.subtractDc)
            },
            micCorrection = { null },
        )
        val hop = FFT_SIZE / 2
        val samples = FloatArray(hop) { ((it % 17) - 8) / 16f }

        analysis.processHop(samples.copyOf(), hop)
        assertEquals(1, filter.bufferCalls)
        assertEquals(hop, filter.processedSamples)
        assertEquals(hop.toLong(), analysis.ringSamples)
        assertNull("partial analysis window must not yield a frame", analysis.analyze(0L))
        assertEquals(1, analyzerCreates)

        analysis.processHop(samples.copyOf(), hop)
        assertEquals(2, filter.bufferCalls)
        assertEquals((2 * hop).toLong(), analysis.ringSamples)
        val frame = analysis.analyze(1_000L)
        assertNotNull(frame)
        assertEquals(2, filter.bufferCalls)
        assertEquals(1, analyzerCreates)
        assertEquals(1_000L, frame!!.timestampMs)
        analysis.close()
    }

    @Test
    fun csvFramesAndRowsMatchFullAnalysisReference() {
        val dir = Files.createTempDirectory("record-only-csv").toFile()
        val filter = CountingFilter(FilterPreset.SPEECH_BAND.create(RATE))
        val analysis = RecordOnlyAnalysis(
            cfg = config,
            rate = RATE,
            saveStats = true,
            createFilter = { filter },
            createAnalyzer = { SpectrumAnalyzer(RATE, FFT_SIZE, config.window, config.subtractDc) },
            micCorrection = { null },
        )
        val referenceFilter = FilterPreset.SPEECH_BAND.create(RATE)
        val referenceRing = FloatArray(FFT_SIZE)
        val referenceAnalyzer = SpectrumAnalyzer(RATE, FFT_SIZE, config.window, config.subtractDc)
        val referenceAverager = SpectrumAverager(
            mode = config.spectrumAveraging,
            frames = config.spectrumAverageFrames,
            timeConstantMs = config.spectrumAverageTauMs.toFloat(),
        )
        val referenceStats = LevelStats()
        var referenceSamples = 0L
        var referenceLastCsvMs = 0L
        val expectedRows = ArrayList<String>()
        val writtenPcm = ArrayList<Short>()
        var wallClockMs = CAPTURE_START_MS
        val segments = SegmentWriter(
            outputDir = dir,
            rate = RATE,
            limits = null,
            saveCapture = true,
            saveStats = true,
            captureStartMs = CAPTURE_START_MS,
            initialStem = "capture-0",
            uniqueStem = { prefix, _ -> prefix },
            createWriter = { stem, startMs ->
                SplgWriter(
                    file = File(dir, "$stem.splg"),
                    sampleRate = RATE,
                    codec = SplgFormat.Codec.PCM16_RAW,
                    blockFrames = FFT_SIZE,
                    startTimeMillis = startMs,
                )
            },
            wallClockMs = { wallClockMs },
        )
        try {
            for (hopIndex in 0 until 300) {
                val pcm = ShortArray(HOP) { i ->
                    val n = hopIndex * HOP + i
                    (
                        6000.0 * sin(2.0 * PI * 440.0 * n / RATE) +
                            2000.0 * sin(2.0 * PI * 1300.0 * n / RATE)
                        ).roundToInt().toShort()
                }
                pcm.forEach { writtenPcm += it }
                val input = FloatArray(HOP) { pcm[it] / 32768f }
                val filtered = input.copyOf()
                val reference = input.copyOf()
                val elapsedMs = (hopIndex + 1L) * HOP * 1000L / RATE

                analysis.processHop(filtered, HOP)
                referenceFilter.process(reference, 0, HOP)
                referenceRing.shiftAppend(reference, HOP)
                referenceSamples += HOP
                referenceStats.addNormalized(reference)
                assertEquals(hopIndex + 1, filter.bufferCalls)
                assertEquals((hopIndex + 1) * HOP, filter.processedSamples)
                assertEquals((hopIndex + 1L) * HOP, analysis.ringSamples)

                segments.writePcm16(pcm)
                wallClockMs = CAPTURE_START_MS + elapsedMs
                segments.afterHop(filtered, elapsedMs) { analysis.analyze(elapsedMs) }

                if (elapsedMs - referenceLastCsvMs >= 1_000L) {
                    val frame = if (referenceSamples >= FFT_SIZE) {
                        referenceAverager.process(referenceAnalyzer.analyze(referenceRing, elapsedMs))
                    } else {
                        null
                    }
                    if (frame != null) {
                        referenceLastCsvMs = elapsedMs
                        val second = referenceStats.takeSnapshot()
                        val peaks = PeakDetector.findPeaks(
                            frame,
                            minHz = 40f,
                            maxHz = RATE / 2f,
                            maxPeaks = 1,
                        )
                        expectedRows += String.format(
                            Locale.US,
                            "%d,%.2f,%.2f,%.2f,%.2f,%.2f",
                            elapsedMs,
                            second.rmsDb,
                            second.peakDb,
                            SpectrumStatistics.noiseFloorDb(frame, 40f, RATE / 2f),
                            peaks.firstOrNull()?.frequencyHz ?: 0f,
                            peaks.firstOrNull()?.db ?: -160f,
                        )
                    }
                }
            }
        } finally {
            segments.close()
            analysis.close()
            referenceAnalyzer.close()
        }
        try {
            val lines = File(dir, "capture-0.csv").readLines().filter { it.isNotBlank() }
            assertEquals(
                "timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db",
                lines.first(),
            )
            assertEquals("expected two CSV rows", 2, expectedRows.size)
            assertEquals(expectedRows, lines.drop(1))
            assertArrayEquals(
                writtenPcm.toShortArray(),
                readPcm(File(dir, "capture-0.splg")),
            )
            assertFalse(File(dir, "capture-0.splg").readBytes().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    private class CountingFilter(private val delegate: SignalFilter) : SignalFilter {
        var bufferCalls = 0
            private set
        var processedSamples = 0
            private set

        override fun process(x: Float): Float = delegate.process(x)

        override fun process(buffer: FloatArray, offset: Int, length: Int) {
            bufferCalls++
            processedSamples += length
            delegate.process(buffer, offset, length)
        }

        override fun reset() = delegate.reset()

        override fun magnitudeResponseDb(frequencyHz: Float): Float =
            delegate.magnitudeResponseDb(frequencyHz)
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
}

private const val RATE = 8_000
private const val FFT_SIZE = 64
private const val HOP = 64
private const val CAPTURE_START_MS = 1_700_000_000_000L
