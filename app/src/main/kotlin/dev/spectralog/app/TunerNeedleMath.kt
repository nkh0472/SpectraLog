package dev.spectralog.app

import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import kotlin.math.abs

/**
 * Pure mapping between a pitch estimate and the tuner needle. Kept Android-free
 * so the geometry, tolerance and neutral-state rules can be unit tested on the JVM.
 */
object TunerNeedleMath {
    /** Half range of the gauge in cents. */
    const val MAX_CENTS = 50f

    /** Deviation from the target that still counts as in tune. */
    const val IN_TUNE_CENTS = 5f

    /** Needle sweep on each side of upright, in degrees. */
    const val MAX_ANGLE_DEGREES = 45f

    /** Minor and major tick spacing on the gauge, in cents. */
    const val TICK_STEP_CENTS = 5
    const val MAJOR_TICK_STEP_CENTS = 25

    enum class Direction { NEUTRAL, FLAT, SHARP }

    data class Reading(
        /** Deviation clamped to ±[MAX_CENTS], or null when the needle is neutral. */
        val cents: Float?,
        val direction: Direction,
        val inTune: Boolean,
        val lowConfidence: Boolean,
    ) {
        val hasPitch: Boolean get() = cents != null
    }

    val NEUTRAL = Reading(
        cents = null,
        direction = Direction.NEUTRAL,
        inTune = false,
        lowConfidence = false,
    )

    fun clampCents(cents: Float): Float = cents.coerceIn(-MAX_CENTS, MAX_CENTS)

    /** Normalized deflection: -1 = full left (flat), 0 = upright, +1 = full right (sharp). */
    fun deflection(cents: Float): Float = clampCents(cents) / MAX_CENTS

    /** Rotation applied to an upright needle; positive rotates clockwise (right/sharp). */
    fun angleDegrees(cents: Float): Float = deflection(cents) * MAX_ANGLE_DEGREES

    /** Linear x-position of the needle tip for layouts/tests that map cents to a width. */
    fun xPosition(cents: Float, centerX: Float, halfWidth: Float): Float =
        centerX + deflection(cents) * halfWidth

    fun isInTune(cents: Float): Boolean = abs(cents) <= IN_TUNE_CENTS

    fun direction(cents: Float): Direction = when {
        cents < 0f -> Direction.FLAT
        cents > 0f -> Direction.SHARP
        else -> Direction.NEUTRAL
    }

    /** Builds a reading from an explicit deviation (for example a violin string target). */
    fun reading(cents: Float, lowConfidence: Boolean): Reading {
        val clamped = clampCents(cents)
        return Reading(
            cents = clamped,
            direction = direction(clamped),
            inTune = !lowConfidence && isInTune(cents),
            lowConfidence = lowConfidence,
        )
    }

    /** Builds a reading from the shared pitch result (chromatic tuner). */
    fun reading(pitch: PitchResult?, active: Boolean): Reading {
        if (!active || pitch == null) return NEUTRAL
        val offset = pitch.centsOffset
        if (pitch.status == PitchStatus.NOT_APPLICABLE || offset == null) return NEUTRAL
        return reading(offset, lowConfidence = pitch.status == PitchStatus.LOW_CONFIDENCE)
    }

    /**
     * Exponential smoothing for frame updates. A null target returns to neutral
     * instead of freezing at the last deviation.
     */
    fun smooth(previous: Float?, target: Float?, factor: Float): Float? {
        if (target == null) return null
        if (previous == null) return target
        val f = factor.coerceIn(0f, 1f)
        return previous + (target - previous) * f
    }

    /** Tick positions in cents from -MAX to +MAX, including zero. */
    fun ticks(): List<Int> =
        (-MAX_CENTS.toInt()..MAX_CENTS.toInt() step TICK_STEP_CENTS).toList()
}
