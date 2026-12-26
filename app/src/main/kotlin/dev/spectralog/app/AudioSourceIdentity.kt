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
}

/** Identity of the input that actually initialized for this capture session. */
sealed interface CaptureSourceIdentity {
    /** Preset requested by the user; null for synthetic input. */
    val requestedPreset: AudioSourcePreset?

    /** Preset that initialized; null for synthetic input. */
    val initializedPreset: AudioSourcePreset?

    /** True only when initialization fell back from the requested preset to DEFAULT. */
    val usedFallback: Boolean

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
        }

        private fun presetText(text: CaptureSourceStrings): String =
            text.presetLabel(text.sourceLabel(initializedPreset))

        override fun status(recording: Boolean, text: CaptureSourceStrings): String {
            val initialized = presetText(text)
            return if (usedFallback) {
                text.statusFallback(
                    requested = text.sourceLabel(requestedPreset),
                    initialized = initialized,
                )
            } else if (recording) {
                text.statusRecording(initialized)
            } else {
                text.statusListening(initialized)
            }
        }

        override fun metadataSource(text: CaptureSourceStrings): String = presetText(text)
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
    private sealed interface Attempt<out T> {
        data class Started<T>(val handle: T) : Attempt<T>
        data class InitializationFailed(val error: Throwable) : Attempt<Nothing>
        data class StartFailed(val error: Throwable) : Attempt<Nothing>
    }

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
    ): AudioSourceResolution<T> {
        return when (val preferred = attempt(
            preset = requested,
            open = open,
            isInitialized = isInitialized,
            start = start,
            release = release,
            initFailure = initFailure,
        )) {
            is Attempt.Started -> AudioSourceResolution.Success(
                preferred.handle,
                CaptureSourceIdentity.Device(
                    requestedPreset = requested,
                    initializedPreset = requested,
                    usedFallback = false,
                ),
            )
            is Attempt.StartFailed -> AudioSourceResolution.Failure(preferred.error)
            is Attempt.InitializationFailed -> {
                if (requested == AudioSourcePreset.DEFAULT) {
                    return AudioSourceResolution.Failure(preferred.error)
                }
                when (val fallback = attempt(
                    preset = AudioSourcePreset.DEFAULT,
                    open = open,
                    isInitialized = isInitialized,
                    start = start,
                    release = release,
                    initFailure = initFailure,
                )) {
                    is Attempt.Started -> AudioSourceResolution.Success(
                        fallback.handle,
                        CaptureSourceIdentity.Device(
                            requestedPreset = requested,
                            initializedPreset = AudioSourcePreset.DEFAULT,
                            usedFallback = true,
                        ),
                    )
                    is Attempt.StartFailed -> AudioSourceResolution.Failure(fallback.error)
                    is Attempt.InitializationFailed -> AudioSourceResolution.Failure(fallback.error)
                }
            }
        }
    }

    private fun <T> attempt(
        preset: AudioSourcePreset,
        open: (AudioSourcePreset) -> T,
        isInitialized: (T) -> Boolean,
        start: (T) -> Unit,
        release: (T) -> Unit,
        initFailure: (AudioSourcePreset) -> Throwable,
    ): Attempt<T> {
        val handle = try {
            open(preset)
        } catch (t: Throwable) {
            return Attempt.InitializationFailed(t)
        }
        val initialized = try {
            isInitialized(handle)
        } catch (t: Throwable) {
            releaseHandle(handle, release)
            return Attempt.InitializationFailed(t)
        }
        if (!initialized) {
            releaseHandle(handle, release)
            return Attempt.InitializationFailed(initFailure(preset))
        }
        return try {
            start(handle)
            Attempt.Started(handle)
        } catch (t: Throwable) {
            releaseHandle(handle, release)
            Attempt.StartFailed(t)
        }
    }

    private fun <T> releaseHandle(handle: T, release: (T) -> Unit) {
        runCatching { release(handle) }
    }
}
