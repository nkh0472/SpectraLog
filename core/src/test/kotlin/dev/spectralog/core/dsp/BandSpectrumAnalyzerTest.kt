package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

class BandSpectrumAnalyzerTest {
    @Test
    fun thirdOctaveCalibratesCentreToneAndBuildsExpectedBands() {
        val fs = 48000
        val amplitude = 0.25
        val analyzer = ThirdOctave.create(fs)
        assertEquals(31, analyzer.bandCount)
        val expectedDb = 20.0 * log10(amplitude)
        val frame = feedSine(analyzer, fs, 1000f, amplitude, seconds = 2.0)
        assertEquals(AnalysisMode.THIRD_OCTAVE, frame.analysisMode)
        assertEquals(0, frame.fftSize)
        assertNotNull(frame.binFrequenciesHz)
        val centres = frame.binFrequenciesHz!!
        val hubBin = centres.indexOfFirst { it == 1000f }
        assertTrue(hubBin >= 0)
        assertEquals("1 kHz band", expectedDb, frame.binsDb[hubBin].toDouble(), 0.35)
        val lower = frame.binsDb[centres.indexOfFirst { it == 800f }]
        val upper = frame.binsDb[centres.indexOfFirst { it == 1250f }]
        assertTrue("800 Hz band should reject 1 kHz", frame.binsDb[hubBin] - lower > 3f)
        assertTrue("1250 Hz band should reject 1 kHz", frame.binsDb[hubBin] - upper > 3f)
    }

    @Test
    fun cqtCalibratesToneAtBandCentre() {
        val fs = 48000
        val amplitude = 0.25
        val analyzer = ConstantQ.create(fs)
        val centres = ConstantQ.centerFrequencies(fs)
        assertEquals(240, centres.size)
        assertEquals(240, analyzer.bandCount)
        val target = centres.indices.minByOrNull { abs(centres[it] - 1000f) }!!
        val expectedDb = 20.0 * log10(amplitude)
        val frame = feedSine(analyzer, fs, centres[target], amplitude, seconds = 2.0)
        assertEquals(AnalysisMode.CQT, frame.analysisMode)
        assertEquals(0, frame.fftSize)
        assertEquals("CQT bin at ${centres[target]} Hz", expectedDb, frame.binsDb[target].toDouble(), 0.4)
        val peak = PeakDetector.findPeaks(frame, minHz = 100f, maxHz = 5000f, maxPeaks = 1).first()
        assertEquals(centres[target], peak.frequencyHz, 0.001f)
    }

    @Test
    fun cqtBinsPerOctaveControlsBandCountAndDerivedQ() {
        val fs = 48000
        assertEquals(120, ConstantQ.centerFrequencies(fs, binsPerOctave = 12).size)
        assertEquals(240, ConstantQ.centerFrequencies(fs, binsPerOctave = 24).size)
        assertEquals(479, ConstantQ.centerFrequencies(fs, binsPerOctave = 48).size)
        assertEquals(ConstantQ.Q, ConstantQ.qFor(), 0.0001f)
        assertEquals(ConstantQ.Q, ConstantQ.qFor(24), 0.0001f)
        assertEquals(16.817f, ConstantQ.qFor(12), 0.001f)
        assertEquals(34.127f, ConstantQ.qFor(24), 0.001f)
        assertEquals(68.751f, ConstantQ.qFor(48), 0.001f)
        assertTrue(ConstantQ.qFor(12) < ConstantQ.qFor(24))
        assertTrue(ConstantQ.qFor(24) < ConstantQ.qFor(48))
        val coarse = ConstantQ.centerFrequencies(fs, binsPerOctave = 12)
        assertEquals(2.0.pow(1.0 / 12.0).toFloat(), coarse[1] / coarse[0], 1e-4f)
        val fine = ConstantQ.centerFrequencies(fs, binsPerOctave = 48)
        assertEquals(2.0.pow(1.0 / 48.0).toFloat(), fine[1] / fine[0], 1e-4f)
    }

    @Test
    fun cqtRejectsNonPositiveBinsPerOctave() {
        assertThrows(IllegalArgumentException::class.java) { ConstantQ.qFor(0) }
        assertThrows(IllegalArgumentException::class.java) { ConstantQ.qFor(-12) }
        assertThrows(IllegalArgumentException::class.java) {
            ConstantQ.centerFrequencies(48000, binsPerOctave = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConstantQ.create(48000, binsPerOctave = -1)
        }
    }

    @Test
    fun cqtCoarseBinsPerOctaveUsesFewerBandsAndCalibratesSameTone() {
        val fs = 48000
        val amplitude = 0.25
        val analyzer = ConstantQ.create(fs, binsPerOctave = 12)
        val centres = ConstantQ.centerFrequencies(fs, binsPerOctave = 12)
        assertEquals(120, analyzer.bandCount)
        val target = centres.indices.minByOrNull { abs(centres[it] - 1000f) }!!
        val frame = feedSine(analyzer, fs, centres[target], amplitude, seconds = 2.0)
        assertEquals(120, frame.binCount)
        assertEquals(centres[target], frame.binFrequenciesHz!![target], 0.001f)
        assertEquals(
            "CQT bin at ${centres[target]} Hz",
            20.0 * log10(amplitude),
            frame.binsDb[target].toDouble(),
            0.5,
        )
    }

    @Test
    fun nonUniformFrameMappingAndPeaks() {
        val freqs = floatArrayOf(100f, 1000f, 10000f)
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-60f, -30f, -80f),
            timestampMs = 0L,
            binFrequenciesHz = freqs,
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        assertEquals(1, frame.binForFrequency(900f))
        assertEquals(2, frame.binForFrequency(6000f))
        assertEquals(1000f, frame.frequencyOfBin(1), 0.001f)
        val peaks = PeakDetector.findPeaks(frame, minHz = 50f, maxHz = 20000f, maxPeaks = 1)
        assertEquals(1, peaks[0].bin)
        assertEquals(1000f, peaks[0].frequencyHz, 0.001f)
        assertEquals(-80f, SpectrumStatistics.noiseFloorDb(frame, 50f, 20000f), 0.001f)

        val map = DisplayMap(logScale = true, minHz = 20f, maxHz = 24000f, topDb = 0f, bottomDb = -120f)
        val col = (map.frequencyToX(1000f) * 100f).toInt().coerceIn(0, 99)
        assertEquals(-30f, map.dbForColumn(frame, col, 100), 0.001f)
    }

    private fun feedSine(
        analyzer: BandSpectrumAnalyzer,
        sampleRate: Int,
        frequency: Float,
        amplitude: Double,
        seconds: Double,
    ): SpectrumFrame {
        val hop = 1200
        val total = (sampleRate * seconds).toInt()
        var sample = 0
        var frame: SpectrumFrame? = null
        while (sample < total) {
            val count = minOf(hop, total - sample)
            val input = FloatArray(count) { i ->
                (amplitude * sin(2.0 * PI * frequency * (sample + i) / sampleRate)).toFloat()
            }
            frame = analyzer.analyze(input, timestampMs = (sample * 1000L) / sampleRate)
            sample += count
        }
        return frame!!
    }
}
