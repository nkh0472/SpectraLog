package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the resolver that turns a requested preset, preferred input
 * route and logical channel into an initialized capture, including the exact
 * fallback order and the honesty rules for the reported identity.
 */
class CaptureInputResolverTest {
    private class FakeHandle(val attempt: InputAttempt) {
        var started = false
        var releaseCount = 0
    }

    private val route7 = InputRoute(7, "USB audio")
    private val route3 = InputRoute(3, "Built-in microphone")

    private fun resolve(
        requestedPreset: AudioSourcePreset = AudioSourcePreset.UNPROCESSED,
        requestedChannel: InputChannel = InputChannel.LEFT,
        requestedRoute: InputRoute? = route7,
        availableRouteIds: Set<Int> = setOf(7),
        observe: (FakeHandle) -> InputRoute? = { null },
        inspect: (FakeHandle) -> Boolean = { true },
        open: (InputAttempt) -> FakeHandle = { FakeHandle(it) },
        start: (FakeHandle) -> Unit = { it.started = true },
        release: (FakeHandle) -> Unit = { it.releaseCount++ },
        opened: MutableList<FakeHandle> = mutableListOf(),
    ): AudioSourceResolution<FakeHandle> =
        CaptureInputResolver.open(
            requestedPreset = requestedPreset,
            requestedChannel = requestedChannel,
            requestedRoute = requestedRoute,
            availableRouteIds = availableRouteIds,
            open = { attempt -> open(attempt).also { opened += it } },
            inspect = { handle, _ -> inspect(handle) },
            start = start,
            observeRoute = observe,
            release = release,
            initFailure = { attempt ->
                IllegalStateException(
                    "init failed for ${attempt.preset} ${attempt.channel} ${attempt.routeId}",
                )
            },
        )

    @Test
    fun attemptOrderCoversChannelRouteThenPresetFallback() {
        val attempts = CaptureInputPlan.attempts(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            requestedRouteId = 7,
            requestedChannel = InputChannel.LEFT,
            availableRouteIds = setOf(7),
        )
        assertEquals(
            listOf(
                InputAttempt(AudioSourcePreset.UNPROCESSED, 7, InputChannel.LEFT),
                InputAttempt(AudioSourcePreset.UNPROCESSED, 0, InputChannel.LEFT),
                InputAttempt(AudioSourcePreset.UNPROCESSED, 7, InputChannel.MONO),
                InputAttempt(AudioSourcePreset.UNPROCESSED, 0, InputChannel.MONO),
                InputAttempt(AudioSourcePreset.DEFAULT, 7, InputChannel.LEFT),
                InputAttempt(AudioSourcePreset.DEFAULT, 0, InputChannel.LEFT),
                InputAttempt(AudioSourcePreset.DEFAULT, 7, InputChannel.MONO),
                InputAttempt(AudioSourcePreset.DEFAULT, 0, InputChannel.MONO),
            ),
            attempts,
        )
    }

    @Test
    fun attemptOrderOmitsUnavailableRouteAndDuplicates() {
        val monoDefault = CaptureInputPlan.attempts(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedRouteId = 0,
            requestedChannel = InputChannel.MONO,
            availableRouteIds = emptySet(),
        )
        assertEquals(
            listOf(InputAttempt(AudioSourcePreset.DEFAULT, 0, InputChannel.MONO)),
            monoDefault,
        )

        val unavailableRoute = CaptureInputPlan.attempts(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedRouteId = 99,
            requestedChannel = InputChannel.RIGHT,
            availableRouteIds = setOf(7),
        )
        assertEquals(
            listOf(
                InputAttempt(AudioSourcePreset.DEFAULT, 0, InputChannel.RIGHT),
                InputAttempt(AudioSourcePreset.DEFAULT, 0, InputChannel.MONO),
            ),
            unavailableRoute,
        )

        // A stale route id can never be requested again even if it is not listed.
        val routeWithNoChannel = CaptureInputPlan.attempts(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedRouteId = 7,
            requestedChannel = InputChannel.MONO,
            availableRouteIds = setOf(7),
        )
        assertEquals(
            listOf(
                InputAttempt(AudioSourcePreset.DEFAULT, 7, InputChannel.MONO),
                InputAttempt(AudioSourcePreset.DEFAULT, 0, InputChannel.MONO),
            ),
            routeWithNoChannel,
        )
    }

    @Test
    fun defaultMonoSystemInputHasNoFallbackAndKeepsLegacyIdentity() {
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedChannel = InputChannel.MONO,
            requestedRoute = null,
            availableRouteIds = emptySet(),
            opened = opened,
        )
        val success = result as AudioSourceResolution.Success
        assertEquals(1, opened.size)
        assertTrue(success.handle.started)
        val id = success.identity
        assertFalse(id.usedFallback)
        assertEquals(InputChannel.MONO, id.requestedChannel)
        assertEquals(InputChannel.MONO, id.initializedChannel)
        assertFalse(id.channelFallback)
        assertNull(id.requestedInputRoute)
        assertNull(id.initializedInputRoute)
        assertFalse(id.inputRouteFallback)
        assertFalse(id.inputRouteConfirmed)
    }

    @Test
    fun stereoFailureFallsBackToMonoOnTheSameRouteAndReportsIt() {
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedChannel = InputChannel.LEFT,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            inspect = { it.attempt.channel == InputChannel.MONO },
            observe = { if (it.attempt.routeId == 7) route7 else null },
            opened = opened,
        )
        val success = result as AudioSourceResolution.Success
        assertEquals(
            listOf(
                InputAttempt(AudioSourcePreset.DEFAULT, 7, InputChannel.LEFT),
                InputAttempt(AudioSourcePreset.DEFAULT, 0, InputChannel.LEFT),
                InputAttempt(AudioSourcePreset.DEFAULT, 7, InputChannel.MONO),
            ),
            opened.map { it.attempt },
        )
        assertEquals(1, opened[0].releaseCount)
        assertEquals(1, opened[1].releaseCount)
        assertEquals(0, opened[2].releaseCount)
        assertTrue(opened[2].started)
        assertFalse(opened[0].started)
        val id = success.identity
        assertTrue(id.channelFallback)
        assertEquals(InputChannel.LEFT, id.requestedChannel)
        assertEquals(InputChannel.MONO, id.initializedChannel)
        assertEquals(route7, id.initializedInputRoute)
        assertTrue(id.inputRouteConfirmed)
        assertFalse(id.inputRouteFallback)
        assertFalse(id.usedFallback)
    }

    @Test
    fun preferredRouteRejectedDuringOpenFallsBackToSystemDefault() {
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            requestedChannel = InputChannel.MONO,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            open = { attempt ->
                if (attempt.routeId == 7) {
                    throw IllegalStateException("Preferred input device 7 was rejected")
                }
                FakeHandle(attempt)
            },
            opened = opened,
        )
        val success = result as AudioSourceResolution.Success
        val id = success.identity
        assertEquals(
            listOf(
                InputAttempt(AudioSourcePreset.UNPROCESSED, 0, InputChannel.MONO),
            ),
            opened.map { it.attempt },
        )
        assertFalse(id.usedFallback)
        assertEquals(AudioSourcePreset.UNPROCESSED, id.initializedPreset)
        assertTrue(id.inputRouteFallback)
        assertEquals(route7, id.requestedInputRoute)
        assertNull(id.initializedInputRoute)
        assertFalse(id.inputRouteConfirmed)
    }

    @Test
    fun preferredRouteFailureRetriesWithoutRouteBeforeMonoChannel() {
        // With a stereo selection, both routes are tried for the stereo request
        // before the channel is downgraded to mono.
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.MIC,
            requestedChannel = InputChannel.RIGHT,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            inspect = { it.attempt.channel == InputChannel.MONO && it.attempt.routeId == 0 },
            opened = opened,
        )
        val success = result as AudioSourceResolution.Success
        assertEquals(
            listOf(
                InputAttempt(AudioSourcePreset.MIC, 7, InputChannel.RIGHT),
                InputAttempt(AudioSourcePreset.MIC, 0, InputChannel.RIGHT),
                InputAttempt(AudioSourcePreset.MIC, 7, InputChannel.MONO),
                InputAttempt(AudioSourcePreset.MIC, 0, InputChannel.MONO),
            ),
            opened.map { it.attempt },
        )
        assertTrue(opened.take(3).all { it.releaseCount == 1 && !it.started })
        val id = success.identity
        assertFalse(id.usedFallback)
        assertTrue(id.channelFallback)
        assertTrue(id.inputRouteFallback)
        assertEquals(InputChannel.MONO, id.initializedChannel)
        assertNull(id.initializedInputRoute)
        assertNull(id.requestedInputRoute?.let { id.initializedInputRoute })
    }

    @Test
    fun observedRouteConfirmedWhenItMatchesPreference() {
        val result = resolve(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedChannel = InputChannel.MONO,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            observe = { route7 },
        )
        val id = (result as AudioSourceResolution.Success).identity
        assertEquals(route7, id.initializedInputRoute)
        assertTrue(id.inputRouteConfirmed)
        assertFalse(id.inputRouteFallback)
    }

    @Test
    fun observedDifferentRouteIsReportedNotHidden() {
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            requestedChannel = InputChannel.MONO,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            observe = { route3 },
            opened = opened,
        )
        val id = (result as AudioSourceResolution.Success).identity
        assertEquals(route3, id.initializedInputRoute)
        assertTrue(id.inputRouteConfirmed)
        assertTrue(id.inputRouteFallback)
        assertEquals(route7, id.requestedInputRoute)
        // The platform chose route 3 even though the preferred route was accepted.
        assertEquals(
            "Preset: Unprocessed · Channel: Mono · Input: Built-in microphone",
            id.metadataSource(TestStrings),
        )
        assertEquals(1, opened.size)
    }

    @Test
    fun unobservedPreferredRouteIsReportedAsRequestedNotConfirmed() {
        val result = resolve(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedChannel = InputChannel.MONO,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            observe = { null },
        )
        val id = (result as AudioSourceResolution.Success).identity
        assertEquals(route7, id.initializedInputRoute)
        assertFalse(id.inputRouteConfirmed)
        assertFalse(id.inputRouteFallback)
        assertEquals(
            "Preset: Default · Channel: Mono · Input: USB audio (requested)",
            id.metadataSource(TestStrings),
        )
    }

    @Test
    fun openAndInspectFailuresRetryInOrderAndInitFailureIsReportedWhenAllFail() {
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedChannel = InputChannel.LEFT,
            requestedRoute = null,
            availableRouteIds = emptySet(),
            open = { attempt ->
                if (attempt.channel == InputChannel.LEFT) {
                    throw IllegalArgumentException("stereo unsupported")
                }
                FakeHandle(attempt)
            },
            inspect = { it.attempt.routeId == 123 },
            opened = opened,
        )
        assertTrue(result is AudioSourceResolution.Failure)
        assertEquals(
            "init failed for DEFAULT MONO 0",
            (result as AudioSourceResolution.Failure).error.message,
        )
        assertEquals(1, opened.single().releaseCount)
        assertFalse(opened.single().started)
    }

    @Test
    fun inspectionExceptionReleasesHandleAndContinues() {
        val opened = mutableListOf<FakeHandle>()
        var inspections = 0
        val result = resolve(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            requestedChannel = InputChannel.MONO,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            inspect = { handle ->
                inspections++
                if (inspections == 1) throw IllegalStateException("state unavailable")
                true
            },
            opened = opened,
        )
        val success = result as AudioSourceResolution.Success
        assertEquals(0, success.handle.releaseCount)
        assertEquals(1, opened.first().releaseCount)
        assertEquals(2, opened.size)
    }

    @Test
    fun startFailureIsFinalAndReleasesOnlyThatHandle() {
        val opened = mutableListOf<FakeHandle>()
        val attempts = mutableListOf<InputAttempt>()
        val result = CaptureInputResolver.open(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            requestedChannel = InputChannel.LEFT,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            open = { attempt -> FakeHandle(attempt).also { opened += it; attempts += attempt } },
            inspect = { _, _ -> true },
            start = { throw IllegalStateException("start failed") },
            observeRoute = { null },
            release = { it.releaseCount++ },
            initFailure = { IllegalStateException("init failed") },
        )
        assertTrue(result is AudioSourceResolution.Failure)
        assertEquals("start failed", (result as AudioSourceResolution.Failure).error.message)
        assertEquals(
            listOf(InputAttempt(AudioSourcePreset.UNPROCESSED, 7, InputChannel.LEFT)),
            attempts,
        )
        assertEquals(1, opened.single().releaseCount)
        assertFalse(opened.single().started)
    }

    @Test
    fun presetFallbackHappensOnlyAfterEveryInputCombinationFails() {
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.UNPROCESSED,
            requestedChannel = InputChannel.RIGHT,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            inspect = { it.attempt.preset == AudioSourcePreset.DEFAULT },
            opened = opened,
        )
        val success = result as AudioSourceResolution.Success
        assertEquals(
            listOf(
                AudioSourcePreset.UNPROCESSED to InputChannel.RIGHT,
                AudioSourcePreset.UNPROCESSED to InputChannel.RIGHT,
                AudioSourcePreset.UNPROCESSED to InputChannel.MONO,
                AudioSourcePreset.UNPROCESSED to InputChannel.MONO,
                AudioSourcePreset.DEFAULT to InputChannel.RIGHT,
            ),
            opened.map { it.attempt.preset to it.attempt.channel },
        )
        assertEquals(4, opened.take(4).sumOf { it.releaseCount })
        assertTrue(success.identity.usedFallback)
        assertFalse(success.identity.channelFallback)
        assertEquals(InputChannel.RIGHT, success.identity.initializedChannel)
        assertEquals(AudioSourcePreset.DEFAULT, success.identity.initializedPreset)
        assertEquals(
            "Preset: Unprocessed · Channel: Right channel · Input: USB audio unavailable — " +
                "fell back to Preset: Default · Channel: Right channel · Input: USB audio (requested)",
            success.identity.status(true, TestStrings),
        )
    }

    @Test
    fun observeRouteExceptionIsTreatedAsUnobservedAndDoesNotFailCapture() {
        val result = resolve(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedChannel = InputChannel.MONO,
            requestedRoute = route7,
            availableRouteIds = setOf(7),
            observe = { throw IllegalStateException("routing unavailable") },
        )
        val success = result as AudioSourceResolution.Success
        assertEquals(route7, success.identity.initializedInputRoute)
        assertFalse(success.identity.inputRouteConfirmed)
        assertFalse(success.identity.inputRouteFallback)
    }

    @Test
    fun releaseFailureDuringFallbackDoesNotMaskResolution() {
        val opened = mutableListOf<FakeHandle>()
        val result = resolve(
            requestedPreset = AudioSourcePreset.DEFAULT,
            requestedChannel = InputChannel.LEFT,
            requestedRoute = null,
            availableRouteIds = emptySet(),
            inspect = { it.attempt.channel == InputChannel.MONO },
            release = { throw IllegalStateException("release failed") },
            opened = opened,
        )
        val success = result as AudioSourceResolution.Success
        assertEquals(InputChannel.MONO, success.identity.initializedChannel)
        assertEquals(2, opened.size)
    }
}

private object TestStrings : CaptureSourceStrings {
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
