package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.format.SplgAnalysisComparison
import dev.spectralog.core.format.SplgAnalysisComparisonRow
import dev.spectralog.core.format.SplgAnalysisMetadata

/**
 * Derives the analysis metadata actually used by a capture from the worker's
 * effective configuration. Nothing here reads device identifiers, file paths or
 * the microphone-correction curve contents.
 */
object CaptureMetadata {
    /**
     * @param recordOnly the worker's effective record-only flag
     *   (`cfg.recordOnly && recording`).
     * @param saveCsv the worker's effective CSV flag. Record-only with CSV runs
     *   the sparse FFT; record-only without CSV runs no spectrum analysis.
     */
    fun analysis(
        config: AnalysisConfig,
        recordOnly: Boolean,
        saveCsv: Boolean,
    ): SplgAnalysisMetadata {
        val hop = AnalysisContext.effectiveHop(
            sampleRate = config.sampleRate,
            intervalMs = config.intervalMs,
            fftSize = config.fftSize,
        )
        if (recordOnly) {
            if (!saveCsv) {
                return SplgAnalysisMetadata(
                    mode = SplgAnalysisMetadata.MODE_RECORD_ONLY,
                    hop = hop,
                )
            }
            return SplgAnalysisMetadata(
                mode = SplgAnalysisMetadata.MODE_FFT_RECORD_ONLY_SPARSE,
                fftSize = config.fftSize,
                window = config.window.name,
                hop = hop,
                dcRemoval = config.subtractDc,
                filterPreset = config.filterMetadataValue(),
                averaging = config.spectrumAveraging.name,
            )
        }
        val fft = config.analysisMode == AnalysisMode.FFT
        val mode = when (config.analysisMode) {
            AnalysisMode.FFT -> SplgAnalysisMetadata.MODE_FFT
            AnalysisMode.THIRD_OCTAVE -> SplgAnalysisMetadata.MODE_THIRD_OCTAVE
            AnalysisMode.CQT -> SplgAnalysisMetadata.MODE_CQT
        }
        return SplgAnalysisMetadata(
            mode = mode,
            fftSize = if (fft) config.fftSize else 0,
            window = if (fft) config.window.name else "",
            hop = hop,
            dcRemoval = if (fft) config.subtractDc else false,
            filterPreset = config.filterMetadataValue(),
            averaging = config.spectrumAveraging.name,
        )
    }

    /**
     * Analysis metadata a new capture would record with the current
     * preferences. The output plan mirrors the worker's effective flags.
     */
    fun currentAnalysis(config: AnalysisConfig): SplgAnalysisMetadata {
        val plan = CaptureOutputPlan.of(config, recording = true)
        return analysis(
            config = config,
            recordOnly = plan.recordOnly,
            saveCsv = plan.saveCsv,
        )
    }

    /**
     * Read-only comparison between [recorded] metadata and the current
     * preferences. Never writes files or applies preferences.
     */
    fun compare(
        recorded: SplgAnalysisMetadata?,
        config: AnalysisConfig,
    ): List<SplgAnalysisComparisonRow> =
        SplgAnalysisComparison.compare(recorded, currentAnalysis(config))
}
