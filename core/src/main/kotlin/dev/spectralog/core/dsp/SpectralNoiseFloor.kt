package dev.spectralog.core.dsp

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Effective noise bandwidth (ENBW) of [window] for an FFT of [fftSize]
 * samples, expressed in FFT bins:
 *
 *     ENBW_bins = fftSize * sum(w[n]^2) / (sum(w[n]))^2
 *
 * The coefficients are taken from [WindowFunction.create], so the value
 * belongs to the exact window that produced the frame. RECTANGULAR is exactly
 * 1 bin; for large FFT sizes VON_HANN is about 1.5, HAMMING about 1.36 and
 * BLACKMAN about 1.73 bins. Dividing a white-noise bin power sum by ENBW_bins
 * removes the window-dependent bandwidth inflation.
 *
 * @throws IllegalArgumentException when [fftSize] <= 1 or the window has no
 *   positive coherent gain.
 */
fun enbwBins(window: WindowFunction, fftSize: Int): Double {
    require(fftSize > 1) { "fftSize must be greater than 1, was $fftSize" }
    val coefficients = window.create(fftSize)
    var sum = 0.0
    var sumSquares = 0.0
    for (coefficient in coefficients) {
        val w = coefficient.toDouble()
        sum += w
        sumSquares += w * w
    }
    require(sum > 0.0) { "Window $window has zero coherent gain for fftSize=$fftSize" }
    return fftSize.toDouble() * sumSquares / (sum * sum)
}

/** Why [psdNoiseFloor] could not produce a PSD value for a frame. */
enum class PsdNoiseFloorReason {
    /** The frame is a band-based analysis (1/3-octave, CQT), not a uniform FFT. */
    NOT_UNIFORM_FFT,

    /** The uniform FFT frame has an FFT size of 1 or less. */
    INVALID_FFT_SIZE,

    /** No FFT bin centre lies in the requested range (including maxHz < minHz). */
    NO_BINS,

    /** In-band bins exist, but none of them is a finite dB value. */
    NO_FINITE_BINS,

    /** In-band bins are finite, but their linear power sums to zero. */
    ZERO_POWER,

    /** The in-band spectrum is tonal rather than broadband noise. */
    TONAL_SPECTRUM,
}

/**
 * Result of [psdNoiseFloor].
 *
 * @property dbfsPerHz One-sided PSD noise floor in dBFS/Hz, or null when the
 *   estimate is not [applicable].
 * @property applicable True only when [dbfsPerHz] holds a usable estimate.
 * @property reason Why the estimate is not applicable; null when applicable.
 * @property hint Explicit, user-presentable explanation of why the estimate is
 *   not applicable (for example a single-tone hint); null when applicable.
 * @property binCount Number of finite FFT bins that fed the estimate (or the
 *   diagnostics when the estimate was rejected).
 * @property enbwBins ENBW in bins for the supplied window and FFT size; 0.0
 *   for the early rejections that never reach the window calculation.
 * @property spectralFlatness Geometric mean / arithmetic mean of the in-band
 *   RMS bin powers, in 0..1; available for the tonal check and for rejected
 *   tonal spectra.
 * @property occupiedFraction Fraction of in-band bins within 20 dB of the
 *   strongest in-band bin; available for the tonal check and for rejected
 *   tonal spectra.
 */
data class PsdNoiseFloorResult(
    val dbfsPerHz: Float?,
    val applicable: Boolean,
    val reason: PsdNoiseFloorReason? = null,
    val hint: String? = null,
    val binCount: Int = 0,
    val enbwBins: Double = 0.0,
    val spectralFlatness: Float? = null,
    val occupiedFraction: Float? = null,
) {
    init {
        require(applicable == (dbfsPerHz != null)) {
            "dbfsPerHz must be present exactly when applicable is true"
        }
        if (applicable) {
            require(reason == null) { "An applicable PSD result must not carry a reason" }
        } else {
            require(reason != null) { "A not-applicable PSD result needs a reason" }
            require(!hint.isNullOrBlank()) { "A not-applicable PSD result needs a hint" }
        }
    }

    companion object {
        internal fun available(
            dbfsPerHz: Float,
            binCount: Int,
            enbwBins: Double,
            spectralFlatness: Float,
            occupiedFraction: Float,
        ): PsdNoiseFloorResult = PsdNoiseFloorResult(
            dbfsPerHz = dbfsPerHz,
            applicable = true,
            binCount = binCount,
            enbwBins = enbwBins,
            spectralFlatness = spectralFlatness,
            occupiedFraction = occupiedFraction,
        )

        internal fun unavailable(
            reason: PsdNoiseFloorReason,
            hint: String,
            binCount: Int = 0,
            enbwBins: Double = 0.0,
            spectralFlatness: Float? = null,
            occupiedFraction: Float? = null,
        ): PsdNoiseFloorResult = PsdNoiseFloorResult(
            dbfsPerHz = null,
            applicable = false,
            reason = reason,
            hint = hint,
            binCount = binCount,
            enbwBins = enbwBins,
            spectralFlatness = spectralFlatness,
            occupiedFraction = occupiedFraction,
        )
    }
}

/** A single FFT frame is rejected as tonal only below this spectral flatness. */
private const val TONAL_FLATNESS_THRESHOLD = 0.15f

/** ... and only when fewer than this fraction of in-band bins is near the peak. */
private const val TONAL_OCCUPIED_FRACTION_THRESHOLD = 0.5f

/** A bin counts as occupied when it is within this many dB of the in-band peak. */
private const val OCCUPIED_WITHIN_DB = 20.0

/**
 * Estimates a one-sided PSD noise floor in dBFS/Hz from a uniform FFT frame.
 *
 * [SpectrumFrame.binsDb] is amplitude-calibrated: a full-scale sine reads
 * 0 dBFS in its peak bin for every window. A bin's RMS power is therefore
 * `10^(binsDb / 10) / 2`. Over the FFT bins whose centre `k * fs / N` lies in
 * `[minHz, maxHz]` (inclusive), the estimate is
 *
 *     PSD = mean(10^(binsDb[k] / 10) / 2) / (ENBW_bins * fs / N)
 *     dbfsPerHz = 10 * log10(PSD)
 *
 * where `ENBW_bins * fs / N` is the window's effective noise bandwidth in Hz
 * (see [enbwBins]). For broadband white noise with per-sample variance
 * `sigma^2` the expected reading is `10 * log10(2 * sigma^2 / fs)` dBFS/Hz,
 * independent of FFT size and window. For a fixed underlying PSD (sample
 * variance proportional to the sample rate) the reading is also independent of
 * the sample rate; keeping the per-sample variance fixed while doubling `fs`
 * lowers the reading by 3.01 dB because the same power spans twice the
 * bandwidth. The same `/2` conversion is applied to every bin, including DC
 * and Nyquist. The default 40 Hz lower bound excludes the DC bin.
 *
 * The caller must pass the same [window] that [SpectrumAnalyzer] used to build
 * [frame]; a [SpectrumFrame] does not record its window.
 *
 * ## Not-applicable results and hints
 *
 * Instead of a number, the result can be not applicable (`applicable == false`,
 * `dbfsPerHz == null`, non-null [PsdNoiseFloorResult.reason] and an explicit
 * [PsdNoiseFloorResult.hint]):
 *
 * - `NOT_UNIFORM_FFT`: 1/3-octave and CQT frames have no uniform FFT bins.
 * - `INVALID_FFT_SIZE`: a uniform frame with `fftSize <= 1`.
 * - `NO_BINS`: no bin centre lies in `[minHz, maxHz]` (also for `maxHz < minHz`
 *   or NaN edges).
 * - `NO_FINITE_BINS`: every in-band bin is NaN or infinite, e.g. a frame whose
 *   silence is represented by `-Infinity` dB bins.
 * - `ZERO_POWER`: finite bins whose linear power underflows to zero.
 * - `TONAL_SPECTRUM`: the in-band spectrum is a single tone / line spectrum,
 *   not broadband noise.
 *
 * ## Single-tone guard
 *
 * A frame is rejected as tonal when BOTH of these hold over the finite in-band
 * bins:
 *
 * 1. spectral flatness (geometric mean / arithmetic mean of bin RMS powers) is
 *    below 0.15, and
 * 2. fewer than 50% of in-band bins are within 20 dB of the strongest in-band
 *    bin ("occupied" bins).
 *
 * The two conditions guard each other. A white-noise periodogram has
 * exponential bin statistics, so its expected flatness is about 0.56 and
 * roughly all bins are within 20 dB of the peak; a tone leaves flatness near
 * zero and occupies only its main-lobe bins (plus, for a non-bin-centred tone,
 * a few near-in sidelobes for low-sidelobe windows). Both diagnostics are
 * returned in [PsdNoiseFloorResult.spectralFlatness] and
 * [PsdNoiseFloorResult.occupiedFraction]. Ranges containing only a few bins
 * cannot be classified reliably; this is a broadband-vs-tonal guard, not a
 * general tone detector.
 *
 * ## Non-finite bins and silence
 *
 * NaN and infinite bins are ignored, and bins whose converted power is not
 * finite are ignored as well. [SpectrumAnalyzer] clamps amplitudes at its
 * `floorDb`, so an all-silent frame built by it still contains finite floor
 * bins and yields a finite, floor-limited PSD rather than an error. A frame
 * with no finite in-band bin (or zero total power) is reported as not
 * applicable instead of returning NaN or -Infinity.
 *
 * @param frame Uniform FFT frame (`frame.isUniformFft`); non-uniform frames
 *   return a not-applicable result instead of throwing.
 * @param window Window used when [frame] was produced.
 * @param minHz Inclusive lower band edge in Hz; default 40 Hz.
 * @param maxHz Inclusive upper band edge in Hz; default Nyquist.
 */
fun psdNoiseFloor(
    frame: SpectrumFrame,
    window: WindowFunction,
    minHz: Float = 40f,
    maxHz: Float = frame.sampleRate / 2f,
): PsdNoiseFloorResult {
    if (!frame.isUniformFft) {
        return PsdNoiseFloorResult.unavailable(
            PsdNoiseFloorReason.NOT_UNIFORM_FFT,
            "PSD noise floor is not applicable: it requires a uniform FFT spectrum; " +
                "${frame.analysisMode} frames are not supported.",
        )
    }
    if (frame.fftSize <= 1) {
        return PsdNoiseFloorResult.unavailable(
            PsdNoiseFloorReason.INVALID_FFT_SIZE,
            "PSD noise floor is not applicable: FFT size ${frame.fftSize} must be greater than 1.",
        )
    }
    val enbw = enbwBins(window, frame.fftSize)
    val range = fftBinRangeByCentre(frame, minHz, maxHz)
        ?: return PsdNoiseFloorResult.unavailable(
            PsdNoiseFloorReason.NO_BINS,
            "PSD noise floor is not applicable: no FFT bin centre lies between $minHz and $maxHz Hz.",
            enbwBins = enbw,
        )

    val powers = ArrayList<Double>(range.last - range.first + 1)
    var total = 0.0
    var logSum = 0.0
    var peak = 0.0
    for (bin in range) {
        val db = frame.binsDb[bin]
        if (!db.isFinite()) continue
        val power = 0.5 * 10.0.pow(db / 10.0)
        if (!power.isFinite()) continue
        powers.add(power)
        total += power
        logSum += if (power > 0.0) ln(power) else Double.NEGATIVE_INFINITY
        if (power > peak) peak = power
    }
    val count = powers.size
    if (count == 0) {
        return PsdNoiseFloorResult.unavailable(
            PsdNoiseFloorReason.NO_FINITE_BINS,
            "PSD noise floor is not applicable: no finite FFT bins lie between $minHz and $maxHz Hz.",
            binCount = 0,
            enbwBins = enbw,
        )
    }
    if (!(total > 0.0)) {
        return PsdNoiseFloorResult.unavailable(
            PsdNoiseFloorReason.ZERO_POWER,
            "PSD noise floor is not applicable: in-band FFT bins between $minHz and $maxHz Hz carry zero power.",
            binCount = count,
            enbwBins = enbw,
        )
    }

    val arithmeticMean = total / count
    val geometricMean = exp(logSum / count)
    val spectralFlatness = (geometricMean / arithmeticMean).coerceIn(0.0, 1.0).toFloat()

    val occupancyThreshold = peak * 10.0.pow(-OCCUPIED_WITHIN_DB / 10.0)
    var occupied = 0
    for (power in powers) {
        if (power >= occupancyThreshold) occupied++
    }
    val occupiedFraction = (occupied.toDouble() / count).toFloat()

    if (spectralFlatness < TONAL_FLATNESS_THRESHOLD &&
        occupiedFraction < TONAL_OCCUPIED_FRACTION_THRESHOLD
    ) {
        return PsdNoiseFloorResult.unavailable(
            PsdNoiseFloorReason.TONAL_SPECTRUM,
            "PSD noise floor is not applicable: the in-band spectrum is tonal " +
                "(a single tone or line spectrum, not broadband noise).",
            binCount = count,
            enbwBins = enbw,
            spectralFlatness = spectralFlatness,
            occupiedFraction = occupiedFraction,
        )
    }

    val binWidthHz = frame.sampleRate.toDouble() / frame.fftSize
    val psd = arithmeticMean / (enbw * binWidthHz)
    val dbfsPerHz = (10.0 * log10(psd)).toFloat()
    if (!dbfsPerHz.isFinite()) {
        return PsdNoiseFloorResult.unavailable(
            PsdNoiseFloorReason.ZERO_POWER,
            "PSD noise floor is not applicable: the in-band PSD is not finite for $minHz to $maxHz Hz.",
            binCount = count,
            enbwBins = enbw,
            spectralFlatness = spectralFlatness,
            occupiedFraction = occupiedFraction,
        )
    }
    return PsdNoiseFloorResult.available(
        dbfsPerHz = dbfsPerHz,
        binCount = count,
        enbwBins = enbw,
        spectralFlatness = spectralFlatness,
        occupiedFraction = occupiedFraction,
    )
}

/**
 * Inclusive range of uniform-FFT bin indices whose centre `k * fs / N` lies in
 * `[minHz, maxHz]`, or null when there is none.
 *
 * Unlike [SpectrumFrame.binsForRange], the uniform-FFT mapping here is also
 * centre-based: a range such as 40 Hz..Nyquist does not pull in the DC bin and
 * the upper end never goes past the Nyquist bin. Indices are limited to the
 * available `0 until binCount` entries and to `0..N/2`. NaN edges, reversed
 * ranges and ranges outside the spectrum return null.
 */
internal fun fftBinRangeByCentre(frame: SpectrumFrame, minHz: Float, maxHz: Float): IntRange? {
    if (!frame.isUniformFft) return null
    if (minHz.isNaN() || maxHz.isNaN() || maxHz < minHz) return null
    val fftSize = frame.fftSize
    val sampleRate = frame.sampleRate
    if (fftSize <= 0 || sampleRate <= 0) return null
    val lastBin = minOf(fftSize / 2, frame.binCount - 1)
    if (lastBin < 0) return null
    val binWidthHz = sampleRate.toDouble() / fftSize
    val firstCandidate = ceil(minHz.toDouble() / binWidthHz)
    val lastCandidate = floor(maxHz.toDouble() / binWidthHz)
    if (lastCandidate < 0.0 || firstCandidate > lastBin.toDouble()) return null
    val first = max(0.0, firstCandidate).toInt()
    val last = min(lastBin.toDouble(), lastCandidate).toInt()
    return if (first <= last) first..last else null
}
