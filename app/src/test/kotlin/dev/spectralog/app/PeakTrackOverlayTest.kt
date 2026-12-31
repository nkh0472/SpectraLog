package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM coverage for mapping the track trail onto the waterfall overlay: the newest waterfall
 * row (anchor) is the top edge, a sample one full span older is the bottom edge, and trail points
 * are projected with the same frequency map (DisplayMap) as the waterfall's frequency axis.
 */
class PeakTrackOverlayTest {
    private companion object {
        const val ANCHOR_MS = 1_000_000L
        const val HEIGHT = 600f
        const val SPAN_SECONDS = 30f
    }

    @Test
    fun newestSampleIsAtTheTopAndOneSpanOldIsAtTheBottom() {
        assertEquals(0f, TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS, SPAN_SECONDS, HEIGHT), 0.001f)
        assertEquals(HEIGHT / 2f, TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 15_000L, SPAN_SECONDS, HEIGHT), 0.001f)
        assertEquals(HEIGHT, TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 30_000L, SPAN_SECONDS, HEIGHT), 0.001f)
        // One sample interval (25 ms) is a small fraction of the span.
        assertEquals(HEIGHT * 25f / 30_000f, TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 25L, SPAN_SECONDS, HEIGHT), 0.001f)
    }

    @Test
    fun otherSpansScaleTheSameWay() {
        // 5 s span: 25 ms old is near the top; 60 s span: 1 s old is near the top.
        assertEquals(HEIGHT * 25f / 5_000f, TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 25L, 5f, HEIGHT), 0.001f)
        assertEquals(HEIGHT * 1f / 60f, TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 1_000L, 60f, HEIGHT), 0.001f)
        // Samples older than the span fall below the bottom edge and are clipped.
        val older = TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 90_000L, 60f, HEIGHT)
        assertTrue(older > HEIGHT)
    }

    @Test
    fun unusableArgumentsAndFutureSamplesHaveNoPosition() {
        assertTrue(TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 1_000L, 0f, HEIGHT).isNaN())
        assertTrue(TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 1_000L, -5f, HEIGHT).isNaN())
        assertTrue(TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 1_000L, Float.NaN, HEIGHT).isNaN())
        assertTrue(TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 1_000L, SPAN_SECONDS, 0f).isNaN())
        assertTrue(TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS - 1_000L, SPAN_SECONDS, Float.NaN).isNaN())
        // A sample newer than the anchor would be above the top edge.
        assertTrue(TrackOverlayGeometry.y(ANCHOR_MS, ANCHOR_MS + 25L, SPAN_SECONDS, HEIGHT).isNaN())
    }

    @Test
    fun spanMsMatchesTheWaterfallSpan() {
        assertEquals(30_000L, TrackOverlayGeometry.spanMs(SPAN_SECONDS))
        assertEquals(5_000L, TrackOverlayGeometry.spanMs(5f))
        assertEquals(3_600_000L, TrackOverlayGeometry.spanMs(3_600f))
        assertEquals(0L, TrackOverlayGeometry.spanMs(0f))
        assertEquals(0L, TrackOverlayGeometry.spanMs(Float.NaN))
    }

    @Test
    fun trailIsProjectedWithTheWaterfallFrequencyMapAndTrailWindow() {
        val map = DisplayMap(logScale = true, minHz = 100f, maxHz = 10_000f)
        // 1000 Hz sits at x = ln(10) / ln(100) ≈ 0.5 on a log axis.
        val x = map.frequencyToX(1_000f)
        assertEquals(0.5f, x, 0.0001f)
        assertTrue(map.frequencyToX(440f) < map.frequencyToX(1_000f))

        val tracker = PeakTracker()
        tracker.historyRetentionMs = 300_000L
        // 10 frames, 20 ms apart, moving up 10 Hz per frame from 1000 Hz. The user taps the
        // 1000 Hz peak on the first frame; the remaining 9 frames follow it (10 Hz per 20 ms is
        // well inside the ±3.5 % search window).
        val firstT = ANCHOR_MS - 9 * 20L
        assertTrue(tracker.selectFrequency(movingFrame(firstT, 1_000f), 1_000f, 100f, 10_000f, firstT) != null)
        for (i in 1..9) {
            val t = ANCHOR_MS - (9 - i) * 20L
            tracker.update(
                movingFrame(t, 1000f + 10f * i),
                100f,
                10_000f,
                t,
            )
        }
        val visible = tracker.samplesBetween(ANCHOR_MS - 30_000L, ANCHOR_MS)
        assertEquals(10, visible.size)
        assertEquals(1_000f, visible.first().frequencyHz, 2f)
        assertEquals(1_090f, visible.last().frequencyHz, 2f)
        // The newest sample (top) is at the tracked peak; the oldest is lower in frequency and
        // therefore left of it after projection; both map inside the plot.
        val top = TrackOverlayGeometry.y(ANCHOR_MS, visible.last().timestampMs, SPAN_SECONDS, HEIGHT)
        val bottom = TrackOverlayGeometry.y(ANCHOR_MS, visible.first().timestampMs, SPAN_SECONDS, HEIGHT)
        assertTrue(top < bottom)
        assertTrue(map.frequencyToX(visible.first().frequencyHz) < map.frequencyToX(visible.last().frequencyHz))
        // A narrower waterfall window (5 s) drops nothing here; a 10 ms window keeps only the newest.
        assertEquals(10, tracker.samplesBetween(ANCHOR_MS - 5_000L, ANCHOR_MS).size)
        assertTrue(tracker.samplesBetween(ANCHOR_MS - 100L, ANCHOR_MS).size == 6)
        assertFalse(tracker.samplesBetween(ANCHOR_MS - 100L, ANCHOR_MS).any { it.lost })
    }

    private fun movingFrame(timestampMs: Long, frequencyHz: Float): dev.spectralog.core.dsp.SpectrumFrame {
        val sampleRate = 48_000
        val fftSize = 4096
        val bins = fftSize / 2 + 1
        val binWidth = sampleRate.toFloat() / fftSize
        val db = FloatArray(bins) { -100f }
        val center = frequencyHz / binWidth
        val first = kotlin.math.max(0, kotlin.math.floor(center).toInt() - 24)
        val last = kotlin.math.min(bins - 1, kotlin.math.ceil(center).toInt() + 24)
        for (b in first..last) {
            val d = b - center
            db[b] = -30f - 1.5f * d * d
        }
        return dev.spectralog.core.dsp.SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = db,
            timestampMs = timestampMs,
        )
    }
}
