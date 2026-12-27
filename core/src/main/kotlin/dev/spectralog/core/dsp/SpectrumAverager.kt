package dev.spectralog.core.dsp

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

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
    private var ringFilled = 0
    private var powerSum = FloatArray(0)
    private var exponentialPower = FloatArray(0)
    private var lastTimestampMs = 0L
    private var hasExponentialFrame = false

    fun reset() {
        binCount = -1
        ring = emptyArray()
        ringPosition = 0
        ringFilled = 0
        powerSum = FloatArray(0)
        exponentialPower = FloatArray(0)
        lastTimestampMs = 0L
        hasExponentialFrame = false
    }

    fun process(frame: SpectrumFrame): SpectrumFrame {
        if (mode == SpectrumAveraging.NONE ||
            (mode == SpectrumAveraging.POWER_AVERAGE && frames == 1)
        ) {
            return frame
        }
        ensureState(frame.binCount)
        val n = frame.binCount
        val power = FloatArray(n) { i -> 10.0.pow(frame.binsDb[i] / 10.0).toFloat() }
        val averaged = when (mode) {
            SpectrumAveraging.POWER_AVERAGE -> powerAverage(power, n)
            SpectrumAveraging.EXPONENTIAL -> exponentialAverage(power, n, frame.timestampMs)
            SpectrumAveraging.NONE -> error("unreachable")
        }
        val db = FloatArray(n) { i ->
            (10.0 * log10(averaged[i].coerceAtLeast(MIN_POWER).toDouble())).toFloat()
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
        ringFilled = 0
        powerSum = FloatArray(n)
        exponentialPower = FloatArray(n)
        lastTimestampMs = 0L
        hasExponentialFrame = false
    }

    private fun powerAverage(power: FloatArray, n: Int): FloatArray {
        val old = ring[ringPosition]
        ring[ringPosition] = power
        if (ringFilled == frames) {
            for (i in 0 until n) powerSum[i] += power[i] - old[i]
        } else {
            for (i in 0 until n) powerSum[i] += power[i]
            ringFilled++
        }
        ringPosition = (ringPosition + 1) % frames
        val divisor = ringFilled.toFloat()
        return FloatArray(n) { powerSum[it] / divisor }
    }

    private fun exponentialAverage(power: FloatArray, n: Int, timestampMs: Long): FloatArray {
        val alpha = if (!hasExponentialFrame) {
            1f
        } else {
            val dt = (timestampMs - lastTimestampMs).coerceAtLeast(0L)
            if (dt == 0L) {
                0f
            } else {
                (1.0 - exp(-dt.toDouble() / timeConstantMs.toDouble())).toFloat()
            }
        }
        hasExponentialFrame = true
        lastTimestampMs = timestampMs
        if (alpha >= 1f) {
            for (i in 0 until n) exponentialPower[i] = power[i]
        } else if (alpha > 0f) {
            for (i in 0 until n) {
                exponentialPower[i] += alpha * (power[i] - exponentialPower[i])
            }
        }
        return exponentialPower.copyOf()
    }

    private companion object {
        const val DEFAULT_FRAMES = 8
        const val DEFAULT_TIME_CONSTANT_MS = 500f
        const val MIN_POWER = 1e-30f
    }
}
