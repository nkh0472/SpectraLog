package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumPeak
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorHudTest {
    private fun peak(bin: Int, hz: Float, db: Float) = SpectrumPeak(bin, hz, db)

    @Test
    fun liveMonitoringHidesStatusDetailParamsOutputsAndSlot() {
        val input = HudInput(
            capturing = true,
            hasStatus = true,
            hasDetail = true,
        )
        assertTrue(MonitorHud.isLiveMonitoring(input))
        val rows = MonitorHud.visibleRows(input)
        assertFalse(rows.contains(HudRowKey.STATUS))
        assertFalse(rows.contains(HudRowKey.DETAIL))
        assertFalse(rows.contains(HudRowKey.OUTPUTS))
        assertFalse(rows.contains(HudRowKey.PARAMS))
        assertFalse(rows.contains(HudRowKey.SLOT))
        assertFalse(MonitorHud.showSlot(input))
    }

    @Test
    fun recordingShowsStatusOutputsAndSlot() {
        val input = HudInput(capturing = true, recording = true, hasStatus = true)
        assertFalse(MonitorHud.isLiveMonitoring(input))
        val rows = MonitorHud.visibleRows(input)
        assertTrue(rows.contains(HudRowKey.STATUS))
        assertTrue(rows.contains(HudRowKey.OUTPUTS))
        assertTrue(rows.contains(HudRowKey.SLOT))
        assertTrue(rows.contains(HudRowKey.PARAMS))
        assertTrue(MonitorHud.showSlot(input))
    }

    @Test
    fun replayShowsOutputsButHidesStatusAndFormat() {
        val replay = MonitorHud.visibleRows(HudInput(replaying = true, hasStatus = true))
        assertFalse(replay.contains(HudRowKey.STATUS))
        assertFalse(replay.contains(HudRowKey.PARAMS))
        assertTrue(replay.contains(HudRowKey.OUTPUTS))

        val idle = MonitorHud.visibleRows(HudInput(hasStatus = true))
        assertFalse(idle.contains(HudRowKey.STATUS))
        assertFalse(idle.contains(HudRowKey.PARAMS))
        assertFalse(idle.contains(HudRowKey.OUTPUTS))
        assertTrue(idle.contains(HudRowKey.SLOT))
    }

    @Test
    fun pausedShowsSlotButHidesStatusFormatAndOutputs() {
        val input = HudInput(paused = true, hasStatus = true)
        assertFalse(MonitorHud.isLiveMonitoring(input))
        assertTrue(MonitorHud.isEffectivelyPaused(input))
        val rows = MonitorHud.visibleRows(input)
        assertFalse(rows.contains(HudRowKey.STATUS))
        assertFalse(rows.contains(HudRowKey.PARAMS))
        assertTrue(rows.contains(HudRowKey.SLOT))
        assertFalse(rows.contains(HudRowKey.OUTPUTS))
    }

    @Test
    fun statusAndFormatRowsAreHiddenDuringLiveMonitoring() {
        val rows = MonitorHud.visibleRows(HudInput(capturing = true, hasStatus = true))
        assertFalse(rows.contains(HudRowKey.STATUS))
        assertFalse(rows.contains(HudRowKey.PARAMS))
        assertFalse(rows.contains(HudRowKey.SLOT))
        assertFalse(rows.contains(HudRowKey.VALIDATION))
    }

    @Test
    fun errorStatusIsVisibleInEveryState() {
        val live = MonitorHud.visibleRows(
            HudInput(capturing = true, hasStatus = true, error = true),
        )
        assertTrue(live.contains(HudRowKey.STATUS))

        val paused = MonitorHud.visibleRows(HudInput(paused = true, hasStatus = true, error = true))
        assertTrue(paused.contains(HudRowKey.STATUS))

        val replay = MonitorHud.visibleRows(HudInput(replaying = true, hasStatus = true, error = true))
        assertTrue(replay.contains(HudRowKey.STATUS))

        val idle = MonitorHud.visibleRows(HudInput(hasStatus = true, error = true))
        assertTrue(idle.contains(HudRowKey.STATUS))

        val tuner = MonitorHud.visibleRows(
            HudInput(tunerMode = true, hasStatus = true, error = true),
        )
        assertEquals(listOf(HudRowKey.STATUS), tuner)
    }

    @Test
    fun recordingWhilePauseIntentIsSetStillShowsStatusAndFormat() {
        // Starting/continuing a recording while the pause intent is set does
        // not pause the recording; status and format rows stay visible.
        val input = HudInput(
            paused = true,
            capturing = true,
            recording = true,
            hasStatus = true,
        )
        assertFalse(MonitorHud.isEffectivelyPaused(input))
        val rows = MonitorHud.visibleRows(input)
        assertTrue(rows.contains(HudRowKey.STATUS))
        assertTrue(rows.contains(HudRowKey.PARAMS))
        assertTrue(rows.contains(HudRowKey.OUTPUTS))
    }

    @Test
    fun pauseIntentDoesNotSuppressRecordingReplayOrTuner() {
        val recording = HudInput(
            paused = true,
            capturing = true,
            recording = true,
            hasStatus = true,
        )
        assertFalse(MonitorHud.isEffectivelyPaused(recording))
        val recordRows = MonitorHud.visibleRows(recording)
        assertTrue(recordRows.contains(HudRowKey.STATUS))
        assertTrue(recordRows.contains(HudRowKey.OUTPUTS))

        val replay = HudInput(paused = true, replaying = true)
        assertFalse(MonitorHud.isEffectivelyPaused(replay))
        assertTrue(MonitorHud.visibleRows(replay).contains(HudRowKey.OUTPUTS))

        val tuner = HudInput(paused = true, tunerMode = true)
        assertFalse(MonitorHud.isEffectivelyPaused(tuner))
        assertTrue(MonitorHud.visibleRows(tuner).isEmpty())
    }

    @Test
    fun tunerModeHasNoHudRows() {
        assertTrue(MonitorHud.visibleRows(HudInput(tunerMode = true, capturing = true)).isEmpty())
    }

    @Test
    fun levelRowsAndDynamicRowsFollowInputs() {
        val input = HudInput(
            capturing = true,
            hasLevel = true,
            hasCursor = true,
            otherSignalCount = 5,
            hasBaseline = true,
            showSplOffset = true,
            showLoudness = true,
            showWeighting = true,
        )
        val rows = MonitorHud.visibleRows(input)
        assertTrue(rows.contains(HudRowKey.RMS))
        assertTrue(rows.contains(HudRowKey.PEAK))
        assertTrue(rows.contains(HudRowKey.CURSOR))
        assertTrue(rows.contains(HudRowKey.SIGNALS_HEADER))
        assertEquals(MonitorHud.MAX_OTHER_SIGNALS, rows.count { it == HudRowKey.SIGNAL })
        assertTrue(rows.contains(HudRowKey.BASELINE))
        assertTrue(rows.contains(HudRowKey.SPL_OFFSET))
        assertTrue(rows.contains(HudRowKey.LOUDNESS))
        assertTrue(rows.contains(HudRowKey.WEIGHTING))
    }

    @Test
    fun optionalRowsAreHiddenWhenAbsent() {
        val rows = MonitorHud.visibleRows(HudInput(capturing = true))
        assertFalse(rows.contains(HudRowKey.RMS))
        assertFalse(rows.contains(HudRowKey.PEAK))
        assertFalse(rows.contains(HudRowKey.CURSOR))
        assertFalse(rows.contains(HudRowKey.SIGNALS_HEADER))
        assertFalse(rows.contains(HudRowKey.BASELINE))
    }

    @Test
    fun recordOnlyRecordingShowsOnlySessionRows() {
        val rows = MonitorHud.visibleRows(
            HudInput(
                capturing = true,
                recording = true,
                recordOnlyRecording = true,
                hasStatus = true,
                hasDetail = true,
                hasValidation = true,
                hasLevel = true,
                otherSignalCount = 2,
            ),
        )
        assertEquals(
            listOf(
                HudRowKey.STATUS,
                HudRowKey.DETAIL,
                HudRowKey.VALIDATION,
                HudRowKey.OUTPUTS,
                HudRowKey.NOTE,
            ),
            rows,
        )
    }

    @Test
    fun detailAndValidationRowsAreInsertedWhenPresent() {
        val rows = MonitorHud.visibleRows(
            HudInput(
                capturing = true,
                recording = true,
                hasStatus = true,
                hasDetail = true,
                hasValidation = true,
            ),
        )
        assertEquals(HudRowKey.STATUS, rows[0])
        assertEquals(HudRowKey.DETAIL, rows[1])
        assertEquals(HudRowKey.VALIDATION, rows[2])
    }

    @Test
    fun validationRowStaysVisibleWhileLiveMonitoring() {
        val rows = MonitorHud.visibleRows(HudInput(capturing = true, hasValidation = true))
        assertTrue(rows.contains(HudRowKey.VALIDATION))
        assertFalse(rows.contains(HudRowKey.STATUS))
    }

    @Test
    fun otherSignalsExcludeStrongestAndCapAtThree() {
        val peaks = listOf(
            peak(1, 1000f, -10f),
            peak(2, 2000f, -20f),
            peak(3, 3000f, -30f),
            peak(4, 4000f, -40f),
            peak(5, 5000f, -50f),
        )
        val others = MonitorHud.otherSignals(peaks)
        assertEquals(3, others.size)
        assertEquals(listOf(2000f, 3000f, 4000f), others.map { it.frequencyHz })
        assertTrue(MonitorHud.otherSignals(listOf(peaks[0])).isEmpty())
        assertTrue(MonitorHud.otherSignals(emptyList()).isEmpty())
        assertEquals(0, MonitorHud.otherSignalCount(0))
        assertEquals(0, MonitorHud.otherSignalCount(1))
        assertEquals(3, MonitorHud.otherSignalCount(9))
    }

    @Test
    fun signalRelativeDbIsRelativeToStrongest() {
        assertEquals(-10f, MonitorHud.signalRelativeDb(-20f, -10f), 0.001f)
        assertEquals(0f, MonitorHud.signalRelativeDb(-10f, -10f), 0.001f)
    }

    @Test
    fun recordElapsedFormatsMinutesAndHours() {
        assertEquals("0:00", RecordElapsed.format(0L))
        assertEquals("0:00", RecordElapsed.format(-500L))
        assertEquals("0:59", RecordElapsed.format(59_999L))
        assertEquals("1:00", RecordElapsed.format(60_000L))
        assertEquals("12:05", RecordElapsed.format(725_000L))
        assertEquals("59:59", RecordElapsed.format(3_599_000L))
        assertEquals("1:00:00", RecordElapsed.format(3_600_000L))
        assertEquals("1:02:03", RecordElapsed.format(3_723_000L))
        assertEquals("100:00:00", RecordElapsed.format(360_000_000L))
    }

    @Test
    fun peakLabelShowsFrequencyAndLevelWithoutIndex() {
        assertEquals("1.00 kHz -12.3 dB", PeakLabel.format(1000f, -12.3f))
        assertEquals("440 Hz -4.0 dB", PeakLabel.format(440f, -4.0f))
        assertEquals("12.50 kHz -100.0 dB", PeakLabel.format(12_500f, -100f))
        assertFalse(PeakLabel.format(1000f, -12.3f).startsWith("1 "))
    }

    @Test
    fun peakLabelHandlesInvalidValues() {
        assertEquals("—", PeakLabel.formatFrequency(Float.NaN))
        assertEquals("—", PeakLabel.formatFrequency(-5f))
        assertEquals("—", PeakLabel.formatFrequency(Float.POSITIVE_INFINITY))
        assertEquals("—", PeakLabel.formatLevel(Float.NaN))
        assertEquals("200 Hz —", PeakLabel.format(200f, Float.NaN))
    }

    @Test
    fun pauseOnlyAppliesToLiveMonitoring() {
        assertTrue(
            MonitorPause.canPause(
                tunerMode = false,
                capturing = true,
                recording = false,
                replaying = false,
                blackout = false,
            ),
        )
        assertFalse(
            MonitorPause.canPause(
                tunerMode = false,
                capturing = true,
                recording = true,
                replaying = false,
                blackout = false,
            ),
        )
        assertFalse(
            MonitorPause.canPause(
                tunerMode = false,
                capturing = false,
                recording = false,
                replaying = false,
                blackout = false,
            ),
        )
        assertFalse(
            MonitorPause.canPause(
                tunerMode = true,
                capturing = true,
                recording = false,
                replaying = false,
                blackout = false,
            ),
        )
        assertFalse(
            MonitorPause.canPause(
                tunerMode = false,
                capturing = false,
                recording = false,
                replaying = true,
                blackout = false,
            ),
        )
        assertFalse(
            MonitorPause.canPause(
                tunerMode = false,
                capturing = true,
                recording = false,
                replaying = false,
                blackout = true,
            ),
        )
    }

    @Test
    fun pauseControlVisibilityFollowsState() {
        assertTrue(
            MonitorPause.showsPauseControl(
                tunerMode = false,
                replaying = false,
                recording = false,
                liveCapturing = true,
                paused = false,
            ),
        )
        assertTrue(
            MonitorPause.showsPauseControl(
                tunerMode = false,
                replaying = false,
                recording = false,
                liveCapturing = false,
                paused = true,
            ),
        )
        assertFalse(
            MonitorPause.showsPauseControl(
                tunerMode = false,
                replaying = false,
                recording = false,
                liveCapturing = false,
                paused = false,
            ),
        )
        assertFalse(
            MonitorPause.showsPauseControl(
                tunerMode = true,
                replaying = false,
                recording = false,
                liveCapturing = false,
                paused = true,
            ),
        )
        assertFalse(
            MonitorPause.showsPauseControl(
                tunerMode = false,
                replaying = true,
                recording = false,
                liveCapturing = false,
                paused = true,
            ),
        )
        assertFalse(
            MonitorPause.showsPauseControl(
                tunerMode = false,
                replaying = false,
                recording = true,
                liveCapturing = false,
                paused = true,
            ),
        )
    }

    @Test
    fun pausedMonitoringDoesNotAutoStartOnResume() {
        assertFalse(
            MonitorPause.shouldAutoStartOnResume(
                tunerMode = false,
                paused = true,
                sessionIdle = true,
                permissionRequestInFlight = false,
            ),
        )
        assertTrue(
            MonitorPause.shouldAutoStartOnResume(
                tunerMode = false,
                paused = false,
                sessionIdle = true,
                permissionRequestInFlight = false,
            ),
        )
        assertFalse(
            MonitorPause.shouldAutoStartOnResume(
                tunerMode = false,
                paused = false,
                sessionIdle = true,
                permissionRequestInFlight = true,
            ),
        )
        // Tuner mode runs regardless of pause intent; leaving it restores the pause.
        assertTrue(
            MonitorPause.shouldAutoStartOnResume(
                tunerMode = true,
                paused = true,
                sessionIdle = true,
                permissionRequestInFlight = false,
            ),
        )
        assertTrue(
            MonitorPause.shouldAutoStartOnResume(
                tunerMode = true,
                paused = false,
                sessionIdle = true,
                permissionRequestInFlight = false,
            ),
        )
    }

    @Test
    fun framesAreDroppedOnlyWhilePauseIsEffective() {
        assertFalse(
            MonitorPause.frameAllowed(
                paused = true,
                tunerMode = false,
                recording = false,
                replaying = false,
                active = true,
            ),
        )
        assertTrue(
            MonitorPause.frameAllowed(
                paused = false,
                tunerMode = false,
                recording = false,
                replaying = false,
                active = true,
            ),
        )
        assertTrue(
            MonitorPause.frameAllowed(
                paused = true,
                tunerMode = false,
                recording = true,
                replaying = false,
                active = true,
            ),
        )
        assertTrue(
            MonitorPause.frameAllowed(
                paused = true,
                tunerMode = false,
                recording = false,
                replaying = true,
                active = true,
            ),
        )
        assertFalse(
            MonitorPause.frameAllowed(
                paused = false,
                tunerMode = true,
                recording = false,
                replaying = false,
                active = true,
            ),
        )
        assertFalse(
            MonitorPause.frameAllowed(
                paused = false,
                tunerMode = false,
                recording = false,
                replaying = false,
                active = false,
            ),
        )
    }

    @Test
    fun historyRowIsShownInTheHudAndCanBeHidden() {
        val shown = MonitorHud.visibleRows(HudInput(hasLevel = true))
        assertTrue(shown.contains(HudRowKey.HISTORY))
        // History sits after the recording params and before the level rows.
        assertTrue(shown.indexOf(HudRowKey.HISTORY) < shown.indexOf(HudRowKey.RMS))

        val hidden = MonitorHud.visibleRows(HudInput(hasLevel = true, showHistory = false))
        assertFalse(hidden.contains(HudRowKey.HISTORY))
        assertTrue(hidden.contains(HudRowKey.RMS))

        // Tuner mode and record-only sessions keep their existing short rows.
        assertFalse(MonitorHud.visibleRows(HudInput(tunerMode = true)).contains(HudRowKey.HISTORY))
        val recordOnly = MonitorHud.visibleRows(
            HudInput(
                hasStatus = true,
                recording = true,
                recordOnlyRecording = true,
                showHistory = true,
                showAdvancedStats = true,
            ),
        )
        assertFalse(recordOnly.contains(HudRowKey.HISTORY))
        assertFalse(recordOnly.contains(HudRowKey.LEQ))
    }

    @Test
    fun advancedRowsAreOffByDefaultAndAppendWhenEnabled() {
        val base = HudInput(hasLevel = true, hasCursor = true)
        val off = MonitorHud.visibleRows(base)
        assertFalse(off.contains(HudRowKey.LEQ))
        assertFalse(off.contains(HudRowKey.CREST))
        assertFalse(off.contains(HudRowKey.PERCENTILES))

        val on = MonitorHud.visibleRows(base.copy(showAdvancedStats = true))
        assertTrue(on.contains(HudRowKey.LEQ))
        assertTrue(on.contains(HudRowKey.CREST))
        assertTrue(on.contains(HudRowKey.PERCENTILES))
        // Realtime advanced rows come after the ordinary level rows and before the slot row.
        assertTrue(on.indexOf(HudRowKey.LEQ) > on.indexOf(HudRowKey.CURSOR))
        assertTrue(on.indexOf(HudRowKey.PERCENTILES) < on.indexOf(HudRowKey.SLOT))
        // The advanced toggle never changes the base rows.
        assertEquals(
            off,
            on.filter {
                it != HudRowKey.LEQ && it != HudRowKey.CREST && it != HudRowKey.PERCENTILES
            },
        )
    }
}
