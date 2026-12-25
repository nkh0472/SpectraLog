package dev.spectralog.app

import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Covers C1: partial AudioRecord reads must be accumulated into complete hops
 * without losing or duplicating samples, and without inventing silence.
 */
class PcmHopReaderTest {
    private class ScriptedReads(private val chunks: List<Int>) {
        private var nextSample = 0
        private var index = 0
        var calls = 0
            private set

        fun read(buffer: ShortArray, offset: Int, length: Int): Int {
            calls++
            // Reading past the script is a failure, never a silent zero loop.
            if (index >= chunks.size) return -1
            val n = chunks[index++]
            if (n < 0) return n
            require(n <= length) { "scripted read $n exceeds request $length" }
            for (i in 0 until n) buffer[offset + i] = nextSample++.toShort()
            return n
        }
    }

    private fun reader(
        source: ScriptedReads,
        hop: Int = 1200,
        cancelled: () -> Boolean = { false },
        wait: (Long) -> Unit = {},
        now: () -> Long = { 0L },
    ) = PcmHopReader(
        hop = hop,
        read = source::read,
        isCancelled = cancelled,
        waitMs = wait,
        nowMs = now,
    )

    @Test
    fun partialReadsWithZeroAccumulateIntoTwoOrderedHops() {
        // 1200-sample hop, sequential PCM starting at 0: 400, 0, 800, 1200.
        val source = ScriptedReads(listOf(400, 0, 800, 1200))
        val hopReader = reader(source)
        val buffer = ShortArray(1200)
        val hops = ArrayList<List<Int>>()

        repeat(2) {
            assertTrue(hopReader.readHop(buffer))
            hops += buffer.map { it.toInt() }
        }

        assertEquals(2, hops.size)
        assertEquals((0 until 1200).toList(), hops[0])
        assertEquals((1200 until 2400).toList(), hops[1])
        assertEquals(4, source.calls)
    }

    @Test
    fun fullReadsDeliverOneHopPerRead() {
        val source = ScriptedReads(listOf(1200, 1200))
        val hopReader = reader(source)
        val buffer = ShortArray(1200)

        assertTrue(hopReader.readHop(buffer))
        assertEquals((0 until 1200).toList(), buffer.map { it.toInt() })
        assertTrue(hopReader.readHop(buffer))
        assertEquals((1200 until 2400).toList(), buffer.map { it.toInt() })
        assertEquals(2, source.calls)
    }

    @Test
    fun consecutiveZerosCheckCancellationBeforeTimeout() {
        val source = ScriptedReads(List(100) { 0 })
        var now = 0L
        var waits = 0
        var longestWait = 0L
        val hopReader = reader(
            source = source,
            cancelled = { waits >= 2 },
            wait = { ms ->
                waits++
                longestWait = maxOf(longestWait, ms)
                now += ms
            },
            now = { now },
        )

        assertFalse(hopReader.readHop(ShortArray(1200)))

        assertEquals(2, waits)
        assertEquals(2, source.calls)
        assertTrue(longestWait in 1..5)
        assertTrue(now < PcmHopReader.DEFAULT_ZERO_READ_TIMEOUT_MS)
    }

    @Test
    fun consecutiveZerosEndAfterBoundedTimeout() {
        val source = ScriptedReads(List(10_000) { 0 })
        var now = 0L
        var waits = 0
        val hopReader = reader(
            source = source,
            wait = { ms ->
                waits++
                now += ms
            },
            now = { now },
        )

        try {
            hopReader.readHop(ShortArray(1200))
            fail("expected repeated zeros to time out")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("no samples"))
        }

        assertEquals(PcmHopReader.DEFAULT_ZERO_READ_TIMEOUT_MS, now)
        assertEquals(200, waits)
        assertEquals(201, source.calls)
    }

    @Test
    fun negativeReadAfterCompletedHopFailsWithoutPaddingPartial() {
        val source = ScriptedReads(listOf(1200, 500, -6))
        val hopReader = reader(source)
        val buffer = ShortArray(1200)

        assertTrue(hopReader.readHop(buffer))
        assertEquals((0 until 1200).toList(), buffer.map { it.toInt() })

        try {
            hopReader.readHop(buffer)
            fail("expected AudioRecord error")
        } catch (e: IllegalStateException) {
            assertEquals("AudioRecord read error -6", e.message)
        }
        // The 500-sample tail was never submitted as a hop and the completed
        // first hop above remains intact.
        assertEquals(3, source.calls)
    }

    @Test
    fun negativeReadBeforeAnyDataFails() {
        val source = ScriptedReads(listOf(-3))
        val hopReader = reader(source)

        try {
            hopReader.readHop(ShortArray(1200))
            fail("expected AudioRecord error")
        } catch (e: IllegalStateException) {
            assertEquals("AudioRecord read error -3", e.message)
        }
        assertEquals(1, source.calls)
    }

    @Test
    fun stopDuringPartialHopDropsIncompleteTail() {
        val source = ScriptedReads(listOf(1200, 700, 0))
        var cancelled = false
        val hopReader = reader(
            source = source,
            cancelled = { cancelled },
            wait = { cancelled = true },
        )
        val buffer = ShortArray(1200)

        assertTrue(hopReader.readHop(buffer))
        assertEquals((0 until 1200).toList(), buffer.map { it.toInt() })

        assertFalse(hopReader.readHop(buffer))
        // 700 samples of the next hop were read, then zero + stop; they are
        // dropped rather than padded into a full analysis hop.
        assertEquals(3, source.calls)
    }

    @Test
    fun completedHopsStayVerifiableAsSplgAfterReadError() {
        val dir = File("build/tmp/c1-partial-reads-test").apply { mkdirs() }
        val file = File(dir, "hops-${System.nanoTime()}.splg")
        try {
            val source = ScriptedReads(listOf(1200, 1200, 300, -6))
            val hopReader = reader(source)
            val buffer = ShortArray(1200)
            val delivered = ArrayList<ShortArray>()
            val writer = SplgWriter(file = file, sampleRate = 48_000, blockFrames = 4096)
            try {
                while (delivered.size < 2) {
                    assertTrue(hopReader.readHop(buffer))
                    val hop = buffer.copyOf()
                    delivered += hop
                    writer.writePcm16(hop)
                }
                try {
                    hopReader.readHop(buffer)
                    fail("expected AudioRecord error")
                } catch (e: IllegalStateException) {
                    assertEquals("AudioRecord read error -6", e.message)
                }
            } finally {
                writer.close()
            }

            val readBack = ArrayList<Short>()
            SplgReader(file).use { reader ->
                while (true) {
                    val block = reader.readNext() ?: break
                    block.pcm16.forEach { readBack += it }
                }
            }
            assertEquals(2400, readBack.size)
            assertEquals((0 until 2400).map { it.toShort() }, readBack)
        } finally {
            file.delete()
        }
    }
}
