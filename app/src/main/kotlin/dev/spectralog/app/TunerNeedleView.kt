package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.spectralog.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Arc gauge and needle for the tuner. Upright means zero cents, flat bends the
 * needle left and sharp bends it right. Geometry and tolerance live in
 * [TunerNeedleMath]; this view only draws and smooths the displayed position.
 */
class TunerNeedleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val accentColor = UiTheme.color(context, R.color.accent)
    private val textPrimaryColor = UiTheme.color(context, R.color.text_primary)
    private val textSecondaryColor = UiTheme.color(context, R.color.text_secondary)
    private val dividerColor = UiTheme.color(context, R.color.divider)
    private val peakColor = UiTheme.color(context, R.color.peak)
    private val farColor = UiTheme.color(context, R.color.max_hold)
    private val bgColor = UiTheme.color(context, R.color.bg)

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tickTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
    }
    private val sideTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private var reading: TunerNeedleMath.Reading = TunerNeedleMath.NEUTRAL
    private var targetLabel: String? = null
    private var targetCents: Float? = null
    private var displayedCents = 0f
    private var animating = false

    private val animator = object : Runnable {
        override fun run() {
            val goal = targetCents ?: 0f
            val delta = goal - displayedCents
            if (abs(delta) < SMOOTH_EPSILON_CENTS) {
                displayedCents = goal
                animating = false
                invalidate()
                return
            }
            displayedCents += delta * SMOOTH_FACTOR
            invalidate()
            if (isAttachedToWindow) postOnAnimation(this) else animating = false
        }
    }

    init {
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.tuner_needle_a11y_label)
        tickTextPaint.textSize = sp(10f)
        sideTextPaint.textSize = sp(11f)
    }

    /**
     * Updates the target reading and the label used by accessibility (note name
     * in chromatic mode, target string name in violin mode).
     */
    fun setReading(reading: TunerNeedleMath.Reading, label: String?) {
        this.reading = reading
        this.targetLabel = label
        targetCents = reading.cents
        if (!isAttachedToWindow) {
            displayedCents = reading.cents ?: 0f
            return
        }
        if (!animating) {
            animating = true
            postOnAnimation(animator)
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val goal = targetCents ?: 0f
        if (!animating && abs(displayedCents - goal) > SMOOTH_EPSILON_CENTS) {
            animating = true
            postOnAnimation(animator)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(animator)
        animating = false
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val label = context.getString(R.string.tuner_needle_a11y_label)
        applyNodeState(info, label, accessibilityState())
    }

    private fun accessibilityState(): String {
        val cents = reading.cents
            ?: return context.getString(R.string.tuner_needle_a11y_no_pitch)
        val signed = String.format(Locale.US, "%+d", cents.roundToInt())
        val target = targetLabel ?: "—"
        return when {
            reading.lowConfidence -> context.getString(
                R.string.tuner_needle_a11y_low_confidence,
                target,
                signed,
            )
            reading.inTune -> context.getString(
                R.string.tuner_needle_a11y_in_tune,
                target,
                signed,
            )
            reading.direction == TunerNeedleMath.Direction.FLAT -> context.getString(
                R.string.tuner_needle_a11y_flat,
                target,
                signed,
            )
            else -> context.getString(
                R.string.tuner_needle_a11y_sharp,
                target,
                signed,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val pivotY = h * 0.86f
        val radius = min(w * 0.34f, h * 0.60f)
        if (radius <= 0f) return

        val arcStroke = (radius * 0.075f).coerceAtLeast(dp(5f))
        val sweepStart = -90f - TunerNeedleMath.MAX_ANGLE_DEGREES
        val sweepTotal = TunerNeedleMath.MAX_ANGLE_DEGREES * 2f
        val hasPitch = reading.hasPitch

        // Soft halo behind the arc while the pitch is inside the tolerance.
        if (reading.inTune) {
            arcPaint.color = withAlpha(accentColor, 0.22f)
            arcPaint.strokeWidth = arcStroke * 2.4f
            canvas.drawArc(
                cx - radius,
                pivotY - radius,
                cx + radius,
                pivotY + radius,
                sweepStart,
                sweepTotal,
                false,
                arcPaint,
            )
        }

        // Gauge background arc.
        arcPaint.color = withAlpha(dividerColor, 0.9f)
        arcPaint.strokeWidth = arcStroke
        canvas.drawArc(
            cx - radius,
            pivotY - radius,
            cx + radius,
            pivotY + radius,
            sweepStart,
            sweepTotal,
            false,
            arcPaint,
        )

        // Deviation arc from the centre (upright) to the current needle angle.
        val needleAngle = TunerNeedleMath.angleDegrees(displayedCents)
        if (hasPitch && abs(needleAngle) > 0.25f) {
            arcPaint.color = withAlpha(deviationColor(), if (reading.lowConfidence) 0.55f else 0.85f)
            arcPaint.strokeWidth = arcStroke
            val start = if (needleAngle >= 0f) -90f else -90f + needleAngle
            canvas.drawArc(
                cx - radius,
                pivotY - radius,
                cx + radius,
                pivotY + radius,
                start,
                abs(needleAngle),
                false,
                arcPaint,
            )
        }

        // In-tune tolerance zone around upright.
        val zoneAngle = TunerNeedleMath.angleDegrees(TunerNeedleMath.IN_TUNE_CENTS)
        arcPaint.color = if (reading.inTune) {
            accentColor
        } else {
            withAlpha(accentColor, if (hasPitch) 0.55f else 0.3f)
        }
        arcPaint.strokeWidth = arcStroke
        canvas.drawArc(
            cx - radius,
            pivotY - radius,
            cx + radius,
            pivotY + radius,
            -90f - zoneAngle,
            zoneAngle * 2f,
            false,
            arcPaint,
        )

        drawTicks(canvas, cx, pivotY, radius, arcStroke)
        drawSideLabels(canvas, cx, pivotY, radius, h, hasPitch)
        drawNeedle(canvas, cx, pivotY, radius, hasPitch)
    }

    private fun drawTicks(canvas: Canvas, cx: Float, pivotY: Float, radius: Float, arcStroke: Float) {
        val inner = radius + arcStroke * 0.9f
        for (tick in TunerNeedleMath.ticks()) {
            val major = tick % TunerNeedleMath.MAJOR_TICK_STEP_CENTS == 0
            val outer = inner + if (major) radius * 0.09f else radius * 0.05f
            val theta = Math.toRadians(TunerNeedleMath.angleDegrees(tick.toFloat()).toDouble())
            val sinT = sin(theta).toFloat()
            val cosT = cos(theta).toFloat()
            tickPaint.strokeWidth = dp(if (major) 1.4f else 1f)
            tickPaint.color = if (tick == 0) {
                accentColor
            } else {
                withAlpha(textSecondaryColor, if (major) 0.85f else 0.45f)
            }
            canvas.drawLine(
                cx + sinT * inner,
                pivotY - cosT * inner,
                cx + sinT * outer,
                pivotY - cosT * outer,
                tickPaint,
            )
            if (major) {
                tickTextPaint.color = if (tick == 0) textPrimaryColor else textSecondaryColor
                val labelRadius = radius + arcStroke * 2.2f + sp(8f)
                val text = if (tick == 0) "0" else String.format(Locale.US, "%+d", tick)
                drawCenteredText(
                    canvas,
                    text,
                    cx + sinT * labelRadius,
                    pivotY - cosT * labelRadius,
                    tickTextPaint,
                )
            }
        }
    }

    private fun drawSideLabels(
        canvas: Canvas,
        cx: Float,
        pivotY: Float,
        radius: Float,
        height: Float,
        hasPitch: Boolean,
    ) {
        val y = height - sp(7f)
        val highlight = hasPitch && !reading.inTune
        sideTextPaint.color = if (
            highlight && reading.direction == TunerNeedleMath.Direction.FLAT
        ) {
            deviationColor()
        } else {
            textSecondaryColor
        }
        drawCenteredText(
            canvas,
            context.getString(R.string.tuner_gauge_flat),
            cx - radius * 0.78f,
            y,
            sideTextPaint,
        )
        sideTextPaint.color = if (
            highlight && reading.direction == TunerNeedleMath.Direction.SHARP
        ) {
            deviationColor()
        } else {
            textSecondaryColor
        }
        drawCenteredText(
            canvas,
            context.getString(R.string.tuner_gauge_sharp),
            cx + radius * 0.78f,
            y,
            sideTextPaint,
        )
    }

    private fun drawNeedle(
        canvas: Canvas,
        cx: Float,
        pivotY: Float,
        radius: Float,
        hasPitch: Boolean,
    ) {
        needlePaint.color = when {
            !hasPitch -> withAlpha(textSecondaryColor, 0.55f)
            reading.inTune -> accentColor
            reading.lowConfidence -> withAlpha(peakColor, 0.75f)
            else -> deviationColor()
        }
        val halfBase = (radius * 0.055f).coerceAtLeast(dp(2.5f))
        val needle = Path().apply {
            moveTo(cx, pivotY)
            lineTo(cx - halfBase, pivotY - radius * 0.58f)
            lineTo(cx, pivotY - radius * 0.98f)
            lineTo(cx + halfBase, pivotY - radius * 0.58f)
            close()
        }
        canvas.save()
        canvas.rotate(TunerNeedleMath.angleDegrees(displayedCents), cx, pivotY)
        canvas.drawPath(needle, needlePaint)
        canvas.restore()

        val hubRadius = (radius * 0.07f).coerceAtLeast(dp(4f))
        canvas.drawCircle(cx, pivotY, hubRadius, needlePaint)
        dotPaint.color = bgColor
        canvas.drawCircle(cx, pivotY, hubRadius * 0.34f, dotPaint)
    }

    private fun deviationColor(): Int = when {
        reading.inTune -> accentColor
        reading.lowConfidence -> peakColor
        abs(reading.cents ?: 0f) <= 20f -> peakColor
        else -> farColor
    }

    private fun drawCenteredText(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        val metrics = paint.fontMetrics
        val baseline = y - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(text, x, baseline, paint)
    }

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private fun dp(value: Float): Float = value * density

    private fun withAlpha(color: Int, alpha: Float): Int = Color.argb(
        (Color.alpha(color) * alpha.coerceIn(0f, 1f)).roundToInt(),
        Color.red(color),
        Color.green(color),
        Color.blue(color),
    )

    private companion object {
        const val SMOOTH_FACTOR = 0.25f
        const val SMOOTH_EPSILON_CENTS = 0.05f
    }
}
