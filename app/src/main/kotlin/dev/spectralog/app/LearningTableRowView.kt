package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.widget.LinearLayout

/**
 * One compact Markdown table row drawn as a single rounded card. The row owns
 * the fill, the rounded outline and the vertical column separators, so cells
 * do not paint overlapping borders. Cells stay transparent and are stretched
 * to the row's measured height in [onLayout], which keeps every cell filled to
 * the same height even when one cell wraps more lines than its neighbours.
 */
class LearningTableRowView(context: Context) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private var cornerRadius = 0f
    private var borderWidth = 0f

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
    }

    /** Applies fill, border and separator colors with dp-based geometry. */
    fun setCardStyle(fillColor: Int, borderColor: Int, cornerDp: Int, strokeDp: Int) {
        fillPaint.color = fillColor
        borderPaint.color = borderColor
        dividerPaint.color = borderColor
        cornerRadius = cornerDp * density
        borderWidth = (strokeDp * density).coerceAtLeast(1f)
        borderPaint.strokeWidth = borderWidth
        dividerPaint.strokeWidth = borderWidth
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val inset = borderWidth / 2f
        rect.set(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint)
        val top = inset
        val bottom = height - inset
        for (index in 0 until childCount - 1) {
            val x = getChildAt(index).right.toFloat()
            if (x > inset && x < width - inset) {
                canvas.drawLine(x, top, x, bottom, dividerPaint)
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val cellTop = paddingTop
        val cellBottom = height - paddingBottom
        if (cellBottom <= cellTop) return
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.top != cellTop || child.bottom != cellBottom) {
                child.layout(child.left, cellTop, child.right, cellBottom)
            }
        }
    }

}
