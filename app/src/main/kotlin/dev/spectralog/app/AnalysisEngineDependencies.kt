package dev.spectralog.app

import dev.spectralog.core.dsp.BandBackend
import dev.spectralog.core.dsp.FftEngine
import dev.spectralog.core.dsp.MicCorrectionCurve
import java.io.Closeable
import java.io.File

/**
 * Monotonic/wall-clock time and interruptible sleeps used by the analysis
 * engine. Production uses [SystemAnalysisClock]; tests inject a fake clock to
 * drive pacing, CSV intervals and performance windows without real waits.
 */
internal interface AnalysisClock {
    /** Milliseconds since boot (monotonic, `SystemClock.elapsedRealtime`). */
    fun elapsedRealtimeMs(): Long

    /** Nanoseconds since boot (monotonic, `SystemClock.elapsedRealtimeNanos`). */
    fun elapsedRealtimeNanos(): Long

    /** Wall-clock time in milliseconds. */
    fun wallTimeMs(): Long

    /** Monotonic time for pacing and deadline arithmetic. */
    fun nanoTime(): Long

    @Throws(InterruptedException::class)
    fun sleepMs(ms: Long)

    @Throws(InterruptedException::class)
    fun sleepNanos(nanos: Long)
}

/** Delivers UI callbacks on the main thread; tests use a direct dispatcher. */
internal fun interface MainDispatch {
    fun post(block: () -> Unit)
}

/**
 * An opened mono capture input: either a device microphone (or routed input)
 * or the built-in test signal described to the user. [source] matches the
 * `AudioRecord.read(ShortArray, Int, Int, Int)` contract: short reads are
 * accumulated by [PcmHopReader], negative values are error codes.
 */
internal interface CaptureInput : Closeable {
    val source: SampleSource

    /** User-facing source description shown alongside the capturing state. */
    fun statusMessage(recording: Boolean): String

    /** Source label stored in capture metadata. */
    fun metadataSource(): String

    /** Stops and releases the underlying audio resource, if any. */
    override fun close() {}
}

/** Opens the configured microphone input or describes the built-in test signal. */
internal interface AudioSourceFactory {
    /** Opens the device input for [cfg]; throws on permission/init/start failures. */
    fun open(cfg: AnalysisConfig): CaptureInput

    /** Status/metadata texts for the built-in test signal (no audio handle). */
    fun testSignal(): CaptureInput
}

/** Frame-level PCM16 replay stream (SPLG reader or a test fake). */
internal interface ReplaySource : Closeable {
    val sampleRate: Int
    val totalFrames: Long

    /** True when the file is a live capture still being appended to. */
    val activeOutput: Boolean

    /** Index of the next frame [readFrames] would return. */
    val positionFrames: Long

    /** Reader/decoder error for a damaged source, if any. */
    val error: String?

    /** Reads up to [length] frames; 0 means end of file. */
    fun readFrames(destination: ShortArray, offset: Int, length: Int): Int

    /** Moves the stream to [targetFrames]; false only when [isCancelled] aborts. */
    fun seekTo(targetFrames: Long, isCancelled: () -> Boolean = { false }): Boolean
}

/**
 * Resolves a user-picked file into a [ReplaySource]: SPLG files are validated
 * directly, other formats are decoded into the bounded [ReplayCache].
 */
internal interface ReplaySourceOpener {
    fun open(
        file: File,
        cfg: AnalysisConfig,
        isActiveOutput: (File) -> Boolean,
    ): ReplaySource
}

/** Strings the engine needs without holding an Android `Context`. */
internal interface SessionTexts {
    fun statusReplaying(): String
    fun statusReplayDone(): String
    fun errorReplayStorage(): String
    fun errorReplay(detail: String): String
    fun triggerRequiresCapture(): String
    fun recordingOutputsDisabled(): String
    fun captureFailure(cfg: AnalysisConfig, error: Throwable): String
}

/**
 * Everything [AnalysisEngine] touches outside its own state: time, UI
 * dispatch, capture/replay sources, user-facing texts, output directory and
 * the FFT/band backend factories. The production implementation wraps the
 * Android APIs; JVM tests inject fakes and in-process backends.
 *
 * [fftBackendFactory] and [bandBackendFactory] are the seams for the core
 * `FftBackend`/`BandBackend` contracts. The FFT factory already feeds
 * [SpectrumAnalyzer]; the band factory is reserved for the upcoming band
 * backend wiring and currently keeps the in-process Kotlin analyzers.
 */
internal interface EngineDependencies {
    val clock: AnalysisClock
    val dispatcher: MainDispatch
    val appVersion: String
    val audioSources: AudioSourceFactory
    val replaySources: ReplaySourceOpener
    val texts: SessionTexts
    val fftBackendFactory: (fftSize: Int) -> FftEngine?
    val bandBackendFactory: (cfg: AnalysisConfig, sampleRate: Int) -> BandBackend?
    fun micCorrection(cfg: AnalysisConfig): MicCorrectionCurve?
    fun outputDirectory(): File
}
