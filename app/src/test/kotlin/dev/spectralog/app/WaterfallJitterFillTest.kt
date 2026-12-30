package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * Regression coverage for the 5 s waterfall showing occasional dark bars.
 *
 * Analysis frame timestamps are wall-clock times sampled by the analysis loop
 * around a 25 ms hop, so they jitter (for example 0, 27, 49, 76, 101...).
 * A bucket near its end followed by a frame just after the next bucket starts
 * skips one bucket even though no audio was lost; at 5 s the finest level
 * (25 ms buckets, 200 rows) draws that empty bucket as a full background row.
 * Small jitter gaps are filled from the previous valid row; real gaps stay 0.
 */
class WaterfallJitterFillTest {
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

    private fun snapshot(history: WaterfallHistory, spanSeconds: Float = 5f): Pair<WaterfallSnapshot, ByteArray> {
        val out = ByteArray(width * rows)
        return history.snapshot(spanSeconds, out) to out
    }

    private fun rowOf(bytes: ByteArray, row: Int): ByteArray =
        bytes.copyOfRange(row * width, (row + 1) * width)

    private fun isBlankRow(bytes: ByteArray, row: Int): Boolean {
        val base = row * width
        for (i in 0 until width) {
            if (bytes[base + i].toInt() != 0) return false
        }
        return true
    }

    private fun toneColumn(history: WaterfallHistory): Int {
        val probe = ByteArray(width * rows)
        history.snapshot(5f, probe)
        val base = 0
        var best = 0
        for (i in 0 until width) {
            if ((probe[base + i].toInt() and 0xFF) > (probe[base + best].toInt() and 0xFF)) best = i
        }
        return best
    }

    /** Jittery 25 ms-ish timestamps that skip one bucket every few frames. */
    private val jitterTimestamps = longArrayOf(
        0, 27, 49, 76, 101, 127, 149, 176, 201, 227, 249, 276, 301, 327, 349, 376,
    )

    @Test
    fun jitterTimestampsDoNotProduceBlankRowsInFiveSecondSnapshot() {
        val history = newHistory()
        for (ts in jitterTimestamps) history.push(toneFrame(ts))

        val (snap, bytes) = snapshot(history, 5f)
        // Buckets covered: 0..15 from timestamps 0..376; no rows added for jitter.
        assertEquals(16, snap.shownRows)
        assertEquals(200, snap.visibleRows)
        for (row in 0 until snap.shownRows) {
            assertTrue("row $row must not be an empty background row", !isBlankRow(bytes, row))
        }
    }

    @Test
    fun jitterFilledBucketCopiesPreviousValidRow() {
        val history = newHistory()
        // 0 and 24 both land in bucket 0; 61 jumps to bucket 2, leaving bucket 1
        // empty. 61 - 24 = 37 ms, exactly the 1.5x jitter allowance for 25 ms.
        history.push(toneFrame(0L, db = -3f))
        history.push(toneFrame(24L, db = -6f))
        history.push(toneFrame(61L, db = -24f))

        val (snap, bytes) = snapshot(history, 5f)
        assertEquals(3, snap.shownRows)
        // Newest row (bucket 2) holds the new frame's level.
        val newest = rowOf(bytes, 0)
        val middle = rowOf(bytes, 1)
        val oldest = rowOf(bytes, 2)
        val col = toneColumn(history)
        val newestLevel = newest[col].toInt() and 0xFF
        val middleLevel = middle[col].toInt() and 0xFF
        val oldestLevel = oldest[col].toInt() and 0xFF
        assertTrue("newest frame must be the dimmer -24 dB tone", newestLevel < middleLevel)
        assertEquals("jitter-filled bucket must copy the previous bucket's max", middleLevel, oldestLevel)
        assertArrayEquals(
            "jitter-filled row must equal the previous valid row",
            oldest,
            middle,
        )
    }

    @Test
    fun gapJustAboveJitterAllowanceStaysEmpty() {
        val history = newHistory()
        // 62 - 24 = 38 ms > 37 ms allowance, so bucket 1 is real missing data.
        history.push(toneFrame(0L))
        history.push(toneFrame(24L))
        history.push(toneFrame(62L))

        val (snap, bytes) = snapshot(history, 5f)
        assertEquals(3, snap.shownRows)
        assertTrue("row for skipped bucket must stay empty", isBlankRow(bytes, 1))
        assertTrue("newest row must hold data", !isBlankRow(bytes, 0))
        assertTrue("previous bucket row must hold data", !isBlankRow(bytes, 2))
    }

    @Test
    fun realGapKeepsZeroRowsAtFiveAndOtherSpans() {
        val history = newHistory()
        history.push(toneFrame(0L))
        history.push(toneFrame(25L))
        history.push(toneFrame(50L))
        // 150 ms gap: five 25 ms buckets get no frame and must stay empty.
        history.push(toneFrame(200L))

        val (snap, bytes) = snapshot(history, 5f)
        assertEquals(9, snap.shownRows)
        for (row in 1..5) {
            assertTrue("real gap row $row must stay empty", isBlankRow(bytes, row))
        }
        for (row in listOf(0, 6, 7, 8)) {
            assertTrue("data row $row must not be empty", !isBlankRow(bytes, row))
        }
    }

    @Test
    fun jitterFillDoesNotChangeRowCountsOrBucketsAtOtherSpans() {
        val aligned = newHistory()
        val jitter = newHistory()
        val count = 600
        var ts = 0L
        for (i in 0 until count) {
            aligned.push(toneFrame(ts))
            ts += 25L
        }
        for (i in 0 until count) {
            jitter.push(toneFrame(jitterTimestampsBasedTimestamp(i)))
        }
        for (span in listOf(5f, 10f, 30f, 60f)) {
            val (alignedSnap, _) = snapshot(aligned, span)
            val (jitterSnap, _) = snapshot(jitter, span)
            assertEquals("shown rows must not depend on fill at span $span", alignedSnap.shownRows, jitterSnap.shownRows)
            assertEquals("visible rows must not depend on fill at span $span", alignedSnap.visibleRows, jitterSnap.visibleRows)
        }
        // 600 aligned frames = 15 s: 5 s shows 200 rows, 10 s shows 400 rows.
        assertEquals(200, snapshot(aligned, 5f).first.shownRows)
        assertEquals(400, snapshot(aligned, 10f).first.shownRows)
        // 30 s uses 100 ms buckets (150 buckets) and 60 s uses 200 ms buckets (75).
        assertEquals(150, snapshot(aligned, 30f).first.shownRows)
        assertEquals(75, snapshot(aligned, 60f).first.shownRows)
    }

    @Test
    fun largerBaseIntervalUsesProportionalJitterAllowance() {
        val history = newHistory()
        history.setInterval(50)
        // Allowance is 75 ms. Bucket 0 gets 0/48, bucket 2 gets 121 (gap 73 ms).
        history.push(toneFrame(0L))
        history.push(toneFrame(48L))
        history.push(toneFrame(121L))
        val (snap, bytes) = snapshot(history, 5f)
        assertEquals(3, snap.shownRows)
        assertTrue("jitter-filled row must not be empty", !isBlankRow(bytes, 1))
        // Same 73 ms gap is above the 25 ms allowance (37 ms).
        val fast = newHistory()
        fast.push(toneFrame(0L))
        fast.push(toneFrame(24L))
        fast.push(toneFrame(97L))
        val (fastSnap, fastBytes) = snapshot(fast, 5f)
        assertEquals(4, fastSnap.shownRows)
        assertTrue("real gap must stay empty at 25 ms base", isBlankRow(fastBytes, 1))
        assertTrue(isBlankRow(fastBytes, 2))
    }

    /** Repeats the 0,27,49,76,101 jitter pattern over [count] frames. */
    private fun jitterTimestampsBasedTimestamp(index: Int): Long {
        val cycle = index / 5
        val offset = index % 5
        val base = cycle * 125L // pattern spans ~125 ms
        return when (offset) {
            0 -> base
            1 -> base + 27
            2 -> base + 49
            3 -> base + 76
            else -> base + 101
        }
    }
}
