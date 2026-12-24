package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.LevelStats
import dev.spectralog.core.dsp.LoudnessMeter
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.ThirdOctave
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.fft.NativeFft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Measures the per-hop analysis cost of representative high-load settings.
 * The benchmark runs the same core path the capture worker uses (window, DC,
 * FFT or band filters, loudness and level accumulation) on synthetic audio;
 * it does not include file I/O or rendering.
 */
object Benchmark {
    data class Case(
        val analysisMode: AnalysisMode,
        val fftSize: Int,
        val intervalMs: Int,
        val averageMs: Double,
        val budgetMs: Double,
        val loadPercent: Int,
    )

    data class Result(
        val sampleRate: Int,
        val nativeBackend: Boolean,
        val cases: List<Case>,
    )

    private data class Spec(
        val analysisMode: AnalysisMode,
        val fftSize: Int,
        val intervalMs: Int,
    )

    private val specs = listOf(
        Spec(AnalysisMode.FFT, 4096, 25),
        Spec(AnalysisMode.FFT, 8192, 10),
        Spec(AnalysisMode.FFT, 16384, 25),
        Spec(AnalysisMode.FFT, 32768, 25),
        Spec(AnalysisMode.FFT, 32768, 10),
        Spec(AnalysisMode.THIRD_OCTAVE, 4096, 10),
        Spec(AnalysisMode.CQT, 4096, 25),
        Spec(AnalysisMode.CQT, 4096, 10),
    )

    fun run(
        sampleRate: Int = 48000,
        isCancelled: () -> Boolean = { false },
    ): Result {
        val cases = specs.map { spec ->
            measure(spec, sampleRate, isCancelled)
        }
        return Result(
            sampleRate = sampleRate,
            nativeBackend = NativeFft.isAvailable(),
            cases = cases,
        )
    }

    private fun measure(
        spec: Spec,
        sampleRate: Int,
        isCancelled: () -> Boolean,
    ): Case {
        val hop = (sampleRate.toLong() * spec.intervalMs / 1000L)
            .toInt()
            .coerceIn(64, spec.fftSize)
        val budgetMs = hop * 1000.0 / sampleRate
        val engine = if (spec.analysisMode == AnalysisMode.FFT) {
            runCatching { NativeFft.create(spec.fftSize) }.getOrNull()
        } else {
            null
        }
        val spectrumAnalyzer = if (spec.analysisMode == AnalysisMode.FFT) {
            SpectrumAnalyzer(
                sampleRate = sampleRate,
                fftSize = spec.fftSize,
                window = WindowFunction.VON_HANN,
                subtractDc = true,
                fftEngine = engine,
            )
        } else {
            null
        }
        val bandAnalyzer: BandSpectrumAnalyzer? = when (spec.analysisMode) {
            AnalysisMode.FFT -> null
            AnalysisMode.THIRD_OCTAVE -> ThirdOctave.create(sampleRate)
            AnalysisMode.CQT -> ConstantQ.create(sampleRate)
        }
        val hopSignal = signal(hop, sampleRate, seed = 1)
        val ring = if (spectrumAnalyzer != null) signal(spec.fftSize, sampleRate, seed = 2) else null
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

        try {
            repeat(3) { iteration(it) }
            var iterations = 0
            var totalNs = 0L
            val startNs = System.nanoTime()
            while (iterations < 5 || System.nanoTime() - startNs < 250_000_000L) {
                if (isCancelled() || Thread.currentThread().isInterrupted) {
                    throw InterruptedException("Benchmark cancelled")
                }
                val t0 = System.nanoTime()
                iteration(iterations)
                totalNs += System.nanoTime() - t0
                iterations++
                if (iterations >= 2000) break
            }
            val averageMs = totalNs / 1_000_000.0 / iterations
            val load = (averageMs / budgetMs * 100.0).roundToInt().coerceIn(0, 999)
            return Case(
                analysisMode = spec.analysisMode,
                fftSize = spec.fftSize,
                intervalMs = spec.intervalMs,
                averageMs = averageMs,
                budgetMs = budgetMs,
                loadPercent = load,
            )
        } finally {
            spectrumAnalyzer?.close()
            bandAnalyzer?.close()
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
