package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance tests for [PeakTracker]. Signals are synthesized deterministically
 * and analyzed through [SpectrumAnalyzer] over overlapping frames at 48 kHz /
 * 4096 points (11.72 Hz bins, 21.3 ms hop) with a von Hann window unless a
 * test says otherwise. Frame timestamps are the window centre sample times, so
 * a linear chirp's instantaneous frequency at a frame timestamp is the value
 * the tracker should report.
 */
class PeakTrackerTest {
    private val sampleRate = 48_000
    private val fftSize = 4096
    private val hop = 1024
    private val window = WindowFunction.VON_HANN

    private fun chirp(
        durationSamples: Int,
        startHz: Double,
        rateHzPerSec: Double,
        amplitude: Double = 0.5,
        sampleRate: Int = this.sampleRate,
    ): FloatArray {
        val signal = FloatArray(durationSamples)
        val fs = sampleRate.toDouble()
        for (n in 0 until durationSamples) {
            val t = n / fs
            val phase = 2.0 * PI * (startHz * t + 0.5 * rateHzPerSec * t * t)
            signal[n] = (amplitude * sin(phase)).toFloat()
        }
        return signal
    }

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
                val timestampMs = centerSample * 1000L / sampleRate
                frames += analyzer.analyze(input, timestampMs)
                start += hop
            }
            return frames
        } finally {
            analyzer.close()
        }
    }

    /** A valid frame with a flat floor; tracking tests supply explicit peaks. */
    private fun flatFrame(
        timestampMs: Long,
        sampleRate: Int = this.sampleRate,
        fftSize: Int = this.fftSize,
    ): SpectrumFrame =
        SpectrumFrame(sampleRate, fftSize, FloatArray(fftSize / 2 + 1) { -120f }, timestampMs)

    private fun peak(frequencyHz: Float, db: Float = -20f): SpectrumPeak {
        val bin = (frequencyHz * fftSize / sampleRate).toInt().coerceIn(0, fftSize / 2)
        return SpectrumPeak(bin, frequencyHz, db)
    }

    @Test
    fun chirpUpwardTracksTrajectoryDriftWidthAndDuration() {
        val rate = 200.0
        val startHz = 1000.0
        val frames = framesFor(chirp(durationSamples = sampleRate * 8 / 5, startHz = startHz, rateHzPerSec = rate))
        assertTrue("need several frames, got ${frames.size}", frames.size > 40)

        val tracker = PeakTracker(
            PeakTrackerConfig(
                window = window,
                minHz = 100f,
                maxHz = 4000f,
                maxPeaks = 4,
                levelToleranceDb = 10f,
                toleranceBins = 2f,
                minToleranceHz = 10f,
                maxMissingFrames = 2,
                maxSamplesPerTrack = 32,
            ),
        )
        var result: PeakTrackerResult? = null
        for (frame in frames) result = tracker.update(frame)

        assertEquals(1, result!!.activeTracks.size)
        val track = result.activeTracks.single()
        assertEquals(1, track.id)
        assertEquals(frames.size, track.matchedFrameCount)
        assertEquals(0, track.missedFrames)

        // Frequency trajectory follows the synthesized chirp.
        val expectedFirst = startHz + rate * frames.first().timestampMs / 1000.0
        val expectedLast = startHz + rate * frames.last().timestampMs / 1000.0
        assertEquals(expectedFirst, track.firstFrequencyHz.toDouble(), 3.0)
        assertEquals(expectedLast, track.lastFrequencyHz.toDouble(), 3.0)
        assertEquals(expectedLast, track.samples.last().frequencyHz.toDouble(), 3.0)
        val meanTimestampMs = frames.map { it.timestampMs }.average()
        val expectedMean = startHz + rate * meanTimestampMs / 1000.0
        assertEquals(expectedMean, track.meanFrequencyHz.toDouble(), 3.0)

        // f(t) samples rise monotonically in time and frequency.
        for (i in 1 until track.samples.size) {
            assertTrue(track.samples[i].timestampMs > track.samples[i - 1].timestampMs)
            assertTrue(track.samples[i].frequencyHz > track.samples[i - 1].frequencyHz)
        }

        // Drift sign and magnitude from the online least-squares fit.
        assertEquals(rate, track.driftHzPerSec.toDouble(), 12.0)

        // Duration spans the complete track even though the sample cache is capped.
        assertEquals(frames.size, track.matchedFrameCount)
        assertEquals(32, track.samples.size)
        assertEquals(frames.last().timestampMs - frames.first().timestampMs, track.durationMs)
        assertEquals(track.durationMs / 1000f, track.durationSec, 0.0001f)
        assertTrue(track.durationMs > 1000L)

        // Width / Q sanity: a von Hann tone is about 1.4 bins wide; the chirp
        // broadens it slightly within the window.
        assertTrue("width=${track.widthHz}", track.widthHz.isFinite() && track.widthHz in 5f..60f)
        assertTrue("q=${track.q}", track.q.isFinite() && track.q > 0f)
        assertEquals(track.meanFrequencyHz / track.widthHz, track.q, 0.01f)
        val sample = track.samples.last()
        assertTrue(sample.widthHz.isFinite() && sample.widthHz > 0f)
        assertEquals(sample.frequencyHz / sample.widthHz, sample.q, 0.01f)
    }

    @Test
    fun driftingSingleToneAcrossTwoMissingFramesKeepsNegativeDrift() {
        val startHz = 2500.0
        val rate = -40.0
        val frames = framesFor(chirp(durationSamples = sampleRate * 6 / 5, startHz = startHz, rateHzPerSec = rate))
        assertTrue(frames.size > 50)
        val missing = setOf(25, 26)

        val tracker = PeakTracker(
            PeakTrackerConfig(
                window = window,
                minHz = 2000f,
                maxHz = 3000f,
                maxPeaks = 4,
                levelToleranceDb = 10f,
                toleranceBins = 2f,
                minToleranceHz = 10f,
                maxMissingFrames = 2,
            ),
        )
        for ((index, frame) in frames.withIndex()) {
            if (index in missing) {
                tracker.update(frame, emptyList())
            } else {
                tracker.update(frame)
            }
        }

        val tracks = tracker.activeTracks
        assertEquals(1, tracks.size)
        val track = tracks.single()
        assertEquals(frames.size - missing.size, track.matchedFrameCount)
        assertEquals(0, track.missedFrames) // misses were reset by reacquisition
        assertEquals(1, track.id) // still the same track, no replacement was started

        // Negative drift with the right magnitude, including the gap in time.
        assertTrue("drift=${track.driftHzPerSec}", track.driftHzPerSec < 0f)
        assertEquals(rate, track.driftHzPerSec.toDouble(), 8.0)
        val expectedFirst = startHz + rate * frames.first().timestampMs / 1000.0
        val expectedLast = startHz + rate * frames.last().timestampMs / 1000.0
        assertEquals(expectedFirst, track.firstFrequencyHz.toDouble(), 3.0)
        assertEquals(expectedLast, track.lastFrequencyHz.toDouble(), 3.0)
        assertEquals(frames.last().timestampMs - frames.first().timestampMs, track.durationMs)
        assertEquals(frames.size, track.matchedFrameCount + missing.size)

        assertTrue("width=${track.widthHz}", track.widthHz.isFinite() && track.widthHz in 5f..60f)
        assertTrue("q=${track.q}", track.q.isFinite() && track.q > 0f)
        assertEquals(track.meanFrequencyHz / track.widthHz, track.q, 0.01f)
    }

    @Test
    fun staticToneHasNearZeroDriftAndSaneWidthQ() {
        val frames = framesFor(
            chirp(durationSamples = sampleRate, startHz = 1000.0, rateHzPerSec = 0.0, amplitude = 0.25),
            hop = 2048,
        )
        assertTrue(frames.size > 15)
        val tracker = PeakTracker(
            PeakTrackerConfig(
                window = window,
                minHz = 500f,
                maxHz = 2000f,
                maxPeaks = 4,
                maxMissingFrames = 2,
            ),
        )
        var result: PeakTrackerResult? = null
        for (frame in frames) result = tracker.update(frame)

        assertEquals(1, result!!.activeTracks.size)
        val track = result.activeTracks.single()
        assertEquals(frames.size, track.matchedFrameCount)
        assertEquals(0, track.missedFrames)
        assertTrue("drift=${track.driftHzPerSec}", abs(track.driftHzPerSec) < 1.5f)
        assertEquals(1000.0, track.firstFrequencyHz.toDouble(), 2.0)
        assertEquals(1000.0, track.lastFrequencyHz.toDouble(), 2.0)
        assertEquals(1000.0, track.meanFrequencyHz.toDouble(), 2.0)
        for (sample in track.samples) {
            assertEquals(1000.0, sample.frequencyHz.toDouble(), 2.0)
        }
        assertEquals(frames.last().timestampMs - frames.first().timestampMs, track.durationMs)
        assertTrue(track.durationMs > 800L)

        // 4096-point von Hann at 48 kHz: bin 11.72 Hz, -3 dB width ~1.44 bins.
        assertTrue("width=${track.widthHz}", track.widthHz.isFinite() && track.widthHz in 8f..30f)
        assertTrue("q=${track.q}", track.q.isFinite() && track.q in 20f..150f)
        assertEquals(track.meanFrequencyHz / track.widthHz, track.q, 0.01f)
    }

    @Test
    fun levelToleranceGateRejectsAbruptLevelJump() {
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 100f,
                maxHz = 3000f,
                minLevelDb = -80f,
                levelToleranceDb = 10f,
                maxMissingFrames = 1,
                maxActiveTracks = 4,
            ),
        )
        val first = tracker.update(flatFrame(0L), listOf(peak(1000f, -12f)))
        assertEquals(1, first.activeTracks.size)
        assertEquals(1, first.activeTracks.single().id)
        assertEquals(-12f, first.activeTracks.single().lastDb, 0.001f)

        // Same frequency but 48 dB weaker: outside the 10 dB level tolerance,
        // so the old track misses and a new track is started at the new level.
        val jump = tracker.update(flatFrame(100L), listOf(peak(1000f, -60f)))
        assertTrue(jump.retiredTracks.isEmpty())
        assertEquals(2, jump.activeTracks.size)
        val old = jump.activeTracks.first { it.id == 1 }
        assertEquals(1, old.matchedFrameCount)
        assertEquals(1, old.missedFrames)
        assertEquals(-12f, old.lastDb, 0.001f)
        val fresh = jump.activeTracks.first { it.id != 1 }
        assertEquals(2, fresh.id)
        assertEquals(-60f, fresh.lastDb, 0.001f)
        assertEquals(1, fresh.matchedFrameCount)

        // Another jump frame matching the new track retires the old one.
        val next = tracker.update(flatFrame(200L), listOf(peak(1000f, -60f)))
        val retired = next.retiredTracks.single()
        assertEquals(1, retired.id)
        assertEquals(2, retired.missedFrames)
        assertEquals(1, retired.matchedFrameCount)
        assertEquals(-12f, retired.lastDb, 0.001f)
        assertEquals(1, next.activeTracks.size)
        assertEquals(2, next.activeTracks.single().id)
        assertEquals(2, next.activeTracks.single().matchedFrameCount)
        assertEquals(0, next.activeTracks.single().missedFrames)
    }

    @Test
    fun absoluteMinLevelGateDropsWeakPeaksAndRetiresTrack() {
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 100f,
                maxHz = 3000f,
                minLevelDb = -40f,
                levelToleranceDb = 10f,
                maxMissingFrames = 1,
            ),
        )
        tracker.update(flatFrame(0L), listOf(peak(1000f, -12f)))
        val weak = tracker.update(flatFrame(100L), listOf(peak(1000f, -60f)))
        assertEquals(1, weak.activeTracks.size)
        assertEquals(1, weak.activeTracks.single().id)
        assertEquals(1, weak.activeTracks.single().missedFrames)
        assertTrue(weak.unassignedPeaks.isEmpty()) // below the absolute gate, not "unassigned"

        val gone = tracker.update(flatFrame(200L), listOf(peak(1000f, -60f)))
        assertTrue(gone.activeTracks.isEmpty())
        val retired = gone.retiredTracks.single()
        assertEquals(1, retired.id)
        assertEquals(2, retired.missedFrames)
        assertEquals(1, retired.matchedFrameCount)

        // Peaks outside the configured band are ignored as well.
        val outOfBand = tracker.update(flatFrame(300L), listOf(peak(50f, -10f), peak(3500f, -10f)))
        assertTrue(outOfBand.activeTracks.isEmpty())
        assertTrue(outOfBand.unassignedPeaks.isEmpty())
    }

    @Test
    fun missingFramesRetireTrackAtLimitAndReacquireWithinLimit() {
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 100f,
                maxHz = 3000f,
                maxMissingFrames = 2,
                maxActiveTracks = 4,
            ),
        )
        val first = tracker.update(flatFrame(0L), listOf(peak(1000f, -20f)))
        val id = first.activeTracks.single().id
        assertEquals(1, id)

        // Two consecutive misses are tolerated and leave the track live.
        val miss1 = tracker.update(flatFrame(100L), emptyList())
        assertEquals(1, miss1.activeTracks.single().missedFrames)
        assertTrue(miss1.retiredTracks.isEmpty())
        val miss2 = tracker.update(flatFrame(200L), emptyList())
        assertEquals(2, miss2.activeTracks.single().missedFrames)
        assertTrue(miss2.retiredTracks.isEmpty())

        // Reacquisition after the tolerated gap resumes the same track.
        val resumed = tracker.update(flatFrame(300L), listOf(peak(1000f, -20f)))
        val track = resumed.activeTracks.single()
        assertEquals(id, track.id)
        assertEquals(0, track.missedFrames)
        assertEquals(2, track.matchedFrameCount)
        assertEquals(300L, track.durationMs)
        assertEquals(0f, track.driftHzPerSec, 0.0001f)

        // Three consecutive misses retire the track on the third.
        tracker.update(flatFrame(400L), emptyList())
        tracker.update(flatFrame(500L), emptyList())
        val gone = tracker.update(flatFrame(600L), emptyList())
        assertTrue(gone.activeTracks.isEmpty())
        val retired = gone.retiredTracks.single()
        assertEquals(id, retired.id)
        assertEquals(3, retired.missedFrames)
        assertEquals(2, retired.matchedFrameCount)
        assertEquals(300L, retired.lastTimestampMs)
        assertEquals(300L, retired.durationMs)

        // After retirement the same frequency starts a fresh track with a new id.
        val fresh = tracker.update(flatFrame(700L), listOf(peak(1000f, -20f)))
        assertEquals(1, fresh.activeTracks.size)
        assertTrue(fresh.activeTracks.single().id != id)
        assertEquals(1, fresh.activeTracks.single().matchedFrameCount)
    }

    @Test
    fun singleFrameTrackHasZeroDurationAndZeroDrift() {
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 100f,
                maxHz = 3000f,
                maxMissingFrames = 0,
            ),
        )
        val result = tracker.update(flatFrame(500L), listOf(peak(1000f, -20f)))
        val track = result.activeTracks.single()
        assertEquals(500L, track.startTimestampMs)
        assertEquals(500L, track.lastTimestampMs)
        assertEquals(0L, track.durationMs)
        assertEquals(0f, track.durationSec, 0f)
        assertEquals(0f, track.driftHzPerSec, 0f)
        assertEquals(1, track.matchedFrameCount)
        assertEquals(1000f, track.firstFrequencyHz, 0f)
        assertEquals(1000f, track.lastFrequencyHz, 0f)
        assertEquals(1, track.samples.size)
        // The flat synthetic floor gives no -3 dB crossing; width/Q degrade to NaN.
        assertTrue(track.widthHz.isNaN())
        assertTrue(track.q.isNaN())

        // maxMissingFrames = 0 retires on the very first miss.
        val missed = tracker.update(flatFrame(600L), emptyList())
        assertTrue(missed.activeTracks.isEmpty())
        val retired = missed.retiredTracks.single()
        assertEquals(1, retired.missedFrames)
        assertEquals(1, retired.matchedFrameCount)
        assertEquals(0L, retired.durationMs)
    }

    @Test
    fun duplicatePeaksDoNotSpawnDuplicateTracks() {
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 100f,
                maxHz = 3000f,
                toleranceBins = 2f,
                minToleranceHz = 10f,
                maxMissingFrames = 1,
                maxActiveTracks = 4,
            ),
        )
        val first = tracker.update(
            flatFrame(0L),
            listOf(peak(1000f, -21f), peak(1000.5f, -20f), peak(1000f, -20f)),
        )
        assertEquals(1, first.activeTracks.size)
        val track = first.activeTracks.single()
        assertEquals(1, track.id)
        assertEquals(1, track.matchedFrameCount)
        // The two leftover duplicates are reported, not turned into tracks.
        assertEquals(2, first.unassignedPeaks.size)

        val second = tracker.update(flatFrame(50L), listOf(peak(1000f, -20f), peak(1000f, -20f)))
        assertEquals(1, second.activeTracks.size)
        assertEquals(2, second.activeTracks.single().matchedFrameCount)
        assertEquals(1, second.unassignedPeaks.size)
    }

    @Test
    fun crossingTracksKeepIdsAndDriftSigns() {
        val risingStart = 1200f
        val fallingStart = 1500f
        val rate = 250f // Hz/s; the tracks cross at t = 0.6 s, 1350 Hz
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 500f,
                maxHz = 3000f,
                toleranceBins = 3f,
                minToleranceHz = 10f,
                levelToleranceDb = 10f,
                maxMissingFrames = 1,
                maxActiveTracks = 4,
            ),
        )
        for (i in 0..12) {
            val tSec = i * 0.1f
            tracker.update(
                flatFrame(i * 100L),
                listOf(peak(risingStart + rate * tSec), peak(fallingStart - rate * tSec)),
            )
        }

        val tracks = tracker.activeTracks
        assertEquals(2, tracks.size)
        val rising = tracks.single { it.driftHzPerSec > 0f }
        val falling = tracks.single { it.driftHzPerSec < 0f }
        // At t = 0 the lower peak (rising start) is created first.
        assertEquals(1, rising.id)
        assertEquals(2, falling.id)
        assertEquals(rate.toDouble(), rising.driftHzPerSec.toDouble(), 15.0)
        assertEquals(-rate.toDouble(), falling.driftHzPerSec.toDouble(), 15.0)
        assertEquals(risingStart + rate * 1.2f, rising.lastFrequencyHz, 0.5f)
        assertEquals(fallingStart - rate * 1.2f, falling.lastFrequencyHz, 0.5f)
        assertEquals(13, rising.matchedFrameCount)
        assertEquals(13, falling.matchedFrameCount)
        assertTrue(rising.samples.zipWithNext().all { (a, b) -> b.frequencyHz > a.frequencyHz })
        assertTrue(falling.samples.zipWithNext().all { (a, b) -> b.frequencyHz < a.frequencyHz })
    }

    @Test
    fun emptyPeaksNonFiniteAndInvalidFrameAreHandled() {
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 100f,
                maxHz = 3000f,
                maxMissingFrames = 2,
            ),
        )
        val empty = tracker.update(flatFrame(0L), emptyList())
        assertTrue(empty.activeTracks.isEmpty())
        assertTrue(empty.retiredTracks.isEmpty())
        assertTrue(empty.unassignedPeaks.isEmpty())

        val garbage = tracker.update(
            flatFrame(100L),
            listOf(
                SpectrumPeak(1, Float.NaN, -20f),
                SpectrumPeak(2, Float.POSITIVE_INFINITY, -20f),
                SpectrumPeak(3, -500f, -20f),
                SpectrumPeak(4, 5000f, -20f),
                SpectrumPeak(5, 1000f, Float.NaN),
                SpectrumPeak(6, 1000f, Float.NEGATIVE_INFINITY),
                SpectrumPeak(7, 1000f, -200f),
            ),
        )
        assertTrue(garbage.activeTracks.isEmpty())
        assertTrue(garbage.unassignedPeaks.isEmpty())

        val valid = tracker.update(flatFrame(200L), listOf(SpectrumPeak(85, 1000f, -20f)))
        assertEquals(1, valid.activeTracks.size)
        assertEquals(1000f, valid.activeTracks.single().lastFrequencyHz, 0f)
        assertEquals(200L, valid.activeTracks.single().lastTimestampMs)

        // A frame with a non-positive sample rate is ignored entirely: the live
        // track neither matches nor accrues a miss and keeps its last timestamp.
        val ignored = tracker.update(
            flatFrame(300L, sampleRate = 0),
            listOf(SpectrumPeak(85, 1000f, -20f)),
        )
        assertEquals(1, ignored.activeTracks.size)
        val track = ignored.activeTracks.single()
        assertEquals(0, track.missedFrames)
        assertEquals(1, track.matchedFrameCount)
        assertEquals(200L, track.lastTimestampMs)
        assertTrue(ignored.retiredTracks.isEmpty())
    }

    @Test
    fun tracksAtDifferentSampleRate() {
        val rate = 16_000
        val size = 1024
        val frames = framesFor(
            chirp(durationSamples = 8000, startHz = 1500.0, rateHzPerSec = 0.0, sampleRate = rate),
            hop = 256,
            fftSize = size,
            sampleRate = rate,
        )
        assertTrue(frames.size > 20)
        val tracker = PeakTracker(
            PeakTrackerConfig(
                window = window,
                minHz = 500f,
                maxHz = 3000f,
                maxPeaks = 4,
                toleranceBins = 2f,
                maxMissingFrames = 2,
            ),
        )
        var result: PeakTrackerResult? = null
        for (frame in frames) result = tracker.update(frame)

        assertEquals(1, result!!.activeTracks.size)
        val track = result.activeTracks.single()
        assertEquals(frames.size, track.matchedFrameCount)
        assertEquals(1500.0, track.firstFrequencyHz.toDouble(), 3.0)
        assertEquals(1500.0, track.lastFrequencyHz.toDouble(), 3.0)
        assertTrue("drift=${track.driftHzPerSec}", abs(track.driftHzPerSec) < 5f)
        // 16 kHz / 1024: bin 15.625 Hz, von Hann -3 dB width ~22.5 Hz.
        assertTrue("width=${track.widthHz}", track.widthHz.isFinite() && track.widthHz in 10f..50f)
        assertTrue("q=${track.q}", track.q.isFinite() && track.q > 0f)
        assertEquals(track.meanFrequencyHz / track.widthHz, track.q, 0.01f)
        assertEquals(frames.last().timestampMs - frames.first().timestampMs, track.durationMs)
    }

    @Test
    fun nonUniformBandFrameYieldsFiniteWidthInHertz() {
        val freqs = floatArrayOf(
            100f, 125f, 160f, 200f, 250f, 315f, 400f, 500f, 630f, 800f, 1000f, 1250f, 1600f, 2000f,
        )
        val binsDb = FloatArray(freqs.size) { -60f }
        binsDb[3] = -24f
        binsDb[4] = -22f
        binsDb[5] = -20f // peak at 315 Hz
        binsDb[6] = -22f
        binsDb[7] = -24f
        val frame = SpectrumFrame(
            sampleRate = 48_000,
            fftSize = 0,
            binsDb = binsDb,
            timestampMs = 1000L,
            binFrequenciesHz = freqs,
            analysisMode = AnalysisMode.THIRD_OCTAVE,
        )
        val tracker = PeakTracker(
            PeakTrackerConfig(
                window = window,
                minHz = 100f,
                maxHz = 2000f,
                minLevelDb = -120f,
            ),
        )
        val result = tracker.update(frame, listOf(SpectrumPeak(5, 315f, -20f)))
        val track = result.activeTracks.single()
        assertEquals(315f, track.meanFrequencyHz, 0f)
        // The -3 dB crossings fall between 200/250 Hz and 400/500 Hz.
        assertTrue("width=${track.widthHz}", track.widthHz.isFinite() && track.widthHz > 100f)
        assertTrue("width=${track.widthHz}", track.widthHz < 500f)
        assertTrue("q=${track.q}", track.q.isFinite() && track.q > 0f)
        assertEquals(track.meanFrequencyHz / track.widthHz, track.q, 0.001f)
        val sample = track.samples.single()
        assertEquals(sample.widthHz, track.widthHz, 0.0001f)
        assertEquals(1000L, sample.timestampMs)
    }

    @Test
    fun activeTrackCountIsBoundedByMaxActiveTracks() {
        val peaks = listOf(
            peak(500f, -10f),
            peak(1000f, -11f),
            peak(1500f, -12f),
            peak(2000f, -13f),
            peak(2500f, -14f),
        )
        val tracker = PeakTracker(
            PeakTrackerConfig(
                minHz = 100f,
                maxHz = 3000f,
                maxActiveTracks = 3,
                maxMissingFrames = 1,
            ),
        )
        val first = tracker.update(flatFrame(0L), peaks)
        assertEquals(3, first.activeTracks.size)
        assertEquals(2, first.unassignedPeaks.size)
        assertEquals(listOf(1, 2, 3), first.activeTracks.map { it.id })

        val second = tracker.update(flatFrame(100L), peaks)
        assertEquals(3, second.activeTracks.size)
        assertEquals(2, second.unassignedPeaks.size)
        assertTrue(second.activeTracks.all { it.matchedFrameCount == 2 })
        assertEquals(listOf(500f, 1000f, 1500f), second.activeTracks.map { it.lastFrequencyHz })
    }

    @Test
    fun resetDropsTracksAndNeverReusesIds() {
        val tracker = PeakTracker(PeakTrackerConfig(minHz = 100f, maxHz = 3000f))
        tracker.update(flatFrame(0L), listOf(peak(1000f, -20f)))
        assertEquals(1, tracker.activeTracks.size)
        tracker.reset()
        assertTrue(tracker.activeTracks.isEmpty())
        val next = tracker.update(flatFrame(100L), listOf(peak(1000f, -20f)))
        assertEquals(2, next.activeTracks.single().id)
    }

    @Test
    fun invalidConfigurationIsRejected() {
        val invalid = listOf(
            { PeakTrackerConfig(maxMissingFrames = -1) },
            { PeakTrackerConfig(maxActiveTracks = 0) },
            { PeakTrackerConfig(maxSamplesPerTrack = 0) },
            { PeakTrackerConfig(maxPeaks = 0) },
            { PeakTrackerConfig(toleranceBins = 0f) },
            { PeakTrackerConfig(minToleranceHz = -1f) },
            { PeakTrackerConfig(minHz = -5f) },
            { PeakTrackerConfig(minHz = 1000f, maxHz = 500f) },
            { PeakTrackerConfig(maxHz = Float.NaN) },
            { PeakTrackerConfig(levelToleranceDb = -1f) },
            { PeakTrackerConfig(minLevelDb = Float.POSITIVE_INFINITY) },
            { PeakTrackerConfig(maxPredictionHorizonSec = -0.1f) },
        )
        for (create in invalid) {
            var rejected = false
            try {
                create()
            } catch (expected: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("expected IllegalArgumentException", rejected)
        }
        assertFalse(PeakTrackerConfig().maxHz != null)
    }
}
