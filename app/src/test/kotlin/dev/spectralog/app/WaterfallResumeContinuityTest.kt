package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * Regression coverage for retaining the waterfall across pause/resume (#10).
 * A resumed monitoring session restarts its elapsed-time clock, so the pause
 * must not be painted as a long empty band between the preserved rows and the
 * new ones.
 */
class WaterfallResumeContinuityTest {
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

    private fun snapshot(history: WaterfallHistory, spanSeconds: Float): Pair<WaterfallSnapshot, ByteArray> {
        val out = ByteArray(width * rows)
        return history.snapshot(spanSeconds, out) to out
    }

    private fun rowOf(bytes: ByteArray, row: Int): ByteArray =
        bytes.copyOfRange(row * width, (row + 1) * width)

    @Test
    fun shortSpanResumeKeepsRowsAndAppendsWithoutPauseGap() {
        val history = newHistory()
        var ts = 1000L
        repeat(8) {
            history.push(toneFrame(ts))
            ts += 25L
        }
        val (before, beforeBytes) = snapshot(history, 5f)
        assertEquals(8, before.shownRows)

        history.continueAfterGap()
        history.push(toneFrame(ts + 30_000L))
        history.push(toneFrame(ts + 30_025L))

        val (after, afterBytes) = snapshot(history, 5f)
        assertEquals("resumed frames must add rows directly after the retained ones", 10, after.shownRows)
        for (row in 0 until 8) {
            assertArrayEquals(
                "retained row $row must stay intact below the two new rows",
                rowOf(beforeBytes, row),
                rowOf(afterBytes, row + 2),
            )
        }
    }

    @Test
    fun longSpanResumeDoesNotInsertEmptyRowsForThePause() {
        val history = newHistory()
        var ts = 1000L
        repeat(10) {
            history.push(toneFrame(ts))
            ts += 100L
        }
        val (before, beforeBytes) = snapshot(history, 30f)
        assertEquals(10, before.shownRows)

        history.continueAfterGap()
        // 20 s pause, then a frame that lands in the same 100 ms row as the
        // last retained frame, followed by one that opens a new row.
        history.push(toneFrame(ts + 20_000L, db = -6f))
        history.push(toneFrame(ts + 20_100L, db = -6f))

        val (after, afterBytes) = snapshot(history, 30f)
        assertEquals(
            "only one new visible row is expected; the pause must not add 200 empty rows",
            11,
            after.shownRows,
        )
        for (row in 0 until 10) {
            assertArrayEquals(
                "retained row $row must survive below the newest merged row",
                rowOf(beforeBytes, row),
                rowOf(afterBytes, row + 1),
            )
        }
    }

    @Test
    fun clearAndFrequencyMappingInvalidationDropPendingContinuation() {
        val history = newHistory()
        repeat(4) { history.push(toneFrame(1000L + it * 25L)) }
        history.continueAfterGap()
        history.clear()
        history.push(toneFrame(60_000L))
        val (afterClear, _) = snapshot(history, 5f)
        assertEquals("cleared history must not inherit the paused timeline", 1, afterClear.shownRows)

        repeat(4) { history.push(toneFrame(60_100L + it * 25L)) }
        history.continueAfterGap()
        val invalidated = history.setDisplayMap(defaultMap.copy(logScale = false))
        assertTrue("frequency-mapping change must discard old rows", invalidated)
        history.push(toneFrame(120_000L))
        val (afterInvalidation, _) = snapshot(history, 5f)
        assertEquals("frequency-mapping change must start a fresh history", 1, afterInvalidation.shownRows)
    }

    @Test
    fun continueOnEmptyHistoryIsHarmless() {
        val history = newHistory()
        history.continueAfterGap()
        history.push(toneFrame(5_000L))
        history.push(toneFrame(5_025L))
        val (snap, _) = snapshot(history, 5f)
        assertEquals(2, snap.shownRows)
    }
}
