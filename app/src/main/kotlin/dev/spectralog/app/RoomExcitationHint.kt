package dev.spectralog.app

import dev.spectralog.core.acoustics.RoomModeResult

/**
 * Heuristic, non-blocking hint shown when a completed room-mode measurement found
 * few/no modes and the low-frequency part of the averaged spectrum is much weaker
 * than the upper part of the search band.
 *
 * Rationale: a phone speaker typically reproduces ~200–300 Hz but almost nothing
 * below 200 Hz, so the averaged spectrum has energy in [UPPER_BAND_MIN_HZ] but sits
 * near the noise floor in [LOW_BAND_MIN_HZ]..[LOW_BAND_MAX_HZ]. Comparing the median
 * level of the two bands is independent of absolute microphone gain and of how many
 * segments were averaged. The threshold is deliberately conservative (6 dB deficit
 * with at most one detected mode) and the hint never changes or blocks the result.
 */
object RoomExcitationHint {
    const val LOW_BAND_MIN_HZ = 20f
    const val LOW_BAND_MAX_HZ = 120f
    const val UPPER_BAND_MIN_HZ = 120f
    const val UPPER_BAND_MAX_HZ = 300f

    /** At most this many detected modes still counts as "few/no modes". */
    const val MAX_MODES_FOR_HINT = 1

    /** Low-band median must be at least this many dB below the upper-band median. */
    const val BAND_DEFICIT_DB = 6f

    /** True when the result has at most [MAX_MODES_FOR_HINT] modes and weak low-band energy. */
    fun shouldHint(result: RoomModeResult?): Boolean {
        if (result == null || result.segmentCount <= 0) return false
        if (result.modeCount > MAX_MODES_FOR_HINT) return false
        return lowBandWeakerThanUpperBand(result)
    }

    /**
     * True when the median level of 20–120 Hz is more than [BAND_DEFICIT_DB] below
     * the median level of 120–300 Hz. Missing bins or an unusable bin width yield false.
     */
    fun lowBandWeakerThanUpperBand(result: RoomModeResult): Boolean {
        val spectrum = result.averagedSpectrumDb
        val binWidth = result.binWidthHz
        if (spectrum.isEmpty() || !binWidth.isFinite() || binWidth <= 0f) return false
        val low = bandMedianDb(spectrum, binWidth, LOW_BAND_MIN_HZ, LOW_BAND_MAX_HZ) ?: return false
        val upper = bandMedianDb(spectrum, binWidth, UPPER_BAND_MIN_HZ, UPPER_BAND_MAX_HZ) ?: return false
        return (low - upper) < -BAND_DEFICIT_DB
    }

    /** Median of finite spectrum bins whose centre lies inside [minHz, maxHz], or null. */
    fun bandMedianDb(
        spectrum: FloatArray,
        binWidthHz: Float,
        minHz: Float,
        maxHz: Float,
    ): Float? {
        if (spectrum.isEmpty() || !binWidthHz.isFinite() || binWidthHz <= 0f) return null
        val first = (minHz / binWidthHz).toInt().coerceAtLeast(0)
        val last = (maxHz / binWidthHz).toInt().coerceAtMost(spectrum.size - 1)
        if (last < first) return null
        val values = ArrayList<Float>(last - first + 1)
        for (i in first..last) {
            val v = spectrum[i]
            if (v.isFinite()) values.add(v)
        }
        if (values.isEmpty()) return null
        values.sort()
        val mid = values.size / 2
        return if (values.size % 2 == 1) values[mid] else (values[mid - 1] + values[mid]) / 2f
    }
}
