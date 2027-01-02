package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.ThirdOctave
import kotlin.math.ceil
import kotlin.math.pow

/** Axis label text used by the spectrum grid; matches the previous Formatter output. */
internal object SpectrumAxisFormat {
    fun axisHz(hz: Float): String =
        if (hz >= 1000f) {
            val sb = StringBuilder(8)
            FixedNumberText.append(sb, hz / 1000f, 0)
            sb.append('k')
            sb.toString()
        } else {
            "${hz.toInt()} Hz"
        }

    /**
     * Constant-Q note tick frequency: one decimal below 1 kHz and up to two
     * decimals in kHz with trailing zeros trimmed (261.6 Hz, 523.3 Hz, 1.05k).
     */
    fun cqtHz(hz: Float): String {
        val sb = StringBuilder(10)
        val kilo = hz >= 1000f
        val value = if (kilo) hz / 1000f else hz
        val start = sb.length
        FixedNumberText.append(sb, value, if (kilo) 2 else 1)
        var end = sb.length
        while (end > start && sb[end - 1] == '0') end--
        if (end > start && sb[end - 1] == '.') end--
        sb.setLength(end)
        if (kilo) {
            sb.append('k')
        } else {
            sb.append(" Hz")
        }
        return sb.toString()
    }

    /**
     * IEC nominal third-octave centre frequency, kept exact: integer values
     * print without decimals (20 Hz, 1k, 2.5k) and fractional values keep up to
     * three decimals with trailing zeros trimmed (31.5 Hz, 3.15k, 12.5k).
     */
    fun thirdOctaveHz(hz: Float): String {
        val sb = StringBuilder(10)
        val kilo = hz >= 1000f
        val value = if (kilo) hz / 1000f else hz
        val start = sb.length
        FixedNumberText.append(sb, value, 3)
        var end = sb.length
        while (end > start && sb[end - 1] == '0') end--
        if (end > start && sb[end - 1] == '.') end--
        sb.setLength(end)
        if (kilo) {
            sb.append('k')
        } else {
            sb.append(" Hz")
        }
        return sb.toString()
    }

    fun db(db: Float): String {
        val sb = StringBuilder(8)
        FixedNumberText.append(sb, db, 0)
        sb.append(" dB")
        return sb.toString()
    }
}

/**
 * Caches the static grid geometry and axis label text of a spectrum plot. The
 * values only depend on the [DisplayMap], the view size, the density and the
 * label font metrics, so live frames reuse the exact same lines and strings.
 *
 * Rebuilds reuse the backing arrays and format/cache the label strings, so a
 * dB-range change (auto range settling or a vertical pinch) does not allocate
 * new geometry buffers on every frame. The line segments are also kept as
 * batched `drawLines` vertex arrays so [SpectrumView] can draw the whole grid
 * with two canvas calls. The tick labels depend only on the analysis mode and
 * A4 reference, not on the map, and the dB label text is interned per integer
 * dB value.
 */
internal fun interface TextMeasurer {
    /** Width of [text] in pixels with the configured paint. */
    fun measure(text: String): Float
}

internal class SpectrumGridCache {
    /** Measures text width with the axis label paint; set once by the host view. */
    var measureText: TextMeasurer? = null

    /** Measures text width with the smaller frequency sub-label paint. */
    var measureSubText: TextMeasurer? = null

    var horizontalYs = FloatArray(0)
        private set
    var dbLabelTexts: Array<String> = emptyArray()
        private set
    var dbLabelBaselines = FloatArray(0)
        private set
    var dbLabelWidths = FloatArray(0)
        private set
    /** dB value drawn at each horizontal grid line (parallel to [horizontalYs]). */
    var dbLabelDbs = FloatArray(0)
        private set
    var dbLabelX = 0f
        private set

    /** Batched horizontal grid segments: `x0, y0, x1, y1` per entry of [horizontalYs]. */
    var horizontalSegments = FloatArray(0)
        private set

    var verticalXs = FloatArray(0)
        private set
    var axisLabelTexts: Array<String> = emptyArray()
        private set
    var axisLabelXs = FloatArray(0)
        private set
    var axisLabelWidths = FloatArray(0)
        private set
    var axisBaseline = 0f
        private set
    /** Constant-Q frequency sub-labels (parallel to [axisLabelTexts]); empty elsewhere. */
    var axisSubLabelTexts: Array<String> = emptyArray()
        private set
    var axisSubLabelWidths = FloatArray(0)
        private set
    var axisSubBaseline = 0f
        private set
    /** True when at least one visible tick draws a second frequency row (Constant-Q). */
    var hasSubLabels = false
        private set

    /** Batched vertical grid segments: `x0, y0, x1, y1` per entry of [verticalXs]. */
    var verticalSegments = FloatArray(0)
        private set

    /** Lowest y coordinate for peak label text, below the frequency-axis labels. */
    var topInset = 0f
        private set

    /** Obstacle rectangles (drawn grid labels) for collision-free peak labels. */
    var obstacleLefts = FloatArray(0)
        private set
    var obstacleTops = FloatArray(0)
        private set
    var obstacleRights = FloatArray(0)
        private set
    var obstacleBottoms = FloatArray(0)
        private set
    var obstacleCount = 0
        private set

    private var keyMap: DisplayMap? = null
    private var keyWidth = -1
    private var keyHeight = -1
    private var keyDensity = Float.NaN
    private var keyAscent = Float.NaN
    private var keyDescent = Float.NaN
    private var keySubAscent = Float.NaN
    private var keySubDescent = Float.NaN
    private var keyAnalysisMode: AnalysisMode? = null
    private var keyA4ReferenceHz = Float.NaN

    /** Integer dB texts, interned across rebuilds; indexed by dB + [DB_TEXT_CACHE_OFFSET]. */
    private val dbTextCache = arrayOfNulls<String>(DB_TEXT_CACHE_SIZE)

    /** Constant-Q note ticks depend on the A4 reference but not on the map. */
    private var cqtTicksA4 = Float.NaN
    private var cqtTicks: Array<AxisTick> = emptyArray()

    /**
     * Rebuilds the cached geometry when any of its inputs changed. [textAscent]
     * and [textDescent] are positive pixel magnitudes.
     */
    fun update(
        map: DisplayMap,
        width: Int,
        height: Int,
        density: Float,
        textAscent: Float,
        textDescent: Float,
        analysisMode: AnalysisMode = AnalysisMode.FFT,
        a4ReferenceHz: Float = DEFAULT_A4_REFERENCE_HZ,
        subTextAscent: Float = textAscent,
        subTextDescent: Float = textDescent,
    ) {
        if (keyMap == map && keyWidth == width && keyHeight == height &&
            keyDensity == density && keyAscent == textAscent && keyDescent == textDescent &&
            keySubAscent == subTextAscent && keySubDescent == subTextDescent &&
            keyAnalysisMode == analysisMode && keyA4ReferenceHz == a4ReferenceHz
        ) {
            return
        }
        keyMap = map
        keyWidth = width
        keyHeight = height
        keyDensity = density
        keyAscent = textAscent
        keyDescent = textDescent
        keySubAscent = subTextAscent
        keySubDescent = subTextDescent
        keyAnalysisMode = analysisMode
        keyA4ReferenceHz = a4ReferenceHz
        rebuild(
            map, width, height, density, textAscent, textDescent,
            analysisMode, a4ReferenceHz, subTextAscent, subTextDescent,
        )
    }

    private fun rebuild(
        map: DisplayMap,
        width: Int,
        height: Int,
        density: Float,
        textAscent: Float,
        textDescent: Float,
        analysisMode: AnalysisMode,
        a4ReferenceHz: Float,
        subTextAscent: Float,
        subTextDescent: Float,
    ) {
        val measure = measureText ?: ZERO_MEASURER
        val measureSub = measureSubText ?: measure
        val w = width.toFloat()
        val h = height.toFloat()
        val cqt = analysisMode == AnalysisMode.CQT
        // The frequency-axis labels sit at the top of the plot. Keep their top
        // 2 dp below the edge so large font scales (e.g. 200%) are not clipped,
        // while preserving the historical 12 dp baseline at normal font scales.
        val baseline = maxOf(12f * density, 2f * density + textAscent)
        // Constant-Q adds a smaller frequency row directly under the note name.
        val subBaseline = if (cqt) {
            baseline + textDescent + subTextAscent + density
        } else {
            0f
        }
        val inset = if (cqt) {
            subBaseline + subTextDescent + 2f * density
        } else {
            baseline + textDescent + 2f * density
        }

        // Horizontal dB lines and labels, kept in the same draw order as the
        // original onDraw implementation. The tick count is stable frame to
        // frame, so the backing arrays and segment buffers are reused.
        val spanDb = map.topDb - map.bottomDb
        val dbStep = if (spanDb <= 60f) 10f else if (spanDb <= 100f) 20f else 30f
        val dbStart = ceil(map.bottomDb / dbStep) * dbStep
        var dbCount = 0
        var dbCursor = dbStart
        while (dbCursor <= map.topDb) {
            dbCount++
            dbCursor += dbStep
        }
        val dbX = 4f * density
        horizontalYs = sized(horizontalYs, dbCount)
        dbLabelTexts = sized(dbLabelTexts, dbCount)
        dbLabelBaselines = sized(dbLabelBaselines, dbCount)
        dbLabelWidths = sized(dbLabelWidths, dbCount)
        dbLabelDbs = sized(dbLabelDbs, dbCount)
        horizontalSegments = sized(horizontalSegments, dbCount * SEGMENT_STRIDE)
        val hys = horizontalYs
        val hTexts = dbLabelTexts
        val hBases = dbLabelBaselines
        val hWidths = dbLabelWidths
        val hDbs = dbLabelDbs
        val hSegments = horizontalSegments
        var hi = 0
        dbCursor = dbStart
        while (dbCursor <= map.topDb) {
            val y = map.dbToY(dbCursor) * h
            hys[hi] = y
            hDbs[hi] = dbCursor
            val offset = hi * SEGMENT_STRIDE
            hSegments[offset] = 0f
            hSegments[offset + 1] = y
            hSegments[offset + 2] = w
            hSegments[offset + 3] = y
            // The frequency-axis labels occupy the top strip; don't draw dB
            // numbers underneath them (based on the real font metrics, so this
            // also holds at large font scales).
            val labelBaseline = y - 2f * density
            if (labelBaseline - textAscent >= inset) {
                val text = dbText(dbCursor)
                hTexts[hi] = text
                hBases[hi] = labelBaseline
                hWidths[hi] = measure.measure(text)
            } else {
                hTexts[hi] = ""
                hBases[hi] = 0f
                hWidths[hi] = 0f
            }
            hi++
            dbCursor += dbStep
        }
        dbLabelX = dbX

        // Vertical frequency lines and axis labels. Tick label strings are
        // precomputed per analysis mode, so only the placement arrays are
        // rewritten here.
        val ticks = ticksFor(analysisMode, a4ReferenceHz)
        var tickCount = 0
        for (tick in ticks) {
            val freq = tick.frequencyHz
            if (freq >= map.minHz && freq <= map.maxHz) tickCount++
        }
        verticalXs = sized(verticalXs, tickCount)
        axisLabelTexts = sized(axisLabelTexts, tickCount)
        axisLabelXs = sized(axisLabelXs, tickCount)
        axisLabelWidths = sized(axisLabelWidths, tickCount)
        axisSubLabelTexts = sized(axisSubLabelTexts, tickCount)
        axisSubLabelWidths = sized(axisSubLabelWidths, tickCount)
        verticalSegments = sized(verticalSegments, tickCount * SEGMENT_STRIDE)
        val vxs = verticalXs
        val aTexts = axisLabelTexts
        val aXs = axisLabelXs
        val aWidths = axisLabelWidths
        val aSubTexts = axisSubLabelTexts
        val aSubWidths = axisSubLabelWidths
        val vSegments = verticalSegments
        var lastLabelRight = Float.NEGATIVE_INFINITY
        val minLabelGap = 8f * density
        var anySubLabel = false
        var vi = 0
        for (tick in ticks) {
            val freq = tick.frequencyHz
            if (freq < map.minHz || freq > map.maxHz) continue
            val x = map.frequencyToX(freq).coerceIn(0f, 1f) * w
            vxs[vi] = x
            val offset = vi * SEGMENT_STRIDE
            vSegments[offset] = x
            vSegments[offset + 1] = 0f
            vSegments[offset + 2] = x
            vSegments[offset + 3] = h
            // Short kHz labels keep the dense top-octave ticks readable on a
            // narrow screen; peak readouts still use the full formatHz text.
            val label = tick.label
            val subLabel = tick.subLabel
            val mainWidth = measure.measure(label)
            val subWidth = if (subLabel.isNotEmpty()) measureSub.measure(subLabel) else 0f
            // The wider of the two rows drives collision avoidance so the
            // note and its frequency never overlap neighboring ticks.
            val textWidth = maxOf(mainWidth, subWidth)
            val lx = (x + 2f * density).coerceAtMost((w - textWidth - 2f * density).coerceAtLeast(2f * density))
            if (lx >= lastLabelRight + minLabelGap) {
                aTexts[vi] = label
                aXs[vi] = lx
                aWidths[vi] = mainWidth
                aSubTexts[vi] = subLabel
                aSubWidths[vi] = subWidth
                lastLabelRight = lx + textWidth
                if (subLabel.isNotEmpty()) anySubLabel = true
            } else {
                aTexts[vi] = ""
                aXs[vi] = 0f
                aWidths[vi] = 0f
                aSubTexts[vi] = ""
                aSubWidths[vi] = 0f
            }
            vi++
        }
        axisBaseline = baseline
        axisSubBaseline = subBaseline
        topInset = inset
        hasSubLabels = anySubLabel && aSubTexts.size == aTexts.size

        // Peak labels must not collide with the dB or frequency-axis text.
        // Obstacles keep a grow-only capacity; only the first [obstacleCount]
        // entries are live.
        val capacity = hTexts.size + aTexts.size + aSubTexts.size
        if (obstacleLefts.size < capacity) {
            val newCapacity = maxOf(capacity, maxOf(OBSTACLE_INITIAL_CAPACITY, obstacleLefts.size * 2))
            obstacleLefts = FloatArray(newCapacity)
            obstacleTops = FloatArray(newCapacity)
            obstacleRights = FloatArray(newCapacity)
            obstacleBottoms = FloatArray(newCapacity)
        }
        val lefts = obstacleLefts
        val tops = obstacleTops
        val rights = obstacleRights
        val bottoms = obstacleBottoms
        var count = 0
        for (i in hTexts.indices) {
            val text = hTexts[i]
            if (text.isEmpty()) continue
            val labelBaseline = hBases[i]
            lefts[count] = dbX
            tops[count] = labelBaseline - textAscent
            rights[count] = dbX + hWidths[i]
            bottoms[count] = labelBaseline + textDescent
            count++
        }
        for (i in aTexts.indices) {
            val text = aTexts[i]
            if (text.isEmpty()) continue
            val lx = aXs[i]
            lefts[count] = lx
            tops[count] = baseline - textAscent
            rights[count] = lx + aWidths[i]
            bottoms[count] = baseline + textDescent
            count++
        }
        for (i in aSubTexts.indices) {
            val text = aSubTexts[i]
            if (text.isEmpty()) continue
            val lx = aXs[i]
            lefts[count] = lx
            tops[count] = subBaseline - subTextAscent
            rights[count] = lx + aSubWidths[i]
            bottoms[count] = subBaseline + subTextDescent
            count++
        }
        obstacleCount = count
    }

    /** Interned dB axis text for integer tick values (covers the supported -160..20 dB range). */
    private fun dbText(db: Float): String {
        val key = db.toInt()
        // Reject fractional values and -0.0, which format differently from 0.
        if (key.toFloat() == db && !(db == 0f && 1f / db < 0f)) {
            val index = key + DB_TEXT_CACHE_OFFSET
            if (index in dbTextCache.indices) {
                val cached = dbTextCache[index]
                if (cached != null) return cached
                val text = SpectrumAxisFormat.db(db)
                dbTextCache[index] = text
                return text
            }
        }
        return SpectrumAxisFormat.db(db)
    }

    private fun ticksFor(analysisMode: AnalysisMode, a4ReferenceHz: Float): Array<AxisTick> =
        when (analysisMode) {
            AnalysisMode.FFT -> FFT_TICKS
            AnalysisMode.THIRD_OCTAVE -> THIRD_OCTAVE_TICKS
            AnalysisMode.CQT -> cqtTicksFor(a4ReferenceHz)
        }

    /**
     * Constant-Q frequency-axis ticks use C note names tuned to [a4ReferenceHz]
     * (twelve-tone equal temperament). Only C notes are labelled, so the octave
     * markers stay readable on both log and linear frequency maps.
     */
    private fun cqtTicksFor(a4ReferenceHz: Float): Array<AxisTick> {
        val a4 = if (a4ReferenceHz.isFinite() && a4ReferenceHz > 0f) {
            a4ReferenceHz
        } else {
            DEFAULT_A4_REFERENCE_HZ
        }
        if (cqtTicksA4 == a4 && cqtTicks.isNotEmpty()) return cqtTicks
        cqtTicks = Array(CQT_NOTE_OCTAVES) { octave ->
            val midi = (octave + 1) * 12
            val freq = (a4 * 2.0.pow((midi - 69) / 12.0)).toFloat()
            AxisTick(freq, "C$octave", SpectrumAxisFormat.cqtHz(freq))
        }
        cqtTicksA4 = a4
        return cqtTicks
    }

    private fun sized(current: FloatArray, size: Int): FloatArray =
        if (current.size == size) current else FloatArray(size)

    private fun sized(current: Array<String>, size: Int): Array<String> =
        if (current.size == size) current else Array(size) { "" }

    private data class AxisTick(
        val frequencyHz: Float,
        val label: String,
        val subLabel: String = "",
    )

    companion object {
        private const val DEFAULT_A4_REFERENCE_HZ = 440f
        private val ZERO_MEASURER = TextMeasurer { 0f }
        private const val CQT_NOTE_OCTAVES = 12
        /** Four floats per line segment (x0, y0, x1, y1). */
        const val SEGMENT_STRIDE = 4
        private const val OBSTACLE_INITIAL_CAPACITY = 24
        private const val DB_TEXT_CACHE_OFFSET = 220
        private const val DB_TEXT_CACHE_SIZE = 280
        // FFT display ranges can now extend to Nyquist (48 kHz at 96 kHz, 96 kHz
        // at 192 kHz), so the tick set continues above the legacy 24 kHz edge.
        private val GRID_FREQUENCIES = intArrayOf(
            20, 30, 50, 70, 100, 200, 300, 500, 700, 1000, 2000, 3000, 5000, 7000, 10000, 20000, 24000,
            30000, 40000, 48000, 64000, 96000,
        )
        private val FFT_TICKS: Array<AxisTick> = Array(GRID_FREQUENCIES.size) { i ->
            val freq = GRID_FREQUENCIES[i].toFloat()
            AxisTick(freq, SpectrumAxisFormat.axisHz(freq))
        }
        private val THIRD_OCTAVE_TICKS: Array<AxisTick> =
            Array(ThirdOctave.NOMINAL_CENTERS_HZ.size) { i ->
                val freq = ThirdOctave.NOMINAL_CENTERS_HZ[i]
                AxisTick(freq, SpectrumAxisFormat.thirdOctaveHz(freq))
            }
    }
}
