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
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Read-only magnitude response plot for the active signal filter (system
 * preset or editable custom biquad). The curve is sampled only when the
 * preset/design/sample rate changes; [onDraw] reuses cached [Path]s and
 * [Paint]s and performs no per-frame allocations.
 */
class FilterResponseView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val background = context.getColor(R.color.panel)
    private val gridColor = context.getColor(R.color.grid)
    private val accent = context.getColor(R.color.accent)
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
        strokeWidth = 1.8f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(40, Color.red(accent), Color.green(accent), Color.blue(accent))
        style = Paint.Style.FILL
    }
    private val curve = Path()
    private val fill = Path()
    private val samplesDb = FloatArray(SAMPLE_COUNT)
    private val verticalGrid = FloatArray(3)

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
        for (i in 0 until SAMPLE_COUNT) {
            val fraction = i.toFloat() / (SAMPLE_COUNT - 1)
            val hz = 10f.pow(logMin + fraction * logSpan)
            val db = filter?.magnitudeResponseDb(hz) ?: 0f
            samplesDb[i] = if (db.isFinite()) db else Y_MIN_DB
            if (db.isFinite() && db > best) {
                best = db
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
        dirty = true
        verticalGrid.fill(Float.NaN)
        for (i in TICKS.indices) {
            if (TICKS[i] in minHz..maxHz) {
                verticalGrid[i] = (log10(TICKS[i]) - logMin) / logSpan
            }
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
        val pad = 10f * density
        val left = pad
        val right = w - pad
        val top = pad
        val bottom = h - pad
        val plotWidth = right - left
        val plotHeight = bottom - top
        var first = true
        for (i in 0 until SAMPLE_COUNT) {
            val x = left + plotWidth * i / (SAMPLE_COUNT - 1)
            val db = samplesDb[i].coerceIn(Y_MIN_DB, Y_MAX_DB)
            val y = bottom - plotHeight * ((db - Y_MIN_DB) / (Y_MAX_DB - Y_MIN_DB))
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
        val pad = 10f * density
        val left = pad
        val right = w - pad
        val top = pad
        val bottom = h - pad
        val plotWidth = right - left
        val plotHeight = bottom - top

        // Horizontal decibel guides (-40, -20, 0 dB).
        for (db in GRID_DB) {
            val y = bottom - plotHeight * ((db - Y_MIN_DB) / (Y_MAX_DB - Y_MIN_DB))
            canvas.drawLine(left, y, right, y, if (db == 0f) zeroPaint else gridPaint)
        }
        // Vertical decade guides (100 Hz, 1 kHz, 10 kHz).
        for (fraction in verticalGrid) {
            if (fraction.isNaN()) continue
            val x = left + plotWidth * fraction
            canvas.drawLine(x, top, x, bottom, gridPaint)
        }
        canvas.drawPath(fill, fillPaint)
        canvas.drawPath(curve, linePaint)
    }

    private companion object {
        const val SAMPLE_COUNT = 160
        const val Y_MIN_DB = -60f
        const val Y_MAX_DB = 30f
        val GRID_DB = floatArrayOf(-40f, -20f, 0f)
        val TICKS = floatArrayOf(100f, 1000f, 10000f)
    }
}
