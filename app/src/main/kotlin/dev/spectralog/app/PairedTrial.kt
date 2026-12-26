package dev.spectralog.app

import kotlin.math.abs

/** Why two completed live-display checks were not compared. */
enum class TrialNotCompared {
    NO_PREVIOUS,
    PREVIOUS_INTERRUPTED,
    NO_OPTION_CHANGED,
    MULTIPLE_OPTIONS_CHANGED,
    CONDITIONS_CHANGED,
}

/**
 * The one option that changed between two checks. Only options that a live
 * display check can compare and that belong to a single setting are listed;
 * resolution is [FftSize], cadence is the transform interval, and an optional
 * visual layer is on/off.
 */
sealed class TrialChange {
    data class IntervalMs(val before: Int, val after: Int) : TrialChange()
    data class FftSize(val before: Int, val after: Int) : TrialChange()
    data class Layer(
        val layer: VisualLayer,
        val before: Boolean,
        val after: Boolean,
    ) : TrialChange()
}

/** Only features that are actually on may be suggested for disabling. */
fun visualLayersOf(config: AnalysisConfig): List<VisualLayer> = buildList {
    if (config.showScope) add(VisualLayer.SCOPE)
    if (config.maxHold) add(VisualLayer.MAX_HOLD)
    if (config.showLoudness) add(VisualLayer.LOUDNESS)
    if (config.showHarmonics) add(VisualLayer.HARMONICS)
    if (config.showPeaks) add(VisualLayer.PEAKS)
}

/** One completed check plus the session context that produced it. */
data class TrialSnapshot(
    val result: LiveCheckResult,
    val config: AnalysisConfig,
    val displayId: Int,
    val refreshHz: Float,
) {
    val decision: PerformanceDecision
        get() = decidePerformanceAction(
            result.toActionEvidence(
                displayHz = refreshHz.takeIf { it.isFinite() && it > 0f },
                appDrawCapHz = null,
                activeLayers = visualLayersOf(config),
            ),
        )
}

sealed class PairedTrialOutcome {
    data class Compared(
        val before: TrialSnapshot,
        val after: TrialSnapshot,
        val change: TrialChange,
    ) : PairedTrialOutcome() {
        val resolutionChanged: Boolean
            get() = before.result.settings.fftSize != after.result.settings.fftSize

        val cadenceChanged: Boolean
            get() = before.result.effectiveIntervalNs != after.result.effectiveIntervalNs
    }

    data class Independent(
        val snapshot: TrialSnapshot,
        val reason: TrialNotCompared,
    ) : PairedTrialOutcome()
}

/** Restores only the changed option to its value from the previous check. */
fun TrialChange.restore(config: AnalysisConfig): AnalysisConfig = when (this) {
    is TrialChange.IntervalMs -> config.copy(intervalMs = before)
    is TrialChange.FftSize -> config.copy(fftSize = before)
    is TrialChange.Layer -> when (layer) {
        VisualLayer.SCOPE -> config.copy(showScope = before)
        VisualLayer.MAX_HOLD -> config.copy(maxHold = before)
        VisualLayer.LOUDNESS -> config.copy(showLoudness = before)
        VisualLayer.HARMONICS -> config.copy(showHarmonics = before)
        VisualLayer.PEAKS -> config.copy(showPeaks = before)
    }
}

/**
 * Retains only the previous completed check in memory and decides whether the
 * next completed check can be compared with it.
 *
 * A paired comparison requires the same input, duration, route, display mode
 * and recording state, and exactly one changed option. Anything else is
 * reported as an independent result. An interrupted run breaks the chain so
 * the next completed run is independent, never compared with a stale baseline.
 */
class PairedTrialTracker {
    private var previous: TrialSnapshot? = null
    private var previousInterrupted = false

    fun record(snapshot: TrialSnapshot): PairedTrialOutcome {
        val before = previous
        previous = snapshot
        if (before == null) {
            val reason = if (previousInterrupted) {
                TrialNotCompared.PREVIOUS_INTERRUPTED
            } else {
                TrialNotCompared.NO_PREVIOUS
            }
            previousInterrupted = false
            return PairedTrialOutcome.Independent(snapshot, reason)
        }
        previousInterrupted = false
        if (!sameConditions(before, snapshot)) {
            return PairedTrialOutcome.Independent(snapshot, TrialNotCompared.CONDITIONS_CHANGED)
        }
        val changes = changedOptions(before.config, snapshot.config)
        return when (changes.size) {
            0 -> PairedTrialOutcome.Independent(snapshot, TrialNotCompared.NO_OPTION_CHANGED)
            1 -> PairedTrialOutcome.Compared(before, snapshot, changes.single())
            else -> PairedTrialOutcome.Independent(
                snapshot,
                TrialNotCompared.MULTIPLE_OPTIONS_CHANGED,
            )
        }
    }

    fun onInterrupted() {
        previous = null
        previousInterrupted = true
    }

    fun reset() {
        previous = null
        previousInterrupted = false
    }

    private fun sameConditions(before: TrialSnapshot, after: TrialSnapshot): Boolean {
        val previousSettings = before.result.settings
        val currentSettings = after.result.settings
        if (before.result.windowNs != after.result.windowNs) return false
        if (previousSettings.recording != currentSettings.recording) return false
        if (previousSettings.spectrumVisible != currentSettings.spectrumVisible) return false
        if (before.displayId != after.displayId) return false
        if (!sameRefreshRate(before.refreshHz, after.refreshHz)) return false
        return comparableConfig(before.config) == comparableConfig(after.config)
    }

    private fun sameRefreshRate(before: Float, after: Float): Boolean {
        val beforeKnown = before.isFinite() && before > 0f
        val afterKnown = after.isFinite() && after > 0f
        if (beforeKnown != afterKnown) return false
        if (!beforeKnown) return true
        return abs(before - after) <= 0.05f
    }

    private fun comparableConfig(config: AnalysisConfig): AnalysisConfig = config.copy(
        intervalMs = 0,
        fftSize = 0,
        showScope = false,
        maxHold = false,
        showLoudness = false,
        showHarmonics = false,
        showPeaks = false,
    )

    private fun changedOptions(before: AnalysisConfig, after: AnalysisConfig): List<TrialChange> =
        buildList {
            if (before.intervalMs != after.intervalMs) {
                add(TrialChange.IntervalMs(before.intervalMs, after.intervalMs))
            }
            if (before.fftSize != after.fftSize) {
                add(TrialChange.FftSize(before.fftSize, after.fftSize))
            }
            addLayer(VisualLayer.SCOPE, before.showScope, after.showScope)
            addLayer(VisualLayer.MAX_HOLD, before.maxHold, after.maxHold)
            addLayer(VisualLayer.LOUDNESS, before.showLoudness, after.showLoudness)
            addLayer(VisualLayer.HARMONICS, before.showHarmonics, after.showHarmonics)
            addLayer(VisualLayer.PEAKS, before.showPeaks, after.showPeaks)
        }

    private fun MutableList<TrialChange>.addLayer(
        layer: VisualLayer,
        before: Boolean,
        after: Boolean,
    ) {
        if (before != after) add(TrialChange.Layer(layer, before, after))
    }
}
