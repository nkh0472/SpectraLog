package dev.spectralog.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the main header's single-row versus scrollable-row decision. */
class MainHeaderLayoutTest {
    private fun fits(
        available: Int,
        title: Int,
        actions: Int,
    ): Boolean = MainHeaderLayout.fitsSingleRow(
        availableWidthPx = available,
        toolbarPaddingPx = 20,
        titleWidthPx = title,
        actionsWidthPx = actions,
        slackPx = 8,
    )

    @Test
    fun narrowPortraitFallsBackToScrollableActionRow() {
        // 320 dp phone with English labels: actions include the compact record
        // control (116), quick parameters (48), Settings (73), Files (60) and
        // Tuner (63) = 360 px of dp-scaled width.
        assertFalse(fits(available = 320, title = 97, actions = 360))
        // Typical 411 dp portrait phone.
        assertFalse(fits(available = 411, title = 97, actions = 360))
    }

    @Test
    fun wideHeaderIsUsedOnlyWhenEverythingFits() {
        // 20 + 97 + 360 + 8 = 485.
        assertFalse(fits(available = 480, title = 97, actions = 360))
        assertTrue(fits(available = 490, title = 97, actions = 360))
        assertTrue(fits(available = 540, title = 97, actions = 360))
    }

    @Test
    fun recordControlWidthIsCountedInsideTheActionRow() {
        // Without the compact record control the English actions are 244 px,
        // which would fit at 480 (20 + 97 + 244 + 8 = 369). Because the record
        // control now lives in the actions row, 480 must fall back.
        assertFalse(fits(available = 480, title = 97, actions = 360))
        // Same row fits once the extra 116 px is available.
        assertTrue(fits(available = 490, title = 97, actions = 360))
    }

    @Test
    fun longLocalizedLabelsAtDoubleFontScaleFallBackToTwoRows() {
        // German labels at 200% font scale: measured title, and actions that
        // already include the record control at the start of the row.
        assertFalse(fits(available = 540, title = 194, actions = 739))
        assertFalse(fits(available = 720, title = 194, actions = 739))
        assertTrue(fits(available = 1080, title = 194, actions = 739))
    }

    @Test
    fun titleOwnRowPredicateDoesNotSubtractRecordControlWidth() {
        // The title's own row only loses toolbar padding now.
        assertFalse(
            MainHeaderLayout.titleNeedsOwnRow(
                availableWidthPx = 320,
                toolbarPaddingPx = 20,
                minTitleWidthPx = 65,
            ),
        )
        // 320 dp at 200%: 300 dp remain, so the record control no longer
        // squeezes the title below its 122 dp minimum.
        assertFalse(
            MainHeaderLayout.titleNeedsOwnRow(
                availableWidthPx = 320,
                toolbarPaddingPx = 20,
                minTitleWidthPx = 122,
            ),
        )
        // A row narrower than the padding plus minimum title still needs the
        // caller to keep the title on its own row.
        assertTrue(
            MainHeaderLayout.titleNeedsOwnRow(
                availableWidthPx = 120,
                toolbarPaddingPx = 20,
                minTitleWidthPx = 122,
            ),
        )
        assertFalse(
            MainHeaderLayout.titleNeedsOwnRow(
                availableWidthPx = 411,
                toolbarPaddingPx = 20,
                minTitleWidthPx = 122,
            ),
        )
    }
}
