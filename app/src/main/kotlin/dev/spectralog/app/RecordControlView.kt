package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.spectralog.R

/**
 * Recording control placed at the start of the header action row: a compact
 * red state circle plus a compact text label matching the header buttons.
 * While recording the filled dot blinks at 1 Hz (500 ms on, 500 ms off) and
 * the label shows the elapsed recording time; while idle the circle is hollow
 * and the label reads "Not recorded". The circle and label form one touch
 * target and one accessibility node; the 48 dp touch target is provided by the
 * surrounding wrapper without inflating the visible height.
 */
internal class RecordControlView(context: Context) : LinearLayout(context) {
    enum class Mode { NOT_RECORDING, RECORDING, REPLAYING }

    private val density = resources.displayMetrics.density
    private val indicator = RecordIndicatorView(context)
    private val label = TextView(context)
    private var mode = Mode.NOT_RECORDING
    private var blinkOn = true

    private val blink = object : Runnable {
        override fun run() {
            if (mode != Mode.RECORDING) return
            blinkOn = !blinkOn
            indicator.setBlinkOn(blinkOn)
            postDelayed(this, BLINK_INTERVAL_MS)
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        setPadding(dp(4), dp(6), dp(6), dp(6))
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        label.typeface = Typeface.MONOSPACE
        label.setTextColor(UiTheme.color(context, R.color.text_primary))
        label.maxLines = 1
        label.includeFontPadding = false
        label.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        indicator.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(indicator, LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(4) })
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    /**
     * Updates the visible label and spoken state. Only a mode change restarts
     * the blink cycle, so frequent elapsed-time refreshes do not reset it.
     */
    fun update(newMode: Mode, text: String, spokenLabel: String, spokenState: String) {
        val modeChanged = newMode != mode
        mode = newMode
        label.text = text
        indicator.setMode(newMode)
        if (modeChanged) {
            removeCallbacks(blink)
            blinkOn = true
            indicator.setBlinkOn(true)
            if (newMode == Mode.RECORDING) postDelayed(blink, BLINK_INTERVAL_MS)
        }
        setAccessibleLabelAndState(spokenLabel, spokenState)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (mode == Mode.RECORDING) {
            removeCallbacks(blink)
            postDelayed(blink, BLINK_INTERVAL_MS)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private class RecordIndicatorView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val strokeWidth = 3f * density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var mode = Mode.NOT_RECORDING
        private var blinkOn = true

        fun setMode(newMode: Mode) {
            if (newMode == mode) return
            mode = newMode
            invalidate()
        }

        fun setBlinkOn(on: Boolean) {
            if (on == blinkOn) return
            blinkOn = on
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val radius = minOf(width, height) / 2f - strokeWidth
            if (radius <= 0f) return
            val red = UiTheme.color(context, R.color.record_red)
            when (mode) {
                Mode.RECORDING -> {
                    paint.style = Paint.Style.FILL
                    val alpha = if (blinkOn) Color.alpha(red) else 48
                    paint.color = Color.argb(alpha, Color.red(red), Color.green(red), Color.blue(red))
                    canvas.drawCircle(cx, cy, radius, paint)
                }
                Mode.NOT_RECORDING -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = strokeWidth
                    paint.color = red
                    canvas.drawCircle(cx, cy, radius, paint)
                }
                Mode.REPLAYING -> {
                    paint.style = Paint.Style.FILL
                    paint.color = UiTheme.color(context, R.color.accent)
                    val half = radius * 0.7f
                    val corner = 2f * density
                    canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, corner, corner, paint)
                }
            }
        }
    }

    companion object {
        const val BLINK_INTERVAL_MS = 500L
    }
}

/**
 * Pure width arithmetic for the header recording control, kept free of Android
 * view types so the fixed-width budget can be checked on the JVM. Widths are in
 * px; the caller passes the widest label across every state so the control keeps
 * one width whether it shows the idle label, a replay label, or an elapsed time.
 */
internal object RecordControlLayout {
    fun requiredWidthPx(
        minimumWidthPx: Int,
        paddingStartPx: Int,
        indicatorPx: Int,
        indicatorGapPx: Int,
        paddingEndPx: Int,
        slackPx: Int,
        labelWidthsPx: List<Int>,
    ): Int = maxOf(
        minimumWidthPx,
        paddingStartPx + indicatorPx + indicatorGapPx +
            (labelWidthsPx.maxOrNull() ?: 0) + paddingEndPx + slackPx,
    )
}
