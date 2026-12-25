package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan

/**
 * Frequency weighting for level measurements.
 *
 * The readings are relative to digital full scale (dBFS). They are not dB SPL:
 * the microphone/ADC sensitivity is unknown and no calibration is applied.
 */
enum class AcousticWeighting {
    A,
    C,
    Z,
}

/**
 * A snapshot of a weighted level measurement.
 *
 * All levels are in dBFS (not dB SPL). [l10Db], [l50Db] and [l90Db] are
 * percentile levels of completed non-overlapping 1-second weighted RMS windows;
 * `Lp` is the level exceeded `p` percent of the window time. They stay null
 * until at least one full window has been collected. [lraLikeDb] is a
 * deliberately simple LRA-like spread, `L10 - L90`, of those same 1-second
 * windows (not the EBU R128 loudness range algorithm) and is null until at
 * least two windows exist.
 */
data class WeightingStats(
    val weighting: AcousticWeighting,
    val leqDb: Float,
    val l10Db: Float?,
    val l50Db: Float?,
    val l90Db: Float?,
    val crestDb: Float,
    val lraLikeDb: Float?,
    val windowCount: Long,
    val sampleCount: Long,
)

/**
 * Streaming A-, C- or Z-weighted level meter.
 *
 * A and C use the IEC 61672 analog prototypes realized as cascaded 1st-order
 * digital sections (bilinear transform with cutoff pre-warping). The A
 * prototype has four zeros at DC, poles at 20.6, 20.6, 107.7, 737.9, 12194
 * and 12194 Hz, and a +2.0 dB normalization; C uses two poles at 20.6 Hz,
 * two at 12194 Hz and a +0.06 dB normalization. Both read approximately 0 dB
 * at 1 kHz. Z is the unweighted input. This is a level meter, not a calibrated
 * sound-level meter.
 *
 * The 1-second level distribution is kept in a fixed 0.1 dB histogram, so a
 * long capture does not grow memory without bound. Non-finite samples are
 * treated as zero. All statistics are measured on the weighted signal.
 */
class WeightingMeter(
    private val sampleRate: Int,
    private val weighting: AcousticWeighting,
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
    }

    private val sections = buildSections()
    private val overallGain: Double = when (weighting) {
        AcousticWeighting.A -> 10.0.pow(2.0 / 20.0)
        AcousticWeighting.C -> 10.0.pow(0.06 / 20.0)
        AcousticWeighting.Z -> 1.0
    }

    private var totalSamples = 0L
    private var totalEnergy = 0.0
    private var peak = 0.0
    private var windowSamples = 0L
    private var windowEnergy = 0.0
    private val windowHistogram = LongArray(HISTOGRAM_BINS)
    private var windowCount = 0L

    fun reset() {
        sections.forEach { it.reset() }
        totalSamples = 0L
        totalEnergy = 0.0
        peak = 0.0
        windowSamples = 0L
        windowEnergy = 0.0
        windowHistogram.fill(0L)
        windowCount = 0L
    }

    /** Feeds the first [count] mono samples. */
    fun add(samples: FloatArray, count: Int = samples.size) {
        require(count in 0..samples.size) { "count $count outside 0..${samples.size}" }
        for (i in 0 until count) {
            val input = samples[i].toDouble().let { if (it.isFinite()) it else 0.0 }
            var y = input
            for (section in sections) {
                y = section.process(y)
            }
            y *= overallGain

            val square = y * y
            totalEnergy += square
            totalSamples++
            val magnitude = kotlin.math.abs(y)
            if (magnitude > peak) peak = magnitude

            windowEnergy += square
            windowSamples++
            if (windowSamples >= sampleRate.toLong()) {
                finishWindow()
            }
        }
    }

    /** Returns a snapshot without mutating the meter. */
    fun snapshot(): WeightingStats {
        val leq = if (totalSamples == 0L) {
            Float.NaN
        } else {
            levelDb(totalEnergy, totalSamples)
        }
        val peakDb = if (totalSamples == 0L) {
            Float.NaN
        } else {
            peakDb(peak)
        }
        val l10 = percentile(10)
        val l50 = percentile(50)
        val l90 = percentile(90)
        val lra = if (l10 != null && l90 != null) l10 - l90 else null
        return WeightingStats(
            weighting = weighting,
            leqDb = leq,
            l10Db = l10,
            l50Db = l50,
            l90Db = l90,
            crestDb = if (leq.isNaN() || peakDb.isNaN()) Float.NaN else peakDb - leq,
            lraLikeDb = lra,
            windowCount = windowCount,
            sampleCount = totalSamples,
        )
    }

    private fun finishWindow() {
        val db = levelDb(windowEnergy, windowSamples)
        val bin = ((db - HISTOGRAM_MIN_DB) / HISTOGRAM_STEP_DB)
            .toInt().coerceIn(0, HISTOGRAM_BINS - 1)
        windowHistogram[bin]++
        windowCount++
        windowEnergy = 0.0
        windowSamples = 0L
    }

    private fun percentile(p: Int): Float? {
        if (windowCount == 0L) return null
        val index = ((windowCount - 1) * (100 - p) / 100).coerceAtLeast(0)
        var remaining = index
        for (bin in windowHistogram.indices) {
            val count = windowHistogram[bin]
            if (remaining < count) {
                return (HISTOGRAM_MIN_DB + (bin + 0.5) * HISTOGRAM_STEP_DB).toFloat()
            }
            remaining -= count
        }
        return null
    }

    private fun levelDb(energy: Double, samples: Long): Float {
        if (samples <= 0L || energy <= 0.0) return SILENCE_FLOOR_DB
        val db = 10.0 * log10(energy / samples.toDouble())
        return if (db.isFinite()) db.coerceAtLeast(SILENCE_FLOOR_DB.toDouble()).toFloat() else SILENCE_FLOOR_DB
    }

    private fun peakDb(value: Double): Float {
        if (value <= 0.0) return SILENCE_FLOOR_DB
        val db = 20.0 * log10(value)
        return if (db.isFinite()) db.coerceAtLeast(SILENCE_FLOOR_DB.toDouble()).toFloat() else SILENCE_FLOOR_DB
    }

    private fun buildSections(): List<Section> {
        if (weighting == AcousticWeighting.Z) return emptyList()
        fun hp(freqHz: Double): Section = Section.highPass(sampleRate, freqHz)
        fun lp(freqHz: Double): Section = Section.lowPass(sampleRate, freqHz)
        return when (weighting) {
            AcousticWeighting.A -> listOf(
                hp(20.6), hp(20.6), hp(107.7), hp(737.9),
                lp(12194.0), lp(12194.0),
            )
            AcousticWeighting.C -> listOf(
                hp(20.6), hp(20.6), lp(12194.0), lp(12194.0),
            )
            AcousticWeighting.Z -> emptyList()
        }
    }

    private class Section(
        private val b0: Double,
        private val b1: Double,
        private val a1: Double,
    ) {
        private var x1 = 0.0
        private var y1 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 - a1 * y1
            x1 = x
            y1 = y
            return y
        }

        fun reset() {
            x1 = 0.0
            y1 = 0.0
        }

        companion object {
            fun highPass(sampleRate: Int, freqHz: Double): Section {
                val c = 2.0 * sampleRate
                val w = prewarped(sampleRate, c, freqHz)
                val a0 = c + w
                return Section(c / a0, -c / a0, (w - c) / a0)
            }

            fun lowPass(sampleRate: Int, freqHz: Double): Section {
                val c = 2.0 * sampleRate
                val w = prewarped(sampleRate, c, freqHz)
                val a0 = c + w
                return Section(w / a0, w / a0, (w - c) / a0)
            }

            private fun prewarped(sampleRate: Int, c: Double, freqHz: Double): Double {
                val clamped = freqHz.coerceIn(0.0, 0.499 * sampleRate)
                return c * tan(PI * clamped / sampleRate)
            }
        }
    }

    companion object {
        const val SILENCE_FLOOR_DB = -160f
        private const val HISTOGRAM_MIN_DB = -160.05
        private const val HISTOGRAM_MAX_DB = 40.0
        private const val HISTOGRAM_STEP_DB = 0.1
        private const val HISTOGRAM_BINS =
            ((HISTOGRAM_MAX_DB - HISTOGRAM_MIN_DB) / HISTOGRAM_STEP_DB).toInt() + 1

        /** Convenience wrapper for an in-memory block of mono samples. */
        fun analyze(samples: FloatArray, sampleRate: Int, weighting: AcousticWeighting): WeightingStats =
            WeightingMeter(sampleRate, weighting).apply { add(samples) }.snapshot()
    }
}
