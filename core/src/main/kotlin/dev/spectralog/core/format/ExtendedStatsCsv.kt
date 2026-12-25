package dev.spectralog.core.format

import dev.spectralog.core.dsp.PeakDetector
import dev.spectralog.core.dsp.PitchDetector
import dev.spectralog.core.dsp.PitchStatus
import dev.spectralog.core.dsp.RobustNoiseFloorStats
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.WindowFunction
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.psdNoiseFloor
import dev.spectralog.core.dsp.robustNoiseFloorStats
import java.io.File
import java.io.OutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

/**
 * Versioned single-row extended statistics CSV for a recorded SPLG file.
 *
 * The CSV is only produced on an explicit user export; recording itself is unaffected. It has
 * exactly one header line and one data row, encoded as UTF-8 with `\n` line endings and
 * [Locale.US] number formatting. Consumers must look columns up by name, not by position.
 * Unavailable or non-finite values are written as an empty field, never as `NaN` or
 * `Infinity`; numeric values are written with two decimals and `schema_version` as an integer.
 * Adding columns is a schema change and must increment [SCHEMA_VERSION].
 *
 * Column order:
 * `schema_version,leq_dbfs,l10_dbfs,l50_dbfs,l90_dbfs,crest_db,psd_noise_floor_dbfs_hz,`
 * `noise_floor_p10_dbfs,noise_floor_p20_dbfs,noise_floor_median_dbfs,noise_floor_p90_dbfs,`
 * `noise_floor_mad_db,peak_confidence,harmonicity_score`
 *
 * Analysis details:
 * - The file is validated strictly with [SplgFormat.verify] before any sample is read; an
 *   invalid file throws [IllegalArgumentException] carrying the verification error. PCM16 is
 *   then decoded through [SplgReader] as mono samples normalized by `short / 32768`.
 * - Overall level (`leq_dbfs`) is `10 * log10(mean square)` over the whole capture, floored at
 *   -160 dBFS; a capture with no samples is treated as silence. `crest_db` is the overall peak
 *   sample level (`20 * log10(max |sample|)`, floored at -160 dBFS) minus `leq_dbfs`.
 * - `l10_dbfs`, `l50_dbfs` and `l90_dbfs` are percentile levels of the per-non-overlapping
 *   1000 ms window RMS levels (a final non-empty partial window is included; each level uses
 *   the same -160 dBFS floor). With the window levels sorted ascending, `Lp` is the level
 *   exceeded `p` percent of the time at index `floor((n - 1) * (1 - p / 100))`, so
 *   `L10 >= L50 >= L90`. A capture with no windows (zero frames) reports all three as null.
 * - FFT analysis uses frames of `fftSize` samples taken every `hopFrames` (default 50 % hop)
 *   with [SpectrumAnalyzer] and the timestamp `frameStart * 1000 / sampleRate` ms. A capture
 *   shorter than `fftSize` has zero analysis frames and therefore no FFT-derived values.
 * - `psd_noise_floor_dbfs_hz` is the lower-index median of the per-frame finite, applicable
 *   [psdNoiseFloor] values for the band `[minHz, maxHz]` (`maxHz` defaults to Nyquist).
 * - The five noise-floor fields are the lower-index medians across frames of the per-frame
 *   [robustNoiseFloorStats] values (`p10`, `p20`, `p50`/median, `p90` and raw MAD).
 *   "Lower-index median" matches the convention of [robustNoiseFloorStats]: sort ascending and
 *   take index `floor(n * 0.5)` without interpolation.
 * - `peak_confidence` is the [PeakDetector] confidence of the strongest (highest-dB) spectral
 *   peak found across all analyzed frames, searching `[minHz, Nyquist]` with `maxPeaks = 1`.
 *   It is null when no frame has a peak.
 * - `harmonicity_score` is computed on a bounded sample of analysis frames so that exporting a
 *   long recording stays practical: the first analysis frame, then every 10th frame (frame
 *   indices 0, 10, 20, ...). It is the lower-index median of the [PitchDetector] confidences of
 *   those sampled frames whose status is [PitchStatus.OK]. It is the existing tuner's YIN-based
 *   harmonicity confidence proxy, not a new diagnosis; it is null when no sampled frame is OK
 *   or when `fftSize` is shorter than [PitchDetector.minimumFrameSize].
 * - When [Options.micCorrection] is supplied, its gain curve is applied to every FFT
 *   [dev.spectralog.core.dsp.SpectrumFrame] before PSD, robust noise-floor and peak analysis.
 *   This shifts only FFT-derived columns; overall/percentile levels, crest factor and
 *   harmonicity stay measured from the unmodified time-domain samples.
 *
 * Resources opened here ([SplgReader], [SpectrumAnalyzer] and [PitchDetector]) are always
 * closed. The caller owns [OutputStream] passed to [write]: it is flushed but never closed.
 */
object ExtendedStatsCsv {
    /** Version of the extended statistics CSV schema. Bump when columns change. */
    const val SCHEMA_VERSION = 1

    private const val HEADER =
        "schema_version,leq_dbfs,l10_dbfs,l50_dbfs,l90_dbfs,crest_db," +
            "psd_noise_floor_dbfs_hz,noise_floor_p10_dbfs,noise_floor_p20_dbfs," +
            "noise_floor_median_dbfs,noise_floor_p90_dbfs,noise_floor_mad_db," +
            "peak_confidence,harmonicity_score"

    /** Decimal value used for silence and as the floor for every dB level. */
    private const val SILENCE_FLOOR_DB = -160f

    /**
     * Harmonicity (pitch) analysis is throttled to the first analysis frame and then every
     * [HARMONICITY_FRAME_STRIDE]th frame. Pitch detection is the most expensive part of the
     * export (YIN is roughly O(fftSize * sampleRate / 40) per frame), so running it on every
     * frame would be impractical for long recordings.
     */
    private const val HARMONICITY_FRAME_STRIDE = 10

    /**
     * Analysis configuration.
     *
     * @property fftSize FFT frame length; must be a power of two >= 8 (the JVM FFT engine used
     *   by [SpectrumAnalyzer]).
     * @property window Analysis window used for both the spectrum and PSD/robust statistics.
     * @property subtractDc Whether [SpectrumAnalyzer] removes the windowed frame mean.
     * @property minHz Inclusive lower band edge for PSD, robust noise floor and peak detection.
     * @property maxHz Inclusive upper band edge for PSD and robust noise floor; null means
     *   Nyquist. Peak detection always searches up to Nyquist.
     * @property hopFrames Number of samples between analysis frame starts; default half an FFT
     *   frame. Must be positive.
     * @property micCorrection Optional microphone response curve applied to each FFT frame
     *   before PSD, robust noise-floor and peak statistics are computed. Null disables it.
     */
    data class Options(
        val fftSize: Int = 4096,
        val window: WindowFunction = WindowFunction.VON_HANN,
        val subtractDc: Boolean = true,
        val minHz: Float = 40f,
        val maxHz: Float? = null,
        val hopFrames: Int = fftSize / 2,
        val micCorrection: MicCorrectionCurve? = null,
    )

    /**
     * Extended statistics. Every field is a finite value or null when the analysis could not
     * produce one; [write] renders null as an empty CSV field, while [SCHEMA_VERSION] is the
     * schema that [write] stamps into `schema_version`.
     *
     * [frameCount], [analyzedFrameCount] and [sampleRate] are context for callers and are not
     * written to the CSV.
     */
    data class Result(
        val leqDbfs: Float,
        val l10Dbfs: Float?,
        val l50Dbfs: Float?,
        val l90Dbfs: Float?,
        val crestDb: Float,
        val psdNoiseFloorDbfsHz: Float?,
        val noiseFloorP10Dbfs: Float?,
        val noiseFloorP20Dbfs: Float?,
        val noiseFloorMedianDbfs: Float?,
        val noiseFloorP90Dbfs: Float?,
        val noiseFloorMadDb: Float?,
        val peakConfidence: Float?,
        val harmonicityScore: Float?,
        val schemaVersion: Int = SCHEMA_VERSION,
        val sampleRate: Int = 0,
        val frameCount: Long = 0L,
        val analyzedFrameCount: Int = 0,
    )

    /**
     * Validates and analyzes [file] without writing anything.
     *
     * @throws IllegalArgumentException when [options] are invalid or [SplgFormat.verify]
     *   rejects the file (the message contains the verification error).
     */
    fun analyze(file: File, options: Options = Options()): Result {
        validate(options)
        val verified = SplgFormat.verify(file)
        require(verified.valid) {
            "Invalid SPLG file: ${verified.error ?: "unknown error"}"
        }
        val sampleRate = verified.header?.sampleRate
            ?: throw IllegalArgumentException("Invalid SPLG file: missing header")
        val nyquist = sampleRate / 2f
        val maxHz = options.maxHz ?: nyquist
        val fftSize = options.fftSize
        val hopFrames = options.hopFrames

        val windowLevels = ArrayList<Float>()
        var totalFrames = 0L
        var sumSquares = 0.0
        var peakSample = 0f
        var secondSamples = 0L
        var secondSumSquares = 0.0

        // Ring buffer holding the most recent fftSize normalized samples. It lets the analysis
        // stream a capture of any length without keeping the whole decoded signal in memory.
        val ring = FloatArray(fftSize)
        val frame = FloatArray(fftSize)
        var nextFrameStart = 0L
        var analyzedFrames = 0
        val psdValues = ArrayList<Float>()
        val robustFrames = ArrayList<RobustNoiseFloorStats>()
        val pitchConfidences = ArrayList<Float>()
        var bestPeakDb = Float.NEGATIVE_INFINITY
        var bestPeakConfidence: Float? = null

        SplgReader(file).use { reader ->
            require(reader.header.channels == 1) {
                "Extended statistics require mono PCM16 audio (channels=${reader.header.channels})"
            }
            var analyzer: SpectrumAnalyzer? = null
            var pitchDetector: PitchDetector? = null
            val pitchUsable = fftSize >= PitchDetector.minimumFrameSize(sampleRate)
            try {
                while (true) {
                    val block = reader.readNext() ?: break
                    val pcm = block.pcm16
                    for (i in pcm.indices) {
                        val sample = pcm[i] / 32768f
                        val value = sample.toDouble()
                        val square = value * value
                        sumSquares += square
                        val magnitude = abs(sample)
                        if (magnitude > peakSample) peakSample = magnitude
                        secondSumSquares += square
                        secondSamples++
                        if (secondSamples == sampleRate.toLong()) {
                            windowLevels.add(levelDb(secondSumSquares, secondSamples))
                            secondSamples = 0L
                            secondSumSquares = 0.0
                        }

                        ring[(totalFrames % fftSize).toInt()] = sample
                        totalFrames++
                        if (totalFrames - nextFrameStart >= fftSize) {
                            val start = nextFrameStart
                            for (j in 0 until fftSize) {
                                frame[j] = ring[((start + j) % fftSize).toInt()]
                            }
                            if (analyzer == null) {
                                analyzer = SpectrumAnalyzer(
                                    sampleRate,
                                    fftSize,
                                    options.window,
                                    options.subtractDc,
                                )
                            }
                            val analyzed = analyzer.analyze(frame, start * 1000L / sampleRate)
                            val spectrum = options.micCorrection?.apply(analyzed) ?: analyzed
                            analyzedFrames++

                            val psd = psdNoiseFloor(spectrum, options.window, options.minHz, maxHz)
                            val psdDb = psd.dbfsPerHz
                            if (psd.applicable && psdDb != null && psdDb.isFinite()) {
                                psdValues.add(psdDb)
                            }

                            robustNoiseFloorStats(spectrum, options.minHz, maxHz)?.let {
                                robustFrames.add(it)
                            }

                            val peaks = PeakDetector.findPeaks(
                                frame = spectrum,
                                minHz = options.minHz,
                                maxHz = nyquist,
                                maxPeaks = 1,
                                window = options.window,
                            )
                            val strongest = peaks.firstOrNull()
                            if (strongest != null &&
                                strongest.db.isFinite() &&
                                strongest.confidence.isFinite() &&
                                strongest.db > bestPeakDb
                            ) {
                                bestPeakDb = strongest.db
                                bestPeakConfidence = strongest.confidence
                            }

                            if (pitchUsable &&
                                (analyzedFrames - 1) % HARMONICITY_FRAME_STRIDE == 0
                            ) {
                                val detector = pitchDetector
                                    ?: PitchDetector(sampleRate).also { pitchDetector = it }
                                val pitch = detector.detect(frame)
                                if (pitch.status == PitchStatus.OK && pitch.confidence.isFinite()) {
                                    pitchConfidences.add(pitch.confidence)
                                }
                            }
                            nextFrameStart += hopFrames
                        }
                    }
                }
                check(reader.error == null) { "Failed to read SPLG file: ${reader.error}" }
            } finally {
                analyzer?.close()
                pitchDetector?.close()
            }
        }

        if (secondSamples > 0L) {
            windowLevels.add(levelDb(secondSumSquares, secondSamples))
        }

        val leq = levelDb(sumSquares, totalFrames)
        val crest = peakDb(peakSample) - leq
        val sortedLevels = windowLevels.toFloatArray().also { it.sort() }

        return Result(
            leqDbfs = leq,
            l10Dbfs = exceededLevel(sortedLevels, 10),
            l50Dbfs = exceededLevel(sortedLevels, 50),
            l90Dbfs = exceededLevel(sortedLevels, 90),
            crestDb = crest,
            psdNoiseFloorDbfsHz = medianOf(psdValues) { it },
            noiseFloorP10Dbfs = medianOf(robustFrames) { it.p10Db },
            noiseFloorP20Dbfs = medianOf(robustFrames) { it.p20Db },
            noiseFloorMedianDbfs = medianOf(robustFrames) { it.p50Db },
            noiseFloorP90Dbfs = medianOf(robustFrames) { it.p90Db },
            noiseFloorMadDb = medianOf(robustFrames) { it.madDb },
            peakConfidence = bestPeakConfidence,
            harmonicityScore = medianOf(pitchConfidences) { it },
            schemaVersion = SCHEMA_VERSION,
            sampleRate = sampleRate,
            frameCount = totalFrames,
            analyzedFrameCount = analyzedFrames,
        )
    }

    /**
     * Analyzes [file] and writes the versioned header plus its single data row to [out] as
     * UTF-8, using `\n` line endings. The stream is flushed and left open for the caller.
     *
     * @return the same [Result] that [analyze] produces.
     * @throws IllegalArgumentException when [options] are invalid or [SplgFormat.verify]
     *   rejects the file; nothing is written to [out] in that case.
     */
    fun write(file: File, out: OutputStream, options: Options = Options()): Result {
        val result = analyze(file, options)
        val row = buildString {
            append(SCHEMA_VERSION)
            append(',')
            append(format(result.leqDbfs))
            append(',')
            append(format(result.l10Dbfs))
            append(',')
            append(format(result.l50Dbfs))
            append(',')
            append(format(result.l90Dbfs))
            append(',')
            append(format(result.crestDb))
            append(',')
            append(format(result.psdNoiseFloorDbfsHz))
            append(',')
            append(format(result.noiseFloorP10Dbfs))
            append(',')
            append(format(result.noiseFloorP20Dbfs))
            append(',')
            append(format(result.noiseFloorMedianDbfs))
            append(',')
            append(format(result.noiseFloorP90Dbfs))
            append(',')
            append(format(result.noiseFloorMadDb))
            append(',')
            append(format(result.peakConfidence))
            append(',')
            append(format(result.harmonicityScore))
        }
        val text = "$HEADER\n$row\n"
        out.write(text.toByteArray(Charsets.UTF_8))
        out.flush()
        return result
    }

    private fun validate(options: Options) {
        val fftSize = options.fftSize
        require(fftSize >= 8 && fftSize and (fftSize - 1) == 0) {
            "fftSize must be a power of two >= 8, was $fftSize"
        }
        require(options.hopFrames > 0) {
            "hopFrames must be positive, was ${options.hopFrames}"
        }
    }

    /** RMS level in dBFS of [sumSquares] over [count] samples, floored at -160 dBFS. */
    private fun levelDb(sumSquares: Double, count: Long): Float {
        if (count <= 0L || !(sumSquares > 0.0)) return SILENCE_FLOOR_DB
        val db = 10.0 * log10(sumSquares / count.toDouble())
        if (!db.isFinite()) return SILENCE_FLOOR_DB
        return db.coerceAtLeast(SILENCE_FLOOR_DB.toDouble()).toFloat()
    }

    /** Peak sample level in dBFS of a normalized magnitude, floored at -160 dBFS. */
    private fun peakDb(peak: Float): Float {
        if (!(peak > 0f)) return SILENCE_FLOOR_DB
        val db = 20.0 * log10(peak.toDouble())
        if (!db.isFinite()) return SILENCE_FLOOR_DB
        return db.coerceAtLeast(SILENCE_FLOOR_DB.toDouble()).toFloat()
    }

    /**
     * Level exceeded [percent] percent of the time: with the levels sorted ascending, index
     * `floor((n - 1) * (1 - percent / 100))`. Null when there are no windows.
     */
    private fun exceededLevel(sortedAscending: FloatArray, percent: Int): Float? {
        if (sortedAscending.isEmpty()) return null
        val n = sortedAscending.size
        val index = (((n - 1).toLong() * (100 - percent)) / 100L).toInt().coerceIn(0, n - 1)
        return sortedAscending[index]
    }

    /**
     * Lower-index median without interpolation: sort ascending and take index `floor(n * 0.5)`,
     * the same rule as the percentile helper in `RobustNoiseFloor`. Null when empty.
     */
    private fun <T> medianOf(items: List<T>, selector: (T) -> Float): Float? {
        if (items.isEmpty()) return null
        val values = FloatArray(items.size) { selector(items[it]) }
        values.sort()
        return values[(values.size * 0.5).toInt().coerceIn(0, values.size - 1)]
    }

    /** Two-decimal [Locale.US] number, or an empty field for null/non-finite values. */
    private fun format(value: Float?): String {
        if (value == null || !value.isFinite()) return ""
        return String.format(Locale.US, "%.2f", value)
    }
}
