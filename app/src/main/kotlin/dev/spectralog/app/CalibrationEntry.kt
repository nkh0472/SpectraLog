package dev.spectralog.app

/**
 * Pure policy for the calibration deep link opened from the onboarding tour.
 */
internal object CalibrationEntry {
    /**
     * The tour launches Settings while MainActivity may still be running live
     * monitoring, before this activity's onStop() can stop it. Plain live
     * monitoring must be stopped first so the frequency-response wizard does not
     * see an active session; recording and file playback keep running and are
     * still rejected by the wizard's own guards.
     */
    fun shouldStopLiveMonitoring(
        capturing: Boolean,
        recording: Boolean,
        replaying: Boolean,
    ): Boolean = capturing && !recording && !replaying
}
