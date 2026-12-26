package dev.spectralog.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionUiStateStoreTest {
    @Test
    fun defaultsToIdleAndNotRecording() {
        val state = SessionUiStateStore().uiState.value
        assertEquals(AnalysisSession.State.IDLE, state.sessionState)
        assertFalse(state.isRecording)
        assertEquals(null, state.statusMessage)
        assertFalse(state.isActive)
    }

    @Test
    fun capturingWithRecordingFlagIsRecording() {
        val store = SessionUiStateStore()
        store.update(AnalysisSession.State.CAPTURING, recording = true, statusMessage = "recording")
        val state = store.uiState.value
        assertEquals(AnalysisSession.State.CAPTURING, state.sessionState)
        assertTrue(state.isRecording)
        assertTrue(state.isCapturing)
        assertTrue(state.isActive)
        assertFalse(state.isReplaying)
        assertEquals("recording", state.statusMessage)
    }

    @Test
    fun capturingWithoutRecordingFlagIsNotRecording() {
        val store = SessionUiStateStore()
        store.update(AnalysisSession.State.CAPTURING, recording = false, statusMessage = "listening")
        val state = store.uiState.value
        assertEquals(AnalysisSession.State.CAPTURING, state.sessionState)
        assertFalse(state.isRecording)
        assertTrue(state.isCapturing)
        assertTrue(state.isActive)
        assertEquals("listening", state.statusMessage)
    }

    @Test
    fun recordingFlagIsIgnoredOutsideCapturing() {
        val store = SessionUiStateStore()
        for (sessionState in AnalysisSession.State.entries) {
            if (sessionState == AnalysisSession.State.CAPTURING) continue
            store.update(sessionState, recording = true, statusMessage = "message")
            val state = store.uiState.value
            assertEquals(sessionState, state.sessionState)
            assertFalse("$sessionState must not report recording", state.isRecording)
            assertFalse("$sessionState must not report capturing", state.isCapturing)
            assertEquals(sessionState == AnalysisSession.State.REPLAYING, state.isReplaying)
            assertEquals(sessionState == AnalysisSession.State.REPLAYING, state.isActive)
        }
    }

    @Test
    fun syncPublishesSessionStateStatusMessageAndDerivedRecording() {
        val store = SessionUiStateStore()
        store.update(AnalysisSession.State.IDLE, recording = false, statusMessage = "replay finished")
        assertEquals(AnalysisSession.State.IDLE, store.uiState.value.sessionState)
        assertEquals("replay finished", store.uiState.value.statusMessage)
        assertFalse(store.uiState.value.isRecording)

        store.update(AnalysisSession.State.REPLAYING, recording = false, statusMessage = "replaying")
        assertEquals(AnalysisSession.State.REPLAYING, store.uiState.value.sessionState)
        assertEquals("replaying", store.uiState.value.statusMessage)
        assertTrue(store.uiState.value.isReplaying)
        assertFalse(store.uiState.value.isRecording)

        store.update(AnalysisSession.State.CAPTURING, recording = true, statusMessage = null)
        assertEquals(AnalysisSession.State.CAPTURING, store.uiState.value.sessionState)
        assertEquals(null, store.uiState.value.statusMessage)
        assertTrue(store.uiState.value.isRecording)

        store.update(AnalysisSession.State.ERROR, recording = true, statusMessage = "audio failed")
        assertEquals(AnalysisSession.State.ERROR, store.uiState.value.sessionState)
        assertEquals("audio failed", store.uiState.value.statusMessage)
        assertFalse(store.uiState.value.isRecording)
    }

    @Test
    fun stateFlowEmitsDistinctUpdatesAndSkipsEqualOnes() {
        val store = SessionUiStateStore()
        val seen = ArrayList<MainUiState>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val job = scope.launch { store.uiState.collect { seen += it } }
        try {
            store.update(AnalysisSession.State.CAPTURING, recording = false, statusMessage = "listening")
            store.update(AnalysisSession.State.CAPTURING, recording = true, statusMessage = "recording")
            // Identical snapshot: StateFlow must not re-emit.
            store.update(AnalysisSession.State.CAPTURING, recording = true, statusMessage = "recording")
            store.update(AnalysisSession.State.IDLE, recording = true, statusMessage = null)
        } finally {
            job.cancel()
            scope.cancel()
        }

        // Initial value plus three distinct snapshots.
        assertEquals(4, seen.size)
        // The last snapshot carries a stale recording flag; it is ignored
        // outside CAPTURING.
        assertEquals(listOf(false, false, true, false), seen.map { it.isRecording })
        assertEquals(AnalysisSession.State.IDLE, seen.last().sessionState)
        assertFalse(seen.last().isRecording)
    }

    @Test
    fun triggerPhaseIsCarriedAndDefaultsOff() {
        val store = SessionUiStateStore()
        assertEquals(TriggerPhase.OFF, store.uiState.value.triggerPhase)
        store.update(
            AnalysisSession.State.CAPTURING,
            recording = true,
            statusMessage = "recording",
            triggerPhase = TriggerPhase.ARMED,
        )
        assertEquals(TriggerPhase.ARMED, store.uiState.value.triggerPhase)
        store.update(
            AnalysisSession.State.CAPTURING,
            recording = true,
            statusMessage = "recording",
            triggerPhase = TriggerPhase.WRITING_EVENT,
        )
        assertEquals(TriggerPhase.WRITING_EVENT, store.uiState.value.triggerPhase)
    }

    @Test
    fun replayPausedDefaultsFalseAndDerivesOnlyDuringReplay() {
        val fresh = SessionUiStateStore().uiState.value
        assertFalse(fresh.replayPaused)
        assertFalse(fresh.isReplayPaused)

        val store = SessionUiStateStore()
        store.update(
            AnalysisSession.State.REPLAYING,
            recording = false,
            statusMessage = "replaying",
            replayPaused = true,
        )
        assertTrue(store.uiState.value.isReplaying)
        assertTrue(store.uiState.value.replayPaused)
        assertTrue(store.uiState.value.isReplayPaused)

        store.update(
            AnalysisSession.State.REPLAYING,
            recording = false,
            statusMessage = "replaying",
            replayPaused = false,
        )
        assertFalse(store.uiState.value.replayPaused)
        assertFalse(store.uiState.value.isReplayPaused)
    }

    @Test
    fun replayPausedFlagIsIgnoredOutsideReplay() {
        val store = SessionUiStateStore()
        for (sessionState in AnalysisSession.State.entries) {
            if (sessionState == AnalysisSession.State.REPLAYING) continue
            store.update(
                sessionState,
                recording = true,
                statusMessage = "message",
                replayPaused = true,
            )
            val state = store.uiState.value
            assertFalse("$sessionState must not report paused replay", state.replayPaused)
            assertFalse("$sessionState must not report paused replay", state.isReplayPaused)
            assertEquals(sessionState == AnalysisSession.State.CAPTURING, state.isRecording)
        }
    }

    @Test
    fun replayPauseToggleEmitsDistinctSnapshots() {
        val store = SessionUiStateStore()
        val seen = ArrayList<MainUiState>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val job = scope.launch { store.uiState.collect { seen += it } }
        try {
            store.update(
                AnalysisSession.State.REPLAYING,
                recording = false,
                statusMessage = "replaying",
                replayPaused = false,
            )
            store.update(
                AnalysisSession.State.REPLAYING,
                recording = false,
                statusMessage = "replaying",
                replayPaused = true,
            )
            store.update(
                AnalysisSession.State.REPLAYING,
                recording = false,
                statusMessage = "replaying",
                replayPaused = true,
            )
            store.update(
                AnalysisSession.State.REPLAYING,
                recording = false,
                statusMessage = "replaying",
                replayPaused = false,
            )
        } finally {
            job.cancel()
            scope.cancel()
        }
        assertEquals(4, seen.size)
        assertEquals(listOf(false, false, true, false), seen.map { it.isReplayPaused })
    }
}
