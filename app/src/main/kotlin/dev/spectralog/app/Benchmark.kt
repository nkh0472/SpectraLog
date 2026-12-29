package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.FftEngine
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.LevelStats
import dev.spectralog.core.dsp.LoudnessMeter
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumAveraging
import dev.spectralog.core.dsp.ThirdOctave
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.fft.NativeFft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Measures the per-hop analysis cost of the selected settings first, followed
 * by representative high-load settings. The benchmark runs the same core path
 * the capture worker uses (window, DC, FFT or band filters, loudness and level
 * accumulation) on synthetic audio; it does not include audio input, file I/O
 * or rendering.
 */
object Benchmark {
    enum class Stage {
        AUDIO_INPUT,
        FILTER,
        SPECTRUM_AVERAGING,
        MIC_CORRECTION,
        WEIGHTING,
        TUNER_PITCH,
        WAVEFORM,
        TRIGGERED_GATE,
        FILE_IO,
        RENDERING,
    }

    enum class FftBackend { NONE, NATIVE, JVM }

    /** Snapshot of the settings that affect the benchmark, taken on the UI thread. */
    data class Settings(
        val analysisMode: AnalysisMode = AnalysisMode.FFT,
        val cqtBinsPerOctave: Int = ConstantQ.BINS_PER_OCTAVE,
        val sampleRate: Int = 48000,
        val fftSize: Int = 4096,
        val window: WindowFunction = WindowFunction.VON_HANN,
        val subtractDc: Boolean = true,
        val intervalMs: Int = 25,
        val filter: FilterPreset = FilterPreset.NONE,
        /** Editable design used when [filter] is [FilterPreset.CUSTOM]. */
        val customFilter: BiquadSpec? = null,
        val spectrumAveraging: SpectrumAveraging = SpectrumAveraging.NONE,
        val micCorrectionEnabled: Boolean = false,
        val weightingEnabled: Boolean = false,
        val tunerEnabled: Boolean = false,
        val waveformEnabled: Boolean = false,
        val triggeredRecording: Boolean = false,
    ) {
        val requestedHopSamples: Int
            get() = Benchmark.requestedHop(sampleRate, intervalMs)
        val hopSamples: Int
            get() = Benchmark.effectiveHop(sampleRate, fftSize, intervalMs)
        val intervalCapped: Boolean
            get() = hopSamples != requestedHopSamples
        val effectiveIntervalMs: Double
            get() = Benchmark.effectiveIntervalMs(sampleRate, hopSamples)
        val updatesPerSecond: Double
            get() = Benchmark.updatesPerSecond(sampleRate, hopSamples)
        val binSpacingHz: Double?
            get() = if (analysisMode == AnalysisMode.FFT) {
                Benchmark.binSpacingHz(sampleRate, fftSize)
            } else {
                null
            }
        val frameDurationMs: Double?
            get() = if (analysisMode == AnalysisMode.FFT) {
                Benchmark.frameDurationMs(sampleRate, fftSize)
            } else {
                null
            }

        /** Processing stages in the capture path that the synthetic case does not exercise. */
        fun omittedStages(): List<Stage> = buildList {
            add(Stage.AUDIO_INPUT)
            if (filter != FilterPreset.NONE) add(Stage.FILTER)
            if (spectrumAveraging != SpectrumAveraging.NONE) add(Stage.SPECTRUM_AVERAGING)
            if (micCorrectionEnabled) add(Stage.MIC_CORRECTION)
            if (weightingEnabled) add(Stage.WEIGHTING)
            if (tunerEnabled) add(Stage.TUNER_PITCH)
            if (waveformEnabled) add(Stage.WAVEFORM)
            if (triggeredRecording) add(Stage.TRIGGERED_GATE)
            add(Stage.FILE_IO)
            add(Stage.RENDERING)
        }

        companion object {
            fun fromConfig(cfg: AnalysisConfig): Settings = Settings(
                analysisMode = cfg.analysisMode,
                cqtBinsPerOctave = cfg.cqtBinsPerOctave,
                sampleRate = cfg.sampleRate,
                fftSize = cfg.fftSize,
                window = cfg.window,
                subtractDc = cfg.subtractDc,
                intervalMs = cfg.intervalMs,
                filter = cfg.filter,
                customFilter = if (cfg.filter == FilterPreset.CUSTOM) {
                    cfg.customFilterSpec()
                } else {
                    null
                },
                spectrumAveraging = cfg.spectrumAveraging,
                micCorrectionEnabled = cfg.micCorrectionEnabled && cfg.micCorrectionCsv != null,
                weightingEnabled = cfg.showWeighting,
                tunerEnabled = cfg.showTuner || cfg.tunerMode,
                waveformEnabled = cfg.showScope,
                triggeredRecording = cfg.triggeredRecording,
            )
        }
    }

    data class Spec(
        val analysisMode: AnalysisMode,
        val fftSize: Int,
        val intervalMs: Int,
    )

    data class Case(
        val analysisMode: AnalysisMode,
        val sampleRate: Int,
        val fftSize: Int,
        val window: WindowFunction,
        val subtractDc: Boolean,
        /** Requested update interval; the effective hop may be shorter. */
        val intervalMs: Int,
        val hopSamples: Int,
        val effectiveIntervalMs: Double,
        val updatesPerSecond: Double,
        /** FFT bin spacing and frame duration; null for band analyzers. */
        val binSpacingHz: Double?,
        val frameDurationMs: Double?,
        val backend: FftBackend,
        val averageMs: Double,
        val budgetMs: Double,
        val loadPercent: Int,
        val selected: Boolean,
    )

    data class Result(
        val settings: Settings,
        val cases: List<Case>,
    ) {
        val sampleRate: Int
            get() = settings.sampleRate
        val omittedStages: List<Stage>
            get() = settings.omittedStages()
    }

    private val representativeSpecs = listOf(
        Spec(AnalysisMode.FFT, 4096, 25),
        Spec(AnalysisMode.FFT, 8192, 10),
        Spec(AnalysisMode.FFT, 16384, 25),
        Spec(AnalysisMode.FFT, 32768, 25),
        Spec(AnalysisMode.FFT, 32768, 10),
        Spec(AnalysisMode.THIRD_OCTAVE, 4096, 10),
        Spec(AnalysisMode.CQT, 4096, 25),
        Spec(AnalysisMode.CQT, 4096, 10),
    )

    fun requestedHop(sampleRate: Int, intervalMs: Int): Int =
        (sampleRate.toLong() * intervalMs / 1000L).toInt()

    fun effectiveHop(sampleRate: Int, fftSize: Int, intervalMs: Int): Int =
        requestedHop(sampleRate, intervalMs).coerceIn(64, fftSize)

    fun effectiveIntervalMs(sampleRate: Int, hopSamples: Int): Double =
        hopSamples * 1000.0 / sampleRate

    fun updatesPerSecond(sampleRate: Int, hopSamples: Int): Double =
        sampleRate.toDouble() / hopSamples

    fun binSpacingHz(sampleRate: Int, fftSize: Int): Double =
        sampleRate.toDouble() / fftSize

    fun frameDurationMs(sampleRate: Int, fftSize: Int): Double =
        fftSize * 1000.0 / sampleRate

    fun budgetFractionPercent(averageMs: Double, budgetMs: Double): Double =
        if (budgetMs > 0.0) averageMs / budgetMs * 100.0 else 0.0

    fun loadPercent(averageMs: Double, budgetMs: Double): Int =
        budgetFractionPercent(averageMs, budgetMs).roundToInt().coerceIn(0, 999)

    fun backendFor(analysisMode: AnalysisMode, engine: FftEngine?): FftBackend = when {
        analysisMode != AnalysisMode.FFT -> FftBackend.NONE
        engine is NativeFft -> FftBackend.NATIVE
        else -> FftBackend.JVM
    }

    /** The selected case first, then the representative cases, with duplicates removed. */
    fun plan(settings: Settings): List<Spec> {
        val selected = Spec(settings.analysisMode, settings.fftSize, settings.intervalMs)
        return (listOf(selected) + representativeSpecs).distinct()
    }

    /** Builds the reported case for [spec] using the effective timing of [settings]. */
    fun caseFor(
        settings: Settings,
        spec: Spec,
        selected: Boolean,
        backend: FftBackend,
        averageMs: Double,
    ): Case {
        val hop = effectiveHop(settings.sampleRate, spec.fftSize, spec.intervalMs)
        val budgetMs = effectiveIntervalMs(settings.sampleRate, hop)
        val isFft = spec.analysisMode == AnalysisMode.FFT
        return Case(
            analysisMode = spec.analysisMode,
            sampleRate = settings.sampleRate,
            fftSize = spec.fftSize,
            window = settings.window,
            subtractDc = settings.subtractDc,
            intervalMs = spec.intervalMs,
            hopSamples = hop,
            effectiveIntervalMs = budgetMs,
            updatesPerSecond = updatesPerSecond(settings.sampleRate, hop),
            binSpacingHz = if (isFft) binSpacingHz(settings.sampleRate, spec.fftSize) else null,
            frameDurationMs = if (isFft) frameDurationMs(settings.sampleRate, spec.fftSize) else null,
            backend = backend,
            averageMs = averageMs,
            budgetMs = budgetMs,
            loadPercent = loadPercent(averageMs, budgetMs),
            selected = selected,
        )
    }

    fun run(
        settings: Settings,
        isCancelled: () -> Boolean = { false },
        createEngine: (Int) -> FftEngine? = { size ->
            runCatching { NativeFft.create(size) }.getOrNull()
        },
    ): Result {
        val cases = plan(settings).mapIndexed { index, spec ->
            ensureNotCancelled(isCancelled)
            measure(
                settings = settings,
                spec = spec,
                selected = index == 0,
                isCancelled = isCancelled,
                createEngine = createEngine,
            )
        }
        return Result(settings = settings, cases = cases)
    }

    private fun ensureNotCancelled(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw InterruptedException("Benchmark cancelled")
        }
    }

    private fun measure(
        settings: Settings,
        spec: Spec,
        selected: Boolean,
        isCancelled: () -> Boolean,
        createEngine: (Int) -> FftEngine?,
    ): Case {
        val sampleRate = settings.sampleRate
        val hop = effectiveHop(sampleRate, spec.fftSize, spec.intervalMs)
        val isFft = spec.analysisMode == AnalysisMode.FFT
        var engine: FftEngine? = null
        var spectrumAnalyzer: SpectrumAnalyzer? = null
        var bandAnalyzer: BandSpectrumAnalyzer? = null
        try {
            if (isFft) {
                engine = runCatching { createEngine(spec.fftSize) }.getOrNull()
                spectrumAnalyzer = SpectrumAnalyzer(
                    sampleRate = sampleRate,
                    fftSize = spec.fftSize,
                    window = settings.window,
                    subtractDc = settings.subtractDc,
                    fftEngine = engine,
                )
            } else {
                bandAnalyzer = when (spec.analysisMode) {
                    AnalysisMode.FFT -> null
                    AnalysisMode.THIRD_OCTAVE -> ThirdOctave.create(sampleRate)
                    AnalysisMode.CQT -> ConstantQ.create(
                        sampleRate,
                        binsPerOctave = settings.cqtBinsPerOctave,
                    )
                }
            }
            val backend = backendFor(spec.analysisMode, engine)
            val hopSignal = signal(hop, sampleRate, seed = 1)
            val ring = if (spectrumAnalyzer != null) {
                signal(spec.fftSize, sampleRate, seed = 2)
            } else {
                null
            }
            val level = LevelStats()
            val loudness = LoudnessMeter(sampleRate)

            fun iteration(index: Int) {
                if (spectrumAnalyzer != null && ring != null) {
                    if (spec.fftSize > hop) {
                        System.arraycopy(ring, hop, ring, 0, spec.fftSize - hop)
                    }
                    System.arraycopy(hopSignal, 0, ring, spec.fftSize - hop, hop)
                    spectrumAnalyzer.analyze(ring, index.toLong())
                } else {
                    bandAnalyzer!!.analyze(hopSignal, 0, hop, index.toLong())
                }
                level.addNormalized(hopSignal)
                level.takeSnapshot()
                loudness.add(hopSignal)
            }

            repeat(3) {
                ensureNotCancelled(isCancelled)
                iteration(it)
            }
            var iterations = 0
            var totalNs = 0L
            val startNs = System.nanoTime()
            while (iterations < 5 || System.nanoTime() - startNs < 250_000_000L) {
                ensureNotCancelled(isCancelled)
                val t0 = System.nanoTime()
                iteration(iterations)
                totalNs += System.nanoTime() - t0
                iterations++
                if (iterations >= 2000) break
            }
            val averageMs = totalNs / 1_000_000.0 / iterations
            return caseFor(settings, spec, selected, backend, averageMs)
        } finally {
            if (spectrumAnalyzer != null) {
                runCatching { spectrumAnalyzer.close() }
            } else if (engine != null) {
                runCatching { engine.close() }
            }
            if (bandAnalyzer != null) {
                runCatching { bandAnalyzer.close() }
            }
        }
    }

    private fun signal(size: Int, sampleRate: Int, seed: Int): FloatArray {
        var state = seed * 1103515245 + 12345
        return FloatArray(size) { i ->
            state = state * 1664525 + 1013904223
            val noise = ((state ushr 16) and 0x7fff) / 32768f - 0.5f
            val t = i.toDouble() / sampleRate
            (0.20 * sin(2.0 * PI * 1000.0 * t) +
                0.05 * sin(2.0 * PI * 2000.0 * t) +
                0.02 * cos(2.0 * PI * 500.0 * t) +
                0.01 * noise).toFloat()
        }
    }
}
