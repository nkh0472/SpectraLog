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
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.FilterChain
import dev.spectralog.core.dsp.FilterPreset
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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
        WATERFALL_TIME, AVERAGING, AUTO_RANGE, FILTER,
    }

    private val density = resources.displayMetrics.density
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = UiTheme.color(context, R.color.panel)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = UiTheme.color(context, R.color.grid)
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
        color = UiTheme.color(context, R.color.text_secondary)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_secondary)
        textSize = 10f * resources.displayMetrics.scaledDensity
    }
    private val path = Path()
    private var filterLabel: String? = null
    private var filterChain: FilterChain? = null
    private val filterSamplesDb = FloatArray(FILTER_SAMPLE_COUNT)
    private var filterMinDb = -1f
    private var filterMaxDb = 1f

    init {
        contentDescription = context.getString(R.string.settings_help_note)
        setPadding(0, 0, 0, 0)
        if (kind == Kind.FILTER) {
            filterChain = FilterPreset.NONE.create(DEFAULT_SAMPLE_RATE)
            filterLabel = context.getString(R.string.filter_none)
            computeFilterCurve(DEFAULT_SAMPLE_RATE)
        }
    }

    /**
     * Draws the magnitude response of the filter that is currently active.
     * Called by the settings help dialog so the FILTER diagram matches the
     * selected preset, the editable custom biquad and the sample rate.
     */
    fun setFilter(preset: FilterPreset, custom: BiquadSpec?, sampleRate: Int, label: String) {
        if (kind != Kind.FILTER) return
        val safeRate = if (sampleRate > 0) sampleRate else DEFAULT_SAMPLE_RATE
        filterChain = preset.create(safeRate, custom)
        filterLabel = label
        computeFilterCurve(safeRate)
        contentDescription = "${context.getString(R.string.filter_response_a11y)} — $label"
        invalidate()
    }

    private fun computeFilterCurve(sampleRate: Int) {
        val chain = filterChain ?: return
        val minHz = BiquadSpec.MIN_FREQUENCY_HZ
        val maxHz = max(minHz, sampleRate * BiquadSpec.MAX_FREQUENCY_RATIO)
        val logMin = log10(minHz.toDouble())
        val logSpan = max(0.0001, log10(maxHz.toDouble()) - logMin)
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (i in 0 until FILTER_SAMPLE_COUNT) {
            val fraction = i.toFloat() / (FILTER_SAMPLE_COUNT - 1)
            val hz = 10.0.pow(logMin + fraction * logSpan).toFloat()
            val response = chain.magnitudeResponseDb(hz)
            val db = if (response.isFinite()) response else FILTER_MIN_DB
            filterSamplesDb[i] = db.coerceIn(FILTER_MIN_DB, FILTER_MAX_DB)
            if (db < lo) lo = db
            if (db > hi) hi = db
        }
        lo = min(lo, 0f)
        hi = max(hi, 0f)
        if (hi - lo < FILTER_MIN_SPAN_DB) {
            val mid = (lo + hi) / 2f
            lo = mid - FILTER_MIN_SPAN_DB / 2f
            hi = mid + FILTER_MIN_SPAN_DB / 2f
        }
        val padding = (hi - lo) * 0.08f
        filterMinDb = lo - padding
        filterMaxDb = hi + padding
        if (filterMaxDb - filterMinDb < 0.001f) filterMaxDb = filterMinDb + 1f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (116f * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (kind == Kind.FILTER) {
            drawFilterResponse(canvas)
            return
        }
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
            Kind.WATERFALL_TIME -> drawWaterfallTime(canvas, leftRect, rightRect)
            Kind.AVERAGING -> drawSmooth(canvas, leftRect, rightRect)
            Kind.AUTO_RANGE -> drawAutoRange(canvas, leftRect, rightRect)
            Kind.FILTER -> Unit
        }
    }

    private fun labels(): Pair<String, String> = when (kind) {
        Kind.WINDOW -> "Rect" to "Hann"
        Kind.LOG_SCALE -> "Linear" to "Log"
        Kind.AUTO_RANGE -> context.getString(R.string.diagram_fixed) to
            context.getString(R.string.diagram_auto)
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
        tracePaint.color = UiTheme.color(context, R.color.trace)
        val rectValues = listOf(0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.85f, 0.85f)
        drawCurve(canvas, left, rectValues)
        val hann = List(17) { i ->
            val t = i / 16f
            (0.85f * (0.5f - 0.5f * kotlin.math.cos(2.0 * PI * t))).toFloat()
        }
        drawCurve(canvas, right, hann)
    }

    private fun drawScale(canvas: Canvas, left: RectF, right: RectF) {
        secondaryPaint.color = UiTheme.color(context, R.color.text_secondary)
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
        tracePaint.color = UiTheme.color(context, R.color.peak)
        drawCurve(canvas, right, held, tracePaint)
        tracePaint.color = UiTheme.color(context, R.color.trace)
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
        fillPaint.color = UiTheme.color(context, R.color.peak)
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
        secondaryPaint.color = UiTheme.color(context, R.color.harmonic)
        secondaryPaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f * density, 3f * density), 0f)
        for (fraction in listOf(0.3f, 0.5f, 0.7f, 0.9f)) {
            val x = right.left + right.width() * fraction
            canvas.drawLine(x, right.top + 3f * density, x, right.bottom - 3f * density, secondaryPaint)
        }
        secondaryPaint.pathEffect = null
        secondaryPaint.color = UiTheme.color(context, R.color.text_secondary)
    }

    private fun drawScope(canvas: Canvas, left: RectF, right: RectF) {
        drawCurve(canvas, left, listOf(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f))
        val wave = List(25) { i ->
            val t = i / 24f
            0.5f + 0.38f * sin(2.0 * PI * t * 2.0).toFloat()
        }
        drawCurve(canvas, right, wave)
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

    private fun drawFilterResponse(canvas: Canvas) {
        val top = 18f * density
        val bottom = height - 6f * density
        val left = 2f * density
        val right = width - 2f * density
        val rect = RectF(left, top, right, bottom)
        val radius = 5f * density
        canvas.drawRoundRect(rect, radius, radius, panelPaint)
        drawGrid(canvas, rect)
        val label = filterLabel ?: context.getString(R.string.filter_none)
        drawCentered(canvas, label, width / 2f, top - 6f * density)
        val span = max(0.001f, filterMaxDb - filterMinDb)
        val zeroY = rect.bottom - rect.height() * ((0f - filterMinDb) / span)
        if (zeroY in rect.top..rect.bottom) {
            canvas.drawLine(rect.left, zeroY, rect.right, zeroY, gridPaint)
        }
        path.rewind()
        for (i in 0 until FILTER_SAMPLE_COUNT) {
            val x = rect.left + rect.width() * i / (FILTER_SAMPLE_COUNT - 1)
            val fraction = ((filterSamplesDb[i] - filterMinDb) / span).coerceIn(0f, 1f)
            val y = rect.bottom - rect.height() * fraction
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        tracePaint.color = UiTheme.color(context, R.color.accent)
        canvas.drawPath(path, tracePaint)
        val topLabel = formatDb(filterMaxDb)
        val bottomLabel = formatDb(filterMinDb)
        canvas.drawText(topLabel, rect.left + 3f * density, rect.top + 10f * density, titlePaint)
        canvas.drawText(bottomLabel, rect.left + 3f * density, rect.bottom - 3f * density, titlePaint)
    }

    private fun formatDb(db: Float): String {
        val text = String.format(Locale.US, "%+.0f dB", db)
        return if (text == "+0 dB") "0 dB" else text
    }

    private fun drawCentered(canvas: Canvas, text: String, cx: Float, baseline: Float) {
        val width = titlePaint.measureText(text)
        canvas.drawText(text, cx - width / 2f, baseline, titlePaint)
    }

    companion object {
        private const val FILTER_SAMPLE_COUNT = 160
        private const val FILTER_MIN_DB = -72f
        private const val FILTER_MAX_DB = 30f
        private const val FILTER_MIN_SPAN_DB = 12f
        private const val DEFAULT_SAMPLE_RATE = 48000

        fun forHelp(context: Context, helpRes: Int): HelpDiagramView? {
            val kind = when (helpRes) {
                R.string.help_window -> Kind.WINDOW
                R.string.help_log_scale -> Kind.LOG_SCALE
                R.string.help_max_hold -> Kind.MAX_HOLD
                R.string.help_smooth_curve -> Kind.SMOOTH
                R.string.help_show_peaks -> Kind.PEAKS
                R.string.help_show_harmonics -> Kind.HARMONICS
                R.string.help_show_scope -> Kind.SCOPE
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
