package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/** Compact time-domain strip drawn from the most recent analysis samples. */
class ScopeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private var samples = FloatArray(0)
    private val density = resources.displayMetrics.density
    private val bgPaint = Paint().apply { color = context.getColor(R.color.waterfall_bg) }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.grid)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.trace)
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    init {
        contentDescription = context.getString(R.string.scope_label)
    }

    fun setSamples(data: FloatArray) {
        samples = data
        invalidate()
    }

    fun clear() {
        samples = FloatArray(0)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
        val mid = h / 2f
        canvas.drawLine(0f, mid, w.toFloat(), mid, gridPaint)
        canvas.drawLine(w / 2f, 0f, w / 2f, h.toFloat(), gridPaint)
        val data = samples
        if (data.size < 2) return
        // Trigger on a rising zero crossing, then draw up to 2048 samples.
        var start = 0
        for (i in 1 until data.size) {
            if (data[i - 1] <= 0f && data[i] > 0f) {
                start = i
                break
            }
        }
        val count = minOf(data.size - start, 2048)
        if (count < 2) return
        var peak = 1e-4f
        for (i in start until start + count) peak = max(peak, abs(data[i]))
        val gain = 0.42f / peak
        path.rewind()
        for (i in 0 until count) {
            val x = w * i / (count - 1).toFloat()
            val y = mid - data[start + i] * gain * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, tracePaint)
    }
}
