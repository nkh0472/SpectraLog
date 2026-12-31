package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM coverage for the recording control's fixed-width budget: the width is the
 * same in every state because it is derived from the widest label, never from
 * the label currently shown. Widths are dp-sized integers; the arithmetic is
 * unit agnostic, so the caller's px inputs scale the same way.
 */
class RecordControlLayoutTest {
    private fun width(
        labels: List<Int>,
        minimum: Int = 48,
        start: Int = 4,
        indicator: Int = 14,
        gap: Int = 4,
        end: Int = 6,
        slack: Int = 2,
    ): Int = RecordControlLayout.requiredWidthPx(
        minimumWidthPx = minimum,
        paddingStartPx = start,
        indicatorPx = indicator,
        indicatorGapPx = gap,
        paddingEndPx = end,
        slackPx = slack,
        labelWidthsPx = labels,
    )

    @Test
    fun widthUsesTheWidestStateLabelNotTheCurrentOne() {
        // Idle "Not recorded" 70, replay "Replay" 42, elapsed "00:00:00" 55: 4+14+4+70+6+2 = 100.
        assertEquals(100, width(listOf(70, 42, 55)))
        // The same state set in a different order yields the same width.
        assertEquals(100, width(listOf(55, 70, 42)))
        assertEquals(100, width(listOf(42, 55, 70)))
    }

    @Test
    fun shortElapsedFrameDoesNotShrinkTheControl() {
        // While recording the visible label is "0:04" (≈28 dp), shorter than the idle label.
        // Including the elapsed-label width in the state set must not change the budget, which
        // keeps covering the idle label plus 2 dp of slack.
        val idleAndReplay = width(listOf(70, 42))
        val allStates = width(listOf(70, 42, 55))
        assertEquals(idleAndReplay, allStates)
        assertEquals(4 + 14 + 4 + 70 + 6 + 2, allStates)
    }

    @Test
    fun widthFallsBackToTheMinimumTouchTarget() {
        // 4+14+4+10+6+2 = 40 < 48, so the wrapper's 48 dp minimum wins.
        assertEquals(48, width(listOf(10)))
        assertEquals(48, width(listOf(12, 14)))
    }

    @Test
    fun emptyLabelsUseTheMinimumWidth() {
        assertEquals(48, width(emptyList()))
    }

    @Test
    fun widthIncludesPaddingIndicatorGapAndSlack() {
        // 12 + 14 + 4 + 100 + 8 + 3 = 141.
        assertEquals(
            141,
            width(listOf(100), start = 12, gap = 4, end = 8, slack = 3, indicator = 14),
        )
        // A zero slack still covers the widest label plus its padding.
        assertEquals(128, width(listOf(100), slack = 0))
    }
}
