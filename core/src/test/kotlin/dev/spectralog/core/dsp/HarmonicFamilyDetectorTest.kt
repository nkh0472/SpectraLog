package dev.spectralog.core.dsp

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance tests for [HarmonicFamilyDetector]. Frames are synthesized through
 * [SpectrumAnalyzer] at 48 kHz / 8192 points (5.86 Hz FFT bins) with a von Hann
 * window. Signals and noise use fixed values / seeds, so every run is
 * deterministic.
 */
class HarmonicFamilyDetectorTest {
    private val sampleRate = 48_000
    private val fftSize = 8192

    /** Sums the given `(frequencyHz, amplitude)` tones and analyzes one frame. */
    private fun analyze(tones: List<Pair<Double, Double>>): SpectrumFrame {
        val input = FloatArray(fftSize)
        for ((frequencyHz, amplitude) in tones) {
            val step = 2.0 * PI * frequencyHz / sampleRate
            for (i in 0 until fftSize) {
                input[i] += (amplitude * sin(step * i)).toFloat()
            }
        }
        val analyzer = SpectrumAnalyzer(sampleRate, fftSize, WindowFunction.VON_HANN)
        try {
            return analyzer.analyze(input, timestampMs = 0L)
        } finally {
            analyzer.close()
        }
    }

    /** Equal-amplitude partials at the given frequencies. */
    private fun tones(vararg frequenciesHz: Double, amplitude: Double = 0.05): List<Pair<Double, Double>> =
        frequenciesHz.map { it to amplitude }

    private fun detect(
        frame: SpectrumFrame,
        maxCandidates: Int = 3,
    ): List<HarmonicFamilyCandidate> =
        HarmonicFamilyDetector.detect(frame, maxCandidates = maxCandidates)

    @Test
    fun harmonicSeriesFindsFundamentalWithHighScore() {
        val frame = analyze(
            tones(200.0, 400.0, 600.0, 800.0, 1000.0, 1200.0, 1400.0, 1600.0),
        )
        val candidates = detect(frame)

        assertTrue("expected candidates", candidates.isNotEmpty())
        val top = candidates.first()
        assertEquals(200.0, top.f0Hz.toDouble(), 1.0)
        assertTrue("score=${top.harmonicityScore}", top.harmonicityScore >= 0.9f)
        assertTrue(top.fundamentalPresent)
        assertTrue("missing=${top.missingHarmonics}", top.missingHarmonics.isEmpty())
        assertEquals((1..8).toList(), top.matchedHarmonics)
        assertNotNull(top.oddEvenEnergyRatio)
        assertEquals(1.0, top.oddEvenEnergyRatio!!.toDouble(), 0.25)
    }

    @Test
    fun missingFundamentalIsRecoveredFromUpperHarmonics() {
        // Only harmonics 2..8 of 200 Hz are present; there is no 200 Hz peak.
        val frame = analyze(
            tones(400.0, 600.0, 800.0, 1000.0, 1200.0, 1400.0, 1600.0),
        )
        val top = detect(frame).first()

        assertEquals(200.0, top.f0Hz.toDouble(), 1.0)
        assertFalse(top.fundamentalPresent)
        assertEquals(listOf(1), top.missingHarmonics)
        assertEquals((2..8).toList(), top.matchedHarmonics)
        assertTrue("score=${top.harmonicityScore}", top.harmonicityScore >= 0.9f)
        assertNotNull(top.oddEvenEnergyRatio)
        // Matched odd 3/5/7 versus matched even 2/4/6/8: three of four parts.
        assertEquals(0.75, top.oddEvenEnergyRatio!!.toDouble(), 0.25)
    }

    @Test
    fun oddOnlyHarmonicsSelectOddFamilyWithNoEvenEnergy() {
        // 150, 450, 750, 1050, 1350 Hz are harmonics 1, 3, 5, 7, 9 of 150 Hz.
        // Order 9 is outside the modelled 1..8 range, so the 150 Hz family
        // matches 1, 3, 5, 7 and misses every even order 2, 4, 6, 8. With no
        // matched even-harmonic power the odd/even ratio is null, which is
        // documented as an unbounded ("very high") odd dominance.
        val frame = analyze(tones(150.0, 450.0, 750.0, 1050.0, 1350.0))
        val candidates = detect(frame)
        val top = candidates.first()

        assertEquals(150.0, top.f0Hz.toDouble(), 1.0)
        assertTrue(top.fundamentalPresent)
        assertEquals(listOf(1, 3, 5, 7), top.matchedHarmonics)
        assertEquals(listOf(2, 4, 6, 8), top.missingHarmonics)
        assertNull(top.oddEvenEnergyRatio)
        assertTrue("score=${top.harmonicityScore}", top.harmonicityScore >= 0.25f)
        assertTrue(candidates.size in 1..3)
    }

    @Test
    fun evenOnlyHarmonicsSelectSubharmonicWithZeroOddEnergy() {
        // 300, 600, 900, 1200 Hz are harmonics 2, 4, 6, 8 of 150 Hz.
        val frame = analyze(tones(300.0, 600.0, 900.0, 1200.0))
        val top = detect(frame).first()

        assertEquals(150.0, top.f0Hz.toDouble(), 1.0)
        assertFalse(top.fundamentalPresent)
        assertEquals(listOf(2, 4, 6, 8), top.matchedHarmonics)
        assertEquals(listOf(1, 3, 5, 7), top.missingHarmonics)
        assertNotNull(top.oddEvenEnergyRatio)
        assertEquals(0.0, top.oddEvenEnergyRatio!!.toDouble(), 1e-6)
        assertTrue("score=${top.harmonicityScore}", top.harmonicityScore >= 0.4f)
    }

    @Test
    fun slightFrequencyDriftIsToleratedButLargerDriftIsReportedMissing() {
        // 3rd harmonic (600 Hz) shifted up by 0.3 % to 601.8 Hz.
        val slight = analyze(
            tones(200.0, 400.0, 601.8, 800.0, 1000.0, 1200.0, 1400.0, 1600.0),
        )
        val top = detect(slight).first()
        assertEquals(200.0, top.f0Hz.toDouble(), 1.0)
        assertTrue(top.matchedHarmonics.contains(3))
        assertTrue("missing=${top.missingHarmonics}", top.missingHarmonics.isEmpty())
        assertTrue(top.fundamentalPresent)
        assertTrue("score=${top.harmonicityScore}", top.harmonicityScore >= 0.9f)

        // 5th harmonic (1000 Hz) shifted up by 2.5 % to 1025 Hz: outside the
        // 1 % relative tolerance, so the 200 Hz family must show it missing.
        val large = analyze(
            tones(200.0, 400.0, 600.0, 800.0, 1025.0, 1200.0, 1400.0, 1600.0),
        )
        val drifted = detect(large).first()
        assertEquals(200.0, drifted.f0Hz.toDouble(), 1.0)
        assertTrue(drifted.matchedHarmonics.contains(3))
        assertFalse(drifted.matchedHarmonics.contains(5))
        assertTrue(drifted.missingHarmonics.contains(5))
        assertTrue(drifted.harmonicityScore < top.harmonicityScore)
    }

    @Test
    fun topThreeCandidatesAreDistinctAndSortedByScore() {
        val frame = analyze(
            tones(200.0, 400.0, 600.0, 800.0, 1000.0, 1200.0, 1400.0, 1600.0),
        )
        val candidates = detect(frame, maxCandidates = 3)

        assertEquals("expected three distinct families", 3, candidates.size)
        assertEquals(200.0, candidates.first().f0Hz.toDouble(), 1.0)
        for (i in candidates.indices) {
            for (j in i + 1 until candidates.size) {
                val a = candidates[i].f0Hz
                val b = candidates[j].f0Hz
                assertTrue(
                    "duplicate candidates $a and $b",
                    abs(a - b) > HarmonicFamilyDetector.DUPLICATE_TOLERANCE_RATIO * minOf(a, b),
                )
            }
        }
        for (i in 0 until candidates.size - 1) {
            assertTrue(
                "scores must not increase",
                candidates[i].harmonicityScore >= candidates[i + 1].harmonicityScore,
            )
        }
        for (candidate in candidates) {
            assertTrue(candidate.f0Hz.isFinite() && candidate.f0Hz > 0f)
            assertTrue(
                "score=${candidate.harmonicityScore}",
                candidate.harmonicityScore.isFinite() && candidate.harmonicityScore in 0f..1f,
            )
            assertTrue(
                "matched=${candidate.matchedHarmonics}",
                candidate.matchedHarmonics.count { it in 2..8 } >=
                    HarmonicFamilyDetector.MIN_MATCHED_HARMONICS,
            )
        }
    }

    @Test
    fun emptyAndInvalidInputsReturnEmpty() {
        val frame = analyze(tones(200.0, 400.0, 600.0, 800.0))

        assertTrue(HarmonicFamilyDetector.detect(frame, peaks = emptyList()).isEmpty())
        assertTrue(HarmonicFamilyDetector.detect(frame, maxCandidates = 0).isEmpty())
        assertTrue(HarmonicFamilyDetector.detect(frame, minF0Hz = 0f).isEmpty())
        assertTrue(HarmonicFamilyDetector.detect(frame, minF0Hz = 300f, maxF0Hz = 100f).isEmpty())

        // No sample rate: the default f0 range collapses to an empty interval.
        val zeroRate = SpectrumFrame(0, fftSize, FloatArray(fftSize / 2 + 1) { -140f }, 0L)
        assertTrue(
            HarmonicFamilyDetector.detect(
                zeroRate,
                peaks = listOf(SpectrumPeak(1, 200f, -20f)),
            ).isEmpty(),
        )

        // Flat floor: PeakDetector yields no peaks, hence no candidates.
        val floorFrame = SpectrumFrame(
            sampleRate,
            fftSize,
            FloatArray(fftSize / 2 + 1) { -120f },
            0L,
        )
        assertTrue(HarmonicFamilyDetector.detect(floorFrame).isEmpty())

        // Non-finite / non-positive peak entries are discarded.
        val garbage = listOf(
            SpectrumPeak(1, Float.NaN, -20f),
            SpectrumPeak(2, Float.POSITIVE_INFINITY, -20f),
            SpectrumPeak(3, -200f, -20f),
            SpectrumPeak(4, 400f, Float.NaN),
            SpectrumPeak(5, 600f, Float.NEGATIVE_INFINITY),
        )
        assertTrue(HarmonicFamilyDetector.detect(frame, peaks = garbage).isEmpty())
    }

    @Test
    fun singleToneAndRandomNoisePeaksDoNotFormFamilies() {
        // A single spectral peak cannot satisfy the two-matched-harmonic rule.
        val pureTone = analyze(tones(440.0))
        assertTrue(HarmonicFamilyDetector.detect(pureTone).isEmpty())

        // Noise-like peaks with equal power: even a perfect run of seven
        // matches can explain at most 7/48 of the power, and
        // coverage * powerShare <= 7/48 < MIN_HARMONICITY_SCORE.
        val frame = analyze(tones(1000.0))
        val random = Random(20261225L)
        val noisePeaks = (0 until 48).map { index ->
            SpectrumPeak(
                bin = index,
                frequencyHz = 60f + random.nextFloat() * 3000f,
                db = -30f,
            )
        }
        assertTrue(HarmonicFamilyDetector.detect(frame, peaks = noisePeaks).isEmpty())
    }
}
