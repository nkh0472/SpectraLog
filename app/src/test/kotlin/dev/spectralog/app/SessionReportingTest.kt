package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionReportingTest {
    private val recording = AnalysisConfig(
        saveCapture = true,
        saveStats = true,
        triggeredRecording = false,
        recordOnly = false,
    )

    // ---- output plan / validation -------------------------------------

    @Test
    fun bothOutputsOffIsRejectedByValidation() {
        val cfg = recording.copy(saveCapture = false, saveStats = false)
        assertEquals(OutputValidation.NO_OUTPUTS, SessionStatusModel.validateRecordingConfig(cfg))
        val plan = CaptureOutputPlan.of(cfg, recording = true)
        assertFalse(plan.saveSplg)
        assertFalse(plan.saveCsv)
        assertFalse(plan.anyOutput)
        // Monitoring is still allowed with both outputs off.
        assertEquals(
            SessionPhase.MONITORING,
            SessionStatusModel.phase(
                AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, cfg,
            ),
        )
    }

    @Test
    fun csvOnlyWritesNoSplgAndValidates() {
        val cfg = recording.copy(saveCapture = false, saveStats = true)
        assertEquals(OutputValidation.OK, SessionStatusModel.validateRecordingConfig(cfg))
        val plan = CaptureOutputPlan.of(cfg, recording = true)
        assertFalse(plan.saveSplg)
        assertTrue(plan.saveCsv)
        assertTrue(plan.anyOutput)
        assertFalse(plan.segmentLimitsEnabled)
        assertEquals(
            SessionPhase.RECORDING,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, cfg),
        )
    }

    @Test
    fun triggeredRecordingWithoutSplgIsInvalid() {
        val cfg = recording.copy(saveCapture = false, saveStats = true, triggeredRecording = true)
        assertEquals(
            OutputValidation.TRIGGER_REQUIRES_SPLG,
            SessionStatusModel.validateRecordingConfig(cfg),
        )
        val plan = CaptureOutputPlan.of(cfg, recording = true)
        assertTrue(plan.triggered)
        assertTrue(plan.triggerWithoutSplg)
        assertFalse(plan.saveSplg)
        assertFalse(plan.saveCsv)
        assertFalse(plan.anyOutput)
        // An invalid trigger config must not be advertised as a recording state.
        assertEquals(
            SessionPhase.ERROR,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, cfg),
        )
        assertEquals(
            NotificationKind.ERROR,
            SessionStatusModel.notificationKind(
                AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, cfg,
            ),
        )
    }

    @Test
    fun triggeredRecordingSuppressesCsvAndRequiresSplg() {
        val cfg = recording.copy(saveCapture = true, saveStats = true, triggeredRecording = true)
        assertEquals(OutputValidation.OK, SessionStatusModel.validateRecordingConfig(cfg))
        val plan = CaptureOutputPlan.of(cfg, recording = true)
        assertTrue(plan.saveSplg)
        assertTrue(plan.triggered)
        assertFalse("triggered mode must suppress the per-second CSV", plan.saveCsv)
        assertTrue(plan.anyOutput)
        assertFalse("triggered mode ignores segmentation", plan.segmentLimitsEnabled)
    }

    @Test
    fun segmentRetentionCountIncludesActiveSegment() {
        val cfg = recording.copy(
            segmentDurationSeconds = 60,
            segmentRetentionCount = 3,
        )
        val plan = CaptureOutputPlan.of(cfg, recording = true)
        assertTrue(plan.segmentLimitsEnabled)
        assertEquals(3, plan.keepSegments)
        // Retention 0 means keep all while rotation is still active.
        val keepAll = CaptureOutputPlan.of(cfg.copy(segmentRetentionCount = 0), recording = true)
        assertTrue(keepAll.segmentLimitsEnabled)
        assertEquals(0, keepAll.keepSegments)
        // A size limit alone also enables rotation.
        assertTrue(
            CaptureOutputPlan.of(
                cfg.copy(segmentDurationSeconds = 0, segmentMaxMegabytes = 4),
                recording = true,
            ).segmentLimitsEnabled,
        )
    }

    @Test
    fun recordOnlyCsvUsesSparseFftSampling() {
        val csvOnly = recording.copy(saveCapture = false, saveStats = true, recordOnly = true)
        assertTrue(CaptureOutputPlan.of(csvOnly, recording = true).sparseFftSampling)

        val splgCsv = recording.copy(saveCapture = true, saveStats = true, recordOnly = true)
        assertTrue(CaptureOutputPlan.of(splgCsv, recording = true).sparseFftSampling)

        val splgOnly = recording.copy(saveCapture = true, saveStats = false, recordOnly = true)
        assertFalse(
            "SPLG-only record-only writes no CSV, so it must not sample sparse FFT",
            CaptureOutputPlan.of(splgOnly, recording = true).sparseFftSampling,
        )

        val triggered = recording.copy(
            saveCapture = true,
            saveStats = true,
            triggeredRecording = true,
            recordOnly = true,
        )
        assertFalse(
            "triggered mode suppresses CSV, so no sparse FFT sampling applies",
            CaptureOutputPlan.of(triggered, recording = true).sparseFftSampling,
        )
    }

    // ---- phases --------------------------------------------------------

    @Test
    fun recordingAndMonitoringDeriveFromCapturingState() {
        assertEquals(
            SessionPhase.RECORDING,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, recording),
        )
        assertEquals(
            SessionPhase.MONITORING,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, recording),
        )
        assertEquals(
            NotificationKind.RECORDING,
            SessionStatusModel.notificationKind(AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, recording),
        )
        assertEquals(
            NotificationKind.LISTENING,
            SessionStatusModel.notificationKind(AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, recording),
        )
    }

    @Test
    fun triggeredGateArmedWithoutCrossingAndWritingDuringEvent() {
        val cfg = recording.copy(triggeredRecording = true)
        // No crossing yet: the gate stays armed and is never reported as writing.
        val armed = SessionStatusModel.phase(
            AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, cfg,
        )
        assertEquals(SessionPhase.ARMED, armed)
        assertEquals(
            NotificationKind.ARMED,
            SessionStatusModel.notificationKind(
                AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, cfg,
            ),
        )
        // A crossing publishes WRITING_EVENT.
        assertEquals(
            SessionPhase.WRITING_EVENT,
            SessionStatusModel.phase(
                AnalysisSession.State.CAPTURING, true, TriggerPhase.WRITING_EVENT, cfg,
            ),
        )
        assertEquals(
            NotificationKind.WRITING_EVENT,
            SessionStatusModel.notificationKind(
                AnalysisSession.State.CAPTURING, true, TriggerPhase.WRITING_EVENT, cfg,
            ),
        )
        // A stale gate transition during non-triggered recording is ignored.
        assertEquals(
            SessionPhase.RECORDING,
            SessionStatusModel.phase(
                AnalysisSession.State.CAPTURING, true, TriggerPhase.WRITING_EVENT, recording,
            ),
        )
    }

    @Test
    fun recordOnlyAppliesOnlyWhileRecording() {
        val cfg = recording.copy(recordOnly = true)
        assertEquals(
            SessionPhase.RECORD_ONLY,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, cfg),
        )
        assertEquals(
            NotificationKind.RECORD_ONLY,
            SessionStatusModel.notificationKind(AnalysisSession.State.CAPTURING, true, TriggerPhase.OFF, cfg),
        )
        // Live monitoring before pressing record is never record-only.
        assertEquals(
            SessionPhase.MONITORING,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, cfg),
        )
        assertEquals(
            NotificationKind.LISTENING,
            SessionStatusModel.notificationKind(AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, cfg),
        )
    }

    @Test
    fun replayIsIdentifiedAsAnalysis() {
        for (cfg in listOf(recording, recording.copy(recordOnly = true, triggeredRecording = true))) {
            assertEquals(
                SessionPhase.REPLAYING,
                SessionStatusModel.phase(AnalysisSession.State.REPLAYING, true, TriggerPhase.WRITING_EVENT, cfg),
            )
            assertEquals(
                NotificationKind.ANALYSIS,
                SessionStatusModel.notificationKind(
                    AnalysisSession.State.REPLAYING, true, TriggerPhase.WRITING_EVENT, cfg,
                ),
            )
        }
    }

    @Test
    fun errorStateWinsOverRecordingAndTriggerTransitions() {
        assertEquals(
            SessionPhase.ERROR,
            SessionStatusModel.phase(AnalysisSession.State.ERROR, true, TriggerPhase.WRITING_EVENT, recording),
        )
        assertEquals(
            NotificationKind.ERROR,
            SessionStatusModel.notificationKind(
                AnalysisSession.State.ERROR, true, TriggerPhase.WRITING_EVENT, recording,
            ),
        )
    }

    @Test
    fun returnToMonitoringAfterRecordingStops() {
        val cfg = recording.copy(triggeredRecording = true)
        // Recording ends, worker stays in CAPTURING without the recording flag.
        assertEquals(
            SessionPhase.MONITORING,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, cfg),
        )
        // IDLE stop and restart to monitoring.
        assertEquals(
            SessionPhase.IDLE,
            SessionStatusModel.phase(AnalysisSession.State.IDLE, false, TriggerPhase.OFF, cfg),
        )
        assertEquals(
            SessionPhase.MONITORING,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, cfg),
        )
    }

    @Test
    fun tunerModeNeverRecords() {
        val cfg = recording.copy(tunerMode = true, triggeredRecording = true)
        val noOutputs = cfg.copy(saveCapture = false, saveStats = false)
        // Tuner mode never records, so recording validation cannot block it.
        assertEquals(OutputValidation.OK, SessionStatusModel.validateRecordingConfig(noOutputs))
        assertEquals(OutputValidation.OK, SessionStatusModel.validateRecordingConfig(cfg))
        val plan = CaptureOutputPlan.of(cfg, recording = true)
        assertFalse(plan.recording)
        assertFalse(plan.saveSplg)
        assertFalse(plan.saveCsv)
        assertFalse(plan.triggered)
        assertEquals(
            SessionPhase.MONITORING,
            SessionStatusModel.phase(AnalysisSession.State.CAPTURING, false, TriggerPhase.OFF, cfg),
        )
    }

    // ---- permissions ---------------------------------------------------

    @Test
    fun deniedNotificationPermissionDoesNotBlockRecording() {
        // Only POST_NOTIFICATIONS was requested and denied; audio is already granted.
        assertTrue(
            SessionStatusModel.audioPermissionGranted(
                permissions = arrayOf("android.permission.POST_NOTIFICATIONS"),
                grantResults = intArrayOf(-1),
                audioPermission = "android.permission.RECORD_AUDIO",
            ),
        )
        // Both requested: audio granted, notification denied.
        assertTrue(
            SessionStatusModel.audioPermissionGranted(
                permissions = arrayOf(
                    "android.permission.RECORD_AUDIO",
                    "android.permission.POST_NOTIFICATIONS",
                ),
                grantResults = intArrayOf(0, -1),
                audioPermission = "android.permission.RECORD_AUDIO",
            ),
        )
        // Audio itself denied.
        assertFalse(
            SessionStatusModel.audioPermissionGranted(
                permissions = arrayOf(
                    "android.permission.RECORD_AUDIO",
                    "android.permission.POST_NOTIFICATIONS",
                ),
                grantResults = intArrayOf(-1, 0),
                audioPermission = "android.permission.RECORD_AUDIO",
            ),
        )
        // Empty result (request cancelled) must not report audio granted.
        assertFalse(
            SessionStatusModel.audioPermissionGranted(
                permissions = arrayOf("android.permission.RECORD_AUDIO"),
                grantResults = intArrayOf(),
                audioPermission = "android.permission.RECORD_AUDIO",
            ),
        )
        assertTrue(
            SessionStatusModel.audioPermissionGranted(
                permissions = emptyArray(),
                grantResults = intArrayOf(),
                audioPermission = "android.permission.RECORD_AUDIO",
            ),
        )
    }

    @Test
    fun screenWakeConfigRemainsUnchangedByStatusDerivation() {
        // The screen-wake preference is not part of the output/status derivation.
        assertTrue(recording.keepScreenOn)
        assertTrue(recording.copy(keepScreenOn = false).keepScreenOn.not())
        assertEquals(
            CaptureOutputPlan.of(recording, recording = true),
            CaptureOutputPlan.of(recording.copy(keepScreenOn = false), recording = true),
        )
    }
}
