package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BaselineCompatibility
import dev.spectralog.core.dsp.BaselineSnapshot
import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.SpectrumPeak
import java.util.Locale
import kotlin.math.abs

/** Where the copied frequency and level come from inside one frame. */
enum class ReadingSource { CURSOR, INTERPOLATED_PEAK }

/** Whether the copied level is absolute or the current − baseline difference. */
enum class ReadingBasis { ABSOLUTE, BASELINE_DIFFERENCE }

/**
 * One inspection reading taken from exactly one [SpectrumFrame].
 *
 * [frequencyHz] is the cursor frequency for [ReadingSource.CURSOR] and the
 * interpolated peak frequency for [ReadingSource.INTERPOLATED_PEAK]. The unit
 * is the spectrum level unit the screen prints ("dB").
 */
data class SpectrumReading(
    val source: ReadingSource,
    val basis: ReadingBasis,
    val frequencyHz: Float,
    val levelDb: Float,
    val unit: String,
    val mode: AnalysisMode,
)

/**
 * Readings captured from one frame snapshot. Copying uses this immutable
 * snapshot instead of re-reading the latest frame, so a copy can never mix a
 * frequency from one frame with a level from another.
 */
data class ReadingSnapshot(
    val sessionToken: Long,
    val frameTimestampMs: Long,
    val readings: List<SpectrumReading>,
) {
    /** A snapshot stays valid only while the same session is active. */
    fun isCurrent(active: Boolean, activeSessionToken: Long?): Boolean =
        active && activeSessionToken == sessionToken
}

/**
 * Pure inspection-copy logic. Inputs are a single frame, the inspected
 * frequency, the active baseline and the session state; no Android types are
 * referenced so the rules stay unit-testable on the JVM.
 */
object ReadingCopy {
    const val LEVEL_UNIT = "dB"

    /**
     * Builds the copy candidates from one frame. Returns null when there is no
     * valid current frame or no finite inspection level.
     */
    fun snapshot(
        frame: SpectrumFrame?,
        inspectedFrequencyHz: Float,
        baseline: BaselineSnapshot?,
        minHz: Float,
        maxHz: Float,
        maxPeaks: Int,
        active: Boolean,
        activeSessionToken: Long,
    ): ReadingSnapshot? {
        if (!canCopy(frame, inspectedFrequencyHz, active, activeSessionToken)) return null
        val current = frame ?: return null
        val sessionToken = current.provenance?.sessionToken ?: return null
        val cursorLevel = current.dbAtFrequency(inspectedFrequencyHz)
        val readings = ArrayList<SpectrumReading>(4)
        readings += SpectrumReading(
            source = ReadingSource.CURSOR,
            basis = ReadingBasis.ABSOLUTE,
            frequencyHz = inspectedFrequencyHz,
            levelDb = cursorLevel,
            unit = LEVEL_UNIT,
            mode = current.analysisMode,
        )

        val peak = nearestPeak(current, inspectedFrequencyHz, minHz, maxHz, maxPeaks)
        if (peak != null) {
            readings += SpectrumReading(
                source = ReadingSource.INTERPOLATED_PEAK,
                basis = ReadingBasis.ABSOLUTE,
                frequencyHz = peak.frequencyHz,
                levelDb = peak.db,
                unit = LEVEL_UNIT,
                mode = current.analysisMode,
            )
        }

        val difference = if (baseline != null) {
            BaselineCompatibility.difference(baseline, current, activeSessionToken)
        } else {
            null
        }
        if (difference != null) {
            val cursorDifference = difference.dbAtFrequency(inspectedFrequencyHz)
            if (cursorDifference.isFinite()) {
                readings += SpectrumReading(
                    source = ReadingSource.CURSOR,
                    basis = ReadingBasis.BASELINE_DIFFERENCE,
                    frequencyHz = inspectedFrequencyHz,
                    levelDb = cursorDifference,
                    unit = LEVEL_UNIT,
                    mode = current.analysisMode,
                )
            }
            if (peak != null) {
                val peakDifference = difference.dbAtFrequency(peak.frequencyHz)
                if (peakDifference.isFinite()) {
                    readings += SpectrumReading(
                        source = ReadingSource.INTERPOLATED_PEAK,
                        basis = ReadingBasis.BASELINE_DIFFERENCE,
                        frequencyHz = peak.frequencyHz,
                        levelDb = peakDifference,
                        unit = LEVEL_UNIT,
                        mode = current.analysisMode,
                    )
                }
            }
        }

        return ReadingSnapshot(
            sessionToken = sessionToken,
            frameTimestampMs = current.timestampMs,
            readings = readings,
        )
    }

    /**
     * Whether the current inspection can produce at least one reading. Used to
     * enable the UI action without running peak detection on every refresh.
     */
    fun canCopy(
        frame: SpectrumFrame?,
        inspectedFrequencyHz: Float,
        active: Boolean,
        activeSessionToken: Long,
    ): Boolean {
        if (!active || frame == null) return false
        val provenance = frame.provenance ?: return false
        if (provenance.sessionToken != activeSessionToken) return false
        if (!inspectedFrequencyHz.isFinite() || inspectedFrequencyHz < 0f) return false
        if (inspectedFrequencyHz > frame.sampleRate / 2f) return false
        return frame.dbAtFrequency(inspectedFrequencyHz).isFinite()
    }

    private fun nearestPeak(
        frame: SpectrumFrame,
        inspectedFrequencyHz: Float,
        minHz: Float,
        maxHz: Float,
        maxPeaks: Int,
    ): SpectrumPeak? {
        if (maxPeaks <= 0 || !minHz.isFinite() || !maxHz.isFinite() || minHz > maxHz) return null
        return PeakDetector.findDisplayPeaks(
            frame = frame,
            minHz = minHz,
            maxHz = maxHz,
            maxPeaks = maxPeaks,
        )
            .filter { it.db.isFinite() }
            .minByOrNull { abs(it.frequencyHz - inspectedFrequencyHz) }
    }
}

/** Localized labels resolved from string resources so formatting is testable. */
data class ReadingCopyLabels(
    val cursor: String,
    val peak: String,
    val absolute: String,
    val baselineDifference: String,
    val lineTemplate: String,
)

/**
 * Payload formatting that mirrors what the screen already shows:
 * cursor values use the footer's current-locale numbers, interpolated peak
 * values use the peak marker's Locale.US numbers.
 */
object ReadingCopyFormat {
    fun cursorFrequencyText(frequencyHz: Float, locale: Locale): String =
        String.format(locale, "%.0f Hz", frequencyHz)

    fun cursorLevelText(reading: SpectrumReading, locale: Locale): String =
        String.format(locale, "%.1f %s", reading.levelDb, reading.unit)

    fun peakFrequencyText(frequencyHz: Float): String =
        if (frequencyHz >= 1000f) {
            String.format(Locale.US, "%.1f kHz", frequencyHz / 1000f)
        } else {
            "${frequencyHz.toInt()} Hz"
        }

    fun peakLevelText(reading: SpectrumReading): String =
        String.format(Locale.US, "%.0f %s", reading.levelDb, reading.unit)

    fun payload(
        reading: SpectrumReading,
        modeLabel: String,
        labels: ReadingCopyLabels,
        locale: Locale,
    ): String {
        val source = when (reading.source) {
            ReadingSource.CURSOR -> labels.cursor
            ReadingSource.INTERPOLATED_PEAK -> labels.peak
        }
        val basis = when (reading.basis) {
            ReadingBasis.ABSOLUTE -> labels.absolute
            ReadingBasis.BASELINE_DIFFERENCE -> labels.baselineDifference
        }
        val frequency = when (reading.source) {
            ReadingSource.CURSOR -> cursorFrequencyText(reading.frequencyHz, locale)
            ReadingSource.INTERPOLATED_PEAK -> peakFrequencyText(reading.frequencyHz)
        }
        val level = when (reading.source) {
            ReadingSource.CURSOR -> cursorLevelText(reading, locale)
            ReadingSource.INTERPOLATED_PEAK -> peakLevelText(reading)
        }
        return String.format(locale, labels.lineTemplate, source, basis, frequency, level, modeLabel)
    }
}
