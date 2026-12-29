package dev.spectralog.app

/** What a system/toolbar back gesture should dismiss next. */
internal enum class BackAction {
    EXIT_BLACKOUT,
    CLOSE_SIGNAL_GENERATOR,
    EXIT_REPLAY,
    EXIT_TUNER,
    EXIT_APP,
}

/**
 * Pure back-navigation priority for the main screen. Temporary full-screen or
 * floating UI is dismissed from the outside in before an in-progress session
 * or mode is left, and only an otherwise idle main screen lets back exit.
 */
internal object BackNavigation {
    fun decide(
        blackoutActive: Boolean,
        signalGeneratorOpen: Boolean,
        replaying: Boolean,
        tunerMode: Boolean,
    ): BackAction = when {
        blackoutActive -> BackAction.EXIT_BLACKOUT
        signalGeneratorOpen -> BackAction.CLOSE_SIGNAL_GENERATOR
        replaying -> BackAction.EXIT_REPLAY
        tunerMode -> BackAction.EXIT_TUNER
        else -> BackAction.EXIT_APP
    }
}
