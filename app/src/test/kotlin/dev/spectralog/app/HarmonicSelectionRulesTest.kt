package dev.spectralog.app

import dev.spectralog.core.signal.HarmonicDistribution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for remembering odd/even harmonic wishes across waveform switches. */
class HarmonicSelectionRulesTest {
    @Test
    fun sineTriangleSineRestoresTheEvenHarmonicsWish() {
        val onSine = HarmonicSelectionRules.state(
            oddWanted = true,
            evenWanted = true,
            evenSupported = true,
            harmonicsActive = true,
        )
        assertTrue(onSine.oddChecked)
        assertTrue(onSine.oddEnabled)
        assertTrue(onSine.evenChecked)
        assertTrue(onSine.evenEnabled)
        assertEquals(HarmonicDistribution.ALL, onSine.distribution)

        // Triangle disables and unchecks Even, but the wish is not consumed.
        val onTriangle = HarmonicSelectionRules.state(
            oddWanted = true,
            evenWanted = true,
            evenSupported = false,
            harmonicsActive = true,
        )
        assertTrue(onTriangle.oddChecked)
        assertFalse(onTriangle.evenChecked)
        assertFalse(onTriangle.evenEnabled)
        assertEquals(HarmonicDistribution.ODD, onTriangle.distribution)

        // Back on Sine the wish is honored again.
        val backOnSine = HarmonicSelectionRules.state(
            oddWanted = true,
            evenWanted = true,
            evenSupported = true,
            harmonicsActive = true,
        )
        assertTrue(backOnSine.evenChecked)
        assertTrue(backOnSine.evenEnabled)
        assertEquals(HarmonicDistribution.ALL, backOnSine.distribution)
        assertEquals(onSine, backOnSine)
    }

    @Test
    fun aManualEvenUncheckIsRememberedAcrossOddOnlyWaveforms() {
        val onSine = HarmonicSelectionRules.state(
            oddWanted = true,
            evenWanted = false,
            evenSupported = true,
            harmonicsActive = true,
        )
        assertTrue(onSine.oddChecked)
        assertFalse(onSine.evenChecked)
        assertEquals(HarmonicDistribution.ODD, onSine.distribution)

        val onTriangle = HarmonicSelectionRules.state(
            oddWanted = true,
            evenWanted = false,
            evenSupported = false,
            harmonicsActive = true,
        )
        assertFalse(onTriangle.evenChecked)
        assertEquals(HarmonicDistribution.ODD, onTriangle.distribution)

        val backOnSine = HarmonicSelectionRules.state(
            oddWanted = true,
            evenWanted = false,
            evenSupported = true,
            harmonicsActive = true,
        )
        assertFalse(backOnSine.evenChecked)
        assertEquals(HarmonicDistribution.ODD, backOnSine.distribution)
        assertEquals(onSine, backOnSine)
    }

    @Test
    fun evenOnlyOnSineReturnsAfterAnOddOnlyWaveformWithoutSilentlyForcingOdd() {
        // The user explicitly left odd off; the wave cut does not rewrite it.
        val onTriangle = HarmonicSelectionRules.state(
            oddWanted = false,
            evenWanted = true,
            evenSupported = false,
            harmonicsActive = true,
        )
        assertFalse(onTriangle.oddChecked)
        assertFalse(onTriangle.evenChecked)
        assertEquals(HarmonicDistribution.NONE, onTriangle.distribution)

        val backOnSine = HarmonicSelectionRules.state(
            oddWanted = false,
            evenWanted = true,
            evenSupported = true,
            harmonicsActive = true,
        )
        assertFalse(backOnSine.oddChecked)
        assertTrue(backOnSine.evenChecked)
        assertEquals(HarmonicDistribution.EVEN, backOnSine.distribution)
    }

    @Test
    fun singleHarmonicDisablesBothCheckboxesButKeepsTheirState() {
        val state = HarmonicSelectionRules.state(
            oddWanted = false,
            evenWanted = true,
            evenSupported = true,
            harmonicsActive = false,
        )
        assertFalse(state.oddChecked)
        assertFalse(state.oddEnabled)
        assertTrue(state.evenChecked)
        assertFalse(state.evenEnabled)
        assertEquals(HarmonicDistribution.EVEN, state.distribution)
    }

    @Test
    fun halfSineKeepsOddUserControlledForTheFundamental() {
        // Half sine has no odd harmonics above k=1, so odd-only selects just the
        // fundamental and even-only selects just the documented even family.
        val oddOnly = HarmonicSelectionRules.state(
            oddWanted = true,
            evenWanted = false,
            evenSupported = true,
            harmonicsActive = true,
        )
        assertTrue(oddOnly.oddChecked)
        assertTrue(oddOnly.oddEnabled)
        assertFalse(oddOnly.evenChecked)
        assertEquals(HarmonicDistribution.ODD, oddOnly.distribution)

        val evenOnly = HarmonicSelectionRules.state(
            oddWanted = false,
            evenWanted = true,
            evenSupported = true,
            harmonicsActive = true,
        )
        assertFalse(evenOnly.oddChecked)
        assertTrue(evenOnly.oddEnabled)
        assertTrue(evenOnly.evenChecked)
        assertTrue(evenOnly.evenEnabled)
        assertEquals(HarmonicDistribution.EVEN, evenOnly.distribution)
    }
}
