package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode

/**
 * Upper frequency bound for the live spectrum display and analysis.
 *
 * FFT frames carry bins up to Nyquist, so their display/analysis range also
 * reaches Nyquist (`fs / 2`). The band-based analyses (1/3-octave and
 * Constant-Q) keep their historical cap of `min(24 kHz, fs / 2)`: their band
 * data in practice stops at 20 kHz, and 20 kHz is also the default upper bound
 * of [dev.spectralog.core.dsp.BandPowerIntegrator].
 */
internal object SpectrumRangePolicy {
    /** Legacy cap retained for [AnalysisMode.THIRD_OCTAVE] and [AnalysisMode.CQT]. */
    const val BAND_MODE_MAX_HZ = 24000f

    /** Highest frequency shown or analysed for [mode] at [sampleRate]. */
    fun maxHz(mode: AnalysisMode, sampleRate: Int): Float = when (mode) {
        AnalysisMode.FFT -> sampleRate / 2f
        AnalysisMode.THIRD_OCTAVE, AnalysisMode.CQT -> minOf(BAND_MODE_MAX_HZ, sampleRate / 2f)
    }
}
