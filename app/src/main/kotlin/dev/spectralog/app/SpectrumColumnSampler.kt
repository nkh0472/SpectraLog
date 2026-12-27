package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectrumFrame
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Caches the per-column bin plan of [DisplayMap.dbForColumn] for a fixed map,
 * column count and analysis layout. Frequency conversion, binary searches and
 * band interpolation weights are computed once instead of on every live frame;
 * the per-column evaluation reproduces the exact same float operations, so the
 * plotted trace is bit-identical to the uncached mapping.
 */
internal class SpectrumColumnSampler {
    private var planMap: DisplayMap? = null
    private var planColumns = -1
    private var planUniform = false
    private var planFftSize = 0
    private var planSampleRate = 0
    private var planBinCount = -1
    private var planFreqs = FloatArray(0)
    private var planBinsDb: FloatArray? = null
    private var constantDb = 0f

    private var kind = IntArray(0)
    private var start = IntArray(0)
    private var end = IntArray(0)
    private var lower = IntArray(0)
    private var upper = IntArray(0)
    private var weight = FloatArray(0)

    /** Prepares the plan for [frame] drawn across [columns] columns with [map]. */
    fun prepare(map: DisplayMap, frame: SpectrumFrame, columns: Int) {
        planBinsDb = frame.binsDb
        val freqs = frame.binFrequenciesHz
        val samePlan = planMap == map &&
            planColumns == columns &&
            planUniform == (freqs == null) &&
            if (freqs == null) {
                planFftSize == frame.fftSize &&
                    planSampleRate == frame.sampleRate &&
                    planBinCount == frame.binCount
            } else {
                planFreqs.size == freqs.size &&
                    planFreqs.contentEquals(freqs) &&
                    planBinCount == frame.binCount
            }
        if (samePlan) return
        planMap = map
        planColumns = columns
        planUniform = freqs == null
        planFftSize = frame.fftSize
        planSampleRate = frame.sampleRate
        planBinCount = frame.binCount
        if (freqs != null) {
            if (planFreqs.size != freqs.size) planFreqs = FloatArray(freqs.size)
            freqs.copyInto(planFreqs)
        }
        build(map, frame, columns)
    }

    /** dB of [column]; [prepare] must have been called for the current frame. */
    fun columnDb(column: Int): Float {
        val bins = planBinsDb ?: return Float.NEGATIVE_INFINITY
        return when (kind[column]) {
            KIND_CONSTANT -> constantDb
            KIND_RANGE -> {
                var best = Float.NEGATIVE_INFINITY
                val b0 = start[column]
                val b1 = end[column]
                for (b in b0..b1) {
                    val value = bins[b]
                    if (value > best) best = value
                }
                best
            }
            else -> {
                val low = bins[lower[column]]
                val high = bins[upper[column]]
                low + (high - low) * weight[column]
            }
        }
    }

    private fun build(map: DisplayMap, frame: SpectrumFrame, columns: Int) {
        val size = columns.coerceAtLeast(0)
        if (kind.size < size) {
            kind = IntArray(size)
            start = IntArray(size)
            end = IntArray(size)
            lower = IntArray(size)
            upper = IntArray(size)
            weight = FloatArray(size)
        }
        if (columns <= 0) {
            constantDb = map.bottomDb
            return
        }
        val freqs = frame.binFrequenciesHz
        val scale = frame.fftSize.toFloat() / frame.sampleRate
        for (column in 0 until columns) {
            val x0 = column.toFloat() / columns
            val x1 = (column + 1).toFloat() / columns
            val f0 = map.xToFrequency(x0)
            val f1 = map.xToFrequency(x1)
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
                val endIndex = last - 1
                if (endIndex >= first) {
                    kind[column] = KIND_RANGE
                    start[column] = first
                    end[column] = endIndex
                } else {
                    // A narrow column between two band centres is interpolated
                    // in screen-x space, exactly like DisplayMap.dbForColumn.
                    val midX = (x0 + x1) / 2f
                    var lo = first - 1
                    var hi = first
                    if (lo < 0) {
                        lo = 0
                        hi = 1
                    }
                    if (hi >= freqs.size) {
                        lo = freqs.size - 2
                        hi = freqs.size - 1
                    }
                    val xLower = map.frequencyToX(freqs[lo])
                    val xUpper = map.frequencyToX(freqs[hi])
                    val t = if (xUpper > xLower) {
                        ((midX - xLower) / (xUpper - xLower)).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    kind[column] = KIND_INTERP
                    lower[column] = lo
                    upper[column] = hi
                    weight[column] = t
                }
            } else {
                var b0 = floor(f0 * scale).toInt()
                var b1 = ceil(f1 * scale).toInt() - 1
                if (b1 < b0) {
                    b0 = (f0 * scale).roundToInt()
                    b1 = b0
                }
                b0 = b0.coerceIn(0, frame.binCount - 1)
                b1 = b1.coerceIn(b0, frame.binCount - 1)
                kind[column] = KIND_RANGE
                start[column] = b0
                end[column] = b1
            }
        }
    }

    private companion object {
        const val KIND_CONSTANT = 0
        const val KIND_RANGE = 1
        const val KIND_INTERP = 2
    }
}
