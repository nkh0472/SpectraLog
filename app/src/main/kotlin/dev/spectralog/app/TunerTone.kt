package dev.spectralog.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure sine reference-tone generator for the tuner.
 *
 * Samples are 16-bit mono PCM at [sampleRate]. The tone amplitude is kept
 * deliberately low ([DEFAULT_GAIN], about -16 dBFS) to stay audible without
 * being excessively loud or feeding back easily when the microphone is near the
 * speaker. A short linear attack avoids a click at the start, and
 * [renderRelease] renders a short fade-out for click-free stops. Phase is
 * carried across blocks so the tone is continuous.
 */
class TunerToneGenerator(
    val frequencyHz: Float,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val gain: Float = DEFAULT_GAIN,
) {
    init {
        require(frequencyHz.isFinite() && frequencyHz > 0f) {
            "frequencyHz must be finite and positive, was $frequencyHz"
        }
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
        require(gain.isFinite() && gain > 0f && gain <= 1f) {
            "gain must be finite and in (0, 1], was $gain"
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
    fun render(out: ShortArray, offset: Int = 0, count: Int = out.size - offset): Int {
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
    fun renderRelease(out: ShortArray, offset: Int = 0): Int {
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
        /** Linear amplitude (about -16 dBFS): audible but avoids feedback risk. */
        const val DEFAULT_GAIN = 0.15f
        const val ATTACK_MS = 5
        const val RELEASE_MS = 5

        fun attackSamples(sampleRate: Int): Long =
            max(1L, sampleRate.toLong() * ATTACK_MS / 1000L)

        fun releaseSamples(sampleRate: Int): Int =
            max(1, sampleRate * RELEASE_MS / 1000)
    }
}

/**
 * Android [AudioTrack] wrapper that plays a [TunerToneGenerator] on a
 * background writer thread. [play] replaces any current tone and [stop] fades
 * and releases it. All state transitions are synchronized so rapid play/stop
 * toggles are serialized and never leak a track or writer thread.
 */
class TunerTonePlayer : AutoCloseable {
    private class Session(val track: AudioTrack, val generator: TunerToneGenerator) {
        @Volatile var running = true
    }

    private val lock = Any()
    private var session: Session? = null
    private var writer: Thread? = null
    private var playingFlag = false

    val isPlaying: Boolean get() = synchronized(lock) { playingFlag }

    /**
     * Starts playing a sine tone at [frequencyHz]. Returns false when the
     * system cannot provide an AudioTrack or playback cannot start. Any
     * previous tone is stopped first.
     */
    fun play(frequencyHz: Float): Boolean = synchronized(lock) {
        if (!frequencyHz.isFinite() || frequencyHz <= 0f || frequencyHz > MAX_FREQUENCY_HZ) {
            stopLocked()
            return false
        }
        stopLocked()
        val minBufferBytes = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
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
                        .setSampleRate(SAMPLE_RATE)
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
        val newSession = Session(newTrack, TunerToneGenerator(frequencyHz, SAMPLE_RATE))
        val thread = Thread({ writeLoop(newSession) }, "TunerTonePlayer").apply { isDaemon = true }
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

    /** Fades out and releases the current tone, if any. Safe to call repeatedly. */
    fun stop() {
        synchronized(lock) { stopLocked() }
    }

    /** Stops playback. Call from lifecycle teardown; the player can be reused after. */
    override fun close() = stop()

    private fun stopLocked() {
        val oldSession = session ?: return
        val oldWriter = writer
        session = null
        writer = null
        playingFlag = false
        oldSession.running = false
        // Give the writer a short chance to play its release fade; then stop
        // the track to unblock a writer waiting inside write().
        runCatching { oldWriter?.join(FADE_JOIN_MS) }
        if (oldWriter?.isAlive == true) {
            runCatching { oldSession.track.pause() }
            runCatching { oldSession.track.flush() }
            runCatching { oldSession.track.stop() }
            runCatching { oldWriter.join(STOP_JOIN_MS) }
        }
        runCatching { oldSession.track.release() }
    }

    private fun writeLoop(s: Session) {
        val buffer = ShortArray(BLOCK_SAMPLES)
        try {
            while (s.running) {
                val count = s.generator.render(buffer)
                if (!writeFully(s.track, buffer, count)) break
            }
            val release = s.generator.renderRelease(buffer)
            writeFully(s.track, buffer, release)
            runCatching { s.track.stop() }
        } catch (_: Exception) {
            // Track stopped/released from stop(); the writer exits quietly.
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
        const val SAMPLE_RATE = TunerToneGenerator.DEFAULT_SAMPLE_RATE
        private const val BLOCK_SAMPLES = 512
        private const val MIN_BUFFER_SAMPLES = 2048
        private const val FADE_JOIN_MS = 60L
        private const val STOP_JOIN_MS = 150L
        private const val MAX_FREQUENCY_HZ = 2000f
    }
}
