package dev.spectralog.app

import dev.spectralog.R

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.FrameProvenance
import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.LevelStats
import dev.spectralog.core.dsp.LoudnessMeter
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.PitchDetector
import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.ScopeMath
import dev.spectralog.core.dsp.SpectrumComputeWindow
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumAverager
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.ThirdOctave
import dev.spectralog.core.dsp.TunerPitchAnalyzer
import dev.spectralog.core.dsp.WeightingMeter
import dev.spectralog.core.format.SplgMetadata
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import dev.spectralog.core.format.WavCodec
import dev.spectralog.core.signal.TestSignalGenerator
import dev.spectralog.BuildConfig
import dev.spectralog.fft.NativeFft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Owns the single analysis worker (microphone capture or file replay). The
 * foreground service keeps the process alive while [State.CAPTURING]; the UI
 * only attaches a listener and renders what the worker publishes.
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
        /** Frames delivered to the UI in the same window. */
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

    private val main = Handler(Looper.getMainLooper())
    private val observers = ArrayList<(State, String?) -> Unit>()
    private val triggerObservers = ArrayList<(TriggerPhase) -> Unit>()

    private const val WORKER_STOP_TIMEOUT_MS = 2500L
    private const val TUNER_WINDOW_SAMPLES = 4096
    private const val TUNER_MAX_ANALYSES_PER_SECOND = 10
    private const val TUNER_CAPTURE_HOP_MS = 20L
    private const val TUNER_LEVEL_INTERVAL_MS = 100L

    /**
     * Scope for waiting on stopped workers. Waiting must never block the
     * caller (MainActivity and CaptureService stop from the main thread).
     */
    private val stopScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stopWaiter = WorkerStopWaiter(stopScope, WORKER_STOP_TIMEOUT_MS)

    /**
     * Detached workers that may still be shutting down and releasing their
     * audio/file resources. Guarded by the AnalysisSession monitor.
     */
    private val retiring = ArrayList<Thread>()

    @Volatile
    var state: State = State.IDLE
        private set

    /** True while the current microphone worker is writing a recording. */
    @Volatile
    var recording: Boolean = false
        private set

    @Volatile
    private var recordingStartedElapsedRealtime: Long = 0L

    /** Elapsed real time since the current recording started, or 0 when not recording. */
    val recordingElapsedMs: Long
        get() {
            val started = recordingStartedElapsedRealtime
            if (!recording || started <= 0L) return 0L
            return (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
        }

    /**
     * Files whose capture writers are open right now, including active CSV
     * sidecars and the current rotated segment. Cleared only by the worker
     * that opened them, after its writers have closed, so a stopped or failed
     * session keeps protecting its outputs until the worker has released them.
     */
    @Volatile
    internal var activeOutputs: ActiveOutputs = ActiveOutputs.NONE
        private set

    private val activeOutputLock = Any()
    private val activeOutputsByWorker = HashMap<Thread, ActiveOutputs>()
    private val outputObservers = ArrayList<() -> Unit>()

    @Volatile
    var statusMessage: String? = null
        private set

    /**
     * Published transition of the triggered-capture gate. The gate itself is
     * owned by the capture worker, so only OFF / ARMED / WRITING_EVENT
     * transitions are exposed, never ticking gate state.
     */
    @Volatile
    var triggerPhase: TriggerPhase = TriggerPhase.OFF
        private set

    @Volatile
    private var listener: Listener? = null

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var cancelFlag: AtomicBoolean? = null

    /** Pause gate of the current file-analysis replay worker (TODO A4). */
    private val replayPause = ReplayPauseOwner()

    /** Latest replay position snapshot published by the replay worker (#25). */
    @Volatile
    private var replayProgressState: ReplayProgress = ReplayProgress.NONE

    /** Requested replay speed preset, mirrored for the UI (#25). */
    @Volatile
    private var replaySpeedState: Float = ReplaySpeeds.DEFAULT

    private data class PendingFrame(
        val frame: SpectrumFrame,
        val level: LevelSnapshot,
        val waveform: FloatArray?,
        val loudness: LoudnessSnapshot?,
        val sequence: Long,
    )

    private data class PendingPerformance(
        val analysisLoadPercent: Int,
        val effectiveIntervalNs: Long = 0L,
        val producerWindowNs: Long = 0L,
        val hops: Int = 0,
        val spectraProduced: Int = 0,
        val overruns: Int = 0,
        val maxConsecutiveOverruns: Int = 0,
    )

    private data class PendingPitch(
        val generation: Long,
        val pitch: PitchResult,
    )

    private data class PendingLevel(
        val generation: Long,
        val level: LevelSnapshot,
    )

    private val pending = AtomicReference<PendingFrame?>(null)
    private val pendingPerformance = AtomicReference<PendingPerformance?>(null)
    private val pendingPitch = AtomicReference<PendingPitch?>(null)
    private val pendingLevel = AtomicReference<PendingLevel?>(null)
    private val drainScheduled = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0)

    /** Monotonic identifier of the current or last worker session; changes on start and stop. */
    val sessionId: Long
        get() = sessionGeneration.get()

    private var deliveredSincePerf = 0
    private var perfBaselineMs = 0L
    private var perfLastFrameNs = 0L
    private var perfLongestDeliveryGapNs = 0L

    @Volatile
    private var waveformEnabled = false

    @Volatile
    private var tunerEnabled = false

    /**
     * Whether the spectrum tuner readout path computes pitch confidence.
     * Tuner mode always computes it; the spectrum readout only when the user
     * enabled the confidence option. Read by the worker on each analysis.
     */
    @Volatile
    private var tunerConfidence = false

    @Volatile
    private var weightingEnabled = false

    @Volatile
    private var weightingMode = AcousticWeighting.A

    @Volatile
    private var micCorrection: MicCorrectionCurve? = null

    @Volatile
    private var liveCheck: LiveDisplayCheck? = null

    /** Optional live-display check fed by the capture worker and the UI. */
    fun setLiveCheck(check: LiveDisplayCheck?) {
        liveCheck = check
    }

    @Volatile
    private var triggerPreview: TriggerPreview? = null

    /** Displayed frequency span published by the UI for partial live spectra (#24). */
    private data class LiveDisplayRange(val minHz: Float, val maxHz: Float)

    @Volatile
    private var liveDisplayRange: LiveDisplayRange? = null

    /**
     * Set by the UI when a feature that needs every bin (baseline comparison)
     * is active. Live capture then keeps producing full-spectrum frames.
     */
    @Volatile
    private var fullSpectrumRequired = false

    /** Publishes the currently displayed frequency span. Safe from any thread. */
    fun setLiveDisplayRange(minHz: Float, maxHz: Float) {
        liveDisplayRange = LiveDisplayRange(minHz, maxHz)
    }

    /** Marks whether a live feature needs all bins; see [LiveSpectrumComputePolicy]. */
    fun setFullSpectrumRequired(required: Boolean) {
        fullSpectrumRequired = required
    }

    private fun liveComputeWindow(cfg: AnalysisConfig, recording: Boolean): SpectrumComputeWindow? {
        if (recording || fullSpectrumRequired) return null
        val range = liveDisplayRange ?: return null
        return LiveSpectrumComputePolicy.windowFor(
            config = cfg,
            visibleMinHz = range.minHz,
            visibleMaxHz = range.maxHz,
            recording = false,
            fullSpectrumRequired = false,
        )
    }

    /**
     * Optional trigger-threshold preview. The capture worker feeds it raw hops
     * only while live monitoring (recording is false); replay and tuner paths
     * never see it.
     */
    internal fun setTriggerPreview(preview: TriggerPreview?) {
        triggerPreview = preview
    }

    fun setWaveformEnabled(enabled: Boolean) {
        waveformEnabled = enabled
    }

    /**
     * Turns pitch analysis on or off. Safe to call from any thread: the worker
     * reads the flag on its next block and never runs the detector while the
     * tuner is disabled. Disabling drops any pending pitch result.
     */
    fun setTunerEnabled(enabled: Boolean, computeConfidence: Boolean = false) {
        tunerEnabled = enabled
        tunerConfidence = computeConfidence
        if (!enabled) {
            pendingPitch.set(null)
            pendingLevel.set(null)
        }
    }

    /**
     * Toggles the optional A/C/Z-weighted level readout without restarting the
     * worker. The meter sees the same raw unfiltered samples as loudness.
     */
    fun setWeightingEnabled(enabled: Boolean) {
        weightingEnabled = enabled
    }

    fun setWeightingMode(mode: AcousticWeighting) {
        weightingMode = mode
    }

    /**
     * Sets the microphone response correction used only for display, peaks and
     * CSV statistics. Raw PCM written to SPLG is never modified.
     */
    fun setMicCorrection(curve: MicCorrectionCurve?) {
        micCorrection = curve
    }

    fun setListener(l: Listener?) {
        listener = l
        if (l != null) {
            deliveredSincePerf = 0
            perfBaselineMs = 0L
            perfLastFrameNs = 0L
            perfLongestDeliveryGapNs = 0L
        }
    }

    fun addObserver(o: (State, String?) -> Unit) {
        synchronized(observers) { observers.add(o) }
    }

    fun removeObserver(o: (State, String?) -> Unit) {
        synchronized(observers) { observers.remove(o) }
    }

    fun addTriggerObserver(o: (TriggerPhase) -> Unit) {
        synchronized(triggerObservers) { triggerObservers.add(o) }
    }

    fun removeTriggerObserver(o: (TriggerPhase) -> Unit) {
        synchronized(triggerObservers) { triggerObservers.remove(o) }
    }

    /** Notified on the main thread when [activeOutputs] changes. */
    fun addOutputObserver(o: () -> Unit) {
        synchronized(outputObservers) {
            if (!outputObservers.contains(o)) outputObservers.add(o)
        }
    }

    fun removeOutputObserver(o: () -> Unit) {
        synchronized(outputObservers) { outputObservers.remove(o) }
    }

    private fun publishActiveOutputs(owner: Thread, files: Set<File>) {
        val changed: Boolean
        synchronized(activeOutputLock) {
            if (files.isEmpty()) {
                activeOutputsByWorker.remove(owner)
            } else {
                activeOutputsByWorker[owner] = ActiveOutputs.of(files)
            }
            val merged = activeOutputsByWorker.values.fold(ActiveOutputs.NONE) { all, next ->
                all + next
            }
            changed = merged != activeOutputs
            if (changed) activeOutputs = merged
        }
        if (changed) {
            main.post {
                val snapshot = synchronized(outputObservers) { outputObservers.toList() }
                snapshot.forEach { it() }
            }
        }
    }

    private fun publishTriggerPhase(phase: TriggerPhase) {
        if (triggerPhase == phase) return
        triggerPhase = phase
        main.post {
            val snapshot = synchronized(triggerObservers) { triggerObservers.toList() }
            snapshot.forEach { it(phase) }
        }
    }

    fun isActive(): Boolean = state == State.CAPTURING || state == State.REPLAYING

    /** Starts microphone (or test signal) capture on a worker thread. */
    @Synchronized
    fun startCapture(context: Context, cfg: AnalysisConfig, recording: Boolean = false) {
        stopWorker()
        resetPerformance()
        tunerEnabled = cfg.showTuner || cfg.tunerMode
        tunerConfidence = cfg.tunerMode || cfg.tunerReadoutConfidence
        weightingEnabled = cfg.showWeighting
        weightingMode = cfg.weighting
        micCorrection = AppPrefs.micCorrectionCurve(cfg)
        val generation = sessionGeneration.get()
        val cancel = AtomicBoolean(false)
        cancelFlag = cancel
        val app = context.applicationContext
        // Tuner-only mode never records or writes CSV files, even if a caller
        // still asks for a recording.
        val effectiveRecording = recording && !cfg.tunerMode
        this.recording = effectiveRecording
        recordingStartedElapsedRealtime =
            if (effectiveRecording && !(cfg.triggeredRecording && cfg.saveCapture)) {
                SystemClock.elapsedRealtime()
            } else {
                0L
            }
        publishTriggerPhase(
            if (effectiveRecording && cfg.triggeredRecording && cfg.saveCapture) {
                TriggerPhase.ARMED
            } else {
                TriggerPhase.OFF
            },
        )
        setState(State.CAPTURING, null)
        retiring.removeAll { !it.isAlive }
        val previous = retiring.toList()
        val thread = Thread({
            awaitRetiringWorkers(previous, cancel)
            if (!cancel.get()) {
                if (cfg.tunerMode) {
                    runTunerCapture(app, cfg, cancel, generation)
                } else {
                    runCapture(app, cfg, cancel, effectiveRecording, generation)
                }
            }
        }, "spectralog-capture")
        worker = thread
        thread.start()
    }

    /** Starts replayed analysis of SPLG, WAV or platform-decodable audio. */
    @Synchronized
    fun playFile(context: Context, file: File, cfg: AnalysisConfig) {
        stopWorker()
        resetPerformance()
        tunerEnabled = cfg.showTuner || cfg.tunerMode
        tunerConfidence = cfg.tunerMode || cfg.tunerReadoutConfidence
        weightingEnabled = cfg.showWeighting
        weightingMode = cfg.weighting
        micCorrection = AppPrefs.micCorrectionCurve(cfg)
        val generation = sessionGeneration.get()
        val cancel = AtomicBoolean(false)
        cancelFlag = cancel
        val app = context.applicationContext
        val pauseControl = replayPause.begin()
        setState(State.REPLAYING, app.getString(R.string.status_replaying))
        retiring.removeAll { !it.isAlive }
        val previous = retiring.toList()
        val thread = Thread({
            awaitRetiringWorkers(previous, cancel)
            if (!cancel.get()) runReplay(app, file, cfg, cancel, generation, pauseControl)
        }, "spectralog-replay")
        worker = thread
        thread.start()
    }

    /** Stops only microphone capture; a replay is left untouched. */
    @Synchronized
    fun stopCapture() {
        if (state == State.CAPTURING) {
            stopWorker()
            setState(State.IDLE, null)
        }
    }

    /** True while file-analysis replay is paused at a hop boundary. */
    val replayPaused: Boolean
        get() = replayPause.isPaused

    /** Current replay position/total snapshot; [ReplayProgress.NONE] when idle. */
    internal val replayProgress: ReplayProgress
        get() = replayProgressState

    /** Current replay speed preset (0.5x..2x, default 1x). */
    internal val replaySpeed: Float
        get() = replaySpeedState

    /**
     * Changes the replay speed preset. The speed scales pacing only: every hop
     * is still analyzed, so pitch stays unchanged. Returns false when no live
     * replay gate accepted the request.
     */
    @Synchronized
    fun setReplaySpeed(speed: Float): Boolean {
        if (state != State.REPLAYING) return false
        val normalized = ReplaySpeeds.normalize(speed)
        if (!replayPause.setSpeed(normalized)) return false
        replaySpeedState = normalized
        return true
    }

    /**
     * Seeks the current replay to [positionMs] (clamped to the known duration).
     * Works while playing or paused; the worker applies the seek at the next
     * hop boundary. Returns false when the duration is unknown or no replay is
     * active.
     */
    @Synchronized
    fun seekReplayToMs(positionMs: Long): Boolean {
        val progress = replayProgressState
        if (!progress.hasDuration) return false
        val targetMs = positionMs.coerceIn(0L, progress.totalMs)
        val targetFrames = ReplayTime.msToFrames(targetMs, progress.sampleRate)
        return seekReplayToFramesLocked(progress, targetFrames)
    }

    /** Seeks the replay by [deltaMs] (negative seeks backward). */
    @Synchronized
    fun seekReplayByMs(deltaMs: Long): Boolean {
        val progress = replayProgressState
        if (!progress.hasDuration) return false
        val deltaFrames = (deltaMs * progress.sampleRate) / 1000L
        val targetFrames = (progress.positionFrames + deltaFrames)
            .coerceIn(0L, progress.totalFrames)
        return seekReplayToFramesLocked(progress, targetFrames)
    }

    private fun seekReplayToFramesLocked(progress: ReplayProgress, targetFrames: Long): Boolean {
        if (state != State.REPLAYING) return false
        if (!replayPause.seekTo(targetFrames)) return false
        // Publish the requested position immediately so a seek while paused
        // (when the worker publishes no hops) moves the seek bar at once; the
        // worker overwrites it with the applied position at the hop boundary.
        replayProgressState = progress.copy(positionFrames = targetFrames)
        return true
    }

    /**
     * Pauses file-analysis replay at its next hop boundary; live capture and
     * recording are never affected. Returns false when no replay is active.
     */
    @Synchronized
    fun pauseReplay(): Boolean {
        if (state != State.REPLAYING) return false
        return replayPause.pause()
    }

    /** Resumes a paused file-analysis replay; returns false when not paused. */
    @Synchronized
    fun resumeReplay(): Boolean {
        if (state != State.REPLAYING) return false
        return replayPause.resume()
    }

    /**
     * Stops a paused replay worker, e.g. when the foreground service is torn
     * down. An unpaused replay and live capture/recording are left untouched.
     */
    @Synchronized
    fun stopPausedReplay(): Boolean {
        if (state != State.REPLAYING || !replayPause.isPaused) return false
        stopWorker()
        setState(State.IDLE, null)
        return true
    }

    @Synchronized
    fun stop() {
        stopWorker()
        if (state != State.IDLE || statusMessage != null) setState(State.IDLE, null)
    }

    private fun stopWorker() {
        cancelFlag?.set(true)
        cancelFlag = null
        replayPause.release()
        replayProgressState = ReplayProgress.NONE
        replaySpeedState = ReplaySpeeds.DEFAULT
        publishTriggerPhase(TriggerPhase.OFF)
        recording = false
        recordingStartedElapsedRealtime = 0L
        sessionGeneration.incrementAndGet()
        pending.set(null)
        pendingPerformance.set(null)
        pendingPitch.set(null)
        pendingLevel.set(null)
        val thread = worker
        worker = null
        if (thread == null) return
        retiring.add(thread)
        thread.interrupt()
        // Detach and wait on a coroutine; never join on the calling thread.
        // The logical state transitions to IDLE immediately; the waiter only
        // retires the worker so a later start waits before opening audio.
        stopWaiter.await(thread) { terminated ->
            synchronized(this@AnalysisSession) {
                if (terminated) {
                    retiring.remove(thread)
                } else {
                    // A timed-out worker may still hold the microphone. Keep it
                    // in the retirement list so later starts check it again;
                    // only prune workers that have since ended.
                    retiring.removeAll { !it.isAlive }
                }
            }
        }
    }

    /**
     * Runs on a freshly started worker thread, before it opens any audio or
     * file resources, so a quick stop→start / stop→play never lets the old
     * worker and the new worker hold the microphone at the same time. The wait
     * is bounded and happens off the caller's (main) thread.
     */
    private fun awaitRetiringWorkers(previous: List<Thread>, cancel: AtomicBoolean) {
        val deadlineNs = System.nanoTime() + WORKER_STOP_TIMEOUT_MS * 1_000_000L
        for (thread in previous) {
            if (thread === Thread.currentThread()) continue
            while (!cancel.get() && thread.isAlive) {
                val remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L
                if (remainingMs <= 0L) return
                try {
                    thread.join(remainingMs)
                } catch (_: InterruptedException) {
                    return
                }
            }
            if (cancel.get()) return
        }
    }

    private fun setState(newState: State, message: String?) {
        state = newState
        statusMessage = message
        main.post {
            listener?.onStatus(newState, message)
            val snapshot = synchronized(observers) { observers.toList() }
            snapshot.forEach { it(newState, message) }
        }
    }

    private fun publish(
        frame: SpectrumFrame,
        level: LevelSnapshot,
        waveform: FloatArray? = null,
        loudness: LoudnessSnapshot? = null,
        sequence: Long = 0L,
    ) {
        pending.set(PendingFrame(frame, level, waveform, loudness, sequence))
        scheduleDrain()
    }

    private fun publishPitch(generation: Long, pitch: PitchResult) {
        pendingPitch.set(PendingPitch(generation, pitch))
        scheduleDrain()
    }

    private fun publishLevel(generation: Long, level: LevelSnapshot) {
        pendingLevel.set(PendingLevel(generation, level))
        scheduleDrain()
    }

    private fun resetPerformance() {
        pendingPerformance.set(null)
        deliveredSincePerf = 0
        perfBaselineMs = 0L
        perfLastFrameNs = 0L
        perfLongestDeliveryGapNs = 0L
    }

    private fun scheduleDrain() {
        if (!drainScheduled.compareAndSet(false, true)) return
        main.post {
            drainScheduled.set(false)
            val p = pending.getAndSet(null)
            val perf = pendingPerformance.getAndSet(null)
            val pitch = pendingPitch.getAndSet(null)
            val level = pendingLevel.getAndSet(null)
            val l = listener
            if (p != null && l != null) {
                l.onFrame(p.frame, p.level, p.sequence)
                p.waveform?.let { l.onWaveform(it) }
                p.loudness?.let { l.onLoudness(it) }
                val frameNs = SystemClock.elapsedRealtimeNanos()
                if (perfBaselineMs != 0L) {
                    val gap = frameNs - perfLastFrameNs
                    if (gap > perfLongestDeliveryGapNs) perfLongestDeliveryGapNs = gap
                }
                perfLastFrameNs = frameNs
                deliveredSincePerf++
            }
            if (pitch != null && l != null && tunerEnabled && isActive() &&
                pitch.generation == sessionGeneration.get()
            ) {
                l.onPitch(pitch.pitch)
            }
            if (level != null && l != null && tunerEnabled && isActive() &&
                level.generation == sessionGeneration.get()
            ) {
                l.onLevel(level.level)
            }
            if (perf != null && l != null) {
                deliverPerformance(l, perf)
            }
        }
    }

    private fun deliverPerformance(l: Listener, perf: PendingPerformance) {
        val now = SystemClock.elapsedRealtime()
        val nowNs = SystemClock.elapsedRealtimeNanos()
        if (perfBaselineMs == 0L) {
            perfBaselineMs = now
            deliveredSincePerf = 0
            perfLastFrameNs = nowNs
            perfLongestDeliveryGapNs = 0L
            return
        }
        val elapsedMs = now - perfBaselineMs
        val windowNs = elapsedMs * 1_000_000L
        val frames = deliveredSincePerf
        perfBaselineMs = now
        deliveredSincePerf = 0
        if (elapsedMs <= 0) {
            perfLongestDeliveryGapNs = 0L
            return
        }
        val deliveryFps = frames * 1000f / elapsedMs
        val endGapNs = if (frames == 0) {
            windowNs
        } else {
            (nowNs - perfLastFrameNs).coerceAtLeast(0L)
        }
        val longestDeliveryGapNs = maxOf(perfLongestDeliveryGapNs, endGapNs)
        perfLongestDeliveryGapNs = 0L
        // Legacy flag: the same worker-pressure rule as the live-display
        // decision. Delivery and draw shortfalls are judged by MainActivity
        // through decidePerformanceAction, not here.
        val overloaded = isWorkerPressure(
            perf.overruns,
            perf.hops,
            perf.maxConsecutiveOverruns,
        )
        l.onPerformance(
            PerformanceSnapshot(
                analysisLoadPercent = perf.analysisLoadPercent,
                deliveryFps = deliveryFps,
                overloaded = overloaded,
                windowNs = windowNs,
                producerWindowNs = perf.producerWindowNs,
                hops = perf.hops,
                spectraProduced = perf.spectraProduced,
                deliveries = frames,
                overruns = perf.overruns,
                maxConsecutiveOverruns = perf.maxConsecutiveOverruns,
                longestDeliveryGapNs = longestDeliveryGapNs,
                effectiveIntervalNs = perf.effectiveIntervalNs,
                windowEndNs = nowNs,
            ),
        )
    }

    @SuppressLint("MissingPermission")
    private fun runCapture(
        app: Context,
        cfg: AnalysisConfig,
        cancel: AtomicBoolean,
        recording: Boolean,
        generation: Long,
    ) {
        val rate = cfg.sampleRate
        val fftSize = cfg.fftSize
        val hop = (rate.toLong() * cfg.intervalMs / 1000L).toInt().coerceIn(64, fftSize)
        // Derived once per worker run; only the live microphone correction can
        // change it after the session starts.
        var provenance: FrameProvenance = AnalysisContext.provenance(
            cfg = cfg,
            actualSampleRate = rate,
            sessionToken = generation,
            micCorrectionSha256 = micCorrection?.sha256,
        )
        val recordOnly = cfg.recordOnly && recording
        val plan = CaptureOutputPlan.of(cfg, recording)
        val saveCapture = plan.saveSplg
        val triggeredMode = plan.triggered
        val saveStats = plan.saveCsv
        val recordOnlyStats = plan.sparseFftSampling
        val ring = if (recordOnly) null else FloatArray(fftSize)
        val waveformRing = if (recordOnly) null else FloatArray(ScopeMath.WAVEFORM_SAMPLES)
        var ringSamples = 0L
        val shortBuf = ShortArray(hop)
        val floatBuf = FloatArray(hop)
        val level = if (recordOnly) null else LevelStats()
        // Record-only only applies while a recording is actually being saved;
        // the automatic live monitor keeps rendering the spectrum.
        val segmentLimits = if (
            saveCapture && !triggeredMode &&
            (cfg.segmentDurationSeconds > 0 || cfg.segmentMaxMegabytes > 0)
        ) {
            SegmentLimits(
                maxFrames = cfg.segmentDurationSeconds.toLong() * rate,
                maxBytes = cfg.segmentMaxMegabytes.toLong() * 1024L * 1024L,
                keepCount = cfg.segmentRetentionCount,
            )
        } else {
            null
        }
        val loudness = if (recordOnly) null else LoudnessMeter(rate)
        val spectrumAverager = if (recordOnly) {
            null
        } else {
            SpectrumAverager(
                mode = cfg.spectrumAveraging,
                frames = cfg.spectrumAverageFrames,
                timeConstantMs = cfg.spectrumAverageTauMs.toFloat(),
            )
        }
        var record: AudioRecord? = null
        var sampleSource: SampleSource? = null
        var writer: SplgWriter? = null
        var segments: SegmentWriter? = null
        var triggerGate: TriggeredCaptureGate? = null
        var tuner: TunerFeed? = null
        var weighting: WeightingMeter? = null
        var weightingKind: AcousticWeighting? = null
        var analyzer: SpectrumAnalyzer? = null
        var bandAnalyzer: BandSpectrumAnalyzer? = null
        var recordOnlyAnalysis: RecordOnlyAnalysis? = null
        val periodNs = hop.toLong() * 1_000_000_000L / rate
        var nextSignalNs = SystemClock.elapsedRealtimeNanos()
        // Session-local live sequence for frames published by this worker.
        var liveSequence = 0L
        var perfEwmaNs = 0.0
        var perfWindowStartNs = 0L
        var perfHops = 0
        var perfProduced = 0
        var perfOverruns = 0
        var perfMaxConsecutiveOverruns = 0
        var perfOverrunRun = 0
        val pcmReader = PcmHopReader(
            hop = hop,
            read = { buffer, offset, length ->
                checkNotNull(sampleSource) { "Audio source is not open" }
                    .read(buffer, offset, length)
            },
            isCancelled = { cancel.get() },
        )
        try {
            if (triggeredMode && !saveCapture) {
                throw IllegalStateException(app.getString(R.string.error_trigger_requires_capture))
            }
            if (recording && !saveCapture && !saveStats) {
                throw IllegalStateException(app.getString(R.string.recording_outputs_disabled))
            }
            // In record-only mode CSV statistics are the only analysis
            // consumer; SPLG-only (and triggered) recording keeps only the
            // capture hop and creates no filter, ring FFT or level state.
        val filter = if (recordOnly) null else cfg.createFilter(rate)
            val recordOnlyWork = if (recordOnly) {
                RecordOnlyAnalysis(
                    cfg = cfg,
                    rate = rate,
                    saveStats = recordOnlyStats,
                    createAnalyzer = { createAnalyzer(cfg) },
                    micCorrection = { micCorrection },
                ).also { recordOnlyAnalysis = it }
            } else {
                null
            }
            val spectrumAnalyzer = if (!recordOnly && cfg.analysisMode == AnalysisMode.FFT) {
                createAnalyzer(cfg)
            } else {
                null
            }
            val bandAnalyzerLocal = if (!recordOnly && cfg.analysisMode != AnalysisMode.FFT) {
                createBandAnalyzer(cfg)
            } else {
                null
            }
            analyzer = spectrumAnalyzer
            bandAnalyzer = bandAnalyzerLocal
            val generator = if (cfg.useTestSignal) TestSignalGenerator(rate) else null
            val sourceIdentity = if (generator == null) {
                val opened = openAudioRecord(app, cfg)
                record = opened.record
                sampleSource = opened.sampleSource
                opened.identity
            } else {
                CaptureSourceIdentity.TestSignal
            }
            val sourceStrings = captureSourceStrings(app)
            setState(State.CAPTURING, sourceIdentity.status(recording, sourceStrings))
            val sourceName = sourceIdentity.metadataSource(sourceStrings)
            val outputDir = if (saveCapture || saveStats) AppPrefs.capturesDir(app) else null
            fun uniqueStem(prefix: String, atMs: Long): String {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(atMs))
                var stem = "$prefix-$stamp"
                var suffix = 1
                while (File(outputDir!!, "$stem.splg").exists() ||
                    File(outputDir, "$stem.csv").exists()
                ) {
                    stem = "$prefix-$stamp-${suffix++}"
                }
                return stem
            }
            fun createWriter(stem: String, startMs: Long): SplgWriter {
                val metadata = SplgMetadata(
                    audioSource = sourceName,
                    sampleRate = rate,
                    channels = 1,
                    bitsPerSample = 16,
                    codec = cfg.codec,
                    blockFrames = 4096,
                    startTimeMs = startMs,
                    analysis = CaptureMetadata.analysis(
                        config = cfg,
                        recordOnly = recordOnly,
                        saveCsv = saveStats,
                    ),
                    calibrationOffsetDb = if (cfg.showSplOffset) {
                        cfg.splOffsetDb.toDouble()
                    } else {
                        null
                    },
                    appVersion = BuildConfig.VERSION_NAME,
                    micCorrectionSha256 = micCorrection?.sha256,
                )
                return SplgWriter(
                    file = File(outputDir!!, "$stem.splg"),
                    sampleRate = rate,
                    codec = cfg.codec,
                    blockFrames = 4096,
                    startTimeMillis = startMs,
                    metadata = metadata,
                )
            }
            val captureStartMs = System.currentTimeMillis()
            if (saveCapture && triggeredMode) {
                triggerGate = TriggeredCaptureGate(
                    sampleRate = rate,
                    thresholdDbfs = cfg.triggerThresholdDbfs,
                    preRollSeconds = cfg.triggerPreRollSeconds,
                    postRollSeconds = cfg.triggerPostRollSeconds,
                )
            } else if (!triggeredMode && (saveCapture || saveStats)) {
                val normalStem = uniqueStem("capture", captureStartMs)
                segments = SegmentWriter(
                    outputDir = outputDir!!,
                    rate = rate,
                    limits = segmentLimits,
                    saveCapture = saveCapture,
                    saveStats = saveStats,
                    captureStartMs = captureStartMs,
                    initialStem = normalStem,
                    uniqueStem = { prefix, atMs -> uniqueStem(prefix, atMs) },
                    createWriter = { stem, startMs -> createWriter(stem, startMs) },
                    onActiveOutputs = { files ->
                        publishActiveOutputs(Thread.currentThread(), files)
                    },
                )
            }
            while (!cancel.get() && !Thread.currentThread().isInterrupted) {
                val check = liveCheck
                val acquireStartNs = if (check != null) SystemClock.elapsedRealtimeNanos() else 0L
                var produced = false
                if (generator != null) {
                    // The test signal must be generated at the configured sample
                    // rate, otherwise capture files fill disks and timestamps lie.
                    val waitMs = (nextSignalNs - SystemClock.elapsedRealtimeNanos()) / 1_000_000L
                    if (waitMs > 0) {
                        try {
                            Thread.sleep(waitMs)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    generator.next(floatBuf)
                    nextSignalNs += periodNs
                    val nowNs = SystemClock.elapsedRealtimeNanos()
                    if (nowNs - nextSignalNs > 500_000_000L) nextSignalNs = nowNs + periodNs
                    for (i in 0 until hop) {
                        shortBuf[i] = (floatBuf[i] * 32767f).roundToInt()
                            .coerceIn(-32768, 32767).toShort()
                    }
                } else {
                    // A short read only fills part of the hop; keep reading at
                    // the next offset so no PCM sample is skipped. An incomplete
                    // tail on stop is dropped, never padded or submitted.
                    if (!pcmReader.readHop(shortBuf)) break
                    for (i in 0 until hop) floatBuf[i] = shortBuf[i] / 32768f
                }
                // Preview observes the same raw hop as the trigger gate and
                // only while live monitoring; it never changes capture state.
                if (!recording) triggerPreview?.onHop(shortBuf)
                val workStartNs = SystemClock.elapsedRealtimeNanos()
                var writeNs = 0L
                // Pitch sees the raw, unfiltered input before filter.process
                // overwrites floatBuf; the audio/capture path is unchanged.
                if (tunerEnabled) {
                    val feed = tuner ?: TunerFeed(rate).also { tuner = it }
                    feed.process(floatBuf, hop, tunerConfidence)?.let { publishPitch(generation, it) }
                } else if (tuner != null) {
                    tuner.close()
                    tuner = null
                }
                val desiredWeighting = if (loudness != null && weightingEnabled) weightingMode else null
                if (desiredWeighting != weightingKind) {
                    weighting = desiredWeighting?.let { WeightingMeter(rate, it) }
                    weightingKind = desiredWeighting
                }
                weighting?.add(floatBuf, hop)
                // The file keeps the unfiltered PCM. Filters shape only the
                // analysis path (spectrum, waterfall, levels and CSV stats);
                // loudness and true peak always see the unfiltered input.
                loudness?.add(floatBuf)
                if (recordOnlyWork != null) {
                    recordOnlyWork.processHop(floatBuf, hop)
                } else {
                    filter!!.process(floatBuf)
                }
                if (!recordOnly && waveformEnabled) appendWaveform(waveformRing!!, floatBuf, hop)
                val writeStartNs = if (check != null && recording) {
                    SystemClock.elapsedRealtimeNanos()
                } else {
                    0L
                }
                if (triggeredMode) {
                    when (val chunk = triggerGate!!.process(shortBuf)) {
                        is TriggeredChunk.Begin -> {
                            // In triggered mode the session is armed before any
                            // file is written; start the HUD timer with the first
                            // triggered event and keep it across later re-arms.
                            if (recordingStartedElapsedRealtime == 0L) {
                                recordingStartedElapsedRealtime = SystemClock.elapsedRealtime()
                            }
                            publishTriggerPhase(TriggerPhase.WRITING_EVENT)
                            val startMs =
                                System.currentTimeMillis() -
                                    (chunk.preRoll.size + chunk.current.size) * 1000L / rate
                            val w = createWriter(uniqueStem("trigger", startMs), startMs)
                            writer = w
                            publishActiveOutputs(Thread.currentThread(), setOf(w.file))
                            if (chunk.preRoll.isNotEmpty()) w.writePcm16(chunk.preRoll)
                            w.writePcm16(chunk.current)
                            if (chunk.closeAfterCurrent) {
                                w.close()
                                writer = null
                                publishActiveOutputs(Thread.currentThread(), emptySet())
                                publishTriggerPhase(TriggerPhase.ARMED)
                            }
                        }
                        is TriggeredChunk.Continue -> {
                            writer?.writePcm16(chunk.samples)
                            if (chunk.closesSegment) {
                                writer?.close()
                                writer = null
                                publishActiveOutputs(Thread.currentThread(), emptySet())
                                publishTriggerPhase(TriggerPhase.ARMED)
                            }
                        }
                        TriggeredChunk.Skip -> {}
                    }
                } else {
                    segments?.writePcm16(shortBuf)
                }
                if (check != null && recording) {
                    writeNs += SystemClock.elapsedRealtimeNanos() - writeStartNs
                }
                if (!recordOnly) {
                    level!!.addNormalized(floatBuf)
                    ringSamples += hop
                    ring!!.shiftAppend(floatBuf, hop)
                }
                if (recordOnly) {
                    // One spectrum per second keeps the CSV statistics honest while
                    // skipping the per-hop FFT, waterfall, scope and UI redraws.
                    val afterHopStartNs = if (check != null && recording) {
                        SystemClock.elapsedRealtimeNanos()
                    } else {
                        0L
                    }
                    segments?.let { segmentWriter ->
                        if (recordOnlyWork?.hasStatistics == true) {
                            val now = SystemClock.elapsedRealtime()
                            segmentWriter.afterHop(floatBuf, now) {
                                recordOnlyWork.analyze(now)
                            }
                        } else {
                            // SPLG-only record-only has no CSV row, but the
                            // segment writer still applies its rotation limit.
                            segmentWriter.afterHop(floatBuf, 0L) { null }
                        }
                    }
                    if (check != null && recording) {
                        writeNs += SystemClock.elapsedRealtimeNanos() - afterHopStartNs
                    }
                    val recordOnlyEndNs = SystemClock.elapsedRealtimeNanos()
                    check?.onWorkerHop(
                        nowNs = recordOnlyEndNs,
                        acquireNs = workStartNs - acquireStartNs,
                        processNs = recordOnlyEndNs - workStartNs,
                        writeNs = writeNs,
                        produced = false,
                    )
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                val computeWindow = liveComputeWindow(cfg, recording)
                val rawFrame: SpectrumFrame? = if (cfg.analysisMode == AnalysisMode.FFT) {
                    if (ringSamples >= fftSize) {
                        spectrumAnalyzer!!.analyze(ring!!, now, computeWindow)
                    } else {
                        null
                    }
                } else {
                    bandAnalyzerLocal!!.analyze(floatBuf, 0, hop, now, computeWindow)
                }
                val curve = micCorrection
                val frame = rawFrame?.let { raw ->
                    provenance = AnalysisContext.withMicCorrection(provenance, curve?.sha256)
                    raw.copy(provenance = provenance)
                }
                if (frame != null) {
                    val averaged = spectrumAverager!!.process(frame)
                        .let { curve?.apply(it) ?: it }
                    val levelSnap = level!!.takeSnapshot()
                    val waveform = if (waveformEnabled) waveformRing!!.copyOf() else null
                    val loudnessSnap = loudness?.snapshot()?.let { snap ->
                        snap.copy(weighting = weighting?.snapshot())
                    }
                    val sequence = ++liveSequence
                    publish(averaged, levelSnap, waveform, loudnessSnap, sequence)
                    produced = true
                    val afterHopStartNs = if (check != null && recording) {
                        SystemClock.elapsedRealtimeNanos()
                    } else {
                        0L
                    }
                    segments?.afterHop(floatBuf, now) { averaged }
                    if (check != null && recording) {
                        writeNs += SystemClock.elapsedRealtimeNanos() - afterHopStartNs
                    }
                } else {
                    val afterHopStartNs = if (check != null && recording) {
                        SystemClock.elapsedRealtimeNanos()
                    } else {
                        0L
                    }
                    segments?.afterHop(floatBuf, now) { null }
                    if (check != null && recording) {
                        writeNs += SystemClock.elapsedRealtimeNanos() - afterHopStartNs
                    }
                }
                val workEndNs = SystemClock.elapsedRealtimeNanos()
                check?.onWorkerHop(
                    nowNs = workEndNs,
                    acquireNs = workStartNs - acquireStartNs,
                    processNs = workEndNs - workStartNs,
                    writeNs = writeNs,
                    produced = produced,
                )
                val workDurationNs = workEndNs - workStartNs
                val workNs = workDurationNs.toDouble()
                perfEwmaNs = if (perfEwmaNs == 0.0) workNs else perfEwmaNs * 0.8 + workNs * 0.2
                perfHops++
                if (produced) perfProduced++
                if (workDurationNs > periodNs) {
                    perfOverruns++
                    perfOverrunRun++
                    if (perfOverrunRun > perfMaxConsecutiveOverruns) {
                        perfMaxConsecutiveOverruns = perfOverrunRun
                    }
                } else {
                    perfOverrunRun = 0
                }
                if (perfWindowStartNs == 0L) perfWindowStartNs = workEndNs
                if (workEndNs - perfWindowStartNs >= 1_000_000_000L) {
                    val producerWindowNs = workEndNs - perfWindowStartNs
                    perfWindowStartNs = workEndNs
                    val load = ((perfEwmaNs / periodNs) * 100.0)
                        .roundToInt()
                        .coerceIn(0, 999)
                    pendingPerformance.set(
                        PendingPerformance(
                            analysisLoadPercent = load,
                            effectiveIntervalNs = periodNs,
                            producerWindowNs = producerWindowNs,
                            hops = perfHops,
                            spectraProduced = perfProduced,
                            overruns = perfOverruns,
                            maxConsecutiveOverruns = perfMaxConsecutiveOverruns,
                        ),
                    )
                    perfHops = 0
                    perfProduced = 0
                    perfOverruns = 0
                    perfMaxConsecutiveOverruns = 0
                    scheduleDrain()
                }
            }
        } catch (t: Throwable) {
            if (!cancel.get()) {
                setState(State.ERROR, captureFailureMessage(app, cfg, t))
            }
        } finally {
            publishTriggerPhase(TriggerPhase.OFF)
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { analyzer?.close() }
            runCatching { bandAnalyzer?.close() }
            runCatching { recordOnlyAnalysis?.close() }
            runCatching { tuner?.close() }
            runCatching { writer?.close() }
            runCatching { segments?.close() }
            publishActiveOutputs(Thread.currentThread(), emptySet())
            if (!cancel.get() && state == State.CAPTURING) setState(State.IDLE, null)
            if (worker === Thread.currentThread()) this.recording = false
        }
    }

    /**
     * Dedicated tuner-only capture loop. It decimates the input to 8-16 kHz and
     * runs only pitch detection (see [TunerPitchAnalyzer]); it never builds
     * spectrum frames, waterfall rows, recordings or CSV statistics. Audio comes
     * from the built-in test signal or the device microphone, exactly like the
     * normal capture path.
     */
    @SuppressLint("MissingPermission")
    private fun runTunerCapture(
        app: Context,
        cfg: AnalysisConfig,
        cancel: AtomicBoolean,
        generation: Long,
    ) {
        val rate = cfg.sampleRate
        val hop = (rate.toLong() * TUNER_CAPTURE_HOP_MS / 1000L).toInt().coerceAtLeast(64)
        val shortBuf = ShortArray(hop)
        val floatBuf = FloatArray(hop)
        val level = LevelStats()
        var record: AudioRecord? = null
        var sampleSource: SampleSource? = null
        var analyzer: TunerPitchAnalyzer? = null
        val periodNs = hop.toLong() * 1_000_000_000L / rate
        var nextSignalNs = SystemClock.elapsedRealtimeNanos()
        var lastLevelMs = 0L
        val pcmReader = PcmHopReader(
            hop = hop,
            read = { buffer, offset, length ->
                checkNotNull(sampleSource) { "Audio source is not open" }
                    .read(buffer, offset, length)
            },
            isCancelled = { cancel.get() },
        )
        try {
            analyzer = TunerPitchAnalyzer(rate)
            val generator = if (cfg.useTestSignal) TestSignalGenerator(rate) else null
            val sourceIdentity = if (generator == null) {
                val opened = openAudioRecord(app, cfg)
                record = opened.record
                sampleSource = opened.sampleSource
                opened.identity
            } else {
                CaptureSourceIdentity.TestSignal
            }
            setState(
                State.CAPTURING,
                sourceIdentity.status(recording = false, captureSourceStrings(app)),
            )

            while (!cancel.get() && !Thread.currentThread().isInterrupted) {
                if (generator != null) {
                    val waitMs = (nextSignalNs - SystemClock.elapsedRealtimeNanos()) / 1_000_000L
                    if (waitMs > 0) {
                        try {
                            Thread.sleep(waitMs)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    generator.next(floatBuf)
                    nextSignalNs += periodNs
                    val nowNs = SystemClock.elapsedRealtimeNanos()
                    if (nowNs - nextSignalNs > 500_000_000L) nextSignalNs = nowNs + periodNs
                } else {
                    if (!pcmReader.readHop(shortBuf)) break
                    for (i in 0 until hop) floatBuf[i] = shortBuf[i] / 32768f
                }
                analyzer.process(floatBuf, hop)?.let { publishPitch(generation, it) }
                level.addNormalized(floatBuf, 0, hop)
                val now = SystemClock.elapsedRealtime()
                if (lastLevelMs == 0L) lastLevelMs = now
                if (now - lastLevelMs >= TUNER_LEVEL_INTERVAL_MS) {
                    lastLevelMs = now
                    publishLevel(generation, level.takeSnapshot())
                }
            }
        } catch (t: Throwable) {
            if (!cancel.get()) {
                setState(State.ERROR, captureFailureMessage(app, cfg, t))
            }
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { analyzer?.close() }
            if (!cancel.get() && state == State.CAPTURING) setState(State.IDLE, null)
            if (worker === Thread.currentThread()) this.recording = false
        }
    }

    private data class OpenedAudioRecord(
        val record: AudioRecord,
        val identity: CaptureSourceIdentity.Device,
        val sampleSource: SampleSource,
    )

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

    private fun openAudioRecord(app: Context, cfg: AnalysisConfig): OpenedAudioRecord {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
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
                val bufferBytes = max(minBuf.coerceAtLeast(0), cfg.fftSize * 4) * 2 * channels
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
                OpenedAudioRecord(rec, identity, source)
            }
            is AudioSourceResolution.Failure -> throw resolution.error
        }
    }

    private fun inputChannelCount(channel: InputChannel): Int =
        if (channel.isStereoSelection) 2 else 1

    /**
     * User-facing capture failure: explains the specific reason (permission,
     * unavailable input, unsupported format, start failure) and lists the
     * inputs that remain selectable after the device check, instead of the
     * generic "capture failed" text.
     */
    private fun captureFailureMessage(app: Context, cfg: AnalysisConfig, error: Throwable): String {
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

    private fun runReplay(
        app: Context,
        source: File,
        cfg: AnalysisConfig,
        cancel: AtomicBoolean,
        generation: Long,
        pauseControl: ReplayPauseControl,
    ) {
        var cached: File? = null
        var cursor: ReplayCursor? = null
        var analyzer: SpectrumAnalyzer? = null
        var bandAnalyzer: BandSpectrumAnalyzer? = null
        var tuner: TunerFeed? = null
        var weighting: WeightingMeter? = null
        var weightingKind: AcousticWeighting? = null
        try {
            var file = source
            val magic = ByteArray(4).also { m -> source.inputStream().use { it.read(m) } }
                .let { String(it, Charsets.US_ASCII) }
            // A live capture is still being appended to, so its missing
            // footer is expected; every other SPLG source must be complete
            // before its readable prefix is presented as a finished replay.
            val replayingActiveOutput =
                magic == "SPLG" && AnalysisSession.activeOutputs.contains(source)
            if (magic == "SPLG" && !replayingActiveOutput &&
                !SplgFiles.hasCompleteFooter(source)
            ) {
                throw FileOperationException(
                    FileFailureKind.DAMAGED_SOURCE,
                    "SPLG file is incomplete",
                )
            }
            if (magic != "SPLG") {
                // Decode WAV or compressed input into a bounded, reusable cache
                // entry. Replay never holds the whole source or decoded PCM.
                val key = ReplayCache.sourceForFile(source)
                val decoded = ReplayCache.obtain(app, key, cfg.cacheFileLimit) { tmp ->
                    if (magic == "RIFF" || magic == "RF64") {
                        // Do not turn a truncated WAV into a shorter cache
                        // entry that later looks like a complete recording.
                        val info = WavCodec.info(source, strict = true)
                        if (info.frames <= 0) {
                            throw FileOperationException(
                                FileFailureKind.DAMAGED_SOURCE,
                                "WAV file contains no audio",
                            )
                        }
                        WavCodec.import(source, tmp)
                    } else {
                        AudioDecode.decodeFileToSplg(source, tmp)
                    }
                }
                ReplayCache.markActive(decoded)
                cached = decoded
                file = decoded
            }
            val replayCursor = ReplayCursor(file)
            replayCursor.open()
            cursor = replayCursor
            val rate = replayCursor.rate
            val totalFrames = runCatching { SplgReader.countFrames(file) }.getOrDefault(0L)
            replayProgressState = ReplayProgress(
                positionFrames = 0L,
                totalFrames = totalFrames,
                sampleRate = rate,
            )
            val filter = cfg.createFilter(rate)
            val replayAnalyzer = if (cfg.analysisMode == AnalysisMode.FFT) {
                createAnalyzer(cfg.copy(sampleRate = rate))
            } else {
                null
            }
            analyzer = replayAnalyzer
            bandAnalyzer = if (cfg.analysisMode != AnalysisMode.FFT) {
                createBandAnalyzer(cfg.copy(sampleRate = rate))
            } else {
                null
            }
            val fftSize = cfg.fftSize
            val hop = (rate.toLong() * cfg.intervalMs / 1000L).toInt().coerceIn(64, fftSize)
            var provenance: FrameProvenance = AnalysisContext.provenance(
                cfg = cfg,
                actualSampleRate = rate,
                sessionToken = generation,
                micCorrectionSha256 = micCorrection?.sha256,
            )
            val ring = FloatArray(fftSize)
            val waveformRing = FloatArray(ScopeMath.WAVEFORM_SAMPLES)
            val shortBuf = ShortArray(hop)
            val floatBuf = FloatArray(hop)
            var ringSamples = 0L
            val level = LevelStats()
            val loudness = LoudnessMeter(rate)
            val spectrumAverager = SpectrumAverager(
                mode = cfg.spectrumAveraging,
                frames = cfg.spectrumAverageFrames,
                timeConstantMs = cfg.spectrumAverageTauMs.toFloat(),
            )
            var total = 0
            setState(State.REPLAYING, app.getString(R.string.status_replaying))
            // Absolute deadlines are measured from this monotonic origin in
            // cumulative samples, so replay advances audio at the file's
            // sample rate instead of sleeping the requested interval per hop.
            val pacer = ReplayPacer(rate)
            replay@ while (!cancel.get() && !Thread.currentThread().isInterrupted) {
                // Read one full hop through the frame cursor. A shorter read
                // means EOF (a partial tail hop is dropped, as before).
                if (replayCursor.readFrames(shortBuf, 0, hop) < hop) break
                var seekApplied = false
                hopBoundary@ while (true) {
                    // Pause, seek and speed changes are evaluated at the hop
                    // boundary before this hop is analyzed or published. While
                    // paused no sample time, spectrum, cursor or waterfall
                    // history advances.
                    val pause = pauseControl.awaitPauseBoundary {
                        cancel.get() || Thread.currentThread().isInterrupted
                    }
                    if (!pause.shouldContinue) break@replay
                    if (pause.pausedNanos > 0L) pacer.shiftOriginBy(pause.pausedNanos)
                    val seekTarget = pause.seekTargetFrames
                    if (seekTarget != null) {
                        if (!replayCursor.seekTo(seekTarget) {
                                cancel.get() || Thread.currentThread().isInterrupted
                            }
                        ) {
                            break@replay
                        }
                        // A seek invalidates every window that would mix
                        // pre-seek audio: clear rings, filters and accumulators
                        // so analysis at the new position starts clean.
                        ring.fill(0f)
                        waveformRing.fill(0f)
                        ringSamples = replayCursor.positionFrames
                        filter.reset()
                        bandAnalyzer?.reset()
                        spectrumAverager.reset()
                        loudness.reset()
                        level.takeSnapshot()
                        tuner?.close()
                        tuner = null
                        weighting = null
                        weightingKind = null
                        pacer.rebaseAfterSeek()
                        replayProgressState = ReplayProgress(
                            positionFrames = ringSamples,
                            totalFrames = totalFrames,
                            sampleRate = rate,
                        )
                        seekApplied = true
                        continue@hopBoundary
                    }
                    val requestedSpeed = pauseControl.currentSpeed
                    if (requestedSpeed != pacer.currentSpeed) pacer.setSpeed(requestedSpeed)
                    break@hopBoundary
                }
                if (seekApplied) continue@replay
                for (i in 0 until hop) floatBuf[i] = shortBuf[i] / 32768f
                // Feed the tuner from the raw block before the filter
                // changes floatBuf in place.
                if (tunerEnabled) {
                    val feed = tuner ?: TunerFeed(rate).also { tuner = it }
                    feed.process(floatBuf, hop, tunerConfidence)?.let { publishPitch(generation, it) }
                } else if (tuner != null) {
                    tuner.close()
                    tuner = null
                }
                val desiredWeighting = if (weightingEnabled) weightingMode else null
                if (desiredWeighting != weightingKind) {
                    weighting = desiredWeighting?.let { WeightingMeter(rate, it) }
                    weightingKind = desiredWeighting
                }
                weighting?.add(floatBuf, hop)
                loudness.add(floatBuf)
                filter.process(floatBuf)
                if (waveformEnabled) appendWaveform(waveformRing, floatBuf, hop)
                ring.shiftAppend(floatBuf, hop)
                ringSamples += hop
                level.addNormalized(floatBuf)
                val rawFrame: SpectrumFrame? = if (cfg.analysisMode == AnalysisMode.FFT) {
                    if (ringSamples >= fftSize) {
                        replayAnalyzer!!.analyze(ring, ringSamples * 1000L / rate)
                    } else {
                        null
                    }
                } else {
                    bandAnalyzer!!.analyze(floatBuf, 0, hop, ringSamples * 1000L / rate)
                }
                val curve = micCorrection
                val frame = rawFrame?.let { raw ->
                    provenance = AnalysisContext.withMicCorrection(provenance, curve?.sha256)
                    raw.copy(provenance = provenance)
                }?.let {
                    spectrumAverager.process(it).let { averaged ->
                        curve?.apply(averaged) ?: averaged
                    }
                }
                // Wait only for positive slack against the absolute
                // sample-clock deadline. If analysis is already late,
                // the hop is still published: no input is skipped to
                // catch up. A stop during this wait abandons the
                // unpublished hop and ends replay.
                if (!pacer.awaitSlot(hop) { cancel.get() }) break@replay
                if (frame != null) {
                    val loudnessSnap = loudness.snapshot().copy(
                        weighting = weighting?.snapshot(),
                    )
                    publish(
                        frame,
                        level.takeSnapshot(),
                        if (waveformEnabled) waveformRing.copyOf() else null,
                        loudnessSnap,
                    )
                }
                total++
                replayProgressState = ReplayProgress(
                    positionFrames = ringSamples,
                    totalFrames = totalFrames,
                    sampleRate = rate,
                )
            }
            if (!cancel.get()) {
                val truncated = if (replayingActiveOutput) null else replayCursor.error
                if (truncated != null) {
                    throw FileOperationException(FileFailureKind.DAMAGED_SOURCE, truncated)
                }
                setState(State.IDLE, app.getString(R.string.status_replay_done))
            }
        } catch (t: Throwable) {
            if (!cancel.get()) {
                val message = if (FileFailures.isStorageFull(t)) {
                    app.getString(R.string.error_replay_storage)
                } else {
                    app.getString(R.string.error_replay, t.message ?: t.javaClass.simpleName)
                }
                setState(State.ERROR, message)
            }
        } finally {
            runCatching { cursor?.close() }
            cached?.let { ReplayCache.clearActive(it) }
            runCatching { analyzer?.close() }
            runCatching { bandAnalyzer?.close() }
            runCatching { tuner?.close() }
            val wasCurrentReplay = replayPause.finish(pauseControl)
            if (wasCurrentReplay) {
                replayProgressState = ReplayProgress.NONE
                replaySpeedState = ReplaySpeeds.DEFAULT
            }
            if (!cancel.get() && state == State.REPLAYING) setState(State.IDLE, null)
        }
    }

    /**
     * Accumulates raw (unfiltered) mono samples into a sliding window and runs
     * a [PitchDetector] on it at most about ten times per second. Owned by a
     * single worker thread; the detector is created lazily only while enabled
     * and released by [close] when the worker exits or the tuner is turned off.
     */
    private class TunerFeed(private val sampleRate: Int) : AutoCloseable {
        private val windowSize = maxOf(
            TUNER_WINDOW_SAMPLES,
            PitchDetector.minimumFrameSize(sampleRate),
        )
        private val stride = maxOf(windowSize, sampleRate / TUNER_MAX_ANALYSES_PER_SECOND)
        private val ring = FloatArray(windowSize)
        private var filled = 0
        private var sinceAnalysis = 0
        private var detector: PitchDetector? = null

        /** Returns a result once a full window and a stride are available, else null. */
        fun process(samples: FloatArray, count: Int, computeConfidence: Boolean): PitchResult? {
            if (count <= 0) return null
            if (count >= ring.size) {
                System.arraycopy(samples, count - ring.size, ring, 0, ring.size)
                filled = ring.size
            } else {
                ring.shiftAppend(samples, count)
                filled = minOf(ring.size, filled + count)
            }
            sinceAnalysis += count
            if (filled < ring.size || sinceAnalysis < stride) return null
            sinceAnalysis = 0
            val active = detector ?: PitchDetector(sampleRate).also { detector = it }
            return try {
                // Non-finite input, silence, short frames and out-of-range
                // pitches are reported by the detector as NOT_APPLICABLE.
                active.detect(ring, computeConfidence)
            } catch (_: Exception) {
                // Pitch analysis must never take down the capture/replay worker.
                PitchResult.NOT_APPLICABLE
            }
        }

        override fun close() {
            val d = detector
            detector = null
            if (d != null) runCatching { d.close() }
        }
    }

    private fun createAnalyzer(cfg: AnalysisConfig): SpectrumAnalyzer {
        val engine = runCatching { NativeFft.create(cfg.fftSize) }.getOrNull()
        return SpectrumAnalyzer(
            sampleRate = cfg.sampleRate,
            fftSize = cfg.fftSize,
            window = cfg.window,
            subtractDc = cfg.subtractDc,
            fftEngine = engine,
        )
    }

    private fun createBandAnalyzer(cfg: AnalysisConfig): BandSpectrumAnalyzer = when (cfg.analysisMode) {
        AnalysisMode.THIRD_OCTAVE -> ThirdOctave.create(cfg.sampleRate)
        AnalysisMode.CQT -> ConstantQ.create(
            cfg.sampleRate,
            binsPerOctave = cfg.cqtBinsPerOctave,
        )
        AnalysisMode.FFT -> error("FFT mode does not use a band analyzer")
    }

    private fun appendWaveform(ring: FloatArray, samples: FloatArray, count: Int) {
        if (count >= ring.size) {
            System.arraycopy(samples, count - ring.size, ring, 0, ring.size)
        } else {
            ring.shiftAppend(samples, count)
        }
    }
}

/** Shifts [ring] left by [count] and appends the new samples. */
internal fun FloatArray.shiftAppend(newSamples: FloatArray, count: Int) {
    System.arraycopy(this, count, this, 0, size - count)
    System.arraycopy(newSamples, 0, this, size - count, count)
}
