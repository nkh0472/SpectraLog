package dev.spectralog.app

import dev.spectralog.core.acoustics.Rt60BandResult
import dev.spectralog.core.acoustics.Rt60Result

/**
 * Display-layer confidence policy for RT60 band results.
 *
 * [dev.spectralog.core.acoustics.Rt60Analyzer] reports every regression it
 * could fit together with its coefficient of determination (R² = 1 - SSres /
 * SStot; 1 = perfect straight line). A very short or noise-dominated decay can
 * still yield a regression and a large, physically meaningless time (for
 * example 35 s EDT in a small room) while the R² shows the fit is poor. The
 * core analyzer keeps returning the raw fit; this policy decides what the RT60
 * screen is allowed to present.
 *
 * A regression whose R² is below [MIN_R_SQUARED] explains less than half of
 * the decay curve's variance, so its slope is not a usable decay rate: the
 * value is rendered as the dash placeholder and the band is reported by
 * [lowConfidenceBands] so the screen can say which bands were hidden.
 *
 * 0.5 is deliberately lenient: clean exponential decays (and even moderately
 * curved EDCs) fit well above 0.9, while the short, noise-dominated fits seen
 * on the tablet verification (R² ≈ 0.25) fall clearly below it.
 */
internal object Rt60Readout {

    /** Minimum R² for a fitted EDT / T20 / T30 to be displayed as a number. */
    const val MIN_R_SQUARED = 0.5f

    /** True when [rSquared] is present and at least [MIN_R_SQUARED]. */
    fun isReliable(rSquared: Float?): Boolean =
        rSquared != null && rSquared.isFinite() && rSquared >= MIN_R_SQUARED

    /**
     * Formats one fitted time (EDT, T20 or T30). A missing fit and a
     * low-confidence R² both render as the dash placeholder, so the table
     * never shows a time whose regression is not trustworthy.
     */
    fun seconds(value: Float?, rSquared: Float?): String =
        if (isReliable(rSquared)) AcousticReadout.seconds(value) else AcousticReadout.PLACEHOLDER

    /**
     * True when the band has at least one fit whose R² is below the threshold.
     * Bands without any fit are simply unavailable, not low-confidence.
     */
    fun isLowConfidence(band: Rt60BandResult): Boolean = listOf(
        band.edtRSquared,
        band.t20RSquared,
        band.t30RSquared,
    ).any { it != null && it.isFinite() && it < MIN_R_SQUARED }

    /** Bands whose values were hidden because of a low R², in result order. */
    fun lowConfidenceBands(result: Rt60Result): List<Rt60BandResult> =
        result.bands.filter(::isLowConfidence)
}
