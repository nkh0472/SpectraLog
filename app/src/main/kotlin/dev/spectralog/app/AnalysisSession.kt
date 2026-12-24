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
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.LevelStats
import dev.spectralog.core.dsp.LoudnessMeter
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.ScopeMath
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumAverager
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.SpectrumStatistics
import dev.spectralog.core.dsp.ThirdOctave
import dev.spectralog.core.format.SplgReader
import dev.spectralog.core.format.SplgWriter
import dev.spectralog.core.format.StatsCsvWriter
import dev.spectralog.core.format.WavCodec
import dev.spectralog.core.signal.TestSignalGenerator
import dev.spectralog.fft.NativeFft
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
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
        fun onFrame(frame: SpectrumFrame, level: LevelSnapshot)
        /** Latest time-domain samples (only sent while a scope wants them). */
        fun onWaveform(samples: FloatArray) {}
        /** Latest loudness, RMS and true-peak readings (unfiltered input). */
        fun onLoudness(loudness: LoudnessSnapshot) {}
        /** Smoothed analysis load and delivered display rate. */
        fun onPerformance(performance: PerformanceSnapshot) {}
        fun onStatus(state: State, message: String?)
    }

    data class PerformanceSnapshot(
        val analysisLoadPercent: Int,
        val fps: Float,
        val overloaded: Boolean,
    )

    private val main = Handler(Looper.getMainLooper())
    private val observers = ArrayList<(State, String?) -> Unit>()

    @Volatile
    var state: State = State.IDLE
        private set

    /** True while the current microphone worker is writing a recording. */
    @Volatile
    var recording: Boolean = false
        private set

    @Volatile
    var statusMessage: String? = null
        private set

    @Volatile
    private var listener: Listener? = null

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var cancelFlag: AtomicBoolean? = null

    private data class PendingFrame(
        val frame: SpectrumFrame,
        val level: LevelSnapshot,
        val waveform: FloatArray?,
        val loudness: LoudnessSnapshot?,
    )

    private data class PendingPerformance(
        val analysisLoadPercent: Int,
        val budgetMs: Float,
    )

    private val pending = AtomicReference<PendingFrame?>(null)
    private val pendingPerformance = AtomicReference<PendingPerformance?>(null)
    private val drainScheduled = AtomicBoolean(false)
    private var deliveredSincePerf = 0
    private var perfBaselineMs = 0L

    @Volatile
    private var waveformEnabled = false

    fun setWaveformEnabled(enabled: Boolean) {
        waveformEnabled = enabled
    }

    fun setListener(l: Listener?) {
        listener = l
        if (l != null) {
            deliveredSincePerf = 0
            perfBaselineMs = 0L
        }
    }

    fun addObserver(o: (State, String?) -> Unit) {
        synchronized(observers) { observers.add(o) }
    }

    fun removeObserver(o: (State, String?) -> Unit) {
        synchronized(observers) { observers.remove(o) }
    }

    fun isActive(): Boolean = state == State.CAPTURING || state == State.REPLAYING

    /** Starts microphone (or test signal) capture on a worker thread. */
    @Synchronized
    fun startCapture(context: Context, cfg: AnalysisConfig, recording: Boolean = false) {
        stopWorker()
        resetPerformance()
        val cancel = AtomicBoolean(false)
        cancelFlag = cancel
        val app = context.applicationContext
        this.recording = recording
        setState(State.CAPTURING, null)
        val thread = Thread({ runCapture(app, cfg, cancel, recording) }, "spectralog-capture")
        worker = thread
        thread.start()
    }

    /** Starts replayed analysis of SPLG, WAV or platform-decodable audio. */
    @Synchronized
    fun playFile(context: Context, file: File, cfg: AnalysisConfig) {
        stopWorker()
        resetPerformance()
        val cancel = AtomicBoolean(false)
        cancelFlag = cancel
        val app = context.applicationContext
        setState(State.REPLAYING, app.getString(R.string.status_replaying))
        val thread = Thread({ runReplay(app, file, cfg, cancel) }, "spectralog-replay")
        worker = thread
        thread.start()
    }

    /** Stops only microphone capture; a replay is left untouched. */
    @Synchronized
    fun stopCapture() {
        if (state == State.CAPTURING) stopWorker()
    }

    @Synchronized
    fun stop() {
        stopWorker()
    }

    private fun stopWorker() {
        cancelFlag?.set(true)
        cancelFlag = null
        recording = false
        pendingPerformance.set(null)
        val thread = worker
        worker = null
        thread?.interrupt()
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(2500)
            } catch (_: InterruptedException) {
            }
        }
        if (state != State.IDLE) setState(State.IDLE, null)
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
    ) {
        pending.set(PendingFrame(frame, level, waveform, loudness))
        scheduleDrain()
    }

    private fun resetPerformance() {
        pendingPerformance.set(null)
        deliveredSincePerf = 0
        perfBaselineMs = 0L
    }

    private fun scheduleDrain() {
        if (!drainScheduled.compareAndSet(false, true)) return
        main.post {
            drainScheduled.set(false)
            val p = pending.getAndSet(null)
            val perf = pendingPerformance.getAndSet(null)
            val l = listener
            if (p != null && l != null) {
                l.onFrame(p.frame, p.level)
                p.waveform?.let { l.onWaveform(it) }
                p.loudness?.let { l.onLoudness(it) }
                deliveredSincePerf++
            }
            if (perf != null && l != null) {
                deliverPerformance(l, perf)
            }
        }
    }

    private fun deliverPerformance(l: Listener, perf: PendingPerformance) {
        val now = SystemClock.elapsedRealtime()
        if (perfBaselineMs == 0L) {
            perfBaselineMs = now
            deliveredSincePerf = 0
            return
        }
        val elapsedMs = now - perfBaselineMs
        val frames = deliveredSincePerf
        perfBaselineMs = now
        deliveredSincePerf = 0
        if (elapsedMs <= 0) return
        val fps = frames * 1000f / elapsedMs
        // A 10 ms analysis interval asks for 100 rows/s, but a 60 Hz display
        // coalesces them. Do not warn merely because the panel caps the rate;
        // only treat missing display updates below 60 fps as a lag signal.
        val expectedFps = (1000f / perf.budgetMs.coerceAtLeast(1f)).coerceAtMost(60f)
        val overloaded = perf.analysisLoadPercent >= 85 ||
            (frames > 0 && fps < expectedFps * 0.7f)
        l.onPerformance(
            PerformanceSnapshot(
                analysisLoadPercent = perf.analysisLoadPercent,
                fps = fps,
                overloaded = overloaded,
            ),
        )
    }

    @SuppressLint("MissingPermission")
    private fun runCapture(
        app: Context,
        cfg: AnalysisConfig,
        cancel: AtomicBoolean,
        recording: Boolean,
    ) {
        val rate = cfg.sampleRate
        val fftSize = cfg.fftSize
        val hop = (rate.toLong() * cfg.intervalMs / 1000L).toInt().coerceIn(64, fftSize)
        val ring = FloatArray(fftSize)
        val waveformRing = FloatArray(ScopeMath.WAVEFORM_SAMPLES)
        var ringSamples = 0L
        val shortBuf = ShortArray(hop)
        val floatBuf = FloatArray(hop)
        val level = LevelStats()
        val secondStats = LevelStats()
        // Record-only only applies while a recording is actually being saved;
        // the automatic live monitor keeps rendering the spectrum.
        val recordOnly = cfg.recordOnly && recording
        val saveCapture = recording && cfg.saveCapture
        val saveStats = recording && cfg.saveStats
        val loudness = if (recordOnly) null else LoudnessMeter(rate)
        val spectrumAverager = SpectrumAverager(
            mode = cfg.spectrumAveraging,
            frames = cfg.spectrumAverageFrames,
            timeConstantMs = cfg.spectrumAverageTauMs.toFloat(),
        )
        var record: AudioRecord? = null
        var writer: SplgWriter? = null
        var csv: StatsCsvWriter? = null
        var lastCsvMs = 0L
        var startWallMs = 0L
        var analyzer: SpectrumAnalyzer? = null
        var bandAnalyzer: BandSpectrumAnalyzer? = null
        val periodNs = hop.toLong() * 1_000_000_000L / rate
        var nextSignalNs = SystemClock.elapsedRealtimeNanos()
        var perfEwmaNs = 0.0
        var perfWindowStartNs = 0L
        try {
            if (recording && !saveCapture && !saveStats) {
                throw IllegalStateException(app.getString(R.string.recording_outputs_disabled))
            }
            val filter = cfg.filter.create(rate)
            val spectrumAnalyzer = if (cfg.analysisMode == AnalysisMode.FFT || recordOnly) {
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
            val sourceName = if (cfg.useTestSignal) {
                app.getString(R.string.source_test_signal)
            } else {
                AppPrefs.sourceLabel(app, cfg.source)
            }
            val statusRes = if (recording) R.string.status_capturing else R.string.status_listening
            setState(State.CAPTURING, app.getString(statusRes, sourceName))
            if (saveCapture || saveStats) {
                val dir = AppPrefs.capturesDir(app)
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                var stem = "capture-$stamp"
                var suffix = 1
                while (File(dir, "$stem.splg").exists() || File(dir, "$stem.csv").exists()) {
                    stem = "capture-$stamp-${suffix++}"
                }
                if (saveCapture) {
                    writer = SplgWriter(
                        file = File(dir, "$stem.splg"),
                        sampleRate = rate,
                        codec = cfg.codec,
                        blockFrames = 4096,
                    )
                }
                if (saveStats) {
                    csv = StatsCsvWriter(File(dir, "$stem.csv"))
                    startWallMs = System.currentTimeMillis()
                }
            }
            val generator = if (cfg.useTestSignal) TestSignalGenerator(rate) else null
            if (generator == null) {
                val array = openAudioRecord(app, cfg)
                record = array.first
                if (array.second != null) {
                    setState(State.CAPTURING, array.second)
                }
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException(app.getString(R.string.error_audio_start))
                }
            }

            while (!cancel.get() && !Thread.currentThread().isInterrupted) {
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
                    val read = record!!.read(shortBuf, 0, hop, AudioRecord.READ_BLOCKING)
                    if (read < 0) throw IllegalStateException("AudioRecord read error $read")
                    if (read < hop) continue
                    for (i in 0 until hop) floatBuf[i] = shortBuf[i] / 32768f
                }
                val workStartNs = SystemClock.elapsedRealtimeNanos()
                // The file keeps the unfiltered PCM. Filters shape only the
                // analysis path (spectrum, waterfall, levels and CSV stats);
                // loudness and true peak always see the unfiltered input.
                loudness?.add(floatBuf)
                filter.process(floatBuf)
                if (waveformEnabled) appendWaveform(waveformRing, floatBuf, hop)
                writer?.writePcm16(shortBuf)
                secondStats.addNormalized(floatBuf)
                level.addNormalized(floatBuf)
                ringSamples += hop
                ring.shiftAppend(floatBuf, hop)
                if (recordOnly) {
                    // One spectrum per second keeps the CSV statistics honest while
                    // skipping the per-hop FFT, waterfall, scope and UI redraws.
                    if (saveStats) {
                        val now = SystemClock.elapsedRealtime()
                        if (ringSamples >= fftSize && now - lastCsvMs >= 1000L) {
                            lastCsvMs = now
                            val frame = spectrumAverager.process(
                                spectrumAnalyzer!!.analyze(ring, now),
                            )
                            val sec = secondStats.takeSnapshot()
                            writeCsvRow(csv!!, frame, sec, rate, startWallMs)
                        }
                    }
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                val frame: SpectrumFrame? = if (cfg.analysisMode == AnalysisMode.FFT) {
                    if (ringSamples >= fftSize) spectrumAnalyzer!!.analyze(ring, now) else null
                } else {
                    bandAnalyzerLocal!!.analyze(floatBuf, 0, hop, now)
                }
                if (frame != null) {
                    val averaged = spectrumAverager.process(frame)
                    val levelSnap = level.takeSnapshot()
                    val waveform = if (waveformEnabled) waveformRing.copyOf() else null
                    publish(averaged, levelSnap, waveform, loudness?.snapshot())
                    if (saveStats && now - lastCsvMs >= 1000L) {
                        lastCsvMs = now
                        val sec = secondStats.takeSnapshot()
                        writeCsvRow(csv!!, averaged, sec, rate, startWallMs)
                    }
                }
                val workEndNs = SystemClock.elapsedRealtimeNanos()
                val workNs = (workEndNs - workStartNs).toDouble()
                perfEwmaNs = if (perfEwmaNs == 0.0) workNs else perfEwmaNs * 0.8 + workNs * 0.2
                if (perfWindowStartNs == 0L) perfWindowStartNs = workEndNs
                if (workEndNs - perfWindowStartNs >= 1_000_000_000L) {
                    perfWindowStartNs = workEndNs
                    val load = ((perfEwmaNs / periodNs) * 100.0)
                        .roundToInt()
                        .coerceIn(0, 999)
                    pendingPerformance.set(
                        PendingPerformance(load, periodNs / 1_000_000f),
                    )
                    scheduleDrain()
                }
            }
        } catch (t: Throwable) {
            if (!cancel.get()) {
                setState(State.ERROR, app.getString(R.string.error_capture, t.message ?: t.javaClass.simpleName))
            }
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { analyzer?.close() }
            runCatching { bandAnalyzer?.close() }
            runCatching { writer?.close() }
            runCatching { csv?.close() }
            if (!cancel.get() && state == State.CAPTURING) setState(State.IDLE, null)
            if (worker === Thread.currentThread()) this.recording = false
        }
    }

    private fun openAudioRecord(
        app: Context,
        cfg: AnalysisConfig,
    ): Pair<AudioRecord, String?> {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("RECORD_AUDIO permission is not granted")
        }
        val minBuf = AudioRecord.getMinBufferSize(
            cfg.sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferBytes = max(minBuf.coerceAtLeast(0), cfg.fftSize * 4) * 2
        fun attempt(source: Int): AudioRecord {
            val rec = AudioRecord(
                source,
                cfg.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                throw IllegalStateException("AudioRecord init failed for source $source")
            }
            return rec
        }
        return try {
            attempt(cfg.source) to null
        } catch (e: Throwable) {
            if (cfg.source == MediaRecorder.AudioSource.DEFAULT) throw e
            val name = AppPrefs.sourceLabel(app, cfg.source)
            attempt(MediaRecorder.AudioSource.DEFAULT) to
                app.getString(R.string.status_source_fallback, name)
        }
    }

    private fun runReplay(app: Context, source: File, cfg: AnalysisConfig, cancel: AtomicBoolean) {
        var cached: File? = null
        var reader: SplgReader? = null
        var analyzer: SpectrumAnalyzer? = null
        var bandAnalyzer: BandSpectrumAnalyzer? = null
        try {
            var file = source
            val magic = ByteArray(4).also { m -> source.inputStream().use { it.read(m) } }
                .let { String(it, Charsets.US_ASCII) }
            if (magic != "SPLG") {
                // Decode WAV or compressed input into a bounded, reusable cache
                // entry. Replay never holds the whole source or decoded PCM.
                val key = ReplayCache.sourceForFile(source)
                val decoded = ReplayCache.obtain(app, key, cfg.cacheFileLimit) { tmp ->
                    if (magic == "RIFF" || magic == "RF64") {
                        WavCodec.import(source, tmp)
                    } else {
                        AudioDecode.decodeFileToSplg(source, tmp)
                    }
                }
                ReplayCache.markActive(decoded)
                cached = decoded
                file = decoded
            }
            reader = SplgReader(file)
            val rate = reader.header.sampleRate
            val filter = cfg.filter.create(rate)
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
            val ring = FloatArray(fftSize)
            val waveformRing = FloatArray(ScopeMath.WAVEFORM_SAMPLES)
            val floatBuf = FloatArray(hop)
            var ringSamples = 0L
            val level = LevelStats()
            val loudness = LoudnessMeter(rate)
            val spectrumAverager = SpectrumAverager(
                mode = cfg.spectrumAveraging,
                frames = cfg.spectrumAverageFrames,
                timeConstantMs = cfg.spectrumAverageTauMs.toFloat(),
            )
            var pendingIndex = 0
            var total = 0
            setState(State.REPLAYING, app.getString(R.string.status_replaying))
            while (!cancel.get() && !Thread.currentThread().isInterrupted) {
                val block = reader.readNext() ?: break
                var off = 0
                val samples = block.pcm16
                while (off < samples.size && !cancel.get()) {
                    val n = minOf(hop - pendingIndex, samples.size - off)
                    for (i in 0 until n) {
                        floatBuf[pendingIndex + i] = samples[off + i] / 32768f
                    }
                    pendingIndex += n
                    off += n
                    if (pendingIndex == hop) {
                        pendingIndex = 0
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
                        val frame = rawFrame?.let { spectrumAverager.process(it) }
                        if (frame != null) {
                            publish(
                                frame,
                                level.takeSnapshot(),
                                if (waveformEnabled) waveformRing.copyOf() else null,
                                loudness.snapshot(),
                            )
                        }
                        total++
                        try {
                            Thread.sleep(cfg.intervalMs.toLong())
                        } catch (_: InterruptedException) {
                            // stopRequested was set by stop()
                        }
                    }
                }
            }
            if (!cancel.get()) {
                setState(State.IDLE, app.getString(R.string.status_replay_done))
            }
        } catch (t: Throwable) {
            if (!cancel.get()) {
                setState(State.ERROR, app.getString(R.string.error_replay, t.message ?: t.javaClass.simpleName))
            }
        } finally {
            runCatching { reader?.close() }
            cached?.let { ReplayCache.clearActive(it) }
            runCatching { analyzer?.close() }
            runCatching { bandAnalyzer?.close() }
            if (!cancel.get() && state == State.REPLAYING) setState(State.IDLE, null)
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
        AnalysisMode.CQT -> ConstantQ.create(cfg.sampleRate)
        AnalysisMode.FFT -> error("FFT mode does not use a band analyzer")
    }

    private fun writeCsvRow(
        csv: StatsCsvWriter,
        frame: SpectrumFrame,
        second: LevelSnapshot,
        rate: Int,
        startWallMs: Long,
    ) {
        val peaks = PeakDetector.findPeaks(
            frame,
            minHz = 40f,
            maxHz = rate / 2f,
            maxPeaks = 1,
        )
        csv.write(
            timestampMs = System.currentTimeMillis() - startWallMs,
            rmsDb = second.rmsDb,
            peakDb = second.peakDb,
            noiseFloorDb = SpectrumStatistics.noiseFloorDb(frame, 40f, rate / 2f),
            peakFrequencyHz = peaks.firstOrNull()?.frequencyHz ?: 0f,
            peakDbAtFrequency = peaks.firstOrNull()?.db ?: -160f,
        )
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
private fun FloatArray.shiftAppend(newSamples: FloatArray, count: Int) {
    System.arraycopy(this, count, this, 0, size - count)
    System.arraycopy(newSamples, 0, this, size - count, count)
}
