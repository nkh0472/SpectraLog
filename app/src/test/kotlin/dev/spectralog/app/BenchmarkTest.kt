package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FftEngine
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.JTransformsFft
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.WindowFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkTest {
    @Test
    fun snapshotCopiesTheRelevantSettings() {
        val cfg = AnalysisConfig(
            sampleRate = 96000,
            fftSize = 8192,
            window = WindowFunction.BLACKMAN,
            analysisMode = AnalysisMode.CQT,
            intervalMs = 50,
            subtractDc = false,
            filter = FilterPreset.HIGH_PASS_20,
            spectrumAveraging = SpectrumAveraging.POWER_AVERAGE,
            micCorrectionEnabled = true,
            micCorrectionCsv = "mic.csv",
            showWeighting = true,
            showTuner = false,
            tunerMode = true,
            showScope = true,
            triggeredRecording = true,
        )
        val snapshot = Benchmark.Settings.fromConfig(cfg)
        assertEquals(AnalysisMode.CQT, snapshot.analysisMode)
        assertEquals(96000, snapshot.sampleRate)
        assertEquals(8192, snapshot.fftSize)
        assertEquals(WindowFunction.BLACKMAN, snapshot.window)
        assertEquals(50, snapshot.intervalMs)
        assertFalse(snapshot.subtractDc)
        assertEquals(FilterPreset.HIGH_PASS_20, snapshot.filter)
        assertEquals(SpectrumAveraging.POWER_AVERAGE, snapshot.spectrumAveraging)
        assertTrue(snapshot.micCorrectionEnabled)
        assertTrue(snapshot.weightingEnabled)
        assertTrue(snapshot.tunerEnabled)
        assertTrue(snapshot.waveformEnabled)
        assertTrue(snapshot.triggeredRecording)

        assertFalse(Benchmark.Settings.fromConfig(cfg.copy(micCorrectionCsv = null)).micCorrectionEnabled)
        assertFalse(Benchmark.Settings.fromConfig(cfg.copy(micCorrectionEnabled = false)).micCorrectionEnabled)
        assertTrue(Benchmark.Settings.fromConfig(cfg.copy(tunerMode = false, showTuner = true)).tunerEnabled)
    }

    @Test
    fun changingARelevantSettingChangesTheSelectedCase() {
        val defaults = Benchmark.Settings()
        val base = firstCase(defaults)
        assertEquals(AnalysisMode.FFT, base.analysisMode)
        assertEquals(4096, base.fftSize)
        assertEquals(25, base.intervalMs)
        assertEquals(48000, base.sampleRate)
        assertEquals(WindowFunction.VON_HANN, base.window)
        assertTrue(base.subtractDc)
        assertTrue(base.selected)

        assertEquals(
            AnalysisMode.CQT,
            firstCase(defaults.copy(analysisMode = AnalysisMode.CQT)).analysisMode,
        )
        assertEquals(8192, firstCase(defaults.copy(fftSize = 8192)).fftSize)
        assertEquals(50, firstCase(defaults.copy(intervalMs = 50)).intervalMs)
        assertEquals(2400, firstCase(defaults.copy(intervalMs = 50)).hopSamples)
        assertEquals(96000, firstCase(defaults.copy(sampleRate = 96000)).sampleRate)
        assertEquals(WindowFunction.FLAT_TOP, firstCase(defaults.copy(window = WindowFunction.FLAT_TOP)).window)
        assertFalse(firstCase(defaults.copy(subtractDc = false)).subtractDc)
    }

    @Test
    fun duplicateCasesArePlannedOnceAndTheSelectedCaseComesFirst() {
        val defaults = Benchmark.Settings()
        val defaultPlan = Benchmark.plan(defaults)
        assertEquals(Benchmark.Spec(AnalysisMode.FFT, 4096, 25), defaultPlan.first())
        assertEquals(8, defaultPlan.size)
        assertEquals(defaultPlan.size, defaultPlan.distinct().size)

        val selectedRepresentative = defaults.copy(
            analysisMode = AnalysisMode.CQT,
            fftSize = 4096,
            intervalMs = 10,
        )
        val representativePlan = Benchmark.plan(selectedRepresentative)
        val selectedSpec = Benchmark.Spec(AnalysisMode.CQT, 4096, 10)
        assertEquals(selectedSpec, representativePlan.first())
        assertEquals(1, representativePlan.count { it == selectedSpec })
        assertEquals(8, representativePlan.size)

        val uniquePlan = Benchmark.plan(defaults.copy(fftSize = 1024, intervalMs = 20))
        assertEquals(Benchmark.Spec(AnalysisMode.FFT, 1024, 20), uniquePlan.first())
        assertEquals(9, uniquePlan.size)
    }

    @Test
    fun effectiveHopIsCappedByTheFftSize() {
        assertEquals(4800, Benchmark.requestedHop(48000, 100))
        assertEquals(4096, Benchmark.effectiveHop(48000, 4096, 100))
        assertEquals(85.333333, Benchmark.effectiveIntervalMs(48000, 4096), 1e-4)
        assertEquals(11.71875, Benchmark.updatesPerSecond(48000, 4096), 1e-4)

        val capped = Benchmark.Settings(intervalMs = 100)
        assertTrue(capped.intervalCapped)
        assertEquals(4096, capped.hopSamples)
        assertEquals(85.333333, capped.effectiveIntervalMs, 1e-4)
        assertEquals(11.71875, capped.updatesPerSecond, 1e-4)

        val defaults = Benchmark.Settings()
        assertFalse(defaults.intervalCapped)
        assertEquals(1200, defaults.hopSamples)
        assertEquals(25.0, defaults.effectiveIntervalMs, 1e-9)
        assertEquals(40.0, defaults.updatesPerSecond, 1e-9)

        val largerFft = Benchmark.Settings(fftSize = 8192, intervalMs = 100)
        assertFalse(largerFft.intervalCapped)
        assertEquals(4800, largerFft.hopSamples)
        assertEquals(100.0, largerFft.effectiveIntervalMs, 1e-9)
        assertEquals(10.0, largerFft.updatesPerSecond, 1e-9)
    }

    @Test
    fun budgetFractionComparesMeanCostToTheHopBudget() {
        assertEquals(6.0, Benchmark.budgetFractionPercent(1.5, 25.0), 1e-9)
        assertEquals(6, Benchmark.loadPercent(1.5, 25.0))
        assertEquals(120, Benchmark.loadPercent(30.0, 25.0))
        assertEquals(0, Benchmark.loadPercent(1.0, 0.0))

        val case = Benchmark.caseFor(
            settings = Benchmark.Settings(),
            spec = Benchmark.Spec(AnalysisMode.FFT, 4096, 25),
            selected = true,
            backend = Benchmark.FftBackend.JVM,
            averageMs = 1.5,
        )
        assertEquals(25.0, case.budgetMs, 1e-9)
        assertEquals(6, case.loadPercent)
        assertEquals(1.5, case.averageMs, 0.0)
    }

    @Test
    fun fftMetricsAreOnlyReportedForFftCases() {
        val fft = Benchmark.caseFor(
            settings = Benchmark.Settings(),
            spec = Benchmark.Spec(AnalysisMode.FFT, 4096, 25),
            selected = true,
            backend = Benchmark.FftBackend.JVM,
            averageMs = 1.0,
        )
        assertEquals(11.71875, fft.binSpacingHz!!, 1e-6)
        assertEquals(85.333333, fft.frameDurationMs!!, 1e-4)

        for (mode in listOf(AnalysisMode.THIRD_OCTAVE, AnalysisMode.CQT)) {
            val band = Benchmark.caseFor(
                settings = Benchmark.Settings(analysisMode = mode, intervalMs = 100),
                spec = Benchmark.Spec(mode, 4096, 100),
                selected = true,
                backend = Benchmark.FftBackend.NONE,
                averageMs = 1.0,
            )
            assertEquals(Benchmark.FftBackend.NONE, band.backend)
            assertNull(band.binSpacingHz)
            assertNull(band.frameDurationMs)
            // The capture path still caps the hop by the configured FFT size.
            assertEquals(4096, band.hopSamples)
            assertEquals(85.333333, band.effectiveIntervalMs, 1e-4)
            assertEquals(11.71875, band.updatesPerSecond, 1e-4)
        }
    }

    @Test
    fun backendIsLabeledPerCaseAndBandsHaveNoFftBackend() {
        assertEquals(Benchmark.FftBackend.JVM, Benchmark.backendFor(AnalysisMode.FFT, null))
        assertEquals(
            Benchmark.FftBackend.JVM,
            Benchmark.backendFor(AnalysisMode.FFT, JTransformsFft(512)),
        )
        assertEquals(
            Benchmark.FftBackend.NONE,
            Benchmark.backendFor(AnalysisMode.THIRD_OCTAVE, JTransformsFft(512)),
        )
        assertEquals(Benchmark.FftBackend.NONE, Benchmark.backendFor(AnalysisMode.CQT, null))
    }

    @Test
    fun omittedStagesIncludeOnlyEnabledOptionalStages() {
        assertEquals(
            listOf(
                Benchmark.Stage.AUDIO_INPUT,
                Benchmark.Stage.FILE_IO,
                Benchmark.Stage.RENDERING,
            ),
            Benchmark.Settings().omittedStages(),
        )
        val allEnabled = Benchmark.Settings(
            filter = FilterPreset.SPEECH_BAND,
            spectrumAveraging = SpectrumAveraging.EXPONENTIAL,
            micCorrectionEnabled = true,
            weightingEnabled = true,
            tunerEnabled = true,
            waveformEnabled = true,
            triggeredRecording = true,
        )
        assertEquals(
            listOf(
                Benchmark.Stage.AUDIO_INPUT,
                Benchmark.Stage.FILTER,
                Benchmark.Stage.SPECTRUM_AVERAGING,
                Benchmark.Stage.MIC_CORRECTION,
                Benchmark.Stage.WEIGHTING,
                Benchmark.Stage.TUNER_PITCH,
                Benchmark.Stage.WAVEFORM,
                Benchmark.Stage.TRIGGERED_GATE,
                Benchmark.Stage.FILE_IO,
                Benchmark.Stage.RENDERING,
            ),
            allEnabled.omittedStages(),
        )
    }

    @Test
    fun cancellationBeforeTheFirstCaseDoesNotCreateAnEngine() {
        var created = false
        val failure = runCatching {
            Benchmark.run(
                settings = Benchmark.Settings(),
                isCancelled = { true },
                createEngine = {
                    created = true
                    null
                },
            )
        }.exceptionOrNull()
        assertTrue(failure is InterruptedException)
        assertFalse(created)
    }

    @Test
    fun cancellationClosesTheFftEngine() {
        var closed = false
        val engine = object : FftEngine {
            override val size: Int = 4096
            override fun forward(windowed: FloatArray): FloatArray = FloatArray(size)
            override fun close() {
                closed = true
            }
        }
        var checks = 0
        val failure = runCatching {
            Benchmark.run(
                settings = Benchmark.Settings(),
                isCancelled = { ++checks >= 3 },
                createEngine = { engine },
            )
        }.exceptionOrNull()
        assertTrue(failure is InterruptedException)
        assertTrue(closed)
    }

    private fun firstCase(settings: Benchmark.Settings): Benchmark.Case {
        val spec = Benchmark.plan(settings).first()
        return Benchmark.caseFor(
            settings = settings,
            spec = spec,
            selected = true,
            backend = Benchmark.backendFor(spec.analysisMode, null),
            averageMs = 0.0,
        )
    }
}
