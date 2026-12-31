package dev.spectralog.app

import dev.spectralog.core.format.WavCodec
import dev.spectralog.core.signal.PcmRenderer
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Stimulus shape for the room-mode measurement. */
enum class RoomExcitationSignal { PINK_NOISE, SWEEP }

/**
 * Low-frequency excitation (20–300 Hz) for the room-mode screen.
 *
 * Phone speakers usually cannot reproduce content below 200 Hz, so the screen can
 * play a band-limited pink-noise or logarithmic-sweep stimulus through the system
 * media route (headphones / external speaker) and can export the same stimulus as
 * a 48 kHz / 16-bit mono WAV for playback on another device.
 *
 * The stimulators are streaming [PcmRenderer]s whose phase/filter state is carried
 * across blocks, so [PcmStreamPlayer] can loop them indefinitely. Noise is shaped
 * with the Paul Kellet pink filter and band-limited by 20 Hz high-pass and 300 Hz
 * low-pass biquads; the sweep ping-pongs between 20 Hz and 300 Hz with a continuous
 * phase for a click-free loop. The [DEFAULT_GAIN] is conservative and the player
 * never changes the device volume.
 */
object RoomExcitation {
    const val SAMPLE_RATE = 48_000
    const val MIN_FREQUENCY_HZ = 20f
    const val MAX_FREQUENCY_HZ = 300f

    /** Linear amplitude (about -10 dBFS sine / -13 dBFS RMS noise), safely below clipping. */
    const val DEFAULT_GAIN = 0.3f
    const val MAX_GAIN = 0.5f

    /** Export duration of the WAV stimulus. */
    const val WAV_DURATION_SECONDS = 30

    /** One-way sweep duration (20 → 300 Hz); the return sweep doubles the loop period. */
    const val SWEEP_SECONDS = 6.0
    const val ATTACK_MS = 10
    const val WAV_FADE_MS = 20

    private const val PINK_SEED = 0x5EED1234L

    /** Creates a streaming, endlessly looping stimulus renderer. */
    fun renderer(
        signal: RoomExcitationSignal,
        sampleRate: Int = SAMPLE_RATE,
        gain: Float = DEFAULT_GAIN,
    ): PcmRenderer = when (signal) {
        RoomExcitationSignal.PINK_NOISE -> PinkNoiseRenderer(sampleRate, gain, PINK_SEED)
        RoomExcitationSignal.SWEEP -> LogSweepRenderer(sampleRate, gain)
    }

    /** Renders [seconds] of [signal] into a new mono PCM16 buffer with short edge fades. */
    fun renderSamples(
        signal: RoomExcitationSignal,
        sampleRate: Int = SAMPLE_RATE,
        seconds: Int = WAV_DURATION_SECONDS,
        gain: Float = DEFAULT_GAIN,
    ): ShortArray {
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
        require(seconds > 0) { "seconds must be positive, was $seconds" }
        val total = sampleRate.toLong() * seconds.toLong()
        require(total <= Int.MAX_VALUE) { "duration too long" }
        val out = ShortArray(total.toInt())
        val source = renderer(signal, sampleRate, gain)
        val block = ShortArray(1024)
        var offset = 0
        while (offset < out.size) {
            val n = source.render(block, 0, minOf(block.size, out.size - offset))
            if (n <= 0) break
            System.arraycopy(block, 0, out, offset, n)
            offset += n
        }
        applyEdgeFade(out, sampleRate, WAV_FADE_MS)
        return out
    }

    /** Writes the [WAV_DURATION_SECONDS] stimulus WAV (48 kHz, 16-bit mono) to [out]. */
    fun writeWav(
        out: OutputStream,
        signal: RoomExcitationSignal,
        sampleRate: Int = SAMPLE_RATE,
        seconds: Int = WAV_DURATION_SECONDS,
    ) {
        val samples = renderSamples(signal, sampleRate, seconds)
        WavCodec.writePcm16Mono(
            out = out,
            sampleRate = sampleRate,
            samples = samples,
            listInfo = WavCodec.ListInfo(software = "SpectraLog", comment = "room excitation ${signal.name}"),
        )
    }

    /** Suggested SAF display name, e.g. `spectralog-room-excitation-20261231-150720.wav`. */
    fun wavFileName(epochMs: Long): String =
        "spectralog-room-excitation-" +
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(epochMs)) +
            ".wav"

    /** Instantaneous sweep frequency at [sampleIndex] with a ping-pong period of 2 × [SWEEP_SECONDS]. */
    fun sweepFrequencyHz(
        sampleIndex: Long,
        sampleRate: Int = SAMPLE_RATE,
        minHz: Float = MIN_FREQUENCY_HZ,
        maxHz: Float = MAX_FREQUENCY_HZ,
        upSeconds: Double = SWEEP_SECONDS,
    ): Float {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(minHz > 0f && maxHz > minHz) { "invalid sweep range" }
        require(upSeconds > 0.0) { "upSeconds must be positive" }
        val upSamples = max(1L, (upSeconds * sampleRate).toLong())
        val period = upSamples * 2L
        val phaseIndex = ((sampleIndex % period) + period) % period
        val forward = if (phaseIndex < upSamples) phaseIndex else period - phaseIndex
        val fraction = forward.toDouble() / upSamples.toDouble()
        return (minHz.toDouble() * (maxHz.toDouble() / minHz.toDouble()).pow(fraction)).toFloat()
    }

    private fun applyEdgeFade(samples: ShortArray, sampleRate: Int, fadeMs: Int) {
        val fade = (sampleRate.toLong() * fadeMs / 1000L).toInt().coerceAtLeast(1)
            .coerceAtMost(samples.size / 2)
        if (fade <= 0) return
        for (i in 0 until fade) {
            val gain = i.toDouble() / fade.toDouble()
            samples[i] = (samples[i] * gain).toInt().toShort()
            val j = samples.size - 1 - i
            samples[j] = (samples[j] * gain).toInt().toShort()
        }
    }
}

/** Shared PCM16 conversion and fade-in envelope for the excitation renderers. */
internal abstract class ExcitationRenderer(
    protected val sampleRate: Int,
    protected val gain: Float,
) : PcmRenderer {
    init {
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
        require(gain.isFinite() && gain > 0f && gain <= RoomExcitation.MAX_GAIN) {
            "gain must be finite and in (0, ${RoomExcitation.MAX_GAIN}], was $gain"
        }
    }

    private val attackSamples = max(1L, sampleRate.toLong() * RoomExcitation.ATTACK_MS / 1000L)
    private var rendered = 0L

    protected fun envelope(): Double {
        val env = if (rendered < attackSamples) rendered.toDouble() / attackSamples.toDouble() else 1.0
        rendered++
        return env
    }

    protected fun toPcm(value: Double): Short =
        (value * Short.MAX_VALUE).toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()

    override fun renderRelease(out: ShortArray, offset: Int): Int {
        if (offset < 0 || offset > out.size) return 0
        val release = max(1, sampleRate * RoomExcitation.ATTACK_MS / 1000)
            .coerceAtMost(out.size - offset)
        val tail = render(out, offset, release)
        for (i in 0 until tail) {
            val env = 1.0 - (i + 1).toDouble() / release.toDouble()
            out[offset + i] = (out[offset + i] * env).toInt().toShort()
        }
        return tail
    }
}

/**
 * Band-limited pink noise: white noise → Paul Kellet pink filter → 20 Hz high-pass
 * → 300 Hz low-pass. Deterministic seed keeps tests repeatable; the stream is
 * continuous so looping never clicks.
 */
internal class PinkNoiseRenderer(
    sampleRate: Int,
    gain: Float,
    seed: Long,
) : ExcitationRenderer(sampleRate, gain) {
    private var rngState = if (seed == 0L) 1L else seed
    private var b0 = 0.0
    private var b1 = 0.0
    private var b2 = 0.0
    private val highPass = Biquad.highPass(sampleRate.toDouble(), RoomExcitation.MIN_FREQUENCY_HZ.toDouble())
    private val lowPass = Biquad.lowPass(sampleRate.toDouble(), RoomExcitation.MAX_FREQUENCY_HZ.toDouble())

    override fun render(out: ShortArray, offset: Int, count: Int): Int {
        if (offset < 0 || count < 0 || offset > out.size || offset + count > out.size) return 0
        val scale = gain * 0.75f
        for (i in 0 until count) {
            val white = nextWhite()
            b0 = 0.99765 * b0 + white * 0.0990460
            b1 = 0.96300 * b1 + white * 0.2965164
            b2 = 0.57000 * b2 + white * 1.0526913
            val pink = b0 + b1 + b2 + white * 0.1848
            val band = lowPass.process(highPass.process(pink))
            out[offset + i] = toPcm(band * scale * envelope())
        }
        return count
    }

    private fun nextWhite(): Double {
        // xorshift64*: cheap, deterministic, zero-allocation white noise in [-1, 1).
        var x = rngState
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        rngState = x
        val unit = ((x * 0x2545F4914F6CDD1DL) ushr 11).toDouble() / (1L shl 53).toDouble()
        return unit * 2.0 - 1.0
    }
}

/** Logarithmic sweep 20 → 300 Hz followed by a matching 300 → 20 Hz return sweep. */
internal class LogSweepRenderer(
    sampleRate: Int,
    gain: Float,
) : ExcitationRenderer(sampleRate, gain) {
    private var sampleIndex = 0L
    private var phase = 0.0

    override fun render(out: ShortArray, offset: Int, count: Int): Int {
        if (offset < 0 || count < 0 || offset > out.size || offset + count > out.size) return 0
        for (i in 0 until count) {
            val frequency = RoomExcitation.sweepFrequencyHz(sampleIndex, sampleRate)
            val step = 2.0 * PI * frequency.toDouble() / sampleRate.toDouble()
            out[offset + i] = toPcm(sin(phase) * gain * envelope())
            phase += step
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
            sampleIndex++
        }
        return count
    }
}

/** Transposed direct-form II biquad (RBJ cookbook coefficients, Q = 0.7071). */
internal class Biquad private constructor(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    companion object {
        private const val Q = 0.70710678

        fun highPass(sampleRate: Double, cutoffHz: Double): Biquad {
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2.0 * Q)
            val cosW = cos(w0)
            val a0 = 1.0 + alpha
            return Biquad(
                ((1.0 + cosW) / 2.0) / a0,
                (-(1.0 + cosW)) / a0,
                ((1.0 + cosW) / 2.0) / a0,
                (-2.0 * cosW) / a0,
                (1.0 - alpha) / a0,
            )
        }

        fun lowPass(sampleRate: Double, cutoffHz: Double): Biquad {
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2.0 * Q)
            val cosW = cos(w0)
            val a0 = 1.0 + alpha
            return Biquad(
                ((1.0 - cosW) / 2.0) / a0,
                (1.0 - cosW) / a0,
                ((1.0 - cosW) / 2.0) / a0,
                (-2.0 * cosW) / a0,
                (1.0 - alpha) / a0,
            )
        }
    }
}
