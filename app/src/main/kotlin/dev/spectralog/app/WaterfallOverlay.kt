package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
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
    var onFrequencySelect: ((frequencyHz: Float) -> Unit)? = null
    var onInteractionChange: ((interacting: Boolean) -> Unit)? = null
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
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val cursorHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.inspect)
        style = Paint.Style.FILL
    }

    init {
        contentDescription = context.getString(R.string.waterfall_time_gesture)
        isClickable = true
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
        if (frequency < map.minHz || frequency > map.maxHz) return
        val x = map.frequencyToX(frequency).coerceIn(0f, 1f) * width
        val handleY = 12f * density
        val gap = 5f * density
        canvas.drawLine(x, 0f, x, (handleY - gap).coerceAtLeast(0f), cursorPaint)
        canvas.drawLine(x, handleY + gap, x, height.toFloat(), cursorPaint)
        canvas.drawCircle(x, handleY, 3f * density, cursorHandlePaint)
    }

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
