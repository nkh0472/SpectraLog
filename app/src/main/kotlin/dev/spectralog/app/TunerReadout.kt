package dev.spectralog.app

import dev.spectralog.core.dsp.PitchResult
import dev.spectralog.core.dsp.PitchStatus
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-JVM formatting for the tuner readout. The localized templates are
 * supplied by the caller so the status handling can be unit-tested without
 * Android. Both templates take three positional string arguments: the note
 * name, the frequency in Hz (one decimal) and the signed cents offset.
 *
 * When [format] is called with `showConfidence = false`, a low-confidence
 * estimate is shown with the normal template and an estimate without computed
 * confidence ([PitchStatus.ESTIMATE]) always uses the normal template: the
 * readout never presents confidence unless the user enabled it.
 */
internal class TunerReadoutFormatter(
    private val okTemplate: String,
    private val lowConfidenceTemplate: String,
    private val notApplicableText: String,
) {
    fun format(pitch: PitchResult, showConfidence: Boolean = true): String = when (pitch.status) {
        PitchStatus.OK, PitchStatus.ESTIMATE -> okText(pitch)
        PitchStatus.LOW_CONFIDENCE -> if (showConfidence) {
            String.format(
                Locale.US,
                lowConfidenceTemplate,
                note(pitch),
                frequency(pitch),
                cents(pitch),
            )
        } else {
            okText(pitch)
        }
        PitchStatus.NOT_APPLICABLE -> notApplicableText
    }

    private fun okText(pitch: PitchResult): String = String.format(
        Locale.US,
        okTemplate,
        note(pitch),
        frequency(pitch),
        cents(pitch),
    )

    private fun note(pitch: PitchResult): String = pitch.noteName ?: "—"

    private fun frequency(pitch: PitchResult): String =
        pitch.frequencyHz?.let { String.format(Locale.US, "%.1f", it) } ?: "—"

    private fun cents(pitch: PitchResult): String =
        pitch.centsOffset?.let { String.format(Locale.US, "%+d", it.roundToInt()) } ?: "—"
}
