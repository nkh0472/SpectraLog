package dev.spectralog.app

import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class TunerReadoutFormatterTest {
    private val formatter = TunerReadoutFormatter(
        okTemplate = "Tuner: %1\$s · %2\$s Hz · %3\$s cents",
        lowConfidenceTemplate = "Tuner: low confidence · estimate %1\$s · %2\$s Hz · %3\$s cents",
        notApplicableText = "Tuner: not applicable",
    )

    @Test
    fun okShowsNoteFrequencyAndSignedCents() {
        val pitch = PitchResult(
            frequencyHz = 440f,
            confidence = 0.95f,
            status = PitchStatus.OK,
        )
        assertEquals("Tuner: A4 · 440.0 Hz · +0 cents", formatter.format(pitch))
    }

    @Test
    fun okRoundsFrequencyToOneDecimalAndCentsToInteger() {
        // A4 + 12.3 cents: frequency 440 * 2^(12.3/1200) ≈ 443.137 Hz.
        val pitch = PitchResult(443.137f, 0.8f, PitchStatus.OK)
        assertEquals("Tuner: A4 · 443.1 Hz · +12 cents", formatter.format(pitch))
    }

    @Test
    fun okShowsNegativeCents() {
        // A4 - 30 cents: frequency 440 * 2^(1/40) ≈ 432.437 Hz.
        val pitch = PitchResult(432.437f, 0.8f, PitchStatus.OK)
        assertEquals("Tuner: A4 · 432.4 Hz · -30 cents", formatter.format(pitch))
    }

    @Test
    fun lowConfidenceSaysSoAndStillShowsTheEstimate() {
        val pitch = PitchResult(443.137f, 0.3f, PitchStatus.LOW_CONFIDENCE)
        assertEquals(
            "Tuner: low confidence · estimate A4 · 443.1 Hz · +12 cents",
            formatter.format(pitch),
        )
    }

    @Test
    fun lowConfidenceIsHiddenWhenConfidenceDisplayIsOff() {
        val pitch = PitchResult(443.137f, 0.3f, PitchStatus.LOW_CONFIDENCE)
        assertEquals(
            "Tuner: A4 · 443.1 Hz · +12 cents",
            formatter.format(pitch, showConfidence = false),
        )
    }

    @Test
    fun estimateWithoutComputedConfidenceUsesNormalTemplate() {
        val pitch = PitchResult(443.137f, 0f, PitchStatus.ESTIMATE)
        assertEquals("Tuner: A4 · 443.1 Hz · +12 cents", formatter.format(pitch))
        assertEquals(
            "Tuner: A4 · 443.1 Hz · +12 cents",
            formatter.format(pitch, showConfidence = false),
        )
    }

    @Test
    fun notApplicableIgnoresMissingEstimate() {
        assertEquals("Tuner: not applicable", formatter.format(PitchResult.NOT_APPLICABLE))
    }

    @Test
    fun numericFormattingIgnoresSystemLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val pitch = PitchResult(443.137f, 0.8f, PitchStatus.OK)
            assertEquals("Tuner: A4 · 443.1 Hz · +12 cents", formatter.format(pitch))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
