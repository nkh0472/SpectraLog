package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * One candidate harmonic family produced by [HarmonicFamilyDetector.detect].
 *
 * A candidate is a hypothesis only: it carries no diagnostic label, and
 * callers must present candidates together with their scores and gaps instead
 * of treating the top entry as a diagnosis.
 *
 * @property f0Hz Candidate fundamental. After matching, the reported value is
 *   refined by least squares over all matched harmonics 1..8:
 *   `sum(n * peakFrequency_n) / sum(n * n)`, clamped to the detector's
 *   `[minF0Hz, maxF0Hz]` search range.
 * @property harmonicityScore 0..1; `coverage * familyPowerShare` (exact
 *   definitions in [HarmonicFamilyDetector]). Every returned candidate is at
 *   or above [HarmonicFamilyDetector.MIN_HARMONICITY_SCORE].
 * @property fundamentalPresent true when a peak matched harmonic 1 (`f0`
 *   itself).
 * @property missingHarmonics In-band harmonic orders 1..8 with no matching
 *   peak, ascending. Contains 1 when the fundamental is absent. Orders whose
 *   expected frequency is above Nyquist are in neither this list nor
 *   [matchedHarmonics].
 * @property oddEvenEnergyRatio Matched odd-harmonic power (orders 1, 3, 5, 7)
 *   divided by matched even-harmonic power (orders 2, 4, 6, 8). Power is
 *   `10^(dB/10)` of the matched peaks, so the ratio is independent of any
 *   common gain. `null` when no even-harmonic power was matched (a purely odd
 *   family: interpret as an unbounded / very high odd-to-even ratio) or when
 *   the ratio is not representable as a finite `Float`; `0` when no
 *   odd-harmonic power was matched (a purely even family).
 * @property matchedHarmonics Matched harmonic orders among 1..8, ascending.
 */
data class HarmonicFamilyCandidate(
    val f0Hz: Float,
    val harmonicityScore: Float,
    val fundamentalPresent: Boolean,
    val missingHarmonics: List<Int>,
    val oddEvenEnergyRatio: Float?,
    val matchedHarmonics: List<Int> = emptyList(),
)

/**
 * Generates and scores candidate harmonic families from a peak list.
 *
 * The detector only answers "how well does the supplied peak list fit the
 * harmonic series of some `f0`?" — in particular it tolerates a missing
 * fundamental, odd-only or even-only series, and slight per-harmonic frequency
 * drift. It does not diagnose anything.
 *
 * ### Candidate generation
 * From the usable peaks (finite, positive frequency and finite dB) the detector
 * builds candidate fundamentals in `[minF0Hz, maxF0Hz]`:
 * - every peak frequency divided by `1..8` (the peak itself and its first eight
 *   subharmonics), so a series whose lowest measured partial is harmonic 2, 3
 *   or higher still yields the true `f0`;
 * - every pairwise peak frequency difference, divided by `1..4`, from the
 *   `24` strongest peaks, which adds `f0` when only non-adjacent harmonics or
 *   higher-order partials are present.
 *
 * A candidate must match at least [MIN_MATCHED_HARMONICS] (2) of the in-band
 * harmonics 2..8; a lone spectral peak therefore never becomes a family.
 *
 * ### Matching tolerance
 * Harmonic `n` at expected frequency `n * f0` matches a peak when the peak is
 * within `max(1 % of n * f0, 0.75 FFT bins)` for uniform FFT frames. For
 * non-uniform frames (third-octave bands, CQT) the bin term is half of the
 * local band spacing instead, because a tone is reported at its band centre.
 * Each peak is assigned to its nearest harmonic order `round(peak / f0)` in
 * `1..8`; when several peaks fall within tolerance of the same order, the
 * closest one wins (ties broken by the stronger dB). The 1 % relative term
 * comfortably covers a 0.3 % drift of one harmonic; the same tolerance is used
 * for harmonic 1.
 *
 * ### harmonicity_score
 * `score = coverage * familyPowerShare`, both in `0..1`:
 * - `coverage = matched in-band harmonics among 2..8 / in-band harmonics among
 *   2..8`. Orders above Nyquist are excluded from numerator and denominator.
 * - `familyPowerShare = sum of matched peak power over harmonics 1..8 / sum of
 *   power of all supplied usable peaks`, using `power = 10^(dB/10)` (computed
 *   relative to the strongest peak so large dB values cannot overflow). It
 *   rewards families that explain the observed peak energy and suppresses
 *   accidental alignments among unrelated noise peaks.
 *
 * A fully matched 8-harmonic series scores 1.0. Presence or absence of the
 * fundamental does not change the score (missing fundamentals are tolerated);
 * it is reported via [HarmonicFamilyCandidate.fundamentalPresent] and
 * [HarmonicFamilyCandidate.missingHarmonics]. Candidates scoring below
 * [MIN_HARMONICITY_SCORE] are dropped.
 *
 * ### Result selection
 * Candidates are sorted by descending score (ties: more matched harmonics 2..8,
 * then lower `f0`) and the best [maxCandidates] whose refined `f0` differ by
 * more than 2 % from every already selected candidate are returned. The
 * returned list is therefore sorted by score and free of near-duplicates.
 *
 * Empty, silent, out-of-range or otherwise invalid input yields an empty list;
 * scores are always finite and within `0..1`. Cepstrum / autocorrelation
 * cross-checking is not implemented (it is optional in the feature request).
 */
object HarmonicFamilyDetector {
    /** Default lower bound of the candidate `f0` search range, in hertz. */
    const val MIN_F0_HZ = 40f

    /** Default upper bound of the candidate `f0` search range, in hertz. */
    const val MAX_F0_HZ = 2000f

    /** Relative drift tolerance of an expected harmonic: 1 % of `n * f0`. */
    const val DRIFT_TOLERANCE_RATIO = 0.01f

    /** Absolute tolerance floor for uniform FFT frames, in FFT bins. */
    const val BIN_TOLERANCE_BINS = 0.75f

    /** Fraction of the local band spacing used as tolerance for non-uniform frames. */
    const val NON_UNIFORM_TOLERANCE_FRACTION = 0.5f

    /** Highest harmonic order matched, reported and scored. */
    const val MAX_HARMONIC_ORDER = 8

    /** Minimum number of matched harmonics among 2..8 for a candidate to be kept. */
    const val MIN_MATCHED_HARMONICS = 2

    /** Minimum [HarmonicFamilyCandidate.harmonicityScore] for a candidate to be kept. */
    const val MIN_HARMONICITY_SCORE = 0.2f

    /** Relative `f0` difference below which two candidates count as one family. */
    const val DUPLICATE_TOLERANCE_RATIO = 0.02f

    private const val DEFAULT_MAX_PEAKS = 64
    private const val MAX_PAIR_GENERATION_PEAKS = 24
    private const val MAX_DIFFERENCE_DIVISOR = 4

    /**
     * Returns up to [maxCandidates] distinct harmonic-family candidates for
     * [frame], strongest fit first.
     *
     * @param frame Frame whose geometry (sample rate, Nyquist, bin width or band
     *   centres) defines the matching tolerances.
     * @param peaks Peaks to explain. Defaults to
     *   [PeakDetector.findPeaks] with `maxPeaks = 64`; pass `emptyList()` to get
     *   an empty result without looking at the frame bins.
     * @param maxCandidates Maximum number of candidates returned (0 yields an
     *   empty list).
     * @param minF0Hz Inclusive lower bound of the candidate `f0` range; must be
     *   finite and positive.
     * @param maxF0Hz Inclusive upper bound of the candidate `f0` range; defaults
     *   to `min(2000 Hz, sampleRate / 8)`, which keeps at least the first few
     *   harmonics below Nyquist at low sample rates.
     */
    fun detect(
        frame: SpectrumFrame,
        peaks: List<SpectrumPeak> = PeakDetector.findPeaks(frame, maxPeaks = DEFAULT_MAX_PEAKS),
        maxCandidates: Int = 3,
        minF0Hz: Float = MIN_F0_HZ,
        maxF0Hz: Float = minOf(MAX_F0_HZ, frame.sampleRate / 8f),
    ): List<HarmonicFamilyCandidate> {
        if (maxCandidates <= 0) return emptyList()
        if (!minF0Hz.isFinite() || minF0Hz <= 0f) return emptyList()
        if (!maxF0Hz.isFinite() || maxF0Hz <= minF0Hz) return emptyList()
        if (frame.sampleRate <= 0) return emptyList()
        val nyquist = frame.sampleRate / 2f

        val usable = peaks.filter {
            it.frequencyHz.isFinite() && it.frequencyHz > 0f && it.db.isFinite()
        }
        if (usable.size < MIN_MATCHED_HARMONICS) return emptyList()

        val maxDb = usable.maxOf { it.db }
        var totalPower = 0.0
        for (peak in usable) totalPower += relativePower(peak.db, maxDb)

        val rawCandidates = generateCandidates(usable, minF0Hz, maxF0Hz)
        if (rawCandidates.isEmpty()) return emptyList()

        val scored = ArrayList<Scored>()
        for (candidate in rawCandidates) {
            val initial = evaluate(candidate, usable, frame, maxDb, totalPower)
            if (initial.matchedScored < MIN_MATCHED_HARMONICS) continue
            val refined = refineF0(candidate, initial, minF0Hz, maxF0Hz)
            val final = if (refined == candidate) {
                initial
            } else {
                evaluate(refined, usable, frame, maxDb, totalPower)
            }
            if (final.matchedScored < MIN_MATCHED_HARMONICS) continue
            if (final.score < MIN_HARMONICITY_SCORE) continue
            scored += final
        }
        if (scored.isEmpty()) return emptyList()

        scored.sortWith(
            compareByDescending<Scored> { it.score }
                .thenByDescending { it.matchedScored }
                .thenBy { it.f0Hz },
        )

        val selected = ArrayList<Scored>(maxCandidates)
        for (candidate in scored) {
            if (selected.size >= maxCandidates) break
            if (selected.any { sameFamily(it.f0Hz, candidate.f0Hz) }) continue
            selected += candidate
        }
        return selected.map { toCandidate(it, nyquist, maxDb) }
    }

    private class HarmonicMatch(val frequencyHz: Float, val db: Float)

    private class Scored(
        val f0Hz: Float,
        val score: Float,
        val matchedScored: Int,
        val matches: Array<HarmonicMatch?>,
    )

    private fun generateCandidates(
        peaks: List<SpectrumPeak>,
        minF0Hz: Float,
        maxF0Hz: Float,
    ): List<Float> {
        val candidates = ArrayList<Float>()
        fun add(frequencyHz: Float) {
            if (frequencyHz.isFinite() && frequencyHz >= minF0Hz && frequencyHz <= maxF0Hz) {
                candidates += frequencyHz
            }
        }

        for (peak in peaks) {
            val frequencyHz = peak.frequencyHz
            for (divisor in 1..MAX_HARMONIC_ORDER) add(frequencyHz / divisor)
        }

        val pairPeaks = peaks.sortedByDescending { it.db }.take(MAX_PAIR_GENERATION_PEAKS)
        for (i in pairPeaks.indices) {
            for (j in i + 1 until pairPeaks.size) {
                val difference = abs(pairPeaks[i].frequencyHz - pairPeaks[j].frequencyHz)
                if (difference <= 0f) continue
                for (divisor in 1..MAX_DIFFERENCE_DIVISOR) add(difference / divisor)
            }
        }
        return candidates
    }

    private fun evaluate(
        f0Hz: Float,
        peaks: List<SpectrumPeak>,
        frame: SpectrumFrame,
        maxDb: Float,
        totalPower: Double,
    ): Scored {
        val nyquist = frame.sampleRate / 2f
        val matches = arrayOfNulls<HarmonicMatch>(MAX_HARMONIC_ORDER + 1)
        val bestOffsets = FloatArray(MAX_HARMONIC_ORDER + 1) { Float.MAX_VALUE }

        for (peak in peaks) {
            val ratio = peak.frequencyHz / f0Hz
            if (!ratio.isFinite()) continue
            val order = ratio.roundToInt()
            if (order < 1 || order > MAX_HARMONIC_ORDER) continue
            val expected = order * f0Hz
            if (expected > nyquist) continue
            val offset = abs(peak.frequencyHz - expected)
            if (offset > toleranceHz(expected, frame)) continue
            val current = matches[order]
            if (offset < bestOffsets[order] ||
                (offset == bestOffsets[order] && current != null && peak.db > current.db)
            ) {
                matches[order] = HarmonicMatch(peak.frequencyHz, peak.db)
                bestOffsets[order] = offset
            }
        }

        var inBandScored = 0
        var matchedScored = 0
        for (order in 2..MAX_HARMONIC_ORDER) {
            if (order * f0Hz > nyquist) continue
            inBandScored++
            if (matches[order] != null) matchedScored++
        }
        val coverage = if (inBandScored > 0) {
            matchedScored.toFloat() / inBandScored
        } else {
            0f
        }

        var familyPower = 0.0
        for (order in 1..MAX_HARMONIC_ORDER) {
            val match = matches[order] ?: continue
            familyPower += relativePower(match.db, maxDb)
        }
        val powerShare = if (totalPower > 0.0) {
            (familyPower / totalPower).coerceIn(0.0, 1.0).toFloat()
        } else {
            0f
        }
        val score = (coverage * powerShare).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        return Scored(f0Hz, score, matchedScored, matches)
    }

    private fun refineF0(f0Hz: Float, scored: Scored, minF0Hz: Float, maxF0Hz: Float): Float {
        var numerator = 0.0
        var denominator = 0.0
        for (order in 1..MAX_HARMONIC_ORDER) {
            val match = scored.matches[order] ?: continue
            numerator += order * match.frequencyHz
            denominator += order.toDouble() * order
        }
        if (denominator <= 0.0 || !numerator.isFinite()) return f0Hz
        val refined = (numerator / denominator).toFloat()
        if (!refined.isFinite() || refined <= 0f) return f0Hz
        return refined.coerceIn(minF0Hz, maxF0Hz)
    }

    /** Matching tolerance for a harmonic expected at [expectedHz]. */
    private fun toleranceHz(expectedHz: Float, frame: SpectrumFrame): Float {
        val relative = expectedHz * DRIFT_TOLERANCE_RATIO
        val frequencies = frame.binFrequenciesHz
        if (frequencies == null) {
            return max(relative, BIN_TOLERANCE_BINS * frame.binWidthHz)
        }
        val index = frame.binForFrequency(expectedHz)
        val left = if (index > 0) frequencies[index] - frequencies[index - 1] else 0f
        val right = if (index < frequencies.size - 1) {
            frequencies[index + 1] - frequencies[index]
        } else {
            0f
        }
        val spacing = when {
            left > 0f && right > 0f -> (left + right) / 2f
            left > 0f -> left
            right > 0f -> right
            else -> 0f
        }
        return max(relative, NON_UNIFORM_TOLERANCE_FRACTION * spacing)
    }

    private fun relativePower(db: Float, maxDb: Float): Double =
        10.0.pow((db - maxDb) / 10.0)

    private fun sameFamily(a: Float, b: Float): Boolean =
        abs(a - b) <= DUPLICATE_TOLERANCE_RATIO * minOf(a, b)

    private fun toCandidate(
        scored: Scored,
        nyquist: Float,
        maxDb: Float,
    ): HarmonicFamilyCandidate {
        val matched = ArrayList<Int>()
        val missing = ArrayList<Int>()
        var fundamentalPresent = false
        var oddPower = 0.0
        var evenPower = 0.0
        for (order in 1..MAX_HARMONIC_ORDER) {
            if (order * scored.f0Hz > nyquist) continue
            val match = scored.matches[order]
            if (match == null) {
                missing += order
                continue
            }
            matched += order
            if (order == 1) fundamentalPresent = true
            val power = relativePower(match.db, maxDb)
            if (order % 2 == 1) oddPower += power else evenPower += power
        }
        val ratio: Float? = if (evenPower > 0.0) {
            val value = oddPower / evenPower
            if (value.isFinite() && value <= Float.MAX_VALUE) value.toFloat() else null
        } else {
            null
        }
        return HarmonicFamilyCandidate(
            f0Hz = scored.f0Hz,
            harmonicityScore = scored.score,
            fundamentalPresent = fundamentalPresent,
            missingHarmonics = missing,
            oddEvenEnergyRatio = ratio,
            matchedHarmonics = matched,
        )
    }
}
