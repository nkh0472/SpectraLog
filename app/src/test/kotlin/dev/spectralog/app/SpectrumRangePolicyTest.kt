package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import org.junit.Assert.assertEquals
import org.junit.Test

class SpectrumRangePolicyTest {
    @Test
    fun fftRangeReachesNyquistForEverySampleRate() {
        assertEquals(4000f, SpectrumRangePolicy.maxHz(AnalysisMode.FFT, 8000), 0f)
        assertEquals(8000f, SpectrumRangePolicy.maxHz(AnalysisMode.FFT, 16000), 0f)
        assertEquals(22050f, SpectrumRangePolicy.maxHz(AnalysisMode.FFT, 44100), 0f)
        assertEquals(24000f, SpectrumRangePolicy.maxHz(AnalysisMode.FFT, 48000), 0f)
        assertEquals(48000f, SpectrumRangePolicy.maxHz(AnalysisMode.FFT, 96000), 0f)
        assertEquals(96000f, SpectrumRangePolicy.maxHz(AnalysisMode.FFT, 192000), 0f)
    }

    @Test
    fun bandModesKeepTheLegacyCapAt24000Hz() {
        for (mode in listOf(AnalysisMode.THIRD_OCTAVE, AnalysisMode.CQT)) {
            assertEquals(4000f, SpectrumRangePolicy.maxHz(mode, 8000), 0f)
            assertEquals(8000f, SpectrumRangePolicy.maxHz(mode, 16000), 0f)
            assertEquals(22050f, SpectrumRangePolicy.maxHz(mode, 44100), 0f)
            assertEquals(24000f, SpectrumRangePolicy.maxHz(mode, 48000), 0f)
            assertEquals(24000f, SpectrumRangePolicy.maxHz(mode, 96000), 0f)
            assertEquals(24000f, SpectrumRangePolicy.maxHz(mode, 192000), 0f)
        }
    }
}
