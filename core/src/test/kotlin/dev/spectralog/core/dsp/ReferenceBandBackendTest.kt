package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Tests for the portable [ReferenceBandBackend], the analyzer's injectable
 * [BandBackend] path and the reset/alpha/floor boundaries between them.
 */
class ReferenceBandBackendTest {
    private data class Layout(
        val sampleRate: Int,
        val centers: FloatArray,
        val q: Float,
        val analysisMode: AnalysisMode,
    )

    private class RecordingBackend(private val delegate: BandBackend) : BandBackend by delegate {
        val resets = mutableListOf<IntRange>()
        val resetCalls = mutableListOf<IntRange>()
        val analyzed = mutableListOf<IntRange>()
        val alphas = mutableListOf<FloatArray>()
        var fullResets = 0
        var closes = 0

        override fun resetBands(bands: IntRange) {
            resets.add(bands)
            delegate.resetBands(bands)
        }

        override fun reset() {
            fullResets++
            delegate.reset()
        }

        override fun analyzeHop(
            samples: FloatArray,
            offset: Int,
            hopSamples: Int,
            activeBands: IntRange,
            alpha: FloatArray,
            outDb: FloatArray,
        ) {
            analyzed.add(activeBands)
            alphas.add(alpha.copyOfRange(0, activeBands.last + 1))
            delegate.analyzeHop(samples, offset, hopSamples, activeBands, alpha, outDb)
        }

        override fun close() {
            closes++
            delegate.close()
        }
    }

    @Test
    fun injectedReferenceBackendMatchesAnalyzerAcrossRatesModesAndWindows() {
        val layouts = listOf(
            Layout(48000, ThirdOctave.centerFrequencies(48000), ThirdOctave.Q, AnalysisMode.THIRD_OCTAVE),
            Layout(96000, ThirdOctave.centerFrequencies(96000), ThirdOctave.Q, AnalysisMode.THIRD_OCTAVE),
            Layout(48000, ConstantQ.centerFrequencies(48000, binsPerOctave = 24), ConstantQ.qFor(24), AnalysisMode.CQT),
            Layout(96000, ConstantQ.centerFrequencies(96000, binsPerOctave = 12), ConstantQ.qFor(12), AnalysisMode.CQT),
        )
        for (layout in layouts) {
            val hop = 512
            val defaultAnalyzer = BandSpectrumAnalyzer(
                layout.sampleRate, layout.centers, layout.q, layout.analysisMode, floorDb = -120f,
            )
            val backendAnalyzer = BandSpectrumAnalyzer(
                layout.sampleRate, layout.centers, layout.q, layout.analysisMode, floorDb = -120f,
                backend = ReferenceBandBackend(layout.sampleRate, layout.centers, layout.q, floorDb = -120f),
            )
            val windows = listOf(
                null,
                null,
                SpectrumComputeWindow(700f, 1400f),
                SpectrumComputeWindow(700f, 1400f),
                SpectrumComputeWindow(2000f, 4000f),
                SpectrumComputeWindow(700f, 1400f),
                null,
                null,
            )
            var hopIndex = 0
            for (window in windows) {
                if (hopIndex == 5) {
                    defaultAnalyzer.reset()
                    backendAnalyzer.reset()
                }
                val samples = FloatArray(hop) { i ->
                    val n = hopIndex * hop + i
                    (0.4f * sin(2.0 * PI * 1000.0 * n / layout.sampleRate) +
                        0.15f * sin(2.0 * PI * 3000.0 * n / layout.sampleRate) +
                        0.05f * sin(2.0 * PI * 15000.0 * n / layout.sampleRate)).toFloat()
                }
                val expected = defaultAnalyzer.analyze(samples, 0, hop, hopIndex.toLong(), window)
                val actual = backendAnalyzer.analyze(samples, 0, hop, hopIndex.toLong(), window)
                assertEquals("hop $hopIndex range", expected.computedRange, actual.computedRange)
                assertEquals("hop $hopIndex bins", expected.binCount, actual.binCount)
                assertEquals("hop $hopIndex fftSize", expected.fftSize, actual.fftSize)
                assertEquals("hop $hopIndex mode", expected.analysisMode, actual.analysisMode)
                val range = expected.computedRange
                for (b in layout.centers.indices) {
                    if (range == null || b in range) {
                        assertEquals(
                            "layout ${layout.analysisMode}@${layout.sampleRate} hop $hopIndex band $b",
                            expected.binsDb[b],
                            actual.binsDb[b],
                            0.001f,
                        )
                    } else {
                        assertEquals(
                            "floor outside active span, hop $hopIndex band $b",
                            -120f,
                            actual.binsDb[b],
                            0f,
                        )
                    }
                }
                hopIndex++
            }
            defaultAnalyzer.close()
            backendAnalyzer.close()
        }
    }

    @Test
    fun spanChangesResetLeavingAndEnteringBandsOnly() {
        val sampleRate = 48000
        val centers = ThirdOctave.centerFrequencies(sampleRate)
        val q = ThirdOctave.Q
        val recording = RecordingBackend(ReferenceBandBackend(sampleRate, centers, q))
        val analyzer = BandSpectrumAnalyzer(
            sampleRate, centers, q, AnalysisMode.THIRD_OCTAVE, backend = recording,
        )
        val hop = 512
        val full = 0..centers.lastIndex

        analyzer.analyze(FloatArray(hop) { 0.2f }, 0, hop, 0L, null)
        assertEquals(full, recording.analyzed.last())
        // First hop enters every band from the empty span.
        assertEquals(full.toSet(), recording.resets.flatMap { it.toList() }.toSet())
        recording.resets.clear()
        recording.analyzed.clear()
        recording.alphas.clear()

        val windowA = SpectrumComputeWindow(700f, 1400f) // active 15..19
        val windowB = SpectrumComputeWindow(2000f, 4000f) // active 19..24
        val windowC = SpectrumComputeWindow(1900f, 4100f) // same active 19..24
        val steps = listOf(
            windowA to Pair(setOf(0..14, 20..30), emptySet<IntRange>()),
            windowB to Pair(setOf(15..18), setOf(20..24)),
            windowC to Pair(emptySet<IntRange>(), emptySet<IntRange>()),
            // Expanding keeps 19..24 active; only newly entered bands reset.
            null to Pair(emptySet<IntRange>(), setOf(0..18, 25..30)),
        )
        var half = 0.0
        for ((window, expected) in steps) {
            val samples = FloatArray(hop) { i ->
                (0.3f * sin(2.0 * PI * 1000.0 * (half + i) / sampleRate) +
                    0.2f * sin(2.0 * PI * 3000.0 * (half + i) / sampleRate)).toFloat()
            }
            half += hop
            analyzer.analyze(samples, 0, hop, half.toLong(), window)
            val expectedRange = activeRange(centers, window)
            assertEquals("active range", expectedRange, recording.analyzed.last())
            val recorded = recording.resets.flatMap { it.toList() }.toSet()
            val expectedBands = (expected.first + expected.second).flatMap { it.toList() }.toSet()
            assertEquals("cleared bands for window $window", expectedBands, recorded)
            recording.resets.clear()
            val expectedAlpha = FloatArray(centers.size)
            val hopSeconds = hop.toDouble() / sampleRate
            for (b in expectedRange) {
                val timeConstant = max(0.02, q / (PI * centers[b]))
                expectedAlpha[b] = (1.0 - exp(-hopSeconds / timeConstant)).toFloat()
            }
            val actualAlpha = recording.alphas.last()
            for (b in expectedRange) {
                assertEquals("alpha band $b", expectedAlpha[b], actualAlpha[b], 1e-6f)
            }
        }
        analyzer.close()
        assertEquals(1, recording.closes)
    }

    @Test
    fun backendPathKeepsFloorFillComputedRangeAndOutBufferSemantics() {
        val sampleRate = 48000
        val centers = ThirdOctave.centerFrequencies(sampleRate)
        val recording = RecordingBackend(ReferenceBandBackend(sampleRate, centers, ThirdOctave.Q, floorDb = -90f))
        val analyzer = BandSpectrumAnalyzer(
            sampleRate, centers, ThirdOctave.Q, AnalysisMode.THIRD_OCTAVE, floorDb = -90f, backend = recording,
        )
        val outDb = FloatArray(centers.size) { -1f }
        val hop = 512
        val samples = FloatArray(hop) { i -> (0.5f * sin(2.0 * PI * 1000.0 * i / sampleRate)).toFloat() }
        val window = SpectrumComputeWindow(700f, 1400f)
        val frame = analyzer.analyze(samples, 0, hop, 1L, window, outDb)
        assertSame(outDb, frame.binsDb)
        assertEquals(activeRange(centers, window), frame.computedRange)
        val range = frame.computedRange!!
        for (b in centers.indices) {
            if (b !in range) assertEquals("outside span floor", -90f, frame.binsDb[b], 0f)
        }
        assertEquals(range, recording.analyzed.single())
        analyzer.close()
    }

    @Test
    fun resetAndCloseDelegateToBackendAndRestartFresh() {
        val sampleRate = 48000
        val centers = ConstantQ.centerFrequencies(sampleRate, binsPerOctave = 24)
        val q = ConstantQ.qFor(24)
        val recording = RecordingBackend(ReferenceBandBackend(sampleRate, centers, q))
        val analyzer = BandSpectrumAnalyzer(
            sampleRate, centers, q, AnalysisMode.CQT, backend = recording,
        )
        val hop = 512
        val samples = FloatArray(hop) { i ->
            (0.4f * sin(2.0 * PI * 440.0 * (hop + i) / sampleRate)).toFloat()
        }
        analyzer.analyze(samples, 0, hop, 0L, null)
        analyzer.reset()
        assertEquals(1, recording.fullResets)
        recording.resets.clear()
        val afterReset = analyzer.analyze(samples, 0, hop, 1L, null)
        assertEquals((0..centers.lastIndex).toSet(), recording.resets.flatMap { it.toList() }.toSet())
        val fresh = BandSpectrumAnalyzer(
            sampleRate, centers, q, AnalysisMode.CQT,
            backend = ReferenceBandBackend(sampleRate, centers, q),
        )
        val expected = fresh.analyze(samples, 0, hop, 1L, null)
        for (b in centers.indices) {
            assertEquals("band $b after reset", expected.binsDb[b], afterReset.binsDb[b], 0f)
        }
        fresh.close()
        analyzer.close()
        assertEquals(1, recording.closes)
        analyzer.close()
        assertEquals("second close must not double-close the backend", 1, recording.closes)
    }

    @Test
    fun referenceBackendWarmupSeedsFiltersWithoutTouchingOutputState() {
        val sampleRate = 48000
        val centers = ThirdOctave.centerFrequencies(sampleRate)
        val q = ThirdOctave.Q
        val hop = 1200
        val tone = FloatArray(hop * 4) { i -> (0.7f * sin(2.0 * PI * 1000.0 * i / sampleRate)).toFloat() }
        val alpha = FloatArray(centers.size) { b ->
            val timeConstant = max(0.02, q / (PI * centers[b]))
            (1.0 - exp(-(hop.toDouble() / sampleRate) / timeConstant)).toFloat()
        }
        val warmed = ReferenceBandBackend(sampleRate, centers, q)
        val cold = ReferenceBandBackend(sampleRate, centers, q)
        val full = 0..centers.lastIndex
        warmed.warmup(full, tone, 0, tone.size)
        val warmedOut = FloatArray(centers.size)
        val coldOut = FloatArray(centers.size)
        warmed.analyzeHop(tone, 0, hop, full, alpha, warmedOut)
        cold.analyzeHop(tone, 0, hop, full, alpha, coldOut)
        val band = centers.indexOfFirst { it == 1000f }
        assertTrue(
            "warmup should settle the 1 kHz band before its first measured hop",
            warmedOut[band] > coldOut[band],
        )
        // Warmup writes nothing and a zero-length warmup is a no-op.
        val untouched = ReferenceBandBackend(sampleRate, centers, q)
        untouched.warmup(full, FloatArray(0), 0, 0)
        val out = FloatArray(centers.size)
        untouched.analyzeHop(tone, 0, hop, full, alpha, out)
        for (b in centers.indices) assertEquals("band $b", coldOut[b], out[b], 0f)

        assertThrowsIllegalArgument { warmed.warmup(0..centers.size, tone, 0, hop) }
        assertThrowsIllegalArgument { warmed.warmup(2..1, tone, -1, 0) }
        assertThrowsIllegalArgument { warmed.analyzeHop(tone, 0, hop, 0..centers.size, alpha, out) }
        assertThrowsIllegalArgument { warmed.analyzeHop(tone, 0, hop, 0..2, alpha, FloatArray(centers.size - 1)) }
        assertThrowsIllegalArgument { warmed.analyzeHop(tone, 0, hop, 0..2, alpha, tone) }
        assertThrowsIllegalArgument { warmed.analyzeHop(tone, 0, 0, 0..2, alpha, out) }
        assertThrowsIllegalArgument { warmed.analyzeHop(tone, tone.size, hop, 0..2, alpha, out) }
    }

    @Test
    fun bandSpectrumAnalyzerRejectsMismatchedBackendLayout() {
        val sampleRate = 48000
        val centers = ThirdOctave.centerFrequencies(sampleRate)
        assertThrowsIllegalArgument {
            BandSpectrumAnalyzer(
                sampleRate, centers, ThirdOctave.Q, AnalysisMode.THIRD_OCTAVE,
                backend = ReferenceBandBackend(sampleRate, centers.dropLast(1).toFloatArray(), ThirdOctave.Q),
            )
        }
        assertThrowsIllegalArgument {
            BandSpectrumAnalyzer(
                sampleRate, centers, ThirdOctave.Q, AnalysisMode.THIRD_OCTAVE,
                backend = ReferenceBandBackend(96000, ThirdOctave.centerFrequencies(96000), ThirdOctave.Q),
            )
        }
    }

    private fun activeRange(centers: FloatArray, window: SpectrumComputeWindow?): IntRange {
        if (window == null) return 0..centers.lastIndex
        var first = 0
        while (first < centers.size && centers[first] < window.minHz) first++
        var last = centers.size - 1
        while (last >= 0 && centers[last] > window.maxHz) last--
        return (first - 1).coerceIn(0, centers.size - 1)..
            maxOf(last + 1, first).coerceIn(0, centers.size - 1)
    }

    private inline fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        throw AssertionError("Expected IllegalArgumentException")
    }
}
