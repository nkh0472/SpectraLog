package dev.spectralog.app

import android.content.Context
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.SpectrumFrame
import java.io.File
import kotlin.LazyThreadSafetyMode

/**
 * Process-wide facade over the single [AnalysisEngine] instance. Capture,
 * replay, averaging, levels, recording and CSV delivery live in the engine
 * (which can be constructed with injected sources and clocks for tests);
 * this object keeps the long-standing entry points used by the UI and the
 * foreground service unchanged.
 */
object AnalysisSession {
    enum class State { IDLE, CAPTURING, REPLAYING, ERROR }

    interface Listener {
        fun onFrame(frame: SpectrumFrame, level: LevelSnapshot, sequence: Long)
        /** Latest time-domain samples (only sent while a scope wants them). */
        fun onWaveform(samples: FloatArray) {}
        /** Latest loudness, RMS and true-peak readings (unfiltered input). */
        fun onLoudness(loudness: LoudnessSnapshot) {}
        /** Latest monophonic pitch estimate from the unfiltered input (~10/s). */
        fun onPitch(pitch: PitchResult) {}
        /** Latest input level in the tuner-only path (no spectrum frames are produced there). */
        fun onLevel(level: LevelSnapshot) {}
        /** Smoothed analysis load, delivered display rate and drawn rate. */
        fun onPerformance(performance: PerformanceSnapshot) {}
        fun onStatus(state: State, message: String?)
    }

    data class PerformanceSnapshot(
        val analysisLoadPercent: Int,
        /** Frames delivered to the UI per second; not the drawn rate. */
        val deliveryFps: Float,
        /**
         * Worker pressure by the shared [PerformanceThresholds] rule (5% of hops
         * over budget or three consecutive overruns). The live warning uses
         * [decidePerformanceAction]; this legacy flag never adds a second
         * threshold set.
         */
        val overloaded: Boolean,
        /** Elapsed window for the delivery and draw counts in this snapshot. */
        val windowNs: Long = 0L,
        /** Duration of the worker window that produced the counts below. */
        val producerWindowNs: Long = 0L,
        /** Worker hops completed in the window. */
        val hops: Int = 0,
        /** Spectra the worker produced in the window. */
        val spectraProduced: Int = 0,
        /** Frames delivered to the UI in the window. */
        val deliveries: Int = 0,
        /** Over-budget hops in the window. */
        val overruns: Int = 0,
        /** Longest run of consecutive over-budget hops in the window. */
        val maxConsecutiveOverruns: Int = 0,
        /** Longest gap between delivered frames, including the window edge. */
        val longestDeliveryGapNs: Long = 0L,
        /** Effective hop in nanoseconds, used as the production budget. */
        val effectiveIntervalNs: Long = 0L,
        /** Timestamp of the window end (elapsedRealtimeNanos). */
        val windowEndNs: Long = 0L,
        /** Distinct frames drawn by the spectrum view in the same window. */
        val drawCount: Int = 0,
        /** Distinct drawn frames per second; 0 until the UI reports draws. */
        val drawFps: Float = 0f,
    ) {
        /** Legacy name for [deliveryFps]; the drawn rate is [drawFps]. */
        @Deprecated("Use deliveryFps for the delivery rate and drawFps for drawn frames")
        val fps: Float get() = deliveryFps
    }

    /**
     * Application context supplied by [startCapture] / [playFile]. The engine
     * only resolves its Android-backed services (audio input, replay decoding,
     * strings, capture directory) when a worker actually uses them, so UI code
     * may attach listeners and observers before any context is known.
     */
    @Volatile
    private var appContext: Context? = null

    private val engine: AnalysisEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AnalysisEngine(
            ContextBackedEngineDependencies {
                checkNotNull(appContext) {
                    "AnalysisSession requires an Android context before capture or replay"
                }
            },
        )
    }

    val state: State get() = engine.state

    /** True while the current microphone worker is writing a recording. */
    val recording: Boolean get() = engine.recording

    /** Elapsed real time since the current recording started, or 0 when not recording. */
    val recordingElapsedMs: Long get() = engine.recordingElapsedMs

    /**
     * Files whose capture writers are open right now, including active CSV
     * sidecars and the current rotated segment. Cleared only by the worker
     * that opened them, after its writers have closed, so a stopped or failed
     * session keeps protecting its outputs until the worker has released them.
     */
    internal val activeOutputs: ActiveOutputs get() = engine.activeOutputs

    val statusMessage: String? get() = engine.statusMessage

    /**
     * Published transition of the triggered-capture gate. The gate itself is
     * owned by the capture worker, so only OFF / ARMED / WRITING_EVENT
     * transitions are exposed, never ticking gate state.
     */
    val triggerPhase: TriggerPhase get() = engine.triggerPhase

    /** Monotonic identifier of the current or last worker session; changes on start and stop. */
    val sessionId: Long get() = engine.sessionId

    /** Optional live-display check fed by the capture worker and the UI. */
    fun setLiveCheck(check: LiveDisplayCheck?) = engine.setLiveCheck(check)

    /** Publishes the currently displayed frequency span. Safe from any thread. */
    fun setLiveDisplayRange(minHz: Float, maxHz: Float) = engine.setLiveDisplayRange(minHz, maxHz)

    /** Marks whether a live feature needs all bins; see [LiveSpectrumComputePolicy]. */
    fun setFullSpectrumRequired(required: Boolean) = engine.setFullSpectrumRequired(required)

    /**
     * Optional trigger-threshold preview. The capture worker feeds it raw hops
     * only while live monitoring (recording is false); replay and tuner paths
     * never see it.
     */
    internal fun setTriggerPreview(preview: TriggerPreview?) = engine.setTriggerPreview(preview)

    fun setWaveformEnabled(enabled: Boolean) = engine.setWaveformEnabled(enabled)

    /**
     * Turns pitch analysis on or off. Safe to call from any thread: the worker
     * reads the flag on its next block and never runs the detector while the
     * tuner is disabled. Disabling drops any pending pitch result.
     */
    fun setTunerEnabled(enabled: Boolean, computeConfidence: Boolean = false) =
        engine.setTunerEnabled(enabled, computeConfidence)

    /**
     * Toggles the optional A/C/Z-weighted level readout without restarting the
     * worker. The meter sees the same raw unfiltered samples as loudness.
     */
    fun setWeightingEnabled(enabled: Boolean) = engine.setWeightingEnabled(enabled)

    fun setWeightingMode(mode: AcousticWeighting) = engine.setWeightingMode(mode)

    /**
     * Sets the microphone response correction used only for display, peaks and
     * CSV statistics. Raw PCM written to SPLG is never modified.
     */
    fun setMicCorrection(curve: MicCorrectionCurve?) = engine.setMicCorrection(curve)

    fun setListener(l: Listener?) = engine.setListener(l)

    fun addObserver(o: (State, String?) -> Unit) = engine.addObserver(o)

    fun removeObserver(o: (State, String?) -> Unit) = engine.removeObserver(o)

    fun addTriggerObserver(o: (TriggerPhase) -> Unit) = engine.addTriggerObserver(o)

    fun removeTriggerObserver(o: (TriggerPhase) -> Unit) = engine.removeTriggerObserver(o)

    /** Notified on the main thread when [activeOutputs] changes. */
    fun addOutputObserver(o: () -> Unit) = engine.addOutputObserver(o)

    fun removeOutputObserver(o: () -> Unit) = engine.removeOutputObserver(o)

    fun isActive(): Boolean = engine.isActive()

    /** Starts microphone (or test signal) capture on a worker thread. */
    @Synchronized
    fun startCapture(context: Context, cfg: AnalysisConfig, recording: Boolean = false) {
        appContext = context.applicationContext
        engine.startCapture(cfg, recording)
    }

    /** Starts replayed analysis of SPLG, WAV or platform-decodable audio. */
    @Synchronized
    fun playFile(context: Context, file: File, cfg: AnalysisConfig) {
        appContext = context.applicationContext
        engine.playFile(file, cfg)
    }

    /** Stops only microphone capture; a replay is left untouched. */
    @Synchronized
    fun stopCapture() = engine.stopCapture()

    /** True while file-analysis replay is paused at a hop boundary. */
    val replayPaused: Boolean get() = engine.replayPaused

    /** Current replay position/total snapshot; [ReplayProgress.NONE] when idle. */
    internal val replayProgress: ReplayProgress get() = engine.replayProgress

    /** Current replay speed preset (0.5x..2x, default 1x). */
    internal val replaySpeed: Float get() = engine.replaySpeed

    /**
     * Changes the replay speed preset. The speed scales pacing only: every hop
     * is still analyzed, so pitch stays unchanged. Returns false when no live
     * replay gate accepted the request.
     */
    @Synchronized
    fun setReplaySpeed(speed: Float): Boolean = engine.setReplaySpeed(speed)

    /**
     * Seeks the current replay to [positionMs] (clamped to the known duration).
     * Works while playing or paused; the worker applies the seek at the next
     * hop boundary. Returns false when the duration is unknown or no replay is
     * active.
     */
    @Synchronized
    fun seekReplayToMs(positionMs: Long): Boolean = engine.seekReplayToMs(positionMs)

    /** Seeks the replay by [deltaMs] (negative seeks backward). */
    @Synchronized
    fun seekReplayByMs(deltaMs: Long): Boolean = engine.seekReplayByMs(deltaMs)

    /**
     * Pauses file-analysis replay at its next hop boundary; live capture and
     * recording are never affected. Returns false when no replay is active.
     */
    @Synchronized
    fun pauseReplay(): Boolean = engine.pauseReplay()

    /** Resumes a paused file-analysis replay; returns false when not paused. */
    @Synchronized
    fun resumeReplay(): Boolean = engine.resumeReplay()

    /**
     * Stops a paused replay worker, e.g. when the foreground service is torn
     * down. An unpaused replay and live capture/recording are left untouched.
     */
    @Synchronized
    fun stopPausedReplay(): Boolean = engine.stopPausedReplay()

    @Synchronized
    fun stop() = engine.stop()
}
