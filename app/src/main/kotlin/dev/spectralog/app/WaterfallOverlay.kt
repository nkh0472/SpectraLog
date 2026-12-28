package dev.spectralog.app

import dev.spectralog.R

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.Bundle
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.spectralog.core.dsp.DisplayMap
import kotlin.math.abs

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
    /** Spoken history span set by the host; included in the node's state description. */
    var timeSpanText: String? = null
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
        color = context.getColor(R.color.harmonic)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.inspect)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val cursorHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.inspect)
        style = Paint.Style.FILL
    }
    private val cursorHalfGap = 4f * density
    private val cursorHandleRadius = 2.5f * density
    private val cursorHandleY = 12f * density
    private val cursorLines = FloatArray(2)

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
        val map = displayMap ?: return
        if (!interacting) {
            for (frequency in guideFrequenciesHz) {
                if (frequency < map.minHz || frequency > map.maxHz) continue
                val x = map.frequencyToX(frequency).coerceIn(0f, 1f) * width
                canvas.drawLine(x, 0f, x, height.toFloat(), guidePaint)
            }
        }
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

    // A raw touch selects its frequency from x; accessibility click centers the
    // cursor, so coordinate touches intentionally do not invoke performClick.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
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
}
