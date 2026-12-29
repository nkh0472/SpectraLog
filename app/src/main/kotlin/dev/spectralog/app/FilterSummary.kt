package dev.spectralog.app

import android.content.Context
import dev.spectralog.R
import dev.spectralog.core.dsp.BiquadFilter
import dev.spectralog.core.dsp.BiquadSpec
import dev.spectralog.core.dsp.FilterPreset
import dev.spectralog.core.dsp.SignalFilter
import java.util.Locale
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Describes the filter that is actually active: every biquad section built by
 * [FilterPreset.create] (type, frequency, Q) plus the peak of the sampled
 * magnitude response. The settings caption, the custom-filter editor and the
 * filter help dialog all use this helper so their wording matches the curve
 * shown next to them and changes with the selected preset.
 */
internal object FilterSummary {
    class Peak(val gainDb: Float, val frequencyHz: Float)

    fun describe(
        context: Context,
        preset: FilterPreset,
        custom: BiquadSpec?,
        sampleRate: Int,
        peakGainDb: Float,
        peakFrequencyHz: Float,
        minHz: Float,
        maxHz: Float,
    ): String {
        val sections = preset.create(safeSampleRate(sampleRate), custom).sections
        if (sections.isEmpty()) {
            return context.getString(
                R.string.filter_summary_none,
                AccessibilitySteps.formatFrequency(minHz),
                AccessibilitySteps.formatFrequency(maxHz),
            )
        }
        val params = describeSections(context, sections)
        val peakText = if (peakGainDb.isFinite()) {
            String.format(Locale.US, "%+.1f dB", peakGainDb)
        } else {
            "—"
        }
        return context.getString(
            R.string.filter_response_details,
            params,
            peakText,
            AccessibilitySteps.formatFrequency(peakFrequencyHz),
        )
    }

    /** Same as [describe] but samples the chain itself to find the peak. */
    fun describe(
        context: Context,
        preset: FilterPreset,
        custom: BiquadSpec?,
        sampleRate: Int,
        minHz: Float,
        maxHz: Float,
    ): String {
        val chain = preset.create(safeSampleRate(sampleRate), custom)
        val peak = samplePeak(chain, minHz, maxHz)
        return describe(
            context,
            preset,
            custom,
            sampleRate,
            peak?.gainDb ?: Float.NaN,
            peak?.frequencyHz ?: Float.NaN,
            minHz,
            maxHz,
        )
    }

    private fun describeSections(context: Context, sections: List<BiquadFilter>): String {
        val allNotches = sections.size > 1 &&
            sections.all { it.type == BiquadFilter.Type.NOTCH }
        if (allNotches && sections.all { it.q == sections.first().q }) {
            return context.getString(
                R.string.filter_summary_notches,
                sections.size,
                AccessibilitySteps.formatFrequency(sections.first().frequencyHz),
                AccessibilitySteps.formatFrequency(sections.last().frequencyHz),
                formatQ(sections.first().q),
            )
        }
        return sections.joinToString(" + ") { describeSection(context, it) }
    }

    private fun describeSection(context: Context, section: BiquadFilter): String =
        context.getString(
            R.string.filter_summary_section,
            UiLabels.biquadType(context, section.type),
            AccessibilitySteps.formatFrequency(section.frequencyHz),
            formatQ(section.q),
        )

    private fun samplePeak(chain: SignalFilter, minHz: Float, maxHz: Float): Peak? {
        val logMin = log10(minHz.toDouble())
        val logSpan = max(0.0001, log10(maxHz.toDouble()) - logMin)
        var best = Float.NEGATIVE_INFINITY
        var bestHz = Float.NaN
        for (i in 0 until SAMPLE_COUNT) {
            val fraction = i.toFloat() / (SAMPLE_COUNT - 1)
            val hz = 10.0.pow(logMin + fraction * logSpan).toFloat()
            val db = chain.magnitudeResponseDb(hz)
            if (db.isFinite() && db > best) {
                best = db
                bestHz = hz
            }
        }
        return if (best.isFinite()) Peak(best, bestHz) else null
    }

    private fun safeSampleRate(sampleRate: Int): Int =
        if (sampleRate > 0) sampleRate else DEFAULT_SAMPLE_RATE

    private fun formatQ(q: Float): String =
        if (q == q.toInt().toFloat()) {
            q.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", q).trimEnd('0').trimEnd('.')
        }

    private const val SAMPLE_COUNT = 512
    private const val DEFAULT_SAMPLE_RATE = 48000
}
