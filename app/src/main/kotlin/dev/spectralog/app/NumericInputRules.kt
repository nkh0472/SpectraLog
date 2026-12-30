package dev.spectralog.app

/**
 * Pure text rules for numeric input fields.
 *
 * Android's number/decimal key listener only accepts the decimal separator of
 * the input locale, so an en-US keyboard rejects a typed comma and "1,5"
 * becomes "15". Normalizing a comma decimal separator to a dot before the key
 * listener sees it lets both "1,5" and "1.5" reach the parsers, which already
 * accept either separator.
 */
object NumericInputRules {
    /** Replaces every comma decimal separator with a dot; other text is unchanged. */
    fun normalizeDecimal(text: String): String = text.replace(',', '.')
}
