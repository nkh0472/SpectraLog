package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Regression coverage for U2: stored waterfall rows are frequency columns of
 * the mapping that produced them, so a horizontal (log/linear, minHz, maxHz)
 * change must drop them instead of reinterpreting them under the new axis.
 * Vertical dB changes, palette changes and time-span changes keep the history.
 *
 * Both WaterfallCanvasView and WaterfallGlView delegate their map/history
 * handling to WaterfallHistory, so these tests cover the shared invalidation
 * logic used by both rendering paths. Actual Canvas/GL drawing still needs
 * device validation.
 */
class WaterfallAlignmentTest {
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

    private fun toneFrame(timestampMs: Long): SpectrumFrame {
        val bins = FloatArray(fftSize / 2 + 1) { -120f }
        val toneBin = (toneHz * fftSize / sampleRate).roundToInt()
        bins[toneBin] = 0f
        return SpectrumFrame(sampleRate, fftSize, bins, timestampMs)
    }

    private fun toneFrequency(): Float {
        val toneBin = (toneHz * fftSize / sampleRate).roundToInt()
        return toneFrame(0L).frequencyOfBin(toneBin)
    }

    private fun snapshot(history: WaterfallHistory, spanSeconds: Float = 5f): SnapshotResult {
        val out = ByteArray(width * rows)
        val snap = history.snapshot(spanSeconds, out)
        return SnapshotResult(snap, out)
    }

    private data class SnapshotResult(val snapshot: WaterfallSnapshot, val bytes: ByteArray)

    private fun peakColumn(row: ByteArray, offset: Int = 0, count: Int = width): Int {
        var best = 0
        var bestValue = -1
        for (i in 0 until count) {
            val value = row[offset + i].toInt() and 0xFF
            if (value > bestValue) {
                bestValue = value
                best = i
            }
        }
        return best
    }

    private fun peakColumn(values: FloatArray): Int {
        var best = 0
        var bestValue = Float.NEGATIVE_INFINITY
        for (i in values.indices) {
            if (values[i] > bestValue) {
                bestValue = values[i]
                best = i
            }
        }
        return best
    }

    @Test
    fun horizontalMapChangeInvalidatesOldRowsAndReportsLossOnce() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        history.push(toneFrame(0L))
        assertEquals(1, snapshot(history).snapshot.shownRows)

        val zoomed = defaultMap.copy(minHz = 100f, maxHz = 10_000f)
        assertTrue("rows under the old axis must be reported as discarded", history.setDisplayMap(zoomed))
        assertEquals(
            "old rows must not be reinterpreted under the new frequency axis",
            0,
            snapshot(history).snapshot.shownRows,
        )

        // Repeated updates while the history is already empty are cheap no-ops
        // for the caller (no new loss to explain).
        assertFalse(history.setDisplayMap(zoomed.copy(maxHz = 9_000f)))
        assertFalse(history.setDisplayMap(zoomed.copy(maxHz = 9_000f)))

        history.push(toneFrame(25L))
        assertEquals(1, snapshot(history).snapshot.shownRows)
    }

    @Test
    fun verticalDbPaletteAndSpanChangesPreserveHistory() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        for (i in 0 until 4) history.push(toneFrame(i * 25L))
        val before = snapshot(history, 5f)
        assertEquals(4, before.snapshot.shownRows)

        assertFalse(history.setDisplayMap(defaultMap.copy(topDb = 20f, bottomDb = -40f)))
        val afterDb = snapshot(history, 5f)
        assertEquals(4, afterDb.snapshot.shownRows)
        assertArrayEquals(before.bytes, afterDb.bytes)

        assertFalse(history.setDisplayMap(defaultMap))
        assertEquals(4, snapshot(history, 5f).snapshot.shownRows)

        // Time-span changes only choose another aggregation level; they never
        // invalidate rows.
        val widerSpan = snapshot(history, 30f)
        assertTrue(widerSpan.snapshot.shownRows > 0)
        val backToFiveSeconds = snapshot(history, 5f)
        assertEquals(4, backToFiveSeconds.snapshot.shownRows)
        assertArrayEquals(before.bytes, backToFiveSeconds.bytes)
    }

    @Test
    fun emptyHistoryDoesNotReportHistoryLoss() {
        val history = WaterfallHistory()
        val zoomed = defaultMap.copy(minHz = 100f, maxHz = 10_000f)
        assertFalse(history.setDisplayMap(zoomed))
        assertFalse(history.setDisplayMap(zoomed))
        assertFalse(
            history.setDisplayMap(zoomed.copy(topDb = 5f, bottomDb = -50f)),
        )
        assertEquals(0, snapshot(history).snapshot.shownRows)
    }

    @Test
    fun horizontalChangeDiscardsWarmBackgroundAndWarmsUpUnderNewMap() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        repeat(16) { history.push(toneFrame(it * 25L)) }
        assertTrue(
            "background cache should exist after 16 observations",
            history.copyBackground(FloatArray(width)),
        )

        val newMap = DisplayMap(
            logScale = false,
            minHz = 100f,
            maxHz = 8_000f,
            topDb = 0f,
            bottomDb = -120f,
        )
        assertTrue(history.setDisplayMap(newMap))
        assertFalse(
            "background estimated under the old axis must not be shown",
            history.copyBackground(FloatArray(width)),
        )
        assertEquals(0, snapshot(history).snapshot.shownRows)

        // The estimator reset is applied lazily on the next frame and the
        // cadence restarts, so a full 16-observation warm-up is required.
        history.push(toneFrame(10_000L))
        assertFalse(history.copyBackground(FloatArray(width)))
        repeat(14) { history.push(toneFrame(10_025L + it * 25L)) }
        assertFalse(history.copyBackground(FloatArray(width)))
        history.push(toneFrame(10_375L))

        val background = FloatArray(width)
        assertTrue(history.copyBackground(background))
        val expectedColumn = floor(newMap.frequencyToX(toneFrequency()) * width).toInt()
        assertEquals(
            "warmed background must place the tone using the new frequency axis",
            expectedColumn,
            peakColumn(background),
        )
    }

    @Test
    fun verticalMapChangePreservesWarmBackgroundAndRows() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        repeat(16) { history.push(toneFrame(it * 25L)) }
        assertTrue(history.copyBackground(FloatArray(width)))

        assertFalse(history.setDisplayMap(defaultMap.copy(topDb = 10f, bottomDb = -80f)))
        assertTrue(
            "dB remapping keeps the background estimate",
            history.copyBackground(FloatArray(width)),
        )
        assertEquals(16, snapshot(history).snapshot.shownRows)
    }

    @Test
    fun newRowsAfterMapChangeAlignWithDisplayMapCursorColumn() {
        val history = WaterfallHistory()
        val tone = toneFrame(0L)
        val peakHz = tone.frequencyOfBin((toneHz * fftSize / sampleRate).roundToInt())
        val oldColumn = floor(defaultMap.frequencyToX(peakHz) * width).toInt()

        history.setDisplayMap(defaultMap)
        history.push(tone)
        val old = snapshot(history)
        assertEquals(1, old.snapshot.shownRows)
        assertEquals(oldColumn, peakColumn(old.bytes))

        val targets = listOf(
            defaultMap.copy(logScale = false, minHz = 100f, maxHz = 8_000f),
            defaultMap.copy(minHz = 200f, maxHz = 5_000f),
            defaultMap.copy(logScale = false, minHz = 500f, maxHz = 4_000f),
        )
        for ((index, target) in targets.withIndex()) {
            assertTrue(history.setDisplayMap(target))
            assertEquals(0, snapshot(history).snapshot.shownRows)

            history.push(toneFrame(1_000L + index * 25L))
            val snap = snapshot(history)
            assertEquals(1, snap.snapshot.shownRows)
            val expectedColumn = floor(target.frequencyToX(peakHz) * width).toInt()
            assertEquals(
                "new row must place the tone where the cursor axis (frequencyToX) puts it",
                expectedColumn,
                peakColumn(snap.bytes),
            )
            val level = snap.bytes[expectedColumn].toInt() and 0xFF
            assertEquals(255, level)
            assertTrue("old column must no longer carry the peak", oldColumn != expectedColumn)
            assertTrue((snap.bytes[oldColumn].toInt() and 0xFF) < level)
        }
    }

    @Test
    fun frequencyMappingChangeDetectsOnlyHorizontalAxis() {
        val base = defaultMap
        assertFalse(waterfallFrequencyMappingChanged(base, base))
        assertFalse(waterfallFrequencyMappingChanged(base, base.copy(topDb = 15f, bottomDb = -60f)))
        assertFalse(waterfallFrequencyMappingChanged(base, base.copy(minHz = base.minHz + 0.001f)))
        assertFalse(waterfallFrequencyMappingChanged(base, base.copy(maxHz = base.maxHz - 0.001f)))
        assertTrue(waterfallFrequencyMappingChanged(base, base.copy(minHz = base.minHz + 0.02f)))
        assertTrue(waterfallFrequencyMappingChanged(base, base.copy(maxHz = base.maxHz - 0.02f)))
        assertTrue(waterfallFrequencyMappingChanged(base, base.copy(logScale = false)))
        assertTrue(
            waterfallFrequencyMappingChanged(
                base,
                base.copy(minHz = 30f, topDb = 20f, bottomDb = -40f),
            ),
        )
    }

    @Test
    fun continuousGestureLossIsReportedButNoticeIsCoalesced() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        history.push(toneFrame(0L))

        val gate = WaterfallHistoryNoticeGate(minIntervalMs = 2_000L)
        var notices = 0
        var nowMs = 1_000L
        fun moveTo(map: DisplayMap) {
            if (history.setDisplayMap(map) && gate.shouldShow(nowMs)) notices++
        }

        // First horizontal move discards the row pushed before the gesture.
        moveTo(defaultMap.copy(minHz = 50f))
        assertEquals(1, notices)

        // Each frame arriving mid-gesture is stored under the current axis and
        // dropped by the next move, but the notice is not repeated per event.
        history.push(toneFrame(25L))
        nowMs += 20L
        moveTo(defaultMap.copy(minHz = 100f))
        history.push(toneFrame(50L))
        nowMs += 20L
        moveTo(defaultMap.copy(minHz = 200f))
        assertEquals(1, notices)
        assertEquals(0, snapshot(history).snapshot.shownRows)

        // Once the coalescing interval has passed, a new loss is explained again.
        history.push(toneFrame(75L))
        nowMs += 2_000L
        moveTo(defaultMap.copy(minHz = 300f))
        assertEquals(2, notices)

        // Moves that do not have any rows to discard are not reported.
        assertFalse(history.setDisplayMap(defaultMap.copy(minHz = 400f)))
        assertEquals(2, notices)
    }

    @Test
    fun resetAndLogLinearSwitchInvalidateOnlyWhenHorizontalAxisMoves() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        history.push(toneFrame(0L))

        // Double-tap after a dB-only zoom: horizontal axis unchanged, so the
        // reset keeps the history and no loss is reported.
        val dbZoomed = defaultMap.copy(topDb = 20f, bottomDb = -40f)
        assertFalse(history.setDisplayMap(dbZoomed))
        assertFalse(history.setDisplayMap(defaultMap))
        assertEquals(1, snapshot(history).snapshot.shownRows)

        // Switching log/linear changes the horizontal axis.
        val linear = defaultMap.copy(logScale = false)
        assertTrue(history.setDisplayMap(linear))
        assertEquals(0, snapshot(history).snapshot.shownRows)
        history.push(toneFrame(25L))
        assertEquals(1, snapshot(history).snapshot.shownRows)

        // Gesture cancellation keeps the axis already applied; new rows must
        // then agree with that axis (no rollback of the waterfall mapping).
        val cancelledFinalMap = linear.copy(minHz = 100f, maxHz = 10_000f)
        assertTrue(history.setDisplayMap(cancelledFinalMap))
        history.push(toneFrame(50L))
        val snap = snapshot(history)
        assertEquals(1, snap.snapshot.shownRows)
        val expected = floor(cancelledFinalMap.frequencyToX(toneFrequency()) * width).toInt()
        assertEquals(expected, peakColumn(snap.bytes))
    }
}
