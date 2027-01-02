package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the vsync-driven frame gate: cadence at 60/90/120 Hz panels,
 * phase jitter tolerance, unlimited caps, stall recovery and reconfiguration.
 */
class FrameRateGateTest {

    private val nsPerMs = 1_000_000L

    private fun vsyncTimes(periodNs: Long, count: Int, jitterNs: Long = 0L): List<Long> =
        (0 until count).map { index ->
            index * periodNs + if (jitterNs == 0L) 0L else if (index % 2 == 0) -jitterNs else jitterNs
        }

    private fun allowedIndices(gate: FrameRateGate, times: List<Long>): List<Int> =
        times.mapIndexedNotNull { index, time -> if (gate.shouldDrain(time)) index else null }

    private val frame60Period = 16_666_667L
    private val frame90Period = 11_111_111L
    private val frame120Period = 8_333_333L

    @Test
    fun unlimitedCapDrainsOnEveryFrame() {
        val gate = FrameRateGate()
        gate.configure(capHz = 0, refreshRateHz = 60f)
        val times = vsyncTimes(frame60Period, 60)
        assertEquals(times.indices.toList(), allowedIndices(gate, times))
    }

    @Test
    fun thirtyFpsOnSixtyHzDrainsEverySecondVsync() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 60f)
        val allowed = allowedIndices(gate, vsyncTimes(frame60Period, 120))
        assertEquals((0 until 120 step 2).toList(), allowed)
    }

    @Test
    fun thirtyFpsOnOneTwentyHzDrainsEveryFourthVsync() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 120f)
        val allowed = allowedIndices(gate, vsyncTimes(frame120Period, 240))
        assertEquals((0 until 240 step 4).toList(), allowed)
    }

    @Test
    fun sixtyFpsOnNinetyHzAlternatesOneAndTwoVsyncs() {
        val gate = FrameRateGate()
        gate.configure(capHz = 60, refreshRateHz = 90f)
        val allowed = allowedIndices(gate, vsyncTimes(frame90Period, 900))
        assertTrue("first vsync anchors the schedule", allowed.first() == 0)
        val gaps = allowed.zipWithNext { a, b -> b - a }
        assertTrue("gaps are one or two vsyncs", gaps.all { it == 1 || it == 2 })
        // A blind 1.5-vsync approximation would drift; the average must be 60 fps.
        val spanSeconds = (allowed.last() - allowed.first()) * frame90Period / 1_000_000_000.0
        val rate = (allowed.size - 1) / spanSeconds
        assertEquals(60.0, rate, 0.5)
        assertFalse("never skips a target", gaps.any { it > 2 })
    }

    @Test
    fun sixtyFpsOnSixtyHzDrainsEveryVsync() {
        val gate = FrameRateGate()
        gate.configure(capHz = 60, refreshRateHz = 60f)
        val allowed = allowedIndices(gate, vsyncTimes(frame60Period, 60))
        assertEquals((0 until 60).toList(), allowed)
    }

    @Test
    fun thirtyFpsOnSixtyHzToleratesVsyncPhaseJitter() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 60f)
        // Half of the 8.3 ms tolerance: a naive exact-interval comparison could
        // slip a frame to the third vsync; the gate must not.
        val times = vsyncTimes(frame60Period, 240, jitterNs = 3 * nsPerMs)
        val allowed = allowedIndices(gate, times)
        assertEquals((0 until 240 step 2).toList(), allowed)
        val intervals = allowed.zipWithNext { a, b -> times[b] - times[a] }
        assertTrue(intervals.all { it <= 2 * frame60Period + 2 * 3 * nsPerMs })
        assertTrue("no duplicate drains", intervals.all { it >= frame60Period })
    }

    @Test
    fun thirtyFpsOnOneTwentyHzToleratesVsyncPhaseJitter() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 120f)
        val times = vsyncTimes(frame120Period, 480, jitterNs = 1 * nsPerMs)
        val allowed = allowedIndices(gate, times)
        assertEquals((0 until 480 step 4).toList(), allowed)
    }

    @Test
    fun stallRecoversWithoutBursting() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 60f)
        assertTrue(gate.shouldDrain(1_000L * nsPerMs))
        // Long stall: one drain, then the schedule fast-forwards past the gap.
        assertTrue(gate.shouldDrain(1_000_000L * nsPerMs))
        val stallTime = 1_000_000L * nsPerMs
        assertFalse(gate.shouldDrain(stallTime + frame60Period))
        assertTrue(gate.shouldDrain(stallTime + 2 * frame60Period))
    }

    @Test
    fun unknownRefreshUsesZeroTolerance() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 0f)
        assertTrue(gate.shouldDrain(0L))
        assertFalse(gate.shouldDrain(frame60Period))
        assertTrue(gate.shouldDrain(2 * frame60Period))
    }

    @Test
    fun reconfiguringCapResetsPhase() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 60f)
        assertTrue(gate.shouldDrain(0L))
        // Having allowed frame 0, a 60 fps cap must allow frame 1 immediately
        // after reconfiguration (not wait for the old 30 fps interval).
        gate.configure(capHz = 60, refreshRateHz = 60f)
        assertTrue(gate.shouldDrain(frame60Period))
        assertTrue(gate.shouldDrain(2 * frame60Period))
    }

    @Test
    fun sameConfigurationKeepsSchedule() {
        val gate = FrameRateGate()
        gate.configure(capHz = 30, refreshRateHz = 60f)
        assertTrue(gate.shouldDrain(0L))
        gate.configure(capHz = 30, refreshRateHz = 60f)
        assertFalse("pending second vsync stays blocked", gate.shouldDrain(frame60Period))
        assertTrue(gate.shouldDrain(2 * frame60Period))
    }
}
