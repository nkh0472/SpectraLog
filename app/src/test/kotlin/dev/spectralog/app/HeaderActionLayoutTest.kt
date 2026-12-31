package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM coverage for the main-screen action row packing: single row when the
 * actions fit, two rows when narrow windows or long localized labels make them
 * overflow, and a horizontally scrollable second row when even two rows cannot
 * hold everything. Widths are in px on a device; the packing logic is unit
 * agnostic, so the tests use dp-sized integers at a 411 dp portrait width
 * (available = 411 - 20 dp of scroll-view padding = 391).
 */
class HeaderActionLayoutTest {
    private fun assertKeepsOrderAndCompletes(rows: List<List<Int>>, count: Int) {
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.all { it.isNotEmpty() })
        assertEquals((0 until count).toList(), rows.flatten())
    }

    @Test
    fun allActionsOnOneRowWhenTheyFit() {
        // English at 411 dp: record 116 + quick 54 + Settings 79 + Files 66 + Tuner 74 = 389.
        val widths = listOf(116, 54, 79, 66, 74)
        assertEquals(listOf(listOf(0, 1, 2, 3, 4)), HeaderActionLayout.rows(391, widths))
        // Exact fit still stays on one row; one pixel less wraps the last action.
        assertEquals(listOf(listOf(0, 1, 2, 3, 4)), HeaderActionLayout.rows(389, widths))
        assertEquals(
            listOf(listOf(0, 1, 2, 3), listOf(4)),
            HeaderActionLayout.rows(388, widths),
        )
    }

    @Test
    fun shortChineseLabelsStayOnOneRowAt411dp() {
        // Record 66, quick 52, Settings 52, Files 52, Tools 52 = 274.
        assertEquals(
            listOf(listOf(0, 1, 2, 3, 4)),
            HeaderActionLayout.rows(391, listOf(66, 52, 52, 52, 52)),
        )
    }

    @Test
    fun longRussianLabelsWrapToolsOntoASecondRowAt411dp() {
        // "Запись не ведётся" 135, "Быстро" 70, "Настройки" 91, "Файлы" 63, "Инструменты" 105.
        val widths = listOf(135, 70, 91, 63, 105)
        val rows = HeaderActionLayout.rows(391, widths)
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4)), rows)
        assertKeepsOrderAndCompletes(rows, widths.size)
        assertTrue(rows.all { row -> row.sumOf { widths[it] } <= 391 })
    }

    @Test
    fun longFrenchLabelsKeepOutilsVisibleAt411dp() {
        // "Pas d’enregistrement" 150, "Rapide" 68, "Paramètres" 91, "Fichiers" 75, "Outils" 66.
        val widths = listOf(150, 68, 91, 75, 66)
        val rows = HeaderActionLayout.rows(391, widths)
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4)), rows)
        assertKeepsOrderAndCompletes(rows, widths.size)
        assertTrue(rows.all { row -> row.sumOf { widths[it] } <= 391 })
    }

    @Test
    fun narrowWindowWrapsIntoTwoFullRows() {
        // 220 dp wide window: [record 100 + quick 90] and [Settings 80 + Files 60 + Tools 70].
        val widths = listOf(100, 90, 80, 60, 70)
        val rows = HeaderActionLayout.rows(220, widths)
        assertEquals(listOf(listOf(0, 1), listOf(2, 3, 4)), rows)
        assertKeepsOrderAndCompletes(rows, widths.size)
        assertTrue(rows.all { row -> row.sumOf { widths[it] } <= 220 })
    }

    @Test
    fun extremeFontScaleOverflowsTheSecondRowForHorizontalScroll() {
        // English at 200 % font scale: 778 dp of actions in 391 dp.
        val widths = listOf(232, 108, 158, 132, 148)
        val rows = HeaderActionLayout.rows(391, widths)
        assertEquals(listOf(listOf(0, 1), listOf(2, 3, 4)), rows)
        assertKeepsOrderAndCompletes(rows, widths.size)
        // The second row overflows; the scroll view reveals the remaining actions.
        assertTrue(rows.last().sumOf { widths[it] } > 391)
    }

    @Test
    fun extremelyNarrowWindowKeepsEveryActionOnTheLastRow() {
        val widths = listOf(80, 70, 60, 50, 40)
        val rows = HeaderActionLayout.rows(100, widths)
        assertEquals(listOf(listOf(0), listOf(1, 2, 3, 4)), rows)
        assertKeepsOrderAndCompletes(rows, widths.size)
        assertTrue(rows.last().sumOf { widths[it] } > 100)
    }

    @Test
    fun actionWiderThanTheRowStaysAloneOnItsRow() {
        val widths = listOf(120, 40, 30)
        val rows = HeaderActionLayout.rows(50, widths)
        assertEquals(listOf(listOf(0), listOf(1, 2)), rows)
        assertKeepsOrderAndCompletes(rows, widths.size)
    }

    @Test
    fun noVisibleActionsReturnNoRows() {
        assertEquals(emptyList<List<Int>>(), HeaderActionLayout.rows(391, emptyList()))
    }

    @Test
    fun singleRowLimitKeepsHorizontalScrollFallback() {
        val widths = listOf(80, 70, 60)
        assertEquals(
            listOf(listOf(0, 1, 2)),
            HeaderActionLayout.rows(100, widths, maxRows = 1),
        )
    }
}
