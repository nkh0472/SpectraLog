package dev.spectralog.app

import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Covers TODO C3: replay is paced by cumulative samples against absolute
 * monotonic deadlines, not by sleeping the requested interval after each hop.
 */
class ReplayPacingTest {
    private class FakeClock(startNanos: Long = 0L) {
        var now: Long = startNanos
        val waits = ArrayList<Long>()
        var onWait: (call: Int, requestedNanos: Long) -> Unit = { _, _ -> }
        var overshoot: (call: Int) -> Long = { 0L }

        fun nowNanos(): Long = now

        fun advance(nanos: Long) {
            now += nanos
        }

        fun waitNanos(nanos: Long) {
            waits += nanos
            val call = waits.size
            onWait(call, nanos)
            now += nanos + overshoot(call)
        }
    }

    private fun newPacer(
        clock: FakeClock,
        rate: Int,
        interrupted: () -> Boolean = { false },
    ) = ReplayPacer(
        sampleRate = rate,
        originNanos = clock.nowNanos(),
        nowNanos = clock::nowNanos,
        waitNanos = clock::waitNanos,
        isInterrupted = interrupted,
    )

    private fun expectedDeadline(originNanos: Long, samples: Long, rate: Int): Long {
        val wholeSeconds = samples / rate
        val remainder = samples % rate
        return originNanos + wholeSeconds * 1_000_000_000L +
            (remainder * 1_000_000_000L) / rate
    }

    @Test
    fun fortyEightKhzHopAdvancesBySamplesNotRequestedInterval() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val pacer = newPacer(clock, rate)
        val actualTimes = ArrayList<Long>()
        val processingNanos = 10_000_000L

        for (k in 1..10) {
            clock.advance(processingNanos)
            assertTrue(pacer.awaitSlot(hop) { false })
            actualTimes += clock.now
        }

        for (k in 1..10) {
            // A 100 ms request at 48 kHz / 4096 samples only advances 85.33 ms
            // of audio, so hop k is due at k * 4096 / 48000 seconds.
            assertEquals(
                expectedDeadline(0L, k.toLong() * hop, rate),
                actualTimes[k - 1],
            )
        }
        assertTrue("waits must not be the requested 100 ms interval", clock.waits.all { it < 100_000_000L })

        val report = pacer.report()
        assertEquals(10L, report.hops)
        assertEquals(40_960L, report.analyzedSamples)
        assertEquals(10L, report.waits)
        assertEquals(853_333_333L, report.elapsedNanos)
        assertEquals(853_333_333L, report.audioNanos)
        assertEquals(853L, report.finalFrameTimestampMs)
        assertEquals(0L, report.pacingErrorNanos)
        assertEquals(0L, report.maxPacingErrorNanos)
        assertEquals(0L, report.schedulingJitterMaxNanos)
        assertEquals(853_333_333L, clock.waits.sum() + 10 * processingNanos)
        // The old per-hop sleep(100) advanced only 853 ms of audio in 1000 ms.
        assertTrue("audio time must not lag by the old 14.67 ms per hop", report.elapsedNanos < 1_000_000_000L)
    }

    @Test
    fun fortyFourPointOneKhzRoundingDoesNotAccumulateDrift() {
        val origin = 5_000_000_000L
        val clock = FakeClock(origin)
        val rate = 44_100
        val hop = 4096
        val hops = 1000
        val pacer = newPacer(clock, rate)
        val actualTimes = ArrayList<Long>()

        for (k in 1..hops) {
            assertTrue(pacer.awaitSlot(hop) { false })
            actualTimes += clock.now
        }

        for (k in 1..hops) {
            assertEquals(
                expectedDeadline(origin, k.toLong() * hop, rate),
                actualTimes[k - 1],
            )
        }
        val totalSamples = hops.toLong() * hop
        val expectedLast = expectedDeadline(origin, totalSamples, rate)
        val report = pacer.report()
        assertEquals(expectedLast - origin, report.elapsedNanos)
        assertEquals(expectedDeadline(0L, totalSamples, rate), report.audioNanos)
        assertEquals(0L, report.pacingErrorNanos)
        assertEquals(0L, report.maxPacingErrorNanos)
        assertEquals(0L, report.schedulingJitterMaxNanos)
        assertEquals(92_879L, report.finalFrameTimestampMs)
        // Per-hop rounded durations would have drifted by 406 ns after 1000 hops.
        val perHopRounded = 92_879_819L
        assertTrue(
            "cumulative deadline must not be built from per-hop rounding",
            report.elapsedNanos != perHopRounded * hops,
        )

        val timestamps = (1..hops).map { k -> k.toLong() * hop * 1000L / rate }
        assertTrue(timestamps.zipWithNext().all { (a, b) -> a < b })
        assertEquals(timestamps.last(), report.finalFrameTimestampMs)
    }

    @Test
    fun knownFileWithoutTailPacesToFinalFrameTimestamp() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val file = writeSplg("no-tail", rate, 3 * hop)
        try {
            val pacer = newPacer(clock, rate)
            val result = simulateReplay(file, rate, hop, clock, pacer, 8_000_000L)

            assertEquals(3, result.hops)
            assertEquals(12_288L, result.analyzedSamples)
            assertEquals(listOf(85L, 170L, 256L), result.frameTimestampsMs)
            assertTrue(result.frameTimestampsMs.zipWithNext().all { (a, b) -> a < b })
            val report = result.report
            assertEquals(3L, report.hops)
            assertEquals(3L, report.waits)
            assertEquals(256_000_000L, report.audioNanos)
            assertEquals(256_000_000L, report.elapsedNanos)
            assertEquals(256L, report.finalFrameTimestampMs)
            assertEquals(0L, report.pacingErrorNanos)
            assertEquals(0L, report.schedulingJitterMaxNanos)
            // 8 ms of processing per hop was absorbed by positive slack.
            assertEquals(256_000_000L, clock.waits.sum() + 3 * 8_000_000L)
        } finally {
            file.delete()
        }
    }

    @Test
    fun knownFileWithPartialTailPacesOnlyFullHops() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val fullHops = 3
        val file = writeSplg("with-tail", rate, fullHops * hop + 1234)
        try {
            val pacer = newPacer(clock, rate)
            val result = simulateReplay(file, rate, hop, clock, pacer, 8_000_000L)

            assertEquals(fullHops, result.hops)
            assertEquals(fullHops.toLong() * hop, result.analyzedSamples)
            assertEquals(listOf(85L, 170L, 256L), result.frameTimestampsMs)
            val report = result.report
            assertEquals(3L, report.waits)
            assertEquals(12_288L, report.analyzedSamples)
            assertEquals(256_000_000L, report.elapsedNanos)
            assertEquals(256_000_000L, report.audioNanos)
            assertEquals(256L, report.finalFrameTimestampMs)
            assertEquals(0L, report.pacingErrorNanos)
            assertEquals(3, clock.waits.size)
            assertEquals(256_000_000L, clock.waits.sum() + 3 * 8_000_000L)
        } finally {
            file.delete()
        }
    }

    @Test
    fun processingWithinHopIntervalIsAbsorbedWithoutPacingError() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val pacer = newPacer(clock, rate)

        for (k in 1..20) {
            clock.advance(30_000_000L)
            assertTrue(pacer.awaitSlot(hop) { false })
            assertEquals(
                expectedDeadline(0L, k.toLong() * hop, rate),
                clock.now,
            )
        }

        val report = pacer.report()
        assertEquals(20L, report.waits)
        assertEquals(0L, report.pacingErrorNanos)
        assertEquals(0L, report.maxPacingErrorNanos)
        assertEquals(0L, report.schedulingJitterMaxNanos)
        assertEquals(expectedDeadline(0L, 20L * hop, rate), report.elapsedNanos)
        assertEquals(report.audioNanos, report.elapsedNanos)
    }

    @Test
    fun processingBeyondHopIntervalNeverSkipsInputAndAccumulatesPacingError() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val hops = 10
        val pacer = newPacer(clock, rate)
        val timestamps = ArrayList<Long>()

        for (k in 1..hops) {
            // Analysis takes 120 ms for an 85.33 ms hop, so every hop is late.
            clock.advance(120_000_000L)
            assertTrue(pacer.awaitSlot(hop) { false })
            timestamps += k.toLong() * hop * 1000L / rate
        }

        assertTrue("every hop must still be analyzed", timestamps.size == hops)
        assertTrue(timestamps.zipWithNext().all { (a, b) -> a < b })
        assertTrue("no waits while behind schedule", clock.waits.isEmpty())

        val report = pacer.report()
        assertEquals(hops.toLong(), report.hops)
        assertEquals(10L * hop, report.analyzedSamples)
        assertEquals(0L, report.waits)
        // Scheduling jitter stays zero; the lateness is pacing error.
        assertEquals(0L, report.schedulingJitterMaxNanos)
        assertEquals(0L, report.schedulingJitterTotalNanos)
        assertEquals(1_200_000_000L, report.elapsedNanos)
        assertEquals(853_333_333L, report.audioNanos)
        assertEquals(346_666_667L, report.pacingErrorNanos)
        assertEquals(346_666_667L, report.maxPacingErrorNanos)
        assertEquals(853L, report.finalFrameTimestampMs)
    }

    @Test
    fun schedulingJitterIsReportedSeparatelyFromPacingError() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val overshoots = listOf(3_000_000L, 1_000_000L, 5_000_000L, 2_000_000L)
        clock.overshoot = { call -> overshoots[call - 1] }
        val pacer = newPacer(clock, rate)

        for (k in 1..overshoots.size) {
            clock.advance(10_000_000L)
            assertTrue(pacer.awaitSlot(hop) { false })
        }

        assertEquals(
            listOf(
                75_333_333L, // D1 - 10 ms processing
                72_333_333L, // D2 - actual1 - 10 ms
                74_333_334L, // D3 - actual2 - 10 ms
                70_333_333L, // D4 - actual3 - 10 ms
            ),
            clock.waits,
        )
        val report = pacer.report()
        assertEquals(4L, report.waits)
        assertEquals(5_000_000L, report.schedulingJitterMaxNanos)
        assertEquals(11_000_000L, report.schedulingJitterTotalNanos)
        assertEquals(2_750_000L, report.schedulingJitterMeanNanos)
        // Deadline lateness of the last hop is only its own 2 ms overshoot;
        // earlier jitter is not carried forward as pacing error.
        assertEquals(2_000_000L, report.pacingErrorNanos)
        assertEquals(5_000_000L, report.maxPacingErrorNanos)
        assertEquals(343_333_333L, report.elapsedNanos)
        assertEquals(341_333_333L, report.audioNanos)
        assertEquals(report.elapsedNanos - report.audioNanos, report.pacingErrorNanos)
    }

    @Test
    fun zeroSlackDoesNotWaitOrReportError() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val pacer = newPacer(clock, rate)
        val deadline = expectedDeadline(0L, hop.toLong(), rate)
        clock.advance(deadline)

        assertTrue(pacer.awaitSlot(hop) { false })

        assertTrue(clock.waits.isEmpty())
        val report = pacer.report()
        assertEquals(1L, report.hops)
        assertEquals(0L, report.waits)
        assertEquals(0L, report.pacingErrorNanos)
        assertEquals(0L, report.maxPacingErrorNanos)
        assertEquals(deadline, report.elapsedNanos)
    }

    @Test
    fun cancellationBeforeWaitStopsWithoutCommittingHop() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        val pacer = newPacer(clock, rate)

        assertTrue(pacer.awaitSlot(hop) { false })
        var cancelled = false
        assertTrue(pacer.awaitSlot(hop) { cancelled })
        cancelled = true
        assertFalse(pacer.awaitSlot(hop) { cancelled })

        assertEquals(2, clock.waits.size)
        val report = pacer.report()
        assertEquals(2L, report.hops)
        assertEquals(2L * hop, report.analyzedSamples)
        assertEquals(2L, report.waits)
    }

    @Test
    fun cancellationDuringWaitStopsWithoutCommittingHop() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        var cancelled = false
        clock.onWait = { call, _ -> if (call == 2) cancelled = true }
        val pacer = newPacer(clock, rate)

        assertTrue(pacer.awaitSlot(hop) { cancelled })
        assertFalse(pacer.awaitSlot(hop) { cancelled })

        assertEquals(2, clock.waits.size)
        val report = pacer.report()
        assertEquals(1L, report.hops)
        assertEquals(hop.toLong(), report.analyzedSamples)
        assertEquals(1L, report.waits)
        assertEquals(expectedDeadline(0L, hop.toLong(), rate), report.elapsedNanos)
    }

    @Test
    fun interruptedWaitStopsPromptlyWithoutCommittingHop() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        clock.onWait = { call, requested ->
            if (call == 2) {
                // The worker is stopped midway through the requested sleep.
                clock.advance(requested / 2)
                throw InterruptedException("stop")
            }
        }
        val pacer = newPacer(clock, rate)

        assertTrue(pacer.awaitSlot(hop) { false })
        assertFalse(pacer.awaitSlot(hop) { false })

        val secondDeadline = expectedDeadline(0L, 2L * hop, rate)
        assertTrue("stop must not wait out the full deadline", clock.now < secondDeadline)
        val report = pacer.report()
        assertEquals(1L, report.hops)
        assertEquals(hop.toLong(), report.analyzedSamples)
        assertEquals(1L, report.waits)
        assertEquals(
            expectedDeadline(0L, hop.toLong(), rate),
            report.elapsedNanos,
        )
    }

    @Test
    fun interruptedFlagStopsBeforeWaiting() {
        val clock = FakeClock()
        val rate = 48_000
        val hop = 4096
        var interrupted = false
        val pacer = newPacer(clock, rate) { interrupted }

        assertTrue(pacer.awaitSlot(hop) { false })
        interrupted = true
        assertFalse(pacer.awaitSlot(hop) { false })

        assertEquals(1, clock.waits.size)
        assertEquals(1L, pacer.report().hops)
        assertEquals(hop.toLong(), pacer.report().analyzedSamples)
    }

    private class SimResult(
        val hops: Int,
        val analyzedSamples: Long,
        val frameTimestampsMs: List<Long>,
        val report: ReplayPacingReport,
    )

    /**
     * Mirrors runReplay's hop assembly (full hops only, partial tail dropped)
     * and frame timestamp formula, with the clock advanced before pacing to
     * model analysis processing time.
     */
    private fun simulateReplay(
        file: File,
        rate: Int,
        hop: Int,
        clock: FakeClock,
        pacer: ReplayPacer,
        processingNanosPerHop: Long,
    ): SimResult {
        val timestamps = ArrayList<Long>()
        var pending = 0
        var ringSamples = 0L
        var hops = 0
        SplgReader(file).use { reader ->
            while (true) {
                val block = reader.readNext() ?: break
                var off = 0
                while (off < block.pcm16.size) {
                    val n = minOf(hop - pending, block.pcm16.size - off)
                    pending += n
                    off += n
                    if (pending == hop) {
                        pending = 0
                        clock.advance(processingNanosPerHop)
                        check(pacer.awaitSlot(hop) { false }) { "unexpected stop" }
                        ringSamples += hop
                        hops++
                        timestamps += ringSamples * 1000L / rate
                    }
                }
            }
        }
        return SimResult(hops, ringSamples, timestamps, pacer.report())
    }

    private fun writeSplg(tag: String, rate: Int, samples: Int): File {
        val dir = File("build/tmp/c3-replay-pacing-test").apply { mkdirs() }
        val file = File(dir, "$tag-${System.nanoTime()}.splg")
        val writer = SplgWriter(file = file, sampleRate = rate, blockFrames = 2048)
        try {
            var written = 0
            while (written < samples) {
                val n = minOf(3000, samples - written)
                writer.writePcm16(ShortArray(n), 0, n)
                written += n
            }
        } finally {
            writer.close()
        }
        return file
    }
}
