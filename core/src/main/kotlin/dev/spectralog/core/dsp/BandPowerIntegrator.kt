package dev.spectralog.core.dsp

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * One band's FFT-integrated level from [BandPowerIntegrator].
 *
 * @property centerHz Nominal centre frequency of the band. For
 *   [BandPowerIntegrator.thirdOctaveBands] this is the nominal 1/3-octave
 *   centre; for a custom band it is the geometric mean of the two positive
 *   edges (or the arithmetic mean when an edge is not positive).
 * @property minHz Lower band edge in Hz, inclusive.
 * @property maxHz Upper band edge in Hz, inclusive. The 1/3-octave helper
 *   clips this to Nyquist.
 * @property dbfs Band-integrated RMS level in dBFS, or null when the band has
 *   no eligible FFT bin (no bin centre inside the edges, every in-band bin
 *   non-finite, or zero total power). A full-scale sine whose main lobe lies
 *   inside the band reads about -3.01 dBFS, not 0 dBFS.
 * @property binCount Number of finite FFT bins whose centres fall inside
 *   `[minHz, maxHz]`; 0 when there is no such bin.
 */
data class BandLevel(
    val centerHz: Float,
    val minHz: Float,
    val maxHz: Float,
    val dbfs: Float?,
    val binCount: Int,
) {
    /** True when the band contained usable FFT bins and produced a level. */
    val hasLevel: Boolean get() = dbfs != null
}

/**
 * Integrates uniform-FFT bin power over frequency bands with window ENBW
 * normalization.
 *
 * ## Definition
 *
 * `SpectrumFrame.binsDb` from [SpectrumAnalyzer] is amplitude-calibrated: a
 * full-scale sine reads 0 dBFS in its peak bin for every window. The RMS power
 * represented by a bin is `10^(binsDb/10) / 2`. For a band, every FFT bin whose
 * centre `k * fs / N` lies inside `[minHz, maxHz]` (inclusive) is summed and
 * the window's effective noise bandwidth is removed:
 *
 *     level_dBFS = 10 * log10( (sum(10^(binsDb[k]/10) / 2)) / ENBW_bins )
 *
 * with `ENBW_bins = enbwBins(window, N)`. Dividing the summed bin power by ENBW
 * matches the sine calibration: a full-scale sine whose main lobe is inside the
 * band integrates to an RMS power of `1/2`, i.e. **-3.01 dBFS**; a half-scale
 * sine reads -9.03 dBFS. For broadband white noise with per-sample variance
 * `sigma^2` the expected level is `10 * log10(2 * sigma^2 * W / fs)` for a band
 * of width `W` Hz, independent of FFT size and window; with a fixed underlying
 * PSD it is also independent of sample rate. (Keeping the same per-sample
 * variance while doubling `fs` lowers the level by 3.01 dB because the same
 * power spans twice the bandwidth.)
 *
 * ## Differences from the existing RBJ filter method
 *
 * [BandSpectrumAnalyzer] / [ThirdOctave] filter the time-domain signal with
 * RBJ band-passes and report amplitude-style dBFS: a full-scale sine at a band
 * centre reads 0 dBFS. This integrator reports RMS power dBFS, so the same
 * sine reads 3.01 dB lower and comparisons must account for that offset. In
 * addition:
 *
 * - frequency selectivity is hard bin-centre inclusion rather than a Q-shaped
 *   filter skirt; a tone straddling an edge loses the energy outside the band,
 *   and no leakage correction beyond the ENBW division is applied;
 * - the input is one FFT frame with no time smoothing, whereas the RBJ
 *   analyser smooths each band with a filter-dependent time constant over the
 *   frame's hop;
 * - bins clamped at the analyzer's amplitude floor contribute their floor
 *   power, so a silent frame reads a finite floor-limited level rather than
 *   -Infinity.
 *
 * The RBJ analyzer and any UI/CSV presentation are deliberately left untouched:
 * this object only computes FFT-integrated levels alongside them. The caller
 * must pass the same [WindowFunction] that produced [frame]; a [SpectrumFrame]
 * does not record its window.
 */
object BandPowerIntegrator {
    /**
     * Integrates FFT bin power over the custom band `[minHz, maxHz]`.
     *
     * Bins are selected by centre frequency, inclusive of both edges. A band
     * with no bin centre in range (including `maxHz < minHz`, NaN edges, or a
     * band above Nyquist) yields `dbfs == null` and `binCount == 0` rather
     * than throwing; `dbfs` is also null when the in-band bins carry zero
     * total power.
     *
     * @throws IllegalArgumentException if [frame] is not a uniform FFT frame
     *   or its FFT size is at most 1.
     */
    fun integrateBand(
        frame: SpectrumFrame,
        window: WindowFunction,
        minHz: Float,
        maxHz: Float,
    ): BandLevel {
        requireUniformFft(frame)
        val enbw = enbwBins(window, frame.fftSize)
        val centerHz = if (minHz > 0f && maxHz > 0f) {
            sqrt(minHz.toDouble() * maxHz.toDouble()).toFloat()
        } else {
            (minHz + maxHz) / 2f
        }
        return integrate(frame, enbw, centerHz, minHz, maxHz)
    }

    /**
     * One band per [ThirdOctave.NOMINAL_CENTERS_HZ] entry up to [maxCenterHz].
     *
     * Edges are `centre * 2^(-1/6)` and `centre * 2^(+1/6)`, with the upper
     * edge clipped to Nyquist. The default [maxCenterHz] is
     * `min(20000 Hz, 0.45 * fs)`, the same centre set as [ThirdOctave.create]
     * and [ThirdOctave.centerFrequencies], so these bands line up one-to-one
     * with the existing RBJ 1/3-octave frames. A nominal centre whose lower
     * edge is at or above Nyquist is skipped even when [maxCenterHz] is raised.
     *
     * @throws IllegalArgumentException if [frame] is not a uniform FFT frame
     *   or its FFT size is at most 1.
     */
    fun thirdOctaveBands(
        frame: SpectrumFrame,
        window: WindowFunction,
        maxCenterHz: Float = minOf(20000f, 0.45f * frame.sampleRate),
    ): List<BandLevel> {
        requireUniformFft(frame)
        val enbw = enbwBins(window, frame.fftSize)
        val nyquistHz = frame.sampleRate / 2f
        val lowFactor = 2.0.pow(-1.0 / 6.0)
        val highFactor = 2.0.pow(1.0 / 6.0)
        val bands = ArrayList<BandLevel>(ThirdOctave.NOMINAL_CENTERS_HZ.size)
        for (center in ThirdOctave.NOMINAL_CENTERS_HZ) {
            if (center > maxCenterHz) continue
            val lowEdge = center.toDouble() * lowFactor
            if (lowEdge >= nyquistHz) continue
            val minHz = lowEdge.toFloat()
            val maxHz = minOf((center.toDouble() * highFactor).toFloat(), nyquistHz)
            bands.add(integrate(frame, enbw, center, minHz, maxHz))
        }
        return bands
    }

    private fun requireUniformFft(frame: SpectrumFrame) {
        require(frame.isUniformFft) {
            "Band integration requires a uniform FFT frame; ${frame.analysisMode} frames are not supported"
        }
        require(frame.fftSize > 1) {
            "Band integration requires fftSize > 1, was ${frame.fftSize}"
        }
    }

    private fun integrate(
        frame: SpectrumFrame,
        enbw: Double,
        centerHz: Float,
        minHz: Float,
        maxHz: Float,
    ): BandLevel {
        val range = fftBinRangeByCentre(frame, minHz, maxHz)
            ?: return BandLevel(centerHz, minHz, maxHz, dbfs = null, binCount = 0)
        var sumRmsPower = 0.0
        var binCount = 0
        for (bin in range) {
            val db = frame.binsDb[bin]
            if (!db.isFinite()) continue
            val rmsPower = 0.5 * 10.0.pow(db / 10.0)
            if (!rmsPower.isFinite()) continue
            sumRmsPower += rmsPower
            binCount++
        }
        if (binCount == 0) {
            return BandLevel(centerHz, minHz, maxHz, dbfs = null, binCount = 0)
        }
        val normalizedPower = sumRmsPower / enbw
        if (!(normalizedPower > 0.0)) {
            return BandLevel(centerHz, minHz, maxHz, dbfs = null, binCount = binCount)
        }
        val dbfs = (10.0 * log10(normalizedPower)).toFloat()
        if (!dbfs.isFinite()) {
            return BandLevel(centerHz, minHz, maxHz, dbfs = null, binCount = binCount)
        }
        return BandLevel(centerHz, minHz, maxHz, dbfs, binCount)
    }
}
