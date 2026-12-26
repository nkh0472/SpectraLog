package dev.spectralog.app

import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import kotlin.math.abs
import kotlin.math.ln

/** What the tuner compares the measured pitch against. */
enum class TunerInstrument(val prefValue: String) {
    CHROMATIC("chromatic"),
    VIOLIN("violin");

    companion object {
        fun fromPref(value: String?): TunerInstrument =
            entries.firstOrNull { it.prefValue == value } ?: CHROMATIC
    }
}

/** Open-string notes of standard violin tuning (A4 = 440 Hz). */
enum class ViolinString(val letter: String, val noteName: String, val frequencyHz: Float) {
    G("G", "G3", 196.00f),
    D("D", "D4", 293.66f),
    A("A", "A4", 440.00f),
    E("E", "E5", 659.26f),
}

/** Manual open-string selection, or automatic nearest-string detection. */
enum class ViolinStringChoice(val prefValue: String, val string: ViolinString?) {
    AUTO("auto", null),
    G("g", ViolinString.G),
    D("d", ViolinString.D),
    A("a", ViolinString.A),
    E("e", ViolinString.E);

    companion object {
        fun fromPref(value: String?): ViolinStringChoice =
            entries.firstOrNull { it.prefValue == value } ?: AUTO
    }
}

/** Deviation of a measured pitch from its violin open-string target. */
data class ViolinReading(
    val target: ViolinString,
    /** True deviation in cents; may lie far outside the ±50 cent gauge range. */
    val cents: Float,
    val lowConfidence: Boolean,
) {
    val inTune: Boolean get() = !lowConfidence && TunerNeedleMath.isInTune(cents)
    val offTarget: Boolean get() = abs(cents) > TunerNeedleMath.MAX_CENTS
    val direction: TunerNeedleMath.Direction get() = when {
        cents < 0f -> TunerNeedleMath.Direction.FLAT
        cents > 0f -> TunerNeedleMath.Direction.SHARP
        else -> TunerNeedleMath.Direction.NEUTRAL
    }
    val needle: TunerNeedleMath.Reading
        get() = TunerNeedleMath.Reading(
            cents = TunerNeedleMath.clampCents(cents),
            direction = direction,
            inTune = inTune,
            lowConfidence = lowConfidence,
        )
}

/** Pure violin target mapping: string frequencies, cent distance and target selection. */
object TunerTargets {
    /** Converts a frequency ratio to cents: 1200 * log2(frequency / target). */
    fun centsFromFrequency(frequencyHz: Float, targetHz: Float): Float =
        (1200.0 * ln(frequencyHz.toDouble() / targetHz.toDouble()) / ln(2.0)).toFloat()

    /** Nearest violin open string by absolute cent distance. */
    fun nearestString(frequencyHz: Float): ViolinString = ViolinString.entries.minBy {
        abs(centsFromFrequency(frequencyHz, it.frequencyHz))
    }

    /** Target string for a manual selection, or the nearest string in auto mode. */
    fun resolveTarget(frequencyHz: Float, choice: ViolinStringChoice): ViolinString =
        choice.string ?: nearestString(frequencyHz)

    /**
     * Resolves a pitch relative to the selected or nearest violin string. Returns
     * null when there is no active pitch so the UI can show its neutral state.
     */
    fun reading(
        pitch: PitchResult?,
        active: Boolean,
        choice: ViolinStringChoice,
    ): ViolinReading? {
        if (!active || pitch == null) return null
        if (pitch.status == PitchStatus.NOT_APPLICABLE) return null
        val frequencyHz = pitch.frequencyHz ?: return null
        if (!frequencyHz.isFinite() || frequencyHz <= 0f) return null
        val target = resolveTarget(frequencyHz, choice)
        val cents = centsFromFrequency(frequencyHz, target.frequencyHz)
        if (!cents.isFinite()) return null
        return ViolinReading(
            target = target,
            cents = cents,
            lowConfidence = pitch.status == PitchStatus.LOW_CONFIDENCE,
        )
    }
}
