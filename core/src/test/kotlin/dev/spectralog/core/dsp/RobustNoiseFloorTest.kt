package dev.spectralog.core.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RobustNoiseFloorTest {
    @Test
    fun percentilesAndMadFollowTheLowerIndexRule() {
        val sampleRate = 16000
        val fftSize = 16
        // binWidth = 1000 Hz; bin 0 is DC at -900 dB and must stay outside the band.
        val values = floatArrayOf(-90f, -10f, -80f, -20f, -70f, -30f, -60f, -40f)
        val frame = SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = floatArrayOf(-900f) + values,
            timestampMs = 0L,
        )
        val stats = robustNoiseFloorStats(frame, minHz = 1000f, maxHz = 8000f)
        assertNotNull(stats)
        stats!!
        assertEquals(8, stats.count)
        assertEquals(-90f, stats.p10Db, 0f)
        assertEquals(-80f, stats.p20Db, 0f)
        assertEquals(-40f, stats.p50Db, 0f)
        assertEquals(-10f, stats.p90Db, 0f)
        assertEquals(30f, stats.madDb, 0f)
        assertEquals(stats.p50Db, stats.medianDb, 0f)
    }

    @Test
    fun medianAndMadAreRobustToOutliersWhileMeanIsNot() {
        // fs=256000, N=256 -> binWidth 1000 Hz; band [500, 100000] selects bins 1..100.
        val clean = SpectrumFrame(
            sampleRate = 256000,
            fftSize = 256,
            binsDb = FloatArray(101) { -90f },
            timestampMs = 0L,
        )
        val outlierBins = FloatArray(101) { -90f }
        outlierBins[1] = 30f
        outlierBins[2] = 30f
        outlierBins[3] = 30f
        val withOutliers = SpectrumFrame(
            sampleRate = 256000,
            fftSize = 256,
            binsDb = outlierBins,
            timestampMs = 0L,
        )

        val cleanStats = robustNoiseFloorStats(clean, 500f, 100000f)!!
        val outlierStats = robustNoiseFloorStats(withOutliers, 500f, 100000f)!!
        assertEquals(100, cleanStats.count)
        assertEquals(100, outlierStats.count)
        assertEquals(cleanStats.p10Db, outlierStats.p10Db, 0f)
        assertEquals(cleanStats.p20Db, outlierStats.p20Db, 0f)
        assertEquals(cleanStats.p50Db, outlierStats.p50Db, 0f)
        assertEquals(cleanStats.p90Db, outlierStats.p90Db, 0f)
        assertEquals(cleanStats.madDb, outlierStats.madDb, 0f)
        assertEquals(-90f, cleanStats.medianDb, 0f)
        assertEquals(0f, cleanStats.madDb, 0f)

        // The arithmetic mean is dragged upward by the three +30 dB outliers.
        val cleanMean = (1..100).map { clean.binsDb[it].toDouble() }.average()
        val outlierMean = (1..100).map { withOutliers.binsDb[it].toDouble() }.average()
        assertEquals(-90.0, cleanMean, 1e-9)
        assertEquals(-86.4, outlierMean, 1e-9)
    }

    @Test
    fun nonFiniteBinsAreExcludedFromStatistics() {
        val sampleRate = 16000
        val fftSize = 16
        val bins = floatArrayOf(
            -900f, // DC, outside the band
            -90f, Float.NaN, -80f, Float.POSITIVE_INFINITY, -70f, Float.NEGATIVE_INFINITY, -60f, Float.NaN,
        )
        val frame = SpectrumFrame(sampleRate = sampleRate, fftSize = fftSize, binsDb = bins, timestampMs = 0L)
        val stats = robustNoiseFloorStats(frame, 1000f, 8000f)
        assertNotNull(stats)
        stats!!
        assertEquals(4, stats.count)
        assertEquals(-90f, stats.p10Db, 0f)
        assertEquals(-90f, stats.p20Db, 0f)
        assertEquals(-70f, stats.p50Db, 0f)
        assertEquals(-60f, stats.p90Db, 0f)
        assertEquals(10f, stats.madDb, 0f)
    }

    @Test
    fun invalidOrEmptyRangesReturnNull() {
        val sampleRate = 48000
        val fftSize = 1024
        val frame = SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = FloatArray(fftSize / 2 + 1) { -80f },
            timestampMs = 0L,
        )
        assertNull(robustNoiseFloorStats(frame, 1000f, 500f))
        assertNull(robustNoiseFloorStats(frame, Float.NaN, 1000f))
        assertNull(robustNoiseFloorStats(frame, 40f, Float.NaN))
        assertNull(robustNoiseFloorStats(frame, 30000f, 40000f))
        assertNull(robustNoiseFloorStats(frame, 0.01f, 0.02f))

        val allNonFinite = SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = FloatArray(fftSize / 2 + 1) { if (it % 2 == 0) Float.NaN else Float.NEGATIVE_INFINITY },
            timestampMs = 0L,
        )
        assertNull(robustNoiseFloorStats(allNonFinite))
    }

    @Test
    fun nonUniformFramesUseTheirBandCentresAndMatchTheLegacy20thPercentile() {
        val frame = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = floatArrayOf(-60f, -30f, -80f),
            timestampMs = 0L,
            binFrequenciesHz = floatArrayOf(100f, 1000f, 10000f),
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        val stats = robustNoiseFloorStats(frame, 50f, 20000f)
        assertNotNull(stats)
        stats!!
        assertEquals(3, stats.count)
        assertEquals(-80f, stats.p10Db, 0f)
        assertEquals(-60f, stats.p50Db, 0f)
        assertEquals(-30f, stats.p90Db, 0f)
        assertEquals(20f, stats.madDb, 0f)
        // For non-uniform frames the legacy 20th-percentile noise floor uses the
        // same centre-based membership, so the two values agree exactly.
        assertEquals(SpectrumStatistics.noiseFloorDb(frame, 50f, 20000f), stats.p20Db, 0f)
    }

    @Test
    fun computeDoesNotMutateTheFrameBins() {
        val bins = floatArrayOf(-900f, -90f, -10f, -80f, -70f, -60f, -50f, -40f, -30f)
        val original = bins.copyOf()
        val frame = SpectrumFrame(sampleRate = 16000, fftSize = 16, binsDb = bins, timestampMs = 0L)
        val stats = robustNoiseFloorStats(frame, 1000f, 8000f)
        assertNotNull(stats)
        assertEquals(8, stats!!.count)
        assertArrayEquals(original, frame.binsDb, 0f)
        assertArrayEquals(original, bins, 0f)
    }

    @Test
    fun singleBinAndConstantSpectraProduceDegenerateStats() {
        // fs=48000, N=1024 -> binWidth 46.875 Hz; bin 22 (1031.25 Hz) is the only
        // centre in [990, 1040].
        val single = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 1024,
            binsDb = FloatArray(513) { -100f },
            timestampMs = 0L,
        )
        val singleStats = robustNoiseFloorStats(single, 990f, 1040f)
        assertNotNull(singleStats)
        singleStats!!
        assertEquals(1, singleStats.count)
        assertEquals(-100f, singleStats.p10Db, 0f)
        assertEquals(-100f, singleStats.p20Db, 0f)
        assertEquals(-100f, singleStats.p50Db, 0f)
        assertEquals(-100f, singleStats.p90Db, 0f)
        assertEquals(0f, singleStats.madDb, 0f)

        val constant = SpectrumFrame(
            sampleRate = 16000,
            fftSize = 16,
            binsDb = FloatArray(9) { -70f },
            timestampMs = 0L,
        )
        val constantStats = robustNoiseFloorStats(constant, 1000f, 8000f)!!
        assertEquals(8, constantStats.count)
        assertEquals(-70f, constantStats.p10Db, 0f)
        assertEquals(-70f, constantStats.p50Db, 0f)
        assertEquals(-70f, constantStats.p90Db, 0f)
        assertEquals(0f, constantStats.madDb, 0f)
    }

    @Test
    fun uniformBandMembershipIsCentreBasedAndMayDifferFromLegacyPercentile() {
        val sampleRate = 48000
        val fftSize = 1024
        // 512 in-band bins (centres 46.875..24000 Hz) plus DC.
        val bins = FloatArray(fftSize / 2 + 1) { -90f }
        bins[0] = -200f
        for (bin in 1..102) bins[bin] = -110f
        val frame = SpectrumFrame(sampleRate = sampleRate, fftSize = fftSize, binsDb = bins, timestampMs = 0L)

        val stats = robustNoiseFloorStats(frame)
        assertNotNull(stats)
        stats!!
        assertEquals(512, stats.count) // DC excluded from the centre-based band.
        // n=512: floor(0.2 * 512) = 102 -> the 103rd sorted value is -90.
        assertEquals(-90f, stats.p20Db, 0f)
        // The legacy floor(freq / binWidth) mapping includes DC (513 bins), which
        // shifts its 20th-percentile index into the -110 group.
        assertEquals(-110f, SpectrumStatistics.noiseFloorDb(frame), 0f)
    }
}
