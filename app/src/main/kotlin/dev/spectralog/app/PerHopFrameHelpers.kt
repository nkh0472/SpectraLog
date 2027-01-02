package dev.spectralog.app

import dev.spectralog.core.dsp.FrameProvenance
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WeightingStats

/**
 * Returns this frame with [provenance] attached, built directly instead of
 * through the generated data-class `copy`.
 *
 * `SpectrumFrame.copy(provenance = …)` in the worker hot paths (live capture
 * and replay) showed up as a per-hop copy in allocation traces. `copy` never
 * duplicated the `binsDb`/`binFrequenciesHz` arrays, but constructing the
 * stamped frame explicitly makes the ownership of those arrays obvious: the
 * returned frame shares them with [this] and neither frame mutates them.
 * The original frame is left untouched. When the producer-supplied
 * [provenance] is already the same instance, this frame is returned as-is and
 * nothing is allocated.
 *
 * Note: core's analyzers still construct the raw frame without provenance
 * (core is outside this task's scope), so one stamped frame object per hop
 * remains at the analysis-session boundary. Removing that last object needs
 * the analyzer API to accept provenance, which is a core change.
 */
internal fun SpectrumFrame.withProvenance(provenance: FrameProvenance): SpectrumFrame =
    if (this.provenance === provenance) {
        this
    } else {
        SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = binsDb,
            timestampMs = timestampMs,
            binFrequenciesHz = binFrequenciesHz,
            analysisMode = analysisMode,
            provenance = provenance,
            computedRange = computedRange,
        )
    }

/**
 * Returns this snapshot with [weighting] attached, or the same instance when
 * there is nothing to attach.
 *
 * `LoudnessMeter.snapshot()` always returns a fresh snapshot with
 * `weighting = null`; the old per-hop code unconditionally did
 * `snapshot.copy(weighting = weighting?.snapshot())`, allocating a second
 * `LoudnessSnapshot` on every hop even when weighting was disabled (the
 * default). With this helper the disabled case reuses the meter snapshot.
 */
internal fun LoudnessSnapshot.withWeighting(weighting: WeightingStats?): LoudnessSnapshot =
    if (weighting === this.weighting) this else copy(weighting = weighting)
