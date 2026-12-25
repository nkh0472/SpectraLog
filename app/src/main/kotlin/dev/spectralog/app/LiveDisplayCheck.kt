package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import java.util.Arrays

/**
 * Immutable description of the live session a display check measures.
 * The worker computes its hop with the same formula as [from].
 */
data class LiveCheckSettings(
    val sampleRate: Int,
    val fftSize: Int,
    val intervalMs: Int,
    val hopSamples: Int,
    val analysisMode: AnalysisMode,
    val useTestSignal: Boolean,
    val recording: Boolean,
    val spectrumVisible: Boolean,
    val source: Int = 0,
) {
    /** The worker's effective hop period in nanoseconds, truncated like the capture loop. */
    val effectiveIntervalNs: Long
        get() = hopSamples.toLong() * 1_000_000_000L / sampleRate.coerceAtLeast(1)

    companion object {
        fun from(
            config: AnalysisConfig,
            recording: Boolean,
            spectrumVisible: Boolean,
        ): LiveCheckSettings {
            val hop = (config.sampleRate.toLong() * config.intervalMs / 1000L)
                .toInt()
                .coerceIn(64, config.fftSize)
            return LiveCheckSettings(
                sampleRate = config.sampleRate,
                fftSize = config.fftSize,
                intervalMs = config.intervalMs,
                hopSamples = hop,
                analysisMode = config.analysisMode,
                useTestSignal = config.useTestSignal,
                recording = recording,
                spectrumVisible = spectrumVisible,
                source = config.source,
            )
        }
    }
}

/** Why a running check was dropped instead of producing a result. */
enum class LiveCheckInvalidation {
    SESSION_CHANGED,
    SETTINGS_CHANGED,
    BACKGROUNDED,
    REFRESH_RATE_CHANGED,
    DISPLAY_HIDDEN,
    CANCELLED_BY_USER,
    NO_FIRST_FRAME,
}

/** Result of one completed check: facts only, no thresholds or recommendations. */
data class LiveCheckResult(
    val settings: LiveCheckSettings,
    val effectiveIntervalNs: Long,
    val windowNs: Long,
    val hopsCompleted: Int,
    val spectraProduced: Int,
    val deliveries: Int,
    val distinctDraws: Int,
    val longestDeliveryGapNs: Long,
    val longestDrawGapNs: Long,
    val processP95Ns: Long,
    val acquisitionP95Ns: Long,
    /** Only present when a recording was running for the whole check. */
    val writeP95Ns: Long?,
    val writeMaxNs: Long?,
    val overrunCount: Int,
    val maxConsecutiveOverruns: Int,
    val samplesRecorded: Int,
    val samplesTruncated: Boolean,
) {
    val overrunFraction: Double
        get() = if (hopsCompleted <= 0) 0.0 else overrunCount.toDouble() / hopsCompleted

    val targetUpdatesPerSecond: Double
        get() = if (effectiveIntervalNs <= 0L) 0.0 else 1_000_000_000.0 / effectiveIntervalNs

    val hopsPerSecond: Double get() = rate(hopsCompleted)
    val producedPerSecond: Double get() = rate(spectraProduced)
    val deliveredPerSecond: Double get() = rate(deliveries)
    val drawnPerSecond: Double get() = rate(distinctDraws)

    private fun rate(count: Int): Double =
        if (windowNs <= 0L) 0.0 else count * 1_000_000_000.0 / windowNs
}

sealed class LiveCheckOutcome {
    data class Completed(val result: LiveCheckResult) : LiveCheckOutcome()
    data class Invalidated(val reason: LiveCheckInvalidation) : LiveCheckOutcome()
}

/**
 * Small, allocation-free (apart from the fixed hop sample arrays allocated at
 * [start]) state machine for one live display check.
 *
 * All timestamps come from the caller's single monotonic clock in nanoseconds
 * (SystemClock.elapsedRealtimeNanos in the app). The worker calls
 * [onWorkerHop] from the analysis thread; the main thread calls everything
 * else. Methods are synchronized and critical sections are a few primitive
 * operations, so a draw callback never performs I/O or formatting.
 *
 * Lifecycle: start -> WAITING_FIRST_FRAME (first delivery) -> SETTLING
 * (2 s) -> COLLECTING (15 s) -> DONE. Any transition that would make the
 * comparison meaningless calls [invalidate] instead. Starting with an
 * invisible spectrum and every interruption produce no result, so they can
 * never expose a drawing score or a display warning.
 */
class LiveDisplayCheck(
    private val clockNs: () -> Long,
    private val settleNs: Long = SETTLE_NS,
    private val collectNs: Long = COLLECT_NS,
    private val firstFrameTimeoutNs: Long = FIRST_FRAME_TIMEOUT_NS,
    private val hopCapacity: Int = HOP_SAMPLE_CAPACITY,
) {
    enum class Phase { IDLE, WAITING_FIRST_FRAME, SETTLING, COLLECTING, DONE, INVALID }

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    private var settings: LiveCheckSettings? = null
    private var effectiveIntervalNs = 0L
    private var firstFrameDeadlineNs = 0L
    private var collectStartNs = 0L
    private var collectEndNs = 0L

    private var hopsCompleted = 0
    private var spectraProduced = 0
    private var deliveries = 0
    private var distinctDraws = 0
    private var overrunCount = 0
    private var currentOverrunRun = 0
    private var maxConsecutiveOverruns = 0
    private var lastDeliveryNs = 0L
    private var lastDrawSequence = 0L
    private var lastDrawNs = 0L
    private var longestDeliveryGapNs = 0L
    private var longestDrawGapNs = 0L
    private var hopSamples = 0
    private var samplesTruncated = false
    private var processSamples: LongArray? = null
    private var acquisitionSamples: LongArray? = null
    private var writeSamples: LongArray? = null
    private var outcome: LiveCheckOutcome? = null

    fun isRunning(): Boolean = when (phase) {
        Phase.WAITING_FIRST_FRAME, Phase.SETTLING, Phase.COLLECTING -> true
        else -> false
    }

    @Synchronized
    fun outcome(): LiveCheckOutcome? = outcome

    @Synchronized
    fun nextDeadlineNs(): Long? = when (phase) {
        Phase.WAITING_FIRST_FRAME -> firstFrameDeadlineNs
        Phase.SETTLING -> collectStartNs
        Phase.COLLECTING -> collectEndNs
        else -> null
    }

    /**
     * Begins a new check. Returns false (and records DISPLAY_HIDDEN) when the
     * analyzer screen is not visible; a hidden view has no drawing score.
     */
    @Synchronized
    fun start(settings: LiveCheckSettings, nowNs: Long = clockNs()): Boolean {
        releaseSamples()
        this.settings = settings
        effectiveIntervalNs = settings.effectiveIntervalNs
        resetRun()
        outcome = null
        phase = Phase.IDLE
        if (!settings.spectrumVisible) {
            finishInvalidated(LiveCheckInvalidation.DISPLAY_HIDDEN)
            return false
        }
        processSamples = LongArray(hopCapacity)
        acquisitionSamples = LongArray(hopCapacity)
        writeSamples = if (settings.recording) LongArray(hopCapacity) else null
        firstFrameDeadlineNs = nowNs + firstFrameTimeoutNs
        phase = Phase.WAITING_FIRST_FRAME
        return true
    }

    /** Drops a running check. A check that already finished keeps its outcome. */
    @Synchronized
    fun invalidate(reason: LiveCheckInvalidation, nowNs: Long = clockNs()) {
        if (!isRunning()) return
        finishInvalidated(reason)
    }

    /**
     * A frame was delivered to the analyzer screen (MainActivity.onFrame).
     * Sequence numbers are session-local and start at 1; 0 and negative values
     * (replay or unknown sources) are ignored.
     */
    @Synchronized
    fun onDelivery(sequence: Long, nowNs: Long = clockNs()) {
        if (sequence <= 0L) return
        advance(nowNs)
        when (phase) {
            Phase.WAITING_FIRST_FRAME -> {
                collectStartNs = nowNs + settleNs
                collectEndNs = collectStartNs + collectNs
                phase = Phase.SETTLING
            }
            Phase.COLLECTING -> {
                if (nowNs < collectEndNs) {
                    val previous = if (deliveries == 0) collectStartNs else lastDeliveryNs
                    val gap = nowNs - previous
                    if (gap > longestDeliveryGapNs) longestDeliveryGapNs = gap
                    lastDeliveryNs = nowNs
                    deliveries = increment(deliveries)
                }
            }
            else -> Unit
        }
    }

    /**
     * [SpectrumView.onDraw] consumed the spectrum with this sequence number.
     * Redrawing the same sequence again does not count as a new draw.
     */
    @Synchronized
    fun onDraw(sequence: Long, nowNs: Long = clockNs()) {
        if (sequence <= 0L) return
        advance(nowNs)
        if (phase != Phase.COLLECTING || nowNs >= collectEndNs) return
        if (sequence == lastDrawSequence) return
        val previous = if (distinctDraws == 0) collectStartNs else lastDrawNs
        val gap = nowNs - previous
        if (gap > longestDrawGapNs) longestDrawGapNs = gap
        lastDrawSequence = sequence
        lastDrawNs = nowNs
        distinctDraws = increment(distinctDraws)
    }

    /**
     * One completed hop from the capture worker. [acquireNs] is the time spent
     * acquiring the input (blocking read, or test-signal pacing/generation),
     * [processNs] the time after acquisition up to the end of the hop, and
     * [writeNs] the file/CSV writing part inside [processNs]. Only the window
     * between settle end and the collection timeout is counted.
     */
    @Synchronized
    fun onWorkerHop(
        nowNs: Long,
        acquireNs: Long,
        processNs: Long,
        writeNs: Long,
        produced: Boolean,
    ) {
        val current = settings ?: return
        advance(nowNs)
        if (phase != Phase.COLLECTING || nowNs >= collectEndNs) return
        hopsCompleted = increment(hopsCompleted)
        if (processNs > effectiveIntervalNs) {
            overrunCount = increment(overrunCount)
            currentOverrunRun = increment(currentOverrunRun)
            if (currentOverrunRun > maxConsecutiveOverruns) {
                maxConsecutiveOverruns = currentOverrunRun
            }
        } else {
            currentOverrunRun = 0
        }
        if (produced) spectraProduced = increment(spectraProduced)
        if (hopSamples < hopCapacity) {
            processSamples!![hopSamples] = processNs.coerceAtLeast(0L)
            acquisitionSamples!![hopSamples] = acquireNs.coerceAtLeast(0L)
            if (current.recording) {
                writeSamples!![hopSamples] = writeNs.coerceAtLeast(0L)
            }
            hopSamples++
        } else {
            samplesTruncated = true
        }
    }

    /**
     * Advances deadlines and, at the collection timeout, summarizes the fixed
     * sample buffers once. Call on the main thread at the posted deadline (and
     * it is safe to call at any time). This is deliberately the only place
     * that sorts samples or builds the result, never [onDraw].
     */
    @Synchronized
    fun tick(nowNs: Long = clockNs()) {
        advance(nowNs)
        if (phase == Phase.COLLECTING && nowNs >= collectEndNs) finishCompleted()
    }

    private fun advance(nowNs: Long) {
        when (phase) {
            Phase.WAITING_FIRST_FRAME -> {
                if (nowNs >= firstFrameDeadlineNs) {
                    finishInvalidated(LiveCheckInvalidation.NO_FIRST_FRAME)
                }
            }
            Phase.SETTLING -> {
                if (nowNs >= collectStartNs) phase = Phase.COLLECTING
            }
            else -> Unit
        }
    }

    private fun finishCompleted() {
        val current = settings ?: return
        val deliveryEndGap = if (deliveries == 0) collectNs else collectEndNs - lastDeliveryNs
        if (deliveryEndGap > longestDeliveryGapNs) longestDeliveryGapNs = deliveryEndGap
        val drawEndGap = if (distinctDraws == 0) collectNs else collectEndNs - lastDrawNs
        if (drawEndGap > longestDrawGapNs) longestDrawGapNs = drawEndGap
        val n = hopSamples
        val processP95 = percentile95(processSamples, n)
        val acquisitionP95 = percentile95(acquisitionSamples, n)
        val writeP95 = if (current.recording) percentile95(writeSamples, n) else null
        val writeMax = if (current.recording) maximum(writeSamples, n) else null
        val result = LiveCheckResult(
            settings = current,
            effectiveIntervalNs = effectiveIntervalNs,
            windowNs = collectNs,
            hopsCompleted = hopsCompleted,
            spectraProduced = spectraProduced,
            deliveries = deliveries,
            distinctDraws = distinctDraws,
            longestDeliveryGapNs = longestDeliveryGapNs,
            longestDrawGapNs = longestDrawGapNs,
            processP95Ns = processP95,
            acquisitionP95Ns = acquisitionP95,
            writeP95Ns = writeP95,
            writeMaxNs = writeMax,
            overrunCount = overrunCount,
            maxConsecutiveOverruns = maxConsecutiveOverruns,
            samplesRecorded = n,
            samplesTruncated = samplesTruncated,
        )
        releaseSamples()
        phase = Phase.DONE
        outcome = LiveCheckOutcome.Completed(result)
    }

    private fun finishInvalidated(reason: LiveCheckInvalidation) {
        releaseSamples()
        phase = Phase.INVALID
        outcome = LiveCheckOutcome.Invalidated(reason)
    }

    private fun resetRun() {
        firstFrameDeadlineNs = 0L
        collectStartNs = 0L
        collectEndNs = 0L
        hopsCompleted = 0
        spectraProduced = 0
        deliveries = 0
        distinctDraws = 0
        overrunCount = 0
        currentOverrunRun = 0
        maxConsecutiveOverruns = 0
        lastDeliveryNs = 0L
        lastDrawSequence = 0L
        lastDrawNs = 0L
        longestDeliveryGapNs = 0L
        longestDrawGapNs = 0L
        hopSamples = 0
        samplesTruncated = false
    }

    private fun releaseSamples() {
        processSamples = null
        acquisitionSamples = null
        writeSamples = null
        hopSamples = 0
    }

    private fun increment(value: Int): Int =
        if (value == Int.MAX_VALUE) value else value + 1

    private fun percentile95(samples: LongArray?, count: Int): Long {
        if (samples == null || count <= 0) return 0L
        val n = count.coerceAtMost(samples.size)
        Arrays.sort(samples, 0, n)
        // Nearest-rank p95: rank = ceil(0.95 * n).
        val rank = (n * 95 + 99) / 100
        return samples[(rank - 1).coerceIn(0, n - 1)]
    }

    private fun maximum(samples: LongArray?, count: Int): Long {
        if (samples == null || count <= 0) return 0L
        val n = count.coerceAtMost(samples.size)
        var best = Long.MIN_VALUE
        for (i in 0 until n) {
            if (samples[i] > best) best = samples[i]
        }
        return best.coerceAtLeast(0L)
    }

    companion object {
        const val SETTLE_NS = 2_000_000_000L
        const val COLLECT_NS = 15_000_000_000L
        const val FIRST_FRAME_TIMEOUT_NS = 5_000_000_000L
        const val FIRST_FRAME_TIMEOUT_SECONDS = 5
        /** Covers 15 s at the shortest supported hop (256 samples at 192 kHz, about 11.3k hops). */
        const val HOP_SAMPLE_CAPACITY = 16384
    }
}
