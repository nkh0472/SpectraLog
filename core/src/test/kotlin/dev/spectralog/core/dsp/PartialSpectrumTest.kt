package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class PartialSpectrumTest {
    private fun sine(fs: Int, n: Int, freq: Float, amplitude: Float = 0.4f): FloatArray =
        FloatArray(n) { (amplitude * sin(2.0 * PI * freq * it / fs)).toFloat() }

    @Test
    fun computeWindowRejectsInvalidRanges() {
        assertInvalid { SpectrumComputeWindow(0f, 100f) }
        assertInvalid { SpectrumComputeWindow(-10f, 100f) }
        assertInvalid { SpectrumComputeWindow(Float.NaN, 100f) }
        assertInvalid { SpectrumComputeWindow(20f, Float.POSITIVE_INFINITY) }
        assertInvalid { SpectrumComputeWindow(100f, 100f) }
        assertInvalid { SpectrumComputeWindow(200f, 100f) }
        SpectrumComputeWindow(20f, 20000f)
    }

    private fun assertInvalid(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun fftPartialFrameMatchesFullInsideRangeAndKeepsLayout() {
        val fs = 48000
        val n = 1024
        val input = sine(fs, n, 1000f)
        val full = SpectrumAnalyzer(fs, n).analyze(input)
        val window = SpectrumComputeWindow(500f, 2000f)
        val partial = SpectrumAnalyzer(fs, n).analyze(input, computeWindow = window)

        assertEquals(full.binCount, partial.binCount)
        assertEquals(full.fftSize, partial.fftSize)
        assertEquals(full.sampleRate, partial.sampleRate)
        assertEquals(full.isUniformFft, partial.isUniformFft)
        assertNull(full.computedRange)
        assertTrue(full.isFullSpectrum)
        val range = partial.computedRange
        assertNotNull(range)
        assertFalse(partial.isFullSpectrum)

        val expectedVis = partial.binsForRange(500f, 2000f)!!
        assertTrue(range!!.first <= expectedVis.first - 1 || range.first == 0)
        assertTrue(range.last >= expectedVis.last + 1 || range.last == partial.binCount - 1)
        for (i in range) {
            assertEquals("bin $i", full.binsDb[i], partial.binsDb[i], 0f)
        }
        for (i in 0 until partial.binCount) {
            if (i !in range) {
                assertEquals("hidden bin $i", -140f, partial.binsDb[i], 0f)
            }
        }
        // DC and Nyquist are far outside the window and stay at the floor.
        assertEquals(-140f, partial.binsDb[0], 0f)
        assertEquals(-140f, partial.binsDb[partial.binCount - 1], 0f)
    }

    @Test
    fun ninetySixKilohertzWindowCoveringNyquistMatchesFullFrame() {
        val fs = 96000
        val n = 16384 // Power-of-two FFT: 5.859375 Hz bins.
        val input = highBandSines96k(n)
        val full = SpectrumAnalyzer(fs, n, subtractDc = false).analyze(input)
        val partial = SpectrumAnalyzer(fs, n, subtractDc = false).analyze(
            input,
            computeWindow = SpectrumComputeWindow(10f, 48000f),
        )
        val range = partial.computedRange
        assertNotNull(range)
        assertTrue(partial.isFullSpectrum)
        assertEquals(0, range!!.first)
        assertEquals(full.binCount - 1, range.last)
        assertEquals(48000f, partial.frequencyOfBin(range.last), 0f)
        for (i in 0 until full.binCount) {
            assertEquals("bin $i", full.binsDb[i], partial.binsDb[i], 0f)
        }
        for (target in listOf(22000, 30000, 47000)) {
            val bin = kotlin.math.round(target.toDouble() * n / fs).toInt()
            assertEquals(target.toFloat(), full.frequencyOfBin(bin), 5.86f)
            assertEquals("$target Hz", -6.0206, full.binsDb[bin].toDouble(), 0.2)
        }
    }

    @Test
    fun ninetySixKilohertzUpperHalfWindowKeepsHighBinsAndFloorsTheRest() {
        val fs = 96000
        val n = 16384
        val input = highBandSines96k(n)
        val full = SpectrumAnalyzer(fs, n, subtractDc = false).analyze(input)
        val partial = SpectrumAnalyzer(fs, n, subtractDc = false).analyze(
            input,
            computeWindow = SpectrumComputeWindow(24000f, 48000f),
        )
        val range = partial.computedRange
        assertNotNull(range)
        assertEquals(partial.binCount - 1, range!!.last)
        assertTrue(range.first <= partial.binForFrequency(24000f) - 1)
        for (target in listOf(30000, 47000)) {
            val bin = kotlin.math.round(target.toDouble() * n / fs).toInt()
            assertEquals("$target Hz", full.binsDb[bin], partial.binsDb[bin], 0f)
            assertEquals("$target Hz", -6.0206, partial.binsDb[bin].toDouble(), 0.2)
        }
        // The ~22 kHz bin sits below the visible upper half and is not computed.
        val below = kotlin.math.round(22000.0 * n / fs).toInt()
        assertFalse(below in range)
        assertEquals(-140f, partial.binsDb[below], 0f)
    }

    /** Three 0.5-amplitude sines at the bin centres nearest 22, 30 and 47 kHz (fs = 96 kHz). */
    private fun highBandSines96k(n: Int): FloatArray {
        val fs = 96000
        val targets = listOf(22000, 30000, 47000)
        return FloatArray(n) { i ->
            var value = 0.0
            for (target in targets) {
                val bin = kotlin.math.round(target.toDouble() * n / fs).toInt()
                val centre = bin * fs.toFloat() / n
                value += 0.5 * sin(2.0 * PI * centre * i / fs)
            }
            value.toFloat()
        }
    }

    @Test
    fun fftWindowCoveringEverythingMatchesFullFrame() {
        val fs = 48000
        val n = 512
        val input = sine(fs, n, 3000f)
        val full = SpectrumAnalyzer(fs, n).analyze(input)
        val partial = SpectrumAnalyzer(fs, n).analyze(
            input,
            computeWindow = SpectrumComputeWindow(20f, 24000f),
        )
        assertNotNull(partial.computedRange)
        assertTrue(partial.isFullSpectrum)
        assertEquals(0, partial.computedRange!!.first)
        assertEquals(partial.binCount - 1, partial.computedRange!!.last)
        for (i in 0 until full.binCount) {
            assertEquals("bin $i", full.binsDb[i], partial.binsDb[i], 0f)
        }
    }

    @Test
    fun fftDisplayColumnsAndPeaksSeeTheSameValuesInTheWindow() {
        val fs = 48000
        val n = 1024
        val input = sine(fs, n, 1000f)
        val full = SpectrumAnalyzer(fs, n).analyze(input)
        val partial = SpectrumAnalyzer(fs, n).analyze(
            input,
            computeWindow = SpectrumComputeWindow(400f, 2400f),
        )
        val map = DisplayMap(minHz = 400f, maxHz = 2400f, topDb = 0f, bottomDb = -120f)
        for (column in 0 until 240) {
            assertEquals(
                "column $column",
                map.dbForColumn(full, column, 240),
                map.dbForColumn(partial, column, 240),
                0.0001f,
            )
        }
        val fullPeaks = PeakDetector.findDisplayPeaks(full, 400f, 2400f, maxPeaks = 4)
        val partialPeaks = PeakDetector.findDisplayPeaks(partial, 400f, 2400f, maxPeaks = 4)
        assertEquals(fullPeaks.map { it.bin }, partialPeaks.map { it.bin })
        assertEquals(fullPeaks.map { it.db }, partialPeaks.map { it.db })
        val floorFrame = PeakDetector.findPeaks(partial, 400f, 2400f, maxPeaks = 4, minDb = -120f)
        assertEquals(fullPeaks.map { it.bin }, floorFrame.map { it.bin })
    }

    @Test
    fun thirdOctavePartialFrameMatchesFullVisibleBands() {
        val fs = 48000
        val hop = 1024
        val analyzerFull = ThirdOctave.create(fs)
        val analyzerPartial = ThirdOctave.create(fs)
        val window = SpectrumComputeWindow(700f, 1400f)
        val input = sine(fs, hop, 1000f)
        var full: SpectrumFrame? = null
        var partial: SpectrumFrame? = null
        repeat(20) {
            full = analyzerFull.analyze(input, timestampMs = it.toLong())
            partial = analyzerPartial.analyze(input, timestampMs = it.toLong(), computeWindow = window)
        }
        val f = full!!
        val p = partial!!
        val range = p.computedRange
        assertNotNull(range)
        assertFalse(p.isFullSpectrum)
        assertEquals(f.binCount, p.binCount)
        assertEquals(f.analysisMode, p.analysisMode)
        val visible = p.binsForRange(window.minHz, window.maxHz)!!
        val centres = f.binFrequenciesHz!!
        assertTrue("lower interpolation neighbour", range!!.first <= centres.indexOfFirst { it == 800f })
        assertTrue("upper interpolation neighbour", range.last >= centres.indexOfFirst { it == 1250f })
        assertTrue(range.first <= visible.first)
        assertTrue(range.last >= visible.last)
        for (band in 0 until p.binCount) {
            if (band in range) {
                assertEquals("band ${centres[band]}", f.binsDb[band], p.binsDb[band], 0.0001f)
            } else {
                assertEquals("hidden band ${centres[band]}", -140f, p.binsDb[band], 0f)
            }
        }
        val hub = centres.indexOfFirst { it == 1000f }
        assertTrue(p.binsDb[hub] > -15f)
    }

    @Test
    fun hiddenBandStateIsResetSoReentryStartsFresh() {
        val fs = 48000
        val hop = 512
        val full = ConstantQ.create(fs)
        val partial = ConstantQ.create(fs)
        val highWindow = SpectrumComputeWindow(5000f, 12000f)
        val lowWindow = SpectrumComputeWindow(20f, 100f)
        val loud = sine(fs, hop, 40f, amplitude = 0.8f)
        val centre = ConstantQ.centerFrequencies(fs).indexOfFirst { it >= 5000f }
        // Prime the low bands in both analysers with a strong 40 Hz tone.
        repeat(5) {
            full.analyze(loud, timestampMs = it.toLong())
            partial.analyze(loud, timestampMs = it.toLong(), computeWindow = highWindow)
        }
        // The low band is hidden now, so the partial analyser reset it.
        assertEquals(-140f, partial.analyze(loud, computeWindow = highWindow).binsDb[0], 0f)
        // Bring the low band back: it must behave like a freshly started analyser.
        val fresh = ConstantQ.create(fs)
        val expected = fresh.analyze(loud, timestampMs = 99L).binsDb[0]
        val reenteredFrame = partial.analyze(loud, timestampMs = 99L, computeWindow = lowWindow)
        val reentered = reenteredFrame.binsDb[0]
        val stillPrimed = full.analyze(loud, timestampMs = 99L).binsDb[0]
        assertEquals(expected, reentered, 0.0001f)
        assertTrue("fresh and primed differ for a 40 Hz tone", kotlin.math.abs(expected - stillPrimed) > 0.01f)
        // Bands outside the low window stay hidden and at the floor.
        assertEquals(-140f, reenteredFrame.binsDb[centre], 0f)
    }

    @Test
    fun bandPartialRangeCoversInterpolationWhenNoCentreIsInside() {
        val fs = 48000
        val analyzer = ThirdOctave.create(fs)
        val between = SpectrumComputeWindow(1050f, 1150f)
        val frame = analyzer.analyze(sine(fs, 256, 1100f), computeWindow = between)
        val centres = frame.binFrequenciesHz!!
        val range = frame.computedRange!!
        // Neighbours on both sides of the 1050..1150 Hz gap must be computed so
        // DisplayMap can interpolate between them.
        assertTrue(centres[range.first] <= 1000f)
        assertTrue(centres[range.last] >= 1250f)
        assertEquals(-140f, frame.binsDb[centres.indexOfFirst { it == 20000f }], 0f)
    }

    @Test
    fun transformsPropagateComputedRange() {
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 8,
            binsDb = floatArrayOf(-140f, -140f, -40f, -140f, -140f),
            timestampMs = 0L,
            computedRange = 2..2,
        )
        assertEquals(2..2, frame.copy().computedRange)
        val averaged = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2).process(frame)
        assertEquals(2..2, averaged.computedRange)
        assertFalse(averaged.isFullSpectrum)
    }

    @Test
    fun outputBufferIsReusedAndKeepsFrameSemantics() {
        val fs = 48000
        val hop = 1024
        val window = SpectrumComputeWindow(700f, 1400f)
        val centres = ThirdOctave.centerFrequencies(fs)
        val input = FloatArray(hop) {
            (0.3 * sin(2.0 * PI * 1000.0 * it / fs) + 0.3 * sin(2.0 * PI * 3150.0 * it / fs)).toFloat()
        }
        val allocated = ThirdOctave.create(fs)
        val reused = ThirdOctave.create(fs)
        val out = FloatArray(centres.size)
        var expected: SpectrumFrame? = null
        var actual: SpectrumFrame? = null
        repeat(5) {
            expected = allocated.analyze(input, timestampMs = it.toLong(), computeWindow = window)
            actual = reused.analyze(input, timestampMs = it.toLong(), computeWindow = window, outDb = out)
        }
        assertSame(out, actual!!.binsDb)
        assertEquals(expected!!.computedRange, actual.computedRange)
        for (b in centres.indices) {
            assertEquals("band $b", expected.binsDb[b], out[b], 0f)
        }
        // Reusing the buffer with a different span overwrites old active values:
        // hidden bands return to the floor and newly active bands are computed.
        val wide = reused.analyze(
            input,
            timestampMs = 99L,
            computeWindow = SpectrumComputeWindow(2000f, 4000f),
            outDb = out,
        )
        assertSame(out, wide.binsDb)
        assertEquals(19..24, wide.computedRange)
        assertEquals(-140f, out[centres.indexOfFirst { it == 1000f }], 0f)
        assertTrue("reused buffer got a new active band", out[centres.indexOfFirst { it == 3150f }] > -100f)
        assertEquals(-140f, out[0], 0f)
    }

    @Test
    fun outputBufferValidationRejectsWrongSizeAndAliases() {
        val fs = 48000
        val analyzer = ThirdOctave.create(fs)
        val bands = analyzer.bandCount
        val samples = FloatArray(bands) { (0.1 * sin(2.0 * PI * 1000.0 * it / fs)).toFloat() }
        val frame = analyzer.analyze(samples)
        assertInvalid { analyzer.analyze(samples, outDb = FloatArray(bands - 1)) }
        assertInvalid { analyzer.analyze(samples, outDb = FloatArray(bands + 1)) }
        assertInvalid { analyzer.analyze(samples, outDb = samples) }
        assertInvalid { analyzer.analyze(samples, outDb = frame.binFrequenciesHz) }
    }

    @Test
    fun panningKeepsOverlappingBandsContinuousAndStartsEnteringBandsFresh() {
        val fs = 48000
        val hop = 512
        val centres = ConstantQ.centerFrequencies(fs)
        val leftWindow = SpectrumComputeWindow(30f, 60f)
        val rightWindow = SpectrumComputeWindow(45f, 90f)
        val input = FloatArray(hop) {
            (0.5 * sin(2.0 * PI * 40.0 * it / fs) + 0.3 * sin(2.0 * PI * 80.0 * it / fs)).toFloat()
        }
        val full = ConstantQ.create(fs)
        val partial = ConstantQ.create(fs)
        repeat(40) {
            full.analyze(input, timestampMs = it.toLong())
            partial.analyze(input, timestampMs = it.toLong(), computeWindow = leftWindow)
        }
        val leftFull = full.analyze(input, timestampMs = 40L)
        val leftFrame = partial.analyze(input, timestampMs = 40L, computeWindow = leftWindow)
        val leftRange = leftFrame.computedRange!!
        for (b in leftRange) {
            assertEquals("left band $b", leftFull.binsDb[b], leftFrame.binsDb[b], 0.0001f)
        }
        val rightFull = full.analyze(input, timestampMs = 41L)
        val rightFrame = partial.analyze(input, timestampMs = 41L, computeWindow = rightWindow)
        val rightRange = rightFrame.computedRange!!
        val firstVisibleRight = centres.indexOfFirst { it >= 45f }
        val lastVisibleRight = centres.indexOfLast { it <= 90f }
        assertEquals((firstVisibleRight - 1)..maxOf(lastVisibleRight + 1, firstVisibleRight), rightRange)
        val overlap = maxOf(leftRange.first, rightRange.first)..minOf(leftRange.last, rightRange.last)
        assertTrue("ranges overlap", overlap.first <= overlap.last)
        for (b in overlap) {
            assertEquals("overlap band $b", rightFull.binsDb[b], rightFrame.binsDb[b], 0.0001f)
        }
        for (b in leftRange) {
            if (b !in rightRange) assertEquals("left-only band $b", -140f, rightFrame.binsDb[b], 0f)
        }
        // The 80 Hz band enters the active span with this hop: it must match an
        // analyser that never saw earlier hops, not the continuously primed one.
        val entering = centres.indexOfFirst { it >= 79.5f }
        assertTrue(entering in rightRange && entering !in leftRange)
        val freshFrame = ConstantQ.create(fs).analyze(input, timestampMs = 41L, computeWindow = rightWindow)
        assertEquals(freshFrame.binsDb[entering], rightFrame.binsDb[entering], 0.0001f)
        assertTrue(
            "entering band must not reuse hidden history",
            kotlin.math.abs(freshFrame.binsDb[entering] - rightFull.binsDb[entering]) > 0.01f,
        )
        // A second hop on the new span keeps the overlapping bands continuous.
        val rightFull2 = full.analyze(input, timestampMs = 42L)
        val rightFrame2 = partial.analyze(input, timestampMs = 42L, computeWindow = rightWindow)
        for (b in overlap) {
            assertEquals("overlap band $b hop 2", rightFull2.binsDb[b], rightFrame2.binsDb[b], 0.0001f)
        }
    }

    @Test
    fun zoomingOutRecomputesPreviouslyHiddenBandsFresh() {
        val fs = 48000
        val hop = 512
        val full = ConstantQ.create(fs)
        val partial = ConstantQ.create(fs)
        val highWindow = SpectrumComputeWindow(5000f, 12000f)
        val loud = sine(fs, hop, 40f, amplitude = 0.8f)
        val highBand = ConstantQ.centerFrequencies(fs).indexOfFirst { it >= 5000f }
        repeat(5) {
            full.analyze(loud, timestampMs = it.toLong())
            partial.analyze(loud, timestampMs = it.toLong(), computeWindow = highWindow)
        }
        val zoomedIn = partial.analyze(loud, timestampMs = 5L, computeWindow = highWindow)
        full.analyze(loud, timestampMs = 5L)
        assertEquals(-140f, zoomedIn.binsDb[0], 0f)
        // Zoom back out to the whole spectrum: the next frame computes the
        // previously hidden bands again from this hop only (fresh start).
        val fullFrame = full.analyze(loud, timestampMs = 6L)
        val zoomedOut = partial.analyze(loud, timestampMs = 6L)
        assertNull(zoomedOut.computedRange)
        assertTrue(zoomedOut.isFullSpectrum)
        val freshValue = ConstantQ.create(fs).analyze(loud, timestampMs = 6L).binsDb[0]
        assertEquals(freshValue, zoomedOut.binsDb[0], 0.0001f)
        assertTrue(
            "fresh and continuously primed differ for a 40 Hz tone",
            kotlin.math.abs(freshValue - fullFrame.binsDb[0]) > 0.01f,
        )
        assertTrue("re-entered band is no longer the floor placeholder", zoomedOut.binsDb[0] > -140f)
        // Bands that stayed active across the zoom keep their continuous state.
        assertEquals(fullFrame.binsDb[highBand], zoomedOut.binsDb[highBand], 0.0001f)
    }

    @Test
    fun windowChangesThatKeepTheActiveSpanDoNotResetBands() {
        val fs = 48000
        val hop = 512
        val centres = ConstantQ.centerFrequencies(fs)
        val spanA = SpectrumComputeWindow(22.0f, 26.0f)
        val spanB = SpectrumComputeWindow(22.4f, 26.5f)
        val tone = sine(fs, hop, 23f, amplitude = 0.7f)
        val full = ConstantQ.create(fs)
        val partial = ConstantQ.create(fs)
        val expectedRange = (centres.indexOfFirst { it >= 22.0f } - 1)..
            maxOf(centres.indexOfLast { it <= 26.0f } + 1, centres.indexOfFirst { it >= 22.0f })
        val rangeB = (centres.indexOfFirst { it >= 22.4f } - 1)..
            maxOf(centres.indexOfLast { it <= 26.5f } + 1, centres.indexOfFirst { it >= 22.4f })
        assertEquals("both windows select the same bands", expectedRange, rangeB)
        repeat(10) {
            full.analyze(tone, timestampMs = it.toLong())
            val frame = partial.analyze(tone, timestampMs = it.toLong(), computeWindow = spanA)
            assertEquals(expectedRange, frame.computedRange)
        }
        // A different window covering the same active span must not reset state.
        repeat(5) {
            val fullFrame = full.analyze(tone, timestampMs = 10L + it)
            val frame = partial.analyze(tone, timestampMs = 10L + it, computeWindow = spanB)
            assertEquals(expectedRange, frame.computedRange)
            for (b in expectedRange) {
                assertEquals("band $b hop $it", fullFrame.binsDb[b], frame.binsDb[b], 0.0001f)
            }
        }
    }
}
