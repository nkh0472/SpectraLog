package dev.spectralog.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.StateFlow

/**
 * Owns the session-derived UI state of [MainActivity]. It is the single source
 * of truth for the "session UI" the Activity renders; [AnalysisSession] stays
 * the owner of the worker state and configuration stays in the Activity /
 * AppPrefs.
 *
 * The session is mirrored on every observer callback and on demand through
 * [syncSession]. Observer callbacks are queued on the main thread, so a
 * callback may carry an older state than the session already holds;
 * [syncSession] therefore always reads the current [AnalysisSession] values
 * instead of trusting the callback arguments.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SessionUiStateStore()
    val uiState: StateFlow<MainUiState> = store.uiState

    private val observer: (AnalysisSession.State, String?) -> Unit = { _, _ -> syncSession() }
    private val triggerObserver: (TriggerPhase) -> Unit = { syncSession() }

    init {
        AnalysisSession.addObserver(observer)
        AnalysisSession.addTriggerObserver(triggerObserver)
    }

    /** Publishes the current session values into [uiState]. Main thread only. */
    fun syncSession() {
        store.update(
            state = AnalysisSession.state,
            recording = AnalysisSession.recording,
            statusMessage = AnalysisSession.statusMessage,
            triggerPhase = AnalysisSession.triggerPhase,
            replayPaused = AnalysisSession.replayPaused,
        )
    }

    override fun onCleared() {
        AnalysisSession.removeObserver(observer)
        AnalysisSession.removeTriggerObserver(triggerObserver)
    }
}
