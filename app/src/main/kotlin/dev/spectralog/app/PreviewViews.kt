package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.R
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Small envelope preview for an analysis window. The curve is drawn in the
 * current theme colours and updates immediately when the window changes.
 */
class WindowPreviewView(context: Context) : View(context) {
    private var window = WindowFunction.VON_HANN
    private val density = resources.displayMetrics.density
    private val background = UiTheme.color(context, R.color.panel)
    private val grid = UiTheme.color(context, R.color.grid)
    private val accent = UiTheme.color(context, R.color.accent)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = grid
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(48, Color.red(accent), Color.green(accent), Color.blue(accent))
        style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeJoin = Paint.Join.ROUND
    }
    private val curve = Path()

    init {
        minimumHeight = (100 * density).toInt()
        contentDescription = context.getString(R.string.pref_window)
    }

    fun setWindow(function: WindowFunction) {
        if (window != function) {
            window = function
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = 8f * density
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)

        val pad = 12f * density
        val left = pad
        val right = w - pad
        val top = pad
        val bottom = h - pad
        val mid = (top + bottom) / 2f
        canvas.drawLine(left, bottom, right, bottom, gridPaint)
        canvas.drawLine(left, mid, right, mid, gridPaint)

        curve.reset()
        val samples = 180
        val size = 1024
        var first = true
        for (i in 0..samples) {
            val index = (i.toLong() * (size - 1) / samples).toInt()
            val value = window.coefficient(index, size).coerceIn(0f, 1.5f)
            val x = left + (right - left) * i / samples
            val y = bottom - (bottom - top) * value
            if (first) {
                curve.moveTo(x, y)
                first = false
            } else {
                curve.lineTo(x, y)
            }
        }
        canvas.drawPath(curve, linePaint)

        // Filled area under the curve.
        val fill = Path(curve).apply {
            lineTo(right, bottom)
            lineTo(left, bottom)
            close()
        }
        canvas.drawPath(fill, fillPaint)
    }
}

/**
 * Palette preview: the full 256-step ramp followed by a synthetic waterfall so
 * the low/high end and emphasis of a map are both visible at a glance.
 */
class ColormapPreviewView(context: Context) : View(context) {
    private var colormap = Colormap.ROSEUS
    private var palette = Palettes.argb(colormap)
    private val density = resources.displayMetrics.density
    private val background = UiTheme.color(context, R.color.panel)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
    private val cellPaint = Paint()
    private val rampPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rows = 30
    private val columns = 80
    private var ramp: LinearGradient? = null

    init {
        minimumHeight = (128 * density).toInt()
        contentDescription = context.getString(R.string.pref_colormap)
    }

    fun setColormap(id: Int) {
        if (colormap != id) {
            colormap = id
            palette = Palettes.argb(id)
            ramp = null
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = 8f * density
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)

        val pad = 10f * density
        val left = pad
        val right = w - pad
        val top = pad
        val barHeight = 14f * density
        val shader = ramp ?: LinearGradient(
            left, 0f, right, 0f, palette, null, Shader.TileMode.CLAMP,
        ).also { ramp = it }
        rampPaint.shader = shader
        val bar = android.graphics.RectF(left, top, right, top + barHeight)
        canvas.drawRoundRect(bar, 3f * density, 3f * density, rampPaint)

        val gridTop = top + barHeight + 8f * density
        val gridBottom = h - pad
        val gridLeft = left
        val gridRight = right
        val cellW = (gridRight - gridLeft) / columns
        val cellH = (gridBottom - gridTop) / rows
        for (row in 0 until rows) {
            val t = (row + 0.5f) / rows
            for (col in 0 until columns) {
                val f = (col + 0.5f) / columns
                val main = exp(-((f - (0.18f + 0.22f * t)) / 0.035f).toDouble().pow(2)).toFloat()
                val second = (0.72 * exp(-((f - (0.58f + 0.12f * t)) / 0.075f).toDouble().pow(2)))
                    .toFloat()
                val ripple = (0.06 * sin((f * 19f + t * 9f).toDouble())).toFloat().coerceAtLeast(0f)
                val level = (0.16f + 0.68f * main + 0.33f * second + ripple)
                    .coerceIn(0f, 1f)
                val index = (level * 255f).toInt().coerceIn(0, 255)
                cellPaint.color = palette[index]
                val x0 = gridLeft + col * cellW
                val y0 = gridTop + row * cellH
                canvas.drawRect(x0, y0, x0 + cellW + 0.5f, y0 + cellH + 0.5f, cellPaint)
            }
        }
    }
}

/**
 * Preview of a microphone correction curve: gain (dB) against log frequency
 * with a zero-gain reference line. The drawn curve is what
 * [MicCorrectionCurve.gainDbAt] returns across the calibrated span; outside
 * that span the analysis clamps to the endpoint gains instead of extrapolating.
 */
class CorrectionCurvePreviewView(context: Context) : View(context) {
    private var curve: MicCorrectionCurve? = null
    private val density = resources.displayMetrics.density
    private val background = UiTheme.color(context, R.color.panel)
    private val grid = UiTheme.color(context, R.color.grid)
    private val accent = UiTheme.color(context, R.color.accent)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = grid
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val zeroPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = grid
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(40, Color.red(accent), Color.green(accent), Color.blue(accent))
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val fillPath = Path()

    init {
        minimumHeight = (140 * density).toInt()
        contentDescription = context.getString(R.string.calibration_curve_preview_empty)
    }

    fun setCurve(value: MicCorrectionCurve?) {
        curve = value
        contentDescription = if (value == null) {
            context.getString(R.string.calibration_curve_preview_empty)
        } else {
            context.getString(
                R.string.calibration_curve_preview_desc,
                value.points.size,
                value.minFrequencyHz,
                value.maxFrequencyHz,
                value.minGainDb,
                value.maxGainDb,
            )
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = 8f * density
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)
        val current = curve ?: return

        val pad = 12f * density
        val left = pad
        val right = w - pad
        val top = pad
        val bottom = h - pad
        if (right <= left || bottom <= top) return

        val logMin = log10(current.minFrequencyHz.toDouble())
        val logMax = log10(current.maxFrequencyHz.toDouble())
        val logSpan = if (logMax > logMin) logMax - logMin else 1.0
        val gainLow = min(0f, current.minGainDb)
        val gainHigh = max(0f, current.maxGainDb)
        val gainSpan = (gainHigh - gainLow).takeIf { it > 0f } ?: 1f
        fun xFor(ratio: Double): Float = left + (right - left) * ratio.toFloat()
        fun yFor(db: Float): Float = bottom - (bottom - top) * ((db - gainLow) / gainSpan)

        canvas.drawLine(left, bottom, right, bottom, gridPaint)
        canvas.drawLine(left, top, right, top, gridPaint)
        var decade = ceil(logMin)
        while (decade <= floor(logMax)) {
            val x = xFor((decade - logMin) / logSpan)
            canvas.drawLine(x, top, x, bottom, gridPaint)
            decade += 1.0
        }
        val zeroY = yFor(0f)
        canvas.drawLine(left, zeroY, right, zeroY, zeroPaint)

        path.reset()
        val samples = 200
        for (i in 0..samples) {
            val ratio = i.toDouble() / samples
            val hz = 10.0.pow(logMin + logSpan * ratio).toFloat()
            val x = xFor(ratio)
            val y = yFor(current.gainDbAt(hz))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        fillPath.set(path)
        fillPath.lineTo(right, zeroY)
        fillPath.lineTo(left, zeroY)
        fillPath.close()
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(path, linePaint)
    }
}
