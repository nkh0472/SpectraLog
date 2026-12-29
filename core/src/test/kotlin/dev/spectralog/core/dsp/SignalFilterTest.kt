package dev.spectralog.core.dsp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class SignalFilterTest {
    private fun sineRmsDb(
        preset: FilterPreset,
        sampleRate: Int,
        frequencyHz: Float,
        seconds: Double = 1.5,
    ): Double = sineRmsDb(preset.create(sampleRate), sampleRate, frequencyHz, seconds)

    private fun sineRmsDb(
        filter: SignalFilter,
        sampleRate: Int,
        frequencyHz: Float,
        seconds: Double = 1.5,
    ): Double {
        val block = FloatArray(1024)
        val skip = (sampleRate * 0.5).toInt()
        val count = (sampleRate * seconds).toInt()
        var sumSq = 0.0
        var measured = 0
        var produced = 0
        while (produced < count) {
            for (i in block.indices) {
                val t = (produced + i).toDouble() / sampleRate
                block[i] = sin(2.0 * PI * frequencyHz * t).toFloat()
            }
            filter.process(block)
            if (produced >= skip) {
                for (v in block) {
                    sumSq += v.toDouble() * v
                    measured++
                }
            }
            produced += block.size
        }
        return 20.0 * log10(sqrt(sumSq / measured).coerceAtLeast(1e-12))
    }

    private fun refDb(frequencyHz: Float, preset: FilterPreset = FilterPreset.NONE): Double =
        sineRmsDb(preset, 48000, frequencyHz)

    private fun measuredGainDb(filter: SignalFilter, sampleRate: Int, frequencyHz: Float): Double {
        val reference = sineRmsDb(FilterPreset.NONE.create(sampleRate), sampleRate, frequencyHz)
        return sineRmsDb(filter, sampleRate, frequencyHz) - reference
    }

    private fun assertDbNear(expected: Double, actual: Float, tolerance: Double = 0.05) {
        assertTrue("expected $expected dB, got $actual dB", abs(actual - expected) < tolerance)
    }

    @Test
    fun notchAttenuatesMainsButPassesAudioBand() {
        val passDb = sineRmsDb(FilterPreset.NOTCH_50, 48000, 1000f)
        val refDb = refDb(1000f)
        assertTrue("1 kHz should pass, got $passDb dB vs $refDb", abs(passDb - refDb) < 0.1)
        val notchDb = sineRmsDb(FilterPreset.NOTCH_50, 48000, 50f)
        assertTrue("50 Hz should be attenuated, got $notchDb dB", notchDb < refDb - 20.0)
    }

    @Test
    fun mainsFilterRemovesHarmonics() {
        val ref = refDb(150f)
        for (freq in floatArrayOf(50f, 100f, 150f, 200f)) {
            val db = sineRmsDb(FilterPreset.MAINS_50, 48000, freq)
            assertTrue("$freq Hz should be attenuated, got $db dB (ref $ref)", db < ref - 15.0)
        }
    }

    @Test
    fun speechBandpassKeepsOneKilohertz() {
        val pass = sineRmsDb(FilterPreset.SPEECH_BAND, 48000, 1000f)
        val ref = refDb(1000f)
        assertTrue("1 kHz passband gain should be near unity, got $pass vs $ref", abs(pass - ref) < 0.5)
        val low = sineRmsDb(FilterPreset.SPEECH_BAND, 48000, 100f)
        assertTrue("100 Hz should be attenuated, got $low", low < ref - 15.0)
    }

    @Test
    fun presetsBuildForAllSupportedSampleRates() {
        for (rate in intArrayOf(8000, 16000, 44100, 48000, 96000)) {
            for (preset in FilterPreset.entries) {
                val chain = preset.create(rate)
                if (preset == FilterPreset.NONE) {
                    assertTrue(chain.isEmpty)
                } else {
                    // LOW_PASS_12K is intentionally a no-op below 24 kHz Nyquist.
                    assertFalse(preset == FilterPreset.DC_BLOCK && chain.isEmpty)
                }
            }
        }
    }

    @Test
    fun rbjResponsesAtAndAwayFromCutoff() {
        val lp = BiquadFilter(BiquadFilter.Type.LOW_PASS, 1000f, 0.70710678f, 48000)
        assertDbNear(-3.0103, lp.magnitudeResponseDb(1000f), 0.05)
        assertDbNear(0.0, lp.magnitudeResponseDb(20f), 0.1)
        assertTrue("10 kHz should be far below cutoff", lp.magnitudeResponseDb(10000f) < -35f)

        val hp = BiquadFilter(BiquadFilter.Type.HIGH_PASS, 1000f, 0.70710678f, 48000)
        assertDbNear(-3.0103, hp.magnitudeResponseDb(1000f), 0.05)
        assertTrue("100 Hz should be far below cutoff", hp.magnitudeResponseDb(100f) < -35f)
        assertDbNear(0.0, hp.magnitudeResponseDb(20000f), 0.1)

        val bp = BiquadFilter(BiquadFilter.Type.BAND_PASS, 1000f, 1f, 48000)
        assertDbNear(0.0, bp.magnitudeResponseDb(1000f), 0.01)
        assertTrue("band-pass should roll off below centre", bp.magnitudeResponseDb(100f) < -15f)
        assertTrue("band-pass should roll off above centre", bp.magnitudeResponseDb(10000f) < -15f)

        val notch = BiquadFilter(BiquadFilter.Type.NOTCH, 1000f, 10f, 48000)
        assertTrue("notch centre should be floored", notch.magnitudeResponseDb(1000f) < -200f)
        assertDbNear(0.0, notch.magnitudeResponseDb(100f), 0.5)
        assertDbNear(0.0, notch.magnitudeResponseDb(10000f), 0.5)
    }

    @Test
    fun responseCurveMatchesMeasuredGainForCustomSections() {
        val rate = 48000
        val specs = listOf(
            BiquadSpec(BiquadFilter.Type.LOW_PASS, 1000f, 0.70710678f),
            BiquadSpec(BiquadFilter.Type.HIGH_PASS, 1000f, 0.70710678f),
            BiquadSpec(BiquadFilter.Type.BAND_PASS, 1000f, 1f),
        )
        for (spec in specs) {
            for (frequency in floatArrayOf(100f, 1000f, 4000f)) {
                val chain = FilterPreset.CUSTOM.create(rate, spec)
                val predicted = chain.magnitudeResponseDb(frequency)
                val measured = measuredGainDb(chain, rate, frequency)
                assertTrue(
                    "${spec.type} at $frequency Hz: predicted $predicted dB, measured $measured dB",
                    abs(predicted - measured) < 0.3,
                )
            }
        }
    }

    @Test
    fun chainResponseIsSumOfSections() {
        val rate = 48000
        val lowPass = BiquadFilter(BiquadFilter.Type.LOW_PASS, 1000f, 0.70710678f, rate)
        val highPass = BiquadFilter(BiquadFilter.Type.HIGH_PASS, 200f, 0.70710678f, rate)
        val chain = FilterChain(listOf(lowPass, highPass))
        val expected = lowPass.magnitudeResponseDb(500f) + highPass.magnitudeResponseDb(500f)
        assertDbNear(expected.toDouble(), chain.magnitudeResponseDb(500f), 0.001)
        assertDbNear(0.0, FilterChain(emptyList()).magnitudeResponseDb(1000f), 0.0001)
    }

    @Test
    fun nonFiniteRequestedFrequencyIsReportedAsNaN() {
        val lp = BiquadFilter(BiquadFilter.Type.LOW_PASS, 1000f, 0.70710678f, 48000)
        assertTrue(lp.magnitudeResponseDb(Float.NaN).isNaN())
        assertTrue(lp.magnitudeResponseDb(Float.POSITIVE_INFINITY).isNaN())
        assertTrue(lp.magnitudeResponseDb(Float.NEGATIVE_INFINITY).isNaN())
    }

    @Test
    fun biquadSpecValidatesEditableLimits() {
        val rate = 48000
        assertTrue(BiquadSpec(BiquadFilter.Type.LOW_PASS, 20f, 0.1f).isValid(rate))
        assertTrue(BiquadSpec(BiquadFilter.Type.NOTCH, 21600f, 30f).isValid(rate))
        assertFalse(BiquadSpec(frequencyHz = 19.9f).isValid(rate))
        assertFalse(BiquadSpec(frequencyHz = 21601f).isValid(rate))
        assertFalse(BiquadSpec(q = 0.09f).isValid(rate))
        assertFalse(BiquadSpec(q = 30.1f).isValid(rate))
        assertFalse(BiquadSpec(frequencyHz = Float.NaN).isValid(rate))
        assertFalse(BiquadSpec(q = Float.POSITIVE_INFINITY).isValid(rate))
        assertFalse(BiquadSpec(frequencyHz = 1000f).isValid(0))
    }

    @Test
    fun biquadSpecSanitizesOutOfRangeValues() {
        val clampedHigh = BiquadSpec(BiquadFilter.Type.HIGH_PASS, 5f, 50f).sanitized(48000)
        assertEquals(20f, clampedHigh.frequencyHz)
        assertEquals(30f, clampedHigh.q)
        assertEquals(BiquadFilter.Type.HIGH_PASS, clampedHigh.type)

        val clampedLow = BiquadSpec(frequencyHz = 50000f, q = 0.01f).sanitized(44100)
        assertDbNear(19845.0, clampedLow.frequencyHz, 0.001)
        assertEquals(0.1f, clampedLow.q)

        val invalid = BiquadSpec(frequencyHz = Float.NaN, q = Float.NaN).sanitized(48000)
        assertEquals(BiquadSpec.DEFAULT_FREQUENCY_HZ, invalid.frequencyHz)
        assertEquals(BiquadSpec.DEFAULT_Q, invalid.q)
        assertEquals(20f, BiquadSpec(frequencyHz = 1000f).sanitized(0).frequencyHz)
    }

    @Test
    fun customPresetBuildsFromSpecAndIsUnfilteredWithoutOne() {
        val rate = 48000
        assertTrue(FilterPreset.CUSTOM.create(rate).isEmpty)
        val spec = BiquadSpec(BiquadFilter.Type.NOTCH, 1000f, 10f)
        val chain = FilterPreset.CUSTOM.create(rate, spec)
        assertFalse(chain.isEmpty)
        assertEquals(1, chain.count)
        assertTrue(chain.magnitudeResponseDb(1000f) < -200f)

        val clamped = FilterPreset.CUSTOM.create(rate, BiquadSpec(BiquadFilter.Type.LOW_PASS, 1f, 0.01f))
        assertEquals(1, clamped.count)
        assertTrue(clamped.magnitudeResponseDb(20f).isFinite())
    }

    @Test
    fun sectionsExposeTheAppliedFilterParameters() {
        val rate = 48000
        val speech = FilterPreset.SPEECH_BAND.create(rate)
        assertEquals(
            listOf(BiquadFilter.Type.HIGH_PASS, BiquadFilter.Type.LOW_PASS),
            speech.sections.map { it.type },
        )
        assertEquals(300f, speech.sections[0].frequencyHz)
        assertEquals(3400f, speech.sections[1].frequencyHz)
        val mains = FilterPreset.MAINS_50.create(rate)
        assertEquals(8, mains.sections.size)
        assertEquals(50f, mains.sections.first().frequencyHz)
        assertEquals(400f, mains.sections.last().frequencyHz)
        assertTrue(mains.sections.all { it.type == BiquadFilter.Type.NOTCH && it.q == 25f })
        assertTrue(FilterPreset.NONE.create(rate).sections.isEmpty())
        // A low-pass above Nyquist is dropped, so the summary must not claim it exists.
        assertTrue(FilterPreset.LOW_PASS_12K.create(16000).sections.isEmpty())
    }
}
