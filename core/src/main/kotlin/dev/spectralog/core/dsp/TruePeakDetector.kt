package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming true-peak detector for one channel.
 *
 * Inter-sample peaks are estimated with 4x oversampling through a 48-tap
 * windowed-sinc low-pass filter (12 taps per phase). The detector also includes
 * the raw sample magnitude, so its reading is never below the sample peak.
 * The filter is fixed for the normalized sample rate and does not depend on the
 * input sample rate.
 */
internal class TruePeakDetector {
    private val history = DoubleArray(TAPS)
    private var maxAbs = 0.0

    fun reset() {
        history.fill(0.0)
        maxAbs = 0.0
    }

    fun add(sample: Double) {
        val raw = abs(sample)
        if (raw > maxAbs) maxAbs = raw
        for (i in history.size - 1 downTo 1) history[i] = history[i - 1]
        history[0] = sample
        for (phase in PHASES) {
            var sum = 0.0
            for (j in 0 until TAPS) sum += phase[j] * history[j]
            val value = abs(sum)
            if (value > maxAbs) maxAbs = value
        }
    }

    fun peak(): Double = maxAbs

    private companion object {
        const val UPSAMPLE = 4
        const val TAPS = 12
        const val KAISER_BETA = 8.6
        val PHASES: Array<DoubleArray> = buildPhases()

        fun buildPhases(): Array<DoubleArray> {
            val total = TAPS * UPSAMPLE
            val center = (total - 1) / 2.0
            val half = (total - 1) / 2.0
            val phases = Array(UPSAMPLE) { DoubleArray(TAPS) }
            for (p in 0 until UPSAMPLE) {
                var sum = 0.0
                for (j in 0 until TAPS) {
                    val t = p + UPSAMPLE * j
                    val x = (t - center) / UPSAMPLE
                    val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
                    val window = kaiser(t, center, half)
                    phases[p][j] = sinc / UPSAMPLE * window
                    sum += phases[p][j]
                }
                for (j in 0 until TAPS) phases[p][j] /= sum
            }
            return phases
        }

        fun kaiser(n: Int, center: Double, half: Double): Double {
            val x = (n - center) / half
            val arg = 1.0 - x * x
            if (arg <= 0.0) return 0.0
            return besselI0(KAISER_BETA * sqrt(arg)) / besselI0(KAISER_BETA)
        }

        fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            val halfX = x / 2.0
            for (k in 1..50) {
                term *= (halfX / k) * (halfX / k)
                sum += term
                if (term < 1e-15 * sum) break
            }
            return sum
        }
    }
}
