package dev.spectralog.core.dsp

import org.junit.Assert.assertFalse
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
    ): Double {
        val filter = preset.create(sampleRate)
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
}
