package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.SpectrumComputeWindow
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.ThirdOctave
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Conservative gate for partial live-spectrum computation (#24).
 *
 * Only live monitoring with no recording, no spectrum averaging and no
 * full-spectrum consumer (baseline comparison) is allowed to restrict the
 * analyser to the displayed frequency span. Everything else keeps a full
 * frame. Even when a window is returned, the FFT transform itself is still
 * computed in full; only per-bin dB conversion outside the displayed span is
 * skipped. Band modes skip hidden band filters entirely.
 */
internal object LiveSpectrumComputePolicy {
    /**
     * A visible span must leave at least a quarter of the bins/bands hidden;
     * narrower windows would save too little while still risking a transient
     * floor reading when the user zooms out.
     */
    const val MAX_VISIBLE_FRACTION = 0.75f

    fun windowFor(
        config: AnalysisConfig,
        visibleMinHz: Float,
        visibleMaxHz: Float,
        recording: Boolean,
        fullSpectrumRequired: Boolean,
    ): SpectrumComputeWindow? {
        if (recording || fullSpectrumRequired) return null
        if (config.spectrumAveraging != SpectrumAveraging.NONE) return null
        if (!visibleMinHz.isFinite() || !visibleMaxHz.isFinite()) return null
        if (visibleMinHz <= 0f || visibleMaxHz <= visibleMinHz) return null
        if (config.sampleRate <= 0) return null
        val coverage = coverageFraction(config, visibleMinHz, visibleMaxHz) ?: return null
        if (coverage > MAX_VISIBLE_FRACTION) return null
        return SpectrumComputeWindow(visibleMinHz, visibleMaxHz)
    }

    /**
     * Fraction of all bins/bands that must be computed (including the
     * interpolation margin owned by the analysers) for [minHz]..[maxHz], or
     * null when the range selects nothing usable.
     */
    fun coverageFraction(config: AnalysisConfig, minHz: Float, maxHz: Float): Float? {
        if (config.sampleRate <= 0) return null
        val rate = config.sampleRate
        if (config.analysisMode == AnalysisMode.FFT) {
            val fftSize = config.fftSize
            if (fftSize <= 0) return null
            val binCount = fftSize / 2 + 1
            val low = (floor(minHz.toDouble() * fftSize / rate).toInt() - 1).coerceIn(0, binCount - 1)
            val high = (ceil(maxHz.toDouble() * fftSize / rate).toInt() + 1).coerceIn(0, binCount - 1)
            return (high - low + 1).toFloat() / binCount
        }
        val centers = when (config.analysisMode) {
            AnalysisMode.THIRD_OCTAVE -> ThirdOctave.centerFrequencies(rate)
            AnalysisMode.CQT -> ConstantQ.centerFrequencies(
                rate,
                binsPerOctave = config.cqtBinsPerOctave,
            )
            AnalysisMode.FFT -> return null
        }
        if (centers.isEmpty()) return null
        var first = 0
        while (first < centers.size && centers[first] < minHz) first++
        var last = centers.size - 1
        while (last >= 0 && centers[last] > maxHz) last--
        if (first > last || first >= centers.size || last < 0) return null
        val low = (first - 1).coerceIn(0, centers.size - 1)
        val high = max(last + 1, first).coerceIn(0, centers.size - 1)
        return (high - low + 1).toFloat() / centers.size
    }
}
