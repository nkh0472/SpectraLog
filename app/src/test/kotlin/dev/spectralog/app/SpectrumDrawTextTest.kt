package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SpectrumDrawTextTest {
    @Test
    fun trackFrequencyTextMatchesPeakLabelFormatting() {
        val frequencies = floatArrayOf(
            -1f, 0f, 1f, 20.4f, 99.5f, 440f, 999.4f, 1000f, 1046.502f, 2000f,
            24000f, 48000f, 96000f, 12345.678f, Float.NaN, Float.POSITIVE_INFINITY,
        )
        val sb = StringBuilder(32)
        for (hz in frequencies) {
            sb.setLength(0)
            SpectrumDrawText.appendFrequency(sb, hz)
            assertEquals(PeakLabel.formatFrequency(hz), sb.toString())
        }
    }

    @Test
    fun midiNoteMatchesPeakTrackTextNoteNames() {
        val a4References = floatArrayOf(440f, 442f, 432f, 415f, 0f, Float.NaN, -440f)
        var hz = 20f
        while (hz <= 96000f) {
            for (a4 in a4References) {
                val expected = PeakTrackText.noteName(hz, a4)
                val midi = SpectrumDrawText.midiNote(hz, a4)
                assertEquals("note for $hz Hz at A4=$a4", expected, dev.spectralog.core.dsp.PitchDetector.noteName(midi))
            }
            hz *= 1.07f
        }
    }
}
