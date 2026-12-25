package dev.spectralog.core.dsp

import kotlin.math.abs

/**
 * Robust descriptive statistics of the finite in-band spectrum bins, in dB.
 *
 * Percentiles use the same lower-index rule as [SpectrumStatistics.noiseFloorDb]:
 * sort ascending and take index `floor(n * p)` clamped to `0 until n`. Thus
 * [p20Db] matches the existing 20th-percentile noise floor for the same bin
 * set, [p50Db] is the element at index `floor(n / 2)` (not an interpolated
 * average) and [p90Db] is the element at `floor(0.9 * n)`. [madDb] is the raw
 * median absolute deviation in dB, `median(|x - median(x)|)`, using the same
 * median definition; it is not scaled by 1.4826.
 *
 * @property p10Db 10th percentile in dB.
 * @property p20Db 20th percentile in dB (existing noise-floor convention).
 * @property p50Db 50th percentile in dB.
 * @property p90Db 90th percentile in dB.
 * @property madDb Median absolute deviation in dB.
 * @property count Number of finite in-band bins used.
 */
data class RobustNoiseFloorStats(
    val p10Db: Float,
    val p20Db: Float,
    val p50Db: Float,
    val p90Db: Float,
    val madDb: Float,
    val count: Int,
) {
    /** Alias for [p50Db]. */
    val medianDb: Float get() = p50Db
}

/**
 * Computes [RobustNoiseFloorStats] over the frame's in-band bins.
 *
 * Bin membership is centre-based for uniform FFT frames: a bin is in band when
 * its centre `k * fs / N` lies in `[minHz, maxHz]` (inclusive), matching
 * [psdNoiseFloor] and [BandPowerIntegrator]. Non-uniform frames (1/3-octave,
 * CQT) use their supplied bin centre frequencies. Note that
 * [SpectrumStatistics.noiseFloorDb] keeps the uniform-FFT truncated mapping of
 * [SpectrumFrame.binsForRange] (which can pull in the DC bin for a 40 Hz lower
 * bound), so its bin set, and therefore its value, may differ slightly at the
 * band edges from [p20Db].
 *
 * Non-finite bins (NaN, positive or negative infinity) are excluded. The
 * result is null when no finite in-band bin remains, including empty, NaN,
 * reversed or out-of-spectrum ranges. The frame's arrays are never mutated:
 * values are copied before sorting. [SpectrumStatistics] itself is untouched.
 *
 * @param frame Any [SpectrumFrame]; both uniform FFT and band-based frames are
 *   supported.
 * @param minHz Inclusive lower band edge in Hz; default 40 Hz.
 * @param maxHz Inclusive upper band edge in Hz; default Nyquist.
 */
fun robustNoiseFloorStats(
    frame: SpectrumFrame,
    minHz: Float = 40f,
    maxHz: Float = frame.sampleRate / 2f,
): RobustNoiseFloorStats? {
    if (minHz.isNaN() || maxHz.isNaN() || maxHz < minHz) return null
    val values: FloatArray
    if (frame.isUniformFft) {
        val range = fftBinRangeByCentre(frame, minHz, maxHz) ?: return null
        val finite = FloatArray(range.last - range.first + 1)
        var count = 0
        for (bin in range) {
            val value = frame.binsDb[bin]
            if (value.isFinite()) finite[count++] = value
        }
        values = finite.copyOf(count)
    } else {
        val frequencies = frame.binFrequenciesHz ?: return null
        val finite = FloatArray(frame.binCount)
        var count = 0
        for (i in 0 until frame.binCount) {
            val frequency = frequencies[i]
            if (frequency >= minHz && frequency <= maxHz) {
                val value = frame.binsDb[i]
                if (value.isFinite()) finite[count++] = value
            }
        }
        values = finite.copyOf(count)
    }
    if (values.isEmpty()) return null

    values.sort()
    val p10 = percentile(values, 0.10)
    val p20 = percentile(values, 0.20)
    val p50 = percentile(values, 0.50)
    val p90 = percentile(values, 0.90)
    val deviations = FloatArray(values.size) { abs(values[it] - p50) }
    deviations.sort()
    val mad = percentile(deviations, 0.50)
    return RobustNoiseFloorStats(
        p10Db = p10,
        p20Db = p20,
        p50Db = p50,
        p90Db = p90,
        madDb = mad,
        count = values.size,
    )
}

/** Lower-index percentile rule: index `floor(n * fraction)`, clamped to `0 until n`. */
private fun percentile(sorted: FloatArray, fraction: Double): Float =
    sorted[(sorted.size * fraction).toInt().coerceIn(0, sorted.size - 1)]
