package dev.spectralog.app

/**
 * Absolute-deadline pacing for file replay (TODO C3).
 *
 * Each analyzed hop advances a sample cursor. Before a hop's results are
 * published, the caller passes the hop's sample count to [awaitSlot]; the
 * target time is `originNanos + floor(totalSamples * 1e9 / sampleRate)`.
 * Recomputing the deadline from the cumulative sample count every hop means
 * 44.1 kHz rounding and processing delays cannot accumulate as per-hop drift:
 * the hop rate always follows [sampleRate], not the requested interval.
 *
 * Waiting happens only for positive slack. If analysis has already reached or
 * passed the deadline, [awaitSlot] returns immediately and the caller still
 * publishes the hop; input is never skipped to catch up.
 *
 * [report] keeps two independent measurements:
 *  - pacing error: how late each hop was observed against its sample-clock
 *    deadline (`actual - deadline`); it grows when analysis falls behind;
 *  - scheduling jitter: how far a wait that actually slept overshot its
 *    deadline; it grows when the OS/scheduler wakes the worker late and stays
 *    zero when replay is late only because it never waits.
 *
 * The clock, wait, and interrupt sources are injectable so tests can drive
 * processing delays, cancellation, rounding and file tails with a fake clock.
 *
 * A pause (TODO A4) shifts [originNanos] forward by the paused duration via
 * [shiftOriginBy], so the sample-clock deadlines after resuming stay aligned
 * with the next hop and no catch-up burst is scheduled.
 *
 * Playback speed ([setSpeed], #25) scales the sample-clock duration of each
 * hop without touching the analyzed samples: the caller still analyzes every
 * hop, only the deadline spacing changes. A speed change rebases the current
 * segment on the last scheduled deadline, so changing speed mid-file does not
 * schedule a catch-up burst or leave a gap. At 1x with no speed change the
 * deadlines are identical to the original cumulative formula.
 *
 * A seek ([rebaseAfterSeek]) restarts the pacing clock at the seek position
 * without treating the skipped audio as analyzed time.
 */
internal class ReplayPacer(
    private val sampleRate: Int,
    originNanos: Long = System.nanoTime(),
    private val nowNanos: () -> Long = { System.nanoTime() },
    private val waitNanos: (Long) -> Unit = { ns ->
        Thread.sleep(ns / 1_000_000L, (ns % 1_000_000L).toInt())
    },
    private val isInterrupted: () -> Boolean = { Thread.currentThread().isInterrupted },
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
    }

    private var originNanos = originNanos
    private var segmentOriginNanos = originNanos
    private var segmentStartSamples = 0L
    private var lastDeadlineNanos = originNanos
    private var speed = ReplaySpeeds.DEFAULT
    private var cumulativeSamples = 0L
    private var hops = 0L
    private var waits = 0L
    private var lastAcceptedElapsedNanos = 0L
    private var totalPausedNanos = 0L
    private var lastPacingErrorNanos = 0L
    private var maxPacingErrorNanos = 0L
    private var schedulingJitterMaxNanos = 0L
    private var schedulingJitterTotalNanos = 0L

    /**
     * Waits until the sample-clock deadline for [samples] more analyzed samples
     * has arrived, then records the hop in the pacing report.
     *
     * Returns false when [isCancelled] is true or the worker is interrupted,
     * including while sleeping; the hop is then not committed to the report.
     * The interrupted flag is not restored: callers stop their replay loop on
     * false instead of relying on the flag.
     */
    fun awaitSlot(samples: Int, isCancelled: () -> Boolean): Boolean {
        require(samples > 0) { "samples must be positive" }
        if (isCancelled() || isInterrupted()) return false
        val targetSamples = cumulativeSamples + samples
        val deadline = deadlineNanos(targetSamples)
        var now = nowNanos()
        if (now < deadline) {
            while (now < deadline) {
                try {
                    waitNanos(deadline - now)
                } catch (_: InterruptedException) {
                    return false
                }
                now = nowNanos()
                if (isCancelled() || isInterrupted()) return false
            }
            val overshoot = now - deadline
            waits++
            schedulingJitterTotalNanos += overshoot
            if (overshoot > schedulingJitterMaxNanos) schedulingJitterMaxNanos = overshoot
        }
        cumulativeSamples = targetSamples
        hops++
        lastDeadlineNanos = deadline
        val pacingError = now - deadline
        lastPacingErrorNanos = pacingError
        if (pacingError > maxPacingErrorNanos) maxPacingErrorNanos = pacingError
        lastAcceptedElapsedNanos = now - originNanos
        return true
    }

    /**
     * Shifts the pacing origin forward by a paused duration (TODO A4) so the
     * deadlines after resuming are based on active replay time only. Already
     * accepted hops and their report measurements are unaffected.
     */
    fun shiftOriginBy(pausedNanos: Long) {
        require(pausedNanos >= 0L) { "pausedNanos must not be negative" }
        if (pausedNanos == 0L) return
        originNanos += pausedNanos
        segmentOriginNanos += pausedNanos
        lastDeadlineNanos += pausedNanos
        totalPausedNanos += pausedNanos
    }

    /**
     * Changes the playback speed for hops scheduled after this call (#25).
     * The next hop's deadline follows the last scheduled deadline by the hop's
     * audio duration divided by [newSpeed], so mid-file speed changes do not
     * accumulate rounding drift and 1x keeps the exact cumulative formula.
     */
    fun setSpeed(newSpeed: Float) {
        val normalized = ReplaySpeeds.normalize(newSpeed)
        if (normalized == speed) return
        if (hops > 0L) {
            segmentStartSamples = cumulativeSamples
            segmentOriginNanos = lastDeadlineNanos
        }
        speed = normalized
    }

    /**
     * Restarts the pacing clock at [nowNanos] after the input position jumped
     * (seek). The next hop is paced relative to the new time; skipped audio is
     * not counted as elapsed audio time.
     */
    fun rebaseAfterSeek(nowNanos: Long) {
        originNanos = nowNanos
        segmentOriginNanos = nowNanos
        segmentStartSamples = cumulativeSamples
        lastDeadlineNanos = nowNanos
    }

    /** Same as [rebaseAfterSeek] using the pacer's own clock. */
    fun rebaseAfterSeek() {
        rebaseAfterSeek(nowNanos())
    }

    /** Speed currently applied to hop deadlines. */
    val currentSpeed: Float
        get() = speed

    /** Snapshot of the pacing measurements for the hops accepted so far. */
    fun report(): ReplayPacingReport {
        val elapsed = if (hops == 0L) 0L else lastAcceptedElapsedNanos
        return ReplayPacingReport(
            sampleRate = sampleRate,
            hops = hops,
            analyzedSamples = cumulativeSamples,
            waits = waits,
            elapsedNanos = elapsed,
            audioNanos = nanosForSamples(cumulativeSamples),
            pacingErrorNanos = lastPacingErrorNanos,
            maxPacingErrorNanos = maxPacingErrorNanos,
            schedulingJitterMaxNanos = schedulingJitterMaxNanos,
            schedulingJitterTotalNanos = schedulingJitterTotalNanos,
            pausedNanos = totalPausedNanos,
        )
    }

    /**
     * Absolute deadline for a cumulative sample count. Split into whole
     * seconds and a remainder so the multiply cannot overflow for long files
     * and the floor matches the integer-millisecond frame timestamps.
     */
    private fun deadlineNanos(totalSamples: Long): Long {
        val deltaSamples = totalSamples - segmentStartSamples
        return segmentOriginNanos + scaleBySpeed(nanosForSamples(deltaSamples))
    }

    private fun scaleBySpeed(audioNanos: Long): Long {
        if (speed == 1f) return audioNanos
        return (audioNanos.toDouble() / speed.toDouble()).toLong()
    }

    private fun nanosForSamples(totalSamples: Long): Long {
        val wholeSeconds = totalSamples / sampleRate
        val remainder = totalSamples % sampleRate
        return wholeSeconds * NANOS_PER_SECOND +
            (remainder * NANOS_PER_SECOND) / sampleRate
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}

internal data class ReplayPacingReport(
    val sampleRate: Int,
    val hops: Long,
    val analyzedSamples: Long,
    /** Number of hops whose deadline was in the future and were waited for. */
    val waits: Long,
    /** Monotonic time from the pacing origin to the last accepted hop. */
    val elapsedNanos: Long,
    /** Sample-clock duration of [analyzedSamples] at [sampleRate], floored to ns. */
    val audioNanos: Long,
    /** Actual time minus sample-clock deadline for the last accepted hop. */
    val pacingErrorNanos: Long,
    val maxPacingErrorNanos: Long,
    /** Largest wake-up overshoot among waits that actually slept. */
    val schedulingJitterMaxNanos: Long,
    val schedulingJitterTotalNanos: Long,
    /** Total paused time shifted out of the pacing origin. */
    val pausedNanos: Long = 0L,
) {
    /** Timestamp `runReplay` assigns to the last analyzed hop's frame. */
    val finalFrameTimestampMs: Long get() = analyzedSamples * 1000L / sampleRate
    val schedulingJitterMeanNanos: Long
        get() = if (waits == 0L) 0L else schedulingJitterTotalNanos / waits
    val elapsedMs: Double get() = elapsedNanos / 1_000_000.0
    val audioMs: Double get() = audioNanos / 1_000_000.0
    val pausedMs: Double get() = pausedNanos / 1_000_000.0
    val pacingErrorMs: Double get() = pacingErrorNanos / 1_000_000.0
    val schedulingJitterMaxMs: Double get() = schedulingJitterMaxNanos / 1_000_000.0
}
