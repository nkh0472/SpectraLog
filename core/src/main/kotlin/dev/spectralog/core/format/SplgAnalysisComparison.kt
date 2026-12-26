package dev.spectralog.core.format

/**
 * One row of a read-only recorded-vs-current analysis comparison.
 *
 * @property field stable row identifier, one of the constants in
 *   [SplgAnalysisComparison].
 * @property recorded value decoded from the SPLG metadata, or null when the
 *   value was not recorded / cannot be known.
 * @property current value that a new capture with the current preferences
 *   would record, or null when the field does not apply to the current mode.
 */
data class SplgAnalysisComparisonRow(
    val field: String,
    val recorded: String?,
    val current: String?,
)

/**
 * Compares the analysis metadata stored in a capture with the analysis
 * metadata the current preferences would produce.
 *
 * This is informational only: it never mutates the capture or any preference.
 * Rows that do not apply to either side (for example FFT size when both sides
 * are band modes) are omitted. Missing recorded values are returned as null so
 * callers can display them as unknown.
 */
object SplgAnalysisComparison {
    const val FIELD_MODE = "mode"
    const val FIELD_FFT_SIZE = "fftSize"
    const val FIELD_WINDOW = "window"
    const val FIELD_HOP = "hop"
    const val FIELD_DC_REMOVAL = "dcRemoval"
    const val FIELD_FILTER_PRESET = "filterPreset"
    const val FIELD_AVERAGING = "averaging"

    private val ALL_FIELDS = listOf(
        FIELD_MODE,
        FIELD_FFT_SIZE,
        FIELD_WINDOW,
        FIELD_HOP,
        FIELD_DC_REMOVAL,
        FIELD_FILTER_PRESET,
        FIELD_AVERAGING,
    )

    private val BAND_FIELDS = listOf(
        FIELD_MODE,
        FIELD_HOP,
        FIELD_FILTER_PRESET,
        FIELD_AVERAGING,
    )

    /**
     * @param recorded metadata decoded from an existing capture, or null when
     *   the file has no analysis metadata.
     * @param current metadata a new capture with the current preferences would
     *   produce, or null when unavailable.
     */
    fun compare(
        recorded: SplgAnalysisMetadata?,
        current: SplgAnalysisMetadata?,
    ): List<SplgAnalysisComparisonRow> {
        val recordedFields = applicableFields(recorded?.mode)
        val currentFields = applicableFields(current?.mode)
        return ALL_FIELDS
            .filter { it in recordedFields || it in currentFields }
            .map { field ->
                SplgAnalysisComparisonRow(
                    field = field,
                    recorded = recordedValue(recorded, field),
                    current = currentValue(current, field),
                )
            }
    }

    private fun applicableFields(mode: String?): List<String> = when {
        mode == null || mode.isEmpty() -> ALL_FIELDS
        SplgAnalysisMetadata.isBandMode(mode) -> BAND_FIELDS
        mode == SplgAnalysisMetadata.MODE_RECORD_ONLY -> listOf(FIELD_MODE)
        else -> ALL_FIELDS
    }

    private fun recordedValue(metadata: SplgAnalysisMetadata?, field: String): String? {
        if (metadata == null) return null
        return when (field) {
            FIELD_MODE -> metadata.mode.ifEmpty { null }
            FIELD_FFT_SIZE -> metadata.fftSize.takeIf { it > 0 }?.toString()
            FIELD_WINDOW -> metadata.window.ifEmpty { null }
            FIELD_HOP -> metadata.hop.takeIf { it > 0 }?.toString()
            FIELD_DC_REMOVAL -> when {
                SplgAnalysisMetadata.isFftMode(metadata.mode) -> metadata.dcRemoval.toString()
                metadata.fftSize > 0 || metadata.window.isNotEmpty() -> metadata.dcRemoval.toString()
                else -> null
            }
            FIELD_FILTER_PRESET -> metadata.filterPreset.ifEmpty { null }
            FIELD_AVERAGING -> metadata.averaging.ifEmpty { null }
            else -> null
        }
    }

    private fun currentValue(metadata: SplgAnalysisMetadata?, field: String): String? {
        if (metadata == null) return null
        val applies = field in applicableFields(metadata.mode)
        if (!applies) return null
        return recordedValue(metadata, field)
    }
}
