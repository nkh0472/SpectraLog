package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import kotlin.math.abs
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoDbRangeTest {
    private val defaultRange = DbRange(AutoDbRange.DEFAULT_TOP_DB, AutoDbRange.DEFAULT_BOTTOM_DB)

    /**
     * Non-uniform (1/3-octave/CQT-like) frame with [count] log-spaced band
     * centres from 100 Hz to 5 kHz. The first [clampedBins] bands sit at the
     * analyser floor (-140 dB); the peak band carries [peakDb] (or stays at
     * [noiseDb] when null).
     */
    private fun bandFrame(
        noiseDb: Float = -90f,
        peakDb: Float? = -20f,
        clampedBins: Int = 0,
        peakIndex: Int = 15,
        count: Int = 30,
        configure: (FloatArray) -> Unit = {},
    ): SpectrumFrame {
        val bins = FloatArray(count) { noiseDb }
        for (i in 0 until clampedBins.coerceAtMost(count)) bins[i] = -140f
        if (peakDb != null) bins[peakIndex] = peakDb
        configure(bins)
        val freqs = FloatArray(count) { i ->
            100f * (5000f / 100f).pow(i / (count - 1).toFloat())
        }
        return SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = bins,
            timestampMs = 0L,
            binFrequenciesHz = freqs,
            analysisMode = dev.spectralog.core.dsp.AnalysisMode.THIRD_OCTAVE,
        )
    }

    private fun fftFrame(
        fftSize: Int = 128,
        defaultDb: Float = -80f,
        configure: (FloatArray) -> Unit = {},
    ): SpectrumFrame {
        val bins = FloatArray(fftSize / 2 + 1) { defaultDb }
        configure(bins)
        return SpectrumFrame(
            sampleRate = 48000,
            fftSize = fftSize,
            binsDb = bins,
            timestampMs = 0L,
        )
    }

    private fun AutoDbRange.feed(
        frame: SpectrumFrame,
        minHz: Float = 100f,
        maxHz: Float = 5000f,
        frames: Int = 5,
        startMs: Long = 1000L,
        stepMs: Long = 25L,
    ): DbRange {
        var result = range
        repeat(frames) { i -> result = update(frame, minHz, maxHz, startMs + i * stepMs) }
        return result
    }

    @Test
    fun waitsForWarmupThenFitsVisibleBins() {
        val auto = AutoDbRange()
        auto.reset(nowMs = 0L)
        val frame = bandFrame(noiseDb = -90f, peakDb = -20f)
        assertEquals(defaultRange, auto.update(frame, 100f, 5000f, nowMs = 999L))
        val range = auto.update(frame, 100f, 5000f, nowMs = 1000L)
        assertEquals(-14f, range.topDb, 0.001f)
        assertEquals(-96f, range.bottomDb, 0.001f)
    }

    @Test
    fun firstUpdateStartsTheWarmupClock() {
        val auto = AutoDbRange()
        val frame = bandFrame(noiseDb = -90f, peakDb = -20f)
        assertEquals(defaultRange, auto.update(frame, 100f, 5000f, nowMs = 5000L))
        assertEquals(defaultRange, auto.update(frame, 100f, 5000f, nowMs = 5999L))
        val range = auto.update(frame, 100f, 5000f, nowMs = 6000L)
        assertEquals(-14f, range.topDb, 0.001f)
        assertEquals(-96f, range.bottomDb, 0.001f)
    }

    @Test
    fun steadySignalsAtDifferentLevelsTrackLevel() {
        val loud = AutoDbRange().apply { reset(0L) }
            .update(bandFrame(noiseDb = -70f, peakDb = -20f), 100f, 5000f, 1000L)
        assertEquals(-14f, loud.topDb, 0.001f)
        assertEquals(-76f, loud.bottomDb, 0.001f)
        assertEquals(62f, loud.topDb - loud.bottomDb, 0.001f)

        val medium = AutoDbRange().apply { reset(0L) }
            .update(bandFrame(noiseDb = -90f, peakDb = -20f), 100f, 5000f, 1000L)
        assertEquals(-14f, medium.topDb, 0.001f)
        assertEquals(-96f, medium.bottomDb, 0.001f)
        assertEquals(82f, medium.topDb - medium.bottomDb, 0.001f)

        val quiet = AutoDbRange().apply { reset(0L) }
            .update(bandFrame(noiseDb = -110f, peakDb = -70f), 100f, 5000f, 1000L)
        assertEquals(-64f, quiet.topDb, 0.001f)
        assertEquals(-116f, quiet.bottomDb, 0.001f)
        assertEquals(52f, quiet.topDb - quiet.bottomDb, 0.001f)
    }

    @Test
    fun floorClampedBinsDoNotDragBottomDown() {
        val reference = AutoDbRange().apply { reset(0L) }
            .update(bandFrame(noiseDb = -90f, peakDb = -20f), 100f, 5000f, 1000L)
        val withClamped = AutoDbRange().apply { reset(0L) }
            .update(
                bandFrame(
                    noiseDb = -90f,
                    peakDb = -20f,
                    clampedBins = 20,
                    peakIndex = 25,
                ),
                100f,
                5000f,
                1000L,
            )
        assertEquals(-14f, withClamped.topDb, 0.001f)
        assertEquals(-96f, withClamped.bottomDb, 0.001f)
        assertEquals(reference, withClamped)
    }

    @Test
    fun allFloorClampedFrameSettlesAtBottomCap() {
        val auto = AutoDbRange().apply { reset(0L) }
        val frame = bandFrame(noiseDb = -140f, peakDb = null, count = 10)
        val range = auto.update(frame, 100f, 5000f, nowMs = 1000L)
        assertEquals(-90f, range.topDb, 0.001f)
        assertEquals(-120f, range.bottomDb, 0.001f)
        assertEquals(30f, range.topDb - range.bottomDb, 0.001f)
    }

    @Test
    fun singleUsableBinUsesMinimumSpanAroundIt() {
        val auto = AutoDbRange().apply { reset(0L) }
        val frame = bandFrame(
            noiseDb = -140f,
            peakDb = -40f,
            clampedBins = 3,
            peakIndex = 1,
            count = 3,
        )
        val range = auto.update(frame, 100f, 5000f, nowMs = 1000L)
        assertEquals(-25f, range.topDb, 0.001f)
        assertEquals(-55f, range.bottomDb, 0.001f)
        assertEquals(30f, range.topDb - range.bottomDb, 0.001f)
    }

    @Test
    fun quietPeakKeepsMinimumSpanWithinBounds() {
        val auto = AutoDbRange().apply { reset(0L) }
        val frame = bandFrame(
            noiseDb = -140f,
            peakDb = -100f,
            clampedBins = 3,
            peakIndex = 1,
            count = 3,
        )
        val range = auto.update(frame, 100f, 5000f, nowMs = 1000L)
        assertEquals(-85f, range.topDb, 0.001f)
        assertEquals(-115f, range.bottomDb, 0.001f)
        assertEquals(30f, range.topDb - range.bottomDb, 0.001f)
    }

    @Test
    fun quietUsableFloorStillRespectsMinus120BottomCap() {
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(
            bandFrame(noiseDb = -128f, peakDb = -40f),
            100f,
            5000f,
            1000L,
        )
        assertEquals(-34f, range.topDb, 0.001f)
        assertEquals(-120f, range.bottomDb, 0.001f)
        assertEquals(86f, range.topDb - range.bottomDb, 0.001f)
    }

    @Test
    fun singleFrameSpikeIsIgnoredByMedianAggregation() {
        val auto = AutoDbRange().apply { reset(0L) }
        val steady = bandFrame(noiseDb = -90f, peakDb = -40f)
        auto.feed(steady)
        val base = auto.range
        assertEquals(-34f, base.topDb, 0.001f)
        assertEquals(-96f, base.bottomDb, 0.001f)

        val spike = bandFrame(noiseDb = -90f, peakDb = -40f) { bins -> bins[20] = 0f }
        assertEquals(base, auto.update(spike, 100f, 5000f, 1125L))
        assertEquals(base, auto.update(steady, 100f, 5000f, 1150L))
    }

    @Test
    fun singleNoisyFrameDoesNotMoveTheRange() {
        val auto = AutoDbRange().apply { reset(0L) }
        val steady = bandFrame(noiseDb = -90f, peakDb = -40f)
        auto.feed(steady)
        val base = auto.range
        val noisy = bandFrame(noiseDb = -60f, peakDb = -40f)
        assertEquals(base, auto.update(noisy, 100f, 5000f, 1125L))
        assertEquals(base, auto.update(steady, 100f, 5000f, 1150L))
    }

    @Test
    fun singleDeepBinIsIgnoredByFloorPercentile() {
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(
            bandFrame(noiseDb = -90f, peakDb = -40f) { bins -> bins[10] = -130f },
            100f,
            5000f,
            1000L,
        )
        assertEquals(-34f, range.topDb, 0.001f)
        assertEquals(-96f, range.bottomDb, 0.001f)
    }

    @Test
    fun sustainedLevelChangeTakesMajorityOfWindow() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -40f), frames = 5, startMs = 1000L)
        assertEquals(-34f, auto.range.topDb, 0.001f)
        val louder = bandFrame(noiseDb = -90f, peakDb = -20f)

        val first = auto.update(louder, 100f, 5000f, 1125L)
        assertEquals(-34f, first.topDb, 0.001f)
        assertEquals(-96f, first.bottomDb, 0.001f)
        val second = auto.update(louder, 100f, 5000f, 1150L)
        assertEquals(-34f, second.topDb, 0.001f)
        val third = auto.update(louder, 100f, 5000f, 1175L)
        // The median has switched to the louder peak, but the first-10s
        // damping allows only one bounded step toward the new fit.
        assertEquals(-32f, third.topDb, 0.001f)
        assertEquals(-96f, third.bottomDb, 0.001f)
        // The step limit converges to the new fit well inside the window.
        var previousTop = third.topDb
        var now = 1200L
        while (auto.range.topDb < -14f - 0.001f && now <= 1500L) {
            val range = auto.update(louder, 100f, 5000f, now)
            assertTrue("top jumped by ${range.topDb - previousTop}", range.topDb - previousTop <= 2f + 0.001f)
            assertTrue("top fell while the target was higher", range.topDb >= previousTop - 0.001f)
            previousTop = range.topDb
            now += 25L
        }
        assertEquals(-14f, auto.range.topDb, 0.001f)
        assertEquals(-96f, auto.range.bottomDb, 0.001f)
    }

    @Test
    fun slowLevelRampIsTrackedWithoutPumping() {
        val auto = AutoDbRange().apply { reset(0L) }
        var previousTop = Float.NEGATIVE_INFINITY
        for (step in 0..20) {
            val peakDb = -60f + step * 2f
            val range = auto.update(
                bandFrame(noiseDb = -90f, peakDb = peakDb),
                100f,
                5000f,
                1000L + step * 50L,
            )
            assertTrue("top moved backwards at step $step", range.topDb >= previousTop - 0.001f)
            previousTop = range.topDb
            assertEquals(-96f, range.bottomDb, 0.001f)
            assertTrue(range.topDb - range.bottomDb >= 30f - 0.001f)
            assertTrue(range.topDb - range.bottomDb <= 120f + 0.001f)
        }
        // The last five peaks are -28..-20, so the median peak is -24 dB.
        assertEquals(-18f, auto.range.topDb, 0.001f)
        assertEquals(-96f, auto.range.bottomDb, 0.001f)
    }

    @Test
    fun startTransientDuringWarmupIsNotObserved() {
        val auto = AutoDbRange().apply { reset(0L) }
        val loud = bandFrame(noiseDb = -30f, peakDb = 0f)
        assertEquals(defaultRange, auto.update(loud, 100f, 5000f, 500L))
        val quiet = bandFrame(noiseDb = -90f, peakDb = -40f)
        val range = auto.update(quiet, 100f, 5000f, 1000L)
        assertEquals(-34f, range.topDb, 0.001f)
        assertEquals(-96f, range.bottomDb, 0.001f)
    }

    @Test
    fun resetStatsFitsNewWindowWithoutRestartingWarmup() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -40f))
        assertEquals(-34f, auto.range.topDb, 0.001f)
        auto.resetStats()
        assertEquals(-34f, auto.range.topDb, 0.001f)
        val range = auto.update(
            bandFrame(noiseDb = -110f, peakDb = -70f),
            100f,
            5000f,
            1125L,
        )
        assertEquals(-64f, range.topDb, 0.001f)
        assertEquals(-116f, range.bottomDb, 0.001f)
    }

    @Test
    fun resetStatsKeepingRangeHoldsDisplayedRangeUntilFreshWindow() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -40f))
        val previous = auto.range
        assertEquals(-34f, previous.topDb, 0.001f)
        assertEquals(-96f, previous.bottomDb, 0.001f)

        auto.resetStatsKeepingRange()
        assertEquals(previous, auto.range)
        val quiet = bandFrame(noiseDb = -110f, peakDb = -70f)
        // First historySize - 1 frames must not move the displayed range.
        repeat(4) { i ->
            val kept = auto.update(quiet, 100f, 5000f, 1125L + i * 25L)
            assertEquals("frame $i moved the range too early", previous, kept)
        }
        // The fifth fresh frame completes the new statistics window.
        val refit = auto.update(quiet, 100f, 5000f, 1225L)
        assertEquals(-64f, refit.topDb, 0.001f)
        assertEquals(-116f, refit.bottomDb, 0.001f)
    }

    @Test
    fun changingXWindowUsesOnlyTheNewWindowBins() {
        // 128-point FFT at 48 kHz: bin k is at k * 375 Hz.
        val frame = fftFrame(fftSize = 128, defaultDb = 0f) { bins ->
            for (k in 3..16) bins[k] = -80f
            bins[8] = -30f // 3000 Hz
            for (k in 24..48) bins[k] = -110f
            bins[30] = -50f // 11250 Hz
        }
        val auto = AutoDbRange().apply { reset(0L) }
        val low = auto.update(frame, 1000f, 6000f, 1000L)
        assertEquals(-24f, low.topDb, 0.001f)
        assertEquals(-86f, low.bottomDb, 0.001f)

        auto.resetStats()
        val high = auto.update(frame, 9000f, 18000f, 2000L)
        assertEquals(-44f, high.topDb, 0.001f)
        assertEquals(-116f, high.bottomDb, 0.001f)
    }

    @Test
    fun uniformFftSkipsDcAndNonFiniteBins() {
        val frame = fftFrame(fftSize = 128, defaultDb = -80f) { bins ->
            bins[0] = 0f
            bins[5] = Float.NaN
            bins[6] = Float.POSITIVE_INFINITY
            bins[10] = -40f
        }
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(frame, 100f, 24000f, 1000L)
        assertEquals(-34f, range.topDb, 0.001f)
        assertEquals(-86f, range.bottomDb, 0.001f)
    }

    @Test
    fun nonUniformFrameIgnoresBinsOutsideVisibleWindow() {
        val freqs = FloatArray(30) { i -> 100f * (5000f / 100f).pow(i / 29f) }
        val bins = FloatArray(30) { 0f }
        var firstInside = -1
        for (i in freqs.indices) {
            if (freqs[i] in 300f..2000f) {
                bins[i] = -90f
                if (firstInside < 0) firstInside = i
            }
        }
        bins[firstInside] = -20f
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = bins,
            timestampMs = 0L,
            binFrequenciesHz = freqs,
            analysisMode = dev.spectralog.core.dsp.AnalysisMode.CQT,
        )
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(frame, 300f, 2000f, 1000L)
        assertEquals(-14f, range.topDb, 0.001f)
        assertEquals(-96f, range.bottomDb, 0.001f)
    }

    @Test
    fun nonFiniteOnlyFrameAndEmptyWindowLeaveRangeUnchanged() {
        val auto = AutoDbRange().apply { reset(0L) }
        val frame = bandFrame(noiseDb = -90f, peakDb = -40f)
        auto.feed(frame)
        val base = auto.range

        val nonFinite = bandFrame(noiseDb = -90f, peakDb = null, count = 3) { bins ->
            bins[0] = Float.NaN
            bins[1] = Float.NEGATIVE_INFINITY
            bins[2] = Float.POSITIVE_INFINITY
        }
        assertEquals(base, auto.update(nonFinite, 100f, 5000f, 1125L))
        assertEquals(base, auto.update(frame, 10000f, 20000f, 1150L))
        assertEquals(base, auto.update(frame, 5000f, 100f, 1175L))
        assertEquals(base, auto.update(frame, Float.NaN, 5000f, 1200L))
        assertEquals(base, auto.update(frame, 100f, Float.POSITIVE_INFINITY, 1225L))
    }

    @Test
    fun nonFiniteOnlyFirstFrameKeepsDefaultRange() {
        val auto = AutoDbRange().apply { reset(0L) }
        val nonFinite = bandFrame(noiseDb = -90f, peakDb = null, count = 3) { bins ->
            bins[0] = Float.NaN
            bins[1] = Float.NEGATIVE_INFINITY
            bins[2] = Float.POSITIVE_INFINITY
        }
        assertEquals(defaultRange, auto.update(nonFinite, 100f, 5000f, 1000L))
    }

    @Test
    fun enforcesMinimumSpanAroundFlatData() {
        val flat = AutoDbRange().apply { reset(0L) }
            .update(bandFrame(noiseDb = -50f, peakDb = null), 100f, 5000f, 1000L)
        assertEquals(-35f, flat.topDb, 0.001f)
        assertEquals(-65f, flat.bottomDb, 0.001f)
        assertEquals(30f, flat.topDb - flat.bottomDb, 0.001f)
    }

    @Test
    fun zeroLevelFlatDataKeepsTopAtZero() {
        val range = AutoDbRange().apply { reset(0L) }
            .update(bandFrame(noiseDb = 0f, peakDb = null), 100f, 5000f, 1000L)
        assertEquals(0f, range.topDb, 0.001f)
        assertEquals(-30f, range.bottomDb, 0.001f)
        assertEquals(30f, range.topDb - range.bottomDb, 0.001f)
    }

    @Test
    fun enforcesMaximumSpanAndDefaultCaps() {
        val narrowMax = AutoDbRange(minSpanDb = 10f, maxSpanDb = 40f).apply { reset(0L) }
            .update(bandFrame(noiseDb = -100f, peakDb = -10f), 100f, 5000f, 1000L)
        assertEquals(-4f, narrowMax.topDb, 0.001f)
        assertEquals(-44f, narrowMax.bottomDb, 0.001f)
        assertEquals(40f, narrowMax.topDb - narrowMax.bottomDb, 0.001f)

        val wide = AutoDbRange().apply { reset(0L) }
            .update(bandFrame(noiseDb = -130f, peakDb = 10f), 100f, 5000f, 1000L)
        assertEquals(0f, wide.topDb, 0.001f)
        assertEquals(-120f, wide.bottomDb, 0.001f)
        assertEquals(120f, wide.topDb - wide.bottomDb, 0.001f)
    }

    @Test
    fun resetClearsHistoryRestoresDefaultAndRestartsWarmup() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -40f))
        assertEquals(-34f, auto.range.topDb, 0.001f)

        auto.reset(nowMs = 2000L)
        assertEquals(defaultRange, auto.range)
        val quiet = bandFrame(noiseDb = -110f, peakDb = -70f)
        assertEquals(defaultRange, auto.update(quiet, 100f, 5000f, 2500L))
        assertEquals(defaultRange, auto.update(quiet, 100f, 5000f, 2999L))
        val ready = auto.update(quiet, 100f, 5000f, 3000L)
        assertEquals(-64f, ready.topDb, 0.001f)
        assertEquals(-116f, ready.bottomDb, 0.001f)
    }

    @Test
    fun topWaterMarkHoldsAfterPeakFalls() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -20f))
        assertEquals(-14f, auto.range.topDb, 0.001f)
        assertEquals(-96f, auto.range.bottomDb, 0.001f)

        // A noticeably quieter peak can no longer pull the top back down. The
        // lower bound also stays on the robust 90th-percentile noise estimate:
        // a short quieter tail within the 10 s estimation window does not move
        // it toward the historical minimum.
        auto.feed(
            bandFrame(noiseDb = -100f, peakDb = -60f),
            frames = 10,
            startMs = 2000L,
        )
        assertEquals(-14f, auto.range.topDb, 0.001f)
        assertEquals(-96f, auto.range.bottomDb, 0.001f)
    }

    @Test
    fun firstFitIsNotLockedByDefaultTop() {
        val auto = AutoDbRange().apply { reset(0L) }
        val range = auto.update(
            bandFrame(noiseDb = -110f, peakDb = -70f),
            100f,
            5000f,
            1000L,
        )
        assertEquals(-64f, range.topDb, 0.001f)
        assertEquals(-116f, range.bottomDb, 0.001f)
    }

    @Test
    fun peakJitterNeverLowersTop() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -20f))
        assertEquals(-14f, auto.range.topDb, 0.001f)

        var now = 2000L
        repeat(12) { i ->
            val peak = if (i % 2 == 0) -45f else -30f
            auto.feed(bandFrame(noiseDb = -90f, peakDb = peak), frames = 1, startMs = now)
            now += 25L
            assertTrue(
                "top must not fall below the water mark (frame $i)",
                auto.range.topDb >= -14f - 0.001f,
            )
        }
        assertEquals(-14f, auto.range.topDb, 0.001f)

        // A stronger peak still raises the water mark.
        // Inside the first 10 s the rise is spread over bounded steps.
        val louder = bandFrame(noiseDb = -90f, peakDb = -10f)
        var previousTop = auto.range.topDb
        var t = now
        repeat(12) {
            val range = auto.update(louder, 100f, 5000f, t)
            assertTrue("top step must be bounded", range.topDb - previousTop <= 2f + 0.001f)
            assertTrue("top fell while the target was higher", range.topDb >= previousTop - 0.001f)
            previousTop = range.topDb
            t += 25L
        }
        assertEquals(-4f, auto.range.topDb, 0.001f)
    }

    @Test
    fun dampingBoundsEachStepWithoutOscillatingAndStillConverges() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -40f), frames = 5, startMs = 1000L)
        assertEquals(-34f, auto.range.topDb, 0.001f)
        val louder = bandFrame(noiseDb = -90f, peakDb = -10f)
        var previous = auto.range
        var now = 1125L
        repeat(40) {
            val range = auto.update(louder, 100f, 5000f, now)
            val topStep = range.topDb - previous.topDb
            val bottomStep = range.bottomDb - previous.bottomDb
            assertTrue("top step $topStep exceeds the damping limit", topStep <= 2f + 0.001f)
            assertTrue("top moved backwards", topStep >= -0.001f)
            assertTrue("bottom step $bottomStep exceeds the damping limit", abs(bottomStep) <= 2f + 0.001f)
            assertTrue(range.topDb - range.bottomDb >= 30f - 0.001f)
            assertTrue(range.topDb - range.bottomDb <= 120f + 0.001f)
            previous = range
            now += 25L
        }
        assertEquals(-4f, auto.range.topDb, 0.001f)
        assertEquals(-96f, auto.range.bottomDb, 0.001f)
        // Once converged the displayed range no longer moves with the same
        // input, so the damping does not introduce oscillation.
        repeat(5) { i ->
            val range = auto.update(louder, 100f, 5000f, now + i * 25L)
            assertEquals("steady input oscillated at frame $i", previous, range)
        }
    }

    @Test
    fun smallFluctuationsInsideDampingWindowAreIgnored() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -40f), frames = 5, startMs = 1000L)
        val base = auto.range
        assertEquals(-34f, base.topDb, 0.001f)
        val slightlyLouder = bandFrame(noiseDb = -90f, peakDb = -39.5f)
        var now = 1125L
        repeat(10) { i ->
            val range = auto.update(slightlyLouder, 100f, 5000f, now + i * 25L)
            assertEquals("frame $i moved the range for a 0.5 dB change", base, range)
        }
        // After the damping window the target is applied in full.
        val settled = auto.update(slightlyLouder, 100f, 5000f, 10_000L)
        assertEquals(-33.5f, settled.topDb, 0.001f)
        assertEquals(-96f, settled.bottomDb, 0.001f)
    }

    @Test
    fun isAdjustingTracksWarmupWindowAndConvergence() {
        val auto = AutoDbRange()
        assertFalse("a fresh range is not adjusting", auto.isAdjusting)
        auto.reset(0L)
        assertTrue("waiting for the first fit is adjusting", auto.isAdjusting)

        val steady = bandFrame(noiseDb = -90f, peakDb = -40f)
        auto.feed(steady, frames = 5, startMs = 1000L)
        assertEquals(-34f, auto.range.topDb, 0.001f)
        assertTrue("the hint stays during the damping window", auto.isAdjusting)

        val loud = bandFrame(noiseDb = -90f, peakDb = -10f)
        // The first two louder frames do not yet flip the peak median.
        auto.update(loud, 100f, 5000f, 9500L)
        auto.update(loud, 100f, 5000f, 9600L)
        assertEquals(-34f, auto.range.topDb, 0.001f)
        // The third louder frame changes the target, but damping moves only
        // one step, so the range is still not converged.
        val damped = auto.update(loud, 100f, 5000f, 9700L)
        assertEquals(-32f, damped.topDb, 0.001f)
        assertTrue(auto.isAdjusting)
        // Once the window has passed the full target is applied and the hint
        // can hide.
        val settled = auto.update(loud, 100f, 5000f, 10_000L)
        assertEquals(-4f, settled.topDb, 0.001f)
        assertFalse("converged range must not report adjusting", auto.isAdjusting)

        // Clearing the statistics after the window shows the hint again until
        // a fresh full window has been fitted.
        auto.resetStats()
        assertTrue("refitting after resetStats is adjusting", auto.isAdjusting)
        auto.feed(bandFrame(noiseDb = -110f, peakDb = -70f), frames = 5, startMs = 10_100L)
        assertEquals(-64f, auto.range.topDb, 0.001f)
        assertFalse(auto.isAdjusting)
    }

    @Test
    fun autoRangeHintVisibilityFollowsAllGates() {
        assertTrue(AutoRangeHint.shouldShow(true, false, false, false, true))
        assertFalse("disabled auto range hides the hint", AutoRangeHint.shouldShow(false, false, false, false, true))
        assertFalse("tuner mode hides the hint", AutoRangeHint.shouldShow(true, true, false, false, true))
        assertFalse("pinch suspension hides the hint", AutoRangeHint.shouldShow(true, false, true, false, true))
        assertFalse("a paused monitor hides the hint", AutoRangeHint.shouldShow(true, false, false, true, true))
        assertFalse("a settled range hides the hint", AutoRangeHint.shouldShow(true, false, false, false, false))
    }

    @Test
    fun resetStatsClearsTopWaterMark() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -20f))
        assertEquals(-14f, auto.range.topDb, 0.001f)

        auto.resetStats()
        val quiet = auto.update(
            bandFrame(noiseDb = -110f, peakDb = -70f),
            100f,
            5000f,
            2000L,
        )
        assertEquals(-64f, quiet.topDb, 0.001f)
        assertEquals(-116f, quiet.bottomDb, 0.001f)
    }

    @Test
    fun resetStatsKeepingRangeClearsTopWaterMarkAfterFreshWindow() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -20f))
        val shown = auto.range
        assertEquals(-14f, shown.topDb, 0.001f)

        auto.resetStatsKeepingRange()
        val quiet = bandFrame(noiseDb = -110f, peakDb = -70f)
        repeat(4) { i ->
            val range = auto.update(quiet, 100f, 5000f, 2000L + i * 25L)
            assertEquals(shown, range)
        }
        val settled = auto.update(quiet, 100f, 5000f, 2100L)
        assertEquals(-64f, settled.topDb, 0.001f)
        assertEquals(-116f, settled.bottomDb, 0.001f)
    }

    @Test
    fun resetClearsTopWaterMark() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(bandFrame(noiseDb = -90f, peakDb = -20f))
        assertEquals(-14f, auto.range.topDb, 0.001f)

        auto.reset(nowMs = 2000L)
        assertEquals(defaultRange, auto.range)
        val quiet = bandFrame(noiseDb = -110f, peakDb = -70f)
        assertEquals(defaultRange, auto.update(quiet, 100f, 5000f, 2999L))
        val ready = auto.update(quiet, 100f, 5000f, 3000L)
        assertEquals(-64f, ready.topDb, 0.001f)
        assertEquals(-116f, ready.bottomDb, 0.001f)
    }

    @Test
    fun topWaterMarkStillRespectsCapsAndMaxSpan() {
        val narrow = AutoDbRange(minSpanDb = 10f, maxSpanDb = 40f).apply { reset(0L) }
        narrow.feed(bandFrame(noiseDb = -90f, peakDb = -10f))
        assertEquals(-4f, narrow.range.topDb, 0.001f)
        assertEquals(-44f, narrow.range.bottomDb, 0.001f)

        narrow.feed(
            bandFrame(noiseDb = -100f, peakDb = -60f),
            frames = 10,
            startMs = 2000L,
        )
        assertEquals(-4f, narrow.range.topDb, 0.001f)
        assertEquals(-44f, narrow.range.bottomDb, 0.001f)
        assertEquals(40f, narrow.range.topDb - narrow.range.bottomDb, 0.001f)

        val clipped = AutoDbRange().apply { reset(0L) }
        val loud = clipped.update(bandFrame(noiseDb = -130f, peakDb = 10f), 100f, 5000f, 1000L)
        assertEquals(0f, loud.topDb, 0.001f)
        assertEquals(-120f, loud.bottomDb, 0.001f)
        clipped.feed(
            bandFrame(noiseDb = -110f, peakDb = -70f),
            frames = 10,
            startMs = 2000L,
        )
        assertEquals(0f, clipped.range.topDb, 0.001f)
        assertEquals(-116f, clipped.range.bottomDb, 0.001f)
    }

    @Test
    fun lowerBoundUsesHighPercentileAndIgnoresIsolatedDeepDips() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(
            bandFrame(noiseDb = -90f, peakDb = -40f),
            frames = 18,
            startMs = 1000L,
        )
        assertEquals(-96f, auto.range.bottomDb, 0.001f)
        // Two deep noise frames are well below the 90th percentile of the
        // collected floor samples, so the bottom does not follow them.
        auto.feed(
            bandFrame(noiseDb = -125f, peakDb = -40f),
            frames = 2,
            startMs = 2000L,
        )
        assertEquals(-96f, auto.range.bottomDb, 0.001f)
    }

    @Test
    fun noisyFloorJitterDoesNotMoveBottom() {
        val auto = AutoDbRange().apply { reset(0L) }
        var now = 1000L
        repeat(20) { i ->
            val noise = if (i % 2 == 0) -90f else -100f
            val range = auto.update(
                bandFrame(noiseDb = noise, peakDb = -40f),
                100f,
                5000f,
                now,
            )
            assertEquals("bottom moved at frame $i", -96f, range.bottomDb, 0.001f)
            now += 25L
        }
    }

    @Test
    fun floorLocksAfterTenSecondsAndIgnoresLaterNoiseChanges() {
        val auto = AutoDbRange().apply { reset(0L) }
        // First measured frame starts the 10 s estimation clock.
        auto.feed(
            bandFrame(noiseDb = -90f, peakDb = -40f),
            frames = 5,
            startMs = 1000L,
        )
        assertEquals(-96f, auto.range.bottomDb, 0.001f)
        // 10 999 ms is 9 999 ms after the first sample: still estimating.
        val unlocked = auto.update(
            bandFrame(noiseDb = -90f, peakDb = -40f),
            100f,
            5000f,
            10_999L,
        )
        assertEquals(-96f, unlocked.bottomDb, 0.001f)
        val locked = auto.update(
            bandFrame(noiseDb = -90f, peakDb = -40f),
            100f,
            5000f,
            11_000L,
        )
        assertEquals(-96f, locked.bottomDb, 0.001f)

        val later = auto.feed(
            bandFrame(noiseDb = -60f, peakDb = -40f),
            frames = 10,
            startMs = 12_000L,
        )
        assertEquals(-96f, later.bottomDb, 0.001f)
        // The peak can still raise the top and shrink the upper bound's fit.
        val louder = auto.feed(
            bandFrame(noiseDb = -60f, peakDb = -10f),
            frames = 5,
            startMs = 13_000L,
        )
        assertEquals(-4f, louder.topDb, 0.001f)
        assertEquals(-96f, louder.bottomDb, 0.001f)
    }

    @Test
    fun resetStatsRestartsTheFloorEstimationPeriod() {
        val auto = AutoDbRange().apply { reset(0L) }
        auto.feed(
            bandFrame(noiseDb = -90f, peakDb = -40f),
            frames = 5,
            startMs = 1000L,
        )
        auto.update(
            bandFrame(noiseDb = -90f, peakDb = -40f),
            100f,
            5000f,
            11_000L,
        )
        assertEquals(-96f, auto.range.bottomDb, 0.001f)

        auto.resetStats()
        val fresh = auto.update(
            bandFrame(noiseDb = -60f, peakDb = -40f),
            100f,
            5000f,
            12_000L,
        )
        assertEquals(-66f, fresh.bottomDb, 0.001f)
    }
}
