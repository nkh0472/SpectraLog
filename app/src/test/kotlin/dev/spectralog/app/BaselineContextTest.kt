package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.BaselineCompatibility
import dev.spectralog.core.dsp.BaselineMismatch
import dev.spectralog.core.dsp.BaselineSnapshot
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.FrequencyGrid
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.ThirdOctave
import dev.spectralog.core.dsp.WindowFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for baseline compatibility against the producing session context
 * and the actual frequency grid.
 */
class BaselineContextTest {
    private val token = 10L

    private fun fftFrame(
        cfg: AnalysisConfig,
        actualRate: Int,
        sessionToken: Long = token,
        micCorrectionSha256: String? = null,
    ): SpectrumFrame {
        val bins = cfg.fftSize / 2 + 1
        val frame = SpectrumFrame(
            sampleRate = actualRate,
            fftSize = cfg.fftSize,
            binsDb = FloatArray(bins) { -80f + (it % 17) * 0.5f },
            timestampMs = 1234L,
        )
        return frame.copy(
            provenance = AnalysisContext.provenance(
                cfg = cfg,
                actualSampleRate = actualRate,
                sessionToken = sessionToken,
                micCorrectionSha256 = micCorrectionSha256,
            ),
        )
    }

    private fun bandFrame(
        cfg: AnalysisConfig,
        actualRate: Int,
        sessionToken: Long = token,
    ): SpectrumFrame {
        val analyzer: BandSpectrumAnalyzer = when (cfg.analysisMode) {
            AnalysisMode.THIRD_OCTAVE -> ThirdOctave.create(actualRate)
            AnalysisMode.CQT -> ConstantQ.create(actualRate, binsPerOctave = cfg.cqtBinsPerOctave)
            AnalysisMode.FFT -> error("band frame requested for FFT mode")
        }
        val raw = analyzer.analyze(FloatArray(2048))
        return raw.copy(
            binsDb = FloatArray(raw.binCount) { -70f + (it % 13) * 0.25f },
            provenance = AnalysisContext.provenance(
                cfg = cfg,
                actualSampleRate = actualRate,
                sessionToken = sessionToken,
                micCorrectionSha256 = null,
            ),
        )
    }

    @Test
    fun bandModeFramesAreSaveableAndIgnoreInactiveFftSettings() {
        for (mode in listOf(AnalysisMode.THIRD_OCTAVE, AnalysisMode.CQT)) {
            val cfg = AnalysisConfig(
                analysisMode = mode,
                sampleRate = 48000,
                fftSize = 4096,
                window = WindowFunction.VON_HANN,
                subtractDc = true,
            )
            val frame = bandFrame(cfg, 48000)
            // Proves the band frame itself uses fftSize = 0 while the old
            // saveBaseline compared it against the configured 4096.
            assertEquals(0, frame.fftSize)
            val baseline = BaselineSnapshot.from(frame)
            assertNotNull(baseline)
            assertTrue(BaselineCompatibility.check(baseline!!, frame, token).compatible)

            val changedFft = cfg.copy(
                fftSize = 2048,
                window = WindowFunction.HAMMING,
                subtractDc = false,
            )
            val next = bandFrame(changedFft, 48000, token + 1)
            val check = BaselineCompatibility.check(baseline, next, token + 1)
            assertTrue("$mode should ignore inactive FFT settings: ${check.mismatches}", check.compatible)
            assertNotNull(BaselineCompatibility.difference(baseline, next, token + 1))
        }
    }

    @Test
    fun bandModeReplayUsesActualFileRateNotMicrophoneSetting() {
        val cfg = AnalysisConfig(analysisMode = AnalysisMode.THIRD_OCTAVE, sampleRate = 48000)
        val micBaseline = BaselineSnapshot.from(bandFrame(cfg, 48000))!!

        val replay = bandFrame(cfg, 44100, token + 1)
        val check = BaselineCompatibility.check(micBaseline, replay, token + 1)
        assertFalse(check.compatible)
        assertTrue(BaselineMismatch.SAMPLE_RATE in check.mismatches)
        assertTrue(BaselineMismatch.GRID in check.mismatches)
        assertTrue(BaselineMismatch.HOP in check.mismatches)
        assertNull(BaselineCompatibility.difference(micBaseline, replay, token + 1))

        // A baseline captured from a replay at the recorded rate remains
        // compatible with another replay even though the microphone preference
        // still says 48000.
        val replayBaseline = BaselineSnapshot.from(bandFrame(cfg, 44100, token + 2))!!
        val secondReplay = bandFrame(cfg, 44100, token + 3)
        assertTrue(BaselineCompatibility.check(replayBaseline, secondReplay, token + 3).compatible)
        assertNotNull(BaselineCompatibility.difference(replayBaseline, secondReplay, token + 3))
    }

    @Test
    fun cqtBaselineDetectsBinsPerOctaveGridChange() {
        val cfg = AnalysisConfig(analysisMode = AnalysisMode.CQT, sampleRate = 48000)
        val baseline = BaselineSnapshot.from(bandFrame(cfg, 48000))!!
        val changed = bandFrame(cfg.copy(cqtBinsPerOctave = 12), 48000, token + 1)
        val check = BaselineCompatibility.check(baseline, changed, token + 1)
        assertFalse(check.compatible)
        assertTrue(BaselineMismatch.GRID in check.mismatches)
        assertNull(BaselineCompatibility.difference(baseline, changed, token + 1))

        // Explicit default remains compatible and the grid matches the configured BPO.
        val same = bandFrame(cfg.copy(cqtBinsPerOctave = 24), 48000, token + 2)
        assertTrue(BaselineCompatibility.check(baseline, same, token + 2).compatible)
        assertEquals(120, AnalysisContext.frequencyGrid(cfg.copy(cqtBinsPerOctave = 12), 48000).let {
            it.binCount
        })
        assertEquals(240, AnalysisContext.frequencyGrid(cfg, 48000).let {
            it.binCount
        })

        // 1/3-octave has a fixed IEC grid, so the CQT preference is inert there.
        val third = AnalysisConfig(analysisMode = AnalysisMode.THIRD_OCTAVE, sampleRate = 48000)
        val thirdBaseline = BaselineSnapshot.from(bandFrame(third, 48000))!!
        val thirdChanged = bandFrame(third.copy(cqtBinsPerOctave = 48), 48000, token + 3)
        assertTrue(BaselineCompatibility.check(thirdBaseline, thirdChanged, token + 3).compatible)
    }

    @Test
    fun fftReplayUsesActualFileRateNotMicrophoneSetting() {
        val cfg = AnalysisConfig(sampleRate = 48000, fftSize = 4096)
        val replay = fftFrame(cfg, 44100, token)
        val baseline = BaselineSnapshot.from(replay)!!
        assertEquals(44100, replay.provenance!!.identity.sampleRate)
        assertEquals(44100, baseline.identity.sampleRate)

        val secondReplay = fftFrame(cfg, 44100, token + 1)
        assertTrue(BaselineCompatibility.check(baseline, secondReplay, token + 1).compatible)

        val mic = fftFrame(cfg, 48000, token + 2)
        val check = BaselineCompatibility.check(baseline, mic, token + 2)
        assertFalse(check.compatible)
        assertTrue(BaselineMismatch.SAMPLE_RATE in check.mismatches)
        assertTrue(BaselineMismatch.GRID in check.mismatches)
        assertTrue(BaselineMismatch.HOP in check.mismatches)
    }

    @Test
    fun fftBaselineChecksSizeWindowDcFilterAveragingAndMode() {
        val baseCfg = AnalysisConfig()
        val baseline = BaselineSnapshot.from(fftFrame(baseCfg, 48000))!!
        fun mismatchesFor(cfg: AnalysisConfig, sessionToken: Long = token + 1): List<BaselineMismatch> =
            BaselineCompatibility.check(
                baseline,
                fftFrame(cfg, 48000, sessionToken),
                sessionToken,
            ).mismatches

        assertTrue(BaselineMismatch.FFT_SIZE in mismatchesFor(baseCfg.copy(fftSize = 2048)))
        assertTrue(BaselineMismatch.WINDOW in mismatchesFor(baseCfg.copy(window = WindowFunction.HAMMING)))
        assertTrue(BaselineMismatch.DC_REMOVAL in mismatchesFor(baseCfg.copy(subtractDc = false)))
        assertTrue(BaselineMismatch.FILTER in mismatchesFor(baseCfg.copy(filter = FilterPreset.HIGH_PASS_20)))
        assertTrue(
            BaselineMismatch.AVERAGING in mismatchesFor(
                baseCfg.copy(
                    spectrumAveraging = SpectrumAveraging.POWER_AVERAGE,
                    spectrumAverageFrames = 4,
                ),
            ),
        )
        assertTrue(
            BaselineMismatch.AVERAGING in mismatchesFor(
                baseCfg.copy(spectrumAveraging = SpectrumAveraging.EXPONENTIAL, spectrumAverageTauMs = 1000),
            ),
        )

        val band = bandFrame(baseCfg.copy(analysisMode = AnalysisMode.THIRD_OCTAVE), 48000, token + 2)
        assertTrue(BaselineMismatch.MODE in BaselineCompatibility.check(baseline, band, token + 2).mismatches)
    }

    @Test
    fun microphoneCorrectionIdentityIsChecked() {
        val curve = MicCorrectionCurve.parseCsv("20,-3\n20000,2")
        val cfg = AnalysisConfig()
        val baseline = BaselineSnapshot.from(fftFrame(cfg, 48000, token, curve.sha256))!!

        val unlimited = fftFrame(cfg, 48000, token + 1, null)
        assertTrue(
            BaselineMismatch.MIC_CORRECTION in
                BaselineCompatibility.check(baseline, unlimited, token + 1).mismatches,
        )

        val sameCurve = fftFrame(cfg, 48000, token + 2, curve.sha256)
        assertTrue(BaselineCompatibility.check(baseline, sameCurve, token + 2).compatible)
        assertEquals(
            baseline.identity.micCorrectionSha256,
            sameCurve.provenance!!.identity.micCorrectionSha256,
        )
    }

    @Test
    fun displaySettingsDoNotAffectCompatibility() {
        val cfg = AnalysisConfig()
        val baseline = BaselineSnapshot.from(fftFrame(cfg, 48000))!!
        val display = cfg.copy(
            colormap = 3,
            logScale = false,
            maxHold = false,
            waterfallFraction = 0.2f,
            smoothCurve = true,
            autoRange = false,
            showPeaks = false,
        )
        val check = BaselineCompatibility.check(baseline, fftFrame(display, 48000, token + 1), token + 1)
        assertTrue("display-only settings must preserve compatibility: ${check.mismatches}", check.compatible)
    }

    @Test
    fun restoringCompatibleSettingsPermitsComparisonAgain() {
        val cfgA = AnalysisConfig()
        val baseline = BaselineSnapshot.from(fftFrame(cfgA, 48000, 1L))!!
        val cfgB = cfgA.copy(filter = FilterPreset.HIGH_PASS_20)
        val changed = fftFrame(cfgB, 48000, 2L)
        val changedCheck = BaselineCompatibility.check(baseline, changed, 2L)
        assertFalse(changedCheck.compatible)
        assertTrue(BaselineMismatch.FILTER in changedCheck.mismatches)
        assertNull(BaselineCompatibility.difference(baseline, changed, 2L))

        // A queued frame from the previous session is stale while session 3 runs.
        val stale = fftFrame(cfgA, 48000, 1L)
        assertEquals(
            listOf(BaselineMismatch.STALE_FRAME),
            BaselineCompatibility.check(baseline, stale, 3L).mismatches,
        )
        assertNull(BaselineCompatibility.difference(baseline, stale, 3L))

        val restored = fftFrame(cfgA, 48000, 3L)
        assertTrue(BaselineCompatibility.check(baseline, restored, 3L).compatible)
        assertNotNull(BaselineCompatibility.difference(baseline, restored, 3L))
    }

    @Test
    fun subtractingFrameFromItselfYieldsZero() {
        for (mode in AnalysisMode.values()) {
            val cfg = AnalysisConfig(analysisMode = mode)
            val frame = if (mode == AnalysisMode.FFT) fftFrame(cfg, 48000) else bandFrame(cfg, 48000)
            val baseline = BaselineSnapshot.from(frame)!!
            val diff = BaselineCompatibility.difference(baseline, frame, token)
            assertNotNull("$mode self-subtraction must be allowed", diff)
            for (i in diff!!.binsDb.indices) {
                assertEquals(0f, diff.binsDb[i], 0f)
            }
            assertEquals(frame.binFrequenciesHz?.toList(), diff.binFrequenciesHz?.toList())
        }
    }

    @Test
    fun staleAndUnprovenancedFramesAreRejected() {
        val frame = fftFrame(AnalysisConfig(), 48000, 5L)
        val baseline = BaselineSnapshot.from(frame)!!
        assertEquals(
            listOf(BaselineMismatch.STALE_FRAME),
            BaselineCompatibility.check(baseline, frame, 6L).mismatches,
        )
        val unprovenanced = frame.copy(provenance = null)
        assertNull(BaselineSnapshot.from(unprovenanced))
        assertEquals(
            listOf(BaselineMismatch.MISSING_CONTEXT),
            BaselineCompatibility.check(baseline, unprovenanced, 5L).mismatches,
        )
        assertNull(BaselineCompatibility.difference(baseline, unprovenanced))
    }

    @Test
    fun frequencyGridIdentityUsesCentreContent() {
        val cfg = AnalysisConfig(analysisMode = AnalysisMode.THIRD_OCTAVE)
        val first = bandFrame(cfg, 48000, 1L)
        val equal = bandFrame(cfg, 48000, 2L)
        assertEquals(FrequencyGrid.of(first), FrequencyGrid.of(equal))
        val baseline = BaselineSnapshot.from(first)!!
        assertTrue(BaselineCompatibility.check(baseline, equal, 2L).compatible)

        val centers = ThirdOctave.centerFrequencies(48000).also { it[0] += 1f }
        val shiftedProvenance = AnalysisContext.provenance(cfg, 48000, 3L, null)
            .copy(grid = FrequencyGrid.BandCentres(centers))
        val shifted = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = FloatArray(centers.size) { -20f },
            timestampMs = 1L,
            binFrequenciesHz = centers,
            analysisMode = AnalysisMode.THIRD_OCTAVE,
            provenance = shiftedProvenance,
        )
        val check = BaselineCompatibility.check(baseline, shifted, 3L)
        assertTrue(BaselineMismatch.GRID in check.mismatches)
        assertFalse(check.compatible)
    }

    @Test
    fun effectiveHopMatchesSessionFormula() {
        assertEquals(1200, AnalysisContext.effectiveHop(48000, 25, 4096))
        assertEquals(1102, AnalysisContext.effectiveHop(44100, 25, 4096))
        assertEquals(256, AnalysisContext.effectiveHop(48000, 500, 256))
        assertEquals(
            AnalysisContext.effectiveHop(44100, 25, 4096),
            AnalysisContext.processingIdentity(
                AnalysisConfig(sampleRate = 48000, intervalMs = 25),
                44100,
                null,
            ).hopSamples,
        )
    }

    @Test
    fun baselineSnapshotsAreIndependentCopies() {
        val frame = fftFrame(AnalysisConfig(), 48000)
        val baseline = BaselineSnapshot.from(frame)!!
        frame.binsDb[0] = 123f
        assertEquals(-80f, baseline.frame.binsDb[0], 0f)
        val diff = BaselineCompatibility.difference(baseline, frame, token)!!
        assertTrue(diff.binsDb[0] != 0f)
    }
}
