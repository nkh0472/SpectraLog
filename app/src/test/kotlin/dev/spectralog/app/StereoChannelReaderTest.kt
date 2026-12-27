package dev.spectralog.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * JVM tests for routing one logical channel of an interleaved stereo PCM16
 * stream into the unchanged mono stream consumed by analysis and recording.
 * Android delivers `AudioFormat.CHANNEL_IN_STEREO` frames as L, R, L, R...
 */
class StereoChannelReaderTest {
    private class ChunkSource(
        private val chunks: List<ShortArray>,
        private val maxPerCall: Int = Int.MAX_VALUE,
    ) : SampleSource {
        var calls = 0
        private var chunkIndex = 0
        private var position = 0

        override fun read(buffer: ShortArray, offset: Int, length: Int): Int {
            calls++
            while (chunkIndex < chunks.size && position >= chunks[chunkIndex].size) {
                chunkIndex++
                position = 0
            }
            if (chunkIndex >= chunks.size) return 0
            val chunk = chunks[chunkIndex]
            val count = minOf(length, maxPerCall, chunk.size - position)
            System.arraycopy(chunk, position, buffer, offset, count)
            position += count
            return count
        }
    }

    private fun shortArrayOf(vararg values: Int): ShortArray =
        ShortArray(values.size) { values[it].toShort() }

    private fun stereoFrames(frames: Int): ShortArray =
        ShortArray(frames * 2) { index ->
            val frame = index / 2
            if (index % 2 == 0) frame.toShort() else (1000 + frame).toShort()
        }

    @Test
    fun leftChannelSelectsEvenInterleavedSamplesAndRightSelectsOdd() {
        val frames = 8
        val interleaved = stereoFrames(frames)
        val leftReader = StereoChannelReader(
            ChunkSource(listOf(interleaved.copyOf())),
            InputChannel.LEFT,
        )
        val rightReader = StereoChannelReader(
            ChunkSource(listOf(interleaved.copyOf())),
            InputChannel.RIGHT,
        )
        val left = ShortArray(frames)
        val right = ShortArray(frames)
        assertEquals(frames, leftReader.read(left, 0, frames))
        assertEquals(frames, rightReader.read(right, 0, frames))
        assertArrayEquals(ShortArray(frames) { it.toShort() }, left)
        assertArrayEquals(ShortArray(frames) { (1000 + it).toShort() }, right)
    }

    @Test
    fun honorsOffsetAndLengthWithoutTouchingSurroundingSamples() {
        val frames = 5
        val interleaved = stereoFrames(frames)
        val reader = StereoChannelReader(
            ChunkSource(listOf(interleaved)),
            InputChannel.RIGHT,
        )
        val target = ShortArray(9) { -1 }
        assertEquals(5, reader.read(target, 3, 5))
        assertEquals(-1, target[2].toInt())
        assertEquals(-1, target[8].toInt())
        assertArrayEquals(
            shortArrayOf(1000, 1001, 1002, 1003, 1004),
            target.copyOfRange(3, 8),
        )
    }

    @Test
    fun oddTrailingSampleIsKeptUntilTheFrameCompletesAcrossReads() {
        // Three frames split as [L0] [R0 L1] [R1 L2] [R2]. The platform may
        // split a stereo frame across two AudioRecord.read calls.
        val leftReader = StereoChannelReader(
            ChunkSource(
                listOf(
                    shortArrayOf(10),
                    shortArrayOf(11, 20),
                    shortArrayOf(21, 30),
                    shortArrayOf(31),
                ),
            ),
            InputChannel.LEFT,
        )
        val out = ShortArray(3)
        assertEquals(3, leftReader.read(out, 0, 3))
        assertArrayEquals(shortArrayOf(10, 20, 30), out)

        val rightReader = StereoChannelReader(
            ChunkSource(
                listOf(
                    shortArrayOf(10),
                    shortArrayOf(11, 20),
                    shortArrayOf(21, 30),
                    shortArrayOf(31),
                ),
            ),
            InputChannel.RIGHT,
        )
        val right = ShortArray(3)
        assertEquals(3, rightReader.read(right, 0, 3))
        assertArrayEquals(shortArrayOf(11, 21, 31), right)
    }

    @Test
    fun worksAcrossManySmallChunksAndCallsWithOneSampleRequests() {
        val frames = 12
        val interleaved = stereoFrames(frames)
        val chunks = interleaved.toList().chunked(1).map { it.toShortArray() }
        val reader = StereoChannelReader(ChunkSource(chunks), InputChannel.RIGHT)
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            assertEquals(1, reader.read(out, i, 1))
        }
        assertArrayEquals(ShortArray(frames) { (1000 + it).toShort() }, out)
    }

    @Test
    fun zeroReadReportsNothingAndDoesNotLoopForever() {
        val reader = StereoChannelReader(ChunkSource(emptyList()), InputChannel.LEFT)
        val out = ShortArray(4)
        assertEquals(0, reader.read(out, 0, 4))
    }

    @Test
    fun negativeErrorIsReturnedDirectlyWhenNothingWasWritten() {
        val reader = StereoChannelReader(
            SampleSource { _, _, _ -> -3 },
            InputChannel.LEFT,
        )
        assertEquals(-3, reader.read(ShortArray(4), 0, 4))
    }

    @Test
    fun errorAfterPartialOutputReturnsAlreadyWrittenSamples() {
        var calls = 0
        val source = SampleSource { buffer, _, length ->
            calls++
            if (calls == 1) {
                // One complete frame, then the next read fails.
                val requested = minOf(length, 2)
                if (requested >= 2) {
                    buffer[0] = 7
                    buffer[1] = 8
                    2
                } else {
                    1.also { buffer[0] = 7 }
                }
            } else {
                -5
            }
        }
        val reader = StereoChannelReader(source, InputChannel.LEFT)
        val out = ShortArray(4)
        // Request 4 mono samples: first raw read returns 2 (one frame), next fails.
        assertEquals(1, reader.read(out, 0, 4))
        assertEquals(7, out[0].toInt())
    }

    @Test
    fun zeroLengthReadIsANoOp() {
        val source = ChunkSource(listOf(shortArrayOf(1, 2)))
        val reader = StereoChannelReader(source, InputChannel.LEFT)
        assertEquals(0, reader.read(ShortArray(2), 1, 0))
        assertEquals(0, source.calls)
    }

    @Test
    fun monoSelectionIsRejectedByStereoReader() {
        try {
            StereoChannelReader(SampleSource { _, _, _ -> 0 }, InputChannel.MONO)
            fail("MONO needs no deinterleaving")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun invalidRangeIsRejected() {
        val reader = StereoChannelReader(SampleSource { _, _, _ -> 0 }, InputChannel.LEFT)
        for ((offset, length) in listOf(-1 to 1, 0 to -1, 2 to 3)) {
            try {
                reader.read(ShortArray(4), offset, length)
                fail("range $offset/$length must fail")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun selectedChannelFlowsThroughPcmHopReaderAsUnchangedMonoHops() {
        val hop = 16
        val frames = hop * 3
        val interleaved = stereoFrames(frames)
        val stereo = StereoChannelReader(
            ChunkSource(interleaved.toList().chunked(7).map { it.toShortArray() }),
            InputChannel.RIGHT,
        )
        // PcmHopReader loops until it has exactly one hop; the stereo reader
        // returns at most what is requested, so partial raw reads accumulate.
        val pcm = PcmHopReader(
            hop = hop,
            read = { buffer, offset, length -> stereo.read(buffer, offset, length) },
            isCancelled = { false },
        )
        val hopBuffer = ShortArray(hop)
        val observed = mutableListOf<Short>()
        repeat(3) {
            assertTrue(pcm.readHop(hopBuffer))
            observed += hopBuffer.toList()
        }
        assertArrayEquals(ShortArray(frames) { (1000 + it).toShort() }, observed.toShortArray())
        // The mono analysis stream is exactly one sample per frame.
        assertEquals(frames, observed.size)
        assertFalse(observed.isEmpty())
    }
}
