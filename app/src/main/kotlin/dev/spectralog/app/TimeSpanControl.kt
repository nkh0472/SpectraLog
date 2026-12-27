package dev.spectralog.app

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Shared logarithmic slider mapping for the 5–3600 s waterfall history span.
 * Both the Settings slider and the quick-parameter dialog use the same
 * mapping so a value picked in one place is reachable in the other.
 */
internal object TimeSpanControl {
    const val MIN_SECONDS = 5
    const val MAX_SECONDS = 3600
    const val SLIDER_STEPS = 1000

    private val LN_MIN = ln(MIN_SECONDS.toDouble())
    private val LN_MAX = ln(MAX_SECONDS.toDouble())

    fun clampSeconds(seconds: Int): Int = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)

    fun secondsToProgress(seconds: Int): Int {
        val clamped = clampSeconds(seconds)
        val t = (ln(clamped.toDouble()) - LN_MIN) / (LN_MAX - LN_MIN)
        return (t.coerceIn(0.0, 1.0) * SLIDER_STEPS).roundToInt()
    }

    fun progressToSeconds(progress: Int): Int {
        val t = progress.coerceIn(0, SLIDER_STEPS).toDouble() / SLIDER_STEPS
        return exp(LN_MIN + t * (LN_MAX - LN_MIN)).roundToInt().coerceIn(MIN_SECONDS, MAX_SECONDS)
    }
}
