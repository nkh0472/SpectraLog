package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

class SpectrumPeakScanTest {
    private fun assertMatchesDetector(
        frame: SpectrumFrame,
        minHz: Float,
        maxHz: Float,
        maxPeaks: Int,
    ) {
        val expected = PeakDetector.findDisplayPeaks(
            frame,
            minHz = minHz,
            maxHz = maxHz,
            maxPeaks = maxPeaks,
        )
        val outFreqs = FloatArray(maxPeaks + 3) { Float.NaN }
        val outDbs = FloatArray(maxPeaks + 3) { Float.NaN }
        val count = SpectrumPeakScan.findInto(frame, minHz, maxHz, maxPeaks, outFreqs, outDbs)
        assertEquals("peak count for [$minHz, $maxHz] max=$maxPeaks", expected.size, count)
        for (i in 0 until count) {
            assertEquals("frequency[$i]", expected[i].frequencyHz, outFreqs[i], 0f)
            assertEquals("db[$i]", expected[i].db, outDbs[i], 0f)
        }
        for (i in count until outFreqs.size) {
            assertEquals("untouched frequency[$i]", Float.NaN, outFreqs[i], 0f)
            assertEquals("untouched db[$i]", Float.NaN, outDbs[i], 0f)
        }
    }

    @Test
    fun uniformFftFramesMatchTheCoreDetector() {
        val random = Random(20270102L)
        for (trial in 0 until 300) {
            val fftSize = intArrayOf(16, 32, 64, 256)[trial % 4]
            val binCount = fftSize / 2 + 1
            val bins = FloatArray(binCount) { i ->
                // Quantised levels create ties so stable ordering is exercised.
                val level = -120f + random.nextInt(241).toFloat() * 0.5f
                if (trial % 7 == 0 && i % 5 == 0) -60f else level
            }
            val frame = SpectrumFrame(
                sampleRate = 48000,
                fftSize = fftSize,
                binsDb = bins,
                timestampMs = trial.toLong(),
            )
            val nyquist = 24000f
            val minHz = if (trial % 11 == 0) 0f else random.nextFloat() * nyquist * 0.7f
            val maxHz = if (trial % 13 == 0) nyquist * 1.2f else minHz + random.nextFloat() * (nyquist - minHz) + 1f
            val maxPeaks = trial % 9
            assertMatchesDetector(frame, minHz, maxHz, maxPeaks)
        }
    }

    @Test
    fun bandFramesMatchTheCoreDetector() {
        val random = Random(1808L)
        for (trial in 0 until 250) {
            val binCount = 1 + random.nextInt(120)
            val freqs = FloatArray(binCount)
            var freq = 20f
            for (i in 0 until binCount) {
                freqs[i] = freq
                freq *= 1.02f + random.nextFloat() * 0.05f
            }
            val bins = FloatArray(binCount) {
                -110f + random.nextInt(200).toFloat() * 0.5f
            }
            val frame = SpectrumFrame(
                sampleRate = 96000,
                fftSize = 0,
                binsDb = bins,
                timestampMs = trial.toLong(),
                binFrequenciesHz = freqs,
                analysisMode = if (trial % 2 == 0) AnalysisMode.CQT else AnalysisMode.THIRD_OCTAVE,
            )
            val lo = -10f + random.nextFloat() * 20000f
            val hi = lo + random.nextFloat() * 40000f
            val maxPeaks = random.nextInt(9)
            assertMatchesDetector(frame, lo, hi, maxPeaks)
        }
    }

    @Test
    fun edgeRangesAndShortFramesMatchTheCoreDetector() {
        val tiny = SpectrumFrame(8000, 4, floatArrayOf(-30f, -10f, -20f), 0L)
        for (maxPeaks in 0..4) {
            assertMatchesDetector(tiny, 0f, 4000f, maxPeaks)
            assertMatchesDetector(tiny, 5000f, 1000f, maxPeaks)
            assertMatchesDetector(tiny, -10f, 5000f, maxPeaks)
            assertMatchesDetector( SpectrumFrame(8000, 4, floatArrayOf(-1f, -1f, -1f), 0L), 0f, 4000f, maxPeaks)
        }
        // A single peak exactly at the floor still qualifies (v >= minDb).
        val flat = SpectrumFrame(48000, 8, FloatArray(5) { -90f }, 0L)
        flat.binsDb[2] = -80f
        for (maxPeaks in 0..3) assertMatchesDetector(flat, 20f, 20000f, maxPeaks)
        // Every candidate equal: the detector's stable order keeps the lower bins first.
        val ties = SpectrumFrame(48000, 16, FloatArray(9) { -70f }, 0L)
        for (i in ties.binsDb.indices) if (i % 2 == 1) ties.binsDb[i] = -50f
        for (maxPeaks in 1..8) assertMatchesDetector(ties, 0f, 24000f, maxPeaks)
    }
}
