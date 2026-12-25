package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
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
    private var multiTouch = false
    private var lastDx = 0f
    private var lastDy = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private val density = resources.displayMetrics.density
    private val axisLock = GestureAxisLock(lockThresholdPx = 10f * density, forcedLockPx = 28f * density)

    init {
        contentDescription = context.getString(R.string.waterfall_time_gesture)
        isClickable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> multiTouch = false
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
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
            }
        }
        return true
    }

    private fun finishGesture() {
        if (multiTouch) {
            multiTouch = false
            onTimeSpanScale?.invoke(1f, true)
        }
        parent?.requestDisallowInterceptTouchEvent(false)
    }
}
