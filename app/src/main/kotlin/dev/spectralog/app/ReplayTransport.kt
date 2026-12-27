package dev.spectralog.app

import kotlin.math.roundToInt

/**
 * Playback speed presets and the small amount of shared math used by the
 * replay pacer, the seek bar and the UI controls (#25). Speeds only scale the
 * pacing clock: every hop is still analyzed, so pitch and analysis results do
 * not change with speed.
 */
internal object ReplaySpeeds {
    val PRESETS = floatArrayOf(0.5f, 1f, 1.5f, 2f)
    const val DEFAULT = 1f
    const val MIN = 0.5f
    const val MAX = 2f

    /** Keeps arbitrary values finite and inside the supported range. */
    fun normalize(speed: Float): Float {
        if (!speed.isFinite()) return DEFAULT
        return speed.coerceIn(MIN, MAX)
    }

    /** Short label like "1×" or "1.5×" for buttons and accessibility text. */
    fun label(speed: Float): String {
        val normalized = normalize(speed)
        return if (normalized == normalized.toInt().toFloat()) {
            "${normalized.toInt()}×"
        } else {
            String.format(java.util.Locale.US, "%.1f×", normalized)
        }
    }

    /** Returns the next preset in [PRESETS], wrapping around at the end. */
    fun next(speed: Float): Float {
        val current = normalize(speed)
        var bestIndex = 0
        var bestDistance = Float.MAX_VALUE
        for (i in PRESETS.indices) {
            val distance = kotlin.math.abs(PRESETS[i] - current)
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = i
            }
        }
        return PRESETS[(bestIndex + 1) % PRESETS.size]
    }
}

/**
 * Immutable snapshot of replay progress, published from the replay worker as a
 * whole object so the UI thread always sees a consistent position/total/rate
 * triple (#25). A snapshot with [hasDuration] false means the source length is
 * unknown; the UI then hides the seek bar and shows a placeholder.
 */
internal data class ReplayProgress(
    val positionFrames: Long = 0L,
    val totalFrames: Long = 0L,
    val sampleRate: Int = 0,
) {
    val hasDuration: Boolean
        get() = sampleRate > 0 && totalFrames > 0L

    val totalMs: Long
        get() = ReplayTime.framesToMs(totalFrames, sampleRate)

    val positionMs: Long
        get() = ReplayTime.framesToMs(positionFrames, sampleRate)

    /** Fraction in 0..1 for a seek bar, or 0 when the duration is unknown. */
    val fraction: Float
        get() = if (!hasDuration) 0f else
            (positionFrames.toDouble() / totalFrames.toDouble()).toFloat().coerceIn(0f, 1f)

    companion object {
        val NONE = ReplayProgress()
    }
}

/** Frame/time conversions shared by the replay transport and the UI. */
internal object ReplayTime {
    const val SEEK_STEP_MS = 5_000L
    const val PROGRESS_MAX = 1000

    fun framesToMs(frames: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0L
        return (frames.coerceAtLeast(0L) * 1000L) / sampleRate
    }

    fun msToFrames(ms: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0L
        return (ms.coerceAtLeast(0L) * sampleRate) / 1000L
    }

    /** Formats a non-negative millisecond position as m:ss (or h:mm:ss). */
    fun format(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    /** Formats a position with the total, e.g. "1:05 / 3:20". */
    fun formatPosition(positionMs: Long, totalMs: Long): String =
        "${format(positionMs)} / ${format(totalMs)}"

    /** Converts a 0..1000 seek-bar value to a millisecond position. */
    fun permilleToMs(permille: Int, totalMs: Long): Long {
        if (totalMs <= 0L) return 0L
        return (totalMs * permille.coerceIn(0, PROGRESS_MAX)) / PROGRESS_MAX
    }

    /** Fraction 0..1 to seek-bar progress 0..1000. */
    fun fractionToPermille(fraction: Float): Int =
        if (!fraction.isFinite()) 0 else (fraction.coerceIn(0f, 1f) * 1000f).roundToInt()

    /** Seek-bar progress 0..1000 back to a 0..1 fraction. */
    fun permilleToFraction(permille: Int): Float =
        permille.coerceIn(0, PROGRESS_MAX) / PROGRESS_MAX.toFloat()
}
