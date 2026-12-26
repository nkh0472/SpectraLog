package dev.spectralog.core.dsp

import java.util.Locale
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A3 trial: how reliably can [PeakTracker] associate one spectral line across
 * realistic frames (steady tones, known sweeps, crossing peaks, short gaps)?
 *
 * Signals are synthesized at 48 kHz / 4096-point von Hann frames with a
 * 21.33 ms hop (1024 samples), the app's default FFT setting. Peak lists come
 * from the production [PeakDetector.findPeaks] path. The numbers printed with
 * the `A3TRIAL` prefix are the recorded trial evidence; assertions pin the
 * behaviour that drives the A3 decision.
 *
 * ## Recorded trial result (JVM, JUnit, seeded noise)
 *
 * - **Steady tones** (1000 / 1234.5 Hz, 40 / 20 / 10 dB SNR): the tone track
 *   matched every one of 184 frames; last-frame error <= 0.29 Hz, tail max
 *   error <= 0.42 Hz, |drift| <= 0.001 Hz/s.
 * - **Known sweeps** (5 / 20 / 50 / 100 / 200 Hz/s, 6 s, 40 dB SNR): the tone
 *   track matched all 278 frames; |last error| <= 0.16 Hz, tail max error
 *   <= 0.25 Hz, slope error <= 0.004 Hz/s.
 * - **Short gaps**: withholding 1-2 peak lists keeps the same track id (it
 *   reacquires after 1-2 misses); 3 consecutive withheld frames retire it and
 *   a new id is assigned. A digital mute shorter than the 4-hop analysis
 *   window (2 hops) does not even remove the peak; 3, 4 and 6 hops retire the
 *   track and it returns with a new id.
 * - **Noise churn**: with the default `minLevelDb = -120` and top-8 peaks,
 *   noise peaks start 300-1000 ephemeral tracks per 4-6 s run and the
 *   16-track cap stays saturated. The tone track is unaffected.
 * - **Crossings**: a fast equal-amplitude crossing (+/-250 Hz/s, learned
 *   slopes) keeps both tone tracks on their own branches across 3 unresolved
 *   frames (slope error <= 0.085 Hz/s). A slow crossing (+/-10 Hz/s, 6 s run,
 *   crossing at t = 3 s) is unresolved for ~75 frames: the falling track
 *   retires, while the surviving rising track matches all 278 frames with no
 *   reported miss, absorbs the merged peak, then follows the opposite branch.
 *   At the end it reports 1200.6 Hz (true rising 1260 Hz, delta 59.4 Hz) and
 *   drift +0.00 Hz/s (true +10 Hz/s), i.e. a silent target change plus a
 *   10 Hz/s slope error. Raising `maxMissingFrames` to 12 changes nothing
 *   because the merge outlasts that too. A -10 dB or -16 dB weaker crossing
 *   line retires its track and returns with a new id. A crossing that happens
 *   before the tones separate (40 Hz start separation, 500 Hz/s relative
 *   rate) cannot be identified at all: the first frames contain a single
 *   merged peak.
 * - **Added cost** (JVM median over 40 rounds x 278 frames): ~252-258 us/frame
 *   for `findPeaks`, ~257-265 us/frame for `tracker.update` with internal
 *   detection, and ~3.8-5.1 us/frame when peaks are pre-detected (the
 *   production display path already detects them), i.e. ~4-7 us/frame added
 *   across runs.
 *
 * ## Decision
 *
 * The tracker is accurate for an isolated steady or slowly sweeping line, and
 * sample timestamps (not frame counts) drive its slope. However, an ambiguous
 * crossing either drops the line or silently folds the merged peak into the
 * survivor (biasing frequency and drift, with a possible branch change), and
 * spectral shape does not separate merged from single peaks reliably (measured
 * -3 dB widths overlap; level rises only ~2.5 dB for a -10 dB weak crossing).
 * Ending tracks safely on ambiguity would need explicit competing-line
 * tracking or another ambiguity signal, beyond the minimal single-line scope.
 * A3 is therefore retained as these findings and tests only; no continuous
 * tracking or UI is added. Revisit if an opt-in ambiguity-aware tracker API
 * (ending tracks when association gates overlap / lines merge) is designed.
 */
class PeakDriftTrialTest {
    private val sampleRate = 48_000
    private val fftSize = 4096
    private val hop = 1024
    private val window = WindowFunction.VON_HANN
    private val noiseSeed = 20261226L

    private fun trackerConfig(
        minHz: Float = 200f,
        maxHz: Float = 4000f,
        minLevelDb: Float = -120f,
        levelToleranceDb: Float = 12f,
        toleranceBins: Float = 2f,
        minToleranceHz: Float = 10f,
        maxPredictionHorizonSec: Float = 1f,
        maxMissingFrames: Int = 2,
        maxActiveTracks: Int = 16,
    ) = PeakTrackerConfig(
        window = window,
        minHz = minHz,
        maxHz = maxHz,
        maxPeaks = 8,
        minLevelDb = minLevelDb,
        levelToleranceDb = levelToleranceDb,
        toleranceBins = toleranceBins,
        minToleranceHz = minToleranceHz,
        maxPredictionHorizonSec = maxPredictionHorizonSec,
        maxMissingFrames = maxMissingFrames,
        maxActiveTracks = maxActiveTracks,
    )

    /** Sum of sinusoids; each entry is `startHz`, `rateHzPerSec`, `amplitude`. */
    private fun tones(
        durationSamples: Int,
        vararg components: Triple<Double, Double, Double>,
        noiseRms: Double = 0.0,
    ): FloatArray {
        val signal = FloatArray(durationSamples)
        val fs = sampleRate.toDouble()
        val random = Random(noiseSeed)
        for (n in 0 until durationSamples) {
            val t = n / fs
            var value = 0.0
            for ((startHz, rate, amplitude) in components) {
                val phase = 2.0 * PI * (startHz * t + 0.5 * rate * t * t)
                value += amplitude * sin(phase)
            }
            if (noiseRms > 0.0) value += random.nextGaussian() * noiseRms
            signal[n] = value.toFloat()
        }
        return signal
    }

    private fun noiseForAmplitudeSnrDb(amplitude: Double, snrDb: Double): Double =
        amplitude / 10.0.pow(snrDb / 20.0)

    private fun framesFor(
        signal: FloatArray,
        hop: Int = this.hop,
        fftSize: Int = this.fftSize,
        sampleRate: Int = this.sampleRate,
        window: WindowFunction = this.window,
    ): List<SpectrumFrame> {
        val analyzer = SpectrumAnalyzer(sampleRate, fftSize, window, subtractDc = false)
        try {
            val frames = ArrayList<SpectrumFrame>()
            var start = 0
            while (start + fftSize <= signal.size) {
                val input = signal.copyOfRange(start, start + fftSize)
                val centerSample = start + fftSize / 2
                frames += analyzer.analyze(input, centerSample * 1000L / sampleRate)
                start += hop
            }
            return frames
        } finally {
            analyzer.close()
        }
    }

    private data class SweepTone(val startHz: Double, val rateHzPerSec: Double, val amplitude: Double) {
        fun frequencyAt(seconds: Double): Double = startHz + rateHzPerSec * seconds
    }

    private data class TrialRun(
        val result: PeakTrackerResult,
        val frames: List<SpectrumFrame>,
        val toneTrack: PeakTrack?,
        val matched: Int,
        val distinctIdsSeen: Int,
        val retiredCount: Int,
    )

    /**
     * Runs every frame through [tracker]. The tone track is the active track
     * with the most matched frames (ties: smallest id). All metrics describe
     * that track; cached samples are the last 64, so tail errors cover the
     * cached tail only while matched count covers the whole run.
     */
    private fun run(
        tracker: PeakTracker,
        frames: List<SpectrumFrame>,
        overridePeaks: Map<Int, List<SpectrumPeak>> = emptyMap(),
        minHz: Float = 200f,
        maxHz: Float = 4000f,
        window: WindowFunction = this.window,
    ): TrialRun {
        val distinctIds = HashSet<Int>()
        var retired = 0
        var result: PeakTrackerResult? = null
        for ((index, frame) in frames.withIndex()) {
            val peaks = overridePeaks[index]
                ?: PeakDetector.findPeaks(frame, minHz = minHz, maxHz = maxHz, maxPeaks = 8, window = window)
            result = tracker.update(frame, peaks)
            result.activeTracks.forEach { distinctIds += it.id }
            retired += result.retiredTracks.size
        }
        val last = result!!
        val track = last.activeTracks
            .sortedWith(compareByDescending<PeakTrack> { it.matchedFrameCount }.thenBy { it.id })
            .firstOrNull()
        return TrialRun(last, frames, track, track?.matchedFrameCount ?: 0, distinctIds.size, retired)
    }

    private fun report(
        label: String,
        run: TrialRun,
        tone: SweepTone,
        extra: String = "",
    ): TrackSummary {
        val track = run.toneTrack
        if (track == null) {
            println("A3TRIAL $label NO ACTIVE TRACK (ids=${run.distinctIdsSeen} retired=${run.retiredCount})")
            return TrackSummary(
                label = label,
                frames = run.frames.size,
                id = -1,
                matched = 0,
                missedAtEnd = 0,
                activeTracks = 0,
                distinctIdsSeen = run.distinctIdsSeen,
                retiredCount = run.retiredCount,
                lastErrorHz = Double.NaN,
                maxTailErrorHz = Double.NaN,
                driftHzPerSec = Double.NaN,
                slopeErrorHzPerSec = Double.NaN,
                durationMs = 0L,
            )
        }
        var maxTailError = 0.0
        for (sample in track.samples) {
            val err = abs(sample.frequencyHz - tone.frequencyAt(sample.timestampMs / 1000.0))
            if (err > maxTailError) maxTailError = err
        }
        val lastError = track.lastFrequencyHz - tone.frequencyAt(track.lastTimestampMs / 1000.0)
        val slopeError = abs(track.driftHzPerSec - tone.rateHzPerSec)
        val summary = TrackSummary(
            label = label,
            frames = run.frames.size,
            id = track.id,
            matched = track.matchedFrameCount,
            missedAtEnd = track.missedFrames,
            activeTracks = run.result.activeTracks.size,
            distinctIdsSeen = run.distinctIdsSeen,
            retiredCount = run.retiredCount,
            lastErrorHz = lastError,
            maxTailErrorHz = maxTailError,
            driftHzPerSec = track.driftHzPerSec.toDouble(),
            slopeErrorHzPerSec = slopeError,
            durationMs = track.durationMs,
        )
        println(
            String.format(
                Locale.ROOT,
                "A3TRIAL %-32s frames=%3d id=%3d matched=%3d missEnd=%d active=%2d ids=%4d retired=%4d " +
                    "lastErr=%7.3fHz tailMaxErr=%7.3fHz drift=%9.3fHz/s slopeErr=%8.3fHz/s durMs=%d %s",
                label, summary.frames, summary.id, summary.matched, summary.missedAtEnd,
                summary.activeTracks, summary.distinctIdsSeen, summary.retiredCount,
                summary.lastErrorHz, summary.maxTailErrorHz, summary.driftHzPerSec,
                summary.slopeErrorHzPerSec, summary.durationMs, extra,
            ),
        )
        return summary
    }

    private data class TrackSummary(
        val label: String,
        val frames: Int,
        val id: Int,
        val matched: Int,
        val missedAtEnd: Int,
        val activeTracks: Int,
        val distinctIdsSeen: Int,
        val retiredCount: Int,
        val lastErrorHz: Double,
        val maxTailErrorHz: Double,
        val driftHzPerSec: Double,
        val slopeErrorHzPerSec: Double,
        val durationMs: Long,
    )

    @Test
    fun steadyTonesAcrossSnrAndOffBinPositions() {
        val cases = listOf(
            "steady-1000Hz-40dB" to (1000.0 to 40.0),
            "steady-1000Hz-20dB" to (1000.0 to 20.0),
            "steady-1000Hz-10dB" to (1000.0 to 10.0),
            "steady-1234.5Hz-40dB" to (1234.5 to 40.0),
            "steady-1234.5Hz-20dB" to (1234.5 to 20.0),
            "steady-1234.5Hz-10dB" to (1234.5 to 10.0),
        )
        for ((label, spec) in cases) {
            val (frequency, snrDb) = spec
            val signal = tones(
                durationSamples = sampleRate * 4,
                Triple(frequency, 0.0, 0.5),
                noiseRms = noiseForAmplitudeSnrDb(0.5, snrDb),
            )
            val frames = framesFor(signal)
            val tracker = PeakTracker(trackerConfig())
            val summary = report(label, run(tracker, frames), SweepTone(frequency, 0.0, 0.5))
            assertEquals("$label should keep the tone track", frames.size, summary.matched)
            assertEquals("$label tone track id", 1, summary.id)
            assertTrue("$label last error ${summary.lastErrorHz}", abs(summary.lastErrorHz) < 1.0)
            assertTrue("$label tail error ${summary.maxTailErrorHz}", summary.maxTailErrorHz < 1.0)
            assertTrue("$label drift ${summary.driftHzPerSec}", abs(summary.driftHzPerSec) < 1.0)
            assertTrue("$label active tracks ${summary.activeTracks}", summary.activeTracks <= 16)
        }
    }

    @Test
    fun noisePeaksSpawnEphemeralTracks() {
        val amplitude = 0.5
        val signal = tones(
            durationSamples = sampleRate * 4,
            Triple(1000.0, 0.0, amplitude),
            noiseRms = noiseForAmplitudeSnrDb(amplitude, 40.0),
        )
        val frames = framesFor(signal)
        val run = run(PeakTracker(trackerConfig()), frames)
        val summary = report("noise-churn-steady-1000Hz", run, SweepTone(1000.0, 0.0, amplitude))
        assertEquals("tone track survives the noise churn", frames.size, summary.matched)
        // Documents the finding: top-8 default peak lists create hundreds of
        // short-lived noise tracks even though the tone track is unaffected.
        assertTrue("expected many ephemeral noise tracks, saw ${summary.distinctIdsSeen}", summary.distinctIdsSeen > 50)
        assertTrue("active tracks must respect the cap", summary.activeTracks <= 16)
    }

    @Test
    fun knownSweepsFromSlowToFast() {
        for (rate in listOf(5.0, 20.0, 50.0, 100.0, 200.0)) {
            val tone = SweepTone(startHz = 1500.0, rateHzPerSec = rate, amplitude = 0.5)
            val signal = tones(
                durationSamples = sampleRate * 6,
                Triple(tone.startHz, tone.rateHzPerSec, tone.amplitude),
                noiseRms = noiseForAmplitudeSnrDb(tone.amplitude, 40.0),
            )
            val frames = framesFor(signal)
            val tracker = PeakTracker(trackerConfig())
            val summary = report("sweep-${rate.toInt()}HzPerSec-40dB", run(tracker, frames), tone)
            assertEquals("sweep $rate should keep the tone track", frames.size, summary.matched)
            assertTrue(
                "sweep $rate slope error ${summary.slopeErrorHzPerSec}",
                summary.slopeErrorHzPerSec < 0.5,
            )
            assertTrue("sweep $rate last error ${summary.lastErrorHz}", abs(summary.lastErrorHz) < 1.0)
            assertTrue("sweep $rate tail error ${summary.maxTailErrorHz}", summary.maxTailErrorHz < 1.0)
        }
    }

    @Test
    fun shortGapsReacquireOrRetire() {
        val amplitude = 0.5

        // A) Peak list gaps (tone present, peaks withheld) on a steady tone.
        val steady = tones(
            durationSamples = sampleRate * 2,
            Triple(1000.0, 0.0, amplitude),
            noiseRms = noiseForAmplitudeSnrDb(amplitude, 40.0),
        )
        val steadyFrames = framesFor(steady)
        for (gap in listOf(1, 2, 3)) {
            val tracker = PeakTracker(trackerConfig())
            val override = (40 until 40 + gap).associateWith { emptyList<SpectrumPeak>() }
            val summary = report(
                "steady-peak-gap${gap}frames",
                run(tracker, steadyFrames, override),
                SweepTone(1000.0, 0.0, amplitude),
            )
            if (gap <= 2) {
                assertEquals("gap $gap should reacquire the same track", 1, summary.id)
                assertEquals(steadyFrames.size - gap, summary.matched)
            } else {
                assertTrue("gap $gap should retire the old track", summary.id != 1)
            }
        }

        // B) Peak list gaps on a sweep.
        for (rate in listOf(20.0, 100.0)) {
            val tone = SweepTone(1500.0, rate, amplitude)
            val sweep = tones(
                durationSamples = sampleRate * 6,
                Triple(tone.startHz, rate, amplitude),
                noiseRms = noiseForAmplitudeSnrDb(amplitude, 40.0),
            )
            val frames = framesFor(sweep)
            for (gap in listOf(1, 2)) {
                val tracker = PeakTracker(trackerConfig())
                val override = (80 until 80 + gap).associateWith { emptyList<SpectrumPeak>() }
                val summary = report(
                    "sweep${rate.toInt()}-peak-gap${gap}frames",
                    run(tracker, frames, override),
                    tone,
                )
                assertEquals("sweep $rate gap $gap should reacquire the same track", 1, summary.id)
                assertEquals(frames.size - gap, summary.matched)
                assertTrue("sweep $rate gap $gap slope error", summary.slopeErrorHzPerSec < 0.5)
            }
        }

        // C) Real digital mute of the tone for several hops (windows are 4 hops).
        for (muteHops in listOf(2, 3, 4, 6)) {
            val active = sampleRate * 2
            val tonePart = tones(
                active,
                Triple(1000.0, 0.0, amplitude),
                noiseRms = noiseForAmplitudeSnrDb(amplitude, 40.0),
            )
            val muteSamples = hop * muteHops
            val muteStart = active / 2
            val signal = FloatArray(active + muteSamples)
            tonePart.copyInto(signal, 0, 0, muteStart)
            tonePart.copyInto(signal, muteStart + muteSamples, muteStart, active)
            val frames = framesFor(signal)
            val tracker = PeakTracker(trackerConfig())
            val run = run(tracker, frames)
            report(
                "muted-tone-${muteHops}hops",
                run,
                SweepTone(1000.0, 0.0, amplitude),
                extra = "misses=${run.frames.size - run.matched}",
            )
            if (muteHops <= 2) {
                assertEquals("2-hop mute is hidden by the 4-hop window", 1, run.toneTrack?.id)
            }
            if (muteHops >= 4) {
                assertTrue("a $muteHops-hop mute retires the track", run.toneTrack?.id != 1)
            }
            if (muteHops == 3) {
                assertTrue("a 3-hop mute retires the track", run.toneTrack?.id != 1)
            }
        }
    }

    private data class CrossingCase(
        val label: String,
        val risingStart: Double,
        val fallingStart: Double,
        val rate: Double,
        val risingAmp: Double,
        val fallingAmp: Double,
        val durationSec: Double,
        val snrDb: Double,
        val maxMissingFrames: Int,
    )

    private data class CrossingOutcome(
        val label: String,
        val totalFrames: Int,
        val preCrossingIdentified: Boolean,
        val risingTrack: PeakTrack?,
        val fallingTrack: PeakTrack?,
        val risingWrongFrames: Int,
        val fallingWrongFrames: Int,
        val risingSlopeErrorHzPerSec: Double?,
        val fallingSlopeErrorHzPerSec: Double?,
        val risingDriftErrorHzPerSec: Double?,
        val risingEndsOnOppositeBranch: Boolean,
        val unresolvedFrames: Int,
    )

    @Test
    fun crossingPeaksIdentity() {
        val cases = listOf(
            CrossingCase("cross-equal-500HzPerSec", 1200.0, 1500.0, 250.0, 0.5, 0.5, 2.0, 40.0, 2),
            CrossingCase("cross-early-500HzPerSec", 1200.0, 1240.0, 250.0, 0.5, 0.5, 2.0, 40.0, 2),
            CrossingCase("cross-slow-20HzPerSec", 1200.0, 1260.0, 10.0, 0.5, 0.5, 6.0, 40.0, 2),
            CrossingCase("cross-slow-20HzPerSec-wait12", 1200.0, 1260.0, 10.0, 0.5, 0.5, 6.0, 40.0, 12),
            CrossingCase("cross-weak-10dB", 1200.0, 1500.0, 250.0, 0.5, 0.5 * 0.316, 2.0, 40.0, 2),
            CrossingCase("cross-weak-16dB", 1200.0, 1500.0, 250.0, 0.5, 0.5 * 0.158, 2.0, 40.0, 2),
            CrossingCase("cross-equal-500-clean", 1200.0, 1500.0, 250.0, 0.5, 0.5, 2.0, Double.POSITIVE_INFINITY, 2),
            CrossingCase("cross-slow-20-clean", 1200.0, 1260.0, 10.0, 0.5, 0.5, 6.0, Double.POSITIVE_INFINITY, 2),
        )
        val outcomes = LinkedHashMap<String, CrossingOutcome>()
        for (case in cases) {
            val noise = if (case.snrDb.isInfinite()) 0.0 else noiseForAmplitudeSnrDb(0.5, case.snrDb)
            val signal = tones(
                durationSamples = (sampleRate * case.durationSec).toInt(),
                Triple(case.risingStart, case.rate, case.risingAmp),
                Triple(case.fallingStart, -case.rate, case.fallingAmp),
                noiseRms = noise,
            )
            val frames = framesFor(signal)
            val tracker = PeakTracker(trackerConfig(maxMissingFrames = case.maxMissingFrames))
            val outcome = analyzeCrossing(case, tracker, frames)
            outcomes[case.label] = outcome
            printCrossingOutcome(outcome)
        }

        // Fast equal crossing: both identities survive and stay on their own
        // branches across the unresolved frames.
        for (label in listOf("cross-equal-500HzPerSec", "cross-equal-500-clean")) {
            val outcome = outcomes.getValue(label)
            assertTrue("$label should identify both lines before crossing", outcome.preCrossingIdentified)
            assertNotNull("$label rising track should survive", outcome.risingTrack)
            assertNotNull("$label falling track should survive", outcome.fallingTrack)
            assertEquals("$label rising changed branch", 0, outcome.risingWrongFrames)
            assertEquals("$label falling changed branch", 0, outcome.fallingWrongFrames)
            assertTrue("$label merged frames", outcome.unresolvedFrames >= 1)
            assertTrue("$label rising slope error", (outcome.risingSlopeErrorHzPerSec ?: 99.0) < 0.5)
            assertTrue("$label falling slope error", (outcome.fallingSlopeErrorHzPerSec ?: 99.0) < 0.5)
        }

        // Early crossing: the tones are still merged at the first frames, so
        // there is no pre-crossing identity to preserve at all.
        assertFalse(
            "cross-early-500HzPerSec has no separable pre-crossing identity",
            outcomes.getValue("cross-early-500HzPerSec").preCrossingIdentified,
        )

        // Slow crossing: the long unresolved merge (~75 frames) retires the
        // falling track, while the surviving rising track never reports a miss
        // and silently changes to the falling branch, reporting the wrong
        // frequency and a near-zero drift. Allowing 12 misses does not help
        // because the merge outlasts that tolerance too.
        for (label in listOf(
            "cross-slow-20HzPerSec",
            "cross-slow-20-clean",
            "cross-slow-20HzPerSec-wait12",
        )) {
            val outcome = outcomes.getValue(label)
            assertTrue("$label should identify both lines before crossing", outcome.preCrossingIdentified)
            val rising = outcome.risingTrack
            assertNotNull("$label rising track should survive", rising)
            assertNull("$label falling track should retire during the long merge", outcome.fallingTrack)
            assertTrue("$label should contain unresolved frames", outcome.unresolvedFrames > 10)
            assertTrue("$label survivor changed to the opposite branch", outcome.risingWrongFrames > 0)
            assertTrue("$label survivor ends on the opposite branch", outcome.risingEndsOnOppositeBranch)
            assertEquals("$label survivor never reports a miss", outcome.totalFrames, rising!!.matchedFrameCount)
            assertEquals("$label survivor reports no missed frames at the end", 0, rising.missedFrames)
            assertTrue(
                "$label survivor drift error ${outcome.risingDriftErrorHzPerSec}",
                (outcome.risingDriftErrorHzPerSec ?: 0.0) > 0.5,
            )
        }

        // Weaker crossing lines lose identity: their original track retires
        // during the merge and reacquires later with a new id.
        for (label in listOf("cross-weak-10dB", "cross-weak-16dB")) {
            val outcome = outcomes.getValue(label)
            assertTrue("$label should identify both lines before crossing", outcome.preCrossingIdentified)
            assertNotNull("$label strong track should survive", outcome.risingTrack)
            assertNull("$label weak track should retire during the merge", outcome.fallingTrack)
        }
    }

    private fun analyzeCrossing(
        case: CrossingCase,
        tracker: PeakTracker,
        frames: List<SpectrumFrame>,
    ): CrossingOutcome {
        val tCross = if (case.rate > 0.0) {
            (case.fallingStart - case.risingStart) / (2.0 * case.rate)
        } else {
            Double.NaN
        }
        var risingId: Int? = null
        var fallingId: Int? = null
        var risingWrong = 0
        var fallingWrong = 0
        var unresolved = 0
        var result: PeakTrackerResult? = null
        for (frame in frames) {
            val peaks = PeakDetector.findPeaks(frame, minHz = 200f, maxHz = 4000f, maxPeaks = 8, window = window)
            val sec = frame.timestampMs / 1000.0
            val expectedRising = case.risingStart + case.rate * sec
            val expectedFalling = case.fallingStart - case.rate * sec
            val sep = abs(expectedFalling - expectedRising)
            val mid = (expectedFalling + expectedRising) / 2.0
            if (sep < 25.0) {
                val strongest = peaks.maxByOrNull { it.db }
                val nearMid = if (strongest == null) {
                    emptyList()
                } else {
                    peaks.filter { it.db >= strongest.db - 12f && abs(it.frequencyHz - mid) <= 40.0 }
                }
                if (nearMid.size <= 1) unresolved++
            }
            val update = tracker.update(frame, peaks)
            result = update
            if (risingId == null && fallingId == null && sep >= 35.0 && sec < tCross) {
                val active = update.activeTracks.filter { it.lastTimestampMs == frame.timestampMs }
                val rising = active.filter { abs(it.lastFrequencyHz - expectedRising) <= 8.0 }
                    .minByOrNull { abs(it.lastFrequencyHz - expectedRising) }
                val falling = active.filter { abs(it.lastFrequencyHz - expectedFalling) <= 8.0 }
                    .minByOrNull { abs(it.lastFrequencyHz - expectedFalling) }
                if (rising != null && falling != null && rising.id != falling.id) {
                    risingId = rising.id
                    fallingId = falling.id
                }
            }
            if (sep >= 15.0) {
                val matchedNow = update.activeTracks.filter { it.lastTimestampMs == frame.timestampMs }
                val rising = matchedNow.firstOrNull { it.id == risingId }
                if (rising != null) {
                    val closerToFalling = abs(rising.lastFrequencyHz - expectedFalling) <
                        abs(rising.lastFrequencyHz - expectedRising)
                    if (closerToFalling) risingWrong++
                }
                val falling = matchedNow.firstOrNull { it.id == fallingId }
                if (falling != null) {
                    val closerToRising = abs(falling.lastFrequencyHz - expectedRising) <
                        abs(falling.lastFrequencyHz - expectedFalling)
                    if (closerToRising) fallingWrong++
                }
            }
        }
        val finalTracks = result!!.activeTracks
        val risingTrack = finalTracks.firstOrNull { it.id == risingId }
        val fallingTrack = finalTracks.firstOrNull { it.id == fallingId }
        val tEnd = frames.last().timestampMs / 1000.0
        val endRising = case.risingStart + case.rate * tEnd
        val endFalling = case.fallingStart - case.rate * tEnd

        fun ownBranchError(track: PeakTrack?, expected: Double, opposite: Double, trueRate: Double): Double? {
            if (track == null) return null
            val end = track.lastFrequencyHz.toDouble()
            // Only compare when the two branches are clearly separated at the
            // end; otherwise an end-to-branch assignment is meaningless.
            if (abs(expected - opposite) < 10.0) return null
            if (abs(end - opposite) < abs(end - expected)) return null
            return abs(track.driftHzPerSec - trueRate)
        }
        return CrossingOutcome(
            label = case.label,
            totalFrames = frames.size,
            preCrossingIdentified = risingId != null && fallingId != null,
            risingTrack = risingTrack,
            fallingTrack = fallingTrack,
            risingWrongFrames = risingWrong,
            fallingWrongFrames = fallingWrong,
            risingSlopeErrorHzPerSec = ownBranchError(risingTrack, endRising, endFalling, case.rate),
            fallingSlopeErrorHzPerSec = ownBranchError(fallingTrack, endFalling, endRising, -case.rate),
            risingDriftErrorHzPerSec = risingTrack?.let { abs(it.driftHzPerSec - case.rate) },
            risingEndsOnOppositeBranch = risingTrack != null &&
                abs(risingTrack.lastFrequencyHz - endFalling) < abs(risingTrack.lastFrequencyHz - endRising),
            unresolvedFrames = unresolved,
        )
    }

    private fun printCrossingOutcome(outcome: CrossingOutcome) {
        println(
            String.format(
                Locale.ROOT,
                "A3TRIAL %-29s preIdentified=%s risingSurvived=%s fallingSurvived=%s " +
                    "risingWrongFrames=%d fallingWrongFrames=%d risingSlopeErr=%s fallingSlopeErr=%s unresolved=%d",
                outcome.label, outcome.preCrossingIdentified,
                outcome.risingTrack != null, outcome.fallingTrack != null,
                outcome.risingWrongFrames, outcome.fallingWrongFrames,
                outcome.risingSlopeErrorHzPerSec, outcome.fallingSlopeErrorHzPerSec,
                outcome.unresolvedFrames,
            ),
        )
        for (track in listOfNotNull(outcome.risingTrack, outcome.fallingTrack)) {
            val first = track.samples.first()
            val last = track.samples.last()
            println(
                String.format(
                    Locale.ROOT,
                    "A3TRIAL   %s id=%3d cachedWindow=%.1f..%.1fHz last=%.1fHz drift=%+.2fHz/s " +
                        "matched=%d missedEnd=%d",
                    outcome.label, track.id, first.frequencyHz, last.frequencyHz,
                    track.lastFrequencyHz, track.driftHzPerSec, track.matchedFrameCount,
                    track.missedFrames,
                ),
            )
        }
    }

    @Test
    fun addedComputationalCost() {
        val amplitude = 0.5
        val signal = tones(
            durationSamples = sampleRate * 6,
            Triple(1500.0, 20.0, amplitude),
            noiseRms = noiseForAmplitudeSnrDb(amplitude, 30.0),
        )
        val frames = framesFor(signal)
        val config = trackerConfig()

        repeat(3) {
            val warm = PeakTracker(config)
            for (frame in frames) warm.update(frame)
        }
        val rounds = 40
        val detectTimes = DoubleArray(rounds)
        val updateTimes = DoubleArray(rounds)
        val explicitUpdateTimes = DoubleArray(rounds)
        for (round in 0 until rounds) {
            var t0 = System.nanoTime()
            for (frame in frames) {
                PeakDetector.findPeaks(
                    frame,
                    minHz = config.minHz,
                    maxHz = 4000f,
                    maxPeaks = config.maxPeaks,
                    window = config.window,
                )
            }
            detectTimes[round] = (System.nanoTime() - t0).toDouble() / frames.size

            val tracker = PeakTracker(config)
            t0 = System.nanoTime()
            for (frame in frames) tracker.update(frame)
            updateTimes[round] = (System.nanoTime() - t0).toDouble() / frames.size

            val explicit = frames.map {
                PeakDetector.findPeaks(
                    it,
                    minHz = config.minHz,
                    maxHz = 4000f,
                    maxPeaks = config.maxPeaks,
                    window = config.window,
                )
            }
            val tracker2 = PeakTracker(config)
            t0 = System.nanoTime()
            for ((index, frame) in frames.withIndex()) tracker2.update(frame, explicit[index])
            explicitUpdateTimes[round] = (System.nanoTime() - t0).toDouble() / frames.size
        }
        detectTimes.sort()
        updateTimes.sort()
        explicitUpdateTimes.sort()
        val detectUs = detectTimes[rounds / 2] / 1000.0
        val updateUs = updateTimes[rounds / 2] / 1000.0
        val explicitUs = explicitUpdateTimes[rounds / 2] / 1000.0
        println(
            String.format(
                Locale.ROOT,
                "A3TRIAL cost frames=%d findPeaks=%.1fus/frame tracker.update=%.1fus/frame " +
                    "assoc-only=%.1fus/frame added=%.1fus/frame (JVM median)",
                frames.size, detectUs, updateUs, explicitUs, updateUs - detectUs,
            ),
        )
        // Loose guard against a pathological regression; the real evidence is
        // the printed median (a few microseconds per frame on this JVM).
        assertTrue("tracking with pre-detected peaks should stay under 1 ms/frame", explicitUs < 1000.0)
    }

    @Test
    fun sampleTimeDrivesSlopeNotFrameCount() {
        val tracker = PeakTracker(trackerConfig())
        for (index in 0 until 21) {
            val tSec = index * 0.1
            tracker.update(
                flatFrame((tSec * 1000).toLong(), sampleRate),
                listOf(peak((1000.0 + 100.0 * tSec).toFloat())),
            )
        }
        val track = tracker.activeTracks.single()
        assertEquals(100.0, track.driftHzPerSec.toDouble(), 0.01)
        assertEquals(2000L, track.durationMs)

        // Irregular timestamps: a frame-count-based slope would be wrong here.
        val irregular = PeakTracker(trackerConfig())
        val timesMs = listOf(0L, 100L, 300L, 700L, 1200L, 1800L, 2500L)
        for (timeMs in timesMs) {
            val tSec = timeMs / 1000.0
            irregular.update(
                flatFrame(timeMs, sampleRate),
                listOf(peak((1000.0 + 50.0 * tSec).toFloat())),
            )
        }
        val irregularTrack = irregular.activeTracks.single()
        assertEquals(50.0, irregularTrack.driftHzPerSec.toDouble(), 0.01)
        assertEquals(2500L, irregularTrack.durationMs)
        println(
            String.format(
                Locale.ROOT,
                "A3TRIAL sampleTime uniformSlope=%.3fHz/s irregularSlope=%.3fHz/s irregularDurationMs=%d",
                track.driftHzPerSec, irregularTrack.driftHzPerSec, irregularTrack.durationMs,
            ),
        )
    }

    private fun flatFrame(timestampMs: Long, sampleRate: Int): SpectrumFrame =
        SpectrumFrame(sampleRate, fftSize, FloatArray(fftSize / 2 + 1) { -120f }, timestampMs)

    private fun peak(frequencyHz: Float, db: Float = -20f): SpectrumPeak {
        val bin = (frequencyHz * fftSize / sampleRate).toInt().coerceIn(0, fftSize / 2)
        return SpectrumPeak(bin, frequencyHz, db)
    }
}
