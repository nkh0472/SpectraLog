package dev.spectralog.core.dsp

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Mapping between normalized screen coordinates (x 0..1 left-to-right,
 * y 0 top .. 1 bottom) and frequency / dB.
 */
data class DisplayMap(
    val logScale: Boolean = true,
    val minHz: Float = 20f,
    val maxHz: Float = 24000f,
    val topDb: Float = 0f,
    val bottomDb: Float = -120f,
) {
    init {
        require(maxHz > minHz) { "maxHz must exceed minHz" }
        require(topDb > bottomDb) { "topDb must exceed bottomDb" }
    }

    fun xToFrequency(x: Float): Float {
        val cx = x.coerceIn(0f, 1f)
        return if (logScale) {
            minHz * (maxHz / minHz).pow(cx)
        } else {
            minHz + (maxHz - minHz) * cx
        }
    }

    fun frequencyToX(freqHz: Float): Float {
        val x = if (logScale) {
            if (freqHz <= 0f) {
                Float.NEGATIVE_INFINITY
            } else {
                ln((freqHz / minHz).toDouble()) / ln((maxHz / minHz).toDouble())
            }
        } else {
            ((freqHz - minHz) / (maxHz - minHz)).toDouble()
        }
        return x.toFloat()
    }

    /** 0 = top of plot, 1 = bottom of plot. */
    fun dbToY(db: Float): Float = ((topDb - db) / (topDb - bottomDb)).coerceIn(0f, 1f)

    fun yToDb(y: Float): Float = topDb - y.coerceIn(0f, 1f) * (topDb - bottomDb)

    fun dbForColumn(frame: SpectrumFrame, column: Int, columns: Int): Float {
        if (columns <= 0) return bottomDb
        val x0 = column.toFloat() / columns
        val x1 = (column + 1).toFloat() / columns
        val f0 = xToFrequency(x0)
        val f1 = xToFrequency(x1)
        val freqs = frame.binFrequenciesHz
        if (freqs != null) {
            var first = 0
            var high = freqs.size
            while (first < high) {
                val mid = (first + high) ushr 1
                if (freqs[mid] < f0) first = mid + 1 else high = mid
            }
            var last = first
            high = freqs.size
            while (last < high) {
                val mid = (last + high) ushr 1
                if (freqs[mid] <= f1) last = mid + 1 else high = mid
            }
            val end = last - 1
            if (end >= first) {
                var best = Float.NEGATIVE_INFINITY
                for (b in first..end) {
                    if (frame.binsDb[b] > best) best = frame.binsDb[b]
                }
                return best
            }
            // A narrow column between two band centres is interpolated in
            // screen-x space. Band analysers have one value per 1/3-octave or
            // semitone band; repeating the nearest centre produced a staircase
            // spectrum. Interpolating keeps a continuous polyline and is also
            // correct for both linear and logarithmic frequency axes.
            val midX = (x0 + x1) / 2f
            val midF = xToFrequency(midX)
            var lower = first - 1
            var upper = first
            if (lower < 0) {
                lower = 0
                upper = 1
            }
            if (upper >= freqs.size) {
                lower = freqs.size - 2
                upper = freqs.size - 1
            }
            val xLower = frequencyToX(freqs[lower])
            val xUpper = frequencyToX(freqs[upper])
            val t = if (xUpper > xLower) {
                ((midX - xLower) / (xUpper - xLower)).coerceIn(0f, 1f)
            } else {
                0f
            }
            return frame.binsDb[lower] + (frame.binsDb[upper] - frame.binsDb[lower]) * t
        }
        val scale = frame.fftSize.toFloat() / frame.sampleRate
        var b0 = floor(f0 * scale).toInt()
        var b1 = ceil(f1 * scale).toInt() - 1
        if (b1 < b0) {
            b0 = (f0 * scale).roundToInt()
            b1 = b0
        }
        b0 = b0.coerceIn(0, frame.binCount - 1)
        b1 = b1.coerceIn(b0, frame.binCount - 1)
        var best = Float.NEGATIVE_INFINITY
        for (b in b0..b1) {
            if (frame.binsDb[b] > best) best = frame.binsDb[b]
        }
        return best
    }

    /** Normalized level 0..1 for a waterfall cell. */
    fun normalizedLevel(frame: SpectrumFrame, column: Int, columns: Int, floorDb: Float = bottomDb): Float {
        val db = dbForColumn(frame, column, columns)
        val span = topDb - floorDb
        if (span <= 0f) return 0f
        return ((db - floorDb) / span).coerceIn(0f, 1f)
    }
}
