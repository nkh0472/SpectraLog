package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumComputeWindow

/** Displayed frequency span published by the UI for partial live spectra (#24). */
internal data class LiveDisplayRange(val minHz: Float, val maxHz: Float)

/**
 * Per-worker cache for the partial live-spectrum compute window.
 *
 * The capture worker used to call [LiveSpectrumComputePolicy.windowFor] on
 * every hop, recomputing the visible-bin coverage — and, for CQT/third-octave
 * modes, the whole centre-frequency table — even though the displayed range
 * changes only when the user zooms or opens another view. The cache keeps the
 * last result keyed by the worker's immutable [AnalysisConfig], the displayed
 * range and the recording/full-spectrum flags, so steady-state hops allocate
 * nothing for the compute window.
 *
 * The instance is owned by one worker loop and is not thread-safe; the flags
 * and range are read from the worker's own snapshot of volatile UI state.
 */
internal class LiveComputeWindowCache {
    private var cachedConfig: AnalysisConfig? = null
    private var cachedRange: LiveDisplayRange? = null
    private var cachedWindow: SpectrumComputeWindow? = null
    private var hasValue = false

    fun windowFor(
        config: AnalysisConfig,
        range: LiveDisplayRange?,
        recording: Boolean,
        fullSpectrumRequired: Boolean,
    ): SpectrumComputeWindow? {
        if (recording || fullSpectrumRequired || range == null) return null
        if (hasValue && cachedConfig === config && cachedRange == range) return cachedWindow
        val computed = LiveSpectrumComputePolicy.windowFor(
            config = config,
            visibleMinHz = range.minHz,
            visibleMaxHz = range.maxHz,
            recording = false,
            fullSpectrumRequired = false,
        )
        cachedConfig = config
        cachedRange = range
        cachedWindow = computed
        hasValue = true
        return computed
    }
}
