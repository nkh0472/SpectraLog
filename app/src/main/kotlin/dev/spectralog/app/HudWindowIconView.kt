package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import dev.spectralog.R

/**
 * Small 48 dp touch icon used in the floating statistics window header:
 * icon-only play/pause for live monitoring and the collapse/expand chevron.
 * Icons are drawn with Canvas so they render the same on every device and
 * never depend on a glyph being present in the system font.
 */
internal class HudWindowIconView(context: Context, kind: Kind) : View(context) {
    enum class Kind { PAUSE, PLAY, CHEVRON_DOWN, CHEVRON_UP }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.accent)
        style = Paint.Style.FILL
    }
    private val chevronPath = Path()
    private var currentKind = kind

    init {
        isClickable = true
        isFocusable = true
        minimumWidth = dp(48)
        minimumHeight = dp(48)
    }

    fun setKind(newKind: Kind) {
        if (newKind == currentKind) return
        currentKind = newKind
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val size = 6.5f * density
        when (currentKind) {
            Kind.PAUSE -> {
                val barWidth = 3f * density
                val gap = 2.5f * density
                val top = cy - size
                val bottom = cy + size
                canvas.drawRect(cx - gap - barWidth, top, cx - gap, bottom, paint)
                canvas.drawRect(cx + gap, top, cx + gap + barWidth, bottom, paint)
            }
            Kind.PLAY -> {
                chevronPath.reset()
                chevronPath.moveTo(cx - size * 0.65f, cy - size)
                chevronPath.lineTo(cx + size, cy)
                chevronPath.lineTo(cx - size * 0.65f, cy + size)
                chevronPath.close()
                canvas.drawPath(chevronPath, paint)
            }
            Kind.CHEVRON_DOWN -> drawChevron(canvas, cx, cy, pointingDown = true)
            Kind.CHEVRON_UP -> drawChevron(canvas, cx, cy, pointingDown = false)
        }
    }

    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, pointingDown: Boolean) {
        val halfWidth = 6f * density
        val halfHeight = 3.5f * density
        val startY = if (pointingDown) cy - halfHeight else cy + halfHeight
        val endY = if (pointingDown) cy + halfHeight else cy - halfHeight
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        chevronPath.reset()
        chevronPath.moveTo(cx - halfWidth, startY)
        chevronPath.lineTo(cx, endY)
        chevronPath.lineTo(cx + halfWidth, startY)
        canvas.drawPath(chevronPath, paint)
        paint.style = Paint.Style.FILL
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
