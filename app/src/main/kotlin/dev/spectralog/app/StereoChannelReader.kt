package dev.spectralog.app

/**
 * Minimal sample read contract matching `AudioRecord.read(ShortArray, Int, Int, Int)`.
 */
internal fun interface SampleSource {
    fun read(buffer: ShortArray, offset: Int, length: Int): Int
}

/**
 * Converts interleaved stereo PCM16 frames into one logical channel for the
 * unchanged mono analysis/DSP pipeline.
 *
 * Platform notes: `AudioFormat.CHANNEL_IN_STEREO` delivers frames as
 * `L, R, L, R, ...`. `AudioRecord.read` may return fewer samples than
 * requested, can split a stereo frame across two calls, returns 0 when no data
 * is ready (or a negative error code on failure), so an unpaired sample is kept
 * until the next call to avoid dropping or misaligning samples. Selecting
 * [InputChannel.LEFT] or [InputChannel.RIGHT] selects a logical stereo channel
 * of the routed input, not an individual physical microphone.
 */
internal class StereoChannelReader(
    private val source: SampleSource,
    private val channel: InputChannel,
) : SampleSource {
    init {
        require(channel.isStereoSelection) { "Only LEFT/RIGHT require stereo deinterleaving" }
    }

    private var hasPendingLeft = false
    private var pendingLeft: Short = 0
    private val raw = ShortArray(RAW_CHUNK_SAMPLES)

    override fun read(buffer: ShortArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset + length <= buffer.size) {
            "Invalid read range"
        }
        var written = 0
        while (written < length) {
            val remaining = length - written
            val wantedRaw = minOf(raw.size, maxOf(2, remaining * 2))
            val count = source.read(raw, 0, wantedRaw)
            if (count < 0) return if (written > 0) written else count
            if (count == 0) return written
            var index = 0
            if (hasPendingLeft) {
                val right = raw[index++]
                buffer[offset + written++] = if (channel == InputChannel.LEFT) pendingLeft else right
                hasPendingLeft = false
            }
            while (index + 1 < count && written < length) {
                val left = raw[index]
                val right = raw[index + 1]
                index += 2
                buffer[offset + written++] = if (channel == InputChannel.LEFT) left else right
            }
            if (index < count) {
                // An odd trailing sample is the left half of a frame that was
                // split across two source reads; keep it until its right half.
                pendingLeft = raw[index]
                hasPendingLeft = true
            }
        }
        return written
    }

    private companion object {
        const val RAW_CHUNK_SAMPLES = 1024
    }
}
