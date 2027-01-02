package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggeredCaptureGateTest {
    @Test
    fun silenceDoesNotOpenASegment() {
        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = -30f,
            preRollSeconds = 1,
            postRollSeconds = 1,
        )
        repeat(10) {
            assertEquals(TriggeredChunk.Skip, gate.process(ShortArray(100)))
        }
        assertFalse(gate.isActive)
    }

    @Test
    fun triggerIncludesBufferedPreRollAndCurrentHop() {
        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = -20f,
            preRollSeconds = 2,
            postRollSeconds = 1,
        )
        repeat(25) {
            assertEquals(TriggeredChunk.Skip, gate.process(fill(100, 1)))
        }
        val chunk = gate.process(fill(100, 32767))
        assertTrue(chunk is TriggeredChunk.Begin)
        val begin = chunk as TriggeredChunk.Begin
        assertEquals(2_000, begin.preRoll.size)
        assertEquals(100, begin.current.size)
        assertEquals(1.toShort(), begin.preRoll.first())
        assertEquals(32767.toShort(), begin.current.first())
        assertFalse(begin.closeAfterCurrent)
        assertTrue(gate.isActive)
    }

    @Test
    fun segmentClosesAfterConfiguredPostRoll() {
        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = -20f,
            preRollSeconds = 0,
            postRollSeconds = 1,
        )
        val begin = gate.process(fill(100, 32767)) as TriggeredChunk.Begin
        assertTrue(begin.preRoll.isEmpty())
        assertFalse(begin.closeAfterCurrent)

        for (i in 1..9) {
            val chunk = gate.process(ShortArray(100)) as TriggeredChunk.Continue
            assertFalse("closed early at hop $i", chunk.closesSegment)
        }
        val last = gate.process(ShortArray(100)) as TriggeredChunk.Continue
        assertTrue(last.closesSegment)
        assertFalse(gate.isActive)
        assertEquals(TriggeredChunk.Skip, gate.process(ShortArray(100)))
    }

    @Test
    fun retriggerExtendsPostRoll() {
        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = -20f,
            preRollSeconds = 0,
            postRollSeconds = 1,
        )
        gate.process(fill(100, 32767))
        repeat(5) {
            val chunk = gate.process(ShortArray(100)) as TriggeredChunk.Continue
            assertFalse(chunk.closesSegment)
        }
        val retrigger = gate.process(fill(100, 32767)) as TriggeredChunk.Continue
        assertFalse(retrigger.closesSegment)
        for (i in 1..9) {
            val chunk = gate.process(ShortArray(100)) as TriggeredChunk.Continue
            assertFalse("extended segment closed early at hop $i", chunk.closesSegment)
        }
        val last = gate.process(ShortArray(100)) as TriggeredChunk.Continue
        assertTrue(last.closesSegment)
    }

    @Test
    fun zeroPostRollClosesWithTheTriggerHop() {
        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = -20f,
            preRollSeconds = 1,
            postRollSeconds = 0,
        )
        val begin = gate.process(fill(100, 32767)) as TriggeredChunk.Begin
        assertTrue(begin.closeAfterCurrent)
        assertFalse(gate.isActive)
        assertEquals(TriggeredChunk.Skip, gate.process(ShortArray(100)))
    }

    @Test
    fun zeroPreRollStillIncludesTheTriggerHop() {
        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = -20f,
            preRollSeconds = 0,
            postRollSeconds = 0,
        )
        val begin = gate.process(fill(10, 32767)) as TriggeredChunk.Begin
        assertTrue(begin.preRoll.isEmpty())
        assertEquals(10, begin.current.size)
    }

    @Test
    fun chunksReferenceTheCurrentHopWithoutCopying() {
        val gate = TriggeredCaptureGate(
            sampleRate = 1_000,
            thresholdDbfs = -20f,
            preRollSeconds = 1,
            postRollSeconds = 1,
        )
        val triggerHop = fill(100, 32767)
        val begin = gate.process(triggerHop) as TriggeredChunk.Begin
        assertSame("Begin must expose the caller's hop", triggerHop, begin.current)
        assertNotSame("pre-roll stays an owned snapshot", triggerHop, begin.preRoll)

        val nextHop = ShortArray(100)
        val cont = gate.process(nextHop) as TriggeredChunk.Continue
        assertSame("Continue must expose the caller's hop", nextHop, cont.samples)
    }

    @Test
    fun rmsLevelIsRelativeToFullScale() {
        assertEquals(0f, TriggerMath.rmsDbfs(fill(10, 32767)), 0.01f)
        assertEquals(-6.02f, TriggerMath.rmsDbfs(fill(10, 16384)), 0.02f)
        assertTrue(TriggerMath.rmsDbfs(ShortArray(10)).isInfinite())
    }

    @Test
    fun preRollRingKeepsTheNewestSamplesInOrder() {
        val ring = PreRollBuffer(sampleRate = 10, preRollSeconds = 1)
        ring.append(shortArrayOf(1, 2, 3, 4))
        ring.append(shortArrayOf(5, 6, 7, 8))
        ring.append(shortArrayOf(9, 10, 11, 12))
        val snapshot = ring.snapshot()
        assertEquals(listOf<Short>(3, 4, 5, 6, 7, 8, 9, 10, 11, 12), snapshot.toList())
    }

    private fun fill(count: Int, value: Int): ShortArray =
        ShortArray(count) { value.toShort() }
}
