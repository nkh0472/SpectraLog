package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.SpectrumAveraging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LiveComputeWindowCacheTest {
    private val fftConfig = AnalysisConfig(
        sampleRate = 48000,
        fftSize = 4096,
        analysisMode = AnalysisMode.FFT,
    )
    private val cqtConfig = AnalysisConfig(
        sampleRate = 48000,
        fftSize = 4096,
        analysisMode = AnalysisMode.CQT,
    )

    @Test
    fun steadyStateReturnsTheSameWindowInstance() {
        val cache = LiveComputeWindowCache()
        val range = LiveDisplayRange(100f, 1000f)
        val first = cache.windowFor(fftConfig, range, recording = false, fullSpectrumRequired = false)
        val second = cache.windowFor(fftConfig, range, recording = false, fullSpectrumRequired = false)
        assertEquals(100f, first!!.minHz, 0f)
        assertEquals(1000f, first.maxHz, 0f)
        assertSame(first, second)
    }

    @Test
    fun equalRangeFromUiRepublishStillHitsTheCache() {
        val cache = LiveComputeWindowCache()
        val first = cache.windowFor(
            cqtConfig,
            LiveDisplayRange(20f, 1000f),
            recording = false,
            fullSpectrumRequired = false,
        )
        val second = cache.windowFor(
            cqtConfig,
            LiveDisplayRange(20f, 1000f),
            recording = false,
            fullSpectrumRequired = false,
        )
        assertSame(first, second)
    }

    @Test
    fun changedRangeOrConfigRebuildsTheWindow() {
        val cache = LiveComputeWindowCache()
        val first = cache.windowFor(
            cqtConfig,
            LiveDisplayRange(20f, 1000f),
            recording = false,
            fullSpectrumRequired = false,
        )
        val zoomed = cache.windowFor(
            cqtConfig,
            LiveDisplayRange(20f, 2000f),
            recording = false,
            fullSpectrumRequired = false,
        )
        assertNotSame(first, zoomed)
        assertEquals(2000f, zoomed!!.maxHz, 0f)

        val newFftSize = cache.windowFor(
            cqtConfig.copy(fftSize = 8192),
            LiveDisplayRange(20f, 2000f),
            recording = false,
            fullSpectrumRequired = false,
        )
        assertNotSame(zoomed, newFftSize)
    }

    @Test
    fun recordingAndFullSpectrumFlagsDisableTheWindow() {
        val cache = LiveComputeWindowCache()
        val range = LiveDisplayRange(100f, 1000f)
        assertNull(cache.windowFor(fftConfig, range, recording = true, fullSpectrumRequired = false))
        assertNull(cache.windowFor(fftConfig, range, recording = false, fullSpectrumRequired = true))
        assertNull(cache.windowFor(fftConfig, null, recording = false, fullSpectrumRequired = false))

        // The cached window stays valid once recording/flag pressure is gone.
        val first = cache.windowFor(fftConfig, range, recording = false, fullSpectrumRequired = false)
        val second = cache.windowFor(fftConfig, range, recording = false, fullSpectrumRequired = false)
        assertSame(first, second)
    }

    @Test
    fun coverageAboveThePolicyLimitStaysNull() {
        val cache = LiveComputeWindowCache()
        val wide = LiveDisplayRange(20f, 20000f)
        assertNull(cache.windowFor(fftConfig, wide, recording = false, fullSpectrumRequired = false))
        // Averaging is not cached as a window either.
        val averaged = fftConfig.copy(spectrumAveraging = SpectrumAveraging.POWER_AVERAGE)
        assertNull(
            cache.windowFor(averaged, LiveDisplayRange(100f, 1000f), false, false),
        )
    }

    @Test
    fun policyWindowMatchesCachedWindowForAllModes() {
        val cache = LiveComputeWindowCache()
        val range = LiveDisplayRange(20f, 1500f)
        for (config in listOf(
            fftConfig,
            cqtConfig,
            cqtConfig.copy(cqtBinsPerOctave = ConstantQ.BINS_PER_OCTAVE / 2),
        )) {
            val expected = LiveSpectrumComputePolicy.windowFor(
                config = config,
                visibleMinHz = range.minHz,
                visibleMaxHz = range.maxHz,
                recording = false,
                fullSpectrumRequired = false,
            )
            val cached = cache.windowFor(config, range, recording = false, fullSpectrumRequired = false)
            assertEquals(expected, cached)
        }
    }
}
