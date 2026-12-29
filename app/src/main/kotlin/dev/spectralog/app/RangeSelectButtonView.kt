package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import dev.spectralog.R

/**
 * Compact semi-transparent range-selection button shown in the statistics
 * window header. The view keeps a 48 dp touch target while the visible
 * circle is inset; the glyph is drawn directly instead of relying on a
 * font symbol: a magnifier for Select, a magnifier with a plus for Zoom,
 * and a magnifier with a cross for Cancel.
 */
internal class RangeSelectButtonView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val circle = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
    }
    private var action = RangeSelectionAction.SELECT

    init {
        isClickable = true
        isFocusable = true
        val inset = (8f * density).toInt()
        background = InsetDrawable(circle, inset, inset, inset, inset)
        applyActionStyle()
    }

    fun setAction(newAction: RangeSelectionAction) {
        if (newAction == action) return
        action = newAction
        applyActionStyle()
        invalidate()
    }

    private fun applyActionStyle() {
        val accent = UiTheme.color(context, R.color.accent)
        val panel = UiTheme.color(context, R.color.panel)
        val stroke = UiTheme.color(context, R.color.button_stroke)
        when (action) {
            RangeSelectionAction.SELECT -> {
                circle.setColor(withAlpha(panel, 0x66))
                circle.setStroke((1f * density).toInt(), withAlpha(stroke, 0x99))
            }
            RangeSelectionAction.ZOOM -> {
                // A range is available: tint the chip so the selectable state is visible.
                circle.setColor(withAlpha(accent, 0x33))
                circle.setStroke((1f * density).toInt(), withAlpha(accent, 0x99))
            }
            RangeSelectionAction.CANCEL -> {
                // Selection in progress: stronger tint so the cancel state is unmistakable.
                circle.setColor(withAlpha(accent, 0x59))
                circle.setStroke((1f * density).toInt(), withAlpha(accent, 0xCC))
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = withAlpha(UiTheme.color(context, R.color.accent), 0xCC)
        val cx = width / 2f
        val cy = height / 2f
        // Magnifier: a ring plus a short diagonal handle pointing bottom-right.
        val lensRadius = 5.5f * density
        val lensCx = cx - 1.5f * density
        val lensCy = cy - 1.5f * density
        canvas.drawCircle(lensCx, lensCy, lensRadius, paint)
        val handleStart = lensRadius * 0.7071f
        canvas.drawLine(
            lensCx + handleStart,
            lensCy + handleStart,
            lensCx + lensRadius + 3.2f * density,
            lensCy + lensRadius + 3.2f * density,
            paint,
        )
        when (action) {
            RangeSelectionAction.SELECT -> Unit
            RangeSelectionAction.ZOOM -> {
                val plus = 2.8f * density
                canvas.drawLine(lensCx - plus, lensCy, lensCx + plus, lensCy, paint)
                canvas.drawLine(lensCx, lensCy - plus, lensCx, lensCy + plus, paint)
            }
            RangeSelectionAction.CANCEL -> {
                val arm = 2.6f * density
                canvas.drawLine(lensCx - arm, lensCy - arm, lensCx + arm, lensCy + arm, paint)
                canvas.drawLine(lensCx + arm, lensCy - arm, lensCx - arm, lensCy + arm, paint)
            }
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha shl 24) or (color and 0x00FFFFFF)

    companion object {
        /** Overlay touch target size in dp; the visible circle is inset inside it. */
        const val SIZE_DP = 48

        /** Gap from the spectrum's top and end edges in dp. */
        const val MARGIN_DP = 6
    }
}
