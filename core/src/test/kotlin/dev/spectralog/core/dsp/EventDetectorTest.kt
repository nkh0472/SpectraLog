package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tests for [EventDetector].
 *
 * Assumptions (synthesized signals):
 * - Sample rate is 48 kHz and the default analysis is 1024-sample frames with
 *   a 256-sample hop (5.33 ms), so a 10 ms event spans several frames and is
 *   smeared by the ~21 ms window. Event-time tolerance is therefore a few tens
 *   of milliseconds; duration tolerances are set from the window length rather
 *   than from the physical burst length.
 * - "Clicks" are short broadband tone bursts (24 incommensurate tones inside a
 *   chosen band, abrupt onset) added to weak Gaussian noise. The noise floor is
 *   low enough that a burst raises its band by tens of dB.
 * - Synthetic spectrum frames use uniform bins at a constant dB level; a
 *   raised frame therefore has a known flux and band-level rise.
 */
class EventDetectorTest {

    @Test
    fun clickInQuietNoiseIsDetectedWithTimeBandAndDuration() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.0005, seed = 11L)
        addBurst(
            samples,
            SAMPLE_RATE,
            startMs = 500.0,
            durationMs = 10.0,
            lowHz = 2300.0,
            highHz = 3700.0,
            amplitude = 0.3,
            seed = 7L,
        )
        val config = EventDetectorConfig(bandEdgesHz = CUSTOM_BANDS)
        val events = EventDetector.detect(samples, SAMPLE_RATE, config)

        assertEquals("exactly one event expected, got $events", 1, events.size)
        val event = events.single()
        assertTrue(
            "event time should track the 500 ms burst, was ${event.timeMs}",
            event.timeMs in 495L..540L,
        )
        assertEquals("event should be reported in the burst band", 2000f, event.lowHz, 1f)
        assertEquals("event should be reported in the burst band", 4000f, event.highHz, 1f)
        assertTrue(
            "duration should cover the smeared burst, was ${event.durationMs}",
            event.durationMs in 10L..80L,
        )
        assertTrue(EventTrigger.SPECTRAL_FLUX in event.triggers)
        assertTrue(EventTrigger.CREST_FACTOR in event.triggers)
        assertNotNull("sample input reports a crest factor", event.peakCrestFactor)
        assertTrue("peak level is finite", event.levelDbfs.isFinite())
    }

    @Test
    fun twoBroadbandClicksAreReportedSeparatelyWithWideBand() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.0005, seed = 21L)
        addBurst(samples, SAMPLE_RATE, 300.0, 2.0, 300.0, 10_000.0, 0.5, seed = 3L)
        addBurst(samples, SAMPLE_RATE, 700.0, 2.0, 300.0, 10_000.0, 0.5, seed = 5L)
        val events = EventDetector.detect(samples, SAMPLE_RATE)

        assertEquals("two separate clicks at 300 ms and 700 ms, got $events", 2, events.size)
        assertTrue(events[0].timeMs in 295L..330L)
        assertTrue(events[1].timeMs in 695L..730L)
        for (event in events) {
            assertTrue(
                "a broadband click should report a wide band covering the burst, was ${event.lowHz}..${event.highHz}",
                event.lowHz <= 400f && event.highHz >= 8000f,
            )
        }
    }

    @Test
    fun defaultThirdOctaveBandsBracketABandLimitedBurst() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.0005, seed = 61L)
        addBurst(samples, SAMPLE_RATE, 500.0, 10.0, 2300.0, 3700.0, 0.3, seed = 19L)
        val events = EventDetector.detect(samples, SAMPLE_RATE)

        assertEquals("one event expected, got $events", 1, events.size)
        val event = events.single()
        assertTrue("low band edge ${event.lowHz} should reach the burst", event.lowHz <= 2500f)
        assertTrue("high band edge ${event.highHz} should reach the burst", event.highHz >= 3500f)
        assertTrue("reported band lies inside the analysis band", event.lowHz >= 40f)
    }

    @Test
    fun steadyToneDoesNotTriggerDefaultConfig() {
        val samples = sine(SAMPLE_RATE, SAMPLE_RATE, 1000.0, 0.5)
        val events = EventDetector.detect(samples, SAMPLE_RATE)
        assertTrue("steady tone must not produce events, got $events", events.isEmpty())
    }

    @Test
    fun steadyWhiteNoiseDoesNotTriggerDefaultConfig() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.05, seed = 3L)
        val events = EventDetector.detect(samples, SAMPLE_RATE)
        assertTrue("steady white noise must not produce events, got $events", events.isEmpty())
    }

    @Test
    fun levelTriggerCanBeEnabledAndDisabled() {
        val samples = sine(SAMPLE_RATE, SAMPLE_RATE, 1000.0, 0.5)
        val levelOnly = EventDetectorConfig(
            enabledTriggers = setOf(EventTrigger.LEVEL),
            levelThresholdDbfs = -20f,
            minTriggerFrames = 2,
        )
        val events = EventDetector.detect(samples, SAMPLE_RATE, levelOnly)
        assertEquals("LEVEL enabled should fire on the steady tone", 1, events.size)
        assertEquals(setOf(EventTrigger.LEVEL), events.single().triggers)
        assertTrue("full-scale 1 kHz tone at amplitude 0.5 is about -9 dBFS", events.single().levelDbfs > -12f)

        val raisedThreshold = EventDetector.detect(samples, SAMPLE_RATE, levelOnly.copy(levelThresholdDbfs = 0f))
        assertTrue("threshold above the tone level must suppress it, got $raisedThreshold", raisedThreshold.isEmpty())

        val defaultConfig = EventDetector.detect(samples, SAMPLE_RATE)
        assertTrue("LEVEL is disabled by default, got $defaultConfig", defaultConfig.isEmpty())
    }

    @Test
    fun triggerSelectionControlsWhichCriteriaCanFire() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.0005, seed = 31L)
        addBurst(samples, SAMPLE_RATE, 500.0, 10.0, 2300.0, 3700.0, 0.3, seed = 9L)
        val base = EventDetectorConfig(bandEdgesHz = CUSTOM_BANDS)

        val fluxOnly = EventDetector.detect(
            samples,
            SAMPLE_RATE,
            base.copy(enabledTriggers = setOf(EventTrigger.SPECTRAL_FLUX)),
        )
        assertEquals("flux alone catches the click, got $fluxOnly", 1, fluxOnly.size)
        assertEquals(setOf(EventTrigger.SPECTRAL_FLUX), fluxOnly.single().triggers)

        val crestOnly = EventDetector.detect(
            samples,
            SAMPLE_RATE,
            base.copy(enabledTriggers = setOf(EventTrigger.CREST_FACTOR)),
        )
        assertEquals("crest alone catches the click, got $crestOnly", 1, crestOnly.size)
        assertEquals(setOf(EventTrigger.CREST_FACTOR), crestOnly.single().triggers)

        val rateOnly = EventDetector.detect(
            samples,
            SAMPLE_RATE,
            base.copy(
                enabledTriggers = setOf(EventTrigger.BAND_ENERGY_RATE),
                minTriggerFrames = 1,
            ),
        )
        assertEquals("band-energy rate alone catches the click, got $rateOnly", 1, rateOnly.size)
        assertEquals(setOf(EventTrigger.BAND_ENERGY_RATE), rateOnly.single().triggers)

        val allTooHigh = EventDetector.detect(
            samples,
            SAMPLE_RATE,
            base.copy(
                fluxThreshold = 1e6f,
                crestThreshold = 1e6f,
                bandEnergyRateThresholdDbPerSec = 1e9f,
            ),
        )
        assertTrue("thresholds above every feature must suppress the click, got $allTooHigh", allTooHigh.isEmpty())
    }

    @Test
    fun frameModeCannotUseCrestFactor() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.0005, seed = 32L)
        addBurst(samples, SAMPLE_RATE, 500.0, 10.0, 2300.0, 3700.0, 0.3, seed = 10L)
        val frames = analyzeFrames(samples)
        val crestOnly = EventDetector.detect(
            frames,
            EventDetectorConfig(
                bandEdgesHz = CUSTOM_BANDS,
                enabledTriggers = setOf(EventTrigger.CREST_FACTOR),
            ),
        )
        assertTrue("frames carry no time-domain crest factor, got $crestOnly", crestOnly.isEmpty())

        val fluxOnly = EventDetector.detect(
            frames,
            EventDetectorConfig(
                bandEdgesHz = CUSTOM_BANDS,
                enabledTriggers = setOf(EventTrigger.SPECTRAL_FLUX),
            ),
        )
        assertEquals("frame flux detects the same click, got $fluxOnly", 1, fluxOnly.size)
        assertEquals(setOf(EventTrigger.SPECTRAL_FLUX), fluxOnly.single().triggers)
        assertNull("frame input reports no crest factor", fluxOnly.single().peakCrestFactor)
    }

    @Test
    fun frameInputDetectsTheSameClickAsSampleInput() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.0005, seed = 41L)
        addBurst(samples, SAMPLE_RATE, 500.0, 10.0, 2300.0, 3700.0, 0.3, seed = 13L)
        val frames = analyzeFrames(samples)
        val config = EventDetectorConfig(
            bandEdgesHz = CUSTOM_BANDS,
            enabledTriggers = setOf(EventTrigger.SPECTRAL_FLUX, EventTrigger.BAND_ENERGY_RATE),
        )

        val fromSamples = EventDetector.detect(samples, SAMPLE_RATE, config)
        val fromFrames = EventDetector.detect(frames, config)

        assertEquals(1, fromSamples.size)
        assertEquals(1, fromFrames.size)
        val a = fromSamples.single()
        val b = fromFrames.single()
        assertEquals("same window-end timestamps", a.timeMs, b.timeMs)
        assertTrue(
            "durations agree within one rounded hop, ${a.durationMs} vs ${b.durationMs}",
            abs(a.durationMs - b.durationMs) <= 1L,
        )
        assertEquals(a.lowHz, b.lowHz, 1e-3f)
        assertEquals(a.highHz, b.highHz, 1e-3f)
        assertEquals(a.levelDbfs, b.levelDbfs, 1e-3f)
        assertEquals(a.peakFlux, b.peakFlux, 1e-3f)
        assertNotNull(a.peakCrestFactor)
        assertNull(b.peakCrestFactor)
    }

    @Test
    fun emptyAndShortInputsReturnNoEvents() {
        assertTrue(EventDetector.detect(FloatArray(0), SAMPLE_RATE).isEmpty())
        assertTrue(EventDetector.detect(emptyList(), EventDetectorConfig()).isEmpty())

        val shortBlock = gaussianNoise(1024 - 1, 0.05, seed = 51L)
        assertTrue("shorter than one frame", EventDetector.detect(shortBlock, SAMPLE_RATE).isEmpty())

        val nonPositiveRate = EventDetector.detect(gaussianNoise(4096, 0.05, seed = 52L), 0)
        assertTrue("non-positive sample rate", nonPositiveRate.isEmpty())
        assertTrue(EventDetector.detect(gaussianNoise(4096, 0.05, seed = 53L), -1).isEmpty())

        // Exactly one frame of noise: no flux or rate is defined, crest is noise-like.
        val oneFrame = gaussianNoise(1024, 0.05, seed = 54L)
        assertTrue("single frame of noise", EventDetector.detect(oneFrame, SAMPLE_RATE).isEmpty())

        // A single uniform frame cannot produce a group of two active frames.
        val singleFrame = listOf(uniformFrame(0L, -60f))
        assertTrue(EventDetector.detect(singleFrame, EventDetectorConfig()).isEmpty())

        // A frame with fftSize 1 is not analyzable and must be ignored.
        val tooSmall = listOf(
            SpectrumFrame(sampleRate = SAMPLE_RATE, fftSize = 1, binsDb = floatArrayOf(-60f), timestampMs = 0L),
        )
        assertTrue(EventDetector.detect(tooSmall, EventDetectorConfig()).isEmpty())
    }

    @Test
    fun nonFiniteInputIsTreatedSafely() {
        val samples = gaussianNoise(SAMPLE_RATE, 0.0005, seed = 55L)
        addBurst(samples, SAMPLE_RATE, 500.0, 10.0, 2300.0, 3700.0, 0.3, seed = 15L)
        val clean = samples.copyOf()
        samples[12_345] = Float.NaN
        samples[23_456] = Float.POSITIVE_INFINITY
        samples[34_567] = Float.NEGATIVE_INFINITY
        val config = EventDetectorConfig(bandEdgesHz = CUSTOM_BANDS)

        val events = EventDetector.detect(samples, SAMPLE_RATE, config)
        val cleanEvents = EventDetector.detect(clean, SAMPLE_RATE, config)
        assertTrue("click should still be detected, got $events", events.isNotEmpty())
        assertEquals(cleanEvents.size, events.size)
        assertEquals(cleanEvents.first().timeMs, events.first().timeMs)

        // Non-finite bins in a background frame and an all-NaN frame must not
        // crash the detector; the click later in the sequence is still found.
        val frames = analyzeFrames(clean)
        frames[5].binsDb[100] = Float.NaN
        for (i in frames[7].binsDb.indices) frames[7].binsDb[i] = Float.NaN
        val frameEvents = EventDetector.detect(
            frames,
            EventDetectorConfig(bandEdgesHz = CUSTOM_BANDS),
        )
        assertTrue("click should survive non-finite bins, got $frameEvents", frameEvents.isNotEmpty())
        assertTrue(
            "click timing should not move much, was ${frameEvents.first().timeMs}",
            frameEvents.first().timeMs in 495L..560L,
        )
    }

    @Test
    fun isolatedOutlierFrameIsRejectedByDefaultAndKeptWhenMinimumIsOne() {
        val frames = (0 until 60).map { i ->
            uniformFrame(i * 5L, if (i == 30) -30f else -60f)
        }
        val defaultConfig = EventDetectorConfig()
        assertTrue(
            "a single raised frame is an outlier and must be rejected, got ${EventDetector.detect(frames, defaultConfig)}",
            EventDetector.detect(frames, defaultConfig).isEmpty(),
        )

        val single = EventDetector.detect(frames, defaultConfig.copy(minTriggerFrames = 1))
        assertEquals(1, single.size)
        assertEquals(30 * 5L, single.single().timeMs)
        assertEquals(5L, single.single().durationMs)
        assertTrue(EventTrigger.SPECTRAL_FLUX in single.single().triggers)
    }

    @Test
    fun holdExtensionCoversTrailingElevatedFramesWithinCap() {
        val frames = (0 until 60).map { i ->
            val levelDb = when (i) {
                in 20..24 -> -30f
                in 25..39 -> -45f
                else -> -60f
            }
            uniformFrame(i * 5L, levelDb)
        }
        val base = EventDetectorConfig(
            enabledTriggers = setOf(EventTrigger.SPECTRAL_FLUX),
            minTriggerFrames = 1,
        )
        val held = EventDetector.detect(frames, base)
        assertEquals(1, held.size)
        assertEquals(20 * 5L, held.single().timeMs)
        // frames 20..39 are covered (last elevated frame 39), plus one hop
        assertEquals(20 * 5L, held.single().durationMs)

        val capped = EventDetector.detect(frames, base.copy(holdMaxMs = 10L))
        assertEquals(
            "hold is capped at 10 ms past the last active frame, so frames 21 and 22 are held",
            3 * 5L,
            capped.single().durationMs,
        )

        val noHold = EventDetector.detect(frames, base.copy(holdMaxMs = 0L))
        assertEquals("hold disabled reports only the active frame", 5L, noHold.single().durationMs)

        val highMargin = EventDetector.detect(frames, base.copy(holdMarginDb = 100f))
        assertEquals(
            "margin above the trailing level suppresses hold",
            5L,
            highMargin.single().durationMs,
        )
    }

    @Test
    fun activeFramesSeparatedByAGapAreMergedOnlyWithinMergeGapFrames() {
        val frames = (0 until 30).map { i ->
            uniformFrame(i * 5L, if (i == 10 || i == 12) -30f else -60f)
        }
        val base = EventDetectorConfig(
            enabledTriggers = setOf(EventTrigger.SPECTRAL_FLUX, EventTrigger.BAND_ENERGY_RATE),
            minTriggerFrames = 1,
            holdMaxMs = 0L,
        )

        val merged = EventDetector.detect(frames, base)
        assertEquals("one gap frame bridges the two active frames", 1, merged.size)
        assertEquals(10 * 5L, merged.single().timeMs)
        assertEquals(15L, merged.single().durationMs)

        val separate = EventDetector.detect(frames, base.copy(mergeGapFrames = 0))
        assertEquals("without gap bridging the frames are separate events", 2, separate.size)
        assertEquals(10 * 5L, separate[0].timeMs)
        assertEquals(12 * 5L, separate[1].timeMs)
        assertEquals(5L, separate[0].durationMs)
        assertEquals(5L, separate[1].durationMs)
    }

    @Test
    fun multipleEnabledTriggersCanBeCombinedOnOneFrame() {
        val levels = FloatArray(40) { -60f }
        levels[20] = -40f
        levels[21] = -30f
        levels[22] = -30f
        val frames = levels.mapIndexed { i, db -> uniformFrame(i * 5L, db) }
        val base = EventDetectorConfig(
            enabledTriggers = setOf(EventTrigger.LEVEL, EventTrigger.SPECTRAL_FLUX),
            minTriggerFrames = 1,
            levelThresholdDbfs = -20f,
            holdMaxMs = 0L,
        )

        val either = EventDetector.detect(frames, base)
        assertEquals(1, either.size)
        assertEquals(20 * 5L, either.single().timeMs)
        assertEquals("frames 20..22 satisfy LEVEL or FLUX", 15L, either.single().durationMs)
        assertEquals(setOf(EventTrigger.LEVEL, EventTrigger.SPECTRAL_FLUX), either.single().triggers)

        val both = EventDetector.detect(frames, base.copy(minTriggersPerFrame = 2))
        assertEquals(1, both.size)
        assertEquals("frame 22 has only LEVEL, so it is inactive", 10L, both.single().durationMs)
    }

    @Test
    fun invalidConfigurationIsRejected() {
        assertInvalid { EventDetectorConfig(fftSize = 1) }
        assertInvalid { EventDetectorConfig(hopSize = 0) }
        assertInvalid { EventDetectorConfig(fftSize = 1024, hopSize = 1025) }
        assertInvalid { EventDetectorConfig(minHz = -1f) }
        assertInvalid { EventDetectorConfig(minHz = 40f, maxHz = 40f) }
        assertInvalid { EventDetectorConfig(enabledTriggers = emptySet()) }
        assertInvalid { EventDetectorConfig(minTriggersPerFrame = 0) }
        assertInvalid {
            EventDetectorConfig(
                enabledTriggers = setOf(EventTrigger.SPECTRAL_FLUX),
                minTriggersPerFrame = 2,
            )
        }
        assertInvalid { EventDetectorConfig(fluxThreshold = -0.1f) }
        assertInvalid { EventDetectorConfig(crestThreshold = 0f) }
        assertInvalid { EventDetectorConfig(bandEnergyRateThresholdDbPerSec = -1f) }
        assertInvalid { EventDetectorConfig(bandSpreadDb = -1f) }
        assertInvalid { EventDetectorConfig(minTriggerFrames = 0) }
        assertInvalid { EventDetectorConfig(mergeGapFrames = -1) }
        assertInvalid { EventDetectorConfig(holdMarginDb = -1f) }
        assertInvalid { EventDetectorConfig(holdMaxMs = -1L) }
        assertInvalid { EventDetectorConfig(minDurationMs = -1L) }
        assertInvalid { EventDetectorConfig(bandEdgesHz = listOf(1000f)) }
        assertInvalid { EventDetectorConfig(bandEdgesHz = listOf(1000f, 500f)) }
        assertInvalid { EventDetectorConfig(bandEdgesHz = listOf(0f, Float.NaN)) }
    }

    // ---------------------------------------------------------------- helpers

    private fun assertInvalid(block: () -> Unit) {
        val error = try {
            block()
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertNotNull("expected IllegalArgumentException", error)
    }

    private fun gaussianNoise(size: Int, sigma: Double, seed: Long): FloatArray {
        val random = Random(seed)
        return FloatArray(size) { (random.nextGaussian() * sigma).toFloat() }
    }

    private fun sine(size: Int, sampleRate: Int, freqHz: Double, amplitude: Double): FloatArray =
        FloatArray(size) { (amplitude * sin(2.0 * PI * freqHz * it / sampleRate)).toFloat() }

    /**
     * Adds an abruptly starting burst of 24 tones spanning [lowHz, highHz]
     * log-uniformly with a flat power per hertz (per-tone amplitude grows with
     * the square root of frequency). The burst therefore raises a third-octave
     * band by roughly the same dB as the background white noise does, which
     * makes it read as a broadband click in band-rise terms. `amplitude` is
     * the sum of the tone amplitudes, i.e. the peak possible value.
     */
    private fun addBurst(
        samples: FloatArray,
        sampleRate: Int,
        startMs: Double,
        durationMs: Double,
        lowHz: Double,
        highHz: Double,
        amplitude: Double,
        seed: Long,
    ) {
        val random = Random(seed)
        val toneCount = 24
        val frequencies = DoubleArray(toneCount) {
            lowHz * (highHz / lowHz).pow((it + 0.5) / toneCount)
        }
        val phases = DoubleArray(toneCount) { random.nextDouble() * 2.0 * PI }
        val weights = DoubleArray(toneCount) { sqrt(frequencies[it]) }
        val weightSum = weights.sum()
        val perTone = DoubleArray(toneCount) { amplitude * weights[it] / weightSum }
        val start = (startMs * sampleRate / 1000.0).roundToInt()
        val length = (durationMs * sampleRate / 1000.0).roundToInt()
        for (n in 0 until length) {
            val index = start + n
            if (index !in samples.indices) continue
            val t = n.toDouble() / sampleRate
            var value = 0.0
            for (k in 0 until toneCount) {
                value += perTone[k] * sin(2.0 * PI * frequencies[k] * t + phases[k])
            }
            samples[index] += value.toFloat()
        }
    }

    /** Synthesizes the same frames the sample-array entry point analyzes. */
    private fun analyzeFrames(samples: FloatArray): List<SpectrumFrame> {
        val frames = ArrayList<SpectrumFrame>()
        SpectrumAnalyzer(SAMPLE_RATE, 1024, WindowFunction.VON_HANN, subtractDc = true).use { analyzer ->
            var start = 0
            while (start + 1024 <= samples.size) {
                val block = FloatArray(1024) { i -> samples[start + i] }
                val timestamp = ((start + 1024) * 1000.0 / SAMPLE_RATE).roundToLong()
                frames.add(analyzer.analyze(block, timestamp))
                start += 256
            }
        }
        return frames
    }

    /** A uniform-FFT frame with every bin at [levelDb]. */
    private fun uniformFrame(timestampMs: Long, levelDb: Float): SpectrumFrame =
        SpectrumFrame(
            sampleRate = SAMPLE_RATE,
            fftSize = 1024,
            binsDb = FloatArray(1024) { levelDb },
            timestampMs = timestampMs,
        )

    private companion object {
        const val SAMPLE_RATE = 48_000
        val CUSTOM_BANDS = listOf(500f, 2000f, 4000f, 8000f)
    }
}
