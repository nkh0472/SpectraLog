package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterfallDifferenceTest {
    @Test
    fun zeroDifferenceMapsToMidPalette() {
        assertEquals(128, waterfallDifferencePaletteIndex(0f))
        assertEquals(128, waterfallDifferenceStoredByte(0f).toInt() and 0xFF)
    }

    @Test
    fun differenceRangeIsSymmetricAroundZero() {
        assertEquals(0, waterfallDifferencePaletteIndex(-30f))
        assertEquals(255, waterfallDifferencePaletteIndex(30f))
        assertEquals(1, waterfallDifferenceStoredByte(-30f).toInt() and 0xFF)
        assertEquals(255, waterfallDifferenceStoredByte(30f).toInt() and 0xFF)
    }

    @Test
    fun differenceValuesOutsideRangeClamp() {
        assertEquals(0, waterfallDifferencePaletteIndex(-90f))
        assertEquals(255, waterfallDifferencePaletteIndex(90f))
        assertEquals(1, waterfallDifferenceStoredByte(-90f).toInt() and 0xFF)
        assertEquals(255, waterfallDifferenceStoredByte(90f).toInt() and 0xFF)
    }

    @Test
    fun storedDifferenceIsMonotonic() {
        var previous = 0
        for (diff in listOf(-30f, -20f, -10f, 0f, 10f, 20f, 30f)) {
            val byte = waterfallDifferenceStoredByte(diff).toInt() and 0xFF
            assertTrue("byte $byte should be in 1..255", byte in 1..255)
            assertTrue("byte should not decrease", byte >= previous)
            previous = byte
        }
    }
}
