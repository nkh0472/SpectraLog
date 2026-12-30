package dev.spectralog.core.acoustics

import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.FilterChain
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Options for [Rt60Analyzer].
 *
 * @property bandCentersHz octave-band center frequencies in Hz (default 125..4000 Hz, the six
 *   octave bands requested for the 1.7.4 acoustic tools). Bands whose upper edge would exceed
 *   the Nyquist frequency are reported as unavailable.
 * @property blockMs analysis block length used by the automatic decay-start detector. Smaller
 *   values give finer start resolution but noisier block energies.
 * @property excitationEndThresholdDb how far (in dB) the block energy may drop below the loudest
 *   block before the excitation is considered finished.
 * @property noiseTailFraction fraction of the analysed decay region used to estimate the noise
 *   floor power (evaluated from the end of the region).
 * @property minNoiseTailSeconds minimum length of the noise-estimation tail.
 * @property noiseCompensation subtract the estimated noise power from the Schroeder energy
 *   integral so that a measured noise floor does not artificially shorten the decay.
 * @property minSnrAboveNoiseDb a decay threshold (for example -25 dB for T20) is only accepted if
 *   it lies at least this many dB above the estimated noise plateau of the EDC.
 * @property maxAnalysisSeconds maximum decay region analysed after the start point.
 */
data class Rt60Options(
    val bandCentersHz: List<Float> = DEFAULT_BAND_CENTERS_HZ,
    val blockMs: Float = 10f,
    val excitationEndThresholdDb: Float = 3f,
    val noiseTailFraction: Float = 0.1f,
    val minNoiseTailSeconds: Float = 0.1f,
    val noiseCompensation: Boolean = true,
    val minSnrAboveNoiseDb: Float = 10f,
    val maxAnalysisSeconds: Float = 10f,
) {
    init {
        require(bandCentersHz.isNotEmpty()) { "bandCentersHz must not be empty" }
        require(bandCentersHz.all { it > 0f && it.isFinite() }) { "band centers must be positive and finite" }
        require(blockMs > 0f) { "blockMs must be positive" }
        require(excitationEndThresholdDb >= 0f) { "excitationEndThresholdDb must not be negative" }
        require(noiseTailFraction in 0f..0.5f) { "noiseTailFraction must be in 0..0.5" }
        require(minNoiseTailSeconds > 0f) { "minNoiseTailSeconds must be positive" }
        require(minSnrAboveNoiseDb >= 0f) { "minSnrAboveNoiseDb must not be negative" }
        require(maxAnalysisSeconds > 0f) { "maxAnalysisSeconds must be positive" }
    }

    companion object {
        /** IEC 61260 nominal octave-band centers used by the acoustic tools. */
        val DEFAULT_BAND_CENTERS_HZ: List<Float> = listOf(125f, 250f, 500f, 1000f, 2000f, 4000f)
    }
}

/**
 * Result for a single octave band.
 *
 * All times are seconds. A decay time is `null` when the EDC does not reach the required
 * threshold within the analysed region (insufficient dynamic range, noise-limited, or no decay).
 *
 * @property centerHz nominal band center frequency.
 * @property lowerHz lower band edge `center / sqrt(2)` (IEC 61260 octave band, base-2).
 * @property upperHz upper band edge `center * sqrt(2)`.
 * @property edtSeconds Early Decay Time from the 0..-10 dB EDC fit multiplied by 6 (ISO 3382-1).
 * @property t20Seconds T20 from the -5..-25 dB EDC fit multiplied by 3.
 * @property t30Seconds T30 from the -5..-35 dB EDC fit multiplied by 2.
 * @property edtRSquared coefficient of determination of the EDT regression (1 = perfect line).
 * @property t20RSquared coefficient of determination of the T20 regression.
 * @property t30RSquared coefficient of determination of the T30 regression.
 * @property decayRangeDb observed usable dynamic range (dB, capped at 120). When a stationary
 *   noise floor is detected this is the EDC plateau level (`-noiseFloorDb`), i.e. how far the
 *   curve falls before flattening into noise; otherwise it is the EDC drop at the start of the
 *   final noise-estimation tail (at most 25% of the analysed region).
 * @property noiseFloorDb estimated noise plateau of the EDC relative to its 0 dB start
 *   (10*log10(noisePower * n / E0)); 0 dB means the region is dominated by the noise tail.
 *   `null` when the tail is digital silence (no noise estimate).
 */
data class Rt60BandResult(
    val centerHz: Float,
    val lowerHz: Float,
    val upperHz: Float,
    val edtSeconds: Float?,
    val t20Seconds: Float?,
    val t30Seconds: Float?,
    val edtRSquared: Float?,
    val t20RSquared: Float?,
    val t30RSquared: Float?,
    val decayRangeDb: Float,
    val noiseFloorDb: Float?,
) {
    /** True when at least one of EDT / T20 / T30 could be estimated. */
    val available: Boolean
        get() = edtSeconds != null || t20Seconds != null || t30Seconds != null
}

/**
 * Full RT60 result for all requested bands.
 *
 * @property bands per-band results in the order of [Rt60Options.bandCentersHz].
 * @property startSample sample index where the analysed decay begins (auto-detected or supplied).
 * @property sampleRate sample rate used for the analysis.
 * @property startDetected true when [startSample] was auto-detected, false when supplied.
 */
data class Rt60Result(
    val bands: List<Rt60BandResult>,
    val startSample: Int,
    val sampleRate: Int,
    val startDetected: Boolean,
) {
    /** Returns the band result whose center matches [centerHz], or `null`. */
    fun band(centerHz: Float): Rt60BandResult? = bands.firstOrNull { it.centerHz == centerHz }
}

/**
 * Octave-band reverberation time (RT60) analyzer based on the Schroeder backward-integration
 * method and the ISO 3382-1 decay-curve definitions.
 *
 * Algorithm, per octave band:
 * 1. Filter the recording with a 4th-order Butterworth band-pass (RBJ high-pass + low-pass
 *    biquads at `center / sqrt(2)` and `center * sqrt(2)`, Q = 0.7071) as a practical
 *    approximation of an IEC 61260 octave-band filter. The filter runs from sample 0 so that its
 *    transient settles before the decay start.
 * 2. Take the squared samples `x^2` from the decay start and build the Schroeder energy decay
 *    curve `EDC(t) = integral_t^T x^2 dt` by a reverse cumulative sum.
 * 3. Estimate the noise power from the last part of the region (tail, at most 25% of the region)
 *    and, when
 *    [Rt60Options.noiseCompensation] is enabled, subtract the noise contribution from every EDC
 *    point. Without compensation the presence of noise shortens the apparent decay. The tail is
 *    only accepted as a noise floor when it is essentially flat (less than 3 dB below the
 *    preceding segment of equal length); a still-decaying tail is not subtracted.
 * 4. Fit a straight line to the EDC in dB versus seconds over:
 *    - EDT: 0..-10 dB, `T = -60 / slope` (multiplier 6 relative to the 10 dB fit span),
 *    - T20: -5..-25 dB, `T = -60 / slope` (multiplier 3 relative to the 20 dB span),
 *    - T30: -5..-35 dB, `T = -60 / slope` (multiplier 2 relative to the 30 dB span).
 *    The multipliers are implicit in `-60 / slope`; cross-checking the fitted interval with the
 *    dynamic range is what makes T20/T30 differ.
 * 5. A fit is rejected (`null`) when the EDC never reaches the lower threshold, when the slope is
 *    not clearly negative, or when the lower threshold is less than
 *    [Rt60Options.minSnrAboveNoiseDb] above the estimated noise plateau.
 *
 * Auto start detection: the recording is split into [Rt60Options.blockMs] blocks; the loudest
 * block is located and the start point is the first block boundary after the excitation energy
 * has fallen by [Rt60Options.excitationEndThresholdDb] below that peak block. This is intended
 * for impulse, burst, sweep or hand-clap excitation captured with a microphone.
 *
 * Limitations:
 * - The band-pass filters are not IEC 61260 class-1 filters; values are indicative, not
 *   calibrated measurements.
 * - Background noise must be low enough that the -35 dB point of T30 is at least
 *   `minSnrAboveNoiseDb` above the noise plateau, otherwise T30 (and possibly T20) is `null`.
 * - A recording whose sound never decays (stationary noise) yields unavailable bands.
 * - The EDC is computed from the filtered signal starting at the start point; pre-decay content
 *   (direct sound before the start) is excluded.
 * - Only the first [Rt60Options.maxAnalysisSeconds] after the start are analysed.
 * - The 3 dB flatness test used to tell noise from a still-decaying tail can misclassify very
 *   short recordings of long decays; when in doubt supply a longer recording or set
 *   [Rt60Options.noiseCompensation] / [Rt60Options.minSnrAboveNoiseDb] explicitly.
 */
object Rt60Analyzer {
    private const val MIN_ANALYSIS_SECONDS = 0.05
    private const val MIN_FIT_SPAN_SECONDS = 0.02
    private const val MIN_FIT_SAMPLES = 8
    private const val MAX_FIT_POINTS = 512
    private const val MIN_DECAY_RATE_DB_PER_SECOND = 1e-3
    private const val MAX_DYNAMIC_RANGE_DB = 120.0
    private const val SILENCE_DB = -200.0
    private const val EDGE_RATIO = 0.95
    private const val NOISE_FLATNESS_DB = 3.0
    private val INV_SQRT2 = (1.0 / sqrt(2.0)).toFloat()

    /**
     * Analyzes [samples] and returns per-octave-band decay times.
     *
     * @param samples mono microphone samples (float, -1..1 nominal; any finite scale works).
     * @param sampleRate sample rate in Hz.
     * @param startSample index of the first decay sample, or `null` to auto-detect the end of
     *   the excitation. Values outside the recording are clamped.
     * @param options analysis configuration.
     */
    fun analyze(
        samples: FloatArray,
        sampleRate: Int,
        startSample: Int? = null,
        options: Rt60Options = Rt60Options(),
    ): Rt60Result {
        require(sampleRate > 0) { "sampleRate must be positive" }
        val detected = startSample == null
        val start = (startSample ?: detectDecayStart(samples, sampleRate, options))
            .coerceIn(0, samples.size)
        val bands = options.bandCentersHz.map { center ->
            analyzeBand(samples, sampleRate, start, center, options)
        }
        return Rt60Result(
            bands = bands,
            startSample = start,
            sampleRate = sampleRate,
            startDetected = detected,
        )
    }

    /**
     * Auto-detects the sample index where the excitation ends and the decay begins.
     *
     * The recording is divided into [Rt60Options.blockMs] blocks. The start is placed on the
     * first block boundary after the last block whose energy is still within
     * [Rt60Options.excitationEndThresholdDb] of the loudest block (scanning forward from the
     * loudest block). Returns 0 for silent/empty input; may return `samples.size` when the energy
     * never falls (no decay present).
     */
    fun detectDecayStart(
        samples: FloatArray,
        sampleRate: Int,
        options: Rt60Options = Rt60Options(),
    ): Int {
        require(sampleRate > 0) { "sampleRate must be positive" }
        if (samples.isEmpty()) return 0
        val block = max(1, (options.blockMs * sampleRate / 1000f).toInt())
        val blockCount = samples.size / block
        if (blockCount == 0) {
            val peakIndex = indexOfPeakAbs(samples)
            return if (peakIndex >= 0) min(samples.size, peakIndex + 1) else 0
        }
        val energy = DoubleArray(blockCount)
        for (b in 0 until blockCount) {
            val offset = b * block
            var sum = 0.0
            for (i in 0 until block) {
                val v = samples[offset + i].toDouble()
                if (v.isFinite()) sum += v * v
            }
            energy[b] = sum
        }
        var peakBlock = 0
        for (b in 1 until blockCount) {
            if (energy[b] > energy[peakBlock]) peakBlock = b
        }
        if (!(energy[peakBlock] > 0.0)) return 0
        val threshold = energy[peakBlock] * 10.0.pow(-options.excitationEndThresholdDb / 10.0)
        var lastStrong = peakBlock
        var b = peakBlock + 1
        while (b < blockCount && energy[b] >= threshold) {
            lastStrong = b
            b++
        }
        return min(samples.size, (lastStrong + 1) * block)
    }

    private fun indexOfPeakAbs(samples: FloatArray): Int {
        var best = -1
        var bestAbs = 0f
        for (i in samples.indices) {
            val v = samples[i]
            if (!v.isFinite()) continue
            val a = kotlin.math.abs(v)
            if (a > bestAbs) {
                bestAbs = a
                best = i
            }
        }
        return best
    }

    private fun analyzeBand(
        samples: FloatArray,
        sampleRate: Int,
        start: Int,
        centerHz: Float,
        options: Rt60Options,
    ): Rt60BandResult {
        val lower = centerHz * INV_SQRT2
        val upper = centerHz / INV_SQRT2
        val unused = emptyBand(centerHz, lower, upper)
        val nyquist = sampleRate / 2f
        if (!(centerHz > 0f) || upper >= nyquist * EDGE_RATIO || lower <= 0f) return unused
        if (start >= samples.size) return unused
        val maxSamples = max(1, (options.maxAnalysisSeconds * sampleRate).toInt())
        val end = min(samples.size, start + maxSamples)
        val n = end - start
        val minSamples = max(MIN_FIT_SAMPLES, (MIN_ANALYSIS_SECONDS * sampleRate).toInt())
        if (n < minSamples) return unused

        // Band-pass the signal from the beginning so the filter transient settles before `start`.
        val work = samples.copyOfRange(0, end)
        val chain = FilterChain(
            listOf(
                BiquadFilter(BiquadFilter.Type.HIGH_PASS, lower, Q_BUTTERWORTH, sampleRate),
                BiquadFilter(BiquadFilter.Type.LOW_PASS, upper, Q_BUTTERWORTH, sampleRate),
            ),
        )
        chain.process(work, 0, end)

        val square = DoubleArray(n)
        for (i in 0 until n) {
            val v = work[start + i].toDouble()
            if (!v.isFinite()) return unused
            square[i] = v * v
        }
        val energy = DoubleArray(n)
        var acc = 0.0
        for (i in n - 1 downTo 0) {
            acc += square[i]
            energy[i] = acc
        }
        if (!(energy[0] > 0.0)) return unused

        // Noise power from the tail of the decay region. The tail is only treated as a stationary
        // noise floor when it no longer decays by more than NOISE_FLATNESS_DB relative to the
        // preceding segment of the same length; a still-decaying tail is signal, not noise.
        val requestedTail = max(
            (options.minNoiseTailSeconds * sampleRate).toInt(),
            (n * options.noiseTailFraction).toInt(),
        ).coerceIn(1, n)
        val tailSamples = min(requestedTail, max(1, n / 4))
        var tailSum = 0.0
        for (i in n - tailSamples until n) tailSum += square[i]
        val tailPower = tailSum / tailSamples
        val previousTailStart = n - 2 * tailSamples
        var noisePower = 0.0
        if (previousTailStart >= 0) {
            var previousSum = 0.0
            for (i in previousTailStart until n - tailSamples) previousSum += square[i]
            val previousPower = previousSum / tailSamples
            val tailDropDb = if (tailPower > 0.0 && previousPower > 0.0) {
                10.0 * log10(previousPower / tailPower)
            } else {
                Double.POSITIVE_INFINITY
            }
            if (tailDropDb < NOISE_FLATNESS_DB) noisePower = tailPower
        }
        val noisePlateauDb = if (noisePower > 0.0) {
            10.0 * log10(noisePower * n / energy[0])
        } else {
            SILENCE_DB
        }

        // Compensated Schroeder curve, normalised to 0 dB at the start.
        val noiseOffset = if (options.noiseCompensation) noisePower else 0.0
        val noiseFloorDb = if (noisePower > 0.0) noisePlateauDb.toFloat() else null
        val e0 = energy[0] - noiseOffset * n
        val edcDb = DoubleArray(n)
        if (e0 > 0.0) {
            for (i in 0 until n) {
                val compensated = energy[i] - noiseOffset * (n - i)
                edcDb[i] = if (compensated > 0.0) 10.0 * log10(compensated / e0) else SILENCE_DB
            }
        } else {
            edcDb.fill(SILENCE_DB)
        }
        val analysisEnd = max(1, n - tailSamples)
        val decayRangeDb = if (noisePower > 0.0) {
            (-noisePlateauDb).coerceIn(0.0, MAX_DYNAMIC_RANGE_DB)
        } else {
            (-edcDb[max(0, n - 1 - tailSamples)]).coerceIn(0.0, MAX_DYNAMIC_RANGE_DB)
        }.toFloat()
        if (!(e0 > 0.0)) return emptyBand(centerHz, lower, upper).copy(
            decayRangeDb = decayRangeDb,
            noiseFloorDb = noiseFloorDb,
        )

        fun fit(rangeStartThreshold: Double, rangeEndThreshold: Double, requireNoiseMargin: Boolean): FitResult? {
            val startIndex: Int
            if (rangeStartThreshold >= 0.0) {
                startIndex = 0
            } else {
                val c = crossing(edcDb, rangeStartThreshold, limit = analysisEnd) ?: return null
                startIndex = c.first
            }
            if (requireNoiseMargin && rangeEndThreshold < noisePlateauDb + options.minSnrAboveNoiseDb) {
                return null
            }
            val endCrossing = crossing(edcDb, rangeEndThreshold, startIndex, analysisEnd) ?: return null
            val endIndex = endCrossing.first
            if (endIndex <= startIndex) return null
            val spanSeconds = (endIndex - startIndex).toDouble() / sampleRate
            if (spanSeconds < MIN_FIT_SPAN_SECONDS) return null
            if (endIndex - startIndex < MIN_FIT_SAMPLES) return null
            return linearFit(edcDb, sampleRate, startIndex, endIndex, endCrossing.second)
        }

        val edt = fit(0.0, -10.0, requireNoiseMargin = true)
        val t20 = fit(-5.0, -25.0, requireNoiseMargin = true)
        val t30 = fit(-5.0, -35.0, requireNoiseMargin = true)

        return Rt60BandResult(
            centerHz = centerHz,
            lowerHz = lower,
            upperHz = upper,
            edtSeconds = edt?.seconds,
            t20Seconds = t20?.seconds,
            t30Seconds = t30?.seconds,
            edtRSquared = edt?.rSquared,
            t20RSquared = t20?.rSquared,
            t30RSquared = t30?.rSquared,
            decayRangeDb = decayRangeDb,
            noiseFloorDb = noiseFloorDb,
        )
    }

    private fun emptyBand(centerHz: Float, lowerHz: Float, upperHz: Float) = Rt60BandResult(
        centerHz = centerHz,
        lowerHz = lowerHz,
        upperHz = upperHz,
        edtSeconds = null,
        t20Seconds = null,
        t30Seconds = null,
        edtRSquared = null,
        t20RSquared = null,
        t30RSquared = null,
        decayRangeDb = 0f,
        noiseFloorDb = null,
    )

    /** Returns (index, interpolated seconds) of the first EDC sample at or below [thresholdDb]. */
    private fun crossing(
        edcDb: DoubleArray,
        thresholdDb: Double,
        fromIndex: Int = 0,
        limit: Int = edcDb.size,
    ): Pair<Int, Double>? {
        val end = min(limit, edcDb.size)
        for (i in fromIndex until end) {
            if (edcDb[i] <= thresholdDb) {
                if (i == fromIndex) return i to i.toDouble()
                val prev = edcDb[i - 1]
                val cur = edcDb[i]
                val fraction = if (prev > cur) ((prev - thresholdDb) / (prev - cur)).coerceIn(0.0, 1.0) else 0.0
                return i to (i - 1 + fraction)
            }
        }
        return null
    }

    private data class FitResult(val seconds: Float, val rSquared: Float)

    /**
     * Least-squares regression of EDC (dB) versus time, sampled uniformly to at most
     * [MAX_FIT_POINTS] points, returning `T = -60 / slope` and R². The end point is the
     * interpolated threshold crossing [endPosition] (fractional sample index).
     */
    private fun linearFit(
        edcDb: DoubleArray,
        sampleRate: Int,
        startIndex: Int,
        endIndex: Int,
        endPosition: Double,
    ): FitResult? {
        val span = endPosition - startIndex
        if (!(span > 0.0)) return null
        val spanSeconds = span / sampleRate
        if (spanSeconds < MIN_FIT_SPAN_SECONDS) return null
        val points = min(MAX_FIT_POINTS, max(2, (span).toInt() + 1))
        var sumX = 0.0
        var sumY = 0.0
        var sumXX = 0.0
        var sumXY = 0.0
        var count = 0
        for (p in 0 until points) {
            val position = startIndex + span * p / (points - 1)
            val y = interpolateEdc(edcDb, position)
            if (!y.isFinite()) continue
            val x = (position - startIndex) / sampleRate
            sumX += x
            sumY += y
            sumXX += x * x
            sumXY += x * y
            count++
        }
        if (count < 2) return null
        val n = count.toDouble()
        val denom = n * sumXX - sumX * sumX
        if (!(denom > 0.0)) return null
        val slope = (n * sumXY - sumX * sumY) / denom
        if (!(slope < -MIN_DECAY_RATE_DB_PER_SECOND)) return null
        val intercept = (sumY - slope * sumX) / n
        var ssRes = 0.0
        var ssTot = 0.0
        val meanY = sumY / n
        for (p in 0 until points) {
            val position = startIndex + span * p / (points - 1)
            val y = interpolateEdc(edcDb, position)
            if (!y.isFinite()) continue
            val x = (position - startIndex) / sampleRate
            val predicted = intercept + slope * x
            ssRes += (y - predicted) * (y - predicted)
            ssTot += (y - meanY) * (y - meanY)
        }
        val rSquared = if (ssTot > 0.0) 1.0 - ssRes / ssTot else 1.0
        val seconds = -60.0 / slope
        if (!seconds.isFinite() || seconds <= 0.0) return null
        return FitResult(seconds.toFloat(), rSquared.toFloat())
    }

    private fun interpolateEdc(edcDb: DoubleArray, position: Double): Double {
        val low = position.toInt().coerceIn(0, edcDb.size - 1)
        if (low >= edcDb.size - 1) return edcDb[low]
        val fraction = position - low
        val a = edcDb[low]
        val b = edcDb[low + 1]
        if (a <= SILENCE_DB && b <= SILENCE_DB) return SILENCE_DB
        return a + (b - a) * fraction
    }

    private const val Q_BUTTERWORTH = 0.70710678f
}
