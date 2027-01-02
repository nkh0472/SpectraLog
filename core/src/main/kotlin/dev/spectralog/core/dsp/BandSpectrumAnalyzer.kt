package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Streaming fractional-octave / constant-Q style analyser.
 *
 * Each band is a resonant RBJ band-pass whose output power is averaged over
 * one analysis hop and then smoothed with a per-band time constant derived
 * from the filter's own decay time. A full-scale sine exactly at a band
 * centre reads 0 dBFS (the 2x factor turns the mean square of a unit
 * amplitude sine, 0.5, into an amplitude of 1.0).
 *
 * With a [SpectrumComputeWindow] only the bands in the active span (visible
 * centres plus one interpolation neighbour on each side) are filtered. Hidden
 * bands read [floorDb] and keep no stale state: a band is cleared once when it
 * leaves the active span and starts fresh when it re-enters, so its output
 * never depends on samples processed while it was hidden.
 *
 * An optional [backend] can take over the per-band filter, smoothing and dB
 * work (for example a native kernel), while the analyzer keeps deciding the
 * active span, the reset events and the floor fill. Without a backend the
 * analyzer's built-in Kotlin implementation runs unchanged. The analyzer owns
 * an injected backend and closes it from [close].
 */
class BandSpectrumAnalyzer(
    val sampleRate: Int,
    centerFrequenciesHz: FloatArray,
    val q: Float,
    val analysisMode: AnalysisMode,
    val floorDb: Float = -140f,
    backend: BandBackend? = null,
) : AutoCloseable {
    private val centers: FloatArray = centerFrequenciesHz.copyOf()
    private val filters: Array<BiquadFilter>
    private val powers = DoubleArray(centers.size)
    private val primed = BooleanArray(centers.size)
    private val timeConstants = DoubleArray(centers.size)
    private val floorAmplitude = 10.0.pow(floorDb / 20.0)
    private val backend: BandBackend? = backend
    private val backendAlpha: FloatArray? = if (backend != null) FloatArray(centers.size) else null
    /** Active band span of the previous hop; 0..-1 before the first hop. */
    private var activeFirst = 0
    private var activeLast = -1
    private var closed = false

    init {
        require(analysisMode != AnalysisMode.FFT) { "BandSpectrumAnalyzer requires a band-based mode" }
        require(centers.isNotEmpty()) { "At least one band is required" }
        require(q > 0f) { "q must be positive" }
        require(backend == null || (backend.bandCount == centers.size && backend.internalSampleRate == sampleRate)) {
            "backend must have ${centers.size} bands at $sampleRate Hz"
        }
        for (i in centers.indices) {
            require(centers[i] > 0f && centers[i] < sampleRate / 2f) {
                "Band centre ${centers[i]} Hz must be inside (0, Nyquist)"
            }
            if (i > 0) require(centers[i] > centers[i - 1]) { "Band centres must be ascending" }
            // 1/e decay time of the resonator; smoothing faster than this just
            // follows the ripple of the filtered hop.
            timeConstants[i] = max(0.02, q / (PI * centers[i]))
        }
        filters = Array(centers.size) { i ->
            BiquadFilter(BiquadFilter.Type.BAND_PASS, centers[i], q, sampleRate)
        }
    }

    val bandCount: Int get() = centers.size

    /**
     * Processes one hop of [length] samples starting at [offset].
     *
     * When [computeWindow] is non-null only the active band span is updated;
     * the returned frame still holds every band, with [floorDb] outside the
     * span and the same [SpectrumFrame.computedRange] as a full-band pass.
     *
     * @param outDb optional caller-owned buffer of [bandCount] entries that
     * receives the output. When supplied, the returned frame's
     * [SpectrumFrame.binsDb] is this array (no copy), so the caller must not
     * overwrite it while the frame is still in use. When null a new array is
     * allocated, keeping frames independent.
     */
    fun analyze(
        samples: FloatArray,
        offset: Int = 0,
        length: Int = samples.size,
        timestampMs: Long = System.currentTimeMillis(),
        computeWindow: SpectrumComputeWindow? = null,
        outDb: FloatArray? = null,
    ): SpectrumFrame {
        require(length > 0) { "length must be positive" }
        require(offset >= 0 && offset + length <= samples.size) { "range is outside samples" }
        require(outDb == null || outDb.size == centers.size) { "outDb must have ${centers.size} entries" }
        require(outDb !== samples && outDb !== centers) { "outDb must be a separate output buffer" }
        val hopSeconds = length.toDouble() / sampleRate
        val end = offset + length
        val range: IntRange? = if (computeWindow == null) {
            null
        } else {
            var first = 0
            while (first < centers.size && centers[first] < computeWindow.minHz) first++
            var last = centers.size - 1
            while (last >= 0 && centers[last] > computeWindow.maxHz) last--
            // One band on each side is kept because the display interpolates
            // between neighbouring band centres.
            (first - 1).coerceIn(0, centers.size - 1)..
                maxOf(last + 1, first).coerceIn(0, centers.size - 1)
        }
        val firstBand = range?.first ?: 0
        val lastBand = range?.last ?: (centers.size - 1)
        if (firstBand != activeFirst || lastBand != activeLast) {
            // State follows the active span: bands that leave are cleared once
            // (no per-hop resets while hidden), and bands that enter start like
            // a freshly created analyser.
            if (backend != null) {
                for (b in activeFirst..activeLast) {
                    if (b < firstBand || b > lastBand) backend.resetBands(b..b)
                }
                for (b in firstBand..lastBand) {
                    if (b < activeFirst || b > activeLast) backend.resetBands(b..b)
                }
            } else {
                for (b in activeFirst..activeLast) {
                    if (b < firstBand || b > lastBand) clearBandState(b)
                }
                for (b in firstBand..lastBand) {
                    if (b < activeFirst || b > activeLast) clearBandState(b)
                }
            }
            activeFirst = firstBand
            activeLast = lastBand
        }
        val db = outDb ?: FloatArray(centers.size)
        for (b in 0 until firstBand) db[b] = floorDb
        for (b in lastBand + 1 until centers.size) db[b] = floorDb
        if (backend != null) {
            val alpha = backendAlpha!!
            for (b in firstBand..lastBand) {
                alpha[b] = (1.0 - exp(-hopSeconds / timeConstants[b])).toFloat()
            }
            backend.analyzeHop(samples, offset, length, firstBand..lastBand, alpha, db)
        } else {
            for (b in firstBand..lastBand) {
                val meanPower = bandPowerSum(b, samples, offset, end) / length
                val alpha = 1.0 - exp(-hopSeconds / timeConstants[b])
                val smoothed = if (primed[b]) powers[b] + alpha * (meanPower - powers[b]) else meanPower
                powers[b] = smoothed
                primed[b] = true
                val amplitude = sqrt(2.0 * smoothed).coerceAtLeast(floorAmplitude)
                db[b] = (20.0 * log10(amplitude)).toFloat()
            }
        }
        return SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = 0,
            binsDb = db,
            timestampMs = timestampMs,
            binFrequenciesHz = centers,
            analysisMode = analysisMode,
            computedRange = range,
        )
    }

    private fun clearBandState(band: Int) {
        filters[band].reset()
        powers[band] = 0.0
        primed[band] = false
    }

    private fun bandPowerSum(band: Int, samples: FloatArray, offset: Int, end: Int): Double {
        val filter = filters[band]
        var sum = 0.0
        for (i in offset until end) {
            val y = filter.process(samples[i])
            sum += y * y
        }
        return sum
    }

    /** Clears filter histories and smoothing state (start a fresh analysis). */
    fun reset() {
        if (backend != null) {
            backend.reset()
        } else {
            for (band in centers.indices) clearBandState(band)
        }
        activeFirst = 0
        activeLast = -1
    }

    override fun close() {
        if (closed) return
        closed = true
        activeFirst = 0
        activeLast = -1
        if (backend != null) {
            backend.reset()
            backend.close()
        } else {
            reset()
        }
    }
}

/** Nominal base-ten (IEC 61260 style) 1/3-octave centre frequencies up to 20 kHz. */
object ThirdOctave {
    val NOMINAL_CENTERS_HZ: FloatArray = floatArrayOf(
        20f, 25f, 31.5f, 40f, 50f, 63f, 80f, 100f, 125f, 160f, 200f, 250f,
        315f, 400f, 500f, 630f, 800f, 1000f, 1250f, 1600f, 2000f, 2500f,
        3150f, 4000f, 5000f, 6300f, 8000f, 10000f, 12500f, 16000f, 20000f,
    )

    /** Q so the -3 dB edges span one third of an octave. */
    val Q: Float = (1.0 / (2.0.pow(1.0 / 6.0) - 2.0.pow(-1.0 / 6.0))).toFloat()

    fun centerFrequencies(
        sampleRate: Int,
        maxHz: Float = minOf(20000f, 0.45f * sampleRate),
    ): FloatArray = NOMINAL_CENTERS_HZ.filter { it <= maxHz }.toFloatArray()

    fun create(
        sampleRate: Int,
        analysisMode: AnalysisMode = AnalysisMode.THIRD_OCTAVE,
        floorDb: Float = -140f,
    ): BandSpectrumAnalyzer = BandSpectrumAnalyzer(
        sampleRate = sampleRate,
        centerFrequenciesHz = centerFrequencies(sampleRate),
        q = Q,
        analysisMode = analysisMode,
        floorDb = floorDb,
    )
}

/** Constant-Q analysis with geometric bins per octave starting at 20 Hz. */
object ConstantQ {
    const val BINS_PER_OCTAVE = 24

    /** Selectable bins-per-octave steps exposed by the app; the default is [BINS_PER_OCTAVE]. */
    val SUPPORTED_BINS_PER_OCTAVE: List<Int> = listOf(12, BINS_PER_OCTAVE, 48)

    /** Q derived from the bin spacing so adjacent bins meet at their -3 dB edges. */
    fun qFor(binsPerOctave: Int = BINS_PER_OCTAVE): Float {
        require(binsPerOctave > 0) { "binsPerOctave must be positive" }
        return (1.0 / (2.0.pow(1.0 / binsPerOctave) - 1.0)).toFloat()
    }

    val Q: Float = qFor()

    fun centerFrequencies(
        sampleRate: Int,
        minHz: Float = 20f,
        maxHz: Float = minOf(20000f, 0.45f * sampleRate),
        binsPerOctave: Int = BINS_PER_OCTAVE,
    ): FloatArray {
        require(binsPerOctave > 0) { "binsPerOctave must be positive" }
        require(minHz > 0f && maxHz > minHz) { "maxHz must exceed minHz > 0" }
        val count = kotlin.math.floor(
            binsPerOctave * kotlin.math.ln((maxHz / minHz).toDouble()) / kotlin.math.ln(2.0),
        ).toInt() + 1
        val ratio = 2.0.pow(1.0 / binsPerOctave)
        return FloatArray(count) { index -> (minHz * ratio.pow(index)).toFloat() }
    }

    fun create(
        sampleRate: Int,
        floorDb: Float = -140f,
        binsPerOctave: Int = BINS_PER_OCTAVE,
    ): BandSpectrumAnalyzer = BandSpectrumAnalyzer(
        sampleRate = sampleRate,
        centerFrequenciesHz = centerFrequencies(sampleRate, binsPerOctave = binsPerOctave),
        q = qFor(binsPerOctave),
        analysisMode = AnalysisMode.CQT,
        floorDb = floorDb,
    )
}
