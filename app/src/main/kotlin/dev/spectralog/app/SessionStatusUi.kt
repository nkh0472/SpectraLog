package dev.spectralog.app

import android.content.Context
import dev.spectralog.R

/** Resource-backed status text shared by the main screen, Settings and notifications. */
object SessionStatusUi {
    fun sessionPhaseLabel(context: Context, phase: SessionPhase): String = context.getString(
        when (phase) {
            SessionPhase.IDLE -> R.string.status_idle
            SessionPhase.MONITORING -> R.string.status_phase_monitoring
            SessionPhase.RECORDING -> R.string.status_phase_recording
            SessionPhase.ARMED -> R.string.status_phase_armed
            SessionPhase.WRITING_EVENT -> R.string.status_phase_writing_event
            SessionPhase.RECORD_ONLY -> R.string.status_phase_record_only
            SessionPhase.REPLAYING -> R.string.status_phase_replay_analysis
            SessionPhase.ERROR -> R.string.status_phase_error
        },
    )

    fun notificationText(context: Context, kind: NotificationKind): String = context.getString(
        when (kind) {
            NotificationKind.LISTENING -> R.string.notification_listening
            NotificationKind.RECORDING -> R.string.notification_capturing
            NotificationKind.RECORD_ONLY -> R.string.notification_record_only
            NotificationKind.ARMED -> R.string.notification_armed
            NotificationKind.WRITING_EVENT -> R.string.notification_writing_event
            NotificationKind.ANALYSIS -> R.string.notification_analyzing
            NotificationKind.ERROR -> R.string.notification_error
        },
    )

    fun validationMessage(context: Context, config: AnalysisConfig): String? =
        when (SessionStatusModel.validateRecordingConfig(config)) {
            OutputValidation.OK -> null
            OutputValidation.NO_OUTPUTS -> context.getString(R.string.recording_outputs_disabled)
            OutputValidation.TRIGGER_REQUIRES_SPLG ->
                context.getString(R.string.error_trigger_requires_capture)
        }

    /**
     * Builds the "Outputs: ..." line. [plan] should be the configured plan
     * ([CaptureOutputPlan.of] with recording=true) so it can preview what a
     * recording will write; replay is reported as analysis only.
     */
    fun outputSummary(
        context: Context,
        config: AnalysisConfig,
        plan: CaptureOutputPlan,
        phase: SessionPhase,
    ): String {
        if (phase == SessionPhase.REPLAYING) {
            return context.getString(
                R.string.status_outputs,
                context.getString(R.string.outputs_analysis_only),
            )
        }
        val parts = ArrayList<String>()
        if (plan.triggerWithoutSplg) {
            parts += context.getString(R.string.outputs_trigger_invalid)
        } else {
            val outputs = when {
                plan.triggered -> R.string.outputs_triggered
                plan.saveSplg && plan.saveCsv -> R.string.outputs_splg_csv
                plan.saveSplg -> R.string.outputs_splg_only
                plan.saveCsv -> R.string.outputs_csv_only
                else -> R.string.outputs_none
            }
            parts += context.getString(outputs)
        }
        if (plan.recordOnly) parts += context.getString(R.string.outputs_record_only)
        if (plan.sparseFftSampling) parts += context.getString(R.string.outputs_sparse_fft)
        if (plan.saveSplg) {
            parts += when {
                plan.triggered -> context.getString(R.string.outputs_retention_triggered)
                plan.segmentLimitsEnabled && plan.keepSegments > 0 ->
                    context.getString(R.string.outputs_retention_keep, plan.keepSegments)
                plan.segmentLimitsEnabled -> context.getString(R.string.outputs_retention_all)
                else -> context.getString(R.string.outputs_no_segmentation)
            }
        }
        if (phase == SessionPhase.IDLE || phase == SessionPhase.MONITORING) {
            parts += context.getString(R.string.outputs_when_recording)
        }
        return context.getString(R.string.status_outputs, parts.joinToString(" · "))
    }
}
