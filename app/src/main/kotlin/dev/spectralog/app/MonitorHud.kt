package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumPeak
import java.util.Locale

/**
 * Structured rows of the compact monitoring HUD (bottom status table).
 * Pure state logic so row visibility can be verified without Android views.
 */
internal enum class HudRowKey {
    STATUS,
    DETAIL,
    VALIDATION,
    OUTPUTS,
    NOTE,
    PARAMS,
    HISTORY,
    RMS,
    PEAK,
    CURSOR,
    SIGNALS_HEADER,
    SIGNAL,
    BASELINE,
    SPL_OFFSET,
    LOUDNESS,
    WEIGHTING,
    LEQ,
    CREST,
    PERCENTILES,
    SLOT,
}

internal data class HudInput(
    val tunerMode: Boolean = false,
    val paused: Boolean = false,
    val capturing: Boolean = false,
    val recording: Boolean = false,
    val replaying: Boolean = false,
    val hasStatus: Boolean = false,
    val hasDetail: Boolean = false,
    val error: Boolean = false,
    val hasValidation: Boolean = false,
    val recordOnlyRecording: Boolean = false,
    val hasLevel: Boolean = false,
    val hasCursor: Boolean = false,
    val otherSignalCount: Int = 0,
    val hasBaseline: Boolean = false,
    val showSplOffset: Boolean = false,
    val showLoudness: Boolean = false,
    val showWeighting: Boolean = false,
    val showHistory: Boolean = true,
    val showAdvancedStats: Boolean = false,
)

internal object MonitorHud {
    const val MAX_OTHER_SIGNALS = 3

    /** Pause only applies to plain live monitoring (not recording/replay/tuner). */
    fun isEffectivelyPaused(input: HudInput): Boolean =
        MonitorPause.isEffectivelyPaused(
            paused = input.paused,
            tunerMode = input.tunerMode,
            recording = input.recording,
            replaying = input.replaying,
        )

    /** Live monitoring: capturing, not recording, not effectively paused, not tuner. */
    fun isLiveMonitoring(input: HudInput): Boolean =
        !input.tunerMode && !isEffectivelyPaused(input) && input.capturing && !input.recording

    /**
     * Slot context is a configuration aid, not a live statistic: hide it
     * while live capture is running, show it while recording, replaying,
     * paused, idle and in error states.
     */
    fun showSlot(input: HudInput): Boolean =
        !input.tunerMode && !(input.capturing && !input.recording)

    fun visibleRows(input: HudInput): List<HudRowKey> {
        val rows = ArrayList<HudRowKey>()
        // The status row is useful while a recording is actually active (it
        // names the phase: Recording, Armed, Writing event, Record only) and
        // for errors in any state. Live monitoring, replay, paused and idle
        // keep only the signal table.
        val statusVisible = input.hasStatus && (input.recording || input.error)
        if (statusVisible) rows.add(HudRowKey.STATUS)
        if (input.tunerMode) return rows
        if (input.hasDetail && (input.recording || input.error)) rows.add(HudRowKey.DETAIL)
        if (input.hasValidation) rows.add(HudRowKey.VALIDATION)
        if (input.recording || input.replaying) rows.add(HudRowKey.OUTPUTS)
        if (input.recordOnlyRecording) {
            rows.add(HudRowKey.NOTE)
            return rows
        }
        // The output-format row (sample rate, FFT size, window, Hz/bin) is
        // shown only while a recording is active.
        if (input.recording) rows.add(HudRowKey.PARAMS)
        // Waterfall history window, moved out of the waterfall overlay so it no
        // longer covers a separate strip of the plot.
        if (input.showHistory) rows.add(HudRowKey.HISTORY)
        if (input.hasLevel) {
            rows.add(HudRowKey.RMS)
            rows.add(HudRowKey.PEAK)
        }
        if (input.hasCursor) rows.add(HudRowKey.CURSOR)
        val other = input.otherSignalCount.coerceIn(0, MAX_OTHER_SIGNALS)
        if (other > 0) {
            rows.add(HudRowKey.SIGNALS_HEADER)
            repeat(other) { rows.add(HudRowKey.SIGNAL) }
        }
        if (input.hasBaseline) rows.add(HudRowKey.BASELINE)
        if (input.showSplOffset) rows.add(HudRowKey.SPL_OFFSET)
        if (input.showLoudness) rows.add(HudRowKey.LOUDNESS)
        if (input.showWeighting) rows.add(HudRowKey.WEIGHTING)
        if (input.showAdvancedStats) {
            rows.add(HudRowKey.LEQ)
            rows.add(HudRowKey.CREST)
            rows.add(HudRowKey.PERCENTILES)
        }
        if (showSlot(input)) rows.add(HudRowKey.SLOT)
        return rows
    }

    /** The strongest peak is shown on the divider; list the remaining peaks. */
    fun otherSignals(peaks: List<SpectrumPeak>): List<SpectrumPeak> =
        peaks.drop(1).take(MAX_OTHER_SIGNALS)

    fun otherSignalCount(totalPeaks: Int): Int = (totalPeaks - 1).coerceIn(0, MAX_OTHER_SIGNALS)

    fun signalRelativeDb(peakDb: Float, strongestDb: Float): Float = peakDb - strongestDb
}

/** Elapsed recording duration formatting for the record control. */
internal object RecordElapsed {
    fun format(elapsedMs: Long): String {
        val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}

/** Frequency/level text used by spectrum peak labels and the divider readout. */
internal object PeakLabel {
    private val scratch = ThreadLocal.withInitial { StringBuilder(32) }

    fun formatFrequency(frequencyHz: Float): String {
        val sb = scratch.get()
        sb.setLength(0)
        appendFrequency(sb, frequencyHz)
        return sb.toString()
    }

    fun formatLevel(db: Float): String {
        val sb = scratch.get()
        sb.setLength(0)
        appendLevel(sb, db)
        return sb.toString()
    }

    fun format(frequencyHz: Float, db: Float): String {
        val sb = scratch.get()
        sb.setLength(0)
        appendPeak(sb, frequencyHz, db)
        return sb.toString()
    }

    /**
     * Writes the same text as [format] into [out] without allocating the result
     * string. Returns the number of characters written, or -1 when the label
     * does not fit within [maxChars] (callers fall back to [format]).
     */
    fun writeTo(
        frequencyHz: Float,
        db: Float,
        out: CharArray,
        offset: Int,
        maxChars: Int,
    ): Int {
        val sb = scratch.get()
        sb.setLength(0)
        appendPeak(sb, frequencyHz, db)
        val length = sb.length
        if (length > maxChars) return -1
        sb.getChars(0, length, out, offset)
        return length
    }

    private fun appendPeak(sb: StringBuilder, frequencyHz: Float, db: Float) {
        appendFrequency(sb, frequencyHz)
        sb.append(' ')
        appendLevel(sb, db)
    }

    private fun appendFrequency(sb: StringBuilder, frequencyHz: Float) {
        when {
            !frequencyHz.isFinite() || frequencyHz <= 0f -> sb.append('—')
            frequencyHz >= 1000f -> {
                FixedNumberText.append(sb, frequencyHz / 1000f, 2)
                sb.append(" kHz")
            }
            else -> {
                FixedNumberText.append(sb, frequencyHz, 0)
                sb.append(" Hz")
            }
        }
    }

    private fun appendLevel(sb: StringBuilder, db: Float) {
        if (!db.isFinite()) {
            sb.append('—')
            return
        }
        FixedNumberText.append(sb, db, 1)
        sb.append(" dB")
    }
}

/** State rules for pausing live monitoring. */
internal object MonitorPause {
    /**
     * Pause intent only takes effect for plain live monitoring. While recording,
     * replaying or in tuner mode the active session keeps running and the pause
     * is restored once that activity ends.
     */
    fun isEffectivelyPaused(
        paused: Boolean,
        tunerMode: Boolean,
        recording: Boolean,
        replaying: Boolean,
    ): Boolean = paused && !tunerMode && !recording && !replaying

    /** Pausing applies to live microphone monitoring only, never recording/replay/blackout/tuner. */
    fun canPause(
        tunerMode: Boolean,
        capturing: Boolean,
        recording: Boolean,
        replaying: Boolean,
        blackout: Boolean,
    ): Boolean = !tunerMode && !replaying && capturing && !recording && !blackout

    /** Whether the pause/resume monitoring button is shown at all. */
    fun showsPauseControl(
        tunerMode: Boolean,
        replaying: Boolean,
        recording: Boolean,
        liveCapturing: Boolean,
        paused: Boolean,
    ): Boolean = !tunerMode && !replaying && !recording && (liveCapturing || paused)

    /**
     * While pause is effectively active the session is stopped, so returning
     * to the activity must not silently restart live monitoring. Tuner mode is
     * never suppressed by pause intent: entering the tuner keeps it running and
     * leaving it restores the paused state.
     */
    fun shouldAutoStartOnResume(
        tunerMode: Boolean,
        paused: Boolean,
        sessionIdle: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean =
        !isEffectivelyPaused(
            paused = paused,
            tunerMode = tunerMode,
            recording = false,
            replaying = false,
        ) && sessionIdle && !permissionRequestInFlight

    /** Frames and display work are ignored only while pause is effectively active. */
    fun frameAllowed(
        paused: Boolean,
        tunerMode: Boolean,
        recording: Boolean,
        replaying: Boolean,
        active: Boolean,
    ): Boolean = !isEffectivelyPaused(paused, tunerMode, recording, replaying) && !tunerMode && active
}
