package dev.spectralog.core.signal

import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SpectrumAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class TestSignalSpectrumTest {
    @Test
    fun windowedDcRemovalLeavesNoLowFrequencyStrip() {
        val gen = TestSignalGenerator(48000)
        val buf = FloatArray(4096)
        gen.next(buf)
        val frame = SpectrumAnalyzer(48000, 4096).analyze(buf)
        assertTrue("DC bin=${frame.binsDb[0]}", frame.binsDb[0] < -100f)
        for (i in 1..16) {
            assertTrue("bin $i=${frame.binsDb[i]}", frame.binsDb[i] < -100f)
        }
    }

    @Test
    fun refinedPeakFrequencyIsAccurate() {
        val gen = TestSignalGenerator(48000)
        val buf = FloatArray(4096)
        gen.next(buf)
        val frame = SpectrumAnalyzer(48000, 4096).analyze(buf)
        val peak = PeakDetector.findPeaks(frame, minHz = 100f, maxHz = 4000f, maxPeaks = 2).first()
        assertEquals(1000f, peak.frequencyHz, 5f)
        assertEquals(0.25f, 10.0.pow(peak.db / 20.0).toFloat(), 0.03f)
    }
}
