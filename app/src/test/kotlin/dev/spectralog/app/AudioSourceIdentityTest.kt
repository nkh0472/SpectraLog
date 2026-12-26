package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AudioSourceIdentityTest {
    private val text = TestStrings()

    private class FakeHandle(val preset: AudioSourcePreset) {
        var started = false
        var releaseCount = 0
    }

    private class TestStrings : CaptureSourceStrings {
        override fun sourceLabel(preset: AudioSourcePreset): String = when (preset) {
            AudioSourcePreset.DEFAULT -> "Default"
            AudioSourcePreset.UNPROCESSED -> "Unprocessed"
            AudioSourcePreset.VOICE_RECOGNITION -> "Voice recognition"
            AudioSourcePreset.MIC -> "Microphone"
            AudioSourcePreset.CAMCORDER -> "Camcorder"
            AudioSourcePreset.VOICE_COMMUNICATION -> "Voice communication"
            AudioSourcePreset.UNKNOWN -> "Unknown source preset"
        }

        override fun testSignal(): String = "Test signal"
        override fun presetLabel(source: String): String = "Preset: $source"
        override fun statusListening(source: String): String = "Listening · $source"
        override fun statusRecording(source: String): String = "Recording · $source"
        override fun statusFallback(requested: String, initialized: String): String =
            "$requested unavailable — fell back to $initialized"
    }

    @Test
    fun preferredPresetSuccessKeepsRequestedAndInitializedPreset() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.UNPROCESSED,
            open = { preset -> FakeHandle(preset).also { opened += it } },
            isInitialized = { true },
            start = { it.started = true },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        val success = result as AudioSourceResolution.Success
        assertEquals(AudioSourcePreset.UNPROCESSED, success.identity.requestedPreset)
        assertEquals(AudioSourcePreset.UNPROCESSED, success.identity.initializedPreset)
        assertFalse(success.identity.usedFallback)
        assertTrue(success.handle.started)
        assertEquals(listOf(AudioSourcePreset.UNPROCESSED), opened.map { it.preset })
        assertTrue(opened.all { it.releaseCount == 0 })
        assertNull(success.identity.physicalMicrophoneIdentity)
        assertNull(success.identity.audioProcessing)

        assertEquals("Recording · Preset: Unprocessed", success.identity.status(true, text))
        assertEquals("Listening · Preset: Unprocessed", success.identity.status(false, text))
        assertEquals("Preset: Unprocessed", success.identity.metadataSource(text))
    }

    @Test
    fun initializationFailureFallsBackToDefaultAndReleasesPreferredHandle() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.UNPROCESSED,
            open = { preset -> FakeHandle(preset).also { opened += it } },
            isInitialized = { it.preset != AudioSourcePreset.UNPROCESSED },
            start = { it.started = true },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        val success = result as AudioSourceResolution.Success
        assertEquals(AudioSourcePreset.UNPROCESSED, success.identity.requestedPreset)
        assertEquals(AudioSourcePreset.DEFAULT, success.identity.initializedPreset)
        assertTrue(success.identity.usedFallback)
        assertEquals(
            listOf(AudioSourcePreset.UNPROCESSED, AudioSourcePreset.DEFAULT),
            opened.map { it.preset },
        )
        assertEquals(1, opened[0].releaseCount)
        assertEquals(0, opened[1].releaseCount)
        assertTrue(opened[1].started)
        assertFalse(opened[0].started)
        assertEquals(
            "Unprocessed unavailable — fell back to Preset: Default",
            success.identity.status(true, text),
        )
        assertEquals("Preset: Default", success.identity.metadataSource(text))
        assertFalse(success.identity.metadataSource(text).contains("Unprocessed"))
        assertNull(success.identity.physicalMicrophoneIdentity)
        assertNull(success.identity.audioProcessing)
    }

    @Test
    fun bothPresetsFailingReleasesEveryAcquiredHandle() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.VOICE_RECOGNITION,
            open = { preset -> FakeHandle(preset).also { opened += it } },
            isInitialized = { false },
            start = { it.started = true },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        assertTrue(result is AudioSourceResolution.Failure)
        assertEquals(
            listOf(AudioSourcePreset.VOICE_RECOGNITION, AudioSourcePreset.DEFAULT),
            opened.map { it.preset },
        )
        assertTrue(opened.all { it.releaseCount == 1 })
        assertTrue(opened.none { it.started })
        assertEquals(
            "init failed for DEFAULT",
            (result as AudioSourceResolution.Failure).error.message,
        )
    }

    @Test
    fun defaultRequestFailureDoesNotRetryDefault() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.DEFAULT,
            open = { preset -> FakeHandle(preset).also { opened += it } },
            isInitialized = { false },
            start = { it.started = true },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        assertTrue(result is AudioSourceResolution.Failure)
        assertEquals(listOf(AudioSourcePreset.DEFAULT), opened.map { it.preset })
        assertEquals(1, opened.single().releaseCount)
        assertFalse(opened.single().started)
    }

    @Test
    fun openFailureUsesFallbackWithoutTryToReleaseUnacquiredHandle() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.CAMCORDER,
            open = { preset ->
                if (preset == AudioSourcePreset.CAMCORDER) {
                    throw SecurityException("cannot open camcorder")
                }
                FakeHandle(preset).also { opened += it }
            },
            isInitialized = { true },
            start = { it.started = true },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        val success = result as AudioSourceResolution.Success
        assertEquals(AudioSourcePreset.CAMCORDER, success.identity.requestedPreset)
        assertEquals(AudioSourcePreset.DEFAULT, success.identity.initializedPreset)
        assertTrue(success.identity.usedFallback)
        assertEquals(listOf(AudioSourcePreset.DEFAULT), opened.map { it.preset })
        assertTrue(opened.single().started)
    }

    @Test
    fun startFailureIsFinalAndReleasesTheHandleWithoutFallback() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.MIC,
            open = { preset -> FakeHandle(preset).also { opened += it } },
            isInitialized = { true },
            start = { throw IllegalStateException("start failed") },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        assertTrue(result is AudioSourceResolution.Failure)
        assertEquals(listOf(AudioSourcePreset.MIC), opened.map { it.preset })
        assertEquals(1, opened.single().releaseCount)
        assertEquals(
            "start failed",
            (result as AudioSourceResolution.Failure).error.message,
        )
    }

    @Test
    fun inspectionFailureReleasesHandleAndUsesFallback() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.VOICE_COMMUNICATION,
            open = { preset -> FakeHandle(preset).also { opened += it } },
            isInitialized = { handle ->
                if (handle.preset == AudioSourcePreset.VOICE_COMMUNICATION) {
                    throw IllegalStateException("state unavailable")
                }
                true
            },
            start = { it.started = true },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        val success = result as AudioSourceResolution.Success
        assertTrue(success.identity.usedFallback)
        assertEquals(1, opened[0].releaseCount)
        assertEquals(0, opened[1].releaseCount)
        assertTrue(opened[1].started)
    }

    @Test
    fun releaseFailureDoesNotMaskResolutionOrLeakState() {
        val opened = mutableListOf<FakeHandle>()
        val result = AudioSourceResolver.open(
            requested = AudioSourcePreset.UNPROCESSED,
            open = { preset -> FakeHandle(preset).also { opened += it } },
            isInitialized = { it.preset != AudioSourcePreset.UNPROCESSED },
            start = { it.started = true },
            release = { throw IllegalStateException("release failed") },
            initFailure = { IllegalStateException("init failed for $it") },
        )

        val success = result as AudioSourceResolution.Success
        assertEquals(AudioSourcePreset.DEFAULT, success.identity.initializedPreset)
        assertTrue(success.identity.usedFallback)
        assertEquals(
            listOf(AudioSourcePreset.UNPROCESSED, AudioSourcePreset.DEFAULT),
            opened.map { it.preset },
        )
    }

    @Test
    fun syntheticInputHasNoDevicePresetOrFallback() {
        val identity = CaptureSourceIdentity.TestSignal

        assertNull(identity.requestedPreset)
        assertNull(identity.initializedPreset)
        assertFalse(identity.usedFallback)
        assertNull(identity.physicalMicrophoneIdentity)
        assertNull(identity.audioProcessing)
        assertEquals("Listening · Test signal", identity.status(false, text))
        assertEquals("Recording · Test signal", identity.status(true, text))
        assertEquals("Test signal", identity.metadataSource(text))
        assertFalse(identity.status(true, text).contains("Preset"))
        assertFalse(identity.metadataSource(text).contains("Default"))
    }

    @Test
    fun unknownPresetIsLabelledAsUnknownAndStatusMatchesMetadata() {
        val identity = CaptureSourceIdentity.Device(
            requestedPreset = AudioSourcePreset.UNKNOWN,
            initializedPreset = AudioSourcePreset.UNKNOWN,
            usedFallback = false,
        )

        assertEquals("Preset: Unknown source preset", identity.metadataSource(text))
        assertEquals("Listening · Preset: Unknown source preset", identity.status(false, text))
        assertFalse(identity.status(false, text).contains("fell back"))
        assertNull(identity.physicalMicrophoneIdentity)
        assertNull(identity.audioProcessing)
    }

    @Test
    fun deviceIdentityRejectsFallbackClaimedForPreferredSuccess() {
        try {
            CaptureSourceIdentity.Device(
                requestedPreset = AudioSourcePreset.UNPROCESSED,
                initializedPreset = AudioSourcePreset.DEFAULT,
                usedFallback = false,
            )
            fail("initialized preset different from requested without fallback must fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            CaptureSourceIdentity.Device(
                requestedPreset = AudioSourcePreset.DEFAULT,
                initializedPreset = AudioSourcePreset.DEFAULT,
                usedFallback = true,
            )
            fail("fallback must require a requested preset other than DEFAULT")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }
}
