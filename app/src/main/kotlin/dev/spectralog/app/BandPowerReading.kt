package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandPowerIntegrator
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WindowFunction
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow

/**
 * Why a selected frequency range cannot produce a band-power reading.
 * Every reason has a dedicated localized explanation instead of a failed
 * calculation.
 */
enum class BandPowerUnavailable {
    NO_SELECTION,
    NO_FRAME,
    BAND_FRAME,
    UNSUPPORTED_EDGES,
    EMPTY_RANGE,
    NO_LEVEL,
}

/** Whether the band-power action is hidden, disabled or enabled. */
enum class BandPowerActionState { HIDE, DISABLED, ENABLED }

/**
 * A validated selection in one FFT frame that has not been integrated yet.
 *
 * The planner resolves the selection to the same inclusive bin-centre range
 * [BandPowerIntegrator.integrateBand] uses, but only the user's explicit
 * confirmation executes the integration. [effectiveMinHz] and
 * [effectiveMaxHz] are the outer edges of the included FFT bins, so they show
 * the actual bandwidth represented by [binCount] rather than the raw drag
 * gesture.
 */
data class BandPowerPlan(
    val frame: SpectrumFrame,
    val window: WindowFunction,
    val selectedMinHz: Float,
    val selectedMaxHz: Float,
    val effectiveMinHz: Float,
    val effectiveMaxHz: Float,
    val binCount: Int,
    val sessionToken: Long,
    val frameTimestampMs: Long,
) {
    /** A plan stays valid only while the same session is active. */
    fun isCurrent(active: Boolean, activeSessionToken: Long?): Boolean =
        active && activeSessionToken == sessionToken
}

/** Result of validating a selection without integrating it. */
sealed class BandPowerPlanResult {
    data class Ready(val plan: BandPowerPlan) : BandPowerPlanResult()
    data class Unavailable(val reason: BandPowerUnavailable) : BandPowerPlanResult()
}

/** Read-only integrated power for one confirmed band plan. */
data class BandPowerReading(
    val selectedMinHz: Float,
    val selectedMaxHz: Float,
    val effectiveMinHz: Float,
    val effectiveMaxHz: Float,
    val binCount: Int,
    val rmsDbfs: Float,
)

/** Result of integrating one confirmed band plan. */
sealed class BandPowerResult {
    data class Available(val reading: BandPowerReading) : BandPowerResult()
    data class Unavailable(val reason: BandPowerUnavailable) : BandPowerResult()
}

/**
 * Pure band-power rules. No Android types are referenced so the validation,
 * interior-bin restriction and integration path stay unit-testable on the JVM.
 *
 * Only uniform FFT frames with at least three bins are supported, and the
 * included bins must be interior bins: the DC bin and the Nyquist bin are
 * rejected because they represent half-bands at the edges of the spectrum.
 */
object BandPowerQuery {
    /**
     * Whether the band-power action should be shown and enabled. It depends
     * only on the selected range and tuner mode, never on the current frame, so
     * tapping an enabled action can explain why a frame is unavailable.
     */
    fun actionState(
        rangeHz: ClosedFloatingPointRange<Float>?,
        tunerMode: Boolean,
    ): BandPowerActionState = when {
        tunerMode -> BandPowerActionState.HIDE
        rangeHz != null &&
            rangeHz.start.isFinite() &&
            rangeHz.endInclusive.isFinite() &&
            rangeHz.endInclusive > rangeHz.start -> BandPowerActionState.ENABLED
        else -> BandPowerActionState.DISABLED
    }

    /**
     * Validates [rangeHz] against [frame] and returns an explicit plan ready
     * for user confirmation. Integration is performed separately by [integrate].
     */
    fun plan(
        frame: SpectrumFrame?,
        window: WindowFunction,
        rangeHz: ClosedFloatingPointRange<Float>?,
        active: Boolean,
        activeSessionToken: Long?,
    ): BandPowerPlanResult {
        if (rangeHz == null) return BandPowerPlanResult.Unavailable(BandPowerUnavailable.NO_SELECTION)
        if (!active || frame == null) return BandPowerPlanResult.Unavailable(BandPowerUnavailable.NO_FRAME)
        val provenance = frame.provenance ?: return BandPowerPlanResult.Unavailable(BandPowerUnavailable.NO_FRAME)
        if (provenance.sessionToken != activeSessionToken) {
            return BandPowerPlanResult.Unavailable(BandPowerUnavailable.NO_FRAME)
        }

        val minHz = rangeHz.start
        val maxHz = rangeHz.endInclusive
        if (!minHz.isFinite() || !maxHz.isFinite()) {
            return BandPowerPlanResult.Unavailable(BandPowerUnavailable.UNSUPPORTED_EDGES)
        }
        if (!frame.isUniformFft || frame.analysisMode != AnalysisMode.FFT || frame.fftSize <= 1) {
            return BandPowerPlanResult.Unavailable(BandPowerUnavailable.BAND_FRAME)
        }
        val sampleRate = frame.sampleRate
        if (sampleRate <= 0) return BandPowerPlanResult.Unavailable(BandPowerUnavailable.BAND_FRAME)
        if (minHz == maxHz) return BandPowerPlanResult.Unavailable(BandPowerUnavailable.EMPTY_RANGE)
        if (minHz > maxHz) return BandPowerPlanResult.Unavailable(BandPowerUnavailable.UNSUPPORTED_EDGES)
        if (minHz < 0f || maxHz > sampleRate / 2f) {
            return BandPowerPlanResult.Unavailable(BandPowerUnavailable.UNSUPPORTED_EDGES)
        }

        // Mirrors the core's hard bin-centre membership: a bin is included when
        // its centre lies inside the selected range, including both edges.
        val binWidthHz = sampleRate.toDouble() / frame.fftSize
        val lastCandidateBin = minOf(frame.fftSize / 2, frame.binCount - 1)
        val firstCandidate = ceil(minHz.toDouble() / binWidthHz)
        val lastCandidate = floor(maxHz.toDouble() / binWidthHz)
        if (lastCandidate < 0.0 || firstCandidate > lastCandidateBin.toDouble()) {
            return BandPowerPlanResult.Unavailable(BandPowerUnavailable.EMPTY_RANGE)
        }
        val firstBin = maxOf(0.0, firstCandidate).toInt()
        val lastBin = minOf(lastCandidateBin.toDouble(), lastCandidate).toInt()
        if (firstBin > lastBin) {
            return BandPowerPlanResult.Unavailable(BandPowerUnavailable.EMPTY_RANGE)
        }

        // Only interior bins are supported: the DC bin (0) and the Nyquist bin
        // (fftSize / 2) are not allowed.
        if (firstBin < 1 || lastBin > frame.fftSize / 2 - 1) {
            return BandPowerPlanResult.Unavailable(BandPowerUnavailable.UNSUPPORTED_EDGES)
        }

        var firstFiniteBin = -1
        var lastFiniteBin = -1
        var finiteBinCount = 0
        for (bin in firstBin..lastBin) {
            val db = frame.binsDb[bin]
            if (!db.isFinite()) continue
            val rmsPower = 0.5 * 10.0.pow(db / 10.0)
            if (!rmsPower.isFinite()) continue
            if (firstFiniteBin < 0) firstFiniteBin = bin
            lastFiniteBin = bin
            finiteBinCount++
        }
        if (finiteBinCount == 0) return BandPowerPlanResult.Unavailable(BandPowerUnavailable.NO_LEVEL)

        // The producing window, not a possibly newer setting, defines ENBW.
        val producingWindow = provenance.identity.window ?: window
        return BandPowerPlanResult.Ready(
            BandPowerPlan(
                frame = frame,
                window = producingWindow,
                selectedMinHz = minHz,
                selectedMaxHz = maxHz,
                effectiveMinHz = (firstFiniteBin * binWidthHz - binWidthHz / 2.0).toFloat(),
                effectiveMaxHz = (lastFiniteBin * binWidthHz + binWidthHz / 2.0).toFloat(),
                binCount = finiteBinCount,
                sessionToken = provenance.sessionToken,
                frameTimestampMs = frame.timestampMs,
            ),
        )
    }

    /**
     * Integrates one confirmed plan with [BandPowerIntegrator.integrateBand].
     * A stale or stopped session is refused instead of returning a value the
     * screen no longer describes.
     */
    fun integrate(
        plan: BandPowerPlan,
        active: Boolean,
        activeSessionToken: Long?,
    ): BandPowerResult {
        if (!plan.isCurrent(active, activeSessionToken)) {
            return BandPowerResult.Unavailable(BandPowerUnavailable.NO_FRAME)
        }
        val level = BandPowerIntegrator.integrateBand(
            frame = plan.frame,
            window = plan.window,
            minHz = plan.selectedMinHz,
            maxHz = plan.selectedMaxHz,
        )
        val dbfs = level.dbfs ?: return BandPowerResult.Unavailable(BandPowerUnavailable.NO_LEVEL)
        if (!dbfs.isFinite()) return BandPowerResult.Unavailable(BandPowerUnavailable.NO_LEVEL)
        return BandPowerResult.Available(
            BandPowerReading(
                selectedMinHz = plan.selectedMinHz,
                selectedMaxHz = plan.selectedMaxHz,
                effectiveMinHz = plan.effectiveMinHz,
                effectiveMaxHz = plan.effectiveMaxHz,
                binCount = level.binCount,
                rmsDbfs = dbfs,
            ),
        )
    }
}

/** Localized explanation texts resolved from string resources so they are testable. */
data class BandPowerLabels(
    val confirmTemplate: String,
    val resultTemplate: String,
    val unavailableNoSelection: String,
    val unavailableNoFrame: String,
    val unavailableBandFrame: String,
    val unavailableEdges: String,
    val unavailableEmpty: String,
    val unavailableNoLevel: String,
)

/** Formatting and message assembly that mirrors what the screen already shows. */
object BandPowerFormat {
    /**
     * Frequencies use the footer's current-locale numbers and whole hertz so
     * bin edges only a few hertz apart stay distinguishable in the dialog.
     */
    fun frequencyText(frequencyHz: Float, locale: Locale): String = when {
        !frequencyHz.isFinite() || frequencyHz <= 0f -> "—"
        else -> String.format(locale, "%.0f Hz", frequencyHz)
    }

    /** RMS-equivalent dBFS uses the footer's current-locale decimal mark. */
    fun dbfsText(dbfs: Float, locale: Locale): String =
        if (dbfs.isFinite()) String.format(locale, "%.1f dBFS", dbfs) else "—"

    fun unavailableMessage(reason: BandPowerUnavailable, labels: BandPowerLabels): String = when (reason) {
        BandPowerUnavailable.NO_SELECTION -> labels.unavailableNoSelection
        BandPowerUnavailable.NO_FRAME -> labels.unavailableNoFrame
        BandPowerUnavailable.BAND_FRAME -> labels.unavailableBandFrame
        BandPowerUnavailable.UNSUPPORTED_EDGES -> labels.unavailableEdges
        BandPowerUnavailable.EMPTY_RANGE -> labels.unavailableEmpty
        BandPowerUnavailable.NO_LEVEL -> labels.unavailableNoLevel
    }

    /**
     * Confirmation text: the user approves the selected range, its effective
     * bin edges and the number of bins that will be integrated.
     */
    fun confirmMessage(
        plan: BandPowerPlan,
        labels: BandPowerLabels,
        locale: Locale,
    ): String = String.format(
        locale,
        labels.confirmTemplate,
        frequencyText(plan.selectedMinHz, locale),
        frequencyText(plan.selectedMaxHz, locale),
        frequencyText(plan.effectiveMinHz, locale),
        frequencyText(plan.effectiveMaxHz, locale),
        plan.binCount,
    )

    /** Read-only result text with effective edges, bins and RMS-equivalent dBFS. */
    fun resultMessage(
        reading: BandPowerReading,
        labels: BandPowerLabels,
        locale: Locale,
    ): String = String.format(
        locale,
        labels.resultTemplate,
        frequencyText(reading.selectedMinHz, locale),
        frequencyText(reading.selectedMaxHz, locale),
        frequencyText(reading.effectiveMinHz, locale),
        frequencyText(reading.effectiveMaxHz, locale),
        reading.binCount,
        dbfsText(reading.rmsDbfs, locale),
    )
}
