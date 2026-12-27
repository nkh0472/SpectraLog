package dev.spectralog.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper

/**
 * Plays the guided frequency-response stimulus through the device's media
 * output using the platform [AudioTrack] (no extra dependency). The wizard
 * plays the phone's own speaker; [start] is non-blocking and posts results to
 * the main thread. [stopAndRelease] is safe to call from the UI thread at any
 * time and the worker releases the track when it exits.
 */
class FrequencyResponsePlayer {
    private var track: AudioTrack? = null
    private var worker: Thread? = null
    @Volatile
    private var stopped = false
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Starts playback of [samples] (mono PCM16) at [sampleRate]. Returns false
     * when the platform rejects that format; [onError] is then invoked on the
     * main thread with a short reason. [onFinished] is invoked on the main
     * thread after the last sample was written to the track.
     */
    fun start(
        sampleRate: Int,
        samples: ShortArray,
        onFinished: (() -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
    ): Boolean {
        if (sampleRate <= 0 || samples.isEmpty()) return false
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            onError?.let { callback ->
                mainHandler.post { callback("unsupported output format at $sampleRate Hz") }
            }
            return false
        }
        // At least half a second of buffer (2 bytes per mono PCM16 sample).
        val bufferBytes = maxOf(minBuffer, sampleRate / 2 * 2)
        val audioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (t: Throwable) {
            onError?.let { callback ->
                mainHandler.post { callback(t.message ?: t.javaClass.simpleName) }
            }
            return false
        }
        if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
            audioTrack.release()
            onError?.let { callback ->
                mainHandler.post { callback("AudioTrack could not be initialized") }
            }
            return false
        }
        stopped = false
        track = audioTrack
        worker = Thread({
            var failure: String? = null
            try {
                audioTrack.play()
                var offset = 0
                val chunk = 1024
                while (!stopped && offset < samples.size) {
                    val count = minOf(chunk, samples.size - offset)
                    val written = audioTrack.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) {
                        failure = "AudioTrack write failed ($written)"
                        break
                    }
                    if (written == 0) continue
                    offset += written
                }
            } catch (t: Throwable) {
                failure = t.message ?: t.javaClass.simpleName
            } finally {
                runCatching { audioTrack.stop() }
                runCatching { audioTrack.release() }
                if (track === audioTrack) track = null
            }
            if (stopped) return@Thread
            val error = failure
            if (error != null) {
                onError?.let { callback ->
                    mainHandler.post { if (!stopped) callback(error) }
                }
            } else {
                onFinished?.let { callback ->
                    mainHandler.post { if (!stopped) callback() }
                }
            }
        }, "spectralog-fr-player").apply {
            isDaemon = true
            start()
        }
        return true
    }

    /** Stops playback and asks the worker to release the track; safe to call repeatedly. */
    fun stopAndRelease() {
        stopped = true
        val current = track
        track = null
        if (current != null) {
            runCatching { current.pause() }
            runCatching { current.flush() }
            runCatching { current.stop() }
            runCatching { current.release() }
        }
        worker?.interrupt()
        worker = null
    }
}
