package dev.spectralog.app

import dev.spectralog.core.dsp.PitchDetector
import dev.spectralog.core.dsp.SpectrumFrame
import java.util.Arrays
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Lifecycle of the single-peak follower. */
enum class TrackStatus {
    /** No lock yet: looking for the strongest visible peak to seed on. */
    SEARCHING,
    /** Locked and following the peak every frame. */
    TRACKING,
    /** Locked, but the peak could not be found in the search window; waiting a few frames. */
    HOLDING,
    /** Lock lost; the next frames re-acquire the strongest visible peak (or wait for a tap). */
    LOST,
}

/**
 * Immutable snapshot of the follower for one frame. [frequencyHz], [db] and [rateHzPerSec]
 * are NaN when unknown.
 */
data class TrackMark(
    val status: TrackStatus,
    val frequencyHz: Float = Float.NaN,
    val db: Float = Float.NaN,
    val rateHzPerSec: Float = Float.NaN,
    val timestampMs: Long = 0L,
) {
    val isLocked: Boolean get() = status == TrackStatus.TRACKING || status == TrackStatus.HOLDING
}

/** One point of the track trail for the waterfall overlay. [lost] breaks the drawn line. */
data class TrackSample(
    val timestampMs: Long,
    val frequencyHz: Float,
    val lost: Boolean = false,
)

/**
 * Follows one moving spectral peak frame by frame ("peak tracking", an optional observation aid).
 *
 * This is pure logic: it never changes the DSP output, recording or files. It reads the dB array of
 * the current [SpectrumFrame] and the visible frequency range, and keeps a short trail history.
 *
 * Behaviour:
 *  - With no lock, the strongest dominant local peak inside the visible range (at or above
 *    [MIN_SEED_HZ], which avoids the DC / sub-bass noise bins) becomes the seed, provided it stands
 *    at least [MIN_PROMINENCE_DB] above the median of its surrounding bins.
 *  - While locked, only local peaks inside a small window around the previous frequency are
 *    considered ([SEARCH_HALF_WINDOW_FRACTION], at least [SEARCH_HALF_WINDOW_MIN_HZ]); the peak
 *    nearest to the previous frequency wins, so the follower stays on the same peak even when a
 *    neighbouring peak is stronger.
 *  - A frame without a valid peak in the window enters [TrackStatus.HOLDING]; after
 *    [HOLD_FRAMES] frames or [HOLD_MAX_MS] the lock is declared [TrackStatus.LOST], a lost sample
 *    breaks the trail, and later frames re-acquire the strongest visible peak.
 *  - A locked frequency that leaves the visible range (zoom / pan) drops the lock and the trail.
 *  - [selectFrequency] retargets the lock to the dominant local peak nearest to a tapped frequency.
 *
 * The tracker is single-threaded (UI thread) and allocation-light apart from one small mark and
 * one sample per tracked frame. Not thread-safe.
 */
class PeakTracker {
    /**
     * Trail retention in milliseconds. Defaults to [HISTORY_RETENTION_MS] (5 minutes), which
     * covers every waterfall span; the overlay asks for just the slice it can display.
     */
    var historyRetentionMs: Long = HISTORY_RETENTION_MS
        set(value) {
            field = value.coerceAtLeast(1_000L)
        }

    /** Latest snapshot produced by [update] / [selectFrequency]; null after [reset] or while off. */
    var mark: TrackMark? = null
        private set

    private val history = ArrayDeque<TrackSample>()
    private val backgroundScratch = FloatArray(2 * PROMINENCE_MAX_RADIUS_BINS + 1)
    private var active = false
    private var status = TrackStatus.SEARCHING
    private var lockedHz = Float.NaN
    private var lockedDb = Float.NaN
    private var holdFrames = 0
    private var holdStartMs = 0L
    private var lastTimestampMs = Long.MIN_VALUE

    /**
     * Feeds one display frame. When [enabled] is false the follower is switched off, its state is
     * cleared and null is returned (no state is produced while the feature is off).
     */
    fun update(
        frame: SpectrumFrame,
        minHz: Float,
        maxHz: Float,
        timestampMs: Long,
        enabled: Boolean = true,
    ): TrackMark? {
        if (!enabled) {
            if (active) reset()
            return null
        }
        active = true
        val nyquist = frame.sampleRate / 2f
        val low = if (minHz <= maxHz) minHz else maxHz
        val high = if (minHz <= maxHz) maxHz else minHz
        val visibleLo = low.coerceAtLeast(0f)
        val visibleHi = high.coerceAtMost(nyquist)
        val usableRange = visibleHi > visibleLo && visibleLo.isFinite() && visibleHi.isFinite() &&
            frame.binCount >= 3
        if (lastTimestampMs != Long.MIN_VALUE &&
            (timestampMs < lastTimestampMs || timestampMs - lastTimestampMs > HISTORY_GAP_MS)
        ) {
            // Seek, restart or a long pause: the old trail no longer lines up with the waterfall.
            clearTrail()
        }
        lastTimestampMs = timestampMs
        if (!usableRange) return publish(miss(timestampMs))

        if (lockedHz.isFinite() && (lockedHz < visibleLo || lockedHz > visibleHi)) {
            // The tracked peak left the visible range (zoom / pan): drop lock and trail together.
            lockedHz = Float.NaN
            lockedDb = Float.NaN
            holdFrames = 0
            status = TrackStatus.SEARCHING
            clearTrail()
        }

        if (lockedHz.isFinite()) {
            val halfWindow = max(lockedHz * SEARCH_HALF_WINDOW_FRACTION, SEARCH_HALF_WINDOW_MIN_HZ)
            val windowLo = max(visibleLo, lockedHz - halfWindow)
            val windowHi = min(visibleHi, lockedHz + halfWindow)
            val hit = findNearestPeak(frame, lockedHz, windowLo, windowHi)
            if (hit == null) return publish(miss(timestampMs))
            lockedHz = hit.frequencyHz.coerceIn(visibleLo, visibleHi)
            lockedDb = hit.db
            holdFrames = 0
            status = TrackStatus.TRACKING
            appendSample(TrackSample(timestampMs, lockedHz, lost = false))
            return publish(
                TrackMark(TrackStatus.TRACKING, lockedHz, lockedDb, estimateRateHzPerSec(), timestampMs),
            )
        }

        // SEARCHING or LOST: (re-)acquire the strongest peak of the visible range.
        val seedLo = max(visibleLo, MIN_SEED_HZ)
        val seed = if (seedLo <= visibleHi) findStrongestPeak(frame, seedLo, visibleHi) else null
        if (seed == null) return publish(miss(timestampMs))
        lockedHz = seed.frequencyHz.coerceIn(visibleLo, visibleHi)
        lockedDb = seed.db
        holdFrames = 0
        status = TrackStatus.TRACKING
        appendSample(TrackSample(timestampMs, lockedHz, lost = false))
        return publish(TrackMark(TrackStatus.TRACKING, lockedHz, lockedDb, Float.NaN, timestampMs))
    }

    /**
     * Retargets the lock to the dominant local peak of [frame] nearest to [frequencyHz] (a tap on
     * the spectrum). Prefers peaks that stand [MIN_PROMINENCE_DB] above their background, falls
     * back to the nearest local peak and finally to the nearest bin. Restarts the trail and rate
     * estimate at the new target. Returns null (state unchanged) when there is nothing to lock.
     */
    fun selectFrequency(
        frame: SpectrumFrame,
        frequencyHz: Float,
        minHz: Float,
        maxHz: Float,
        timestampMs: Long = frame.timestampMs,
    ): TrackMark? {
        if (!frequencyHz.isFinite()) return null
        val nyquist = frame.sampleRate / 2f
        val low = if (minHz <= maxHz) minHz else maxHz
        val high = if (minHz <= maxHz) maxHz else minHz
        val visibleLo = low.coerceAtLeast(0f)
        val visibleHi = high.coerceAtMost(nyquist)
        val n = frame.binCount
        if (!(visibleHi > visibleLo) || n < 3) return null
        val target = frequencyHz.coerceIn(visibleLo, visibleHi)
        val range = frame.binsForRange(visibleLo, visibleHi)
        var chosen: PeakCandidate? = null
        if (range != null) {
            val db = frame.binsDb
            val lo = max(1, range.first)
            val hi = min(range.last, n - 2)
            var nearestAny: PeakCandidate? = null
            var nearestAnyDistance = Float.MAX_VALUE
            var nearestStrong: PeakCandidate? = null
            var nearestStrongDistance = Float.MAX_VALUE
            for (b in lo..hi) {
                if (!isDominantPeak(db, b)) continue
                val candidate = candidate(frame, b) ?: continue
                if (candidate.frequencyHz < visibleLo || candidate.frequencyHz > visibleHi) continue
                val distance = abs(candidate.frequencyHz - target)
                if (distance < nearestAnyDistance) {
                    nearestAnyDistance = distance
                    nearestAny = candidate
                }
                if (distance < nearestStrongDistance && prominenceDb(frame, b) >= MIN_PROMINENCE_DB) {
                    nearestStrongDistance = distance
                    nearestStrong = candidate
                }
            }
            chosen = nearestStrong ?: nearestAny
        }
        if (chosen == null) {
            val bin = frame.binForFrequency(target).coerceIn(0, n - 1)
            val level = frame.binsDb[bin]
            if (!level.isFinite()) return null
            val frequency = frame.frequencyOfBin(bin)
            if (!frequency.isFinite() || frequency <= 0f) return null
            chosen = PeakCandidate(frequency.coerceIn(visibleLo, visibleHi), level)
        }
        active = true
        status = TrackStatus.TRACKING
        lockedHz = chosen.frequencyHz
        lockedDb = chosen.db
        holdFrames = 0
        clearTrail()
        lastTimestampMs = timestampMs
        appendSample(TrackSample(timestampMs, lockedHz, lost = false))
        return publish(TrackMark(TrackStatus.TRACKING, lockedHz, lockedDb, Float.NaN, timestampMs))
    }

    /** Forgets lock, trail and rate samples (feature off, stop, restart, analysis switch). */
    fun reset() {
        active = false
        status = TrackStatus.SEARCHING
        lockedHz = Float.NaN
        lockedDb = Float.NaN
        holdFrames = 0
        holdStartMs = 0L
        lastTimestampMs = Long.MIN_VALUE
        history.clear()
        mark = null
    }

    /** Clears the trail and rate samples but keeps the lock (waterfall history was re-anchored). */
    fun clearTrail() {
        history.clear()
    }

    /** Trail points with timestamps in [fromMs, toMs], in chronological order. */
    fun samplesBetween(fromMs: Long, toMs: Long): List<TrackSample> {
        if (history.isEmpty() || fromMs > toMs) return emptyList()
        val out = ArrayList<TrackSample>(min(history.size, 2048))
        for (sample in history) {
            if (sample.timestampMs in fromMs..toMs) out.add(sample)
        }
        return out
    }

    /** All retained trail points, oldest first. */
    fun historySnapshot(): List<TrackSample> = history.toList()

    /** Number of retained trail points. */
    val historySize: Int get() = history.size

    private fun miss(timestampMs: Long): TrackMark {
        if (!lockedHz.isFinite()) {
            return TrackMark(status, timestampMs = timestampMs)
        }
        if (holdFrames == 0) {
            holdFrames = 1
            holdStartMs = timestampMs
            return TrackMark(TrackStatus.HOLDING, lockedHz, lockedDb, Float.NaN, timestampMs)
        }
        holdFrames += 1
        if (holdFrames > HOLD_FRAMES || timestampMs - holdStartMs > HOLD_MAX_MS) {
            val lostHz = lockedHz
            lockedHz = Float.NaN
            lockedDb = Float.NaN
            holdFrames = 0
            status = TrackStatus.LOST
            appendSample(TrackSample(timestampMs, lostHz, lost = true))
            return TrackMark(TrackStatus.LOST, lostHz, Float.NaN, Float.NaN, timestampMs)
        }
        return TrackMark(TrackStatus.HOLDING, lockedHz, lockedDb, Float.NaN, timestampMs)
    }

    private fun publish(mark: TrackMark): TrackMark {
        this.mark = mark
        return mark
    }

    private fun appendSample(sample: TrackSample) {
        val ts = sample.timestampMs
        while (history.isNotEmpty() && ts - history.first().timestampMs > historyRetentionMs) {
            history.removeFirst()
        }
        while (history.size >= MAX_HISTORY_SAMPLES) history.removeFirst()
        history.addLast(sample)
    }

    /**
     * Rate of change (Hz/s) from the contiguous non-lost tail of the trail within
     * [RATE_WINDOW_MS]: ordinary least-squares slope of frequency over time. Needs at least two
     * samples spanning [RATE_MIN_SPAN_MS]; otherwise NaN.
     */
    private fun estimateRateHzPerSec(): Float {
        val now = history.lastOrNull()?.timestampMs ?: return Float.NaN
        val windowStart = now - RATE_WINDOW_MS
        var firstIndex = history.size
        var i = history.lastIndex
        while (i >= 0) {
            val sample = history[i]
            if (sample.lost || sample.timestampMs < windowStart) break
            firstIndex = i
            i -= 1
        }
        val count = history.size - firstIndex
        if (count < 2) return Float.NaN
        val first = history[firstIndex]
        val last = history[history.size - 1]
        if (last.timestampMs - first.timestampMs < RATE_MIN_SPAN_MS) return Float.NaN
        var meanT = 0.0
        var meanF = 0.0
        for (j in firstIndex until history.size) {
            meanT += history[j].timestampMs
            meanF += history[j].frequencyHz
        }
        meanT /= count * 1000.0
        meanF /= count
        var numerator = 0.0
        var denominator = 0.0
        for (j in firstIndex until history.size) {
            val dt = history[j].timestampMs / 1000.0 - meanT
            numerator += dt * (history[j].frequencyHz - meanF)
            denominator += dt * dt
        }
        if (denominator <= 0.0) return Float.NaN
        return (numerator / denominator).toFloat()
    }

    /** Strongest dominant local peak in [loHz, hiHz] that is prominent enough, or null. */
    private fun findStrongestPeak(frame: SpectrumFrame, loHz: Float, hiHz: Float): PeakCandidate? {
        val range = frame.binsForRange(loHz, hiHz) ?: return null
        val db = frame.binsDb
        val n = db.size
        val lo = max(1, range.first)
        val hi = min(range.last, n - 2)
        if (lo > hi) return null
        var best: PeakCandidate? = null
        for (b in lo..hi) {
            if (!isDominantPeak(db, b)) continue
            val candidate = candidate(frame, b) ?: continue
            if (candidate.frequencyHz < loHz || candidate.frequencyHz > hiHz) continue
            if (best != null && candidate.db <= best.db) continue
            if (prominenceDb(frame, b) < MIN_PROMINENCE_DB) continue
            best = candidate
        }
        return best
    }

    /**
     * Dominant local peak in [loHz, hiHz] nearest to [centerHz] that is prominent enough, or null.
     * Only peaks inside the window are considered, so the follower stays on its own peak.
     */
    private fun findNearestPeak(frame: SpectrumFrame, centerHz: Float, loHz: Float, hiHz: Float): PeakCandidate? {
        val range = frame.binsForRange(loHz, hiHz) ?: return null
        val db = frame.binsDb
        val n = db.size
        val lo = max(1, range.first)
        val hi = min(range.last, n - 2)
        if (lo > hi) return null
        var best: PeakCandidate? = null
        var bestDistance = Float.MAX_VALUE
        for (b in lo..hi) {
            if (!isDominantPeak(db, b)) continue
            val candidate = candidate(frame, b) ?: continue
            if (candidate.frequencyHz < loHz || candidate.frequencyHz > hiHz) continue
            val distance = abs(candidate.frequencyHz - centerHz)
            if (distance > bestDistance) continue
            if (distance == bestDistance && best != null && candidate.db <= best.db) continue
            if (prominenceDb(frame, b) < MIN_PROMINENCE_DB) continue
            best = candidate
            bestDistance = distance
        }
        return best
    }

    /**
     * A local maximum that is also the tallest bin within [LOBE_MERGE_BINS] on either side. This
     * suppresses noise ripples on the shoulder of the same peak (they are dominated by the peak
     * top) and keeps only real, resolvable peaks.
     */
    private fun isDominantPeak(db: FloatArray, b: Int): Boolean {
        val v = db[b]
        if (!v.isFinite() || !(v > db[b - 1] && v >= db[b + 1])) return false
        val from = max(0, b - LOBE_MERGE_BINS)
        val to = min(db.size - 1, b + LOBE_MERGE_BINS)
        for (j in from..to) {
            if (db[j] > v) return false
        }
        return true
    }

    /**
     * Peak level above the local background: peak dB minus the median of the surrounding bins
     * within a radius of max([PROMINENCE_MIN_RADIUS_BINS], bin/4) capped at
     * [PROMINENCE_MAX_RADIUS_BINS], ignoring the main lobe ([PROMINENCE_MASK_BINS] bins each side).
     */
    private fun prominenceDb(frame: SpectrumFrame, bin: Int): Float {
        val db = frame.binsDb
        val n = db.size
        val radius = max(PROMINENCE_MIN_RADIUS_BINS, min(PROMINENCE_MAX_RADIUS_BINS, bin / 4))
        val scratch = backgroundScratch
        var count = 0
        val from = max(0, bin - radius)
        val to = min(n - 1, bin + radius)
        for (j in from..to) {
            if (abs(j - bin) <= PROMINENCE_MASK_BINS) continue
            val v = db[j]
            if (v.isFinite() && count < scratch.size) scratch[count++] = v
        }
        if (count < 3) return 0f
        Arrays.sort(scratch, 0, count)
        return db[bin] - scratch[count / 2]
    }

    /**
     * Refines a peak bin: uniform FFT grids use parabolic interpolation of the log magnitude for
     * both frequency and level; non-uniform grids (CQT / third-octave) use the bin centre and bin
     * level directly. Same frequency refinement as core PeakDetector.refineFrequency.
     */
    private fun candidate(frame: SpectrumFrame, bin: Int): PeakCandidate? {
        val db = frame.binsDb
        val raw = db[bin]
        if (!raw.isFinite() || bin < 1 || bin > db.size - 2) return null
        if (frame.binFrequenciesHz != null) {
            val frequency = frame.frequencyOfBin(bin)
            if (!frequency.isFinite() || frequency <= 0f) return null
            return PeakCandidate(frequency, raw)
        }
        val a = db[bin - 1]
        val c = db[bin + 1]
        var delta = 0f
        var level = raw
        if (a.isFinite() && c.isFinite()) {
            val denominator = a - 2f * raw + c
            if (denominator != 0f && denominator.isFinite()) {
                delta = (0.5f * (a - c) / denominator).coerceIn(-0.5f, 0.5f)
                // Vertex level of the parabola through the three bins: raw - 0.5 * delta² * D.
                level = raw - 0.5f * delta * delta * denominator
            }
        }
        val frequency = (bin + delta) * (frame.sampleRate.toFloat() / frame.fftSize)
        if (!frequency.isFinite() || frequency <= 0f) return null
        return PeakCandidate(frequency, level)
    }

    private data class PeakCandidate(val frequencyHz: Float, val db: Float)

    companion object {
        /** Seed search ignores bins below this frequency (DC / sub-bass noise). */
        const val MIN_SEED_HZ = 40f

        /** Accept only peaks standing at least this far above their local background (6 dB SNR). */
        const val MIN_PROMINENCE_DB = 6f

        /** Search window half-width around the locked frequency: ±3.5 %. */
        const val SEARCH_HALF_WINDOW_FRACTION = 0.035f

        /** Lower floor of the search half-width so low-frequency locks can still move. */
        const val SEARCH_HALF_WINDOW_MIN_HZ = 15f

        /** Local maxima within ±this many bins of a taller bin are treated as that peak's lobe. */
        const val LOBE_MERGE_BINS = 4

        /** Background statistics ignore the main lobe: ±this many bins around the peak bin. */
        const val PROMINENCE_MASK_BINS = 4

        /** Minimum background radius in bins (≈24 samples). */
        const val PROMINENCE_MIN_RADIUS_BINS = 16

        /** Maximum background radius in bins. */
        const val PROMINENCE_MAX_RADIUS_BINS = 128

        /** Consecutive missed frames tolerated before the lock is declared lost. */
        const val HOLD_FRAMES = 12

        /** Longest time a lock may be held without a valid peak before it is declared lost. */
        const val HOLD_MAX_MS = 600L

        /** Rate-of-change estimation window. */
        const val RATE_WINDOW_MS = 500L

        /** Minimum time span of the samples used for the rate estimate. */
        const val RATE_MIN_SPAN_MS = 100L

        /** A timestamp jump backwards or larger than this clears the trail (seek, restart, pause). */
        const val HISTORY_GAP_MS = 1_000L

        /** Default trail retention (5 minutes). */
        const val HISTORY_RETENTION_MS = 300_000L

        /** Hard cap on retained trail points. */
        const val MAX_HISTORY_SAMPLES = 20_000
    }
}

/** Formatting helpers for the tracking readout (pure, JVM-testable). */
object PeakTrackText {
    /** Scientific pitch name of [frequencyHz] relative to [a4ReferenceHz], or null if invalid. */
    fun noteName(frequencyHz: Float, a4ReferenceHz: Float): String? {
        if (!frequencyHz.isFinite() || frequencyHz <= 0f) return null
        val a4 = if (a4ReferenceHz.isFinite() && a4ReferenceHz > 0f) a4ReferenceHz else 440f
        val midi = (69.0 + 12.0 * ln(frequencyHz / a4) / ln(2.0)).roundToInt()
        return PitchDetector.noteName(midi)
    }

    /** Signed rate of change with one decimal and the Hz/s unit, or "—" when unknown. */
    fun formatRate(rateHzPerSec: Float): String =
        if (rateHzPerSec.isFinite()) {
            // Values that round to zero must not print a negative sign ("-0.0 Hz/s"),
            // which looks like a real downward drift; normalize to "+0.0 Hz/s".
            val formatted = String.format(Locale.US, "%+.1f Hz/s", rateHzPerSec)
            if (formatted == "-0.0 Hz/s") "+0.0 Hz/s" else formatted
        } else {
            "—"
        }
}

/** Harmonic marker orders 2–5 that fall inside the visible frequency range (pure logic). */
object PeakTrackHarmonics {
    const val FIRST_ORDER = 2
    const val LAST_ORDER = 5

    /** Orders (2..5) whose frequency is inside [minHz, maxHz]; empty for unusable input. */
    fun visibleOrders(fundamentalHz: Float, minHz: Float, maxHz: Float): List<Int> {
        if (!fundamentalHz.isFinite() || fundamentalHz <= 0f || !(maxHz > minHz)) return emptyList()
        return (FIRST_ORDER..LAST_ORDER).filter { order ->
            val frequency = fundamentalHz * order
            frequency >= minHz && frequency <= maxHz
        }
    }

    /** Frequencies of the visible harmonic orders. */
    fun frequencies(fundamentalHz: Float, minHz: Float, maxHz: Float): List<Float> =
        visibleOrders(fundamentalHz, minHz, maxHz).map { fundamentalHz * it }
}

/**
 * Time mapping of the track trail onto the waterfall overlay (pure logic). The overlay is drawn on
 * top of the waterfall, whose newest row is at the top (y = 0) and whose oldest visible row (span
 * seconds ago) is at the bottom (y = height).
 */
object TrackOverlayGeometry {
    /**
     * Pixel y of a trail sample, or NaN when the arguments are unusable or the sample lies newer
     * than the anchor (before the newest waterfall row). Samples older than the span yield y > height
     * and are clipped by the canvas.
     */
    fun y(anchorTimestampMs: Long, sampleTimestampMs: Long, spanSeconds: Float, heightPx: Float): Float {
        if (!(spanSeconds > 0f) || !spanSeconds.isFinite() || !(heightPx > 0f) || !heightPx.isFinite()) {
            return Float.NaN
        }
        val ageMs = anchorTimestampMs - sampleTimestampMs
        if (ageMs < 0L) return Float.NaN
        return ageMs.toFloat() / (spanSeconds * 1000f) * heightPx
    }

    /** Span of [spanSeconds] in milliseconds; 0 when the span is unusable. */
    fun spanMs(spanSeconds: Float): Long =
        if (spanSeconds > 0f && spanSeconds.isFinite()) (spanSeconds * 1000f).toLong() else 0L
}
