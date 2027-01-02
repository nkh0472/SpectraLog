package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.ThirdOctave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.floor

class LiveSpectrumComputePolicyTest {
    private val defaultConfig = AnalysisConfig()

    @Test
    fun narrowLiveDisplaySpanGetsAWindow() {
        val window = LiveSpectrumComputePolicy.windowFor(
            defaultConfig,
            visibleMinHz = 200f,
            visibleMaxHz = 400f,
            recording = false,
            fullSpectrumRequired = false,
        )
        assertNotNull(window)
        assertEquals(200f, window!!.minHz, 0f)
        assertEquals(400f, window.maxHz, 0f)
    }

    @Test
    fun recordingAlwaysUsesFullSpectrum() {
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                defaultConfig, 200f, 400f, recording = true, fullSpectrumRequired = false,
            ),
        )
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                defaultConfig, 200f, 400f, recording = true, fullSpectrumRequired = true,
            ),
        )
    }

    @Test
    fun fullSpectrumRequirementDisablesPartialComputation() {
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                defaultConfig, 200f, 400f, recording = false, fullSpectrumRequired = true,
            ),
        )
    }

    @Test
    fun spectrumAveragingDisablesPartialComputation() {
        for (mode in SpectrumAveraging.entries) {
            val config = defaultConfig.copy(spectrumAveraging = mode)
            val window = LiveSpectrumComputePolicy.windowFor(
                config, 200f, 400f, recording = false, fullSpectrumRequired = false,
            )
            if (mode == SpectrumAveraging.NONE) assertNotNull(window) else assertNull("$mode", window)
        }
    }

    @Test
    fun invalidRangesAndConfigsAreRejected() {
        val cases = listOf(
            200f to 200f,
            400f to 200f,
            0f to 400f,
            -50f to 400f,
            Float.NaN to 400f,
            20f to Float.POSITIVE_INFINITY,
            20f to 24000f,
            20f to 20000f,
        )
        for ((min, max) in cases) {
            assertNull(
                "range $min..$max",
                LiveSpectrumComputePolicy.windowFor(
                    defaultConfig, min, max, recording = false, fullSpectrumRequired = false,
                ),
            )
        }
        for (bad in listOf(defaultConfig.copy(sampleRate = 0), defaultConfig.copy(fftSize = 0))) {
            assertNull(
                LiveSpectrumComputePolicy.windowFor(
                    bad, 200f, 400f, recording = false, fullSpectrumRequired = false,
                ),
            )
        }
    }

    @Test
    fun fftCoverageCountsInterpolationMarginBins() {
        val config = defaultConfig
        val fft = config.fftSize
        val rate = config.sampleRate
        val binCount = fft / 2 + 1
        val low = floor(200.0 * fft / rate).toInt() - 1
        val high = ceil(400.0 * fft / rate).toInt() + 1
        val expected = (high - low + 1).toFloat() / binCount
        assertEquals(expected, LiveSpectrumComputePolicy.coverageFraction(config, 200f, 400f)!!, 1e-6f)
        assertEquals(21f / 2049f, expected, 1e-6f)
    }

    @Test
    fun fftVisibleFractionBoundaryIsSeventyFivePercent() {
        // With a 4096-point FFT at 48 kHz the range starts at DC (bin 0) and
        // covers bins 0..1536 or 0..1529 depending on the upper edge.
        val below = LiveSpectrumComputePolicy.coverageFraction(defaultConfig, 20f, 17900f)!!
        val above = LiveSpectrumComputePolicy.coverageFraction(defaultConfig, 20f, 17988f)!!
        assertEquals(1530f / 2049f, below, 1e-6f)
        assertEquals(1537f / 2049f, above, 1e-6f)
        assertNotNull(
            LiveSpectrumComputePolicy.windowFor(
                defaultConfig, 20f, 17900f, recording = false, fullSpectrumRequired = false,
            ),
        )
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                defaultConfig, 20f, 17988f, recording = false, fullSpectrumRequired = false,
            ),
        )
    }

    @Test
    fun thirdOctaveCoverageCountsNeighbourBandsForInterpolation() {
        val config = defaultConfig.copy(analysisMode = AnalysisMode.THIRD_OCTAVE)
        val centers = ThirdOctave.centerFrequencies(config.sampleRate)
        val first = centers.indexOfFirst { it == 500f }
        val last = centers.indexOfLast { it == 2000f }
        assertEquals(9, last - first + 3)
        val expected = 9f / centers.size
        assertEquals(expected, LiveSpectrumComputePolicy.coverageFraction(config, 500f, 2000f)!!, 1e-6f)
        val window = LiveSpectrumComputePolicy.windowFor(
            config, 500f, 2000f, recording = false, fullSpectrumRequired = false,
        )
        assertNotNull(window)
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                config, 20f, 20000f, recording = false, fullSpectrumRequired = false,
            ),
        )
    }

    @Test
    fun cqtNarrowSpanGetsAWindowWhileFullSpanDoesNot() {
        val config = defaultConfig.copy(analysisMode = AnalysisMode.CQT)
        val centers = ConstantQ.centerFrequencies(config.sampleRate)
        val first = centers.indexOfFirst { it >= 100f }
        val last = centers.indexOfLast { it <= 2000f }
        val expected = (last - first + 3).toFloat() / centers.size
        assertEquals(expected, LiveSpectrumComputePolicy.coverageFraction(config, 100f, 2000f)!!, 1e-6f)
        val window = LiveSpectrumComputePolicy.windowFor(
            config, 100f, 2000f, recording = false, fullSpectrumRequired = false,
        )
        assertNotNull(window)
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                config, 20f, 20000f, recording = false, fullSpectrumRequired = false,
            ),
        )
    }

    @Test
    fun cqtCoverageFollowsConfiguredBinsPerOctave() {
        val coarse = defaultConfig.copy(analysisMode = AnalysisMode.CQT, cqtBinsPerOctave = 12)
        val fine = coarse.copy(cqtBinsPerOctave = 48)
        val coarseCentres = ConstantQ.centerFrequencies(coarse.sampleRate, binsPerOctave = 12)
        val fineCentres = ConstantQ.centerFrequencies(fine.sampleRate, binsPerOctave = 48)
        assertEquals(120, coarseCentres.size)
        assertEquals(479, fineCentres.size)
        val coarseFirst = coarseCentres.indexOfFirst { it >= 100f }
        val coarseLast = coarseCentres.indexOfLast { it <= 2000f }
        val expectedCoarse = (coarseLast - coarseFirst + 3).toFloat() / coarseCentres.size
        assertEquals(
            expectedCoarse,
            LiveSpectrumComputePolicy.coverageFraction(coarse, 100f, 2000f)!!,
            1e-6f,
        )
        val fineFirst = fineCentres.indexOfFirst { it >= 100f }
        val fineLast = fineCentres.indexOfLast { it <= 2000f }
        val expectedFine = (fineLast - fineFirst + 3).toFloat() / fineCentres.size
        assertEquals(
            expectedFine,
            LiveSpectrumComputePolicy.coverageFraction(fine, 100f, 2000f)!!,
            1e-6f,
        )
        // The +3-bin window margin is a slightly smaller fraction of the finer grid.
        assertTrue(expectedFine < expectedCoarse)
    }

    @Test
    fun ninetySixKilohertzFftFullRangeStaysFullButUpperHalfGetsAWindow() {
        val config = defaultConfig.copy(sampleRate = 96000)
        // 20 Hz..48 kHz covers every FFT bin at 96 kHz, so no partial window.
        assertEquals(1f, LiveSpectrumComputePolicy.coverageFraction(config, 20f, 48000f)!!, 1e-6f)
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                config, 20f, 48000f, recording = false, fullSpectrumRequired = false,
            ),
        )
        // Showing only the upper half (24..48 kHz) hides ~half the bins.
        assertEquals(
            1026f / 2049f,
            LiveSpectrumComputePolicy.coverageFraction(config, 24000f, 48000f)!!,
            1e-6f,
        )
        val window = LiveSpectrumComputePolicy.windowFor(
            config, 24000f, 48000f, recording = false, fullSpectrumRequired = false,
        )
        assertNotNull(window)
        assertEquals(24000f, window!!.minHz, 0f)
        assertEquals(48000f, window.maxHz, 0f)
    }

    @Test
    fun bandModesAtNinetySixKilohertzIgnoreTheExtendedFftNyquistRange() {
        // CQT keeps its 20 kHz centre cap, so the visible 20..48 kHz range
        // still covers every band and gets no partial window.
        val cqt = defaultConfig.copy(analysisMode = AnalysisMode.CQT, sampleRate = 96000)
        val cqtCenters = ConstantQ.centerFrequencies(96000)
        assertEquals(240, cqtCenters.size)
        assertTrue(cqtCenters.last() <= 20000f)
        assertEquals(1f, LiveSpectrumComputePolicy.coverageFraction(cqt, 20f, 48000f)!!, 1e-6f)
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                cqt, 20f, 48000f, recording = false, fullSpectrumRequired = false,
            ),
        )
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                cqt, 24000f, 48000f, recording = false, fullSpectrumRequired = false,
            ),
        )
        assertNull(LiveSpectrumComputePolicy.coverageFraction(cqt, 24000f, 48000f))
        assertNotNull(
            LiveSpectrumComputePolicy.windowFor(
                cqt, 500f, 2000f, recording = false, fullSpectrumRequired = false,
            ),
        )

        val third = defaultConfig.copy(analysisMode = AnalysisMode.THIRD_OCTAVE, sampleRate = 96000)
        val thirdCenters = ThirdOctave.centerFrequencies(96000)
        assertEquals(31, thirdCenters.size)
        assertEquals(20000f, thirdCenters.last(), 0f)
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                third, 20f, 48000f, recording = false, fullSpectrumRequired = false,
            ),
        )
        assertNull(
            LiveSpectrumComputePolicy.windowFor(
                third, 24000f, 48000f, recording = false, fullSpectrumRequired = false,
            ),
        )
        assertNotNull(
            LiveSpectrumComputePolicy.windowFor(
                third, 500f, 2000f, recording = false, fullSpectrumRequired = false,
            ),
        )
    }

    @Test
    fun emptyBandSelectionIsRejected() {
        val config = defaultConfig.copy(analysisMode = AnalysisMode.THIRD_OCTAVE)
        val centers = ThirdOctave.centerFrequencies(config.sampleRate)
        assertNotNull(LiveSpectrumComputePolicy.coverageFraction(config, 500f, 2000f))
        assertEquals(centers.size, ThirdOctave.centerFrequencies(config.sampleRate).size)
        // Range far above the highest band centre (limited to 0.45 * sampleRate).
        assertNull(LiveSpectrumComputePolicy.coverageFraction(config, 25000f, 30000f))
        // Invalid sample rate for band modes.
        assertNull(
            LiveSpectrumComputePolicy.coverageFraction(
                config.copy(sampleRate = 0), 500f, 2000f,
            ),
        )
    }
}
