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
        record: Int,
    ): Boolean = MainHeaderLayout.fitsSingleRow(
        availableWidthPx = available,
        toolbarPaddingPx = 20,
        titleWidthPx = title,
        actionsWidthPx = actions,
        recordWidthPx = record,
        recordGapPx = 6,
        slackPx = 8,
    )

    @Test
    fun narrowPortraitFallsBackToScrollableActionRow() {
        // 320 dp phone with English labels including the 48 dp quick-params button.
        assertFalse(fits(available = 320, title = 97, actions = 248, record = 131))
        // Typical 411 dp portrait phone.
        assertFalse(fits(available = 411, title = 97, actions = 248, record = 131))
    }

    @Test
    fun wideHeaderIsUsedOnlyWhenEverythingFits() {
        assertFalse(fits(available = 480, title = 97, actions = 248, record = 131))
        assertTrue(fits(available = 510, title = 97, actions = 248, record = 131))
        assertTrue(fits(available = 540, title = 97, actions = 248, record = 131))
    }

    @Test
    fun longLocalizedLabelsAtDoubleFontScaleFallBackToTwoRows() {
        // German labels at 200% font scale: measured title, actions and record widths.
        assertFalse(fits(available = 540, title = 194, actions = 559, record = 241))
        assertFalse(fits(available = 720, title = 194, actions = 559, record = 241))
        assertTrue(fits(available = 1080, title = 194, actions = 559, record = 241))
    }
}
