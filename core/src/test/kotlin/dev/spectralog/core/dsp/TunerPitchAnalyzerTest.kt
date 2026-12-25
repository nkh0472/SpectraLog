package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic acceptance tests for the dedicated tuner-mode analysis path:
 * decimation to 8-16 kHz, a 5-10 Hz detection cadence and YIN pitch estimates
 * without producing spectrum frames.
 */
class TunerPitchAnalyzerTest {
    private fun sine(
        frequencyHz: Double,
        size: Int,
        rate: Int,
        amplitude: Double = 0.5,
    ): FloatArray {
        val step = 2.0 * PI * frequencyHz / rate
        return FloatArray(size) { (amplitude * sin(step * it)).toFloat() }
    }

    private fun lastResult(
        analyzer: TunerPitchAnalyzer,
        samples: FloatArray,
        chunk: Int,
    ): PitchResult? {
        var last: PitchResult? = null
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(chunk, samples.size - offset)
            analyzer.process(samples, offset, count)?.let { last = it }
            offset += count
        }
        return last
    }

    private fun TunerPitchAnalyzer.process(samples: FloatArray, offset: Int, count: Int): PitchResult? {
        val chunk = FloatArray(count) { samples[offset + it] }
        return process(chunk, count)
    }

    @Test
    fun defaultProfileIsLightweightAndInsideStatedRanges() {
        val profile = TunerPitchProfile()
        assertEquals(12_000, profile.targetSampleRateHz)
        assertEquals(2048, profile.windowSize)
        assertEquals(125, profile.detectionIntervalMs)
        assertEquals(0.5f, profile.okConfidenceThreshold)
        assertTrue(profile.targetSampleRateHz in 8_000..16_000)
        assertTrue("cadence must be 5-10 Hz", 1000 / profile.detectionIntervalMs in 5..10)
    }

    @Test
    fun profileRejectsOutOfRangeValues() {
        val invalid = listOf<() -> TunerPitchProfile>(
            { TunerPitchProfile(targetSampleRateHz = 7000) },
            { TunerPitchProfile(targetSampleRateHz = 20000) },
            { TunerPitchProfile(detectionIntervalMs = 50) },
            { TunerPitchProfile(detectionIntervalMs = 500) },
            { TunerPitchProfile(windowSize = 0) },
            { TunerPitchProfile(okConfidenceThreshold = 1.5f) },
            { TunerPitchProfile(okConfidenceThreshold = Float.NaN) },
        )
        for (build in invalid) {
            assertTrue("expected rejection", runCatching { build() }.isFailure)
        }
    }

    @Test
    fun decimationKeepsAnalysisRateInTunerRange() {
        val cases = listOf(
            48_000 to (4 to 12_000),
            44_100 to (4 to 11_025),
            96_000 to (8 to 12_000),
            8_000 to (1 to 8_000),
        )
        for ((input, expected) in cases) {
            TunerPitchAnalyzer(input).use { analyzer ->
                assertEquals("factor for $input", expected.first, analyzer.decimationFactor)
                assertEquals("rate for $input", expected.second, analyzer.outputSampleRateHz)
                assertTrue(
                    "decimated rate for $input must be 8-16 kHz",
                    analyzer.outputSampleRateHz in 8_000..16_000,
                )
            }
        }
    }

    @Test
    fun processReturnsNullUntilWindowIsFull() {
        val analyzer = TunerPitchAnalyzer(48_000)
        // The first analysis needs windowSize * decimationFactor input samples.
        val beforeFull = analyzer.windowSize * analyzer.decimationFactor - 1
        val signal = sine(440.0, beforeFull, 48_000)
        var offset = 0
        while (offset < signal.size) {
            val count = minOf(960, signal.size - offset)
            val chunk = FloatArray(count) { signal[offset + it] }
            assertNull(analyzer.process(chunk, count))
            offset += count
        }
        analyzer.close()
    }

    @Test
    fun detects440At48kAfterDecimation() {
        TunerPitchAnalyzer(48_000).use { analyzer ->
            val result = lastResult(analyzer, sine(440.0, 48_000, 48_000), 960)
            assertNotNull(result)
            assertEquals(PitchStatus.OK, result!!.status)
            assertTrue("got ${result.frequencyHz}", abs(result.frequencyHz!! - 440f) < 2f)
        }
    }

    @Test
    fun detects1000At44k1() {
        TunerPitchAnalyzer(44_100).use { analyzer ->
            val result = lastResult(analyzer, sine(1000.0, 44_100, 44_100), 882)
            assertNotNull(result)
            assertEquals(PitchStatus.OK, result!!.status)
            assertTrue("got ${result.frequencyHz}", abs(result.frequencyHz!! - 1000f) < 5f)
        }
    }

    @Test
    fun detects440At96k() {
        TunerPitchAnalyzer(96_000).use { analyzer ->
            val result = lastResult(analyzer, sine(440.0, 96_000, 96_000), 1920)
            assertNotNull(result)
            assertEquals(PitchStatus.OK, result!!.status)
            assertTrue("got ${result.frequencyHz}", abs(result.frequencyHz!! - 440f) < 2f)
        }
    }

    @Test
    fun detects440At8k() {
        TunerPitchAnalyzer(8_000).use { analyzer ->
            val result = lastResult(analyzer, sine(440.0, 8_000, 8_000), 160)
            assertNotNull(result)
            assertEquals(PitchStatus.OK, result!!.status)
            assertTrue("got ${result.frequencyHz}", abs(result.frequencyHz!! - 440f) < 2f)
        }
    }

    @Test
    fun silenceReportsNotApplicableInsteadOfAFalseNote() {
        TunerPitchAnalyzer(48_000).use { analyzer ->
            val result = lastResult(analyzer, FloatArray(48_000), 960)
            assertNotNull(result)
            assertEquals(PitchStatus.NOT_APPLICABLE, result!!.status)
            assertNull(result.frequencyHz)
        }
    }

    @Test
    fun detectionRateIsBetweenFiveAndTenPerSecond() {
        TunerPitchAnalyzer(48_000).use { analyzer ->
            val signal = sine(440.0, 48_000, 48_000)
            var results = 0
            var offset = 0
            while (offset < signal.size) {
                val count = minOf(960, signal.size - offset)
                val chunk = FloatArray(count) { signal[offset + it] }
                if (analyzer.process(chunk, count) != null) results++
                offset += count
            }
            // First window completes at 2048 decimated samples, then every 1500.
            assertTrue("got $results detections in 1 s", results in 5..10)
        }
    }

    @Test
    fun nonFiniteInputDoesNotPoisonFilterState() {
        TunerPitchAnalyzer(48_000).use { analyzer ->
            val bad = FloatArray(2000) { Float.NaN }
            analyzer.process(bad, bad.size)
            val result = lastResult(analyzer, sine(440.0, 24_000, 48_000), 960)
            assertNotNull(result)
            assertEquals(PitchStatus.OK, result!!.status)
            assertTrue("got ${result.frequencyHz}", abs(result.frequencyHz!! - 440f) < 2f)
        }
    }

    @Test
    fun confidenceThresholdReclassifiesDetections() {
        TunerPitchAnalyzer(48_000, TunerPitchProfile(okConfidenceThreshold = 1f)).use { analyzer ->
            val result = lastResult(analyzer, sine(440.0, 48_000, 48_000), 960)
            assertNotNull(result)
            // A threshold of 1.0 can only report OK when the detector's own
            // confidence reaches 1.0; otherwise it must be downgraded.
            val expected = if (result!!.confidence >= 1f) {
                PitchStatus.OK
            } else {
                PitchStatus.LOW_CONFIDENCE
            }
            assertEquals(expected, result.status)
            assertTrue(abs(result.frequencyHz!! - 440f) < 2f)
        }
    }
}
