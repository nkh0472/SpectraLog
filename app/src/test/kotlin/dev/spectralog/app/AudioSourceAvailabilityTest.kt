package dev.spectralog.app

import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSourceAvailabilityTest {
    private val allSources = listOf(
        MediaRecorder.AudioSource.UNPROCESSED,
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.DEFAULT,
        MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.CAMCORDER,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
    )

    private fun result(
        vararg sources: Pair<AudioSourcePreset, SourceProbeOutcome>,
        isEmulator: Boolean = false,
        microphonePermissionGranted: Boolean = true,
    ) = CapabilityProbeResult(
        isEmulator = isEmulator,
        microphonePermissionGranted = microphonePermissionGranted,
        sources = sources.map { SourceProbe(it.first, it.second) },
        rates = emptyList(),
        nativeFft = NativeFftOutcome.Available,
        storage = StorageProbeOutcome.Ready("/tmp", 1_000L),
        notifications = NotificationProbeOutcome.NotRequired,
        keepScreenOn = true,
        display = DisplayProbeOutcome.Available(60f),
    )

    // --- which presets are disabled -----------------------------------------

    @Test
    fun onlyFailedProbesAreDisabled() {
        val probe = result(
            AudioSourcePreset.VOICE_COMMUNICATION to SourceProbeOutcome.Failed("busy"),
            AudioSourcePreset.MIC to SourceProbeOutcome.Initialized,
            AudioSourcePreset.DEFAULT to SourceProbeOutcome.FallbackToDefault,
            AudioSourcePreset.CAMCORDER to SourceProbeOutcome.Error("io"),
            AudioSourcePreset.UNPROCESSED to SourceProbeOutcome.NotTested,
            AudioSourcePreset.VOICE_RECOGNITION to SourceProbeOutcome.Initialized,
        )
        assertEquals(setOf(AudioSourcePreset.VOICE_COMMUNICATION), AudioSourceAvailability.unavailablePresets(probe))
    }

    @Test
    fun fallbackUnverifiedAndErrorOutcomesStaySelectable() {
        val probe = result(
            AudioSourcePreset.DEFAULT to SourceProbeOutcome.FallbackToDefault,
            AudioSourcePreset.MIC to SourceProbeOutcome.Error("io"),
            AudioSourcePreset.UNPROCESSED to SourceProbeOutcome.NotTested,
        )
        assertTrue(AudioSourceAvailability.unavailablePresets(probe).isEmpty())
    }

    @Test
    fun emulatorOnlyAndRealDeviceTreatFailedSourcesTheSameWay() {
        val emulator = result(
            AudioSourcePreset.CAMCORDER to SourceProbeOutcome.Failed("unavailable"),
            AudioSourcePreset.MIC to SourceProbeOutcome.Initialized,
            isEmulator = true,
        )
        val device = result(
            AudioSourcePreset.CAMCORDER to SourceProbeOutcome.Failed("unavailable"),
            AudioSourcePreset.MIC to SourceProbeOutcome.Initialized,
            isEmulator = false,
        )
        assertEquals(
            AudioSourceAvailability.unavailablePresets(emulator),
            AudioSourceAvailability.unavailablePresets(device),
        )
        assertEquals(setOf(AudioSourcePreset.CAMCORDER), AudioSourceAvailability.unavailablePresets(emulator))
    }

    @Test
    fun unknownPresetIsNeverDisabled() {
        val probe = result(AudioSourcePreset.UNKNOWN to SourceProbeOutcome.Failed("x"))
        assertTrue(AudioSourceAvailability.unavailablePresets(probe).isEmpty())
    }

    // --- persisted availability ---------------------------------------------

    @Test
    fun permissionMissingKeepsPreviouslyDisabledSources() {
        val previous = setOf(AudioSourcePreset.VOICE_COMMUNICATION)
        val probe = result(
            AudioSourcePreset.MIC to SourceProbeOutcome.NotTested,
            microphonePermissionGranted = false,
        )
        assertEquals(previous, AudioSourceAvailability.persistedUnavailable(probe, previous))
    }

    @Test
    fun grantedRunReplacesPreviouslyDisabledSources() {
        val previous = setOf(AudioSourcePreset.VOICE_COMMUNICATION, AudioSourcePreset.CAMCORDER)
        val probe = result(AudioSourcePreset.MIC to SourceProbeOutcome.Initialized)
        assertTrue(AudioSourceAvailability.persistedUnavailable(probe, previous).isEmpty())
    }

    // --- selectable list and effective source --------------------------------

    @Test
    fun selectableSourcesDropDisabledPresetsAndKeepOrder() {
        val unavailable = setOf(AudioSourcePreset.DEFAULT, AudioSourcePreset.CAMCORDER)
        assertEquals(
            listOf(
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            ),
            AudioSourceAvailability.selectableSources(allSources, unavailable),
        )
    }

    @Test
    fun effectiveSourceKeepsConfiguredSourceWhenAvailable() {
        val unavailable = setOf(AudioSourcePreset.DEFAULT)
        assertEquals(
            MediaRecorder.AudioSource.MIC,
            AudioSourceAvailability.effectiveSource(MediaRecorder.AudioSource.MIC, allSources, unavailable),
        )
    }

    @Test
    fun effectiveSourceFallsBackToFirstAvailableWhenConfiguredIsDisabled() {
        val unavailable = setOf(AudioSourcePreset.DEFAULT)
        assertEquals(
            MediaRecorder.AudioSource.UNPROCESSED,
            AudioSourceAvailability.effectiveSource(MediaRecorder.AudioSource.DEFAULT, allSources, unavailable),
        )
    }

    @Test
    fun effectiveSourceKeepsConfiguredWhenNothingIsSelectable() {
        val unavailable = AudioSourcePreset.entries.filter { it != AudioSourcePreset.UNKNOWN }.toSet()
        assertEquals(
            MediaRecorder.AudioSource.MIC,
            AudioSourceAvailability.effectiveSource(MediaRecorder.AudioSource.MIC, allSources, unavailable),
        )
    }

    @Test
    fun availableSourceLabelsListRemainingInputs() {
        val labels = mapOf(
            MediaRecorder.AudioSource.UNPROCESSED to "Unprocessed",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "Voice recognition",
            MediaRecorder.AudioSource.DEFAULT to "Default",
            MediaRecorder.AudioSource.MIC to "Microphone",
            MediaRecorder.AudioSource.CAMCORDER to "Camcorder",
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "Voice communication",
        )
        val labelsFound = AudioInputFailures.availableSourceLabels(
            all = allSources,
            unavailable = setOf(AudioSourcePreset.DEFAULT),
        ) { labels[it] ?: it.toString() }
        assertEquals(
            listOf("Unprocessed", "Voice recognition", "Microphone", "Camcorder", "Voice communication"),
            labelsFound,
        )
        assertFalse(labelsFound.contains("Default"))
    }

    // --- failure classification ----------------------------------------------

    @Test
    fun typedFailureKeepsItsReason() {
        assertEquals(
            AudioInputFailureReason.START_FAILED,
            AudioInputFailures.classify(AudioInputFailure(AudioInputFailureReason.START_FAILED, "did not start")),
        )
        assertEquals(
            AudioInputFailureReason.INIT_FAILED,
            AudioInputFailures.classify(AudioInputFailure(AudioInputFailureReason.INIT_FAILED)),
        )
    }

    @Test
    fun securityExceptionBecomesPermissionDenied() {
        assertEquals(
            AudioInputFailureReason.PERMISSION_DENIED,
            AudioInputFailures.classify(SecurityException("RECORD_AUDIO permission is not granted")),
        )
    }

    @Test
    fun deviceRouteFailuresBecomeInputUnavailable() {
        assertEquals(
            AudioInputFailureReason.INPUT_DEVICE_UNAVAILABLE,
            AudioInputFailures.classify(IllegalStateException("Preferred input device 7 is unavailable")),
        )
        assertEquals(
            AudioInputFailureReason.INPUT_DEVICE_UNAVAILABLE,
            AudioInputFailures.classify(IllegalStateException("Preferred input device 7 was rejected")),
        )
        assertEquals(
            AudioInputFailureReason.INPUT_DEVICE_UNAVAILABLE,
            AudioInputFailures.classify(IllegalStateException("No capture input attempt was available")),
        )
    }

    @Test
    fun initAndStartFailureMessagesAreDistinguished() {
        assertEquals(
            AudioInputFailureReason.INIT_FAILED,
            AudioInputFailures.classify(
                IllegalStateException("AudioRecord init failed for source 6 channel LEFT route -1"),
            ),
        )
        assertEquals(
            AudioInputFailureReason.START_FAILED,
            AudioInputFailures.classify(IllegalStateException("The audio device did not start")),
        )
    }

    @Test
    fun unknownFailureFallsBackToUnknownReason() {
        assertEquals(AudioInputFailureReason.UNKNOWN, AudioInputFailures.classify(RuntimeException("boom")))
        assertEquals(AudioInputFailureReason.UNKNOWN, AudioInputFailures.classify(null))
    }
}
