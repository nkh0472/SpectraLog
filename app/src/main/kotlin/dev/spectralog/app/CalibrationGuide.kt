package dev.spectralog.app

/** The two microphone calibration steps the app guides the user through. */
enum class CalibrationKind {
    /** Multi-band: levels the response differences between the measured bands. */
    FREQUENCY_RESPONSE,

    /** Single reference level: aligns the overall absolute sound pressure level. */
    SPL_OFFSET,
}

/**
 * Pure ordering rules for calibration guidance. The frequency-response
 * calibration addresses the response across frequencies (multi-band); the SPL
 * offset calibration uses one reference level to align the absolute level on
 * top of that curve (single point). Doing frequency response first keeps the
 * SPL offset from being skewed by uneven band response.
 */
object CalibrationGuide {
    val recommendedOrder: List<CalibrationKind> = listOf(
        CalibrationKind.FREQUENCY_RESPONSE,
        CalibrationKind.SPL_OFFSET,
    )

    fun isRecommendedFirst(kind: CalibrationKind): Boolean =
        recommendedOrder.first() == kind

    /**
     * Settings deep-link that opens the calibration the first-run flow should
     * guide the user to before the other one.
     */
    fun onboardingDeepLink(): String = when (recommendedOrder.first()) {
        CalibrationKind.FREQUENCY_RESPONSE -> SettingsActivity.CALIBRATION_FREQUENCY_RESPONSE
        // SPL offset has no first-run deep link yet; keep the guided FR wizard
        // as the entry point until it does.
        CalibrationKind.SPL_OFFSET -> SettingsActivity.CALIBRATION_FREQUENCY_RESPONSE
    }
}
