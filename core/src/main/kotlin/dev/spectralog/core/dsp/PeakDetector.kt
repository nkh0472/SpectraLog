package dev.spectralog.core.dsp

import kotlin.math.max

data class SpectrumPeak(val bin: Int, val frequencyHz: Float, val db: Float)

object PeakDetector {
    fun findPeaks(
        frame: SpectrumFrame,
        minHz: Float = 0f,
        maxHz: Float = frame.sampleRate / 2f,
        maxPeaks: Int = 8,
        minDb: Float = frame.binsDb.minOrNull() ?: -140f,
    ): List<SpectrumPeak> {
        val db = frame.binsDb
        val n = db.size
        val range = frame.binsForRange(
            minHz.coerceAtLeast(0f),
            maxHz.coerceAtMost(frame.sampleRate / 2f),
        ) ?: return emptyList()
        val lo = range.first
        val hi = range.last
        if (hi - lo < 2) return emptyList()
        val candidates = ArrayList<SpectrumPeak>()
        for (b in max(1, lo + 1)..minOf(hi - 1, n - 2)) {
            val v = db[b]
            if (v >= minDb && v > db[b - 1] && v >= db[b + 1]) {
                candidates += SpectrumPeak(b, refineFrequency(frame, b), v)
            }
        }
        candidates.sortByDescending { it.db }
        if (candidates.size <= maxPeaks) return candidates
        return candidates.subList(0, maxPeaks)
    }

    /** Refine a bin peak with a parabolic interpolation over log magnitude. */
    fun refineFrequency(frame: SpectrumFrame, bin: Int): Float {
        if (frame.binFrequenciesHz != null) return frame.frequencyOfBin(bin)
        val db = frame.binsDb
        if (bin <= 0 || bin >= db.size - 1) return bin * frame.sampleRate.toFloat() / frame.fftSize
        val a = db[bin - 1]
        val b = db[bin]
        val c = db[bin + 1]
        val denom = a - 2f * b + c
        val delta = if (denom != 0f) 0.5f * (a - c) / denom else 0f
        return (bin + delta.coerceIn(-0.5f, 0.5f)) * frame.sampleRate.toFloat() / frame.fftSize
    }

    fun harmonicFrequencies(fundamentalHz: Float, maxHz: Float, maxCount: Int = 8): List<Float> {
        if (fundamentalHz <= 0f) return emptyList()
        val limit = (maxHz / fundamentalHz).toInt().coerceAtMost(maxCount)
        return (2..limit).map { it * fundamentalHz }
    }
}

object SpectrumStatistics {
    /** 20th percentile of in-band bins is a cheap, robust noise-floor indicator. */
    fun noiseFloorDb(frame: SpectrumFrame, minHz: Float = 40f, maxHz: Float = frame.sampleRate / 2f): Float {
        val range = frame.binsForRange(minHz, maxHz)
            ?: return frame.binsDb[frame.binForFrequency(minHz)]
        val lo = range.first
        val hi = range.last
        if (hi <= lo) return frame.binsDb[lo]
        val values = FloatArray(hi - lo + 1) { frame.binsDb[lo + it] }
        values.sort()
        return values[(values.size * 0.2f).toInt().coerceIn(0, values.size - 1)]
    }
}
