package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Analysis windows. Coefficients are symmetric (denominator N - 1). */
enum class WindowFunction {
    VON_HANN,
    HAMMING,
    BLACKMAN,
    BLACKMAN_HARRIS,
    FLAT_TOP,
    RECTANGULAR,
    TRIANGULAR,
    WELCH,
    COSINE,
    ;

    fun coefficient(index: Int, size: Int): Float {
        if (index !in 0 until size) return 0f
        if (size <= 1) return 1f
        val n = (size - 1).toDouble()
        val x = 2.0 * PI * index / n
        return when (this) {
            VON_HANN -> (0.5 - 0.5 * cos(x)).toFloat()
            HAMMING -> (0.54 - 0.46 * cos(x)).toFloat()
            BLACKMAN -> (0.42 - 0.5 * cos(x) + 0.08 * cos(2.0 * x)).toFloat()
            BLACKMAN_HARRIS -> (
                0.35875 -
                    0.48829 * cos(x) +
                    0.14128 * cos(2.0 * x) -
                    0.01168 * cos(3.0 * x)
                ).toFloat()
            FLAT_TOP -> (
                0.21557895 -
                    0.41663158 * cos(x) +
                    0.277263158 * cos(2.0 * x) -
                    0.083578947 * cos(3.0 * x) +
                    0.006947368 * cos(4.0 * x)
                ).toFloat()
            RECTANGULAR -> 1f
            TRIANGULAR -> (1.0 - abs(2.0 * index / n - 1.0)).toFloat()
            WELCH -> {
                val r = (index - n / 2.0) / (n / 2.0)
                (1.0 - r * r).toFloat()
            }
            COSINE -> sin(PI * index / n).toFloat()
        }
    }

    fun create(size: Int): FloatArray = FloatArray(size) { coefficient(it, size) }

    fun coherentSum(size: Int): Double {
        var sum = 0.0
        for (i in 0 until size) sum += coefficient(i, size)
        return sum
    }
}
