package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpectrumAnalyzerTest {
    @Test
    fun sineAtBinReadsExpectedDbfsAcrossWindows() {
        val fs = 8192
        val n = 1024
        val freq = 1000f
        val amplitude = 0.5
        val input = FloatArray(n) { (amplitude * sin(2.0 * PI * freq * it / fs)).toFloat() }
        val expectedDb = 20.0 * kotlin.math.log10(amplitude)
        for (window in WindowFunction.entries) {
            val analyzer = SpectrumAnalyzer(fs, n, window, subtractDc = false)
            val frame = analyzer.analyze(input)
            val bin = (freq * n / fs).toInt()
            assertEquals("window $window", expectedDb, frame.binsDb[bin].toDouble(), 0.2)
            val peak = PeakDetector.findPeaks(frame, minHz = 100f, maxHz = 4000f, maxPeaks = 1).first()
            assertEquals("peak bin for $window", bin, peak.bin)
        }
    }

    @Test
    fun subtractDcRemovesOffset() {
        val fs = 48000
        val n = 2048
        val input = FloatArray(n) { 0.4f }
        val withDc = SpectrumAnalyzer(fs, n, WindowFunction.VON_HANN, subtractDc = false).analyze(input)
        val withoutDc = SpectrumAnalyzer(fs, n, WindowFunction.VON_HANN, subtractDc = true).analyze(input)
        assertTrue(withDc.binsDb[0] > -10f)
        assertTrue(withoutDc.binsDb[0] < -100f)
    }

    @Test
    fun displayMapRoundTrips() {
        val map = DisplayMap(logScale = true, minHz = 20f, maxHz = 24000f, topDb = 0f, bottomDb = -120f)
        for (x in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val f = map.xToFrequency(x)
            assertEquals(x, map.frequencyToX(f), 0.0001f)
            val db = map.yToDb(x)
            assertEquals(x, map.dbToY(db), 0.0001f)
        }
        val linear = map.copy(logScale = false, minHz = 100f, maxHz = 1000f)
        assertEquals(550f, linear.xToFrequency(0.5f), 0.01f)
    }

    @Test
    fun levelStatsComputeDbfs() {
        val stats = LevelStats()
        val input = FloatArray(1000) { if (it % 2 == 0) 0.5f else -0.5f }
        stats.addNormalized(input)
        val snap = stats.takeSnapshot()
        assertEquals(-6.0206f, snap.rmsDb, 0.01f)
        assertEquals(-6.0206f, snap.peakDb, 0.01f)
        assertEquals(1000L, snap.sampleCount)
        assertEquals(-160f, stats.takeSnapshot().rmsDb, 0.001f)
    }

    @Test
    fun ninetySixKilohertzFftReadsHighBinsUpToNyquist() {
        val fs = 96000
        val n = 16384 // Power-of-two FFT: 5.859375 Hz bins.
        for (target in listOf(22000, 30000, 47000)) {
            // Probe the bin centre closest to 22 kHz / 30 kHz / 47 kHz.
            val bin = kotlin.math.round(target.toDouble() * n / fs).toInt()
            val centre = bin * fs.toFloat() / n
            val input = FloatArray(n) { sin(2.0 * PI * centre * it / fs).toFloat() }
            val frame = SpectrumAnalyzer(fs, n, WindowFunction.VON_HANN, subtractDc = false)
                .analyze(input)
            assertEquals(fs, frame.sampleRate)
            assertEquals(n / 2 + 1, frame.binCount)
            assertEquals(48000f, frame.frequencyOfBin(frame.binCount - 1), 0f)
            assertEquals(centre, frame.frequencyOfBin(bin), 0f)
            assertEquals(target.toFloat(), centre, 5.86f)
            // A full-scale bin-centred sine reads 0 dBFS, so the policy-driven
            // FFT range needs no extra level scaling above the legacy 24 kHz edge.
            assertEquals("$target Hz", 0.0, frame.binsDb[bin].toDouble(), 0.2)
            val peak = PeakDetector.findPeaks(
                frame,
                minHz = centre - 100f,
                maxHz = centre + 100f,
                maxPeaks = 1,
            ).first()
            assertEquals("peak near $target Hz", bin, peak.bin)
            assertNull(frame.computedRange)
            assertTrue(frame.isFullSpectrum)
        }
    }

    @Test
    fun bandModeCentresStayCappedAtTwentyKilohertzAtNinetySixKilohertz() {
        val third = ThirdOctave.centerFrequencies(96000)
        assertEquals(31, third.size)
        assertEquals(20000f, third.last(), 0f)
        assertEquals(20000f, ThirdOctave.NOMINAL_CENTERS_HZ.last(), 0f)

        val cqt = ConstantQ.centerFrequencies(96000)
        assertEquals(240, cqt.size)
        assertTrue("highest CQT centre ${cqt.last()}", cqt.last() <= 20000f)
        assertTrue("highest CQT centre ${cqt.last()}", cqt.last() > 19800f)
    }
}
