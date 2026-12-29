package dev.spectralog.app

/**
 * Device-check driven availability of microphone presets. Kept free of Android
 * framework calls so JVM tests cover the selection rules directly.
 */
object AudioSourceAvailability {
    /**
     * Presets whose probe failed to initialize. FALLBACK, UNVERIFIED and
     * emulator-only outcomes stay selectable: the device check only disables
     * what it actually proved unusable, and an emulator is treated like any
     * other device instead of hard-coding hardware assumptions.
     */
    fun unavailablePresets(result: CapabilityProbeResult): Set<AudioSourcePreset> =
        result.sources
            .asSequence()
            .filter { it.outcome is SourceProbeOutcome.Failed }
            .map { it.preset }
            .filter { it != AudioSourcePreset.UNKNOWN }
            .toSet()

    /**
     * Availability after a probe run. A run without microphone permission
     * cannot verify anything, so the previous list is kept instead of
     * re-enabling sources that were proven unusable earlier.
     */
    fun persistedUnavailable(
        result: CapabilityProbeResult,
        previous: Set<AudioSourcePreset>,
    ): Set<AudioSourcePreset> =
        if (!result.microphonePermissionGranted) {
            previous
        } else {
            unavailablePresets(result)
        }

    /** Selectable options, preserving the preferred order of [all]. */
    fun selectableSources(
        all: List<Int>,
        unavailable: Set<AudioSourcePreset>,
    ): List<Int> = all.filter { AppPrefs.sourcePreset(it) !in unavailable }

    /**
     * Configured source when still selectable, otherwise the first selectable
     * option, otherwise the configured value (nothing better is known).
     */
    fun effectiveSource(
        configured: Int,
        all: List<Int>,
        unavailable: Set<AudioSourcePreset>,
    ): Int {
        if (AppPrefs.sourcePreset(configured) !in unavailable) return configured
        return selectableSources(all, unavailable).firstOrNull() ?: configured
    }
}

/**
 * Persists what a capability probe run proved unusable (audio sources and
 * input routes) and moves the saved configuration off any disabled choice.
 */
fun applyCapabilityAvailability(context: android.content.Context, result: CapabilityProbeResult) {
    val unavailableSources = AudioSourceAvailability.persistedUnavailable(
        result = result,
        previous = AppPrefs.unavailableSources(context),
    )
    AppPrefs.storeUnavailableSources(context, unavailableSources)
    val unavailableInputs = InputDeviceAvailability.persistedUnavailable(
        result = result,
        previous = AppPrefs.unavailableInputDevices(context),
    )
    AppPrefs.storeUnavailableInputDevices(context, unavailableInputs)

    val cfg = AppPrefs.load(context)
    val effectiveSource = AudioSourceAvailability.effectiveSource(
        configured = cfg.source,
        all = AppPrefs.sourceOptions,
        unavailable = unavailableSources,
    )
    val devices = InputDevices.discover(context)
    val effectiveDevice = InputDeviceAvailability.effectiveDeviceId(
        configured = cfg.inputDeviceId,
        devices = devices,
        unavailable = unavailableInputs,
    )
    if (effectiveSource != cfg.source || effectiveDevice != cfg.inputDeviceId) {
        AppPrefs.save(
            context,
            cfg.copy(
                source = effectiveSource,
                inputDeviceId = effectiveDevice,
                inputDeviceName = if (effectiveDevice == cfg.inputDeviceId) {
                    cfg.inputDeviceName
                } else {
                    ""
                },
            ),
        )
    }
}

/** Why opening or starting the capture input failed, in user-actionable terms. */
enum class AudioInputFailureReason {
    PERMISSION_DENIED,
    INPUT_DEVICE_UNAVAILABLE,
    INIT_FAILED,
    START_FAILED,
    UNKNOWN,
}

/**
 * Typed capture failure raised by the audio-input open path. The message is a
 * diagnostic detail; [reason] is locale independent so the session can
 * localize a specific explanation with the available inputs instead of the
 * generic capture error.
 */
class AudioInputFailure(
    val reason: AudioInputFailureReason,
    val detail: String? = null,
) : Exception(detail)

/** Maps capture exceptions to a reason and lists the inputs that remain selectable. */
object AudioInputFailures {
    fun classify(error: Throwable?): AudioInputFailureReason {
        if (error is AudioInputFailure) return error.reason
        if (error is SecurityException) return AudioInputFailureReason.PERMISSION_DENIED
        val message = error?.message.orEmpty()
        return when {
            message.contains("Preferred input device", ignoreCase = true) ||
                message.contains("was rejected", ignoreCase = true) ||
                message.contains("No capture input attempt was available", ignoreCase = true) ||
                message.contains("unavailable", ignoreCase = true) ->
                AudioInputFailureReason.INPUT_DEVICE_UNAVAILABLE
            message.contains("AudioRecord init failed", ignoreCase = true) ->
                AudioInputFailureReason.INIT_FAILED
            message.contains("did not start", ignoreCase = true) ||
                message.contains("startRecording", ignoreCase = true) ->
                AudioInputFailureReason.START_FAILED
            else -> AudioInputFailureReason.UNKNOWN
        }
    }

    /** Labels of the inputs still selectable after the device check disabled unusable ones. */
    fun availableSourceLabels(
        all: List<Int>,
        unavailable: Set<AudioSourcePreset>,
        labelOf: (Int) -> String,
    ): List<String> = AudioSourceAvailability.selectableSources(all, unavailable).map(labelOf)
}
