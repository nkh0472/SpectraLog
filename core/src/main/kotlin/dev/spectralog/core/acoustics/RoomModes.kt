package dev.spectralog.core.acoustics

import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WindowFunction
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Configuration for [RoomModeAccumulator].
 *
 * @property fftSize FFT length used for the Welch segments. Must be a power of two >= 8.
 *   The bin width is `sampleRate / fftSize`; at 48 kHz, 16384 gives 2.9 Hz and 32768 gives
 *   1.5 Hz, which is what limits frequency and Q accuracy below 300 Hz.
 * @property window analysis window applied to every segment before the FFT.
 * @property overlapFraction fraction of a segment shared with the next one (0 = non-overlapping
 *   Welch segments, 0.5 = 50 % overlap, up to 0.9).
 * @property searchMinHz lower edge of the frequency band scanned for modes (must be > 0).
 * @property searchMaxHz upper edge of the mode search band (must be below Nyquist). The acoustic
 *   tools use 300 Hz for the first room-mode region.
 * @property minProminenceDb minimum peak prominence in dB. Prominence is the peak level minus
 *   the higher of the two "key col" levels on either side: the lowest level reached before the
 *   spectrum climbs back above the peak (a neighbouring higher peak), or the edge of the
 *   `prominenceNeighborhoodHz` window when no higher peak is found. Small ripples on the top of
 *   one broad resonance therefore stay below the threshold while a distinct peak passes.
 * @property prominenceNeighborhoodHz half-width of the neighbourhood used for the prominence
 *   estimate, in Hz.
 * @property minLevelAboveNoiseDb minimum level in dB above the robust noise floor (10th
 *   percentile of the averaged spectrum inside the search band) for a local maximum to count
 *   as a mode.
 * @property maxModes maximum number of modes reported; the strongest candidates by level win.
 */
data class RoomModeOptions(
    val fftSize: Int = 16384,
    val window: WindowFunction = WindowFunction.VON_HANN,
    val overlapFraction: Float = 0.5f,
    val searchMinHz: Float = 20f,
    val searchMaxHz: Float = 300f,
    val minProminenceDb: Float = 4f,
    val prominenceNeighborhoodHz: Float = 30f,
    val minLevelAboveNoiseDb: Float = 10f,
    val maxModes: Int = 20,
) {
    init {
        require(fftSize >= 8 && fftSize and (fftSize - 1) == 0) {
            "fftSize must be a power of two >= 8"
        }
        require(overlapFraction in 0f..0.9f) { "overlapFraction must be in 0..0.9" }
        require(searchMinHz > 0f && searchMinHz.isFinite()) { "searchMinHz must be positive" }
        require(searchMaxHz > searchMinHz) { "searchMaxHz must be greater than searchMinHz" }
        require(minProminenceDb >= 0f) { "minProminenceDb must not be negative" }
        require(prominenceNeighborhoodHz > 0f) {
            "prominenceNeighborhoodHz must be positive"
        }
        require(minLevelAboveNoiseDb >= 0f) { "minLevelAboveNoiseDb must not be negative" }
        require(maxModes > 0) { "maxModes must be positive" }
    }
}

/**
 * One room-mode candidate.
 *
 * @property frequencyHz mode frequency in Hz, refined by parabolic interpolation of the
 *   averaged spectrum around the detected local maximum.
 * @property levelDb averaged amplitude level of the mode in dBFS (0 dB = full-scale sine).
 * @property bandwidthHz -3 dB bandwidth in Hz (half-power width of the averaged spectrum around
 *   the mode), or `null` when the spectrum does not fall 3 dB below the peak on both sides inside
 *   the search band.
 * @property q quality factor `frequencyHz / bandwidthHz`, or `null` when [bandwidthHz] is `null`.
 * @property resolutionLimited true when the measured -3 dB bandwidth is below 3 FFT bins, i.e.
 *   the window main lobe dominates the width and [q] is a lower bound resolved from the FFT
 *   rather than the true room decay. Broader modes are not flagged.
 */
data class RoomMode(
    val frequencyHz: Float,
    val levelDb: Float,
    val bandwidthHz: Float?,
    val q: Float?,
    val resolutionLimited: Boolean,
)

/**
 * Result of a room-mode analysis.
 *
 * @property modes detected modes sorted by frequency ascending. Use [modesByLevel] for a
 *   descending-level order.
 * @property noiseFloorDb robust noise floor (10th percentile of the averaged amplitude spectrum
 *   inside the search band) in dBFS, or `NaN` when nothing was accumulated / the band holds no
 *   bins. A low percentile is used instead of the median so strong modes and their spectral
 *   skirts do not inflate the floor.
 * @property segmentCount number of Welch segments averaged.
 * @property binWidthHz FFT bin width of the averaged spectrum in Hz.
 * @property averagedSpectrumDb averaged amplitude spectrum in dBFS (0 dB = full-scale sine),
 *   length `fftSize / 2 + 1`, bins `0..fftSize/2`. Empty when [segmentCount] is 0.
 */
class RoomModeResult(
    val modes: List<RoomMode>,
    val noiseFloorDb: Float,
    val segmentCount: Int,
    val binWidthHz: Float,
    val averagedSpectrumDb: FloatArray,
) {
    /** The same modes ordered by level descending. */
    fun modesByLevel(): List<RoomMode> = modes.sortedByDescending { it.levelDb }

    /** Number of detected modes. */
    val modeCount: Int get() = modes.size
}

/**
 * Welch-averaging room-mode (low-frequency standing wave) accumulator.
 *
 * Feed time-domain blocks with [feed] (incremental, arbitrary chunk sizes), whole recordings with
 * [addFrame], or pre-computed uniform FFT frames with [addSpectrum]. Every Welch segment is
 * windowed, transformed with [SpectrumAnalyzer] (coherent-gain compensated amplitude spectrum,
 * DC removed) and its linear power (`10^(dB/10)`) is averaged over all segments, so frames from
 * several microphone positions or excitation phases can be accumulated into one estimate
 * (power-domain averaging is the Welch 1967 method: cross terms between positions cancel on
 * average and the variance falls as `1 / sqrt(segmentCount)`).
 *
 * [analyze] then:
 * 1. Converts the averaged power back to amplitude dBFS and takes the 10th percentile of the
 *    levels inside `searchMinHz..searchMaxHz` as the robust noise floor.
 * 2. Scans for local maxima (`level[k] > level[k-1]` and `level[k] >= level[k+1]`), refines the
 *    frequency with a parabola through the three bins around the peak
 *    (`delta = 0.5 * (y[k-1] - y[k+1]) / (y[k-1] - 2 y[k] + y[k+1])`, clamped to +/-0.5 bin),
 *    and refines the level to the parabola vertex.
 * 3. Keeps peaks whose level is at least `minLevelAboveNoiseDb` above the noise floor and whose
 *    prominence (peak minus the higher of the two windowed key cols within
 *    `prominenceNeighborhoodHz`) is at least `minProminenceDb`.
 * 4. Estimates Q with the -3 dB bandwidth method: walks out from the peak bin until the averaged
 *    level drops 3 dB below the peak level on each side, linearly interpolates the crossing
 *    frequency, sets `bandwidthHz = fHigh - fLow` and `q = frequencyHz / bandwidthHz`. Below
 *    three bins the result is the window main lobe, not the mode, and is flagged
 *    `resolutionLimited`.
 * 5. Reports the strongest `maxModes` candidates sorted by frequency.
 *
 * The accumulator is not thread-safe: use one instance per measurement and confine calls to one
 * thread (or synchronise externally). The output is deterministic for a given input sequence.
 * Close the accumulator with [close] to release the FFT engine.
 *
 * Limitations:
 * - Frequency resolution is `sampleRate / fftSize`. Real room modes need a broadband or sweep
 *   excitation; the caller is responsible for a good signal-to-noise ratio across 20..300 Hz.
 * - A windowed tone never reads narrower than the window's main lobe (about 1.44 bins for Hann),
 *   so high-Q modes are reported as resolution-limited lower bounds.
 * - The 10th-percentile noise floor assumes most of the search band is background; a coloured
 *   background spectrum or a band packed with wide skirts biases it.
 * - No room correction or microphone calibration is applied; levels are relative dBFS.
 */
class RoomModeAccumulator(
    val sampleRate: Int,
    val options: RoomModeOptions = RoomModeOptions(),
) : AutoCloseable {
    private val fftSize: Int = options.fftSize
    private val binCount: Int = fftSize / 2 + 1
    private val hopSize: Int
    private val analyzer: SpectrumAnalyzer
    private val powerSum = DoubleArray(binCount)
    private var segments = 0
    private val carry = FloatArray(fftSize)
    private var carryCount = 0
    private val work = FloatArray(fftSize)

    /** FFT bin width of the accumulated spectrum in Hz. */
    val binWidthHz: Float = sampleRate.toFloat() / fftSize

    /** Number of Welch segments averaged so far. */
    val segmentCount: Int get() = segments

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(options.searchMaxHz < sampleRate / 2f) {
            "searchMaxHz must be below the Nyquist frequency"
        }
        analyzer = SpectrumAnalyzer(
            sampleRate = sampleRate,
            fftSize = fftSize,
            window = options.window,
            subtractDc = true,
        )
        hopSize = max(1, (fftSize * (1f - options.overlapFraction)).roundToInt())
    }

    /**
     * Incrementally feeds [count] samples starting at [offset]. Samples that do not yet fill a
     * segment are carried over to the next call, so any chunk size works.
     *
     * @return number of Welch segments completed by this call.
     */
    fun feed(samples: FloatArray, offset: Int = 0, count: Int = samples.size - offset): Int {
        require(offset >= 0 && count >= 0 && offset + count <= samples.size) {
            "offset/count out of bounds"
        }
        var processed = 0
        var index = offset
        val end = offset + count
        while (index < end) {
            val take = min(fftSize - carryCount, end - index)
            System.arraycopy(samples, index, carry, carryCount, take)
            carryCount += take
            index += take
            if (carryCount == fftSize) {
                process(carry)
                processed++
                val overlap = fftSize - hopSize
                if (overlap > 0) System.arraycopy(carry, hopSize, carry, 0, overlap)
                carryCount = overlap
            }
        }
        return processed
    }

    /**
     * Processes every complete Welch segment inside [samples] (starts at 0 with [hopSize] steps).
     * Requires at least [RoomModeOptions.fftSize] samples; a trailing partial segment is ignored
     * (use [feed] for streaming chunks that must be carried over).
     *
     * @return number of Welch segments processed.
     */
    fun addFrame(samples: FloatArray): Int {
        require(samples.size >= fftSize) {
            "addFrame needs at least fftSize=${fftSize} samples; use feed() for shorter chunks"
        }
        var processed = 0
        var start = 0
        while (start + fftSize <= samples.size) {
            System.arraycopy(samples, start, work, 0, fftSize)
            process(work)
            processed++
            start += hopSize
        }
        return processed
    }

    /**
     * Accumulates an already computed uniform FFT frame (amplitude dBFS per bin, as produced by
     * [SpectrumAnalyzer] / [SpectrumFrame]) from the same microphone position or another one.
     *
     * @return `true` when the frame matched the accumulator layout and was accumulated; `false`
     *   for non-uniform frames (third-octave / CQT), a different sample rate or FFT size, a bin
     *   count that is not `fftSize / 2 + 1`, or a partial frame with `computedRange` set (its
     *   uncomputed bins hold a floor value and would bias the average).
     */
    fun addSpectrum(frame: SpectrumFrame): Boolean {
        if (!frame.isUniformFft || frame.sampleRate != sampleRate || frame.fftSize != fftSize) {
            return false
        }
        if (frame.binCount != binCount || frame.computedRange != null) return false
        accumulate(frame.binsDb)
        return true
    }

    /** Clears the averaged spectrum and the streaming carry buffer. */
    fun reset() {
        powerSum.fill(0.0)
        segments = 0
        carryCount = 0
    }

    /**
     * Computes the room-mode list from the accumulated average. Does not modify the accumulator,
     * so more frames can be added and [analyze] called again.
     *
     * With no accumulated segments the result has no modes, `noiseFloorDb = NaN` and an empty
     * [RoomModeResult.averagedSpectrumDb].
     */
    fun analyze(): RoomModeResult {
        if (segments == 0) {
            return RoomModeResult(emptyList(), Float.NaN, 0, binWidthHz, FloatArray(0))
        }
        val avgDb = FloatArray(binCount) {
            (10.0 * log10(max(powerSum[it] / segments, MIN_POWER))).toFloat()
        }
        val kLo = ceil(options.searchMinHz / binWidthHz).toInt().coerceIn(1, binCount - 1)
        val kHi = floor(options.searchMaxHz / binWidthHz).toInt().coerceIn(0, binCount - 1)
        if (kHi < kLo) {
            return RoomModeResult(emptyList(), Float.NaN, segments, binWidthHz, avgDb)
        }
        val noiseFloorDb = percentile(avgDb, kLo, kHi, NOISE_FLOOR_PERCENTILE)
        val candidates = ArrayList<RoomMode>()
        val neighborhoodBins = max(1, (options.prominenceNeighborhoodHz / binWidthHz).roundToInt())
        val first = max(1, kLo)
        val last = min(binCount - 2, kHi)
        for (k in first..last) {
            val level = avgDb[k]
            if (!(level > avgDb[k - 1] && level >= avgDb[k + 1])) continue
            if (level < noiseFloorDb + options.minLevelAboveNoiseDb) continue
            val leftKey = keyCol(avgDb, k, -1, neighborhoodBins)
            val rightKey = keyCol(avgDb, k, +1, neighborhoodBins)
            val prominenceDb = level - max(leftKey, rightKey)
            if (prominenceDb < options.minProminenceDb) continue
            candidates.add(describePeak(avgDb, k))
        }
        val selected = candidates
            .sortedByDescending { it.levelDb }
            .take(options.maxModes)
            .sortedBy { it.frequencyHz }
        return RoomModeResult(selected, noiseFloorDb, segments, binWidthHz, avgDb)
    }

    /** Releases the underlying FFT engine. */
    override fun close() {
        analyzer.close()
    }

    private fun process(segment: FloatArray) {
        val frame = analyzer.analyze(segment, timestampMs = 0L)
        accumulate(frame.binsDb)
    }

    private fun accumulate(binsDb: FloatArray) {
        for (k in 0 until binCount) {
            powerSum[k] += 10.0.pow(binsDb[k] / 10.0)
        }
        segments++
    }

    private fun describePeak(avgDb: FloatArray, k: Int): RoomMode {
        val y0 = avgDb[k - 1].toDouble()
        val y1 = avgDb[k].toDouble()
        val y2 = avgDb[k + 1].toDouble()
        val denom = y0 - 2.0 * y1 + y2
        val delta = if (denom < 0.0) {
            (0.5 * (y0 - y2) / denom).coerceIn(-0.5, 0.5)
        } else {
            0.0
        }
        val frequency = ((k + delta) * binWidthHz).toFloat()
        val level = (y1 + 0.5 * (y2 - y0) * delta + 0.5 * denom * delta * delta).toFloat()
        val target = level - 3.0
        val low = minusThreeDbCrossing(avgDb, k, target, +1)
        val high = minusThreeDbCrossing(avgDb, k, target, -1)
        if (low == null || high == null) {
            return RoomMode(frequency, level, null, null, false)
        }
        val bandwidth = high - low
        if (!(bandwidth > 0f)) return RoomMode(frequency, level, null, null, false)
        return RoomMode(
            frequencyHz = frequency,
            levelDb = level,
            bandwidthHz = bandwidth,
            q = frequency / bandwidth,
            resolutionLimited = bandwidth < MIN_Q_BANDWIDTH_BINS * binWidthHz,
        )
    }

    /**
     * Key col for the peak at bin [k] on one side, used for the topographic prominence: walks
     * away from the peak in [direction] (`-1` towards lower frequencies, `+1` towards higher
     * ones) for at most [windowBins] bins and returns the lowest level seen before the spectrum
     * rises above the peak (a higher neighbouring peak), or the lowest level at the window edge
     * when no higher peak is reached.
     */
    private fun keyCol(
        avgDb: FloatArray,
        k: Int,
        direction: Int,
        windowBins: Int,
    ): Float {
        val level = avgDb[k]
        val lastBin = avgDb.size - 1
        val edge = if (direction > 0) min(lastBin, k + windowBins) else max(0, k - windowBins)
        var minimum = level
        var j = k + direction
        while (if (direction > 0) j <= edge else j >= edge) {
            val value = avgDb[j]
            if (value < minimum) minimum = value
            if (value > level) return minimum
            j += direction
        }
        return minimum
    }

    /**
     * Finds the frequency where the averaged level falls to [target], walking outward from the
     * peak bin [k]. [direction] = +1 walks towards lower frequencies, -1 towards higher ones.
     * Returns `null` when the spectrum never drops to [target] on that side.
     */
    private fun minusThreeDbCrossing(
        avgDb: FloatArray,
        k: Int,
        target: Double,
        direction: Int,
    ): Float? {
        if (direction > 0) {
            var j = k - 1
            while (j >= 0 && avgDb[j] > target) j--
            if (j < 0) return null
            val lo = avgDb[j].toDouble()
            val hi = avgDb[j + 1].toDouble()
            val frac = if (hi > lo) ((target - lo) / (hi - lo)).coerceIn(0.0, 1.0) else 0.0
            return ((j + frac) * binWidthHz).toFloat()
        }
        val lastBin = avgDb.size - 1
        var j = k + 1
        while (j <= lastBin && avgDb[j] > target) j++
        if (j > lastBin) return null
        val lo = avgDb[j].toDouble()
        val hi = avgDb[j - 1].toDouble()
        val frac = if (hi > lo) ((hi - target) / (hi - lo)).coerceIn(0.0, 1.0) else 0.0
        return ((j - frac) * binWidthHz).toFloat()
    }

    private fun percentile(values: FloatArray, from: Int, to: Int, fraction: Float): Float {
        val size = to - from + 1
        val copy = FloatArray(size)
        System.arraycopy(values, from, copy, 0, size)
        copy.sort()
        val index = ((size - 1) * fraction).roundToInt().coerceIn(0, size - 1)
        return copy[index]
    }

    private companion object {
        const val MIN_POWER = 1e-30
        const val MIN_Q_BANDWIDTH_BINS = 3f
        const val NOISE_FLOOR_PERCENTILE = 0.1f
    }
}

/**
 * One-shot room-mode analysis for a whole recording (or any block of at least
 * [RoomModeOptions.fftSize] samples): equivalent to creating a [RoomModeAccumulator], calling
 * [RoomModeAccumulator.addFrame] once and returning [RoomModeAccumulator.analyze]. For
 * incremental chunks or several microphone positions use [RoomModeAccumulator] directly.
 */
object RoomModes {
    /**
     * @param samples mono microphone samples (float, -1..1 nominal).
     * @param sampleRate sample rate in Hz.
     * @param options analysis configuration; [RoomModeOptions.fftSize] must not exceed
     *   `samples.size`.
     */
    fun analyze(
        samples: FloatArray,
        sampleRate: Int,
        options: RoomModeOptions = RoomModeOptions(),
    ): RoomModeResult {
        RoomModeAccumulator(sampleRate, options).use { accumulator ->
            accumulator.addFrame(samples)
            return accumulator.analyze()
        }
    }
}
