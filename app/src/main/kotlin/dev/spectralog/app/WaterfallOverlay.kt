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
    private var lastDy = 0f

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
                    lastDy = abs(event.getY(0) - event.getY(1))
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (multiTouch && event.pointerCount >= 2) {
                    val dy = abs(event.getY(0) - event.getY(1))
                    if (lastDy > 2f && dy > 2f) {
                        val ratio = dy / lastDy
                        if (abs(ratio - 1f) > 0.002f) {
                            onTimeSpanScale?.invoke(ratio.coerceIn(0.5f, 2f), false)
                            lastDy = dy
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (multiTouch && event.pointerCount <= 2) finishGesture()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finishGesture()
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
