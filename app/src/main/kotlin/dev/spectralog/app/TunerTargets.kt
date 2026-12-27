package dev.spectralog.app

import dev.spectralog.core.dsp.PitchDetector
import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/** A target pitch the tuner can lock onto (open-string note or nearest chromatic note). */
data class TunerTarget(val noteName: String, val frequencyHz: Float) {
    init {
        require(noteName.isNotBlank()) { "noteName must not be blank" }
        require(frequencyHz.isFinite() && frequencyHz > 0f) {
            "frequencyHz must be finite and positive, was $frequencyHz"
        }
    }
}

/**
 * Common tuning presets. [CHROMATIC] has no fixed target list and compares the
 * measured pitch against the nearest equal-tempered note; the string presets
 * list their open-string targets and support automatic nearest-string
 * detection or a manual target selection (A4 = 440 Hz).
 */
enum class TunerPreset(val prefValue: String, val targets: List<TunerTarget>) {
    CHROMATIC("chromatic", emptyList()),
    GUITAR(
        "guitar",
        listOf(
            TunerTarget("E2", 82.41f),
            TunerTarget("A2", 110.00f),
            TunerTarget("D3", 146.83f),
            TunerTarget("G3", 196.00f),
            TunerTarget("B3", 246.94f),
            TunerTarget("E4", 329.63f),
        ),
    ),
    BASS(
        "bass",
        listOf(
            TunerTarget("E1", 41.20f),
            TunerTarget("A1", 55.00f),
            TunerTarget("D2", 73.42f),
            TunerTarget("G2", 98.00f),
        ),
    ),
    UKULELE(
        "ukulele",
        listOf(
            TunerTarget("G4", 392.00f),
            TunerTarget("C4", 261.63f),
            TunerTarget("E4", 329.63f),
            TunerTarget("A4", 440.00f),
        ),
    ),
    VIOLIN(
        "violin",
        listOf(
            TunerTarget("G3", 196.00f),
            TunerTarget("D4", 293.66f),
            TunerTarget("A4", 440.00f),
            TunerTarget("E5", 659.26f),
        ),
    ),
    VIOLA(
        "viola",
        listOf(
            TunerTarget("C3", 130.81f),
            TunerTarget("G3", 196.00f),
            TunerTarget("D4", 293.66f),
            TunerTarget("A4", 440.00f),
        ),
    ),
    CELLO(
        "cello",
        listOf(
            TunerTarget("C2", 65.41f),
            TunerTarget("G2", 98.00f),
            TunerTarget("D3", 146.83f),
            TunerTarget("A3", 220.00f),
        ),
    );

    /** The preset's target with [noteName], or null when the preset has none. */
    fun target(noteName: String?): TunerTarget? =
        targets.firstOrNull { it.noteName == noteName }

    val isChromatic: Boolean get() = targets.isEmpty()

    companion object {
        fun fromPref(value: String?): TunerPreset =
            entries.firstOrNull { it.prefValue == value } ?: CHROMATIC
    }
}

/** Deviation of a measured pitch from a tuner [target]. */
data class TunerReading(
    val target: TunerTarget,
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

/** Pure tuner target mapping: frequencies, cent distance, target and reference-tone selection. */
object TunerTargets {
    /** Converts a frequency ratio to cents: 1200 * log2(frequency / target). */
    fun centsFromFrequency(frequencyHz: Float, targetHz: Float): Float =
        (1200.0 * ln(frequencyHz.toDouble() / targetHz.toDouble()) / ln(2.0)).toFloat()

    /** Nearest target in [targets] by absolute cent distance, or null when empty. */
    fun nearestTarget(frequencyHz: Float, targets: List<TunerTarget>): TunerTarget? =
        targets.minByOrNull { abs(centsFromFrequency(frequencyHz, it.frequencyHz)) }

    /** Nearest open-string target of a string preset, or null for chromatic/empty. */
    fun nearestTarget(frequencyHz: Float, preset: TunerPreset): TunerTarget? =
        nearestTarget(frequencyHz, preset.targets)

    /** The equal-tempered note nearest [frequencyHz], or null for an unusable frequency. */
    fun chromaticTarget(frequencyHz: Float): TunerTarget? {
        if (!frequencyHz.isFinite() || frequencyHz <= 0f) return null
        val midi = PitchDetector.midiNoteNumber(frequencyHz)
        val hz = (440.0 * 2.0.pow((midi - 69) / 12.0)).toFloat()
        return TunerTarget(PitchDetector.noteName(midi), hz)
    }

    /**
     * Target for a manual selection, or the nearest target in automatic mode.
     * A manual selection wins even when it does not belong to [preset]; the UI
     * only offers the preset's own targets. Chromatic mode resolves the nearest
     * equal-tempered note. Returns null when no target can be resolved.
     */
    fun resolveTarget(
        frequencyHz: Float,
        preset: TunerPreset,
        selected: TunerTarget?,
    ): TunerTarget? = when {
        selected != null -> selected
        preset.isChromatic -> chromaticTarget(frequencyHz)
        else -> nearestTarget(frequencyHz, preset)
    }

    /**
     * Resolves a pitch relative to the selected or nearest target. Returns null
     * when there is no active pitch so the UI can show its neutral state.
     */
    fun reading(
        pitch: PitchResult?,
        active: Boolean,
        preset: TunerPreset,
        selected: TunerTarget?,
    ): TunerReading? {
        if (!active || pitch == null) return null
        if (pitch.status == PitchStatus.NOT_APPLICABLE) return null
        val frequencyHz = pitch.frequencyHz ?: return null
        if (!frequencyHz.isFinite() || frequencyHz <= 0f) return null
        val target = resolveTarget(frequencyHz, preset, selected) ?: return null
        val cents = centsFromFrequency(frequencyHz, target.frequencyHz)
        if (!cents.isFinite()) return null
        return TunerReading(
            target = target,
            cents = cents,
            lowConfidence = pitch.status == PitchStatus.LOW_CONFIDENCE,
        )
    }

    /**
     * Target note whose reference tone should play: the manual selection when
     * present, otherwise the target currently resolved from the active pitch
     * (nearest string, or nearest equal-tempered note for chromatic). The
     * chromatic reference frequency is the equal-tempered note frequency, not
     * the measured out-of-tune pitch.
     */
    fun referenceTarget(
        preset: TunerPreset,
        selected: TunerTarget?,
        pitch: PitchResult?,
    ): TunerTarget? {
        if (selected != null) return selected
        val frequencyHz = pitch
            ?.takeIf { it.status != PitchStatus.NOT_APPLICABLE }
            ?.frequencyHz
            ?: return null
        if (!frequencyHz.isFinite() || frequencyHz <= 0f) return null
        return if (preset.isChromatic) {
            chromaticTarget(frequencyHz)
        } else {
            nearestTarget(frequencyHz, preset)
        }
    }
}
