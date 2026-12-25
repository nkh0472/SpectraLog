package dev.spectralog.core.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Dedicated lightweight tuning parameters for [TunerPitchAnalyzer].
 *
 * Unlike [PitchDetector]'s general-purpose defaults (full input rate, 4096-sample
 * window, 0.6 confidence threshold), the tuner-only mode decimates the input to
 * an 8-16 kHz analysis rate, uses a shorter window and a slightly more permissive
 * confidence threshold so a simplified UI still updates promptly.
 *
 * @property targetSampleRateHz desired rate after decimation (8-16 kHz).
 * @property windowSize minimum analysis window in decimated samples.
 * @property detectionIntervalMs time between analyses in milliseconds (100-200 ms,
 *   i.e. 5-10 detections per second).
 * @property okConfidenceThreshold minimum [PitchResult.confidence] for [PitchStatus.OK].
 */
data class TunerPitchProfile(
    val targetSampleRateHz: Int = DEFAULT_TARGET_SAMPLE_RATE_HZ,
    val windowSize: Int = DEFAULT_WINDOW_SIZE,
    val detectionIntervalMs: Int = DEFAULT_DETECTION_INTERVAL_MS,
    val okConfidenceThreshold: Float = DEFAULT_OK_CONFIDENCE_THRESHOLD,
) {
    init {
        require(targetSampleRateHz in MIN_TARGET_SAMPLE_RATE_HZ..MAX_TARGET_SAMPLE_RATE_HZ) {
            "targetSampleRateHz must be in $MIN_TARGET_SAMPLE_RATE_HZ..$MAX_TARGET_SAMPLE_RATE_HZ, " +
                "was $targetSampleRateHz"
        }
        require(windowSize > 0) { "windowSize must be positive, was $windowSize" }
        require(detectionIntervalMs in MIN_DETECTION_INTERVAL_MS..MAX_DETECTION_INTERVAL_MS) {
            "detectionIntervalMs must be in $MIN_DETECTION_INTERVAL_MS.." +
                "$MAX_DETECTION_INTERVAL_MS, was $detectionIntervalMs"
        }
        require(okConfidenceThreshold.isFinite() && okConfidenceThreshold in 0f..1f) {
            "okConfidenceThreshold must be finite and in 0..1, was $okConfidenceThreshold"
        }
    }

    companion object {
        const val MIN_TARGET_SAMPLE_RATE_HZ = 8_000
        const val MAX_TARGET_SAMPLE_RATE_HZ = 16_000
        const val MIN_DETECTION_INTERVAL_MS = 100
        const val MAX_DETECTION_INTERVAL_MS = 200

        /** 12 kHz analysis rate: 96 -> 8, 48 -> 4, 44.1 -> 3.675 (rounded to 4). */
        const val DEFAULT_TARGET_SAMPLE_RATE_HZ = 12_000

        /** 2048 decimated samples: 170 ms at 12 kHz, always above [PitchDetector.minimumFrameSize]. */
        const val DEFAULT_WINDOW_SIZE = 2048

        /** 125 ms: 8 detections per second, inside the 5-10 Hz tuner cadence. */
        const val DEFAULT_DETECTION_INTERVAL_MS = 125

        /** Slightly below [PitchDetector.OK_CONFIDENCE_THRESHOLD] for responsive tuning. */
        const val DEFAULT_OK_CONFIDENCE_THRESHOLD = 0.5f
    }
}

/**
 * Lightweight pitch-only analyzer for the dedicated tuner mode.
 *
 * The signal path is deliberately small and independent of the spectrum UI:
 *
 * 1. A 4th-order Butterworth low-pass (two biquad sections, cutoff 0.4 x output
 *    rate) prevents aliasing before decimation.
 * 2. The filtered audio is decimated by an integer factor so the analysis rate
 *    lands in 8-16 kHz ([outputSampleRateHz]).
 * 3. Decimated samples fill a sliding window of [windowSize] samples. Once full,
 *    [PitchDetector.detect] runs on the window as soon as [strideSamples] new
 *    decimated samples have arrived, giving [TunerPitchProfile.detectionIntervalMs]
 *    cadence. No spectrum frames, waterfall rows or CSV rows are produced here.
 *
 * [process] returns at most one result per call; the ring buffer, window copy and
 * filter state are preallocated, so the per-sample path performs no allocations.
 * [PitchDetector] itself allocates its YIN/confidence scratch buffers per analysis
 * (a few hundred bytes at 5-10 Hz), which is negligible compared with FFT frames.
 *
 * Instances are not thread-safe and should be closed with [close] when discarded.
 */
class TunerPitchAnalyzer(
    val inputSampleRateHz: Int,
    val profile: TunerPitchProfile = TunerPitchProfile(),
) : AutoCloseable {
    init {
        require(inputSampleRateHz > 0) { "inputSampleRateHz must be positive, was $inputSampleRateHz" }
    }

    /** Integer decimation factor chosen so the output rate stays in 8-16 kHz when possible. */
    val decimationFactor: Int = decimationFactorFor(inputSampleRateHz, profile.targetSampleRateHz)

    /** Analysis sample rate after decimation. */
    val outputSampleRateHz: Int = inputSampleRateHz / decimationFactor

    /** Analysis window in decimated samples: the larger of the profile window and the detector minimum. */
    val windowSize: Int = max(profile.windowSize, PitchDetector.minimumFrameSize(outputSampleRateHz))

    /** New decimated samples required between analyses. */
    val strideSamples: Int = max(1, outputSampleRateHz * profile.detectionIntervalMs / 1000)

    private val detector = PitchDetector(outputSampleRateHz)
    private val lowPass = ButterworthLowPass(
        cutoffHz = outputSampleRateHz * FILTER_CUTOFF_RATIO,
        sampleRateHz = outputSampleRateHz.toDouble(),
    )
    private val ring = FloatArray(windowSize)
    private val frame = FloatArray(windowSize)
    private var writeIndex = 0
    private var filled = 0
    private var decimationCounter = 0
    private var sinceAnalysis = 0

    /**
     * Feeds [count] normalized PCM samples from [samples] and returns the latest
     * [PitchResult] if a detection became due during this call, otherwise null.
     * Only the first `count` entries are read and the array is not modified.
     */
    fun process(samples: FloatArray, count: Int = samples.size): PitchResult? {
        require(count in 0..samples.size) { "count must be in 0..${samples.size}, was $count" }
        if (count == 0) return null

        var result: PitchResult? = null
        var i = 0
        while (i < count) {
            val raw = samples[i]
            i++
            // A non-finite input sample must not poison the IIR filter state.
            val value = if (raw.isFinite()) raw else 0f
            val filtered = lowPass.process(value.toDouble())

            decimationCounter++
            if (decimationCounter < decimationFactor) continue
            decimationCounter = 0

            ring[writeIndex] = filtered.toFloat()
            writeIndex++
            if (writeIndex == windowSize) writeIndex = 0
            val becameFull = filled < windowSize
            if (becameFull) filled++
            if (filled < windowSize) continue

            if (!becameFull) {
                sinceAnalysis++
                if (sinceAnalysis < strideSamples) continue
            }
            sinceAnalysis = 0
            result = analyze()
        }
        return result
    }

    /** Releases the detector's cached analyzers. The analyzer must not be used afterwards. */
    override fun close() {
        detector.close()
    }

    private fun analyze(): PitchResult {
        // The ring is full, so the chronological window starts at writeIndex.
        val firstPart = windowSize - writeIndex
        System.arraycopy(ring, writeIndex, frame, 0, firstPart)
        System.arraycopy(ring, 0, frame, firstPart, writeIndex)
        val raw = detector.detect(frame)
        if (raw.status == PitchStatus.NOT_APPLICABLE) return raw
        val threshold = profile.okConfidenceThreshold
        val status = if (raw.confidence >= threshold) PitchStatus.OK else PitchStatus.LOW_CONFIDENCE
        return if (status == raw.status) raw else raw.copy(status = status)
    }

    private fun decimationFactorFor(inputRateHz: Int, targetRateHz: Int): Int {
        var factor = max(1, (inputRateHz.toDouble() / targetRateHz).roundToInt())
        while (factor < inputRateHz && inputRateHz / factor > MAX_OUTPUT_RATE_HZ) factor++
        while (factor > 1 && inputRateHz / factor < MIN_OUTPUT_RATE_HZ) factor--
        return factor
    }

    /**
     * Two cascaded biquad low-pass sections (4th-order Butterworth) processed in
     * double precision with direct-form II transposed state.
     */
    private class ButterworthLowPass(cutoffHz: Double, sampleRateHz: Double) {
        private val first = BiquadSection(cutoffHz, sampleRateHz, Q_LOW)
        private val second = BiquadSection(cutoffHz, sampleRateHz, Q_HIGH)

        fun process(x: Double): Double = second.process(first.process(x))
    }

    private class BiquadSection(cutoffHz: Double, sampleRateHz: Double, q: Double) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var z1 = 0.0
        private var z2 = 0.0

        init {
            val w0 = 2.0 * PI * cutoffHz / sampleRateHz
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = (1.0 - cosW0) / 2.0 / a0
            b1 = (1.0 - cosW0) / a0
            b2 = (1.0 - cosW0) / 2.0 / a0
            a1 = -2.0 * cosW0 / a0
            a2 = (1.0 - alpha) / a0
        }

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    private companion object {
        const val MIN_OUTPUT_RATE_HZ = 8_000
        const val MAX_OUTPUT_RATE_HZ = 16_000

        /** Anti-alias cutoff as a fraction of the output rate. */
        const val FILTER_CUTOFF_RATIO = 0.4

        // Butterworth 4th-order section Q values.
        const val Q_LOW = 0.54119610
        const val Q_HIGH = 1.30656296
    }
}
