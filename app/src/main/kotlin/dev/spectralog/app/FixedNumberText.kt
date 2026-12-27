package dev.spectralog.app

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Fast decimal formatting that matches `String.format(Locale.US, "%.Nf", floatValue)`
 * for the small fraction counts used by the spectrum/peak labels.
 *
 * Java's `%f` conversion rounds the exact binary value half away from zero, so
 * multiplying the float by 10/100/1000 (exact in a double for float inputs) and
 * rounding with floor/ceil reproduces the same digits without allocating a
 * Formatter, a StringBuilder or intermediate strings.
 */
internal object FixedNumberText {
    /** Appends [value] with [decimals] fraction digits, using '.' as separator. */
    fun append(sb: StringBuilder, value: Float, decimals: Int) {
        if (value.isNaN()) {
            sb.append("NaN")
            return
        }
        if (value == Float.POSITIVE_INFINITY) {
            sb.append("Infinity")
            return
        }
        if (value == Float.NEGATIVE_INFINITY) {
            sb.append("-Infinity")
            return
        }
        // Values at or beyond the exact range of a Long cannot be scaled and
        // rounded with integer math; fall back to the platform Formatter.
        if (value >= 9.2e18f || value <= -9.2e18f) {
            sb.append(String.format(Locale.US, "%.${decimals}f", value))
            return
        }
        val factor = when (decimals) {
            0 -> 1.0
            1 -> 10.0
            2 -> 100.0
            3 -> 1000.0
            else -> Math.pow(10.0, decimals.toDouble())
        }
        val scaled = value.toDouble() * factor
        val rounded = if (scaled >= 0.0) floor(scaled + 0.5).toLong() else ceil(scaled - 0.5).toLong()
        val negative = value < 0f || (value == 0f && 1f / value < 0f)
        val magnitude = if (rounded < 0L) -rounded else rounded
        if (negative) sb.append('-')
        if (decimals <= 0) {
            sb.append(magnitude)
            return
        }
        var divisor = 1L
        repeat(decimals) { divisor *= 10L }
        sb.append(magnitude / divisor)
        sb.append('.')
        val fraction = magnitude % divisor
        var padding = divisor / 10L
        while (padding > 1L && fraction < padding) {
            sb.append('0')
            padding /= 10L
        }
        sb.append(fraction)
    }
}
