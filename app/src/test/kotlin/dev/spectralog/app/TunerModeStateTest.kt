package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the tuner-only preference and the screen visibility rules.
 * The persisted flag is independent of `showTuner`, forces a worker restart
 * (so the lightweight path is used) and hides every normal-mode region.
 */
class TunerModeStateTest {
    @Test
    fun tunerModeDefaultsOff() {
        assertFalse(AnalysisConfig().tunerMode)
    }

    @Test
    fun tunerModeIsIndependentOfShowTuner() {
        val defaults = AnalysisConfig()
        assertFalse(defaults.copy(showTuner = true).tunerMode)
        assertEquals(defaults.showTuner, defaults.copy(tunerMode = true).showTuner)
        assertTrue(defaults.copy(tunerMode = true).copy(showTuner = false).tunerMode)
    }

    @Test
    fun enablingTunerModeDoesNotEnableNormalDisplayFeatures() {
        val base = AnalysisConfig(
            showTuner = false,
            showScope = false,
            showLoudness = false,
            showWeighting = false,
            showSplOffset = false,
        )
        val tuner = base.copy(tunerMode = true)
        assertFalse(tuner.showTuner)
        assertFalse(tuner.showScope)
        assertFalse(tuner.showLoudness)
        assertFalse(tuner.showWeighting)
        assertFalse(tuner.showSplOffset)
        // The underlying analysis settings are untouched.
        assertEquals(base.sampleRate, tuner.sampleRate)
        assertEquals(base.fftSize, tuner.fftSize)
    }

    @Test
    fun changingTunerModeRequiresAWorkerRestart() {
        val base = AnalysisConfig()
        assertTrue(base.requiresRestart(base.copy(tunerMode = true)))
        assertTrue(base.copy(tunerMode = true).requiresRestart(base))
        assertFalse(
            base.copy(tunerMode = true)
                .requiresRestart(base.copy(tunerMode = true, showTuner = true)),
        )
    }

    @Test
    fun showTunerReadoutAloneDoesNotRequireRestart() {
        val base = AnalysisConfig()
        assertFalse(base.requiresRestart(base.copy(showTuner = true)))
    }

    @Test
    fun tunerModeShowsOnlyTheTunerPanel() {
        val config = AnalysisConfig(showTuner = true, showScope = true, tunerMode = true)
        val visibility = TunerModeState.visibility(config, recording = false)
        assertTrue(visibility.tunerPanel)
        assertFalse(visibility.spectrum)
        assertFalse(visibility.waterfall)
        assertFalse(visibility.scope)
        assertFalse(visibility.tunerReadout)
        assertFalse(visibility.footer)
        assertFalse(visibility.normalControls)
    }

    @Test
    fun tunerModeHidesSpectrumEvenWhileRecordingFlagIsSet() {
        val config = AnalysisConfig(tunerMode = true)
        val visibility = TunerModeState.visibility(config, recording = true)
        assertTrue(visibility.tunerPanel)
        assertFalse(visibility.spectrum)
        assertFalse(visibility.waterfall)
        assertFalse(visibility.footer)
        assertFalse(visibility.normalControls)
    }

    @Test
    fun normalModeKeepsTheExistingUiAndShowTunerReadout() {
        val config = AnalysisConfig(showTuner = true, showScope = true)
        val visibility = TunerModeState.visibility(config, recording = false)
        assertFalse(visibility.tunerPanel)
        assertTrue(visibility.spectrum)
        assertTrue(visibility.waterfall)
        assertTrue(visibility.scope)
        assertTrue(visibility.tunerReadout)
        assertTrue(visibility.footer)
        assertTrue(visibility.normalControls)
    }

    @Test
    fun normalModeWithoutShowTunerHidesOnlyTheReadout() {
        val config = AnalysisConfig(showTuner = false, showScope = true)
        val visibility = TunerModeState.visibility(config, recording = false)
        assertFalse(visibility.tunerPanel)
        assertTrue(visibility.spectrum)
        assertTrue(visibility.waterfall)
        assertTrue(visibility.scope)
        assertFalse(visibility.tunerReadout)
        assertTrue(visibility.footer)
        assertTrue(visibility.normalControls)
    }

    @Test
    fun recordOnlyStillHidesSpectrumAndWaterfallOutsideTunerMode() {
        val config = AnalysisConfig(recordOnly = true, showScope = true, showTuner = true)
        val visibility = TunerModeState.visibility(config, recording = true)
        assertFalse(visibility.tunerPanel)
        assertFalse(visibility.spectrum)
        assertFalse(visibility.waterfall)
        assertFalse(visibility.scope)
        assertTrue(visibility.tunerReadout)
        assertTrue(visibility.footer)
        assertTrue(visibility.normalControls)
    }
}
