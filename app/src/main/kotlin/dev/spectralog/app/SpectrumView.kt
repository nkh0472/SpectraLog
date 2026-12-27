package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SpectrumFrame
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

/**
 * Real-time spectrum plot. One finger inspects a frequency, two fingers zoom and
 * pan the frequency axis horizontally and the dB axis vertically. Double tap
 * resets both axes and clears max-hold.
 */
class SpectrumView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    var map: DisplayMap = DisplayMap()
    var maxHzLimit: Float = 24000f
    var maxHoldEnabled = true
    var maxHoldDecay = false
    var maxHoldDecayDbPerSec = 6f
    var showPeaks = true
    var maxPeaks = 6
    var showHarmonics = false
    /** Snap the inspected frequency to a recent peak when the finger is close. */
    var snapToPeak = false
    /** Temporarily hide peak/harmonic helpers (used while touching the waterfall). */
    var suppressMarkers = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    /** Display-only smoothing of the instantaneous trace; measurements stay raw. */
    var smoothCurve = false
    var onMapChanged: ((DisplayMap) -> Unit)? = null
    var onViewReset: (() -> Unit)? = null
    var onInspect: ((Float, Float) -> Unit)? = null
    /** Long-press on the spectrum copies the current reading. */
    var onLongPress: (() -> Unit)? = null
    /** Accessibility / Settings entry for the spectrum baseline dialog. */
    var onBaselineAction: (() -> Unit)? = null
    var onRangeSelectionChanged: ((Boolean) -> Unit)? = null
    /** Called from [onDraw] with the sequence of the spectrum being drawn; null except during a live check. */
    var onFrameDrawn: ((Long) -> Unit)? = null
    /** Spoken baseline state for the current frame; null when no baseline is set. */
    var baselineStatus: String? = null

    /** Currently inspected frequency, clamped to the visible map. */
    val inspectedFrequency: Float get() = inspectFrequency

    /** Latest dB reading at [inspectedFrequency], or NaN before any frame. */
    val inspectedDb: Float get() = inspectDb

    private var frame: SpectrumFrame? = null
    private var frameSequence = 0L
    private var differenceFrame: SpectrumFrame? = null
    private var maxHold = FloatArray(0)
    private var traceDb = FloatArray(0)
    private var smoothDb = FloatArray(0)
    private var holdMap: DisplayMap? = null
    private var lastHoldFrameMs = 0L
    private var pixelStep = 2
    private var inspectFrequency = 1000f
    private var inspectDb = Float.NaN
    private var rangeSelectMode = false
    private var selectionStartHz = Float.NaN
    private var selectionEndHz = Float.NaN
    private var selectionStartX = Float.NaN
    private var selectionEndX = Float.NaN
    private val recentPeaksHz = ArrayList<Float>()
    private var multiTouch = false
    private var downX = 0f
    private var downY = 0f
    private val longPressSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var lastMidX = 0f
    private var lastMidY = 0f
    private var lastDx = 0f
    private var lastDy = 0f
    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val axisLock = GestureAxisLock(lockThresholdPx = 8f * density, forcedLockPx = 24f * density)
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
        alpha = 50
        style = Paint.Style.FILL
    }
    private val selectionEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }

    private val bgPaint = Paint().apply { color = context.getColor(R.color.bg) }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.grid)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.label)
        textSize = 10f * scaledDensity
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.trace)
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val differencePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.baseline)
        strokeWidth = 1.8f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val holdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.max_hold)
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.peak)
        textSize = 10f * scaledDensity
    }
    private val peakDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.peak)
        style = Paint.Style.FILL
    }
    private val inspectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.inspect)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val inspectDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.inspect)
        style = Paint.Style.FILL
    }
    private val harmonicLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.harmonic)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }
    private val harmonicTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.harmonic)
        textSize = 10f * scaledDensity
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isSubpixelText = true
    }
    private val path = Path()
    private val holdPath = Path()
    private val gridFrequencies = intArrayOf(
        20, 30, 50, 70, 100, 200, 300, 500, 700, 1000, 2000, 3000, 5000, 7000, 10000, 20000, 24000,
    )
    private val textRect = RectF()

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                resetView()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val callback = onLongPress ?: return
                // The copy action must only fire when the finger stays almost
                // still, so a slow drag or a settling pan never copies a reading.
                if (multiTouch) return
                if (abs(e.x - downX) > longPressSlop || abs(e.y - downY) > longPressSlop) return
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                callback()
            }
        },
    )

    init {
        isFocusable = true
        isClickable = true
        contentDescription = context.getString(R.string.spectrum_label)
    }

    fun setFrame(newFrame: SpectrumFrame, sequence: Long = 0L) {
        decayMaxHold(newFrame)
        frame = newFrame
        frameSequence = sequence
        inspectFrequency = inspectFrequency.coerceIn(map.minHz, map.maxHz)
        inspectDb = newFrame.dbAtFrequency(inspectFrequency)
        if (snapToPeak) rememberPeaks(newFrame)
        invalidate()
    }

    /** Optional current-minus-baseline frame, drawn as a second trace. */
    fun setDifferenceFrame(diff: SpectrumFrame?) {
        differenceFrame = diff
        invalidate()
    }

    fun clearMaxHold() {
        holdMap = null
        lastHoldFrameMs = 0L
        invalidate()
    }

    fun resetView() {
        holdMap = null
        lastHoldFrameMs = 0L
        rangeSelectMode = false
        clearSelectionState()
        recentPeaksHz.clear()
        map = DisplayMap(
            logScale = map.logScale,
            minHz = 20f,
            maxHz = maxHzLimit,
            topDb = 0f,
            bottomDb = -120f,
        )
        inspectFrequency = inspectFrequency.coerceIn(map.minHz, map.maxHz)
        onMapChanged?.invoke(map)
        onRangeSelectionChanged?.invoke(false)
        onViewReset?.invoke()
        invalidate()
        announceAction(context.getString(R.string.a11y_view_reset, formatHz(map.minHz), formatHz(map.maxHz)))
    }

    fun updateMap(newMap: DisplayMap) {
        map = newMap
        invalidate()
    }

    fun selectFrequency(freqHz: Float) {
        var target = freqHz.coerceIn(map.minHz, map.maxHz)
        if (snapToPeak && width > 0) {
            val x = map.frequencyToX(target).coerceIn(0f, 1f) * width
            target = snapFrequency(target, x)
        }
        inspectFrequency = target
        inspectDb = frame?.dbAtFrequency(inspectFrequency) ?: Float.NaN
        onInspect?.invoke(inspectFrequency, inspectDb)
        invalidate()
    }

    val hasSelection: Boolean
        get() = selectionMinHz().isFinite() && selectionMaxHz().isFinite() &&
            selectionMaxHz() > selectionMinHz()

    val isRangeSelectMode: Boolean get() = rangeSelectMode

    /** Selected frequency range in Hz, or null when nothing is selected. */
    val selectedRangeHz: ClosedFloatingPointRange<Float>?
        get() = if (hasSelection) selectionMinHz()..selectionMaxHz() else null

    fun setRangeSelectMode(enabled: Boolean) {
        val changed = rangeSelectMode != enabled
        rangeSelectMode = enabled
        if (!enabled) clearSelectionState()
        onRangeSelectionChanged?.invoke(hasSelection)
        invalidate()
        if (changed) {
            announceAction(
                context.getString(if (enabled) R.string.a11y_range_mode_on else R.string.a11y_range_mode_off),
            )
        }
    }

    fun zoomToSelection(): Boolean {
        if (!hasSelection) return false
        val minHz = selectionMinHz().coerceAtLeast(10f)
        val maxHz = selectionMaxHz().coerceAtMost(maxHzLimit)
        if (maxHz <= minHz || maxHz - minHz < 1f) {
            announceAction(context.getString(R.string.a11y_zoom_too_narrow))
            return false
        }
        holdMap = null
        lastHoldFrameMs = 0L
        map = map.copy(minHz = minHz, maxHz = maxHz)
        rangeSelectMode = false
        clearSelectionState()
        inspectFrequency = inspectFrequency.coerceIn(map.minHz, map.maxHz)
        inspectDb = frame?.dbAtFrequency(inspectFrequency) ?: Float.NaN
        onMapChanged?.invoke(map)
        onRangeSelectionChanged?.invoke(false)
        onInspect?.invoke(inspectFrequency, inspectDb)
        invalidate()
        announceAction(
            context.getString(R.string.a11y_view_range, formatHz(map.minHz), formatHz(map.maxHz)),
        )
        return true
    }

    /** Accessible alternative to dragging a selection: selects around the inspected cursor. */
    fun selectRangeAtInspected() {
        val (low, high) = AccessibilitySteps.defaultSelection(inspectFrequency, map)
        rangeSelectMode = true
        selectionStartHz = low
        selectionEndHz = high
        selectionStartX = if (width > 0) map.frequencyToX(low) * width else Float.NaN
        selectionEndX = if (width > 0) map.frequencyToX(high) * width else Float.NaN
        onRangeSelectionChanged?.invoke(hasSelection)
        invalidate()
        if (hasSelection) {
            announceAction(
                context.getString(R.string.a11y_range_selected, formatHz(low), formatHz(high)),
            )
        }
    }

    private fun selectionMinHz(): Float = minOf(selectionStartHz, selectionEndHz)

    private fun selectionMaxHz(): Float = maxOf(selectionStartHz, selectionEndHz)

    private fun clearSelectionState() {
        selectionStartHz = Float.NaN
        selectionEndHz = Float.NaN
        selectionStartX = Float.NaN
        selectionEndX = Float.NaN
    }

    private fun decayMaxHold(newFrame: SpectrumFrame) {
        if (!maxHoldDecay || maxHold.isEmpty()) return
        val now = newFrame.timestampMs
        if (lastHoldFrameMs == 0L) {
            lastHoldFrameMs = now
            return
        }
        val deltaMs = (now - lastHoldFrameMs).coerceIn(0L, 5000L)
        lastHoldFrameMs = now
        if (deltaMs <= 0L) return
        val decay = maxHoldDecayDbPerSec.coerceIn(0.1f, 120f) * deltaMs / 1000f
        for (i in maxHold.indices) {
            val value = maxHold[i]
            if (value != Float.NEGATIVE_INFINITY) maxHold[i] = value - decay
        }
    }

    private fun rememberPeaks(newFrame: SpectrumFrame) {
        val peaks = PeakDetector.findDisplayPeaks(
            newFrame,
            minHz = map.minHz,
            maxHz = map.maxHz,
            maxPeaks = maxOf(maxPeaks, 6),
        )
        for (peak in peaks) {
            val frequency = peak.frequencyHz
            val index = recentPeaksHz.indexOfFirst { abs(it - frequency) <= it * 0.01f }
            if (index >= 0) recentPeaksHz.removeAt(index)
            recentPeaksHz.add(frequency)
        }
        while (recentPeaksHz.size > 24) recentPeaksHz.removeAt(0)
    }

    private fun snapFrequency(frequencyHz: Float, xPx: Float): Float {
        if (recentPeaksHz.isEmpty()) return frequencyHz
        val toleranceX = (xPx + 10f * density).coerceAtMost(width.toFloat())
        val rightFreq = map.xToFrequency((toleranceX / width).coerceIn(0f, 1f))
        val leftX = (xPx - 10f * density).coerceAtLeast(0f)
        val leftFreq = map.xToFrequency((leftX / width).coerceIn(0f, 1f))
        val toleranceHz = maxOf(abs(rightFreq - frequencyHz), abs(frequencyHz - leftFreq))
        val nearest = recentPeaksHz.minByOrNull { abs(it - frequencyHz) } ?: return frequencyHz
        return if (abs(nearest - frequencyHz) <= toleranceHz) nearest else frequencyHz
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
        drawGrid(canvas, w, h)
        val f = frame ?: run {
            drawInspect(canvas, w, h)
            if (showHarmonics && !suppressMarkers) drawHarmonics(canvas, w, h)
            drawSelection(canvas, w, h)
            return
        }
        val drawnSequence = frameSequence
        val drawnCallback = onFrameDrawn
        if (drawnCallback != null && drawnSequence > 0L) drawnCallback(drawnSequence)
        val previousHoldMap = holdMap
        if (previousHoldMap == null ||
            previousHoldMap.logScale != map.logScale ||
            previousHoldMap.minHz != map.minHz ||
            previousHoldMap.maxHz != map.maxHz
        ) {
            holdMap = map
            lastHoldFrameMs = 0L
            maxHold = FloatArray((w + pixelStep - 1) / pixelStep) { Float.NEGATIVE_INFINITY }
        }
        drawTrace(canvas, w, h, f)
        drawInspect(canvas, w, h)
        if (showPeaks && !suppressMarkers) drawPeaks(canvas, w, h, f)
        if (showHarmonics && !suppressMarkers) drawHarmonics(canvas, w, h)
        drawSelection(canvas, w, h)
    }

    private fun drawSelection(canvas: Canvas, w: Int, h: Int) {
        if (!rangeSelectMode || !selectionStartHz.isFinite() || !selectionEndHz.isFinite()) return
        val x1 = map.frequencyToX(selectionStartHz).coerceIn(0f, 1f) * w
        val x2 = map.frequencyToX(selectionEndHz).coerceIn(0f, 1f) * w
        val left = minOf(x1, x2)
        val right = maxOf(x1, x2)
        canvas.drawRect(left, 0f, right, h.toFloat(), selectionPaint)
        canvas.drawLine(left, 0f, left, h.toFloat(), selectionEdgePaint)
        canvas.drawLine(right, 0f, right, h.toFloat(), selectionEdgePaint)
    }

    private fun drawGrid(canvas: Canvas, w: Int, h: Int) {
        val spanDb = map.topDb - map.bottomDb
        val dbStep = if (spanDb <= 60f) 10f else if (spanDb <= 100f) 20f else 30f
        var db = ceil(map.bottomDb / dbStep) * dbStep
        while (db <= map.topDb) {
            val y = map.dbToY(db) * h
            canvas.drawLine(0f, y, w.toFloat(), y, gridPaint)
            // The frequency-axis labels occupy the top strip; don't draw dB
            // numbers underneath them.
            if (y >= 18f * density) {
                canvas.drawText(formatDb(db), 4f * density, y - 2f * density, labelPaint)
            }
            db += dbStep
        }
        var lastLabelRight = Float.NEGATIVE_INFINITY
        val minLabelGap = 8f * density
        for (freq in gridFrequencies) {
            if (freq < map.minHz || freq > map.maxHz) continue
            val x = map.frequencyToX(freq.toFloat()).coerceIn(0f, 1f) * w
            canvas.drawLine(x, 0f, x, h.toFloat(), gridPaint)
            // Short kHz labels keep the dense top-octave ticks readable on a
            // narrow screen; peak readouts still use the full formatHz text.
            val label = formatAxisHz(freq.toFloat())
            val textWidth = labelPaint.measureText(label)
            val lx = (x + 2f * density).coerceAtMost((w - textWidth - 2f * density).coerceAtLeast(2f * density))
            if (lx >= lastLabelRight + minLabelGap) {
                canvas.drawText(label, lx, 12f * density, labelPaint)
                lastLabelRight = lx + textWidth
            }
        }
    }

    private fun drawTrace(canvas: Canvas, w: Int, h: Int, f: SpectrumFrame) {
        val cols = (w + pixelStep - 1) / pixelStep
        path.rewind()
        holdPath.rewind()
        if (maxHold.size != cols) {
            maxHold = FloatArray(cols) { Float.NEGATIVE_INFINITY }
        }
        if (traceDb.size != cols) {
            traceDb = FloatArray(cols)
            smoothDb = FloatArray(cols)
        }
        for (i in 0 until cols) {
            val db = map.dbForColumn(f, i, cols)
            traceDb[i] = db
            if (maxHold[i] == Float.NEGATIVE_INFINITY || db > maxHold[i]) maxHold[i] = db
            val holdY = map.dbToY(maxHold[i]) * h
            val x = (i * pixelStep).toFloat()
            if (i == 0) holdPath.moveTo(x, holdY) else holdPath.lineTo(x, holdY)
        }
        val shown = if (smoothCurve) {
            // Smooth in power, not dB, so a single strong bin is not dragged
            // down disproportionately; edges use the available neighbours.
            for (i in 0 until cols) {
                var sum = 0.0
                var count = 0
                for (k in -2..2) {
                    val j = i + k
                    if (j in 0 until cols) {
                        sum += 10.0.pow(traceDb[j] / 10.0)
                        count++
                    }
                }
                smoothDb[i] = (10.0 * log10(sum / count.coerceAtLeast(1))).toFloat()
            }
            smoothDb
        } else {
            traceDb
        }
        for (i in 0 until cols) {
            val x = (i * pixelStep).toFloat()
            val y = map.dbToY(shown[i]) * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, tracePaint)
        if (maxHoldEnabled) canvas.drawPath(holdPath, holdPaint)
        val diff = differenceFrame
        if (diff != null) {
            path.rewind()
            for (i in 0 until cols) {
                val x = (i * pixelStep).toFloat()
                val db = map.dbForColumn(diff, i, cols)
                val y = map.dbToY(db) * h
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, differencePaint)
        }
    }

    private fun drawInspect(canvas: Canvas, w: Int, h: Int) {
        if (inspectFrequency < map.minHz || inspectFrequency > map.maxHz) return
        val normX = map.frequencyToX(inspectFrequency).coerceIn(0f, 1f)
        val x = normX * w
        canvas.drawLine(x, 0f, x, h.toFloat(), inspectPaint)
        val db = frame?.dbAtFrequency(inspectFrequency) ?: return
        inspectDb = db
        val y = map.dbToY(db).coerceIn(0f, 1f) * h
        canvas.drawLine(0f, y, w.toFloat(), y, inspectPaint)
        canvas.drawCircle(x, y, 3.5f * density, inspectDotPaint)
    }

    private fun drawPeaks(canvas: Canvas, w: Int, h: Int, f: SpectrumFrame) {
        val peaks = PeakDetector.findDisplayPeaks(
            f,
            minHz = map.minHz,
            maxHz = map.maxHz,
            maxPeaks = maxPeaks.coerceAtLeast(0),
        )
        val placedLabels = ArrayList<RectF>(peaks.size)
        // Match the range-selection overlay in MainActivity so peak readouts
        // never sit underneath its 48 dp touch target.
        val rangeSize = RangeSelectButtonView.SIZE_DP * density
        val rangeMargin = RangeSelectButtonView.MARGIN_DP * density
        val rangeButton = RectF(
            w - rangeMargin - rangeSize,
            rangeMargin,
            w - rangeMargin,
            rangeMargin + rangeSize,
        )
        for (peak in peaks) {
            val frequencyHz = peak.frequencyHz
            if (frequencyHz < map.minHz || frequencyHz > map.maxHz) continue
            val x = map.frequencyToX(frequencyHz).coerceIn(0f, 1f) * w
            val y = map.dbToY(peak.db).coerceIn(0f, 1f) * h
            canvas.drawCircle(x, y, 2.5f * density, peakDotPaint)
            val text = PeakLabel.format(frequencyHz, peak.db)
            val textWidth = peakPaint.measureText(text)
            var tx = (x + 4f * density).coerceIn(
                2f * density,
                (w - textWidth - 2f * density).coerceAtLeast(2f * density),
            )
            // Keep labels near the top below the peak so they don't sit on the
            // frequency-axis labels, and skip labels that would overlap.
            val above = y - 5f * density
            val ty = (if (y < 32f * density) y + 18f * density else above)
                .coerceIn(14f * density, h - 4f * density)
            var bounds = RectF(tx, ty - peakPaint.textSize, tx + textWidth, ty + 2f * density)
            if (RectF.intersects(bounds, rangeButton)) {
                // Move the readout left of the overlay while keeping it on the
                // same baseline; fall back to the overlay's left edge on narrow plots.
                val maxTx = (rangeButton.left - 2f * density - textWidth)
                    .coerceAtLeast(2f * density)
                tx = (x - 4f * density - textWidth)
                    .coerceIn(2f * density, maxTx)
                bounds = RectF(tx, ty - peakPaint.textSize, tx + textWidth, ty + 2f * density)
            }
            if (placedLabels.none { RectF.intersects(it, bounds) }) {
                canvas.drawText(text, tx, ty, peakPaint)
                placedLabels.add(bounds)
            }
        }
    }

    private fun drawHarmonics(canvas: Canvas, w: Int, h: Int) {
        val f0 = inspectFrequency
        if (f0 < map.minHz || f0 <= 0f) return
        val top = minOf(map.maxHz, maxHzLimit)
        val maxOrder = minOf(8, (top / f0).toInt())
        val rowRight = floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
        var row = 0
        for (order in 2..maxOrder) {
            val freq = f0 * order
            if (freq > map.maxHz || freq > maxHzLimit) break
            val x = map.frequencyToX(freq).coerceIn(0f, 1f) * w
            canvas.drawLine(x, 0f, x, h.toFloat(), harmonicLinePaint)
            val label = "×$order"
            val tw = harmonicTextPaint.measureText(label)
            val lx = (x + 2f * density).coerceAtMost((w - tw - 2f * density).coerceAtLeast(2f * density))
            if (lx >= rowRight[row] + 3f * density) {
                val ly = h - (if (row == 0) 4f else 15f) * density
                canvas.drawText(label, lx, ly, harmonicTextPaint)
                rowRight[row] = lx + tw
            }
            row = 1 - row
        }
    }

    private fun formatHz(hz: Float): String =
        if (hz >= 1000f) String.format(java.util.Locale.US, "%.1f kHz", hz / 1000f)
        else "${hz.toInt()} Hz"

    private fun formatAxisHz(hz: Float): String =
        if (hz >= 1000f) String.format(java.util.Locale.US, "%.0fk", hz / 1000f)
        else "${hz.toInt()} Hz"

    private fun formatDb(db: Float): String = String.format(java.util.Locale.US, "%.0f dB", db)

    private fun inspectingText(): String {
        val level = if (inspectDb.isFinite()) formatDb(inspectDb) else context.getString(R.string.a11y_no_reading)
        return context.getString(R.string.a11y_inspecting, formatHz(inspectFrequency), level)
    }

    private fun accessibilityStateDescription(): String {
        val parts = ArrayList<String>(5)
        parts.add(inspectingText())
        parts.add(context.getString(R.string.a11y_view_range, formatHz(map.minHz), formatHz(map.maxHz)))
        parts.add(context.getString(R.string.a11y_db_range, formatDb(map.topDb), formatDb(map.bottomDb)))
        when {
            rangeSelectMode && hasSelection -> parts.add(
                context.getString(
                    R.string.a11y_range_selected,
                    formatHz(selectionMinHz()),
                    formatHz(selectionMaxHz()),
                ),
            )
            rangeSelectMode -> parts.add(context.getString(R.string.a11y_range_selecting))
        }
        baselineStatus?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        return parts.joinToString(" · ")
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        applyNodeState(info, context.getString(R.string.spectrum_label), accessibilityStateDescription())
        info.addAction(accessibilityAction(R.id.a11y_action_frequency_decrease, R.string.a11y_action_frequency_decrease))
        info.addAction(accessibilityAction(R.id.a11y_action_frequency_increase, R.string.a11y_action_frequency_increase))
        info.addAction(accessibilityAction(R.id.a11y_action_zoom_in, R.string.a11y_action_zoom_in))
        info.addAction(accessibilityAction(R.id.a11y_action_zoom_out, R.string.a11y_action_zoom_out))
        info.addAction(accessibilityAction(R.id.a11y_action_reset_view, R.string.a11y_action_reset_view))
        if (onLongPress != null) {
            info.addAction(accessibilityAction(R.id.a11y_action_copy_reading, R.string.action_copy_reading))
        }
        if (onBaselineAction != null) {
            info.addAction(accessibilityAction(R.id.a11y_action_baseline, R.string.action_baseline))
        }
        when (AccessibilitySteps.rangeSelectionAction(rangeSelectMode, hasSelection)) {
            RangeSelectionAction.SELECT -> {
                info.addAction(accessibilityAction(R.id.a11y_action_select_range, R.string.a11y_action_select_range))
            }
            RangeSelectionAction.ZOOM -> {
                info.addAction(accessibilityAction(R.id.a11y_action_select_range, R.string.a11y_action_select_range))
                info.addAction(accessibilityAction(R.id.a11y_action_zoom_selection, R.string.action_zoom_selection))
                info.addAction(accessibilityAction(R.id.a11y_action_cancel_selection, R.string.action_cancel_range_selection))
            }
            RangeSelectionAction.CANCEL -> {
                info.addAction(accessibilityAction(R.id.a11y_action_select_range, R.string.a11y_action_select_range))
                info.addAction(accessibilityAction(R.id.a11y_action_cancel_selection, R.string.action_cancel_range_selection))
            }
        }
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        when (action) {
            R.id.a11y_action_frequency_decrease -> {
                stepInspected(-1)
                return true
            }
            R.id.a11y_action_frequency_increase -> {
                stepInspected(1)
                return true
            }
            R.id.a11y_action_zoom_in -> {
                zoomBy(zoomIn = true)
                return true
            }
            R.id.a11y_action_zoom_out -> {
                zoomBy(zoomIn = false)
                return true
            }
            R.id.a11y_action_reset_view -> {
                resetView()
                return true
            }
            R.id.a11y_action_baseline -> {
                val callback = onBaselineAction
                if (callback == null) return false
                callback()
                return true
            }
            R.id.a11y_action_copy_reading -> {
                val callback = onLongPress
                if (callback == null) return false
                callback()
                return true
            }
            R.id.a11y_action_select_range -> {
                selectRangeAtInspected()
                return true
            }
            R.id.a11y_action_zoom_selection -> return zoomToSelection()
            R.id.a11y_action_cancel_selection -> {
                if (!rangeSelectMode) return false
                setRangeSelectMode(false)
                return true
            }
        }
        return super.performAccessibilityAction(action, args)
    }

    override fun performClick(): Boolean {
        super.performClick()
        resetView()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            stepInspected(-1)
            true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            stepInspected(1)
            true
        }
        KeyEvent.KEYCODE_PAGE_UP -> {
            zoomBy(zoomIn = true)
            true
        }
        KeyEvent.KEYCODE_PAGE_DOWN -> {
            zoomBy(zoomIn = false)
            true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    private fun stepInspected(direction: Int) {
        val next = AccessibilitySteps.stepFrequency(inspectFrequency, map, direction)
        selectFrequency(next)
        announceAction(inspectingText())
    }

    private fun zoomBy(zoomIn: Boolean) {
        val next = AccessibilitySteps.zoomFrequency(map, maxHzLimit, inspectFrequency, zoomIn)
        if (next == map) {
            announceAction(context.getString(R.string.a11y_view_range, formatHz(map.minHz), formatHz(map.maxHz)))
            return
        }
        if (rangeSelectMode) setRangeSelectMode(false)
        holdMap = null
        lastHoldFrameMs = 0L
        map = next
        inspectFrequency = inspectFrequency.coerceIn(map.minHz, map.maxHz)
        inspectDb = frame?.dbAtFrequency(inspectFrequency) ?: Float.NaN
        onMapChanged?.invoke(map)
        onInspect?.invoke(inspectFrequency, inspectDb)
        invalidate()
        announceAction(context.getString(R.string.a11y_view_range, formatHz(map.minHz), formatHz(map.maxHz)))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (rangeSelectMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    multiTouch = false
                    val x = event.x.coerceIn(0f, width.toFloat())
                    selectionStartX = x
                    selectionEndX = x
                    selectionStartHz = map.xToFrequency((x / width).coerceIn(0f, 1f))
                    selectionEndHz = selectionStartHz
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!multiTouch && width > 0) {
                        val x = event.x.coerceIn(0f, width.toFloat())
                        selectionEndX = x
                        selectionEndHz = map.xToFrequency((x / width).coerceIn(0f, 1f))
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    multiTouch = false
                    finishRangeSelection()
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                downX = event.x
                downY = event.y
                inspectAt(event.x, event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    multiTouch = true
                    axisLock.reset()
                    captureGestureState(event)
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
                    val rawScaleX = if (lastDx > 2f && dx > 2f) dx / lastDx else 1f
                    val rawScaleY = if (lastDy > 2f && dy > 2f) dy / lastDy else 1f
                    if (width > 0 && height > 0) {
                        val transformed = when (axis) {
                            GestureAxis.HORIZONTAL -> transformMap(
                                map = map,
                                maxHzLimit = maxHzLimit,
                                scaleX = dampScale(rawScaleX),
                                scaleY = 1f,
                                fromX = lastMidX / width,
                                fromY = lastMidY / height,
                                toX = midX / width,
                                toY = lastMidY / height,
                            )
                            GestureAxis.VERTICAL -> transformMap(
                                map = map,
                                maxHzLimit = maxHzLimit,
                                scaleX = 1f,
                                scaleY = dampScale(rawScaleY),
                                fromX = lastMidX / width,
                                fromY = lastMidY / height,
                                toX = lastMidX / width,
                                toY = midY / height,
                            )
                            GestureAxis.NONE -> map
                        }
                        if (transformed != map) {
                            map = transformed
                            onMapChanged?.invoke(map)
                            invalidate()
                        }
                    }
                    captureGestureState(event)
                } else if (!multiTouch) {
                    inspectAt(event.x, event.y)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount <= 2) {
                    multiTouch = false
                    axisLock.reset()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                multiTouch = false
                axisLock.reset()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun finishRangeSelection() {
        if (selectionStartHz.isFinite() && selectionEndHz.isFinite() &&
            abs(selectionStartX - selectionEndX) >= 8f * density
        ) {
            val minHz = minOf(selectionStartHz, selectionEndHz)
            val maxHz = maxOf(selectionStartHz, selectionEndHz)
            selectionStartHz = minHz
            selectionEndHz = maxHz
        } else {
            clearSelectionState()
        }
        onRangeSelectionChanged?.invoke(hasSelection)
        invalidate()
        if (hasSelection) {
            announceAction(
                context.getString(
                    R.string.a11y_range_selected,
                    formatHz(selectionMinHz()),
                    formatHz(selectionMaxHz()),
                ),
            )
        }
    }

    /**
     * Dampens pinch scale per motion event. Panning keeps its natural 1:1
     * distance, but a pinch should not jump the axis by several octaves on one
     * noisy finger-separation sample.
     */
    private fun dampScale(raw: Float): Float =
        (1f + (raw - 1f) * 0.65f).coerceIn(0.92f, 1.08f)

    private fun captureGestureState(event: MotionEvent) {
        lastMidX = (event.getX(0) + event.getX(1)) / 2f
        lastMidY = (event.getY(0) + event.getY(1)) / 2f
        lastDx = abs(event.getX(0) - event.getX(1))
        lastDy = abs(event.getY(0) - event.getY(1))
    }

    private fun inspectAt(x: Float, y: Float) {
        if (width <= 0) return
        val nx = (x / width).coerceIn(0f, 1f)
        var frequency = map.xToFrequency(nx).coerceIn(map.minHz, map.maxHz)
        if (snapToPeak) frequency = snapFrequency(frequency, x)
        inspectFrequency = frequency
        inspectDb = frame?.dbAtFrequency(inspectFrequency) ?: Float.NaN
        onInspect?.invoke(inspectFrequency, inspectDb)
        invalidate()
    }

    companion object {
        /**
         * Applies a pinch/pan increment to [map]. Frequency is preserved at [fromX]
         * and moved to [toX]; dB is preserved at [fromY] and moved to [toY].
         */
        fun transformMap(
            map: DisplayMap,
            maxHzLimit: Float,
            scaleX: Float,
            scaleY: Float,
            fromX: Float,
            fromY: Float,
            toX: Float,
            toY: Float,
        ): DisplayMap {
            // A pinch can emit many move events in one gesture. Keep every
            // intermediate calculation finite and inside the display limits so
            // long zoom-outs cannot produce an invalid DisplayMap.
            val sx = scaleX.takeIf { it.isFinite() && it > 0f } ?: 1f
            val sy = scaleY.takeIf { it.isFinite() && it > 0f } ?: 1f
            val lower = 10.0
            val upper = maxHzLimit.toDouble()
                .takeIf { it.isFinite() }
                ?.coerceAtLeast(lower * 1.5)
                ?: 24000.0
            val anchorX = fromX.coerceIn(0f, 1f)
            val targetX = toX.coerceIn(0f, 1f)
            val fAt = map.xToFrequency(anchorX).toDouble()
                .takeIf { it.isFinite() && it > 0.0 }
                ?.coerceIn(lower, upper)
                ?: lower
            val minRatio = 1.5
            var newMin: Double
            var newMax: Double
            if (map.logScale) {
                val oldSpan = ln((map.maxHz / map.minHz).toDouble())
                val span = (oldSpan / sx.toDouble())
                    .coerceIn(ln(minRatio), ln(upper / lower))
                val lowerLog = ln(lower)
                val upperLog = ln(upper)
                var logMin = ln(fAt) - targetX * span
                var logMax = logMin + span
                if (logMin < lowerLog) {
                    logMax += lowerLog - logMin
                    logMin = lowerLog
                }
                if (logMax > upperLog) {
                    logMin -= logMax - upperLog
                    logMax = upperLog
                }
                newMin = lnToFreq(logMin)
                newMax = lnToFreq(logMax)
            } else {
                val oldSpan = (map.maxHz - map.minHz).toDouble()
                val span = (oldSpan / sx.toDouble()).coerceIn(0.0, upper - lower)
                newMin = fAt - targetX * span
                newMax = newMin + span
                if (newMin < lower) {
                    val shift = lower - newMin
                    newMin = lower
                    newMax += shift
                }
                if (newMax > upper) {
                    val shift = newMax - upper
                    newMax = upper
                    newMin -= shift
                }
                if (newMin > 0.0 && newMax / newMin < minRatio) {
                    val center = kotlin.math.sqrt(newMin * newMax)
                    newMin = center / kotlin.math.sqrt(minRatio)
                    newMax = center * kotlin.math.sqrt(minRatio)
                    if (newMin < lower) {
                        val shift = lower - newMin
                        newMin = lower
                        newMax += shift
                    }
                    if (newMax > upper) {
                        val shift = newMax - upper
                        newMax = upper
                        newMin -= shift
                    }
                }
            }
            newMin = newMin.coerceIn(lower, upper)
            newMax = newMax.coerceIn(lower, upper)
            if (newMax <= newMin) {
                // Defensive fallback; normally unreachable because of the
                // ratio/limit clamps above.
                val center = kotlin.math.sqrt(newMin * newMax)
                    .takeIf { it.isFinite() && it > 0.0 } ?: lower
                newMin = (center / kotlin.math.sqrt(minRatio)).coerceAtLeast(lower)
                newMax = (center * kotlin.math.sqrt(minRatio)).coerceAtMost(upper)
                if (newMax <= newMin) {
                    newMin = lower
                    newMax = upper
                }
            }

            val oldSpanDb = map.topDb - map.bottomDb
            val newSpanDb = (oldSpanDb / sy).coerceIn(20f, 150f)
            val dbAt = map.yToDb(fromY.coerceIn(0f, 1f))
            var newTop = dbAt + toY.coerceIn(0f, 1f) * newSpanDb
            var newBottom = newTop - newSpanDb
            if (newTop > 20f) {
                newBottom -= newTop - 20f
                newTop = 20f
            }
            if (newBottom < -160f) {
                newTop += -160f - newBottom
                newBottom = -160f
            }
            return DisplayMap(
                logScale = map.logScale,
                minHz = newMin.toFloat(),
                maxHz = newMax.toFloat(),
                topDb = newTop,
                bottomDb = newBottom,
            )
        }

        private fun lnToFreq(logValue: Double): Double = kotlin.math.exp(logValue)
    }
}
