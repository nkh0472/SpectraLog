package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandPowerIntegrator
import dev.spectralog.core.dsp.FrameProvenance
import dev.spectralog.core.dsp.FrequencyGrid
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.dsp.enbwBins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * JVM tests for reading integrated power in a selected band: explicit range
 * confirmation, inclusive bin-centre membership, interior-only restriction,
 * unavailable explanations, the reuse of [BandPowerIntegrator.integrateBand]
 * and localized message formatting.
 */
class BandPowerReadingTest {
    private val token = 42L

    private val labels = BandPowerLabels(
        confirmTemplate = "Integrate FFT bins for %1\$s to %2\$s?\n\nEffective edges: %3\$s to %4\$s · bin count: %5\$d",
        resultTemplate = "Selected range: %1\$s to %2\$s\nEffective edges: %3\$s to %4\$s\nBins: %5\$d\nRMS-equivalent level: %6\$s",
        unavailableNoSelection = "Select a frequency range on the spectrum first.",
        unavailableNoFrame = "No current FFT frame. Start or replay an analysis first.",
        unavailableBandFrame = "Band power is only available for FFT frames. This frame uses a band analysis.",
        unavailableEdges = "This range has unsupported edges. Select a range inside the spectrum that excludes the DC and Nyquist bins.",
        unavailableEmpty = "The selected range contains no FFT bin centre.",
        unavailableNoLevel = "No usable FFT bin power in this range.",
    )

    private fun fftFrame(
        binsDb: FloatArray,
        sampleRate: Int = 8000,
        fftSize: Int = 8,
        window: WindowFunction = WindowFunction.RECTANGULAR,
        sessionToken: Long = token,
        timestampMs: Long = 1234L,
    ): SpectrumFrame {
        return SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = binsDb,
            timestampMs = timestampMs,
        ).copy(
            provenance = fftProvenance(
                sessionToken = sessionToken,
                sampleRate = sampleRate,
                fftSize = fftSize,
                binCount = binsDb.size,
                window = window,
            ),
        )
    }

    /** FFT provenance for synthetic frames, including tiny fftSizes. */
    private fun fftProvenance(
        sessionToken: Long = token,
        sampleRate: Int = 8000,
        fftSize: Int = 8,
        binCount: Int = fftSize / 2 + 1,
        window: WindowFunction = WindowFunction.RECTANGULAR,
    ): FrameProvenance {
        val base = AnalysisContext.provenance(
            cfg = AnalysisConfig(
                sampleRate = sampleRate,
                fftSize = 4096,
                window = window,
            ),
            actualSampleRate = sampleRate,
            sessionToken = sessionToken,
            micCorrectionSha256 = null,
        )
        return base.copy(
            identity = base.identity.copy(
                analysisMode = AnalysisMode.FFT,
                sampleRate = sampleRate,
                fftSize = fftSize,
                window = window,
            ),
            grid = FrequencyGrid.UniformFft(
                sampleRate = sampleRate,
                fftSize = fftSize,
                binCount = binCount,
            ),
        )
    }

    private fun flatFrame(
        levelDb: Float = -20f,
        window: WindowFunction = WindowFunction.RECTANGULAR,
    ): SpectrumFrame = fftFrame(
        binsDb = FloatArray(5) { levelDb },
        window = window,
    )

    private fun bandFrame(mode: AnalysisMode): SpectrumFrame {
        val cfg = AnalysisConfig(
            sampleRate = 48000,
            fftSize = 4096,
            analysisMode = mode,
        )
        return SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-30f, -30f),
            timestampMs = 1L,
            binFrequenciesHz = floatArrayOf(1000f, 2000f),
            analysisMode = mode,
        ).copy(
            provenance = AnalysisContext.provenance(
                cfg = cfg,
                actualSampleRate = 48000,
                sessionToken = token,
                micCorrectionSha256 = null,
            ),
        )
    }

    private fun analyzedFrame(
        window: WindowFunction,
        frequencies: List<Double>,
        amplitude: Double = 0.25,
        sampleRate: Int = 48000,
        fftSize: Int = 4096,
    ): SpectrumFrame {
        val samples = FloatArray(fftSize) { index ->
            frequencies.sumOf { frequency ->
                amplitude * sin(2.0 * PI * frequency * index / sampleRate)
            }.toFloat()
        }
        val analyzed = SpectrumAnalyzer(
            sampleRate = sampleRate,
            fftSize = fftSize,
            window = window,
            subtractDc = true,
        ).use { it.analyze(samples, 0L) }
        return analyzed.copy(
            provenance = AnalysisContext.provenance(
                cfg = AnalysisConfig(sampleRate = sampleRate, fftSize = fftSize, window = window),
                actualSampleRate = sampleRate,
                sessionToken = token,
                micCorrectionSha256 = null,
            ),
        )
    }

    private fun planFor(
        frame: SpectrumFrame?,
        range: ClosedFloatingPointRange<Float>,
        window: WindowFunction = WindowFunction.RECTANGULAR,
        active: Boolean = true,
        activeSessionToken: Long? = token,
    ): BandPowerPlanResult = BandPowerQuery.plan(
        frame = frame,
        window = window,
        rangeHz = range,
        active = active,
        activeSessionToken = activeSessionToken,
    )

    private fun readyPlan(
        frame: SpectrumFrame?,
        range: ClosedFloatingPointRange<Float>,
        window: WindowFunction = WindowFunction.RECTANGULAR,
        active: Boolean = true,
        activeSessionToken: Long? = token,
    ): BandPowerPlan {
        val result = planFor(frame, range, window, active, activeSessionToken)
        assertTrue("expected Ready, was $result", result is BandPowerPlanResult.Ready)
        return (result as BandPowerPlanResult.Ready).plan
    }

    private fun unavailableReason(
        frame: SpectrumFrame?,
        range: ClosedFloatingPointRange<Float>,
        window: WindowFunction = WindowFunction.RECTANGULAR,
        active: Boolean = true,
        activeSessionToken: Long? = token,
    ): BandPowerUnavailable {
        val result = planFor(frame, range, window, active, activeSessionToken)
        assertTrue("expected Unavailable, was $result", result is BandPowerPlanResult.Unavailable)
        return (result as BandPowerPlanResult.Unavailable).reason
    }

    private fun readingFor(plan: BandPowerPlan): BandPowerReading {
        val result = BandPowerQuery.integrate(plan, active = true, activeSessionToken = token)
        assertTrue("expected Available, was $result", result is BandPowerResult.Available)
        return (result as BandPowerResult.Available).reading
    }

    // --- Acceptance: the 1500 Hz reference tone -----------------------------

    @Test
    fun referenceToneInBandReadsRmsEquivalentDbfs() {
        val frame = analyzedFrame(WindowFunction.RECTANGULAR, listOf(1500.0))
        // 1500 Hz is exactly bin 128 of a 4096-point FFT at 48 kHz.
        val plan = readyPlan(frame, 1495f..1505f)
        assertEquals(1, plan.binCount)
        assertEquals(1494.14f, plan.effectiveMinHz, 0.01f)
        assertEquals(1505.86f, plan.effectiveMaxHz, 0.01f)

        val reading = readingFor(plan)
        assertEquals("peak 0.25 sine reads -15.05 dBFS RMS-equivalent", -15.05, reading.rmsDbfs.toDouble(), 0.15)
        assertEquals(1, reading.binCount)
        assertEquals(plan.effectiveMinHz, reading.effectiveMinHz, 0f)
        assertEquals(plan.effectiveMaxHz, reading.effectiveMaxHz, 0f)

        val core = BandPowerIntegrator.integrateBand(
            frame = frame,
            window = WindowFunction.RECTANGULAR,
            minHz = 1495f,
            maxHz = 1505f,
        )
        assertNotNull(core.dbfs)
        assertEquals(core.dbfs!!, reading.rmsDbfs, 1e-4f)
        assertEquals(core.binCount, reading.binCount)
    }

    @Test
    fun excludingTheToneBinDropsTheReading() {
        val frame = analyzedFrame(WindowFunction.RECTANGULAR, listOf(1500.0))
        val included = readingFor(readyPlan(frame, 1495f..1505f))
        val excluded = readingFor(readyPlan(frame, 1520f..1560f))
        assertTrue(
            "excluding bin 128 must be far below the in-band reading",
            excluded.rmsDbfs < included.rmsDbfs - 20f,
        )
    }

    @Test
    fun changingWindowUsesTheProducingWindowAndKeepsTheSameRmsLevel() {
        val frame = analyzedFrame(WindowFunction.VON_HANN, listOf(1500.0))
        // Caller passes a different window; the frame's provenance window wins.
        val plan = readyPlan(frame, 1480f..1520f, window = WindowFunction.RECTANGULAR)
        assertEquals(WindowFunction.VON_HANN, plan.window)
        val reading = readingFor(plan)
        assertEquals(-15.05, reading.rmsDbfs.toDouble(), 0.15)

        val core = BandPowerIntegrator.integrateBand(
            frame = frame,
            window = WindowFunction.VON_HANN,
            minHz = 1480f,
            maxHz = 1520f,
        )
        assertNotNull(core.dbfs)
        assertEquals(core.dbfs!!, reading.rmsDbfs, 1e-4f)
    }

    @Test
    fun secondEqualPowerToneAddsAboutThreeDecibels() {
        val single = readingFor(
            readyPlan(
                analyzedFrame(WindowFunction.RECTANGULAR, listOf(1500.0)),
                1495f..1505f,
            ),
        )
        val double = readingFor(
            readyPlan(
                analyzedFrame(WindowFunction.RECTANGULAR, listOf(1500.0, 3000.0)),
                1480f..3020f,
            ),
        )
        assertEquals("each tone contributes amplitude 0.25 RMS", -15.05, single.rmsDbfs.toDouble(), 0.15)
        assertEquals(-15.05 + 3.0103, double.rmsDbfs.toDouble(), 0.2)
        assertEquals(3.0103, (double.rmsDbfs - single.rmsDbfs).toDouble(), 0.15)
    }

    // --- Synthetic frames: bin edges, membership and integration ------------

    @Test
    fun inclusiveBinCentresProduceBinCellEffectiveEdges() {
        val frame = flatFrame(levelDb = -20f)
        // fs = 8000, N = 8: bin centres are 0, 1000, 2000, 3000, 4000 Hz.
        val plan = readyPlan(frame, 1000f..3000f)
        assertEquals(3, plan.binCount)
        assertEquals(500f, plan.effectiveMinHz, 0f)
        assertEquals(3500f, plan.effectiveMaxHz, 0f)

        val reading = readingFor(plan)
        val expected = 10.0 * log10(3.0 * 0.5 * 10.0.pow(-20.0 / 10.0))
        assertEquals(expected.toFloat(), reading.rmsDbfs, 1e-4f)
        assertEquals(3, reading.binCount)
    }

    @Test
    fun bothRangeEdgesIncludeTheirBinCentre() {
        // Range ending exactly on the bin centre at 2000 Hz includes that bin.
        val twoBins = readyPlan(flatFrame(), 1000f..2000f)
        assertEquals(2, twoBins.binCount)
        assertEquals(500f, twoBins.effectiveMinHz, 0f)
        assertEquals(2500f, twoBins.effectiveMaxHz, 0f)

        // One hertz short of the centre excludes it.
        val oneBin = readyPlan(flatFrame(), 1000f..1999f)
        assertEquals(1, oneBin.binCount)
        assertEquals(500f, oneBin.effectiveMinHz, 0f)
        assertEquals(1500f, oneBin.effectiveMaxHz, 0f)

        // Slightly wider than the centres still selects the same bins.
        val sameBins = readyPlan(flatFrame(), 999.5f..2000.5f)
        assertEquals(2, sameBins.binCount)
        assertEquals(500f, sameBins.effectiveMinHz, 0f)
        assertEquals(2500f, sameBins.effectiveMaxHz, 0f)
    }

    @Test
    fun nonFiniteBinsAreSkippedForCountAndEdges() {
        val bins = FloatArray(5) { -20f }
        bins[3] = Float.NaN
        val frame = fftFrame(bins)
        val plan = readyPlan(frame, 1000f..3000f)
        assertEquals(2, plan.binCount)
        assertEquals(500f, plan.effectiveMinHz, 0f)
        assertEquals(2500f, plan.effectiveMaxHz, 0f)

        val reading = readingFor(plan)
        val expected = 10.0 * log10(2.0 * 0.5 * 10.0.pow(-20.0 / 10.0))
        assertEquals(expected.toFloat(), reading.rmsDbfs, 1e-4f)
        assertEquals(2, reading.binCount)
    }

    @Test
    fun producingWindowFromProvenanceDefinesEnbw() {
        val frame = flatFrame(window = WindowFunction.VON_HANN)
        val plan = readyPlan(frame, 1000f..3000f)
        assertEquals(WindowFunction.VON_HANN, plan.window)
        // Three bins of -20 dB, divided by the von Hann ENBW for this FFT size.
        val expected = 10.0 * log10(
            (3.0 * 0.5 * 10.0.pow(-20.0 / 10.0)) / enbwBins(WindowFunction.VON_HANN, 8),
        )
        val reading = readingFor(plan)
        assertEquals(expected.toFloat(), reading.rmsDbfs, 1e-4f)
        val core = BandPowerIntegrator.integrateBand(
            frame = frame,
            window = WindowFunction.VON_HANN,
            minHz = 1000f,
            maxHz = 3000f,
        )
        assertEquals(core.dbfs!!, reading.rmsDbfs, 1e-4f)
    }

    // --- Interior bins only, empty ranges and unsupported edges -------------

    @Test
    fun dcAndNyquistBinsAreUnsupportedEdges() {
        val frame = flatFrame()
        assertEquals(
            BandPowerUnavailable.UNSUPPORTED_EDGES,
            unavailableReason(frame, 0f..1000f),
        )
        assertEquals(
            BandPowerUnavailable.UNSUPPORTED_EDGES,
            unavailableReason(frame, 0f..3000f),
        )
        assertEquals(
            BandPowerUnavailable.UNSUPPORTED_EDGES,
            unavailableReason(frame, 1000f..4000f),
        )
        assertEquals(
            BandPowerUnavailable.UNSUPPORTED_EDGES,
            unavailableReason(frame, 3000f..4000f),
        )
        // Bin 3 (3000 Hz) is the highest interior bin for N = 8.
        val topInterior = readyPlan(frame, 3000f..3999f)
        assertEquals(1, topInterior.binCount)
        assertEquals(2500f, topInterior.effectiveMinHz, 0f)
        assertEquals(3500f, topInterior.effectiveMaxHz, 0f)
    }

    @Test
    fun outOfSpectrumAndReversedEdgesAreUnsupported() {
        val frame = flatFrame()
        assertEquals(BandPowerUnavailable.UNSUPPORTED_EDGES, unavailableReason(frame, -10f..1000f))
        assertEquals(BandPowerUnavailable.UNSUPPORTED_EDGES, unavailableReason(frame, 1000f..4001f))
        assertEquals(BandPowerUnavailable.UNSUPPORTED_EDGES, unavailableReason(frame, 3000f..1000f))
        assertEquals(BandPowerUnavailable.UNSUPPORTED_EDGES, unavailableReason(frame, Float.NaN..2000f))
        assertEquals(BandPowerUnavailable.UNSUPPORTED_EDGES, unavailableReason(frame, 1000f..Float.POSITIVE_INFINITY))
    }

    @Test
    fun rangesWithoutABinCentreAreEmpty() {
        val frame = flatFrame()
        assertEquals(BandPowerUnavailable.EMPTY_RANGE, unavailableReason(frame, 500f..999f))
        assertEquals(BandPowerUnavailable.EMPTY_RANGE, unavailableReason(frame, 3500f..3999f))
        assertEquals(BandPowerUnavailable.EMPTY_RANGE, unavailableReason(frame, 1500f..1500f))
    }

    @Test
    fun bandFramesAndNonUniformFramesAreUnavailable() {
        assertEquals(
            BandPowerUnavailable.BAND_FRAME,
            unavailableReason(bandFrame(AnalysisMode.THIRD_OCTAVE), 900f..2100f),
        )
        assertEquals(
            BandPowerUnavailable.BAND_FRAME,
            unavailableReason(bandFrame(AnalysisMode.CQT), 900f..2100f),
        )
        val singleBinFrame = fftFrame(FloatArray(2) { -20f }, fftSize = 1)
        assertEquals(
            BandPowerUnavailable.BAND_FRAME,
            unavailableReason(singleBinFrame, 0f..1000f),
        )
    }

    @Test
    fun missingStaleAndInactiveFramesAreUnavailable() {
        val frame = flatFrame()
        assertEquals(BandPowerUnavailable.NO_FRAME, unavailableReason(null, 1000f..2000f))
        assertEquals(
            BandPowerUnavailable.NO_FRAME,
            unavailableReason(frame, 1000f..2000f, active = false),
        )
        assertEquals(
            BandPowerUnavailable.NO_FRAME,
            unavailableReason(frame, 1000f..2000f, activeSessionToken = token + 1),
        )
        val withoutProvenance = SpectrumFrame(
            sampleRate = 8000,
            fftSize = 8,
            binsDb = FloatArray(5) { -20f },
            timestampMs = 0L,
        )
        assertEquals(
            BandPowerUnavailable.NO_FRAME,
            unavailableReason(withoutProvenance, 1000f..2000f),
        )
    }

    @Test
    fun nullSelectionIsReportedBeforeFrameProblems() {
        val result = BandPowerQuery.plan(
            frame = null,
            window = WindowFunction.RECTANGULAR,
            rangeHz = null,
            active = false,
            activeSessionToken = null,
        )
        assertTrue(result is BandPowerPlanResult.Unavailable)
        assertEquals(BandPowerUnavailable.NO_SELECTION, (result as BandPowerPlanResult.Unavailable).reason)
    }

    @Test
    fun allNonFiniteBinsAreUnavailable() {
        val frame = fftFrame(FloatArray(5) { Float.NaN })
        assertEquals(
            BandPowerUnavailable.NO_LEVEL,
            unavailableReason(frame, 1000f..3000f),
        )
    }

    // --- Integration lifecycle ----------------------------------------------

    @Test
    fun stalePlanIsRefusedAtIntegration() {
        val plan = readyPlan(flatFrame(), 1000f..3000f)
        assertTrue(plan.isCurrent(active = true, activeSessionToken = token))
        assertFalse(plan.isCurrent(active = false, activeSessionToken = token))
        assertFalse(plan.isCurrent(active = true, activeSessionToken = token + 1))

        val inactive = BandPowerQuery.integrate(plan, active = false, activeSessionToken = token)
        assertTrue(inactive is BandPowerResult.Unavailable)
        assertEquals(BandPowerUnavailable.NO_FRAME, (inactive as BandPowerResult.Unavailable).reason)

        val otherSession = BandPowerQuery.integrate(plan, active = true, activeSessionToken = token + 1)
        assertTrue(otherSession is BandPowerResult.Unavailable)
        assertEquals(BandPowerUnavailable.NO_FRAME, (otherSession as BandPowerResult.Unavailable).reason)
    }

    @Test
    fun integrationWithoutUsablePowerIsUnavailable() {
        val frame = fftFrame(FloatArray(5) { Float.NaN })
        val plan = BandPowerPlan(
            frame = frame,
            window = WindowFunction.RECTANGULAR,
            selectedMinHz = 1000f,
            selectedMaxHz = 3000f,
            effectiveMinHz = 500f,
            effectiveMaxHz = 3500f,
            binCount = 0,
            sessionToken = token,
            frameTimestampMs = 1234L,
        )
        val result = BandPowerQuery.integrate(plan, active = true, activeSessionToken = token)
        assertTrue(result is BandPowerResult.Unavailable)
        assertEquals(BandPowerUnavailable.NO_LEVEL, (result as BandPowerResult.Unavailable).reason)
    }

    @Test
    fun planIsBoundToTheSessionTokenAndFrameTimestamp() {
        val plan = readyPlan(
            fftFrame(FloatArray(5) { -20f }, timestampMs = 777L),
            1000f..3000f,
        )
        assertEquals(token, plan.sessionToken)
        assertEquals(777L, plan.frameTimestampMs)
    }

    // --- Action state helper -------------------------------------------------

    @Test
    fun actionStateTracksSelectionAndTunerMode() {
        assertEquals(
            BandPowerActionState.HIDE,
            BandPowerQuery.actionState(1000f..2000f, tunerMode = true),
        )
        assertEquals(
            BandPowerActionState.DISABLED,
            BandPowerQuery.actionState(null, tunerMode = false),
        )
        assertEquals(
            BandPowerActionState.DISABLED,
            BandPowerQuery.actionState(1000f..1000f, tunerMode = false),
        )
        assertEquals(
            BandPowerActionState.DISABLED,
            BandPowerQuery.actionState(2000f..1000f, tunerMode = false),
        )
        assertEquals(
            BandPowerActionState.DISABLED,
            BandPowerQuery.actionState(Float.NaN..2000f, tunerMode = false),
        )
        assertEquals(
            BandPowerActionState.ENABLED,
            BandPowerQuery.actionState(1000f..2000f, tunerMode = false),
        )
    }

    // --- Formatting and labels ----------------------------------------------

    @Test
    fun frequencyAndDbfsFormattingFollowTheLocale() {
        assertEquals("—", BandPowerFormat.frequencyText(0f, Locale.US))
        assertEquals("—", BandPowerFormat.frequencyText(-5f, Locale.US))
        assertEquals("—", BandPowerFormat.frequencyText(Float.NaN, Locale.US))
        assertEquals("500 Hz", BandPowerFormat.frequencyText(500f, Locale.US))
        assertEquals("1494 Hz", BandPowerFormat.frequencyText(1494.14f, Locale.US))
        assertEquals("1500 Hz", BandPowerFormat.frequencyText(1500f, Locale.US))
        assertEquals("1235 Hz", BandPowerFormat.frequencyText(1234.56f, Locale.GERMANY))
        assertEquals("-15.1 dBFS", BandPowerFormat.dbfsText(-15.0515f, Locale.US))
        assertEquals("-15,1 dBFS", BandPowerFormat.dbfsText(-15.0515f, Locale.GERMANY))
        assertEquals("—", BandPowerFormat.dbfsText(Float.NaN, Locale.US))
        assertEquals("—", BandPowerFormat.dbfsText(Float.POSITIVE_INFINITY, Locale.US))
    }

    @Test
    fun confirmationAndResultMessagesShowEffectiveEdgesBinsAndLevel() {
        val plan = readyPlan(flatFrame(), 1000f..3000f)
        assertEquals(
            "Integrate FFT bins for 1000 Hz to 3000 Hz?\n\nEffective edges: 500 Hz to 3500 Hz · bin count: 3",
            BandPowerFormat.confirmMessage(plan, labels, Locale.US),
        )
        val reading = BandPowerReading(
            selectedMinHz = 1000f,
            selectedMaxHz = 3000f,
            effectiveMinHz = 500f,
            effectiveMaxHz = 3500f,
            binCount = 3,
            rmsDbfs = -18.2387f,
        )
        assertEquals(
            "Selected range: 1000 Hz to 3000 Hz\nEffective edges: 500 Hz to 3500 Hz\nBins: 3\nRMS-equivalent level: -18.2 dBFS",
            BandPowerFormat.resultMessage(reading, labels, Locale.US),
        )
        assertEquals(
            "Selected range: 1000 Hz to 3000 Hz\nEffective edges: 500 Hz to 3500 Hz\nBins: 3\nRMS-equivalent level: -18,2 dBFS",
            BandPowerFormat.resultMessage(reading, labels, Locale.GERMANY),
        )
    }

    @Test
    fun eachUnavailableReasonHasItsOwnExplanation() {
        assertEquals(labels.unavailableNoSelection, BandPowerFormat.unavailableMessage(BandPowerUnavailable.NO_SELECTION, labels))
        assertEquals(labels.unavailableNoFrame, BandPowerFormat.unavailableMessage(BandPowerUnavailable.NO_FRAME, labels))
        assertEquals(labels.unavailableBandFrame, BandPowerFormat.unavailableMessage(BandPowerUnavailable.BAND_FRAME, labels))
        assertEquals(labels.unavailableEdges, BandPowerFormat.unavailableMessage(BandPowerUnavailable.UNSUPPORTED_EDGES, labels))
        assertEquals(labels.unavailableEmpty, BandPowerFormat.unavailableMessage(BandPowerUnavailable.EMPTY_RANGE, labels))
        assertEquals(labels.unavailableNoLevel, BandPowerFormat.unavailableMessage(BandPowerUnavailable.NO_LEVEL, labels))
        val reasons = BandPowerUnavailable.values().toList()
        val explained = reasons.map { BandPowerFormat.unavailableMessage(it, labels) }
        assertEquals("every reason has a distinct explanation", reasons.size, explained.toSet().size)
    }

    @Test
    fun localizedLabelsProduceLocalizedMessage() {
        val chinese = BandPowerLabels(
            confirmTemplate = "对 %1\$s 至 %2\$s 的 FFT 频点进行积分？\n\n实际边界：%3\$s 至 %4\$s · 频点数：%5\$d",
            resultTemplate = "所选范围：%1\$s 至 %2\$s\n实际边界：%3\$s 至 %4\$s\n频点数：%5\$d\nRMS 等效电平：%6\$s",
            unavailableNoSelection = "请先在频谱上选择频率范围。",
            unavailableNoFrame = "当前没有 FFT 帧。请先开始或回放分析。",
            unavailableBandFrame = "频段功率仅适用于 FFT 帧。此帧使用频段分析。",
            unavailableEdges = "该范围的边界不受支持。请在频谱内选择排除直流和奈奎斯特频点的范围。",
            unavailableEmpty = "所选范围不包含任何 FFT 频点中心。",
            unavailableNoLevel = "该范围内没有可用的 FFT 频点功率。",
        )
        val reading = BandPowerReading(
            selectedMinHz = 1000f,
            selectedMaxHz = 2000f,
            effectiveMinHz = 500f,
            effectiveMaxHz = 1500f,
            binCount = 1,
            rmsDbfs = -15.0515f,
        )
        assertEquals(
            "所选范围：1000 Hz 至 2000 Hz\n实际边界：500 Hz 至 1500 Hz\n频点数：1\nRMS 等效电平：-15.1 dBFS",
            BandPowerFormat.resultMessage(reading, chinese, Locale.SIMPLIFIED_CHINESE),
        )
    }
}
