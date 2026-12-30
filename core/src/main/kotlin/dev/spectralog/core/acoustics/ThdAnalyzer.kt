package dev.spectralog.core.acoustics

import dev.spectralog.core.dsp.WindowFunction
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Configuration for [ThdAnalyzer].
 *
 * @property maxHarmonic highest harmonic order reported (must be in `2..50`). Default 10 gives
 *   H1 (fundamental) through H10.
 * @property window window applied before the harmonic amplitude estimates (orders 2..maxHarmonic).
 *   The default [WindowFunction.FLAT_TOP] keeps the sidelobes near -90 dB so one harmonic does
 *   not leak into another; [WindowFunction.VON_HANN] also works when the record holds many cycles
 *   (a narrower main lobe, but higher sidelobes). The harmonic amplitudes are evaluated at the
 *   exact frequencies `k * fundamentalHz` (no FFT bin grid), so window scalloping does not apply.
 *   The fundamental itself is fitted by least squares without a window.
 */
data class ThdOptions(
    val maxHarmonic: Int = 10,
    val window: WindowFunction = WindowFunction.FLAT_TOP,
) {
    init {
        require(maxHarmonic in 2..MAX_HARMONIC_LIMIT) {
            "maxHarmonic must be in 2..$MAX_HARMONIC_LIMIT"
        }
    }

    companion object {
        /** Upper bound accepted for [maxHarmonic]. */
        const val MAX_HARMONIC_LIMIT = 50
    }
}

/**
 * Measured amplitude of one harmonic (or of the fundamental when [order] is 1).
 *
 * @property order harmonic order, 1 = fundamental.
 * @property frequencyHz harmonic frequency `order * fundamentalHz`.
 * @property amplitude linear sine amplitude (peak) relative to full scale, so a full-scale sine
 *   reads 1.0. `null` when the harmonic lies at or above Nyquist and cannot be measured.
 * @property levelDb level in dBFS (`20 * log10(amplitude)`), floored at [ThdAnalyzer.FLOOR_DB]
 *   for amplitudes below [ThdAnalyzer.MIN_FUNDAMENTAL_AMPLITUDE]; `null` when [amplitude] is
 *   `null`.
 */
data class ThdHarmonic(
    val order: Int,
    val frequencyHz: Float,
    val amplitude: Float?,
    val levelDb: Float?,
) {
    /** True when the harmonic is below Nyquist and an amplitude was measured. */
    val available: Boolean get() = amplitude != null
}

/**
 * Result of a THD / THD+N measurement on one steady-state capture.
 *
 * Definitions used (linear amplitudes, `Hk` = [ThdHarmonic.amplitude] of order `k`):
 *
 * - `THD% = 100 * sqrt(sum over measurable k in 2..maxHarmonic of Hk^2) / H1`. Harmonics at or
 *   above Nyquist are skipped (the sum then stops at the highest measurable order); harmonics
 *   above `maxHarmonic` are not part of THD. Noise contributes only through the finite
 *   measurement noise in the Hk estimates, which is why THD of a noisy tone stays low.
 * - `THD dB = 20 * log10(THD% / 100)` (negative; equal to `20 * log10(THD ratio)`).
 * - `THD+N% = 100 * residualRms / fundamentalRms`, where `fundamentalRms = H1 / sqrt(2)` and
 *   `residualRms` is the RMS of `x[n] - DC - fitted fundamental` over the whole record: it
 *   contains **all** harmonics (even above `maxHarmonic`), noise, hum, distortion and any
 *   frequency drift of the real tone away from `fundamentalHz`. This equals the textbook
 *   `100 * sqrt(totalRms^2 - fundamentalRms^2) / fundamentalRms`; the residual form is used
 *   because subtracting two nearly equal squares loses precision below about 1e-4 %.
 * - `THD+N dB = 20 * log10(THD+N% / 100)`.
 *
 * The ratios are `null` when the fundamental is below [ThdAnalyzer.MIN_FUNDAMENTAL_AMPLITUDE]
 * (reported as [ThdAnalyzer.FLOOR_DB] dBFS) or, for THD, when no harmonic below `maxHarmonic`
 * is measurable (for example a 15 kHz fundamental at 48 kHz: 30 kHz > Nyquist).
 *
 * @property fundamentalHz the fundamental frequency the analysis was told to fit.
 * @property sampleRate capture sample rate in Hz.
 * @property sampleCount number of samples analysed.
 * @property window window used for the harmonic estimates ([ThdOptions.window]).
 * @property dcOffset DC offset fitted by the least-squares model, linear full scale.
 * @property fundamentalAmplitude fitted fundamental amplitude `H1` (linear, peak), 0 for silence.
 * @property fundamentalLevelDb `20 * log10(H1)` in dBFS, floored at [ThdAnalyzer.FLOOR_DB].
 * @property fundamentalRms fundamental RMS `H1 / sqrt(2)` (linear).
 * @property totalRms RMS of the DC-removed record (linear); `totalRms^2 = fundamentalRms^2 +
 *   residualRms^2` up to the orthogonality of the least-squares fit.
 * @property residualRms RMS of everything except the fitted DC and fundamental (linear).
 * @property harmonics amplitudes of orders `1..maxHarmonic` in ascending order (element 0 is the
 *   fundamental). Orders at or above Nyquist carry `null` amplitude.
 * @property thdPercent THD in percent (harmonics only, see above), `null` when not measurable.
 * @property thdDb THD in dB, `null` when not measurable.
 * @property thdPlusNoisePercent THD+N in percent (harmonics and noise), `null` when no
 *   fundamental.
 * @property thdPlusNoiseDb THD+N in dB, `null` when no fundamental.
 */
data class ThdResult(
    val fundamentalHz: Float,
    val sampleRate: Int,
    val sampleCount: Int,
    val window: WindowFunction,
    val dcOffset: Float,
    val fundamentalAmplitude: Float,
    val fundamentalLevelDb: Float,
    val fundamentalRms: Float,
    val totalRms: Float,
    val residualRms: Float,
    val harmonics: List<ThdHarmonic>,
    val thdPercent: Float?,
    val thdDb: Float?,
    val thdPlusNoisePercent: Float?,
    val thdPlusNoiseDb: Float?,
) {
    /** True when the fitted fundamental is above the -140 dBFS floor. */
    val hasFundamental: Boolean
        get() = fundamentalAmplitude > ThdAnalyzer.MIN_FUNDAMENTAL_AMPLITUDE

    /** Number of harmonics of order >= 2 that were below Nyquist and measured. */
    val measurableHarmonics: Int
        get() = harmonics.count { it.order >= 2 && it.amplitude != null }

    /** Returns the harmonic of order [order] (1 = fundamental), or `null` when out of range. */
    fun harmonic(order: Int): ThdHarmonic? = harmonics.firstOrNull { it.order == order }
}

/**
 * One frequency step of a THD sweep (one capture per frequency).
 *
 * @property frequencyHz nominal fundamental of this step.
 * @property fundamentalLevelDb fundamental level in dBFS ([ThdAnalyzer.FLOOR_DB] when silent).
 * @property thdPercent THD in percent or `null` when not measurable.
 * @property thdDb THD in dB or `null`.
 * @property thdPlusNoisePercent THD+N in percent or `null`.
 * @property thdPlusNoiseDb THD+N in dB or `null`.
 */
data class ThdSweepPoint(
    val frequencyHz: Float,
    val fundamentalLevelDb: Float,
    val thdPercent: Float?,
    val thdDb: Float?,
    val thdPlusNoisePercent: Float?,
    val thdPlusNoiseDb: Float?,
) {
    companion object {
        /** Builds a sweep row from a finished analysis. */
        fun from(result: ThdResult): ThdSweepPoint = ThdSweepPoint(
            frequencyHz = result.fundamentalHz,
            fundamentalLevelDb = result.fundamentalLevelDb,
            thdPercent = result.thdPercent,
            thdDb = result.thdDb,
            thdPlusNoisePercent = result.thdPlusNoisePercent,
            thdPlusNoiseDb = result.thdPlusNoiseDb,
        )
    }
}

/**
 * Ordered multi-frequency THD / THD+N sweep, ready for CSV export: keep the order the caller
 * recorded (typically ascending frequency) and format `null` ratios as empty cells (the step
 * produced no measurable value, which is different from a measured zero).
 */
class ThdSweepResult(points: List<ThdSweepPoint>) {
    /** Sweep rows in the recorded order. */
    val points: List<ThdSweepPoint> = points.toList()

    /** Number of frequency steps. */
    val size: Int get() = points.size

    /**
     * Finds the row for [frequencyHz], matching within 0.1 % of the frequency (or 0.001 Hz).
     * Returns the first matching row or `null`.
     */
    fun pointAt(frequencyHz: Float): ThdSweepPoint? {
        val tolerance = 1e-3f * frequencyHz.coerceAtLeast(1f)
        return points.firstOrNull { abs(it.frequencyHz - frequencyHz) <= tolerance }
    }
}

/**
 * Steady-state THD and THD+N measurement.
 *
 * ## Method
 *
 * 1. **Fundamental (H1)**: a 3-parameter least-squares fit `x[n] ~ DC + a*sin(w n) + b*cos(w n)`
 *    with `w = 2*pi*fundamentalHz/sampleRate` is solved over the whole record. A pure sine at
 *    `fundamentalHz` is reproduced exactly by this model for any record length, so the fitted
 *    amplitude `H1 = hypot(a, b)` carries no window scalloping and no spectral leakage from the
 *    negative-frequency image; this is what lets THD+N resolve small residuals.
 * 2. **Residual**: `r[n] = x[n] - DC - a*sin(w n) - b*cos(w n)`. Removing the fitted fundamental
 *    in the time domain means the harmonics are measured without leakage from the fundamental.
 * 3. **Harmonics (H2..Hmax)**: each order `k` below Nyquist is evaluated as a windowed DTFT of
 *    the residual at the exact frequency `k * fundamentalHz`:
 *    `Hk = 2 * |sum(w[n] * r[n] * exp(-j*2*pi*k*f0*n/fs))| / sum(w[n])`, which is the sine
 *    amplitude of that harmonic (coherent gain of the window compensated). Because the
 *    evaluation frequency is not quantised to an FFT grid, the values do not suffer from
 *    scalloping; the window only controls leakage between harmonics and noise.
 * 4. **Ratios** as defined on [ThdResult].
 *
 * ## Requirements on the capture
 * - `fundamentalHz` must be below Nyquist and the record must hold at least
 *   [MIN_CYCLES] = 8 cycles of the fundamental (`fundamentalHz * sampleCount / sampleRate >= 8`),
 *   otherwise [IllegalArgumentException] is thrown. The least-squares fit is well conditioned and
 *   the 2nd harmonic sits outside the window main lobe from 8 cycles on.
 * - `fundamentalHz` must match the real tone: a frequency error makes the fit absorb only part
 *   of the tone, and the remainder shows up as THD+N and biases the harmonics. Use the measured
 *   tone frequency (for example a [dev.spectralog.core.dsp.PeakDetector] estimate) when the
 *   source may not be exact.
 * - The tone should be steady for the whole record; amplitude or frequency drift acts as
 *   residual (THD+N) and degrades the harmonic estimates.
 * - THD+N includes everything that is not the fundamental (noise, hum, all harmonics, even
 *   orders above `maxHarmonic`), whereas THD only includes harmonics `2..maxHarmonic` below
 *   Nyquist. This matches the common audio-analyzer usage (THD+N per IEC 60268-3 style residual
 *   measurement, THD per IEEE 120 / IEC 60268-3 "fundamental-free" harmonic sum).
 *
 * ## Limitations
 * - No A-weighting, no microphone calibration and no anti-alias or ADC distortion compensation:
 *   values are relative to full scale and to the captured signal.
 * - The residual-based THD+N is limited by the accuracy of the fitted fundamental; with a clean
 *   pure sine in float samples the floor is around -140 dB (float rounding) and noise limited by
 *   the capture itself, not by the window.
 * - Very low fundamentals (8-20 cycles) leave the harmonic estimates dependent on the window's
 *   sidelobes: FLAT_TOP is recommended; VON_HANN needs more cycles for the same leakage.
 * - Deterministic and stateless; safe to call from any thread.
 */
object ThdAnalyzer {
    /** Minimum number of fundamental cycles a record must hold (8). */
    const val MIN_CYCLES = 8f

    /** Level floor in dBFS for amplitudes at or below [MIN_FUNDAMENTAL_AMPLITUDE] (-140 dBFS). */
    const val FLOOR_DB = -140f

    /** Amplitudes at or below this value count as "no fundamental" (1e-7 = -140 dBFS). */
    const val MIN_FUNDAMENTAL_AMPLITUDE = 1e-7f

    /**
     * Measures THD and THD+N on a steady-state capture.
     *
     * @param samples mono microphone or loopback samples (float, -1..1 nominal). DC offset is
     *   fitted and excluded from the ratios.
     * @param sampleRate sample rate in Hz (must be positive).
     * @param fundamentalHz frequency of the fundamental in Hz; must be positive, below Nyquist
     *   and present for at least [MIN_CYCLES] cycles in [samples].
     * @param options harmonic count and window.
     * @throws IllegalArgumentException when the arguments violate the requirements above.
     */
    fun analyze(
        samples: FloatArray,
        sampleRate: Int,
        fundamentalHz: Float,
        options: ThdOptions = ThdOptions(),
    ): ThdResult {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(fundamentalHz.isFinite() && fundamentalHz > 0f) {
            "fundamentalHz must be positive and finite"
        }
        val nyquist = sampleRate / 2.0
        require(fundamentalHz < nyquist) {
            "fundamentalHz ($fundamentalHz Hz) must be below Nyquist ($nyquist Hz)"
        }
        require(samples.isNotEmpty()) { "samples must not be empty" }
        val cycles = fundamentalHz.toDouble() * samples.size / sampleRate
        require(cycles >= MIN_CYCLES) {
            "record holds ${"%.2f".format(java.util.Locale.US, cycles)} cycles of the fundamental; " +
                "at least $MIN_CYCLES cycles are required (fundamentalHz=$fundamentalHz, " +
                "sampleCount=${samples.size}, sampleRate=$sampleRate)"
        }

        val n = samples.size
        val omega = 2.0 * PI * fundamentalHz / sampleRate

        // 1) Least-squares fit of DC + fundamental: x ~ dc + a*sin(w n) + b*cos(w n).
        val normal = Array(3) { DoubleArray(3) }
        val rhs = DoubleArray(3)
        for (i in 0 until n) {
            val x = samples[i].toDouble()
            val s = sin(omega * i)
            val c = cos(omega * i)
            normal[0][0] += 1.0
            normal[0][1] += s
            normal[0][2] += c
            normal[1][1] += s * s
            normal[1][2] += s * c
            normal[2][2] += c * c
            rhs[0] += x
            rhs[1] += x * s
            rhs[2] += x * c
        }
        normal[1][0] = normal[0][1]
        normal[2][0] = normal[0][2]
        normal[2][1] = normal[1][2]
        val coefficients = solve3(normal, rhs)
        val dc = coefficients[0]
        val a = coefficients[1]
        val b = coefficients[2]
        val fundamentalAmplitude = hypot(a, b)

        // 2) Time-domain residual (noise + everything except DC and the fundamental).
        val residual = DoubleArray(n)
        var residualEnergy = 0.0
        var totalEnergy = 0.0
        for (i in 0 until n) {
            val centered = samples[i].toDouble() - dc
            val r = centered - (a * sin(omega * i) + b * cos(omega * i))
            residual[i] = r
            residualEnergy += r * r
            totalEnergy += centered * centered
        }
        val residualRms = sqrt(residualEnergy / n)
        val totalRms = sqrt(totalEnergy / n)
        val fundamentalRms = fundamentalAmplitude / sqrt(2.0)

        // 3) Windowed DTFT of the residual at each harmonic frequency.
        val window = options.window.create(n)
        val coherentSum = options.window.coherentSum(n)
        val harmonics = ArrayList<ThdHarmonic>(options.maxHarmonic)
        val fundamentalDb = levelDbOf(fundamentalAmplitude)
        harmonics.add(
            ThdHarmonic(
                order = 1,
                frequencyHz = fundamentalHz,
                amplitude = fundamentalAmplitude.toFloat(),
                levelDb = fundamentalDb,
            ),
        )
        var harmonicPowerSum = 0.0
        var measurable = 0
        for (order in 2..options.maxHarmonic) {
            val frequency = order * fundamentalHz.toDouble()
            if (frequency >= nyquist) {
                harmonics.add(
                    ThdHarmonic(
                        order = order,
                        frequencyHz = frequency.toFloat(),
                        amplitude = null,
                        levelDb = null,
                    ),
                )
                continue
            }
            val step = 2.0 * PI * frequency / sampleRate
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val w = window[i].toDouble() * residual[i]
                re += w * cos(step * i)
                im += w * sin(step * i)
            }
            val amplitude = 2.0 * hypot(re, im) / coherentSum
            harmonics.add(
                ThdHarmonic(
                    order = order,
                    frequencyHz = frequency.toFloat(),
                    amplitude = amplitude.toFloat(),
                    levelDb = levelDbOf(amplitude),
                ),
            )
            harmonicPowerSum += amplitude * amplitude
            measurable++
        }

        val hasFundamental = fundamentalAmplitude > MIN_FUNDAMENTAL_AMPLITUDE
        val thdPercent = if (hasFundamental && measurable > 0) {
            (100.0 * sqrt(harmonicPowerSum) / fundamentalAmplitude).toFloat()
        } else {
            null
        }
        val thdPlusNoisePercent = if (hasFundamental) {
            (100.0 * residualRms / fundamentalRms).toFloat()
        } else {
            null
        }
        return ThdResult(
            fundamentalHz = fundamentalHz,
            sampleRate = sampleRate,
            sampleCount = n,
            window = options.window,
            dcOffset = dc.toFloat(),
            fundamentalAmplitude = fundamentalAmplitude.toFloat(),
            fundamentalLevelDb = fundamentalDb,
            fundamentalRms = fundamentalRms.toFloat(),
            totalRms = totalRms.toFloat(),
            residualRms = residualRms.toFloat(),
            harmonics = harmonics,
            thdPercent = thdPercent,
            thdDb = thdPercent?.let { ratioDb(it) },
            thdPlusNoisePercent = thdPlusNoisePercent,
            thdPlusNoiseDb = thdPlusNoisePercent?.let { ratioDb(it) },
        )
    }

    /** Converts a linear amplitude to dBFS, floored at [FLOOR_DB]. */
    private fun levelDbOf(amplitude: Double): Float =
        if (amplitude <= MIN_FUNDAMENTAL_AMPLITUDE) {
            FLOOR_DB
        } else {
            (20.0 * log10(amplitude)).toFloat()
        }

    /** Converts a percentage ratio to dB (`20 * log10(percent / 100)`). */
    private fun ratioDb(percent: Float): Float = 20f * log10(percent / 100f)

    /** Solves a 3x3 linear system with partial pivoting. */
    private fun solve3(matrix: Array<DoubleArray>, rhs: DoubleArray): DoubleArray {
        val m = arrayOf(
            doubleArrayOf(matrix[0][0], matrix[0][1], matrix[0][2], rhs[0]),
            doubleArrayOf(matrix[1][0], matrix[1][1], matrix[1][2], rhs[1]),
            doubleArrayOf(matrix[2][0], matrix[2][1], matrix[2][2], rhs[2]),
        )
        for (col in 0..2) {
            var pivot = col
            for (row in col + 1..2) {
                if (abs(m[row][col]) > abs(m[pivot][col])) pivot = row
            }
            require(abs(m[pivot][col]) > 1e-300) { "singular fundamental fit" }
            if (pivot != col) {
                val tmp = m[col]
                m[col] = m[pivot]
                m[pivot] = tmp
            }
            for (row in 0..2) {
                if (row == col) continue
                val factor = m[row][col] / m[col][col]
                for (j in col..3) m[row][j] -= factor * m[col][j]
            }
        }
        return doubleArrayOf(m[0][3] / m[0][0], m[1][3] / m[1][1], m[2][3] / m[2][2])
    }
}
