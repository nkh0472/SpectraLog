package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

data class SpectrumFrame(
    val sampleRate: Int,
    val fftSize: Int,
    /** Power/amplitude values in dBFS for bins 0..fftSize/2 (inclusive). */
    val binsDb: FloatArray,
    val timestampMs: Long,
) {
    val binCount: Int get() = binsDb.size
    val binWidthHz: Float get() = sampleRate.toFloat() / fftSize

    fun binForFrequency(freqHz: Float): Int =
        (freqHz * fftSize / sampleRate).toInt().coerceIn(0, binCount - 1)

    fun dbAtFrequency(freqHz: Float): Float = binsDb[binForFrequency(freqHz)]
}

/**
 * Turns a real frame into a calibrated amplitude spectrum in dBFS.
 *
 * A full-scale sine at bin k reads 0 dBFS for all windows after coherent-gain
 * compensation. The DC and Nyquist bins are not doubled.
 */
class SpectrumAnalyzer(
    val sampleRate: Int,
    val fftSize: Int,
    val window: WindowFunction = WindowFunction.VON_HANN,
    val subtractDc: Boolean = true,
    val floorDb: Float = -140f,
    fftEngine: FftEngine? = null,
) : AutoCloseable {
    private val engine: FftEngine = fftEngine ?: JTransformsFft(fftSize)
    private val windowValues = window.create(fftSize)
    private val windowSum = window.coherentSum(fftSize)
    private val work = FloatArray(fftSize)
    private val packed = FloatArray(fftSize)
    private val binCount = fftSize / 2 + 1

    init {
        require(engine.size == fftSize) { "FFT engine size ${engine.size} != $fftSize" }
        require(windowSum > 0.0) { "Window has zero coherent gain" }
    }

    /**
     * @param input normalized PCM samples in [-1, 1], length == fftSize
     */
    fun analyze(input: FloatArray, timestampMs: Long = System.currentTimeMillis()): SpectrumFrame {
        require(input.size == fftSize) { "Expected $fftSize samples, got ${input.size}" }
        for (i in 0 until fftSize) {
            work[i] = input[i] * windowValues[i]
        }
        if (subtractDc) {
            // Remove the DC of the *windowed* frame. Subtracting the unweighted
            // mean before windowing leaves a DC component because the window's
            // weighted mean differs from the plain frame mean.
            var sum = 0.0
            for (v in work) sum += v
            val mean = (sum / fftSize).toFloat()
            for (i in 0 until fftSize) work[i] -= mean
        }
        engine.forwardInto(work, packed)
        val db = FloatArray(binCount)
        val floor = 10.0.pow(floorDb / 20.0)
        val invSum = 1.0 / windowSum

        fun ampToDb(amp: Double): Float {
            val a = amp.coerceAtLeast(floor)
            return (20.0 * log10(a)).toFloat()
        }

        db[0] = ampToDb(abs(packed[0].toDouble()) * invSum)
        db[fftSize / 2] = ampToDb(abs(packed[1].toDouble()) * invSum)
        for (k in 1 until fftSize / 2) {
            val re = packed[2 * k].toDouble()
            val im = packed[2 * k + 1].toDouble()
            val amplitude = 2.0 * kotlin.math.hypot(re, im) * invSum
            db[k] = ampToDb(amplitude)
        }
        return SpectrumFrame(sampleRate, fftSize, db, timestampMs)
    }

    /** Releases the underlying engine, including its native PFFFT setup. */
    override fun close() {
        engine.close()
    }
}
