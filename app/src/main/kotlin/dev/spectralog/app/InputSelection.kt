package dev.spectralog.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import dev.spectralog.R

/**
 * Logical Android input channel selection for the microphone stream.
 *
 * Platform facts this model is built on (Android API 26+, verified against the
 * SDK API-level database):
 *
 * - A phone often has several physical microphones, but `AudioRecord` does not
 *   let an app pick one of them. Individual microphones are listed for
 *   information by `AudioManager.getMicrophones()` / `AudioRecord.getActiveMicrophones()`
 *   as `MicrophoneInfo`; neither those objects nor their ids can be passed to
 *   `AudioRecord` to choose a microphone.
 * - `MediaRecorder.AudioSource` presets (the existing `source` setting) select
 *   a capture *policy* (pre-processing chain, gain, routing rules) and are
 *   device/OEM dependent; they are not microphone identities.
 * - `AudioManager.getDevices(GET_DEVICES_INPUTS)` exposes input *routes*
 *   (built-in mic, wired headset, USB, Bluetooth, ...) as `AudioDeviceInfo`.
 *   `AudioRecord.setPreferredDevice` can prefer one of those devices, and
 *   `getRoutedDevice` reports the route the platform actually selected.
 * - `AudioFormat` input channel masks are logical channels. `CHANNEL_IN_MONO`
 *   is guaranteed; `CHANNEL_IN_STEREO` is device dependent and how a stereo
 *   pair maps to physical microphones is not exposed or guaranteed.
 *
 * Therefore [LEFT]/[RIGHT] request an interleaved stereo capture and route one
 * logical channel into the unchanged mono analysis stream; they do not claim to
 * select a particular physical microphone. If stereo initialization fails the
 * resolver falls back to [MONO] and reports that fallback honestly.
 */
enum class InputChannel {
    MONO,
    LEFT,
    RIGHT,
    ;

    /** True when capture must request an interleaved stereo stream. */
    val isStereoSelection: Boolean get() = this != MONO

    /** Channel mask passed to `AudioRecord` for this selection. */
    val requestedMask: Int
        get() = if (isStereoSelection) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO

    /** Index of this channel inside one interleaved stereo frame. */
    val stereoIndex: Int get() = if (this == RIGHT) 1 else 0

    companion object {
        /** Parses a persisted name; unknown text falls back to [MONO]. */
        fun parse(raw: String?): InputChannel =
            entries.firstOrNull { it.name == raw } ?: MONO
    }
}

/**
 * Platform-independent snapshot of one input route reported by
 * `AudioManager.getDevices(GET_DEVICES_INPUTS)`.
 *
 * [maxChannels] is the largest channel count the device reports through
 * `getChannelCounts()` / `getChannelMasks()`. It is a hint for feature
 * detection only; initialization still verifies the real `AudioRecord` count.
 */
data class InputDeviceInfo(
    val id: Int,
    val label: String,
    val maxChannels: Int,
) {
    val supportsStereo: Boolean get() = maxChannels >= 2
}

/**
 * A preferred input route (an `AudioDeviceInfo` selected by id).
 *
 * [deviceId] 0 is reserved for the system default route, which is represented
 * by a null [InputRoute] instead.
 */
data class InputRoute(
    val deviceId: Int,
    val label: String,
) {
    init {
        require(deviceId != 0) { "System default route is not an explicit input route" }
    }
}

/** One initialization attempt in the deterministic fallback ladder. */
data class InputAttempt(
    val preset: AudioSourcePreset,
    val routeId: Int,
    val channel: InputChannel,
)

/** Persisted input selection after defensive normalization. */
data class InputSelectionValue(
    val channel: InputChannel,
    val deviceId: Int,
    val deviceName: String,
)

object InputSelection {
    /** Route id meaning "let the system choose"; never persisted as a device. */
    const val SYSTEM_DEFAULT_ID: Int = 0

    /**
     * Normalizes values read from SharedPreferences or a config slot. Unknown
     * channel names fall back to mono, a negative/zero device id means the
     * system default and drops any stale device name.
     */
    fun fromPersisted(
        channelName: String?,
        deviceId: Int,
        deviceName: String?,
    ): InputSelectionValue {
        val id = if (deviceId < SYSTEM_DEFAULT_ID) SYSTEM_DEFAULT_ID else deviceId
        return InputSelectionValue(
            channel = InputChannel.parse(channelName),
            deviceId = id,
            deviceName = if (id == SYSTEM_DEFAULT_ID) "" else deviceName.orEmpty(),
        )
    }

    /** Drops the default placeholder and duplicate ids, then disambiguates labels. */
    fun prepare(devices: List<InputDeviceInfo>): List<InputDeviceInfo> {
        val distinct = devices
            .filter { it.id != SYSTEM_DEFAULT_ID }
            .distinctBy { it.id }
        val labelCounts = distinct.groupingBy { it.label }.eachCount()
        return distinct.map { device ->
            if ((labelCounts[device.label] ?: 0) > 1) {
                device.copy(label = "${device.label} (#${device.id})")
            } else {
                device
            }
        }
    }

    /** The platform exposes distinct selectable routes beyond the default. */
    fun hasRoutes(devices: List<InputDeviceInfo>): Boolean = prepare(devices).size > 1

    /**
     * Whether the selected input advertises two or more channels. With
     * [deviceId] 0 (system default) any reported input may serve as the route,
     * so any stereo-capable device counts.
     */
    fun supportsStereo(
        devices: List<InputDeviceInfo>,
        deviceId: Int = SYSTEM_DEFAULT_ID,
    ): Boolean {
        val prepared = prepare(devices)
        return if (deviceId == SYSTEM_DEFAULT_ID) {
            prepared.any { it.supportsStereo }
        } else {
            prepared.firstOrNull { it.id == deviceId }?.supportsStereo == true
        }
    }

    /**
     * Channel choices offered by the UI. Left/Right are only offered when a
     * stereo-capable input is reported (or already persisted, so the user can
     * see and change a stale selection that will fall back honestly).
     */
    fun channelOptions(
        devices: List<InputDeviceInfo>,
        current: InputChannel = InputChannel.MONO,
        deviceId: Int = SYSTEM_DEFAULT_ID,
    ): List<InputChannel> =
        if (supportsStereo(devices, deviceId) || current != InputChannel.MONO) {
            InputChannel.entries.toList()
        } else {
            listOf(InputChannel.MONO)
        }

    /** Largest channel count across reported channel counts and channel masks. */
    fun maxChannels(counts: IntArray, masks: IntArray): Int {
        var max = 0
        for (count in counts) if (count > max) max = count
        for (mask in masks) {
            val channels = Integer.bitCount(mask)
            if (channels > max) max = channels
        }
        return max.coerceAtLeast(0)
    }

    fun findDevice(devices: List<InputDeviceInfo>, id: Int): InputDeviceInfo? =
        if (id == SYSTEM_DEFAULT_ID) null else prepare(devices).firstOrNull { it.id == id }

    /**
     * Keeps the requested channel only when the selected input advertises
     * stereo; otherwise the channel is reset to [InputChannel.MONO].
     */
    fun reconcileChannel(
        devices: List<InputDeviceInfo>,
        deviceId: Int,
        requested: InputChannel,
    ): InputChannel =
        if (supportsStereo(devices, deviceId)) requested else InputChannel.MONO
}

/**
 * Deterministic attempt order for source preset, route and channel fallback.
 *
 * For the requested preset, input features fall back in this order: requested
 * route with requested channel, system default route with requested channel,
 * requested route with mono, system default route with mono. Only after every
 * input combination of the requested preset fails initialization is DEFAULT
 * tried with the same order. Duplicate attempts are removed.
 */
object CaptureInputPlan {
    fun attempts(
        requestedPreset: AudioSourcePreset,
        requestedRouteId: Int,
        requestedChannel: InputChannel,
        availableRouteIds: Set<Int>,
    ): List<InputAttempt> {
        val routeIds = buildList {
            if (requestedRouteId != 0 && requestedRouteId in availableRouteIds) add(requestedRouteId)
            add(InputSelection.SYSTEM_DEFAULT_ID)
        }
        val channels = buildList {
            if (requestedChannel != InputChannel.MONO) add(requestedChannel)
            add(InputChannel.MONO)
        }
        val inputs = buildList {
            for (channel in channels) {
                for (routeId in routeIds) {
                    add(routeId to channel)
                }
            }
        }.distinct()
        val presets = buildList {
            add(requestedPreset)
            if (requestedPreset != AudioSourcePreset.DEFAULT) add(AudioSourcePreset.DEFAULT)
        }
        return presets.flatMap { preset ->
            inputs.map { (routeId, channel) -> InputAttempt(preset, routeId, channel) }
        }
    }
}

/** Localized labels for input routes, channels and their status descriptor. */
object InputDeviceLabels {
    fun describe(context: Context, type: Int, productName: String): String {
        val typeLabel = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> context.getString(R.string.input_type_builtin_mic)
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES ->
                context.getString(R.string.input_type_wired_headset)
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> context.getString(R.string.input_type_usb)
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET ->
                context.getString(R.string.input_type_bluetooth)
            AudioDeviceInfo.TYPE_TELEPHONY -> context.getString(R.string.input_type_telephony)
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE ->
                context.getString(R.string.input_type_line)
            else -> context.getString(R.string.input_type_other)
        }
        val name = productName.trim().take(40)
        if (name.isEmpty() || name.equals(typeLabel, ignoreCase = true)) return typeLabel
        return "$typeLabel · $name"
    }

    fun channel(context: Context, channel: InputChannel): String = when (channel) {
        InputChannel.MONO -> context.getString(R.string.input_channel_mono)
        InputChannel.LEFT -> context.getString(R.string.input_channel_left)
        InputChannel.RIGHT -> context.getString(R.string.input_channel_right)
    }
}

/** Android-specific discovery of input routes; requires no permission. */
object InputDevices {
    fun discover(context: Context): List<InputDeviceInfo> =
        discover(context, audioDevices(context))

    fun audioDevices(context: Context): List<AudioDeviceInfo> {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return emptyList()
        return runCatching {
            manager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
        }.getOrDefault(emptyList())
    }

    fun discover(context: Context, devices: List<AudioDeviceInfo>): List<InputDeviceInfo> {
        val mapped = devices.mapNotNull { info ->
            runCatching {
                if (!info.isSource) return@mapNotNull null
                val id = info.id
                if (id == InputSelection.SYSTEM_DEFAULT_ID) return@mapNotNull null
                val maxChannels = InputSelection.maxChannels(
                    counts = info.channelCounts,
                    masks = info.channelMasks,
                )
                InputDeviceInfo(
                    id = id,
                    label = InputDeviceLabels.describe(
                        context = context,
                        type = info.type,
                        productName = info.productName?.toString().orEmpty(),
                    ),
                    maxChannels = maxChannels.coerceAtLeast(1),
                )
            }.getOrNull()
        }
        return InputSelection.prepare(mapped)
    }

    /** User-facing label for one platform input device snapshot. */
    fun describe(context: Context, info: AudioDeviceInfo): String =
        runCatching {
            InputDeviceLabels.describe(
                context = context,
                type = info.type,
                productName = info.productName?.toString().orEmpty(),
            )
        }.getOrElse { context.getString(R.string.input_type_other) }
}

/**
 * Persisted availability of selectable input routes after a device check.
 *
 * A route that failed to initialize or did not answer within the probe
 * timeout is disabled, because selecting it on that device can hang capture.
 */
object InputDeviceAvailability {
    fun unavailableIds(result: CapabilityProbeResult): Set<Int> =
        result.inputs
            .filter {
                it.outcome is InputProbeOutcome.Failed || it.outcome == InputProbeOutcome.TimedOut
            }
            .map { it.deviceId }
            .toSet()

    /** A run without microphone permission cannot verify routes; keep the old list. */
    fun persistedUnavailable(
        result: CapabilityProbeResult,
        previous: Set<Int>,
    ): Set<Int> = if (!result.microphonePermissionGranted) previous else unavailableIds(result)

    fun selectableDevices(
        devices: List<InputDeviceInfo>,
        unavailable: Set<Int>,
    ): List<InputDeviceInfo> = devices.filter { it.id !in unavailable }

    /** Falls back to the system default when the configured route was disabled. */
    fun effectiveDeviceId(
        configured: Int,
        devices: List<InputDeviceInfo>,
        unavailable: Set<Int>,
    ): Int {
        if (configured == InputSelection.SYSTEM_DEFAULT_ID) return configured
        val known = devices.firstOrNull { it.id == configured }
        val disabled = configured in unavailable ||
            (known == null && unavailable.isNotEmpty())
        return if (disabled) InputSelection.SYSTEM_DEFAULT_ID else configured
    }
}
