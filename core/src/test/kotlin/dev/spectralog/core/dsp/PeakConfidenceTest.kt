package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PeakConfidenceTest {
    @Test
    fun isolatedHighSnrSinePeakScoresHighAndResolves() {
        val fs = 8192
        val n = 1024
        val bin = 128
        val freq = bin * fs.toFloat() / n
        val amplitude = 1.0
        val input = FloatArray(n) { (amplitude * sin(2.0 * PI * freq * it / fs)).toFloat() }
        val analyzer = SpectrumAnalyzer(fs, n, WindowFunction.VON_HANN, subtractDc = false)
        try {
            val frame = analyzer.analyze(input)
            val peak = PeakDetector.findPeaks(
                frame,
                minHz = 100f,
                maxHz = 4000f,
                maxPeaks = 8,
                window = WindowFunction.VON_HANN,
            ).first()
            assertEquals(bin, peak.bin)
            assertEquals(PeakResolvability.RESOLVED, peak.resolvability)
            assertTrue("confidence=${peak.confidence}", peak.confidence >= 0.9f)
        } finally {
            analyzer.close()
        }
    }

    @Test
    fun weakPeakIsLowSnrAndScoresLowerThanStrongPeak() {
        val weakBins = floorFrame(floorDb = -100f).also { it[128] = -97f }
        val strongBins = floorFrame(floorDb = -100f).also { it[128] = -60f }
        val weak = PeakDetector.findPeaks(frame(weakBins)).single()
        val strong = PeakDetector.findPeaks(frame(strongBins)).single()

        assertEquals(128, weak.bin)
        assertEquals(PeakResolvability.LOW_SNR, weak.resolvability)
        assertEquals("low-SNR", weak.resolvability.label)
        assertTrue("weak confidence=${weak.confidence}", weak.confidence < 0.2f)
        assertEquals(PeakResolvability.RESOLVED, strong.resolvability)
        assertTrue(
            "weak=${weak.confidence} strong=${strong.confidence}",
            strong.confidence > weak.confidence + 0.5f,
        )
    }

    @Test
    fun edgePeakIsLabelledEdgeAndScoresLower() {
        val edgeBins = floorFrame(size = 64, floorDb = -100f).also { it[2] = 0f }
        val interiorBins = floorFrame(size = 64, floorDb = -100f).also { it[20] = 0f }
        val edge = PeakDetector.findPeaks(frame(edgeBins, fftSize = 128)).single()
        val interior = PeakDetector.findPeaks(frame(interiorBins, fftSize = 128)).single()

        assertEquals(2, edge.bin)
        assertEquals(PeakResolvability.EDGE, edge.resolvability)
        assertTrue("edge=${edge.confidence}", edge.confidence < interior.confidence)
        assertEquals(PeakResolvability.RESOLVED, interior.resolvability)
        assertTrue("interior=${interior.confidence}", interior.confidence >= 0.99f)
    }

    @Test
    fun closeEqualPeaksAreMergedAndScoreLower() {
        val mergedBins = floorFrame().also {
            it[100] = 0f
            it[101] = -10f
            it[102] = 0f
        }
        val isolatedBins = floorFrame().also { it[100] = 0f }
        val merged = PeakDetector.findPeaks(frame(mergedBins))
        val isolated = PeakDetector.findPeaks(frame(isolatedBins)).single()

        assertEquals(listOf(100, 102), merged.map { it.bin })
        for (peak in merged) {
            assertEquals(PeakResolvability.MERGED, peak.resolvability)
            assertTrue("merged=${peak.confidence}", peak.confidence < isolated.confidence)
            assertTrue("merged=${peak.confidence}", peak.confidence < 0.75f)
        }
        assertEquals(PeakResolvability.RESOLVED, isolated.resolvability)
    }

    @Test
    fun interpolationNearHalfBinLowersConfidence() {
        val centeredBins = floorFrame().also {
            it[99] = -20f
            it[100] = 0f
            it[101] = -20f
        }
        val skewedBins = floorFrame().also {
            it[99] = -20f
            it[100] = 0f
            it[101] = -1f
        }
        val centeredFrame = frame(centeredBins)
        val skewedFrame = frame(skewedBins)
        val centered = PeakDetector.findPeaks(centeredFrame).single()
        val skewed = PeakDetector.findPeaks(skewedFrame).single()

        val binWidthHz = 8192f / 1024
        val delta = PeakDetector.refineFrequency(skewedFrame, 100) / binWidthHz - 100f
        assertEquals(100, skewed.bin)
        assertEquals(PeakResolvability.RESOLVED, skewed.resolvability)
        assertTrue("delta=$delta", abs(delta) > 0.4f)
        assertTrue(
            "skewed=${skewed.confidence} centered=${centered.confidence}",
            skewed.confidence < centered.confidence - 0.15f,
        )
        assertTrue("centered=${centered.confidence}", centered.confidence >= 0.99f)
    }

    @Test
    fun scallopingHintsFollowWindowTableAndFlatTopIsNegligible() {
        val flatTop = PeakDetector.scallopingLossHint(WindowFunction.FLAT_TOP)
        assertTrue(flatTop.negligible)
        assertTrue(flatTop.upperBoundDb <= PeakDetector.NEGLIGIBLE_SCALLOPING_DB)
        assertEquals("negligible", flatTop.label)

        val hann = PeakDetector.scallopingLossHint(WindowFunction.VON_HANN)
        assertFalse(hann.negligible)
        assertTrue(hann.upperBoundDb > PeakDetector.NEGLIGIBLE_SCALLOPING_DB)
        assertTrue(hann.label.startsWith("≤"))

        for (window in WindowFunction.entries) {
            val hint = PeakDetector.scallopingLossHint(window)
            assertTrue("$window bound=${hint.upperBoundDb}", hint.upperBoundDb > 0f && hint.upperBoundDb.isFinite())
            assertEquals(window == WindowFunction.FLAT_TOP, hint.negligible)
            assertTrue("$window main lobe", PeakDetector.mainLobeWidthBins(window) > 0f)
        }
        assertEquals(4f, PeakDetector.mainLobeWidthBins(WindowFunction.VON_HANN))
        assertEquals(2f, PeakDetector.mainLobeWidthBins(WindowFunction.RECTANGULAR))
        assertEquals(8f, PeakDetector.mainLobeWidthBins(WindowFunction.BLACKMAN_HARRIS))
        assertEquals(10f, PeakDetector.mainLobeWidthBins(WindowFunction.FLAT_TOP))
    }

    @Test
    fun defaultPeakListKeepsHistoricalBinsOrderAndValues() {
        val bins = floorFrame(size = 65, floorDb = -100f).also {
            it[10] = -10f
            it[20] = -5f
            it[30] = -20f
            it[40] = -15f
        }
        val spectrumFrame = frame(bins, fftSize = 128)
        val peaks = PeakDetector.findPeaks(spectrumFrame)

        assertEquals(listOf(20, 10, 40, 30), peaks.map { it.bin })
        assertEquals(listOf(-5f, -10f, -15f, -20f), peaks.map { it.db })
        assertEquals(listOf(1280f, 640f, 2560f, 1920f), peaks.map { it.frequencyHz })
        assertEquals(listOf(20, 10), PeakDetector.findPeaks(spectrumFrame, maxPeaks = 2).map { it.bin })
        assertEquals(listOf(20, 10), PeakDetector.findPeaks(spectrumFrame, minDb = -12f).map { it.bin })
    }

    @Test
    fun legacySpectrumPeakConstructorDefaultsToResolved() {
        val peak = SpectrumPeak(bin = 3, frequencyHz = 300f, db = -20f)
        assertEquals(1f, peak.confidence)
        assertEquals(PeakResolvability.RESOLVED, peak.resolvability)
        assertEquals("resolved", peak.resolvability.label)
        assertEquals("merged", PeakResolvability.MERGED.label)
        assertEquals("edge", PeakResolvability.EDGE.label)
    }

    @Test
    fun nonUniformBandFrameIsHandledSafely() {
        val bandFrame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-60f, -30f, -80f),
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(100f, 1000f, 10000f),
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        val peak = PeakDetector.findPeaks(bandFrame, minHz = 50f, maxHz = 20000f, maxPeaks = 1).single()
        assertEquals(1, peak.bin)
        assertEquals(1000f, peak.frequencyHz, 0.001f)
        assertTrue("confidence=${peak.confidence}", peak.confidence in 0f..1f)
        assertEquals(PeakResolvability.EDGE, peak.resolvability)
    }

    @Test
    fun lowSnrTakesPriorityOverEdge() {
        val bins = floorFrame(size = 64, floorDb = -100f).also { it[2] = -97f }
        val peak = PeakDetector.findPeaks(frame(bins, fftSize = 128)).single()
        assertEquals(2, peak.bin)
        assertEquals(PeakResolvability.LOW_SNR, peak.resolvability)
        assertTrue("confidence=${peak.confidence}", peak.confidence < 0.1f)
    }

    @Test
    fun displayPeaksMatchFullPeaksForUiFields() {
        val bins = floorFrame(size = 300, floorDb = -100f).also { values ->
            for (i in 0 until 10) values[20 + i * 26] = -i * 4f
        }
        val full = PeakDetector.findPeaks(
            frame(bins),
            minHz = 100f,
            maxHz = 4000f,
            maxPeaks = 5,
        )
        val display = PeakDetector.findDisplayPeaks(
            frame(bins),
            minHz = 100f,
            maxHz = 4000f,
            maxPeaks = 5,
        )

        assertEquals(
            full.map { Triple(it.bin, it.frequencyHz, it.db) },
            display.map { Triple(it.bin, it.frequencyHz, it.db) },
        )
        assertTrue(display.all { it.confidence == 1f && it.resolvability == PeakResolvability.RESOLVED })
    }

    @Test
    fun displayPeaksHandleNonUniformBandFrames() {
        val bandFrame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-60f, -30f, -80f),
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(100f, 1000f, 10000f),
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        val peak = PeakDetector.findDisplayPeaks(
            bandFrame,
            minHz = 50f,
            maxHz = 20000f,
            maxPeaks = 1,
        ).single()

        assertEquals(1, peak.bin)
        assertEquals(1000f, peak.frequencyHz, 0.001f)
    }

    private fun frame(
        binsDb: FloatArray,
        sampleRate: Int = 8192,
        fftSize: Int = 1024,
    ): SpectrumFrame = SpectrumFrame(
        sampleRate = sampleRate,
        fftSize = fftSize,
        binsDb = binsDb,
        timestampMs = 0L,
    )

    private fun floorFrame(size: Int = 256, floorDb: Float = -120f): FloatArray =
        FloatArray(size) { floorDb }
}
