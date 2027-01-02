package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A pure-Kotlin [BandBackend] written only against the public contract. It
 * reproduces the reference analyzer's filter / smoothing / dB semantics using
 * the caller-supplied per-band alpha values, proving the interface can be
 * implemented outside core without Android or JNI types and stays numerically
 * identical to [BandSpectrumAnalyzer].
 */
class BandBackendContractTest {
    @Test
    fun referenceBackendMatchesAnalyzerAcrossFullPartialAndPannedWindows() {
        val sampleRate = 48000
        val hop = 1200
        val centers = ThirdOctave.centerFrequencies(sampleRate)
        val q = ThirdOctave.Q
        val analyzer = BandSpectrumAnalyzer(sampleRate, centers, q, AnalysisMode.THIRD_OCTAVE)
        val backend = ReferenceBandBackend(sampleRate, centers, q)
        val outDb = FloatArray(centers.size)
        val alphas = FloatArray(centers.size) { band ->
            val timeConstant = max(0.02, q / (PI * centers[band]))
            (1.0 - exp(-(hop.toDouble() / sampleRate) / timeConstant)).toFloat()
        }

        var prevRange = IntRange.EMPTY
        var hopIndex = 0
        val windows = listOf(
            null, null, null,
            SpectrumComputeWindow(700f, 1400f),
            SpectrumComputeWindow(700f, 1400f),
            SpectrumComputeWindow(700f, 1400f),
            SpectrumComputeWindow(2000f, 4000f),
            SpectrumComputeWindow(2000f, 4000f),
        )
        for (window in windows) {
            val samples = FloatArray(hop) { i ->
                val n = hopIndex * hop + i
                (0.5f * sin(2.0 * PI * 1000.0 * n / sampleRate) +
                    0.1f * sin(2.0 * PI * 15000.0 * n / sampleRate)).toFloat()
            }
            val frame = analyzer.analyze(samples, 0, hop, hopIndex.toLong(), window)
            val range = activeRange(centers, window)
            if (range != prevRange) {
                for (b in prevRange) {
                    if (b !in range) backend.resetBands(b..b)
                }
                for (b in range) {
                    if (b !in prevRange) backend.resetBands(b..b)
                }
                prevRange = range
            }
            outDb.fill(-999f)
            backend.analyzeHop(samples, 0, hop, range, alphas, outDb)
            for (b in centers.indices) {
                if (b in range) {
                    assertEquals(
                        "hop $hopIndex band $b",
                        frame.binsDb[b],
                        outDb[b],
                        5e-4f,
                    )
                } else {
                    assertEquals("outside active range must stay untouched", -999f, outDb[b], 0f)
                }
            }
            hopIndex++
        }
        backend.close()
    }

    @Test
    fun defaultResetClearsEveryBandBackToFreshState() {
        val sampleRate = 48000
        val hop = 512
        val centers = ConstantQ.centerFrequencies(sampleRate, binsPerOctave = 12)
        val q = ConstantQ.qFor(12)
        val alphas = FloatArray(centers.size) { band ->
            val timeConstant = max(0.02, q / (PI * centers[band]))
            (1.0 - exp(-(hop.toDouble() / sampleRate) / timeConstant)).toFloat()
        }
        val backend = ReferenceBandBackend(sampleRate, centers, q)
        val fresh = ReferenceBandBackend(sampleRate, centers, q)
        val samples = FloatArray(hop) { i ->
            (0.4f * sin(2.0 * PI * 440.0 * (hop + i) / sampleRate)).toFloat()
        }
        val full = 0..centers.lastIndex
        // Prime every band with a different hop, then reset through the
        // interface default and compare against a brand-new backend.
        backend.analyzeHop(FloatArray(hop) { 0.2f }, 0, hop, full, alphas, FloatArray(centers.size))
        backend.reset()
        val actual = FloatArray(centers.size)
        val expected = FloatArray(centers.size)
        backend.analyzeHop(samples, 0, hop, full, alphas, actual)
        fresh.analyzeHop(samples, 0, hop, full, alphas, expected)
        for (b in centers.indices) {
            assertEquals("band $b", expected[b], actual[b], 0f)
        }
        backend.close()
        fresh.close()
    }

    @Test
    fun backendContractExposesIdentityAndRangeBasedReset() {
        val centers = ThirdOctave.centerFrequencies(48000)
        val backend = ReferenceBandBackend(48000, centers, ThirdOctave.Q)
        assertTrue(backend is BandBackend)
        assertEquals(48000, backend.internalSampleRate)
        assertEquals(centers.size, backend.bandCount)
        backend.resetBands(2..4)
        backend.close()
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

    private class ReferenceBandBackend(
        override val internalSampleRate: Int,
        private val centers: FloatArray,
        private val q: Float,
        private val floorDb: Float = -140f,
    ) : BandBackend {
        override val bandCount: Int get() = centers.size
        private val filters = Array(centers.size) { b ->
            BiquadFilter(BiquadFilter.Type.BAND_PASS, centers[b], q, internalSampleRate)
        }
        private val powers = DoubleArray(centers.size)
        private val primed = BooleanArray(centers.size)
        private val floorAmplitude = 10.0.pow(floorDb / 20.0)

        override fun resetBands(bands: IntRange) {
            for (b in bands) {
                filters[b].reset()
                powers[b] = 0.0
                primed[b] = false
            }
        }

        override fun analyzeHop(
            samples: FloatArray,
            offset: Int,
            hopSamples: Int,
            activeBands: IntRange,
            alpha: FloatArray,
            outDb: FloatArray,
        ) {
            val end = offset + hopSamples
            for (b in activeBands) {
                val filter = filters[b]
                var sum = 0.0
                for (i in offset until end) {
                    val y = filter.process(samples[i])
                    sum += y * y
                }
                val meanPower = sum / hopSamples
                val smoothed = if (primed[b]) {
                    powers[b] + alpha[b] * (meanPower - powers[b])
                } else {
                    meanPower
                }
                powers[b] = smoothed
                primed[b] = true
                val amplitude = sqrt(2.0 * smoothed).coerceAtLeast(floorAmplitude)
                outDb[b] = (20.0 * log10(amplitude)).toFloat()
            }
        }
    }
}
