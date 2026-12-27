package dev.spectralog.app

import dev.spectralog.core.format.SplgWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * Covers the frame-level seek layer over the non-seekable SPLG reader (#25):
 * forward seeks skip blocks, backward seeks reopen the reader, and damaged
 * tails surface through the reader error without losing earlier frames.
 */
class ReplayCursorTest {
    private fun writeFile(frames: Int, blockFrames: Int = 1024, rate: Int = 48_000): File {
        val dir = File("build/tmp/replay-cursor-test").apply { mkdirs() }
        val file = File(dir, "cursor-${System.nanoTime()}.splg")
        val writer = SplgWriter(file = file, sampleRate = rate, blockFrames = blockFrames)
        try {
            val data = ShortArray(frames) { i -> (i % 30_000).toShort() }
            writer.writePcm16(data, 0, data.size)
        } finally {
            writer.close()
        }
        return file
    }

    private fun readAll(cursor: ReplayCursor, chunk: Int = 1000): List<Short> {
        val out = ArrayList<Short>()
        val buffer = ShortArray(chunk)
        while (true) {
            val n = cursor.readFrames(buffer, 0, chunk)
            if (n <= 0) break
            for (i in 0 until n) out.add(buffer[i])
        }
        return out
    }

    @Test
    fun readsAcrossBlocksAndTracksPosition() {
        val file = writeFile(5000)
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            assertEquals(48_000, cursor.rate)
            assertTrue(cursor.isOpen)
            val first = ShortArray(700)
            assertEquals(700, cursor.readFrames(first, 0, 700))
            assertEquals(700L, cursor.positionFrames)
            assertEquals(0, first[0].toInt())
            assertEquals(699, first[699].toInt())

            val rest = ShortArray(5000)
            var read = 0
            while (true) {
                val n = cursor.readFrames(rest, read, minOf(1000, rest.size - read))
                if (n <= 0) break
                read += n
            }
            assertEquals(4300, read)
            assertEquals(700, rest[0].toInt())
            assertEquals(4999, rest[read - 1].toInt())
            assertEquals(5000L, cursor.positionFrames)
            assertEquals(0, cursor.readFrames(ShortArray(10), 0, 10))
            assertNull(cursor.error)
        } finally {
            cursor.close()
        }
    }

    @Test
    fun forwardSeekSkipsBlocksWithoutDecodingAndReadsTargetFrames() {
        val file = writeFile(5000)
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            assertTrue(cursor.seekTo(3500))
            assertTrue(cursor.isOpen)
            assertEquals(3500L, cursor.positionFrames)
            val buffer = ShortArray(10)
            assertEquals(10, cursor.readFrames(buffer, 0, 10))
            assertEquals(3500, buffer[0].toInt())
            assertEquals(3509, buffer[9].toInt())
            assertEquals(3510L, cursor.positionFrames)
        } finally {
            cursor.close()
        }
    }

    @Test
    fun backwardSeekReopensReaderAndReadsEarlierFrames() {
        val file = writeFile(5000)
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            val skipped = ShortArray(4000)
            assertEquals(4000, cursor.readFrames(skipped, 0, 4000))
            assertTrue(cursor.seekTo(1234))
            assertEquals(1234L, cursor.positionFrames)
            val buffer = ShortArray(10)
            assertEquals(10, cursor.readFrames(buffer, 0, 10))
            assertEquals(1234, buffer[0].toInt())
            assertEquals(1243, buffer[9].toInt())
        } finally {
            cursor.close()
        }
    }

    @Test
    fun seekBeyondEndClampsToAvailableFrames() {
        val file = writeFile(5000)
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            assertTrue(cursor.seekTo(999_999))
            assertEquals(5000L, cursor.positionFrames)
            assertEquals(0, cursor.readFrames(ShortArray(10), 0, 10))
        } finally {
            cursor.close()
        }
    }

    @Test
    fun seekToZeroReopensAfterReading() {
        val file = writeFile(5000)
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            assertEquals(100, cursor.readFrames(ShortArray(100), 0, 100))
            assertTrue(cursor.seekTo(0))
            assertEquals(0L, cursor.positionFrames)
            val buffer = ShortArray(5)
            assertEquals(5, cursor.readFrames(buffer, 0, 5))
            assertEquals(0, buffer[0].toInt())
            assertEquals(4, buffer[4].toInt())
        } finally {
            cursor.close()
        }
    }

    @Test
    fun negativeSeekTargetsClampToZero() {
        val file = writeFile(500)
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            assertEquals(100, cursor.readFrames(ShortArray(100), 0, 100))
            assertTrue(cursor.seekTo(-50))
            assertEquals(0L, cursor.positionFrames)
        } finally {
            cursor.close()
        }
    }

    @Test
    fun cancelledForwardSeekAbortsWithoutMoving() {
        val file = writeFile(5000)
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            assertFalse(cursor.seekTo(4000) { true })
            assertEquals(0L, cursor.positionFrames)
        } finally {
            cursor.close()
        }
    }

    @Test
    fun truncatedPayloadStopsAtLastCompleteBlockAndReportsError() {
        val file = writeFile(5000)
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 200) }
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            val frames = readAll(cursor)
            assertEquals(4096, frames.size)
            assertEquals(4095, frames.last().toInt())
            assertNotNull(cursor.error)
        } finally {
            cursor.close()
        }
    }

    @Test
    fun truncatedEndMarkerStillYieldsAllFramesButReportsError() {
        val file = writeFile(5000)
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 4) }
        val cursor = ReplayCursor(file)
        cursor.open()
        try {
            val frames = readAll(cursor)
            assertEquals(5000, frames.size)
            assertEquals(4999, frames.last().toInt())
            assertNotNull(cursor.error)
        } finally {
            cursor.close()
        }
    }

    @Test
    fun rateIsAvailableOnlyAfterOpenAndCloseResetsState() {
        val file = writeFile(100, rate = 16_000)
        val cursor = ReplayCursor(file)
        assertEquals(0, cursor.rate)
        assertFalse(cursor.isOpen)
        cursor.open()
        try {
            assertEquals(16_000, cursor.rate)
            assertTrue(cursor.isOpen)
        } finally {
            cursor.close()
        }
        assertFalse(cursor.isOpen)
        assertEquals(0L, cursor.positionFrames)
        assertEquals(0, cursor.readFrames(ShortArray(10), 0, 10))
    }
}
