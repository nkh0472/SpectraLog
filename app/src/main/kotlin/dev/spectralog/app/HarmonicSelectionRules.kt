package dev.spectralog.app

import dev.spectralog.core.signal.HarmonicDistribution

/** What the distribution checkboxes should show for the current waveform. */
internal data class HarmonicSelectionState(
    val oddChecked: Boolean,
    val oddEnabled: Boolean,
    val evenChecked: Boolean,
    val evenEnabled: Boolean,
    val distribution: HarmonicDistribution,
)

/**
 * Keeps the user's odd/even harmonic wishes separate from what the selected
 * waveform can currently synthesize. An unsupported family is disabled and
 * unchecked without overwriting the wish, so switching back to a supporting
 * waveform restores the previous selection (Sine -> Triangle -> Sine no longer
 * silently drops Even harmonics).
 *
 * Half sine has no odd harmonics above the fundamental (k >= 3), but its odd
 * checkbox still selects the fundamental itself, so it stays user-controlled:
 * odd-only leaves the fundamental and even-only matches the documented
 * "even-only has no fundamental" output.
 */
internal object HarmonicSelectionRules {
    fun state(
        oddWanted: Boolean,
        evenWanted: Boolean,
        evenSupported: Boolean,
        harmonicsActive: Boolean,
    ): HarmonicSelectionState {
        val oddChecked = oddWanted
        val evenChecked = evenWanted && evenSupported
        return HarmonicSelectionState(
            oddChecked = oddChecked,
            oddEnabled = harmonicsActive,
            evenChecked = evenChecked,
            evenEnabled = harmonicsActive && evenSupported,
            distribution = distribution(oddChecked, evenChecked),
        )
    }

    fun distribution(oddChecked: Boolean, evenChecked: Boolean): HarmonicDistribution = when {
        oddChecked && evenChecked -> HarmonicDistribution.ALL
        oddChecked -> HarmonicDistribution.ODD
        evenChecked -> HarmonicDistribution.EVEN
        else -> HarmonicDistribution.NONE
    }
}
