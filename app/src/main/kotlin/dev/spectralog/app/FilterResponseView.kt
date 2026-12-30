package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import dev.spectralog.R
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.FilterChain
import dev.spectralog.core.dsp.FilterPreset
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Read-only magnitude response plot for the active signal filter (system
 * preset or editable custom biquad). The curve is sampled only when the
 * preset/design/sample rate changes; [onDraw] reuses cached [Path]s and
 * [Paint]s and performs no per-frame allocations.
 *
 * The vertical range adapts to the sampled response so gentle presets (DC
 * block, 20 Hz high pass, 12 kHz low pass) and narrow notches are clearly
 * visible instead of collapsing onto the 0 dB line. Sampling is dense enough
 * on the logarithmic axis to resolve high-Q 50/60 Hz notches, and the plot
 * labels its frequency and decibel ticks.
 */
class FilterResponseView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val background = UiTheme.color(context, R.color.panel)
    private val gridColor = UiTheme.color(context, R.color.grid)
    private val accent = UiTheme.color(context, R.color.accent)
    private val labelColor = UiTheme.color(context, R.color.text_secondary)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = gridColor
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val zeroPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = gridColor
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(56, Color.red(accent), Color.green(accent), Color.blue(accent))
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelColor
        style = Paint.Style.FILL
        textSize = 9f * scaledDensity
    }
    private val curve = Path()
    private val fill = Path()
    private val samplesDb = FloatArray(SAMPLE_COUNT)
    private val verticalGrid = FloatArray(TICKS.size)

    private var preset = FilterPreset.NONE
    private var custom: BiquadSpec? = null
    private var sampleRate = 48000
    private var minHz = 20f
    private var maxHz = 21600f
    private var logMin = 0f
    private var logSpan = 1f
    private var chain: FilterChain? = null
    private var dirty = true
    private var peakDb = 0f
    private var peakFrequencyHz = 0f

    private var plotTopDb = 6f
    private var plotBottomDb = -6f
    private var gridStepDb = 6f
    private val horizontalGrid = FloatArray(GRID_LINE_CAPACITY)
    private var horizontalGridCount = 0

    /** Peak gain of the sampled response, in dB (or NaN when unknown). */
    var peakGainDb: Float = Float.NaN
        private set

    /** Frequency at which the sampled response peaks, in Hz. */
    var peakGainFrequencyHz: Float = Float.NaN
        private set

    init {
        minimumHeight = (110 * density).toInt()
    }

    fun setFilter(preset: FilterPreset, custom: BiquadSpec?, sampleRate: Int) {
        val safeRate = if (sampleRate > 0) sampleRate else 48000
        if (this.preset == preset && this.custom == custom && this.sampleRate == safeRate) return
        this.preset = preset
        this.custom = custom
        this.sampleRate = safeRate
        chain = preset.create(safeRate, custom)
        computeCurve()
        invalidate()
    }

    private fun computeCurve() {
        minHz = BiquadSpec.MIN_FREQUENCY_HZ
        maxHz = max(minHz, safeRate() * BiquadSpec.MAX_FREQUENCY_RATIO)
        logMin = log10(minHz)
        logSpan = max(0.0001f, log10(maxHz) - logMin)
        val filter = chain
        var best = Float.NEGATIVE_INFINITY
        var bestIndex = 0
        var minSample = 0f
        var maxSample = 0f
        for (i in 0 until SAMPLE_COUNT) {
            val fraction = i.toFloat() / (SAMPLE_COUNT - 1)
            val hz = 10f.pow(logMin + fraction * logSpan)
            val response = filter?.magnitudeResponseDb(hz) ?: 0f
            val db = if (response.isFinite()) response else PLOT_MIN_DB
            samplesDb[i] = db.coerceIn(PLOT_MIN_DB, PLOT_MAX_DB)
            if (db < minSample) minSample = db
            if (db > maxSample) maxSample = db
            if (response.isFinite() && response > best) {
                best = response
                bestIndex = i
            }
        }
        if (best.isFinite()) {
            peakDb = best
            peakFrequencyHz = frequencyAt(bestIndex)
            peakGainDb = peakDb
            peakGainFrequencyHz = peakFrequencyHz
            contentDescription = context.getString(R.string.filter_response_a11y)
        } else {
            peakDb = 0f
            peakFrequencyHz = minHz
            peakGainDb = Float.NaN
            peakGainFrequencyHz = Float.NaN
        }
        computeVerticalRange(minSample, maxSample)
        dirty = true
        verticalGrid.fill(Float.NaN)
        for (i in TICKS.indices) {
            if (TICKS[i] in minHz..maxHz) {
                verticalGrid[i] = (log10(TICKS[i]) - logMin) / logSpan
            }
        }
    }

    /**
     * Chooses a decibel window that keeps the response shape visible. The whole
     * response (plus a 0 dB reference) fits inside the window, with at least
     * [MIN_SPAN_DB] of height and "nice" 6 dB / 12 dB / 24 dB tick spacing.
     */
    private fun computeVerticalRange(minSample: Float, maxSample: Float) {
        var lo = min(minSample, 0f) - PADDING_DB
        var hi = max(maxSample, 0f) + PADDING_DB
        if (hi - lo < MIN_SPAN_DB) {
            val mid = (lo + hi) / 2f
            lo = mid - MIN_SPAN_DB / 2f
            hi = mid + MIN_SPAN_DB / 2f
        }
        if (lo < PLOT_MIN_DB) {
            lo = PLOT_MIN_DB
            hi = max(hi, lo + MIN_SPAN_DB)
        }
        if (hi > PLOT_MAX_DB) {
            hi = PLOT_MAX_DB
            lo = min(lo, hi - MIN_SPAN_DB)
        }
        lo = floor(lo / NICE_STEP_DB) * NICE_STEP_DB
        hi = ceil(hi / NICE_STEP_DB) * NICE_STEP_DB
        if (hi - lo < MIN_SPAN_DB) hi = lo + MIN_SPAN_DB
        plotBottomDb = lo.coerceAtLeast(PLOT_MIN_DB)
        plotTopDb = hi.coerceAtMost(PLOT_MAX_DB)
        val span = plotTopDb - plotBottomDb
        gridStepDb = when {
            span <= 18f -> 6f
            span <= 36f -> 12f
            else -> 24f
        }
        horizontalGridCount = 0
        var db = ceil(plotBottomDb / gridStepDb) * gridStepDb
        while (db <= plotTopDb + 0.001f && horizontalGridCount < horizontalGrid.size) {
            horizontalGrid[horizontalGridCount++] = db
            db += gridStepDb
        }
    }

    private fun safeRate(): Int = if (sampleRate > 0) sampleRate else 48000

    private fun frequencyAt(index: Int): Float {
        val fraction = index.toFloat() / (SAMPLE_COUNT - 1)
        return 10f.pow(logMin + fraction * logSpan)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dirty = true
    }

    private fun rebuildPath() {
        val w = width.toFloat()
        val h = height.toFloat()
        curve.reset()
        fill.reset()
        if (w <= 0f || h <= 0f) {
            dirty = false
            return
        }
        val left = leftPad()
        val right = w - RIGHT_PAD_DP * density
        val top = TOP_PAD_DP * density
        val bottom = h - bottomPad()
        val plotWidth = right - left
        val plotHeight = max(1f, bottom - top)
        val span = max(0.001f, plotTopDb - plotBottomDb)
        var first = true
        for (i in 0 until SAMPLE_COUNT) {
            val x = left + plotWidth * i / (SAMPLE_COUNT - 1)
            val db = samplesDb[i].coerceIn(plotBottomDb, plotTopDb)
            val y = bottom - plotHeight * ((db - plotBottomDb) / span)
            if (first) {
                curve.moveTo(x, y)
                fill.moveTo(x, y)
                first = false
            } else {
                curve.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(right, bottom)
        fill.lineTo(left, bottom)
        fill.close()
        dirty = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (dirty) rebuildPath()
        val radius = 8f * density
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)
        val left = leftPad()
        val right = w - RIGHT_PAD_DP * density
        val top = TOP_PAD_DP * density
        val bottom = h - bottomPad()
        val plotWidth = right - left
        val plotHeight = max(1f, bottom - top)
        val span = max(0.001f, plotTopDb - plotBottomDb)

        // Horizontal decibel guides across the adaptive window.
        for (i in 0 until horizontalGridCount) {
            val db = horizontalGrid[i]
            val y = bottom - plotHeight * ((db - plotBottomDb) / span)
            canvas.drawLine(left, y, right, y, if (db == 0f) zeroPaint else gridPaint)
            val label = String.format(Locale.US, "%+.0f dB", db).replace("+0", "0")
            canvas.drawText(label, left - 4f * density - labelPaint.measureText(label), y + 3f * density, labelPaint)
        }
        // Vertical decade guides (100 Hz, 1 kHz, 10 kHz) with labels.
        val labelBaseline = bottom + 12f * density
        for (i in TICKS.indices) {
            val fraction = verticalGrid[i]
            if (fraction.isNaN()) continue
            val x = left + plotWidth * fraction
            canvas.drawLine(x, top, x, bottom, gridPaint)
            val label = tickLabel(TICKS[i])
            val widthPx = labelPaint.measureText(label)
            val labelX = (x - widthPx / 2f).coerceIn(left, max(left, right - widthPx))
            canvas.drawText(label, labelX, labelBaseline, labelPaint)
        }
        canvas.drawPath(fill, fillPaint)
        canvas.drawPath(curve, linePaint)
    }

    private fun tickLabel(hz: Float): String =
        if (hz >= 1000f) {
            String.format(Locale.US, "%.0f kHz", hz / 1000f)
        } else {
            String.format(Locale.US, "%.0f Hz", hz)
        }

    private fun leftPad(): Float = 36f * density

    private fun bottomPad(): Float = 16f * density

    private companion object {
        const val SAMPLE_COUNT = 512
        const val PLOT_MIN_DB = -72f
        const val PLOT_MAX_DB = 30f
        const val MIN_SPAN_DB = 12f
        const val NICE_STEP_DB = 6f
        const val PADDING_DB = 3f
        const val TOP_PAD_DP = 8f
        const val RIGHT_PAD_DP = 8f
        const val GRID_LINE_CAPACITY = 16
        val TICKS = floatArrayOf(100f, 1000f, 10000f)
    }
}
