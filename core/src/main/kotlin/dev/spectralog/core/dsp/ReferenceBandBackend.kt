package dev.spectralog.core.dsp

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure-Kotlin [BandBackend] that mirrors [BandSpectrumAnalyzer] band for band:
 * the same RBJ band-pass resonators, the same hop mean power, the same
 * smoothing update driven by the caller-supplied per-band alpha, and the same
 * amplitude-to-dB conversion with [floorDb] as the lower bound.
 *
 * It is the portable reference used where a native backend cannot be loaded
 * (and in JVM tests), and it keeps the injectable backend path numerically
 * equivalent to the analyzer's built-in implementation.
 */
class ReferenceBandBackend(
    override val internalSampleRate: Int,
    centerFrequenciesHz: FloatArray,
    val q: Float,
    val floorDb: Float = -140f,
) : BandBackend {
    private val centers: FloatArray = centerFrequenciesHz.copyOf()
    private val filters: Array<BiquadFilter>
    private val smoothed = DoubleArray(centers.size)
    private val primed = BooleanArray(centers.size)
    private val floorAmplitude = 10.0.pow(floorDb / 20.0)

    init {
        require(internalSampleRate > 0) { "sampleRate must be positive" }
        require(centers.isNotEmpty()) { "At least one band is required" }
        require(q > 0f) { "q must be positive" }
        for (i in centers.indices) {
            require(centers[i] > 0f && centers[i] < internalSampleRate / 2f) {
                "Band centre ${centers[i]} Hz must be inside (0, Nyquist)"
            }
            if (i > 0) require(centers[i] > centers[i - 1]) { "Band centres must be ascending" }
        }
        filters = Array(centers.size) { i ->
            BiquadFilter(BiquadFilter.Type.BAND_PASS, centers[i], q, internalSampleRate)
        }
    }

    override val bandCount: Int get() = centers.size

    override fun resetBands(bands: IntRange) {
        requireValidBands(bands)
        for (b in bands) {
            filters[b].reset()
            smoothed[b] = 0.0
            primed[b] = false
        }
    }

    override fun warmup(bands: IntRange, samples: FloatArray, offset: Int, length: Int) {
        requireValidBands(bands)
        require(offset >= 0 && length >= 0 && offset + length <= samples.size) {
            "warmup range is outside samples"
        }
        for (b in bands) {
            val filter = filters[b]
            val end = offset + length
            for (i in offset until end) filter.process(samples[i])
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
        requireValidBands(activeBands)
        require(hopSamples > 0) { "hopSamples must be positive" }
        require(offset >= 0 && offset + hopSamples <= samples.size) { "range is outside samples" }
        require(alpha.size >= bandCount) { "alpha must have at least $bandCount entries" }
        require(outDb.size >= bandCount) { "outDb must have at least $bandCount entries" }
        require(outDb !== samples && outDb !== alpha) { "outDb must be a separate output buffer" }
        val end = offset + hopSamples
        for (b in activeBands) {
            val filter = filters[b]
            var sum = 0.0
            for (i in offset until end) {
                val y = filter.process(samples[i])
                sum += y * y
            }
            val meanPower = sum / hopSamples
            val smoothedPower = if (primed[b]) {
                smoothed[b] + alpha[b] * (meanPower - smoothed[b])
            } else {
                meanPower
            }
            smoothed[b] = smoothedPower
            primed[b] = true
            val amplitude = sqrt(2.0 * smoothedPower).coerceAtLeast(floorAmplitude)
            outDb[b] = (20.0 * log10(amplitude)).toFloat()
        }
    }

    private fun requireValidBands(bands: IntRange) {
        if (bands.isEmpty()) return
        require(bands.first >= 0 && bands.last < bandCount) {
            "Band range $bands is outside 0 until $bandCount"
        }
    }
}
