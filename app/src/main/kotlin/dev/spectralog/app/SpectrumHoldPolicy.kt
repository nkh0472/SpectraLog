package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.FrequencyGrid
import dev.spectralog.core.dsp.SpectrumFrame

/**
 * Identity of the analyzer output a max-hold history belongs to: the analysis
 * mode and the actual frequency grid of the frames (the uniform FFT bin layout,
 * or the band centres of 1/3-octave and CQT analyses).
 *
 * The grid is part of the identity because the same display axis can be filled
 * with very different band envelopes: CQT at 24 and 12 bins per octave, or
 * band analyses at another sample rate, produce different centre frequencies
 * (or band counts) while the [DisplayMap] stays identical. Session frames carry
 * that grid in their provenance; frames without provenance (synthetic inputs,
 * tests) fall back to deriving it from the frame itself.
 *
 * The CQT A4 reference and the display dB range are deliberately not part of
 * the key: they relabel the note-name axis or rescale the view without
 * changing the frequency grid, so the hold is kept.
 */
internal data class SpectrumHoldKey(
    val analysisMode: AnalysisMode,
    val grid: FrequencyGrid,
) {
    companion object {
        fun of(frame: SpectrumFrame): SpectrumHoldKey =
            SpectrumHoldKey(frame.analysisMode, frame.provenance?.grid ?: FrequencyGrid.of(frame))
    }
}

/**
 * A copy of the spectrum's max-hold history that can be carried over to a new
 * view instance (for example when the activity is recreated while the system
 * file picker is in front). [widthPx] is the view width the columns were
 * measured for, so a different width restarts the history instead of
 * stretching it across the new axis. [owner] is the analyzer that produced the
 * frames the columns were accumulated from: a 1/3-octave band envelope and an
 * FFT or CQT frame share the same [DisplayMap] but not the frequency grid or
 * bandwidth they describe, and neither do two CQT bin-per-octave settings or
 * two sample rates.
 */
internal class SpectrumHoldSnapshot(
    val widthPx: Int,
    val map: DisplayMap,
    val owner: SpectrumHoldKey,
    val maxHold: FloatArray,
    val lastHoldFrameMs: Long,
)

/**
 * Decides when the spectrum keeps or drops its max-hold history.
 *
 * The history is tied to the frequency mapping it was recorded against and to
 * the number of columns it is stored for. A dB range change (including
 * automatic range tracking) and a frame that merely continues the same capture
 * never clear it. It is also tied to the analysis mode of the frames it was
 * accumulated from: switching between FFT, 1/3-octave bands and CQT changes the
 * frequency grid and bandwidth even when the display axis does not move, so the
 * red max-hold trace is restarted instead of mixing two analyzers' envelopes.
 * Beyond the mode, the actual frequency grid of the frames is part of that
 * ownership: changing the CQT bins per octave, the FFT size or the sample rate
 * changes the bin/band centres the trace is sampled from, so the history is
 * restarted for a grid change while the same grid keeps it.
 * The CQT A4 reference only relabels the note-name axis and keeps the hold.
 */
internal object SpectrumHoldPolicy {
    /** Horizontal pixel step the trace is reduced by before taking the running maximum. */
    const val PIXEL_STEP = 2

    /** Number of max-hold columns a view of [widthPx] pixels uses. */
    fun columnsForWidth(widthPx: Int, pixelStep: Int = PIXEL_STEP): Int {
        if (widthPx <= 0 || pixelStep <= 0) return 0
        return (widthPx + pixelStep - 1) / pixelStep
    }

    /**
     * True when a stored hold can no longer be drawn against [map] and a view
     * with [viewColumns] columns and must be restarted.
     */
    fun resetsHold(holdMap: DisplayMap?, map: DisplayMap, holdColumns: Int, viewColumns: Int): Boolean {
        if (holdMap == null) return true
        if (holdMap.logScale != map.logScale) return true
        if (holdMap.minHz != map.minHz || holdMap.maxHz != map.maxHz) return true
        return holdColumns != viewColumns
    }

    /**
     * Ownership-aware variant of [resetsHold]: the frame drawn now was produced
     * by [frameKey], so a history accumulated from frames with another analysis
     * mode or another frequency grid (or one that has no recorded owner yet)
     * cannot be continued.
     */
    fun resetsHold(
        holdMap: DisplayMap?,
        map: DisplayMap,
        holdColumns: Int,
        viewColumns: Int,
        holdOwner: SpectrumHoldKey?,
        frameKey: SpectrumHoldKey,
    ): Boolean {
        if (holdMap == null || holdOwner != frameKey) return true
        return resetsHold(holdMap, map, holdColumns, viewColumns)
    }

    /**
     * Whether a history carried over from a previous view instance can be
     * reused for [map] at a view width of [widthPx] for the frame drawn now
     * ([frameKey], defaulting to the snapshot's own analyzer).
     */
    fun canRestore(
        snapshot: SpectrumHoldSnapshot,
        map: DisplayMap,
        widthPx: Int,
        pixelStep: Int = PIXEL_STEP,
        frameKey: SpectrumHoldKey = snapshot.owner,
    ): Boolean {
        if (snapshot.widthPx != widthPx) return false
        val columns = columnsForWidth(widthPx, pixelStep)
        if (columns <= 0 || snapshot.maxHold.size != columns) return false
        return !resetsHold(
            snapshot.map,
            map,
            snapshot.maxHold.size,
            columns,
            holdOwner = snapshot.owner,
            frameKey = frameKey,
        )
    }

    /**
     * Whether a capture restarted because the activity returned to the
     * foreground keeps the displayed range. Only analyzer settings changed
     * while the app was in the background reset it (and with it the max-hold
     * history recorded against that range).
     */
    fun keepsDisplayRangeOnResume(settingsChanged: Boolean): Boolean = !settingsChanged
}

/**
 * Display-only state carried from a destroyed activity instance to the next
 * one in the same process.
 *
 * The system file picker (SAF) runs in front of the main activity, and while it
 * does the activity may be recreated from its saved state. The exported CSV
 * already survives that through [MainActivity.onSaveInstanceState], but the
 * live display state (zoom/pan, max-hold history, waterfall rows, and the
 * capture-history key that decides whether a restarted capture may continue
 * the retained waterfall) would otherwise be rebuilt from scratch and the
 * user's history would disappear. This handoff keeps them across the
 * recreation without persisting them beyond the process.
 */
internal class DisplayStateHandoff(
    val viewMap: DisplayMap?,
    val hold: SpectrumHoldSnapshot?,
    val waterfall: Any?,
    val captureHistoryKey: CaptureHistoryKey?,
)

/** Single-slot store for the [DisplayStateHandoff]; consumed at most once. */
internal object DisplayStateHandoffStore {
    private var pending: DisplayStateHandoff? = null

    fun store(state: DisplayStateHandoff) {
        pending = state
    }

    /** Returns the pending handoff and clears it so it is adopted at most once. */
    fun take(): DisplayStateHandoff? {
        val state = pending
        pending = null
        return state
    }

    fun clear() {
        pending = null
    }
}
