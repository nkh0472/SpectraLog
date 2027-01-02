package dev.spectralog.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.spectralog.BuildConfig
import dev.spectralog.R
import dev.spectralog.core.dsp.BandBackend
import dev.spectralog.core.dsp.FftEngine
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.WavCodec
import dev.spectralog.fft.NativeFft
import java.io.File

/** Production clock backed by Android system clocks and real thread sleeps. */
internal object SystemAnalysisClock : AnalysisClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    override fun elapsedRealtimeNanos(): Long = SystemClock.elapsedRealtimeNanos()

    override fun wallTimeMs(): Long = System.currentTimeMillis()

    override fun nanoTime(): Long = System.nanoTime()

    override fun sleepMs(ms: Long) {
        Thread.sleep(ms)
    }

    override fun sleepNanos(nanos: Long) {
        Thread.sleep(nanos / 1_000_000L, (nanos % 1_000_000L).toInt())
    }
}

/** Posts engine callbacks on the Android main looper. */
internal object AndroidMainDispatch : MainDispatch {
    private val handler = Handler(Looper.getMainLooper())

    override fun post(block: () -> Unit) {
        handler.post { block() }
    }
}

/** Default FFT engine: native PFFFT when available, else JTransforms. */
internal fun defaultFftBackendFactory(fftSize: Int): FftEngine? =
    runCatching { NativeFft.create(fftSize) }.getOrNull()

/** Production [AudioSourceFactory] built on [AudioRecord] and [AppPrefs]. */
internal class AndroidAudioSourceFactory(private val app: Context) : AudioSourceFactory {
    private val sourceStrings = captureSourceStrings(app)

    override fun testSignal(): CaptureInput = IdentityCaptureInput(CaptureSourceIdentity.TestSignal, sourceStrings)

    override fun open(cfg: AnalysisConfig): CaptureInput {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("RECORD_AUDIO permission is not granted")
        }
        val requested = AppPrefs.sourcePreset(cfg.source)
        val requestedRoute = AppPrefs.inputRoute(
            cfg = cfg,
            fallbackLabel = app.getString(R.string.input_unknown_device),
        )
        val audioDevices = InputDevices.audioDevices(app)
        val availableRouteIds = InputDevices.discover(app).map { it.id }.toSet()
        fun androidSourceFor(preset: AudioSourcePreset): Int =
            if (preset == AudioSourcePreset.DEFAULT) {
                MediaRecorder.AudioSource.DEFAULT
            } else {
                cfg.source
            }
        val resolution = CaptureInputResolver.open(
            requestedPreset = requested,
            requestedChannel = cfg.inputChannel,
            requestedRoute = requestedRoute,
            availableRouteIds = availableRouteIds,
            open = { attempt ->
                val channels = inputChannelCount(attempt.channel)
                val minBuf = AudioRecord.getMinBufferSize(
                    cfg.sampleRate,
                    attempt.channel.requestedMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                val bufferBytes = maxOf(minBuf.coerceAtLeast(0), cfg.fftSize * 4) * 2 * channels
                val rec = AudioRecord(
                    androidSourceFor(attempt.preset),
                    cfg.sampleRate,
                    attempt.channel.requestedMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
                if (attempt.routeId != InputSelection.SYSTEM_DEFAULT_ID) {
                    val device = audioDevices.firstOrNull { it.id == attempt.routeId }
                    if (device == null) {
                        runCatching { rec.release() }
                        throw AudioInputFailure(
                            AudioInputFailureReason.INPUT_DEVICE_UNAVAILABLE,
                            "Preferred input device ${attempt.routeId} is unavailable",
                        )
                    }
                    // AudioRecord.setPreferredDevice is only a request: the
                    // platform may reject it or route elsewhere. Acceptance is
                    // confirmed later through getRoutedDevice().
                    val accepted = runCatching { rec.setPreferredDevice(device) }
                        .getOrDefault(false)
                    if (!accepted) {
                        runCatching { rec.release() }
                        throw AudioInputFailure(
                            AudioInputFailureReason.INPUT_DEVICE_UNAVAILABLE,
                            "Preferred input device ${attempt.routeId} was rejected",
                        )
                    }
                }
                rec
            },
            inspect = { rec, attempt ->
                rec.state == AudioRecord.STATE_INITIALIZED &&
                    rec.channelCount == inputChannelCount(attempt.channel)
            },
            start = { rec ->
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw AudioInputFailure(
                        AudioInputFailureReason.START_FAILED,
                        app.getString(R.string.error_audio_start),
                    )
                }
            },
            observeRoute = { rec ->
                rec.routedDevice
                    ?.takeIf { it.id != InputSelection.SYSTEM_DEFAULT_ID }
                    ?.let { info ->
                        InputRoute(info.id, InputDevices.describe(app, info))
                    }
            },
            release = { rec ->
                runCatching { rec.stop() }
                runCatching { rec.release() }
            },
            initFailure = { attempt ->
                AudioInputFailure(
                    AudioInputFailureReason.INIT_FAILED,
                    "AudioRecord init failed for source ${androidSourceFor(attempt.preset)} " +
                        "channel ${attempt.channel.name} route ${attempt.routeId}",
                )
            },
        )
        return when (resolution) {
            is AudioSourceResolution.Success -> {
                val rec = resolution.handle
                val identity = resolution.identity
                val rawSource = SampleSource { buffer, offset, length ->
                    rec.read(buffer, offset, length, AudioRecord.READ_BLOCKING)
                }
                val source = if (identity.initializedChannel.isStereoSelection) {
                    // Stereo capture is requested only to route one logical
                    // channel into the unchanged mono analysis/DSP pipeline.
                    StereoChannelReader(rawSource, identity.initializedChannel)
                } else {
                    rawSource
                }
                DeviceCaptureInput(rec, identity, source, sourceStrings)
            }
            is AudioSourceResolution.Failure -> throw resolution.error
        }
    }

    private fun inputChannelCount(channel: InputChannel): Int =
        if (channel.isStereoSelection) 2 else 1

    private fun captureSourceStrings(app: Context): CaptureSourceStrings =
        object : CaptureSourceStrings {
            override fun sourceLabel(preset: AudioSourcePreset): String =
                AppPrefs.sourceLabel(app, preset)

            override fun testSignal(): String = app.getString(R.string.source_test_signal)

            override fun presetLabel(source: String): String =
                app.getString(R.string.source_preset_label, source)

            override fun statusListening(source: String): String =
                app.getString(R.string.status_listening, source)

            override fun statusRecording(source: String): String =
                app.getString(R.string.status_capturing, source)

            override fun statusFallback(requested: String, initialized: String): String =
                app.getString(R.string.status_source_fallback, requested, initialized)

            override fun channelLabel(channel: InputChannel): String =
                InputDeviceLabels.channel(app, channel)

            override fun systemDefaultInput(): String =
                app.getString(R.string.input_system_default)

            override fun requestedInputRoute(label: String): String =
                app.getString(R.string.input_route_requested, label)

            override fun inputDescriptor(source: String, channel: String, route: String): String =
                app.getString(R.string.input_descriptor, source, channel, route)
        }
}

/** Capture input whose status/metadata come from a source identity. */
private class IdentityCaptureInput(
    private val identity: CaptureSourceIdentity,
    private val strings: CaptureSourceStrings,
) : CaptureInput {
    override val source: SampleSource = SampleSource { _, _, _ ->
        error("This capture input has no PCM source")
    }

    override fun statusMessage(recording: Boolean): String = identity.status(recording, strings)

    override fun metadataSource(): String = identity.metadataSource(strings)
}

/** Capture input backed by an opened, started [AudioRecord]. */
private class DeviceCaptureInput(
    private val record: AudioRecord,
    private val identity: CaptureSourceIdentity,
    override val source: SampleSource,
    private val strings: CaptureSourceStrings,
) : CaptureInput {
    override fun statusMessage(recording: Boolean): String = identity.status(recording, strings)

    override fun metadataSource(): String = identity.metadataSource(strings)

    override fun close() {
        runCatching { record.stop() }
        runCatching { record.release() }
    }
}

/** Production [ReplaySourceOpener]: SPLG validation plus ReplayCache decoding. */
internal class AndroidReplaySourceOpener(private val app: Context) : ReplaySourceOpener {
    override fun open(
        file: File,
        cfg: AnalysisConfig,
        isActiveOutput: (File) -> Boolean,
    ): ReplaySource {
        var replayFile = file
        var cached: File? = null
        val magic = ByteArray(4).also { m -> file.inputStream().use { it.read(m) } }
            .let { String(it, Charsets.US_ASCII) }
        // A live capture is still being appended to, so its missing footer is
        // expected; every other SPLG source must be complete before its
        // readable prefix is presented as a finished replay.
        val replayingActiveOutput = magic == "SPLG" && isActiveOutput(file)
        if (magic == "SPLG" && !replayingActiveOutput && !SplgFiles.hasCompleteFooter(file)) {
            throw FileOperationException(
                FileFailureKind.DAMAGED_SOURCE,
                "SPLG file is incomplete",
            )
        }
        try {
            if (magic != "SPLG") {
                // Decode WAV or compressed input into a bounded, reusable cache
                // entry. Replay never holds the whole source or decoded PCM.
                val key = ReplayCache.sourceForFile(file)
                val decoded = ReplayCache.obtain(app, key, cfg.cacheFileLimit) { tmp ->
                    if (magic == "RIFF" || magic == "RF64") {
                        // Do not turn a truncated WAV into a shorter cache
                        // entry that later looks like a complete recording.
                        val info = WavCodec.info(file, strict = true)
                        if (info.frames <= 0) {
                            throw FileOperationException(
                                FileFailureKind.DAMAGED_SOURCE,
                                "WAV file contains no audio",
                            )
                        }
                        WavCodec.import(file, tmp)
                    } else {
                        AudioDecode.decodeFileToSplg(file, tmp)
                    }
                }
                ReplayCache.markActive(decoded)
                cached = decoded
                replayFile = decoded
            }
            val cursor = ReplayCursor(replayFile)
            cursor.open()
            val rate = cursor.rate
            val totalFrames = runCatching { SplgReader.countFrames(replayFile) }.getOrDefault(0L)
            return CursorReplaySource(cursor, cached, replayingActiveOutput, totalFrames)
        } catch (t: Throwable) {
            cached?.let { ReplayCache.clearActive(it) }
            throw t
        }
    }

    private class CursorReplaySource(
        private val cursor: ReplayCursor,
        private val cached: File?,
        override val activeOutput: Boolean,
        override val totalFrames: Long,
    ) : ReplaySource {
        override val sampleRate: Int get() = cursor.rate

        override val positionFrames: Long get() = cursor.positionFrames

        override val error: String? get() = cursor.error

        override fun readFrames(destination: ShortArray, offset: Int, length: Int): Int =
            cursor.readFrames(destination, offset, length)

        override fun seekTo(targetFrames: Long, isCancelled: () -> Boolean): Boolean =
            cursor.seekTo(targetFrames, isCancelled)

        override fun close() {
            runCatching { cursor.close() }
            cached?.let { ReplayCache.clearActive(it) }
        }
    }
}

/** Production [SessionTexts] backed by Android string resources. */
internal class AndroidSessionTexts(private val app: Context) : SessionTexts {
    override fun statusReplaying(): String = app.getString(R.string.status_replaying)

    override fun statusReplayDone(): String = app.getString(R.string.status_replay_done)

    override fun errorReplayStorage(): String = app.getString(R.string.error_replay_storage)

    override fun errorReplay(detail: String): String = app.getString(R.string.error_replay, detail)

    override fun triggerRequiresCapture(): String =
        app.getString(R.string.error_trigger_requires_capture)

    override fun recordingOutputsDisabled(): String =
        app.getString(R.string.recording_outputs_disabled)

    /**
     * User-facing capture failure: explains the specific reason (permission,
     * unavailable input, unsupported format, start failure) and lists the
     * inputs that remain selectable after the device check, instead of the
     * generic "capture failed" text.
     */
    override fun captureFailure(cfg: AnalysisConfig, error: Throwable): String {
        val reason = AudioInputFailures.classify(error)
        if (reason == AudioInputFailureReason.PERMISSION_DENIED) {
            return app.getString(R.string.error_capture_permission)
        }
        val unavailable = AppPrefs.unavailableSources(app)
        val available = AudioInputFailures.availableSourceLabels(
            all = AppPrefs.sourceOptions,
            unavailable = unavailable,
            labelOf = { AppPrefs.sourceLabel(app, it) },
        )
        val availableText = if (available.isEmpty()) {
            app.getString(R.string.error_capture_available_none)
        } else {
            available.joinToString(", ")
        }
        val source = AppPrefs.sourceLabel(app, cfg.source)
        val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return when (reason) {
            AudioInputFailureReason.INPUT_DEVICE_UNAVAILABLE ->
                app.getString(R.string.error_capture_source_unavailable, source, availableText)
            AudioInputFailureReason.INIT_FAILED ->
                app.getString(R.string.error_capture_source_init, source, availableText)
            AudioInputFailureReason.START_FAILED ->
                app.getString(R.string.error_capture_source_start, source, availableText)
            AudioInputFailureReason.UNKNOWN ->
                app.getString(R.string.error_capture_unknown, detail, availableText)
            AudioInputFailureReason.PERMISSION_DENIED ->
                app.getString(R.string.error_capture_permission)
        }
    }
}

/** Production [EngineDependencies] for one Android `applicationContext`. */
internal class AndroidEngineDependencies(app: Context) : EngineDependencies {
    private val appContext = app.applicationContext

    override val clock: AnalysisClock get() = SystemAnalysisClock

    override val dispatcher: MainDispatch get() = AndroidMainDispatch

    override val appVersion: String get() = BuildConfig.VERSION_NAME

    override val audioSources: AudioSourceFactory = AndroidAudioSourceFactory(appContext)

    override val replaySources: ReplaySourceOpener = AndroidReplaySourceOpener(appContext)

    override val texts: SessionTexts = AndroidSessionTexts(appContext)

    override val fftBackendFactory: (fftSize: Int) -> FftEngine? = { size ->
        defaultFftBackendFactory(size)
    }

    override val bandBackendFactory: (cfg: AnalysisConfig, sampleRate: Int) -> BandBackend? =
        { _, _ -> null }

    override fun micCorrection(cfg: AnalysisConfig): MicCorrectionCurve? =
        AppPrefs.micCorrectionCurve(cfg)

    override fun outputDirectory(): File = AppPrefs.capturesDir(appContext)
}

/**
 * Context-lazy production dependencies for the [AnalysisSession] facade: the
 * engine can be constructed without a `Context` (the UI attaches observers
 * before any capture starts) while input, replay and text services only
 * resolve the application context when a session actually starts.
 */
internal class ContextBackedEngineDependencies(
    private val context: () -> Context,
) : EngineDependencies {
    private val android: AndroidEngineDependencies by lazy {
        AndroidEngineDependencies(context())
    }

    override val clock: AnalysisClock get() = SystemAnalysisClock

    override val dispatcher: MainDispatch get() = AndroidMainDispatch

    override val appVersion: String get() = BuildConfig.VERSION_NAME

    override val audioSources: AudioSourceFactory get() = android.audioSources

    override val replaySources: ReplaySourceOpener get() = android.replaySources

    override val texts: SessionTexts get() = android.texts

    override val fftBackendFactory: (fftSize: Int) -> FftEngine? get() = ::defaultFftBackendFactory

    override val bandBackendFactory: (cfg: AnalysisConfig, sampleRate: Int) -> BandBackend? get() =
        { _, _ -> null }

    override fun micCorrection(cfg: AnalysisConfig): MicCorrectionCurve? =
        android.micCorrection(cfg)

    override fun outputDirectory(): File = android.outputDirectory()
}

