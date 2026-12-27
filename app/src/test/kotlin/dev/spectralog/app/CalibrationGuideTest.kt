package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationGuideTest {
    @Test
    fun frequencyResponseIsRecommendedBeforeSplOffset() {
        assertEquals(
            listOf(CalibrationKind.FREQUENCY_RESPONSE, CalibrationKind.SPL_OFFSET),
            CalibrationGuide.recommendedOrder,
        )
        assertTrue(CalibrationGuide.isRecommendedFirst(CalibrationKind.FREQUENCY_RESPONSE))
        assertFalse(CalibrationGuide.isRecommendedFirst(CalibrationKind.SPL_OFFSET))
    }

    @Test
    fun bothCalibrationStepsAreCoveredInOrder() {
        assertEquals(CalibrationKind.entries.toSet(), CalibrationGuide.recommendedOrder.toSet())
        assertEquals(CalibrationKind.entries.size, CalibrationGuide.recommendedOrder.size)
    }

    @Test
    fun onboardingOpensTheRecommendedCalibrationFirst() {
        assertEquals(
            SettingsActivity.CALIBRATION_FREQUENCY_RESPONSE,
            CalibrationGuide.onboardingDeepLink(),
        )
    }
}
