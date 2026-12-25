package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Small before/after sketches shown inside the "?" help dialogs for display and
 * gesture options. The sketches are deliberately schematic: they explain what
 * changes visually, while the help text remains the source of exact semantics.
 */
internal class HelpDiagramView(
    context: Context,
    private val kind: Kind,
) : View(context) {
    enum class Kind {
        WINDOW, LOG_SCALE, MAX_HOLD, SMOOTH, PEAKS, HARMONICS, SCOPE,
        WATERFALL_SIZE, WATERFALL_TIME, AVERAGING, AUTO_RANGE, FILTER,
    }

    private val density = resources.displayMetrics.density
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = context.getColor(R.color.panel)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = context.getColor(R.color.grid)
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        color = context.getColor(R.color.text_secondary)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.text_secondary)
        textSize = 10f * resources.displayMetrics.scaledDensity
    }
    private val path = Path()

    init {
        contentDescription = context.getString(R.string.settings_help_note)
        setPadding(0, 0, 0, 0)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (116f * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = 10f * density
        val panelWidth = (width - gap) / 2f
        val top = 22f * density
        val bottom = height - 8f * density
        val leftRect = RectF(0f, top, panelWidth, bottom)
        val rightRect = RectF(panelWidth + gap, top, width.toFloat(), bottom)
        drawPanel(canvas, leftRect, rightRect)
        val labels = labels()
        drawCentered(canvas, labels.first, leftRect.left + leftRect.width() / 2f, top - 8f * density)
        drawCentered(canvas, labels.second, rightRect.left + rightRect.width() / 2f, top - 8f * density)
        when (kind) {
            Kind.WINDOW -> drawWindow(canvas, leftRect, rightRect)
            Kind.LOG_SCALE -> drawScale(canvas, leftRect, rightRect)
            Kind.MAX_HOLD -> drawMaxHold(canvas, leftRect, rightRect)
            Kind.SMOOTH -> drawSmooth(canvas, leftRect, rightRect)
            Kind.PEAKS -> drawPeaks(canvas, leftRect, rightRect)
            Kind.HARMONICS -> drawHarmonics(canvas, leftRect, rightRect)
            Kind.SCOPE -> drawScope(canvas, leftRect, rightRect)
            Kind.WATERFALL_SIZE -> drawWaterfallSize(canvas, leftRect, rightRect)
            Kind.WATERFALL_TIME -> drawWaterfallTime(canvas, leftRect, rightRect)
            Kind.AVERAGING -> drawSmooth(canvas, leftRect, rightRect)
            Kind.AUTO_RANGE -> drawAutoRange(canvas, leftRect, rightRect)
            Kind.FILTER -> drawFilter(canvas, leftRect, rightRect)
        }
    }

    private fun labels(): Pair<String, String> = when (kind) {
        Kind.WINDOW -> "Rect" to "Hann"
        Kind.LOG_SCALE -> "Linear" to "Log"
        Kind.AUTO_RANGE -> context.getString(R.string.diagram_fixed) to
            context.getString(R.string.diagram_auto)
        Kind.WATERFALL_SIZE -> "30%" to "60%"
        Kind.WATERFALL_TIME -> context.getString(R.string.diagram_short) to
            context.getString(R.string.diagram_long)
        else -> context.getString(R.string.diagram_off) to context.getString(R.string.diagram_on)
    }

    private fun drawPanel(canvas: Canvas, left: RectF, right: RectF) {
        val radius = 5f * density
        canvas.drawRoundRect(left, radius, radius, panelPaint)
        canvas.drawRoundRect(right, radius, radius, panelPaint)
        drawGrid(canvas, left)
        drawGrid(canvas, right)
    }

    private fun drawGrid(canvas: Canvas, rect: RectF) {
        val gx = rect.width() / 3f
        val gy = rect.height() / 3f
        for (i in 1..2) {
            canvas.drawLine(rect.left + gx * i, rect.top, rect.left + gx * i, rect.bottom, gridPaint)
            canvas.drawLine(rect.left, rect.top + gy * i, rect.right, rect.top + gy * i, gridPaint)
        }
        val r = 5f * density
        canvas.drawRoundRect(rect, r, r, gridPaint)
    }

    private fun drawCurve(canvas: Canvas, rect: RectF, values: List<Float>, paint: Paint = tracePaint) {
        path.rewind()
        for ((i, value) in values.withIndex()) {
            val x = rect.left + rect.width() * i / (values.size - 1).coerceAtLeast(1)
            val y = rect.bottom - rect.height() * value.coerceIn(0f, 1f) * 0.88f - rect.height() * 0.06f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, paint)
    }

    private fun drawWindow(canvas: Canvas, left: RectF, right: RectF) {
        tracePaint.color = context.getColor(R.color.trace)
        val rectValues = listOf(0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.85f)
        drawCurve(canvas, left, rectValues)
        val hann = List(17) { i ->
            val t = i / 16f
            (0.85f * (0.5f - 0.5f * kotlin.math.cos(2.0 * PI * t))).toFloat()
        }
        drawCurve(canvas, right, hann)
    }

    private fun drawScale(canvas: Canvas, left: RectF, right: RectF) {
        secondaryPaint.color = context.getColor(R.color.text_secondary)
        for (i in 0..4) {
            val x = left.left + left.width() * i / 4f
            canvas.drawLine(x, left.top + 4f * density, x, left.bottom - 4f * density, secondaryPaint)
        }
        val ticks = listOf(0.0, 0.3, 0.55, 0.7, 0.82, 0.9, 0.95, 1.0)
        for (t in ticks) {
            val x = right.left + right.width() * t.toFloat()
            canvas.drawLine(x, right.top + 4f * density, x, right.bottom - 4f * density, secondaryPaint)
        }
        drawCurve(canvas, left, listOf(0.2f, 0.35f, 0.3f, 0.65f, 0.55f, 0.8f, 0.7f, 0.9f))
        drawCurve(canvas, right, listOf(0.2f, 0.35f, 0.3f, 0.65f, 0.55f, 0.8f, 0.7f, 0.9f))
    }

    private fun drawMaxHold(canvas: Canvas, left: RectF, right: RectF) {
        val now = listOf(0.28f, 0.36f, 0.3f, 0.55f, 0.42f, 0.63f, 0.5f, 0.68f)
        val held = listOf(0.45f, 0.58f, 0.57f, 0.74f, 0.72f, 0.84f, 0.8f, 0.86f)
        drawCurve(canvas, left, now)
        drawCurve(canvas, right, now)
        tracePaint.color = context.getColor(R.color.peak)
        drawCurve(canvas, right, held, tracePaint)
        tracePaint.color = context.getColor(R.color.trace)
    }

    private fun drawSmooth(canvas: Canvas, left: RectF, right: RectF) {
        val noisy = listOf(0.28f, 0.6f, 0.35f, 0.7f, 0.42f, 0.62f, 0.48f, 0.72f, 0.5f, 0.66f)
        val smooth = listOf(0.42f, 0.48f, 0.5f, 0.55f, 0.56f, 0.58f, 0.6f, 0.6f, 0.58f, 0.55f)
        drawCurve(canvas, left, noisy)
        drawCurve(canvas, right, smooth)
    }

    private fun drawPeaks(canvas: Canvas, left: RectF, right: RectF) {
        val values = listOf(0.2f, 0.34f, 0.3f, 0.58f, 0.45f, 0.8f, 0.5f, 0.68f, 0.55f, 0.72f)
        drawCurve(canvas, left, values)
        drawCurve(canvas, right, values)
        fillPaint.color = context.getColor(R.color.peak)
        for (index in listOf(3, 5, 7, 9)) {
            val x = right.left + right.width() * index / (values.size - 1).toFloat()
            val y = right.bottom - right.height() * values[index] * 0.88f - right.height() * 0.06f
            canvas.drawCircle(x, y, 2.2f * density, fillPaint)
        }
    }

    private fun drawHarmonics(canvas: Canvas, left: RectF, right: RectF) {
        val values = listOf(0.2f, 0.3f, 0.8f, 0.35f, 0.28f, 0.42f, 0.3f, 0.35f, 0.28f, 0.2f)
        drawCurve(canvas, left, values)
        drawCurve(canvas, right, values)
        secondaryPaint.color = context.getColor(R.color.harmonic)
        secondaryPaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f * density, 3f * density), 0f)
        for (fraction in listOf(0.3f, 0.5f, 0.7f, 0.9f)) {
            val x = right.left + right.width() * fraction
            canvas.drawLine(x, right.top + 3f * density, x, right.bottom - 3f * density, secondaryPaint)
        }
        secondaryPaint.pathEffect = null
        secondaryPaint.color = context.getColor(R.color.text_secondary)
    }

    private fun drawScope(canvas: Canvas, left: RectF, right: RectF) {
        drawCurve(canvas, left, listOf(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f))
        val wave = List(25) { i ->
            val t = i / 24f
            0.5f + 0.38f * sin(2.0 * PI * t * 2.0).toFloat()
        }
        drawCurve(canvas, right, wave)
    }

    private fun drawWaterfallSize(canvas: Canvas, left: RectF, right: RectF) {
        for ((rect, spectrumFraction) in listOf(left to 0.7f, right to 0.4f)) {
            val split = rect.top + rect.height() * spectrumFraction
            canvas.drawLine(rect.left, split, rect.right, split, secondaryPaint)
            // Spectrum trace above, waterfall bands below.
            drawCurve(
                canvas,
                RectF(rect.left, rect.top, rect.right, split),
                listOf(0.3f, 0.5f, 0.35f, 0.7f, 0.45f, 0.6f, 0.4f, 0.55f, 0.45f),
            )
            val rows = 6
            for (i in 0 until rows) {
                val y = split + (rect.bottom - split) * (i + 0.5f) / rows
                val alpha = 60 + (i * 25)
                fillPaint.color = Color.argb(alpha.coerceAtMost(255), 255, 140, 60)
                canvas.drawRect(rect.left + 2f * density, y, rect.right - 2f * density, y + 2.5f * density, fillPaint)
            }
        }
    }

    private fun drawWaterfallTime(canvas: Canvas, left: RectF, right: RectF) {
        for ((rect, rows) in listOf(left to 16, right to 6)) {
            val yStep = rect.height() / rows
            for (i in 0 until rows) {
                val y = rect.top + yStep * i
                val alpha = (40 + i * (180 / rows)).coerceAtMost(220)
                fillPaint.color = Color.argb(alpha, 255, 140, 60)
                canvas.drawRect(rect.left + 2f * density, y, rect.right - 2f * density, y + yStep.coerceAtMost(4f * density), fillPaint)
            }
        }
    }

    private fun drawAutoRange(canvas: Canvas, left: RectF, right: RectF) {
        val values = listOf(0.4f, 0.6f, 0.45f, 0.75f, 0.55f, 0.85f, 0.6f, 0.7f, 0.5f)
        // Fixed 0..-120 dB: the signal is squeezed near the bottom.
        drawCurve(
            canvas,
            RectF(left.left, left.top + left.height() * 0.7f, left.right, left.bottom),
            values,
        )
        // Auto range: the same signal fills the whole plotting area.
        drawCurve(canvas, right, values)
    }

    private fun drawFilter(canvas: Canvas, left: RectF, right: RectF) {
        // Left: unfiltered flat response. Right: a low-pass-style analysis filter.
        drawCurve(canvas, left, List(13) { 0.85f })
        drawCurve(
            canvas,
            right,
            listOf(0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.82f, 0.72f, 0.5f, 0.28f, 0.12f, 0.06f, 0.04f),
        )
    }

    private fun drawCentered(canvas: Canvas, text: String, cx: Float, baseline: Float) {
        val width = titlePaint.measureText(text)
        canvas.drawText(text, cx - width / 2f, baseline, titlePaint)
    }

    companion object {
        fun forHelp(context: Context, helpRes: Int): HelpDiagramView? {
            val kind = when (helpRes) {
                R.string.help_window -> Kind.WINDOW
                R.string.help_log_scale -> Kind.LOG_SCALE
                R.string.help_max_hold -> Kind.MAX_HOLD
                R.string.help_smooth_curve -> Kind.SMOOTH
                R.string.help_show_peaks -> Kind.PEAKS
                R.string.help_show_harmonics -> Kind.HARMONICS
                R.string.help_show_scope -> Kind.SCOPE
                R.string.help_waterfall_size -> Kind.WATERFALL_SIZE
                R.string.help_waterfall_time -> Kind.WATERFALL_TIME
                R.string.help_spectrum_averaging -> Kind.AVERAGING
                R.string.help_auto_range -> Kind.AUTO_RANGE
                R.string.help_filter -> Kind.FILTER
                else -> return null
            }
            return HelpDiagramView(context, kind)
        }
    }
}
