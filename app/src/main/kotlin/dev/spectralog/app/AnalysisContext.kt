package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.FrameProvenance
import dev.spectralog.core.dsp.FrequencyGrid
import dev.spectralog.core.dsp.ProcessingIdentity
import dev.spectralog.core.dsp.ThirdOctave

/**
 * Derives the session provenance stamped on produced frames from the
 * configuration and the actual sample rate of the analysed samples.
 *
 * FFT-only identity fields are null for band modes so inactive FFT settings
 * never affect band-baseline compatibility. Callers derive the provenance once
 * per worker run and only rebuild it when a live processing input changes.
 */
object AnalysisContext {
    /** Effective hop in samples, matching the analysis session's worker loops. */
    fun effectiveHop(sampleRate: Int, intervalMs: Int, fftSize: Int): Int =
        (sampleRate.toLong() * intervalMs / 1000L).toInt().coerceIn(64, fftSize)

    fun processingIdentity(
        cfg: AnalysisConfig,
        actualSampleRate: Int,
        micCorrectionSha256: String?,
    ): ProcessingIdentity {
        val fftMode = cfg.analysisMode == AnalysisMode.FFT
        return ProcessingIdentity(
            analysisMode = cfg.analysisMode,
            sampleRate = actualSampleRate,
            fftSize = if (fftMode) cfg.fftSize else null,
            window = if (fftMode) cfg.window else null,
            subtractDc = if (fftMode) cfg.subtractDc else null,
            filter = cfg.filter,
            filterDetail = if (cfg.filter == dev.spectralog.core.dsp.FilterPreset.CUSTOM) {
                cfg.filterMetadataValue(actualSampleRate)
            } else {
                null
            },
            hopSamples = effectiveHop(actualSampleRate, cfg.intervalMs, cfg.fftSize),
            averagingMode = cfg.spectrumAveraging,
            averagingFrames = cfg.spectrumAverageFrames,
            averagingTauMs = cfg.spectrumAverageTauMs,
            micCorrectionSha256 = micCorrectionSha256,
        )
    }

    /** Frequency grid the configured analyzer produces at [actualSampleRate]. */
    fun frequencyGrid(cfg: AnalysisConfig, actualSampleRate: Int): FrequencyGrid =
        when (cfg.analysisMode) {
            AnalysisMode.FFT -> FrequencyGrid.UniformFft(
                sampleRate = actualSampleRate,
                fftSize = cfg.fftSize,
                binCount = cfg.fftSize / 2 + 1,
            )

            AnalysisMode.THIRD_OCTAVE -> FrequencyGrid.BandCentres(
                ThirdOctave.centerFrequencies(actualSampleRate),
            )

            AnalysisMode.CQT -> FrequencyGrid.BandCentres(
                ConstantQ.centerFrequencies(
                    actualSampleRate,
                    binsPerOctave = cfg.cqtBinsPerOctave,
                ),
            )
        }

    fun provenance(
        cfg: AnalysisConfig,
        actualSampleRate: Int,
        sessionToken: Long,
        micCorrectionSha256: String?,
    ): FrameProvenance = FrameProvenance(
        sessionToken = sessionToken,
        identity = processingIdentity(cfg, actualSampleRate, micCorrectionSha256),
        grid = frequencyGrid(cfg, actualSampleRate),
    )

    /** Updates only the microphone-correction identity when the live curve changes. */
    fun withMicCorrection(provenance: FrameProvenance, micCorrectionSha256: String?): FrameProvenance =
        if (provenance.identity.micCorrectionSha256 == micCorrectionSha256) {
            provenance
        } else {
            provenance.copy(
                identity = provenance.identity.copy(micCorrectionSha256 = micCorrectionSha256),
            )
        }
}
