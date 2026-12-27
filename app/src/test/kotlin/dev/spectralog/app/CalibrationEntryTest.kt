package dev.spectralog.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationEntryTest {
    @Test
    fun stopsOnlyPlainLiveMonitoring() {
        assertTrue(
            CalibrationEntry.shouldStopLiveMonitoring(
                capturing = true,
                recording = false,
                replaying = false,
            ),
        )
        assertFalse(
            CalibrationEntry.shouldStopLiveMonitoring(
                capturing = true,
                recording = true,
                replaying = false,
            ),
        )
        assertFalse(
            CalibrationEntry.shouldStopLiveMonitoring(
                capturing = false,
                recording = false,
                replaying = true,
            ),
        )
        assertFalse(
            CalibrationEntry.shouldStopLiveMonitoring(
                capturing = false,
                recording = false,
                replaying = false,
            ),
        )
    }
}
