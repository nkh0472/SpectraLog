package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.cos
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
}

/**
 * Second-order IIR section using the RBJ cookbook coefficients. [type] selects
 * the response and [frequencyHz] its cutoff/centre; [q] controls resonance.
 */
class BiquadFilter(
    val type: Type,
    val frequencyHz: Float,
    val q: Float = 0.70710678f,
    sampleRate: Int,
) : SignalFilter {
    enum class Type { LOW_PASS, HIGH_PASS, BAND_PASS, NOTCH }

    private val b0: Float
    private val b1: Float
    private val b2: Float
    private val a1: Float
    private val a2: Float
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
        b0 = (rawB0 / a0).toFloat()
        b1 = (rawB1 / a0).toFloat()
        b2 = (rawB2 / a0).toFloat()
        a1 = (-2.0 * cosW0 / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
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
}

/** A cascade of filters applied in order. */
class FilterChain(private val filters: List<SignalFilter>) : SignalFilter {
    val isEmpty: Boolean get() = filters.isEmpty()
    val count: Int get() = filters.size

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
    ;

    fun create(sampleRate: Int): FilterChain {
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
        }
        return FilterChain(chain)
    }
}
