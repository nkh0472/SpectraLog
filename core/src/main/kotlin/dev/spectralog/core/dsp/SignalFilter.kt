package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/** A stateful sample filter. Instances are not thread-safe. */
interface SignalFilter {
    fun process(x: Float): Float

    /** Processes a buffer in place; [length] samples starting at [offset]. */
    fun process(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size) {
        val end = offset + length
        for (i in offset until end) buffer[i] = process(buffer[i])
    }

    fun reset() {}

    /**
     * Magnitude response in dB at [frequencyHz]. Purely informational: it does
     * not change the processed samples and allocates nothing, so it can be
     * evaluated repeatedly while drawing a response curve.
     */
    fun magnitudeResponseDb(frequencyHz: Float): Float
}

/**
 * Second-order IIR section using the RBJ cookbook coefficients. [type] selects
 * the response and [frequencyHz] its cutoff/centre; [q] controls resonance.
 */
class BiquadFilter(
    val type: Type,
    val frequencyHz: Float,
    val q: Float = 0.70710678f,
    val sampleRate: Int,
) : SignalFilter {
    enum class Type { LOW_PASS, HIGH_PASS, BAND_PASS, NOTCH }

    private val b0: Float
    private val b1: Float
    private val b2: Float
    private val a1: Float
    private val a2: Float
    // Double-precision copies used only for the response curve, so a notch
    // centre reaches the floor instead of being limited by Float rounding.
    private val b0d: Double
    private val b1d: Double
    private val b2d: Double
    private val a1d: Double
    private val a2d: Double
    private var z1 = 0f
    private var z2 = 0f

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(frequencyHz > 0f && frequencyHz < sampleRate / 2f) {
            "frequencyHz must be inside (0, nyquist)"
        }
        require(q > 0f) { "q must be positive" }
        val w0 = 2.0 * PI * frequencyHz / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        val rawB0: Double
        val rawB1: Double
        val rawB2: Double
        when (type) {
            Type.LOW_PASS -> {
                rawB0 = (1.0 - cosW0) / 2.0
                rawB1 = 1.0 - cosW0
                rawB2 = (1.0 - cosW0) / 2.0
            }
            Type.HIGH_PASS -> {
                rawB0 = (1.0 + cosW0) / 2.0
                rawB1 = -(1.0 + cosW0)
                rawB2 = (1.0 + cosW0) / 2.0
            }
            Type.BAND_PASS -> {
                rawB0 = alpha
                rawB1 = 0.0
                rawB2 = -alpha
            }
            Type.NOTCH -> {
                rawB0 = 1.0
                rawB1 = -2.0 * cosW0
                rawB2 = 1.0
            }
        }
        b0d = rawB0 / a0
        b1d = rawB1 / a0
        b2d = rawB2 / a0
        a1d = -2.0 * cosW0 / a0
        a2d = (1.0 - alpha) / a0
        b0 = b0d.toFloat()
        b1 = b1d.toFloat()
        b2 = b2d.toFloat()
        a1 = a1d.toFloat()
        a2 = a2d.toFloat()
    }

    override fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    override fun process(buffer: FloatArray, offset: Int, length: Int) {
        var s1 = z1
        var s2 = z2
        val end = offset + length
        for (i in offset until end) {
            val x = buffer[i]
            val y = b0 * x + s1
            s1 = b1 * x - a1 * y + s2
            s2 = b2 * x - a2 * y
            buffer[i] = y
        }
        z1 = s1
        z2 = s2
    }

    override fun reset() {
        z1 = 0f
        z2 = 0f
    }

    override fun magnitudeResponseDb(frequencyHz: Float): Float {
        if (!frequencyHz.isFinite()) return Float.NaN
        val w = 2.0 * PI * frequencyHz.toDouble() / sampleRate.toDouble()
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)
        val numRe = b0d + b1d * cosW + b2d * cos2W
        val numIm = -(b1d * sinW + b2d * sin2W)
        val denRe = 1.0 + a1d * cosW + a2d * cos2W
        val denIm = -(a1d * sinW + a2d * sin2W)
        val numPower = numRe * numRe + numIm * numIm
        val denPower = denRe * denRe + denIm * denIm
        if (denPower <= 0.0) return Float.NEGATIVE_INFINITY
        val ratio = (numPower / denPower).coerceAtLeast(MIN_RESPONSE_POWER)
        return (10.0 * log10(ratio)).toFloat()
    }

    companion object {
        private const val MIN_RESPONSE_POWER = 1e-24
    }
}

/** A cascade of filters applied in order. */
class FilterChain(private val filters: List<SignalFilter>) : SignalFilter {
    val isEmpty: Boolean get() = filters.isEmpty()
    val count: Int get() = filters.size

    /**
     * The biquad sections in processing order. Exposed read-only so UI can
     * describe the filter that is actually applied (type, cutoff, Q) instead
     * of a hard-coded summary.
     */
    val sections: List<BiquadFilter> get() = filters.filterIsInstance<BiquadFilter>()

    override fun process(x: Float): Float {
        var v = x
        for (filter in filters) v = filter.process(v)
        return v
    }

    override fun process(buffer: FloatArray, offset: Int, length: Int) {
        for (filter in filters) filter.process(buffer, offset, length)
    }

    override fun reset() {
        for (filter in filters) filter.reset()
    }

    override fun magnitudeResponseDb(frequencyHz: Float): Float {
        var sum = 0f
        for (filter in filters) sum += filter.magnitudeResponseDb(frequencyHz)
        return sum
    }
}

/**
 * Editable description of one biquad section. The limits are the ones offered
 * by the custom-filter editor: 20 Hz up to 0.45 x sample rate, Q 0.1 to 30.
 * [sanitized] clamps stored or typed values into those bounds instead of
 * failing, so older or hand-edited saves always yield a usable filter.
 */
data class BiquadSpec(
    val type: BiquadFilter.Type = BiquadFilter.Type.LOW_PASS,
    val frequencyHz: Float = DEFAULT_FREQUENCY_HZ,
    val q: Float = DEFAULT_Q,
) {
    fun isValid(sampleRate: Int): Boolean {
        if (sampleRate <= 0) return false
        val maxFrequency = sampleRate * MAX_FREQUENCY_RATIO
        return frequencyHz.isFinite() &&
            q.isFinite() &&
            frequencyHz >= MIN_FREQUENCY_HZ &&
            frequencyHz <= maxFrequency &&
            q >= MIN_Q &&
            q <= MAX_Q
    }

    fun sanitized(sampleRate: Int): BiquadSpec {
        val upper = (sampleRate * MAX_FREQUENCY_RATIO).coerceAtLeast(MIN_FREQUENCY_HZ)
        val frequency = if (frequencyHz.isFinite()) {
            frequencyHz.coerceIn(MIN_FREQUENCY_HZ, upper)
        } else {
            DEFAULT_FREQUENCY_HZ.coerceIn(MIN_FREQUENCY_HZ, upper)
        }
        val quality = if (q.isFinite()) q.coerceIn(MIN_Q, MAX_Q) else DEFAULT_Q
        return BiquadSpec(type, frequency, quality)
    }

    fun create(sampleRate: Int): SignalFilter {
        val safe = sanitized(sampleRate)
        // BiquadFilter needs frequency strictly below Nyquist; 0.45 x rate is.
        return BiquadFilter(safe.type, safe.frequencyHz, safe.q, sampleRate)
    }

    companion object {
        const val MIN_FREQUENCY_HZ = 20f
        const val MAX_FREQUENCY_RATIO = 0.45f
        const val MIN_Q = 0.1f
        const val MAX_Q = 30f
        const val DEFAULT_FREQUENCY_HZ = 1000f
        const val DEFAULT_Q = 0.70710678f
    }
}

/**
 * Ready-made chains for common noise-hunting tasks. The capture file always
 * contains the unfiltered PCM stream; these presets shape the analysis path.
 */
enum class FilterPreset {
    NONE,
    DC_BLOCK,
    HIGH_PASS_20,
    LOW_PASS_12K,
    SPEECH_BAND,
    NOTCH_50,
    NOTCH_60,
    MAINS_50,
    MAINS_60,
    CUSTOM,
    ;

    /**
     * Builds the chain for this preset. System presets ignore [custom];
     * [CUSTOM] uses the supplied [BiquadSpec], sanitised into range. Passing
     * no spec for [CUSTOM] yields an empty (unfiltered) chain.
     */
    fun create(sampleRate: Int, custom: BiquadSpec? = null): FilterChain {
        val nyquistLimit = sampleRate * 0.49f
        fun hp(f: Float) = BiquadFilter(BiquadFilter.Type.HIGH_PASS, f, 0.70710678f, sampleRate)
        fun lp(f: Float) = BiquadFilter(BiquadFilter.Type.LOW_PASS, f, 0.70710678f, sampleRate)
        fun notch(f: Float, q: Float = 30f) = BiquadFilter(BiquadFilter.Type.NOTCH, f, q, sampleRate)

        fun validNotch(f: Float): List<SignalFilter> =
            if (f < nyquistLimit) listOf(notch(f)) else emptyList()

        fun mains(fundamental: Float): List<SignalFilter> {
            val out = ArrayList<SignalFilter>()
            var f = fundamental
            while (f < nyquistLimit && out.size < 8) {
                out += notch(f, q = 25f)
                f += fundamental
            }
            return out
        }

        val chain: List<SignalFilter> = when (this) {
            NONE -> emptyList()
            DC_BLOCK -> listOf(hp(5f))
            HIGH_PASS_20 -> listOf(hp(20f))
            LOW_PASS_12K -> if (12000f < nyquistLimit) listOf(lp(12000f)) else emptyList()
            SPEECH_BAND -> listOf(hp(300f), lp(3400f))
            NOTCH_50 -> validNotch(50f)
            NOTCH_60 -> validNotch(60f)
            MAINS_50 -> mains(50f)
            MAINS_60 -> mains(60f)
            CUSTOM -> if (custom != null) listOf(custom.create(sampleRate)) else emptyList()
        }
        return FilterChain(chain)
    }
}
