package dev.spectralog.app

/**
 * Which main-screen regions are visible for the current configuration.
 *
 * Extracted from [MainActivity] so the tuner-mode switch can be verified on the
 * JVM: tuner mode shows only the simplified tuner panel, hides the spectrum,
 * waterfall, scope, footer and the normal toolbar controls, while leaving the
 * existing `showTuner` readout behavior unchanged when tuner mode is off.
 */
data class TunerUiVisibility(
    /** Large note / frequency / cents / level panel. */
    val tunerPanel: Boolean,
    /** Spectrum plot, divider and zoom-selection button. */
    val spectrum: Boolean,
    /** Waterfall plot and its overlay. */
    val waterfall: Boolean,
    /** Oscilloscope panel and its control bar. */
    val scope: Boolean,
    /** Existing inline `showTuner` readout under the spectrum. */
    val tunerReadout: Boolean,
    /** Status/footer text. */
    val footer: Boolean,
    /** Toolbar buttons (settings, files, start/stop, tuner entry), blackout and warnings. */
    val normalControls: Boolean,
)

object TunerModeState {
    /**
     * Resolves visibility from the persisted configuration and whether a
     * recording is currently running. [recording] only affects the normal
     * `recordOnly` behavior; tuner mode ignores it entirely.
     */
    fun visibility(config: AnalysisConfig, recording: Boolean): TunerUiVisibility {
        val tunerMode = config.tunerMode
        val recordOnly = config.recordOnly && recording
        return TunerUiVisibility(
            tunerPanel = tunerMode,
            spectrum = !tunerMode && !recordOnly,
            waterfall = !tunerMode && !recordOnly,
            scope = !tunerMode && !recordOnly && config.showScope,
            tunerReadout = !tunerMode && config.showTuner,
            footer = !tunerMode,
            normalControls = !tunerMode,
        )
    }
}
