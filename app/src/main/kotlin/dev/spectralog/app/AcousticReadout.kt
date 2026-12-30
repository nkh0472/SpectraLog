package dev.spectralog.app

import java.util.Locale

/**
 * Pure formatting helpers shared by the acoustic measurement screens (RT60,
 * room modes, THD and order analysis). Unavailable or non-finite values render
 * as an em dash so the result tables keep their column alignment.
 */
internal object AcousticReadout {

    const val PLACEHOLDER = "—"

    fun seconds(value: Float?, decimals: Int = 2): String = number(value, decimals)

    fun hz(value: Float?, decimals: Int = 1): String = number(value, decimals)

    fun db(value: Float?, decimals: Int = 1): String = number(value, decimals)

    fun percent(value: Float?, decimals: Int = 2): String = number(value, decimals)

    fun amplitude(value: Float?, decimals: Int = 4): String = number(value, decimals)

    fun rSquared(value: Float?): String = number(value, 2)

    fun rpm(value: Float?): String = number(value, 0)

    /** Order axis label: whole orders print as integers, others keep two decimals. */
    fun order(value: Float?): String {
        if (value == null || !value.isFinite()) return PLACEHOLDER
        if (value == value.toInt().toFloat()) {
            return String.format(Locale.US, "%d", value.toInt())
        }
        return String.format(Locale.US, "%.2f", value)
    }

    /** "125 Hz" style octave band label; fractional centers keep one decimal. */
    fun bandLabel(centerHz: Float): String {
        val text = if (centerHz == centerHz.toInt().toFloat()) {
            String.format(Locale.US, "%d", centerHz.toInt())
        } else {
            String.format(Locale.US, "%.1f", centerHz)
        }
        return "$text Hz"
    }

    /** THD/THD+N pair: "1.23 % (-38.2 dB)" or the dash placeholder when unmeasurable. */
    fun thdPercentWithDb(percent: Float?, db: Float?): String {
        if (percent == null || !percent.isFinite()) return PLACEHOLDER
        if (db == null || !db.isFinite()) {
            return String.format(Locale.US, "%.2f %%", percent)
        }
        return String.format(Locale.US, "%.2f %% (%.1f dB)", percent, db)
    }

    private fun number(value: Float?, decimals: Int): String {
        if (value == null || !value.isFinite()) return PLACEHOLDER
        return String.format(Locale.US, "%.${decimals}f", value)
    }
}
