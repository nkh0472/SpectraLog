package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingTest {
    private class FakeOnboardingStore(private var seen: Boolean = false) : OnboardingStore {
        var marks = 0
            private set

        override fun isSeen(): Boolean = seen

        override fun markSeen() {
            seen = true
            marks++
        }
    }

    // --- step progression ---------------------------------------------------

    @Test
    fun simpleModeStartsWithModeChoiceAndOmitsCalibration() {
        val flow = OnboardingFlow()
        assertEquals(
            listOf(
                OnboardingStep.MODE_CHOICE,
                OnboardingStep.SPECTRUM_GESTURES,
                OnboardingStep.WATERFALL_SCOPE,
                OnboardingStep.TOOLS,
            ),
            flow.steps,
        )
        assertEquals(4, flow.total)
        assertEquals(OnboardingStep.MODE_CHOICE, flow.current)
        assertEquals(0, flow.index)
        assertTrue(flow.isFirst)
        assertFalse(flow.isLast)
        assertFalse(flow.steps.contains(OnboardingStep.CALIBRATION))
    }

    @Test
    fun professionalModeAddsCalibrationStep() {
        val flow = OnboardingFlow(professional = true)
        assertEquals(OnboardingStep.entries.toList(), flow.steps)
        assertEquals(5, flow.total)
        assertEquals(OnboardingStep.CALIBRATION, flow.steps[4])
    }

    @Test
    fun choosingModeUpdatesStepsAndClampsIndex() {
        val flow = OnboardingFlow(professional = true)
        repeat(4) { flow.next() }
        assertEquals(OnboardingStep.CALIBRATION, flow.current)
        flow.setProfessional(false)
        assertEquals(3, flow.steps.lastIndex)
        assertEquals(OnboardingStep.TOOLS, flow.current)
        flow.reset()
        flow.setProfessional(true)
        assertEquals(OnboardingStep.entries.toList(), flow.steps)
        assertEquals(OnboardingStep.MODE_CHOICE, flow.current)
    }

    @Test
    fun nextWalksForwardAndStopsAtLastStep() {
        val flow = OnboardingFlow()
        for (expected in 1..3) {
            assertTrue(flow.next())
            assertEquals(expected, flow.index)
        }
        assertEquals(OnboardingStep.TOOLS, flow.current)
        assertTrue(flow.isLast)
        assertFalse(flow.isFirst)
        // Advancing past the last step is refused and keeps the last step.
        assertFalse(flow.next())
        assertEquals(3, flow.index)
    }

    @Test
    fun backWalksBackwardAndStopsAtFirstStep() {
        val flow = OnboardingFlow()
        flow.next()
        flow.next()
        assertEquals(2, flow.index)
        assertTrue(flow.back())
        assertEquals(1, flow.index)
        assertTrue(flow.back())
        assertEquals(0, flow.index)
        assertFalse(flow.back())
        assertEquals(0, flow.index)
    }

    @Test
    fun resetReturnsToFirstStepForReplay() {
        val flow = OnboardingFlow()
        repeat(4) { flow.next() }
        assertTrue(flow.isLast)
        flow.reset()
        assertEquals(0, flow.index)
        assertTrue(flow.isFirst)
    }

    @Test
    fun everyActionHasExactlyOneStepAndGuidanceStepsOfferNoAction() {
        val actionsByStep = OnboardingFlow(professional = true).steps.associateWith { it.action() }
        assertEquals(OnboardingAction.entries.toSet(), actionsByStep.values.filterNotNull().toSet())
        assertEquals(OnboardingAction.entries.size, actionsByStep.values.count { it != null })
        assertNull(OnboardingStep.SPECTRUM_GESTURES.action())
        assertNull(OnboardingStep.WATERFALL_SCOPE.action())
        assertNull(OnboardingStep.MODE_CHOICE.action())
        assertNull(OnboardingStep.TOOLS.action())
        assertEquals(OnboardingAction.CALIBRATION, OnboardingStep.CALIBRATION.action())
    }

    // --- first-run rules ----------------------------------------------------

    @Test
    fun newInstallIsPromptedWhenNothingElseIsShowing() {
        assertTrue(FirstRunOnboarding.shouldPrompt(false, false, false, false, false))
        assertFalse(FirstRunOnboarding.shouldPrompt(true, false, false, false, false))
    }

    @Test
    fun promptDefersInTunerBlackoutDialogsAndPermissionRequests() {
        assertFalse(FirstRunOnboarding.shouldPrompt(false, tunerMode = true, false, false, false))
        assertFalse(FirstRunOnboarding.shouldPrompt(false, tunerMode = false, blackoutActive = true, false, false))
        assertFalse(FirstRunOnboarding.shouldPrompt(false, tunerMode = false, blackoutActive = false, dialogShowing = true, false))
        assertFalse(FirstRunOnboarding.shouldPrompt(false, tunerMode = false, blackoutActive = false, dialogShowing = false, permissionRequestInFlight = true))
        // Deferring does not consume the tour.
        assertTrue(FirstRunOnboarding.shouldPrompt(false, false, false, false, false))
    }

    @Test
    fun replayIgnoresSeenButRespectsDisplayGates() {
        assertTrue(FirstRunOnboarding.canReplay(tunerMode = false, blackoutActive = false, dialogShowing = false, permissionRequestInFlight = false))
        assertFalse(FirstRunOnboarding.canReplay(tunerMode = true, blackoutActive = false, dialogShowing = false, permissionRequestInFlight = false))
        assertFalse(FirstRunOnboarding.canReplay(tunerMode = false, blackoutActive = true, dialogShowing = false, permissionRequestInFlight = false))
        assertFalse(FirstRunOnboarding.canReplay(tunerMode = false, blackoutActive = false, dialogShowing = true, permissionRequestInFlight = false))
        assertFalse(FirstRunOnboarding.canReplay(tunerMode = false, blackoutActive = false, dialogShowing = false, permissionRequestInFlight = true))
    }

    // --- legacy preference migration ---------------------------------------

    @Test
    fun migrationTreatsEitherLegacyAnswerAsSeen() {
        assertTrue(FirstRunOnboarding.migratedSeen(onboardingSeen = true, legacyGestureGuideSeen = false, legacyCapabilityCheckSeen = false))
        assertTrue(FirstRunOnboarding.migratedSeen(onboardingSeen = false, legacyGestureGuideSeen = true, legacyCapabilityCheckSeen = false))
        assertTrue(FirstRunOnboarding.migratedSeen(onboardingSeen = false, legacyGestureGuideSeen = false, legacyCapabilityCheckSeen = true))
        assertTrue(FirstRunOnboarding.migratedSeen(onboardingSeen = true, legacyGestureGuideSeen = true, legacyCapabilityCheckSeen = true))
    }

    @Test
    fun migrationLeavesFreshInstallAndUnansweredLegacyInstallPrompted() {
        assertFalse(FirstRunOnboarding.migratedSeen(onboardingSeen = false, legacyGestureGuideSeen = false, legacyCapabilityCheckSeen = false))
    }

    @Test
    fun seenLegacyInstallIsNotPromptedAgain() {
        val prompt = FirstRunOnboardingPrompt(FakeOnboardingStore(seen = true))
        assertFalse(prompt.shouldShow(false, false, false, false))
        // Replay from Settings is still available for an existing install.
        assertTrue(prompt.canReplay(false, false, false, false))
    }

    // --- store-backed prompt ------------------------------------------------

    @Test
    fun finishingOrSkippingMarksSeenOnceAndStopsPrompting() {
        val store = FakeOnboardingStore()
        val prompt = FirstRunOnboardingPrompt(store)
        assertTrue(prompt.shouldShow(false, false, false, false))

        prompt.complete()
        assertEquals(1, store.marks)
        assertTrue(store.isSeen())
        assertFalse(prompt.shouldShow(false, false, false, false))

        // A new prompt over the same store still remembers the answer, so no
        // prompt returns on a later resume or activity recreation.
        assertFalse(FirstRunOnboardingPrompt(store).shouldShow(false, false, false, false))
    }

    @Test
    fun replayDoesNotRewriteSeenStateAndCanShowEvenAfterCompletion() {
        val store = FakeOnboardingStore(seen = true)
        val prompt = FirstRunOnboardingPrompt(store)
        assertTrue(prompt.canReplay(false, false, false, false))
        assertEquals(0, store.marks)
        assertTrue(store.isSeen())
    }

    @Test
    fun deckProgressionNeverIndexesOutsideSteps() {
        val flow = OnboardingFlow()
        repeat(20) { flow.next() }
        assertEquals(flow.total - 1, flow.index)
        repeat(20) { flow.back() }
        assertEquals(0, flow.index)
        // current is always readable at both ends.
        assertEquals(OnboardingStep.MODE_CHOICE, flow.current)
        repeat(4) { flow.next() }
        assertEquals(OnboardingStep.TOOLS, flow.current)
    }

    @Test
    fun lastStepDoesNotRepeatTheModeChoicePage() {
        assertFalse(OnboardingFlow(professional = false).steps.last() == OnboardingStep.MODE_CHOICE)
        assertFalse(OnboardingFlow(professional = true).steps.last() == OnboardingStep.MODE_CHOICE)
        // Only the first page is the mode choice; no trailing page repeats it.
        assertEquals(
            1,
            OnboardingStep.entries.count { it == OnboardingStep.MODE_CHOICE },
        )
    }

    // --- tour state (kept open while an action runs) ------------------------

    @Test
    fun tourStartsShowingAtFirstStep() {
        val tour = OnboardingTourState()
        assertFalse(tour.showing)
        tour.start()
        assertTrue(tour.showing)
        assertEquals(OnboardingStep.MODE_CHOICE, tour.flow.current)
    }

    @Test
    fun performingActionKeepsTourShowingAtSameStep() {
        val tour = OnboardingTourState()
        tour.start(professional = true)
        repeat(4) { tour.next() }
        assertEquals(OnboardingStep.CALIBRATION, tour.flow.current)

        assertEquals(OnboardingAction.CALIBRATION, tour.performAction())
        // The tour stays open on the same step so the user can view the result
        // and then continue or skip.
        assertTrue(tour.showing)
        assertEquals(OnboardingStep.CALIBRATION, tour.flow.current)
        assertEquals(OnboardingAction.CALIBRATION, tour.lastAction)
    }

    @Test
    fun guidanceStepsHaveNoActionAndStayShowing() {
        val tour = OnboardingTourState()
        tour.start()
        assertNull(tour.performAction())
        assertTrue(tour.showing)
        assertEquals(OnboardingStep.MODE_CHOICE, tour.flow.current)
    }

    @Test
    fun navigationWorksWhileTourIsShowing() {
        val tour = OnboardingTourState()
        tour.start()
        assertTrue(tour.next())
        assertEquals(OnboardingStep.SPECTRUM_GESTURES, tour.flow.current)
        assertTrue(tour.back())
        assertEquals(OnboardingStep.MODE_CHOICE, tour.flow.current)
        assertTrue(tour.showing)
    }

    @Test
    fun finishingClosesTourOnceAndOnlyWhenShowing() {
        val tour = OnboardingTourState()
        tour.start()
        assertTrue(tour.finish())
        assertFalse(tour.showing)
        assertFalse(tour.finish())
        assertNull(tour.performAction())
        assertFalse(tour.next())
        assertFalse(tour.back())
    }

    @Test
    fun interruptingClosesTourWithoutCompletingIt() {
        val tour = OnboardingTourState()
        tour.start(professional = true)
        assertEquals(OnboardingAction.CALIBRATION, run {
            repeat(4) { tour.next() }
            tour.performAction()
        })
        tour.interrupt()
        assertFalse(tour.showing)
        assertNull(tour.lastAction)
        // Reopening starts over at the first step.
        tour.start()
        assertTrue(tour.showing)
        assertEquals(OnboardingStep.MODE_CHOICE, tour.flow.current)
    }

    @Test
    fun actionRequiresTourToBeShowing() {
        val tour = OnboardingTourState()
        assertNull(tour.performAction())
        assertFalse(tour.next())
        assertFalse(tour.back())
    }

    @Test
    fun chooseModeOnlyAppliesWhileTourIsShowing() {
        val tour = OnboardingTourState()
        tour.chooseMode(professional = true)
        assertFalse(tour.flow.professional)
        tour.start(professional = false)
        tour.chooseMode(professional = true)
        assertTrue(tour.flow.professional)
        assertEquals(5, tour.flow.total)
        tour.chooseMode(professional = false)
        assertFalse(tour.flow.professional)
        assertEquals(4, tour.flow.total)
    }
}
