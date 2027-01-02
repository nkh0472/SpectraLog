package dev.spectralog.app

import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FrameProvenance
import dev.spectralog.core.dsp.FrequencyGrid
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WeightingStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PerHopFrameHelpersTest {
    private val config = AnalysisConfig(sampleRate = 48000, fftSize = 64)

    private fun provenance(micSha: String? = null): FrameProvenance =
        AnalysisContext.provenance(
            cfg = config,
            actualSampleRate = 48000,
            sessionToken = 7L,
            micCorrectionSha256 = micSha,
        )

    private fun fftFrame(): SpectrumFrame {
        val bins = FloatArray(33) { -10f - it }
        return SpectrumFrame(
            sampleRate = 48000,
            fftSize = 64,
            binsDb = bins,
            timestampMs = 1234L,
            computedRange = 1..3,
        )
    }

    private fun bandFrame(): SpectrumFrame {
        val bins = floatArrayOf(-11f, -22f, -33f)
        return SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = bins,
            timestampMs = 4321L,
            binFrequenciesHz = floatArrayOf(125f, 500f, 2000f),
            analysisMode = AnalysisMode.CQT,
            computedRange = 0..2,
        )
    }

    private fun loudness(weighting: WeightingStats? = null): LoudnessSnapshot =
        LoudnessSnapshot(
            integratedLufs = -23f,
            momentaryLufs = -22f,
            shortTermLufs = -21f,
            rmsIntegratedDb = -19f,
            rmsMomentaryDb = -18f,
            rmsShortTermDb = -17f,
            truePeakDb = -1f,
            weighting = weighting,
        )

    private fun weightingStats(): WeightingStats =
        WeightingStats(
            weighting = AcousticWeighting.A,
            leqDb = -30f,
            l10Db = -28f,
            l50Db = -31f,
            l90Db = -35f,
            crestDb = 7f,
            lraLikeDb = 4f,
            windowCount = 2L,
            sampleCount = 8192L,
        )

    @Test
    fun stampingBuildsANewFrameSharingArraysAndLeavingTheOriginalUntouched() {
        val raw = fftFrame()
        val prov = provenance("mic-a")
        val stamped = raw.withProvenance(prov)

        assertTrue(stamped !== raw)
        assertSame(raw.binsDb, stamped.binsDb)
        assertSame(raw.binFrequenciesHz, stamped.binFrequenciesHz)
        assertEquals(48000, stamped.sampleRate)
        assertEquals(64, stamped.fftSize)
        assertEquals(1234L, stamped.timestampMs)
        assertEquals(AnalysisMode.FFT, stamped.analysisMode)
        assertEquals(1..3, stamped.computedRange)
        assertSame(prov, stamped.provenance)
        assertNull(raw.provenance)
    }

    @Test
    fun stampingKeepsBandGridFramesIntact() {
        val raw = bandFrame()
        val prov = FrameProvenance(
            sessionToken = 9L,
            identity = AnalysisContext.processingIdentity(
                config.copy(analysisMode = AnalysisMode.CQT),
                48000,
                null,
            ),
            grid = FrequencyGrid.BandCentres(floatArrayOf(125f, 500f, 2000f)),
        )
        val stamped = raw.withProvenance(prov)

        assertSame(raw.binsDb, stamped.binsDb)
        assertSame(raw.binFrequenciesHz, stamped.binFrequenciesHz)
        assertEquals(AnalysisMode.CQT, stamped.analysisMode)
        assertEquals(4321L, stamped.timestampMs)
        assertEquals(0..2, stamped.computedRange)
        assertSame(prov, stamped.provenance)
    }

    @Test
    fun stampingReturnsTheSameFrameWhenProvenanceIsAlreadyAttached() {
        val prov = provenance()
        val raw = fftFrame()
        val stamped = raw.withProvenance(prov)
        assertSame(stamped, stamped.withProvenance(prov))
        assertNull(raw.provenance)
    }

    @Test
    fun weightingHelperReusesSnapshotWhenWeightingIsDisabled() {
        val snapshot = loudness(weighting = null)
        assertSame(snapshot, snapshot.withWeighting(null))
    }

    @Test
    fun weightingHelperAttachesStatsAndPreservesOtherFields() {
        val snapshot = loudness(weighting = null)
        val stats = weightingStats()
        val weighted = snapshot.withWeighting(stats)

        assertTrue(weighted !== snapshot)
        assertSame(stats, weighted.weighting)
        assertEquals(snapshot.integratedLufs, weighted.integratedLufs, 0f)
        assertEquals(snapshot.momentaryLufs, weighted.momentaryLufs, 0f)
        assertEquals(snapshot.shortTermLufs, weighted.shortTermLufs, 0f)
        assertEquals(snapshot.rmsIntegratedDb, weighted.rmsIntegratedDb, 0f)
        assertEquals(snapshot.rmsMomentaryDb, weighted.rmsMomentaryDb, 0f)
        assertEquals(snapshot.rmsShortTermDb, weighted.rmsShortTermDb, 0f)
        assertEquals(snapshot.truePeakDb, weighted.truePeakDb, 0f)
        assertNull(snapshot.weighting)
    }

    @Test
    fun weightingHelperClearsStatsWhenPassedNull() {
        val snapshot = loudness(weighting = weightingStats())
        val cleared = snapshot.withWeighting(null)
        assertTrue(cleared !== snapshot)
        assertNull(cleared.weighting)
        assertEquals(snapshot.integratedLufs, cleared.integratedLufs, 0f)
        assertSame(snapshot, snapshot.withWeighting(snapshot.weighting))
    }
}
