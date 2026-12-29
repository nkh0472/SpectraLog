package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM coverage for system/toolbar back priority on the main screen. */
class BackNavigationTest {
    @Test
    fun backClosesTheSignalGeneratorOverlayInsteadOfLeavingTheApp() {
        assertEquals(
            BackAction.CLOSE_SIGNAL_GENERATOR,
            BackNavigation.decide(
                blackoutActive = false,
                signalGeneratorOpen = true,
                replaying = false,
                tunerMode = false,
            ),
        )
        assertEquals(
            BackAction.CLOSE_SIGNAL_GENERATOR,
            BackNavigation.decide(
                blackoutActive = false,
                signalGeneratorOpen = true,
                replaying = false,
                tunerMode = true,
            ),
        )
        assertEquals(
            BackAction.CLOSE_SIGNAL_GENERATOR,
            BackNavigation.decide(
                blackoutActive = false,
                signalGeneratorOpen = true,
                replaying = true,
                tunerMode = false,
            ),
        )
    }

    @Test
    fun blackoutAndSessionModesKeepTheirExistingPriority() {
        assertEquals(
            BackAction.EXIT_BLACKOUT,
            BackNavigation.decide(
                blackoutActive = true,
                signalGeneratorOpen = true,
                replaying = true,
                tunerMode = true,
            ),
        )
        assertEquals(
            BackAction.EXIT_REPLAY,
            BackNavigation.decide(
                blackoutActive = false,
                signalGeneratorOpen = false,
                replaying = true,
                tunerMode = true,
            ),
        )
        assertEquals(
            BackAction.EXIT_TUNER,
            BackNavigation.decide(
                blackoutActive = false,
                signalGeneratorOpen = false,
                replaying = false,
                tunerMode = true,
            ),
        )
    }

    @Test
    fun backExitsOnlyWhenNothingIsOpen() {
        assertEquals(
            BackAction.EXIT_APP,
            BackNavigation.decide(
                blackoutActive = false,
                signalGeneratorOpen = false,
                replaying = false,
                tunerMode = false,
            ),
        )
    }
}
