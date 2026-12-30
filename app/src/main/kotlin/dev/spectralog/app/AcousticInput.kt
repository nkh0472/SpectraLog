package dev.spectralog.app

/** Result of parsing the THD fundamental frequency field. */
internal sealed class FundamentalCheck {
    data class Ok(val hz: Float) : FundamentalCheck()
    object Empty : FundamentalCheck()
    object NotANumber : FundamentalCheck()
    data class OutOfRange(val minHz: Float, val maxHz: Float) : FundamentalCheck()
}

/**
 * Pure validation of the numeric inputs on the acoustic screens. The Android
 * text fields only clean the text (comma to dot); every limit lives here so it
 * can be unit-tested on the JVM and the same factory methods below pick the
 * matching localized error message.
 */
internal object AcousticInput {

    const val MIN_FUNDAMENTAL_HZ = 20f
    const val MAX_FUNDAMENTAL_HZ = 20000f
    const val MIN_RPM = 30f
    const val MAX_RPM = 60000f
    const val MIN_ENGINE_ORDER = 1
    const val MAX_ENGINE_ORDER = 32

    /**
     * Validates a THD fundamental: 20–20000 Hz. The acoustic screens capture at
     * 48 kHz (Nyquist 24 kHz), so every value in that range is always below
     * Nyquist; there is no separate above-Nyquist outcome. [minCycles] is
     * checked by the analyzer afterwards because it also depends on how long
     * the capture ran.
     */
    fun parseFundamental(text: String): FundamentalCheck {
        val raw = text.trim().replace(',', '.')
        if (raw.isEmpty()) return FundamentalCheck.Empty
        val hz = raw.toFloatOrNull()
        if (hz == null || !hz.isFinite()) return FundamentalCheck.NotANumber
        if (hz < MIN_FUNDAMENTAL_HZ || hz > MAX_FUNDAMENTAL_HZ) {
            return FundamentalCheck.OutOfRange(MIN_FUNDAMENTAL_HZ, MAX_FUNDAMENTAL_HZ)
        }
        return FundamentalCheck.Ok(hz)
    }

    /** Manual RPM for order analysis; null when unparsable or outside 30–60000. */
    fun parseRpm(text: String): Float? {
        val raw = text.trim().replace(',', '.')
        val rpm = raw.toFloatOrNull() ?: return null
        return if (rpm.isFinite() && rpm >= MIN_RPM && rpm <= MAX_RPM) rpm else null
    }

    /** Engine order of the tracked peak for peak-tracking RPM; 1–32, whole numbers. */
    fun parseEngineOrder(text: String): Int? {
        val order = text.trim().toIntOrNull() ?: return null
        return if (order in MIN_ENGINE_ORDER..MAX_ENGINE_ORDER) order else null
    }
}
