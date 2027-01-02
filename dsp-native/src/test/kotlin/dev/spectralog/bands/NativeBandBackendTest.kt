package dev.spectralog.bands

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandBackend
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.ReferenceBandBackend
import dev.spectralog.core.dsp.SpectrumComputeWindow
import dev.spectralog.core.dsp.ThirdOctave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * JVM and (when loaded) native tests for [NativeBandBackend].
 *
 * On the JVM the shared library cannot be loaded, so [NativeBandBackend.create]
 * must fall back to [ReferenceBandBackend] and still satisfy the full contract.
 * Tests that need the native kernel are skipped instead of failing when the
 * library is unavailable.
 */
class NativeBandBackendTest {
    private data class Layout(
        val sampleRate: Int,
        val centers: FloatArray,
        val q: Float,
        val analysisMode: AnalysisMode,
        val binsPerOctave: Int?,
    )

    private class FmaBandModel(
        private val sampleRate: Int,
        private val centers: FloatArray,
        q: Float,
        private val floorDb: Float,
    ) {
        private val b0 = FloatArray(centers.size)
        private val b2 = FloatArray(centers.size)
        private val a1 = FloatArray(centers.size)
        private val a2 = FloatArray(centers.size)
        private val z1 = FloatArray(centers.size)
        private val z2 = FloatArray(centers.size)
        private val smoothed = DoubleArray(centers.size)
        private val primed = BooleanArray(centers.size)
        private val floorAmplitude = 10.0.pow(floorDb / 20.0)

        init {
            for (i in centers.indices) {
                val w0 = 2.0 * PI * centers[i] / sampleRate
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                b0[i] = (alpha / a0).toFloat()
                b2[i] = (-alpha / a0).toFloat()
                a1[i] = (-2.0 * cos(w0) / a0).toFloat()
                a2[i] = ((1.0 - alpha) / a0).toFloat()
            }
        }

        fun resetBands(bands: IntRange) {
            for (b in bands) {
                z1[b] = 0f
                z2[b] = 0f
                smoothed[b] = 0.0
                primed[b] = false
            }
        }

        fun analyzeHop(
            samples: FloatArray,
            offset: Int,
            hop: Int,
            activeBands: IntRange,
            alpha: FloatArray,
            outDb: FloatArray,
        ) {
            for (b in activeBands) {
                var acc = 0f
                var sum = 0.0
                var s1 = z1[b]
                var s2 = z2[b]
                val bb0 = b0[b]
                val bb2 = b2[b]
                val aa1 = a1[b]
                val aa2 = a2[b]
                var count = 0
                for (i in 0 until hop) {
                    val x = samples[offset + i]
                    val y = Math.fma(bb0, x, s1)
                    val bx = bb2 * x
                    s1 = Math.fma(-aa1, y, s2)
                    s2 = Math.fma(-aa2, y, bx)
                    acc = Math.fma(y, y, acc)
                    count++
                    if (count == 64) {
                        sum += acc.toDouble()
                        acc = 0f
                        count = 0
                    }
                }
                sum += acc.toDouble()
                z1[b] = s1
                z2[b] = s2
                val mean = sum / hop
                val power = if (primed[b]) {
                    smoothed[b] + alpha[b].toDouble() * (mean - smoothed[b])
                } else {
                    mean
                }
                smoothed[b] = power
                primed[b] = true
                val amplitude = sqrt(2.0 * power).coerceAtLeast(floorAmplitude)
                outDb[b] = (20.0 * kotlin.math.log10(amplitude)).toFloat()
            }
        }

        fun warmup(bands: IntRange, samples: FloatArray, offset: Int, length: Int) {
            for (b in bands) {
                var s1 = z1[b]
                var s2 = z2[b]
                val bb0 = b0[b]
                val bb2 = b2[b]
                val aa1 = a1[b]
                val aa2 = a2[b]
                for (i in 0 until length) {
                    val x = samples[offset + i]
                    val y = Math.fma(bb0, x, s1)
                    val bx = bb2 * x
                    s1 = Math.fma(-aa1, y, s2)
                    s2 = Math.fma(-aa2, y, bx)
                }
                z1[b] = s1
                z2[b] = s2
            }
        }
    }

    private val layouts = listOf(
        Layout(48000, ThirdOctave.centerFrequencies(48000), ThirdOctave.Q, AnalysisMode.THIRD_OCTAVE, null),
        Layout(96000, ThirdOctave.centerFrequencies(96000), ThirdOctave.Q, AnalysisMode.THIRD_OCTAVE, null),
        Layout(48000, ConstantQ.centerFrequencies(48000, binsPerOctave = 24), ConstantQ.qFor(24), AnalysisMode.CQT, 24),
        Layout(96000, ConstantQ.centerFrequencies(96000, binsPerOctave = 12), ConstantQ.qFor(12), AnalysisMode.CQT, 12),
    )

    @Test
    fun createdBackendSatisfiesContractAcrossWindowsAndResets() {
        for (layout in layouts) {
            val hop = 512
            val analyzer = BandSpectrumAnalyzer(
                layout.sampleRate, layout.centers, layout.q, layout.analysisMode, floorDb = -140f,
            )
            val backend = NativeBandBackend.create(layout.sampleRate, layout.centers, layout.q, -140f)
            val tolerance = if (backend is NativeBandBackend) 0.05f else 0.001f
            val windows = listOf(
                null,
                null,
                SpectrumComputeWindow(700f, 1400f),
                SpectrumComputeWindow(700f, 1400f),
                SpectrumComputeWindow(2000f, 4000f),
                SpectrumComputeWindow(700f, 1400f),
                null,
            )
            val alpha = FloatArray(layout.centers.size)
            val out = FloatArray(layout.centers.size)
            var hopIndex = 0
            var previousRange: IntRange? = null
            for (window in windows) {
                if (hopIndex == 5) {
                    analyzer.reset()
                    backend.reset()
                }
                val samples = FloatArray(hop) { i ->
                    val n = hopIndex * hop + i
                    (0.4f * sin(2.0 * PI * 1000.0 * n / layout.sampleRate) +
                        0.15f * sin(2.0 * PI * 3000.0 * n / layout.sampleRate) +
                        0.05f * sin(2.0 * PI * 15000.0 * n / layout.sampleRate)).toFloat()
                }
                val frame = analyzer.analyze(samples, 0, hop, hopIndex.toLong(), window)
                val range = if (window == null) 0..layout.centers.lastIndex else frame.computedRange!!
                applySpanChange(backend, previousRange, range)
                previousRange = range
                fillAlpha(layout, hop, alpha)
                out.fill(-999f)
                backend.analyzeHop(samples, 0, hop, range, alpha, out)
                for (b in layout.centers.indices) {
                    if (b in range) {
                        assertEquals(
                            "${layout.analysisMode}@${layout.sampleRate} hop $hopIndex band $b",
                            frame.binsDb[b],
                            out[b],
                            tolerance,
                        )
                    } else {
                        assertEquals("untouched outside active span, band $b", -999f, out[b], 0f)
                    }
                }
                hopIndex++
            }
            backend.close()
            backend.close()
            analyzer.close()
        }
    }

    @Test
    fun createValidatesLayoutAndRejectsInvalidParameters() {
        assertIllegalArgument { NativeBandBackend.create(0, ThirdOctave.centerFrequencies(48000), 1f) }
        assertIllegalArgument { NativeBandBackend.create(-48000, ThirdOctave.centerFrequencies(48000), 1f) }
        assertIllegalArgument { NativeBandBackend.create(48000, FloatArray(0), 1f) }
        assertIllegalArgument { NativeBandBackend.create(48000, ThirdOctave.centerFrequencies(48000), 0f) }
        assertIllegalArgument { NativeBandBackend.create(48000, ThirdOctave.centerFrequencies(48000), -1f) }
        assertIllegalArgument { NativeBandBackend.create(48000, floatArrayOf(100f, 200f, 50f), 1f) }
        assertIllegalArgument { NativeBandBackend.create(48000, floatArrayOf(100f, 100f), 1f) }
        assertIllegalArgument { NativeBandBackend.create(48000, floatArrayOf(24000f), 1f) }
        assertIllegalArgument { NativeBandBackend.create(48000, floatArrayOf(-1f), 1f) }
    }

    @Test
    fun fallbackIsReferenceWhenNativeLibraryIsUnavailable() {
        assumeFalse("native library loaded on this host", BandNative.isAvailable)
        val sampleRate = 48000
        val centers = ThirdOctave.centerFrequencies(sampleRate)
        val backend = NativeBandBackend.create(sampleRate, centers, ThirdOctave.Q)
        assertTrue(backend is ReferenceBandBackend)
        val samples = FloatArray(64) { (0.3f * sin(2.0 * PI * 1000.0 * it / sampleRate)).toFloat() }
        val out = FloatArray(centers.size)
        val alpha = FloatArray(centers.size)
        fillAlpha(layouts[0], 64, alpha)
        backend.analyzeHop(samples, 0, 64, 0..centers.lastIndex, alpha, out)
        backend.reset()
        backend.close()
    }

    @Test
    fun nativeBackendMatchesReferenceWhenNativeLibraryIsAvailable() {
        assumeTrue("native library not loaded on this host", BandNative.isAvailable)
        for (layout in layouts) {
            if (layout.sampleRate != 48000 && layout.binsPerOctave == 12) continue
            val hop = 512
            val reference = ReferenceBandBackend(layout.sampleRate, layout.centers, layout.q)
            val native = NativeBandBackend.create(layout.sampleRate, layout.centers, layout.q)
            assertTrue("expected the native backend on a device build", native is NativeBandBackend)
            val windows = listOf(
                null,
                SpectrumComputeWindow(700f, 1400f),
                SpectrumComputeWindow(2000f, 4000f),
                SpectrumComputeWindow(1900f, 4100f),
                null,
                SpectrumComputeWindow(700f, 1400f),
            )
            val alpha = FloatArray(layout.centers.size)
            val refOut = FloatArray(layout.centers.size)
            val natOut = FloatArray(layout.centers.size)
            var hopIndex = 0
            var previousRange: IntRange? = null
            for (window in windows) {
                if (hopIndex == 4) {
                    reference.reset()
                    native.reset()
                }
                val samples = FloatArray(hop) { i ->
                    val n = hopIndex * hop + i
                    (0.4f * sin(2.0 * PI * 1000.0 * n / layout.sampleRate) +
                        0.15f * sin(2.0 * PI * 3000.0 * n / layout.sampleRate)).toFloat()
                }
                val range = activeRange(layout.centers, window)
                applySpanChange(reference, previousRange, range)
                applySpanChange(native, previousRange, range)
                previousRange = range
                fillAlpha(layout, hop, alpha)
                refOut.fill(-999f)
                natOut.fill(-999f)
                reference.analyzeHop(samples, 0, hop, range, alpha, refOut)
                native.analyzeHop(samples, 0, hop, range, alpha, natOut)
                for (b in layout.centers.indices) {
                    if (b in range) {
                        assertEquals(
                            "${layout.analysisMode}@${layout.sampleRate} hop $hopIndex band $b",
                            refOut[b],
                            natOut[b],
                            0.05f,
                        )
                    } else {
                        assertEquals("untouched outside active span, band $b", -999f, natOut[b], 0f)
                    }
                }
                hopIndex++
            }
            native.close()
            reference.close()
        }
    }

    @Test
    fun fmaAccumulationModelMatchesReferenceWithinTolerance() {
        for (layout in layouts) {
            val hop = 512
            val reference = ReferenceBandBackend(layout.sampleRate, layout.centers, layout.q, floorDb = -120f)
            val model = FmaBandModel(layout.sampleRate, layout.centers, layout.q, floorDb = -120f)
            val windows = listOf(
                null,
                null,
                SpectrumComputeWindow(700f, 1400f),
                SpectrumComputeWindow(2000f, 4000f),
                SpectrumComputeWindow(1900f, 4100f),
                null,
                SpectrumComputeWindow(700f, 1400f),
            )
            val alpha = FloatArray(layout.centers.size)
            val refOut = FloatArray(layout.centers.size)
            val modOut = FloatArray(layout.centers.size)
            var hopIndex = 0
            var previousRange: IntRange? = null
            for (window in windows) {
                if (hopIndex == 5) {
                    reference.reset()
                    model.resetBands(0..layout.centers.lastIndex)
                }
                val samples = FloatArray(hop) { i ->
                    val n = hopIndex * hop + i
                    (0.4f * sin(2.0 * PI * 1000.0 * n / layout.sampleRate) +
                        0.15f * sin(2.0 * PI * 3000.0 * n / layout.sampleRate) +
                        0.05f * sin(2.0 * PI * 15000.0 * n / layout.sampleRate)).toFloat()
                }
                val range = activeRange(layout.centers, window)
                applySpanChange(reference, previousRange, range)
                applySpanChange(model, previousRange, range)
                previousRange = range
                fillAlpha(layout, hop, alpha)
                // Warm a few hops through the filters only, exactly like a
                // caller priming a re-entered span from history.
                if (hopIndex == 2) {
                    val warm = FloatArray(hop * 2) { i ->
                        (0.3f * sin(2.0 * PI * 1000.0 * i / layout.sampleRate)).toFloat()
                    }
                    val warmRange = activeRange(layout.centers, SpectrumComputeWindow(700f, 1400f))
                    reference.warmup(warmRange, warm, 0, warm.size)
                    model.warmup(warmRange, warm, 0, warm.size)
                }
                refOut.fill(-999f)
                modOut.fill(-999f)
                reference.analyzeHop(samples, 0, hop, range, alpha, refOut)
                model.analyzeHop(samples, 0, hop, range, alpha, modOut)
                for (b in layout.centers.indices) {
                    if (b in range) {
                        assertEquals(
                            "${layout.analysisMode}@${layout.sampleRate} hop $hopIndex band $b",
                            refOut[b],
                            modOut[b],
                            0.01f,
                        )
                    } else {
                        assertEquals("untouched outside active span, band $b", -999f, modOut[b], 0f)
                    }
                }
                hopIndex++
            }
            reference.close()
        }
    }

    private fun fillAlpha(layout: Layout, hop: Int, alpha: FloatArray) {
        val hopSeconds = hop.toDouble() / layout.sampleRate
        for (b in layout.centers.indices) {
            val timeConstant = max(0.02, layout.q / (PI * layout.centers[b]))
            alpha[b] = (1.0 - exp(-hopSeconds / timeConstant)).toFloat()
        }
    }

    private fun applySpanChange(backend: BandBackend, previous: IntRange?, current: IntRange) {
        if (previous == null) {
            for (b in current) backend.resetBands(b..b)
            return
        }
        if (previous == current) return
        for (b in previous) if (b !in current) backend.resetBands(b..b)
        for (b in current) if (b !in previous) backend.resetBands(b..b)
    }

    private fun applySpanChange(model: FmaBandModel, previous: IntRange?, current: IntRange) {
        if (previous == null) {
            model.resetBands(current)
            return
        }
        if (previous == current) return
        for (b in previous) if (b !in current) model.resetBands(b..b)
        for (b in current) if (b !in previous) model.resetBands(b..b)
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

    private inline fun assertIllegalArgument(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        throw AssertionError("Expected IllegalArgumentException")
    }
}
