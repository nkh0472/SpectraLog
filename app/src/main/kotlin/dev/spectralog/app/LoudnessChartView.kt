package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathEffect
import android.util.AttributeSet
import android.view.View
import dev.spectralog.R
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Overlaid time-series chart for the loudness meter. All series share one
 * dB / LUFS axis and are distinguished by colour and line style; the legend
 * wraps to as many rows as the labels need. A single 30 s window of history is
 * kept, so long captures do not grow memory or drawing cost.
 */
class LoudnessChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class LineStyle { SOLID, DASHED, DOTTED, DASH_DOT }

    /**
     * A visible line: [valueIndex] selects the slot in the appended sample
     * arrays and [offsetDb] is the display-only SPL offset added before
     * drawing (zero for LUFS/LU values and level differences).
     */
    class Series(
        val label: String,
        val color: Int,
        val style: LineStyle,
        val valueIndex: Int,
        val offsetDb: Float = 0f,
    )

    private class Sample(val timeSec: Float, val values: FloatArray)

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.panel)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.button_stroke)
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.grid)
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_secondary)
        textSize = 9f * scaledDensity
    }
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_primary)
        textSize = 10f * scaledDensity
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_secondary)
        textSize = 11f * scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val dashEffect: PathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    private val dotEffect: PathEffect = DashPathEffect(floatArrayOf(2f * density, 3f * density), 0f)
    private val dashDotEffect: PathEffect = DashPathEffect(
        floatArrayOf(6f * density, 3f * density, 2f * density, 3f * density),
        0f,
    )

    private val path = Path()
    private val emptyText = context.getString(R.string.tools_loudness_chart_empty)
    private val series = ArrayList<Series>()
    private val samples = ArrayDeque<Sample>()
    private var lastTimeSec = 0f

    private var yMin = -90f
    private var yMax = 0f

    fun setSeries(value: List<Series>) {
        series.clear()
        series.addAll(value)
        invalidate()
    }

    fun reset() {
        samples.clear()
        lastTimeSec = 0f
        invalidate()
    }

    fun appendSample(timeSec: Float, values: FloatArray) {
        samples.addLast(Sample(timeSec, values.copyOf()))
        while (samples.size > MAX_SAMPLES) samples.removeFirst()
        lastTimeSec = timeSec
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val widthPx = width.toFloat()
        val heightPx = height.toFloat()
        if (widthPx <= 0f || heightPx <= 0f) return
        val radius = dp(8f)
        canvas.drawRoundRect(0f, 0f, widthPx, heightPx, radius, radius, backgroundPaint)
        canvas.drawRoundRect(
            dp(0.5f), dp(0.5f), widthPx - dp(0.5f), heightPx - dp(0.5f), radius, radius,
            borderPaint,
        )

        val legendBottom = drawLegend(canvas, widthPx)
        val plotLeft = dp(36f)
        val plotRight = widthPx - dp(10f)
        val plotTop = legendBottom + dp(8f)
        val plotBottom = heightPx - dp(20f)
        if (plotRight - plotLeft < dp(20f) || plotBottom - plotTop < dp(20f)) return

        val windowStart = max(0f, lastTimeSec - WINDOW_SECONDS)
        val windowEnd = windowStart + WINDOW_SECONDS
        computeRange()

        // Horizontal grid with dB labels.
        val span = yMax - yMin
        val step = gridStep(span)
        var value = floor(yMin / step) * step
        while (value <= yMax + 0.001f) {
            val y = plotBottom - ((value - yMin) / span) * (plotBottom - plotTop)
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
            val label = String.format(Locale.US, "%.0f", value)
            canvas.drawText(
                label,
                plotLeft - dp(4f) - labelPaint.measureText(label),
                y + 3f * density,
                labelPaint,
            )
            value += step
        }

        // Vertical grid and time labels every 10 s of the 30 s window.
        for (tick in 0..3) {
            val xFraction = tick / 3f
            val x = plotLeft + xFraction * (plotRight - plotLeft)
            canvas.drawLine(x, plotTop, x, plotBottom, gridPaint)
            val label = String.format(Locale.US, "%.0fs", windowStart + xFraction * WINDOW_SECONDS)
            val textWidth = labelPaint.measureText(label)
            val labelX = (x - textWidth / 2f).coerceIn(plotLeft, plotRight - textWidth)
            canvas.drawText(label, labelX, heightPx - dp(6f), labelPaint)
        }

        // Series lines, clipped to the plot rectangle.
        canvas.save()
        canvas.clipRect(plotLeft, plotTop, plotRight, plotBottom)
        for (entry in series) {
            linePaint.color = entry.color
            linePaint.pathEffect = effectFor(entry.style)
            path.reset()
            var started = false
            for (sample in samples) {
                if (sample.timeSec < windowStart || sample.timeSec > windowEnd) continue
                val rawValue = sample.values.getOrNull(entry.valueIndex) ?: continue
                val sampleValue = LoudnessSplOffset.shift(rawValue, entry.offsetDb)
                if (!sampleValue.isFinite()) {
                    started = false
                    continue
                }
                val x = plotLeft +
                    ((sample.timeSec - windowStart) / WINDOW_SECONDS) * (plotRight - plotLeft)
                val y = plotBottom - ((sampleValue - yMin) / span) * (plotBottom - plotTop)
                if (started) path.lineTo(x, y) else path.moveTo(x, y)
                started = true
            }
            canvas.drawPath(path, linePaint)
        }
        linePaint.pathEffect = null
        canvas.restore()

        if (samples.isEmpty()) {
            canvas.drawText(
                emptyText,
                (plotLeft + plotRight) / 2f,
                (plotTop + plotBottom) / 2f,
                emptyPaint,
            )
        }
    }

    /** Draws the wrapped legend and returns the y coordinate just below it. */
    private fun drawLegend(canvas: Canvas, widthPx: Float): Float {
        val startX = dp(10f)
        val right = widthPx - dp(10f)
        val swatch = dp(18f)
        val swatchGap = dp(4f)
        val itemGap = dp(10f)
        val rowHeight = 15f * density
        var x = startX
        var baseline = dp(4f) + rowHeight * 0.75f
        if (series.isEmpty()) return dp(4f)
        for (entry in series) {
            val textWidth = legendPaint.measureText(entry.label)
            val itemWidth = swatch + swatchGap + textWidth
            if (x + itemWidth > right && x > startX) {
                x = startX
                baseline += rowHeight
            }
            val swatchY = baseline - legendPaint.textSize * 0.32f
            linePaint.color = entry.color
            linePaint.pathEffect = effectFor(entry.style)
            canvas.drawLine(x, swatchY, x + swatch, swatchY, linePaint)
            canvas.drawText(entry.label, x + swatch + swatchGap, baseline, legendPaint)
            x += itemWidth + itemGap
        }
        linePaint.pathEffect = null
        return baseline + rowHeight * 0.25f
    }

    private fun effectFor(style: LineStyle): PathEffect? = when (style) {
        LineStyle.SOLID -> null
        LineStyle.DASHED -> dashEffect
        LineStyle.DOTTED -> dotEffect
        LineStyle.DASH_DOT -> dashDotEffect
    }

    private fun computeRange() {
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (entry in series) {
            for (sample in samples) {
                val rawValue = sample.values.getOrNull(entry.valueIndex) ?: continue
                val value = LoudnessSplOffset.shift(rawValue, entry.offsetDb)
                if (value.isFinite()) {
                    if (value < low) low = value
                    if (value > high) high = value
                }
            }
        }
        if (!low.isFinite() || !high.isFinite()) {
            yMin = -90f
            yMax = 0f
            return
        }
        val span = max(high - low, 6f)
        val step = gridStep(span)
        val paddedLow = low - span * 0.05f
        val paddedHigh = high + span * 0.05f
        yMin = floor(paddedLow / step) * step
        yMax = ceil(paddedHigh / step) * step
        if (yMax - yMin < step) yMax = yMin + step
    }

    private fun gridStep(span: Float): Float {
        val target = span / 4f
        for (candidate in GRID_STEPS) {
            if (target <= candidate) return candidate
        }
        return GRID_STEPS.last()
    }

    private fun dp(value: Float): Float = value * density

    private companion object {
        const val WINDOW_SECONDS = 30f
        const val MAX_SAMPLES = 320
        val GRID_STEPS = floatArrayOf(1f, 2f, 5f, 10f, 20f, 50f, 100f)
    }
}
