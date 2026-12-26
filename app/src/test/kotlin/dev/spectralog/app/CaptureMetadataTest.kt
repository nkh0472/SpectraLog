package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.format.SessionArchive
import dev.spectralog.core.format.SessionArchiveRequest
import dev.spectralog.core.format.SplgAnalysisMetadata
import dev.spectralog.core.format.SplgFormat
import dev.spectralog.core.format.SplgMetadata
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class CaptureMetadataTest {
    private val dirs = ArrayList<File>()

    @After
    fun cleanup() {
        dirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("spectralog_capture_metadata_").toFile().also { dirs.add(it) }

    private val baseConfig = AnalysisConfig(
        sampleRate = 48_000,
        fftSize = 4096,
        window = WindowFunction.VON_HANN,
        analysisMode = AnalysisMode.FFT,
        intervalMs = 25,
        subtractDc = true,
        filter = FilterPreset.SPEECH_BAND,
        spectrumAveraging = SpectrumAveraging.POWER_AVERAGE,
    )

    @Test
    fun fftMetadataUsesActualModeFftFieldsFilterAveragingAndEffectiveHop() {
        val analysis = CaptureMetadata.analysis(baseConfig, recordOnly = false, saveCsv = true)

        assertEquals(SplgAnalysisMetadata.MODE_FFT, analysis.mode)
        assertEquals(4096, analysis.fftSize)
        assertEquals("VON_HANN", analysis.window)
        assertEquals(1200, analysis.hop)
        assertEquals(AnalysisContext.effectiveHop(48_000, 25, 4096), analysis.hop)
        assertTrue(analysis.dcRemoval)
        assertEquals("SPEECH_BAND", analysis.filterPreset)
        assertEquals("POWER_AVERAGE", analysis.averaging)
    }

    @Test
    fun effectiveHopIsClampedToFftSizeAndMinimum() {
        val shortFft = baseConfig.copy(fftSize = 512)
        val clamped = CaptureMetadata.analysis(shortFft, recordOnly = false, saveCsv = false)
        assertEquals(512, clamped.hop)

        val tinyInterval = baseConfig.copy(intervalMs = 0)
        val minimum = CaptureMetadata.analysis(tinyInterval, recordOnly = false, saveCsv = false)
        assertEquals(64, minimum.hop)
    }

    @Test
    fun bandModesOmitFftOnlyFieldsButKeepHopFilterAndAveraging() {
        for (mode in listOf(AnalysisMode.THIRD_OCTAVE, AnalysisMode.CQT)) {
            val config = baseConfig.copy(analysisMode = mode, fftSize = 1024)
            val analysis = CaptureMetadata.analysis(config, recordOnly = false, saveCsv = true)

            val expectedMode = if (mode == AnalysisMode.THIRD_OCTAVE) {
                SplgAnalysisMetadata.MODE_THIRD_OCTAVE
            } else {
                SplgAnalysisMetadata.MODE_CQT
            }
            assertEquals(expectedMode, analysis.mode)
            assertEquals(0, analysis.fftSize)
            assertEquals("", analysis.window)
            assertFalse(analysis.dcRemoval)
            assertEquals(AnalysisContext.effectiveHop(48_000, 25, 1024), analysis.hop)
            assertEquals("SPEECH_BAND", analysis.filterPreset)
            assertEquals("POWER_AVERAGE", analysis.averaging)
        }
    }

    @Test
    fun recordOnlyWithCsvIdentifiesSparseFft() {
        val config = baseConfig.copy(recordOnly = true, analysisMode = AnalysisMode.CQT)
        val plan = CaptureOutputPlan.of(config, recording = true)

        val analysis = CaptureMetadata.analysis(
            config,
            recordOnly = plan.recordOnly,
            saveCsv = plan.saveCsv,
        )

        assertTrue(plan.sparseFftSampling)
        assertEquals(SplgAnalysisMetadata.MODE_FFT_RECORD_ONLY_SPARSE, analysis.mode)
        assertEquals(4096, analysis.fftSize)
        assertEquals("VON_HANN", analysis.window)
        assertEquals(1200, analysis.hop)
        assertTrue(analysis.dcRemoval)
        assertEquals("SPEECH_BAND", analysis.filterPreset)
        assertEquals("POWER_AVERAGE", analysis.averaging)
    }

    @Test
    fun recordOnlyWithoutCsvKeepsOnlyCaptureHop() {
        val config = baseConfig.copy(recordOnly = true, saveStats = false)
        val plan = CaptureOutputPlan.of(config, recording = true)
        val analysis = CaptureMetadata.analysis(
            config,
            recordOnly = plan.recordOnly,
            saveCsv = plan.saveCsv,
        )

        assertFalse(plan.sparseFftSampling)
        assertEquals(SplgAnalysisMetadata.MODE_RECORD_ONLY, analysis.mode)
        assertEquals(1200, analysis.hop)
        assertEquals(0, analysis.fftSize)
        assertEquals("", analysis.window)
        assertFalse(analysis.dcRemoval)
        assertEquals("", analysis.filterPreset)
        assertEquals("", analysis.averaging)
    }

    @Test
    fun triggeredPlanSuppressesCsvAndIsNotRecordOnlySparse() {
        val config = baseConfig.copy(triggeredRecording = true, recordOnly = true)
        val plan = CaptureOutputPlan.of(config, recording = true)

        assertTrue(plan.triggered)
        assertFalse(plan.saveCsv)
        assertFalse(plan.sparseFftSampling)
        assertEquals(
            SplgAnalysisMetadata.MODE_RECORD_ONLY,
            CaptureMetadata.currentAnalysis(config).mode,
        )
        val triggerStart = 1_700_000_123_000L
        val dir = tempDir()
        val file = File(dir, "trigger.splg")
        SplgWriter(
            file = file,
            sampleRate = 48_000,
            blockFrames = 256,
            startTimeMillis = triggerStart,
            metadata = SplgMetadata(
                audioSource = "built-in microphone",
                startTimeMs = triggerStart,
                analysis = CaptureMetadata.currentAnalysis(config),
            ),
        ).use { it.writePcm16(ShortArray(600) { 100 }) }

        val metadata = SplgFormat.verify(file).metadata
        assertEquals(triggerStart, metadata?.startTimeMs)
        assertEquals(SplgAnalysisMetadata.MODE_RECORD_ONLY, metadata?.analysis?.mode)
    }

    @Test
    fun segmentedCaptureKeepsAnalysisMetadataAndPerSegmentStartTimes() {
        val dir = tempDir()
        val analysis = CaptureMetadata.analysis(baseConfig, recordOnly = false, saveCsv = false)
        val opened = ArrayList<File>()
        val captureStart = 1_700_000_000_000L
        val segments = SegmentWriter(
            outputDir = dir,
            rate = 48_000,
            limits = SegmentLimits(maxFrames = 256L),
            saveCapture = true,
            saveStats = false,
            captureStartMs = captureStart,
            initialStem = "capture-0",
            uniqueStem = { prefix, atMs -> "$prefix-${atMs - captureStart}" },
            createWriter = { stem, startMs ->
                val file = File(dir, "$stem.splg")
                opened.add(file)
                SplgWriter(
                    file = file,
                    sampleRate = 48_000,
                    blockFrames = 256,
                    startTimeMillis = startMs,
                    metadata = SplgMetadata(
                        audioSource = "built-in microphone",
                        sampleRate = 48_000,
                        channels = 1,
                        bitsPerSample = 16,
                        blockFrames = 4096,
                        startTimeMs = startMs,
                        analysis = analysis,
                    ),
                )
            },
        )
        val hop = ShortArray(256) { 100 }
        segments.writePcm16(hop)
        segments.afterHop(FloatArray(hop.size), 1000L) { null }
        segments.writePcm16(hop)
        segments.afterHop(FloatArray(hop.size), 2000L) { null }
        segments.close()

        assertEquals(2, opened.size)
        val first = SplgFormat.verify(opened[0])
        val second = SplgFormat.verify(opened[1])
        assertTrue(first.error ?: "no error", first.valid)
        assertTrue(second.error ?: "no error", second.valid)
        assertEquals(analysis, first.metadata?.analysis)
        assertEquals(analysis, second.metadata?.analysis)
        assertEquals(captureStart, first.metadata?.startTimeMs)
        assertEquals(
            captureStart + 256L * 1000L / 48_000L,
            second.metadata?.startTimeMs,
        )
    }

    @Test
    fun legacyFileWithoutMetadataStillOpensAndComparesAsUnknown() {
        val dir = tempDir()
        val samples = ShortArray(1000) { (it % 100).toShort() }
        val legacy = File(dir, "legacy.splg")
        SplgWriter(
            file = legacy,
            sampleRate = 48_000,
            blockFrames = 256,
            startTimeMillis = 100L,
        ).use { it.writePcm16(samples) }

        val verified = SplgFormat.verify(legacy)
        assertTrue(verified.error ?: "no error", verified.valid)
        assertNull(verified.metadata)
        assertEquals(1000L, SplgReader.countFrames(legacy))
        SplgReader(legacy).use { reader ->
            assertNull(reader.metadata)
            var frames = 0L
            while (true) {
                val block = reader.readNext() ?: break
                frames += block.pcm16.size
            }
            assertEquals(1000L, frames)
        }
        val rows = CaptureMetadata.compare(null, baseConfig)
        assertTrue(rows.all { it.recorded == null })
        assertEquals(SplgAnalysisMetadata.MODE_FFT, rows.first { it.field == "mode" }.current)
    }

    @Test
    fun metadataAddsHeaderBytesWithoutChangingAudioPayloadOrLegacyReads() {
        val dir = tempDir()
        val samples = ShortArray(1000) { (it * 3 % 200).toShort() }
        val plain = File(dir, "plain.splg")
        val withMeta = File(dir, "meta.splg")
        val analysis = CaptureMetadata.analysis(baseConfig, recordOnly = false, saveCsv = true)
        val metadata = SplgMetadata(
            audioSource = "built-in microphone",
            sampleRate = 48_000,
            channels = 1,
            bitsPerSample = 16,
            blockFrames = 256,
            startTimeMs = 100L,
            analysis = analysis,
        )
        SplgWriter(
            file = plain,
            sampleRate = 48_000,
            blockFrames = 256,
            startTimeMillis = 100L,
        ).use { it.writePcm16(samples) }
        SplgWriter(
            file = withMeta,
            sampleRate = 48_000,
            blockFrames = 256,
            startTimeMillis = 100L,
            metadata = metadata,
        ).use { it.writePcm16(samples) }

        assertTrue(withMeta.length() > plain.length())
        assertEquals(
            SplgFormat.encodeMetadata(metadata).size.toLong(),
            withMeta.length() - plain.length(),
        )
        assertEquals(samples.toList(), readPcm(plain).toList())
        assertEquals(samples.toList(), readPcm(withMeta).toList())
        assertTrue(SplgFormat.verify(withMeta).valid)
        SplgReader(plain).use { assertNull(it.metadata) }
        SplgReader(withMeta).use { assertEquals(analysis, it.metadata?.analysis) }
    }

    @Test
    fun changingPreferencesDoesNotMutateHistoryOrHistoricalReports() {
        val dir = tempDir()
        val original = baseConfig
        val file = File(dir, "historical.splg")
        val analysis = CaptureMetadata.analysis(original, recordOnly = false, saveCsv = true)
        SplgWriter(
            file = file,
            sampleRate = 48_000,
            blockFrames = 256,
            startTimeMillis = 100L,
            metadata = SplgMetadata(
                audioSource = "built-in microphone",
                startTimeMs = 100L,
                analysis = analysis,
            ),
        ).use { it.writePcm16(ShortArray(600) { 50 }) }
        val beforeBytes = file.readBytes()
        val reportBefore = SessionArchive.write(
            SessionArchiveRequest(splgFile = file, appVersion = "m3-test"),
            ByteArrayOutputStream(),
        ).reportMarkdown
        val comparisonBefore = CaptureMetadata.compare(analysis, original)

        val changed = original.copy(
            fftSize = 2048,
            window = WindowFunction.BLACKMAN_HARRIS,
            intervalMs = 50,
            filter = FilterPreset.NOTCH_50,
            spectrumAveraging = SpectrumAveraging.EXPONENTIAL,
        )
        val comparisonAfter = CaptureMetadata.compare(analysis, changed)
        val reportAfter = SessionArchive.write(
            SessionArchiveRequest(splgFile = file, appVersion = "m3-test"),
            ByteArrayOutputStream(),
        ).reportMarkdown

        assertArrayEquals(beforeBytes, file.readBytes())
        assertEquals(reportBefore, reportAfter)
        assertEquals(analysis, SplgFormat.verify(file).metadata?.analysis)
        assertNotEquals(comparisonBefore, comparisonAfter)
        assertEquals(analysis.fftSize.toString(), comparisonAfter.first { it.field == "fftSize" }.recorded)
        assertEquals("2048", comparisonAfter.first { it.field == "fftSize" }.current)
        assertEquals("1200", comparisonAfter.first { it.field == "hop" }.recorded)
        assertEquals("2048", comparisonAfter.first { it.field == "hop" }.current)
        assertEquals(analysis, SplgFormat.verify(file).metadata?.analysis)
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
