package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the shared evidence-based live-display decision: targets,
 * trial thresholds, decision-table order, unknown refresh rate, explicit draw
 * cap, warning hysteresis and the draw window summary.
 */
class PerformanceActionTest {

    // 48 kHz, 25 ms, 4096 FFT -> hop 1200 samples -> H = 25 ms -> 40 updates/s.
    private fun evidence(
        windowNs: Long = 1_000_000_000L,
        producerWindowNs: Long = 0L,
        effectiveHopNs: Long = 25_000_000L,
        hops: Int = 40,
        spectraProduced: Int = 40,
        deliveries: Int = 40,
        distinctDraws: Int = 40,
        longestDeliveryGapNs: Long = 25_000_000L,
        longestDrawGapNs: Long = 25_000_000L,
        processP95Ns: Long = 1_000_000L,
        overrunCount: Int = 0,
        maxConsecutiveOverruns: Int = 0,
        writeP95Ns: Long? = null,
        writeMaxNs: Long? = null,
        displayHz: Float? = 60f,
        appDrawCapHz: Float? = null,
        activeLayers: List<VisualLayer> = emptyList(),
        analysisMode: AnalysisMode = AnalysisMode.FFT,
        recording: Boolean = false,
        samplesTruncated: Boolean = false,
        measurementError: Boolean = false,
        sampleRate: Int? = 48000,
        intervalMs: Int? = 25,
        fftSize: Int? = 4096,
        hopSamples: Int? = 1200,
        workerOccupancy: Double? = 0.10,
    ) = PerformanceActionEvidence(
        effectiveHopNs = effectiveHopNs,
        windowNs = windowNs,
        producerWindowNs = producerWindowNs,
        hops = hops,
        spectraProduced = spectraProduced,
        deliveries = deliveries,
        distinctDraws = distinctDraws,
        longestDeliveryGapNs = longestDeliveryGapNs,
        longestDrawGapNs = longestDrawGapNs,
        processP95Ns = processP95Ns,
        overrunCount = overrunCount,
        maxConsecutiveOverruns = maxConsecutiveOverruns,
        writeP95Ns = writeP95Ns,
        writeMaxNs = writeMaxNs,
        displayHz = displayHz,
        appDrawCapHz = appDrawCapHz,
        activeLayers = activeLayers,
        analysisMode = analysisMode,
        recording = recording,
        samplesTruncated = samplesTruncated,
        measurementError = measurementError,
        sampleRate = sampleRate,
        intervalMs = intervalMs,
        fftSize = fftSize,
        hopSamples = hopSamples,
        workerOccupancy = workerOccupancy,
    )

    private fun decision(
        branch: DecisionBranch,
        action: RecommendedAction = RecommendedAction.REPEAT,
        hint: ActionHint = ActionHint.INCOMPLETE,
    ) = PerformanceDecision(branch = branch, action = action, hint = hint)

    // ---- targets, gap and rate helpers ------------------------------------

    @Test
    fun visibleTargetCapsProductionDisplayAndExplicitDrawCap() {
        assertEquals(40.0, visibleTargetPerSecond(40.0, 60f, null)!!, 1e-9)
        assertEquals(40.0, visibleTargetPerSecond(40.0, 120f, null)!!, 1e-9)
        assertEquals(60.0, visibleTargetPerSecond(100.0, 60f, null)!!, 1e-9)
        assertEquals(100.0, visibleTargetPerSecond(100.0, 120f, null)!!, 1e-9)
        assertEquals(30.0, visibleTargetPerSecond(100.0, 120f, 30f)!!, 1e-9)
        assertEquals(40.0, visibleTargetPerSecond(40.0, 120f, 100f)!!, 1e-9)
        // Non-positive or non-finite caps are ignored.
        assertEquals(60.0, visibleTargetPerSecond(60.0, 120f, 0f)!!, 1e-9)
        assertEquals(60.0, visibleTargetPerSecond(60.0, 120f, Float.NaN)!!, 1e-9)
        assertEquals(60.0, visibleTargetPerSecond(60.0, 120f, Float.POSITIVE_INFINITY)!!, 1e-9)
    }

    @Test
    fun unknownRefreshRateRemovesVisibleTargetEvenWithDrawCap() {
        assertNull(visibleTargetPerSecond(100.0, null, 40f))
        assertNull(visibleTargetPerSecond(100.0, null, null))
        assertNull(visibleTargetPerSecond(100.0, 0f, null))
        assertNull(visibleTargetPerSecond(100.0, Float.NaN, null))
        assertNull(visibleTargetPerSecond(100.0, Float.POSITIVE_INFINITY, null))
        assertNull(visibleTargetPerSecond(0.0, 60f, null))
        assertNull(visibleTargetPerSecond(Double.NaN, 60f, null))
    }

    @Test
    fun gapThresholdIsMaxOf150MsAndThreeTargets() {
        // 3 / 40 s = 75 ms -> 150 ms floor.
        assertEquals(150_000_000L, visibleGapThresholdNs(40.0))
        assertEquals(150_000_000L, visibleGapThresholdNs(100.0))
        // 3 / 20 s exactly 150 ms.
        assertEquals(150_000_000L, visibleGapThresholdNs(20.0))
        // 3 / 10 s = 300 ms.
        assertEquals(300_000_000L, visibleGapThresholdNs(10.0))
    }

    @Test
    fun rateIsCountOverElapsedWindow() {
        assertEquals(40.0, ratePerSecond(40, 1_000_000_000L), 1e-9)
        assertEquals(40.0, ratePerSecond(80, 2_000_000_000L), 1e-9)
        assertEquals(0.0, ratePerSecond(40, 0L), 1e-9)
        assertEquals(0.0, ratePerSecond(40, -1L), 1e-9)
    }

    // ---- decision table order ---------------------------------------------

    @Test
    fun incompleteEvidenceRepeatsWithoutSettingAdvice() {
        val cases = listOf(
            evidence(measurementError = true),
            evidence(windowNs = 0L),
            evidence(windowNs = -1L),
            evidence(hops = 0),
            evidence(effectiveHopNs = 0L),
        )
        for (case in cases) {
            val decision = decidePerformanceAction(case)
            assertEquals(DecisionBranch.INCOMPLETE, decision.branch)
            assertEquals(RecommendedAction.REPEAT, decision.action)
            assertEquals(ActionHint.INCOMPLETE, decision.hint)
            assertFalse(decision.affected)
        }
    }

    @Test
    fun slowWritesWithOverrunsRecommendComparisonRecording() {
        val byP95 = decidePerformanceAction(
            evidence(overrunCount = 2, writeP95Ns = 6_250_000L, writeMaxNs = 7_000_000L),
        )
        assertEquals(DecisionBranch.SLOW_WRITES_WITH_OVERRUNS, byP95.branch)
        assertEquals(RecommendedAction.REPEAT, byP95.action)
        assertEquals(ActionHint.SLOW_WRITES, byP95.hint)
        assertTrue(byP95.workerPressure)
        assertTrue(byP95.affected)

        val byMax = decidePerformanceAction(
            evidence(
                overrunCount = 1,
                maxConsecutiveOverruns = 3,
                writeP95Ns = null,
                writeMaxNs = 25_000_001L,
            ),
        )
        assertEquals(DecisionBranch.SLOW_WRITES_WITH_OVERRUNS, byMax.branch)
    }

    @Test
    fun slowWriteThresholdsAreStrictAtTheBoundaries() {
        // p95 at 24.99% and max exactly one hop: neither counts as slow.
        val below = decidePerformanceAction(
            evidence(
                overrunCount = 2,
                writeP95Ns = 6_249_999L,
                writeMaxNs = 25_000_000L,
            ),
        )
        assertEquals(DecisionBranch.WORKER_OVERRUNS, below.branch)

        // p95 at 25% counts as slow.
        val atP95 = decidePerformanceAction(
            evidence(overrunCount = 2, writeP95Ns = 6_250_000L),
        )
        assertEquals(DecisionBranch.SLOW_WRITES_WITH_OVERRUNS, atP95.branch)

        // Slow writes without overrun pressure do not take the write branch.
        val noPressure = decidePerformanceAction(
            evidence(writeP95Ns = 10_000_000L, writeMaxNs = 30_000_000L),
        )
        assertEquals(DecisionBranch.STABLE, noPressure.branch)
    }

    @Test
    fun workerOverrunsOnFftRecommendNextInterval() {
        val decision = decidePerformanceAction(evidence(overrunCount = 2))
        assertEquals(DecisionBranch.WORKER_OVERRUNS, decision.branch)
        assertEquals(RecommendedAction.REVIEW_SETTING, decision.action)
        assertEquals(ActionHint.FFT_NEXT_INTERVAL, decision.hint)
        assertEquals(30, decision.nextIntervalMs)
        assertTrue(decision.workerPressure)
        assertTrue(decision.affected)
    }

    @Test
    fun workerOverrunsWhenFftHopIsCappedExplainLimit() {
        val decision = decidePerformanceAction(
            evidence(
                effectiveHopNs = 85_333_333L,
                hops = 8,
                spectraProduced = 8,
                deliveries = 8,
                distinctDraws = 8,
                overrunCount = 1,
                intervalMs = 100,
                hopSamples = 4096,
            ),
        )
        assertEquals(DecisionBranch.WORKER_OVERRUNS, decision.branch)
        assertEquals(RecommendedAction.REVIEW_SETTING, decision.action)
        assertEquals(ActionHint.FFT_AT_HOP_LIMIT, decision.hint)
        assertNull(decision.nextIntervalMs)
    }

    @Test
    fun workerOverrunsOnBandBankSuggestAnotherMode() {
        for (mode in listOf(AnalysisMode.THIRD_OCTAVE, AnalysisMode.CQT)) {
            val decision = decidePerformanceAction(
                evidence(overrunCount = 2, analysisMode = mode),
            )
            assertEquals(DecisionBranch.WORKER_OVERRUNS, decision.branch)
            assertEquals(RecommendedAction.REVIEW_SETTING, decision.action)
            assertEquals(ActionHint.BAND_ALTERNATE_MODE, decision.hint)
            assertNull(decision.nextIntervalMs)
        }
    }

    @Test
    fun fivePercentOverrunsCountAsPressure() {
        val decision = decidePerformanceAction(
            evidence(hops = 40, overrunCount = 2, maxConsecutiveOverruns = 1),
        )
        assertEquals(DecisionBranch.WORKER_OVERRUNS, decision.branch)
        assertTrue(decision.workerPressure)
    }

    @Test
    fun threeConsecutiveOverrunsCountAsPressureBelowRateThreshold() {
        val decision = decidePerformanceAction(
            evidence(overrunCount = 1, maxConsecutiveOverruns = 3),
        )
        assertEquals(DecisionBranch.WORKER_OVERRUNS, decision.branch)
        assertTrue(decision.workerPressure)
    }

    @Test
    fun twoConsecutiveOverrunsBelowRateThresholdAreStable() {
        // 1 / 40 = 2.5% is below the 5% rate threshold, and only two in a row.
        val decision = decidePerformanceAction(
            evidence(overrunCount = 1, maxConsecutiveOverruns = 2),
        )
        assertEquals(DecisionBranch.STABLE, decision.branch)
        assertFalse(decision.workerPressure)
    }

    @Test
    fun lowProductionWithoutOverrunPressurePointsAtInput() {
        val lowWorkerTime = decidePerformanceAction(
            evidence(
                spectraProduced = 20,
                deliveries = 20,
                distinctDraws = 20,
                workerOccupancy = 0.2,
            ),
        )
        assertEquals(DecisionBranch.LOW_PRODUCTION, lowWorkerTime.branch)
        assertEquals(RecommendedAction.REPEAT, lowWorkerTime.action)
        assertEquals(ActionHint.INPUT_OR_SCHEDULING, lowWorkerTime.hint)
        assertTrue(lowWorkerTime.affected)

        val unmeasured = decidePerformanceAction(
            evidence(
                spectraProduced = 20,
                deliveries = 20,
                distinctDraws = 20,
                workerOccupancy = null,
            ),
        )
        assertEquals(DecisionBranch.LOW_PRODUCTION, unmeasured.branch)
    }

    @Test
    fun productionNearTargetBoundaryIsEightyPercent() {
        // 32 / 40 = 80% is near target; 31 / 40 is below.
        val atTarget = decidePerformanceAction(
            evidence(spectraProduced = 32, deliveries = 32, distinctDraws = 32),
        )
        assertEquals(DecisionBranch.STABLE, atTarget.branch)

        val belowTarget = decidePerformanceAction(
            evidence(spectraProduced = 31, deliveries = 31, distinctDraws = 31),
        )
        assertEquals(DecisionBranch.LOW_PRODUCTION, belowTarget.branch)
    }

    @Test
    fun separateProducerWindowKeepsAStretchedDeliveryWindowFromLookingLikeLowProduction() {
        // A busy main thread stretches the delivery window to 2 s, while the
        // worker still produced its usual 40 spectra/s in the latest 1 s window.
        // Production is measured against that 1 s window, and the delivery/draw
        // deficit is reported as a display problem instead of input starvation.
        val stretched = decidePerformanceAction(
            evidence(
                windowNs = 2_000_000_000L,
                producerWindowNs = 1_000_000_000L,
                hops = 40,
                spectraProduced = 40,
                deliveries = 40,
                distinctDraws = 40,
                longestDeliveryGapNs = 1_000_000_000L,
                longestDrawGapNs = 1_000_000_000L,
            ),
        )
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, stretched.branch)
        assertEquals(RecommendedAction.REPEAT, stretched.action)
        assertEquals(ActionHint.FRAME_REPLACEMENT_OR_MAIN_THREAD, stretched.hint)
        assertTrue(stretched.affected)

        // Without the producer window the same counts look like 20 spectra/s.
        val conflated = decidePerformanceAction(
            evidence(
                windowNs = 2_000_000_000L,
                hops = 40,
                spectraProduced = 40,
                deliveries = 40,
                distinctDraws = 40,
            ),
        )
        assertEquals(DecisionBranch.LOW_PRODUCTION, conflated.branch)
    }

    @Test
    fun deliveriesBelowVisibleTargetWithFewDrawsInspectMainThread() {
        val decision = decidePerformanceAction(
            evidence(
                spectraProduced = 40,
                deliveries = 20,
                distinctDraws = 10,
                activeLayers = listOf(VisualLayer.SCOPE, VisualLayer.PEAKS),
            ),
        )
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, decision.branch)
        assertEquals(RecommendedAction.REPEAT, decision.action)
        assertEquals(ActionHint.FRAME_REPLACEMENT_OR_MAIN_THREAD, decision.hint)
        assertEquals(VisualLayer.SCOPE, decision.suggestedLayer)
        assertTrue(decision.irregularVisibleUpdates)
        assertTrue(decision.affected)

        val noLayers = decidePerformanceAction(
            evidence(spectraProduced = 40, deliveries = 20, distinctDraws = 10),
        )
        assertNull(noLayers.suggestedLayer)
    }

    @Test
    fun sufficientDeliveriesWithFewDrawsSuggestActiveLayerOff() {
        val decision = decidePerformanceAction(
            evidence(
                spectraProduced = 40,
                deliveries = 40,
                distinctDraws = 15,
                activeLayers = listOf(VisualLayer.PEAKS),
            ),
        )
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, decision.branch)
        assertEquals(RecommendedAction.REPEAT, decision.action)
        assertEquals(ActionHint.DISABLE_VISUAL_LAYER, decision.hint)
        assertEquals(VisualLayer.PEAKS, decision.suggestedLayer)

        // One delivery short of the visible target flips to the delivery branch.
        val oneShort = decidePerformanceAction(
            evidence(spectraProduced = 40, deliveries = 39, distinctDraws = 15),
        )
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, oneShort.branch)

        // 80% of 40 = 32 draws is the lower boundary.
        val atBoundary = decidePerformanceAction(
            evidence(spectraProduced = 40, deliveries = 40, distinctDraws = 32),
        )
        assertEquals(DecisionBranch.STABLE, atBoundary.branch)

        val belowBoundary = decidePerformanceAction(
            evidence(spectraProduced = 40, deliveries = 40, distinctDraws = 31),
        )
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, belowBoundary.branch)
    }

    @Test
    fun longDrawGapIsIrregularOnlyAboveThreshold() {
        // H = 100 ms -> 10 updates/s; 60 Hz display -> visible target 10;
        // gap threshold = max(150 ms, 3 / 10 s) = 300 ms.
        val atThreshold = decidePerformanceAction(
            evidence(
                effectiveHopNs = 100_000_000L,
                hops = 10,
                spectraProduced = 10,
                deliveries = 10,
                distinctDraws = 10,
                longestDrawGapNs = 300_000_000L,
            ),
        )
        assertEquals(DecisionBranch.STABLE, atThreshold.branch)

        val aboveThreshold = decidePerformanceAction(
            evidence(
                effectiveHopNs = 100_000_000L,
                hops = 10,
                spectraProduced = 10,
                deliveries = 10,
                distinctDraws = 10,
                longestDrawGapNs = 300_000_001L,
            ),
        )
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, aboveThreshold.branch)

        val slowRate = decidePerformanceAction(
            evidence(
                effectiveHopNs = 100_000_000L,
                hops = 10,
                spectraProduced = 10,
                deliveries = 10,
                distinctDraws = 7,
                longestDrawGapNs = 50_000_000L,
            ),
        )
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, slowRate.branch)
    }

    @Test
    fun stableRatesKeepSettingsAndMakeNoLongRunClaim() {
        val at25Ms = decidePerformanceAction(evidence())
        assertEquals(DecisionBranch.STABLE, at25Ms.branch)
        assertEquals(RecommendedAction.KEEP_SETTINGS, at25Ms.action)
        assertEquals(ActionHint.OPTIONAL_SHORTER_INTERVAL, at25Ms.hint)
        assertFalse(at25Ms.affected)
        assertEquals(40.0, at25Ms.targetUpdatesPerSecond, 1e-9)
        assertEquals(40.0, at25Ms.visibleTargetPerSecond!!, 1e-9)
        assertTrue(at25Ms.displayRateKnown)

        // 10 ms hop (100/s), 100 produced/s and 60 evenly spaced draws/s on 60 Hz.
        val at10Ms = decidePerformanceAction(
            evidence(
                effectiveHopNs = 10_000_000L,
                hops = 100,
                spectraProduced = 100,
                deliveries = 60,
                distinctDraws = 60,
                longestDeliveryGapNs = 16_000_000L,
                longestDrawGapNs = 16_000_000L,
            ),
        )
        assertEquals(DecisionBranch.STABLE, at10Ms.branch)
        assertEquals(100.0, at10Ms.targetUpdatesPerSecond, 1e-9)
        assertEquals(60.0, at10Ms.visibleTargetPerSecond!!, 1e-9)

        // On a 120 Hz display the same 10 ms hop can target the full 100/s.
        val at120Hz = decidePerformanceAction(
            evidence(
                effectiveHopNs = 10_000_000L,
                hops = 100,
                spectraProduced = 100,
                deliveries = 100,
                distinctDraws = 100,
                displayHz = 120f,
            ),
        )
        assertEquals(DecisionBranch.STABLE, at120Hz.branch)
        assertEquals(100.0, at120Hz.visibleTargetPerSecond!!, 1e-9)
    }

    @Test
    fun unknownRefreshRateSkipsVisibleGradingButStillReportsWorkerOverruns() {
        // Production meets 1/H, but deliveries and draws are absent. Without a
        // display rate there is no visible target, so the display is not graded
        // against a guessed 60 Hz.
        val ungraded = decidePerformanceAction(
            evidence(
                displayHz = null,
                deliveries = 0,
                distinctDraws = 0,
                longestDeliveryGapNs = 1_000_000_000L,
                longestDrawGapNs = 1_000_000_000L,
            ),
        )
        assertEquals(DecisionBranch.STABLE, ungraded.branch)
        assertFalse(ungraded.displayRateKnown)
        assertNull(ungraded.visibleTargetPerSecond)
        assertFalse(ungraded.irregularVisibleUpdates)

        // Worker overruns are still reported without a display rate.
        val overrun = decidePerformanceAction(
            evidence(displayHz = null, overrunCount = 2),
        )
        assertEquals(DecisionBranch.WORKER_OVERRUNS, overrun.branch)
        assertTrue(overrun.workerPressure)
        assertFalse(overrun.displayRateKnown)

        val zeroRate = decidePerformanceAction(evidence(displayHz = 0f))
        assertFalse(zeroRate.displayRateKnown)
        assertEquals(DecisionBranch.STABLE, zeroRate.branch)

        val nanRate = decidePerformanceAction(evidence(displayHz = Float.NaN))
        assertFalse(nanRate.displayRateKnown)
        assertEquals(DecisionBranch.STABLE, nanRate.branch)
    }

    @Test
    fun displayCapChangesDeliveryBranchWithoutGuessing() {
        // H = 10 ms -> 100/s production; 120 Hz display; 50 deliveries/s; 20 draws/s.
        val base = evidence(
            effectiveHopNs = 10_000_000L,
            hops = 100,
            spectraProduced = 100,
            deliveries = 50,
            distinctDraws = 20,
            longestDeliveryGapNs = 16_000_000L,
            longestDrawGapNs = 16_000_000L,
            displayHz = 120f,
        )
        // Explicit 40 Hz draw cap: visible target 40; 50 deliveries/s is
        // sufficient, only the draws are irregular.
        val capped = decidePerformanceAction(base.copy(appDrawCapHz = 40f))
        assertEquals(40.0, capped.visibleTargetPerSecond!!, 1e-9)
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, capped.branch)

        // Without the cap the visible target is 100 and 50 deliveries/s is short.
        val uncapped = decidePerformanceAction(base)
        assertEquals(100.0, uncapped.visibleTargetPerSecond!!, 1e-9)
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, uncapped.branch)

        // A zero cap is ignored rather than treated as a target.
        val zeroCap = decidePerformanceAction(base.copy(appDrawCapHz = 0f))
        assertEquals(100.0, zeroCap.visibleTargetPerSecond!!, 1e-9)
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, zeroCap.branch)
    }

    @Test
    fun activeLayersAreOnlySuggestedWhenTheyWereOn() {
        val noneOn = decidePerformanceAction(
            evidence(deliveries = 40, distinctDraws = 15, activeLayers = emptyList()),
        )
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, noneOn.branch)
        assertNull(noneOn.suggestedLayer)

        val oneOn = decidePerformanceAction(
            evidence(
                deliveries = 40,
                distinctDraws = 15,
                activeLayers = listOf(VisualLayer.HARMONICS),
            ),
        )
        assertEquals(VisualLayer.HARMONICS, oneOn.suggestedLayer)

        val severalOn = decidePerformanceAction(
            evidence(
                deliveries = 20,
                distinctDraws = 10,
                activeLayers = listOf(VisualLayer.LOUDNESS, VisualLayer.SCOPE),
            ),
        )
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, severalOn.branch)
        assertEquals(VisualLayer.LOUDNESS, severalOn.suggestedLayer)
    }

    // ---- live-check result mapping ---------------------------------------

    @Test
    fun sixPercentSyntheticCheckStillPromptsDisplayAction() {
        // B4 regression case: 6% worker load, 40 produced/s, 15 drawn/s.
        val settings = LiveCheckSettings(
            sampleRate = 48000,
            fftSize = 4096,
            intervalMs = 25,
            hopSamples = 1200,
            analysisMode = AnalysisMode.FFT,
            useTestSignal = true,
            recording = false,
            spectrumVisible = true,
        )
        val result = LiveCheckResult(
            settings = settings,
            effectiveIntervalNs = 25_000_000L,
            windowNs = 15_000_000_000L,
            hopsCompleted = 600,
            spectraProduced = 600,
            deliveries = 600,
            distinctDraws = 225,
            longestDeliveryGapNs = 180_000_000L,
            longestDrawGapNs = 180_000_000L,
            processP95Ns = 1_500_000L,
            acquisitionP95Ns = 400_000L,
            writeP95Ns = null,
            writeMaxNs = null,
            overrunCount = 0,
            maxConsecutiveOverruns = 0,
            samplesRecorded = 0,
            samplesTruncated = false,
        )
        val decision = decidePerformanceAction(
            result.toActionEvidence(
                displayHz = 60f,
                appDrawCapHz = null,
                activeLayers = listOf(VisualLayer.SCOPE),
            ),
        )
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, decision.branch)
        assertEquals(RecommendedAction.REPEAT, decision.action)
        assertEquals(ActionHint.DISABLE_VISUAL_LAYER, decision.hint)
        assertEquals(VisualLayer.SCOPE, decision.suggestedLayer)
        assertTrue(decision.affected)
        assertEquals(40.0, decision.targetUpdatesPerSecond, 1e-9)
        assertEquals(40.0, decision.visibleTargetPerSecond!!, 1e-9)
    }

    @Test
    fun toActionEvidenceMapsEveryMeasuredField() {
        val settings = LiveCheckSettings(
            sampleRate = 48000,
            fftSize = 4096,
            intervalMs = 25,
            hopSamples = 1200,
            analysisMode = AnalysisMode.THIRD_OCTAVE,
            useTestSignal = false,
            recording = true,
            spectrumVisible = true,
            source = 3,
        )
        val result = LiveCheckResult(
            settings = settings,
            effectiveIntervalNs = 25_000_000L,
            windowNs = 15_000_000_000L,
            hopsCompleted = 600,
            spectraProduced = 600,
            deliveries = 600,
            distinctDraws = 225,
            longestDeliveryGapNs = 180_000_000L,
            longestDrawGapNs = 180_000_000L,
            processP95Ns = 1_500_000L,
            acquisitionP95Ns = 400_000L,
            writeP95Ns = 2_000_000L,
            writeMaxNs = 5_000_000L,
            overrunCount = 2,
            maxConsecutiveOverruns = 1,
            samplesRecorded = 100,
            samplesTruncated = true,
        )
        val evidence = result.toActionEvidence(
            displayHz = 60f,
            appDrawCapHz = 30f,
            activeLayers = listOf(VisualLayer.SCOPE, VisualLayer.PEAKS),
        )
        assertEquals(25_000_000L, evidence.effectiveHopNs)
        assertEquals(15_000_000_000L, evidence.windowNs)
        assertEquals(600, evidence.hops)
        assertEquals(600, evidence.spectraProduced)
        assertEquals(600, evidence.deliveries)
        assertEquals(225, evidence.distinctDraws)
        assertEquals(180_000_000L, evidence.longestDeliveryGapNs)
        assertEquals(180_000_000L, evidence.longestDrawGapNs)
        assertEquals(1_500_000L, evidence.processP95Ns)
        assertEquals(2, evidence.overrunCount)
        assertEquals(1, evidence.maxConsecutiveOverruns)
        assertEquals(2_000_000L, evidence.writeP95Ns)
        assertEquals(5_000_000L, evidence.writeMaxNs)
        assertEquals(60f, evidence.displayHz)
        assertEquals(30f, evidence.appDrawCapHz)
        assertEquals(listOf(VisualLayer.SCOPE, VisualLayer.PEAKS), evidence.activeLayers)
        assertEquals(AnalysisMode.THIRD_OCTAVE, evidence.analysisMode)
        assertTrue(evidence.recording)
        assertTrue(evidence.samplesTruncated)
        assertFalse(evidence.measurementError)
        assertEquals(48000, evidence.sampleRate)
        assertEquals(25, evidence.intervalMs)
        assertEquals(4096, evidence.fftSize)
        assertEquals(1200, evidence.hopSamples)
        assertEquals(0.06, evidence.workerOccupancy!!, 1e-9)
        assertEquals(0L, evidence.producerWindowNs)
        assertEquals(40.0, evidence.targetUpdatesPerSecond, 1e-9)
        assertEquals(30.0, evidence.visibleTargetPerSecond!!, 1e-9)
        // 2 / 600 is below 5%, but two overruns are not three in a row either,
        // so this result itself is not worker pressure.
        val decision = decidePerformanceAction(evidence)
        assertFalse(decision.workerPressure)
    }

    // ---- next supported FFT interval -------------------------------------

    private fun nextInterval(
        intervalMs: Int,
        hopSamples: Int,
        fftSize: Int = 4096,
        sampleRate: Int = 48000,
    ) = nextSupportedFftIntervalMs(
        evidence(
            intervalMs = intervalMs,
            hopSamples = hopSamples,
            fftSize = fftSize,
            sampleRate = sampleRate,
        ),
    )

    @Test
    fun nextSupportedFftIntervalSkipsIntervalsThatDoNotIncreaseHop() {
        assertEquals(15, nextInterval(10, 480))
        assertEquals(20, nextInterval(15, 720))
        assertEquals(25, nextInterval(20, 960))
        assertEquals(30, nextInterval(25, 1200))
        assertEquals(50, nextInterval(30, 1440))
        assertEquals(100, nextInterval(50, 2400))
        // 25 ms already capped at FFT 1024; 30 ms does not increase it.
        assertNull(nextInterval(25, 1024, fftSize = 1024))
        // 20 ms (960) -> 25 ms is capped at 1024, which is still an increase.
        assertEquals(25, nextInterval(20, 960, fftSize = 1024))
    }

    @Test
    fun nextSupportedFftIntervalIsNullAtFftCapOrAfter100Ms() {
        assertNull(nextInterval(100, 4096, fftSize = 4096))
        // 100 ms at 48 kHz = 4800 samples, even without an FFT cap.
        assertNull(nextInterval(100, 4800, fftSize = 8192))
        assertNull(nextInterval(25, 1200, sampleRate = 0))
        assertNull(nextSupportedFftIntervalMs(evidence(sampleRate = null)))
        assertNull(nextSupportedFftIntervalMs(evidence(fftSize = null)))
        assertNull(nextSupportedFftIntervalMs(evidence(intervalMs = null)))
        assertNull(nextSupportedFftIntervalMs(evidence(hopSamples = null)))
    }

    // ---- warning hysteresis ----------------------------------------------

    @Test
    fun warningGateNeedsTwoAffectedWindowsAndTwoClearWindows() {
        val gate = PerformanceWarningGate()
        val affected = decision(DecisionBranch.WORKER_OVERRUNS)
        val stable = decision(
            DecisionBranch.STABLE,
            RecommendedAction.KEEP_SETTINGS,
            ActionHint.OPTIONAL_SHORTER_INTERVAL,
        )
        assertFalse(gate.onDecision(affected))
        assertFalse(gate.warningVisible)
        assertTrue(gate.lastAffectedDecision != null)

        assertTrue(gate.onDecision(affected))
        assertTrue(gate.warningVisible)

        // One clear window is not enough to recover.
        assertTrue(gate.onDecision(stable))
        assertTrue(gate.warningVisible)
        assertTrue(gate.lastAffectedDecision != null)

        assertFalse(gate.onDecision(stable))
        assertFalse(gate.warningVisible)
        assertNull(gate.lastAffectedDecision)
    }

    @Test
    fun warningGateIgnoresIncompleteWindowsAndResetsOnClearSequence() {
        val gate = PerformanceWarningGate()
        val affected = decision(
            DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
            RecommendedAction.REPEAT,
            ActionHint.DISABLE_VISUAL_LAYER,
        )
        val incomplete = decision(
            DecisionBranch.INCOMPLETE,
            RecommendedAction.REPEAT,
            ActionHint.INCOMPLETE,
        )
        val stable = decision(
            DecisionBranch.STABLE,
            RecommendedAction.KEEP_SETTINGS,
            ActionHint.OPTIONAL_SHORTER_INTERVAL,
        )

        assertFalse(gate.onDecision(affected))
        assertFalse(gate.onDecision(incomplete))
        // Incomplete does not break the run of affected windows.
        assertTrue(gate.onDecision(affected))

        gate.reset()
        assertFalse(gate.warningVisible)
        assertNull(gate.lastAffectedDecision)

        // A clear window between affected windows resets the consecutive count.
        assertFalse(gate.onDecision(affected))
        assertFalse(gate.onDecision(stable))
        assertFalse(gate.onDecision(affected))
        assertFalse(gate.warningVisible)
        assertTrue(gate.onDecision(affected))
        assertTrue(gate.warningVisible)
    }

    @Test
    fun warningGateKeepsLatestAffectedActionWhileWarningRemainsVisible() {
        val gate = PerformanceWarningGate()
        val first = decision(
            DecisionBranch.WORKER_OVERRUNS,
            RecommendedAction.REVIEW_SETTING,
            ActionHint.FFT_NEXT_INTERVAL,
        )
        val second = decision(
            DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
            RecommendedAction.REPEAT,
            ActionHint.DISABLE_VISUAL_LAYER,
        )
        val stable = decision(
            DecisionBranch.STABLE,
            RecommendedAction.KEEP_SETTINGS,
            ActionHint.OPTIONAL_SHORTER_INTERVAL,
        )
        gate.onDecision(first)
        gate.onDecision(first)
        // One clear window keeps the warning and its last action.
        gate.onDecision(stable)
        assertTrue(gate.warningVisible)
        assertEquals(DecisionBranch.WORKER_OVERRUNS, gate.lastAffectedDecision?.branch)

        // A new affected window replaces the action being shown.
        assertTrue(gate.onDecision(second))
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, gate.lastAffectedDecision?.branch)
        assertTrue(gate.warningVisible)

        // Incomplete leaves the shown action untouched.
        gate.onDecision(
            decision(DecisionBranch.INCOMPLETE, RecommendedAction.REPEAT, ActionHint.INCOMPLETE),
        )
        assertEquals(
            DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
            gate.lastAffectedDecision?.branch,
        )

        // Two clear windows hide it and drop the stale action.
        gate.onDecision(stable)
        gate.onDecision(stable)
        assertFalse(gate.warningVisible)
        assertNull(gate.lastAffectedDecision)
    }

    @Test
    fun warningGateSupportsOneWindowTrialThresholds() {
        val gate = PerformanceWarningGate(
            affectedWindowsToWarn = 1,
            clearWindowsToRecover = 1,
        )
        assertTrue(gate.onDecision(decision(DecisionBranch.WORKER_OVERRUNS)))
        assertTrue(gate.warningVisible)
        assertFalse(
            gate.onDecision(
                decision(
                    DecisionBranch.STABLE,
                    RecommendedAction.KEEP_SETTINGS,
                    ActionHint.OPTIONAL_SHORTER_INTERVAL,
                ),
            ),
        )
        assertFalse(gate.warningVisible)
    }

    // ---- draw window tracking --------------------------------------------

    @Test
    fun drawTrackerCountsDistinctSequencesAndWindowEdgeGaps() {
        val tracker = PerformanceWindowTracker { 0L }
        tracker.onDraw(1, 100_000_000L)
        tracker.onDraw(2, 400_000_000L)
        // Repeated redraw of sequence 2 is not another distinct draw.
        tracker.onDraw(2, 450_000_000L)
        tracker.onDraw(3, 700_000_000L)
        val window = tracker.finishWindow(1_000_000_000L, 1_000_000_000L)
        assertEquals(3, window.distinctDraws)
        // Gaps: 100 ms start, 300 ms and 300 ms between, 300 ms end.
        assertEquals(300_000_000L, window.longestGapNs)

        // A window with no new distinct draws reports the full window gap.
        val empty = tracker.finishWindow(1_000_000_000L, 2_000_000_000L)
        assertEquals(0, empty.distinctDraws)
        assertEquals(1_000_000_000L, empty.longestGapNs)
    }

    @Test
    fun drawTrackerKeepsLastSequenceAcrossWindowBoundary() {
        val tracker = PerformanceWindowTracker { 0L }
        tracker.onDraw(10, 900_000_000L)
        tracker.finishWindow(1_000_000_000L, 1_000_000_000L)

        // Redraw of the previous window's final frame is not a new draw.
        tracker.onDraw(10, 1_100_000_000L)
        tracker.onDraw(11, 1_300_000_000L)
        val window = tracker.finishWindow(1_000_000_000L, 2_000_000_000L)
        assertEquals(1, window.distinctDraws)
        // Start gap 300 ms, end gap 700 ms -> 700 ms.
        assertEquals(700_000_000L, window.longestGapNs)
    }

    @Test
    fun drawTrackerWithNoDrawsReportsFullWindowGap() {
        val tracker = PerformanceWindowTracker { 5_000_000_000L }
        val window = tracker.finishWindow(1_000_000_000L, 5_000_000_000L)
        assertEquals(0, window.distinctDraws)
        assertEquals(1_000_000_000L, window.longestGapNs)

        val zeroWindow = tracker.finishWindow(0L, 5_000_000_000L)
        assertEquals(DrawWindow(0, 0L), zeroWindow)
    }

    @Test
    fun drawTrackerIgnoresZeroAndRepeatedSequences() {
        val tracker = PerformanceWindowTracker { 0L }
        tracker.onDraw(0L, 100_000_000L)
        tracker.onDraw(-1L, 100_000_000L)
        tracker.onDraw(7L, 200_000_000L)
        tracker.onDraw(7L, 300_000_000L)
        val window = tracker.finishWindow(1_000_000_000L, 1_000_000_000L)
        assertEquals(1, window.distinctDraws)
        // Start 200 ms, end 800 ms.
        assertEquals(800_000_000L, window.longestGapNs)
    }

    @Test
    fun drawTrackerResetsForNewSession() {
        val tracker = PerformanceWindowTracker { 0L }
        tracker.onDraw(7L, 200_000_000L)
        tracker.reset()
        // The same sequence can be a new distinct draw in a new session.
        tracker.onDraw(7L, 400_000_000L)
        val window = tracker.finishWindow(1_000_000_000L, 1_000_000_000L)
        assertEquals(1, window.distinctDraws)
        // Start 400 ms, end 600 ms.
        assertEquals(600_000_000L, window.longestGapNs)
    }

    @Test
    fun drawTrackerUsesItsClockByDefault() {
        var now = 100_000_000L
        val tracker = PerformanceWindowTracker { now }
        tracker.onDraw(1L)
        now = 300_000_000L
        tracker.onDraw(2L)
        now = 1_000_000_000L
        val window = tracker.finishWindow(1_000_000_000L)
        assertEquals(2, window.distinctDraws)
        // Start 100 ms, between 200 ms, end 700 ms.
        assertEquals(700_000_000L, window.longestGapNs)
    }

    // ---- delivery vs draw rate and trigger reasons ------------------------

    @Test
    fun drawCapOfThirtyFpsOnSixtyHzPanelIsStableAndNeverWarns() {
        val window = evidence(
            deliveries = 40,
            distinctDraws = 30,
            displayHz = 60f,
            appDrawCapHz = 30f,
        )
        val decision = decidePerformanceAction(window)
        assertEquals(DecisionBranch.STABLE, decision.branch)
        assertFalse(decision.affected)
        assertNull(performanceReason(decision, window))
        val gate = PerformanceWarningGate()
        repeat(10) { assertFalse(gate.onDecision(decision)) }
        assertFalse(gate.warningVisible)
    }

    @Test
    fun deliveredFortyDrawnThirtyWithoutCapWarnsAboutDelivery() {
        // 15 ms hop -> 60 updates/s; the panel is 60 Hz, nothing capped.
        val window = evidence(
            effectiveHopNs = 16_666_667L,
            hops = 60,
            spectraProduced = 60,
            deliveries = 40,
            distinctDraws = 30,
            longestDeliveryGapNs = 50_000_000L,
            longestDrawGapNs = 33_333_333L,
            intervalMs = 15,
        )
        val decision = decidePerformanceAction(window)
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, decision.branch)
        val detail = performanceReason(decision, window)!!
        assertEquals(PerformanceReason.DELIVERY_BELOW_TARGET, detail.reason)
        assertEquals(3, detail.args.size)
        assertEquals(40.0, detail.args[0] as Double, 1e-6)
        assertEquals(60.0, detail.args[1] as Double, 1e-3)
        assertEquals(30.0, detail.args[2] as Double, 1e-6)
        val gate = PerformanceWarningGate()
        assertFalse(gate.onDecision(decision))
        assertTrue(gate.onDecision(decision))
        assertTrue(gate.warningVisible)
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, gate.lastAffectedDecision?.branch)
        // With a 30 fps cap the same retrieval is the expected cadence.
        val capped = window.copy(appDrawCapHz = 30f)
        assertEquals(DecisionBranch.STABLE, decidePerformanceAction(capped).branch)
    }

    @Test
    fun deliveryShortfallExplainsActualAndTarget() {
        val window = evidence(deliveries = 20, distinctDraws = 10)
        val decision = decidePerformanceAction(window)
        assertEquals(DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET, decision.branch)
        assertEquals(RecommendedAction.REPEAT, decision.action)
        val detail = performanceReason(decision, window)!!
        assertEquals(PerformanceReason.DELIVERY_BELOW_TARGET, detail.reason)
        assertEquals(listOf(20.0, 40.0, 10.0), detail.args)
    }

    @Test
    fun drawnRateBelowTargetWithEnoughDeliveryExplainsDrawShortfall() {
        val window = evidence(deliveries = 40, distinctDraws = 30)
        val decision = decidePerformanceAction(window)
        assertEquals(DecisionBranch.IRREGULAR_VISIBLE_UPDATES, decision.branch)
        assertEquals(ActionHint.DISABLE_VISUAL_LAYER, decision.hint)
        val detail = performanceReason(decision, window)!!
        assertEquals(PerformanceReason.DRAWS_BELOW_TARGET, detail.reason)
        assertEquals(listOf(30.0, 40.0, 80.0, 40.0, 25.0, 150.0), detail.args)
    }

    @Test
    fun workerOverrunReasonNamesMeasuredAndTargetValues() {
        val window = evidence(
            overrunCount = 4,
            maxConsecutiveOverruns = 1,
            processP95Ns = 30_000_000L,
            workerOccupancy = 0.7,
        )
        val decision = decidePerformanceAction(window)
        assertEquals(DecisionBranch.WORKER_OVERRUNS, decision.branch)
        assertEquals(RecommendedAction.REVIEW_SETTING, decision.action)
        assertEquals(ActionHint.FFT_NEXT_INTERVAL, decision.hint)
        val detail = performanceReason(decision, window)!!
        assertEquals(PerformanceReason.WORKER_OVERRUNS, detail.reason)
        assertEquals(listOf(4, 40, 10.0, 5.0, 1, 3, 30.0, 25.0, 70.0), detail.args)
    }

    @Test
    fun slowWritesWithHopTimeoutsExplainWriteTimes() {
        val window = evidence(
            overrunCount = 4,
            maxConsecutiveOverruns = 0,
            writeP95Ns = 10_000_000L,
            writeMaxNs = 10_000_000L,
            workerOccupancy = 0.6,
        )
        val decision = decidePerformanceAction(window)
        assertEquals(DecisionBranch.SLOW_WRITES_WITH_OVERRUNS, decision.branch)
        assertEquals(ActionHint.SLOW_WRITES, decision.hint)
        val detail = performanceReason(decision, window)!!
        assertEquals(PerformanceReason.SLOW_WRITES, detail.reason)
        assertEquals(listOf(4, 40, 10.0, 5.0, 10.0, 6.25, 10.0, 25.0, 60.0), detail.args)
    }

    @Test
    fun lowProductionExplainsSpectralRate() {
        val window = evidence(spectraProduced = 10, deliveries = 10, distinctDraws = 10)
        val decision = decidePerformanceAction(window)
        assertEquals(DecisionBranch.LOW_PRODUCTION, decision.branch)
        assertEquals(ActionHint.INPUT_OR_SCHEDULING, decision.hint)
        val detail = performanceReason(decision, window)!!
        assertEquals(PerformanceReason.LOW_PRODUCTION, detail.reason)
        assertEquals(listOf(10.0, 40.0, 80.0), detail.args)
    }

    @Test
    fun workerPressureMatchesSharedThresholds() {
        assertFalse(isWorkerPressure(overrunCount = 1, hops = 40, maxConsecutiveOverruns = 2))
        assertTrue(isWorkerPressure(overrunCount = 2, hops = 40, maxConsecutiveOverruns = 0))
        assertTrue(isWorkerPressure(overrunCount = 0, hops = 40, maxConsecutiveOverruns = 3))
        assertFalse(isWorkerPressure(overrunCount = 0, hops = 0, maxConsecutiveOverruns = 3))
    }

    @Test
    fun stableAndIncompleteDecisionsHaveNoTrigger() {
        assertNull(
            performanceReason(
                decision(
                    DecisionBranch.STABLE,
                    RecommendedAction.KEEP_SETTINGS,
                    ActionHint.OPTIONAL_SHORTER_INTERVAL,
                ),
                evidence(),
            ),
        )
        assertNull(
            performanceReason(
                decision(DecisionBranch.INCOMPLETE, RecommendedAction.REPEAT, ActionHint.INCOMPLETE),
                evidence(),
            ),
        )
        val affected = decidePerformanceAction(evidence(deliveries = 20, distinctDraws = 10))
        assertNull(
            performanceReason(affected, evidence(windowNs = 0L, deliveries = 20, distinctDraws = 10)),
        )
        assertNull(
            performanceReason(affected, evidence(hops = 0, deliveries = 20, distinctDraws = 10)),
        )
    }
}
