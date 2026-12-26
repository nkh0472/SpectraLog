package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.ScopeMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/** What the range-selection control does next, shared by touch and accessible actions. */
internal enum class RangeSelectionAction { SELECT, ZOOM, CANCEL }

/**
 * Pure stepping and formatting rules behind the accessible alternatives to the
 * gesture-only controls. Keeping these out of the views lets JVM tests pin the
 * bounds, monotonicity and no-op cases without an Android runtime.
 */
internal object AccessibilitySteps {
    const val FREQUENCY_STEP_FRACTION = 0.05f
    const val ZOOM_IN_FACTOR = 0.8f
    const val SCOPE_CURSOR_STEP_FRACTION = 0.05f
    const val WATERFALL_SHARE_STEP = 0.05f

    fun rangeSelectionAction(selecting: Boolean, hasSelection: Boolean): RangeSelectionAction = when {
        hasSelection -> RangeSelectionAction.ZOOM
        selecting -> RangeSelectionAction.CANCEL
        else -> RangeSelectionAction.SELECT
    }

    /**
     * Moves a frequency cursor by a fixed fraction of the visible width.
     * [direction] is positive to increase frequency, negative to decrease it.
     */
    fun stepFrequency(currentHz: Float, map: DisplayMap, direction: Int): Float {
        val clamped = if (currentHz.isFinite()) currentHz.coerceIn(map.minHz, map.maxHz) else map.minHz
        if (direction == 0) return clamped
        val unit = if (direction > 0) 1f else -1f
        val x = map.frequencyToX(clamped).coerceIn(0f, 1f)
        val nextX = (x + unit * FREQUENCY_STEP_FRACTION).coerceIn(0f, 1f)
        return map.xToFrequency(nextX).coerceIn(map.minHz, map.maxHz)
    }

    /** Zooms about [anchorHz] without changing the dB range. */
    fun zoomFrequency(map: DisplayMap, maxHzLimit: Float, anchorHz: Float, zoomIn: Boolean): DisplayMap {
        val anchor = if (anchorHz.isFinite()) anchorHz.coerceIn(map.minHz, map.maxHz) else map.maxHz
        val anchorX = map.frequencyToX(anchor).coerceIn(0f, 1f)
        // SpectrumView.transformMap divides the visible span by scaleX.
        val scaleX = if (zoomIn) 1f / ZOOM_IN_FACTOR else ZOOM_IN_FACTOR
        return SpectrumView.transformMap(
            map = map,
            maxHzLimit = maxHzLimit,
            scaleX = scaleX,
            scaleY = 1f,
            fromX = anchorX,
            fromY = 0.5f,
            toX = anchorX,
            toY = 0.5f,
        )
    }

    /** A half-octave selection centred on [anchorHz], clamped to the visible map. */
    fun defaultSelection(anchorHz: Float, map: DisplayMap): Pair<Float, Float> {
        val anchor = if (anchorHz.isFinite()) {
            anchorHz.coerceIn(map.minHz, map.maxHz)
        } else {
            (map.minHz + map.maxHz) / 2f
        }
        val logAnchor = ln(anchor.toDouble())
        var low = exp(logAnchor - ln(2.0) / 2.0).toFloat().coerceIn(map.minHz, map.maxHz)
        var high = exp(logAnchor + ln(2.0) / 2.0).toFloat().coerceIn(map.minHz, map.maxHz)
        if (high - low < 1f) {
            if (anchor - map.minHz >= map.maxHz - anchor) {
                low = (high - 1f).coerceAtLeast(map.minHz)
            } else {
                high = (low + 1f).coerceAtMost(map.maxHz)
            }
        }
        if (high <= low) {
            low = map.minHz
            high = map.maxHz
        }
        return low to high
    }

    fun stepCursorFraction(fraction: Float, delta: Float): Float {
        val current = if (fraction.isFinite()) fraction else 0f
        return (current + delta).coerceIn(0f, 1f)
    }

    /** Doubles or halves the history span while staying within the app's 5–3600 s limits. */
    fun stepTimeSpanSeconds(seconds: Int, longer: Boolean): Int {
        val current = seconds.coerceIn(5, 3600)
        return if (longer) (current * 2).coerceAtMost(3600) else (current / 2).coerceAtLeast(5)
    }

    /** Moves the spectrum/waterfall split by [delta] while staying within 20–70 %. */
    fun nudgeWaterfallShare(fraction: Float, delta: Float): Float {
        val current = if (fraction.isFinite()) fraction else 0.5f
        return (current + delta).coerceIn(0.2f, 0.7f)
    }

    fun waterfallPercent(fraction: Float): Int =
        (nudgeWaterfallShare(fraction, 0f) * 100f).roundToInt()

    /** Same default time base the scope settings dialog uses (closest option to 2 ms). */
    fun defaultScopeTimePerDivisionMs(sampleRate: Int): Float {
        val available = ScopeMath.availableTimePerDivisionMs(sampleRate)
        if (available.isEmpty()) return 2f
        return available.minByOrNull { abs(it - 2f) } ?: 2f
    }

    fun formatFrequency(hz: Float): String = when {
        !hz.isFinite() || hz <= 0f -> "—"
        hz >= 1000f -> String.format(Locale.US, "%.1f kHz", hz / 1000f)
        else -> "${hz.roundToInt()} Hz"
    }

    fun formatLevel(db: Float): String =
        if (db.isFinite()) String.format(Locale.US, "%.0f dB", db) else "—"
}
