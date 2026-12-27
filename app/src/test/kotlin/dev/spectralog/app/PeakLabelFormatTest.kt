package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

class PeakLabelFormatTest {
    @Test
    fun formatMatchesTheOriginalFormatterOutput() {
        val frequencies = floatArrayOf(
            0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 20f, 440f, 999.4f, 999.5f,
            999.9f, 1000f, 12500f, 24000f,
        )
        val levels = floatArrayOf(
            Float.NaN, Float.POSITIVE_INFINITY, -0.04f, -0.05f, -12.3f, -100f, 0f, -0f, 0.05f,
        )
        for (frequency in frequencies) {
            for (level in levels) {
                assertEquals(legacy(frequency, level), PeakLabel.format(frequency, level))
                assertEquals(legacyFrequency(frequency), PeakLabel.formatFrequency(frequency))
                assertEquals(legacyLevel(level), PeakLabel.formatLevel(level))
            }
        }
    }

    @Test
    fun writeToProducesExactlyTheFormattedLabel() {
        val frequencies = floatArrayOf(0f, 440f, 1000f, 12500f, 24000f, Float.NaN)
        val levels = floatArrayOf(Float.NaN, -12.3f, -100f, 0f)
        val out = CharArray(64)
        for (frequency in frequencies) {
            for (level in levels) {
                val text = PeakLabel.format(frequency, level)
                val written = PeakLabel.writeTo(frequency, level, out, 0, out.size)
                assertEquals(text.length, written)
                assertEquals(text, String(out, 0, written))
            }
        }
    }

    @Test
    fun writeToReportsOverflowInsteadOfTruncating() {
        val out = CharArray(4)
        assertEquals(-1, PeakLabel.writeTo(1000f, -12.3f, out, 0, out.size))
    }

    @Test
    fun writeToSupportsOffsetsAndRandomValues() {
        val random = Random(7)
        val out = CharArray(128)
        val offset = 10
        repeat(500) {
            val frequency = random.nextFloat() * 24000f
            val level = -random.nextFloat() * 140f
            val expected = legacy(frequency, level)
            val written = PeakLabel.writeTo(frequency, level, out, offset, 40)
            assertTrue(written > 0)
            assertEquals(expected, String(out, offset, written))
        }
    }

    private fun legacyFrequency(frequencyHz: Float): String = when {
        !frequencyHz.isFinite() || frequencyHz <= 0f -> "—"
        frequencyHz >= 1000f -> String.format(Locale.US, "%.2f kHz", frequencyHz / 1000f)
        else -> String.format(Locale.US, "%.0f Hz", frequencyHz)
    }

    private fun legacyLevel(db: Float): String =
        if (!db.isFinite()) "—" else String.format(Locale.US, "%.1f dB", db)

    private fun legacy(frequencyHz: Float, db: Float): String =
        "${legacyFrequency(frequencyHz)} ${legacyLevel(db)}"
}
