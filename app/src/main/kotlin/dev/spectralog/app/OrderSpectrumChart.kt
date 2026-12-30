package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import dev.spectralog.R
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Minimal bar chart of one order frame: orders along the x axis, level in dB
 * on the y axis, colored with the current theme. The strongest order is drawn
 * in the peak color. A null/empty or all-NaN frame draws only the grid; the
 * activity's caption explains which frame and RPM it belongs to.
 */
internal class OrderSpectrumChart(
    context: Context,
    private val accentColor: Int,
    private val peakColor: Int,
    private val gridColor: Int,
    private val labelColor: Int,
) : View(context) {

    /** XML-inflation path: uses the current theme colors. */
    @Suppress("unused")
    constructor(context: Context, attrs: AttributeSet?) : this(
        context,
        UiTheme.color(context, R.color.accent),
        UiTheme.color(context, R.color.peak),
        UiTheme.color(context, R.color.divider),
        UiTheme.color(context, R.color.text_secondary),
    )

    private var levels: List<Float> = emptyList()
    private var firstOrder = 1f
    private var orderStep = 1f

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val dbLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
        textAlign = Paint.Align.RIGHT
        color = labelColor
    }
    private val orderLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
        textAlign = Paint.Align.CENTER
        color = labelColor
    }

    /** Replaces the displayed frame and requests a redraw. */
    fun show(levels: List<Float>?, firstOrder: Float, orderStep: Float) {
        this.levels = levels ?: emptyList()
        this.firstOrder = firstOrder
        this.orderStep = orderStep
        invalidate()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val left = dp(36f)
        val right = w - dp(4f)
        val top = dp(6f)
        val bottom = h - dp(18f)
        if (right <= left || bottom <= top) return

        val finite = levels.filter { it.isFinite() }
        var lo = 0f
        var hi = 0f
        val peakValue = finite.maxOrNull()
        if (peakValue != null) {
            lo = floor(finite.minOrNull() ?: 0f)
            hi = ceil(peakValue)
            if (hi - lo < 6f) {
                val mid = (hi + lo) / 2f
                lo = mid - 3f
                hi = mid + 3f
            }
        }

        gridPaint.color = gridColor
        for (row in 0..2) {
            val y = top + (bottom - top) * row / 2f
            canvas.drawLine(left, y, right, y, gridPaint)
            if (peakValue != null) {
                val value = hi - (hi - lo) * row / 2f
                canvas.drawText(
                    String.format(Locale.US, "%.0f", value),
                    left - dp(4f),
                    y + dp(3f),
                    dbLabelPaint,
                )
            }
        }

        val count = levels.size
        if (count == 0) return
        val slot = (right - left) / count
        val gap = max(dp(1f), slot * 0.22f)
        val barWidth = max(dp(1f), slot - gap)
        for (i in 0 until count) {
            val order = firstOrder + i * orderStep
            val showLabel = i == 0 || i == count - 1 ||
                (count <= 60 && order % 5f == 0f)
            if (showLabel) {
                canvas.drawText(
                    orderText(order),
                    left + (i + 0.5f) * slot,
                    h - dp(4f),
                    orderLabelPaint,
                )
            }
            val value = levels[i]
            if (!value.isFinite()) continue
            val norm = ((value - lo) / (hi - lo)).coerceIn(0f, 1f)
            val yTop = bottom - norm * (bottom - top)
            barPaint.color = if (value == peakValue) peakColor else accentColor
            val x0 = left + i * slot + gap / 2f
            canvas.drawRect(x0, yTop, x0 + barWidth, bottom, barPaint)
        }
    }

    private fun orderText(order: Float): String =
        if (order == order.toInt().toFloat()) {
            order.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", order)
        }
}
