package dev.spectralog.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.view.Display
import dev.spectralog.fft.NativeFft
import java.io.File

/** Small seam so the check activity can be driven by pure or fake probes. */
fun interface CapabilityProbeSource {
    fun probe(): CapabilityProbeResult
}

/**
 * Real device probes for the capability check.
 *
 * Audio probes initialize real `AudioRecord` instances and release them
 * immediately; they never call `startRecording()` and never write to the
 * captures directory except for one temporary probe file that is deleted.
 * No preference is modified by any probe.
 */
class AndroidCapabilityProbes(private val context: Context) : CapabilityProbeSource {
    override fun probe(): CapabilityProbeResult {
        val hasMic = hasPermission(Manifest.permission.RECORD_AUDIO)
        val presets = AppPrefs.sourceOptions.map { AppPrefs.sourcePreset(it) }
        val sources = presets.map { preset ->
            val outcome = if (hasMic) {
                probeSourcePreset(preset)
            } else {
                SourceProbeOutcome.NotTested
            }
            SourceProbe(preset, outcome)
        }
        val rates = CapabilityCheckEvaluator.SAMPLE_RATES.map { hz ->
            val outcome = if (hasMic) probeSampleRate(hz) else RateProbeOutcome.NotTested
            RateProbe(hz, outcome)
        }
        val keepScreenOn = runCatching { AppPrefs.load(context).keepScreenOn }.getOrDefault(false)
        return CapabilityProbeResult(
            isEmulator = EmulatorDetector.isEmulator(
                fingerprint = Build.FINGERPRINT,
                model = Build.MODEL,
                product = Build.PRODUCT,
                hardware = Build.HARDWARE,
                manufacturer = Build.MANUFACTURER,
                brand = Build.BRAND,
                device = Build.DEVICE,
            ),
            microphonePermissionGranted = hasMic,
            sources = sources,
            rates = rates,
            nativeFft = probeNativeFft(),
            storage = probeStorage(),
            notifications = probeNotifications(),
            keepScreenOn = keepScreenOn,
            display = probeDisplay(),
            inputs = probeInputs(hasMic),
        )
    }

    /**
     * Probes every selectable input route in a worker thread with a hard
     * timeout. Some Android audio HALs block indefinitely inside
     * `AudioRecord.setPreferredDevice` or initialization; a route that does
     * not answer in time is reported as timed out and then disabled by the
     * caller so the user can never select it again.
     */
    private fun probeInputs(hasMic: Boolean): List<InputProbe> {
        val devices = InputDevices.discover(context)
        val audio = InputDevices.audioDevices(context).associateBy { it.id }
        return CapabilityCheckEvaluator.inputProbes(devices) { device ->
            if (!hasMic) {
                InputProbeOutcome.NotTested
            } else {
                val info = audio[device.id]
                if (info == null) {
                    InputProbeOutcome.Failed("input device ${device.id} is unavailable")
                } else {
                    withInputTimeout {
                        probeInputDevice(info)
                    }
                }
            }
        }
    }

    private fun withInputTimeout(
        block: () -> InputProbeOutcome,
    ): InputProbeOutcome {
        val outcome = java.util.concurrent.atomic.AtomicReference<InputProbeOutcome>(
            InputProbeOutcome.TimedOut,
        )
        val finished = java.util.concurrent.CountDownLatch(1)
        val worker = Thread({
            outcome.set(
                runCatching { block() }.getOrElse { error ->
                    InputProbeOutcome.Failed(error.message ?: error.javaClass.simpleName)
                },
            )
            finished.countDown()
        }, "input-device-probe").apply {
            isDaemon = true
            start()
        }
        return if (finished.await(INPUT_PROBE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            outcome.get()
        } else {
            InputProbeOutcome.TimedOut
        }
    }

    private fun probeInputDevice(device: android.media.AudioDeviceInfo): InputProbeOutcome {
        var record: AudioRecord? = null
        return try {
            val rec = createRecord(
                MediaRecorder.AudioSource.DEFAULT,
                CapabilityCheckEvaluator.INPUT_PROBE_RATE_HZ,
            )
            record = rec
            val accepted = runCatching { rec.setPreferredDevice(device) }.getOrDefault(false)
            if (!accepted) {
                InputProbeOutcome.Failed("preferred input route was rejected")
            } else if (rec.state != AudioRecord.STATE_INITIALIZED) {
                InputProbeOutcome.Failed("AudioRecord state ${rec.state}")
            } else {
                InputProbeOutcome.Initialized
            }
        } catch (t: Throwable) {
            InputProbeOutcome.Failed(t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { record?.release() }
        }
    }

    private companion object {
        /** A route that blocks this long is treated as unusable. */
        const val INPUT_PROBE_TIMEOUT_MS = 1500L
    }

    private fun hasPermission(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun probeSourcePreset(preset: AudioSourcePreset): SourceProbeOutcome =
        try {
            val resolution = AudioSourceResolver.open(
                requested = preset,
                open = { p ->
                    createRecord(
                        source = androidSource(p),
                        sampleRate = CapabilityCheckEvaluator.SOURCE_PROBE_RATE_HZ,
                    )
                },
                isInitialized = { record -> record.state == AudioRecord.STATE_INITIALIZED },
                start = { /* Probe only: never start recording. */ },
                release = { record -> runCatching { record.release() } },
                initFailure = { p ->
                    IllegalStateException("AudioRecord did not initialize for ${p.name}")
                },
            )
            when (resolution) {
                is AudioSourceResolution.Success -> {
                    runCatching { resolution.handle.release() }
                    if (resolution.identity.usedFallback) {
                        SourceProbeOutcome.FallbackToDefault
                    } else {
                        SourceProbeOutcome.Initialized
                    }
                }
                is AudioSourceResolution.Failure ->
                    SourceProbeOutcome.Failed(resolution.error.message)
            }
        } catch (t: Throwable) {
            SourceProbeOutcome.Error(t.message ?: t.javaClass.simpleName)
        }

    private fun probeSampleRate(hz: Int): RateProbeOutcome {
        var record: AudioRecord? = null
        return try {
            record = createRecord(MediaRecorder.AudioSource.DEFAULT, hz)
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                RateProbeOutcome.Initialized
            } else {
                RateProbeOutcome.Rejected("AudioRecord state ${record.state}")
            }
        } catch (t: Throwable) {
            RateProbeOutcome.Rejected(t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { record?.release() }
        }
    }

    private fun createRecord(source: Int, sampleRate: Int): AudioRecord {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("RECORD_AUDIO permission is not granted")
        }
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        // Attempt initialization even when the platform reports an invalid
        // minimum buffer (for example for a rejected sample rate), so the
        // result comes from the real AudioRecord constructor and state.
        val bufferBytes = if (minBuffer > 0) {
            maxOf(minBuffer, 4096) * 2
        } else {
            32768
        }
        return AudioRecord(
            source,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes,
        )
    }

    private fun androidSource(preset: AudioSourcePreset): Int = when (preset) {
        AudioSourcePreset.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
        AudioSourcePreset.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        AudioSourcePreset.MIC -> MediaRecorder.AudioSource.MIC
        AudioSourcePreset.CAMCORDER -> MediaRecorder.AudioSource.CAMCORDER
        AudioSourcePreset.VOICE_COMMUNICATION -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
        AudioSourcePreset.DEFAULT, AudioSourcePreset.UNKNOWN -> MediaRecorder.AudioSource.DEFAULT
    }

    private fun probeNativeFft(): NativeFftOutcome {
        val available = try {
            NativeFft.isAvailable()
        } catch (t: Throwable) {
            return NativeFftOutcome.Error(t.message ?: t.javaClass.simpleName)
        }
        if (!available) return NativeFftOutcome.LibraryUnavailable(null)
        return try {
            NativeFft(4096).use { /* setup released immediately */ }
            NativeFftOutcome.Available
        } catch (t: Throwable) {
            NativeFftOutcome.SetupFailed(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun probeStorage(): StorageProbeOutcome {
        val destination = try {
            AppPrefs.capturesDir(context)
        } catch (t: Throwable) {
            return StorageProbeOutcome.NotWritable(null, t.message ?: t.javaClass.simpleName)
        }
        val probeFile = File(destination, ".capability_probe_${System.nanoTime()}.tmp")
        return try {
            if (!destination.isDirectory && !destination.mkdirs()) {
                return StorageProbeOutcome.NotWritable(
                    destination.absolutePath,
                    "captures directory could not be created",
                )
            }
            probeFile.writeBytes(ByteArray(16))
            if (!probeFile.delete() && probeFile.exists()) {
                return StorageProbeOutcome.NotWritable(
                    destination.absolutePath,
                    "temporary probe file could not be removed",
                )
            }
            val freeBytes = DestinationStorage.snapshot(context).freeBytes
            StorageProbeOutcome.Ready(destination.absolutePath, freeBytes)
        } catch (t: Throwable) {
            StorageProbeOutcome.NotWritable(
                destination.absolutePath,
                t.message ?: t.javaClass.simpleName,
            )
        } finally {
            runCatching { if (probeFile.exists()) probeFile.delete() }
        }
    }

    private fun probeNotifications(): NotificationProbeOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return NotificationProbeOutcome.NotRequired
        }
        return if (hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
            NotificationProbeOutcome.Granted
        } else {
            NotificationProbeOutcome.Denied
        }
    }

    private fun probeDisplay(): DisplayProbeOutcome {
        return try {
            val manager = context.getSystemService(DisplayManager::class.java)
                ?: return DisplayProbeOutcome.Unavailable("DisplayManager unavailable")
            val display = manager.getDisplay(Display.DEFAULT_DISPLAY)
                ?: return DisplayProbeOutcome.Unavailable("default display unavailable")
            val hz = display.refreshRate
            if (!hz.isFinite() || hz <= 0f) {
                return DisplayProbeOutcome.Unavailable("refresh rate unavailable")
            }
            val modes = runCatching {
                display.supportedModes
                    .map { it.refreshRate }
                    .filter { it.isFinite() && it > 0f }
                    .distinct()
                    .sorted()
            }.getOrDefault(emptyList())
            DisplayProbeOutcome.Available(hz, modes)
        } catch (t: Throwable) {
            DisplayProbeOutcome.Unavailable(t.message ?: t.javaClass.simpleName)
        }
    }
}

/** Prefs-backed completion store for the first-run prompt. */
class PrefsCapabilityCheckStore(private val context: Context) : CapabilityCheckStore {
    override fun isCompleted(): Boolean = AppPrefs.capabilityCheckSeen(context)
    override fun markCompleted() = AppPrefs.markCapabilityCheckSeen(context)
}
