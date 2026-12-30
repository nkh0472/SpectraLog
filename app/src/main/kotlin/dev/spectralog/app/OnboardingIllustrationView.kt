package dev.spectralog.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.spectralog.R
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Lightweight, theme-aware illustrations for the first-run tour.
 *
 * Each sketch is drawn with the shared `colors.xml` palette (panel, grid,
 * trace, accent, record red), so the same code follows light and dark themes
 * without bitmap assets. The wording lives in the localized content
 * description set by the tour, which TalkBack reads; the canvas text is
 * limited to finger digits and "2×", which are locale-neutral and sized in
 * dp so they stay inside their markers at any font scale.
 */
internal class OnboardingIllustrationView(
    context: Context,
    private val kind: Kind,
) : View(context) {
    enum class Kind { SPECTRUM, WATERFALL, DEVICE_CHECK, CALIBRATION, MODES, TOOLS }

    private val density = resources.displayMetrics.density
    private val panelColor = UiTheme.color(context, R.color.panel)
    private val buttonBgColor = UiTheme.color(context, R.color.button_bg)
    private val buttonStrokeColor = UiTheme.color(context, R.color.button_stroke)
    private val accentColor = UiTheme.color(context, R.color.accent)
    private val traceColor = UiTheme.color(context, R.color.trace)
    private val secondaryColor = UiTheme.color(context, R.color.text_secondary)
    private val redColor = UiTheme.color(context, R.color.record_red)
    private val dividerColor = UiTheme.color(context, R.color.divider)

    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = panelColor
    }
    private val waterfallBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = UiTheme.color(context, R.color.waterfall_bg)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = buttonStrokeColor
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = UiTheme.color(context, R.color.grid)
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = traceColor
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = accentColor
    }
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = secondaryColor
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = dividerColor
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = panelColor
    }
    private val touchFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }
    private val touchLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = panelColor
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        // Diagram digits are part of the graphic and stay dp-sized so they fit
        // the markers at 200% font scale; the content description carries the words.
        textSize = 11f * density
    }
    private val hintLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 10f * density
    }
    private val redFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = redColor
    }
    private val redRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = redColor
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = accentColor
    }
    private val path = Path()
    private val rect = RectF()
    private val rectB = RectF()
    private val dashEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = resolveSize((280f * density).toInt(), widthMeasureSpec)
        val measuredHeight = resolveSize((120f * density).toInt(), heightMeasureSpec)
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        // Announce the sketch as an image; the localized description is set by the caller.
        info.className = "android.widget.ImageView"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        when (kind) {
            Kind.SPECTRUM -> drawSpectrum(canvas)
            Kind.WATERFALL -> drawWaterfall(canvas)
            Kind.DEVICE_CHECK -> drawDeviceCheck(canvas)
            Kind.CALIBRATION -> drawCalibration(canvas)
            Kind.MODES -> drawModes(canvas)
            Kind.TOOLS -> drawTools(canvas)
        }
    }

    // ---- built-in tool kinds ----------------------------------------------

    private fun drawTools(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = dp(8f)
        val margin = dp(4f)
        val cols = 3
        val rows = 2
        val cardWidth = (w - margin * 2f - gap * (cols - 1)) / cols
        val cardHeight = (h - margin * 2f - gap * (rows - 1)) / rows
        val tools = 5
        for (i in 0 until tools) {
            val col = i % cols
            val row = i / cols
            val left = margin + col * (cardWidth + gap)
            val top = margin + row * (cardHeight + gap)
            rect.set(left, top, left + cardWidth, top + cardHeight)
            drawModeCardFrame(canvas, rect)
            val cx = rect.centerX()
            val cy = rect.centerY()
            val icon = dp(9f)
            when (i) {
                0 -> drawTunerIcon(canvas, cx, cy, icon)
                1 -> drawWaveIcon(canvas, cx, cy, icon)
                2 -> drawWaveIcon(canvas, cx, cy, icon, accentPaint)
                3 -> drawLoudnessIcon(canvas, cx, cy, icon)
                else -> drawBookIcon(canvas, cx, cy, icon)
            }
        }
    }

    private fun drawModeCardFrame(canvas: Canvas, card: RectF) {
        fillPaint.color = panelColor
        canvas.drawRoundRect(card, dp(7f), dp(7f), fillPaint)
        val saved = borderPaint.strokeWidth
        borderPaint.strokeWidth = 1.2f * density
        canvas.drawRoundRect(card, dp(7f), dp(7f), borderPaint)
        borderPaint.strokeWidth = saved
    }

    private fun drawTunerIcon(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, 200f, 140f, false, accentPaint)
        val angle = Math.toRadians(-70.0)
        canvas.drawLine(
            cx,
            cy + r * 0.4f,
            cx + (r * 0.8f * cos(angle)).toFloat(),
            cy + r * 0.4f + (r * 0.8f * sin(angle)).toFloat(),
            accentPaint,
        )
    }

    private fun drawWaveIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        paint: Paint = tracePaint,
    ) {
        path.reset()
        val steps = 24
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val x = cx - r + 2f * r * t
            val y = cy - r * 0.6f * sin(t * 2f * PI.toFloat() * 1.5f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, paint)
    }

    private fun drawLoudnessIcon(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val width = r * 0.28f
        val heights = floatArrayOf(0.45f, 0.95f, 0.7f, 0.3f)
        for (i in heights.indices) {
            val left = cx - r * 0.75f + i * (width + r * 0.16f)
            rectB.set(left, cy + r * 0.6f - r * 1.2f * heights[i], left + width, cy + r * 0.6f)
            fillPaint.color = if (i == 1) accentColor else secondaryColor
            canvas.drawRoundRect(rectB, dp(1.5f), dp(1.5f), fillPaint)
        }
    }

    private fun drawBookIcon(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        rectB.set(cx - r, cy - r * 0.7f, cx - r * 0.05f, cy + r * 0.7f)
        canvas.drawRoundRect(rectB, dp(2f), dp(2f), borderPaint)
        rectB.set(cx + r * 0.05f, cy - r * 0.7f, cx + r, cy + r * 0.7f)
        canvas.drawRoundRect(rectB, dp(2f), dp(2f), borderPaint)
        val y = cy - r * 0.25f
        canvas.drawLine(cx - r * 0.8f, y, cx - r * 0.25f, y, accentPaint)
        canvas.drawLine(cx + r * 0.25f, y, cx + r * 0.8f, y, accentPaint)
    }

    // ---- spectrum gestures -------------------------------------------------

    private fun drawSpectrum(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(dp(1f), dp(1f), w - dp(1f), h - dp(1f))
        drawPanel(canvas, rect)
        rectB.set(rect.left + dp(14f), rect.top + dp(12f), rect.right - dp(14f), rect.bottom - dp(12f))
        drawGrid(canvas, rectB, cols = 6, rows = 3)
        drawSpectrumTrace(canvas, rectB, tracePaint)

        // One finger drags to inspect: the touch marker and a horizontal arrow.
        val oneX = rectB.left + rectB.width() * 0.30f
        val oneY = rectB.top + rectB.height() * 0.64f
        drawTouch(canvas, oneX, oneY, "1")
        val arrowY = (oneY + dp(24f)).coerceAtMost(rectB.bottom - dp(2f))
        drawDoubleArrow(canvas, oneX - dp(24f), arrowY, oneX + dp(24f), arrowY, accentPaint)

        // Two fingers pinch or pan: two markers with arrows spreading apart.
        val twoX = rectB.left + rectB.width() * 0.70f
        val twoY = rectB.top + rectB.height() * 0.40f
        drawTouch(canvas, twoX - dp(12f), twoY + dp(12f), "2")
        drawTouch(canvas, twoX + dp(12f), twoY - dp(12f), "2")
        drawArrow(canvas, twoX + dp(8f), twoY - dp(8f), twoX + dp(30f), twoY - dp(30f), accentPaint)
        drawArrow(canvas, twoX - dp(8f), twoY + dp(8f), twoX - dp(30f), twoY + dp(30f), accentPaint)

        // Double-tap: a tap ripple marked "2×".
        val tapX = rectB.left + rectB.width() * 0.76f
        val tapY = rectB.top + rectB.height() * 0.80f
        canvas.drawCircle(tapX, tapY, dp(10f), accentPaint)
        canvas.drawCircle(tapX, tapY, dp(4f), touchFillPaint)
        val hintX = (tapX + dp(17f)).coerceAtMost(rectB.right - dp(10f))
        canvas.drawText("2×", hintX, tapY + dp(4f), hintLabelPaint)
    }

    // ---- waterfall, divider and recording ----------------------------------

    private fun drawWaterfall(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(dp(1f), dp(1f), w - dp(1f), h - dp(1f))
        val radius = dp(10f)
        val inner = RectF(rect.left + dp(14f), rect.top + dp(12f), rect.right - dp(14f), rect.bottom - dp(12f))

        // Waterfall heat, clipped to the rounded panel.
        canvas.save()
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.clipPath(path)
        canvas.drawRect(rect, waterfallBgPaint)
        val stripWidth = 4f * density
        var x = inner.left
        while (x < inner.right) {
            val t = ((x - inner.left) / inner.width()).coerceIn(0f, 1f)
            stripPaint.color = withAlpha(traceColor, (spectrumLevel(t) * 210f).toInt())
            canvas.drawRect(x, inner.top, x + stripWidth, inner.bottom, stripPaint)
            x += stripWidth
        }
        // The newest spectrum sits at the top of the waterfall.
        canvas.drawRect(inner.left, inner.top, inner.right, inner.top + dp(20f), waterfallBgPaint)
        val topBand = RectF(inner.left, inner.top, inner.right, inner.top + dp(18f))
        drawSpectrumTrace(canvas, topBand, tracePaint)
        canvas.restore()

        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        // Vertical two-finger pinch changes the visible time span.
        val pinchX = inner.left + inner.width() * 0.24f
        val upperY = inner.top + inner.height() * 0.30f
        val lowerY = inner.top + inner.height() * 0.58f
        drawTouch(canvas, pinchX, upperY, "2")
        drawTouch(canvas, pinchX, lowerY, "2")
        drawArrow(canvas, pinchX, upperY - dp(13f), pinchX, upperY - dp(23f), accentPaint)
        drawArrow(canvas, pinchX, lowerY + dp(13f), pinchX, lowerY + dp(23f), accentPaint)

        // Draggable pane divider with a grip handle.
        val dividerY = inner.top + inner.height() * 0.70f
        canvas.drawLine(inner.left, dividerY, inner.right, dividerY, dividerPaint)
        val handleX = inner.left + inner.width() * 0.58f
        rectB.set(handleX - dp(17f), dividerY - dp(6f), handleX + dp(17f), dividerY + dp(6f))
        fillPaint.color = buttonBgColor
        canvas.drawRoundRect(rectB, dp(6f), dp(6f), fillPaint)
        val frameStroke = accentPaint.strokeWidth
        accentPaint.strokeWidth = 1.5f * density
        canvas.drawRoundRect(rectB, dp(6f), dp(6f), accentPaint)
        accentPaint.strokeWidth = frameStroke
        for (offset in intArrayOf(-3, 0, 3)) {
            val y = dividerY + dp(offset.toFloat())
            canvas.drawLine(handleX - dp(8f), y, handleX + dp(8f), y, accentPaint)
        }
        // Up/down arrow beside the handle shows the divider drag direction.
        drawDoubleArrow(canvas, handleX + dp(27f), dividerY - dp(9f), handleX + dp(27f), dividerY + dp(9f), accentPaint)

        // Red recording control in the top-right corner.
        val dotX = rect.right - dp(20f)
        val dotY = rect.top + dp(20f)
        canvas.drawCircle(dotX, dotY, dp(10f), redRingPaint)
        canvas.drawCircle(dotX, dotY, dp(6f), redFillPaint)
    }

    // ---- device check ------------------------------------------------------

    private fun drawDeviceCheck(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // Phone outline on the left.
        val phoneWidth = dp(42f)
        val phoneHeight = (h - dp(18f)).coerceAtMost(dp(88f))
        val phoneLeft = dp(8f)
        val phoneTop = (h - phoneHeight) / 2f
        rect.set(phoneLeft, phoneTop, phoneLeft + phoneWidth, phoneTop + phoneHeight)
        fillPaint.color = buttonBgColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), fillPaint)
        canvas.drawRoundRect(rect, dp(8f), dp(8f), borderPaint)
        rectB.set(rect.left + dp(5f), rect.top + dp(9f), rect.right - dp(5f), rect.bottom - dp(11f))
        canvas.drawRoundRect(rectB, dp(3f), dp(3f), panelPaint)
        canvas.drawRoundRect(rectB, dp(3f), dp(3f), gridPaint)
        canvas.drawLine(
            rect.centerX() - dp(6f), rect.top + dp(5f),
            rect.centerX() + dp(6f), rect.top + dp(5f),
            secondaryPaint,
        )
        canvas.drawLine(
            rect.centerX() - dp(6f), rect.bottom - dp(5f),
            rect.centerX() + dp(6f), rect.bottom - dp(5f),
            secondaryPaint,
        )

        // Checklist on the right: three checked rows of different lengths.
        val listLeft = phoneLeft + phoneWidth + dp(18f)
        val listRight = w - dp(12f)
        val rows = floatArrayOf(0.28f, 0.52f, 0.76f)
        val barFactors = floatArrayOf(0.92f, 0.68f, 0.80f)
        val box = dp(16f)
        for (i in rows.indices) {
            val cy = h * rows[i]
            rectB.set(listLeft, cy - box / 2f, listLeft + box, cy + box / 2f)
            val frame = accentPaint.strokeWidth
            accentPaint.strokeWidth = 1.5f * density
            canvas.drawRoundRect(rectB, dp(3f), dp(3f), accentPaint)
            accentPaint.strokeWidth = frame
            path.reset()
            path.moveTo(listLeft + dp(4f), cy)
            path.lineTo(listLeft + dp(7f), cy + dp(3f))
            path.lineTo(listLeft + dp(12f), cy - dp(4f))
            canvas.drawPath(path, checkPaint)
            val barLeft = listLeft + box + dp(10f)
            val barRight = barLeft + (listRight - barLeft) * barFactors[i]
            rectB.set(barLeft, cy - dp(2.5f), barRight, cy + dp(2.5f))
            fillPaint.color = buttonStrokeColor
            canvas.drawRoundRect(rectB, dp(2.5f), dp(2.5f), fillPaint)
        }
    }

    // ---- calibration -------------------------------------------------------

    private fun drawCalibration(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(dp(1f), dp(1f), w - dp(1f), h - dp(1f))
        drawPanel(canvas, rect)
        rectB.set(rect.left + dp(14f), rect.top + dp(14f), rect.right - dp(14f), rect.bottom - dp(14f))
        drawGrid(canvas, rectB, cols = 5, rows = 3)

        val midY = rectB.centerY()
        val amplitude = rectB.height() * 0.26f
        val steps = 36
        // Raw response: wobbling dashed curve.
        path.reset()
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val x = rectB.left + rectB.width() * t
            val wobble = 0.55f * sin(t * 5f * PI.toFloat()) + 0.25f * sin(t * 11f * PI.toFloat() + 1f)
            val y = midY + amplitude * wobble
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        secondaryPaint.pathEffect = dashEffect
        canvas.drawPath(path, secondaryPaint)
        secondaryPaint.pathEffect = null
        // Corrected response: flatter solid curve.
        path.reset()
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val x = rectB.left + rectB.width() * t
            val y = midY - amplitude * 0.35f + amplitude * 0.14f * sin(t * 3f * PI.toFloat())
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, accentPaint)

        // Microphone badge.
        val micX = rectB.left + dp(18f)
        val micY = rectB.top + dp(18f)
        canvas.drawCircle(micX, micY, dp(15f), panelPaint)
        val badge = accentPaint.strokeWidth
        accentPaint.strokeWidth = 1.5f * density
        canvas.drawCircle(micX, micY, dp(15f), accentPaint)
        accentPaint.strokeWidth = badge
        fillPaint.color = accentColor
        rectB.set(micX - dp(2.5f), micY - dp(8f), micX + dp(2.5f), micY + dp(3f))
        canvas.drawRoundRect(rectB, dp(2.5f), dp(2.5f), fillPaint)
        canvas.drawArc(
            RectF(micX - dp(6.5f), micY - dp(2f), micX + dp(6.5f), micY + dp(8f)),
            0f,
            180f,
            false,
            accentPaint,
        )
        canvas.drawLine(micX, micY + dp(8f), micX, micY + dp(11f), accentPaint)
        canvas.drawLine(micX - dp(4f), micY + dp(11f), micX + dp(4f), micY + dp(11f), accentPaint)
    }

    // ---- Simple / Professional modes --------------------------------------

    private fun drawModes(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = dp(14f)
        val cardWidth = (w - gap) / 2f
        val top = dp(8f)
        val bottom = h - dp(8f)
        rect.set(0f, top, cardWidth, bottom)
        drawModeCard(canvas, rect, rows = 3, highlight = true)
        rect.set(cardWidth + gap, top, w, bottom)
        drawModeCard(canvas, rect, rows = 7, highlight = false)
    }

    private fun drawModeCard(canvas: Canvas, card: RectF, rows: Int, highlight: Boolean) {
        fillPaint.color = panelColor
        canvas.drawRoundRect(card, dp(8f), dp(8f), fillPaint)
        val frame = if (highlight) accentPaint else borderPaint
        val savedStroke = frame.strokeWidth
        frame.strokeWidth = if (highlight) 2f * density else 1.5f * density
        canvas.drawRoundRect(card, dp(8f), dp(8f), frame)
        frame.strokeWidth = savedStroke

        val barLeft = card.left + dp(10f)
        val barRight = card.right - dp(10f)
        // Title bar: accent for Simple, secondary for the longer Professional list.
        fillPaint.color = if (highlight) accentColor else secondaryColor
        rectB.set(barLeft, card.top + dp(10f), barLeft + (barRight - barLeft) * 0.5f, card.top + dp(15f))
        canvas.drawRoundRect(rectB, dp(2.5f), dp(2.5f), fillPaint)

        val firstRowY = card.top + dp(27f)
        val lastRowY = card.bottom - dp(10f)
        val step = if (rows > 1) (lastRowY - firstRowY) / (rows - 1) else 0f
        val rowSize = (step * 0.55f).coerceIn(dp(4f), dp(8f))
        for (i in 0 until rows) {
            val cy = firstRowY + step * i
            rectB.set(barLeft, cy - rowSize / 2f, barLeft + rowSize, cy + rowSize / 2f)
            fillPaint.color = buttonStrokeColor
            canvas.drawRoundRect(rectB, dp(1.5f), dp(1.5f), fillPaint)
            val lineLeft = barLeft + rowSize + dp(6f)
            val factor = if (highlight) 0.95f - 0.15f * (i % 2) else 0.95f - 0.25f * (i % 3)
            rectB.set(lineLeft, cy - dp(1.8f), lineLeft + (barRight - lineLeft) * factor, cy + dp(1.8f))
            fillPaint.color = if (highlight) accentColor else secondaryColor
            canvas.drawRoundRect(rectB, dp(1.8f), dp(1.8f), fillPaint)
        }
    }

    // ---- shared helpers ----------------------------------------------------

    private fun dp(value: Float): Float = value * density

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun drawPanel(canvas: Canvas, bounds: RectF) {
        val radius = dp(10f)
        canvas.drawRoundRect(bounds, radius, radius, panelPaint)
        canvas.drawRoundRect(bounds, radius, radius, borderPaint)
    }

    private fun drawGrid(canvas: Canvas, area: RectF, cols: Int, rows: Int) {
        for (i in 1 until cols) {
            val x = area.left + area.width() * i / cols
            canvas.drawLine(x, area.top, x, area.bottom, gridPaint)
        }
        for (j in 1 until rows) {
            val y = area.top + area.height() * j / rows
            canvas.drawLine(area.left, y, area.right, y, gridPaint)
        }
    }

    private fun drawSpectrumTrace(canvas: Canvas, area: RectF, paint: Paint) {
        path.reset()
        val steps = 48
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val x = area.left + area.width() * t
            val y = area.bottom - area.height() * (0.08f + 0.88f * spectrumLevel(t))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, paint)
    }

    private fun spectrumLevel(t: Float): Float {
        val base = 0.10f + 0.03f * sin(t * 11f)
        val peak1 = 0.80f * gauss(t, 0.30f, 0.06f)
        val peak2 = 0.42f * gauss(t, 0.66f, 0.08f)
        val peak3 = 0.18f * gauss(t, 0.84f, 0.05f)
        return (base + peak1 + peak2 + peak3).coerceIn(0f, 1f)
    }

    private fun gauss(t: Float, center: Float, width: Float): Float {
        val d = (t - center) / width
        return exp(-(d * d).toDouble()).toFloat()
    }

    private fun drawTouch(canvas: Canvas, x: Float, y: Float, label: String) {
        canvas.drawCircle(x, y, dp(11.5f), ringPaint)
        canvas.drawCircle(x, y, dp(10f), touchFillPaint)
        canvas.drawText(label, x, y + dp(4f), touchLabelPaint)
    }

    private fun drawDoubleArrow(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        paint: Paint,
    ) {
        canvas.drawLine(x1, y1, x2, y2, paint)
        drawArrowHead(canvas, x2, y2, x1, y1, paint)
        drawArrowHead(canvas, x1, y1, x2, y2, paint)
    }

    private fun drawArrow(
        canvas: Canvas,
        tailX: Float,
        tailY: Float,
        tipX: Float,
        tipY: Float,
        paint: Paint,
    ) {
        canvas.drawLine(tailX, tailY, tipX, tipY, paint)
        drawArrowHead(canvas, tipX, tipY, tailX, tailY, paint)
    }

    /** Two wings of an arrow head at the tip, pointing away from the tail. */
    private fun drawArrowHead(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        tailX: Float,
        tailY: Float,
        paint: Paint,
    ) {
        val length = dp(7f)
        val angle = atan2((tipY - tailY).toDouble(), (tipX - tailX).toDouble())
        val wing = Math.toRadians(28.0)
        val ax = tipX - (length * cos(angle - wing)).toFloat()
        val ay = tipY - (length * sin(angle - wing)).toFloat()
        val bx = tipX - (length * cos(angle + wing)).toFloat()
        val by = tipY - (length * sin(angle + wing)).toFloat()
        canvas.drawLine(tipX, tipY, ax, ay, paint)
        canvas.drawLine(tipX, tipY, bx, by, paint)
    }
}
