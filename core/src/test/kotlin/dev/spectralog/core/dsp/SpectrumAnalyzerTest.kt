package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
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
}
