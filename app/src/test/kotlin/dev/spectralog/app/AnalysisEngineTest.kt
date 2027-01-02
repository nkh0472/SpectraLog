package dev.spectralog.app

import dev.spectralog.core.dsp.BandBackend
import dev.spectralog.core.dsp.FftEngine
import dev.spectralog.core.dsp.LevelSnapshot
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.SpectrumFrame
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Engine-level tests that drive the real hop pipeline (capture, recording,
 * replay, pause/resume) through injected audio/replay sources, clock and main
 * dispatcher. No Android runtime, AudioRecord or main looper is involved.
 */
class AnalysisEngineTest {

    // --- capture -------------------------------------------------------------

    @Test
    fun captureDeliversOrderedFramesAndClosesTheInjectedSource() {
        val clock = FakeClock()
        val hop = 64
        val sources = FakeAudioSourceFactory(sine(8000, 1000.0, hop * 10, 0.5))
        val engine = engine(clock, audioSources = sources)
        val listener = RecordingListener()
        listener.onFrameHook = { count -> if (count == 3) engine.stop() }
        engine.setListener(listener)

        engine.startCapture(
            AnalysisConfig(
                sampleRate = 8000,
                fftSize = 256,
                intervalMs = 8,
                saveCapture = false,
                saveStats = false,
            ),
        )

        assertTrue("capture input must be closed", sources.closed.await(5, TimeUnit.SECONDS))
        assertEquals(3, listener.frames.size)
        assertEquals(listOf(1L, 2L, 3L), listener.sequences.toList())
        assertEquals(AnalysisSession.State.CAPTURING, listener.states.first())
        assertEquals(AnalysisSession.State.IDLE, engine.state)
        assertEquals(1, sources.openCalls)
    }

    @Test
    fun captureReportsProductionFailureThroughInjectedTexts() {
        val clock = FakeClock()
        val sources = FakeAudioSourceFactory(ShortArray(0), openFailure = IllegalStateException("mic busy"))
        val engine = engine(clock, audioSources = sources)
        val listener = RecordingListener()
        engine.setListener(listener)

        engine.startCapture(
            AnalysisConfig(
                sampleRate = 8000,
                fftSize = 256,
                intervalMs = 8,
                saveCapture = false,
                saveStats = false,
            ),
        )

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (engine.state != AnalysisSession.State.ERROR && System.nanoTime() < deadline) {
            Thread.sleep(2)
        }
        assertEquals(AnalysisSession.State.ERROR, engine.state)
        assertEquals("capture-failed:mic busy", engine.statusMessage)
    }

    // --- recording -----------------------------------------------------------

    @Test
    fun recordingWritesSplgAndStatsCsvWithTheInjectedClock() {
        val clock = FakeClock(startMs = 1_000_000L)
        val hop = 64
        val pcm = sine(8000, 1000.0, hop * 10, 0.5)
        val sources = FakeAudioSourceFactory(pcm, clock = clock, advanceMsPerHop = 1000L, hop = hop)
        val outputDir = tempDir()
        val engine = engine(clock, audioSources = sources, outputDir = outputDir)
        val listener = RecordingListener()
        listener.onFrameHook = { count -> if (count == 3) engine.stop() }
        engine.setListener(listener)

        engine.startCapture(
            AnalysisConfig(
                sampleRate = 8000,
                fftSize = 256,
                intervalMs = 8,
                saveCapture = true,
                saveStats = true,
            ),
            recording = true,
        )

        assertTrue(sources.closed.await(5, TimeUnit.SECONDS))
        val splg = File(outputDir, "capture-" + formatStamp(1_000_000L) + ".splg")
        val csv = File(outputDir, "capture-" + formatStamp(1_000_000L) + ".csv")
        assertTrue("SPLG capture must exist: ${splg.name}", splg.isFile)
        assertTrue("CSV sidecar must exist: ${csv.name}", csv.isFile)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (csv.readLines().size < 4 && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue("SPLG capture must contain audio", splg.length() > 0L)
        val rows = csv.readLines()
        assertEquals(
            "timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db",
            rows.first(),
        )
        assertEquals(4, rows.size)
        // Row timestamps are wallClockMs()-startWallMs; the fake clock advanced
        // one second per hop, so the first three frames produce 4 s / 5 s / 6 s.
        assertTrue(rows[1].startsWith("4000,") || rows[1].startsWith("4001,"))
        assertTrue(rows[2].startsWith("5000,") || rows[2].startsWith("5001,"))
        assertTrue(rows[3].startsWith("6000,") || rows[3].startsWith("6001,"))
        assertEquals(AnalysisSession.State.IDLE, engine.state)
    }

    // --- replay --------------------------------------------------------------

    @Test
    fun replayDeliversFramesAndFinishesAtEndOfStream() {
        val clock = FakeClock()
        val hop = 64
        val pcm = sine(8000, 1000.0, hop * 8, 0.5)
        val opener = FakeReplaySourceOpener(pcm, rate = 8000)
        val engine = engine(clock, replaySources = opener)
        val listener = RecordingListener()
        engine.setListener(listener)

        engine.playFile(File("fake.splg"), AnalysisConfig(sampleRate = 48000, fftSize = 256, intervalMs = 8, saveCapture = false, saveStats = false))

        assertTrue("replay source must be closed", opener.closed.await(5, TimeUnit.SECONDS))
        assertEquals("fake.splg", opener.openedFile?.name)
        assertTrue("expected delivered frames, got ${listener.frames.size}", listener.frames.size >= 2)
        assertEquals("replay should end with IDLE", AnalysisSession.State.IDLE, engine.state)
        assertEquals("replay-done", engine.statusMessage)
    }

    @Test
    fun replayPausesAtHopBoundaryAndResumes() {
        val clock = FakeClock()
        val hop = 64
        val pcm = sine(8000, 1000.0, hop * 20, 0.5)
        val opener = FakeReplaySourceOpener(pcm, rate = 8000)
        val engine = engine(clock, replaySources = opener)
        val listener = RecordingListener()
        listener.onFrameHook = { count ->
            if (count == 2) engine.pauseReplay()
        }
        engine.setListener(listener)

        engine.playFile(File("fake.splg"), AnalysisConfig(sampleRate = 48000, fftSize = 256, intervalMs = 8, saveCapture = false, saveStats = false))

        // Pause takes effect at the next hop boundary; after a short settle no
        // more frames may arrive while paused.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!engine.replayPaused && System.nanoTime() < deadline) Thread.sleep(2)
        assertTrue("replay should pause", engine.replayPaused)
        val pausedCount = listener.frames.size
        Thread.sleep(80)
        assertEquals("no frames while paused", pausedCount, listener.frames.size)

        assertTrue(engine.resumeReplay())
        val resumeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (listener.frames.size < pausedCount + 2 && System.nanoTime() < resumeDeadline) {
            Thread.sleep(2)
        }
        assertTrue("frames must resume", listener.frames.size >= pausedCount + 2)

        engine.stop()
        assertTrue("replay source must be closed", opener.closed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun replaySeeksToRequestedPosition() {
        val clock = FakeClock()
        val hop = 64
        val pcm = sine(8000, 1000.0, hop * 10, 0.5)
        val opener = FakeReplaySourceOpener(pcm, rate = 8000)
        val engine = engine(clock, replaySources = opener)
        val listener = RecordingListener()
        listener.onFrameHook = { count ->
            if (count == 2) {
                engine.pauseReplay()
            }
        }
        engine.setListener(listener)

        engine.playFile(
            File("fake.splg"),
            AnalysisConfig(sampleRate = 48000, fftSize = 256, intervalMs = 8, saveCapture = false, saveStats = false),
        )
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!engine.replayPaused && System.nanoTime() < deadline) Thread.sleep(2)

        // total = 640 frames at 8 kHz = 80 ms; seek to the second half.
        assertTrue(engine.seekReplayToMs(40))
        assertTrue(engine.resumeReplay())
        val resumeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (listener.frames.size < 3 && System.nanoTime() < resumeDeadline) Thread.sleep(2)
        assertTrue("frames must arrive after seek", listener.frames.size >= 3)

        engine.stop()
        assertTrue(opener.closed.await(5, TimeUnit.SECONDS))
    }

    // --- helpers -------------------------------------------------------------

    private fun engine(
        clock: FakeClock,
        audioSources: AudioSourceFactory = FakeAudioSourceFactory(ShortArray(0)),
        replaySources: ReplaySourceOpener = FakeReplaySourceOpener(ShortArray(0), 8000),
        outputDir: File = tempDir(),
    ): AnalysisEngine {
        val deps = object : EngineDependencies {
            override val clock: AnalysisClock = clock
            override val dispatcher: MainDispatch = MainDispatch { block -> block() }
            override val appVersion: String = "test"
            override val audioSources: AudioSourceFactory = audioSources
            override val replaySources: ReplaySourceOpener = replaySources
            override val texts: SessionTexts = FakeTexts()
            override val fftBackendFactory: (fftSize: Int) -> FftEngine? = { null }
            override val bandBackendFactory: (cfg: AnalysisConfig, sampleRate: Int) -> BandBackend? = { _, _ -> null }
            override fun micCorrection(cfg: AnalysisConfig): MicCorrectionCurve? = null
            override fun outputDirectory(): File = outputDir
        }
        return AnalysisEngine(deps)
    }

    private fun tempDir(): File =
        Files.createTempDirectory("spectralog-engine-test").toFile().also {
            it.deleteOnExit()
        }

    private fun sine(rate: Int, hz: Double, samples: Int, amplitude: Double): ShortArray =
        ShortArray(samples) { i ->
            (sin(2.0 * PI * hz * i / rate) * amplitude * 32767.0).toInt().toShort()
        }

    private fun formatStamp(atMs: Long): String {
        val fmt = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
        return fmt.format(java.util.Date(atMs))
    }

    private class FakeClock(startMs: Long = 1_000_000L) : AnalysisClock {
        private var elapsedNs = startMs * 1_000_000L
        var wallMs: Long = startMs

        override fun elapsedRealtimeMs(): Long = elapsedNs / 1_000_000L
        override fun elapsedRealtimeNanos(): Long = elapsedNs
        override fun wallTimeMs(): Long = wallMs
        override fun nanoTime(): Long = elapsedNs

        override fun sleepMs(ms: Long) {
            elapsedNs += ms * 1_000_000L
            wallMs += ms
        }

        override fun sleepNanos(nanos: Long) {
            elapsedNs += nanos
        }

        fun advanceMs(ms: Long) {
            elapsedNs += ms * 1_000_000L
            wallMs += ms
        }
    }

    private class FakeTexts : SessionTexts {
        override fun statusReplaying(): String = "replaying"
        override fun statusReplayDone(): String = "replay-done"
        override fun errorReplayStorage(): String = "replay-storage"
        override fun errorReplay(detail: String): String = "replay:$detail"
        override fun triggerRequiresCapture(): String = "trigger-requires-capture"
        override fun recordingOutputsDisabled(): String = "recording-outputs-disabled"
        override fun captureFailure(cfg: AnalysisConfig, error: Throwable): String =
            "capture-failed:${error.message}"
    }

    private class RecordingListener : AnalysisSession.Listener {
        val frames = CopyOnWriteArrayList<SpectrumFrame>()
        val sequences = CopyOnWriteArrayList<Long>()
        val states = CopyOnWriteArrayList<AnalysisSession.State>()
        var onFrameHook: ((Int) -> Unit)? = null

        override fun onFrame(frame: SpectrumFrame, level: LevelSnapshot, sequence: Long) {
            frames.add(frame)
            sequences.add(sequence)
            onFrameHook?.invoke(frames.size)
        }

        override fun onStatus(state: AnalysisSession.State, message: String?) {
            states.add(state)
        }
    }

    private class FakeAudioSourceFactory(
        private val pcm: ShortArray,
        private val clock: FakeClock? = null,
        private val advanceMsPerHop: Long = 0L,
        private val hop: Int = 0,
        private val openFailure: Throwable? = null,
    ) : AudioSourceFactory {
        val closed = CountDownLatch(1)
        var openCalls = 0

        override fun open(cfg: AnalysisConfig): CaptureInput {
            openCalls++
            openFailure?.let {
                closed.countDown()
                throw it
            }
            var offset = 0
            var untilAdvance = hop
            val source = SampleSource { buffer, index, length ->
                if (offset >= pcm.size) {
                    0
                } else {
                    val n = minOf(length, pcm.size - offset)
                    System.arraycopy(pcm, offset, buffer, index, n)
                    offset += n
                    if (clock != null && advanceMsPerHop > 0L && hop > 0) {
                        untilAdvance -= n
                        if (untilAdvance <= 0) {
                            clock.advanceMs(advanceMsPerHop)
                            untilAdvance = hop
                        }
                    }
                    n
                }
            }
            return object : CaptureInput {
                override val source: SampleSource = source
                override fun statusMessage(recording: Boolean): String = "fake-source"
                override fun metadataSource(): String = "fake-metadata"
                override fun close() {
                    closed.countDown()
                }
            }
        }

        override fun testSignal(): CaptureInput = error("test signal not used")
    }

    private class FakeReplaySourceOpener(
        private val pcm: ShortArray,
        private val rate: Int,
    ) : ReplaySourceOpener {
        val closed = CountDownLatch(1)
        var openedFile: File? = null

        override fun open(file: File, cfg: AnalysisConfig, isActiveOutput: (File) -> Boolean): ReplaySource {
            openedFile = file
            return object : ReplaySource {
                private var pos = 0L
                override val sampleRate: Int = rate
                override val totalFrames: Long = pcm.size.toLong()
                override val activeOutput: Boolean = false
                override val positionFrames: Long get() = pos
                override val error: String? = null

                override fun readFrames(destination: ShortArray, offset: Int, length: Int): Int {
                    if (pos >= pcm.size) return 0
                    val n = minOf(length.toLong(), pcm.size - pos).toInt()
                    for (i in 0 until n) destination[offset + i] = pcm[(pos + i).toInt()]
                    pos += n
                    return n
                }

                override fun seekTo(targetFrames: Long, isCancelled: () -> Boolean): Boolean {
                    if (isCancelled()) return false
                    pos = targetFrames.coerceIn(0L, pcm.size.toLong())
                    return true
                }

                override fun close() {
                    closed.countDown()
                }
            }
        }
    }
}
