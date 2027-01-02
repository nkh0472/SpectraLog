package dev.spectralog.app

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Output of [TriggeredCaptureGate.process] for one raw PCM hop.
 *
 * The worker owns the SPLG writer. The gate only decides when a segment opens,
 * what pre-roll belongs to it, and when the post-roll has finished.
 *
 * [Begin.current] and [Continue.samples] reference the hop array passed to
 * [TriggeredCaptureGate.process] instead of defensively copying it on every
 * hop. The caller must consume them (for example write them to the SPLG
 * writer) before reusing or mutating that hop; the capture worker does so
 * synchronously inside the same loop iteration. [Begin.preRoll] is always a
 * snapshot owned by the chunk because it outlives the ring buffer write.
 */
internal sealed interface TriggeredChunk {
    data class Begin(
        val preRoll: ShortArray,
        val current: ShortArray,
        val closeAfterCurrent: Boolean,
    ) : TriggeredChunk

    data class Continue(
        val samples: ShortArray,
        val closesSegment: Boolean,
    ) : TriggeredChunk

    data object Skip : TriggeredChunk
}

/**
 * Level-triggered recording state machine. Only raw PCM is inspected; display,
 * filtering and statistics are unchanged. A segment opens on the first hop at
 * or above [thresholdDbfs], includes the buffered pre-roll plus the trigger hop,
 * and closes after [postRollSeconds] of audio below the threshold (another
 * trigger inside the post-roll extends it).
 */
internal class TriggeredCaptureGate(
    sampleRate: Int,
    private val thresholdDbfs: Float,
    preRollSeconds: Int,
    postRollSeconds: Int,
) {
    private val preRoll = PreRollBuffer(sampleRate, preRollSeconds)
    private val postRollSamples =
        sampleRate.toLong() * postRollSeconds.coerceAtLeast(0).toLong()
    private var active = false
    private var remainingPostSamples = 0L

    val isActive: Boolean get() = active

    fun process(hop: ShortArray): TriggeredChunk {
        if (hop.isEmpty()) return TriggeredChunk.Skip
        val triggered = TriggerMath.isTriggered(TriggerMath.rmsDbfs(hop), thresholdDbfs)
        if (!active) {
            if (triggered) {
                val pre = preRoll.snapshot()
                preRoll.append(hop)
                remainingPostSamples = postRollSamples
                val closes = postRollSamples <= 0L
                active = !closes
                return TriggeredChunk.Begin(pre, hop, closes)
            }
            preRoll.append(hop)
            return TriggeredChunk.Skip
        }

        preRoll.append(hop)
        if (triggered) {
            remainingPostSamples = postRollSamples
        } else {
            remainingPostSamples = max(0L, remainingPostSamples - hop.size)
        }
        val closes = remainingPostSamples <= 0L
        if (closes) active = false
        return TriggeredChunk.Continue(hop, closes)
    }
}

/** Last [preRollSeconds] of raw PCM, returned in chronological order. */
internal class PreRollBuffer(sampleRate: Int, preRollSeconds: Int) {
    private val capacity = (
        sampleRate.toLong() * preRollSeconds.coerceAtLeast(0).toLong()
        ).coerceAtMost(Int.MAX_VALUE / 2L).toInt()
    private val samples = ShortArray(max(1, capacity))
    private var writeIndex = 0
    private var size = 0

    fun append(hop: ShortArray) {
        if (capacity == 0) return
        for (sample in hop) {
            samples[writeIndex] = sample
            writeIndex++
            if (writeIndex == capacity) writeIndex = 0
            if (size < capacity) size++
        }
    }

    fun snapshot(): ShortArray {
        if (size == 0) return ShortArray(0)
        val out = ShortArray(size)
        val first = if (size < capacity) 0 else writeIndex
        for (i in 0 until size) {
            out[i] = samples[(first + i) % capacity]
        }
        return out
    }
}

internal object TriggerMath {
    /** RMS of 16-bit PCM in dBFS; digital silence is negative infinity. */
    fun rmsDbfs(samples: ShortArray): Float {
        if (samples.isEmpty()) return Float.NEGATIVE_INFINITY
        var sum = 0.0
        for (sample in samples) {
            val normalized = sample / 32768.0
            sum += normalized * normalized
        }
        val rms = sqrt(sum / samples.size)
        if (rms <= 0.0) return Float.NEGATIVE_INFINITY
        return (20.0 * log10(rms)).toFloat()
    }

    /**
     * The single level comparison shared by [TriggeredCaptureGate] and the
     * trigger preview: a hop triggers at or above the configured threshold.
     */
    fun isTriggered(levelDbfs: Float, thresholdDbfs: Float): Boolean =
        levelDbfs >= thresholdDbfs
}
