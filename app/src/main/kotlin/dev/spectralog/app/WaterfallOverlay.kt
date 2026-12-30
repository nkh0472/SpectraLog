package dev.spectralog.app

import dev.spectralog.R

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.spectralog.core.dsp.DisplayMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Transparent input layer over the waterfall. A vertical two-finger pinch
 * scales the visible history duration; the divider handle between spectrum and
 * waterfall changes the view height instead.
 */
class WaterfallGestureOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    var onTimeSpanScale: ((scale: Float, finished: Boolean) -> Unit)? = null
    var onTimeSpanStep: ((longer: Boolean) -> Unit)? = null
    var onFrequencySelect: ((frequencyHz: Float) -> Unit)? = null
    var onInteractionChange: ((interacting: Boolean) -> Unit)? = null
    /** Called when a box dragged in range-select mode is finished. */
    var onRangeSelectionEdited: ((minHz: Float, maxHz: Float, minDb: Float, maxDb: Float) -> Unit)? = null
    /** Spoken history span set by the host; included in the node's state description. */
    var timeSpanText: String? = null
    /** History span in seconds shown by the waterfall; drives the time axis. */
    var timeSpanSeconds: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /** Spoken waterfall-height percentage set by the host. */
    var waterfallSharePercent: Int? = null
    var displayMap: DisplayMap? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var cursorFrequencyHz: Float? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var guideFrequenciesHz: List<Float> = emptyList()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /**
     * Tracked-peak trail (time-ordered samples). Empty while peak tracking is
     * off; the trail is drawn over the waterfall with the same time/frequency
     * mapping as the waterfall rows ([TrackOverlayGeometry], [DisplayMap]).
     */
    var trackSamples: List<TrackSample> = emptyList()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /** Newest-frame timestamp that sits at the waterfall's top edge; 0 = no trail anchor. */
    var trackAnchorMs: Long = 0L
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /** When true, single-finger drags draw a frequency/level selection box. */
    var rangeSelectMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) clearSelection()
            invalidate()
        }
    private var selectionStartX = Float.NaN
    private var selectionEndX = Float.NaN
    private var selectionStartY = Float.NaN
    private var selectionEndY = Float.NaN
    private var selectionStartHz = Float.NaN
    private var selectionEndHz = Float.NaN
    private var selectionStartDb = Float.NaN
    private var selectionEndDb = Float.NaN
    private var selectionRect = FloatArray(4)
    private val selectionFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.accent)
        alpha = 50
        style = Paint.Style.FILL
    }
    private val selectionEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.accent)
        strokeWidth = 1.5f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }
    private var multiTouch = false
    private var singleTouch = false
    private var interacting = false
    private var lastDx = 0f
    private var lastDy = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private val density = resources.displayMetrics.density
    private val axisLock = GestureAxisLock(lockThresholdPx = 10f * density, forcedLockPx = 28f * density)
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.harmonic)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.inspect)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val cursorHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.inspect)
        style = Paint.Style.FILL
    }
    private val cursorHalfGap = 4f * density
    private val cursorHandleRadius = 2.5f * density
    private val cursorHandleY = 12f * density
    private val cursorLines = FloatArray(2)
    private val axisTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.waterfall_axis)
        textSize = 10f * resources.displayMetrics.scaledDensity
    }
    private val axisLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.waterfall_axis)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak_track)
        strokeWidth = 1.8f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val trackPath = Path()

    init {
        contentDescription = context.getString(R.string.waterfall_label)
        isFocusable = true
        isClickable = true
    }

    private fun stateDescriptionText(): String {
        val parts = ArrayList<String>(3)
        val map = displayMap
        val cursor = cursorFrequencyHz
        if (cursor != null && cursor.isFinite() &&
            (map == null || (cursor >= map.minHz && cursor <= map.maxHz))
        ) {
            parts.add(context.getString(R.string.a11y_cursor_frequency, AccessibilitySteps.formatFrequency(cursor)))
        }
        timeSpanText?.takeIf { it.isNotBlank() }?.let {
            parts.add(context.getString(R.string.waterfall_time_current, it))
        }
        waterfallSharePercent?.let {
            parts.add(context.getString(R.string.a11y_waterfall_height, it))
        }
        return parts.joinToString(" · ")
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        applyNodeState(info, context.getString(R.string.waterfall_label), stateDescriptionText())
        if (displayMap != null) {
            info.addAction(accessibilityAction(R.id.a11y_action_frequency_decrease, R.string.a11y_action_frequency_decrease))
            info.addAction(accessibilityAction(R.id.a11y_action_frequency_increase, R.string.a11y_action_frequency_increase))
        }
        if (onTimeSpanStep != null) {
            info.addAction(accessibilityAction(R.id.a11y_action_longer_history, R.string.a11y_action_longer_history))
            info.addAction(accessibilityAction(R.id.a11y_action_shorter_history, R.string.a11y_action_shorter_history))
        }
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        when (action) {
            R.id.a11y_action_frequency_decrease -> {
                stepCursor(-1)
                return true
            }
            R.id.a11y_action_frequency_increase -> {
                stepCursor(1)
                return true
            }
            R.id.a11y_action_longer_history -> {
                val callback = onTimeSpanStep ?: return false
                callback(true)
                return true
            }
            R.id.a11y_action_shorter_history -> {
                val callback = onTimeSpanStep ?: return false
                callback(false)
                return true
            }
        }
        return super.performAccessibilityAction(action, args)
    }

    override fun performClick(): Boolean {
        super.performClick()
        val map = displayMap ?: return true
        val center = (map.minHz + map.maxHz) / 2f
        cursorFrequencyHz = center
        onFrequencySelect?.invoke(center)
        announceCursor()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            stepCursor(-1)
            true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            stepCursor(1)
            true
        }
        KeyEvent.KEYCODE_PAGE_UP -> {
            val callback = onTimeSpanStep
            if (callback != null) {
                callback(true)
                true
            } else {
                super.onKeyDown(keyCode, event)
            }
        }
        KeyEvent.KEYCODE_PAGE_DOWN -> {
            val callback = onTimeSpanStep
            if (callback != null) {
                callback(false)
                true
            } else {
                super.onKeyDown(keyCode, event)
            }
        }
        else -> super.onKeyDown(keyCode, event)
    }

    private fun stepCursor(direction: Int) {
        val map = displayMap ?: return
        val current = cursorFrequencyHz?.takeIf { it.isFinite() }?.coerceIn(map.minHz, map.maxHz)
            ?: (map.minHz + map.maxHz) / 2f
        val next = AccessibilitySteps.stepFrequency(current, map, direction)
        cursorFrequencyHz = next
        onFrequencySelect?.invoke(next)
        announceCursor()
    }

    private fun announceCursor() {
        val frequency = cursorFrequencyHz ?: return
        announceAction(
            context.getString(R.string.a11y_cursor_frequency, AccessibilitySteps.formatFrequency(frequency)),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawTimeAxis(canvas)
        val map = displayMap ?: return
        if (!interacting) {
            for (frequency in guideFrequenciesHz) {
                if (frequency < map.minHz || frequency > map.maxHz) continue
                val x = map.frequencyToX(frequency).coerceIn(0f, 1f) * width
                canvas.drawLine(x, 0f, x, height.toFloat(), guidePaint)
            }
            drawTrack(canvas, map)
        }
        drawSelection(canvas, map)
        val frequency = cursorFrequencyHz ?: return
        if (!frequency.isFinite() || frequency < map.minHz || frequency > map.maxHz) return
        val x = map.frequencyToX(frequency).coerceIn(0f, 1f) * width
        // Two thin lines flank the selected frequency so the waterfall content
        // at the selection itself is not covered by a center line.
        WaterfallCursorGeometry.flankingXs(
            centerX = x,
            width = width.toFloat(),
            halfGapPx = cursorHalfGap,
            result = cursorLines,
        )
        val leftX = cursorLines[0]
        val rightX = cursorLines[1]
        canvas.drawLine(leftX, 0f, leftX, height.toFloat(), cursorPaint)
        canvas.drawLine(rightX, 0f, rightX, height.toFloat(), cursorPaint)
        canvas.drawCircle(x, cursorHandleY, cursorHandleRadius, cursorHandlePaint)
    }

    private fun drawTimeAxis(canvas: Canvas) {
        val span = timeSpanSeconds
        val h = height.toFloat()
        if (!(span > 0f) || h <= 0f || width <= 0) return
        val ticks = WaterfallTimeAxis.tickSeconds(span)
        if (ticks.isEmpty()) return
        val metrics = axisTextPaint.fontMetrics
        val ascent = -metrics.ascent
        val pad = 2f * density
        val lineX = 2f * density
        val tickLength = 4f * density
        val textX = lineX + tickLength + 2f * density
        canvas.drawLine(lineX, 0f, lineX, h, axisLinePaint)
        val maxTextWidth = width - textX - pad
        for (elapsed in ticks) {
            val y = (elapsed / span * h).coerceIn(0f, h)
            val baseline = (y - pad).coerceIn(pad + ascent, h - pad)
            canvas.drawLine(lineX, y, lineX + tickLength, y, axisLinePaint)
            if (maxTextWidth <= 0f) continue
            val label = if (elapsed <= 0f) {
                context.getString(R.string.waterfall_axis_now)
            } else {
                context.getString(R.string.waterfall_axis_ago, formatAxisTime(elapsed))
            }
            if (axisTextPaint.measureText(label) > maxTextWidth) continue
            canvas.drawText(label, textX, baseline, axisTextPaint)
        }
    }

    /**
     * Overlays the tracked-peak trail. The newest sample (anchor) is the top
     * edge and a sample one time-span older is the bottom edge, matching the
     * waterfall row layout. Samples outside the visible frequency range, lost
     * samples and samples older than the span break the polyline; the trail is
     * hidden while a waterfall gesture is active, like the frequency guides.
     */
    private fun drawTrack(canvas: Canvas, map: DisplayMap) {
        val samples = trackSamples
        val anchor = trackAnchorMs
        val span = timeSpanSeconds
        val w = width.toFloat()
        val h = height.toFloat()
        if (samples.isEmpty() || anchor < 0L || !(span > 0f) || w <= 0f || h <= 0f) return
        val path = trackPath
        path.rewind()
        val stride = maxOf(1, samples.size / TRACK_MAX_POINTS)
        var penDown = false
        var plotted = 0
        for (i in samples.indices) {
            val sample = samples[i]
            if (sample.lost) {
                penDown = false
                continue
            }
            val y = TrackOverlayGeometry.y(anchor, sample.timestampMs, span, h)
            val frequency = sample.frequencyHz
            val usable = y.isFinite() && y <= h && frequency.isFinite() &&
                frequency >= map.minHz && frequency <= map.maxHz
            if (!usable) {
                penDown = false
                continue
            }
            if (i % stride != 0) continue
            val x = map.frequencyToX(frequency).coerceIn(0f, 1f) * w
            if (penDown) {
                path.lineTo(x, y)
            } else {
                path.moveTo(x, y)
                penDown = true
            }
            plotted++
        }
        if (plotted > 0) canvas.drawPath(path, trackPaint)
    }

    private fun formatAxisTime(seconds: Float): String = when {
        seconds < 60f -> context.getString(R.string.time_seconds, seconds.roundToInt())
        seconds < 3600f -> context.getString(R.string.time_minutes, seconds / 60f)
        else -> context.getString(R.string.time_hours, seconds / 3600f)
    }

    /** Mirrors a selection made on the spectrum so the waterfall shows the same box. */
    fun setSelection(
        rangeHz: ClosedFloatingPointRange<Float>?,
        rangeDb: ClosedFloatingPointRange<Float>? = null,
    ) {
        if (rangeHz == null) {
            clearSelection()
            invalidate()
            return
        }
        selectionStartHz = rangeHz.start
        selectionEndHz = rangeHz.endInclusive
        val db = rangeDb?.takeIf { it.endInclusive - it.start > 0f }
        selectionStartDb = db?.start ?: Float.NaN
        selectionEndDb = db?.endInclusive ?: Float.NaN
        selectionStartY = Float.NaN
        selectionEndY = Float.NaN
        invalidate()
    }

    private fun clearSelection() {
        selectionStartX = Float.NaN
        selectionEndX = Float.NaN
        selectionStartY = Float.NaN
        selectionEndY = Float.NaN
        selectionStartHz = Float.NaN
        selectionEndHz = Float.NaN
        selectionStartDb = Float.NaN
        selectionEndDb = Float.NaN
    }

    private fun drawSelection(canvas: Canvas, map: DisplayMap) {
        if (!selectionStartHz.isFinite() || !selectionEndHz.isFinite()) return
        val x1 = map.frequencyToX(selectionStartHz).coerceIn(0f, 1f) * width
        val x2 = map.frequencyToX(selectionEndHz).coerceIn(0f, 1f) * width
        val left = minOf(x1, x2)
        val right = maxOf(x1, x2)
        val hasDb = selectionStartDb.isFinite() && selectionEndDb.isFinite()
        val top = if (hasDb) map.dbToY(maxOf(selectionStartDb, selectionEndDb)) * height else 0f
        val bottom = if (hasDb) map.dbToY(minOf(selectionStartDb, selectionEndDb)) * height else height.toFloat()
        selectionRect[0] = left
        selectionRect[1] = top
        selectionRect[2] = right
        selectionRect[3] = bottom
        canvas.drawRect(left, top, right, bottom, selectionFillPaint)
        canvas.drawRect(left, top, right, bottom, selectionEdgePaint)
    }

    // A raw touch selects its frequency from x; accessibility click centers the
    // cursor, so coordinate touches intentionally do not invoke performClick.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (rangeSelectMode) {
            handleRangeSelectionTouch(event)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                singleTouch = true
                updateInteraction(true)
                selectAt(event.x)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    if (singleTouch) {
                        singleTouch = false
                        updateInteraction(false)
                    }
                    multiTouch = true
                    axisLock.reset()
                    lastDx = abs(event.getX(0) - event.getX(1))
                    lastDy = abs(event.getY(0) - event.getY(1))
                    lastMidX = (event.getX(0) + event.getX(1)) / 2f
                    lastMidY = (event.getY(0) + event.getY(1)) / 2f
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (multiTouch && event.pointerCount >= 2) {
                    val midX = (event.getX(0) + event.getX(1)) / 2f
                    val midY = (event.getY(0) + event.getY(1)) / 2f
                    val dx = abs(event.getX(0) - event.getX(1))
                    val dy = abs(event.getY(0) - event.getY(1))
                    val axis = axisLock.update(
                        panDx = midX - lastMidX,
                        panDy = midY - lastMidY,
                        spanDx = dx - lastDx,
                        spanDy = dy - lastDy,
                    )
                    if (axis == GestureAxis.VERTICAL && lastDy > 2f && dy > 2f) {
                        val ratio = dy / lastDy
                        val damped = (1f + (ratio - 1f) * 0.55f).coerceIn(0.94f, 1.06f)
                        if (abs(ratio - 1f) > 0.004f) {
                            onTimeSpanScale?.invoke(damped, false)
                        }
                    }
                    lastDx = dx
                    lastDy = dy
                    lastMidX = midX
                    lastMidY = midY
                } else if (singleTouch) {
                    selectAt(event.x)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (multiTouch && event.pointerCount <= 2) {
                    axisLock.reset()
                    finishGesture()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                axisLock.reset()
                finishGesture()
                if (singleTouch) {
                    singleTouch = false
                    updateInteraction(false)
                }
            }
        }
        return true
    }

    private fun handleRangeSelectionTouch(event: MotionEvent) {
        val map = displayMap ?: return
        if (width <= 0 || height <= 0) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x.coerceIn(0f, width.toFloat())
                val y = event.y.coerceIn(0f, height.toFloat())
                selectionStartX = x
                selectionEndX = x
                selectionStartY = y
                selectionEndY = y
                selectionStartHz = map.xToFrequency((x / width).coerceIn(0f, 1f))
                selectionEndHz = selectionStartHz
                selectionStartDb = map.yToDb((y / height).coerceIn(0f, 1f))
                selectionEndDb = selectionStartDb
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val x = event.x.coerceIn(0f, width.toFloat())
                val y = event.y.coerceIn(0f, height.toFloat())
                selectionEndX = x
                selectionEndY = y
                selectionEndHz = map.xToFrequency((x / width).coerceIn(0f, 1f))
                selectionEndDb = map.yToDb((y / height).coerceIn(0f, 1f))
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val minHz = minOf(selectionStartHz, selectionEndHz)
                val maxHz = maxOf(selectionStartHz, selectionEndHz)
                if (event.actionMasked != MotionEvent.ACTION_UP ||
                    !minHz.isFinite() || !maxHz.isFinite() ||
                    maxHz <= minHz || abs(selectionEndX - selectionStartX) < 8f * density
                ) {
                    clearSelection()
                    invalidate()
                    return
                }
                val topDb = maxOf(selectionStartDb, selectionEndDb)
                val bottomDb = minOf(selectionStartDb, selectionEndDb)
                val dbSelected = topDb.isFinite() && bottomDb.isFinite() &&
                    abs(selectionEndY - selectionStartY) >= 8f * density
                // Keep only the vertical span that was actually dragged; a mostly
                // horizontal drag selects the full amplitude axis.
                if (!dbSelected) {
                    selectionStartDb = Float.NaN
                    selectionEndDb = Float.NaN
                } else {
                    selectionStartDb = bottomDb
                    selectionEndDb = topDb
                }
                invalidate()
                onRangeSelectionEdited?.invoke(
                    minHz,
                    maxHz,
                    if (dbSelected) bottomDb else Float.NaN,
                    if (dbSelected) topDb else Float.NaN,
                )
            }
        }
    }

    private fun selectAt(x: Float) {
        val map = displayMap ?: return
        if (width <= 0) return
        val nx = (x / width).coerceIn(0f, 1f)
        val frequency = map.xToFrequency(nx).coerceIn(map.minHz, map.maxHz)
        cursorFrequencyHz = frequency
        onFrequencySelect?.invoke(frequency)
    }

    private fun updateInteraction(active: Boolean) {
        if (interacting == active) return
        interacting = active
        onInteractionChange?.invoke(active)
        invalidate()
    }

    private fun finishGesture() {
        if (multiTouch) {
            multiTouch = false
            onTimeSpanScale?.invoke(1f, true)
        }
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    private companion object {
        /** Upper bound for trail points handed to the canvas; longer trails are decimated. */
        const val TRACK_MAX_POINTS = 2000
    }
}
