package dev.spectralog.core.signal

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Waveforms offered by the signal generator. */
enum class SignalWaveform {
    SINE,
    TRIANGLE,
    SAWTOOTH,
    HALF_SINE,
    SQUARE,
    HALF_SQUARE,
}

/** Which harmonics of the fundamental are included. */
enum class HarmonicDistribution { ALL, ODD, EVEN, NONE }

/** How harmonic amplitudes roll off with harmonic number. */
enum class HarmonicDecay { NONE, LINEAR, QUADRATIC, EXPONENTIAL }

/**
 * Band-limited additive signal generator for test tones.
 *
 * Samples are 16-bit mono PCM at [sampleRate] with a fixed short attack ramp
 * (5 ms) and release fade ([renderRelease]); phase is carried across blocks so
 * a stream is continuous. Harmonic amplitudes are computed once and every
 * harmonic whose frequency would leave the audible band (`min(20 kHz, 0.45 ×
 * sampleRate)`) is skipped, so synthesis never aliases. The finite series is
 * normalized against a dense phase-grid peak so the output cannot clip, even
 * with 64 harmonics, and never allocates inside [render].
 *
 * Waveform definitions:
 * - SINE: all harmonics with equal amplitude (scaled by [HarmonicDecay]), so
 *   harmonic counts above one add audible overtones; the fundamental alone is
 *   the plain sine wave.
 * - TRIANGLE: odd harmonics with 1/k² amplitude and alternating sign.
 * - SAWTOOTH: all harmonics with 1/k amplitude and alternating sign.
 * - SQUARE: odd harmonics with 1/k amplitude.
 * - HALF_SINE: half-wave rectified sine — only the positive half-cycle is
 *   kept, so it is unipolar and includes the DC term 1/π.
 * - HALF_SQUARE: half-wave rectified square — a positive pulse for the whole
 *   positive half-cycle and silence for the negative half, i.e. unipolar 0/1
 *   including the DC term 0.5.
 *
 * HALF_SINE and HALF_SQUARE therefore contain a DC component; the device's
 * audio path may remove it (AC coupling).
 */
class SignalToneGenerator(
    val frequencyHz: Float,
    val waveform: SignalWaveform = SignalWaveform.SINE,
    val harmonicCount: Int = DEFAULT_HARMONIC_COUNT,
    val decay: HarmonicDecay = HarmonicDecay.LINEAR,
    val distribution: HarmonicDistribution = HarmonicDistribution.ALL,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val gain: Float = DEFAULT_GAIN,
) : PcmRenderer {
    init {
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
        require(frequencyHz.isFinite() && frequencyHz >= MIN_FREQUENCY_HZ && frequencyHz <= bandLimitHz(sampleRate)) {
            "frequencyHz must be in [$MIN_FREQUENCY_HZ, ${bandLimitHz(sampleRate)}], was $frequencyHz"
        }
        require(harmonicCount in MIN_HARMONIC_COUNT..MAX_HARMONIC_COUNT) {
            "harmonicCount must be in [$MIN_HARMONIC_COUNT, $MAX_HARMONIC_COUNT], was $harmonicCount"
        }
        require(gain.isFinite() && gain > 0f && gain <= MAX_GAIN) {
            "gain must be finite and in (0, $MAX_GAIN], was $gain"
        }
    }

    private val amplitudes = DoubleArray(harmonicCount + 1)
    private val phases = DoubleArray(harmonicCount + 1)
    private val dc: Double
    private val scale: Double
    private val step = 2.0 * PI * frequencyHz.toDouble() / sampleRate
    private var phase = 0.0
    private var renderedSamples = 0L

    /** Samples rendered so far (useful for envelopes and tests). */
    val renderedSamplesCount: Long get() = renderedSamples

    init {
        val limit = bandLimitHz(sampleRate)
        var dcTerm = 0.0
        when (waveform) {
            SignalWaveform.HALF_SINE -> dcTerm = 1.0 / PI
            SignalWaveform.HALF_SQUARE -> dcTerm = 0.5
            else -> Unit
        }
        for (k in 1..harmonicCount) {
            if (distribution == HarmonicDistribution.NONE) continue
            if (distribution == HarmonicDistribution.ODD && k % 2 == 0) continue
            if (distribution == HarmonicDistribution.EVEN && k % 2 == 1) continue
            if (k.toDouble() * frequencyHz > limit) continue
            val amp: Double
            var ampPhase = 0.0
            when (waveform) {
                SignalWaveform.SINE -> {
                    amp = 1.0
                }
                SignalWaveform.TRIANGLE -> {
                    amp = if (k % 2 == 1) 1.0 / (k.toDouble() * k) else 0.0
                    if (k % 4 == 3) ampPhase = PI
                }
                SignalWaveform.SAWTOOTH -> {
                    amp = 1.0 / k
                    if (k % 2 == 0) ampPhase = PI
                }
                SignalWaveform.SQUARE -> {
                    amp = if (k % 2 == 1) 1.0 / k else 0.0
                }
                SignalWaveform.HALF_SINE -> {
                    amp = when {
                        k == 1 -> 0.5
                        k % 2 == 0 -> 2.0 / (PI * (k.toDouble() * k - 1.0))
                        else -> 0.0
                    }
                    if (k % 2 == 0) ampPhase = -PI / 2.0
                }
                SignalWaveform.HALF_SQUARE -> {
                    amp = if (k % 2 == 1) 2.0 / (PI * k) else 0.0
                }
            }
            if (amp != 0.0) {
                amplitudes[k] = amp * decayWeight(decay, k)
                phases[k] = ampPhase
            }
        }
        dc = dcTerm
        val peak = phaseGridPeak(dc, amplitudes, phases, harmonicCount)
        scale = if (peak > 1e-12) gain.toDouble() / (peak * PEAK_SAFETY) else 0.0
    }

    override fun render(out: ShortArray, offset: Int, count: Int): Int {
        if (offset < 0 || count < 0 || offset > out.size || offset + count > out.size) return 0
        val attack = attackSamples(sampleRate)
        for (i in 0 until count) {
            val envelope = if (renderedSamples < attack) {
                renderedSamples.toDouble() / attack
            } else {
                1.0
            }
            out[offset + i] = toPcm(valueAt(phase) * envelope)
            advance()
        }
        return count
    }

    override fun renderRelease(out: ShortArray, offset: Int): Int {
        if (offset < 0 || offset > out.size) return 0
        val release = releaseSamples(sampleRate).coerceAtMost(out.size - offset)
        for (i in 0 until release) {
            val envelope = 1.0 - (i + 1).toDouble() / release
            out[offset + i] = toPcm(valueAt(phase) * envelope)
            advance()
        }
        return release
    }

    private fun advance() {
        phase += step
        if (phase >= TWO_PI) phase -= TWO_PI
        renderedSamples++
    }

    private fun valueAt(theta: Double): Double {
        var value = dc
        for (k in 1..harmonicCount) {
            val amp = amplitudes[k]
            if (amp != 0.0) value += amp * sin(k * theta + phases[k])
        }
        return value * scale
    }

    private fun toPcm(value: Double): Short =
        (value * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    companion object {
        const val DEFAULT_SAMPLE_RATE = 48000
        const val MIN_FREQUENCY_HZ = 20f
        const val MAX_FREQUENCY_HZ = 20000f
        const val MIN_HARMONIC_COUNT = 1
        const val MAX_HARMONIC_COUNT = 64
        const val DEFAULT_HARMONIC_COUNT = 1

        /** Linear amplitude (about -9 dBFS) for playback with plenty of headroom. */
        const val DEFAULT_GAIN = 0.35f

        /** Hard ceiling (about -6 dBFS) so synthesized audio never clips. */
        const val MAX_GAIN = 0.5f
        const val ATTACK_MS = 5
        const val RELEASE_MS = 5

        private const val PEAK_GRID_POINTS = 8192
        private const val PEAK_SAFETY = 1.005
        private const val TWO_PI = 2.0 * PI

        /** Highest usable frequency: 20 kHz limited by the sample rate (0.45 × fs). */
        fun bandLimitHz(sampleRate: Int): Float =
            min(MAX_FREQUENCY_HZ.toDouble(), sampleRate.toDouble() * 0.45).toFloat()

        fun isFrequencyValid(frequencyHz: Float, sampleRate: Int = DEFAULT_SAMPLE_RATE): Boolean =
            frequencyHz.isFinite() && frequencyHz >= MIN_FREQUENCY_HZ && frequencyHz <= bandLimitHz(sampleRate)

        /**
         * True when [waveform] carries any harmonic whose number is even.
         * Triangle, square and half square are odd-harmonic waveforms, so an
         * even-only distribution produces silence for them and the UI disables
         * the even checkbox.
         */
        fun supportsEvenHarmonics(waveform: SignalWaveform): Boolean = when (waveform) {
            SignalWaveform.TRIANGLE,
            SignalWaveform.SQUARE,
            SignalWaveform.HALF_SQUARE,
            -> false
            SignalWaveform.SINE,
            SignalWaveform.SAWTOOTH,
            SignalWaveform.HALF_SINE,
            -> true
        }

        fun attackSamples(sampleRate: Int): Long =
            max(1L, sampleRate.toLong() * ATTACK_MS / 1000L)

        fun releaseSamples(sampleRate: Int): Int =
            max(1, sampleRate * RELEASE_MS / 1000)

        internal fun decayWeight(decay: HarmonicDecay, harmonic: Int): Double = when (decay) {
            HarmonicDecay.NONE -> 1.0
            HarmonicDecay.LINEAR -> 1.0 / harmonic
            HarmonicDecay.QUADRATIC -> 1.0 / (harmonic.toDouble() * harmonic)
            HarmonicDecay.EXPONENTIAL -> Math.pow(0.5, (harmonic - 1).toDouble())
        }

        internal fun phaseGridPeak(
            dc: Double,
            amplitudes: DoubleArray,
            phases: DoubleArray,
            harmonicCount: Int,
            points: Int = PEAK_GRID_POINTS,
        ): Double {
            var peak = abs(dc)
            for (i in 0 until points) {
                val theta = TWO_PI * i / points
                var value = dc
                for (k in 1..harmonicCount) {
                    val amp = amplitudes[k]
                    if (amp != 0.0) value += amp * sin(k * theta + phases[k])
                }
                peak = max(peak, abs(value))
            }
            return peak
        }
    }
}
