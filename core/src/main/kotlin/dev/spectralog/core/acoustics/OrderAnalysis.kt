package dev.spectralog.core.acoustics

import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WindowFunction
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * How the amplitude of one order is read from a [SpectrumFrame].
 */
enum class OrderAmplitudeMode {
    /**
     * Highest FFT bin level inside the order band.
     *
     * For a von-Hann window a tone between two bins reads up to about 1.4 dB
     * low; use [PEAK_INTERPOLATED] when that scalloping matters.
     */
    PEAK,

    /**
     * Three-point parabolic interpolation in dB around the band maximum.
     *
     * With `a`, `b`, `c` = levels of the bins before, at and after the
     * maximum, `delta = 0.5 * (a - c) / (a - 2b + c)` and the refined level is
     * `b + 0.25 * (c - a) * delta`. Applied only when `b` is a local maximum
     * over both neighbours (otherwise the bin level is returned unchanged).
     * Best for von-Hann/Hamming-like main lobes; a flat-top window has nothing
     * to gain but loses no accuracy.
     */
    PEAK_INTERPOLATED,

    /**
     * Total power of the bins inside the band: `10 * log10(sum(10^(dB / 10)))`.
     *
     * Reads about `10 * log10(ENBW_bins)` above [PEAK_INTERPOLATED] for a
     * single tone (1.76 dB for von Hann when the band covers the main lobe),
     * because it sums the window's spectral leakage too. Use it for
     * order-band energy, not for direct comparison with [PEAK].
     */
    BAND_POWER,
}

/**
 * Settings for order analysis.
 *
 * @property firstOrder lowest order to evaluate (must be > 0).
 * @property lastOrder highest order to evaluate (must be >= [firstOrder]).
 * @property orderStep spacing between evaluated orders (must be > 0).
 * @property bandHalfWidthOrders half width of the band around each evaluated
 *   order, in orders. Zero is allowed and means "only the nearest bin" (see
 *   [OrderAnalyzer.orderLevels]).
 * @property mode how the band amplitude is aggregated.
 * @property minRpm shaft speeds below this are rejected (must be > 0).
 * @property maxRpm shaft speeds above this are rejected (must be >= [minRpm]).
 */
data class OrderAnalysisConfig(
    val firstOrder: Float = 1f,
    val lastOrder: Float = 20f,
    val orderStep: Float = 1f,
    val bandHalfWidthOrders: Float = 0.1f,
    val mode: OrderAmplitudeMode = OrderAmplitudeMode.PEAK_INTERPOLATED,
    val minRpm: Float = 30f,
    val maxRpm: Float = 60000f,
) {
    init {
        require(firstOrder > 0f && firstOrder.isFinite()) {
            "firstOrder must be positive and finite, was $firstOrder"
        }
        require(lastOrder.isFinite() && lastOrder >= firstOrder) {
            "lastOrder must be finite and >= firstOrder, was $lastOrder"
        }
        require(orderStep > 0f && orderStep.isFinite()) {
            "orderStep must be positive and finite, was $orderStep"
        }
        require(bandHalfWidthOrders >= 0f && bandHalfWidthOrders.isFinite()) {
            "bandHalfWidthOrders must be finite and >= 0, was $bandHalfWidthOrders"
        }
        require(minRpm > 0f && minRpm.isFinite()) {
            "minRpm must be positive and finite, was $minRpm"
        }
        require(maxRpm.isFinite() && maxRpm >= minRpm) {
            "maxRpm must be finite and >= minRpm, was $maxRpm"
        }
        val slots = (lastOrder.toDouble() - firstOrder) / orderStep + ORDER_COUNT_EPSILON
        require(slots < MAX_ORDER_COUNT) {
            "an order range may hold at most $MAX_ORDER_COUNT orders"
        }
    }

    /** Number of evaluated orders: `floor((lastOrder - firstOrder) / orderStep) + 1`. */
    val orderCount: Int =
        floor((lastOrder.toDouble() - firstOrder) / orderStep + ORDER_COUNT_EPSILON).toInt() + 1

    /** Order labels of every evaluated order: `orders()[i] == firstOrder + i * orderStep`. */
    fun orders(): FloatArray = FloatArray(orderCount) { firstOrder + it * orderStep }

    companion object {
        /** Upper bound on [orderCount]; keeps waterfall rows and CSV headers bounded. */
        const val MAX_ORDER_COUNT = 500

        /** Absorbs float rounding such as `(20 - 1) / 0.1 = 189.99998`. */
        private const val ORDER_COUNT_EPSILON = 1e-4
    }
}

/**
 * One analysed frame: the shaft speed and the level of every order at that
 * instant.
 *
 * @property timestampMs frame timestamp in milliseconds (caller-defined epoch).
 * @property rpm shaft speed used for this frame.
 * @property levelsDb level per order in dBFS, aligned with the order axis of the
 *   accumulator/result; `NaN` marks an order whose centre frequency is at or
 *   above Nyquist (not measurable).
 * @property rpmEstimated true when [rpm] was estimated from a tracked peak
 *   instead of supplied by the user.
 */
data class OrderFrame(
    val timestampMs: Long,
    val rpm: Float,
    val levelsDb: List<Float>,
    val rpmEstimated: Boolean = false,
)

/**
 * Order waterfall data: the order axis plus one row per analysed frame.
 *
 * @property orders order labels, ascending.
 * @property frames rows in the order they were added.
 * @property config configuration used to produce the rows (kept for CSV and UI
 *   labelling).
 */
data class OrderSpectrumResult(
    val orders: List<Float>,
    val frames: List<OrderFrame>,
    val config: OrderAnalysisConfig,
) {
    /** Number of rows. */
    val frameCount: Int get() = frames.size

    /**
     * CSV text with header `timestamp_ms,rpm,rpm_estimated,order_<n>[,order_<n>...]`
     * and one line per frame: LF line endings, `Locale.US` decimals, rpm with
     * one decimal and levels with two decimals (dBFS). Unmeasurable (`NaN`)
     * orders are written as empty cells so the column count stays constant.
     */
    fun toCsv(): String {
        val builder = StringBuilder()
        builder.append("timestamp_ms,rpm,rpm_estimated")
        for (order in orders) {
            builder.append(",order_").append(orderLabel(order))
        }
        builder.append('\n')
        for (frame in frames) {
            builder.append(frame.timestampMs).append(',')
            builder.append(String.format(Locale.US, "%.1f", frame.rpm)).append(',')
            builder.append(if (frame.rpmEstimated) "true" else "false")
            for (level in frame.levelsDb) {
                builder.append(',')
                if (level.isFinite()) {
                    builder.append(String.format(Locale.US, "%.2f", level))
                }
            }
            builder.append('\n')
        }
        return builder.toString()
    }
}

/**
 * Incremental accumulator for order waterfalls (Beta).
 *
 * Feed one spectrum frame per instant together with the shaft speed, either
 * given manually ([addFrame]) or estimated from the strongest tracked peak
 * ([addFrameFromPeak]). Rows are kept in the order they were added, so the
 * caller should add frames in time order; the result is the `(time, rpm,
 * levels per order)` grid used for a waterfall or CSV export.
 *
 * Not thread-safe: drive it from a single analysis thread, or synchronise
 * externally.
 *
 * ```kotlin
 * val acc = OrderSpectrumAccumulator(OrderAnalysisConfig(firstOrder = 1f, lastOrder = 12f))
 * acc.addFrame(frame, rpm = 3000f)              // manual RPM
 * acc.addFrameFromPeak(frame, engineOrder = 1)  // RPM from the tracked fundamental
 * val result = acc.result()                     // result.orders + result.frames -> waterfall
 * val csv = acc.toCsv()                         // timestamp_ms,rpm,rpm_estimated,order_1,...
 * ```
 *
 * @param config order axis, band width, aggregation mode and RPM limits.
 */
class OrderSpectrumAccumulator(val config: OrderAnalysisConfig = OrderAnalysisConfig()) {
    private val frames = ArrayList<OrderFrame>()

    /** Order labels for every row of [result]: `orders[i] == config.firstOrder + i * config.orderStep`. */
    val orders: List<Float> = config.orders().toList()

    /** Number of rows accumulated so far. */
    val frameCount: Int get() = frames.size

    /** True while no frame has been accepted. */
    val isEmpty: Boolean get() = frames.isEmpty()

    /**
     * Evaluates [frame] at a known shaft speed and stores a row.
     *
     * @return the stored row, or null when [rpm] is not finite or outside
     *   `config.minRpm..config.maxRpm`; nothing is stored in that case.
     * @throws IllegalArgumentException when [frame] is not a full uniform FFT
     *   frame (see [OrderAnalyzer.orderLevels]).
     */
    fun addFrame(
        frame: SpectrumFrame,
        rpm: Float,
        timestampMs: Long = frame.timestampMs,
        rpmEstimated: Boolean = false,
    ): OrderFrame? {
        val levels = OrderAnalyzer.orderLevels(frame, rpm, config) ?: return null
        val row = OrderFrame(timestampMs, rpm, levels, rpmEstimated)
        frames.add(row)
        return row
    }

    /**
     * Estimates the shaft speed from the strongest peak of [frame] inside
     * `minHz..maxHz` and stores a row with [OrderFrame.rpmEstimated] set.
     *
     * Returns null (nothing stored) when the band holds no peak, when
     * [engineOrder] is below 1, or when the estimated speed falls outside
     * `config.minRpm..config.maxRpm`.
     *
     * @throws IllegalArgumentException when [frame] is not a full uniform FFT
     *   frame or the search band is invalid.
     */
    fun addFrameFromPeak(
        frame: SpectrumFrame,
        engineOrder: Int = 1,
        minHz: Float = OrderAnalyzer.DEFAULT_RPM_MIN_HZ,
        maxHz: Float = OrderAnalyzer.DEFAULT_RPM_MAX_HZ,
        timestampMs: Long = frame.timestampMs,
        window: WindowFunction = WindowFunction.VON_HANN,
    ): OrderFrame? {
        val rpm = OrderAnalyzer.estimateRpmFromFrame(frame, minHz, maxHz, engineOrder, window)
            ?: return null
        return addFrame(frame, rpm, timestampMs, rpmEstimated = true)
    }

    /** Drops every accumulated row; the configuration and order axis stay. */
    fun reset() {
        frames.clear()
    }

    /** Immutable snapshot of the current rows and the order axis. */
    fun result(): OrderSpectrumResult = OrderSpectrumResult(orders, frames.toList(), config)

    /** CSV text of [result]; see [OrderSpectrumResult.toCsv]. */
    fun toCsv(): String = result().toCsv()
}

/**
 * Order analysis (Beta): shaft-speed related spectral analysis for rotating
 * machinery (fans, motors, engines) without a tachometer.
 *
 * An order is a harmonic of the shaft rotation frequency:
 *
 * ```
 * order = frequency / (rpm / 60)        frequency = order * rpm / 60
 * ```
 *
 * so an order traces a straight line `f = order * rpm / 60` across a
 * speed ramp, while stationary resonances stay at a fixed frequency. There is
 * no tachometer: the caller supplies `rpm` per frame (manual entry) or derives
 * it from a tracked spectral peak with [rpmFromFundamentalHz] /
 * [estimateRpmFromFrame].
 *
 * Reference: rotational order tracking / order spectrum analysis of
 * rotating machinery (e.g. ISO 13373-2 / ISO 10816 series terminology); this
 * class is a pure spectral-order projection and does not implement a
 * tachometer resampling (computed order tracking).
 *
 * Limits:
 * - Only full uniform linear FFT frames are accepted ([SpectrumFrame.isUniformFft]
 *   and [SpectrumFrame.isFullSpectrum]); log/constant-Q frames are rejected.
 * - The order resolution is the frame's frequency resolution divided by the
 *   rotation frequency (`binWidthHz / (rpm / 60)` orders). At low RPM or short
 *   frames an order band can be narrower than one bin; the nearest bin is then
 *   used and the reading is only as precise as that bin (see
 *   [orderLevels]).
 * - RPM estimated from a peak locks onto the strongest peak in the search
 *   band, which may be a harmonic of the rotation; pass the harmonic's order
 *   as `engineOrder` when that is known.
 * - Orders at or above Nyquist read `NaN`.
 */
object OrderAnalyzer {
    /** Default lower edge of the peak-search band used for RPM estimation (Hz). */
    const val DEFAULT_RPM_MIN_HZ = 20f

    /** Default upper edge of the peak-search band used for RPM estimation (Hz). */
    const val DEFAULT_RPM_MAX_HZ = 500f

    /**
     * Converts a fundamental (order-1) frequency to shaft speed:
     * `rpm = 60 * fundamentalHz / engineOrder`.
     *
     * Use [engineOrder] > 1 when the tracked peak is a known harmonic of the
     * rotation (for example an engine's firing frequency).
     *
     * @return shaft speed, or null when an input is not positive and finite.
     */
    fun rpmFromFundamentalHz(fundamentalHz: Float, engineOrder: Int = 1): Float? {
        if (!fundamentalHz.isFinite() || fundamentalHz <= 0f || engineOrder < 1) return null
        val rpm = 60.0 * fundamentalHz / engineOrder
        return if (rpm.isFinite() && rpm > 0.0) rpm.toFloat() else null
    }

    /**
     * Inverse of [rpmFromFundamentalHz]: `fundamentalHz = rpm * engineOrder / 60`.
     *
     * @return fundamental frequency in Hz, or null when an input is not
     *   positive and finite.
     */
    fun fundamentalHzFromRpm(rpm: Float, engineOrder: Int = 1): Float? {
        if (!rpm.isFinite() || rpm <= 0f || engineOrder < 1) return null
        val hz = rpm.toDouble() * engineOrder / 60.0
        return if (hz.isFinite() && hz > 0.0) hz.toFloat() else null
    }

    /**
     * `order = frequencyHz / (rpm / 60)`; null when an input is not positive
     * and finite.
     */
    fun orderOfFrequency(frequencyHz: Float, rpm: Float): Float? {
        if (!frequencyHz.isFinite() || frequencyHz <= 0f || !rpm.isFinite() || rpm <= 0f) return null
        val order = frequencyHz.toDouble() * 60.0 / rpm
        return if (order.isFinite() && order > 0.0) order.toFloat() else null
    }

    /**
     * `frequency = order * rpm / 60`; null when an input is not positive and
     * finite.
     */
    fun frequencyOfOrder(order: Float, rpm: Float): Float? {
        if (!order.isFinite() || order <= 0f || !rpm.isFinite() || rpm <= 0f) return null
        val hz = order.toDouble() * rpm / 60.0
        return if (hz.isFinite() && hz > 0.0) hz.toFloat() else null
    }

    /**
     * Estimates the shaft speed from the strongest spectral peak of [frame]
     * inside `minHz..maxHz`.
     *
     * The peak is located by [PeakDetector.findPeaks] (parabolic refinement on
     * the log-magnitude bins) and converted with [rpmFromFundamentalHz] using
     * [engineOrder]. The strongest peak is not necessarily order 1: pass the
     * harmonic's order as [engineOrder] when a higher harmonic dominates, or
     * narrow the search band to the tracked peak.
     *
     * @return estimated RPM, or null when the band holds no peak or
     *   [engineOrder] is below 1.
     * @throws IllegalArgumentException when [frame] is not a full uniform FFT
     *   frame with `fftSize / 2 + 1` bins, or when the search band is invalid.
     */
    fun estimateRpmFromFrame(
        frame: SpectrumFrame,
        minHz: Float = DEFAULT_RPM_MIN_HZ,
        maxHz: Float = DEFAULT_RPM_MAX_HZ,
        engineOrder: Int = 1,
        window: WindowFunction = WindowFunction.VON_HANN,
    ): Float? {
        require(minHz > 0f && minHz.isFinite()) {
            "minHz must be positive and finite, was $minHz"
        }
        require(maxHz.isFinite() && maxHz > minHz) {
            "maxHz must be finite and greater than minHz, was $maxHz"
        }
        requireOrderFrame(frame)
        if (engineOrder < 1) return null
        val peak = PeakDetector.findPeaks(
            frame,
            minHz = minHz,
            maxHz = maxHz,
            maxPeaks = 1,
            window = window,
        ).firstOrNull() ?: return null
        return rpmFromFundamentalHz(peak.frequencyHz, engineOrder)
    }

    /**
     * Evaluates every configured order of [frame] at [rpm].
     *
     * Order `o` is expected at `o * rpm / 60` Hz. Its band
     * `[(o - half) * f1, (o + half) * f1]` (`f1 = rpm / 60`, clipped to
     * `0..Nyquist`) is converted to bin indices with `ceil`/`floor` of
     * `frequency / binWidthHz`; when no bin centre falls inside the band the
     * bin nearest to `o * f1` is used, so narrow bands still give a reading
     * limited only by the frame's frequency resolution. Bands wider than one
     * bin aggregate their bins as described in [OrderAmplitudeMode].
     *
     * Orders whose centre frequency is at or above Nyquist get `Float.NaN`.
     *
     * @return one level per order in dBFS (aligned with `config.orders()`), or
     *   null when [rpm] is not finite or outside `config.minRpm..config.maxRpm`.
     * @throws IllegalArgumentException when [frame] is not a full uniform FFT
     *   frame with `fftSize / 2 + 1` bins.
     */
    fun orderLevels(
        frame: SpectrumFrame,
        rpm: Float,
        config: OrderAnalysisConfig = OrderAnalysisConfig(),
    ): List<Float>? {
        requireOrderFrame(frame)
        if (!rpm.isFinite() || rpm < config.minRpm || rpm > config.maxRpm) return null
        val db = frame.binsDb
        val lastBin = db.size - 1
        val binWidth = frame.binWidthHz.toDouble()
        val nyquist = frame.sampleRate / 2f
        val fundamentalHz = rpm / 60.0
        val half = config.bandHalfWidthOrders.toDouble()
        val orders = config.orders()
        val levels = ArrayList<Float>(orders.size)
        for (order in orders) {
            val centerHz = order * fundamentalHz
            if (centerHz >= nyquist) {
                levels.add(Float.NaN)
                continue
            }
            val lowHz = ((order - half) * fundamentalHz).coerceAtLeast(0.0)
            val highHz = minOf((order + half) * fundamentalHz, nyquist.toDouble())
            var lo = ceil(lowHz / binWidth).toInt().coerceIn(0, lastBin)
            var hi = floor(highHz / binWidth).toInt().coerceIn(0, lastBin)
            if (lo > hi) {
                val nearest = (centerHz / binWidth).roundToInt().coerceIn(0, lastBin)
                lo = nearest
                hi = nearest
            }
            levels.add(bandLevel(db, lo, hi, config.mode))
        }
        return levels
    }

    private fun bandLevel(db: FloatArray, lo: Int, hi: Int, mode: OrderAmplitudeMode): Float =
        when (mode) {
            OrderAmplitudeMode.PEAK -> maxLevel(db, lo, hi)
            OrderAmplitudeMode.PEAK_INTERPOLATED -> interpolatedPeakLevel(db, argMaxBin(db, lo, hi))
            OrderAmplitudeMode.BAND_POWER -> {
                var power = 0.0
                for (i in lo..hi) power += 10.0.pow(db[i] / 10.0)
                if (power > 0.0) (10.0 * log10(power)).toFloat() else Float.NaN
            }
        }

    private fun maxLevel(db: FloatArray, lo: Int, hi: Int): Float {
        var best = db[lo]
        for (i in lo + 1..hi) {
            if (db[i] > best) best = db[i]
        }
        return best
    }

    private fun argMaxBin(db: FloatArray, lo: Int, hi: Int): Int {
        var best = lo
        for (i in lo + 1..hi) {
            if (db[i] > db[best]) best = i
        }
        return best
    }

    private fun interpolatedPeakLevel(db: FloatArray, peakBin: Int): Float {
        val last = db.size - 1
        if (peakBin <= 0 || peakBin >= last) return db[peakBin]
        val a = db[peakBin - 1]
        val b = db[peakBin]
        val c = db[peakBin + 1]
        if (!(b >= a && b >= c)) return b
        if (!a.isFinite() || !b.isFinite() || !c.isFinite()) return b
        val denominator = a - 2f * b + c
        if (denominator >= 0f) return b
        val delta = 0.5f * (a - c) / denominator
        val refined = b + 0.25f * (c - a) * delta
        return if (refined.isFinite()) refined else b
    }

    private fun requireOrderFrame(frame: SpectrumFrame) {
        require(frame.isUniformFft) {
            "order analysis requires a uniform FFT frame (binFrequenciesHz must be null)"
        }
        require(frame.isFullSpectrum) {
            "order analysis requires a full-spectrum frame (computedRange must cover every bin)"
        }
        require(frame.sampleRate > 0 && frame.binWidthHz > 0f) {
            "frame sampleRate must be positive, was ${frame.sampleRate}"
        }
        require(frame.binCount == frame.fftSize / 2 + 1) {
            "uniform FFT frame must hold fftSize/2 + 1 bins, got ${frame.binCount} for fftSize ${frame.fftSize}"
        }
    }
}

/** Order column label: `1`, `2.5`, ... without trailing zeros. */
private fun orderLabel(order: Float): String =
    if (order == floor(order)) {
        order.roundToInt().toString()
    } else {
        String.format(Locale.US, "%.3f", order).trimEnd('0').trimEnd('.')
    }
