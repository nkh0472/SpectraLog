package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * Regression coverage for TODO UX-5: changing the analysis interval rewrites
 * the waterfall time-bucket duration but must keep the already recorded rows
 * (and the next frame must continue the existing history instead of resetting
 * the pyramid). Frequency-axis changes and explicit clears keep their previous
 * invalidation semantics.
 */
class WaterfallHistoryIntervalTest {
    private val width = 512
    private val rows = 512
    private val sampleRate = 48_000
    private val fftSize = 4096
    private val toneHz = 1_000f
    private val defaultMap = DisplayMap(
        logScale = true,
        minHz = 20f,
        maxHz = 24_000f,
        topDb = 0f,
        bottomDb = -120f,
    )

    private fun toneFrame(timestampMs: Long, db: Float = 0f): SpectrumFrame {
        val bins = FloatArray(fftSize / 2 + 1) { -120f }
        val toneBin = (toneHz * fftSize / sampleRate).roundToInt()
        bins[toneBin] = db
        return SpectrumFrame(sampleRate, fftSize, bins, timestampMs)
    }

    private fun newHistory(): WaterfallHistory {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        return history
    }

    private fun snapshotBytes(history: WaterfallHistory, spanSeconds: Float = 5f): Pair<WaterfallSnapshot, ByteArray> {
        val out = ByteArray(width * rows)
        val snap = history.snapshot(spanSeconds, out)
        return snap to out
    }

    private fun rowOf(bytes: ByteArray, row: Int): ByteArray =
        bytes.copyOfRange(row * width, (row + 1) * width)

    @Test
    fun intervalChangeKeepsExistingRows() {
        val history = newHistory()
        var ts = 1000L
        repeat(6) {
            history.push(toneFrame(ts))
            ts += 25L
        }
        val (before, beforeBytes) = snapshotBytes(history)
        assertEquals(6, before.shownRows)

        history.setInterval(50)

        val (after, afterBytes) = snapshotBytes(history)
        assertEquals("history rows must survive the interval change", 6, after.shownRows)
        for (row in 0 until 6) {
            assertArrayEquals(
                "row $row content must be preserved after interval change",
                rowOf(beforeBytes, row),
                rowOf(afterBytes, row),
            )
        }
        // The finest level now represents 50 ms buckets.
        assertEquals(100, after.visibleRows)
    }

    @Test
    fun nextFrameAfterIntervalChangeContinuesHistory() {
        val history = newHistory()
        var ts = 1000L
        repeat(6) {
            history.push(toneFrame(ts))
            ts += 25L
        }
        val (_, beforeBytes) = snapshotBytes(history)

        history.setInterval(50)
        // Next frame lands in a new 50 ms bucket (1175 / 50 != 1125 / 50).
        history.push(toneFrame(1175L))

        val (after, afterBytes) = snapshotBytes(history)
        assertEquals("a new bucket adds one row on top of the old history", 7, after.shownRows)
        for (row in 0 until 6) {
            assertArrayEquals(
                "old row $row must shift down by one after the new frame",
                rowOf(beforeBytes, row),
                rowOf(afterBytes, row + 1),
            )
        }
    }

    @Test
    fun frameInSameRebasedBucketMergesWithoutNewRow() {
        val history = newHistory()
        var ts = 1000L
        repeat(6) {
            history.push(toneFrame(ts))
            ts += 25L
        }
        val (_, beforeBytes) = snapshotBytes(history)

        history.setInterval(50)
        // Same 50 ms bucket as the last stored row (1125 / 50 == 1140 / 50).
        history.push(toneFrame(1140L, db = -6f))

        val (after, afterBytes) = snapshotBytes(history)
        assertEquals("same bucket must merge into the newest row", 6, after.shownRows)
        for (row in 1 until 6) {
            assertArrayEquals(
                "older row $row must stay unchanged",
                rowOf(beforeBytes, row),
                rowOf(afterBytes, row),
            )
        }
    }

    @Test
    fun intervalChangeRepeatedlyKeepsHistory() {
        val history = newHistory()
        var ts = 1000L
        repeat(4) {
            history.push(toneFrame(ts))
            ts += 25L
        }
        history.setInterval(10)
        history.setInterval(100)
        history.setInterval(25)
        val (snap, _) = snapshotBytes(history)
        assertEquals(4, snap.shownRows)
    }

    @Test
    fun clearResetsHistoryAndIntervalChangeDoesNotResurrectIt() {
        val history = newHistory()
        repeat(4) { history.push(toneFrame(1000L + it * 25L)) }
        history.clear()
        history.setInterval(50)
        val (snap, _) = snapshotBytes(history)
        assertEquals(0, snap.shownRows)
        // A fresh push after clear starts a brand-new history.
        history.push(toneFrame(2000L))
        val (after) = snapshotBytes(history)
        assertEquals(1, after.shownRows)
    }

    @Test
    fun frequencyMappingChangeStillClearsHistoryAfterIntervalChange() {
        val history = newHistory()
        repeat(4) { history.push(toneFrame(1000L + it * 25L)) }
        history.setInterval(50)

        val invalidated = history.setDisplayMap(defaultMap.copy(logScale = false))

        assertTrue("horizontal mapping change must discard old rows", invalidated)
        val (snap, _) = snapshotBytes(history)
        assertEquals(0, snap.shownRows)
        // Re-basing on interval change must not bring invalidated rows back.
        history.setInterval(25)
        val (afterInterval) = snapshotBytes(history)
        assertEquals(0, afterInterval.shownRows)
    }

    @Test
    fun dbRangeChangeStillKeepsHistory() {
        val history = newHistory()
        repeat(4) { history.push(toneFrame(1000L + it * 25L)) }
        history.setInterval(50)

        val invalidated = history.setDisplayMap(defaultMap.copy(topDb = -10f, bottomDb = -100f))

        assertFalse("vertical dB change must not discard rows", invalidated)
        val (snap, _) = snapshotBytes(history)
        assertEquals(4, snap.shownRows)
    }
}
