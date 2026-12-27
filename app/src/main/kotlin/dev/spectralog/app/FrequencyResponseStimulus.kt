package dev.spectralog.app

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Deterministic acoustic stimulus for the guided frequency-response wizard.
 *
 * The timeline matches [FrTimeline]: one second of leading silence (for the
 * background-noise reading), then one tone per measurement band at the band
 * centre, each with a raised-cosine fade at both ends and a silent gap before
 * the next tone. Samples are mono full-scale PCM16 at the configured sample
 * rate. The same sequence is used for every run so the measurement timeline
 * in [FrequencyResponseWizardState] stays aligned with what is played.
 */
class FrequencyResponseStimulus private constructor(
    val sampleRate: Int,
    val bands: List<FrBand>,
    /** Mono PCM16 at [sampleRate]; length equals the timeline duration. */
    val samples: ShortArray,
) {
    val durationSeconds: Float get() = samples.size.toFloat() / sampleRate

    companion object {
        /** Peak amplitude of each tone relative to full scale (-12 dBFS). */
        const val TONE_AMPLITUDE = 0.25f

        /** Raised-cosine fade in and out at the ends of each tone. */
        const val FADE_SECONDS = 0.02f

        private const val FULL_SCALE = 32767.0

        /** Builds the stimulus, or returns null for an unusable rate or empty band list. */
        fun create(sampleRate: Int, bands: List<FrBand>): FrequencyResponseStimulus? {
            if (sampleRate <= 0 || bands.isEmpty()) return null
            val timeline = FrTimeline.forSampleRate(sampleRate, bands.size)
            val totalSamples = (timeline.totalSeconds * sampleRate).roundToInt().coerceAtLeast(1)
            val samples = ShortArray(totalSamples)
            val toneSamples = (timeline.toneSeconds * sampleRate).roundToInt().coerceAtMost(totalSamples)
            if (toneSamples <= 0) return null
            val fadeSamples = (FADE_SECONDS * sampleRate).roundToInt().coerceIn(1, (toneSamples / 2).coerceAtLeast(1))
            for ((index, band) in bands.withIndex()) {
                val start = (timeline.bandStartSeconds(index) * sampleRate).roundToLong().toInt()
                if (start >= totalSamples) break
                val end = (start + toneSamples).coerceAtMost(totalSamples)
                val count = end - start
                for (n in 0 until count) {
                    val envelope = fadeEnvelope(n, count - 1 - n, fadeSamples)
                    val value = TONE_AMPLITUDE * envelope *
                        sin(2.0 * PI * band.centerHz * n / sampleRate)
                    samples[start + n] = (value * FULL_SCALE)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                }
            }
            return FrequencyResponseStimulus(sampleRate, bands, samples)
        }

        private fun fadeEnvelope(fromStart: Int, fromEnd: Int, fadeSamples: Int): Double {
            val edge = minOf(fromStart, fromEnd).coerceAtLeast(0)
            if (edge >= fadeSamples) return 1.0
            val x = edge.toDouble() / fadeSamples.toDouble()
            return 0.5 * (1.0 - cos(PI * x))
        }
    }
}
