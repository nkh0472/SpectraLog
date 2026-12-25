package dev.spectralog.core.format

import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.dsp.MicCorrectionCurve
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tests for [ExtendedStatsCsv]: versioned CSV shape and column-name parsing, known-tone levels
 * and percentile Lp semantics, FFT/PSD/robust fields, unavailable-value blanks, strict SPLG
 * validation, and the untouched legacy [StatsCsvWriter] header.
 */
class ExtendedStatsCsvTest {
    private val tempFiles = ArrayList<File>()

    private val expectedHeader = listOf(
        "schema_version",
        "leq_dbfs",
        "l10_dbfs",
        "l50_dbfs",
        "l90_dbfs",
        "crest_db",
        "psd_noise_floor_dbfs_hz",
        "noise_floor_p10_dbfs",
        "noise_floor_p20_dbfs",
        "noise_floor_median_dbfs",
        "noise_floor_p90_dbfs",
        "noise_floor_mad_db",
        "peak_confidence",
        "harmonicity_score",
    )

    /** Columns sourced from FFT analysis; all blank when the capture has zero analysis frames. */
    private val fftColumns = expectedHeader.drop(6)

    private val twoDecimals = Regex("^-?\\d+\\.\\d{2}$")

    @After
    fun cleanup() {
        for (file in tempFiles) file.delete()
    }

    private fun tempFile(name: String): File =
        File.createTempFile("spectralog_extstats_${name}_", ".splg").also {
            tempFiles.add(it)
            it.deleteOnExit()
        }

    private fun writeSplg(
        name: String,
        sampleRate: Int,
        samples: ShortArray,
        blockFrames: Int = 1024,
    ): File {
        val file = tempFile(name)
        SplgWriter(
            file,
            sampleRate,
            blockFrames = blockFrames,
            startTimeMillis = 1_700_000_000_000L,
        ).use { it.writePcm16(samples) }
        return file
    }

    /** Known 1 kHz tone quantized to PCM16; [startFrame] keeps phase continuous across segments. */
    private fun sineShort(
        frames: Int,
        sampleRate: Int,
        amplitude: Float,
        startFrame: Int = 0,
    ): ShortArray = ShortArray(frames) { i ->
        val n = startFrame + i
        (amplitude * sin(2.0 * PI * 1000.0 * n / sampleRate) * 32768.0)
            .roundToInt()
            .coerceIn(-32768, 32767)
            .toShort()
    }

    private fun whiteNoise(frames: Int, amplitude: Double, seed: Long): ShortArray {
        val random = java.util.Random(seed)
        return ShortArray(frames) {
            val value = amplitude * (2.0 * random.nextDouble() - 1.0)
            (value * 32768.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    /** RMS level in dBFS of a PCM16 slice using the implementation's `short / 32768` rule. */
    private fun rmsDb(samples: ShortArray, from: Int, count: Int): Double {
        if (count <= 0) return -160.0
        var sum = 0.0
        for (i in from until from + count) {
            val value = samples[i] / 32768.0
            sum += value * value
        }
        if (!(sum > 0.0)) return -160.0
        return max(-160.0, 10.0 * log10(sum / count))
    }

    /**
     * Parses the CSV strictly: LF-only, one trailing newline, exactly header + row, exact
     * column order, and two-decimal Locale.US numbers for every non-blank non-schema field.
     */
    private fun parseCsv(bytes: ByteArray): Map<String, String> {
        val text = String(bytes, Charsets.UTF_8)
        assertFalse("CSV must not contain CR", text.contains('\r'))
        assertTrue("CSV must end with LF", text.endsWith("\n"))
        assertFalse("CSV must not contain NaN text", text.contains("NaN"))
        assertFalse("CSV must not contain Infinity text", text.contains("Infinity"))
        val lines = text.split("\n").dropLastWhile { it.isEmpty() }
        assertEquals("CSV must contain exactly one header line and one data row", 2, lines.size)
        val header = lines[0].split(",")
        val row = lines[1].split(",")
        assertEquals(expectedHeader, header)
        assertEquals("data row must have the same number of columns as the header", header.size, row.size)
        val values = header.zip(row).toMap()
        assertEquals(expectedHeader.size, values.size)
        for ((name, value) in values) {
            if (name == "schema_version") {
                assertEquals("1", value)
            } else if (value.isNotEmpty()) {
                assertTrue("$name must be a two-decimal number, was '$value'", twoDecimals.matches(value))
                assertTrue("$name must be finite, was '$value'", value.toDouble().isFinite())
            }
        }
        return values
    }

    private fun flipByte(file: File, offset: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            val old = raf.read()
            raf.seek(offset)
            raf.write(old xor 0xff)
        }
    }

    @Test
    fun knownOneKilohertzSineMatchesTheoryAndCsvParsesByColumnName() {
        val sampleRate = 8000
        val pcm = sineShort(sampleRate, sampleRate, 0.5f)
        val file = writeSplg("sine", sampleRate, pcm)
        val out = ByteArrayOutputStream()

        // A German default locale must not leak into the CSV's decimal separator.
        val previousLocale = Locale.getDefault()
        val result: ExtendedStatsCsv.Result
        val row: Map<String, String>
        try {
            Locale.setDefault(Locale.GERMANY)
            result = ExtendedStatsCsv.write(file, out, ExtendedStatsCsv.Options(fftSize = 1024))
            row = parseCsv(out.toByteArray())
        } finally {
            Locale.setDefault(previousLocale)
        }

        val expectedLeq = 20.0 * log10(0.5 / sqrt(2.0))
        val expectedCrest = 20.0 * log10(0.5) - expectedLeq
        assertEquals(expectedLeq, result.leqDbfs.toDouble(), 0.02)
        assertEquals(expectedCrest, result.crestDb.toDouble(), 0.02)
        assertEquals("a single full-second window must equal the overall level", result.leqDbfs.toDouble(), result.l10Dbfs!!.toDouble(), 0.0)
        assertEquals(result.leqDbfs.toDouble(), result.l50Dbfs!!.toDouble(), 0.0)
        assertEquals(result.leqDbfs.toDouble(), result.l90Dbfs!!.toDouble(), 0.0)

        assertEquals(1, ExtendedStatsCsv.SCHEMA_VERSION)
        assertEquals(ExtendedStatsCsv.SCHEMA_VERSION, result.schemaVersion)
        assertEquals(sampleRate, result.sampleRate)
        assertEquals(pcm.size.toLong(), result.frameCount)
        // 8000 samples, fftSize 1024, default 50 % hop: starts 0..6656 step 512.
        assertEquals(14, result.analyzedFrameCount)
        assertNotNull("a pure tone must produce a peak", result.peakConfidence)
        assertTrue(result.peakConfidence!! in 0f..1f)
        assertNotNull("a pure tone must be an OK pitch frame", result.harmonicityScore)
        assertTrue(result.harmonicityScore!! in 0f..1f)

        assertEquals("1", row.getValue("schema_version"))
        assertEquals(expectedLeq, row.getValue("leq_dbfs").toDouble(), 0.011)
        assertEquals(expectedCrest, row.getValue("crest_db").toDouble(), 0.011)
        assertEquals("single-window Lp equals leq", row.getValue("leq_dbfs"), row.getValue("l10_dbfs"))
        assertEquals(row.getValue("leq_dbfs"), row.getValue("l50_dbfs"))
        assertEquals(row.getValue("leq_dbfs"), row.getValue("l90_dbfs"))
        assertFalse("pure-tone peak confidence must be written", row.getValue("peak_confidence").isEmpty())
        assertFalse("pure-tone harmonicity must be written", row.getValue("harmonicity_score").isEmpty())
    }

    @Test
    fun levelPercentilesUseAscendingIndexAndIncludeFinalPartialWindow() {
        val sampleRate = 8000
        val fullAmplitudes = floatArrayOf(0.5f, 0.4f, 0.32f, 0.25f, 0.2f, 0.16f, 0.125f, 0.1f, 0.08f, 0.064f)
        val partialAmplitude = 0.7f
        val partialFrames = sampleRate / 2
        val pcm = ShortArray(sampleRate * fullAmplitudes.size + partialFrames)
        var offset = 0
        for (amplitude in fullAmplitudes) {
            val segment = sineShort(sampleRate, sampleRate, amplitude, startFrame = offset)
            System.arraycopy(segment, 0, pcm, offset, segment.size)
            offset += segment.size
        }
        val tail = sineShort(partialFrames, sampleRate, partialAmplitude, startFrame = offset)
        System.arraycopy(tail, 0, pcm, offset, tail.size)

        val file = writeSplg("windows", sampleRate, pcm)
        val out = ByteArrayOutputStream()
        val result = ExtendedStatsCsv.write(file, out, ExtendedStatsCsv.Options(fftSize = 1024))
        val row = parseCsv(out.toByteArray())

        // Ten full 1 s windows plus a 0.5 s tail make 11 non-overlapping windows.
        val levels = ArrayList<Double>()
        for (windowIndex in 0 until fullAmplitudes.size + 1) {
            val from = windowIndex * sampleRate
            val count = if (windowIndex < fullAmplitudes.size) sampleRate else partialFrames
            levels.add(rmsDb(pcm, from, count))
        }
        val sorted = levels.sorted()
        val n = sorted.size
        assertEquals(11, n)
        // Lp uses sorted ascending index floor((n - 1) * (1 - p / 100)): 9, 5 and 1 here.
        assertEquals(9, ((n - 1) * 90) / 100)
        assertEquals(5, ((n - 1) * 50) / 100)
        assertEquals(1, ((n - 1) * 10) / 100)
        val expectedL10 = sorted[((n - 1) * 90) / 100]
        val expectedL50 = sorted[((n - 1) * 50) / 100]
        val expectedL90 = sorted[((n - 1) * 10) / 100]
        assertTrue("L10 >= L50 >= L90", expectedL10 >= expectedL50 && expectedL50 >= expectedL90)

        val l10 = result.l10Dbfs!!
        val l50 = result.l50Dbfs!!
        val l90 = result.l90Dbfs!!
        assertEquals(expectedL10, l10.toDouble(), 0.001)
        assertEquals(expectedL50, l50.toDouble(), 0.001)
        assertEquals(expectedL90, l90.toDouble(), 0.001)
        assertTrue(l10 >= l50)
        assertTrue(l50 >= l90)

        var peakSample = 0.0
        for (sample in pcm) peakSample = max(peakSample, abs(sample / 32768.0))
        val expectedLeq = rmsDb(pcm, 0, pcm.size)
        val expectedCrest = 20.0 * log10(peakSample) - expectedLeq
        assertEquals(expectedLeq, result.leqDbfs.toDouble(), 0.001)
        assertEquals(expectedCrest, result.crestDb.toDouble(), 0.001)

        assertEquals(expectedL10, row.getValue("l10_dbfs").toDouble(), 0.011)
        assertEquals(expectedL50, row.getValue("l50_dbfs").toDouble(), 0.011)
        assertEquals(expectedL90, row.getValue("l90_dbfs").toDouble(), 0.011)
        assertEquals(expectedLeq, row.getValue("leq_dbfs").toDouble(), 0.011)
        assertEquals(expectedCrest, row.getValue("crest_db").toDouble(), 0.011)

        // The final partial window changes the Lp indices: without it sorted[8] and sorted[0]
        // would be chosen instead of sorted[9] and sorted[1].
        val withoutPartial = levels.subList(0, fullAmplitudes.size).sorted()
        val withoutPartialL10 = withoutPartial[((withoutPartial.size - 1) * 90) / 100]
        val withoutPartialL90 = withoutPartial[0]
        assertTrue("partial window must affect L10", abs(withoutPartialL10 - expectedL10) > 0.1)
        assertTrue("partial window must affect L90", abs(withoutPartialL90 - expectedL90) > 0.1)
    }

    @Test
    fun shortCaptureHasZeroFramesAndBlankFftColumns() {
        val sampleRate = 16000
        val pcm = sineShort(400, sampleRate, 0.5f)
        val file = writeSplg("short", sampleRate, pcm)
        val out = ByteArrayOutputStream()
        // Default fftSize is 4096, larger than this 400-frame capture.
        val result = ExtendedStatsCsv.write(file, out)
        val row = parseCsv(out.toByteArray())

        assertEquals(0, result.analyzedFrameCount)
        assertEquals(400L, result.frameCount)
        assertEquals(sampleRate, result.sampleRate)
        for (name in fftColumns) {
            assertEquals("$name must be blank when there are zero analysis frames", "", row.getValue(name))
        }

        val expectedLeq = rmsDb(pcm, 0, pcm.size)
        assertEquals(expectedLeq, result.leqDbfs.toDouble(), 0.001)
        // One partial (<1 s) window equals the overall level for every Lp.
        val l10 = result.l10Dbfs!!
        val l50 = result.l50Dbfs!!
        val l90 = result.l90Dbfs!!
        assertEquals(expectedLeq, l10.toDouble(), 0.001)
        assertEquals(expectedLeq, l50.toDouble(), 0.001)
        assertEquals(expectedLeq, l90.toDouble(), 0.001)
        assertTrue(l10 >= l50 && l50 >= l90)

        var peakSample = 0.0
        for (sample in pcm) peakSample = max(peakSample, abs(sample / 32768.0))
        val expectedCrest = 20.0 * log10(peakSample) - expectedLeq
        assertEquals(expectedCrest, result.crestDb.toDouble(), 0.001)

        assertFalse("level fields must be written", row.getValue("leq_dbfs").isEmpty())
        assertFalse(row.getValue("l10_dbfs").isEmpty())
        assertFalse(row.getValue("l50_dbfs").isEmpty())
        assertFalse(row.getValue("l90_dbfs").isEmpty())
        assertFalse(row.getValue("crest_db").isEmpty())
        assertEquals(expectedLeq, row.getValue("leq_dbfs").toDouble(), 0.011)
        assertEquals(expectedLeq, row.getValue("l50_dbfs").toDouble(), 0.011)
        assertEquals(expectedCrest, row.getValue("crest_db").toDouble(), 0.011)
    }

    @Test
    fun shortSilenceHasFloorLevelsAndBlankFftColumns() {
        val sampleRate = 16000
        val pcm = ShortArray(400)
        val file = writeSplg("shortsilence", sampleRate, pcm)
        val out = ByteArrayOutputStream()
        val result = ExtendedStatsCsv.write(file, out)
        val row = parseCsv(out.toByteArray())

        assertEquals(0, result.analyzedFrameCount)
        assertEquals(400L, result.frameCount)
        assertEquals(-160.0, result.leqDbfs.toDouble(), 0.0)
        assertEquals(-160.0, result.l10Dbfs!!.toDouble(), 0.0)
        assertEquals(-160.0, result.l50Dbfs!!.toDouble(), 0.0)
        assertEquals(-160.0, result.l90Dbfs!!.toDouble(), 0.0)
        assertEquals(0.0, result.crestDb.toDouble(), 0.0)
        for (name in fftColumns) {
            assertEquals("$name must be blank for short silence", "", row.getValue(name))
        }
        assertEquals("-160.00", row.getValue("leq_dbfs"))
        assertEquals("-160.00", row.getValue("l10_dbfs"))
        assertEquals("-160.00", row.getValue("l50_dbfs"))
        assertEquals("-160.00", row.getValue("l90_dbfs"))
        assertEquals("0.00", row.getValue("crest_db"))
    }

    @Test
    fun longSilenceNeverWritesNonFiniteText() {
        val sampleRate = 16000
        val pcm = ShortArray(sampleRate * 3 / 2)
        val file = writeSplg("silence", sampleRate, pcm)
        val out = ByteArrayOutputStream()
        val result = ExtendedStatsCsv.write(file, out)
        val row = parseCsv(out.toByteArray())

        assertTrue("1.5 s at fftSize 4096 must produce frames", result.analyzedFrameCount > 0)
        assertEquals(-160.0, result.leqDbfs.toDouble(), 0.0)
        assertEquals(-160.0, result.l10Dbfs!!.toDouble(), 0.0)
        assertEquals(-160.0, result.l50Dbfs!!.toDouble(), 0.0)
        assertEquals(-160.0, result.l90Dbfs!!.toDouble(), 0.0)
        assertEquals(0.0, result.crestDb.toDouble(), 0.0)

        // SpectrumAnalyzer clamps zero-energy bins to its -140 dB floor, so PSD and robust
        // noise-floor fields are finite; no peak and no usable pitch leaves those two blank.
        assertNotNull(result.psdNoiseFloorDbfsHz)
        assertTrue(result.psdNoiseFloorDbfsHz!!.isFinite())
        assertEquals(-140.0, result.noiseFloorP10Dbfs!!.toDouble(), 1e-4)
        assertEquals(-140.0, result.noiseFloorP20Dbfs!!.toDouble(), 1e-4)
        assertEquals(-140.0, result.noiseFloorMedianDbfs!!.toDouble(), 1e-4)
        assertEquals(-140.0, result.noiseFloorP90Dbfs!!.toDouble(), 1e-4)
        assertEquals(0.0, result.noiseFloorMadDb!!.toDouble(), 1e-4)
        assertNull("flat silence must not invent a spectral peak", result.peakConfidence)
        assertNull("silence is not an OK pitch frame", result.harmonicityScore)

        assertFalse(row.getValue("psd_noise_floor_dbfs_hz").isEmpty())
        assertEquals("-140.00", row.getValue("noise_floor_p10_dbfs"))
        assertEquals("-140.00", row.getValue("noise_floor_p20_dbfs"))
        assertEquals("-140.00", row.getValue("noise_floor_median_dbfs"))
        assertEquals("-140.00", row.getValue("noise_floor_p90_dbfs"))
        assertEquals("0.00", row.getValue("noise_floor_mad_db"))
        assertEquals("", row.getValue("peak_confidence"))
        assertEquals("", row.getValue("harmonicity_score"))
    }

    @Test
    fun whiteNoisePsdIsComparableAcrossFftSizeSampleRateAndWindow() {
        data class Config(val sampleRate: Int, val fftSize: Int, val window: WindowFunction)

        val configs = listOf(
            Config(48000, 1024, WindowFunction.RECTANGULAR),
            Config(48000, 2048, WindowFunction.VON_HANN),
            Config(96000, 4096, WindowFunction.BLACKMAN_HARRIS),
        )
        val baseAmplitude = 0.2
        // Uniform white noise in [-a, a] has variance a^2 / 3. Scaling a by sqrt(fs / 48000)
        // keeps 2 * variance / fs constant, so every setup has the same expected PSD.
        val expectedPsd = 10.0 * log10(2.0 * (baseAmplitude * baseAmplitude / 3.0) / 48000.0)
        val measuredPsds = ArrayList<Double>()

        for ((index, config) in configs.withIndex()) {
            val amplitude = baseAmplitude * sqrt(config.sampleRate / 48000.0)
            val pcm = whiteNoise(config.sampleRate, amplitude, seed = 0x5EEDL + index)
            val file = writeSplg("noise_$index", config.sampleRate, pcm, blockFrames = 4096)
            val out = ByteArrayOutputStream()
            val result = ExtendedStatsCsv.write(
                file,
                out,
                ExtendedStatsCsv.Options(
                    fftSize = config.fftSize,
                    window = config.window,
                    hopFrames = config.fftSize / 2,
                    minHz = 40f,
                    maxHz = null,
                ),
            )
            val row = parseCsv(out.toByteArray())

            assertTrue("config $config must analyze frames", result.analyzedFrameCount > 0)
            val psd = result.psdNoiseFloorDbfsHz
            assertNotNull("config $config PSD", psd)
            assertEquals("config $config PSD vs white-noise theory", expectedPsd, psd!!.toDouble(), 0.75)
            assertEquals(
                "config $config CSV PSD must match Result",
                psd.toDouble(),
                row.getValue("psd_noise_floor_dbfs_hz").toDouble(),
                0.011,
            )
            measuredPsds.add(psd.toDouble())

            val p10 = result.noiseFloorP10Dbfs!!
            val p20 = result.noiseFloorP20Dbfs!!
            val median = result.noiseFloorMedianDbfs!!
            val p90 = result.noiseFloorP90Dbfs!!
            val mad = result.noiseFloorMadDb!!
            for ((label, value) in listOf(
                "p10" to p10,
                "p20" to p20,
                "median" to median,
                "p90" to p90,
                "mad" to mad,
            )) {
                assertTrue("config $config $label must be finite", value.isFinite())
            }
            assertTrue("config $config p10 <= p20", p10 <= p20)
            assertTrue("config $config p20 <= median", p20 <= median)
            assertTrue("config $config median <= p90", median <= p90)
            assertTrue("config $config mad >= 0", mad >= 0f)
            for (name in listOf(
                "noise_floor_p10_dbfs",
                "noise_floor_p20_dbfs",
                "noise_floor_median_dbfs",
                "noise_floor_p90_dbfs",
                "noise_floor_mad_db",
            )) {
                assertFalse("config $config $name must be written", row.getValue(name).isEmpty())
            }

            // All three frames are shorter than PitchDetector.minimumFrameSize(rate): 2403 at
            // 48 kHz and 4803 at 96 kHz, while fftSize is at most 4096.
            assertNull("config $config harmonicity must be null", result.harmonicityScore)
            val peak = result.peakConfidence
            if (peak != null) {
                assertTrue("config $config peak confidence must be in 0..1", peak.isFinite() && peak in 0f..1f)
            }
        }

        val spread = measuredPsds.max() - measuredPsds.min()
        assertTrue("PSD spread across N/fs/window setups was $spread dB", spread <= 0.75)
    }

    @Test
    fun harmonicityIsSampledAtFixedFrameStride() {
        val sampleRate = 16000
        val fftSize = 1024
        val frames = 8
        // Non-overlapping frames make the content of each analysis frame unambiguous.
        val options = ExtendedStatsCsv.Options(fftSize = fftSize, hopFrames = fftSize)

        // Frame 0 is the first sampled frame (indices 0, 10, ...), so it must contribute.
        val toneAtFrameZero = ShortArray(frames * fftSize)
        System.arraycopy(sineShort(fftSize, sampleRate, 0.5f), 0, toneAtFrameZero, 0, fftSize)
        val frameZeroFile = writeSplg("stride0", sampleRate, toneAtFrameZero)
        val frameZeroResult = ExtendedStatsCsv.analyze(frameZeroFile, options)
        assertEquals(frames, frameZeroResult.analyzedFrameCount)
        assertNotNull("first analysis frame is sampled for harmonicity", frameZeroResult.harmonicityScore)
        assertTrue(frameZeroResult.harmonicityScore!! in 0f..1f)

        // Frames 1..7 hold a clean tone, but the next sampled frame is index 10, which does not
        // exist here. Throttling must leave harmonicity unavailable.
        val toneAfterZero = sineShort(frames * fftSize, sampleRate, 0.5f)
        for (i in 0 until fftSize) toneAfterZero[i] = 0
        val skippedFile = writeSplg("stride1", sampleRate, toneAfterZero)
        val skippedResult = ExtendedStatsCsv.analyze(skippedFile, options)
        assertEquals(frames, skippedResult.analyzedFrameCount)
        assertNull("frames between stride samples must not contribute", skippedResult.harmonicityScore)
    }

    @Test
    fun invalidSplgThrowsWithVerificationError() {
        val garbage = tempFile("garbage")
        garbage.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
        val garbageVerification = SplgFormat.verify(garbage)
        assertFalse(garbageVerification.valid)
        val garbageVerificationError = garbageVerification.error
        assertNotNull(garbageVerificationError)
        val garbageError = assertThrows(IllegalArgumentException::class.java) {
            ExtendedStatsCsv.analyze(garbage)
        }
        val garbageMessage = garbageError.message ?: ""
        assertTrue(garbageMessage, garbageMessage.contains("Invalid SPLG file"))
        assertTrue(garbageMessage, garbageMessage.contains(garbageVerificationError!!))

        val sampleRate = 8000
        val pcm = sineShort(4000, sampleRate, 0.5f)
        val file = writeSplg("corrupt", sampleRate, pcm, blockFrames = 1024)
        // The first block starts after the 32-byte header; its payload starts after the
        // 24-byte block header. Flipping a payload byte must break the block CRC.
        val payloadOffset = SplgFormat.HEADER_SIZE.toLong() + SplgFormat.BLOCK_HEADER_SIZE
        flipByte(file, payloadOffset + 10)
        val verification = SplgFormat.verify(file)
        assertFalse("flipped payload byte must fail verification", verification.valid)
        val verificationError = verification.error
        assertNotNull(verificationError)

        val out = ByteArrayOutputStream()
        val error = assertThrows(IllegalArgumentException::class.java) {
            ExtendedStatsCsv.write(file, out)
        }
        val message = error.message ?: ""
        assertTrue(message, message.contains("Invalid SPLG file"))
        assertTrue(message, message.contains(verificationError!!))
        assertTrue(message, message.contains("CRC"))
        assertEquals("invalid input must not write any CSV bytes", 0, out.size())
    }

    @Test
    fun existingStatsCsvWriterHeaderStaysSixColumns() {
        val file = tempFile("legacy")
        StatsCsvWriter(file).use { writer ->
            writer.write(1234L, -20f, -10f, -80f, 1000f, -10f)
        }
        val lines = file.readText(Charsets.UTF_8)
            .split("\n")
            .map { it.trimEnd('\r') }
            .filter { it.isNotEmpty() }
        assertTrue("legacy writer must emit header and row", lines.size >= 2)
        val expectedLegacyHeader = "timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db"
        assertEquals(expectedLegacyHeader, lines[0])
        assertEquals(6, lines[0].split(",").size)
        assertFalse("legacy schema must not gain extended columns", lines[0].contains("schema_version"))
        assertEquals(6, lines[1].split(",").size)
    }

    @Test
    fun defaultOptionsAndHopFramesControlFrameCount() {
        val defaults = ExtendedStatsCsv.Options()
        assertEquals(4096, defaults.fftSize)
        assertEquals(WindowFunction.VON_HANN, defaults.window)
        assertTrue(defaults.subtractDc)
        assertEquals(40f, defaults.minHz)
        assertNull(defaults.maxHz)
        assertEquals(2048, defaults.hopFrames)

        val sampleRate = 8000
        val file = writeSplg("hop", sampleRate, sineShort(sampleRate, sampleRate, 0.5f))
        val defaultHop = ExtendedStatsCsv.analyze(file, ExtendedStatsCsv.Options(fftSize = 1024))
        // Starts 0, 512, ..., 6656: 14 frames.
        assertEquals(14, defaultHop.analyzedFrameCount)
        val fullHop = ExtendedStatsCsv.analyze(
            file,
            ExtendedStatsCsv.Options(fftSize = 1024, hopFrames = 1024),
        )
        // Starts 0, 1024, ..., 6144: 7 frames.
        assertEquals(7, fullHop.analyzedFrameCount)
    }

    @Test
    fun micCorrectionShiftsOnlyFftDerivedColumns() {
        val sampleRate = 16000
        val pcm = whiteNoise(sampleRate, amplitude = 0.2, seed = 0xC0FFEEL)
        val file = writeSplg("mic_correction", sampleRate, pcm)
        val baseline = ExtendedStatsCsv.analyze(file, ExtendedStatsCsv.Options(fftSize = 1024))
        val curve = MicCorrectionCurve.parseCsv(
            "frequency_hz,gain_db\n1,6\n8000,6\n",
        )
        val corrected = ExtendedStatsCsv.analyze(
            file,
            ExtendedStatsCsv.Options(fftSize = 1024, micCorrection = curve),
        )

        assertEquals(baseline.analyzedFrameCount, corrected.analyzedFrameCount)
        assertEquals(baseline.leqDbfs.toDouble(), corrected.leqDbfs.toDouble(), 1e-4)
        assertEquals(baseline.crestDb.toDouble(), corrected.crestDb.toDouble(), 1e-4)
        assertEquals(baseline.l10Dbfs!!.toDouble(), corrected.l10Dbfs!!.toDouble(), 1e-4)
        assertEquals(baseline.l50Dbfs!!.toDouble(), corrected.l50Dbfs!!.toDouble(), 1e-4)
        assertEquals(baseline.l90Dbfs!!.toDouble(), corrected.l90Dbfs!!.toDouble(), 1e-4)
        assertEquals(baseline.harmonicityScore, corrected.harmonicityScore)

        assertEquals(6.0, corrected.psdNoiseFloorDbfsHz!!.toDouble() - baseline.psdNoiseFloorDbfsHz!!.toDouble(), 0.05)
        assertEquals(6.0, corrected.noiseFloorP10Dbfs!!.toDouble() - baseline.noiseFloorP10Dbfs!!.toDouble(), 0.05)
        assertEquals(6.0, corrected.noiseFloorP20Dbfs!!.toDouble() - baseline.noiseFloorP20Dbfs!!.toDouble(), 0.05)
        assertEquals(6.0, corrected.noiseFloorMedianDbfs!!.toDouble() - baseline.noiseFloorMedianDbfs!!.toDouble(), 0.05)
        assertEquals(6.0, corrected.noiseFloorP90Dbfs!!.toDouble() - baseline.noiseFloorP90Dbfs!!.toDouble(), 0.05)
        assertEquals(baseline.noiseFloorMadDb!!.toDouble(), corrected.noiseFloorMadDb!!.toDouble(), 0.05)
    }

    @Test
    fun invalidOptionsAreRejected() {
        val file = writeSplg("badoptions", 8000, sineShort(8000, 8000, 0.5f))
        assertThrows(IllegalArgumentException::class.java) {
            ExtendedStatsCsv.analyze(file, ExtendedStatsCsv.Options(fftSize = 1000))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExtendedStatsCsv.analyze(file, ExtendedStatsCsv.Options(fftSize = 1024, hopFrames = 0))
        }
    }
}
