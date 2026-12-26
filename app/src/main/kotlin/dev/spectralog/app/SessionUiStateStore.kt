package dev.spectralog.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Session snapshot rendered by the main screen. [sessionState], [isRecording],
 * [replayPaused] and [statusMessage], plus [triggerPhase] transitions from
 * the trigger gate, are the only session-derived inputs the UI reads; the
 * configuration still lives in [AnalysisConfig] / AppPrefs and is owned by
 * the Activity, so configuration gestures never publish a new UI state.
 */
data class MainUiState(
    val sessionState: AnalysisSession.State = AnalysisSession.State.IDLE,
    val isRecording: Boolean = false,
    val statusMessage: String? = null,
    val triggerPhase: TriggerPhase = TriggerPhase.OFF,
    val replayPaused: Boolean = false,
) {
    val isCapturing: Boolean get() = sessionState == AnalysisSession.State.CAPTURING
    val isReplaying: Boolean get() = sessionState == AnalysisSession.State.REPLAYING
    val isActive: Boolean get() = isCapturing || isReplaying
    val isReplayPaused: Boolean get() = isReplaying && replayPaused
}

/**
 * Android-free holder for the main screen's session UI state, so the derivation
 * and StateFlow storage can be exercised by plain JVM tests. Not thread-safe:
 * [update] is called on the main thread only (AnalysisSession observers are
 * dispatched there).
 */
class SessionUiStateStore {
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    /** Publishes the current session snapshot, deriving the effective recording flag. */
    fun update(
        state: AnalysisSession.State,
        recording: Boolean,
        statusMessage: String?,
        triggerPhase: TriggerPhase = TriggerPhase.OFF,
        replayPaused: Boolean = false,
    ) {
        _uiState.value = MainUiState(
            sessionState = state,
            isRecording = deriveIsRecording(state, recording),
            statusMessage = statusMessage,
            triggerPhase = triggerPhase,
            replayPaused = deriveIsReplayPaused(state, replayPaused),
        )
    }

    companion object {
        /**
         * "Recording" in the UI means a live capture worker that is actually
         * saving a recording: the recording flag alone can outlive the state
         * (for a replay, after an error, or once a stopped worker is retiring).
         */
        fun deriveIsRecording(state: AnalysisSession.State, recording: Boolean): Boolean =
            state == AnalysisSession.State.CAPTURING && recording

        /**
         * Paused replay is only meaningful for a file replay: a stale flag
         * left over from a finished/stopped replay must not mark live capture
         * or idle as paused.
         */
        fun deriveIsReplayPaused(state: AnalysisSession.State, replayPaused: Boolean): Boolean =
            state == AnalysisSession.State.REPLAYING && replayPaused
    }
}
