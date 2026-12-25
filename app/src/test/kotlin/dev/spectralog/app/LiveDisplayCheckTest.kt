package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveDisplayCheckTest {
    private class FakeClock(var nowNs: Long = 1_000_000_000L) {
        val clock: () -> Long = { nowNs }
    }

    private fun settings(
        recording: Boolean = false,
        spectrumVisible: Boolean = true,
        useTestSignal: Boolean = true,
    ): LiveCheckSettings = LiveCheckSettings(
        sampleRate = 48_000,
        fftSize = 4096,
        intervalMs = 25,
        hopSamples = 1200,
        analysisMode = AnalysisMode.FFT,
        useTestSignal = useTestSignal,
        recording = recording,
        spectrumVisible = spectrumVisible,
    )

    private fun startCollecting(
        clock: FakeClock,
        check: LiveDisplayCheck,
        settings: LiveCheckSettings = settings(),
        startNs: Long = clock.nowNs,
    ): Pair<Long, Long> {
        assertTrue(check.start(settings, startNs))
        check.onDelivery(1L, startNs)
        val collectStartNs = startNs + LiveDisplayCheck.SETTLE_NS
        check.tick(collectStartNs)
        assertEquals(LiveDisplayCheck.Phase.COLLECTING, check.phase)
        return collectStartNs to collectStartNs + LiveDisplayCheck.COLLECT_NS
    }

    private fun completed(check: LiveDisplayCheck): LiveCheckResult {
        val outcome = check.outcome()
        assertTrue("expected Completed but was $outcome", outcome is LiveCheckOutcome.Completed)
        return (outcome as LiveCheckOutcome.Completed).result
    }

    @Test
    fun hiddenSpectrumCannotStartAndExposesNoScore() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        assertFalse(check.isRunning())
        assertNull(check.outcome())
        assertNull(check.nextDeadlineNs())
        check.tick(clock.nowNs + 1_000L * MS)
        assertNull(check.outcome())

        assertFalse(check.start(settings(spectrumVisible = false), clock.nowNs))
        assertEquals(LiveDisplayCheck.Phase.INVALID, check.phase)
        assertFalse(check.isRunning())
        assertNull(check.nextDeadlineNs())
        assertEquals(
            LiveCheckOutcome.Invalidated(LiveCheckInvalidation.DISPLAY_HIDDEN),
            check.outcome(),
        )
        check.tick(clock.nowNs + 60_000L * MS)
        assertEquals(
            LiveCheckOutcome.Invalidated(LiveCheckInvalidation.DISPLAY_HIDDEN),
            check.outcome(),
        )
    }

    @Test
    fun waitsForFirstFrameThenSettlesTwoSecondsAndCollectsFifteenSeconds() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        assertTrue(check.start(settings(), startNs))
        assertEquals(LiveDisplayCheck.Phase.WAITING_FIRST_FRAME, check.phase)
        assertTrue(check.isRunning())
        assertEquals(startNs + 5_000L * MS, check.nextDeadlineNs())

        check.tick(startNs + 4_999L * MS)
        assertEquals(LiveDisplayCheck.Phase.WAITING_FIRST_FRAME, check.phase)
        assertNull(check.outcome())

        val frameNs = startNs + 500L * MS
        check.onDelivery(1L, frameNs)
        assertEquals(LiveDisplayCheck.Phase.SETTLING, check.phase)
        assertEquals(frameNs + LiveDisplayCheck.SETTLE_NS, check.nextDeadlineNs())

        check.tick(frameNs + 1_999L * MS)
        assertEquals(LiveDisplayCheck.Phase.SETTLING, check.phase)
        val collectStartNs = frameNs + LiveDisplayCheck.SETTLE_NS
        val collectEndNs = collectStartNs + LiveDisplayCheck.COLLECT_NS
        check.tick(collectStartNs)
        assertEquals(LiveDisplayCheck.Phase.COLLECTING, check.phase)
        assertEquals(collectEndNs, check.nextDeadlineNs())

        check.tick(collectEndNs - 1L)
        assertEquals(LiveDisplayCheck.Phase.COLLECTING, check.phase)
        assertNull(check.outcome())

        check.tick(collectEndNs)
        assertEquals(LiveDisplayCheck.Phase.DONE, check.phase)
        assertFalse(check.isRunning())
        assertNull(check.nextDeadlineNs())
        val result = completed(check)
        assertEquals(15_000L * MS, result.windowNs)
        assertEquals(25L * MS, result.effectiveIntervalNs)
        assertEquals(40.0, result.targetUpdatesPerSecond, 1e-9)
        assertEquals(0, result.hopsCompleted)
        assertEquals(0, result.spectraProduced)
        assertEquals(0, result.deliveries)
        assertEquals(0, result.distinctDraws)
        assertEquals(15_000L * MS, result.longestDeliveryGapNs)
        assertEquals(15_000L * MS, result.longestDrawGapNs)
        assertEquals(0L, result.processP95Ns)
        assertEquals(0L, result.acquisitionP95Ns)
        assertNull(result.writeP95Ns)
        assertNull(result.writeMaxNs)
        assertEquals(0, result.overrunCount)
        assertEquals(0, result.maxConsecutiveOverruns)
        assertEquals(0, result.samplesRecorded)
        assertFalse(result.samplesTruncated)
        assertEquals(0.0, result.overrunFraction, 1e-9)
        assertEquals(0.0, result.hopsPerSecond, 1e-9)
        assertEquals(0.0, result.producedPerSecond, 1e-9)
        assertEquals(0.0, result.deliveredPerSecond, 1e-9)
        assertEquals(0.0, result.drawnPerSecond, 1e-9)
    }

    @Test
    fun firstFrameTimeoutInvalidatesWithoutProducingAScore() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        assertTrue(check.start(settings(), startNs))
        check.tick(startNs + 4_999L * MS)
        assertEquals(LiveDisplayCheck.Phase.WAITING_FIRST_FRAME, check.phase)

        check.tick(startNs + 5_000L * MS)
        assertEquals(LiveDisplayCheck.Phase.INVALID, check.phase)
        assertFalse(check.isRunning())
        assertNull(check.nextDeadlineNs())
        assertEquals(
            LiveCheckOutcome.Invalidated(LiveCheckInvalidation.NO_FIRST_FRAME),
            check.outcome(),
        )
        check.tick(startNs + 60_000L * MS)
        check.invalidate(LiveCheckInvalidation.SESSION_CHANGED, startNs + 60_001L * MS)
        assertEquals(
            LiveCheckOutcome.Invalidated(LiveCheckInvalidation.NO_FIRST_FRAME),
            check.outcome(),
        )
    }

    @Test
    fun timeoutStopsCollectionWithZeroEvents() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        assertTrue(check.start(settings(), startNs))
        check.onDelivery(1L, startNs)
        val collectStartNs = startNs + LiveDisplayCheck.SETTLE_NS
        val collectEndNs = collectStartNs + LiveDisplayCheck.COLLECT_NS
        check.tick(collectStartNs)
        assertEquals(LiveDisplayCheck.Phase.COLLECTING, check.phase)

        check.tick(collectEndNs - 1L)
        assertEquals(LiveDisplayCheck.Phase.COLLECTING, check.phase)
        assertNull(check.outcome())
        check.tick(collectEndNs)
        assertEquals(LiveDisplayCheck.Phase.DONE, check.phase)
        val result = completed(check)
        assertEquals(15_000L * MS, result.windowNs)
        assertEquals(0, result.deliveries)
        assertEquals(0, result.distinctDraws)
        assertEquals(15_000L * MS, result.longestDeliveryGapNs)
        assertEquals(15_000L * MS, result.longestDrawGapNs)
    }

    @Test
    fun warmupAndLateEventsAreExcludedFromTheWindow() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        assertTrue(check.start(settings(), startNs))
        check.onDelivery(1L, startNs)
        val collectStartNs = startNs + LiveDisplayCheck.SETTLE_NS
        val collectEndNs = collectStartNs + LiveDisplayCheck.COLLECT_NS

        // Events while settling are warm-up and must not count or reset the window.
        check.onDelivery(2L, startNs + 1_000L * MS)
        assertEquals(collectStartNs, check.nextDeadlineNs())
        check.onDraw(2L, startNs + 1_100L * MS)
        check.onWorkerHop(
            nowNs = startNs + 1_200L * MS,
            acquireNs = 5L * MS,
            processNs = 30L * MS,
            writeNs = 0L,
            produced = true,
        )
        assertEquals(LiveDisplayCheck.Phase.SETTLING, check.phase)

        check.tick(collectStartNs)
        assertEquals(LiveDisplayCheck.Phase.COLLECTING, check.phase)
        check.onDelivery(3L, startNs + 3_000L * MS)
        check.onDraw(3L, startNs + 3_100L * MS)
        check.onWorkerHop(
            nowNs = startNs + 3_200L * MS,
            acquireNs = 5L * MS,
            processNs = 20L * MS,
            writeNs = 0L,
            produced = true,
        )
        // Events at or after the window end are not part of this collection.
        check.onDelivery(4L, collectEndNs)
        check.onDraw(4L, collectEndNs)
        check.onWorkerHop(
            nowNs = collectEndNs,
            acquireNs = 5L * MS,
            processNs = 30L * MS,
            writeNs = 0L,
            produced = true,
        )
        check.tick(collectEndNs)
        val result = completed(check)
        assertEquals(1, result.deliveries)
        assertEquals(1, result.distinctDraws)
        assertEquals(1, result.hopsCompleted)
        assertEquals(1, result.spectraProduced)
        assertEquals(20L * MS, result.processP95Ns)
        assertEquals(5L * MS, result.acquisitionP95Ns)
        assertEquals(0, result.overrunCount)
        assertEquals(1, result.samplesRecorded)
        // Start edge: 3 s - 2 s = 1 s; end edge: 17 s - 3 s = 14 s.
        assertEquals(14_000L * MS, result.longestDeliveryGapNs)
        // Start edge: 3.1 s - 2 s = 1.1 s; end edge: 17 s - 3.1 s = 13.9 s.
        assertEquals(13_900L * MS, result.longestDrawGapNs)
    }

    @Test
    fun repeatedRedrawsOfOneSequenceCountOnce() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        val (collectStartNs, collectEndNs) = startCollecting(clock, check, startNs = startNs)

        check.onDraw(5L, collectStartNs + 500L * MS)
        check.onDraw(5L, collectStartNs + 600L * MS)
        check.onDraw(5L, collectStartNs + 700L * MS)
        check.onDraw(6L, collectStartNs + 1_000L * MS)
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(2, result.distinctDraws)
        // Start edge 0.5 s, between draws 0.5 s, end edge 14 s.
        assertEquals(14_000L * MS, result.longestDrawGapNs)
        assertEquals(2.0 / 15.0, result.drawnPerSecond, 1e-9)
        assertEquals(0, result.deliveries)
        assertEquals(15_000L * MS, result.longestDeliveryGapNs)
    }

    @Test
    fun gapsIncludeBothEdgesOfTheWindow() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        val (collectStartNs, collectEndNs) = startCollecting(clock, check, startNs = startNs)

        // Delivery near the end: start edge 12 s dominates, end edge is 3 s.
        check.onDelivery(2L, collectStartNs + 12_000L * MS)
        // Draws near the start: start edge 1 s, between 1 s, end edge 13 s dominates.
        check.onDraw(2L, collectStartNs + 1_000L * MS)
        check.onDraw(3L, collectStartNs + 2_000L * MS)
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(12_000L * MS, result.longestDeliveryGapNs)
        assertEquals(13_000L * MS, result.longestDrawGapNs)
        assertEquals(1, result.deliveries)
        assertEquals(2, result.distinctDraws)
    }

    @Test
    fun workerHopStatisticsIncludeP95OverrunsAndConsecutiveRuns() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        val (collectStartNs, collectEndNs) = startCollecting(clock, check, startNs = startNs)

        // 20 hops with 10..29 ms processing. The interval is 25 ms, so exactly
        // 26..29 ms overrun (25 ms itself is not an overrun).
        for (i in 0 until 20) {
            val processMs = 10L + i
            check.onWorkerHop(
                nowNs = collectStartNs + (i + 1) * 100L * MS,
                acquireNs = (i + 1) * MS,
                processNs = processMs * MS,
                writeNs = 99L * MS,
                produced = i % 2 == 0,
            )
        }
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(20, result.hopsCompleted)
        assertEquals(10, result.spectraProduced)
        assertEquals(20, result.samplesRecorded)
        assertFalse(result.samplesTruncated)
        assertEquals(4, result.overrunCount)
        assertEquals(4, result.maxConsecutiveOverruns)
        assertEquals(0.2, result.overrunFraction, 1e-9)
        assertEquals(28L * MS, result.processP95Ns)
        assertEquals(19L * MS, result.acquisitionP95Ns)
        assertNull(result.writeP95Ns)
        assertNull(result.writeMaxNs)
        assertEquals(20.0 / 15.0, result.hopsPerSecond, 1e-9)
        assertEquals(10.0 / 15.0, result.producedPerSecond, 1e-9)
    }

    @Test
    fun maxConsecutiveOverrunsResetsAfterANormalHop() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        val (collectStartNs, collectEndNs) = startCollecting(clock, check, startNs = startNs)

        val processMs = listOf(30L, 30L, 30L, 10L, 30L, 30L, 10L, 30L)
        for ((i, process) in processMs.withIndex()) {
            check.onWorkerHop(
                nowNs = collectStartNs + (i + 1) * 50L * MS,
                acquireNs = 1L * MS,
                processNs = process * MS,
                writeNs = 0L,
                produced = true,
            )
        }
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(8, result.hopsCompleted)
        assertEquals(6, result.overrunCount)
        assertEquals(3, result.maxConsecutiveOverruns)
        assertEquals(8, result.spectraProduced)
        assertEquals(0.75, result.overrunFraction, 1e-9)
        assertEquals(30L * MS, result.processP95Ns)
    }

    @Test
    fun writesAreTimedSeparatelyOnlyWhileRecording() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        val (collectStartNs, collectEndNs) = startCollecting(
            clock,
            check,
            settings = settings(recording = true),
            startNs = startNs,
        )

        val writeMs = listOf(0L, 4L, 8L, 12L, 16L)
        for ((i, write) in writeMs.withIndex()) {
            check.onWorkerHop(
                nowNs = collectStartNs + (i + 1) * 100L * MS,
                acquireNs = 2L * MS,
                processNs = 30L * MS,
                writeNs = write * MS,
                produced = false,
            )
        }
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(16L * MS, result.writeP95Ns)
        assertEquals(16L * MS, result.writeMaxNs)
        assertEquals(30L * MS, result.processP95Ns)
        assertEquals(2L * MS, result.acquisitionP95Ns)
        assertEquals(5, result.hopsCompleted)
        assertEquals(5, result.overrunCount)
        assertEquals(5, result.maxConsecutiveOverruns)
        assertEquals(0, result.spectraProduced)
    }

    @Test
    fun fixedSampleBufferMarksTruncationWithoutDroppingCounters() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock, hopCapacity = 3)
        val startNs = clock.nowNs
        val (collectStartNs, collectEndNs) = startCollecting(clock, check, startNs = startNs)

        for (i in 1..5) {
            check.onWorkerHop(
                nowNs = collectStartNs + i * 100L * MS,
                acquireNs = i * MS,
                processNs = (i * 10L) * MS,
                writeNs = 0L,
                produced = true,
            )
        }
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(5, result.hopsCompleted)
        assertEquals(5, result.spectraProduced)
        assertEquals(3, result.samplesRecorded)
        assertTrue(result.samplesTruncated)
        // p95 uses only the first 3 stored samples: 10, 20, 30 ms.
        assertEquals(30L * MS, result.processP95Ns)
        assertEquals(3L * MS, result.acquisitionP95Ns)
    }

    @Test
    fun bufferAtExactCapacityIsNotTruncated() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock, hopCapacity = 5)
        val startNs = clock.nowNs
        val (collectStartNs, collectEndNs) = startCollecting(clock, check, startNs = startNs)

        for (i in 1..5) {
            check.onWorkerHop(
                nowNs = collectStartNs + i * 100L * MS,
                acquireNs = 1L * MS,
                processNs = 10L * MS,
                writeNs = 0L,
                produced = true,
            )
        }
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(5, result.samplesRecorded)
        assertFalse(result.samplesTruncated)
    }

    @Test
    fun everyInvalidationDropsTheRunningCheckWithoutAScore() {
        val reasons = listOf(
            LiveCheckInvalidation.SESSION_CHANGED,
            LiveCheckInvalidation.SETTINGS_CHANGED,
            LiveCheckInvalidation.BACKGROUNDED,
            LiveCheckInvalidation.REFRESH_RATE_CHANGED,
            LiveCheckInvalidation.DISPLAY_HIDDEN,
            LiveCheckInvalidation.CANCELLED_BY_USER,
        )
        for (reason in reasons) {
            val clock = FakeClock()
            val check = LiveDisplayCheck(clock.clock)
            val startNs = clock.nowNs
            val (collectStartNs, collectEndNs) = startCollecting(clock, check, startNs = startNs)
            check.onDelivery(2L, collectStartNs + 100L * MS)
            check.onDraw(2L, collectStartNs + 200L * MS)
            check.onWorkerHop(
                nowNs = collectStartNs + 300L * MS,
                acquireNs = 1L * MS,
                processNs = 10L * MS,
                writeNs = 0L,
                produced = true,
            )

            check.invalidate(reason, collectStartNs + 1_000L * MS)
            assertEquals("reason=$reason", LiveDisplayCheck.Phase.INVALID, check.phase)
            assertFalse(check.isRunning())
            assertNull(check.nextDeadlineNs())
            assertEquals(LiveCheckOutcome.Invalidated(reason), check.outcome())

            // Later events, ticks and another invalidation cannot turn this into a result.
            check.tick(collectEndNs + 1_000L * MS)
            check.onDelivery(3L, collectStartNs + 2_000L * MS)
            check.onDraw(3L, collectStartNs + 2_100L * MS)
            check.onWorkerHop(
                nowNs = collectStartNs + 2_200L * MS,
                acquireNs = 1L * MS,
                processNs = 10L * MS,
                writeNs = 0L,
                produced = true,
            )
            check.invalidate(LiveCheckInvalidation.NO_FIRST_FRAME, collectStartNs + 3_000L * MS)
            assertEquals("reason=$reason", LiveCheckOutcome.Invalidated(reason), check.outcome())
            assertEquals("reason=$reason", LiveDisplayCheck.Phase.INVALID, check.phase)
        }
    }

    @Test
    fun invalidationWhileWaitingOrSettlingAlsoProducesNoScore() {
        val clock = FakeClock()
        val waiting = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        assertTrue(waiting.start(settings(), startNs))
        waiting.invalidate(LiveCheckInvalidation.SETTINGS_CHANGED, startNs + 10L * MS)
        assertEquals(
            LiveCheckOutcome.Invalidated(LiveCheckInvalidation.SETTINGS_CHANGED),
            waiting.outcome(),
        )
        assertEquals(LiveDisplayCheck.Phase.INVALID, waiting.phase)

        val settling = LiveDisplayCheck(clock.clock)
        assertTrue(settling.start(settings(), startNs))
        settling.onDelivery(1L, startNs + 100L * MS)
        assertEquals(LiveDisplayCheck.Phase.SETTLING, settling.phase)
        settling.invalidate(LiveCheckInvalidation.BACKGROUNDED, startNs + 1_000L * MS)
        assertEquals(
            LiveCheckOutcome.Invalidated(LiveCheckInvalidation.BACKGROUNDED),
            settling.outcome(),
        )
        assertEquals(LiveDisplayCheck.Phase.INVALID, settling.phase)
    }

    @Test
    fun invalidationAfterCompletionKeepsTheCompletedResult() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        val (_, collectEndNs) = startCollecting(clock, check, startNs = startNs)
        check.tick(collectEndNs)
        val result = completed(check)
        val outcome = check.outcome()

        check.invalidate(LiveCheckInvalidation.CANCELLED_BY_USER, collectEndNs + 1_000L * MS)
        assertEquals(outcome, check.outcome())
        assertEquals(LiveDisplayCheck.Phase.DONE, check.phase)
        check.tick(collectEndNs + 60_000L * MS)
        assertEquals(outcome, check.outcome())
        assertEquals(result, completed(check))
    }

    @Test
    fun nonPositiveSequencesAreIgnored() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        assertTrue(check.start(settings(), startNs))

        check.onDelivery(0L, startNs + 10L * MS)
        check.onDelivery(-4L, startNs + 20L * MS)
        check.onDraw(7L, startNs + 30L * MS)
        check.onWorkerHop(
            nowNs = startNs + 40L * MS,
            acquireNs = 1L * MS,
            processNs = 10L * MS,
            writeNs = 0L,
            produced = true,
        )
        check.tick(startNs + 100L * MS)
        assertEquals(LiveDisplayCheck.Phase.WAITING_FIRST_FRAME, check.phase)

        // The first positive sequence starts settling; its delivery is not counted.
        check.onDelivery(1L, startNs + 200L * MS)
        val collectStartNs = startNs + 200L * MS + LiveDisplayCheck.SETTLE_NS
        val collectEndNs = collectStartNs + LiveDisplayCheck.COLLECT_NS
        check.tick(collectStartNs)
        assertEquals(LiveDisplayCheck.Phase.COLLECTING, check.phase)

        check.onDelivery(0L, collectStartNs + 10L * MS)
        check.onDelivery(-1L, collectStartNs + 20L * MS)
        check.onDraw(0L, collectStartNs + 30L * MS)
        check.onDraw(-2L, collectStartNs + 40L * MS)
        check.tick(collectEndNs)

        val result = completed(check)
        assertEquals(0, result.deliveries)
        assertEquals(0, result.distinctDraws)
        assertEquals(15_000L * MS, result.longestDeliveryGapNs)
        assertEquals(15_000L * MS, result.longestDrawGapNs)
    }

    @Test
    fun restartResetsThePreviousRun() {
        val clock = FakeClock()
        val check = LiveDisplayCheck(clock.clock)
        val startNs = clock.nowNs
        val (collectStartNs, _) = startCollecting(clock, check, startNs = startNs)
        check.onDelivery(2L, collectStartNs + 100L * MS)
        check.onDraw(2L, collectStartNs + 200L * MS)
        check.onWorkerHop(
            nowNs = collectStartNs + 300L * MS,
            acquireNs = 1L * MS,
            processNs = 10L * MS,
            writeNs = 0L,
            produced = true,
        )

        val restartNs = collectStartNs + 500L * MS
        assertTrue(check.start(settings(), restartNs))
        assertEquals(LiveDisplayCheck.Phase.WAITING_FIRST_FRAME, check.phase)
        assertNull(check.outcome())
        assertTrue(check.isRunning())
        assertEquals(restartNs + 5_000L * MS, check.nextDeadlineNs())

        check.onDelivery(1L, restartNs + 300L * MS)
        val collectStart2Ns = restartNs + 300L * MS + LiveDisplayCheck.SETTLE_NS
        val collectEnd2Ns = collectStart2Ns + LiveDisplayCheck.COLLECT_NS
        check.tick(collectStart2Ns)
        check.tick(collectEnd2Ns)

        val result = completed(check)
        assertEquals(15_000L * MS, result.windowNs)
        assertEquals(0, result.hopsCompleted)
        assertEquals(0, result.spectraProduced)
        assertEquals(0, result.deliveries)
        assertEquals(0, result.distinctDraws)
        assertEquals(15_000L * MS, result.longestDeliveryGapNs)
        assertEquals(15_000L * MS, result.longestDrawGapNs)
        assertEquals(0L, result.processP95Ns)
        assertEquals(0, result.samplesRecorded)
    }

    @Test
    fun settingsFromConfigMatchesTheWorkerHopAndInterval() {
        val config = AnalysisConfig(
            sampleRate = 48_000,
            fftSize = 4096,
            intervalMs = 25,
            analysisMode = AnalysisMode.FFT,
            useTestSignal = true,
        )
        val settings = LiveCheckSettings.from(config, recording = true, spectrumVisible = false)
        assertEquals(48_000, settings.sampleRate)
        assertEquals(4096, settings.fftSize)
        assertEquals(25, settings.intervalMs)
        assertEquals(1200, settings.hopSamples)
        assertEquals(AnalysisMode.FFT, settings.analysisMode)
        assertTrue(settings.useTestSignal)
        assertTrue(settings.recording)
        assertFalse(settings.spectrumVisible)
        assertEquals(config.source, settings.source)
        assertEquals(25L * MS, settings.effectiveIntervalNs)

        val capped = LiveCheckSettings.from(
            AnalysisConfig(sampleRate = 48_000, fftSize = 4096, intervalMs = 500),
            recording = false,
            spectrumVisible = true,
        )
        assertEquals(4096, capped.hopSamples)
        assertEquals(85_333_333L, capped.effectiveIntervalNs)

        val shortHop = LiveCheckSettings.from(
            AnalysisConfig(sampleRate = 8000, fftSize = 256, intervalMs = 10),
            recording = false,
            spectrumVisible = true,
        )
        assertEquals(80, shortHop.hopSamples)
        assertEquals(10_000_000L, shortHop.effectiveIntervalNs)
    }

    companion object {
        private const val MS = 1_000_000L
    }
}
