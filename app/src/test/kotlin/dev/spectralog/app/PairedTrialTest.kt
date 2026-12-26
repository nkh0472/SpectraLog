package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairedTrialTest {
    private fun defaultConfig(
        intervalMs: Int = 25,
        fftSize: Int = 4096,
        showScope: Boolean = false,
        maxHold: Boolean = false,
        showLoudness: Boolean = false,
        showHarmonics: Boolean = false,
        showPeaks: Boolean = false,
    ): AnalysisConfig = AnalysisConfig(
        intervalMs = intervalMs,
        fftSize = fftSize,
        showScope = showScope,
        maxHold = maxHold,
        showLoudness = showLoudness,
        showHarmonics = showHarmonics,
        showPeaks = showPeaks,
    )

    private fun snapshot(
        analysis: AnalysisConfig = defaultConfig(),
        displayId: Int = 1,
        refreshHz: Float = 60f,
        windowNs: Long = 15_000_000_000L,
        recording: Boolean = false,
        spectrumVisible: Boolean = true,
        hops: Int = 600,
        produced: Int = 600,
        deliveries: Int = 600,
        draws: Int = 600,
        deliveryGapNs: Long = 25_000_000L,
        drawGapNs: Long = 25_000_000L,
        processP95Ns: Long = 1_000_000L,
        overrunCount: Int = 0,
        maxConsecutiveOverruns: Int = 0,
    ): TrialSnapshot {
        val hop = (analysis.sampleRate.toLong() * analysis.intervalMs / 1000L)
            .toInt()
            .coerceIn(64, analysis.fftSize)
        val settings = LiveCheckSettings(
            sampleRate = analysis.sampleRate,
            fftSize = analysis.fftSize,
            intervalMs = analysis.intervalMs,
            hopSamples = hop,
            analysisMode = analysis.analysisMode,
            useTestSignal = analysis.useTestSignal,
            recording = recording,
            spectrumVisible = spectrumVisible,
            source = analysis.source,
        )
        val result = LiveCheckResult(
            settings = settings,
            effectiveIntervalNs = settings.effectiveIntervalNs,
            windowNs = windowNs,
            hopsCompleted = hops,
            spectraProduced = produced,
            deliveries = deliveries,
            distinctDraws = draws,
            longestDeliveryGapNs = deliveryGapNs,
            longestDrawGapNs = drawGapNs,
            processP95Ns = processP95Ns,
            acquisitionP95Ns = 1_000_000L,
            writeP95Ns = null,
            writeMaxNs = null,
            overrunCount = overrunCount,
            maxConsecutiveOverruns = maxConsecutiveOverruns,
            samplesRecorded = 0,
            samplesTruncated = false,
        )
        return TrialSnapshot(result, analysis, displayId, refreshHz)
    }

    private fun compared(
        tracker: PairedTrialTracker,
        before: TrialSnapshot,
        after: TrialSnapshot,
    ): PairedTrialOutcome.Compared {
        assertTrue(tracker.record(before) is PairedTrialOutcome.Independent)
        val outcome = tracker.record(after)
        assertTrue("expected a comparison, was $outcome", outcome is PairedTrialOutcome.Compared)
        return outcome as PairedTrialOutcome.Compared
    }

    @Test
    fun firstCompletedCheckHasNoPreviousToCompareAgainst() {
        val outcome = PairedTrialTracker().record(snapshot())
        assertTrue(outcome is PairedTrialOutcome.Independent)
        assertEquals(
            TrialNotCompared.NO_PREVIOUS,
            (outcome as PairedTrialOutcome.Independent).reason,
        )
    }

    @Test
    fun oneIntervalChangeComparesRatesGapsOverrunsAndCadence() {
        val before = snapshot(
            analysis = defaultConfig(intervalMs = 25),
            draws = 600,
            deliveryGapNs = 30_000_000L,
            drawGapNs = 50_000_000L,
            overrunCount = 0,
        )
        val after = snapshot(
            analysis = defaultConfig(intervalMs = 50),
            hops = 300,
            produced = 300,
            deliveries = 300,
            draws = 300,
            deliveryGapNs = 80_000_000L,
            drawGapNs = 120_000_000L,
            overrunCount = 15,
        )
        val outcome = compared(PairedTrialTracker(), before, after)
        assertEquals(TrialChange.IntervalMs(25, 50), outcome.change)
        assertTrue(outcome.cadenceChanged)
        assertFalse(outcome.resolutionChanged)
        assertEquals(40.0, outcome.before.result.drawnPerSecond, 1e-9)
        assertEquals(20.0, outcome.after.result.drawnPerSecond, 1e-9)
        assertEquals(50_000_000L, outcome.before.result.longestDrawGapNs)
        assertEquals(120_000_000L, outcome.after.result.longestDrawGapNs)
        assertEquals(30_000_000L, outcome.before.result.longestDeliveryGapNs)
        assertEquals(80_000_000L, outcome.after.result.longestDeliveryGapNs)
        assertEquals(0, outcome.before.result.overrunCount)
        assertEquals(15, outcome.after.result.overrunCount)
        assertEquals(0.0, outcome.before.result.overrunFraction, 1e-9)
        assertEquals(0.05, outcome.after.result.overrunFraction, 1e-9)
    }

    @Test
    fun onlyThePreviousResultIsRetained() {
        val tracker = PairedTrialTracker()
        tracker.record(snapshot(analysis = defaultConfig(intervalMs = 25)))
        tracker.record(snapshot(analysis = defaultConfig(intervalMs = 50)))
        val outcome = tracker.record(snapshot(analysis = defaultConfig(intervalMs = 30)))
        outcome as PairedTrialOutcome.Compared
        assertEquals(50, outcome.before.config.intervalMs)
        assertEquals(30, outcome.after.config.intervalMs)
    }

    @Test
    fun fftSizeChangeComparesAndReportsChangedResolution() {
        val before = snapshot(analysis = defaultConfig(intervalMs = 25, fftSize = 4096))
        val after = snapshot(analysis = defaultConfig(intervalMs = 25, fftSize = 2048))
        val outcome = compared(PairedTrialTracker(), before, after)
        assertEquals(TrialChange.FftSize(4096, 2048), outcome.change)
        assertTrue(outcome.resolutionChanged)
        assertFalse(outcome.cadenceChanged)
    }

    @Test
    fun fftSizeChangeCanAlsoChangeCadenceWhenTheHopWasCapped() {
        // 100 ms at 48 kHz is 4800 samples; the 4096 FFT caps the hop at 4096.
        val before = snapshot(analysis = defaultConfig(intervalMs = 100, fftSize = 4096))
        val after = snapshot(analysis = defaultConfig(intervalMs = 100, fftSize = 8192))
        val outcome = compared(PairedTrialTracker(), before, after)
        assertEquals(TrialChange.FftSize(4096, 8192), outcome.change)
        assertTrue(outcome.resolutionChanged)
        assertTrue(outcome.cadenceChanged)
        assertEquals(4096, outcome.before.result.settings.hopSamples)
        assertEquals(4800, outcome.after.result.settings.hopSamples)
    }

    @Test
    fun layerChangeComparesAndOnlyEnabledLayersRemainSuggestible() {
        val before = snapshot(analysis = defaultConfig(maxHold = true, showPeaks = true))
        val after = snapshot(analysis = defaultConfig(maxHold = false, showPeaks = true))
        val outcome = compared(PairedTrialTracker(), before, after)
        assertEquals(TrialChange.Layer(VisualLayer.MAX_HOLD, true, false), outcome.change)
        assertFalse(outcome.resolutionChanged)
        assertFalse(outcome.cadenceChanged)
        assertEquals(listOf(VisualLayer.PEAKS), visualLayersOf(after.config))
    }

    @Test
    fun visualLayersKeepTheExistingSuggestionOrder() {
        val layers = visualLayersOf(
            defaultConfig(
                showPeaks = true,
                showHarmonics = true,
                maxHold = true,
                showLoudness = true,
                showScope = true,
            ),
        )
        assertEquals(
            listOf(
                VisualLayer.SCOPE,
                VisualLayer.MAX_HOLD,
                VisualLayer.LOUDNESS,
                VisualLayer.HARMONICS,
                VisualLayer.PEAKS,
            ),
            layers,
        )
    }

    @Test
    fun noOptionChangeIsIndependent() {
        val tracker = PairedTrialTracker()
        tracker.record(snapshot())
        val outcome = tracker.record(snapshot()) as PairedTrialOutcome.Independent
        assertEquals(TrialNotCompared.NO_OPTION_CHANGED, outcome.reason)
    }

    @Test
    fun multipleOptionChangesAreIndependent() {
        val tracker = PairedTrialTracker()
        tracker.record(snapshot(analysis = defaultConfig(intervalMs = 25, fftSize = 4096)))
        val outcome = tracker.record(
            snapshot(analysis = defaultConfig(intervalMs = 50, fftSize = 2048)),
        ) as PairedTrialOutcome.Independent
        assertEquals(TrialNotCompared.MULTIPLE_OPTIONS_CHANGED, outcome.reason)
    }

    @Test
    fun everyNonOptionConditionMustMatch() {
        val base = snapshot()
        val variants = listOf(
            "duration" to snapshot(windowNs = 10_000_000_000L),
            "recording" to snapshot(recording = true),
            "spectrum visible" to snapshot(spectrumVisible = false),
            "display" to snapshot(displayId = 2),
            "refresh rate" to snapshot(refreshHz = 90f),
            "known refresh rate" to snapshot(refreshHz = 0f),
            "source" to snapshot(analysis = defaultConfig().copy(source = 7)),
            "test signal" to snapshot(analysis = defaultConfig().copy(useTestSignal = true)),
            "record only" to snapshot(analysis = defaultConfig().copy(recordOnly = true)),
            "waterfall" to snapshot(analysis = defaultConfig().copy(waterfallFraction = 0.50f)),
            "tuner" to snapshot(analysis = defaultConfig().copy(tunerMode = true)),
            "display scale" to snapshot(analysis = defaultConfig().copy(logScale = false)),
            "waterfall guides" to snapshot(
                analysis = defaultConfig().copy(showWaterfallGuides = true),
            ),
        )
        for ((name, variant) in variants) {
            val tracker = PairedTrialTracker()
            tracker.record(base)
            val outcome = tracker.record(variant) as PairedTrialOutcome.Independent
            assertEquals(name, TrialNotCompared.CONDITIONS_CHANGED, outcome.reason)
        }
    }

    @Test
    fun refreshRateComparisonUsesTheSameSmallTolerance() {
        val nearTracker = PairedTrialTracker()
        nearTracker.record(snapshot(refreshHz = 60f))
        val near = nearTracker.record(
            snapshot(analysis = defaultConfig(intervalMs = 50), refreshHz = 60.02f),
        )
        assertTrue(near is PairedTrialOutcome.Compared)

        val farTracker = PairedTrialTracker()
        farTracker.record(snapshot(refreshHz = 60f))
        val far = farTracker.record(
            snapshot(analysis = defaultConfig(intervalMs = 50), refreshHz = 60.2f),
        ) as PairedTrialOutcome.Independent
        assertEquals(TrialNotCompared.CONDITIONS_CHANGED, far.reason)
    }

    @Test
    fun unknownRefreshRatesMatchOnlyEachOther() {
        val unknownTracker = PairedTrialTracker()
        unknownTracker.record(snapshot(refreshHz = 0f))
        val stillUnknown = unknownTracker.record(
            snapshot(analysis = defaultConfig(intervalMs = 50), refreshHz = 0f),
        )
        assertTrue(stillUnknown is PairedTrialOutcome.Compared)

        val knownTracker = PairedTrialTracker()
        knownTracker.record(snapshot(refreshHz = 0f))
        val nowKnown = knownTracker.record(
            snapshot(analysis = defaultConfig(intervalMs = 50), refreshHz = 60f),
        ) as PairedTrialOutcome.Independent
        assertEquals(TrialNotCompared.CONDITIONS_CHANGED, nowKnown.reason)
    }

    @Test
    fun interruptedRunBreaksTheChainOnce() {
        val tracker = PairedTrialTracker()
        tracker.record(snapshot(analysis = defaultConfig(intervalMs = 25)))
        tracker.onInterrupted()
        val first = tracker.record(snapshot(analysis = defaultConfig(intervalMs = 50)))
            as PairedTrialOutcome.Independent
        assertEquals(TrialNotCompared.PREVIOUS_INTERRUPTED, first.reason)
        val second = tracker.record(snapshot(analysis = defaultConfig(intervalMs = 30)))
        assertTrue(second is PairedTrialOutcome.Compared)
    }

    @Test
    fun interruptionBeforeAnyResultAlsoReportsTheBreak() {
        val tracker = PairedTrialTracker()
        tracker.onInterrupted()
        val outcome = tracker.record(snapshot()) as PairedTrialOutcome.Independent
        assertEquals(TrialNotCompared.PREVIOUS_INTERRUPTED, outcome.reason)
    }

    @Test
    fun interruptionAfterIndependentResultAlsoBreaksTheNextComparison() {
        val tracker = PairedTrialTracker()
        tracker.record(snapshot(analysis = defaultConfig(intervalMs = 25)))
        tracker.record(snapshot(analysis = defaultConfig(intervalMs = 50, fftSize = 2048)))
        tracker.onInterrupted()
        val outcome = tracker.record(snapshot(analysis = defaultConfig(intervalMs = 30)))
            as PairedTrialOutcome.Independent
        assertEquals(TrialNotCompared.PREVIOUS_INTERRUPTED, outcome.reason)
    }

    @Test
    fun restoreChangesOnlyTheOnePreviousValue() {
        val base = defaultConfig(
            intervalMs = 25,
            fftSize = 4096,
            showScope = false,
            maxHold = true,
            showLoudness = true,
        )
        assertEquals(
            base,
            TrialChange.IntervalMs(25, 50).restore(base.copy(intervalMs = 50)),
        )
        assertEquals(
            base,
            TrialChange.FftSize(4096, 2048).restore(base.copy(fftSize = 2048)),
        )
        assertEquals(
            base,
            TrialChange.Layer(VisualLayer.SCOPE, false, true).restore(base.copy(showScope = true)),
        )
        assertEquals(
            base,
            TrialChange.Layer(VisualLayer.MAX_HOLD, true, false)
                .restore(base.copy(maxHold = false)),
        )
        assertEquals(
            base,
            TrialChange.Layer(VisualLayer.LOUDNESS, true, false)
                .restore(base.copy(showLoudness = false)),
        )
        val harmonicsBase = base.copy(showHarmonics = false)
        assertEquals(
            harmonicsBase,
            TrialChange.Layer(VisualLayer.HARMONICS, false, true)
                .restore(harmonicsBase.copy(showHarmonics = true)),
        )
        val peaksBase = base.copy(showPeaks = false)
        assertEquals(
            peaksBase,
            TrialChange.Layer(VisualLayer.PEAKS, false, true)
                .restore(peaksBase.copy(showPeaks = true)),
        )
    }

    @Test
    fun restoreUsesTheRecordedValueEvenIfTheCurrentSettingChangedAgain() {
        val current = defaultConfig(intervalMs = 40)
        assertEquals(25, TrialChange.IntervalMs(25, 50).restore(current).intervalMs)
    }

    @Test
    fun zeroDrawsWhileVisibleAreReportedThroughTheExistingDecision() {
        val outcome = compared(
            PairedTrialTracker(),
            snapshot(analysis = defaultConfig(showScope = true)),
            snapshot(
                analysis = defaultConfig(intervalMs = 10, showScope = true),
                hops = 1500,
                produced = 1500,
                deliveries = 1500,
                draws = 0,
                drawGapNs = 15_000_000_000L,
            ),
        )
        assertEquals(0.0, outcome.after.result.drawnPerSecond, 1e-9)
        assertEquals(
            DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
            outcome.after.decision.branch,
        )
        assertEquals(RecommendedAction.REPEAT, outcome.after.decision.action)
        assertEquals(ActionHint.DISABLE_VISUAL_LAYER, outcome.after.decision.hint)
        assertEquals(VisualLayer.SCOPE, outcome.after.decision.suggestedLayer)
        assertEquals(DecisionBranch.STABLE, outcome.before.decision.branch)
    }

    @Test
    fun oneLongStallShowsUpInTheComparedGapsAndDecision() {
        val outcome = compared(
            PairedTrialTracker(),
            snapshot(analysis = defaultConfig(maxHold = true, showPeaks = true)),
            snapshot(
                analysis = defaultConfig(maxHold = true, showPeaks = false),
                drawGapNs = 200_000_000L,
            ),
        )
        assertEquals(25_000_000L, outcome.before.result.longestDrawGapNs)
        assertEquals(200_000_000L, outcome.after.result.longestDrawGapNs)
        assertEquals(25_000_000L, outcome.after.result.longestDeliveryGapNs)
        assertFalse(outcome.cadenceChanged)
        assertFalse(outcome.resolutionChanged)
        assertEquals(
            DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
            outcome.after.decision.branch,
        )
        assertEquals(VisualLayer.MAX_HOLD, outcome.after.decision.suggestedLayer)
        assertEquals(DecisionBranch.STABLE, outcome.before.decision.branch)
    }

    @Test
    fun pairedResultReusesTheExistingDecisionFunction() {
        val before = snapshot(
            analysis = defaultConfig(intervalMs = 10, showScope = true),
            hops = 1500,
            produced = 1500,
            deliveries = 1500,
            draws = 600,
            processP95Ns = 1_000_000L,
        )
        // B4 regression case: 6% worker load, 40 produced/s, 15 drawn/s.
        val after = snapshot(
            analysis = defaultConfig(intervalMs = 25, showScope = true),
            hops = 600,
            produced = 600,
            deliveries = 600,
            draws = 225,
            deliveryGapNs = 180_000_000L,
            drawGapNs = 180_000_000L,
            processP95Ns = 1_500_000L,
        )
        val outcome = compared(PairedTrialTracker(), before, after)
        assertEquals(
            0.06,
            outcome.after.result.processP95Ns.toDouble() /
                outcome.after.result.effectiveIntervalNs.toDouble(),
            1e-9,
        )
        assertEquals(
            DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
            outcome.after.decision.branch,
        )
        assertEquals(RecommendedAction.REPEAT, outcome.after.decision.action)
        assertEquals(ActionHint.DISABLE_VISUAL_LAYER, outcome.after.decision.hint)
        assertEquals(VisualLayer.SCOPE, outcome.after.decision.suggestedLayer)
        assertTrue(outcome.after.decision.affected)
        assertEquals(40.0, outcome.after.decision.visibleTargetPerSecond!!, 1e-9)
        assertEquals(
            decidePerformanceAction(
                after.result.toActionEvidence(
                    displayHz = 60f,
                    appDrawCapHz = null,
                    activeLayers = visualLayersOf(after.config),
                ),
            ),
            outcome.after.decision,
        )
    }
}
