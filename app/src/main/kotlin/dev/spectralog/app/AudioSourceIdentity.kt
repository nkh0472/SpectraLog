package dev.spectralog.app

/**
 * An Android `MediaRecorder.AudioSource` preset requested by the user.
 *
 * A preset is a request, not an observation: the platform may ignore or alter
 * it, and it neither identifies the physical microphone nor proves that any
 * processing stage is present or absent. [UNKNOWN] represents a persisted
 * integer that does not match a known preset.
 */
enum class AudioSourcePreset {
    DEFAULT,
    UNPROCESSED,
    VOICE_RECOGNITION,
    MIC,
    CAMCORDER,
    VOICE_COMMUNICATION,
    UNKNOWN,
}

/** Resource-layer text used by identity/status logic, kept abstract for JVM tests. */
interface CaptureSourceStrings {
    fun sourceLabel(preset: AudioSourcePreset): String
    fun testSignal(): String
    fun presetLabel(source: String): String
    fun statusListening(source: String): String
    fun statusRecording(source: String): String
    fun statusFallback(requested: String, initialized: String): String

    /** Localized label for a logical Android input channel selection. */
    fun channelLabel(channel: InputChannel): String

    /** Localized label for the system-chosen input route. */
    fun systemDefaultInput(): String

    /** Marks a preferred route that was accepted but not confirmed by routing. */
    fun requestedInputRoute(label: String): String

    /** Formats the source preset, channel and route into one capture descriptor. */
    fun inputDescriptor(source: String, channel: String, route: String): String
}

/** Identity of the input that actually initialized for this capture session. */
sealed interface CaptureSourceIdentity {
    /** Preset requested by the user; null for synthetic input. */
    val requestedPreset: AudioSourcePreset?

    /** Preset that initialized; null for synthetic input. */
    val initializedPreset: AudioSourcePreset?

    /** True only when initialization fell back from the requested preset to DEFAULT. */
    val usedFallback: Boolean

    /** Channel the user asked to capture; MONO unless stereo was selected. */
    val requestedChannel: InputChannel? get() = null

    /** Channel that actually initialized; MONO unless stereo succeeded. */
    val initializedChannel: InputChannel? get() = null

    /** True only when initialization fell back from a stereo selection to MONO. */
    val channelFallback: Boolean get() = false

    /** Preferred route requested by the user, or null for the system default. */
    val requestedInputRoute: InputRoute? get() = null

    /** Route that actually initialized, or null when only the system default is known. */
    val initializedInputRoute: InputRoute? get() = null

    /** True only when the preferred route failed initialization and the system default was used. */
    val inputRouteFallback: Boolean get() = false

    /**
     * True when [initializedInputRoute] was observed through the platform's
     * routing API rather than inferred from an accepted preference.
     */
    val inputRouteConfirmed: Boolean get() = false

    /**
     * Physical microphone identity is not established by a source preset and
     * remains unknown (null) for every capture.
     */
    val physicalMicrophoneIdentity: String? get() = null

    /**
     * Audio processing actually applied by the device is not established by a
     * source preset and remains unknown (null) for every capture.
     */
    val audioProcessing: String? get() = null

    /** Status line shown while capture runs. */
    fun status(recording: Boolean, text: CaptureSourceStrings): String

    /** `audioSource` value recorded in SPLG metadata for every segment. */
    fun metadataSource(text: CaptureSourceStrings): String

    data class Device(
        override val requestedPreset: AudioSourcePreset,
        override val initializedPreset: AudioSourcePreset,
        override val usedFallback: Boolean,
        override val requestedChannel: InputChannel = InputChannel.MONO,
        override val initializedChannel: InputChannel = requestedChannel,
        override val channelFallback: Boolean =
            requestedChannel != initializedChannel,
        override val requestedInputRoute: InputRoute? = null,
        override val initializedInputRoute: InputRoute? = null,
        override val inputRouteFallback: Boolean = false,
        override val inputRouteConfirmed: Boolean = false,
    ) : CaptureSourceIdentity {
        init {
            require(
                usedFallback == (
                    requestedPreset != AudioSourcePreset.DEFAULT &&
                        initializedPreset == AudioSourcePreset.DEFAULT
                    ),
            ) {
                "Fallback must initialize DEFAULT after a different requested preset"
            }
            if (!usedFallback) {
                require(initializedPreset == requestedPreset) {
                    "Preferred success must preserve the requested preset"
                }
            }
            require(channelFallback == (requestedChannel != initializedChannel)) {
                "Channel fallback must match a changed channel"
            }
            require(!channelFallback || initializedChannel == InputChannel.MONO) {
                "Channel fallback must initialize MONO"
            }
            require(
                inputRouteFallback == (
                    requestedInputRoute != null &&
                        initializedInputRoute?.deviceId != requestedInputRoute.deviceId
                    ),
            ) {
                "Route fallback must match a changed preferred route"
            }
            require(!inputRouteConfirmed || initializedInputRoute != null) {
                "A confirmed route must have an initialized route"
            }
        }

        private fun inputInvolved(): Boolean =
            requestedChannel != InputChannel.MONO ||
                initializedChannel != InputChannel.MONO ||
                requestedInputRoute != null ||
                inputRouteFallback

        private fun routeText(
            text: CaptureSourceStrings,
            route: InputRoute?,
            confirmed: Boolean,
        ): String = when {
            route == null -> text.systemDefaultInput()
            confirmed -> route.label
            else -> text.requestedInputRoute(route.label)
        }

        private fun descriptor(
            text: CaptureSourceStrings,
            preset: AudioSourcePreset,
            channel: InputChannel,
            route: String,
        ): String {
            val source = text.presetLabel(text.sourceLabel(preset))
            return text.inputDescriptor(source, text.channelLabel(channel), route)
        }

        private fun legacyText(text: CaptureSourceStrings, preset: AudioSourcePreset): String =
            text.presetLabel(text.sourceLabel(preset))

        private fun requestedText(text: CaptureSourceStrings): String {
            // Legacy fallback wording names the requested source without the
            // "Preset: " prefix, matching the pre-channel behavior.
            if (!inputInvolved()) return text.sourceLabel(requestedPreset)
            return descriptor(
                text = text,
                preset = requestedPreset,
                channel = requestedChannel,
                route = requestedInputRoute?.label ?: text.systemDefaultInput(),
            )
        }

        private fun initializedText(text: CaptureSourceStrings): String {
            if (!inputInvolved()) return legacyText(text, initializedPreset)
            return descriptor(
                text = text,
                preset = initializedPreset,
                channel = initializedChannel,
                route = routeText(text, initializedInputRoute, inputRouteConfirmed),
            )
        }

        override fun status(recording: Boolean, text: CaptureSourceStrings): String {
            val initialized = initializedText(text)
            return if (usedFallback || channelFallback || inputRouteFallback) {
                text.statusFallback(
                    requested = requestedText(text),
                    initialized = initialized,
                )
            } else if (recording) {
                text.statusRecording(initialized)
            } else {
                text.statusListening(initialized)
            }
        }

        override fun metadataSource(text: CaptureSourceStrings): String = initializedText(text)
    }

    data object TestSignal : CaptureSourceIdentity {
        override val requestedPreset: AudioSourcePreset? = null
        override val initializedPreset: AudioSourcePreset? = null
        override val usedFallback: Boolean = false

        override fun status(recording: Boolean, text: CaptureSourceStrings): String =
            if (recording) {
                text.statusRecording(text.testSignal())
            } else {
                text.statusListening(text.testSignal())
            }

        override fun metadataSource(text: CaptureSourceStrings): String = text.testSignal()
    }
}

/** Outcome of resolving and starting a capture source. */
sealed interface AudioSourceResolution<out T> {
    data class Success<T>(
        val handle: T,
        val identity: CaptureSourceIdentity.Device,
    ) : AudioSourceResolution<T>

    data class Failure(val error: Throwable) : AudioSourceResolution<Nothing>
}

/**
 * Resolves the requested source preset to an initialized, started handle while
 * keeping fallback and resource-release rules in one Android-free place.
 */
object AudioSourceResolver {
    /**
     * Tries [requested], then DEFAULT only if initialization fails.
     *
     * A handle is released if [isInitialized] reports false, if it throws, or
     * if [start] throws. A [start] failure is final and never triggers a
     * fallback, matching the previous capture behavior. [open] may throw before
     * returning a handle; in that case there is no handle to release.
     */
    fun <T> open(
        requested: AudioSourcePreset,
        open: (AudioSourcePreset) -> T,
        isInitialized: (T) -> Boolean,
        start: (T) -> Unit,
        release: (T) -> Unit,
        initFailure: (AudioSourcePreset) -> Throwable,
    ): AudioSourceResolution<T> =
        CaptureInputResolver.open(
            requestedPreset = requested,
            requestedChannel = InputChannel.MONO,
            requestedRoute = null,
            availableRouteIds = emptySet(),
            open = { attempt -> open(attempt.preset) },
            inspect = { handle, _ -> isInitialized(handle) },
            start = start,
            observeRoute = { null },
            release = release,
            initFailure = { attempt -> initFailure(attempt.preset) },
        )
}
