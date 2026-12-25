package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * One associated observation of a tracked spectral peak.
 *
 * @property timestampMs Time of the frame the peak came from.
 * @property frequencyHz Refined peak frequency in hertz.
 * @property db Peak level in dBFS.
 * @property bin FFT / band bin the peak was detected at.
 * @property widthHz Estimated `-3 dB` width of the peak in hertz, or `NaN`
 *   when it could not be measured (flat bin, frame edge, non-crossing or
 *   non-finite bin data).
 * @property q `frequencyHz / widthHz`, or `NaN` when [widthHz] is not usable.
 */
data class PeakTrackSample(
    val timestampMs: Long,
    val frequencyHz: Float,
    val db: Float,
    val bin: Int,
    val widthHz: Float,
    val q: Float,
)

/**
 * A tracked spectral peak: the trajectory `f(t)` of one peak across frames.
 *
 * The track carries only descriptive measurements. It is not a diagnosis and
 * makes no statement about what produced the peak.
 *
 * @property id Tracker-assigned identifier, unique for the lifetime of the
 *   [PeakTracker] (ids are never reused, even after a track retires).
 * @property startTimestampMs Timestamp of the first associated frame.
 * @property lastTimestampMs Timestamp of the most recent associated frame.
 * @property firstFrequencyHz Frequency of the first associated sample.
 * @property lastFrequencyHz Frequency of the most recent associated sample.
 * @property meanFrequencyHz Arithmetic mean of all associated frequencies.
 * @property lastDb Level of the most recent associated sample.
 * @property matchedFrameCount Total number of frames associated with this
 *   track, including samples no longer present in [samples].
 * @property missedFrames Consecutive frames at the end of the track without a
 *   match; `0` while the track is current. A retired track carries the number
 *   of misses that caused retirement.
 * @property driftHzPerSec Least-squares slope of frequency versus time over
 *   **all** associated samples, in Hz/s. `0` when there are fewer than two
 *   samples or no spread in time.
 * @property widthHz Mean `-3 dB` width in hertz over the cached [samples] that
 *   have a finite width, or `NaN` when none does.
 * @property q `meanFrequencyHz / widthHz`, or `NaN` when [widthHz] is not
 *   usable.
 * @property samples Most recent associated samples, oldest first. At most
 *   [PeakTrackerConfig.maxSamplesPerTrack] entries; older samples are evicted
 *   from this cache while [driftHzPerSec], [meanFrequencyHz] and
 *   [matchedFrameCount] keep covering the whole track.
 */
data class PeakTrack(
    val id: Int,
    val startTimestampMs: Long,
    val lastTimestampMs: Long,
    val firstFrequencyHz: Float,
    val lastFrequencyHz: Float,
    val meanFrequencyHz: Float,
    val lastDb: Float,
    val matchedFrameCount: Int,
    val missedFrames: Int,
    val driftHzPerSec: Float,
    val widthHz: Float,
    val q: Float,
    val samples: List<PeakTrackSample>,
) {
    /** Time between the first and last associated frame, in milliseconds. */
    val durationMs: Long get() = (lastTimestampMs - startTimestampMs).coerceAtLeast(0L)

    /** [durationMs] in seconds. */
    val durationSec: Float get() = durationMs / 1000f
}

/**
 * Result of a single [PeakTracker.update] call.
 *
 * @property timestampMs Timestamp of the processed frame.
 * @property activeTracks All live tracks after the update, ascending by id.
 * @property retiredTracks Tracks that ended during this update, ascending by
 *   id. A track retires when it has missed more than
 *   [PeakTrackerConfig.maxMissingFrames] consecutive frames; the returned
 *   snapshot is final and the track is no longer cached.
 * @property unassignedPeaks Usable peaks that did not end up in any track
 *   (suppressed duplicates or dropped because [PeakTrackerConfig.maxActiveTracks]
 *   was reached), in input order.
 */
data class PeakTrackerResult(
    val timestampMs: Long,
    val activeTracks: List<PeakTrack>,
    val retiredTracks: List<PeakTrack>,
    val unassignedPeaks: List<SpectrumPeak>,
)

/**
 * Configuration for [PeakTracker].
 *
 * @property window Window assumed for peak detection, main-lobe width and the
 *   `-3 dB` width search limit. It must match the window that produced the
 *   frames (default [WindowFunction.VON_HANN]).
 * @property minHz Lower band edge used for default peak detection and for
 *   discarding incoming peaks below it.
 * @property maxHz Upper band edge, or `null` for the frame's Nyquist
 *   frequency. Values above Nyquist are clamped to Nyquist.
 * @property maxPeaks Maximum peaks requested from [PeakDetector.findPeaks]
 *   when no explicit peak list is supplied.
 * @property minLevelDb Absolute amplitude gate: peaks below this dBFS value
 *   are ignored and never start or continue a track.
 * @property levelToleranceDb Maximum allowed `|candidate dB - track last dB|`
 *   for associating a peak with a track. A jump farther than this starts a new
 *   track (or is dropped) instead of silently continuing the old one.
 * @property toleranceBins Frequency association radius, in local FFT bins
 *   (or band spacings for a non-uniform frame), around the track's predicted
 *   frequency.
 * @property minToleranceHz Absolute floor of the frequency association radius,
 *   in hertz. Useful for low sample rates or wide band spacing.
 * @property maxPredictionHorizonSec Upper limit on how far ahead (in seconds)
 *   the drift slope may extrapolate the predicted frequency. `0` disables
 *   slope extrapolation, leaving a last-frequency (nearest-neighbour) gate.
 * @property maxMissingFrames How many consecutive frames a track may miss and
 *   still be re-associated. The track retires when a further frame is missed,
 *   i.e. on the `(maxMissingFrames + 1)`-th consecutive miss. `0` retires a
 *   track on its first miss.
 * @property maxActiveTracks Hard cap on live tracks. Peaks left over once the
 *   cap is reached are reported in [PeakTrackerResult.unassignedPeaks]; slots
 *   free up as tracks retire.
 * @property maxSamplesPerTrack Maximum cached samples per track. Older samples
 *   are evicted from [PeakTrack.samples], but the online regression and
 *   duration keep covering the entire track.
 */
data class PeakTrackerConfig(
    val window: WindowFunction = WindowFunction.VON_HANN,
    val minHz: Float = 0f,
    val maxHz: Float? = null,
    val maxPeaks: Int = 8,
    val minLevelDb: Float = -120f,
    val levelToleranceDb: Float = 12f,
    val toleranceBins: Float = 2f,
    val minToleranceHz: Float = 10f,
    val maxPredictionHorizonSec: Float = 1f,
    val maxMissingFrames: Int = 2,
    val maxActiveTracks: Int = 16,
    val maxSamplesPerTrack: Int = 64,
) {
    init {
        require(maxPeaks > 0) { "maxPeaks must be positive" }
        require(maxActiveTracks > 0) { "maxActiveTracks must be positive" }
        require(maxSamplesPerTrack > 0) { "maxSamplesPerTrack must be positive" }
        require(maxMissingFrames >= 0) { "maxMissingFrames must not be negative" }
        require(minHz.isFinite() && minHz >= 0f) { "minHz must be finite and non-negative" }
        require(maxHz == null || (maxHz.isFinite() && maxHz > minHz)) {
            "maxHz must be null or a finite value greater than minHz"
        }
        require(minLevelDb.isFinite()) { "minLevelDb must be finite" }
        require(levelToleranceDb.isFinite() && levelToleranceDb >= 0f) {
            "levelToleranceDb must be finite and non-negative"
        }
        require(toleranceBins.isFinite() && toleranceBins > 0f) {
            "toleranceBins must be finite and positive"
        }
        require(minToleranceHz.isFinite() && minToleranceHz >= 0f) {
            "minToleranceHz must be finite and non-negative"
        }
        require(maxPredictionHorizonSec.isFinite() && maxPredictionHorizonSec >= 0f) {
            "maxPredictionHorizonSec must be finite and non-negative"
        }
    }
}

/**
 * Tracks spectral peaks across successive [SpectrumFrame]s with a lightweight
 * bounded cache.
 *
 * The tracker is transport-agnostic: it never changes FFT settings and only
 * consumes frames and peak lists. A typical call passes
 * [PeakDetector.findPeaks] output (the default) and receives [PeakTrack]s with
 * `f(t)` samples, a least-squares drift in Hz/s, a `-3 dB` width / Q estimate
 * and a duration.
 *
 * ### Association
 * For each live track the predicted frequency is
 * `lastFrequencyHz + driftHzPerSec * min(dt, maxPredictionHorizonSec)`, where
 * `dt` is the time since the track's last match. A peak is eligible for that
 * track when it lies within
 * `max(minToleranceHz, toleranceBins * local bin spacing)` of the predicted
 * frequency **and** within [PeakTrackerConfig.levelToleranceDb] of the track's
 * last level. Eligible track/peak pairs are assigned greedily from the
 * smallest normalized frequency distance upward, each peak and each track
 * used at most once; ties break by level difference, track id and peak input
 * order, so results are deterministic. This handles duplicate peaks and
 * crossing tracks without swapping identities once each track's slope has
 * been learned.
 *
 * ### Track lifecycle
 * Frames without a match increment [PeakTrack.missedFrames]. A track retires
 * when it misses more than [PeakTrackerConfig.maxMissingFrames] consecutive
 * frames; retired tracks are removed from the cache and returned once in
 * [PeakTrackerResult.retiredTracks]. Unmatched usable peaks (strongest first)
 * start new tracks while the number of live tracks is below
 * [PeakTrackerConfig.maxActiveTracks]. A leftover peak within the frequency
 * tolerance of a track matched in the same frame (or of a track just started)
 * is treated as a duplicate and dropped into
 * [PeakTrackerResult.unassignedPeaks]; it does not spawn a second track.
 *
 * ### Measurements
 * - **Drift**: ordinary least-squares slope of frequency against time over
 *   every associated sample (including across gaps); time is taken relative
 *   to the track's start timestamp. `0` when undefined.
 * - **Width / Q**: the `-3 dB` width is measured per sample by finding the
 *   fractional bin position where the spectrum crosses `peakDb - 3.0103 dB`
 *   on each side of the peak, limited to twice the window's main-lobe width.
 *   The fractional bins are converted to hertz (uniform FFT bins or linear
 *   interpolation of non-uniform band centres, so width is in Hz for band
 *   frames too). [PeakTrack.widthHz] averages the finite per-sample widths of
 *   cached samples and [PeakTrack.q] is `meanFrequencyHz / widthHz`.
 * - **Duration**: `lastTimestampMs - startTimestampMs`.
 *
 * ### Robustness
 * Peaks with non-finite or non-positive frequency, non-finite dB, frequency
 * outside `[minHz, maxHz]` or dB below [PeakTrackerConfig.minLevelDb] are
 * ignored. Frames with a non-positive sample rate are ignored entirely (no
 * association and no missed-frame increment). Non-monotonic timestamps are
 * processed as given: prediction uses a clamped non-negative `dt`, duration is
 * clamped at zero and regression uses the actual timestamps. No operation
 * throws on malformed peaks or bin data.
 *
 * ### Memory
 * At most [PeakTrackerConfig.maxActiveTracks] live tracks exist, each caching
 * at most [PeakTrackerConfig.maxSamplesPerTrack] samples; regression
 * accumulators are a fixed handful of doubles, so memory stays bounded no
 * matter how long a track lives. Retired tracks leave the cache.
 */
class PeakTracker(val config: PeakTrackerConfig = PeakTrackerConfig()) {
    private val tracks = ArrayList<MutableTrack>()
    private var nextTrackId = 1

    /** Live tracks as of the last update, ascending by id. */
    val activeTracks: List<PeakTrack>
        get() = tracks.sortedBy { it.id }.map { it.snapshot() }

    /** Drops every live track. Track ids continue from where they were. */
    fun reset() {
        tracks.clear()
    }

    /**
     * Associates [peaks] from [frame] with live tracks, retires stale tracks
     * and starts new ones.
     *
     * @param frame Frame whose timestamp, bin layout and bins are used. Its
     *   bins are only read to estimate peak width; they are never modified.
     * @param peaks Candidate peaks. Defaults to
     *   `PeakDetector.findPeaks(frame, minHz, maxHz, maxPeaks, window)` using
     *   this tracker's [config]. Pass `emptyList()` to report a frame with no
     *   detections (live tracks accrue a miss).
     */
    fun update(
        frame: SpectrumFrame,
        peaks: List<SpectrumPeak> = PeakDetector.findPeaks(
            frame,
            minHz = config.minHz,
            maxHz = config.maxHz ?: frame.sampleRate / 2f,
            maxPeaks = config.maxPeaks,
            window = config.window,
        ),
    ): PeakTrackerResult {
        if (frame.sampleRate <= 0) {
            return PeakTrackerResult(
                timestampMs = frame.timestampMs,
                activeTracks = activeTracks,
                retiredTracks = emptyList(),
                unassignedPeaks = emptyList(),
            )
        }
        val nyquist = frame.sampleRate / 2f
        val upperHz = minOf(config.maxHz ?: nyquist, nyquist)
        val usable = peaks.filter { peak ->
            peak.frequencyHz.isFinite() &&
                peak.frequencyHz >= config.minHz &&
                peak.frequencyHz <= upperHz &&
                peak.db.isFinite() &&
                peak.db >= config.minLevelDb
        }
        if (usable.isEmpty()) {
            // Still age live tracks: a frame with no usable peaks is a miss.
            val retired = ageUnmatchedTracks(emptySet())
            return PeakTrackerResult(
                timestampMs = frame.timestampMs,
                activeTracks = activeTracks,
                retiredTracks = retired,
                unassignedPeaks = emptyList(),
            )
        }

        val assigned = BooleanArray(usable.size)
        val pairs = ArrayList<Association>()
        for (track in tracks) {
            val dtSec = (frame.timestampMs - track.lastTimestampMs).coerceAtLeast(0L) / 1000.0
            val horizonSec = minOf(dtSec, config.maxPredictionHorizonSec.toDouble())
            val predictedHz = (track.lastFrequencyHz.toDouble() + track.driftHzPerSec * horizonSec).toFloat()
            val predictedDb = track.lastDb
            val toleranceHz = frequencyToleranceHz(frame, track.lastFrequencyHz)
            for ((index, peak) in usable.withIndex()) {
                if (abs(peak.db - predictedDb) > config.levelToleranceDb) continue
                val deltaHz = abs(peak.frequencyHz - predictedHz)
                if (deltaHz > toleranceHz) continue
                val normalizedDistance = if (toleranceHz > 0f) deltaHz / toleranceHz else 0f
                pairs += Association(
                    track = track,
                    peakIndex = index,
                    normalizedDistance = normalizedDistance,
                    levelDeltaDb = abs(peak.db - predictedDb),
                )
            }
        }
        pairs.sortWith(
            compareBy<Association> { it.normalizedDistance }
                .thenBy { it.levelDeltaDb }
                .thenBy { it.track.id }
                .thenBy { it.peakIndex },
        )
        val matched = HashSet<MutableTrack>()
        for (pair in pairs) {
            if (pair.track in matched || assigned[pair.peakIndex]) continue
            assigned[pair.peakIndex] = true
            matched += pair.track
            pair.track.addSample(frame, usable[pair.peakIndex], config)
        }

        // Age and retire tracks that did not match this frame.
        val retired = ageUnmatchedTracks(matched)

        // Start tracks for leftover peaks, strongest first, while under the cap.
        val leftoverIndices = usable.indices
            .filter { !assigned[it] }
            .sortedWith(
                compareByDescending<Int> { usable[it].db }
                    .thenBy { usable[it].frequencyHz }
                    .thenBy { usable[it].bin }
                    .thenBy { it },
            )
        val occupied = tracks.filter { it in matched }.map { it.lastFrequencyHz }.toMutableList()
        val dropped = BooleanArray(usable.size)
        for (index in leftoverIndices) {
            val peak = usable[index]
            val isDuplicate = occupied.any { frequencyHz ->
                abs(peak.frequencyHz - frequencyHz) <= frequencyToleranceHz(frame, frequencyHz)
            }
            if (isDuplicate || tracks.size >= config.maxActiveTracks) {
                dropped[index] = true
                continue
            }
            val track = MutableTrack(nextTrackId++, frame.timestampMs)
            track.addSample(frame, peak, config)
            tracks += track
            occupied += peak.frequencyHz
        }

        return PeakTrackerResult(
            timestampMs = frame.timestampMs,
            activeTracks = tracks.sortedBy { it.id }.map { it.snapshot() },
            retiredTracks = retired.sortedBy { it.id },
            unassignedPeaks = usable.filterIndexed { index, _ -> dropped[index] },
        )
    }

    /**
     * Increments the miss counter of every live track not in [matched],
     * removes tracks that exceeded the missing-frame limit and returns their
     * final snapshots, ascending by id.
     */
    private fun ageUnmatchedTracks(matched: Set<MutableTrack>): List<PeakTrack> {
        val retired = ArrayList<PeakTrack>()
        val iterator = tracks.iterator()
        while (iterator.hasNext()) {
            val track = iterator.next()
            if (track in matched) continue
            track.missedFrames++
            if (track.missedFrames > config.maxMissingFrames) {
                retired += track.snapshot()
                iterator.remove()
            }
        }
        return retired.sortedBy { it.id }
    }

    private fun frequencyToleranceHz(frame: SpectrumFrame, referenceHz: Float): Float {
        val spacing = localBinSpacingHz(frame, referenceHz)
        val scaled = config.toleranceBins * spacing
        val tolerance = max(config.minToleranceHz, scaled)
        return if (tolerance.isFinite() && tolerance > 0f) tolerance else 0f
    }

    private class Association(
        val track: MutableTrack,
        val peakIndex: Int,
        val normalizedDistance: Float,
        val levelDeltaDb: Float,
    )
}

/** Local bin width (uniform FFT) or band spacing (non-uniform) around [referenceHz]. */
private fun localBinSpacingHz(frame: SpectrumFrame, referenceHz: Float): Float {
    val freqs = frame.binFrequenciesHz
    if (freqs == null) {
        val width = frame.binWidthHz
        return if (width.isFinite() && width > 0f) width else 0f
    }
    val index = frame.binForFrequency(referenceHz)
    val left = if (index > 0) freqs[index] - freqs[index - 1] else 0f
    val right = if (index < freqs.size - 1) freqs[index + 1] - freqs[index] else 0f
    val spacing = when {
        left > 0f && right > 0f -> (left + right) / 2f
        left > 0f -> left
        right > 0f -> right
        else -> 0f
    }
    return if (spacing.isFinite() && spacing > 0f) spacing else 0f
}

/** `-3 dB` in amplitude terms: `20 * log10(sqrt(0.5))`. */
private const val HALF_POWER_DB = 3.010299956639812f

/**
 * Estimates the `-3 dB` width around [bin] of a peak whose level is [peakDb],
 * in hertz. Crossings are linearly interpolated between adjacent bins;
 * uniform frames convert bins directly, non-uniform frames interpolate the
 * supplied bin centre frequencies. Returns `NaN` when no crossing exists
 * within the search limit, at the frame edge, or for non-finite data.
 */
private fun estimateWidthHz(
    frame: SpectrumFrame,
    bin: Int,
    peakDb: Float,
    window: WindowFunction,
): Float {
    val db = frame.binsDb
    if (bin !in db.indices) return Float.NaN
    if (!peakDb.isFinite()) return Float.NaN
    val binValue = db[bin]
    if (!binValue.isFinite()) return Float.NaN
    val threshold = peakDb - HALF_POWER_DB
    if (binValue < threshold) return Float.NaN
    val maxSteps = max(2, ceil(2f * PeakDetector.mainLobeWidthBins(window)).toInt())

    var left = bin
    while (left > 0 && bin - left < maxSteps && db[left - 1] >= threshold) {
        left--
    }
    if (left == 0) return Float.NaN
    if (db[left - 1] >= threshold) return Float.NaN
    val leftBelow = db[left - 1]
    if (!leftBelow.isFinite()) return Float.NaN
    val leftAbove = db[left]
    val leftFraction: Double = if (leftAbove > leftBelow) {
        ((threshold - leftBelow) / (leftAbove - leftBelow)).toDouble().coerceIn(0.0, 1.0)
    } else {
        0.0
    }
    val leftPosition = (left - 1).toDouble() + leftFraction

    var right = bin
    while (right < db.size - 1 && right - bin < maxSteps && db[right + 1] >= threshold) {
        right++
    }
    if (right == db.size - 1) return Float.NaN
    if (db[right + 1] >= threshold) return Float.NaN
    val rightBelow = db[right + 1]
    if (!rightBelow.isFinite()) return Float.NaN
    val rightAbove = db[right]
    val rightFraction: Double = if (rightAbove > rightBelow) {
        ((threshold - rightBelow) / (rightAbove - rightBelow)).toDouble().coerceIn(0.0, 1.0)
    } else {
        0.0
    }
    val rightPosition = right.toDouble() + rightFraction

    val widthBins = rightPosition - leftPosition
    if (!widthBins.isFinite() || widthBins <= 0.0) return Float.NaN
    val widthHz = if (frame.binFrequenciesHz == null) {
        widthBins * frame.binWidthHz
    } else {
        fractionalFrequency(frame, rightPosition) - fractionalFrequency(frame, leftPosition)
    }
    return if (widthHz.isFinite() && widthHz > 0.0) widthHz.toFloat() else Float.NaN
}

/** Frequency at a fractional bin position, interpolating non-uniform centres. */
private fun fractionalFrequency(frame: SpectrumFrame, position: Double): Double {
    val freqs = frame.binFrequenciesHz ?: return position * frame.sampleRate / frame.fftSize
    val last = freqs.size - 1
    if (position <= 0.0) return freqs[0].toDouble()
    if (position >= last.toDouble()) return freqs[last].toDouble()
    val lower = floor(position).toInt().coerceIn(0, last)
    val upper = (lower + 1).coerceAtMost(last)
    val fraction = position - lower
    return freqs[lower] + (freqs[upper] - freqs[lower]) * fraction
}

/**
 * Mutable tracking state. Lookup uses reference identity; [snapshot] returns
 * the immutable public view.
 */
private class MutableTrack(
    val id: Int,
    val startTimestampMs: Long,
) {
    var lastTimestampMs: Long = startTimestampMs
        private set
    var lastFrequencyHz: Float = Float.NaN
        private set
    var lastDb: Float = Float.NaN
        private set
    var firstFrequencyHz: Float = Float.NaN
        private set
    var missedFrames: Int = 0
    var matchedFrameCount: Int = 0
        private set

    private var sumT = 0.0
    private var sumF = 0.0
    private var sumTT = 0.0
    private var sumTF = 0.0
    private val samples = ArrayDeque<PeakTrackSample>()

    fun addSample(frame: SpectrumFrame, peak: SpectrumPeak, config: PeakTrackerConfig) {
        val widthHz = estimateWidthHz(frame, peak.bin, peak.db, config.window)
        val q = if (widthHz.isFinite() && widthHz > 0f) {
            val value = peak.frequencyHz / widthHz
            if (value.isFinite()) value else Float.NaN
        } else {
            Float.NaN
        }
        if (matchedFrameCount == 0) firstFrequencyHz = peak.frequencyHz
        lastTimestampMs = frame.timestampMs
        lastFrequencyHz = peak.frequencyHz
        lastDb = peak.db
        missedFrames = 0
        matchedFrameCount++

        // Accumulate in double precision; time origin is the track start so
        // large epoch timestamps do not eat the significant digits.
        val t = (frame.timestampMs - startTimestampMs) / 1000.0
        val f = peak.frequencyHz.toDouble()
        sumT += t
        sumF += f
        sumTT += t * t
        sumTF += t * f

        if (samples.size >= config.maxSamplesPerTrack) samples.removeFirst()
        samples.addLast(
            PeakTrackSample(
                timestampMs = frame.timestampMs,
                frequencyHz = peak.frequencyHz,
                db = peak.db,
                bin = peak.bin,
                widthHz = widthHz,
                q = q,
            ),
        )
    }

    val driftHzPerSec: Float
        get() {
            val n = matchedFrameCount
            if (n < 2) return 0f
            val denominator = n * sumTT - sumT * sumT
            if (denominator <= 1e-12) return 0f
            val slope = (n * sumTF - sumT * sumF) / denominator
            if (!slope.isFinite()) return 0f
            val value = slope.toFloat()
            return if (value.isFinite()) value else 0f
        }

    fun snapshot(): PeakTrack {
        val meanFrequency = if (matchedFrameCount > 0) {
            val mean = (sumF / matchedFrameCount).toFloat()
            if (mean.isFinite()) mean else lastFrequencyHz
        } else {
            lastFrequencyHz
        }
        var widthSum = 0.0
        var widthCount = 0
        for (sample in samples) {
            if (sample.widthHz.isFinite() && sample.widthHz > 0f) {
                widthSum += sample.widthHz
                widthCount++
            }
        }
        val widthHz = if (widthCount > 0) (widthSum / widthCount).toFloat() else Float.NaN
        val q = if (widthHz.isFinite() && widthHz > 0f) {
            val value = meanFrequency / widthHz
            if (value.isFinite()) value else Float.NaN
        } else {
            Float.NaN
        }
        return PeakTrack(
            id = id,
            startTimestampMs = startTimestampMs,
            lastTimestampMs = lastTimestampMs,
            firstFrequencyHz = firstFrequencyHz,
            lastFrequencyHz = lastFrequencyHz,
            meanFrequencyHz = meanFrequency,
            lastDb = lastDb,
            matchedFrameCount = matchedFrameCount,
            missedFrames = missedFrames,
            driftHzPerSec = driftHzPerSec,
            widthHz = widthHz,
            q = q,
            samples = samples.toList(),
        )
    }
}
