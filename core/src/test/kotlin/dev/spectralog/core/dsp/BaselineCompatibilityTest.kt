package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for baseline provenance and compatibility in the core module. */
class BaselineCompatibilityTest {
    private fun identity(
        mode: AnalysisMode = AnalysisMode.FFT,
        rate: Int = 48000,
        fftSize: Int? = 4096,
        window: WindowFunction? = WindowFunction.VON_HANN,
        subtractDc: Boolean? = true,
        filter: FilterPreset = FilterPreset.NONE,
        hop: Int = 1200,
        averaging: SpectrumAveraging = SpectrumAveraging.NONE,
        frames: Int = 8,
        tauMs: Int = 500,
        micSha: String? = null,
    ) = ProcessingIdentity(
        analysisMode = mode,
        sampleRate = rate,
        fftSize = fftSize,
        window = window,
        subtractDc = subtractDc,
        filter = filter,
        hopSamples = hop,
        averagingMode = averaging,
        averagingFrames = frames,
        averagingTauMs = tauMs,
        micCorrectionSha256 = micSha,
    )

    private fun fftFrame(
        token: Long,
        rate: Int = 48000,
        bins: FloatArray = floatArrayOf(-60f, -70f, -80f),
        id: ProcessingIdentity = identity(),
    ): SpectrumFrame = SpectrumFrame(
        sampleRate = rate,
        fftSize = id.fftSize ?: 4096,
        binsDb = bins,
        timestampMs = 42L,
        provenance = FrameProvenance(
            sessionToken = token,
            identity = id,
            grid = FrequencyGrid.UniformFft(rate, id.fftSize ?: 4096, bins.size),
        ),
    )

    @Test
    fun subtractingIdenticalFrameYieldsZeros() {
        val frame = fftFrame(1L)
        val baseline = BaselineSnapshot.from(frame)
        assertNotNull(baseline)
        val diff = BaselineCompatibility.difference(baseline!!, frame, 1L)
        assertNotNull(diff)
        assertTrue(diff!!.binsDb.all { it == 0f })
        assertNotNull(diff.provenance)
    }

    @Test
    fun staleFrameIsRejectedAgainstActiveSession() {
        val frame = fftFrame(1L)
        val baseline = BaselineSnapshot.from(frame)!!
        assertEquals(
            listOf(BaselineMismatch.STALE_FRAME),
            BaselineCompatibility.check(baseline, frame, 2L).mismatches,
        )
        assertNull(BaselineCompatibility.difference(baseline, frame, 2L))
        // Same token is accepted.
        assertTrue(BaselineCompatibility.check(baseline, frame, 1L).compatible)
    }

    @Test
    fun bandIdentityIgnoresInactiveFftParameters() {
        val baselineId = identity(
            mode = AnalysisMode.THIRD_OCTAVE,
            fftSize = null,
            window = null,
            subtractDc = null,
            hop = 1200,
        )
        val centers = floatArrayOf(100f, 200f, 400f)
        val baselineFrame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-50f, -60f, -70f),
            timestampMs = 1L,
            binFrequenciesHz = centers,
            analysisMode = AnalysisMode.THIRD_OCTAVE,
            provenance = FrameProvenance(
                sessionToken = 1L,
                identity = baselineId,
                grid = FrequencyGrid.BandCentres(centers),
            ),
        )
        val baseline = BaselineSnapshot.from(baselineFrame)!!

        val fftParamsChanged = baselineId.copy(fftSize = 1024, window = WindowFunction.HAMMING, subtractDc = false)
        val compatible = baselineFrame.copy(
            timestampMs = 2L,
            provenance = FrameProvenance(
                sessionToken = 2L,
                identity = fftParamsChanged,
                grid = FrequencyGrid.BandCentres(centers.copyOf()),
            ),
        )
        val check = BaselineCompatibility.check(baseline, compatible, 2L)
        assertTrue(check.compatible)

        val differentCentres = floatArrayOf(100f, 200f, 450f)
        val gridChanged = compatible.copy(
            binFrequenciesHz = differentCentres,
            provenance = compatible.provenance!!.copy(grid = FrequencyGrid.BandCentres(differentCentres)),
        )
        val changedCheck = BaselineCompatibility.check(baseline, gridChanged, 2L)
        assertFalse(changedCheck.compatible)
        assertTrue(BaselineMismatch.GRID in changedCheck.mismatches)
    }

    @Test
    fun averagerPreservesProvenance() {
        val frame = fftFrame(7L)
        val averager = SpectrumAverager(
            mode = SpectrumAveraging.POWER_AVERAGE,
            frames = 2,
            timeConstantMs = 500f,
        )
        val averaged = averager.process(frame)
        assertSame(frame.provenance, averaged.provenance)
    }

    @Test
    fun micCorrectionPreservesProvenance() {
        val frame = fftFrame(7L)
        val curve = MicCorrectionCurve.parseCsv("20,1\n20000,-1")
        val corrected = curve.apply(frame)
        assertSame(frame.provenance, corrected.provenance)
    }

    @Test
    fun frameWithoutProvenanceCannotBecomeBaseline() {
        val bare = SpectrumFrame(48000, 4096, floatArrayOf(-60f, -70f, -80f), 1L)
        assertNull(BaselineSnapshot.from(bare))
    }
}
