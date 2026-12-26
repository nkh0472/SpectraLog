package dev.spectralog.app

import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.SignalFilter
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumAverager
import dev.spectralog.core.dsp.SpectrumFrame

/**
 * Per-hop analysis work for record-only capture.
 *
 * SPLG-only record-only capture has no analysis consumer, so no filter, ring,
 * FFT analyzer or averager is created and [processHop] / [analyze] are no-ops.
 * When CSV statistics are enabled the same filter chain and analysis window as
 * the full path are kept: the filter advances and the ring shifts on every
 * hop, while an FFT frame is produced only when a CSV row is due.
 */
internal class RecordOnlyAnalysis(
    private val cfg: AnalysisConfig,
    private val rate: Int,
    saveStats: Boolean,
    private val createFilter: () -> SignalFilter = { cfg.filter.create(rate) },
    private val createAnalyzer: () -> SpectrumAnalyzer,
    private val micCorrection: () -> MicCorrectionCurve?,
) {
    private val ring: FloatArray?
    private val filter: SignalFilter?
    private val analyzer: SpectrumAnalyzer?
    private val averager: SpectrumAverager?

    /** True when CSV rows need the filter, ring and FFT path. */
    val hasStatistics: Boolean = saveStats

    /** Total samples shifted into the analysis ring so far. */
    var ringSamples: Long = 0L
        private set

    init {
        if (saveStats) {
            ring = FloatArray(cfg.fftSize)
            filter = createFilter()
            analyzer = createAnalyzer()
            averager = SpectrumAverager(
                mode = cfg.spectrumAveraging,
                frames = cfg.spectrumAverageFrames,
                timeConstantMs = cfg.spectrumAverageTauMs.toFloat(),
            )
        } else {
            ring = null
            filter = null
            analyzer = null
            averager = null
        }
    }

    /** Advances filter and ring state for one hop before a due CSV row is written. */
    fun processHop(samples: FloatArray, count: Int) {
        if (!hasStatistics) return
        filter!!.process(samples, 0, count)
        ringSamples += count
        ring!!.shiftAppend(samples, count)
    }

    /** Returns the sparse FFT frame for a due CSV row, or null before a full window. */
    fun analyze(nowMs: Long): SpectrumFrame? {
        if (!hasStatistics || ringSamples < cfg.fftSize) return null
        val frame = averager!!.process(analyzer!!.analyze(ring!!, nowMs))
        return micCorrection()?.apply(frame) ?: frame
    }

    fun close() {
        runCatching { analyzer?.close() }
    }
}
