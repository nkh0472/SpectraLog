package dev.spectralog.app

/** Fixed audio window a trigger preview observes; it stops automatically. */
internal const val TRIGGER_PREVIEW_SECONDS = 10

/**
 * Trigger inputs and the effective raw hop a preview observes. The hop formula
 * mirrors the capture worker so the preview and [TriggeredCaptureGate] consume
 * the exact same PCM hops.
 */
internal data class TriggerPreviewSettings(
    val sampleRate: Int,
    val hopSamples: Int,
    val thresholdDbfs: Float,
    val preRollSeconds: Int,
    val postRollSeconds: Int,
) {
    val effectiveHopNs: Long
        get() = if (sampleRate <= 0 || hopSamples <= 0) {
            0L
        } else {
            hopSamples.toLong() * 1_000_000_000L / sampleRate
        }

    val effectiveHopMs: Double
        get() = if (sampleRate <= 0 || hopSamples <= 0) 0.0 else hopSamples * 1000.0 / sampleRate

    val isUsable: Boolean
        get() = sampleRate > 0 &&
            hopSamples > 0 &&
            thresholdDbfs.isFinite() &&
            preRollSeconds >= 0 &&
            postRollSeconds >= 0

    companion object {
        fun from(config: AnalysisConfig): TriggerPreviewSettings {
            val rate = config.sampleRate
            val hop = if (rate <= 0 || config.fftSize < 64) {
                0
            } else {
                (rate.toLong() * config.intervalMs / 1000L).toInt().coerceIn(64, config.fftSize)
            }
            return TriggerPreviewSettings(
                sampleRate = rate,
                hopSamples = hop,
                thresholdDbfs = config.triggerThresholdDbfs,
                preRollSeconds = config.triggerPreRollSeconds,
                postRollSeconds = config.triggerPostRollSeconds,
            )
        }
    }
}

/** Why a running preview was dropped instead of producing a result. */
internal enum class TriggerPreviewInvalidation {
    SESSION_CHANGED,
    SETTINGS_CHANGED,
    RECORDING_STARTED,
    BACKGROUNDED,
    TUNER_MODE,
    CANCELLED_BY_USER,
    INVALID_CONFIG,
}

/** Snapshot of what the preview observed so far; safe to read from the UI. */
internal data class TriggerPreviewProgress(
    val hopsObserved: Int,
    val maxHops: Int,
    val crossedHops: Int,
)

/**
 * Facts from one completed preview. Values are described in hops and
 * hypothetical trigger segments, never as saved events or recordings.
 */
internal data class TriggerPreviewResult(
    val settings: TriggerPreviewSettings,
    val durationSeconds: Int,
    val hopsObserved: Int,
    val maxHops: Int,
    val crossedHops: Int,
    val belowThresholdHops: Int,
    /** Min/max dBFS of hops strictly below the threshold, or null if none. */
    val backgroundMinDbfs: Float?,
    val backgroundMaxDbfs: Float?,
    /** Min/max dBFS of all observed hops, or null if none. */
    val overallMinDbfs: Float?,
    val overallMaxDbfs: Float?,
    /** Segments a real [TriggeredCaptureGate] would have opened on this PCM. */
    val hypotheticalSegments: Int,
    /** Samples a real gate would have written (pre-roll, triggers, post-roll). */
    val hypotheticalSamples: Long,
    val hypotheticalSegmentOpenAtEnd: Boolean,
) {
    val fractionAtOrAbove: Double
        get() = if (hopsObserved <= 0) 0.0 else crossedHops.toDouble() / hopsObserved

    val thresholdCrossed: Boolean get() = crossedHops > 0

    val effectiveHopMs: Double get() = settings.effectiveHopMs

    val hypotheticalAudioSeconds: Double
        get() = if (settings.sampleRate <= 0) {
            0.0
        } else {
            hypotheticalSamples.toDouble() / settings.sampleRate
        }

    /**
     * True when both below- and at/above-threshold hops were observed, or when
     * every hop reached the threshold: the threshold falls inside the observed
     * level range (or the level never leaves it), so a single level threshold
     * cannot reliably separate background from the intended event. A quiet
     * trial with no crossing is the only case where no note is needed.
     */
    val overlapNote: Boolean get() = hopsObserved > 0 && crossedHops > 0
}

internal sealed interface TriggerPreviewOutcome {
    data class Completed(val result: TriggerPreviewResult) : TriggerPreviewOutcome
    data class Invalidated(val reason: TriggerPreviewInvalidation) : TriggerPreviewOutcome
}

/**
 * Short, opt-in preview of a trigger threshold over raw PCM hops.
 *
 * It uses the same [TriggerMath] hop level and threshold comparison as
 * [TriggeredCaptureGate] and feeds a private gate copy in parallel only to
 * report hypothetical segments and audio. It writes no files, never changes
 * preferences and keeps no per-hop history: counters and ranges only, plus the
 * gate's fixed pre-roll ring while the preview runs. The first
 * [maxHops] non-empty hops complete it automatically.
 */
internal class TriggerPreview(
    val settings: TriggerPreviewSettings,
    val durationSeconds: Int = TRIGGER_PREVIEW_SECONDS,
) {
    enum class Phase { IDLE, RUNNING, DONE, INVALID }

    val maxHops: Int = if (!settings.isUsable || durationSeconds <= 0) {
        0
    } else {
        val total = durationSeconds.toLong() * settings.sampleRate
        val hops = (total + settings.hopSamples - 1L) / settings.hopSamples
        hops.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    private var gate: TriggeredCaptureGate? = null
    private var outcomeValue: TriggerPreviewOutcome? = null
    private var hopsObserved = 0
    private var crossedHops = 0
    private var belowHops = 0
    private var backgroundMinDbfs = Float.POSITIVE_INFINITY
    private var backgroundMaxDbfs = Float.NEGATIVE_INFINITY
    private var overallMinDbfs = Float.POSITIVE_INFINITY
    private var overallMaxDbfs = Float.NEGATIVE_INFINITY
    private var hypotheticalSegments = 0
    private var hypotheticalSamples = 0L

    @Synchronized
    fun start(): Boolean {
        if (phase == Phase.RUNNING) return false
        gate = null
        outcomeValue = null
        hopsObserved = 0
        crossedHops = 0
        belowHops = 0
        backgroundMinDbfs = Float.POSITIVE_INFINITY
        backgroundMaxDbfs = Float.NEGATIVE_INFINITY
        overallMinDbfs = Float.POSITIVE_INFINITY
        overallMaxDbfs = Float.NEGATIVE_INFINITY
        hypotheticalSegments = 0
        hypotheticalSamples = 0L
        if (!settings.isUsable || durationSeconds <= 0 || maxHops <= 0) {
            outcomeValue = TriggerPreviewOutcome.Invalidated(TriggerPreviewInvalidation.INVALID_CONFIG)
            phase = Phase.INVALID
            return false
        }
        gate = TriggeredCaptureGate(
            sampleRate = settings.sampleRate,
            thresholdDbfs = settings.thresholdDbfs,
            preRollSeconds = settings.preRollSeconds,
            postRollSeconds = settings.postRollSeconds,
        )
        phase = Phase.RUNNING
        return true
    }

    /** Feeds one raw hop from the worker; ignored once finished or invalidated. */
    @Synchronized
    fun onHop(hop: ShortArray) {
        if (phase != Phase.RUNNING) return
        if (hop.isEmpty()) return
        val level = TriggerMath.rmsDbfs(hop)
        val crossed = TriggerMath.isTriggered(level, settings.thresholdDbfs)
        hopsObserved++
        if (level < overallMinDbfs) overallMinDbfs = level
        if (level > overallMaxDbfs) overallMaxDbfs = level
        if (crossed) {
            crossedHops++
        } else {
            belowHops++
            if (level < backgroundMinDbfs) backgroundMinDbfs = level
            if (level > backgroundMaxDbfs) backgroundMaxDbfs = level
        }
        val currentGate = gate ?: return
        when (val chunk = currentGate.process(hop)) {
            is TriggeredChunk.Begin -> {
                hypotheticalSegments++
                hypotheticalSamples += chunk.preRoll.size.toLong() + chunk.current.size.toLong()
            }
            is TriggeredChunk.Continue -> {
                hypotheticalSamples += chunk.samples.size.toLong()
            }
            TriggeredChunk.Skip -> Unit
        }
        if (hopsObserved >= maxHops) finish(currentGate)
    }

    @Synchronized
    fun progress(): TriggerPreviewProgress = TriggerPreviewProgress(
        hopsObserved = hopsObserved,
        maxHops = maxHops,
        crossedHops = crossedHops,
    )

    @Synchronized
    fun outcome(): TriggerPreviewOutcome? = outcomeValue

    /** Drops a running preview without a result; a finished preview is kept. */
    @Synchronized
    fun invalidate(reason: TriggerPreviewInvalidation) {
        if (phase != Phase.RUNNING) return
        gate = null
        outcomeValue = TriggerPreviewOutcome.Invalidated(reason)
        phase = Phase.INVALID
    }

    private fun finish(currentGate: TriggeredCaptureGate) {
        outcomeValue = TriggerPreviewOutcome.Completed(
            TriggerPreviewResult(
                settings = settings,
                durationSeconds = durationSeconds,
                hopsObserved = hopsObserved,
                maxHops = maxHops,
                crossedHops = crossedHops,
                belowThresholdHops = belowHops,
                backgroundMinDbfs = if (belowHops > 0) backgroundMinDbfs else null,
                backgroundMaxDbfs = if (belowHops > 0) backgroundMaxDbfs else null,
                overallMinDbfs = if (hopsObserved > 0) overallMinDbfs else null,
                overallMaxDbfs = if (hopsObserved > 0) overallMaxDbfs else null,
                hypotheticalSegments = hypotheticalSegments,
                hypotheticalSamples = hypotheticalSamples,
                hypotheticalSegmentOpenAtEnd = currentGate.isActive,
            ),
        )
        gate = null
        phase = Phase.DONE
    }
}
