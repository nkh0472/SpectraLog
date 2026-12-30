package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SpectrumAveraging

/**
 * Identity of the analysis history that a waterfall row belongs to.
 *
 * Mirrors [QuickParamsRetention]'s decisions: FFT size, window function and
 * hop interval change only how a frame is sampled and keep the waterfall
 * history, while everything that changes what the frequency/time bins mean
 * (mode, sample rate, filter design, input source, DC removal, averaging,
 * mic correction) starts a new history. Recording-only settings (codec,
 * record-only path, triggered/gated capture, segment policy) do not change
 * the analysed frames and are deliberately excluded.
 */
internal data class CaptureHistoryKey(
    val analysisMode: AnalysisMode,
    val sampleRate: Int,
    val source: Int,
    val inputChannel: InputChannel,
    val inputDeviceId: Int,
    val subtractDc: Boolean,
    val filter: FilterPreset,
    /** Effective custom design, present only while [filter] is CUSTOM. */
    val customFilter: BiquadSpec?,
    val useTestSignal: Boolean,
    val spectrumAveraging: SpectrumAveraging,
    val spectrumAverageFrames: Int,
    val spectrumAverageTauMs: Int,
    /** Active correction curve, present only while mic correction is enabled. */
    val micCorrectionCsv: String?,
    /** Tuner mode has no waterfall and switches away from the spectrum path. */
    val tunerMode: Boolean,
)

/**
 * Pure policy for deciding whether starting/restarting capture must switch to
 * another waterfall history. Pausing/resuming monitoring or stopping and
 * restarting a recording with the same configuration and source keeps the
 * existing rows; a configuration that invalidates the meaning of the history
 * (or a replay session, represented by a null previous key) must not keep
 * showing them: MainActivity parks the outgoing rows under their key
 * ([WaterfallHistoryCache]) and restores them when the user switches back.
 */
internal object CaptureWaterfallPolicy {
    /** Key for a live capture with [config]; null stands for "no history". */
    fun key(config: AnalysisConfig): CaptureHistoryKey = CaptureHistoryKey(
        analysisMode = config.analysisMode,
        sampleRate = config.sampleRate,
        source = config.source,
        inputChannel = config.inputChannel,
        inputDeviceId = config.inputDeviceId,
        subtractDc = config.subtractDc,
        filter = config.filter,
        customFilter = if (config.filter == FilterPreset.CUSTOM) {
            config.customFilterSpec()
        } else {
            null
        },
        useTestSignal = config.useTestSignal,
        spectrumAveraging = config.spectrumAveraging,
        spectrumAverageFrames = config.spectrumAverageFrames,
        spectrumAverageTauMs = config.spectrumAverageTauMs,
        micCorrectionCsv = if (config.micCorrectionEnabled) config.micCorrectionCsv else null,
        tunerMode = config.tunerMode,
    )

    /**
     * True when capture start/restart must clear the waterfall: no previous
     * live history (first start, replay) or a history-invalidating change.
     */
    fun shouldClear(previous: CaptureHistoryKey?, next: CaptureHistoryKey): Boolean =
        previous != next
}
