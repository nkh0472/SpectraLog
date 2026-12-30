package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JVM coverage for decimal comma acceptance in the shared numeric input fields. */
class NumericInputRulesTest {
    @Test
    fun commaDecimalSeparatorIsNormalizedToDot() {
        assertEquals("1.5", NumericInputRules.normalizeDecimal("1,5"))
        assertEquals("-0.25", NumericInputRules.normalizeDecimal("-0,25"))
        assertEquals("1234.567", NumericInputRules.normalizeDecimal("1234,567"))
        assertEquals("1.5 and 2.5", NumericInputRules.normalizeDecimal("1,5 and 2,5"))
    }

    @Test
    fun textWithoutCommaIsUnchanged() {
        assertEquals("1.5", NumericInputRules.normalizeDecimal("1.5"))
        assertEquals("123", NumericInputRules.normalizeDecimal("123"))
        assertEquals("", NumericInputRules.normalizeDecimal(""))
        assertEquals("12", NumericInputRules.normalizeDecimal("12"))
    }
}
