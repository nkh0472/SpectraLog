package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import kotlin.math.max
import kotlin.math.min

/**
 * Trial thresholds for the live-display decision, kept in one place so they can
 * be reviewed and tuned during device validation.
 *
 * The decision only observes one measurement window. It never changes capture,
 * sampling, stored files or preferences; recommendations are advisory.
 */
object PerformanceThresholds {
    /** Worker pressure: at least 5% of completed hops took longer than the hop budget. */
    const val WORKER_OVERRUN_FRACTION = 0.05

    /** Worker pressure: three consecutive hops exceeded the hop budget. */
    const val WORKER_CONSECUTIVE_OVERRUNS = 3

    /** Visible updates are irregular below 80% of the visible target rate. */
    const val VISIBLE_RATE_FRACTION = 0.80

    /** Visible gaps are irregular above max(150 ms, 3 / visible target seconds). */
    const val VISIBLE_GAP_MIN_NS = 150_000_000L
    const val VISIBLE_GAP_TARGETS = 3.0

    /** Production counts as near target at 80% of 1 / effective hop. */
    const val PRODUCTION_NEAR_TARGET_FRACTION = 0.80

    /** "Worker time low" when the measured worker occupancy is below 50%. */
    const val WORKER_LOW_UTILIZATION_FRACTION = 0.50

    /** Write time is slow at 25% of the hop budget, or one write longer than a hop. */
    const val SLOW_WRITE_P95_FRACTION = 0.25
    const val SLOW_WRITE_MAX_HOP_FRACTION = 1.0

    /** Ongoing warning needs two affected windows, and two clear windows to recover. */
    const val AFFECTED_WINDOWS_TO_WARN = 2
    const val CLEAR_WINDOWS_TO_RECOVER = 2

    /** Transform intervals the settings screen offers, in milliseconds. */
    val SUPPORTED_INTERVALS_MS: List<Int> = listOf(10, 15, 20, 25, 30, 50, 100)
}

/** Optional visual layers that can be turned off to compare draw load. */
enum class VisualLayer {
    SCOPE,
    MAX_HOLD,
    LOUDNESS,
    HARMONICS,
    PEAKS,
}

/** Rows of the decision table, in evaluation order. */
enum class DecisionBranch {
    INCOMPLETE,
    SLOW_WRITES_WITH_OVERRUNS,
    WORKER_OVERRUNS,
    LOW_PRODUCTION,
    DELIVERY_BELOW_VISIBLE_TARGET,
    IRREGULAR_VISIBLE_UPDATES,
    STABLE,
}

/** The one action the user is asked to take. */
enum class RecommendedAction {
    REVIEW_SETTING,
    REPEAT,
    KEEP_SETTINGS,
}

/** Which advice text belongs with a branch, including its measured context. */
enum class ActionHint {
    INCOMPLETE,
    SLOW_WRITES,
    FFT_NEXT_INTERVAL,
    FFT_AT_HOP_LIMIT,
    BAND_ALTERNATE_MODE,
    INPUT_OR_SCHEDULING,
    FRAME_REPLACEMENT_OR_MAIN_THREAD,
    DISABLE_VISUAL_LAYER,
    OPTIONAL_SHORTER_INTERVAL,
}

/**
 * One measured window of the live display path. Producer, delivery and draw
 * counts are over the same [windowNs] when the evidence comes from a live
 * check. The ongoing warning may pass a separate [producerWindowNs] because
 * its latest worker window is shorter than a delivery window stretched by a
 * busy main thread; pass 0 when both are the same window. Stages that were not
 * measured stay at their default (for example null write times in a
 * non-recording live check).
 */
data class PerformanceActionEvidence(
    val effectiveHopNs: Long,
    val windowNs: Long,
    val producerWindowNs: Long = 0L,
    val hops: Int,
    val spectraProduced: Int,
    val deliveries: Int,
    val distinctDraws: Int,
    val longestDeliveryGapNs: Long,
    val longestDrawGapNs: Long,
    val processP95Ns: Long = 0L,
    val overrunCount: Int = 0,
    val maxConsecutiveOverruns: Int = 0,
    val writeP95Ns: Long? = null,
    val writeMaxNs: Long? = null,
    val displayHz: Float? = null,
    val appDrawCapHz: Float? = null,
    val activeLayers: List<VisualLayer> = emptyList(),
    val analysisMode: AnalysisMode = AnalysisMode.FFT,
    val recording: Boolean = false,
    val samplesTruncated: Boolean = false,
    val measurementError: Boolean = false,
    val sampleRate: Int? = null,
    val intervalMs: Int? = null,
    val fftSize: Int? = null,
    val hopSamples: Int? = null,
    val workerOccupancy: Double? = null,
) {
    /** 1 / effective hop seconds. */
    val targetUpdatesPerSecond: Double
        get() = if (effectiveHopNs > 0L) 1_000_000_000.0 / effectiveHopNs else 0.0

    /** Visible target, or null when the current refresh rate is unknown. */
    val visibleTargetPerSecond: Double?
        get() = visibleTargetPerSecond(targetUpdatesPerSecond, displayHz, appDrawCapHz)
}

/**
 * The visible target is min(production target, current display Hz, explicit app
 * draw cap). When the refresh rate is unavailable there is no visible target:
 * we report observed rates instead of grading them against a guessed 60 Hz.
 * An app draw cap alone does not establish the visible target because the
 * display itself may still be slower.
 */
fun visibleTargetPerSecond(
    productionTarget: Double,
    displayHz: Float?,
    drawCapHz: Float?,
): Double? {
    if (!(productionTarget > 0.0) || productionTarget.isNaN()) return null
    if (displayHz == null || !(displayHz > 0f) || !displayHz.isFinite()) return null
    var target = min(productionTarget, displayHz.toDouble())
    if (drawCapHz != null && drawCapHz > 0f && drawCapHz.isFinite()) {
        target = min(target, drawCapHz.toDouble())
    }
    return target
}

/** Irregular visible draws are longer than max(150 ms, 3 / target seconds). */
fun visibleGapThresholdNs(visibleTargetPerSecond: Double): Long {
    val targetGapNs = if (visibleTargetPerSecond > 0.0) {
        PerformanceThresholds.VISIBLE_GAP_TARGETS * 1_000_000_000.0 / visibleTargetPerSecond
    } else {
        Double.MAX_VALUE
    }
    return max(PerformanceThresholds.VISIBLE_GAP_MIN_NS.toDouble(), targetGapNs).toLong()
}

/**
 * The shared worker-pressure rule: 5% of hops over budget or three consecutive
 * overruns. Used by [decidePerformanceAction] and by the session snapshot's
 * legacy [AnalysisSession.PerformanceSnapshot.overloaded] flag so both report
 * the same condition.
 */
fun isWorkerPressure(overrunCount: Int, hops: Int, maxConsecutiveOverruns: Int): Boolean {
    if (hops <= 0) return false
    val overrunFraction = overrunCount.toDouble() / hops
    return overrunFraction >= PerformanceThresholds.WORKER_OVERRUN_FRACTION ||
        maxConsecutiveOverruns >= PerformanceThresholds.WORKER_CONSECUTIVE_OVERRUNS
}

/** A count over one elapsed window, in events per second. */
fun ratePerSecond(count: Int, windowNs: Long): Double {
    if (windowNs <= 0L) return 0.0
    return count * 1_000_000_000.0 / windowNs
}

/**
 * The next supported transform interval that actually increases the hop.
 * FFT size is untouched, so bin spacing stays the same. Null means the hop is
 * already capped by the FFT size (or there is no larger interval to try).
 */
fun nextSupportedFftIntervalMs(evidence: PerformanceActionEvidence): Int? {
    val rate = evidence.sampleRate ?: return null
    val fft = evidence.fftSize ?: return null
    val currentInterval = evidence.intervalMs ?: return null
    val currentHop = evidence.hopSamples ?: return null
    if (rate <= 0 || fft <= 0 || currentHop <= 0) return null
    return PerformanceThresholds.SUPPORTED_INTERVALS_MS.firstOrNull { interval ->
        if (interval <= currentInterval) {
            false
        } else {
            val hop = (rate.toLong() * interval / 1000L).toInt().coerceIn(64, fft)
            hop > currentHop
        }
    }
}

/** The shared decision: one branch, one recommended action, one trade-off. */
data class PerformanceDecision(
    val branch: DecisionBranch,
    val action: RecommendedAction,
    val hint: ActionHint,
    val suggestedLayer: VisualLayer? = null,
    val nextIntervalMs: Int? = null,
    val targetUpdatesPerSecond: Double = 0.0,
    val visibleTargetPerSecond: Double? = null,
    val displayRateKnown: Boolean = false,
    val workerPressure: Boolean = false,
    val irregularVisibleUpdates: Boolean = false,
    val affected: Boolean = false,
)

/**
 * Decide what the user should do from one window of evidence. The order is
 * deliberate: stop at the first row that matches, and recommend exactly one
 * action. A missed deadline is only evidence of slow work, never proof that
 * audio was dropped, and no branch claims a GPU fault.
 */
fun decidePerformanceAction(evidence: PerformanceActionEvidence): PerformanceDecision {
    val productionTarget = evidence.targetUpdatesPerSecond
    val visibleTarget = visibleTargetPerSecond(
        productionTarget,
        evidence.displayHz,
        evidence.appDrawCapHz,
    )

    fun decision(
        branch: DecisionBranch,
        action: RecommendedAction,
        hint: ActionHint,
        layer: VisualLayer? = null,
        nextIntervalMs: Int? = null,
        workerPressure: Boolean = false,
        irregularVisibleUpdates: Boolean = false,
    ): PerformanceDecision = PerformanceDecision(
        branch = branch,
        action = action,
        hint = hint,
        suggestedLayer = layer,
        nextIntervalMs = nextIntervalMs,
        targetUpdatesPerSecond = productionTarget,
        visibleTargetPerSecond = visibleTarget,
        displayRateKnown = visibleTarget != null,
        workerPressure = workerPressure,
        irregularVisibleUpdates = irregularVisibleUpdates,
        affected = branch != DecisionBranch.INCOMPLETE && branch != DecisionBranch.STABLE,
    )

    // 1. Error or incomplete measurement: do not prescribe FFT changes.
    if (evidence.measurementError || evidence.windowNs <= 0L || evidence.hops <= 0 ||
        evidence.effectiveHopNs <= 0L
    ) {
        return decision(
            DecisionBranch.INCOMPLETE,
            RecommendedAction.REPEAT,
            ActionHint.INCOMPLETE,
        )
    }

    val producedWindowNs = if (evidence.producerWindowNs > 0L) {
        evidence.producerWindowNs
    } else {
        evidence.windowNs
    }
    val producedRate = ratePerSecond(evidence.spectraProduced, producedWindowNs)
    val deliveredRate = ratePerSecond(evidence.deliveries, evidence.windowNs)
    val drawnRate = ratePerSecond(evidence.distinctDraws, evidence.windowNs)
    val workerPressure = isWorkerPressure(
        evidence.overrunCount,
        evidence.hops,
        evidence.maxConsecutiveOverruns,
    )
    val writesMeasured = evidence.writeP95Ns != null || evidence.writeMaxNs != null
    val writeP95ThresholdNs =
        (evidence.effectiveHopNs * PerformanceThresholds.SLOW_WRITE_P95_FRACTION).toLong()
    val writeMaxThresholdNs =
        (evidence.effectiveHopNs * PerformanceThresholds.SLOW_WRITE_MAX_HOP_FRACTION).toLong()
    val writesSlow = writesMeasured && (
        (evidence.writeP95Ns ?: 0L) >= writeP95ThresholdNs ||
            (evidence.writeMaxNs ?: 0L) > writeMaxThresholdNs
        )

    // 2. Overruns coincide with slow writes: compare monitoring with a separate
    // user-started recording; never suggest disabling saving.
    if (workerPressure && writesSlow) {
        return decision(
            DecisionBranch.SLOW_WRITES_WITH_OVERRUNS,
            RecommendedAction.REPEAT,
            ActionHint.SLOW_WRITES,
            workerPressure = true,
        )
    }

    // 3. Worker overruns without write evidence.
    if (workerPressure) {
        if (evidence.analysisMode == AnalysisMode.FFT) {
            val next = nextSupportedFftIntervalMs(evidence)
            return if (next != null) {
                decision(
                    DecisionBranch.WORKER_OVERRUNS,
                    RecommendedAction.REVIEW_SETTING,
                    ActionHint.FFT_NEXT_INTERVAL,
                    nextIntervalMs = next,
                    workerPressure = true,
                )
            } else {
                decision(
                    DecisionBranch.WORKER_OVERRUNS,
                    RecommendedAction.REVIEW_SETTING,
                    ActionHint.FFT_AT_HOP_LIMIT,
                    workerPressure = true,
                )
            }
        }
        return decision(
            DecisionBranch.WORKER_OVERRUNS,
            RecommendedAction.REVIEW_SETTING,
            ActionHint.BAND_ALTERNATE_MODE,
            workerPressure = true,
        )
    }

    // 4. Worker time low (no overrun pressure) while production is well below
    // 1 / H: check input pacing, sample rate and the observation window before
    // blaming rendering.
    val producedNearTarget =
        producedRate >= productionTarget * PerformanceThresholds.PRODUCTION_NEAR_TARGET_FRACTION
    val workerTimeLow = evidence.workerOccupancy == null ||
        evidence.workerOccupancy < PerformanceThresholds.WORKER_LOW_UTILIZATION_FRACTION
    if (!producedNearTarget && (workerTimeLow || !workerPressure)) {
        return decision(
            DecisionBranch.LOW_PRODUCTION,
            RecommendedAction.REPEAT,
            ActionHint.INPUT_OR_SCHEDULING,
        )
    }

    // With an unknown refresh rate there is no visible target to grade against.
    // Branch 3 still ran above, so worker overruns are reported without a
    // guessed display rate.
    if (visibleTarget != null) {
        val gapThresholdNs = visibleGapThresholdNs(visibleTarget)
        val irregularVisibleUpdates =
            drawnRate < visibleTarget * PerformanceThresholds.VISIBLE_RATE_FRACTION ||
                evidence.longestDrawGapNs > gapThresholdNs

        if (irregularVisibleUpdates) {
            val layer = evidence.activeLayers.firstOrNull()
            // 5. Production near target, deliveries below visible target and
            // draws insufficient: inspect frame replacement and main-thread work.
            if (deliveredRate < visibleTarget) {
                return decision(
                    DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET,
                    RecommendedAction.REPEAT,
                    ActionHint.FRAME_REPLACEMENT_OR_MAIN_THREAD,
                    layer = layer,
                    irregularVisibleUpdates = true,
                )
            }
            // 6. Delivery sufficient, but few distinct draws or long gaps:
            // repeat with one active visual layer off. Never claim a GPU fault.
            return decision(
                DecisionBranch.IRREGULAR_VISIBLE_UPDATES,
                RecommendedAction.REPEAT,
                ActionHint.DISABLE_VISUAL_LAYER,
                layer = layer,
                irregularVisibleUpdates = true,
            )
        }
    }

    // 7. Stable within this window. No long-run or thermal guarantee.
    return decision(
        DecisionBranch.STABLE,
        RecommendedAction.KEEP_SETTINGS,
        ActionHint.OPTIONAL_SHORTER_INTERVAL,
    )
}

/** Why a window was flagged, so warning copy can name the trigger. */
enum class PerformanceReason {
    WORKER_OVERRUNS,
    SLOW_WRITES,
    LOW_PRODUCTION,
    DELIVERY_BELOW_TARGET,
    DRAWS_BELOW_TARGET,
}

/**
 * A trigger plus its measured and target values for the matching
 * `perf_reason_*` string, in placeholder order. Values are already in the
 * unit the string prints (fps, spectra/s, ms, percent as 0..100).
 */
data class PerformanceReasonDetail(
    val reason: PerformanceReason,
    val args: List<Any>,
)

/**
 * Explains an affected [decision] from the same evidence window that produced
 * it. Returns null for stable/incomplete decisions. The branch, not the
 * numeric thresholds, decides the reason, so the text always matches the
 * recommended action.
 */
fun performanceReason(
    decision: PerformanceDecision,
    evidence: PerformanceActionEvidence,
): PerformanceReasonDetail? {
    if (!decision.affected) return null
    val windowNs = evidence.windowNs
    val hops = evidence.hops
    if (windowNs <= 0L || hops <= 0) return null
    val producedWindowNs = if (evidence.producerWindowNs > 0L) {
        evidence.producerWindowNs
    } else {
        windowNs
    }
    val overrunPercent = evidence.overrunCount * 100.0 / hops
    val overrunTargetPercent = PerformanceThresholds.WORKER_OVERRUN_FRACTION * 100.0
    val analysisLoadPercent = (evidence.workerOccupancy ?: 0.0) * 100.0
    val hopMs = evidence.effectiveHopNs / 1_000_000.0
    return when (decision.branch) {
        DecisionBranch.SLOW_WRITES_WITH_OVERRUNS -> PerformanceReasonDetail(
            PerformanceReason.SLOW_WRITES,
            listOf(
                evidence.overrunCount,
                hops,
                overrunPercent,
                overrunTargetPercent,
                (evidence.writeP95Ns ?: 0L) / 1_000_000.0,
                hopMs * PerformanceThresholds.SLOW_WRITE_P95_FRACTION,
                (evidence.writeMaxNs ?: 0L) / 1_000_000.0,
                hopMs * PerformanceThresholds.SLOW_WRITE_MAX_HOP_FRACTION,
                analysisLoadPercent,
            ),
        )
        DecisionBranch.WORKER_OVERRUNS -> PerformanceReasonDetail(
            PerformanceReason.WORKER_OVERRUNS,
            listOf(
                evidence.overrunCount,
                hops,
                overrunPercent,
                overrunTargetPercent,
                evidence.maxConsecutiveOverruns,
                PerformanceThresholds.WORKER_CONSECUTIVE_OVERRUNS,
                evidence.processP95Ns / 1_000_000.0,
                hopMs,
                analysisLoadPercent,
            ),
        )
        DecisionBranch.LOW_PRODUCTION -> PerformanceReasonDetail(
            PerformanceReason.LOW_PRODUCTION,
            listOf(
                ratePerSecond(evidence.spectraProduced, producedWindowNs),
                evidence.targetUpdatesPerSecond,
                PerformanceThresholds.PRODUCTION_NEAR_TARGET_FRACTION * 100.0,
            ),
        )
        DecisionBranch.DELIVERY_BELOW_VISIBLE_TARGET -> {
            val visibleTarget = decision.visibleTargetPerSecond ?: return null
            PerformanceReasonDetail(
                PerformanceReason.DELIVERY_BELOW_TARGET,
                listOf(
                    ratePerSecond(evidence.deliveries, windowNs),
                    visibleTarget,
                    ratePerSecond(evidence.distinctDraws, windowNs),
                ),
            )
        }
        DecisionBranch.IRREGULAR_VISIBLE_UPDATES -> {
            val visibleTarget = decision.visibleTargetPerSecond ?: return null
            PerformanceReasonDetail(
                PerformanceReason.DRAWS_BELOW_TARGET,
                listOf(
                    ratePerSecond(evidence.distinctDraws, windowNs),
                    visibleTarget,
                    PerformanceThresholds.VISIBLE_RATE_FRACTION * 100.0,
                    ratePerSecond(evidence.deliveries, windowNs),
                    evidence.longestDrawGapNs / 1_000_000.0,
                    visibleGapThresholdNs(visibleTarget) / 1_000_000.0,
                ),
            )
        }
        DecisionBranch.INCOMPLETE,
        DecisionBranch.STABLE,
        -> null
    }
}

/** Map a completed live-display check onto the shared evidence. */
fun LiveCheckResult.toActionEvidence(
    displayHz: Float?,
    appDrawCapHz: Float?,
    activeLayers: List<VisualLayer>,
): PerformanceActionEvidence {
    val occupancy = if (effectiveIntervalNs > 0L) {
        processP95Ns.toDouble() / effectiveIntervalNs
    } else {
        null
    }
    return PerformanceActionEvidence(
        effectiveHopNs = effectiveIntervalNs,
        windowNs = windowNs,
        hops = hopsCompleted,
        spectraProduced = spectraProduced,
        deliveries = deliveries,
        distinctDraws = distinctDraws,
        longestDeliveryGapNs = longestDeliveryGapNs,
        longestDrawGapNs = longestDrawGapNs,
        processP95Ns = processP95Ns,
        overrunCount = overrunCount,
        maxConsecutiveOverruns = maxConsecutiveOverruns,
        writeP95Ns = writeP95Ns,
        writeMaxNs = writeMaxNs,
        displayHz = displayHz,
        appDrawCapHz = appDrawCapHz,
        activeLayers = activeLayers,
        analysisMode = settings.analysisMode,
        recording = settings.recording,
        samplesTruncated = samplesTruncated,
        sampleRate = settings.sampleRate,
        intervalMs = settings.intervalMs,
        fftSize = settings.fftSize,
        hopSamples = settings.hopSamples,
        workerOccupancy = occupancy,
    )
}

/**
 * Ongoing-warning hysteresis: two consecutive affected windows show the warning;
 * two consecutive clear windows hide it again. Incomplete measurements do not
 * count either way. Dismissal lives outside this gate (until settings change).
 */
class PerformanceWarningGate(
    private val affectedWindowsToWarn: Int = PerformanceThresholds.AFFECTED_WINDOWS_TO_WARN,
    private val clearWindowsToRecover: Int = PerformanceThresholds.CLEAR_WINDOWS_TO_RECOVER,
) {
    var warningVisible: Boolean = false
        private set
    var lastAffectedDecision: PerformanceDecision? = null
        private set

    private var affectedRun = 0
    private var clearRun = 0

    fun onDecision(decision: PerformanceDecision): Boolean {
        when (decision.branch) {
            DecisionBranch.INCOMPLETE -> return warningVisible
            DecisionBranch.STABLE -> {
                affectedRun = 0
                if (clearRun < clearWindowsToRecover) clearRun++
                if (clearRun >= clearWindowsToRecover) {
                    warningVisible = false
                    lastAffectedDecision = null
                }
            }
            else -> {
                clearRun = 0
                if (affectedRun < affectedWindowsToWarn) affectedRun++
                lastAffectedDecision = decision
                if (affectedRun >= affectedWindowsToWarn) warningVisible = true
            }
        }
        return warningVisible
    }

    fun reset() {
        warningVisible = false
        lastAffectedDecision = null
        affectedRun = 0
        clearRun = 0
    }
}

/** Distinct draws and the longest gap inside one measurement window. */
data class DrawWindow(
    val distinctDraws: Int,
    val longestGapNs: Long,
)

/**
 * Counts distinct drawn frame sequences and their gaps for the ongoing warning.
 * A repeated sequence redraws the same frame and is not a distinct draw. Gaps
 * include the window's edges so a stall at either edge is visible.
 */
class PerformanceWindowTracker(
    private val clockNs: () -> Long,
) {
    private var lastSequence = 0L
    private var draws = 0
    private var firstDrawNs = 0L
    private var lastDrawNs = 0L
    private var longestBetweenDrawsNs = 0L

    fun onDraw(sequence: Long, nowNs: Long = clockNs()) {
        if (sequence <= 0L || sequence == lastSequence) return
        if (draws == 0) {
            firstDrawNs = nowNs
        } else {
            val gap = nowNs - lastDrawNs
            if (gap > longestBetweenDrawsNs) longestBetweenDrawsNs = gap
        }
        lastSequence = sequence
        lastDrawNs = nowNs
        draws++
    }

    fun finishWindow(windowNs: Long, windowEndNs: Long = clockNs()): DrawWindow {
        if (windowNs <= 0L) {
            reset()
            return DrawWindow(0, 0L)
        }
        val result = if (draws == 0) {
            DrawWindow(0, windowNs)
        } else {
            val windowStartNs = windowEndNs - windowNs
            val startGap = (firstDrawNs - windowStartNs).coerceAtLeast(0L)
            val endGap = (windowEndNs - lastDrawNs).coerceAtLeast(0L)
            DrawWindow(
                distinctDraws = draws,
                longestGapNs = maxOf(longestBetweenDrawsNs, startGap, endGap),
            )
        }
        resetWindow()
        return result
    }

    /** Ends one window but remembers the last sequence, so a redraw of the
     *  previous window's final frame is not counted as a new distinct draw. */
    private fun resetWindow() {
        draws = 0
        firstDrawNs = 0L
        lastDrawNs = 0L
        longestBetweenDrawsNs = 0L
    }

    fun reset() {
        lastSequence = 0L
        resetWindow()
    }
}
