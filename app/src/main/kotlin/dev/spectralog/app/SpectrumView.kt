package dev.spectralog.app

import dev.spectralog.R

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.FrequencyGrid
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.PitchDetector
import dev.spectralog.core.dsp.SpectrumFrame
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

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
    /** Analysis mode that selects the frequency-axis ticks. */
    var analysisMode: AnalysisMode = AnalysisMode.FFT
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /** A4 reference frequency in Hz used by Constant-Q note-name axis labels. */
    var a4ReferenceHz: Float = 440f
        set(value) {
            val safe = if (value.isFinite() && value > 0f) value else 440f
            if (field == safe) return
            field = safe
            invalidate()
        }
    /** Waterfall colormap used to colour the left dB axis labels. */
    var colormap: Int = Colormap.ROSEUS
        set(value) {
            if (field == value) return
            field = value
            palette = Palettes.argb(value)
            invalidate()
        }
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
    /** Long-press on the spectrum opens the current-curves dialog. */
    var onLongPress: (() -> Unit)? = null
    /** Accessibility / Settings entry for the spectrum baseline dialog. */
    var onBaselineAction: (() -> Unit)? = null
    var onRangeSelectionChanged: ((Boolean) -> Unit)? = null
    /**
     * Called from [onDraw] with the sequence of the spectrum being drawn; null
     * except during a live check. A [LongConsumer] keeps the per-frame callback
     * on primitive longs instead of boxing a [Long] on every draw.
     */
    var onFrameDrawn: java.util.function.LongConsumer? = null
    /** Spoken baseline state for the current frame; null when no baseline is set. */
    var baselineStatus: String? = null
    /** Current tracked peak; null while the optional peak tracking is off. */
    var trackMark: TrackMark? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    /** Draw the tracked peak's 2×–5× harmonics as thin markers (only with an active mark). */
    var showTrackHarmonics = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    /**
     * Single-tap callback that selects or re-targets the peak-tracking target at the tapped
     * frequency (mapped with the current display map). Fires whether or not a target is locked,
     * but never for double taps (reset view), long presses, drags or range-selection mode.
     * Null while tracking is off, so taps keep their existing behavior.
     */
    var onTrackSelect: ((Float) -> Unit)? = null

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
    /** Analyzer (mode and frequency grid) of the frames the current max-hold columns were accumulated from. */
    private var holdOwner: SpectrumHoldKey? = null
    private var pendingHold: SpectrumHoldSnapshot? = null
    private var palette = Palettes.argb(colormap)
    private var lastHoldFrameMs = 0L
    private var pixelStep = 2
    private var inspectFrequency = 1000f
    private var inspectDb = Float.NaN
    private var rangeSelectMode = false
    private var selectionStartHz = Float.NaN
    private var selectionEndHz = Float.NaN
    private var selectionStartX = Float.NaN
    private var selectionEndX = Float.NaN
    private var selectionStartY = Float.NaN
    private var selectionEndY = Float.NaN
    private var selectionStartDb = Float.NaN
    private var selectionEndDb = Float.NaN
    private val recentPeaksHz = ArrayList<Float>()
    private var multiTouch = false
    private var gestureHadMultiTouch = false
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
        color = UiTheme.color(context, R.color.accent)
        alpha = 50
        style = Paint.Style.FILL
    }
    private val selectionEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.accent)
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }

    private val bgPaint = Paint().apply { color = UiTheme.color(context, R.color.bg) }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.grid)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.label)
        textSize = 10f * scaledDensity
    }
    private val dbLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10f * scaledDensity
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.text_secondary)
        textSize = 8f * scaledDensity
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.trace)
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val differencePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.baseline)
        strokeWidth = 1.8f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val holdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.max_hold)
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        textSize = 10f * scaledDensity
    }
    private val peakDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        style = Paint.Style.FILL
    }
    private val peakLeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak)
        alpha = 140
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val inspectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.inspect)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val inspectDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.inspect)
        style = Paint.Style.FILL
    }
    private val harmonicLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.harmonic)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }
    private val harmonicTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.harmonic)
        textSize = 10f * scaledDensity
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isSubpixelText = true
    }
    private val trackLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak_track)
        alpha = 140
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val trackDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak_track)
        style = Paint.Style.FILL
    }
    private val trackRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak_track)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val trackHarmonicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak_track)
        alpha = 150
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(3f * density, 3f * density), 0f)
    }
    private val trackTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.color(context, R.color.peak_track)
        textSize = 10f * scaledDensity
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isSubpixelText = true
    }
    private val labelMetrics = labelPaint.fontMetrics
    private val subLabelMetrics = subLabelPaint.fontMetrics
    private val peakMetrics = peakPaint.fontMetrics
    private val trackMetrics = trackTextPaint.fontMetrics
    private val gridCache = SpectrumGridCache().apply {
        measureText = TextMeasurer { text -> labelPaint.measureText(text) }
        measureSubText = TextMeasurer { text -> subLabelPaint.measureText(text) }
    }
    private val path = Path()
    private val holdPath = Path()
    private val traceSampler = SpectrumColumnSampler()
    private val differenceSampler = SpectrumColumnSampler()
    private var smoothPower = DoubleArray(0)
    private val harmonicLabels = Array(9) { if (it >= 2) "×$it" else "" }
    private val harmonicLabelWidths = FloatArray(9)
    private val harmonicRowRight = FloatArray(2)
    private var peaksDirty = false
    private var peakCacheMap: DisplayMap? = null
    private var peakCacheReq = -1
    private var peakCacheFrame: SpectrumFrame? = null
    private var peakCount = 0
    private var peakFreqs = FloatArray(0)
    private var peakDbs = FloatArray(0)
    private var peakLabelsDirty = true
    private var peakLabelSlots = 0
    private var peakLabelChars = CharArray(0)
    private var peakLabelLens = IntArray(0)
    private var peakLabelWidths = FloatArray(0)
    private var peakLabelFallbacks: Array<String?> = emptyArray()
    private var visibleIndices = IntArray(0)
    private var visibleXs = FloatArray(0)
    private var visibleYs = FloatArray(0)
    private var visibleWidths = FloatArray(0)
    private val peakLayout = PeakLabelLayout()
    private val trackLabelLayout = PeakLabelLayout()
    private val trackLabelBuilder = StringBuilder(48)
    private val trackLabelX = FloatArray(1)
    private val trackLabelY = FloatArray(1)
    private val trackLabelWidth = FloatArray(1)
    private var trackHarmonicLabelRight = Float.NEGATIVE_INFINITY
    /** True when [peakLayout] holds this frame's placed labels (used as obstacles by the track label). */
    private var peakLabelsReady = false
    /** Cached grid identity of [derivedGridFrame] for provenance-less frames. */
    private var derivedGridFrame: SpectrumFrame? = null
    private var derivedGrid: FrequencyGrid? = null
    /**
     * Frequency-domain view of [map] handed to the column samplers. A dB-range
     * change leaves the frequency mapping untouched, so the cached object lets
     * [SpectrumColumnSampler.prepare] keep its column plan instead of rebuilding
     * it for every auto-range or vertical-pinch frame.
     */
    private var samplerMap: DisplayMap? = null
    /** Scientific pitch names cached by MIDI note; avoids formatting a new string every frame. */
    private val noteNameCache = arrayOfNulls<String>(NOTE_NAME_CACHE_SIZE)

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

            /**
             * Single tap re-targets peak tracking (only while tracking is enabled,
             * i.e. [onTrackSelect] is non-null). A confirmed single tap never fires
             * for double taps (reset view), long presses (copy reading) or drags,
             * and [gestureHadMultiTouch] keeps pinch/pan gestures from re-targeting.
             */
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (rangeSelectMode) return false
                val callback = onTrackSelect ?: return false
                if (multiTouch || gestureHadMultiTouch) return false
                if (width <= 0 || height <= 0) return false
                val nx = (e.x / width).coerceIn(0f, 1f)
                val frequencyHz = map.xToFrequency(nx).coerceIn(map.minHz, map.maxHz)
                callback(frequencyHz)
                return true
            }
        },
    )

    init {
        isFocusable = true
        isClickable = true
        contentDescription = context.getString(R.string.spectrum_label)
        for (order in 2..8) {
            harmonicLabelWidths[order] = harmonicTextPaint.measureText(harmonicLabels[order])
        }
    }

    fun setFrame(newFrame: SpectrumFrame, sequence: Long = 0L) {
        decayMaxHold(newFrame)
        frame = newFrame
        frameSequence = sequence
        inspectFrequency = inspectFrequency.coerceIn(map.minHz, map.maxHz)
        inspectDb = newFrame.dbAtFrequency(inspectFrequency)
        peaksDirty = true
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
        holdOwner = null
        pendingHold = null
        lastHoldFrameMs = 0L
        invalidate()
    }

    /**
     * Copies the max-hold history together with the geometry it was recorded
     * for, so a recreated view can keep showing the historical maximum curve.
     */
    internal fun exportHoldState(): SpectrumHoldSnapshot? {
        val holdMap = holdMap ?: return null
        val holdOwner = holdOwner ?: return null
        if (width <= 0 || maxHold.isEmpty()) return null
        return SpectrumHoldSnapshot(
            widthPx = width,
            map = holdMap,
            owner = holdOwner,
            maxHold = maxHold.copyOf(),
            lastHoldFrameMs = lastHoldFrameMs,
        )
    }

    /**
     * Carries a max-hold history exported by a previous view instance into this
     * one. It is applied on the next draw, and only while the view width and
     * the frequency mapping it was recorded against still match.
     */
    internal fun restoreHoldState(snapshot: SpectrumHoldSnapshot) {
        pendingHold = snapshot
        invalidate()
    }

    /**
     * Snapshot of the curves currently drawn in the spectrum: the current trace
     * (yellow) and the max-hold trace (red), column by column at the frequency
     * each column represents. Null before the first frame is drawn.
     */
    internal fun displayedCurves(): DisplayedCurves? {
        val currentFrame = frame ?: return null
        val cols = traceDb.size
        if (cols == 0 || maxHold.size != cols) return null
        val shown = if (smoothCurve && smoothDb.size == cols) smoothDb else traceDb
        val span = (cols - 1).coerceAtLeast(1)
        return DisplayedCurves(
            frequenciesHz = FloatArray(cols) { i ->
                map.xToFrequency((i.toFloat() / span).coerceIn(0f, 1f))
            },
            currentDb = shown.copyOf(),
            maxHoldDb = maxHold.copyOf(),
            maxHoldEnabled = maxHoldEnabled,
            smoothCurve = smoothCurve,
            frameTimestampMs = currentFrame.timestampMs,
        )
    }

    fun resetView() {
        holdMap = null
        holdOwner = null
        pendingHold = null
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

    /**
     * Horizontal space (px) occupied by the left dB axis labels plus a small
     * gap, used to keep overlays such as the watermark clear of the axis.
     */
    fun leftAxisInsetPx(): Int {
        val span = map.topDb - map.bottomDb
        val step = if (span <= 60f) 10f else if (span <= 100f) 20f else 30f
        var maxWidth = 0f
        var db = ceil(map.bottomDb / step) * step
        while (db <= map.topDb) {
            maxWidth = maxOf(maxWidth, labelPaint.measureText(SpectrumAxisFormat.db(db)))
            db += step
        }
        return ceil(gridCache.dbLabelX + maxWidth + 6f * density).toInt()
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

    /**
     * Selected amplitude range in dB (bottom..top) when the box drag covered
     * a vertical span; null when the selection is frequency-only.
     */
    val selectedRangeDb: ClosedFloatingPointRange<Float>?
        get() = if (selectionStartDb.isFinite() && selectionEndDb.isFinite() &&
            abs(selectionStartDb - selectionEndDb) >= MIN_DB_SELECTION_SPAN
        ) {
            minOf(selectionStartDb, selectionEndDb)..maxOf(selectionStartDb, selectionEndDb)
        } else {
            null
        }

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

    /**
     * Applies a selection produced elsewhere (for example a box dragged over
     * the waterfall). The dB range is optional; pass NaN to select the full
     * amplitude axis. Entering or staying in range-select mode is requested so
     * the host button can offer the zoom action.
     */
    fun setSelectionRange(minHz: Float, maxHz: Float, bottomDb: Float = Float.NaN, topDb: Float = Float.NaN) {
        if (!minHz.isFinite() || !maxHz.isFinite() || maxHz <= minHz) {
            clearSelectionState()
            onRangeSelectionChanged?.invoke(false)
            invalidate()
            return
        }
        rangeSelectMode = true
        selectionStartHz = minHz
        selectionEndHz = maxHz
        selectionStartX = if (width > 0) map.frequencyToX(minHz).coerceIn(0f, 1f) * width else Float.NaN
        selectionEndX = if (width > 0) map.frequencyToX(maxHz).coerceIn(0f, 1f) * width else Float.NaN
        if (bottomDb.isFinite() && topDb.isFinite() && topDb - bottomDb >= MIN_DB_SELECTION_SPAN) {
            selectionStartDb = bottomDb
            selectionEndDb = topDb
            selectionStartY = if (height > 0) map.dbToY(topDb) * height else Float.NaN
            selectionEndY = if (height > 0) map.dbToY(bottomDb) * height else Float.NaN
        } else {
            selectionStartDb = Float.NaN
            selectionEndDb = Float.NaN
            selectionStartY = Float.NaN
            selectionEndY = Float.NaN
        }
        onRangeSelectionChanged?.invoke(hasSelection)
        invalidate()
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
        holdOwner = null
        pendingHold = null
        lastHoldFrameMs = 0L
        // A box selection zooms both axes; a frequency-only selection keeps the
        // current amplitude range.
        val dbRange = selectedRangeDb
        val candidateTop = dbRange?.endInclusive?.coerceIn(MIN_VIEW_DB, MAX_VIEW_DB)
        val candidateBottom = dbRange?.start?.coerceIn(MIN_VIEW_DB, MAX_VIEW_DB)
        val useDbRange = candidateTop != null && candidateBottom != null &&
            candidateTop - candidateBottom >= MIN_DB_SELECTION_SPAN
        val topDb = if (useDbRange) candidateTop!! else map.topDb
        val bottomDb = if (useDbRange) candidateBottom!! else map.bottomDb
        map = map.copy(
            minHz = minHz,
            maxHz = maxHz,
            topDb = topDb,
            bottomDb = bottomDb,
        )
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
        // Accessibility selection is frequency-only and covers the full height.
        selectionStartY = Float.NaN
        selectionEndY = Float.NaN
        selectionStartDb = Float.NaN
        selectionEndDb = Float.NaN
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
        selectionStartY = Float.NaN
        selectionEndY = Float.NaN
        selectionStartDb = Float.NaN
        selectionEndDb = Float.NaN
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
        ensurePeaks(newFrame, maxOf(maxPeaks, 6))
        for (i in 0 until peakCount) {
            val frequency = peakFreqs[i]
            var index = -1
            for (j in 0 until recentPeaksHz.size) {
                val existing = recentPeaksHz[j]
                if (abs(existing - frequency) <= existing * 0.01f) {
                    index = j
                    break
                }
            }
            if (index >= 0) recentPeaksHz.removeAt(index)
            recentPeaksHz.add(frequency)
        }
        while (recentPeaksHz.size > 24) recentPeaksHz.removeAt(0)
    }

    /**
     * Peak detection runs once per frame and is shared by [rememberPeaks] and
     * [drawPeaks]; repeated draws of the same frame reuse the cached peaks.
     * Peaks are scanned straight into the reusable arrays, matching
     * [dev.spectralog.core.dsp.PeakDetector.findDisplayPeaks] without the list.
     */
    private fun ensurePeaks(f: SpectrumFrame, required: Int) {
        if (!peaksDirty && peakCacheMap == map && peakCacheReq == required && peakCacheFrame === f) return
        ensurePeakCapacity(required)
        val count = SpectrumPeakScan.findInto(
            frame = f,
            minHz = map.minHz,
            maxHz = map.maxHz,
            maxPeaks = required,
            outFrequenciesHz = peakFreqs,
            outDbs = peakDbs,
        )
        peakCount = count
        peakCacheMap = map
        peakCacheReq = required
        peakCacheFrame = f
        peaksDirty = false
        peakLabelsDirty = true
    }

    private fun ensurePeakCapacity(required: Int) {
        if (peakFreqs.size >= required) return
        val capacity = maxOf(required, 4)
        peakFreqs = peakFreqs.copyOf(capacity)
        peakDbs = peakDbs.copyOf(capacity)
        if (visibleIndices.size < capacity) {
            visibleIndices = IntArray(capacity)
            visibleXs = FloatArray(capacity)
            visibleYs = FloatArray(capacity)
            visibleWidths = FloatArray(capacity)
        }
    }

    /** Formats peak text once per frame into reusable char slots (no per-frame strings). */
    private fun ensurePeakLabels() {
        if (!peakLabelsDirty) return
        val count = peakCount
        if (peakLabelSlots < count) {
            val slots = maxOf(count, peakLabelSlots * 2, 4)
            peakLabelSlots = slots
            peakLabelChars = CharArray(slots * PEAK_LABEL_SLOT)
            peakLabelLens = IntArray(slots)
            peakLabelWidths = FloatArray(slots)
            peakLabelFallbacks = arrayOfNulls(slots)
        }
        for (i in 0 until count) {
            val offset = i * PEAK_LABEL_SLOT
            val length = PeakLabel.writeTo(
                peakFreqs[i],
                peakDbs[i],
                peakLabelChars,
                offset,
                PEAK_LABEL_SLOT,
            )
            if (length >= 0) {
                peakLabelLens[i] = length
                peakLabelFallbacks[i] = null
                peakLabelWidths[i] = peakPaint.measureText(peakLabelChars, offset, length)
            } else {
                val text = PeakLabel.format(peakFreqs[i], peakDbs[i])
                peakLabelLens[i] = 0
                peakLabelFallbacks[i] = text
                peakLabelWidths[i] = peakPaint.measureText(text)
            }
        }
        peakLabelsDirty = false
    }

    private fun snapFrequency(frequencyHz: Float, xPx: Float): Float {
        if (recentPeaksHz.isEmpty()) return frequencyHz
        val toleranceX = (xPx + 10f * density).coerceAtMost(width.toFloat())
        val rightFreq = map.xToFrequency((toleranceX / width).coerceIn(0f, 1f))
        val leftX = (xPx - 10f * density).coerceAtLeast(0f)
        val leftFreq = map.xToFrequency((leftX / width).coerceIn(0f, 1f))
        val toleranceHz = maxOf(abs(rightFreq - frequencyHz), abs(frequencyHz - leftFreq))
        var nearest = 0f
        var best = Float.POSITIVE_INFINITY
        for (i in recentPeaksHz.indices) {
            val candidate = recentPeaksHz[i]
            val distance = abs(candidate - frequencyHz)
            if (distance < best) {
                best = distance
                nearest = candidate
            }
        }
        if (best == Float.POSITIVE_INFINITY) return frequencyHz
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
        if (drawnCallback != null && drawnSequence > 0L) drawnCallback.accept(drawnSequence)
        val cols = SpectrumHoldPolicy.columnsForWidth(w, pixelStep)
        val grid = gridOf(f)
        val pending = pendingHold
        if (pending != null) {
            pendingHold = null
            if (
                SpectrumHoldPolicy.canRestore(
                    pending, map, w, pixelStep,
                    frameKey = SpectrumHoldKey(f.analysisMode, grid),
                )
            ) {
                holdMap = pending.map
                holdOwner = pending.owner
                maxHold = pending.maxHold
                lastHoldFrameMs = pending.lastHoldFrameMs
            }
        }
        // Compare the owner fields directly so an unchanged analyzer grid does
        // not allocate a fresh hold key on every draw. A key is only created
        // when the history actually restarts.
        val existingOwner = holdOwner
        val ownerMatches = existingOwner != null &&
            existingOwner.analysisMode == f.analysisMode &&
            existingOwner.grid == grid
        if (!ownerMatches || SpectrumHoldPolicy.resetsHold(holdMap, map, maxHold.size, cols)) {
            holdMap = map
            holdOwner = if (ownerMatches) existingOwner else SpectrumHoldKey(f.analysisMode, grid)
            lastHoldFrameMs = 0L
            if (maxHold.size != cols) maxHold = FloatArray(cols)
            for (i in 0 until cols) maxHold[i] = Float.NEGATIVE_INFINITY
        }
        drawTrace(canvas, w, h, f)
        drawInspect(canvas, w, h)
        peakLabelsReady = false
        if (showPeaks && !suppressMarkers) drawPeaks(canvas, w, h, f)
        if (!suppressMarkers) drawTrack(canvas, w, h, f)
        if (showHarmonics && !suppressMarkers) drawHarmonics(canvas, w, h)
        drawSelection(canvas, w, h)
    }

    private fun drawSelection(canvas: Canvas, w: Int, h: Int) {
        if (!rangeSelectMode || !selectionStartHz.isFinite() || !selectionEndHz.isFinite()) return
        val x1 = map.frequencyToX(selectionStartHz).coerceIn(0f, 1f) * w
        val x2 = map.frequencyToX(selectionEndHz).coerceIn(0f, 1f) * w
        val left = minOf(x1, x2)
        val right = maxOf(x1, x2)
        val hasDb = selectionStartDb.isFinite() && selectionEndDb.isFinite()
        val top = if (hasDb) map.dbToY(maxOf(selectionStartDb, selectionEndDb)) * h else 0f
        val bottom = if (hasDb) map.dbToY(minOf(selectionStartDb, selectionEndDb)) * h else h.toFloat()
        canvas.drawRect(left, top, right, bottom, selectionPaint)
        canvas.drawLine(left, top, left, bottom, selectionEdgePaint)
        canvas.drawLine(right, top, right, bottom, selectionEdgePaint)
        if (hasDb) {
            canvas.drawLine(left, top, right, top, selectionEdgePaint)
            canvas.drawLine(left, bottom, right, bottom, selectionEdgePaint)
        }
    }

    private fun drawGrid(canvas: Canvas, w: Int, h: Int) {
        gridCache.update(
            map, w, h, density, -labelMetrics.ascent, labelMetrics.descent,
            analysisMode, a4ReferenceHz,
            -subLabelMetrics.ascent, subLabelMetrics.descent,
        )
        val horizontalYs = gridCache.horizontalYs
        val horizontalSegments = gridCache.horizontalSegments
        // The grid geometry is cached as batched line segments, so the static
        // layer costs two drawLines calls instead of one drawLine per tick.
        if (horizontalYs.isNotEmpty()) {
            canvas.drawLines(
                horizontalSegments,
                0,
                horizontalYs.size * SpectrumGridCache.SEGMENT_STRIDE,
                gridPaint,
            )
        }
        val dbLabelTexts = gridCache.dbLabelTexts
        val dbLabelBaselines = gridCache.dbLabelBaselines
        val dbLabelDbs = gridCache.dbLabelDbs
        val dbLabelX = gridCache.dbLabelX
        for (i in horizontalYs.indices) {
            val label = dbLabelTexts[i]
            if (label.isNotEmpty()) {
                val index = Palettes.waterfallColorIndex(dbLabelDbs[i], map.topDb, map.bottomDb)
                dbLabelPaint.color = palette[index]
                canvas.drawText(label, dbLabelX, dbLabelBaselines[i], dbLabelPaint)
            }
        }
        val verticalXs = gridCache.verticalXs
        val axisLabelTexts = gridCache.axisLabelTexts
        val axisLabelXs = gridCache.axisLabelXs
        val axisBaseline = gridCache.axisBaseline
        val axisSubLabelTexts = gridCache.axisSubLabelTexts
        val axisSubBaseline = gridCache.axisSubBaseline
        val hasSubLabels = gridCache.hasSubLabels
        // Axis labels come before the vertical lines so a later grid line stays
        // on top of an earlier label, matching the original per-tick order.
        for (i in verticalXs.indices) {
            val label = axisLabelTexts[i]
            if (label.isNotEmpty()) {
                canvas.drawText(label, axisLabelXs[i], axisBaseline, labelPaint)
                if (hasSubLabels) {
                    val sub = axisSubLabelTexts[i]
                    if (sub.isNotEmpty()) {
                        canvas.drawText(sub, axisLabelXs[i], axisSubBaseline, subLabelPaint)
                    }
                }
            }
        }
        if (verticalXs.isNotEmpty()) {
            val verticalSegments = gridCache.verticalSegments
            canvas.drawLines(
                verticalSegments,
                0,
                verticalXs.size * SpectrumGridCache.SEGMENT_STRIDE,
                gridPaint,
            )
        }
    }

    private fun drawTrace(canvas: Canvas, w: Int, h: Int, f: SpectrumFrame) {
        val cols = SpectrumHoldPolicy.columnsForWidth(w, pixelStep)
        path.rewind()
        val holdEnabled = maxHoldEnabled
        if (holdEnabled) holdPath.rewind()
        if (maxHold.size != cols) {
            maxHold = FloatArray(cols) { Float.NEGATIVE_INFINITY }
        }
        if (traceDb.size != cols) {
            traceDb = FloatArray(cols)
            smoothDb = FloatArray(cols)
        }
        if (smoothCurve && smoothPower.size != cols) {
            smoothPower = DoubleArray(cols)
        }
        val sampleMap = samplerMapFor(map)
        traceSampler.prepare(sampleMap, f, cols)
        for (i in 0 until cols) {
            val db = traceSampler.columnDb(i)
            traceDb[i] = db
            if (maxHold[i] == Float.NEGATIVE_INFINITY || db > maxHold[i]) maxHold[i] = db
            if (holdEnabled) {
                val holdY = map.dbToY(maxHold[i]) * h
                val x = (i * pixelStep).toFloat()
                if (i == 0) holdPath.moveTo(x, holdY) else holdPath.lineTo(x, holdY)
            }
        }
        val shown = if (smoothCurve) {
            // Smooth in power, not dB, so a single strong bin is not dragged
            // down disproportionately; edges use the available neighbours.
            for (i in 0 until cols) {
                smoothPower[i] = 10.0.pow(traceDb[i] / 10.0)
            }
            for (i in 0 until cols) {
                var sum = 0.0
                var count = 0
                for (k in -2..2) {
                    val j = i + k
                    if (j in 0 until cols) {
                        sum += smoothPower[j]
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
        if (holdEnabled) canvas.drawPath(holdPath, holdPaint)
        val diff = differenceFrame
        if (diff != null) {
            path.rewind()
            differenceSampler.prepare(sampleMap, diff, cols)
            for (i in 0 until cols) {
                val x = (i * pixelStep).toFloat()
                val db = differenceSampler.columnDb(i)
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
        ensurePeaks(f, maxOf(maxPeaks, 6))
        val limit = minOf(peakCount, maxPeaks.coerceAtLeast(0))
        if (limit <= 0) return
        ensurePeakLabels()
        var visible = 0
        for (i in 0 until limit) {
            val frequencyHz = peakFreqs[i]
            if (frequencyHz < map.minHz || frequencyHz > map.maxHz) continue
            visibleIndices[visible] = i
            visibleXs[visible] = map.frequencyToX(frequencyHz).coerceIn(0f, 1f) * w
            visibleYs[visible] = map.dbToY(peakDbs[i]).coerceIn(0f, 1f) * h
            visibleWidths[visible] = peakLabelWidths[i]
            visible++
        }
        if (visible == 0) return
        peakLayout.clearObstacles()
        peakLayout.addObstacles(
            gridCache.obstacleLefts,
            gridCache.obstacleTops,
            gridCache.obstacleRights,
            gridCache.obstacleBottoms,
            gridCache.obstacleCount,
        )
        addOverlayObstacles(peakLayout, w, h)
        val dotRadius = PeakLabelLayout.DOT_RADIUS_DP * density
        val labelGap = PeakLabelLayout.LABEL_GAP_DP * density
        // Shrink the dots by the label gap the collision test already pads with,
        // so a label cannot cover a neighbouring peak marker while the preferred
        // adjacent row stays collision-free.
        val dotObstacleRadius = (dotRadius - labelGap).coerceAtLeast(0f)
        if (dotObstacleRadius > 0f) {
            for (i in 0 until visible) {
                val x = visibleXs[i]
                val y = visibleYs[i]
                peakLayout.addObstacle(
                    x - dotObstacleRadius,
                    y - dotObstacleRadius,
                    x + dotObstacleRadius,
                    y + dotObstacleRadius,
                )
            }
        }
        val textAscent = -peakMetrics.ascent
        val textDescent = peakMetrics.descent
        peakLayout.place(
            width = w.toFloat(),
            height = h.toFloat(),
            density = density,
            textAscent = textAscent,
            textDescent = textDescent,
            topInset = gridCache.topInset,
            peakXs = visibleXs,
            peakYs = visibleYs,
            peakWidths = visibleWidths,
            peakCount = visible,
            labelLimit = PeakLabelLayout.labelLimit(w.toFloat(), density, visible),
        )
        peakLabelsReady = true
        for (i in 0 until visible) {
            val x = visibleXs[i]
            val y = visibleYs[i]
            canvas.drawCircle(x, y, dotRadius, peakDotPaint)
            if (!peakLayout.labelPlaced[i]) continue
            val peakIndex = visibleIndices[i]
            val tx = peakLayout.labelLefts[i]
            val ty = peakLayout.labelBaselines[i]
            val top = ty - textAscent
            val bottom = ty + textDescent
            if (PeakLabelLayout.needsLeader(y, top, bottom, dotRadius, labelGap)) {
                canvas.drawLine(
                    x,
                    y,
                    PeakLabelLayout.leaderAnchorX(x, tx, tx + visibleWidths[i]),
                    PeakLabelLayout.leaderAnchorY(y, top, bottom),
                    peakLeaderPaint,
                )
            }
            val fallback = peakLabelFallbacks[peakIndex]
            if (fallback != null) {
                canvas.drawText(fallback, tx, ty, peakPaint)
            } else {
                val offset = peakIndex * PEAK_LABEL_SLOT
                canvas.drawText(peakLabelChars, offset, peakLabelLens[peakIndex], tx, ty, peakPaint)
            }
        }
    }

    private fun addOverlayObstacles(layout: PeakLabelLayout, w: Int, h: Int) {
        val wf = w.toFloat()
        val hf = h.toFloat()
        val size = RangeSelectButtonView.SIZE_DP * density
        val margin = RangeSelectButtonView.MARGIN_DP * density
        // Band-power control at the bottom-end; also keeps labels clear of the
        // floating statistics window corner in the waterfall below.
        layout.addObstacle(wf - margin - size, hf - margin - size, wf - margin, hf - margin)
        // Trigger preview control at the bottom-start of the plot.
        layout.addObstacle(margin, hf - margin - size, margin + size, hf - margin)
    }

    private fun drawHarmonics(canvas: Canvas, w: Int, h: Int) {
        val f0 = inspectFrequency
        if (f0 < map.minHz || f0 <= 0f) return
        val top = minOf(map.maxHz, maxHzLimit)
        val maxOrder = minOf(8, (top / f0).toInt())
        harmonicRowRight[0] = Float.NEGATIVE_INFINITY
        harmonicRowRight[1] = Float.NEGATIVE_INFINITY
        var row = 0
        for (order in 2..maxOrder) {
            val freq = f0 * order
            if (freq > map.maxHz || freq > maxHzLimit) break
            val x = map.frequencyToX(freq).coerceIn(0f, 1f) * w
            canvas.drawLine(x, 0f, x, h.toFloat(), harmonicLinePaint)
            val label = harmonicLabels[order]
            val tw = harmonicLabelWidths[order]
            val lx = (x + 2f * density).coerceAtMost((w - tw - 2f * density).coerceAtLeast(2f * density))
            if (lx >= harmonicRowRight[row] + 3f * density) {
                val ly = h - (if (row == 0) 4f else 15f) * density
                canvas.drawText(label, lx, ly, harmonicTextPaint)
                harmonicRowRight[row] = lx + tw
            }
            row = 1 - row
        }
    }

    /**
     * Draws the optional peak-tracking overlay: thin 2×–5× harmonic markers when
     * enabled, a vertical frequency line, a dot/ring pinned to the tracked peak's
     * level and a compact "frequency note" label that avoids grid labels, peak
     * labels and the floating overlay controls (reusing [PeakLabelLayout]). Markers
     * are only drawn for a locked (TRACKING or HOLDING) peak inside the visible
     * range; SEARCHING/LOST marks draw nothing, and a null mark (tracking off)
     * leaves the existing rendering untouched.
     */
    private fun drawTrack(canvas: Canvas, w: Int, h: Int, f: SpectrumFrame) {
        val mark = trackMark ?: return
        if (!mark.isLocked) return
        val frequencyHz = mark.frequencyHz
        if (!frequencyHz.isFinite() || frequencyHz < map.minHz || frequencyHz > map.maxHz) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        if (showTrackHarmonics) {
            val top = minOf(map.maxHz, maxHzLimit)
            trackHarmonicLabelRight = Float.NEGATIVE_INFINITY
            for (order in PeakTrackHarmonics.FIRST_ORDER..PeakTrackHarmonics.LAST_ORDER) {
                val harmonicHz = frequencyHz * order
                if (harmonicHz <= frequencyHz) continue
                if (harmonicHz < map.minHz || harmonicHz > top) continue
                val hx = map.frequencyToX(harmonicHz).coerceIn(0f, 1f) * wf
                canvas.drawLine(hx, 0f, hx, hf, trackHarmonicPaint)
                val label = harmonicLabels[order]
                val labelWidth = harmonicLabelWidths[order]
                val lx = (hx + 2f * density)
                    .coerceAtMost((wf - labelWidth - 2f * density).coerceAtLeast(2f * density))
                if (lx >= trackHarmonicLabelRight + 3f * density) {
                    // Keep these labels above the two rows used by the inspected-peak harmonics.
                    canvas.drawText(label, lx, hf - 28f * density, trackTextPaint)
                    trackHarmonicLabelRight = lx + labelWidth
                }
            }
        }
        val x = map.frequencyToX(frequencyHz).coerceIn(0f, 1f) * wf
        val db = if (mark.db.isFinite()) mark.db else f.dbAtFrequency(frequencyHz)
        val y = if (db.isFinite()) map.dbToY(db).coerceIn(0f, 1f) * hf else hf
        canvas.drawLine(x, 0f, x, hf, trackLinePaint)
        canvas.drawCircle(x, y, 3.5f * density, trackDotPaint)
        canvas.drawCircle(x, y, 6f * density, trackRingPaint)

        trackLabelBuilder.setLength(0)
        SpectrumDrawText.appendFrequency(trackLabelBuilder, frequencyHz)
        val note = noteNameCached(frequencyHz)
        if (note != null) trackLabelBuilder.append(' ').append(note)
        val textWidth = trackTextPaint.measureText(trackLabelBuilder, 0, trackLabelBuilder.length)
        if (!textWidth.isFinite() || textWidth <= 0f) return
        trackLabelLayout.clearObstacles()
        trackLabelLayout.addObstacles(
            gridCache.obstacleLefts,
            gridCache.obstacleTops,
            gridCache.obstacleRights,
            gridCache.obstacleBottoms,
            gridCache.obstacleCount,
        )
        addOverlayObstacles(trackLabelLayout, w, h)
        if (showHarmonics) {
            // Leave the bottom harmonic marker rows of drawHarmonics clear.
            trackLabelLayout.addObstacle(0f, hf - 20f * density, wf, hf)
        }
        if (peakLabelsReady) {
            val pad = 2f * density
            for (i in 0 until peakLayout.placedCount) {
                if (!peakLayout.labelPlaced[i]) continue
                val peakIndex = visibleIndices[i]
                if (peakIndex !in peakLabelWidths.indices) continue
                val left = peakLayout.labelLefts[i]
                val baseline = peakLayout.labelBaselines[i]
                trackLabelLayout.addObstacle(
                    left - pad,
                    baseline + peakMetrics.ascent - pad,
                    left + peakLabelWidths[peakIndex] + pad,
                    baseline + peakMetrics.descent + pad,
                )
            }
        }
        trackLabelX[0] = x
        trackLabelY[0] = y
        trackLabelWidth[0] = textWidth
        trackLabelLayout.place(
            width = wf,
            height = hf,
            density = density,
            textAscent = -trackMetrics.ascent,
            textDescent = trackMetrics.descent,
            topInset = gridCache.topInset,
            peakXs = trackLabelX,
            peakYs = trackLabelY,
            peakWidths = trackLabelWidth,
            peakCount = 1,
        )
        if (trackLabelLayout.labelPlaced[0]) {
            canvas.drawText(
                trackLabelBuilder,
                0,
                trackLabelBuilder.length,
                trackLabelLayout.labelLefts[0],
                trackLabelLayout.labelBaselines[0],
                trackTextPaint,
            )
        }
    }

    /**
     * Analyzer grid that owns the current max-hold history. Session frames
     * carry it by reference; synthetic frames derive it once per frame and
     * cache it, so repeated draws never copy band centres.
     */
    private fun gridOf(f: SpectrumFrame): FrequencyGrid {
        val provenance = f.provenance
        if (provenance != null) return provenance.grid
        if (derivedGridFrame === f) {
            val cached = derivedGrid
            if (cached != null) return cached
        }
        val grid = FrequencyGrid.of(f)
        derivedGridFrame = f
        derivedGrid = grid
        return grid
    }

    /**
     * Frequency-only view of [map] for the column samplers. A dB-range change
     * keeps returning the previous instance so the samplers keep their plan.
     */
    private fun samplerMapFor(map: DisplayMap): DisplayMap {
        val cached = samplerMap
        if (cached != null && cached.logScale == map.logScale &&
            cached.minHz == map.minHz && cached.maxHz == map.maxHz
        ) {
            return cached
        }
        samplerMap = map
        return map
    }

    /** Pitch name for the track label, cached per MIDI note to avoid per-frame strings. */
    private fun noteNameCached(frequencyHz: Float): String? {
        if (!frequencyHz.isFinite() || frequencyHz <= 0f) return null
        val midi = SpectrumDrawText.midiNote(frequencyHz, a4ReferenceHz)
        if (midi in 0 until noteNameCache.size) {
            val cached = noteNameCache[midi]
            if (cached != null) return cached
            val name = PitchDetector.noteName(midi)
            noteNameCache[midi] = name
            return name
        }
        return PeakTrackText.noteName(frequencyHz, a4ReferenceHz)
    }

    private fun formatHz(hz: Float): String {
        if (hz >= 1000f) {
            val sb = StringBuilder(16)
            FixedNumberText.append(sb, hz / 1000f, 1)
            sb.append(" kHz")
            return sb.toString()
        }
        return "${hz.toInt()} Hz"
    }

    private fun formatDb(db: Float): String = SpectrumAxisFormat.db(db)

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
        if (onTrackSelect != null) {
            // Peak tracking is on: expose the waiting prompt / lost prompt / locked target so
            // accessibility users get the same guidance as the visible readout row.
            val mark = trackMark
            parts.add(
                when (mark?.status) {
                    TrackStatus.TRACKING, TrackStatus.HOLDING -> context.getString(
                        R.string.peak_tracking_readout,
                        PeakLabel.formatFrequency(mark.frequencyHz),
                        PeakTrackText.noteName(mark.frequencyHz, a4ReferenceHz) ?: "—",
                        PeakLabel.formatLevel(mark.db),
                        PeakTrackText.formatRate(mark.rateHzPerSec),
                    )
                    TrackStatus.LOST -> context.getString(R.string.peak_tracking_lost)
                    TrackStatus.SEARCHING, null -> context.getString(R.string.peak_tracking_searching)
                },
            )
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
        holdOwner = null
        pendingHold = null
        lastHoldFrameMs = 0L
        map = next
        inspectFrequency = inspectFrequency.coerceIn(map.minHz, map.maxHz)
        inspectDb = frame?.dbAtFrequency(inspectFrequency) ?: Float.NaN
        onMapChanged?.invoke(map)
        onInspect?.invoke(inspectFrequency, inspectDb)
        invalidate()
        announceAction(context.getString(R.string.a11y_view_range, formatHz(map.minHz), formatHz(map.maxHz)))
    }

    // Raw touches inspect or drag the plot; the click action belongs to
    // accessibility services and must not reset the view during a touch.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (rangeSelectMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    multiTouch = false
                    val x = event.x.coerceIn(0f, width.toFloat())
                    val y = event.y.coerceIn(0f, height.toFloat())
                    selectionStartX = x
                    selectionEndX = x
                    selectionStartY = y
                    selectionEndY = y
                    selectionStartHz = map.xToFrequency((x / width).coerceIn(0f, 1f))
                    selectionEndHz = selectionStartHz
                    selectionStartDb = if (height > 0) map.yToDb(y / height) else Float.NaN
                    selectionEndDb = selectionStartDb
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!multiTouch && width > 0 && height > 0) {
                        val x = event.x.coerceIn(0f, width.toFloat())
                        val y = event.y.coerceIn(0f, height.toFloat())
                        selectionEndX = x
                        selectionEndY = y
                        selectionEndHz = map.xToFrequency((x / width).coerceIn(0f, 1f))
                        selectionEndDb = map.yToDb(y / height)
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
                gestureHadMultiTouch = false
                downX = event.x
                downY = event.y
                inspectAt(event.x, event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    multiTouch = true
                    gestureHadMultiTouch = true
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
            // A vertical drag narrows the amplitude axis; a mostly horizontal
            // drag stays frequency-only and preserves the current dB range.
            if (selectionStartY.isFinite() && selectionEndY.isFinite() &&
                abs(selectionStartY - selectionEndY) >= 8f * density &&
                selectionStartDb.isFinite() && selectionEndDb.isFinite()
            ) {
                val minDb = minOf(selectionStartDb, selectionEndDb)
                val maxDb = maxOf(selectionStartDb, selectionEndDb)
                selectionStartDb = minDb
                selectionEndDb = maxDb
            } else {
                selectionStartDb = Float.NaN
                selectionEndDb = Float.NaN
            }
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
        private const val PEAK_LABEL_SLOT = 40
        private const val NOTE_NAME_CACHE_SIZE = 256
        private const val MIN_DB_SELECTION_SPAN = 6f
        private const val MIN_VIEW_DB = -120f
        private const val MAX_VIEW_DB = 0f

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

/**
 * Text helpers shared by the spectrum overlays. [appendFrequency] writes the
 * exact text [PeakLabel.formatFrequency] produces, and [midiNote] uses the same
 * arithmetic as [PeakTrackText.noteName], without allocating a String per frame.
 */
internal object SpectrumDrawText {
    fun appendFrequency(sb: StringBuilder, frequencyHz: Float) {
        when {
            !frequencyHz.isFinite() || frequencyHz <= 0f -> sb.append('—')
            frequencyHz >= 1000f -> {
                FixedNumberText.append(sb, frequencyHz / 1000f, 2)
                sb.append(" kHz")
            }
            else -> {
                FixedNumberText.append(sb, frequencyHz, 0)
                sb.append(" Hz")
            }
        }
    }

    fun midiNote(frequencyHz: Float, a4ReferenceHz: Float): Int {
        val a4 = if (a4ReferenceHz.isFinite() && a4ReferenceHz > 0f) a4ReferenceHz else 440f
        return (69.0 + 12.0 * ln(frequencyHz / a4) / ln(2.0)).roundToInt()
    }
}

/**
 * Allocation-free equivalent of [PeakDetector.findDisplayPeaks] that writes
 * into caller-owned arrays. It keeps the same candidates, the same parabolic
 * frequency refinement and a stable descending level order (ties keep the
 * earlier, lower bin first), so the drawn peak labels and the cached tracking
 * peaks stay identical while avoiding a list allocation on every frame.
 */
internal object SpectrumPeakScan {
    fun findInto(
        frame: SpectrumFrame,
        minHz: Float,
        maxHz: Float,
        maxPeaks: Int,
        outFrequenciesHz: FloatArray,
        outDbs: FloatArray,
    ): Int {
        if (maxPeaks <= 0) return 0
        val db = frame.binsDb
        val n = db.size
        if (n == 0) return 0
        // Frame bins are finite analyzer levels; this mirrors minOrNull() for
        // that input while avoiding the boxed nullable return.
        var floorDb = db[0]
        for (i in 1 until n) {
            val value = db[i]
            if (value < floorDb) floorDb = value
        }
        val minClamped = minHz.coerceAtLeast(0f)
        val maxClamped = maxHz.coerceAtMost(frame.sampleRate / 2f)
        if (maxClamped < minClamped) return 0
        val freqs = frame.binFrequenciesHz
        val lo: Int
        val hi: Int
        if (freqs == null) {
            val first = frame.binForFrequency(minClamped).coerceIn(0, frame.binCount - 1)
            val last = frame.binForFrequency(maxClamped).coerceIn(first, frame.binCount - 1)
            lo = first
            hi = last
        } else {
            var low = 0
            var high = freqs.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (freqs[mid] < minClamped) low = mid + 1 else high = mid
            }
            val first = low
            low = 0
            high = freqs.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (freqs[mid] <= maxClamped) low = mid + 1 else high = mid
            }
            val last = low - 1
            if (last < first) return 0
            lo = first
            hi = last
        }
        if (hi - lo < 2) return 0
        val start = maxOf(1, lo + 1)
        val end = minOf(hi - 1, n - 2)
        if (start > end) return 0
        val limit = minOf(maxPeaks, outFrequenciesHz.size, outDbs.size)
        var count = 0
        for (b in start..end) {
            val value = db[b]
            if (value < floorDb) continue
            if (!(value > db[b - 1] && value >= db[b + 1])) continue
            // Stable descending insertion: equal levels keep the earlier bin first.
            var insert = 0
            while (insert < count && outDbs[insert] >= value) insert++
            if (insert >= limit) continue
            var move = minOf(count, limit - 1)
            while (move > insert) {
                outDbs[move] = outDbs[move - 1]
                outFrequenciesHz[move] = outFrequenciesHz[move - 1]
                move--
            }
            outDbs[insert] = value
            outFrequenciesHz[insert] = PeakDetector.refineFrequency(frame, b)
            if (count < limit) count++
        }
        return count
    }
}
