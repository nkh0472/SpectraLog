package dev.spectralog.app

import android.content.Context

/**
 * Steps of the combined first-run onboarding tour, in display order.
 *
 * The tour runs before the settings screens: the first page chooses the
 * Simple or Professional mode (the device check has already run
 * automatically), followed by gesture sketches, the built-in tools overview,
 * microphone calibration for Professional users and the settings summary.
 */
enum class OnboardingStep {
    MODE_CHOICE,
    SPECTRUM_GESTURES,
    WATERFALL_SCOPE,
    TOOLS,
    CALIBRATION,
    SETTINGS_MODES,
}

/** Action a step offers to the user; the tour itself never runs it automatically. */
enum class OnboardingAction {
    CALIBRATION,
    SETTINGS_MODES,
}

/**
 * Action offered by a step, or null for pure guidance steps. Kept pure so JVM
 * tests can verify that every action has a step and a step has at most one action.
 */
fun OnboardingStep.action(): OnboardingAction? = when (this) {
    OnboardingStep.MODE_CHOICE,
    OnboardingStep.SPECTRUM_GESTURES,
    OnboardingStep.WATERFALL_SCOPE,
    OnboardingStep.TOOLS -> null
    OnboardingStep.CALIBRATION -> OnboardingAction.CALIBRATION
    OnboardingStep.SETTINGS_MODES -> OnboardingAction.SETTINGS_MODES
}

/**
 * Pure step progression for the first-run tour. No Android dependencies, so
 * JVM tests cover every transition. Mirrors the [CapabilityFirstRun] style.
 */
class OnboardingFlow(professional: Boolean = false) {
    /**
     * Whether the user chose Professional mode on the first page. Simple mode
     * omits the microphone-calibration step, so the total step count shrinks.
     */
    var professional: Boolean = professional
        private set

    /** Ordered steps shown by the tour; CALIBRATION only appears in Professional mode. */
    val steps: List<OnboardingStep>
        get() = if (professional) {
            OnboardingStep.entries
        } else {
            OnboardingStep.entries.filter { it != OnboardingStep.CALIBRATION }
        }

    var index: Int = 0
        private set

    val total: Int get() = steps.size
    val current: OnboardingStep get() = steps[index]
    val isFirst: Boolean get() = index == 0
    val isLast: Boolean get() = index == steps.lastIndex

    /** Moves to the next step; false when already on the last step. */
    fun next(): Boolean {
        if (isLast) return false
        index++
        return true
    }

    /** Moves back one step; false when already on the first step. */
    fun back(): Boolean {
        if (isFirst) return false
        index--
        return true
    }

    /** Returns to the first step, e.g. when a replay starts. */
    fun reset() {
        index = 0
    }

    /**
     * Switches the mode chosen on the first page. The tour stays on the current
     * step; if that step no longer exists (CALIBRATION in Simple mode) the index
     * moves to the last remaining step.
     */
    fun setProfessional(professional: Boolean) {
        if (professional == this.professional) return
        this.professional = professional
        if (index > steps.lastIndex) index = steps.lastIndex
    }
}

/**
 * State of one showing of the first-run tour.
 *
 * Running a step's action (for example the device check) opens another screen
 * but keeps the tour open on the same step so the user can come back, read the
 * result and continue or skip. Only finishing, skipping or dismissing the
 * dialog ends the tour and marks it as seen.
 */
class OnboardingTourState {
    val flow: OnboardingFlow = OnboardingFlow()

    var showing: Boolean = false
        private set

    var lastAction: OnboardingAction? = null
        private set

    /** Opens the tour on its first step, optionally in the given mode. */
    fun start(professional: Boolean? = null) {
        if (professional != null) flow.setProfessional(professional)
        flow.reset()
        showing = true
        lastAction = null
    }

    /** Records the first page's mode choice without ending the tour. */
    fun chooseMode(professional: Boolean) {
        if (!showing) return
        flow.setProfessional(professional)
    }

    fun next(): Boolean = if (showing) flow.next() else false

    fun back(): Boolean = if (showing) flow.back() else false

    /**
     * Requests the current step's action without ending the tour. Returns null
     * for guidance-only steps.
     */
    fun performAction(): OnboardingAction? {
        if (!showing) return null
        val action = flow.current.action() ?: return null
        lastAction = action
        return action
    }

    /** Ends the tour because the user finished, skipped or dismissed it; true when it was open. */
    fun finish(): Boolean {
        if (!showing) return false
        showing = false
        return true
    }

    /** Ends the tour without handling it as seen, e.g. when the activity is destroyed. */
    fun interrupt() {
        showing = false
        lastAction = null
    }
}

/**
 * Persistence contract for the first-run tour. Implemented by
 * [PrefsOnboardingStore] against [AppPrefs].
 */
interface OnboardingStore {
    fun isSeen(): Boolean
    fun markSeen()
}

/**
 * Pure first-run rules. The legacy prompts were persisted under separate keys
 * (`gestureGuideSeen`, `capabilityCheckSeen`); [migratedSeen] treats an install
 * that answered either of them as already onboarded, so updating users do not
 * see another surprise tour while new installs get the combined flow once.
 */
object FirstRunOnboarding {
    fun shouldPrompt(
        seen: Boolean,
        tunerMode: Boolean,
        blackoutActive: Boolean,
        dialogShowing: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean = !seen && canShow(tunerMode, blackoutActive, dialogShowing, permissionRequestInFlight)

    /** Replay from Settings is explicit, so it ignores [seen] but not the display gates. */
    fun canReplay(
        tunerMode: Boolean,
        blackoutActive: Boolean,
        dialogShowing: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean = canShow(tunerMode, blackoutActive, dialogShowing, permissionRequestInFlight)

    private fun canShow(
        tunerMode: Boolean,
        blackoutActive: Boolean,
        dialogShowing: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean = !tunerMode && !blackoutActive && !dialogShowing && !permissionRequestInFlight

    fun migratedSeen(
        onboardingSeen: Boolean,
        legacyGestureGuideSeen: Boolean,
        legacyCapabilityCheckSeen: Boolean,
    ): Boolean = onboardingSeen || legacyGestureGuideSeen || legacyCapabilityCheckSeen
}

/**
 * Store-backed entry point for the first-run tour, following
 * [CapabilityFirstRunPrompt]: [complete] is called when the tour is finished,
 * skipped or dismissed so it never returns unless replayed from Settings.
 */
class FirstRunOnboardingPrompt(private val store: OnboardingStore) {
    fun shouldShow(
        tunerMode: Boolean,
        blackoutActive: Boolean,
        dialogShowing: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean = FirstRunOnboarding.shouldPrompt(
        seen = store.isSeen(),
        tunerMode = tunerMode,
        blackoutActive = blackoutActive,
        dialogShowing = dialogShowing,
        permissionRequestInFlight = permissionRequestInFlight,
    )

    fun canReplay(
        tunerMode: Boolean,
        blackoutActive: Boolean,
        dialogShowing: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean = FirstRunOnboarding.canReplay(
        tunerMode = tunerMode,
        blackoutActive = blackoutActive,
        dialogShowing = dialogShowing,
        permissionRequestInFlight = permissionRequestInFlight,
    )

    fun complete() {
        store.markSeen()
    }
}

/** [OnboardingStore] backed by [AppPrefs]; reads the legacy keys for migration. */
class PrefsOnboardingStore(context: Context) : OnboardingStore {
    private val appContext = context.applicationContext

    override fun isSeen(): Boolean = AppPrefs.onboardingSeen(appContext)

    override fun markSeen() = AppPrefs.markOnboardingSeen(appContext)
}
