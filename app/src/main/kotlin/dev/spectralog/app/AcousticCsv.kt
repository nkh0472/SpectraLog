package dev.spectralog.app

import dev.spectralog.core.acoustics.OrderSpectrumResult
import dev.spectralog.core.acoustics.RoomModeResult
import dev.spectralog.core.acoustics.Rt60Result
import dev.spectralog.core.acoustics.ThdSweepPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CSV builders for the four acoustic measurement screens. Every document starts
 * with human-readable `# key: value` metadata lines (local timestamp, sample
 * rate, settings, scope notes) followed by the column header and data rows.
 * Line endings are LF, decimals use `Locale.US`, and unavailable values are
 * empty cells so the column count never changes.
 */
internal object AcousticCsv {

    const val RPM_SOURCE_MANUAL = "manual"
    const val RPM_SOURCE_PEAK = "peak_estimate"

    private const val TIMESTAMP_PATTERN = "yyyy-MM-dd HH:mm:ss"
    private const val FILE_TIMESTAMP_PATTERN = "yyyyMMdd-HHmmss"

    /** Human-readable local timestamp, e.g. `2026-12-29 20:30:00`. */
    fun timestamp(epochMs: Long): String =
        SimpleDateFormat(TIMESTAMP_PATTERN, Locale.US).format(Date(epochMs))

    /** Suggested file name carrying the export timestamp. */
    fun fileName(prefix: String, epochMs: Long): String =
        "spectralog-$prefix-" +
            SimpleDateFormat(FILE_TIMESTAMP_PATTERN, Locale.US).format(Date(epochMs)) +
            ".csv"

    /** RT60 octave band table plus metadata (decay start, sample rate, note). */
    fun rt60(result: Rt60Result, generatedAtMs: Long, newline: String = "\n"): String {
        val text = StringBuilder(512)
        text.append("# SpectraLog RT60").append(newline)
        text.append("# generated_at: ").append(timestamp(generatedAtMs)).append(newline)
        text.append("# sample_rate_hz: ").append(result.sampleRate).append(newline)
        text.append("# decay_start_s: ")
            .append(String.format(Locale.US, "%.3f", result.startSample.toDouble() / result.sampleRate))
            .append(newline)
        text.append("# decay_start_auto: ")
            .append(if (result.startDetected) "true" else "false")
            .append(newline)
        text.append("# note: uncalibrated microphone; bands are octave bands")
            .append(newline)
        text.append(
            "band,center_hz,lower_hz,upper_hz,edt_s,t20_s,t30_s," +
                "edt_r2,t20_r2,t30_r2,decay_range_db,noise_floor_db",
        ).append(newline)
        for (band in result.bands) {
            text.append("octave,")
            text.append(num(band.centerHz, 1)).append(',')
            text.append(num(band.lowerHz, 1)).append(',')
            text.append(num(band.upperHz, 1)).append(',')
            text.append(num(band.edtSeconds, 3)).append(',')
            text.append(num(band.t20Seconds, 3)).append(',')
            text.append(num(band.t30Seconds, 3)).append(',')
            text.append(num(band.edtRSquared, 4)).append(',')
            text.append(num(band.t20RSquared, 4)).append(',')
            text.append(num(band.t30RSquared, 4)).append(',')
            text.append(num(band.decayRangeDb, 2)).append(',')
            text.append(num(band.noiseFloorDb, 2))
            text.append(newline)
        }
        return text.toString()
    }

    /** Room mode table plus metadata (segments, bin width, noise floor, FFT size). */
    fun roomModes(
        result: RoomModeResult,
        sampleRate: Int,
        fftSize: Int,
        generatedAtMs: Long,
        newline: String = "\n",
    ): String {
        val text = StringBuilder(512)
        text.append("# SpectraLog room modes").append(newline)
        text.append("# generated_at: ").append(timestamp(generatedAtMs)).append(newline)
        text.append("# sample_rate_hz: ").append(sampleRate).append(newline)
        text.append("# fft_size: ").append(fftSize).append(newline)
        text.append("# segments: ").append(result.segmentCount).append(newline)
        text.append("# bin_width_hz: ").append(num(result.binWidthHz, 3)).append(newline)
        text.append("# noise_floor_db: ").append(num(result.noiseFloorDb, 2)).append(newline)
        text.append("# note: uncalibrated microphone; levels are relative to the averaged spectrum")
            .append(newline)
        text.append("frequency_hz,level_db,bandwidth_hz,q,resolution_limited").append(newline)
        for (mode in result.modes) {
            text.append(num(mode.frequencyHz, 2)).append(',')
            text.append(num(mode.levelDb, 2)).append(',')
            text.append(num(mode.bandwidthHz, 2)).append(',')
            text.append(num(mode.q, 2)).append(',')
            text.append(if (mode.resolutionLimited) "true" else "false")
            text.append(newline)
        }
        return text.toString()
    }

    /** THD sweep table plus metadata (sample rate, harmonic count, window). */
    fun thdSweep(
        points: List<ThdSweepPoint>,
        sampleRate: Int,
        maxHarmonic: Int,
        generatedAtMs: Long,
        newline: String = "\n",
    ): String {
        val text = StringBuilder(256 + points.size * 64)
        text.append("# SpectraLog THD sweep").append(newline)
        text.append("# generated_at: ").append(timestamp(generatedAtMs)).append(newline)
        text.append("# sample_rate_hz: ").append(sampleRate).append(newline)
        text.append("# max_harmonic: ").append(maxHarmonic).append(newline)
        text.append("# window: FLAT_TOP").append(newline)
        text.append("# note: uncalibrated microphone; paths include speaker, room and microphone")
            .append(newline)
        text.append(
            "frequency_hz,fundamental_level_db,thd_percent,thd_db," +
                "thd_plus_noise_percent,thd_plus_noise_db",
        ).append(newline)
        for (point in points) {
            text.append(num(point.frequencyHz, 2)).append(',')
            text.append(num(point.fundamentalLevelDb, 2)).append(',')
            text.append(num(point.thdPercent, 4)).append(',')
            text.append(num(point.thdDb, 2)).append(',')
            text.append(num(point.thdPlusNoisePercent, 4)).append(',')
            text.append(num(point.thdPlusNoiseDb, 2))
            text.append(newline)
        }
        return text.toString()
    }

    /**
     * Order analysis CSV (Beta). Metadata lines carry the Beta scope note and
     * RPM source, then the core accumulator's own frame grid is appended
     * verbatim (`timestamp_ms,rpm,rpm_estimated,order_<n>...`).
     */
    fun orderAnalysis(
        result: OrderSpectrumResult,
        rpmSource: String,
        engineOrder: Int,
        sampleRate: Int,
        fftSize: Int,
        generatedAtMs: Long,
    ): String {
        val text = StringBuilder(256 + result.frameCount * 128)
        text.append("# SpectraLog order analysis (Beta)").append('\n')
        text.append("# generated_at: ").append(timestamp(generatedAtMs)).append('\n')
        text.append("# beta: no tachometer; one static RPM per frame; low-RPM resolution is limited")
            .append('\n')
        text.append("# rpm_source: ").append(rpmSource).append('\n')
        text.append("# engine_order: ").append(engineOrder).append('\n')
        text.append("# sample_rate_hz: ").append(sampleRate).append('\n')
        text.append("# fft_size: ").append(fftSize).append('\n')
        text.append(result.toCsv())
        return text.toString()
    }

    private fun num(value: Float?, decimals: Int): String {
        if (value == null || !value.isFinite()) return ""
        return String.format(Locale.US, "%.${decimals}f", value)
    }
}
