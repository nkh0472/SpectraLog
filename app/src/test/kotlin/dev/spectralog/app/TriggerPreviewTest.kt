package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerPreviewTest {
    @Test
    fun quietTrialReportsNoCrossingAndNoHypotheticalSegments() {
        val preview = started(settings(), durationSeconds = 1)
        repeat(10) { preview.onHop(fill(100, 1)) }

        assertEquals(TriggerPreview.Phase.DONE, preview.phase)
        val result = preview.completedResult()
        assertEquals(10, result.hopsObserved)
        assertEquals(10, result.maxHops)
        assertEquals(0, result.crossedHops)
        assertEquals(10, result.belowThresholdHops)
        assertEquals(0.0, result.fractionAtOrAbove, 0.0)
        assertFalse(result.thresholdCrossed)
        assertFalse(result.overlapNote)
        assertEquals(0, result.hypotheticalSegments)
        assertEquals(0L, result.hypotheticalSamples)
        assertFalse(result.hypotheticalSegmentOpenAtEnd)
        assertEquals(0.0, result.hypotheticalAudioSeconds, 0.0)

        val level = TriggerMath.rmsDbfs(fill(100, 1))
        assertEquals(level, result.backgroundMinDbfs!!, 0.0001f)
        assertEquals(level, result.backgroundMaxDbfs!!, 0.0001f)
        assertEquals(level, result.overallMinDbfs!!, 0.0001f)
        assertEquals(level, result.overallMaxDbfs!!, 0.0001f)
    }

    @Test
    fun isolatedPulseOpensOneHypotheticalSegmentWithPreAndPostRoll() {
        val preview = started(
            settings(thresholdDbfs = -20f, preRollSeconds = 1, postRollSeconds = 1),
            durationSeconds = 4,
        )
        repeat(20) { preview.onHop(fill(100, 1)) }
        preview.onHop(fill(100, 32767))
        repeat(19) { preview.onHop(fill(100, 1)) }

        assertEquals(TriggerPreview.Phase.DONE, preview.phase)
        val result = preview.completedResult()
        assertEquals(40, result.hopsObserved)
        assertEquals(1, result.crossedHops)
        assertEquals(39, result.belowThresholdHops)
        assertEquals(1.0 / 40.0, result.fractionAtOrAbove, 1e-9)
        assertTrue(result.thresholdCrossed)
        assertTrue(result.overlapNote)
        assertEquals(1, result.hypotheticalSegments)
        // 20 pre-trigger hops are buffered, but pre-roll is 1 s (1000 samples):
        // 1000 pre-roll + 100 trigger + 1000 post-roll = 2100 samples.
        assertEquals(2_100L, result.hypotheticalSamples)
        assertEquals(2.1, result.hypotheticalAudioSeconds, 1e-9)
        assertFalse(result.hypotheticalSegmentOpenAtEnd)

        val quietLevel = TriggerMath.rmsDbfs(fill(100, 1))
        val loudLevel = TriggerMath.rmsDbfs(fill(100, 32767))
        assertEquals(quietLevel, result.backgroundMinDbfs!!, 0.0001f)
        assertEquals(quietLevel, result.backgroundMaxDbfs!!, 0.0001f)
        assertEquals(quietLevel, result.overallMinDbfs!!, 0.0001f)
        assertEquals(loudLevel, result.overallMaxDbfs!!, 0.0001f)
    }

    @Test
    fun sustainedToneCrossesEveryHopAndStaysOpen() {
        val preview = started(
            settings(thresholdDbfs = -20f, preRollSeconds = 1, postRollSeconds = 1),
            durationSeconds = 1,
        )
        repeat(10) { preview.onHop(fill(100, 32767)) }

        val result = preview.completedResult()
        assertEquals(10, result.hopsObserved)
        assertEquals(10, result.crossedHops)
        assertEquals(0, result.belowThresholdHops)
        assertEquals(1.0, result.fractionAtOrAbove, 0.0)
        assertTrue(result.thresholdCrossed)
        assertTrue(result.overlapNote)
        assertNull(result.backgroundMinDbfs)
        assertNull(result.backgroundMaxDbfs)
        val level = TriggerMath.rmsDbfs(fill(100, 32767))
        assertEquals(level, result.overallMinDbfs!!, 0.0001f)
        assertEquals(level, result.overallMaxDbfs!!, 0.0001f)
        assertEquals(1, result.hypotheticalSegments)
        assertEquals(1_000L, result.hypotheticalSamples)
        assertTrue(result.hypotheticalSegmentOpenAtEnd)
    }

    @Test
    fun straddlingSignalReportsFractionAndSeparateSegments() {
        val preview = started(
            settings(thresholdDbfs = -20f, preRollSeconds = 0, postRollSeconds = 0),
            durationSeconds = 1,
        )
        repeat(10) { index ->
            preview.onHop(fill(100, if (index % 2 == 0) 32767 else 1))
        }

        val result = preview.completedResult()
        assertEquals(10, result.hopsObserved)
        assertEquals(5, result.crossedHops)
        assertEquals(5, result.belowThresholdHops)
        assertEquals(0.5, result.fractionAtOrAbove, 0.0)
        assertTrue(result.thresholdCrossed)
        assertTrue(result.overlapNote)
        assertEquals(5, result.hypotheticalSegments)
        assertEquals(500L, result.hypotheticalSamples)
        assertFalse(result.hypotheticalSegmentOpenAtEnd)

        val quietLevel = TriggerMath.rmsDbfs(fill(100, 1))
        val loudLevel = TriggerMath.rmsDbfs(fill(100, 32767))
        assertEquals(quietLevel, result.backgroundMinDbfs!!, 0.0001f)
        assertEquals(quietLevel, result.backgroundMaxDbfs!!, 0.0001f)
        assertEquals(quietLevel, result.overallMinDbfs!!, 0.0001f)
        assertEquals(loudLevel, result.overallMaxDbfs!!, 0.0001f)
    }

    @Test
    fun previewMatchesGateDecisionsOnIdenticalPcmIncludingEmptyHops() {
        val threshold = -20f
        val settings = settings(thresholdDbfs = threshold, preRollSeconds = 1, postRollSeconds = 1)
        val hops = (0 until 40).map { index ->
            when {
                index % 7 == 0 -> fill(100, 32767)
                index % 5 == 0 -> ShortArray(100)
                else -> fill(100, 1)
            }
        }
        val preview = started(settings, durationSeconds = 4)
        hops.forEachIndexed { index, hop ->
            if (index % 10 == 0) preview.onHop(ShortArray(0))
            preview.onHop(hop)
        }

        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = threshold,
            preRollSeconds = 1,
            postRollSeconds = 1,
        )
        var expectedSegments = 0
        var expectedSamples = 0L
        var expectedCrossed = 0
        for (hop in hops) {
            if (TriggerMath.isTriggered(TriggerMath.rmsDbfs(hop), threshold)) expectedCrossed++
            when (val chunk = gate.process(hop)) {
                is TriggeredChunk.Begin -> {
                    expectedSegments++
                    expectedSamples += chunk.preRoll.size + chunk.current.size
                }
                is TriggeredChunk.Continue -> {
                    expectedSamples += chunk.samples.size
                }
                TriggeredChunk.Skip -> Unit
            }
        }

        val result = preview.completedResult()
        assertEquals(40, result.hopsObserved)
        assertEquals(expectedCrossed, result.crossedHops)
        assertEquals(expectedSegments, result.hypotheticalSegments)
        assertEquals(expectedSamples, result.hypotheticalSamples)
        assertEquals(gate.isActive, result.hypotheticalSegmentOpenAtEnd)
        assertEquals(40 - expectedCrossed, result.belowThresholdHops)
        assertEquals(expectedCrossed > 0, result.overlapNote)
    }

    @Test
    fun thresholdEqualityMatchesGateInclusiveComparison() {
        val hop = fill(100, 16384)
        val level = TriggerMath.rmsDbfs(hop)

        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = level,
            preRollSeconds = 0,
            postRollSeconds = 0,
        )
        assertTrue(gate.process(hop) is TriggeredChunk.Begin)

        val atThreshold = started(
            settings(thresholdDbfs = level, preRollSeconds = 0, postRollSeconds = 0),
            durationSeconds = 1,
        )
        atThreshold.onHop(hop)
        assertEquals(1, atThreshold.progress().crossedHops)

        val above = level + 0.001f
        val aboveGate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = above,
            preRollSeconds = 0,
            postRollSeconds = 0,
        )
        assertEquals(TriggeredChunk.Skip, aboveGate.process(hop))
        val belowThreshold = started(
            settings(thresholdDbfs = above, preRollSeconds = 0, postRollSeconds = 0),
            durationSeconds = 1,
        )
        belowThreshold.onHop(hop)
        assertEquals(0, belowThreshold.progress().crossedHops)
    }

    @Test
    fun postRollMergesIsolatedPulses() {
        val shortPost = started(
            settings(preRollSeconds = 0, postRollSeconds = 0),
            durationSeconds = 2,
        )
        feedPulses(shortPost, hopCount = 20, loudAt = setOf(4, 14))
        val separate = shortPost.completedResult()
        assertEquals(2, separate.hypotheticalSegments)
        assertEquals(200L, separate.hypotheticalSamples)
        assertFalse(separate.hypotheticalSegmentOpenAtEnd)

        val longPost = started(
            settings(preRollSeconds = 0, postRollSeconds = 1),
            durationSeconds = 2,
        )
        feedPulses(longPost, hopCount = 20, loudAt = setOf(4, 14))
        val merged = longPost.completedResult()
        assertEquals(1, merged.hypotheticalSegments)
        // Every hop from the first trigger through the end stays in the open
        // segment: 16 hops * 100 samples.
        assertEquals(1_600L, merged.hypotheticalSamples)
        assertTrue(merged.hypotheticalSegmentOpenAtEnd)
        assertEquals(2, merged.crossedHops)
    }

    @Test
    fun preRollChangesHypotheticalAudio() {
        val noPreRoll = started(
            settings(preRollSeconds = 0, postRollSeconds = 0),
            durationSeconds = 2,
        )
        feedPulses(noPreRoll, hopCount = 20, loudAt = setOf(4, 14))
        assertEquals(200L, noPreRoll.completedResult().hypotheticalSamples)

        val oneSecondPreRoll = started(
            settings(preRollSeconds = 1, postRollSeconds = 0),
            durationSeconds = 2,
        )
        feedPulses(oneSecondPreRoll, hopCount = 20, loudAt = setOf(4, 14))
        val prefixed = oneSecondPreRoll.completedResult()
        assertEquals(2, prefixed.hypotheticalSegments)
        // First pulse: 4 buffered hops + trigger hop. Second pulse: the
        // 1000-sample ring (10 hops) + trigger hop.
        assertEquals(500L + 1_100L, prefixed.hypotheticalSamples)
    }

    @Test
    fun sameAudioWithDifferentHopSizesReportsCorrectHopsAndFraction() {
        val audio = ShortArray(1_000) { index -> if (index < 400) 32767 else 1 }
        val cases = mapOf(
            100 to (10 to 4),
            50 to (20 to 8),
            200 to (5 to 2),
        )
        for ((hopSize, expected) in cases) {
            val preview = started(
                settings(hopSamples = hopSize),
                durationSeconds = 1,
            )
            for (offset in 0 until audio.size step hopSize) {
                preview.onHop(audio.copyOfRange(offset, offset + hopSize))
            }
            val result = preview.completedResult()
            assertEquals(expected.first, result.hopsObserved)
            assertEquals(expected.first, result.maxHops)
            assertEquals(expected.second, result.crossedHops)
            assertEquals(0.4, result.fractionAtOrAbove, 1e-9)
            assertEquals(hopSize.toDouble(), result.effectiveHopMs, 1e-9)
        }
    }

    @Test
    fun previewStopsAutomaticallyAtDurationAndIgnoresFurtherHops() {
        val preview = started(settings(), durationSeconds = 2)
        assertEquals(20, preview.maxHops)
        repeat(20) { preview.onHop(fill(100, 1)) }
        assertEquals(TriggerPreview.Phase.DONE, preview.phase)

        preview.onHop(fill(100, 32767))
        assertEquals(20, preview.progress().hopsObserved)
        assertEquals(0, preview.progress().crossedHops)
        val result = preview.completedResult()
        assertEquals(20, result.hopsObserved)
        assertEquals(0, result.crossedHops)
        assertEquals(20, result.maxHops)
    }

    @Test
    fun overlapNoteAppearsWhenThresholdIsReached() {
        val quiet = started(settings(), durationSeconds = 1)
        repeat(10) { quiet.onHop(fill(100, 1)) }
        assertFalse(quiet.completedResult().overlapNote)

        val mixed = started(settings(), durationSeconds = 1)
        repeat(10) { index ->
            mixed.onHop(fill(100, if (index == 0) 32767 else 1))
        }
        assertTrue(mixed.completedResult().overlapNote)

        val allAbove = started(settings(), durationSeconds = 1)
        repeat(10) { allAbove.onHop(fill(100, 32767)) }
        assertTrue(allAbove.completedResult().overlapNote)
    }

    @Test
    fun emptyHopsAreIgnoredDefensively() {
        val preview = started(settings(), durationSeconds = 1)
        repeat(5) { preview.onHop(ShortArray(0)) }
        assertEquals(0, preview.progress().hopsObserved)
        assertEquals(TriggerPreview.Phase.RUNNING, preview.phase)

        repeat(10) {
            preview.onHop(ShortArray(0))
            preview.onHop(fill(100, 1))
        }
        assertEquals(TriggerPreview.Phase.DONE, preview.phase)
        assertEquals(10, preview.completedResult().hopsObserved)
    }

    @Test
    fun invalidOrZeroDurationConfigNeverStarts() {
        val invalidSettings = listOf(
            settings(sampleRate = 0),
            settings(hopSamples = 0),
            settings(thresholdDbfs = Float.NaN),
            settings(thresholdDbfs = Float.POSITIVE_INFINITY),
            settings(preRollSeconds = -1),
            settings(postRollSeconds = -1),
        )
        for (invalid in invalidSettings) {
            val preview = TriggerPreview(invalid, durationSeconds = 1)
            assertFalse(preview.start())
            assertEquals(TriggerPreview.Phase.INVALID, preview.phase)
            assertEquals(0, preview.maxHops)
            assertEquals(
                TriggerPreviewOutcome.Invalidated(TriggerPreviewInvalidation.INVALID_CONFIG),
                preview.outcome(),
            )
            preview.onHop(fill(100, 32767))
            assertEquals(0, preview.progress().hopsObserved)
        }

        val zeroDuration = TriggerPreview(settings(), durationSeconds = 0)
        assertFalse(zeroDuration.start())
        assertEquals(TriggerPreview.Phase.INVALID, zeroDuration.phase)
        assertEquals(0, zeroDuration.maxHops)
        zeroDuration.onHop(fill(100, 32767))
        assertEquals(0, zeroDuration.progress().hopsObserved)

        val negativeDuration = TriggerPreview(settings(), durationSeconds = -5)
        assertFalse(negativeDuration.start())
        assertEquals(TriggerPreview.Phase.INVALID, negativeDuration.phase)
    }

    @Test
    fun settingsFromConfigMirrorsWorkerHopFormula() {
        val config = AnalysisConfig(
            sampleRate = 48_000,
            fftSize = 1024,
            intervalMs = 10,
            triggerThresholdDbfs = -35f,
            triggerPreRollSeconds = 2,
            triggerPostRollSeconds = 3,
        )
        val settings = TriggerPreviewSettings.from(config)
        assertEquals(48_000, settings.sampleRate)
        assertEquals(480, settings.hopSamples)
        assertEquals(-35f, settings.thresholdDbfs)
        assertEquals(2, settings.preRollSeconds)
        assertEquals(3, settings.postRollSeconds)
        assertEquals(10.0, settings.effectiveHopMs, 1e-9)
        assertEquals(10_000_000L, settings.effectiveHopNs)
        assertTrue(settings.isUsable)

        val capped = TriggerPreviewSettings.from(
            AnalysisConfig(sampleRate = 8_000, fftSize = 256, intervalMs = 500),
        )
        assertEquals(256, capped.hopSamples)

        val tinyFft = TriggerPreviewSettings.from(
            AnalysisConfig(sampleRate = 8_000, fftSize = 32, intervalMs = 10),
        )
        assertFalse(tinyFft.isUsable)
        assertEquals(0, tinyFft.hopSamples)
    }

    private fun settings(
        sampleRate: Int = 1_000,
        hopSamples: Int = 100,
        thresholdDbfs: Float = -20f,
        preRollSeconds: Int = 1,
        postRollSeconds: Int = 1,
    ): TriggerPreviewSettings = TriggerPreviewSettings(
        sampleRate = sampleRate,
        hopSamples = hopSamples,
        thresholdDbfs = thresholdDbfs,
        preRollSeconds = preRollSeconds,
        postRollSeconds = postRollSeconds,
    )

    private fun started(
        settings: TriggerPreviewSettings,
        durationSeconds: Int,
    ): TriggerPreview {
        val preview = TriggerPreview(settings, durationSeconds)
        assertTrue("preview should start: $settings", preview.start())
        return preview
    }

    private fun TriggerPreview.completedResult(): TriggerPreviewResult {
        val outcome = outcome()
        assertTrue("expected completed outcome, was $outcome", outcome is TriggerPreviewOutcome.Completed)
        return (outcome as TriggerPreviewOutcome.Completed).result
    }

    private fun feedPulses(
        preview: TriggerPreview,
        hopCount: Int,
        loudAt: Set<Int>,
    ) {
        repeat(hopCount) { index ->
            preview.onHop(fill(100, if (index in loudAt) 32767 else 1))
        }
    }

    private fun fill(count: Int, value: Int): ShortArray =
        ShortArray(count) { value.toShort() }
}
