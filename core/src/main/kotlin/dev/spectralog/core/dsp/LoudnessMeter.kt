package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan

/**
 * Single- or multi-channel loudness and true-peak measurements.
 *
 * The LUFS side implements ITU-R BS.1770-4: a K-weighting pre-filter per
 * channel, channel-weight summation, 400 ms blocks with 75 % overlap for the
 * integrated value (absolute -70 LUFS gate and relative -10 LU gate) and ungated
 * 400 ms momentary / 3 s short-term readings. [channelWeights] follows the
 * caller's channel layout; for example stereo uses `[1.0, 1.0]` and 5.1
 * typically uses `[1.0, 1.0, 1.0, 0.0, 1.41, 1.41]` (LFE excluded by weight
 * 0). A weight of 0 still participates in the unweighted RMS and true-peak
 * readings.
 *
 * The RMS side uses the unweighted signal, so it is independent of broadcast
 * loudness conventions and useful as a plain dBFS reference. True peak is
 * tracked with 4x oversampling and is the maximum since [reset], also
 * independent of the channel weights.
 *
 * All state is bounded: a 30-hop ring for momentary/short-term values and a
 * 0.05 LU histogram for gating. Long captures therefore never accumulate PCM.
 */
data class LoudnessSnapshot(
    val integratedLufs: Float,
    val momentaryLufs: Float,
    val shortTermLufs: Float,
    val rmsIntegratedDb: Float,
    val rmsMomentaryDb: Float,
    val rmsShortTermDb: Float,
    /** Maximum true peak since reset in dBTP, or NaN when no samples were seen. */
    val truePeakDb: Float = Float.NaN,
    /** Optional A/C/Z-weighted level summary over the same unfiltered input. */
    val weighting: WeightingStats? = null,
)

class LoudnessMeter(
    private val sampleRate: Int,
    channelWeights: DoubleArray = doubleArrayOf(1.0),
) {
    private val weights = channelWeights.copyOf()
    private val channelCount = weights.size

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(channelCount in 1..MAX_CHANNELS) {
            "channel count $channelCount outside 1..$MAX_CHANNELS"
        }
        require(weights.all { it.isFinite() && it >= 0.0 }) {
            "channel weights must be finite and non-negative"
        }
    }

    private val hopSamples = (sampleRate / 10).coerceAtLeast(1)
    private val hopSeconds = hopSamples.toDouble() / sampleRate

    // K-weighting: high-shelf pre-filter followed by the RLB high-pass.
    private val shelfB0: Double
    private val shelfB1: Double
    private val shelfB2: Double
    private val shelfA1: Double
    private val shelfA2: Double
    private val rlbB0: Double
    private val rlbB1: Double
    private val rlbB2: Double
    private val rlbA1: Double
    private val rlbA2: Double

    init {
        val shelfF0 = 1681.974450955533
        val shelfGainDb = 3.999843853973347
        val shelfQ = 0.7071752369554196
        val k = tan(PI * shelfF0 / sampleRate)
        val vh = 10.0.pow(shelfGainDb / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val a0 = 1.0 + k / shelfQ + k * k
        shelfB0 = (vh + vb * k / shelfQ + k * k) / a0
        shelfB1 = 2.0 * (k * k - vh) / a0
        shelfB2 = (vh - vb * k / shelfQ + k * k) / a0
        shelfA1 = 2.0 * (k * k - 1.0) / a0
        shelfA2 = (1.0 - k / shelfQ + k * k) / a0

        val rlbF0 = 38.13547087602444
        val rlbQ = 0.5003270373238773
        val kr = tan(PI * rlbF0 / sampleRate)
        val ar0 = 1.0 + kr / rlbQ + kr * kr
        rlbB0 = 1.0 / ar0
        rlbB1 = -2.0 / ar0
        rlbB2 = 1.0 / ar0
        rlbA1 = 2.0 * (kr * kr - 1.0) / ar0
        rlbA2 = (1.0 - kr / rlbQ + kr * kr) / ar0
    }

    // Transposed direct-form II state for the two biquads, per channel.
    private val shelfState1 = DoubleArray(channelCount)
    private val shelfState2 = DoubleArray(channelCount)
    private val rlbState1 = DoubleArray(channelCount)
    private val rlbState2 = DoubleArray(channelCount)
    private val truePeaks = Array(channelCount) { TruePeakDetector() }

    private var hopCount = 0
    private var hopEnergyWeighted = 0.0
    private var hopEnergyRaw = 0.0

    private var totalRawEnergy = 0.0
    private var totalRawSamples = 0L

    private val ringWeighted = DoubleArray(RING_HOPS)
    private val ringRaw = DoubleArray(RING_HOPS)
    private var ringPosition = 0
    private var ringFilled = 0

    // Absolute-gate histogram for the integrated LUFS value.
    private val gateCount = LongArray(GATE_BINS)
    private val gateEnergy = DoubleArray(GATE_BINS)
    private var gateBlockCount = 0L
    private var gateBlockEnergy = 0.0
    private var integratedDirty = true
    private var cachedIntegrated = Float.NaN

    fun reset() {
        shelfState1.fill(0.0)
        shelfState2.fill(0.0)
        rlbState1.fill(0.0)
        rlbState2.fill(0.0)
        truePeaks.forEach { it.reset() }
        hopCount = 0
        hopEnergyWeighted = 0.0
        hopEnergyRaw = 0.0
        totalRawEnergy = 0.0
        totalRawSamples = 0L
        ringWeighted.fill(0.0)
        ringRaw.fill(0.0)
        ringPosition = 0
        ringFilled = 0
        gateCount.fill(0L)
        gateEnergy.fill(0.0)
        gateBlockCount = 0L
        gateBlockEnergy = 0.0
        integratedDirty = true
        cachedIntegrated = Float.NaN
    }

    /** Feeds interleaved-free mono samples; only the first [count] are used. */
    fun add(samples: FloatArray, count: Int = samples.size) {
        require(channelCount == 1) {
            "LoudnessMeter has $channelCount channels; use addInterleaved"
        }
        val n = count.coerceIn(0, samples.size)
        for (i in 0 until n) {
            processSample(0, samples[i].toDouble())
            hopCount++
            if (hopCount >= hopSamples) {
                finishHop()
            }
        }
    }

    /**
     * Feeds interleaved multi-channel samples for [frames] frames. Only the
     * first `frames * channelCount` samples are used. Channel order is the same
     * as [channelWeights].
     */
    fun addInterleaved(samples: FloatArray, frames: Int = samples.size / channelCount) {
        require(frames in 0..(samples.size / channelCount)) {
            "frames $frames outside 0..${samples.size / channelCount}"
        }
        var index = 0
        for (f in 0 until frames) {
            for (c in 0 until channelCount) {
                processSample(c, samples[index++].toDouble())
            }
            hopCount++
            if (hopCount >= hopSamples) {
                finishHop()
            }
        }
    }

    private fun processSample(channel: Int, x: Double) {
        val y1 = shelfB0 * x + shelfState1[channel]
        shelfState1[channel] = shelfB1 * x - shelfA1 * y1 + shelfState2[channel]
        shelfState2[channel] = shelfB2 * x - shelfA2 * y1

        val y = rlbB0 * y1 + rlbState1[channel]
        rlbState1[channel] = rlbB1 * y1 - rlbA1 * y + rlbState2[channel]
        rlbState2[channel] = rlbB2 * y1 - rlbA2 * y

        hopEnergyWeighted += weights[channel] * y * y
        hopEnergyRaw += x * x
        totalRawEnergy += x * x
        totalRawSamples++
        truePeaks[channel].add(x)
    }

    private fun finishHop() {
        ringWeighted[ringPosition] = hopEnergyWeighted
        ringRaw[ringPosition] = hopEnergyRaw
        ringPosition = (ringPosition + 1) % RING_HOPS
        if (ringFilled < RING_HOPS) ringFilled++

        if (ringFilled >= MOMENTARY_HOPS) {
            val meanSquare = ringSum(ringWeighted, MOMENTARY_HOPS) /
                (MOMENTARY_HOPS.toDouble() * hopSamples)
            if (meanSquare > 0.0) {
                val lufs = -0.691 + 10.0 * log10(meanSquare)
                if (lufs >= ABSOLUTE_GATE_LUFS) {
                    val bin = ((lufs - GATE_MIN) / GATE_STEP)
                        .toInt().coerceIn(0, GATE_BINS - 1)
                    gateCount[bin]++
                    gateEnergy[bin] += meanSquare
                    gateBlockCount++
                    gateBlockEnergy += meanSquare
                    integratedDirty = true
                }
            }
        }
        hopEnergyWeighted = 0.0
        hopEnergyRaw = 0.0
        hopCount = 0
    }

    private fun ringSum(ring: DoubleArray, hops: Int): Double {
        var sum = 0.0
        var index = ringPosition - 1
        for (i in 0 until hops) {
            if (index < 0) index += RING_HOPS
            sum += ring[index]
            index--
        }
        return sum
    }

    private fun integratedLufs(): Float {
        if (!integratedDirty) return cachedIntegrated
        integratedDirty = false
        cachedIntegrated = if (gateBlockCount == 0L || gateBlockEnergy <= 0.0) {
            Float.NaN
        } else {
            val absoluteMean = gateBlockEnergy / gateBlockCount
            val relativeGate = -0.691 + 10.0 * log10(absoluteMean) - 10.0
            var count = 0L
            var energy = 0.0
            for (i in 0 until GATE_BINS) {
                val binCenter = GATE_MIN + (i + 0.5) * GATE_STEP
                if (binCenter >= relativeGate) {
                    count += gateCount[i]
                    energy += gateEnergy[i]
                }
            }
            if (count == 0L || energy <= 0.0) {
                Float.NaN
            } else {
                (-0.691 + 10.0 * log10(energy / count)).toFloat()
            }
        }
        return cachedIntegrated
    }

    private fun dbfs(energy: Double, samples: Long): Float {
        if (samples <= 0L || energy <= 0.0) return Float.NaN
        return (10.0 * log10(energy / samples)).toFloat()
    }

    private fun weightedLevel(hops: Int): Float {
        if (ringFilled < hops) return Float.NaN
        val energy = ringSum(ringWeighted, hops)
        if (energy <= 0.0) return Float.NaN
        val meanSquare = energy / (hops.toDouble() * hopSamples)
        return (-0.691 + 10.0 * log10(meanSquare)).toFloat()
    }

    private fun rawLevel(hops: Int): Float {
        if (ringFilled < hops) return Float.NaN
        return dbfs(
            ringSum(ringRaw, hops),
            hops.toLong() * hopSamples * channelCount.toLong(),
        )
    }

    private fun truePeakDb(): Float {
        if (totalRawSamples == 0L) return Float.NaN
        var maximum = 0.0
        for (detector in truePeaks) {
            val peak = detector.peak()
            if (peak > maximum) maximum = peak
        }
        if (maximum <= 0.0) return Float.NaN
        return (20.0 * log10(maximum)).toFloat()
    }

    fun snapshot(): LoudnessSnapshot = LoudnessSnapshot(
        integratedLufs = integratedLufs(),
        momentaryLufs = weightedLevel(MOMENTARY_HOPS),
        shortTermLufs = weightedLevel(SHORT_TERM_HOPS),
        rmsIntegratedDb = dbfs(totalRawEnergy, totalRawSamples),
        rmsMomentaryDb = rawLevel(MOMENTARY_HOPS),
        rmsShortTermDb = rawLevel(SHORT_TERM_HOPS),
        truePeakDb = truePeakDb(),
    )

    private companion object {
        const val MAX_CHANNELS = 8
        const val MOMENTARY_HOPS = 4
        const val SHORT_TERM_HOPS = 30
        const val RING_HOPS = 30
        const val GATE_MIN = -70.0
        const val GATE_MAX = 30.0
        const val GATE_STEP = 0.05
        const val GATE_BINS = ((GATE_MAX - GATE_MIN) / GATE_STEP).toInt() + 1
        const val ABSOLUTE_GATE_LUFS = -70.0
    }
}
