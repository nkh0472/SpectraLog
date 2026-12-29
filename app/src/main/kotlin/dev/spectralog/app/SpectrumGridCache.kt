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
 */
internal class SpectrumGridCache {
    /** Measures text width with the axis label paint; set once by the host view. */
    var measureText: ((String) -> Float)? = null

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
    private var keyAnalysisMode: AnalysisMode? = null
    private var keyA4ReferenceHz = Float.NaN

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
    ) {
        if (keyMap == map && keyWidth == width && keyHeight == height &&
            keyDensity == density && keyAscent == textAscent && keyDescent == textDescent &&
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
        keyAnalysisMode = analysisMode
        keyA4ReferenceHz = a4ReferenceHz
        rebuild(map, width, height, density, textAscent, textDescent, analysisMode, a4ReferenceHz)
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
    ) {
        val measure = measureText ?: { 0f }
        val w = width.toFloat()
        val h = height.toFloat()
        // The frequency-axis labels sit at the top of the plot. Keep their top
        // 2 dp below the edge so large font scales (e.g. 200%) are not clipped,
        // while preserving the historical 12 dp baseline at normal font scales.
        val baseline = maxOf(12f * density, 2f * density + textAscent)
        val inset = baseline + textDescent + 2f * density

        // Horizontal dB lines and labels, kept in the same interleaved draw
        // order as the original onDraw implementation.
        val spanDb = map.topDb - map.bottomDb
        val dbStep = if (spanDb <= 60f) 10f else if (spanDb <= 100f) 20f else 30f
        val ys = ArrayList<Float>()
        val dbTexts = ArrayList<String>()
        val dbBases = ArrayList<Float>()
        val dbWidths = ArrayList<Float>()
        val dbDbs = ArrayList<Float>()
        val dbX = 4f * density
        var db = ceil(map.bottomDb / dbStep) * dbStep
        while (db <= map.topDb) {
            val y = map.dbToY(db) * h
            ys.add(y)
            dbDbs.add(db)
            // The frequency-axis labels occupy the top strip; don't draw dB
            // numbers underneath them (based on the real font metrics, so this
            // also holds at large font scales).
            val labelBaseline = y - 2f * density
            if (labelBaseline - textAscent >= inset) {
                val text = SpectrumAxisFormat.db(db)
                dbTexts.add(text)
                dbBases.add(labelBaseline)
                dbWidths.add(measure(text))
            } else {
                dbTexts.add("")
                dbBases.add(0f)
                dbWidths.add(0f)
            }
            db += dbStep
        }
        horizontalYs = ys.toFloatArray()
        dbLabelTexts = dbTexts.toTypedArray()
        dbLabelBaselines = dbBases.toFloatArray()
        dbLabelWidths = dbWidths.toFloatArray()
        dbLabelDbs = dbDbs.toFloatArray()
        dbLabelX = dbX

        // Vertical frequency lines and axis labels.
        val xs = ArrayList<Float>()
        val axisTexts = ArrayList<String>()
        val axisXs = ArrayList<Float>()
        val axisWidths = ArrayList<Float>()
        var lastLabelRight = Float.NEGATIVE_INFINITY
        val minLabelGap = 8f * density
        for (tick in axisTicks(analysisMode, a4ReferenceHz)) {
            val freq = tick.frequencyHz
            if (freq < map.minHz || freq > map.maxHz) continue
            val x = map.frequencyToX(freq).coerceIn(0f, 1f) * w
            xs.add(x)
            // Short kHz labels keep the dense top-octave ticks readable on a
            // narrow screen; peak readouts still use the full formatHz text.
            val label = tick.label
            val textWidth = measure(label)
            val lx = (x + 2f * density).coerceAtMost((w - textWidth - 2f * density).coerceAtLeast(2f * density))
            if (lx >= lastLabelRight + minLabelGap) {
                axisTexts.add(label)
                axisXs.add(lx)
                axisWidths.add(textWidth)
                lastLabelRight = lx + textWidth
            } else {
                axisTexts.add("")
                axisXs.add(0f)
                axisWidths.add(0f)
            }
        }
        verticalXs = xs.toFloatArray()
        axisLabelTexts = axisTexts.toTypedArray()
        axisLabelXs = axisXs.toFloatArray()
        axisLabelWidths = axisWidths.toFloatArray()

        axisBaseline = baseline
        topInset = inset

        // Peak labels must not collide with the dB or frequency-axis text.
        val capacity = dbLabelTexts.size + axisLabelTexts.size
        val lefts = FloatArray(capacity)
        val tops = FloatArray(capacity)
        val rights = FloatArray(capacity)
        val bottoms = FloatArray(capacity)
        var count = 0
        for (i in dbLabelTexts.indices) {
            val text = dbLabelTexts[i]
            if (text.isEmpty()) continue
            val labelBaseline = dbLabelBaselines[i]
            lefts[count] = dbX
            tops[count] = labelBaseline - textAscent
            rights[count] = dbX + dbLabelWidths[i]
            bottoms[count] = labelBaseline + textDescent
            count++
        }
        for (i in axisLabelTexts.indices) {
            val text = axisLabelTexts[i]
            if (text.isEmpty()) continue
            val lx = axisLabelXs[i]
            lefts[count] = lx
            tops[count] = baseline - textAscent
            rights[count] = lx + axisLabelWidths[i]
            bottoms[count] = baseline + textDescent
            count++
        }
        obstacleLefts = lefts
        obstacleTops = tops
        obstacleRights = rights
        obstacleBottoms = bottoms
        obstacleCount = count
    }

    private fun axisTicks(analysisMode: AnalysisMode, a4ReferenceHz: Float): List<AxisTick> =
        when (analysisMode) {
            AnalysisMode.FFT -> GRID_FREQUENCIES.map { freq ->
                AxisTick(freq.toFloat(), SpectrumAxisFormat.axisHz(freq.toFloat()))
            }
            AnalysisMode.THIRD_OCTAVE -> ThirdOctave.NOMINAL_CENTERS_HZ.map { freq ->
                AxisTick(freq, SpectrumAxisFormat.thirdOctaveHz(freq))
            }
            AnalysisMode.CQT -> cqtNoteTicks(a4ReferenceHz)
        }

    /**
     * Constant-Q frequency-axis ticks use C note names tuned to [a4ReferenceHz]
     * (twelve-tone equal temperament). Only C notes are labelled, so the octave
     * markers stay readable on both log and linear frequency maps.
     */
    private fun cqtNoteTicks(a4ReferenceHz: Float): List<AxisTick> {
        val a4 = if (a4ReferenceHz.isFinite() && a4ReferenceHz > 0f) {
            a4ReferenceHz
        } else {
            DEFAULT_A4_REFERENCE_HZ
        }
        val ticks = ArrayList<AxisTick>(CQT_NOTE_OCTAVES)
        for (octave in 0 until CQT_NOTE_OCTAVES) {
            val midi = (octave + 1) * 12
            val freq = (a4 * 2.0.pow((midi - 69) / 12.0)).toFloat()
            ticks.add(AxisTick(freq, "C$octave"))
        }
        return ticks
    }

    private data class AxisTick(val frequencyHz: Float, val label: String)

    companion object {
        private const val DEFAULT_A4_REFERENCE_HZ = 440f
        private const val CQT_NOTE_OCTAVES = 12
        private val GRID_FREQUENCIES = intArrayOf(
            20, 30, 50, 70, 100, 200, 300, 500, 700, 1000, 2000, 3000, 5000, 7000, 10000, 20000, 24000,
        )
    }
}
