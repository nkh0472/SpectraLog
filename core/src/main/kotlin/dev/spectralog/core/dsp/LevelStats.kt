package dev.spectralog.core.dsp

import kotlin.math.log10
import kotlin.math.sqrt

data class LevelSnapshot(
    val rmsDb: Float,
    val peakDb: Float,
    val sampleCount: Long,
)

/** Accumulates level statistics over a one-second window without allocating per chunk. */
class LevelStats {
    private var sumSquares = 0.0
    private var peak = 0.0
    private var count = 0L

    fun addNormalized(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset) {
        var i = offset
        val end = offset + length
        while (i < end) {
            val v = samples[i].toDouble().coerceIn(-1.0, 1.0)
            sumSquares += v * v
            val a = kotlin.math.abs(v)
            if (a > peak) peak = a
            count++
            i++
        }
    }

    fun addPcm16(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset) {
        var i = offset
        val end = offset + length
        while (i < end) {
            val v = samples[i] / 32768.0
            sumSquares += v * v
            val a = kotlin.math.abs(v)
            if (a > peak) peak = a
            count++
            i++
        }
    }

    fun takeSnapshot(reset: Boolean = true): LevelSnapshot {
        val n = count
        val rms = if (n > 0) sqrt(sumSquares / n) else 0.0
        val rmsDb = if (rms > 0.0) (20.0 * log10(rms)).toFloat().coerceAtLeast(-160f) else -160f
        val peakDb = if (peak > 0.0) (20.0 * log10(peak)).toFloat().coerceAtLeast(-160f) else -160f
        val snap = LevelSnapshot(rmsDb, peakDb, n)
        if (reset) {
            sumSquares = 0.0
            peak = 0.0
            count = 0L
        }
        return snap
    }
}
