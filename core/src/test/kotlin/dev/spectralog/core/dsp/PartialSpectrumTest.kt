package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
