package dev.spectralog.core.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplgAnalysisComparisonTest {
    private val fft = SplgAnalysisMetadata(
        mode = SplgAnalysisMetadata.MODE_FFT,
        fftSize = 4096,
        window = "VON_HANN",
        hop = 1200,
        dcRemoval = true,
        filterPreset = "SPEECH_BAND",
        averaging = "POWER_AVERAGE",
    )

    @Test
    fun legacyFileWithoutAnalysisShowsEveryRecordedValueAsUnknown() {
        val rows = SplgAnalysisComparison.compare(null, fft).associateBy { it.field }

        assertEquals(
            listOf(
                SplgAnalysisComparison.FIELD_MODE,
                SplgAnalysisComparison.FIELD_FFT_SIZE,
                SplgAnalysisComparison.FIELD_WINDOW,
                SplgAnalysisComparison.FIELD_HOP,
                SplgAnalysisComparison.FIELD_DC_REMOVAL,
                SplgAnalysisComparison.FIELD_FILTER_PRESET,
                SplgAnalysisComparison.FIELD_AVERAGING,
            ),
            rows.keys.toList(),
        )
        assertTrue(rows.values.all { it.recorded == null })
        assertEquals(fft.mode, rows.getValue(SplgAnalysisComparison.FIELD_MODE).current)
        assertEquals("4096", rows.getValue(SplgAnalysisComparison.FIELD_FFT_SIZE).current)
    }

    @Test
    fun bandModesOmitFftOnlyRows() {
        val recorded = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_THIRD_OCTAVE,
            hop = 1200,
            filterPreset = "SPEECH_BAND",
            averaging = "POWER_AVERAGE",
        )
        val current = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_CQT,
            hop = 1200,
            filterPreset = "NONE",
            averaging = "NONE",
        )

        val rows = SplgAnalysisComparison.compare(recorded, current)

        assertEquals(
            listOf(
                SplgAnalysisComparison.FIELD_MODE,
                SplgAnalysisComparison.FIELD_HOP,
                SplgAnalysisComparison.FIELD_FILTER_PRESET,
                SplgAnalysisComparison.FIELD_AVERAGING,
            ),
            rows.map { it.field },
        )
        assertEquals(SplgAnalysisMetadata.MODE_THIRD_OCTAVE, rows[0].recorded)
        assertEquals(SplgAnalysisMetadata.MODE_CQT, rows[0].current)
        assertEquals("SPEECH_BAND", rows[2].recorded)
        assertEquals("NONE", rows[2].current)
    }

    @Test
    fun recordOnlyWithoutAnalysisHasOnlyTheModeRow() {
        val recorded = SplgAnalysisMetadata(mode = SplgAnalysisMetadata.MODE_RECORD_ONLY, hop = 1200)
        val current = SplgAnalysisMetadata(mode = SplgAnalysisMetadata.MODE_RECORD_ONLY, hop = 1200)

        val rows = SplgAnalysisComparison.compare(recorded, current)

        assertEquals(listOf(SplgAnalysisComparison.FIELD_MODE), rows.map { it.field })
        assertEquals(SplgAnalysisMetadata.MODE_RECORD_ONLY, rows.single().current)
    }

    @Test
    fun sparseRecordOnlyFftKeepsFftRows() {
        val recorded = fft.copy(mode = SplgAnalysisMetadata.MODE_FFT_RECORD_ONLY_SPARSE)

        val rows = SplgAnalysisComparison.compare(recorded, fft).associateBy { it.field }

        assertEquals(
            SplgAnalysisMetadata.MODE_FFT_RECORD_ONLY_SPARSE,
            rows.getValue(SplgAnalysisComparison.FIELD_MODE).recorded,
        )
        assertEquals(
            SplgAnalysisMetadata.MODE_FFT,
            rows.getValue(SplgAnalysisComparison.FIELD_MODE).current,
        )
        assertEquals("4096", rows.getValue(SplgAnalysisComparison.FIELD_FFT_SIZE).recorded)
        assertEquals("true", rows.getValue(SplgAnalysisComparison.FIELD_DC_REMOVAL).recorded)
    }

    @Test
    fun fftRowsCompareValuesAndMissingFieldsAppearAsUnknown() {
        val recorded = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_FFT,
            hop = 1200,
        )

        val rows = SplgAnalysisComparison.compare(recorded, fft).associateBy { it.field }

        assertNull(rows.getValue(SplgAnalysisComparison.FIELD_FFT_SIZE).recorded)
        assertNull(rows.getValue(SplgAnalysisComparison.FIELD_WINDOW).recorded)
        assertNull(rows.getValue(SplgAnalysisComparison.FIELD_FILTER_PRESET).recorded)
        assertNull(rows.getValue(SplgAnalysisComparison.FIELD_AVERAGING).recorded)
        assertEquals("1200", rows.getValue(SplgAnalysisComparison.FIELD_HOP).recorded)
        assertEquals("false", rows.getValue(SplgAnalysisComparison.FIELD_DC_REMOVAL).recorded)
    }

    @Test
    fun recordedFftAgainstCurrentBandMarksCurrentFftRowsNotApplicable() {
        val current = SplgAnalysisMetadata(
            mode = SplgAnalysisMetadata.MODE_THIRD_OCTAVE,
            hop = 2400,
            filterPreset = "NONE",
            averaging = "NONE",
        )

        val rows = SplgAnalysisComparison.compare(fft, current).associateBy { it.field }

        assertEquals("4096", rows.getValue(SplgAnalysisComparison.FIELD_FFT_SIZE).recorded)
        assertNull(rows.getValue(SplgAnalysisComparison.FIELD_FFT_SIZE).current)
        assertEquals("1200", rows.getValue(SplgAnalysisComparison.FIELD_HOP).recorded)
        assertEquals("2400", rows.getValue(SplgAnalysisComparison.FIELD_HOP).current)
    }

    @Test
    fun comparisonDoesNotMutateInputs() {
        val recorded = fft.copy()
        val current = fft.copy(fftSize = 2048)
        val beforeRecorded = recorded.copy()
        val beforeCurrent = current.copy()

        SplgAnalysisComparison.compare(recorded, current)

        assertEquals(beforeRecorded, recorded)
        assertEquals(beforeCurrent, current)
    }

    @Test
    fun unknownLegacyModeKeepsAllCarriedFieldsInsteadOfGuessingApplicability() {
        val legacy = SplgAnalysisMetadata(
            mode = "RTA",
            fftSize = 4096,
            window = "Hann",
            hop = 2048,
            dcRemoval = true,
            filterPreset = "A-weighting",
            averaging = "Exponential",
        )

        val rows = SplgAnalysisComparison.compare(legacy, legacy)

        assertEquals(7, rows.size)
        assertEquals("4096", rows.first { it.field == SplgAnalysisComparison.FIELD_FFT_SIZE }.recorded)
        assertEquals("true", rows.first { it.field == SplgAnalysisComparison.FIELD_DC_REMOVAL }.recorded)
        assertEquals("RTA", rows.first { it.field == SplgAnalysisComparison.FIELD_MODE }.recorded)
    }
}
