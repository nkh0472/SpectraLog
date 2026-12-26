package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoDbRangeTest {
    private fun frame(vararg bins: Float): SpectrumFrame =
        SpectrumFrame(
            sampleRate = 48000,
            fftSize = 1024,
            binsDb = bins,
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(100f, 1000f, 5000f),
        )

    @Test
    fun waitsForWarmupThenFitsVisibleBins() {
        val auto = AutoDbRange()
        auto.reset(nowMs = 0L)
        val defaultRange = DbRange(AutoDbRange.DEFAULT_TOP_DB, AutoDbRange.DEFAULT_BOTTOM_DB)
        assertEquals(
            defaultRange,
            auto.update(frame(-100f, -40f, -70f), 100f, 5000f, nowMs = 999L),
        )
        val range = auto.update(frame(-100f, -40f, -70f), 100f, 5000f, nowMs = 1000L)
        assertEquals(-34f, range.topDb, 0.001f)
        assertEquals(-106f, range.bottomDb, 0.001f)
    }

    @Test
    fun onlyBinsInsideXWindowContribute() {
        val auto = AutoDbRange()
        auto.reset(nowMs = 0L)
        val range = auto.update(frame(-10f, -80f, -60f), 500f, 2000f, nowMs = 1000L)
        assertEquals(-74f, range.topDb, 0.001f)
        assertEquals(-119f, range.bottomDb, 0.001f)
    }

    @Test
    fun keepsRunningExtremaUntilStatsReset() {
        val auto = AutoDbRange()
        auto.reset(nowMs = 0L)
        val first = auto.update(frame(-100f, -40f, -70f), 100f, 5000f, nowMs = 1000L)
        assertEquals(-34f, first.topDb, 0.001f)
        assertEquals(-106f, first.bottomDb, 0.001f)
        val wider = auto.update(frame(-120f, -20f, -70f), 100f, 5000f, nowMs = 1025L)
        assertEquals(-14f, wider.topDb, 0.001f)
        assertEquals(-120f, wider.bottomDb, 0.001f)
        val unchanged = auto.update(frame(-110f, -40f, -60f), 100f, 5000f, nowMs = 1050L)
        assertEquals(wider, unchanged)

        auto.resetStats()
        val reset = auto.update(frame(-80f, -30f, -60f), 100f, 5000f, nowMs = 1075L)
        assertEquals(-24f, reset.topDb, 0.001f)
        assertEquals(-86f, reset.bottomDb, 0.001f)
    }

    @Test
    fun floorClampedBinsNeverPullBottomBelowMinus120() {
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(frame(-140f, -40f, -140f), 100f, 5000f, nowMs = 1000L)
        assertEquals(-34f, range.topDb, 0.001f)
        assertEquals(-120f, range.bottomDb, 0.001f)
    }

    @Test
    fun quietPeakKeepsMinimumSpanAboveCappedBottom() {
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(frame(-140f, -100f, -140f), 100f, 5000f, nowMs = 1000L)
        assertEquals(-120f, range.bottomDb, 0.001f)
        assertEquals(-75f, range.topDb, 0.001f)
        assertEquals(45f, range.topDb - range.bottomDb, 0.001f)
    }

    @Test
    fun allFloorFrameDoesNotDropBelowMinus120() {
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(frame(-140f, -140f, -140f), 100f, 5000f, nowMs = 1000L)
        assertEquals(-120f, range.bottomDb, 0.001f)
        assertEquals(-75f, range.topDb, 0.001f)
        assertEquals(45f, range.topDb - range.bottomDb, 0.001f)
    }

    @Test
    fun increasinglyQuietFramesStayWithinBottomAndSpanBounds() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.update(frame(-140f, -40f, -140f), 100f, 5000f, nowMs = 1000L)
        val quiet = auto.update(frame(-140f, -138f, -140f), 100f, 5000f, nowMs = 1025L)
        assertEquals(-34f, quiet.topDb, 0.001f)
        assertEquals(-120f, quiet.bottomDb, 0.001f)
        assertEquals(86f, quiet.topDb - quiet.bottomDb, 0.001f)
        // Top stays capped at 0 dB even when the span would reach above it.
        val loud = auto.update(frame(-140f, 5f, -140f), 100f, 5000f, nowMs = 1050L)
        assertEquals(0f, loud.topDb, 0.001f)
        assertEquals(-120f, loud.bottomDb, 0.001f)
        assertEquals(120f, loud.topDb - loud.bottomDb, 0.001f)
    }

    @Test
    fun enforcesMinimumAndMaximumSpan() {
        val narrow = AutoDbRange().apply { reset(0L) }
            .update(frame(-50f, -40f, -50f), 100f, 5000f, nowMs = 1000L)
        assertEquals(45f, narrow.topDb - narrow.bottomDb, 0.001f)
        assertEquals(-34f, narrow.topDb, 0.001f)

        val wide = AutoDbRange().apply { reset(0L) }
            .update(frame(-150f, 0f, -70f), 100f, 5000f, nowMs = 1000L)
        assertEquals(120f, wide.topDb - wide.bottomDb, 0.001f)
        assertEquals(0f, wide.topDb, 0.001f)
        assertEquals(-120f, wide.bottomDb, 0.001f)
    }

    @Test
    fun ignoresNonFiniteBinsAndHandlesSilence() {
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(
            frame(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY),
            100f,
            5000f,
            nowMs = 1000L,
        )
        assertEquals(
            DbRange(AutoDbRange.DEFAULT_TOP_DB, AutoDbRange.DEFAULT_BOTTOM_DB),
            range,
        )
    }

    @Test
    fun uniformFftSkipsDcBinAtZeroHz() {
        val bins = FloatArray(513) { -80f }
        bins[0] = -140f
        bins[100] = -20f
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 1024,
            binsDb = bins,
            timestampMs = 0L,
        )
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(frame, 20f, 24000f, nowMs = 1000L)
        assertEquals(-14f, range.topDb, 0.001f)
        assertEquals(-86f, range.bottomDb, 0.001f)
    }

    @Test
    fun uniformFftIgnoresBinCentresOutsideVisibleWindow() {
        val bins = FloatArray(65) { -90f }
        bins[0] = -140f
        bins[2] = -150f
        bins[8] = -20f
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 128,
            binsDb = bins,
            timestampMs = 0L,
        )
        val auto = AutoDbRange().apply { reset(0L) }
        // bin 2 is 750 Hz, just below the visible 1000 Hz boundary.
        val range = auto.update(frame, 1000f, 6000f, nowMs = 1000L)
        assertEquals(-14f, range.topDb, 0.001f)
        assertEquals(-96f, range.bottomDb, 0.001f)
    }

    @Test
    fun resetRestartsWarmup() {
        val auto = AutoDbRange()
        auto.reset(nowMs = 0L)
        auto.update(frame(-100f, -40f, -70f), 100f, 5000f, nowMs = 1000L)
        auto.reset(nowMs = 2000L)
        val waiting = auto.update(frame(-80f, -20f, -60f), 100f, 5000f, nowMs = 2500L)
        assertEquals(
            DbRange(AutoDbRange.DEFAULT_TOP_DB, AutoDbRange.DEFAULT_BOTTOM_DB),
            waiting,
        )
        val ready = auto.update(frame(-80f, -20f, -60f), 100f, 5000f, nowMs = 3000L)
        assertEquals(-14f, ready.topDb, 0.001f)
        assertEquals(-86f, ready.bottomDb, 0.001f)
    }
}
