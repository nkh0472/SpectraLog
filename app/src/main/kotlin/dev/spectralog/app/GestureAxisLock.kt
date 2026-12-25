package dev.spectralog.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal enum class GestureAxis { NONE, HORIZONTAL, VERTICAL }

/**
 * Locks a two-finger gesture to the axis the user is actually moving.
 *
 * Both the pinch distance (span) and the midpoint travel (pan) contribute to
 * each axis score. Small movements are ignored until one axis clearly wins, so
 * tiny cross-axis jitter cannot change both the frequency and dB axes at once.
 */
internal class GestureAxisLock(
    private val lockThresholdPx: Float,
    private val forcedLockPx: Float = lockThresholdPx * 3f,
    private val dominance: Float = 1.5f,
) {
    var axis: GestureAxis = GestureAxis.NONE
        private set

    private var horizontalScore = 0f
    private var verticalScore = 0f

    fun reset() {
        axis = GestureAxis.NONE
        horizontalScore = 0f
        verticalScore = 0f
    }

    fun update(panDx: Float, panDy: Float, spanDx: Float, spanDy: Float): GestureAxis {
        if (axis != GestureAxis.NONE) return axis
        horizontalScore += abs(panDx) + abs(spanDx)
        verticalScore += abs(panDy) + abs(spanDy)
        val strongest = max(horizontalScore, verticalScore)
        val weakest = min(horizontalScore, verticalScore)
        if (strongest >= lockThresholdPx &&
            (strongest >= weakest * dominance || strongest >= forcedLockPx)
        ) {
            axis = if (horizontalScore >= verticalScore) {
                GestureAxis.HORIZONTAL
            } else {
                GestureAxis.VERTICAL
            }
        }
        return axis
    }
}
