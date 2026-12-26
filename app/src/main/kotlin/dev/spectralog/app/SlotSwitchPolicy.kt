package dev.spectralog.app

/** Session state that governs whether a configuration change is safe. */
enum class SlotSession { IDLE, MONITORING, RECORDING, REPLAYING }

/** Outcome of applying a slot for the current session. */
enum class SlotSwitchDecision {
    APPLY_NOW,
    APPLY_AND_RESTART_MONITORING,
    BLOCK_RECORDING,
    BLOCK_REPLAY,
}

/**
 * Policy for switching configurations while a capture or replay is running.
 *
 * - Idle: apply immediately.
 * - Monitoring without a restart-requiring change: apply immediately.
 * - Monitoring with a restart-requiring change: apply and restart the capture
 *   service (the existing MainActivity.onResume path does this), so the stream
 *   stays consistent with the new analysis settings.
 * - Recording: blocked. Never switch silently in the middle of a recording or
 *   segmentation hop.
 * - Replay: blocked. Replay reads the old stream format; switching mid-replay
 *   would produce an inconsistent analysis.
 *
 * The decision is computed before anything is persisted, so a blocked switch
 * leaves the active slot and the working configuration untouched.
 */
object SlotSwitchPolicy {
    fun session(capturing: Boolean, recording: Boolean, replaying: Boolean): SlotSession = when {
        replaying -> SlotSession.REPLAYING
        capturing && recording -> SlotSession.RECORDING
        capturing -> SlotSession.MONITORING
        else -> SlotSession.IDLE
    }

    fun decide(session: SlotSession, requiresRestart: Boolean): SlotSwitchDecision = when (session) {
        SlotSession.IDLE -> SlotSwitchDecision.APPLY_NOW
        SlotSession.MONITORING -> if (requiresRestart) {
            SlotSwitchDecision.APPLY_AND_RESTART_MONITORING
        } else {
            SlotSwitchDecision.APPLY_NOW
        }
        SlotSession.RECORDING -> SlotSwitchDecision.BLOCK_RECORDING
        SlotSession.REPLAYING -> SlotSwitchDecision.BLOCK_REPLAY
    }
}
