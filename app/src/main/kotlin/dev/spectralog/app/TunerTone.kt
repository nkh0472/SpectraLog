package dev.spectralog.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import dev.spectralog.core.signal.PcmRenderer
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure sine reference-tone generator for the tuner.
 *
 * Samples are 16-bit mono PCM at [sampleRate]. The tone amplitude uses
 * [DEFAULT_GAIN] (0.4, about -8 dBFS), which is clearly audible on a phone
 * speaker without being excessively loud. The gain is capped at [MAX_GAIN]
 * (0.5, about -6 dBFS) so reference tones and synthesized waveforms always keep
 * headroom and never clip. A short linear attack avoids a click at the start,
 * and [renderRelease] renders a short fade-out for click-free stops. Phase is
 * carried across blocks so the tone is continuous.
 */
class TunerToneGenerator(
    val frequencyHz: Float,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val gain: Float = DEFAULT_GAIN,
) : PcmRenderer {
    init {
        require(frequencyHz.isFinite() && frequencyHz > 0f) {
            "frequencyHz must be finite and positive, was $frequencyHz"
        }
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
        require(gain.isFinite() && gain > 0f && gain <= MAX_GAIN) {
            "gain must be finite and in (0, $MAX_GAIN], was $gain"
        }
    }

    private var phase = 0.0
    private var renderedSamples = 0L

    /** Samples rendered so far (useful for envelopes and tests). */
    val renderedSamplesCount: Long get() = renderedSamples

    /**
     * Renders [count] steady-tone samples into [out] starting at [offset],
     * applying the attack ramp at the beginning. Returns the number of samples
     * written (clamped to the buffer).
     */
    override fun render(out: ShortArray, offset: Int, count: Int): Int {
        if (offset < 0 || count < 0 || offset > out.size || offset + count > out.size) return 0
        val attack = attackSamples(sampleRate)
        val step = 2.0 * PI * frequencyHz.toDouble() / sampleRate
        for (i in 0 until count) {
            val envelope = if (renderedSamples < attack) {
                renderedSamples.toDouble() / attack
            } else {
                1.0
            }
            out[offset + i] = toPcm(sin(phase) * gain * envelope)
            phase += step
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
            renderedSamples++
        }
        return count
    }

    /**
     * Renders a linear fade from the current phase and amplitude to zero, then
     * stops producing sound. Returns the number of samples written.
     */
    override fun renderRelease(out: ShortArray, offset: Int): Int {
        if (offset < 0 || offset > out.size) return 0
        val release = releaseSamples(sampleRate).coerceAtMost(out.size - offset)
        val step = 2.0 * PI * frequencyHz.toDouble() / sampleRate
        for (i in 0 until release) {
            val envelope = 1.0 - (i + 1).toDouble() / release
            out[offset + i] = toPcm(sin(phase) * gain * envelope)
            phase += step
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
        }
        renderedSamples += release
        return release
    }

    private fun toPcm(value: Double): Short =
        (value * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    companion object {
        const val DEFAULT_SAMPLE_RATE = 48000

        /** Linear amplitude (about -8 dBFS): clearly audible with safe headroom. */
        const val DEFAULT_GAIN = 0.4f

        /** Hard ceiling (about -6 dBFS) so generated audio never clips. */
        const val MAX_GAIN = 0.5f
        const val ATTACK_MS = 5
        const val RELEASE_MS = 5

        fun attackSamples(sampleRate: Int): Long =
            max(1L, sampleRate.toLong() * ATTACK_MS / 1000L)

        fun releaseSamples(sampleRate: Int): Int =
            max(1, sampleRate * RELEASE_MS / 1000)
    }
}

/**
 * Android [AudioTrack] wrapper that plays a [PcmRenderer] on a background
 * writer thread. [play] replaces any current source and [stop] signals a
 * click-free fade-out; the writer thread finishes the fade, drains the
 * remaining buffer with silence, and then stops and releases its track. All
 * state transitions are synchronized so rapid play/stop toggles never leak a
 * track or writer thread.
 */
class PcmStreamPlayer(
    private val sampleRate: Int = TunerToneGenerator.DEFAULT_SAMPLE_RATE,
    private val threadName: String = "PcmStreamPlayer",
) : AutoCloseable {
    private class Session(val track: AudioTrack, val renderer: PcmRenderer) {
        @Volatile var running = true
    }

    private val lock = Any()
    private var session: Session? = null
    private var writer: Thread? = null
    private var playingFlag = false
    private val drainBlocks = (
        sampleRate.toLong() * RELEASE_DRAIN_MS / 1000L + BLOCK_SAMPLES - 1
        ).toInt().coerceAtLeast(1) / BLOCK_SAMPLES

    val isPlaying: Boolean get() = synchronized(lock) { playingFlag }

    /**
     * Starts playing the renderer produced by [factory]. Returns false when the
     * system cannot provide an AudioTrack, the factory fails, or playback
     * cannot start. Any previous playback is stopped first.
     */
    fun play(factory: () -> PcmRenderer): Boolean = synchronized(lock) {
        stopLocked()
        val renderer = try {
            factory()
        } catch (_: Exception) {
            return false
        }
        val minBufferBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferBytes <= 0) return false
        val bufferSamples = max(MIN_BUFFER_SAMPLES, ((minBufferBytes + 1) / 2 + BLOCK_SAMPLES - 1) / BLOCK_SAMPLES * BLOCK_SAMPLES)
        val newTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bufferSamples * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            null
        }
        if (newTrack == null || newTrack.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { newTrack?.release() }
            return false
        }
        val newSession = Session(newTrack, renderer)
        val thread = Thread({ writeLoop(newSession) }, threadName).apply { isDaemon = true }
        try {
            newTrack.play()
        } catch (_: Exception) {
            runCatching { newTrack.release() }
            return false
        }
        session = newSession
        writer = thread
        playingFlag = true
        thread.start()
        return true
    }

    /** Fades out and releases the current playback, if any. Safe to call repeatedly. */
    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    /** Stops playback. Call from lifecycle teardown; the player can be reused after. */
    override fun close() = stop()

    private fun stopLocked() {
        val oldSession = session ?: return
        session = null
        writer = null
        playingFlag = false
        oldSession.running = false
        // Do not cut the track here: an audible sample or the 5 ms fade tail
        // may still sit in the AudioTrack buffer, which is what produced the
        // click when the tone was switched off. The writer thread observes
        // `running = false`, renders the fade, queues silence past the buffer,
        // and stops/releases the track on its own thread (never on the UI).
    }

    private fun writeLoop(s: Session) {
        val buffer = ShortArray(BLOCK_SAMPLES)
        try {
            while (s.running) {
                val count = s.renderer.render(buffer, 0, buffer.size)
                if (!writeFully(s.track, buffer, count)) return
            }
            val release = s.renderer.renderRelease(buffer, 0)
            if (!writeFully(s.track, buffer, release)) return
            // Queue silence for longer than one track buffer after the fade so
            // the release ramp has left the playback head before stop().
            java.util.Arrays.fill(buffer, 0)
            repeat(drainBlocks) {
                if (!writeFully(s.track, buffer, buffer.size)) return
            }
        } catch (_: Exception) {
            // Track failed or system audio became unavailable; exit quietly.
        } finally {
            runCatching { s.track.stop() }
            runCatching { s.track.release() }
        }
    }

    private fun writeFully(track: AudioTrack, buffer: ShortArray, count: Int): Boolean {
        var offset = 0
        while (offset < count) {
            val written = track.write(buffer, offset, count - offset)
            if (written <= 0) return false
            offset += written
        }
        return true
    }

    companion object {
        private const val BLOCK_SAMPLES = 512
        private const val MIN_BUFFER_SAMPLES = 2048
        /** Silence queued after the release ramp to flush the track buffer. */
        private const val RELEASE_DRAIN_MS = 100L
    }
}

/**
 * Player for the tuner's reference tone. Wraps [PcmStreamPlayer] and keeps the
 * historical 2 kHz upper bound used by the tuner UI.
 */
class TunerTonePlayer : AutoCloseable {
    private val player = PcmStreamPlayer(SAMPLE_RATE, "TunerTonePlayer")

    val isPlaying: Boolean get() = player.isPlaying

    /**
     * Starts playing a sine tone at [frequencyHz]. Returns false when the
     * system cannot provide an AudioTrack or playback cannot start. Any
     * previous tone is stopped first.
     */
    fun play(frequencyHz: Float): Boolean {
        if (!frequencyHz.isFinite() || frequencyHz <= 0f || frequencyHz > MAX_FREQUENCY_HZ) {
            player.stop()
            return false
        }
        return player.play { TunerToneGenerator(frequencyHz, SAMPLE_RATE) }
    }

    /** Fades out and releases the current tone, if any. Safe to call repeatedly. */
    fun stop() {
        player.stop()
    }

    /** Stops playback. Call from lifecycle teardown; the player can be reused after. */
    override fun close() = player.close()

    companion object {
        const val SAMPLE_RATE = TunerToneGenerator.DEFAULT_SAMPLE_RATE
        private const val MAX_FREQUENCY_HZ = 2000f
    }
}
