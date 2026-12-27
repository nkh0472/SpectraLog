package dev.spectralog.app

import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.FilterPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomFilterConfigTest {
    @Test
    fun systemPresetMetadataStaysThePresetName() {
        for (preset in FilterPreset.entries) {
            if (preset == FilterPreset.CUSTOM) continue
            val config = AnalysisConfig(
                filter = preset,
                customFilterType = BiquadFilter.Type.NOTCH,
                customFilterFrequencyHz = 2000f,
                customFilterQ = 8f,
            )
            assertEquals("hidden custom values must not change metadata", preset.name, config.filterMetadataValue())
        }
    }

    @Test
    fun customMetadataCarriesSanitizedTypeFrequencyAndQ() {
        val config = AnalysisConfig(
            sampleRate = 48000,
            filter = FilterPreset.CUSTOM,
            customFilterType = BiquadFilter.Type.HIGH_PASS,
            customFilterFrequencyHz = 60000f,
            customFilterQ = 99f,
        )
        assertEquals("CUSTOM:HIGH_PASS:21600.0:30.0", config.filterMetadataValue())
    }

    @Test
    fun customMetadataSanitizesToRequestedSampleRate() {
        val config = AnalysisConfig(
            sampleRate = 48000,
            filter = FilterPreset.CUSTOM,
            customFilterType = BiquadFilter.Type.NOTCH,
            customFilterFrequencyHz = 12000f,
            customFilterQ = 10f,
        )
        assertEquals("CUSTOM:NOTCH:7200.0:10.0", config.filterMetadataValue(16000))
        assertEquals("CUSTOM:NOTCH:12000.0:10.0", config.filterMetadataValue(48000))
    }

    @Test
    fun createFilterUsesTheActualRateForCustomSpec() {
        val config = AnalysisConfig(
            sampleRate = 48000,
            filter = FilterPreset.CUSTOM,
            customFilterType = BiquadFilter.Type.NOTCH,
            customFilterFrequencyHz = 12000f,
            customFilterQ = 10f,
        )
        assertEquals(1, config.createFilter(48000).count)
        assertTrue("notch should sit at 12 kHz for a 48 kHz worker", config.createFilter(48000).magnitudeResponseDb(12000f) < -200f)

        // A 16 kHz replay clamps the stored 12 kHz design to 7.2 kHz.
        val replayChain = config.createFilter(16000)
        assertEquals(1, replayChain.count)
        assertTrue("clamped notch should sit at 7.2 kHz", replayChain.magnitudeResponseDb(7200f) < -200f)
    }

    @Test
    fun systemPresetsIgnoreHiddenCustomValues() {
        val config = AnalysisConfig(
            filter = FilterPreset.SPEECH_BAND,
            customFilterType = BiquadFilter.Type.NOTCH,
            customFilterFrequencyHz = 1000f,
            customFilterQ = 20f,
        )
        val chain = config.createFilter(48000)
        val preset = FilterPreset.SPEECH_BAND.create(48000)
        assertEquals(preset.count, chain.count)
        assertEquals(preset.magnitudeResponseDb(1000f), chain.magnitudeResponseDb(1000f), 0f)
    }

    @Test
    fun hiddenCustomValuesDoNotRequireRestartWhilePresetIsSelected() {
        val before = AnalysisConfig(filter = FilterPreset.SPEECH_BAND)
        val after = before.copy(customFilterFrequencyHz = 2500f, customFilterQ = 4f)
        assertFalse(before.requiresRestart(after))
    }

    @Test
    fun customFilterEditsRequireRestartOnlyWhenCustomIsSelected() {
        val before = AnalysisConfig(
            filter = FilterPreset.CUSTOM,
            customFilterType = BiquadFilter.Type.LOW_PASS,
            customFilterFrequencyHz = 1000f,
            customFilterQ = 0.7071068f,
        )
        assertTrue(before.requiresRestart(before.copy(customFilterFrequencyHz = 2000f)))
        assertTrue(before.requiresRestart(before.copy(customFilterType = BiquadFilter.Type.NOTCH)))
        assertTrue(before.requiresRestart(before.copy(customFilterQ = 2f)))
        assertTrue(before.requiresRestart(before.copy(filter = FilterPreset.SPEECH_BAND)))
        assertTrue(before.requiresRestart(before.copy(sampleRate = 44100)))
        assertFalse(before.requiresRestart(before.copy()))
    }

    @Test
    fun customSpecSnapshotIsSanitizedForThisConfig() {
        val config = AnalysisConfig(
            sampleRate = 16000,
            filter = FilterPreset.CUSTOM,
            customFilterType = BiquadFilter.Type.BAND_PASS,
            customFilterFrequencyHz = 9000f,
            customFilterQ = 0.01f,
        )
        val spec = config.customFilterSpec()
        assertEquals(BiquadFilter.Type.BAND_PASS, spec.type)
        assertEquals(7200f, spec.frequencyHz, 0f)
        assertEquals(BiquadSpec.MIN_Q, spec.q, 0f)
        assertTrue(spec.isValid(16000))
    }
}
