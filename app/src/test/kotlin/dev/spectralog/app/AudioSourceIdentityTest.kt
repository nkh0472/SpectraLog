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

        override fun channelLabel(channel: InputChannel): String = when (channel) {
            InputChannel.MONO -> "Mono"
            InputChannel.LEFT -> "Left channel"
            InputChannel.RIGHT -> "Right channel"
        }

        override fun systemDefaultInput(): String = "System default input"
        override fun requestedInputRoute(label: String): String = "$label (requested)"
        override fun inputDescriptor(source: String, channel: String, route: String): String =
            "$source · Channel: $channel · Input: $route"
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

    @Test
    fun monoSystemDefaultKeepsLegacyDescriptorAndMetadata() {
        val identity = CaptureSourceIdentity.Device(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            initializedPreset = AudioSourcePreset.UNPROCESSED,
            usedFallback = false,
        )

        assertEquals(InputChannel.MONO, identity.requestedChannel)
        assertEquals(InputChannel.MONO, identity.initializedChannel)
        assertFalse(identity.channelFallback)
        assertNull(identity.requestedInputRoute)
        assertNull(identity.initializedInputRoute)
        assertFalse(identity.inputRouteFallback)
        assertEquals("Preset: Unprocessed", identity.metadataSource(text))
        assertEquals("Listening · Preset: Unprocessed", identity.status(false, text))
    }

    @Test
    fun stereoChannelSuccessDescribesChannelAndRouteInStatusAndMetadata() {
        val identity = CaptureSourceIdentity.Device(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            initializedPreset = AudioSourcePreset.UNPROCESSED,
            usedFallback = false,
            requestedChannel = InputChannel.LEFT,
            initializedChannel = InputChannel.LEFT,
        )

        val expected = "Preset: Unprocessed · Channel: Left channel · Input: System default input"
        assertEquals(expected, identity.metadataSource(text))
        assertEquals("Listening · $expected", identity.status(false, text))
        assertEquals("Recording · $expected", identity.status(true, text))
        // Legacy "Preset: <label>" is not used once a channel is involved.
        assertFalse(identity.status(true, text) == "Recording · Preset: Unprocessed")
    }

    @Test
    fun stereoChannelFallbackToMonoIsReportedAsFallback() {
        val identity = CaptureSourceIdentity.Device(
            requestedPreset = AudioSourcePreset.DEFAULT,
            initializedPreset = AudioSourcePreset.DEFAULT,
            usedFallback = false,
            requestedChannel = InputChannel.RIGHT,
            initializedChannel = InputChannel.MONO,
        )
        val requested =
            "Preset: Default · Channel: Right channel · Input: System default input"
        val initialized =
            "Preset: Default · Channel: Mono · Input: System default input"

        assertTrue(identity.channelFallback)
        assertEquals(initialized, identity.metadataSource(text))
        assertEquals(
            "$requested unavailable — fell back to $initialized",
            identity.status(true, text),
        )
    }

    @Test
    fun confirmedRouteUsesDeviceLabelButUnconfirmedShowsRequestedMarker() {
        val route = InputRoute(deviceId = 7, label = "USB audio")
        val confirmed = CaptureSourceIdentity.Device(
            requestedPreset = AudioSourcePreset.MIC,
            initializedPreset = AudioSourcePreset.MIC,
            usedFallback = false,
            requestedInputRoute = route,
            initializedInputRoute = route,
            inputRouteFallback = false,
            inputRouteConfirmed = true,
        )
        val unconfirmed = confirmed.copy(inputRouteConfirmed = false)

        assertEquals(
            "Preset: Microphone · Channel: Mono · Input: USB audio",
            confirmed.metadataSource(text),
        )
        assertEquals(
            "Preset: Microphone · Channel: Mono · Input: USB audio (requested)",
            unconfirmed.metadataSource(text),
        )
        // An accepted but unobserved preference is never presented as confirmed.
        assertEquals(
            "Listening · Preset: Microphone · Channel: Mono · Input: USB audio (requested)",
            unconfirmed.status(false, text),
        )
        assertEquals(
            "Listening · Preset: Microphone · Channel: Mono · Input: USB audio",
            confirmed.status(false, text),
        )
    }

    @Test
    fun routeFallbackToSystemDefaultIsReportedHonestly() {
        val requestedRoute = InputRoute(deviceId = 9, label = "Wired headset")
        val identity = CaptureSourceIdentity.Device(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            initializedPreset = AudioSourcePreset.UNPROCESSED,
            usedFallback = false,
            requestedChannel = InputChannel.LEFT,
            initializedChannel = InputChannel.LEFT,
            requestedInputRoute = requestedRoute,
            initializedInputRoute = null,
            inputRouteFallback = true,
        )
        val requested =
            "Preset: Unprocessed · Channel: Left channel · Input: Wired headset"
        val initialized =
            "Preset: Unprocessed · Channel: Left channel · Input: System default input"

        assertEquals(initialized, identity.metadataSource(text))
        assertEquals(
            "$requested unavailable — fell back to $initialized",
            identity.status(true, text),
        )
    }

    @Test
    fun observedDifferentRouteIsReportedAsInitializedAndFallback() {
        val identity = CaptureSourceIdentity.Device(
            requestedPreset = AudioSourcePreset.DEFAULT,
            initializedPreset = AudioSourcePreset.DEFAULT,
            usedFallback = false,
            requestedInputRoute = InputRoute(deviceId = 7, label = "USB audio"),
            initializedInputRoute = InputRoute(deviceId = 3, label = "Built-in microphone"),
            inputRouteFallback = true,
            inputRouteConfirmed = true,
        )
        val requested =
            "Preset: Default · Channel: Mono · Input: USB audio"
        val initialized =
            "Preset: Default · Channel: Mono · Input: Built-in microphone"

        assertEquals(initialized, identity.metadataSource(text))
        assertEquals(
            "$requested unavailable — fell back to $initialized",
            identity.status(false, text),
        )
    }

    @Test
    fun deviceIdentityRejectsInconsistentChannelAndRouteClaims() {
        try {
            CaptureSourceIdentity.Device(
                requestedPreset = AudioSourcePreset.DEFAULT,
                initializedPreset = AudioSourcePreset.DEFAULT,
                usedFallback = false,
                requestedChannel = InputChannel.LEFT,
                initializedChannel = InputChannel.RIGHT,
                channelFallback = false,
            )
            fail("a changed channel must be marked as channel fallback")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            CaptureSourceIdentity.Device(
                requestedPreset = AudioSourcePreset.DEFAULT,
                initializedPreset = AudioSourcePreset.DEFAULT,
                usedFallback = false,
                requestedChannel = InputChannel.LEFT,
                initializedChannel = InputChannel.RIGHT,
                channelFallback = true,
            )
            fail("channel fallback must initialize MONO")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            CaptureSourceIdentity.Device(
                requestedPreset = AudioSourcePreset.DEFAULT,
                initializedPreset = AudioSourcePreset.DEFAULT,
                usedFallback = false,
                inputRouteConfirmed = true,
            )
            fail("a confirmed route must have an initialized route")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            CaptureSourceIdentity.Device(
                requestedPreset = AudioSourcePreset.DEFAULT,
                initializedPreset = AudioSourcePreset.DEFAULT,
                usedFallback = false,
                requestedInputRoute = InputRoute(8, "USB audio"),
                inputRouteFallback = false,
            )
            fail("route fallback flag must match a missing/different initialized route")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }
}
