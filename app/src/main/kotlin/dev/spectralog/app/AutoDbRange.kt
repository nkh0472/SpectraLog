package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import kotlin.math.max
import kotlin.math.min

internal data class DbRange(val topDb: Float, val bottomDb: Float)

/**
 * Fits the visible spectrum and waterfall colour range to the signal.
 *
 * The range tracks the peak and the observed floor with smoothing so noise does
 * not make the display jump, while keeping a useful minimum span and enough
 * headroom above the strongest bin.
 */
internal class AutoDbRange(
    private val minSpanDb: Float = 45f,
    private val maxSpanDb: Float = 120f,
    private val marginDb: Float = 6f,
    private val smoothing: Float = 0.25f,
) {
    var range: DbRange = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
        private set

    private var initialized = false

    fun reset() {
        initialized = false
        range = DbRange(DEFAULT_TOP_DB, DEFAULT_BOTTOM_DB)
    }

    fun update(frame: SpectrumFrame): DbRange {
        var peak = Float.NEGATIVE_INFINITY
        var floor = Float.POSITIVE_INFINITY
        for (value in frame.binsDb) {
            if (!value.isFinite()) continue
            if (value > peak) peak = value
            if (value < floor) floor = value
        }
        if (!peak.isFinite() || !floor.isFinite()) return range

        val span = (peak - floor + marginDb * 2f).coerceIn(minSpanDb, maxSpanDb)
        var top = (peak + marginDb).coerceAtMost(0f)
        var bottom = (top - span).coerceAtLeast(FLOOR_DB)
        if (top - bottom < minSpanDb) {
            top = (bottom + minSpanDb).coerceAtMost(0f)
        }
        if (top - bottom > maxSpanDb) {
            bottom = top - maxSpanDb
        }
        val target = DbRange(top, bottom)
        if (!initialized) {
            initialized = true
            range = target
            return range
        }
        range = DbRange(
            topDb = range.topDb + (target.topDb - range.topDb) * smoothing,
            bottomDb = range.bottomDb + (target.bottomDb - range.bottomDb) * smoothing,
        )
        return range
    }

    companion object {
        const val DEFAULT_TOP_DB = 0f
        const val DEFAULT_BOTTOM_DB = -120f
        const val FLOOR_DB = -160f
    }
}
