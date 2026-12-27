package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** How a [SpectrumFrame]'s bins were produced. */
enum class AnalysisMode { FFT, THIRD_OCTAVE, CQT }

/**
 * Frequency span whose bins an analyzer must keep up to date. Bins outside
 * the span (plus a small interpolation margin owned by each analyzer) are
 * filled with the analyzer floor instead of being computed.
 */
data class SpectrumComputeWindow(val minHz: Float, val maxHz: Float) {
    init {
        require(minHz.isFinite() && maxHz.isFinite() && minHz > 0f && maxHz > minHz) {
            "Invalid spectrum compute window [$minHz, $maxHz] Hz"
        }
    }
}

data class SpectrumFrame(
    val sampleRate: Int,
    /**
     * FFT length for [AnalysisMode.FFT]; 0 for the band-based analyses whose
     * resolution is described by [binFrequenciesHz] instead.
     */
    val fftSize: Int,
    /** Power/amplitude values in dBFS for bins 0..fftSize/2 (inclusive). */
    val binsDb: FloatArray,
    val timestampMs: Long,
    /**
     * Ascending bin centre frequencies for non-uniform analyses such as
     * 1/3-octave bands or a constant-Q transform. Null means the linear FFT
     * layout 0..Nyquist with [binWidthHz] spacing.
     */
    val binFrequenciesHz: FloatArray? = null,
    val analysisMode: AnalysisMode = AnalysisMode.FFT,
    /**
     * Processing context stamped by the analysis session when the frame was
     * produced. Null for frames that were not produced by a session (for
     * example synthetic test frames).
     */
    val provenance: FrameProvenance? = null,
    /**
     * Inclusive bin range that was actually computed for this frame, or null
     * when every bin was computed. Bins outside the range hold the analyzer
     * floor value (never a real measurement) and should only be used as a
     * transient fallback until a frame covering the requested span arrives.
     */
    val computedRange: IntRange? = null,
) {
    init {
        require(binsDb.isNotEmpty()) { "binsDb must not be empty" }
        if (binFrequenciesHz != null) {
            require(binFrequenciesHz.size == binsDb.size) {
                "binFrequenciesHz size ${binFrequenciesHz.size} != bin count ${binsDb.size}"
            }
            for (i in 1 until binFrequenciesHz.size) {
                require(binFrequenciesHz[i] > binFrequenciesHz[i - 1]) {
                    "binFrequenciesHz must be strictly ascending"
                }
            }
        } else {
            require(fftSize > 0) { "fftSize must be positive for a uniform FFT frame" }
        }
    }

    val binCount: Int get() = binsDb.size
    val isUniformFft: Boolean get() = binFrequenciesHz == null
    val binWidthHz: Float get() = if (binFrequenciesHz == null) sampleRate.toFloat() / fftSize else 0f
    val isFullSpectrum: Boolean
        get() {
            val range = computedRange ?: return true
            return range.first <= 0 && range.last >= binCount - 1
        }

    /** Centre frequency of [bin] in hertz. */
    fun frequencyOfBin(bin: Int): Float {
        val index = bin.coerceIn(0, binCount - 1)
        val freqs = binFrequenciesHz
        return if (freqs == null) index * sampleRate.toFloat() / fftSize else freqs[index]
    }

    /**
     * Nearest bin index for [freqHz]. FFT bins keep their historical
     * floor(freq / binWidth) mapping; non-uniform frames use the closest
     * band centre because there is no constant bin width to divide by.
     */
    fun binForFrequency(freqHz: Float): Int {
        val freqs = binFrequenciesHz
        if (freqs == null) {
            return (freqHz * fftSize / sampleRate).toInt().coerceIn(0, binCount - 1)
        }
        val last = freqs.size - 1
        if (freqHz <= freqs[0]) return 0
        if (freqHz >= freqs[last]) return last
        var lo = 0
        var hi = last
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (freqs[mid] <= freqHz) lo = mid else hi = mid
        }
        return if (freqHz - freqs[lo] <= freqs[hi] - freqHz) lo else hi
    }

    /**
     * Inclusive bin range for the analysis band [minHz, maxHz], or null when
     * no bin centre lies inside it. Uniform FFT frames retain their original
     * truncated-bin bounds.
     */
    fun binsForRange(minHz: Float, maxHz: Float): IntRange? {
        if (maxHz < minHz) return null
        val freqs = binFrequenciesHz
        if (freqs == null) {
            val lo = binForFrequency(minHz).coerceIn(0, binCount - 1)
            val hi = binForFrequency(maxHz).coerceIn(lo, binCount - 1)
            return lo..hi
        }
        var lo = 0
        var hi = freqs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (freqs[mid] < minHz) lo = mid + 1 else hi = mid
        }
        val first = lo
        lo = 0
        hi = freqs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (freqs[mid] <= maxHz) lo = mid + 1 else hi = mid
        }
        val last = lo - 1
        return if (last >= first) first..last else null
    }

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
     * @param computeWindow optional frequency span to convert to dB; the FFT
     *   transform itself is always computed in full. Bins outside the span
     *   (plus one bin of margin on each side) keep [floorDb].
     */
    fun analyze(
        input: FloatArray,
        timestampMs: Long = System.currentTimeMillis(),
        computeWindow: SpectrumComputeWindow? = null,
    ): SpectrumFrame {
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
        val range: IntRange? = if (computeWindow == null) {
            null
        } else {
            val low = floor(computeWindow.minHz.toDouble() * fftSize / sampleRate).toInt() - 1
            val high = ceil(computeWindow.maxHz.toDouble() * fftSize / sampleRate).toInt() + 1
            low.coerceIn(0, binCount - 1)..high.coerceIn(0, binCount - 1)
        }
        val db = if (range == null) FloatArray(binCount) else FloatArray(binCount).also { it.fill(floorDb) }
        val floor = 10.0.pow(floorDb / 20.0)
        val invSum = 1.0 / windowSum

        fun ampToDb(amp: Double): Float {
            val a = amp.coerceAtLeast(floor)
            return (20.0 * log10(a)).toFloat()
        }

        val nyquist = fftSize / 2
        val from = range?.first ?: 0
        val to = range?.last ?: nyquist
        if (from == 0) db[0] = ampToDb(abs(packed[0].toDouble()) * invSum)
        if (to >= nyquist) db[nyquist] = ampToDb(abs(packed[1].toDouble()) * invSum)
        for (k in maxOf(1, from)..minOf(nyquist - 1, to)) {
            val re = packed[2 * k].toDouble()
            val im = packed[2 * k + 1].toDouble()
            val amplitude = 2.0 * kotlin.math.hypot(re, im) * invSum
            db[k] = ampToDb(amplitude)
        }
        return SpectrumFrame(sampleRate, fftSize, db, timestampMs, computedRange = range)
    }

    /** Releases the underlying engine, including its native PFFFT setup. */
    override fun close() {
        engine.close()
    }
}
