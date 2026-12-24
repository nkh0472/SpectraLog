package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class TriggerSlope { RISING, FALLING }

data class ScopeMeasurements(
    val peakToPeak: Float,
    val rms: Float,
    val frequencyHz: Float,
)

/** A triggered window of audio samples and the measurements for that window. */
data class ScopeTrace(
    val samples: FloatArray,
    val triggered: Boolean,
    val measurements: ScopeMeasurements,
)

/**
 * Triggering and measurements for the audio-frequency oscilloscope.
 *
 * Samples are normalised to +/-1.0 full scale. Triggering uses hysteresis so a
 * noisy signal does not retrigger on every small crossing; the measurement
 * frequency is the average of rising zero crossings, which is appropriate for
 * the periodic audio signals this scope is meant to show.
 */
object ScopeMath {
    const val HORIZONTAL_DIVISIONS = 8
    const val WAVEFORM_SAMPLES = 8192
    val TIME_PER_DIVISION_OPTIONS_MS = floatArrayOf(0.2f, 0.5f, 1f, 2f, 5f, 10f)
    private const val TRIGGER_HYSTERESIS = 0.005f
    private const val MEASURE_HYSTERESIS_FRACTION = 0.1f

    fun windowSamples(sampleRate: Int, timePerDivisionMs: Float): Int =
        (sampleRate * timePerDivisionMs * HORIZONTAL_DIVISIONS / 1000f)
            .roundToInt()
            .coerceAtLeast(16)

    fun maxTimePerDivisionMs(sampleRate: Int): Float {
        if (sampleRate <= 0) return TIME_PER_DIVISION_OPTIONS_MS.last()
        val maxMs = WAVEFORM_SAMPLES * 1000f /
            (sampleRate * HORIZONTAL_DIVISIONS).toFloat()
        return maxMs.coerceAtLeast(TIME_PER_DIVISION_OPTIONS_MS.first())
    }

    fun availableTimePerDivisionMs(sampleRate: Int): FloatArray {
        val maxMs = maxTimePerDivisionMs(sampleRate)
        return TIME_PER_DIVISION_OPTIONS_MS.filter { it <= maxMs + 1e-4f }.toFloatArray()
    }

    fun analyze(
        samples: FloatArray,
        sampleRate: Int,
        timePerDivisionMs: Float,
        triggerLevel: Float,
        slope: TriggerSlope,
    ): ScopeTrace {
        if (samples.size < 2 || sampleRate <= 0) {
            return ScopeTrace(FloatArray(0), false, ScopeMeasurements(0f, 0f, Float.NaN))
        }
        val wanted = windowSamples(sampleRate, timePerDivisionMs)
        val count = minOf(wanted, samples.size)
        val latestStart = samples.size - count
        val trigger = findTrigger(samples, latestStart, triggerLevel, slope)
        val start = if (trigger >= 0) trigger else latestStart
        val window = samples.copyOfRange(start, start + count)
        return ScopeTrace(
            samples = window,
            triggered = trigger >= 0,
            measurements = measure(window, sampleRate),
        )
    }

    private fun findTrigger(
        samples: FloatArray,
        latestStart: Int,
        level: Float,
        slope: TriggerSlope,
    ): Int {
        if (latestStart < 0) return -1
        var armed = false
        var trigger = -1
        val low = level - TRIGGER_HYSTERESIS
        val high = level + TRIGGER_HYSTERESIS
        for (i in 0..latestStart) {
            val value = samples[i]
            if (slope == TriggerSlope.RISING) {
                if (value <= low) {
                    armed = true
                } else if (armed && value >= level) {
                    trigger = i
                    armed = false
                }
            } else {
                if (value >= high) {
                    armed = true
                } else if (armed && value <= level) {
                    trigger = i
                    armed = false
                }
            }
        }
        return trigger
    }

    fun measure(window: FloatArray, sampleRate: Int): ScopeMeasurements {
        if (window.isEmpty()) return ScopeMeasurements(0f, 0f, Float.NaN)
        var minValue = window[0]
        var maxValue = window[0]
        var sum = 0.0
        for (value in window) {
            if (value < minValue) minValue = value
            if (value > maxValue) maxValue = value
            sum += value
        }
        val mean = (sum / window.size).toFloat()
        var squareSum = 0.0
        var peak = 0f
        for (value in window) {
            val centred = value - mean
            squareSum += centred.toDouble() * centred
            peak = max(peak, abs(centred))
        }
        val rms = sqrt(squareSum / window.size).toFloat()
        val frequency = if (sampleRate > 0 && peak > 1e-9f) {
            risingCrossingFrequency(window, mean, peak, sampleRate)
        } else {
            Float.NaN
        }
        return ScopeMeasurements(maxValue - minValue, rms, frequency)
    }

    private fun risingCrossingFrequency(
        window: FloatArray,
        mean: Float,
        peak: Float,
        sampleRate: Int,
    ): Float {
        val hysteresis = peak * MEASURE_HYSTERESIS_FRACTION
        var armed = false
        var lastCrossing = Float.NaN
        var periodSum = 0.0
        var periods = 0
        var previous = window[0] - mean
        for (i in 1 until window.size) {
            val current = window[i] - mean
            if (current <= -hysteresis) armed = true
            if (armed && previous < 0f && current >= 0f) {
                val fraction = -previous / (current - previous)
                val crossing = (i - 1) + fraction
                if (!lastCrossing.isNaN()) {
                    periodSum += crossing - lastCrossing
                    periods++
                }
                lastCrossing = crossing
                armed = false
            }
            previous = current
        }
        if (periods == 0) return Float.NaN
        val averagePeriod = periodSum / periods
        if (averagePeriod <= 0.0) return Float.NaN
        return (sampleRate / averagePeriod).toFloat()
    }
}
