package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Configuration for [EnvelopeSpectrum.analyze].
 *
 * Leave both [bandLowHz] and [bandHighHz] null to analyze the total signal.
 * Set both to analyze a selected band: a 6th-order Butterworth band-pass
 * (high-pass at [bandLowHz] followed by low-pass at [bandHighHz]) is applied
 * before rectification. Setting only one edge is invalid.
 */
data class EnvelopeOptions(
    /** Lower band edge in Hz, or null together with [bandHighHz] for total mode. */
    val bandLowHz: Float? = null,
    /** Upper band edge in Hz, or null together with [bandLowHz] for total mode. */
    val bandHighHz: Float? = null,
    /**
     * Requested -3 dB low-pass cutoff of the envelope detector, in Hz. The
     * effective cutoff is clamped to `0.45 * sampleRate` and is reported in
     * [EnvelopeSpectrumResult.envelopeBandwidthHz].
     */
    val envelopeBandwidthHz: Float = 50f,
    /** FFT length of the modulation spectrum; must be a power of two >= 8. */
    val fftSize: Int = 4096,
    val window: WindowFunction = WindowFunction.VON_HANN,
    /** When true the windowed envelope mean is removed by [SpectrumAnalyzer]. */
    val subtractDc: Boolean = true,
) {
    val selectedBand: Boolean get() = bandLowHz != null || bandHighHz != null
}

/**
 * Result of an envelope-spectrum analysis: a baseband modulation spectrum.
 *
 * [modulationFrequenciesHz] and [levelsDb] are parallel arrays for bins
 * `0..fftSize/2`; the frequency axis is modulation frequency in Hz at
 * [envelopeSampleRate] (the input sample rate divided by
 * [decimationFactor]), not the original signal frequency axis.
 */
data class EnvelopeSpectrumResult(
    /** Modulation frequency of each bin, from 0 Hz to the envelope Nyquist frequency. */
    val modulationFrequenciesHz: FloatArray,
    /**
     * Envelope AC amplitude per bin in dBFS. Calibration is the same as
     * [SpectrumAnalyzer]: a full-scale sine at a bin centre reads 0 dBFS; the
     * values below the analyzer floor are reported at the floor.
     */
    val levelsDb: FloatArray,
    /** Sample rate of the decimated envelope stream in Hz (an integer divisor of the input rate). */
    val envelopeSampleRate: Int,
    /**
     * Effective -3 dB low-pass cutoff of the envelope detector in Hz. It is
     * `min(requested bandwidth, 0.45 * input sample rate)` and is always below
     * the envelope Nyquist frequency. Modulations above it are attenuated and
     * are not part of the usable modulation band.
     */
    val envelopeBandwidthHz: Float,
    val fftSize: Int,
    /** Integer decimation factor applied after the envelope low-pass. */
    val decimationFactor: Int,
    val bandLowHz: Float? = null,
    val bandHighHz: Float? = null,
    val window: WindowFunction = WindowFunction.VON_HANN,
    val subtractDc: Boolean = true,
) {
    init {
        require(modulationFrequenciesHz.isNotEmpty()) { "modulationFrequenciesHz must not be empty" }
        require(modulationFrequenciesHz.size == levelsDb.size) {
            "modulationFrequenciesHz size ${modulationFrequenciesHz.size} != levelsDb size ${levelsDb.size}"
        }
        require(envelopeSampleRate > 0) { "envelopeSampleRate must be positive" }
        require(fftSize > 0) { "fftSize must be positive" }
        require(decimationFactor > 0) { "decimationFactor must be positive" }
    }

    val binCount: Int get() = levelsDb.size

    /** Width of one modulation bin in Hz. */
    val binWidthHz: Float get() = envelopeSampleRate.toFloat() / fftSize

    /** Largest modulation frequency in the result in Hz. */
    val nyquistHz: Float get() = envelopeSampleRate / 2f

    fun frequencyOfBin(bin: Int): Float =
        modulationFrequenciesHz[bin.coerceIn(0, binCount - 1)]

    /** Level in dBFS at the bin nearest to [freqHz] (clamped to the result's range). */
    fun dbAtFrequency(freqHz: Float): Float {
        val width = binWidthHz
        val bin = if (width > 0f) (freqHz / width).roundToInt() else 0
        return levelsDb[bin.coerceIn(0, binCount - 1)]
    }

    /**
     * Wraps the modulation spectrum in a [SpectrumFrame]. The frame's
     * `sampleRate` is [envelopeSampleRate], so its frequency axis is modulation
     * frequency, not RF/audio frequency.
     */
    fun toSpectrumFrame(timestampMs: Long = 0L): SpectrumFrame =
        SpectrumFrame(envelopeSampleRate, fftSize, levelsDb, timestampMs)
}

/**
 * A local modulation peak. [frequencyHz] is refined by parabolic interpolation
 * (the same refinement as [PeakDetector]); [db] is the raw level of [bin].
 *
 * [prominenceDb] is the peak level minus the strongest shoulder bin outside
 * the window's main lobe (one bin beyond its half-width on each side of the
 * peak). It is a local prominence, not a full topographic prominence against
 * the noise floor beyond the shoulders.
 */
data class ModulationPeak(
    val frequencyHz: Float,
    val db: Float,
    val bin: Int,
    val prominenceDb: Float,
)

/**
 * A modulation sideband around [centerFrequencyHz]: [offsetHz] is signed
 * (positive = upper, negative = lower) and [frequencyHz] = center + offset.
 */
data class ModulationSideband(
    val centerFrequencyHz: Float,
    val offsetHz: Float,
    val frequencyHz: Float,
    val db: Float,
    val bin: Int,
    val prominenceDb: Float,
)

/**
 * Offline envelope (amplitude-modulation) spectrum for diagnostics such as
 * beats, mains modulation, fan/motor rotation, bearing sidebands and SMPS
 * intermittency. This is a **modulation spectrum only**: it is computed from
 * the amplitude envelope of the input and does not replace the main spectrum.
 *
 * Pipeline:
 * 1. Total mode (`bandLowHz == null && bandHighHz == null`) uses the input as
 *    is. Selected-band mode first applies a 6th-order Butterworth band-pass
 *    (6th-order high-pass at `bandLowHz`, then 6th-order low-pass at
 *    `bandHighHz`), built from [BiquadFilter] sections.
 * 2. Full-wave rectify (`abs`) and low-pass the rectified signal at the
 *    effective envelope bandwidth with a 6th-order Butterworth low-pass.
 * 3. Decimate by the largest divisor `D` of `sampleRate` with
 *    `sampleRate / D >= 4 * bandwidth`. Whenever `D > 1` the envelope sample
 *    rate is at least four times the -3 dB cutoff, so its Nyquist frequency is
 *    at least twice the cutoff. The 6th-order low-pass is the anti-alias filter
 *    as well: a modulation at the envelope Nyquist frequency is already about
 *    36 dB down, and modulation above it is attenuated further before it can
 *    fold back. Modulations near or above the cutoff are not reliable
 *    readings. When the bandwidth is too high for any decimation, `D = 1` and
 *    the raw sample rate is kept.
 * 4. Transform the earliest `fftSize` decimated envelope samples with
 *    [SpectrumAnalyzer], so windowing, coherent-gain calibration and DC
 *    removal match the main spectrum.
 *
 * Levels are the envelope AC component in dBFS (after DC removal): a
 * full-scale sine envelope component at a bin centre reads 0 dBFS. With
 * `subtractDc = true` (default) the time-domain mean of the decimated frame is
 * removed before windowing — the rectified carrier has a large DC component
 * whose window leakage would otherwise dominate the first modulation bins —
 * and [SpectrumAnalyzer] then removes the residual windowed mean. With
 * `subtractDc = false` the DC is kept, and its window leakage also appears in
 * the first bins near 0 Hz, so the lowest modulation bins are not usable for
 * DC-heavy envelopes. For a sine carrier of amplitude `A` with sine amplitude
 * modulation of depth `m`, the modulation tone reads approximately
 * `(2 * A / pi) * m` in linear amplitude. In selected-band mode the levels are
 * relative to the band-passed signal (the band-pass has -3 dB edges at
 * `bandLowHz` and `bandHighHz`), so a carrier in the middle of a narrow band
 * has a lower absolute level than the same carrier in total mode.
 * Full-wave rectification also creates
 * ripple around twice the carrier frequency (and its multiples); the envelope
 * low-pass removes that ripple, leaving the baseband modulation spectrum.
 *
 * The first [SETTLE_TIME_CONSTANTS] decay time constants of the slowest IIR
 * section (`tau = Q / (pi * cutoff)`, using the lowest active cutoff, i.e. the
 * envelope cutoff or `bandLowHz`) are discarded so the start-up transient does
 * not appear in the spectrum. Only the leading part of the input needed for
 * that transient plus one FFT frame is read, so very long inputs do not
 * require extra memory; `samples` is never modified.
 */
object EnvelopeSpectrum {
    /** Q values of the three biquad sections in a 6th-order Butterworth response. */
    private val BUTTERWORTH_6_Q = floatArrayOf(0.51763809f, 0.70710678f, 1.93185165f)
    private const val MAX_SECTION_Q = 1.93185165
    private const val SETTLE_TIME_CONSTANTS = 12.0
    private const val OVERSAMPLING = 4.0
    private const val MAX_CUTOFF_FRACTION_OF_SAMPLE_RATE = 0.45f
    /** Leakage of stronger peaks within this many bins is modelled when judging a candidate peak. */
    private const val LEAKAGE_CHECK_RADIUS_BINS = 32.0
    /** A candidate must be at least 2x (6 dB) the predicted leakage amplitude. */
    private const val LEAKAGE_MARGIN_LINEAR = 2.0

    /**
     * Computes the envelope spectrum of [samples] (mono, normalized PCM).
     *
     * @return null when the input is empty, [sampleRate] is not positive, an
     * option is invalid (`fftSize` must be a power of two >= 8, the bandwidth
     * must be finite and positive, band edges must both be present or both
     * absent with `0 < bandLowHz < bandHighHz < sampleRate / 2`), the input
     * contains a non-finite sample, or fewer than `fftSize` settled envelope
     * samples are available.
     */
    fun analyze(
        samples: FloatArray,
        sampleRate: Int,
        options: EnvelopeOptions = EnvelopeOptions(),
    ): EnvelopeSpectrumResult? {
        if (samples.isEmpty() || sampleRate <= 0) return null
        if (!options.envelopeBandwidthHz.isFinite() || options.envelopeBandwidthHz <= 0f) return null
        val fftSize = options.fftSize
        if (fftSize < 8 || (fftSize and (fftSize - 1)) != 0) return null

        val nyquist = sampleRate / 2f
        val bandLow = options.bandLowHz
        val bandHigh = options.bandHighHz
        if ((bandLow == null) != (bandHigh == null)) return null
        if (bandLow != null && bandHigh != null) {
            if (!bandLow.isFinite() || !bandHigh.isFinite()) return null
            if (bandLow <= 0f || bandHigh <= bandLow || bandHigh >= nyquist) return null
        }

        val effectiveBandwidth = minOf(
            options.envelopeBandwidthHz,
            sampleRate * MAX_CUTOFF_FRACTION_OF_SAMPLE_RATE,
        )
        if (!(effectiveBandwidth > 0f) || !effectiveBandwidth.isFinite()) return null

        val decimation = chooseDecimationFactor(sampleRate, effectiveBandwidth)
        val envelopeSampleRate = sampleRate / decimation
        // Guard (always true for the choices above): the cutoff must stay below
        // the Nyquist frequency of the decimated envelope stream.
        if (effectiveBandwidth >= envelopeSampleRate / 2f) return null

        val lowestCutoff = if (bandLow != null) minOf(effectiveBandwidth, bandLow) else effectiveBandwidth
        val settleSeconds = SETTLE_TIME_CONSTANTS * MAX_SECTION_Q / (PI * lowestCutoff.toDouble())
        val settleRaw = ceil(settleSeconds * sampleRate).toLong()
        val sampleCount = samples.size.toLong()
        if (settleRaw >= sampleCount) return null
        val lastIndex = settleRaw + (fftSize - 1).toLong() * decimation
        if (lastIndex >= sampleCount) return null
        val needed = lastIndex.toInt() + 1

        for (v in samples) {
            if (!v.isFinite()) return null
        }

        val bandFilters = ArrayList<SignalFilter>(if (bandLow != null) 6 else 0)
        if (bandLow != null && bandHigh != null) {
            for (q in BUTTERWORTH_6_Q) {
                bandFilters += BiquadFilter(BiquadFilter.Type.HIGH_PASS, bandLow, q, sampleRate)
            }
            for (q in BUTTERWORTH_6_Q) {
                bandFilters += BiquadFilter(BiquadFilter.Type.LOW_PASS, bandHigh, q, sampleRate)
            }
        }
        val bandChain = FilterChain(bandFilters)
        // The envelope low-pass runs in double precision: its 6th-order sections
        // are narrow at high sample rates (e.g. 50 Hz at 48 kHz, pole radius
        // 0.9983), and float32 state rounding there would leave spurs around
        // -80 dBFS locked to harmonics of the modulation (deterministic because
        // a periodic signal makes the rounding error periodic too).
        val envelopeLowPass = BUTTERWORTH_6_Q.map { q ->
            DoubleBiquadLowPass(effectiveBandwidth, q, sampleRate)
        }

        val envelope = FloatArray(fftSize)
        val settle = settleRaw.toInt()
        var decimPhase = 0
        var written = 0
        for (i in 0 until needed) {
            var e = abs(bandChain.process(samples[i])).toDouble()
            for (lp in envelopeLowPass) e = lp.process(e)
            val v = e.toFloat()
            if (i < settle) continue
            if (decimPhase == 0) {
                envelope[written++] = v
                if (written == fftSize) break
            }
            decimPhase++
            if (decimPhase == decimation) decimPhase = 0
        }
        if (written != fftSize) return null

        if (options.subtractDc) {
            // Remove the window-weighted mean before windowing so the windowed
            // frame has an exactly zero DC component. The rectified carrier has
            // a large DC component; subtracting only the mean inside
            // SpectrumAnalyzer would leave that DC's window leakage in the first
            // modulation bins (for a sine carrier the bin-1 leakage equals the
            // DC amplitude, which can exceed the modulation tones).
            var weighted = 0.0
            var weightSum = 0.0
            for (i in 0 until fftSize) {
                val w = options.window.coefficient(i, fftSize)
                weighted += w * envelope[i].toDouble()
                weightSum += w
            }
            if (weightSum > 0.0) {
                val mean = weighted / weightSum
                for (i in 0 until fftSize) envelope[i] = (envelope[i].toDouble() - mean).toFloat()
            }
        }

        val analyzer = SpectrumAnalyzer(
            sampleRate = envelopeSampleRate,
            fftSize = fftSize,
            window = options.window,
            subtractDc = options.subtractDc,
        )
        val frame = try {
            analyzer.analyze(envelope, 0L)
        } finally {
            analyzer.close()
        }
        val frequencies = FloatArray(frame.binCount) { it * envelopeSampleRate.toFloat() / fftSize }
        return EnvelopeSpectrumResult(
            modulationFrequenciesHz = frequencies,
            levelsDb = frame.binsDb,
            envelopeSampleRate = envelopeSampleRate,
            envelopeBandwidthHz = effectiveBandwidth,
            fftSize = fftSize,
            decimationFactor = decimation,
            bandLowHz = bandLow,
            bandHighHz = bandHigh,
            window = options.window,
            subtractDc = options.subtractDc,
        )
    }

    /**
     * Strongest local modulation peaks, strongest first.
     *
     * Candidates are local maxima of the full spectrum refined by
     * [PeakDetector]; a candidate is kept when its refined frequency lies in
     * `[minHz, maxHz]`, its [ModulationPeak.prominenceDb] is at least
     * [minProminenceDb], and it is at least 6 dB above the window leakage
     * predicted from stronger peaks within 32 bins (see [passesLeakageGate]),
     * so a strong tone's own window sidelobes are not reported as separate
     * modulations. The default range stops at the effective envelope
     * bandwidth, above which the detector response is rolling off. Window
     * sidelobes of strong tones further than 32 bins away, and very weak
     * features below the window's sidelobe floor, are still not reliable; use
     * a low-sidelobe window (e.g. [WindowFunction.BLACKMAN_HARRIS]) for very
     * weak modulations.
     */
    fun topPeaks(
        result: EnvelopeSpectrumResult,
        maxPeaks: Int = 5,
        minHz: Float = 0f,
        maxHz: Float = result.envelopeBandwidthHz,
        minProminenceDb: Float = 6f,
    ): List<ModulationPeak> {
        if (maxPeaks <= 0 || !minHz.isFinite() || !maxHz.isFinite() || minHz > maxHz) return emptyList()
        val shoulderOffset = shoulderOffsetBins(result.window)
        val peaks = findLocalPeaks(result)
        val out = ArrayList<ModulationPeak>(maxPeaks.coerceAtMost(peaks.size))
        for (p in peaks) {
            if (p.frequencyHz < minHz || p.frequencyHz > maxHz) continue
            val prominence = prominenceDb(result.levelsDb, p.bin, shoulderOffset)
            if (prominence < minProminenceDb) continue
            if (!passesLeakageGate(result, peaks, p)) continue
            out += ModulationPeak(p.frequencyHz, p.db, p.bin, prominence)
            if (out.size >= maxPeaks) break
        }
        return out
    }

    /**
     * Local modulation peaks within `+/- maxOffsetHz` of [centerHz], excluding
     * the center peak itself, strongest first. Each returned sideband carries
     * its signed [ModulationSideband.offsetHz] and the same local prominence
     * used by [topPeaks].
     *
     * Like [topPeaks], candidates are rejected when they are not at least 6 dB
     * above the window leakage predicted from stronger peaks within 32 bins,
     * so the center tone's own sidelobes (and those of nearby stronger tones)
     * are not reported as sidebands. Sidebands closer to a strong tone than
     * the window's main lobe cannot be resolved; use a low-sidelobe window for
     * weak sidebands.
     */
    fun sidebands(
        result: EnvelopeSpectrumResult,
        centerHz: Float,
        maxOffsetHz: Float = 20f,
        maxSidebands: Int = 8,
        minProminenceDb: Float = 6f,
    ): List<ModulationSideband> {
        if (maxSidebands <= 0 || !centerHz.isFinite() || !maxOffsetHz.isFinite() || maxOffsetHz <= 0f) {
            return emptyList()
        }
        val binWidth = result.binWidthHz
        if (!(binWidth > 0f) || !binWidth.isFinite()) return emptyList()
        val centerBin = (centerHz / binWidth).roundToInt()
        val shoulderOffset = shoulderOffsetBins(result.window)
        val peaks = findLocalPeaks(result)
        val centerPeak = peaks
            .filter { abs(it.bin - centerBin) <= 1 }
            .minByOrNull { abs(it.frequencyHz - centerHz) }
        val excludedBin = centerPeak?.bin ?: centerBin
        val out = ArrayList<ModulationSideband>(maxSidebands.coerceAtMost(peaks.size))
        for (p in peaks) {
            if (p.bin == excludedBin || p.bin == centerBin) continue
            val offset = p.frequencyHz - centerHz
            if (abs(offset) > maxOffsetHz) continue
            val prominence = prominenceDb(result.levelsDb, p.bin, shoulderOffset)
            if (prominence < minProminenceDb) continue
            if (!passesLeakageGate(result, peaks, p)) continue
            out += ModulationSideband(centerHz, offset, p.frequencyHz, p.db, p.bin, prominence)
            if (out.size >= maxSidebands) break
        }
        return out
    }

    /**
     * True when [candidate] is at least [LEAKAGE_MARGIN_LINEAR] (6 dB) above
     * the amplitude predicted by the window leakage of every peak that is at
     * least as strong and lies within [LEAKAGE_CHECK_RADIUS_BINS] bins. The
     * prediction uses the exact continuous window transform at the refined
     * peak frequencies, so sidelobes of a strong tone stay below the threshold
     * and are not reported as separate modulations. Leakage from strong tones
     * further than the radius is not modelled.
     */
    private fun passesLeakageGate(
        result: EnvelopeSpectrumResult,
        peaks: List<SpectrumPeak>,
        candidate: SpectrumPeak,
    ): Boolean {
        val binWidth = result.binWidthHz
        if (!(binWidth > 0f)) return true
        val candidateAmplitude = dbToAmplitude(candidate.db)
        var leakage = 0.0
        for (p in peaks) {
            if (p === candidate || p.db < candidate.db) continue
            val offsetBins = ((candidate.frequencyHz - p.frequencyHz) / binWidth).toDouble()
            if (abs(offsetBins) > LEAKAGE_CHECK_RADIUS_BINS) continue
            leakage += dbToAmplitude(p.db) * windowMagnitude(result.window, result.fftSize, offsetBins)
        }
        return candidateAmplitude >= LEAKAGE_MARGIN_LINEAR * leakage
    }

    private fun dbToAmplitude(db: Float): Double = 10.0.pow(db.toDouble() / 20.0)

    /**
     * Largest divisor of [sampleRate] that is at most
     * `sampleRate / (OVERSAMPLING * bandwidthHz)`, or 1 when that is below 2.
     * Choosing a divisor keeps the envelope sample rate an integer.
     */
    private fun chooseDecimationFactor(sampleRate: Int, bandwidthHz: Float): Int {
        val maxFactor = (sampleRate / (OVERSAMPLING * bandwidthHz)).toInt()
        if (maxFactor <= 1) return 1
        var best = 1
        var d = 1
        while (d <= sampleRate / d) {
            if (sampleRate % d == 0) {
                if (d <= maxFactor && d > best) best = d
                val other = sampleRate / d
                if (other <= maxFactor && other > best) best = other
            }
            d++
        }
        return best
    }

    private fun findLocalPeaks(result: EnvelopeSpectrumResult): List<SpectrumPeak> {
        val frame = result.toSpectrumFrame(0L)
        return PeakDetector.findPeaks(
            frame = frame,
            minHz = 0f,
            maxHz = result.envelopeSampleRate / 2f,
            maxPeaks = frame.binCount,
            window = result.window,
        )
    }

    /** One bin beyond half the window's main-lobe width: the first shoulder outside the main lobe. */
    private fun shoulderOffsetBins(window: WindowFunction): Int =
        ceil(PeakDetector.mainLobeWidthBins(window) / 2f).toInt() + 1

    private fun prominenceDb(db: FloatArray, bin: Int, shoulderOffset: Int): Float {
        val n = db.size
        var shoulder = Float.NEGATIVE_INFINITY
        var found = false
        val left = bin - shoulderOffset
        if (left in 1 until n) {
            shoulder = max(shoulder, db[left])
            found = true
        }
        val right = bin + shoulderOffset
        if (right in 1 until n) {
            shoulder = max(shoulder, db[right])
            found = true
        }
        if (!found) {
            if (bin - 1 in 1 until n) {
                shoulder = max(shoulder, db[bin - 1])
                found = true
            }
            if (bin + 1 in 1 until n) {
                shoulder = max(shoulder, db[bin + 1])
                found = true
            }
        }
        return if (found) db[bin] - shoulder else 0f
    }

    /**
     * Normalized magnitude of [window]'s continuous transform at [offsetBins]
     * bins from its center; 1.0 at zero offset.
     */
    private fun windowMagnitude(window: WindowFunction, fftSize: Int, offsetBins: Double): Double {
        val sum = window.coherentSum(fftSize)
        if (sum <= 0.0) return 0.0
        var re = 0.0
        var im = 0.0
        for (n in 0 until fftSize) {
            val w = window.coefficient(n, fftSize)
            val angle = -2.0 * PI * offsetBins * n / fftSize
            re += w * cos(angle)
            im += w * sin(angle)
        }
        return hypot(re, im) / sum
    }
}

/**
 * Double-precision transposed-direct-form-II biquad low-pass with the same RBJ
 * cookbook coefficients as [BiquadFilter], used for the envelope low-pass so
 * that the narrow 6th-order sections do not accumulate float32 state-rounding
 * spurs at harmonics of the modulation.
 */
private class DoubleBiquadLowPass(frequencyHz: Float, q: Float, sampleRate: Int) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var z1 = 0.0
    private var z2 = 0.0

    init {
        val w0 = 2.0 * PI * frequencyHz / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 - cosW0) / 2.0) / a0
        b1 = (1.0 - cosW0) / a0
        b2 = ((1.0 - cosW0) / 2.0) / a0
        a1 = -2.0 * cosW0 / a0
        a2 = (1.0 - alpha) / a0
    }

    fun process(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}
