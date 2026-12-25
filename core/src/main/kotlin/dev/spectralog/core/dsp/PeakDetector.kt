package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Resolvability verdict for a detected peak.
 *
 * Exactly one label is attached to each peak. When several conditions hold
 * the first matching entry in this priority order wins:
 * 1. [LOW_SNR]  - peak SNR below [PeakDetector.LOW_SNR_THRESHOLD_DB];
 *                 the level itself is not trustworthy enough to call the peak resolved.
 * 2. [EDGE]     - the peak centre lies within one window main-lobe width (or a
 *                 minimum two-bin margin) of the band edge, so its main lobe is clipped.
 * 3. [MERGED]   - another candidate peak within one main-lobe width is at least as strong.
 * 4. [RESOLVED] - none of the above.
 */
enum class PeakResolvability {
    RESOLVED,
    MERGED,
    EDGE,
    LOW_SNR,
    ;

    /** Readout label: `resolved`, `merged`, `edge` or `low-SNR`. */
    val label: String
        get() = when (this) {
            RESOLVED -> "resolved"
            MERGED -> "merged"
            EDGE -> "edge"
            LOW_SNR -> "low-SNR"
        }
}

/**
 * Window-dependent scalloping-loss hint in dB.
 *
 * [upperBoundDb] is a conservative upper bound on how far a pure tone that
 * falls halfway between two bins can read below its true level with the given
 * window. It is independent of any particular peak and is **never applied as
 * compensation**: detected peak levels stay the raw bin levels. Windows whose
 * bound is at most [PeakDetector.NEGLIGIBLE_SCALLOPING_DB] (flat-top) report
 * [negligible] = true and [label] `"negligible"`.
 */
data class ScallopingLossHint(
    val upperBoundDb: Float,
    val negligible: Boolean,
) {
    /** Human-readable hint: `"negligible"` or e.g. `"≤ 1.42 dB"`. */
    val label: String
        get() = if (negligible) {
            "negligible"
        } else {
            "≤ ${(upperBoundDb * 100f).roundToInt() / 100.0} dB"
        }
}

/**
 * A detected spectral peak. [bin], [frequencyHz] and [db] keep their original
 * meaning. [confidence] (0..1) and [resolvability] are optional refinements;
 * both have defaults so the historical `SpectrumPeak(bin, frequencyHz, db)`
 * constructor keeps working for external callers and tests.
 */
data class SpectrumPeak(
    val bin: Int,
    val frequencyHz: Float,
    val db: Float,
    /** 0..1 quality score; see [PeakDetector.findPeaks]. */
    val confidence: Float = 1f,
    val resolvability: PeakResolvability = PeakResolvability.RESOLVED,
)

object PeakDetector {
    /** Peaks whose SNR is below this are labelled [PeakResolvability.LOW_SNR]. */
    const val LOW_SNR_THRESHOLD_DB = 6f

    /** SNR at and above which the SNR confidence factor saturates at 1. */
    const val FULL_CONFIDENCE_SNR_DB = 20f

    /** Scalloping bounds at or below this are reported as negligible. */
    const val NEGLIGIBLE_SCALLOPING_DB = 0.05f

    private const val EDGE_PENALTY = 0.35f
    private const val NEIGHBOR_MIN_FACTOR = 0.5f
    private const val WIDTH_FREE_RATIO = 1.5f
    private const val DELTA_MAX_PENALTY = 0.3f
    private const val SHOULDER_DROP_DB = 3f

    /**
     * Main-lobe width, null-to-null, in FFT bins per [WindowFunction].
     *
     * Values are the documented table in `docs/ALGORITHMS.md`
     * (Rectangular 2, Triangular 4, Welch 3, Cosine 3, von Hann 4, Hamming 4,
     * Blackman 6, Blackman-Harris 8, Flat-top ~10).
     */
    private val MAIN_LOBE_WIDTH_BINS: Map<WindowFunction, Float> = mapOf(
        WindowFunction.RECTANGULAR to 2f,
        WindowFunction.TRIANGULAR to 4f,
        WindowFunction.WELCH to 3f,
        WindowFunction.COSINE to 3f,
        WindowFunction.VON_HANN to 4f,
        WindowFunction.HAMMING to 4f,
        WindowFunction.BLACKMAN to 6f,
        WindowFunction.BLACKMAN_HARRIS to 8f,
        WindowFunction.FLAT_TOP to 10f,
    )

    /**
     * Conservative per-window scalloping-loss upper bounds in dB, rounded up
     * from the `docs/ALGORITHMS.md` table (worst case at half-bin offset).
     */
    private val SCALLOPING_LOSS_UPPER_BOUND_DB: Map<WindowFunction, Float> = mapOf(
        WindowFunction.RECTANGULAR to 3.92f,
        WindowFunction.TRIANGULAR to 1.82f,
        WindowFunction.WELCH to 2.3f,
        WindowFunction.COSINE to 2.2f,
        WindowFunction.VON_HANN to 1.42f,
        WindowFunction.HAMMING to 1.78f,
        WindowFunction.BLACKMAN to 1.1f,
        WindowFunction.BLACKMAN_HARRIS to 0.85f,
        WindowFunction.FLAT_TOP to 0.02f,
    )

    /** Null-to-null main-lobe width of [window] in FFT bins. */
    fun mainLobeWidthBins(window: WindowFunction): Float =
        MAIN_LOBE_WIDTH_BINS[window] ?: 4f

    /**
     * Scalloping-loss upper-bound hint for [window]. Purely advisory: the
     * detector never adds this back into peak levels.
     */
    fun scallopingLossHint(window: WindowFunction): ScallopingLossHint {
        val bound = SCALLOPING_LOSS_UPPER_BOUND_DB[window] ?: 1.42f
        return ScallopingLossHint(
            upperBoundDb = bound,
            negligible = bound <= NEGLIGIBLE_SCALLOPING_DB,
        )
    }

    /**
     * Finds local maxima in the analysis band, strongest first.
     *
     * Detection, filtering, ordering and truncation are unchanged from the
     * historical implementation: bins `v` with `v >= minDb`, `v > db[b-1]` and
     * `v >= db[b+1]` in `(lo+1)..(hi-1)`, sorted by descending dB, at most
     * [maxPeaks]. The default peak list therefore keeps the same bins, values
     * and order; only the optional [SpectrumPeak.confidence] and
     * [SpectrumPeak.resolvability] fields are added.
     *
     * Confidence is the product of five factors in 0..1, computed over the full
     * candidate set before `maxPeaks` truncation:
     * - **SNR**: `(peakDb - localNoiseFloorDb) / FULL_CONFIDENCE_SNR_DB`,
     *   clamped to 0..1. The floor is the median of a local neighbourhood
     *   (radius `max(8, 4 * mainLobe)` bins) with the main lobes of all
     *   candidates masked out, falling back to a tighter mask and finally to
     *   the in-band minimum. It is never the frame-wide minimum, so one deep
     *   notch elsewhere cannot inflate every peak's SNR.
     * - **Neighbour distance**: nearest other candidate at `d` bins gives
     *   `0.5 + 0.5 * min(1, d / mainLobe)`, so a neighbour at one main-lobe
     *   width or farther costs nothing.
     * - **Edge position**: within `max(2, ceil(mainLobe))` bins of the band
     *   edge costs up to 0.35, scaling linearly with distance to that margin.
     * - **Peak width / shoulder occupancy**: `-3 dB` contiguous width around
     *   the peak (searched at most `mainLobe` bins each side) relative to an
     *   expected `max(1, mainLobe / 2)`. Ratios up to 1.5 are free; wider
     *   shoulders score `1.5 / ratio`.
     * - **Interpolation offset**: `1 - 0.3 * (2 * |delta|)`, where `delta` is
     *   the parabolic (log-magnitude) offset in bins and is therefore 1 at a
     *   bin centre and 0.7 when `|delta|` reaches 0.5. Non-uniform band
     *   frames have no interpolation and use `delta = 0`.
     *
     * The resolvability label uses priority `low-SNR` > `edge` > `merged` >
     * `resolved` (see [PeakResolvability]). `merged` requires another
     * candidate within one main-lobe width whose dB is `>=` this peak's.
     */
    fun findPeaks(
        frame: SpectrumFrame,
        minHz: Float = 0f,
        maxHz: Float = frame.sampleRate / 2f,
        maxPeaks: Int = 8,
        minDb: Float = frame.binsDb.minOrNull() ?: -140f,
        window: WindowFunction = WindowFunction.VON_HANN,
    ): List<SpectrumPeak> {
        val db = frame.binsDb
        val n = db.size
        val range = frame.binsForRange(
            minHz.coerceAtLeast(0f),
            maxHz.coerceAtMost(frame.sampleRate / 2f),
        ) ?: return emptyList()
        val lo = range.first
        val hi = range.last
        if (hi - lo < 2) return emptyList()
        val mainLobeBins = mainLobeWidthBins(window)
        val edgeMarginBins = max(2, ceil(mainLobeBins).toInt())
        val raw = ArrayList<RawPeak>()
        for (b in max(1, lo + 1)..minOf(hi - 1, n - 2)) {
            val v = db[b]
            if (v >= minDb && v > db[b - 1] && v >= db[b + 1]) {
                val frequency = refineFrequency(frame, b)
                raw += RawPeak(b, frequency, v, interpolationDelta(frame, b, frequency))
            }
        }
        if (raw.isEmpty()) return emptyList()

        val candidateBins = raw.map { it.bin }
        val candidates = raw.map { p ->
            val snrDb = p.db - localNoiseFloorDb(db, p.bin, lo, hi, mainLobeBins, candidateBins)
            val snrFactor = (snrDb / FULL_CONFIDENCE_SNR_DB).coerceIn(0f, 1f)

            val nearestDistance = raw.asSequence()
                .filter { it.bin != p.bin }
                .minOfOrNull { abs(it.bin - p.bin) }
            val neighborRatio = if (nearestDistance == null) {
                1f
            } else {
                (nearestDistance / mainLobeBins).coerceIn(0f, 1f)
            }
            val neighborFactor = NEIGHBOR_MIN_FACTOR + (1f - NEIGHBOR_MIN_FACTOR) * neighborRatio
            val isMerged = raw.any {
                it.bin != p.bin && it.db >= p.db && abs(it.bin - p.bin) <= mainLobeBins
            }

            val distanceToEdge = min(p.bin - lo, hi - p.bin)
            val isEdge = distanceToEdge < edgeMarginBins
            val edgeFactor = if (isEdge) {
                1f - EDGE_PENALTY * (1f - distanceToEdge.toFloat() / edgeMarginBins)
            } else {
                1f
            }

            val widthBins = measuredWidthBins(db, p.bin, lo, hi, ceil(mainLobeBins).toInt())
            val expectedWidth = max(1f, mainLobeBins * 0.5f)
            val widthRatio = widthBins / expectedWidth
            val widthFactor = if (widthRatio <= WIDTH_FREE_RATIO) {
                1f
            } else {
                (WIDTH_FREE_RATIO / widthRatio).coerceIn(0f, 1f)
            }

            val deltaFactor = 1f - DELTA_MAX_PENALTY * (2f * abs(p.delta)).coerceIn(0f, 1f)
            val confidence = (
                snrFactor * neighborFactor * edgeFactor * widthFactor * deltaFactor
                ).coerceIn(0f, 1f)
            val resolvability = when {
                snrDb < LOW_SNR_THRESHOLD_DB -> PeakResolvability.LOW_SNR
                isEdge -> PeakResolvability.EDGE
                isMerged -> PeakResolvability.MERGED
                else -> PeakResolvability.RESOLVED
            }
            SpectrumPeak(p.bin, p.frequencyHz, p.db, confidence, resolvability)
        }.toMutableList()
        candidates.sortByDescending { it.db }
        if (candidates.size <= maxPeaks) return candidates
        return candidates.subList(0, maxPeaks)
    }

    /**
     * Lightweight peak list for per-frame display paths.
     *
     * Returns the same bins, frequencies, levels and ordering as [findPeaks],
     * but leaves [SpectrumPeak.confidence] at its default and skips the
     * neighbourhood, shoulder-width and noise-floor scans used only by the
     * confidence report. UI drawing, footer summaries and waterfall guides do
     * not display confidence, so this avoids doing that work on every frame.
     */
    fun findDisplayPeaks(
        frame: SpectrumFrame,
        minHz: Float = 0f,
        maxHz: Float = frame.sampleRate / 2f,
        maxPeaks: Int = 8,
        minDb: Float = frame.binsDb.minOrNull() ?: -140f,
    ): List<SpectrumPeak> {
        val db = frame.binsDb
        val n = db.size
        val range = frame.binsForRange(
            minHz.coerceAtLeast(0f),
            maxHz.coerceAtMost(frame.sampleRate / 2f),
        ) ?: return emptyList()
        val lo = range.first
        val hi = range.last
        if (hi - lo < 2) return emptyList()
        val candidates = ArrayList<SpectrumPeak>()
        for (b in max(1, lo + 1)..minOf(hi - 1, n - 2)) {
            val v = db[b]
            if (v >= minDb && v > db[b - 1] && v >= db[b + 1]) {
                candidates += SpectrumPeak(b, refineFrequency(frame, b), v)
            }
        }
        candidates.sortByDescending { it.db }
        if (candidates.size <= maxPeaks) return candidates
        return candidates.subList(0, maxPeaks)
    }

    private data class RawPeak(
        val bin: Int,
        val frequencyHz: Float,
        val db: Float,
        val delta: Float,
    )

    /**
     * Parabolic offset in bins between [bin] and the refined [frequencyHz].
     * Band frames carry centre frequencies and skip interpolation, so their
     * offset is reported as zero.
     */
    private fun interpolationDelta(frame: SpectrumFrame, bin: Int, frequencyHz: Float): Float {
        if (frame.binFrequenciesHz != null) return 0f
        val binWidthHz = frame.sampleRate.toFloat() / frame.fftSize
        if (binWidthHz <= 0f) return 0f
        return (frequencyHz / binWidthHz - bin).coerceIn(-0.5f, 0.5f)
    }

    /**
     * Robust local noise floor: median of the bins in a local neighbourhood
     * around [peakBin] whose main lobes are masked out. Masks are relaxed, then
     * the in-band minimum is used as a last resort, so this never throws or
     * reads an out-of-band bin.
     */
    private fun localNoiseFloorDb(
        db: FloatArray,
        peakBin: Int,
        lo: Int,
        hi: Int,
        mainLobeBins: Float,
        candidateBins: List<Int>,
    ): Float {
        val radius = max(8, ceil(4f * mainLobeBins).toInt())
        val localLo = max(lo, peakBin - radius)
        val localHi = min(hi, peakBin + radius)

        fun medianExcluding(maskBins: Int): Float? {
            val values = ArrayList<Float>()
            for (i in localLo..localHi) {
                if (candidateBins.any { abs(i - it) <= maskBins }) continue
                values.add(db[i])
            }
            if (values.size < 3) return null
            values.sort()
            return values[values.size / 2]
        }

        val mainLobeMask = ceil(mainLobeBins).toInt().coerceAtLeast(1)
        medianExcluding(mainLobeMask)?.let { return it }
        medianExcluding(1)?.let { return it }

        var inBandMin = db[lo]
        for (i in lo..hi) {
            if (db[i] < inBandMin) inBandMin = db[i]
        }
        return inBandMin
    }

    /**
     * Contiguous width, in bins, of the `-3 dB` shoulder around [bin].
     * The search is capped at [maxSearch] bins on each side so a noise floor
     * within 3 dB of the peak cannot count the whole frame.
     */
    private fun measuredWidthBins(
        db: FloatArray,
        bin: Int,
        lo: Int,
        hi: Int,
        maxSearch: Int,
    ): Int {
        val threshold = db[bin] - SHOULDER_DROP_DB
        var left = bin
        var right = bin
        while (left > lo && bin - left < maxSearch && db[left - 1] >= threshold) left--
        while (right < hi && right - bin < maxSearch && db[right + 1] >= threshold) right++
        return right - left + 1
    }

    /** Refine a bin peak with a parabolic interpolation over log magnitude. */
    fun refineFrequency(frame: SpectrumFrame, bin: Int): Float {
        if (frame.binFrequenciesHz != null) return frame.frequencyOfBin(bin)
        val db = frame.binsDb
        if (bin <= 0 || bin >= db.size - 1) return bin * frame.sampleRate.toFloat() / frame.fftSize
        val a = db[bin - 1]
        val b = db[bin]
        val c = db[bin + 1]
        val denom = a - 2f * b + c
        val delta = if (denom != 0f) 0.5f * (a - c) / denom else 0f
        return (bin + delta.coerceIn(-0.5f, 0.5f)) * frame.sampleRate.toFloat() / frame.fftSize
    }

    fun harmonicFrequencies(fundamentalHz: Float, maxHz: Float, maxCount: Int = 8): List<Float> {
        if (fundamentalHz <= 0f) return emptyList()
        val limit = (maxHz / fundamentalHz).toInt().coerceAtMost(maxCount)
        return (2..limit).map { it * fundamentalHz }
    }
}

object SpectrumStatistics {
    /** 20th percentile of in-band bins is a cheap, robust noise-floor indicator. */
    fun noiseFloorDb(frame: SpectrumFrame, minHz: Float = 40f, maxHz: Float = frame.sampleRate / 2f): Float {
        val range = frame.binsForRange(minHz, maxHz)
            ?: return frame.binsDb[frame.binForFrequency(minHz)]
        val lo = range.first
        val hi = range.last
        if (hi <= lo) return frame.binsDb[lo]
        val values = FloatArray(hi - lo + 1) { frame.binsDb[lo + it] }
        values.sort()
        return values[(values.size * 0.2f).toInt().coerceIn(0, values.size - 1)]
    }
}
