package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Bundle
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.spectralog.core.dsp.ScopeMath
import dev.spectralog.core.dsp.ScopeTrace
import dev.spectralog.core.dsp.TriggerSlope
import kotlin.math.abs
import kotlin.math.max

/** Audio-frequency oscilloscope with triggering, measurements and time cursors. */
class ScopeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    /** Invoked by the accessible reset action; the host owns the persisted settings. */
    var onResetRequest: (() -> Unit)? = null
    private var samples = FloatArray(0)
    private var trace: ScopeTrace? = null
    private var sampleRate = 48000
    private var timePerDivisionMs = 2f
    private var range = ScopeRange.AUTO
    private var triggerLevel = 0f
    private var triggerRising = true
    private var cursorsEnabled = false
    private var held = false
    private var cursorA = 0.25f
    private var cursorB = 0.75f
    private var draggingCursor = -1
    private var readout = "—"
    private var cursorReadout = ""
    private var timeLabel = ""
    private var rangeLabel = ""
    private val density = resources.displayMetrics.density
    private val textSize = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        11f,
        resources.displayMetrics,
    )
    private val readoutSize = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        12f,
        resources.displayMetrics,
    )
    private val cursorLabelSize = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        15f,
        resources.displayMetrics,
    )
    private val bgPaint = Paint().apply { color = UiTheme.color(context, R.color.waterfall_bg) }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.grid)
        strokeWidth = 0.75f * density
        style = Paint.Style.STROKE
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.trace)
        strokeWidth = 1.4f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val triggerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        style = Paint.Style.FILL
    }
    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        alpha = 130
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.accent)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val readoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_primary)
        textSize = readoutSize
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isSubpixelText = true
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_secondary)
        textSize = textSize
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isSubpixelText = true
    }
    private val holdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        textSize = textSize
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        isSubpixelText = true
    }
    private val cursorLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.accent)
        textSize = cursorLabelSize
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        isSubpixelText = true
    }
    private val path = Path()
    private val triggerMarker = Path()
    private val holdText = context.getString(R.string.scope_hold)
    private var holdTextWidth = 0f
    private var rangeLabelWidth = 0f
    private var tracePeakAbs = 0f
    private var pathTrace: ScopeTrace? = null
    private var pathWidth = 0
    private var pathHeight = 0
    private var pathMaxAbs = 0f

    init {
        contentDescription = context.getString(R.string.scope_label)
        isFocusable = true
        holdTextWidth = readoutPaint.measureText(holdText)
    }

    fun configure(
        sampleRate: Int,
        timePerDivisionMs: Float,
        range: ScopeRange,
        triggerLevel: Float,
        triggerRising: Boolean,
        cursorsEnabled: Boolean,
    ) {
        this.sampleRate = sampleRate
        val options = ScopeMath.availableTimePerDivisionMs(sampleRate)
        this.timePerDivisionMs = if (options.isEmpty()) {
            timePerDivisionMs
        } else {
            options.minByOrNull { abs(it - timePerDivisionMs) } ?: timePerDivisionMs
        }
        this.range = range
        this.triggerLevel = triggerLevel.coerceIn(-1f, 1f)
        this.triggerRising = triggerRising
        this.cursorsEnabled = cursorsEnabled
        analyze()
        invalidate()
    }

    /** Replace the captured waveform unless Hold is active. */
    fun setSamples(data: FloatArray) {
        if (held) return
        samples = data
        analyze()
        invalidate()
    }

    fun clear() {
        samples = FloatArray(0)
        trace = null
        readout = "—"
        cursorReadout = ""
        held = false
        analyze()
        invalidate()
    }

    fun setHold(value: Boolean) {
        held = value
        invalidate()
    }

    fun isHeld(): Boolean = held

    fun effectiveTimePerDivisionMs(): Float = timePerDivisionMs

    private fun analyze() {
        timeLabel = context.getString(
            R.string.scope_time_value,
            formatScopeTime(context, timePerDivisionMs),
        )
        rangeLabel = scopeRangeLabel(context, range)
        rangeLabelWidth = labelPaint.measureText(rangeLabel)
        if (samples.size < 2) {
            trace = null
            tracePeakAbs = 0f
            readout = "—"
            cursorReadout = ""
            return
        }
        val result = ScopeMath.analyze(
            samples = samples,
            sampleRate = sampleRate,
            timePerDivisionMs = timePerDivisionMs,
            triggerLevel = triggerLevel,
            slope = if (triggerRising) TriggerSlope.RISING else TriggerSlope.FALLING,
        )
        trace = result
        var peak = 1e-4f
        for (value in result.samples) peak = max(peak, abs(value))
        tracePeakAbs = peak
        val measurements = result.measurements
        readout = context.getString(
            R.string.scope_readout,
            formatScopeAmplitude(measurements.peakToPeak),
            formatScopeAmplitude(measurements.rms),
            formatScopeFrequency(context, measurements.frequencyHz),
        )
        updateCursorReadout()
    }

    private fun updateCursorReadout() {
        if (!cursorsEnabled) {
            cursorReadout = ""
            return
        }
        val totalMs = ScopeMath.HORIZONTAL_DIVISIONS * timePerDivisionMs
        val deltaMs = abs(cursorB - cursorA) * totalMs
        cursorReadout = context.getString(
            R.string.scope_cursor_readout,
            formatScopeTime(context, deltaMs),
            formatScopeFrequency(context, if (deltaMs > 0f) 1000f / deltaMs else Float.NaN),
        )
    }

    private fun cursorTimeMs(fraction: Float): Float =
        fraction * ScopeMath.HORIZONTAL_DIVISIONS * timePerDivisionMs

    private fun accessibilityStateDescription(): String {
        val parts = ArrayList<String>(6)
        parts.add(
            context.getString(
                R.string.a11y_scope_time_base,
                formatScopeTime(context, timePerDivisionMs),
            ),
        )
        parts.add(context.getString(R.string.a11y_scope_range, rangeLabel))
        parts.add(
            context.getString(
                R.string.a11y_scope_trigger,
                context.getString(if (triggerRising) R.string.scope_slope_rising else R.string.scope_slope_falling),
                formatScopeNumber(triggerLevel),
            ),
        )
        parts.add(
            if (trace == null) context.getString(R.string.a11y_scope_no_waveform) else readout,
        )
        parts.add(context.getString(if (held) R.string.a11y_scope_held else R.string.a11y_scope_running))
        if (cursorsEnabled) {
            val deltaMs = abs(cursorB - cursorA) * ScopeMath.HORIZONTAL_DIVISIONS * timePerDivisionMs
            parts.add(
                context.getString(
                    R.string.a11y_scope_cursors,
                    formatScopeTime(context, cursorTimeMs(cursorA)),
                    formatScopeTime(context, cursorTimeMs(cursorB)),
                    formatScopeTime(context, deltaMs),
                    formatScopeFrequency(context, if (deltaMs > 0f) 1000f / deltaMs else Float.NaN),
                ),
            )
        }
        return parts.joinToString(" · ")
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        applyNodeState(info, context.getString(R.string.scope_label), accessibilityStateDescription())
        if (cursorsEnabled) {
            info.addAction(accessibilityAction(R.id.a11y_action_cursor_a_left, R.string.a11y_action_cursor_a_left))
            info.addAction(accessibilityAction(R.id.a11y_action_cursor_a_right, R.string.a11y_action_cursor_a_right))
            info.addAction(accessibilityAction(R.id.a11y_action_cursor_b_left, R.string.a11y_action_cursor_b_left))
            info.addAction(accessibilityAction(R.id.a11y_action_cursor_b_right, R.string.a11y_action_cursor_b_right))
        }
        if (onResetRequest != null) {
            info.addAction(accessibilityAction(R.id.a11y_action_reset_scope, R.string.a11y_action_reset_scope))
        }
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        when (action) {
            R.id.a11y_action_cursor_a_left -> {
                stepCursor(0, -1)
                return true
            }
            R.id.a11y_action_cursor_a_right -> {
                stepCursor(0, 1)
                return true
            }
            R.id.a11y_action_cursor_b_left -> {
                stepCursor(1, -1)
                return true
            }
            R.id.a11y_action_cursor_b_right -> {
                stepCursor(1, 1)
                return true
            }
            R.id.a11y_action_reset_scope -> {
                val callback = onResetRequest ?: return false
                callback()
                return true
            }
        }
        return super.performAccessibilityAction(action, args)
    }

    // Arrow keys move cursor A; Page Up/Down move cursor B.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            stepCursor(0, -1)
            true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            stepCursor(0, 1)
            true
        }
        KeyEvent.KEYCODE_PAGE_UP -> {
            stepCursor(1, -1)
            true
        }
        KeyEvent.KEYCODE_PAGE_DOWN -> {
            stepCursor(1, 1)
            true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    private fun stepCursor(which: Int, direction: Int) {
        if (!cursorsEnabled) return
        val delta = direction * AccessibilitySteps.SCOPE_CURSOR_STEP_FRACTION
        val current = if (which == 0) cursorA else cursorB
        val next = AccessibilitySteps.stepCursorFraction(current, delta)
        if (which == 0) cursorA = next else cursorB = next
        updateCursorReadout()
        invalidate()
        announceAction(
            context.getString(
                R.string.a11y_scope_cursor_moved,
                if (which == 0) "A" else "B",
                formatScopeTime(context, cursorTimeMs(next)),
            ),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val widthF = w.toFloat()
        val heightF = h.toFloat()
        canvas.drawRect(0f, 0f, widthF, heightF, bgPaint)
        for (i in 0..ScopeMath.HORIZONTAL_DIVISIONS) {
            val x = widthF * i / ScopeMath.HORIZONTAL_DIVISIONS
            canvas.drawLine(x, 0f, x, heightF, gridPaint)
        }
        for (i in 0..4) {
            val y = heightF * i / 4f
            canvas.drawLine(0f, y, widthF, y, gridPaint)
        }

        val currentTrace = trace
        val data = currentTrace?.samples
        if (data != null && data.size >= 2) {
            val maxAbs = range.maxAbs ?: tracePeakAbs
            val mid = heightF / 2f
            val yScale = (heightF / 2f) * 0.9f / maxAbs.coerceAtLeast(1e-4f)
            // Rebuilding the path is only needed when the trace, size or
            // vertical scale changed (e.g. hold/cursor redraws reuse it).
            if (pathTrace !== currentTrace || pathWidth != w || pathHeight != h || pathMaxAbs != maxAbs) {
                path.rewind()
                val lastX = w.toFloat()
                for (i in data.indices) {
                    val x = lastX * i / (data.size - 1).toFloat()
                    val y = mid - data[i] * yScale
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                pathTrace = currentTrace
                pathWidth = w
                pathHeight = h
                pathMaxAbs = maxAbs
            }
            canvas.drawPath(path, tracePaint)

            if (currentTrace.triggered) {
                val levelY = mid - triggerLevel * yScale
                if (levelY in 0f..heightF) {
                    canvas.drawLine(0f, levelY, widthF, levelY, levelPaint)
                    triggerMarker.rewind()
                    val marker = 5f * density
                    triggerMarker.moveTo(0f, levelY)
                    triggerMarker.lineTo(marker, levelY - marker)
                    triggerMarker.lineTo(marker, levelY + marker)
                    triggerMarker.close()
                    canvas.drawPath(triggerMarker, triggerPaint)
                }
            }
        }

        val left = 7f * density
        val top = readoutSize + 5f * density
        canvas.drawText(readout, left, top, readoutPaint)
        if (held) {
            val holdX = widthF - holdTextWidth - left
            canvas.drawText(holdText, holdX, top, holdPaint)
        }
        if (cursorsEnabled) {
            val ax = cursorA * widthF
            val bx = cursorB * widthF
            canvas.drawLine(ax, 0f, ax, heightF, cursorPaint)
            canvas.drawLine(bx, 0f, bx, heightF, cursorPaint)
            val labelY = top + maxOf(readoutSize, cursorLabelSize) + 6f * density
            canvas.drawText("A", ax + 4f * density, labelY, cursorLabelPaint)
            canvas.drawText("B", bx + 4f * density, labelY, cursorLabelPaint)
            canvas.drawText(cursorReadout, left, labelY, readoutPaint)
        }
        val bottom = heightF - 5f * density
        canvas.drawText(timeLabel, left, bottom, labelPaint)
        val rangeX = widthF - rangeLabelWidth - left
        canvas.drawText(rangeLabel, rangeX, bottom, labelPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!cursorsEnabled) return super.onTouchEvent(event)
        val widthF = width.coerceAtLeast(1).toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val f = (event.x / widthF).coerceIn(0f, 1f)
                draggingCursor = if (abs(f - cursorA) <= abs(f - cursorB)) 0 else 1
                moveCursor(f)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingCursor >= 0) {
                    moveCursor((event.x / widthF).coerceIn(0f, 1f))
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                draggingCursor = -1
                performClick()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                draggingCursor = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun moveCursor(fraction: Float) {
        if (draggingCursor == 0) cursorA = fraction else cursorB = fraction
        updateCursorReadout()
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
