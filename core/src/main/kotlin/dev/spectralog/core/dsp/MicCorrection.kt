package dev.spectralog.core.dsp

import java.security.MessageDigest
import java.util.Collections
import kotlin.math.log10

/**
 * One point of a microphone frequency-response correction curve.
 *
 * @property frequencyHz acoustic frequency in hertz; parsed curves only contain
 *   finite, strictly increasing, positive frequencies.
 * @property gainDb gain in decibels added to spectrum levels at this frequency:
 *   positive boosts, negative cuts. The inverse direction is selected per call
 *   with `invert` on [MicCorrectionCurve.apply] / [MicCorrectionCurve.applyToDb],
 *   not by negating the stored gains.
 */
data class MicCorrectionPoint(val frequencyHz: Float, val gainDb: Float)

/**
 * Immutable microphone frequency-response correction curve.
 *
 * The curve is an analysis/display overlay for [SpectrumFrame]s and scalar dB
 * readings. Applying it never mutates a frame, the raw PCM capture or any file;
 * [apply] always returns a new frame and the original frame's arrays are left
 * untouched. Parsed curves are normalized to strictly ascending frequencies.
 *
 * Instances are thread-safe: [points] is an unmodifiable list, all other state
 * is immutable, and [gainDbAt], [applyToDb] and [apply] keep no shared mutable
 * state (no caches, no scratch arrays).
 *
 * Interpolation is linear in gain (dB) against the base-10 logarithm of
 * frequency, which is the usual way microphone calibration curves are read.
 * Frequencies outside the calibrated range are clamped to the nearest endpoint.
 * Non-finite input frequencies are treated as neutral (0 dB gain).
 *
 * @property points calibration points in strictly ascending frequency order.
 * @property sha256 lowercase hex SHA-256 of the exact CSV text passed to
 *   [parseCsv] (UTF-8 bytes, before any trimming or normalization). It is an
 *   identity for the imported file content, so two files that parse to the same
 *   points but differ in whitespace, comments or line endings still have
 *   different hashes.
 */
class MicCorrectionCurve private constructor(
    val points: List<MicCorrectionPoint>,
    val sha256: String,
) {
    init {
        require(points.size >= MIN_POINTS) {
            "A mic correction curve needs at least $MIN_POINTS points, got ${points.size}"
        }
        for (i in points.indices) {
            val point = points[i]
            require(point.frequencyHz.isFinite() && point.frequencyHz > 0f) {
                "Point $i frequency must be finite and > 0 Hz, got ${point.frequencyHz}"
            }
            require(point.gainDb.isFinite()) {
                "Point $i gain must be finite, got ${point.gainDb}"
            }
            if (i > 0) {
                require(point.frequencyHz > points[i - 1].frequencyHz) {
                    "Point $i frequency ${point.frequencyHz} Hz must be greater than " +
                        "the previous ${points[i - 1].frequencyHz} Hz"
                }
            }
        }
        require(SHA256_HEX.matches(sha256)) {
            "sha256 must be 64 lowercase hex characters, got '$sha256'"
        }
    }

    /** Lowest calibrated frequency (the first point's frequency). */
    val minFrequencyHz: Float = points.first().frequencyHz

    /** Highest calibrated frequency (the last point's frequency). */
    val maxFrequencyHz: Float = points.last().frequencyHz

    /** Smallest gain in the curve, which need not be at either endpoint. */
    val minGainDb: Float = points.minOf { it.gainDb }

    /** Largest gain in the curve, which need not be at either endpoint. */
    val maxGainDb: Float = points.maxOf { it.gainDb }

    /**
     * Interpolated correction gain in dB at [frequencyHz].
     *
     * The gain is interpolated linearly against `log10(frequency)` between the
     * two surrounding calibration points. Frequencies at or below [minFrequencyHz]
     * return the first point's gain, and frequencies at or above [maxFrequencyHz]
     * return the last point's gain. Frequencies exactly equal to a calibration
     * point return that point's gain exactly.
     *
     * A non-finite [frequencyHz] (NaN or +/-Infinity) is not a usable bin
     * frequency, so it returns `0f` (neutral gain); callers that need to reject
     * such input should validate it themselves. The result for a finite
     * frequency is always finite and lies between [minGainDb] and [maxGainDb].
     */
    fun gainDbAt(frequencyHz: Float): Float {
        if (!frequencyHz.isFinite()) return 0f
        val first = points.first()
        val last = points.last()
        if (frequencyHz <= first.frequencyHz) return first.gainDb
        if (frequencyHz >= last.frequencyHz) return last.gainDb

        // Find lo with points[lo].frequencyHz < frequencyHz < points[lo + 1].frequencyHz.
        var lo = 0
        var hi = points.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (points[mid].frequencyHz <= frequencyHz) lo = mid else hi = mid
        }
        val lower = points[lo]
        val upper = points[hi]
        if (frequencyHz == lower.frequencyHz) return lower.gainDb
        if (frequencyHz == upper.frequencyHz) return upper.gainDb

        val x = log10(frequencyHz.toDouble())
        val xLower = log10(lower.frequencyHz.toDouble())
        val xUpper = log10(upper.frequencyHz.toDouble())
        val t = ((x - xLower) / (xUpper - xLower)).coerceIn(0.0, 1.0)
        // Compute the blend in Double so subtracting two large but finite Float
        // gains can never overflow to Infinity.
        val gain = lower.gainDb.toDouble() + t * (upper.gainDb.toDouble() - lower.gainDb.toDouble())
        return gain.toFloat()
    }

    /**
     * Applies the curve to a single level reading in dB (for example a peak,
     * RMS or percentile statistic) at [frequencyHz].
     *
     * Adds [gainDbAt]`(frequencyHz)` when [invert] is false and subtracts it
     * when [invert] is true. Non-finite [db] values are returned unchanged.
     *
     * @throws IllegalArgumentException if the corrected value would not be
     *   finite (only possible if adding the gain overflows a Float).
     */
    fun applyToDb(db: Float, frequencyHz: Float, invert: Boolean = false): Float {
        if (!db.isFinite()) return db
        val gain = gainDbAt(frequencyHz)
        val corrected = if (invert) db - gain else db + gain
        require(corrected.isFinite()) {
            "Corrected level is not finite (input $db dB, gain $gain dB, invert=$invert)"
        }
        return corrected
    }

    /**
     * Returns a corrected copy of [frame] with the per-bin curve gain added to
     * [SpectrumFrame.binsDb] (subtracted when [invert] is true).
     *
     * Bin frequencies are taken from [SpectrumFrame.binFrequenciesHz] for
     * non-uniform frames (for example 1/3-octave or CQT bands) and from
     * `bin * sampleRate / fftSize` for uniform FFT frames, including the DC bin
     * at 0 Hz (which clamps to the first calibration point). Bins whose level
     * is non-finite (NaN or +/-Infinity) are copied to the result unchanged.
     * Bins whose frequency is non-finite get the neutral 0 dB gain, so they are
     * effectively unchanged as well.
     *
     * The result is a new [SpectrumFrame] that preserves [SpectrumFrame.sampleRate],
     * [SpectrumFrame.fftSize], [SpectrumFrame.timestampMs] and
     * [SpectrumFrame.analysisMode]; its `binsDb` and `binFrequenciesHz` arrays
     * are new copies. [frame] and its arrays are never modified.
     *
     * @throws IllegalArgumentException if a corrected bin would not be finite
     *   (only possible if adding the gain overflows a Float).
     */
    fun apply(frame: SpectrumFrame, invert: Boolean = false): SpectrumFrame {
        val source = frame.binsDb
        val corrected = FloatArray(source.size)
        for (i in source.indices) {
            val db = source[i]
            corrected[i] = if (db.isFinite()) {
                applyToDb(db, frame.frequencyOfBin(i), invert)
            } else {
                db
            }
        }
        return SpectrumFrame(
            sampleRate = frame.sampleRate,
            fftSize = frame.fftSize,
            binsDb = corrected,
            timestampMs = frame.timestampMs,
            binFrequenciesHz = frame.binFrequenciesHz?.copyOf(),
            analysisMode = frame.analysisMode,
            provenance = frame.provenance,
            computedRange = frame.computedRange,
        )
    }

    companion object {
        /** Minimum number of calibration points a parsed curve must have. */
        const val MIN_POINTS = 2

        /** Maximum number of calibration points [parseCsv] accepts (bounds memory use). */
        const val MAX_POINTS = 4096

        private const val UTF8_BOM = '\uFEFF'
        private const val HEX_DIGITS = "0123456789abcdef"

        /** Plain decimal notation with '.' as decimal separator, optional exponent. */
        private val DECIMAL_NUMBER = Regex("""[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?""")

        /** Literal non-finite tokens that get a dedicated "must be finite" error. */
        private val NON_FINITE_TOKEN = Regex("""[+-]?(?:nan|inf|infinity)""", RegexOption.IGNORE_CASE)

        private val SHA256_HEX = Regex("[0-9a-f]{64}")

        /**
         * Parses a microphone correction curve from CSV [text].
         *
         * Accepted format:
         * - One calibration point per line: `frequency_hz,gain_db` (or with `;`
         *   as the delimiter, e.g. `frequency_hz;gain_db`).
         * - The delimiter is inferred once from the first line that is neither
         *   blank nor a comment: `;` if that line contains a semicolon, otherwise
         *   `,`. The same delimiter is used for every data row.
         * - Blank lines and lines whose first non-whitespace character is `#`
         *   are ignored. Leading and trailing whitespace is trimmed from every
         *   line and from every field. A leading UTF-8 byte-order mark is ignored.
         * - The first remaining line is an optional header when its first two
         *   fields are not numbers (for example `freq_hz,gain_db` or
         *   `frequency,gain`); it is skipped. Every later line must be a data row.
         * - Data rows must contain exactly two numbers. Numbers use `.` as the
         *   decimal separator and may use exponent notation (`1e3`, `-2.5E-1`).
         *   Locale-specific decimal commas are not supported: with `;` as the
         *   delimiter a gain such as `0,5` is rejected as unparsable rather than
         *   read as 0.5.
         * - Frequencies must be finite and > 0 and strictly increasing in file
         *   order (duplicates and decreasing rows are rejected); gains must be
         *   finite. At least [MIN_POINTS] and at most [MAX_POINTS] points are
         *   accepted.
         *
         * The returned curve's [MicCorrectionCurve.sha256] is the lowercase hex
         * SHA-256 of [text]'s exact UTF-8 bytes, before any trimming, comment
         * skipping or line-ending normalization.
         *
         * @throws IllegalArgumentException with a line-specific message when the
         *   text has no data rows, fewer than [MIN_POINTS] points, too many
         *   points, an unparsable row, non-finite or non-positive frequencies,
         *   non-finite gains, or non-increasing frequencies.
         */
        fun parseCsv(text: String): MicCorrectionCurve {
            val parsed = ArrayList<MicCorrectionPoint>()
            var delimiter: Char? = null
            var firstContentLine = true
            var lineNumber = 0

            for (rawLine in text.lineSequence()) {
                lineNumber++
                val raw = if (lineNumber == 1) rawLine.removePrefix(UTF8_BOM.toString()) else rawLine
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue

                // The delimiter comes from the first content line and is then fixed.
                val activeDelimiter = delimiter ?: (if (line.contains(';')) ';' else ',').also { delimiter = it }
                val fields = line.split(activeDelimiter).map { it.trim() }

                if (firstContentLine) {
                    firstContentLine = false
                    // A header is a leading line whose first two columns are not numbers.
                    // Rows that start with a number are always data, so a malformed first
                    // data row is reported instead of being silently skipped as a header.
                    if (fields.size >= 2 && !looksNumeric(fields[0]) && !looksNumeric(fields[1])) continue
                }

                if (fields.size != 2) {
                    throw IllegalArgumentException(
                        "Line $lineNumber: expected 2 columns (frequency_hz${activeDelimiter}gain_db) " +
                            "but found ${fields.size}: \"$line\"",
                    )
                }
                if (parsed.size >= MAX_POINTS) {
                    throw IllegalArgumentException(
                        "Line $lineNumber: too many points; a curve supports at most $MAX_POINTS points",
                    )
                }

                val frequencyHz = parseNumber(fields[0], lineNumber, "frequency")
                val gainDb = parseNumber(fields[1], lineNumber, "gain")
                if (frequencyHz <= 0f) {
                    throw IllegalArgumentException(
                        "Line $lineNumber: frequency must be > 0 Hz, got ${fields[0]}",
                    )
                }
                val previous = parsed.lastOrNull()
                if (previous != null && frequencyHz <= previous.frequencyHz) {
                    throw IllegalArgumentException(
                        "Line $lineNumber: frequencies must be strictly increasing, got ${fields[0]} Hz " +
                            "after ${previous.frequencyHz} Hz",
                    )
                }
                parsed.add(MicCorrectionPoint(frequencyHz, gainDb))
            }

            if (parsed.isEmpty()) {
                throw IllegalArgumentException(
                    "Mic correction CSV contains no data rows (expected frequency_hz,gain_db " +
                        "or frequency_hz;gain_db rows)",
                )
            }
            if (parsed.size < MIN_POINTS) {
                throw IllegalArgumentException(
                    "Mic correction CSV needs at least $MIN_POINTS points, got ${parsed.size}",
                )
            }

            val immutablePoints: List<MicCorrectionPoint> = Collections.unmodifiableList(parsed)
            return MicCorrectionCurve(immutablePoints, sha256Hex(text))
        }

        private fun looksNumeric(token: String): Boolean =
            DECIMAL_NUMBER.matches(token) || NON_FINITE_TOKEN.matches(token)

        private fun parseNumber(token: String, lineNumber: Int, what: String): Float {
            val isDecimal = DECIMAL_NUMBER.matches(token)
            val isNonFiniteLiteral = !isDecimal && NON_FINITE_TOKEN.matches(token)
            if (!isDecimal && !isNonFiniteLiteral) {
                throw IllegalArgumentException(
                    "Line $lineNumber: cannot parse $what \"$token\" as a decimal number " +
                        "(use '.' as the decimal separator)",
                )
            }
            val value = token.toFloatOrNull()
            if (value == null || !value.isFinite()) {
                throw IllegalArgumentException("Line $lineNumber: $what must be finite, got \"$token\"")
            }
            return value
        }

        private fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val hex = StringBuilder(digest.size * 2)
            for (byte in digest) {
                val value = byte.toInt()
                hex.append(HEX_DIGITS[(value ushr 4) and 0x0F])
                hex.append(HEX_DIGITS[value and 0x0F])
            }
            return hex.toString()
        }
    }
}
