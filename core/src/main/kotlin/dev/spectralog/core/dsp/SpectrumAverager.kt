package dev.spectralog.core.dsp

import kotlin.math.exp
import kotlin.math.ln

/** Analyzer-level spectrum averaging applied before frames are displayed or measured. */
enum class SpectrumAveraging { NONE, POWER_AVERAGE, EXPONENTIAL }

/**
 * Averages [SpectrumFrame] power across analyzer frames.
 *
 * [SpectrumAveraging.POWER_AVERAGE] is a sliding arithmetic mean of linear power
 * over the most recent [frames] frames. [SpectrumAveraging.EXPONENTIAL] is a
 * time-based exponential moving average of linear power with the given
 * [timeConstantMs]. Both preserve the frame metadata and the dBFS calibration;
 * bins are converted to linear power for averaging and back to dBFS afterwards.
 *
 * Only bins inside [SpectrumFrame.computedRange] are converted and averaged.
 * Bins outside the range keep the incoming frame's floor value, never enter the
 * averaging history, and start fresh if a later frame brings them into range.
 * Bins that stay inside the range across a range change keep their history.
 *
 * A new instance must be created when the analysis configuration changes.
 */
class SpectrumAverager(
    val mode: SpectrumAveraging = SpectrumAveraging.NONE,
    val frames: Int = DEFAULT_FRAMES,
    val timeConstantMs: Float = DEFAULT_TIME_CONSTANT_MS,
) {
    init {
        require(frames >= 1) { "frames must be positive" }
        require(timeConstantMs > 0f) { "timeConstantMs must be positive" }
    }

    private var binCount = -1
    private var ring: Array<FloatArray> = emptyArray()
    private var ringPosition = 0
    private var binFilled = IntArray(0)
    private var powerSum = FloatArray(0)
    private var exponentialPower = FloatArray(0)
    private var binPrimed = BooleanArray(0)
    private var activeFirst = 0
    private var activeLast = -1
    private var lastTimestampMs = 0L
    private var hasExponentialFrame = false

    fun reset() {
        binCount = -1
        ring = emptyArray()
        ringPosition = 0
        binFilled = IntArray(0)
        powerSum = FloatArray(0)
        exponentialPower = FloatArray(0)
        binPrimed = BooleanArray(0)
        activeFirst = 0
        activeLast = -1
        lastTimestampMs = 0L
        hasExponentialFrame = false
    }

    /**
     * Averages [frame] and returns a new frame with the same metadata.
     *
     * [outDb] optionally supplies the output buffer; it must have
     * [SpectrumFrame.binCount] entries and must not alias the input frame's
     * arrays. The default path allocates a fresh array because callers retain
     * the returned frame asynchronously. Modes that return [frame] unchanged
     * (NONE, or POWER_AVERAGE with one frame) do not write to [outDb].
     */
    fun process(frame: SpectrumFrame, outDb: FloatArray? = null): SpectrumFrame {
        val n = frame.binCount
        val input = frame.binsDb
        if (outDb != null) {
            require(outDb.size == n) { "outDb must have $n entries" }
            require(outDb !== input && outDb !== frame.binFrequenciesHz) {
                "outDb must be a separate output buffer"
            }
        }
        if (mode == SpectrumAveraging.NONE ||
            (mode == SpectrumAveraging.POWER_AVERAGE && frames == 1)
        ) {
            return frame
        }
        ensureState(n)
        val range = frame.computedRange
        val first: Int
        val last: Int
        if (range == null || range.isEmpty() || (range.first <= 0 && range.last >= n - 1)) {
            first = 0
            last = n - 1
        } else {
            first = range.first.coerceIn(0, n - 1)
            last = range.last.coerceIn(0, n - 1)
        }
        if (first != activeFirst || last != activeLast) {
            if (activeFirst <= activeLast) {
                for (b in activeFirst..activeLast) {
                    if (b < first || b > last) clearBinState(b)
                }
            }
            for (b in first..last) {
                if (b < activeFirst || b > activeLast) clearBinState(b)
            }
            activeFirst = first
            activeLast = last
        }
        val db = outDb ?: FloatArray(n)
        for (b in 0 until first) db[b] = input[b]
        for (b in last + 1 until n) db[b] = input[b]
        when (mode) {
            SpectrumAveraging.POWER_AVERAGE -> {
                val slot = ring[ringPosition]
                for (b in first..last) {
                    val power = powerOf(input[b])
                    val filled = binFilled[b]
                    if (filled == frames) {
                        powerSum[b] += power - slot[b]
                    } else {
                        powerSum[b] += power
                        binFilled[b] = filled + 1
                    }
                    slot[b] = power
                    db[b] = dbOf(powerSum[b] / binFilled[b].toFloat())
                }
                ringPosition++
                if (ringPosition == frames) ringPosition = 0
            }
            SpectrumAveraging.EXPONENTIAL -> {
                val alpha = if (!hasExponentialFrame) {
                    1f
                } else {
                    val dt = (frame.timestampMs - lastTimestampMs).coerceAtLeast(0L)
                    if (dt == 0L) {
                        0f
                    } else {
                        (1.0 - exp(-dt.toDouble() / timeConstantMs.toDouble())).toFloat()
                    }
                }
                hasExponentialFrame = true
                lastTimestampMs = frame.timestampMs
                if (alpha >= 1f) {
                    for (b in first..last) {
                        val power = powerOf(input[b])
                        exponentialPower[b] = power
                        binPrimed[b] = true
                        db[b] = dbOf(exponentialPower[b])
                    }
                } else if (alpha > 0f) {
                    for (b in first..last) {
                        val power = powerOf(input[b])
                        val updated = if (binPrimed[b]) {
                            exponentialPower[b] + alpha * (power - exponentialPower[b])
                        } else {
                            power
                        }
                        exponentialPower[b] = updated
                        binPrimed[b] = true
                        db[b] = dbOf(updated)
                    }
                } else {
                    for (b in first..last) {
                        val power = powerOf(input[b])
                        if (!binPrimed[b]) {
                            exponentialPower[b] = power
                            binPrimed[b] = true
                        }
                        db[b] = dbOf(exponentialPower[b])
                    }
                }
            }
            SpectrumAveraging.NONE -> error("unreachable")
        }
        return SpectrumFrame(
            sampleRate = frame.sampleRate,
            fftSize = frame.fftSize,
            binsDb = db,
            timestampMs = frame.timestampMs,
            binFrequenciesHz = frame.binFrequenciesHz,
            analysisMode = frame.analysisMode,
            provenance = frame.provenance,
            computedRange = frame.computedRange,
        )
    }

    private fun ensureState(n: Int) {
        if (n == binCount) return
        binCount = n
        ring = Array(frames) { FloatArray(n) }
        ringPosition = 0
        binFilled = IntArray(n)
        powerSum = FloatArray(n)
        exponentialPower = FloatArray(n)
        binPrimed = BooleanArray(n)
        activeFirst = 0
        activeLast = -1
        lastTimestampMs = 0L
        hasExponentialFrame = false
    }

    private fun clearBinState(bin: Int) {
        powerSum[bin] = 0f
        binFilled[bin] = 0
        exponentialPower[bin] = 0f
        binPrimed[bin] = false
    }

    private fun powerOf(db: Float): Float = exp(db.toDouble() * LOG_10_TO_LN).toFloat()

    private fun dbOf(power: Float): Float =
        (LN_TO_DB * ln(power.coerceAtLeast(MIN_POWER).toDouble())).toFloat()

    private companion object {
        const val DEFAULT_FRAMES = 8
        const val DEFAULT_TIME_CONSTANT_MS = 500f
        const val MIN_POWER = 1e-30f

        /** ln(10) / 10: converts dB to natural-log power units. */
        const val LOG_10_TO_LN = 0.23025850929940458

        /** 10 / ln(10): converts natural-log power units back to dB. */
        const val LN_TO_DB = 4.342944819032518
    }
}
