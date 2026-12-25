package dev.spectralog.app

/**
 * Trigger gate phase published by the capture worker. The gate itself lives in
 * the worker thread, so only discrete transitions are published (never a
 * per-hop poll): OFF outside triggered capture, ARMED while waiting for the
 * next crossing and WRITING_EVENT while a captured event is being written.
 */
enum class TriggerPhase { OFF, ARMED, WRITING_EVENT }

/** Session label derived from the session state and the effective recording plan. */
enum class SessionPhase {
    IDLE,
    MONITORING,
    RECORDING,
    ARMED,
    WRITING_EVENT,
    RECORD_ONLY,
    REPLAYING,
    ERROR,
}

/** Why a recording request cannot be honoured. */
enum class OutputValidation { OK, NO_OUTPUTS, TRIGGER_REQUIRES_SPLG }

/** Foreground notification label derived from the session state. */
enum class NotificationKind {
    LISTENING,
    RECORDING,
    RECORD_ONLY,
    ARMED,
    WRITING_EVENT,
    ANALYSIS,
    ERROR,
}

/**
 * Effective output plan for a capture request, mirroring the worker in
 * [AnalysisSession.runCapture]:
 *  - triggered recording writes SPLG only and suppresses the CSV;
 *  - triggered recording requires Save capture;
 *  - record-only with CSV uses sparse FFT sampling (one FFT per CSV row);
 *  - segmentation and retention apply only to non-triggered SPLG.
 */
data class CaptureOutputPlan(
    val recording: Boolean,
    val saveSplg: Boolean,
    val saveCsv: Boolean,
    val triggered: Boolean,
    val recordOnly: Boolean,
    val sparseFftSampling: Boolean,
    val segmentLimitsEnabled: Boolean,
    val keepSegments: Int,
    val triggerWithoutSplg: Boolean,
    val anyOutput: Boolean,
) {
    companion object {
        fun of(config: AnalysisConfig, recording: Boolean): CaptureOutputPlan {
            val effectiveRecording = recording && !config.tunerMode
            val saveSplg = effectiveRecording && config.saveCapture
            val triggered = effectiveRecording && config.triggeredRecording
            val triggerWithoutSplg = triggered && !saveSplg
            val saveCsv = effectiveRecording && config.saveStats && !triggered
            val recordOnly = config.recordOnly && effectiveRecording
            val segmentLimitsEnabled = saveSplg && !triggered &&
                (config.segmentDurationSeconds > 0 || config.segmentMaxMegabytes > 0)
            return CaptureOutputPlan(
                recording = effectiveRecording,
                saveSplg = saveSplg,
                saveCsv = saveCsv,
                triggered = triggered,
                recordOnly = recordOnly,
                sparseFftSampling = recordOnly && saveCsv,
                segmentLimitsEnabled = segmentLimitsEnabled,
                keepSegments = config.segmentRetentionCount,
                triggerWithoutSplg = triggerWithoutSplg,
                anyOutput = saveSplg || saveCsv,
            )
        }
    }
}

/**
 * Android-free state/reporting derivation shared by the main screen, Settings,
 * the foreground notification, the capture worker's validation and unit tests.
 */
object SessionStatusModel {
    /** PackageManager.PERMISSION_GRANTED; kept as a constant so this stays JVM-testable. */
    const val PERMISSION_GRANTED = 0

    fun validateRecordingConfig(config: AnalysisConfig): OutputValidation = when {
        // Tuner mode never records, so output/trigger settings cannot block it.
        config.tunerMode -> OutputValidation.OK
        config.triggeredRecording && !config.saveCapture ->
            OutputValidation.TRIGGER_REQUIRES_SPLG
        !config.saveCapture && !config.saveStats -> OutputValidation.NO_OUTPUTS
        else -> OutputValidation.OK
    }

    fun phase(
        state: AnalysisSession.State,
        recording: Boolean,
        triggerPhase: TriggerPhase,
        config: AnalysisConfig,
    ): SessionPhase = when (state) {
        AnalysisSession.State.ERROR -> SessionPhase.ERROR
        AnalysisSession.State.REPLAYING -> SessionPhase.REPLAYING
        AnalysisSession.State.IDLE -> SessionPhase.IDLE
        AnalysisSession.State.CAPTURING -> when {
            !recording -> SessionPhase.MONITORING
            // Triggered recording without Save capture cannot start; surface it
            // as an error rather than claiming a recording/reporting state.
            config.triggeredRecording && !config.saveCapture -> SessionPhase.ERROR
            config.triggeredRecording ->
                if (triggerPhase == TriggerPhase.WRITING_EVENT) {
                    SessionPhase.WRITING_EVENT
                } else {
                    SessionPhase.ARMED
                }
            config.recordOnly -> SessionPhase.RECORD_ONLY
            else -> SessionPhase.RECORDING
        }
    }

    fun notificationKind(
        state: AnalysisSession.State,
        recording: Boolean,
        triggerPhase: TriggerPhase,
        config: AnalysisConfig,
    ): NotificationKind = when (state) {
        AnalysisSession.State.ERROR -> NotificationKind.ERROR
        AnalysisSession.State.REPLAYING -> NotificationKind.ANALYSIS
        AnalysisSession.State.IDLE -> NotificationKind.LISTENING
        AnalysisSession.State.CAPTURING ->
            when (phase(state, recording, triggerPhase, config)) {
                SessionPhase.ERROR -> NotificationKind.ERROR
                SessionPhase.ARMED -> NotificationKind.ARMED
                SessionPhase.WRITING_EVENT -> NotificationKind.WRITING_EVENT
                SessionPhase.RECORD_ONLY -> NotificationKind.RECORD_ONLY
                SessionPhase.RECORDING -> NotificationKind.RECORDING
                else -> NotificationKind.LISTENING
            }
    }

    /**
     * A denial of POST_NOTIFICATIONS must never block live monitoring or
     * recording. The audio permission is granted when it was not part of the
     * request (already granted) or when its own grant result is GRANTED.
     */
    fun audioPermissionGranted(
        permissions: Array<String>,
        grantResults: IntArray,
        audioPermission: String,
    ): Boolean {
        val index = permissions.indexOf(audioPermission)
        if (index < 0) return true
        return grantResults.getOrElse(index) { -1 } == PERMISSION_GRANTED
    }
}
