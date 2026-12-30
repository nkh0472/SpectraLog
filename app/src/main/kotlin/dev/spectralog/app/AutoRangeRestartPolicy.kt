package dev.spectralog.app

/** What a capture (re)start does to the automatic dB range state. */
internal enum class AutoRangeRestart {
    /** Keep the range, statistics, damping progress and the adjusting hint. */
    KEEP,

    /** Keep the displayed range but refit fresh statistics (view recreation). */
    HOLD_RANGE_RESET_STATS,

    /** Reset to the default range and restart warm-up and damping. */
    RESET,
}

/**
 * Decides how [MainActivity.beginCapture] touches the automatic dB range.
 *
 * The range and its 10 s damping window are display state of the same capture,
 * so a restart that keeps the capture history key (a pure recording start/stop,
 * pause/resume or a recording-toggle permission grant) keeps the range, its
 * damping progress and the "auto range adjusting" hint state untouched. Only a
 * restart whose analyzer settings change the frequency grid (`!sameCaptureGrid`)
 * resets the range, matching the waterfall history rule in
 * [CaptureWaterfallPolicy]. Returning to the foreground with unchanged settings
 * ([keepDisplayRange]) keeps the displayed range but refits its statistics.
 */
internal object AutoRangeRestartPolicy {
    fun forBeginCapture(keepDisplayRange: Boolean, sameCaptureGrid: Boolean): AutoRangeRestart = when {
        keepDisplayRange -> AutoRangeRestart.HOLD_RANGE_RESET_STATS
        sameCaptureGrid -> AutoRangeRestart.KEEP
        else -> AutoRangeRestart.RESET
    }
}
