package dev.spectralog.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

class ScopeFormatTest {
    private lateinit var previousLocale: Locale

    @Before
    fun setUp() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        Locale.setDefault(previousLocale)
    }

    @Test
    fun trimsTrailingZerosAndNormalizesNegativeZero() {
        assertEquals("1.235", formatScopeNumber(1.23456f))
        assertEquals("1", formatScopeNumber(1.0f))
        assertEquals("0", formatScopeNumber(-0.0001f))
    }

    @Test
    fun formatsNonFiniteValuesAsDash() {
        assertEquals("—", formatScopeNumber(Float.NaN))
        assertEquals("—", formatScopeNumber(Float.POSITIVE_INFINITY))
        assertEquals("—", formatScopeNumber(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun scopeRangesExposeExpectedMaxima() {
        assertEquals(null, ScopeRange.AUTO.maxAbs)
        assertEquals(1f, ScopeRange.FULL.maxAbs)
        assertEquals(0.5f, ScopeRange.HALF.maxAbs)
        assertEquals(0.25f, ScopeRange.QUARTER.maxAbs)
        assertEquals(0.1f, ScopeRange.TENTH.maxAbs)
    }
}
