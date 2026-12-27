package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Outcome category of a [PitchDetector] analysis. */
enum class PitchStatus {
    /** A pitch was estimated with confidence at or above [PitchDetector.OK_CONFIDENCE_THRESHOLD]. */
    OK,

    /**
     * A pitch estimate exists but is not reliable enough to present as a
     * confident tuner reading (noise, non-monophonic mixture, unstable frame
     * envelope, ambiguous fundamental, ...).
     */
    LOW_CONFIDENCE,

    /**
     * A pitch estimate exists but confidence was not computed because the
     * caller opted out (e.g. the spectrum tuner readout with its confidence
     * option off). Callers must not present or gate on `confidence` for this
     * status.
     */
    ESTIMATE,

    /** No usable pitch estimate: silence, a frame that is too short, or out of range. */
    NOT_APPLICABLE,
}

/**
 * Result of a monophonic pitch analysis.
 *
 * [frequencyHz] is null exactly when [status] is [PitchStatus.NOT_APPLICABLE].
 * [noteName], [midiNote] and [centsOffset] are derived from [frequencyHz] using
 * twelve-tone equal temperament with A4 = 440 Hz, so they always agree with the
 * reported frequency. A `LOW_CONFIDENCE` result still carries its estimate;
 * callers must surface the status instead of presenting it as a confident
 * tuner reading. An `ESTIMATE` result carries a frequency estimate without a
 * computed confidence (its [confidence] is 0).
 *
 * Sign convention for [centsOffset]: positive means the estimated frequency is
 * above the nearest equal-tempered note (sharp), negative means below (flat);
 * the value always lies in -50..+50 cents.
 */
data class PitchResult(
    val frequencyHz: Float?,
    /** 0..1; 0 for [PitchStatus.NOT_APPLICABLE] and [PitchStatus.ESTIMATE]. */
    val confidence: Float,
    val status: PitchStatus,
) {
    init {
        require(confidence.isFinite() && confidence in 0f..1f) {
            "confidence must be finite and in 0..1, was $confidence"
        }
        require((status == PitchStatus.NOT_APPLICABLE) == (frequencyHz == null)) {
            "frequencyHz must be null exactly when status is NOT_APPLICABLE"
        }
        if (frequencyHz != null) {
            require(frequencyHz.isFinite() && frequencyHz > 0f) {
                "frequencyHz must be finite and positive, was $frequencyHz"
            }
        }
    }

    /** MIDI note number of the nearest equal-tempered note (A4 = 69), or null. */
    val midiNote: Int?
        get() = frequencyHz?.let { PitchDetector.midiNoteNumber(it) }

    /** Scientific pitch notation of the nearest note, e.g. `"A4"`, or null. */
    val noteName: String?
        get() = midiNote?.let { PitchDetector.noteName(it) }

    /** Cents from the nearest equal-tempered note (positive = sharp), or null. */
    val centsOffset: Float?
        get() = frequencyHz?.let { PitchDetector.centsOffset(it) }

    /** True when a frequency estimate is present (including low-confidence ones). */
    val hasPitch: Boolean
        get() = frequencyHz != null

    companion object {
        /** Shared result for frames without a usable pitch estimate. */
        val NOT_APPLICABLE = PitchResult(null, 0f, PitchStatus.NOT_APPLICABLE)
    }
}

/**
 * Monophonic fundamental-frequency estimator for the app tuner.
 *
 * The estimator runs the YIN algorithm on one mono frame of normalized PCM
 * samples in [-1, 1] at [sampleRate]:
 *
 * 1. DC is irrelevant to the difference function, so it is not removed from
 *    the YIN path (the envelope check uses the frame mean).
 * 2. The squared difference function `d(tau) = sum (x[j] - x[j + tau])^2` is
 *    evaluated for lags 1..maxLag, with `maxLag = ceil(sampleRate / 40 Hz) + 1`.
 *    The cumulative mean normalized difference `d(tau) * tau / sum(d(1..tau))`
 *    is computed from the same array.
 * 3. The first local minimum below the YIN threshold (0.15) is selected, walking
 *    down its slope to the bottom of the dip. If no dip is below the threshold,
 *    the global minimum over lags 2..maxLag is used instead.
 * 4. Parabolic interpolation around the minimum of the *difference function*
 *    (not of the normalized curve, whose normalisation biases the parabola)
 *    gives a sub-sample lag and the frequency `sampleRate / lag`.
 * 5. Confidence is factored from:
 *    - **periodicity** `1 - cmnd(minLag)` (the YIN aperiodicity complement),
 *    - **harmonic fit**: peak energies of a Hann-windowed spectrum that lie
 *      within `max(0.25 bin, 0.5 % of n * f0)` of an integer multiple of f0,
 *      weighted by peak power; peaks come from [PeakDetector.findPeaks] and
 *      `PeakDetector.refineFrequency` over the centered power-of-two segment,
 *    - **fundamental presence**: a peak assigned to harmonic 1 must exist at
 *      f0; a missing fundamental (e.g. two tones an octave/fifth apart that are
 *      only harmonics 2 and 3 of a lower common subharmonic) costs a factor
 *      0.25 because the perceived pitch is ambiguous,
 *    - **envelope stationarity**: coefficient of variation of RMS over blocks
 *      spanning whole periods; a clean steady tone is stable, while two close
 *      tones produce a beat (e.g. 440 + 450 Hz) that lowers confidence.
 *    When adjacent harmonics are closer than the 4-bin Hann main lobe the
 *    spectral checks are meaningless, so confidence falls back to
 *    `periodicity^2 * stationarity`.
 * 6. [PitchStatus.OK] is reported when confidence is at least
 *    [OK_CONFIDENCE_THRESHOLD] (0.6); otherwise [PitchStatus.LOW_CONFIDENCE]
 *    (with the frequency still present) or [PitchStatus.NOT_APPLICABLE]
 *    (frequency null).
 *
 * Range and frame guards:
 * - Frequency is guarded to `40 Hz .. min(2000 Hz, 0.45 * sampleRate)`. A small
 *   0.01 % slack at both edges absorbs sub-sample interpolation error at the
 *   band boundary (e.g. a 40 Hz tone refines to 39.9996 Hz).
 * - Frames shorter than [minimumFrameSize] (e.g. 2403 samples at 48 kHz, about
 *   50 ms, which is `2 * maxLag + 1`) are [PitchStatus.NOT_APPLICABLE]. This
 *   keeps enough valid lags for the 40 Hz lower guard; typical 4096+ sample
 *   frames are well above it.
 * - Frames with non-finite samples, or RMS below 1e-6 after DC removal
 *   (silence / pure DC), are [PitchStatus.NOT_APPLICABLE].
 *
 * Known limits (by design, the core never guesses):
 * - A mixture whose partials form an exact harmonic series is physically
 *   indistinguishable from a single tone: 440 + 880 Hz reports 440 Hz with
 *   high confidence. Non-harmonic mixtures (440 + 660, 220 + 330, 440 + 600,
 *   440 + 450, ...) and a missing fundamental are reported with low confidence.
 * - A noisy frame can still yield some low-confidence frequency; consumers
 *   must honour [PitchStatus].
 * - Fast attacks/decays lower confidence through the envelope stationarity
 *   factor (intended: the tuner only trusts steady frames).
 * - Pure single tones with strong harmonics at the top of the range (around
 *   2 kHz) can be pulled by a few cents because of parabolic interpolation over
 *   the coarse lag grid.
 *
 * [detect] reuses cached [SpectrumAnalyzer] instances per FFT size; instances
 * are not thread-safe and should be closed with [close] when discarded.
 */
class PitchDetector(val sampleRate: Int) : AutoCloseable {
    init {
        require(sampleRate > 0) { "sampleRate must be positive, was $sampleRate" }
    }

    private val analyzers = HashMap<Int, SpectrumAnalyzer>()

    /**
     * Estimates the fundamental frequency of [samples] (mono, normalized PCM in
     * [-1, 1]). The frame is not modified.
     *
     * @param computeConfidence when false, the spectral/envelope confidence
     * step is skipped and the result has [PitchStatus.ESTIMATE] with
     * confidence 0. The frequency estimate is unchanged.
     * @return [PitchResult] with [PitchStatus.NOT_APPLICABLE] for unusable
     * frames, or an estimate with [PitchStatus.OK] / [PitchStatus.LOW_CONFIDENCE]
     * (or [PitchStatus.ESTIMATE] when confidence was not requested).
     */
    fun detect(samples: FloatArray, computeConfidence: Boolean = true): PitchResult {
        val maxFrequencyHz = maxFrequencyFor(sampleRate)
        if (maxFrequencyHz <= MIN_FREQUENCY_HZ) return PitchResult.NOT_APPLICABLE
        val n = samples.size
        val maxLag = maxLagFor(sampleRate)
        if (n < 2 * maxLag + 1) return PitchResult.NOT_APPLICABLE

        var mean = 0.0
        for (i in 0 until n) {
            val v = samples[i]
            if (!v.isFinite()) return PitchResult.NOT_APPLICABLE
            mean += v
        }
        mean /= n
        var energy = 0.0
        for (i in 0 until n) {
            val d = samples[i] - mean
            energy += d * d
        }
        if (sqrt(energy / n) < SILENCE_RMS) return PitchResult.NOT_APPLICABLE

        // 1) Difference function. (x[i] - mean) - (x[i + tau] - mean) == x[i] - x[i + tau],
        // so DC cancels without building a mean-removed copy.
        val windowLength = n - maxLag
        val difference = DoubleArray(maxLag + 1)
        for (tau in 1..maxLag) {
            var sum = 0.0
            for (i in 0 until windowLength) {
                val delta = samples[i] - samples[i + tau]
                sum += delta * delta
            }
            difference[tau] = sum
        }

        // 2) Cumulative mean normalized difference.
        val cmnd = DoubleArray(maxLag + 1)
        cmnd[0] = 1.0
        var runningSum = 0.0
        for (tau in 1..maxLag) {
            runningSum += difference[tau]
            cmnd[tau] = if (runningSum > 0.0) difference[tau] * tau / runningSum else 1.0
        }

        // 3) First dip below the absolute threshold, descending to its minimum.
        var bestLag = -1
        for (tau in 2..maxLag) {
            if (cmnd[tau] < YIN_THRESHOLD) {
                var t = tau
                while (t + 1 <= maxLag && cmnd[t + 1] < cmnd[t]) t++
                bestLag = t
                break
            }
        }
        if (bestLag < 0) {
            // Absolute-threshold fallback: global minimum over the valid lags.
            var t = 2
            for (tau in 3..maxLag) {
                if (cmnd[tau] < cmnd[t]) t = tau
            }
            if (t >= maxLag) return PitchResult.NOT_APPLICABLE
            bestLag = t
        }
        if (bestLag <= 0 || bestLag >= maxLag) return PitchResult.NOT_APPLICABLE

        // 4) Parabolic interpolation on the difference function (unbiased near a true period).
        val y0 = difference[bestLag - 1]
        val y1 = difference[bestLag]
        val y2 = difference[bestLag + 1]
        val denominator = y0 - 2.0 * y1 + y2
        val delta = if (denominator > 0.0) {
            (0.5 * (y0 - y2) / denominator).coerceIn(-0.5, 0.5)
        } else {
            0.0
        }
        val frequencyHz = sampleRate.toDouble() / (bestLag + delta)
        val maxFrequency = maxFrequencyHz.toDouble()
        if (frequencyHz < MIN_FREQUENCY_HZ * (1.0 - RANGE_TOLERANCE) ||
            frequencyHz > maxFrequency * (1.0 + RANGE_TOLERANCE)
        ) {
            return PitchResult.NOT_APPLICABLE
        }

        if (!computeConfidence) {
            return PitchResult(frequencyHz.toFloat(), 0f, PitchStatus.ESTIMATE)
        }

        // 5) Confidence: periodicity x spectral harmonic evidence x envelope stationarity.
        val periodicity = (1.0 - cmnd[bestLag]).coerceIn(0.0, 1.0)
        val stationarity = stationarityFactor(samples, mean, frequencyHz)

        val fftSize = Integer.highestOneBit(n)
        val segment = FloatArray(fftSize)
        System.arraycopy(samples, (n - fftSize) / 2, segment, 0, fftSize)
        val spectrum = analyzerFor(fftSize).analyze(segment)

        // Harmonics need at least one main-lobe width of separation to be
        // checked as individual peaks; below that, trust the YIN periodicity
        // (squared, to stay conservative for noisy frames) plus stability.
        val harmonicSpacingBins = frequencyHz * fftSize / sampleRate
        val confidence = if (harmonicSpacingBins < HANN_MAIN_LOBE_BINS) {
            periodicity * periodicity * stationarity
        } else {
            val peaks = PeakDetector.findPeaks(
                frame = spectrum,
                maxPeaks = MAX_PEAKS,
                window = WindowFunction.VON_HANN,
            )
            val fit = harmonicFit(peaks, frequencyHz, spectrum.binWidthHz)
            periodicity * fit.fraction * fit.fundamentalFactor * stationarity
        }.coerceIn(0.0, 1.0)

        val status = if (confidence >= OK_CONFIDENCE_THRESHOLD) {
            PitchStatus.OK
        } else {
            PitchStatus.LOW_CONFIDENCE
        }
        return PitchResult(frequencyHz.toFloat(), confidence.toFloat(), status)
    }

    /** Releases cached spectrum analyzers. The detector must not be used afterwards. */
    override fun close() {
        analyzers.values.forEach { it.close() }
        analyzers.clear()
    }

    private fun analyzerFor(fftSize: Int): SpectrumAnalyzer =
        analyzers.getOrPut(fftSize) {
            SpectrumAnalyzer(
                sampleRate = sampleRate,
                fftSize = fftSize,
                window = WindowFunction.VON_HANN,
                subtractDc = true,
            )
        }

    private data class HarmonicFit(val fraction: Double, val fundamentalFactor: Double)

    /**
     * Power-weighted fraction of the strongest spectral peaks that fall within
     * tolerance of an integer multiple of [fundamentalHz], plus a factor that
     * penalises a missing fundamental peak. Peaks within
     * [PEAK_DYNAMIC_RANGE_DB] of the strongest are considered; weaker peaks are
     * ignored so noise-floor ripple cannot dominate the match.
     */
    private fun harmonicFit(
        peaks: List<SpectrumPeak>,
        fundamentalHz: Double,
        binWidthHz: Float,
    ): HarmonicFit {
        if (peaks.isEmpty()) return HarmonicFit(0.0, FUNDAMENTAL_MISSING_FACTOR)
        val strongestDb = peaks[0].db
        var totalPower = 0.0
        var matchedPower = 0.0
        var fundamentalMatched = false
        val binTolerance = PEAK_TOLERANCE_BINS * binWidthHz
        for (peak in peaks) {
            if (peak.db < strongestDb - PEAK_DYNAMIC_RANGE_DB) continue
            val power = 10.0.pow(peak.db / 10.0)
            totalPower += power
            val order = (peak.frequencyHz / fundamentalHz).roundToInt()
            if (order < 1) continue
            val expected = order * fundamentalHz
            val tolerance = max(binTolerance, PEAK_TOLERANCE_RATIO * expected)
            if (abs(peak.frequencyHz - expected) <= tolerance) {
                matchedPower += power
                if (order == 1) fundamentalMatched = true
            }
        }
        val fraction = if (totalPower > 0.0) matchedPower / totalPower else 0.0
        val fundamentalFactor = if (fundamentalMatched) 1.0 else FUNDAMENTAL_MISSING_FACTOR
        return HarmonicFit(fraction, fundamentalFactor)
    }

    /**
     * Envelope stability in 0..1 from the coefficient of variation of block
     * RMS values. Blocks span whole periods of [frequencyHz] so a steady tone
     * has near-zero variation regardless of phase; a beat between close tones
     * or a fast attack/decay raises it. Values at or below
     * [STATIONARITY_CV_FREE] are free, at or above [STATIONARITY_CV_BAD] cost
     * down to [STATIONARITY_FLOOR]; in between the factor falls linearly.
     */
    private fun stationarityFactor(samples: FloatArray, mean: Double, frequencyHz: Double): Double {
        val n = samples.size
        val periodSamples = sampleRate / frequencyHz
        val targetBlock = n / STATIONARITY_BLOCKS.toDouble()
        val periodsPerBlock = max(1, (targetBlock / periodSamples).roundToInt())
        val blockLength = max(1, (periodsPerBlock * periodSamples).roundToInt())
        val blockCount = n / blockLength
        if (blockCount < 2) return 1.0

        val rms = DoubleArray(blockCount)
        var meanRms = 0.0
        for (b in 0 until blockCount) {
            val start = b * blockLength
            var acc = 0.0
            for (i in start until start + blockLength) {
                val v = samples[i] - mean
                acc += v * v
            }
            val r = sqrt(acc / blockLength)
            rms[b] = r
            meanRms += r
        }
        meanRms /= blockCount
        if (meanRms <= 0.0) return 1.0
        var variance = 0.0
        for (r in rms) {
            val d = r - meanRms
            variance += d * d
        }
        val cv = sqrt(variance / blockCount) / meanRms
        return when {
            cv <= STATIONARITY_CV_FREE -> 1.0
            cv >= STATIONARITY_CV_BAD -> STATIONARITY_FLOOR
            else -> 1.0 + (STATIONARITY_FLOOR - 1.0) *
                (cv - STATIONARITY_CV_FREE) / (STATIONARITY_CV_BAD - STATIONARITY_CV_FREE)
        }
    }

    companion object {
        /** Lower edge of the supported pitch range, in hertz. */
        const val MIN_FREQUENCY_HZ = 40f

        /** Upper edge of the supported pitch range, in hertz. */
        const val MAX_FREQUENCY_HZ = 2000f

        /** The supported upper edge is additionally limited to this fraction of the sample rate. */
        const val MAX_FREQUENCY_RATIO = 0.45f

        /** Confidence at or above which a result is reported as [PitchStatus.OK]. */
        const val OK_CONFIDENCE_THRESHOLD = 0.6f

        private const val YIN_THRESHOLD = 0.15
        private const val RANGE_TOLERANCE = 1e-4
        private const val SILENCE_RMS = 1e-6
        private const val HANN_MAIN_LOBE_BINS = 4.0
        private const val MAX_PEAKS = 16
        private const val PEAK_DYNAMIC_RANGE_DB = 35f
        private const val PEAK_TOLERANCE_BINS = 0.25
        private const val PEAK_TOLERANCE_RATIO = 0.005
        private const val FUNDAMENTAL_MISSING_FACTOR = 0.25
        private const val STATIONARITY_BLOCKS = 8
        private const val STATIONARITY_CV_FREE = 0.10
        private const val STATIONARITY_CV_BAD = 0.45
        private const val STATIONARITY_FLOOR = 0.2
        private const val A4_FREQUENCY_HZ = 440.0
        private const val A4_MIDI_NOTE = 69
        private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

        /** Highest frequency the detector will report for [sampleRate]. */
        fun maxFrequencyFor(sampleRate: Int): Float =
            min(MAX_FREQUENCY_HZ, sampleRate * MAX_FREQUENCY_RATIO)

        /**
         * Shortest frame [detect] accepts for [sampleRate], in samples:
         * `2 * (ceil(sampleRate / 40 Hz) + 1) + 1` (2403 samples at 48 kHz).
         */
        fun minimumFrameSize(sampleRate: Int): Int = 2 * maxLagFor(sampleRate) + 1

        private fun maxLagFor(sampleRate: Int): Int =
            ceil(sampleRate / MIN_FREQUENCY_HZ.toDouble()).toInt() + 1

        /** Nearest MIDI note number for [frequencyHz] (12-TET, A4 = 69 = 440 Hz). */
        fun midiNoteNumber(frequencyHz: Float): Int =
            (A4_MIDI_NOTE + 12.0 * ln(frequencyHz / A4_FREQUENCY_HZ) / LN2).roundToInt()

        /** Scientific pitch notation for a MIDI note number, e.g. 69 -> `"A4"`. */
        fun noteName(midiNote: Int): String =
            NOTE_NAMES[Math.floorMod(midiNote, 12)] + (Math.floorDiv(midiNote, 12) - 1)

        /**
         * Cents from the nearest equal-tempered note for [frequencyHz];
         * positive means sharp, negative means flat, always -50..+50.
         */
        fun centsOffset(frequencyHz: Float): Float {
            val midi = midiNoteNumber(frequencyHz)
            val nearestHz = A4_FREQUENCY_HZ * 2.0.pow((midi - A4_MIDI_NOTE) / 12.0)
            return (1200.0 * ln(frequencyHz / nearestHz) / LN2).toFloat()
        }

        private const val LN2 = 0.6931471805599453
    }
}
