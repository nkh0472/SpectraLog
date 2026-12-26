package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.BaselineSnapshot
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.ThirdOctave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * JVM tests for copying one inspection reading: it must be taken from exactly
 * one frame, distinguish cursor from interpolated peaks and absolute levels
 * from baseline differences, and refuse stale or invalid readings.
 */
class ReadingCopyTest {
    private val token = 10L
    private val sampleRate = 48000
    private val fftSize = 4096
    private val binWidth = sampleRate.toFloat() / fftSize
    private val cursorHz = 10f * binWidth

    /**
     * FFT frame whose only peak is at bin 10; asymmetric neighbours make the
     * parabolic interpolation put the peak frequency off the bin centre.
     */
    private fun peakFrame(
        sessionToken: Long = token,
        peakDb: Float = -10f,
        leftDb: Float = -30f,
        rightDb: Float = -20f,
    ): SpectrumFrame {
        val values = FloatArray(fftSize / 2 + 1) { -100f }
        values[9] = leftDb
        values[10] = peakDb
        values[11] = rightDb
        val cfg = AnalysisConfig(sampleRate = sampleRate, fftSize = fftSize)
        return SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = values,
            timestampMs = 1234L,
        ).copy(
            provenance = AnalysisContext.provenance(
                cfg = cfg,
                actualSampleRate = sampleRate,
                sessionToken = sessionToken,
                micCorrectionSha256 = null,
            ),
        )
    }

    private fun frameAt(
        rate: Int,
        sessionToken: Long,
        peakDb: Float = -10f,
    ): SpectrumFrame {
        val values = FloatArray(fftSize / 2 + 1) { -100f }
        values[10] = peakDb
        val cfg = AnalysisConfig(sampleRate = rate, fftSize = fftSize)
        return SpectrumFrame(
            sampleRate = rate,
            fftSize = fftSize,
            binsDb = values,
            timestampMs = 1234L,
        ).copy(
            provenance = AnalysisContext.provenance(
                cfg = cfg,
                actualSampleRate = rate,
                sessionToken = sessionToken,
                micCorrectionSha256 = null,
            ),
        )
    }

    private fun snapshot(
        frame: SpectrumFrame?,
        baseline: BaselineSnapshot? = null,
        active: Boolean = true,
        activeToken: Long = token,
    ): ReadingSnapshot? = ReadingCopy.snapshot(
        frame = frame,
        inspectedFrequencyHz = cursorHz,
        baseline = baseline,
        minHz = 0f,
        maxHz = sampleRate / 2f,
        maxPeaks = 8,
        active = active,
        activeSessionToken = activeToken,
    )

    @Test
    fun cursorAndInterpolatedPeakComeFromTheSameFrame() {
        val frame = peakFrame()
        assertTrue(ReadingCopy.canCopy(frame, cursorHz, active = true, activeSessionToken = token))
        val result = snapshot(frame)
        assertNotNull(result)
        result!!
        assertEquals(token, result.sessionToken)
        assertEquals(1234L, result.frameTimestampMs)
        assertEquals(2, result.readings.size)

        val cursor = result.readings.single { it.source == ReadingSource.CURSOR }
        assertEquals(ReadingBasis.ABSOLUTE, cursor.basis)
        assertEquals(cursorHz, cursor.frequencyHz, 0f)
        assertEquals(-10f, cursor.levelDb, 0f)
        assertEquals(frame.dbAtFrequency(cursor.frequencyHz), cursor.levelDb, 0f)
        assertEquals("dB", cursor.unit)
        assertEquals(AnalysisMode.FFT, cursor.mode)

        val detected = PeakDetector.findDisplayPeaks(
            frame = frame,
            minHz = 0f,
            maxHz = sampleRate / 2f,
            maxPeaks = 8,
        ).single()
        val peak = result.readings.single { it.source == ReadingSource.INTERPOLATED_PEAK }
        assertEquals(ReadingBasis.ABSOLUTE, peak.basis)
        assertEquals(detected.frequencyHz, peak.frequencyHz, 0f)
        assertEquals(detected.db, peak.levelDb, 0f)
        // The interpolated peak frequency is not the cursor's bin centre.
        assertTrue(peak.frequencyHz > cursorHz)
        assertEquals("dB", peak.unit)
        assertEquals(AnalysisMode.FFT, peak.mode)
    }

    @Test
    fun snapshotStaysBoundToItsOwnFrame() {
        val first = peakFrame(peakDb = -10f)
        val second = peakFrame(peakDb = -40f)
        val earlier = snapshot(first)!!
        val later = snapshot(second)!!
        assertEquals(-10f, earlier.readings.single { it.source == ReadingSource.CURSOR }.levelDb, 0f)
        assertEquals(cursorHz, earlier.readings.single { it.source == ReadingSource.CURSOR }.frequencyHz, 0f)
        assertEquals(-40f, later.readings.single { it.source == ReadingSource.CURSOR }.levelDb, 0f)
        // Building a newer snapshot never mutates the earlier one.
        assertEquals(-10f, earlier.readings.single { it.source == ReadingSource.CURSOR }.levelDb, 0f)
    }

    @Test
    fun baselineDifferenceIsDistinctFromAbsoluteLevel() {
        val current = peakFrame(peakDb = -10f, leftDb = -30f, rightDb = -20f)
        val baselineFrame = peakFrame(sessionToken = token - 1, peakDb = -25f, leftDb = -45f, rightDb = -25f)
        val baseline = BaselineSnapshot.from(baselineFrame)
        assertNotNull(baseline)

        val result = snapshot(current, baseline)
        assertNotNull(result)
        result!!
        assertEquals(4, result.readings.size)

        val absolute = result.readings.single {
            it.source == ReadingSource.CURSOR && it.basis == ReadingBasis.ABSOLUTE
        }
        val difference = result.readings.single {
            it.source == ReadingSource.CURSOR && it.basis == ReadingBasis.BASELINE_DIFFERENCE
        }
        assertEquals(-10f, absolute.levelDb, 0f)
        assertEquals(15f, difference.levelDb, 0f)
        assertTrue(absolute.levelDb != difference.levelDb)
        assertEquals(absolute.frequencyHz, difference.frequencyHz, 0f)
        assertEquals("dB", difference.unit)
        assertEquals(AnalysisMode.FFT, difference.mode)

        val peakAbs = result.readings.single {
            it.source == ReadingSource.INTERPOLATED_PEAK && it.basis == ReadingBasis.ABSOLUTE
        }
        val peakDiff = result.readings.single {
            it.source == ReadingSource.INTERPOLATED_PEAK && it.basis == ReadingBasis.BASELINE_DIFFERENCE
        }
        assertEquals(peakAbs.frequencyHz, peakDiff.frequencyHz, 0f)
        assertTrue(peakAbs.frequencyHz > cursorHz)
        assertEquals(15f, peakDiff.levelDb, 0f)
    }

    @Test
    fun incompatibleBaselineLeavesOnlyAbsoluteReadings() {
        val current = peakFrame()
        val baseline = BaselineSnapshot.from(frameAt(rate = 44100, sessionToken = token - 1))
        assertNotNull(baseline)

        val result = snapshot(current, baseline)
        assertNotNull(result)
        result!!
        assertEquals(2, result.readings.size)
        assertTrue(result.readings.all { it.basis == ReadingBasis.ABSOLUTE })
    }

    @Test
    fun invalidOrStaleFramesCannotBeCopied() {
        assertFalse(ReadingCopy.canCopy(null, cursorHz, active = true, activeSessionToken = token))
        assertNull(snapshot(null))

        val frame = peakFrame()
        assertFalse(ReadingCopy.canCopy(frame, cursorHz, active = false, activeSessionToken = token))
        assertFalse(ReadingCopy.canCopy(frame, cursorHz, active = true, activeSessionToken = token + 1))
        assertNull(snapshot(frame, active = false))
        assertNull(snapshot(frame, activeToken = token + 1))

        assertFalse(ReadingCopy.canCopy(frame, Float.NaN, active = true, activeSessionToken = token))
        assertFalse(ReadingCopy.canCopy(frame, -1f, active = true, activeSessionToken = token))
        assertFalse(ReadingCopy.canCopy(frame, sampleRate / 2f + 1f, active = true, activeSessionToken = token))

        val unprovenanced = frame.copy(provenance = null)
        assertFalse(ReadingCopy.canCopy(unprovenanced, cursorHz, active = true, activeSessionToken = token))
        assertNull(snapshot(unprovenanced))

        val notFinite = frame.copy(binsDb = frame.binsDb.copyOf().also { it[10] = Float.NaN })
        assertFalse(ReadingCopy.canCopy(notFinite, cursorHz, active = true, activeSessionToken = token))
        assertNull(snapshot(notFinite))
    }

    @Test
    fun snapshotIsCurrentOnlyWhileItsSessionIsActive() {
        val result = snapshot(peakFrame())!!
        assertTrue(result.isCurrent(active = true, activeSessionToken = token))
        assertFalse(result.isCurrent(active = false, activeSessionToken = token))
        assertFalse(result.isCurrent(active = true, activeSessionToken = token + 1))
        assertFalse(result.isCurrent(active = true, activeSessionToken = null))
    }

    @Test
    fun readingsCarryTheFramesAnalysisMode() {
        for (mode in listOf(AnalysisMode.THIRD_OCTAVE, AnalysisMode.CQT)) {
            val cfg = AnalysisConfig(analysisMode = mode, sampleRate = sampleRate)
            val analyzer: BandSpectrumAnalyzer = when (mode) {
                AnalysisMode.THIRD_OCTAVE -> ThirdOctave.create(sampleRate)
                AnalysisMode.CQT -> ConstantQ.create(sampleRate)
                AnalysisMode.FFT -> error("band mode expected")
            }
            val raw = analyzer.analyze(FloatArray(2048))
            val frame = raw.copy(
                binsDb = FloatArray(raw.binCount) { -70f + (it % 5) },
                provenance = AnalysisContext.provenance(
                    cfg = cfg,
                    actualSampleRate = sampleRate,
                    sessionToken = token,
                    micCorrectionSha256 = null,
                ),
            )
            val minHz = frame.frequencyOfBin(0)
            val maxHz = frame.frequencyOfBin(frame.binCount - 1)
            val inspect = frame.frequencyOfBin(frame.binCount / 2)
            val result = ReadingCopy.snapshot(
                frame = frame,
                inspectedFrequencyHz = inspect,
                baseline = null,
                minHz = minHz,
                maxHz = maxHz,
                maxPeaks = 8,
                active = true,
                activeSessionToken = token,
            )
            assertNotNull("$mode", result)
            result!!
            assertTrue("$mode", result.readings.isNotEmpty())
            assertTrue("$mode", result.readings.all { it.mode == mode })
            assertEquals(frame.dbAtFrequency(inspect), result.readings.first().levelDb, 0f)
        }
    }

    private val labels = ReadingCopyLabels(
        cursor = "Cursor",
        peak = "Interpolated peak",
        absolute = "absolute",
        baselineDifference = "baseline difference",
        lineTemplate = "%1\$s · %2\$s · %3\$s: %4\$s · %5\$s",
    )

    private fun reading(
        source: ReadingSource = ReadingSource.CURSOR,
        basis: ReadingBasis = ReadingBasis.ABSOLUTE,
        frequencyHz: Float = 1000f,
        levelDb: Float = -30f,
        mode: AnalysisMode = AnalysisMode.FFT,
        unit: String = "dB",
    ): SpectrumReading = SpectrumReading(
        source = source,
        basis = basis,
        frequencyHz = frequencyHz,
        levelDb = levelDb,
        unit = unit,
        mode = mode,
    )

    @Test
    fun cursorFormattingFollowsTheFooterLocale() {
        val cursorHzValue = 1234f
        val level = -30.5f
        assertEquals("1234 Hz", ReadingCopyFormat.cursorFrequencyText(cursorHzValue, Locale.US))
        assertEquals("1234 Hz", ReadingCopyFormat.cursorFrequencyText(cursorHzValue, Locale.GERMANY))
        assertEquals("1234 Hz", ReadingCopyFormat.cursorFrequencyText(cursorHzValue, Locale.SIMPLIFIED_CHINESE))
        assertEquals("-30.5 dB", ReadingCopyFormat.cursorLevelText(reading(levelDb = level), Locale.US))
        assertEquals("-30,5 dB", ReadingCopyFormat.cursorLevelText(reading(levelDb = level), Locale.GERMANY))
        assertEquals("-30.5 dB", ReadingCopyFormat.cursorLevelText(reading(levelDb = level), Locale.SIMPLIFIED_CHINESE))
    }

    @Test
    fun peakFormattingFollowsThePeakMarkers() {
        val low = reading(source = ReadingSource.INTERPOLATED_PEAK, frequencyHz = 119.14f, levelDb = -29.6f)
        assertEquals("119 Hz", ReadingCopyFormat.peakFrequencyText(low.frequencyHz))
        assertEquals("-30 dB", ReadingCopyFormat.peakLevelText(low))
        val high = reading(source = ReadingSource.INTERPOLATED_PEAK, frequencyHz = 1234.56f, levelDb = -29.6f)
        assertEquals("1.2 kHz", ReadingCopyFormat.peakFrequencyText(high.frequencyHz))
        assertEquals("-30 dB", ReadingCopyFormat.peakLevelText(high))
    }

    @Test
    fun payloadContainsOnlyTheSelectedReadingValues() {
        val cursor = reading(frequencyHz = 1234f, levelDb = -30.5f)
        assertEquals(
            "Cursor · absolute · 1234 Hz: -30.5 dB · FFT",
            ReadingCopyFormat.payload(cursor, "FFT", labels, Locale.US),
        )
        assertEquals(
            "Cursor · absolute · 1234 Hz: -30,5 dB · FFT",
            ReadingCopyFormat.payload(cursor, "FFT", labels, Locale.GERMANY),
        )

        val peak = reading(
            source = ReadingSource.INTERPOLATED_PEAK,
            basis = ReadingBasis.BASELINE_DIFFERENCE,
            frequencyHz = 1234.56f,
            levelDb = 7.4f,
            mode = AnalysisMode.CQT,
        )
        // Peak markers keep Locale.US decimals even under a comma locale.
        assertEquals(
            "Interpolated peak · baseline difference · 1.2 kHz: 7 dB · CQT",
            ReadingCopyFormat.payload(peak, "CQT", labels, Locale.GERMANY),
        )
    }

    @Test
    fun chineseLabelsAndTemplateProduceLocalizedPayload() {
        val chinese = ReadingCopyLabels(
            cursor = "光标",
            peak = "插值峰值",
            absolute = "绝对值",
            baselineDifference = "基线差值",
            lineTemplate = "%1\$s · %2\$s · %3\$s：%4\$s · %5\$s",
        )
        val payload = ReadingCopyFormat.payload(
            reading(frequencyHz = 1000f, levelDb = -12.5f),
            "FFT",
            chinese,
            Locale.SIMPLIFIED_CHINESE,
        )
        assertEquals("光标 · 绝对值 · 1000 Hz：-12.5 dB · FFT", payload)
    }
}
