package dev.spectralog.core.dsp

import java.security.MessageDigest
import kotlin.math.log10
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [MicCorrectionCurve]: CSV parsing and validation, log-frequency
 * interpolation, clamping, SHA-256 identity, and copy-on-write application to
 * [SpectrumFrame]s. Frames are hand-built so bin frequencies are easy to predict
 * (uniform FFT bins or explicit non-uniform band frequencies).
 */
class MicCorrectionTest {
    private fun assertInvalidCsv(text: String, vararg expectedFragments: String): IllegalArgumentException {
        val error = assertThrows(IllegalArgumentException::class.java) { MicCorrectionCurve.parseCsv(text) }
        val message = error.message ?: ""
        for (fragment in expectedFragments) {
            assertTrue(
                "expected IllegalArgumentException message to contain '$fragment' but was: $message",
                message.contains(fragment, ignoreCase = true),
            )
        }
        return error
    }

    /** Independent SHA-256 implementation used to cross-check the curve's hash. */
    private fun independentSha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** CSV rows 1..count with frequency = row index Hz and gain 0 dB. */
    private fun csvRows(count: Int): String = buildString {
        for (i in 1..count) append(i).append(',').append(0).append('\n')
    }

    private fun uniformFrame(
        binsDb: FloatArray = floatArrayOf(-10f, -20f, -30f, -40f, -50f),
        sampleRate: Int = 8_000,
        fftSize: Int = 8,
        timestampMs: Long = 1234L,
        analysisMode: AnalysisMode = AnalysisMode.FFT,
    ): SpectrumFrame = SpectrumFrame(sampleRate, fftSize, binsDb, timestampMs, analysisMode = analysisMode)

    // ---------------------------------------------------------------------
    // Parsing
    // ---------------------------------------------------------------------

    @Test
    fun parsesHeaderlessCommaSeparatedCurve() {
        val curve = MicCorrectionCurve.parseCsv("100,0\n1000,3\n10000,-2\n")
        assertEquals(3, curve.points.size)
        assertEquals(
            listOf(
                MicCorrectionPoint(100f, 0f),
                MicCorrectionPoint(1000f, 3f),
                MicCorrectionPoint(10000f, -2f),
            ),
            curve.points,
        )
        assertEquals(100f, curve.minFrequencyHz, 0f)
        assertEquals(10000f, curve.maxFrequencyHz, 0f)
        assertEquals(-2f, curve.minGainDb, 0f)
        assertEquals(3f, curve.maxGainDb, 0f)
    }

    @Test
    fun computedBoundsCoverTheWholeCurveNotJustTheEndpoints() {
        val curve = MicCorrectionCurve.parseCsv("# bounds\n100,5\n1000,-3\n5000,2\n20000,-8\n")
        assertEquals(4, curve.points.size)
        assertEquals(100f, curve.minFrequencyHz, 0f)
        assertEquals(20000f, curve.maxFrequencyHz, 0f)
        // The largest gain is at the first point and the smallest at the last.
        assertEquals(-8f, curve.minGainDb, 0f)
        assertEquals(5f, curve.maxGainDb, 0f)
    }

    @Test
    fun parsesHeaderCommentsBlankLinesCrLfAndSurroundingWhitespace() {
        val text = "# measured with a reference microphone\r\n" +
            "freq_hz,gain_db\r\n" +
            "\r\n" +
            "   100 , 1.5   \r\n" +
            "   # mid-file comment\r\n" +
            " 1000,4.5\r\n" +
            "10000 , 7\r\n" +
            "\r\n"
        val curve = MicCorrectionCurve.parseCsv(text)
        assertEquals(
            listOf(
                MicCorrectionPoint(100f, 1.5f),
                MicCorrectionPoint(1000f, 4.5f),
                MicCorrectionPoint(10000f, 7f),
            ),
            curve.points,
        )

        // "frequency,gain" is another accepted header spelling.
        val commaHeader = MicCorrectionCurve.parseCsv("frequency,gain\n200,-1.5\n2000,2.5\n")
        assertEquals(
            listOf(MicCorrectionPoint(200f, -1.5f), MicCorrectionPoint(2000f, 2.5f)),
            commaHeader.points,
        )
    }

    @Test
    fun headerWithExtraColumnsIsSkippedButDataRowsStillNeedExactlyTwoColumns() {
        val curve = MicCorrectionCurve.parseCsv("freq_hz,gain_db,note\n100,0\n1000,3\n")
        assertEquals(
            listOf(MicCorrectionPoint(100f, 0f), MicCorrectionPoint(1000f, 3f)),
            curve.points,
        )
        assertInvalidCsv("freq_hz,gain_db,note\n100,0,low\n1000,3,high\n", "Line 2", "2 columns")
    }

    @Test
    fun parsesSemicolonDelimitedCurveWithHeaderCommentsAndDecimalDots() {
        val text = "  frequency ; gain \n 100 ; 0.5 \n\n# a note\n 1000.0 ; 3.25 \n"
        val curve = MicCorrectionCurve.parseCsv(text)
        assertEquals(
            listOf(MicCorrectionPoint(100f, 0.5f), MicCorrectionPoint(1000f, 3.25f)),
            curve.points,
        )

        val headerless = MicCorrectionCurve.parseCsv("100;2\n1000;4\n")
        assertEquals(
            listOf(MicCorrectionPoint(100f, 2f), MicCorrectionPoint(1000f, 4f)),
            headerless.points,
        )
    }

    @Test
    fun parsesExponentNotationAndLeadingPlusSigns() {
        val curve = MicCorrectionCurve.parseCsv("+1e2,1.5e0\n1.0E3,-2.5E-1\n")
        assertEquals(
            listOf(MicCorrectionPoint(100f, 1.5f), MicCorrectionPoint(1000f, -0.25f)),
            curve.points,
        )
    }

    @Test
    fun leadingUtf8ByteOrderMarkIsIgnoredForParsingButKeptInTheHash() {
        val text = "\uFEFF100,0\n1000,3\n"
        val curve = MicCorrectionCurve.parseCsv(text)
        assertEquals(
            listOf(MicCorrectionPoint(100f, 0f), MicCorrectionPoint(1000f, 3f)),
            curve.points,
        )
        assertEquals(independentSha256(text), curve.sha256)
        assertNotEquals(MicCorrectionCurve.parseCsv("100,0\n1000,3\n").sha256, curve.sha256)
    }

    // ---------------------------------------------------------------------
    // SHA-256 identity
    // ---------------------------------------------------------------------

    @Test
    fun sha256IsLowercaseHexOfTheExactRawUtf8Text() {
        val text = "100,0\n1000,3\n10000,-2\n"
        val curve = MicCorrectionCurve.parseCsv(text)
        assertEquals(64, curve.sha256.length)
        assertTrue(curve.sha256.all { it in '0'..'9' || it in 'a'..'f' })
        // Known vector: SHA-256 of the 19 UTF-8 bytes above.
        assertEquals("abbb63a24e2f944b6a2648a2865c0b576dfe6d26583b92cdf77ad49ef98f734f", curve.sha256)
        assertEquals(independentSha256(text), curve.sha256)

        // Non-ASCII comment text is hashed as UTF-8 bytes.
        val nonAscii = "# 麦克风校正\n100,0\n1000,3\n"
        assertEquals(independentSha256(nonAscii), MicCorrectionCurve.parseCsv(nonAscii).sha256)
    }

    @Test
    fun sha256ChangesWithRawTextEvenWhenThePointsAreIdentical() {
        val base = MicCorrectionCurve.parseCsv("100,0\n1000,3\n")
        val crlf = MicCorrectionCurve.parseCsv("100,0\r\n1000,3\r\n")
        val spaced = MicCorrectionCurve.parseCsv(" 100 , 0 \n 1000 , 3 \n")
        val commented = MicCorrectionCurve.parseCsv("# comment\n100,0\n1000,3\n")
        val headered = MicCorrectionCurve.parseCsv("freq_hz,gain_db\n100,0\n1000,3\n")

        val expectedPoints = listOf(MicCorrectionPoint(100f, 0f), MicCorrectionPoint(1000f, 3f))
        for (curve in listOf(base, crlf, spaced, commented, headered)) {
            assertEquals(expectedPoints, curve.points)
            assertTrue("hash=${curve.sha256}", curve.sha256.matches(Regex("[0-9a-f]{64}")))
        }

        // Known vectors for the LF and CRLF spellings of the same two points.
        assertEquals("fab51768fb146fdb25bffd04ab882abb8ee7fc993ed35227572d70f94666209c", base.sha256)
        assertEquals("26fb642034e6ca1d8677fd75a8b6211d5bb5be5af0299ffa58e9b1648f9a882f", crlf.sha256)

        for (other in listOf(crlf, spaced, commented, headered)) {
            assertNotEquals(base.sha256, other.sha256)
        }
        val allHashes = listOf(base, crlf, spaced, commented, headered).map { it.sha256 }
        assertEquals("hashes should all differ", allHashes.size, allHashes.toSet().size)
    }

    @Test
    fun pointsAreUnmodifiableAndCallsAreRepeatable() {
        val curve = MicCorrectionCurve.parseCsv("100,0\n1000,3\n10000,-2\n")
        @Suppress("UNCHECKED_CAST")
        val mutable = curve.points as MutableList<MicCorrectionPoint>
        assertThrows(UnsupportedOperationException::class.java) {
            mutable.add(MicCorrectionPoint(20_000f, 1f))
        }
        assertThrows(UnsupportedOperationException::class.java) {
            mutable[0] = MicCorrectionPoint(100f, 99f)
        }
        assertEquals(3, curve.points.size)
        assertEquals(MicCorrectionPoint(100f, 0f), curve.points[0])

        // No shared mutable scratch state: repeated calls return identical results.
        val first = curve.gainDbAt(500f)
        for (i in 0 until 100) assertEquals(first, curve.gainDbAt(500f), 0f)
    }

    // ---------------------------------------------------------------------
    // Interpolation and clamping
    // ---------------------------------------------------------------------

    @Test
    fun interpolatesLinearlyAgainstLogFrequency() {
        val curve = MicCorrectionCurve.parseCsv("100,0\n1000,10\n10000,0\n")
        // Exact at calibration points.
        assertEquals(0f, curve.gainDbAt(100f), 0f)
        assertEquals(10f, curve.gainDbAt(1000f), 0f)
        assertEquals(0f, curve.gainDbAt(10000f), 0f)

        // Geometric midpoints are halfway in log-frequency, so halfway in gain.
        val midLow = sqrt(100.0 * 1000.0).toFloat()
        val midHigh = sqrt(1000.0 * 10000.0).toFloat()
        assertEquals(5f, curve.gainDbAt(midLow), 1e-4f)
        assertEquals(5f, curve.gainDbAt(midHigh), 1e-4f)

        // 200 Hz is log10(2) of the way from 100 Hz to 1000 Hz.
        assertEquals((10.0 * log10(2.0)).toFloat(), curve.gainDbAt(200f), 1e-3f)

        // The interpolation is not linear in frequency: 550 Hz reads log10(5.5)*10 dB.
        val at550 = curve.gainDbAt(550f)
        assertEquals((10.0 * log10(550.0 / 100.0)).toFloat(), at550, 1e-3f)
        assertTrue("550 Hz should read above 5 dB, was $at550", at550 > 5f)

        // Second segment falls from 10 dB at 1 kHz to 0 dB at 10 kHz.
        val at3000 = curve.gainDbAt(3000f)
        assertEquals((10.0 * log10(10000.0 / 3000.0)).toFloat(), at3000, 1e-3f)
        assertTrue("3000 Hz gain=$at3000", at3000 > 5f && at3000 < 6f)
    }

    @Test
    fun twoPointCurveInterpolatesHalfwayAtGeometricMidpoint() {
        val curve = MicCorrectionCurve.parseCsv("200,-6\n500,4\n")
        assertEquals(2, curve.points.size)
        val midpoint = sqrt(200.0 * 500.0).toFloat()
        assertEquals(-1f, curve.gainDbAt(midpoint), 1e-4f)
        // Geometric midpoint of the lower half is a quarter of the log span: -6 + 2.5 dB.
        val quarter = sqrt(200.0 * midpoint.toDouble()).toFloat()
        assertEquals(-3.5f, curve.gainDbAt(quarter), 1e-3f)
    }

    @Test
    fun clampsFrequenciesOutsideTheCalibratedRange() {
        val curve = MicCorrectionCurve.parseCsv("200,3\n2000,7\n")
        assertEquals(3f, curve.gainDbAt(1f), 0f)
        assertEquals(3f, curve.gainDbAt(199.99f), 0f)
        assertEquals(3f, curve.gainDbAt(0f), 0f)
        assertEquals(3f, curve.gainDbAt(-250f), 0f)
        assertEquals(3f, curve.gainDbAt(Float.MIN_VALUE), 0f)
        assertEquals(7f, curve.gainDbAt(2000.01f), 0f)
        assertEquals(7f, curve.gainDbAt(20_000f), 0f)
        assertEquals(7f, curve.gainDbAt(Float.MAX_VALUE), 0f)
        // Just inside the range the value is interpolated, not clamped.
        val inside = curve.gainDbAt(1000f)
        assertTrue("inside gain=$inside", inside > 3f && inside < 7f)
        assertEquals((3.0 + 4.0 * log10(5.0)).toFloat(), inside, 1e-3f)
    }

    @Test
    fun nonFiniteFrequencyReturnsNeutralGain() {
        val curve = MicCorrectionCurve.parseCsv("200,3\n2000,7\n")
        // Neither endpoint gain is 0 dB, so 0f is clearly the neutral fallback.
        assertEquals(0f, curve.gainDbAt(Float.NaN), 0f)
        assertEquals(0f, curve.gainDbAt(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, curve.gainDbAt(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun interpolationIsCorrectAcrossManySegmentsAndStaysWithinPointBounds() {
        val count = 128
        val text = buildString {
            for (i in 0 until count) append(100.0 * (i + 1)).append(',').append(i * 0.5).append('\n')
        }
        val curve = MicCorrectionCurve.parseCsv(text)
        assertEquals(count, curve.points.size)
        assertEquals(0f, curve.minGainDb, 0f)
        assertEquals((count - 1) * 0.5f, curve.maxGainDb, 0f)

        // Exact hits exercise every region of the binary search.
        for (index in listOf(0, 1, 2, 63, 64, 125, 126, 127)) {
            val point = curve.points[index]
            assertEquals(point.gainDb, curve.gainDbAt(point.frequencyHz), 0f)
        }
        // Geometric midpoints of several segments blend halfway.
        for (index in listOf(0, 1, 10, 64, 125)) {
            val a = curve.points[index]
            val b = curve.points[index + 1]
            val midpoint = sqrt(a.frequencyHz.toDouble() * b.frequencyHz.toDouble()).toFloat()
            assertEquals((a.gainDb + b.gainDb) / 2f, curve.gainDbAt(midpoint), 1e-3f)
        }
        // Between adjacent points the gain stays inside that segment's endpoint gains.
        var frequency = curve.minFrequencyHz.toDouble()
        val end = curve.maxFrequencyHz.toDouble()
        while (frequency <= end) {
            val gain = curve.gainDbAt(frequency.toFloat())
            assertTrue("f=$frequency gain=$gain", gain.isFinite())
            assertTrue("f=$frequency gain=$gain", gain >= curve.minGainDb && gain <= curve.maxGainDb)
            val lowerIndex = curve.points.indexOfLast { it.frequencyHz <= frequency.toFloat() }
            if (lowerIndex in 0 until count - 1) {
                val a = curve.points[lowerIndex]
                val b = curve.points[lowerIndex + 1]
                assertTrue("f=$frequency gain=$gain", gain >= minOf(a.gainDb, b.gainDb) - 1e-4f)
                assertTrue("f=$frequency gain=$gain", gain <= maxOf(a.gainDb, b.gainDb) + 1e-4f)
            }
            frequency *= 1.07
        }
    }

    // ---------------------------------------------------------------------
    // Frame application
    // ---------------------------------------------------------------------

    @Test
    fun applyAddsPerBinGainToUniformFftFrameWithoutMutatingOriginal() {
        val curve = MicCorrectionCurve.parseCsv("500,0\n4000,6\n")
        val original = uniformFrame()
        val originalBins = original.binsDb.copyOf()
        val corrected = curve.apply(original)

        assertNotSame(original, corrected)
        assertNotSame(original.binsDb, corrected.binsDb)
        assertEquals(5, corrected.binCount)
        assertEquals(8_000, corrected.sampleRate)
        assertEquals(8, corrected.fftSize)
        assertEquals(1234L, corrected.timestampMs)
        assertEquals(AnalysisMode.FFT, corrected.analysisMode)
        assertTrue(corrected.binFrequenciesHz == null)

        // Uniform bins are 0, 1000, 2000, 3000, 4000 Hz. In log-frequency terms
        // 1 kHz is one third and 2 kHz two thirds of the way from 500 to 4000 Hz.
        assertEquals(-10f, corrected.binsDb[0], 1e-4f) // 0 Hz clamps to the 0 dB first point
        assertEquals(-18f, corrected.binsDb[1], 1e-4f) // +2 dB
        assertEquals(-26f, corrected.binsDb[2], 1e-4f) // +4 dB
        val gain3000 = 6.0 * log10(3000.0 / 500.0) / log10(4000.0 / 500.0)
        assertEquals((-40.0 + gain3000).toFloat(), corrected.binsDb[3], 1e-3f)
        assertEquals(-44f, corrected.binsDb[4], 1e-4f) // +6 dB at the last point

        // Every original bin is untouched and the result owns its array.
        assertArrayEquals(originalBins, original.binsDb, 0f)
        corrected.binsDb[0] = 999f
        assertEquals(-10f, original.binsDb[0], 0f)
    }

    @Test
    fun applySubtractsTheGainWhenInvertIsTrue() {
        val curve = MicCorrectionCurve.parseCsv("500,0\n4000,6\n")
        val original = uniformFrame()
        val originalBins = original.binsDb.copyOf()
        val inverted = curve.apply(original, invert = true)

        assertEquals(-10f, inverted.binsDb[0], 1e-4f)
        assertEquals(-22f, inverted.binsDb[1], 1e-4f)
        assertEquals(-34f, inverted.binsDb[2], 1e-4f)
        val gain3000 = 6.0 * log10(3000.0 / 500.0) / log10(4000.0 / 500.0)
        assertEquals((-40.0 - gain3000).toFloat(), inverted.binsDb[3], 1e-3f)
        assertEquals(-56f, inverted.binsDb[4], 1e-4f)
        assertArrayEquals(originalBins, original.binsDb, 0f)
    }

    @Test
    fun applyClampsDcAndBelowRangeBinsToTheFirstPoint() {
        val curve = MicCorrectionCurve.parseCsv("100,2\n1000,8\n")
        // 1 kHz sample rate over 8 points: bins at 0, 125, 250, 375 and 500 Hz.
        val original = uniformFrame(binsDb = FloatArray(5) { -20f }, sampleRate = 1_000, fftSize = 8)
        val corrected = curve.apply(original)

        // The DC bin (0 Hz) is outside the calibrated range and clamps to +2 dB.
        assertEquals(-18f, corrected.binsDb[0], 1e-4f)
        val expected125 = (2.0 + 6.0 * log10(125.0 / 100.0) / log10(1000.0 / 100.0)).toFloat()
        val expected250 = (2.0 + 6.0 * log10(250.0 / 100.0) / log10(1000.0 / 100.0)).toFloat()
        val expected375 = (2.0 + 6.0 * log10(375.0 / 100.0) / log10(1000.0 / 100.0)).toFloat()
        val expected500 = (2.0 + 6.0 * log10(500.0 / 100.0) / log10(1000.0 / 100.0)).toFloat()
        assertEquals(-20f + expected125, corrected.binsDb[1], 1e-3f)
        assertEquals(-20f + expected250, corrected.binsDb[2], 1e-3f)
        assertEquals(-20f + expected375, corrected.binsDb[3], 1e-3f)
        assertEquals(-20f + expected500, corrected.binsDb[4], 1e-3f)
        // Inverted mode clamps DC to -2 dB.
        val inverted = curve.apply(original, invert = true)
        assertEquals(-22f, inverted.binsDb[0], 1e-4f)
    }

    @Test
    fun applyUsesProvidedBinFrequenciesForNonUniformFrames() {
        val freqs = floatArrayOf(100f, 250f, 1000f, 8000f, 20000f)
        val original = SpectrumFrame(
            sampleRate = 48_000,
            fftSize = 0,
            binsDb = floatArrayOf(-30f, -20f, -10f, -5f, -1f),
            timestampMs = 555L,
            binFrequenciesHz = freqs,
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        val curve = MicCorrectionCurve.parseCsv("100,2\n1000,5\n10000,0\n")
        val corrected = curve.apply(original)

        assertEquals(-28f, corrected.binsDb[0], 1e-4f) // 100 Hz: +2 dB
        val expected250 = (2.0 + 3.0 * log10(250.0 / 100.0) / log10(1000.0 / 100.0)).toFloat()
        assertEquals(-20f + expected250, corrected.binsDb[1], 1e-3f)
        assertEquals(-5f, corrected.binsDb[2], 1e-4f) // 1 kHz: +5 dB
        val expected8000 = (5.0 - 5.0 * log10(8000.0 / 1000.0) / log10(10000.0 / 1000.0)).toFloat()
        assertEquals(-5f + expected8000, corrected.binsDb[3], 1e-3f)
        assertEquals(-1f, corrected.binsDb[4], 1e-4f) // 20 kHz clamps to the 0 dB last point

        // Frame metadata is preserved and the frequency array is a new copy.
        assertEquals(48_000, corrected.sampleRate)
        assertEquals(0, corrected.fftSize)
        assertEquals(555L, corrected.timestampMs)
        assertEquals(AnalysisMode.THIRD_OCTAVE, corrected.analysisMode)
        assertArrayEquals(freqs, corrected.binFrequenciesHz!!, 0f)
        assertNotSame(freqs, corrected.binFrequenciesHz)

        // The original frame is untouched, and changing either frame's arrays
        // afterwards does not affect the other.
        assertArrayEquals(floatArrayOf(-30f, -20f, -10f, -5f, -1f), original.binsDb, 0f)
        assertArrayEquals(floatArrayOf(100f, 250f, 1000f, 8000f, 20000f), original.binFrequenciesHz!!, 0f)
        corrected.binFrequenciesHz[0] = 50f
        corrected.binsDb[0] = 123f
        assertEquals(100f, original.binFrequenciesHz[0], 0f)
        assertEquals(-30f, original.binsDb[0], 0f)
        original.binsDb[1] = 777f
        assertEquals(-20f + expected250, corrected.binsDb[1], 1e-3f)
    }

    @Test
    fun applyLeavesNonFiniteBinsUnchangedAndCorrectsTheFiniteOnes() {
        val curve = MicCorrectionCurve.parseCsv("100,2\n1000,8\n")
        // 1 kHz sample rate over 8 points: bins at 0, 125, 250, 375 and 500 Hz.
        val original = uniformFrame(
            binsDb = floatArrayOf(Float.NaN, -20f, Float.POSITIVE_INFINITY, -30f, Float.NEGATIVE_INFINITY),
            sampleRate = 1_000,
            fftSize = 8,
        )
        val corrected = curve.apply(original)

        assertTrue(corrected.binsDb[0].isNaN())
        assertEquals(Float.POSITIVE_INFINITY, corrected.binsDb[2], 0f)
        assertEquals(Float.NEGATIVE_INFINITY, corrected.binsDb[4], 0f)

        val gain125 = (2.0 + 6.0 * log10(125.0 / 100.0)).toFloat()
        val gain375 = (2.0 + 6.0 * log10(375.0 / 100.0)).toFloat()
        assertEquals(-20f + gain125, corrected.binsDb[1], 1e-3f)
        assertEquals(-30f + gain375, corrected.binsDb[3], 1e-3f)

        // Inverted mode also skips non-finite bins.
        val inverted = curve.apply(original, invert = true)
        assertTrue(inverted.binsDb[0].isNaN())
        assertEquals(Float.POSITIVE_INFINITY, inverted.binsDb[2], 0f)
        assertEquals(Float.NEGATIVE_INFINITY, inverted.binsDb[4], 0f)
        assertEquals(-20f - gain125, inverted.binsDb[1], 1e-3f)
        assertEquals(-30f - gain375, inverted.binsDb[3], 1e-3f)

        // The original frame, including its non-finite entries, is untouched.
        assertTrue(original.binsDb[0].isNaN())
        assertEquals(Float.POSITIVE_INFINITY, original.binsDb[2], 0f)
        assertEquals(-20f, original.binsDb[1], 0f)
    }

    @Test
    fun repeatedApplicationAddsTheGainAndInvertUndoesIt() {
        val curve = MicCorrectionCurve.parseCsv("100,2\n1000,8\n20000,-4\n")
        // 48 kHz over 8 points: bins at 0, 6000, 12000, 18000 and 24000 Hz.
        val original = uniformFrame(sampleRate = 48_000, fftSize = 8)
        val once = curve.apply(original)
        val twice = curve.apply(once)
        val undone = curve.apply(once, invert = true)
        for (i in original.binsDb.indices) {
            val gain = curve.gainDbAt(original.frequencyOfBin(i))
            assertEquals(original.binsDb[i] + 2f * gain, twice.binsDb[i], 1e-3f)
            assertEquals(original.binsDb[i], undone.binsDb[i], 1e-3f)
            assertEquals(original.binsDb[i] + gain, once.binsDb[i], 1e-3f)
        }
        assertArrayEquals(floatArrayOf(-10f, -20f, -30f, -40f, -50f), original.binsDb, 0f)
    }

    // ---------------------------------------------------------------------
    // Scalar application
    // ---------------------------------------------------------------------

    @Test
    fun applyToDbAddsSubtractsClampsAndPassesNonFiniteValuesThrough() {
        val curve = MicCorrectionCurve.parseCsv("100,2\n1000,8\n")
        val gainAt500 = (2.0 + 6.0 * log10(500.0 / 100.0)).toFloat()

        assertEquals(0f, curve.applyToDb(-2f, 100f), 1e-5f)
        assertEquals(-4f, curve.applyToDb(-2f, 100f, invert = true), 1e-5f)
        assertEquals(6f, curve.applyToDb(-2f, 1000f), 1e-5f)
        assertEquals(-10f, curve.applyToDb(-2f, 1000f, invert = true), 1e-5f)
        assertEquals(-20f + gainAt500, curve.applyToDb(-20f, 500f), 1e-3f)
        assertEquals(-20f - gainAt500, curve.applyToDb(-20f, 500f, invert = true), 1e-3f)

        // Out-of-range frequencies clamp to the endpoint gains.
        assertEquals(2f, curve.applyToDb(0f, 10f), 1e-5f)
        assertEquals(8f, curve.applyToDb(0f, 100_000f), 1e-5f)
        // DC (0 Hz) is a finite frequency below the curve, so it clamps to the first gain too.
        assertEquals(2f, curve.applyToDb(0f, 0f), 1e-5f)
        assertEquals(-2f, curve.applyToDb(0f, 0f, invert = true), 1e-5f)

        // Non-finite frequencies are neutral; non-finite levels pass through unchanged.
        assertEquals(-20f, curve.applyToDb(-20f, Float.NaN), 0f)
        assertEquals(-20f, curve.applyToDb(-20f, Float.POSITIVE_INFINITY), 0f)
        assertEquals(-20f, curve.applyToDb(-20f, Float.NEGATIVE_INFINITY, invert = true), 0f)
        assertTrue(curve.applyToDb(Float.NaN, 500f).isNaN())
        assertTrue(curve.applyToDb(Float.NaN, Float.NaN).isNaN())
        assertEquals(Float.POSITIVE_INFINITY, curve.applyToDb(Float.POSITIVE_INFINITY, 500f), 0f)
        assertEquals(Float.NEGATIVE_INFINITY, curve.applyToDb(Float.NEGATIVE_INFINITY, 500f, invert = true), 0f)
    }

    @Test
    fun nonFiniteOverflowResultIsRejectedInsteadOfProducingInfinity() {
        // 3e38 dB is finite but large enough to overflow a Float level near MAX_VALUE.
        val curve = MicCorrectionCurve.parseCsv("100,0\n1000,3e38\n")
        assertEquals(3.0e38f, curve.gainDbAt(1000f), 0f)

        val scalarError = assertThrows(IllegalArgumentException::class.java) {
            curve.applyToDb(Float.MAX_VALUE, 1000f)
        }
        assertTrue(scalarError.message!!.contains("not finite"))
        val invertError = assertThrows(IllegalArgumentException::class.java) {
            curve.applyToDb(-Float.MAX_VALUE, 1000f, invert = true)
        }
        assertTrue(invertError.message!!.contains("not finite"))

        // Bin 1 of this frame sits at 1000 Hz, where the curve gain is 3e38 dB.
        val frame = uniformFrame(
            binsDb = floatArrayOf(-20f, Float.MAX_VALUE, -20f, -20f, -20f),
            sampleRate = 8_000,
            fftSize = 8,
        )
        val frameError = assertThrows(IllegalArgumentException::class.java) { curve.apply(frame) }
        assertTrue(frameError.message!!.contains("not finite"))
        // The failed call leaves the input frame untouched.
        assertArrayEquals(floatArrayOf(-20f, Float.MAX_VALUE, -20f, -20f, -20f), frame.binsDb, 0f)

        // Invert overflow through apply() is rejected too.
        val inverseCurve = MicCorrectionCurve.parseCsv("100,0\n2000,-3e38\n")
        val inverseFrame = uniformFrame(
            binsDb = floatArrayOf(-20f, -20f, Float.MAX_VALUE, -20f, -20f),
            sampleRate = 8_000,
            fftSize = 8,
        )
        assertThrows(IllegalArgumentException::class.java) { inverseCurve.apply(inverseFrame, invert = true) }
        assertArrayEquals(floatArrayOf(-20f, -20f, Float.MAX_VALUE, -20f, -20f), inverseFrame.binsDb, 0f)
    }

    // ---------------------------------------------------------------------
    // Invalid input
    // ---------------------------------------------------------------------

    @Test
    fun rejectsEmptyWhitespaceOnlyCommentOnlyAndHeaderOnlyInput() {
        assertInvalidCsv("", "no data rows")
        assertInvalidCsv("   \t \n\n", "no data rows")
        assertInvalidCsv("# only comments\n# nothing else\n", "no data rows")
        assertInvalidCsv("freq_hz,gain_db\n", "no data rows")
        assertInvalidCsv("freq_hz,gain_db\n# trailing comment\n\n", "no data rows")
        assertInvalidCsv("frequency;gain\n", "no data rows")
    }

    @Test
    fun rejectsCurvesWithFewerThanTwoPoints() {
        assertInvalidCsv("100,0\n", "at least 2", "got 1")
        assertInvalidCsv("freq_hz,gain_db\n100,0\n", "at least 2", "got 1")
        assertInvalidCsv("100;2.5\n", "at least 2", "got 1")
    }

    @Test
    fun rejectsNonFiniteValues() {
        assertInvalidCsv("100,NaN\n1000,3\n", "Line 1", "gain", "must be finite")
        assertInvalidCsv("100,0\n1000,Infinity\n", "Line 2", "gain", "must be finite")
        assertInvalidCsv("100,0\n1000,-inf\n", "Line 2", "gain", "must be finite")
        assertInvalidCsv("100,0\n1000,1e39\n", "Line 2", "gain", "must be finite")
        assertInvalidCsv("100,0\n1000,-1e999\n", "Line 2", "gain", "must be finite")
        assertInvalidCsv("NaN,0\n1000,3\n", "Line 1", "frequency", "must be finite")
        assertInvalidCsv("Infinity,0\n1000,3\n", "Line 1", "frequency", "must be finite")
        assertInvalidCsv("-Infinity,0\n1000,3\n", "Line 1", "frequency", "must be finite")
        assertInvalidCsv("1e39,0\n1000,3\n", "Line 1", "frequency", "must be finite")
        // A data row whose frequency cannot be parsed is reported before its gain.
        assertInvalidCsv("100,0\n1000,3\nabc,NaN\n", "Line 3", "frequency", "cannot parse")
    }

    @Test
    fun rejectsNonPositiveFrequencies() {
        assertInvalidCsv("0,0\n1000,3\n", "Line 1", "> 0")
        assertInvalidCsv("-100,0\n1000,3\n", "Line 1", "> 0")
        assertInvalidCsv("100,0\n0,3\n", "Line 2", "> 0")
        assertInvalidCsv("100,0\n1000,3\n-1,4\n", "Line 3", "> 0")
        assertInvalidCsv("0;2\n1000;3\n", "Line 1", "> 0")
    }

    @Test
    fun rejectsDuplicateAndNonIncreasingFrequencies() {
        assertInvalidCsv("100,0\n100,3\n", "Line 2", "strictly increasing")
        assertInvalidCsv("100,0\n100.0,3\n", "Line 2", "strictly increasing")
        assertInvalidCsv("1000,0\n100,3\n", "Line 2", "strictly increasing")
        assertInvalidCsv("100,0\n1000,1\n500,2\n", "Line 3", "strictly increasing")
        assertInvalidCsv("frequency;gain\n100;0\n100;1\n", "Line 3", "strictly increasing")
        // A non-adjacent duplicate is rejected when it appears.
        assertInvalidCsv("100,0\n200,1\n300,2\n100,3\n", "Line 4", "strictly increasing")
    }

    @Test
    fun rejectsUnparsableRowsWithLineNumbers() {
        assertInvalidCsv("abc,0\n1000,3\n", "Line 1", "cannot parse frequency", "abc")
        assertInvalidCsv("100,abc\n1000,3\n", "Line 1", "cannot parse gain", "abc")
        assertInvalidCsv("1000,3\nabc,0\n", "Line 2", "cannot parse frequency", "abc")
        assertInvalidCsv("1000,3\n100,abc\n", "Line 2", "cannot parse gain", "abc")
        // Blank lines and comments still count toward the reported line number.
        assertInvalidCsv("freq_hz,gain_db\n100,0\n\n# note\nabc,3\n", "Line 5", "cannot parse frequency", "abc")
        assertInvalidCsv("freq_hz,gain_db\n100,0\nabc,3\n", "Line 3", "cannot parse frequency", "abc")
        // Wrong column counts.
        assertInvalidCsv("100,0,5\n1000,3\n", "Line 1", "2 columns", "3")
        assertInvalidCsv("100,0,extra\n1000,3\n", "Line 1", "2 columns", "3")
        assertInvalidCsv("100\n1000\n", "Line 1", "2 columns", "1")
        assertInvalidCsv("freq_hz,gain_db\n1000,3\nnonsense\n", "Line 3", "2 columns", "1")
        // Missing fields.
        assertInvalidCsv("100, \n1000,3\n", "Line 1", "cannot parse gain", "decimal")
        assertInvalidCsv(",0\n1000,3\n", "Line 1", "cannot parse frequency", "decimal")
        assertInvalidCsv("100;abc\n1000;3\n", "Line 1", "cannot parse gain")
    }

    @Test
    fun rejectsDecimalCommasAndUnsupportedNumberSyntax() {
        // Semicolon delimiter with a decimal-comma gain: rejected, never read as 0.5.
        assertInvalidCsv("100;0,5\n1000;3\n", "Line 1", "cannot parse gain", "0,5", "decimal")
        assertInvalidCsv("frequency;gain\n100;0\n1000;3,5\n", "Line 3", "cannot parse gain", "3,5", "decimal")
        // Semicolon delimiter with a decimal-comma frequency.
        assertInvalidCsv("100,5;3\n1000;4\n", "Line 1", "cannot parse frequency", "100,5", "decimal")
        // With ',' as the delimiter a decimal-comma row simply has three columns.
        assertInvalidCsv("100,5,3\n1000,4\n", "Line 1", "2 columns", "3")
        // Java-style float suffixes, hex literals and digit underscores are not accepted.
        assertInvalidCsv("100f,0\n1000,3\n", "Line 1", "cannot parse frequency", "100f", "decimal")
        assertInvalidCsv("100,0d\n1000,3\n", "Line 1", "cannot parse gain", "0d", "decimal")
        assertInvalidCsv("0x64,0\n1000,3\n", "Line 1", "cannot parse frequency", "0x64", "decimal")
        assertInvalidCsv("1_000,0\n10000,3\n", "Line 1", "cannot parse frequency", "1_000", "decimal")
    }

    @Test
    fun firstLineStartingWithANumberIsAlwaysDataNotAHeader() {
        // "100,gain" is a malformed data row, not a header, so it must be rejected.
        assertInvalidCsv("100,gain\n100,0\n1000,3\n", "Line 1", "cannot parse gain")
        // A single-token line cannot be a header and is reported as a bad row.
        assertInvalidCsv("frequency\n100,0\n1000,3\n", "Line 1", "2 columns")
        // A non-numeric first line with extra header columns is skipped as a header.
        val curve = MicCorrectionCurve.parseCsv("Freq_Hz;Gain_dB;Unit\n100;0\n1000;3\n")
        assertEquals(
            listOf(MicCorrectionPoint(100f, 0f), MicCorrectionPoint(1000f, 3f)),
            curve.points,
        )
    }

    @Test
    fun pointCountIsCappedAt4096() {
        assertEquals(4096, MicCorrectionCurve.MAX_POINTS)
        val atLimit = MicCorrectionCurve.parseCsv(csvRows(MicCorrectionCurve.MAX_POINTS))
        assertEquals(MicCorrectionCurve.MAX_POINTS, atLimit.points.size)
        assertEquals(1f, atLimit.minFrequencyHz, 0f)
        assertEquals(4096f, atLimit.maxFrequencyHz, 0f)

        // A header and comments do not count toward the cap.
        val withHeader = MicCorrectionCurve.parseCsv(
            "freq_hz,gain_db\n# 4096 rows follow\n" + csvRows(MicCorrectionCurve.MAX_POINTS),
        )
        assertEquals(MicCorrectionCurve.MAX_POINTS, withHeader.points.size)

        assertInvalidCsv(
            csvRows(MicCorrectionCurve.MAX_POINTS + 1),
            "Line 4097",
            "too many points",
            "at most 4096",
        )
    }
}
