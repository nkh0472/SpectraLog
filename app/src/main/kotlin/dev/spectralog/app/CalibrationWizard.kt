package dev.spectralog.app

import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.MicCorrectionPoint
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Pure (Android-free) models behind the optional calibration wizard in
 * SettingsActivity. Nothing is persisted here: a wizard computes a candidate
 * update and the caller commits it with a single AnalysisConfig.copy() call.
 * Cancelling a wizard therefore leaves the stored configuration untouched.
 *
 * The phone microphone is never treated as an absolute reference. The
 * frequency-response flow only previews and applies an externally measured
 * curve, and the SPL-offset flow only derives an offset from a user-supplied
 * reference (acoustic calibrator or external SPL meter).
 */

/** Parsed CSV preview for a microphone correction curve. */
data class MicCorrectionCsvPreview(
    /** Exact CSV text that will be stored; the curve SHA-256 is taken over this text. */
    val csvText: String,
    val displayName: String,
    val curve: MicCorrectionCurve,
    val hasHeader: Boolean,
    val delimiter: Char,
    val frequencyColumn: String?,
    val gainColumn: String?,
    val coversAudibleLowEnd: Boolean,
    val coversAudibleHighEnd: Boolean,
) {
    val pointCount: Int get() = curve.points.size
    val sha256: String get() = curve.sha256
    val minFrequencyHz: Float get() = curve.minFrequencyHz
    val maxFrequencyHz: Float get() = curve.maxFrequencyHz
    val minGainDb: Float get() = curve.minGainDb
    val maxGainDb: Float get() = curve.maxGainDb
    val coversAudibleBand: Boolean get() = coversAudibleLowEnd && coversAudibleHighEnd
    val hasHiddenPoints: Boolean get() = curve.points.size > DEFAULT_PREVIEW_POINTS

    /**
     * Points shown in the preview table: all points when the curve is short,
     * otherwise the first and last [limit] points with an ellipsis between them.
     */
    fun previewPoints(limit: Int = DEFAULT_PREVIEW_POINTS): List<MicCorrectionPoint> {
        val all = curve.points
        if (all.size <= limit) return all
        val head = limit / 2
        val tail = limit - head
        return all.subList(0, head) + all.subList(all.size - tail, all.size)
    }

    companion object {
        const val DEFAULT_PREVIEW_POINTS = 12
    }
}

enum class MicCorrectionIssueKind {
    /** The file or text has no content. */
    EMPTY_FILE,
    FILE_TOO_LARGE,
    INVALID_UTF8,
    HEADER_COLUMN_COUNT,
    UNKNOWN_FREQUENCY_COLUMN,
    UNSUPPORTED_FREQUENCY_UNIT,
    UNKNOWN_GAIN_COLUMN,
    UNSUPPORTED_GAIN_UNIT,

    /** The shared CSV parser rejected a data row; [MicCorrectionIssue.detail] has its message. */
    CSV_PARSE_ERROR,

    /** The curve does not fit the supported frequency span (1 Hz .. 48 kHz). */
    FREQUENCY_RANGE,
}

data class MicCorrectionIssue(
    val kind: MicCorrectionIssueKind,
    val line: Int? = null,
    val detail: String = "",
    val columnCount: Int = 0,
    val columnName: String = "",
    val minFrequencyHz: Float = 0f,
    val maxFrequencyHz: Float = 0f,
)

sealed interface MicCorrectionValidation {
    data class Valid(val preview: MicCorrectionCsvPreview) : MicCorrectionValidation
    data class Invalid(val issue: MicCorrectionIssue) : MicCorrectionValidation
}

/**
 * Validates a microphone correction CSV beyond the shared parser: column
 * names and units of the optional header, strict UTF-8, file size and the
 * supported frequency span. Parsing, SHA-256 and interpolation semantics
 * remain owned by [MicCorrectionCurve.parseCsv].
 */
object MicCorrectionCsvValidator {
    const val MAX_BYTES = 1_000_000
    const val MIN_FREQUENCY_HZ = 1f
    const val MAX_FREQUENCY_HZ = 48_000f
    const val AUDIBLE_MIN_HZ = 20f
    const val AUDIBLE_MAX_HZ = 20_000f
    const val DEFAULT_NAME = "mic-correction.csv"

    /** Example shown to the user; also used by tests to keep the documented format valid. */
    const val EXAMPLE_CSV =
        "frequency_hz,gain_db\n" +
            "20,-4.5\n" +
            "100,-2.0\n" +
            "1000,0.0\n" +
            "5000,1.5\n" +
            "10000,2.5\n" +
            "20000,3.0\n"

    private val DECIMAL_NUMBER = Regex("""[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?""")
    private val NON_FINITE_TOKEN = Regex("""(?i)[+-]?(?:nan|inf|infinity)""")
    private val BRACKET_UNIT = Regex("""^(.*?)[\(\[]([^\)\]]+)[\)\]]$""")
    private val SEPARATORS = Regex("""[\s_\-]+""")
    private val FREQUENCY_COLUMN_BASES = setOf("freq", "frequency", "f")
    private val FREQUENCY_UNIT_NAMES = setOf("hz", "khz", "mhz", "ghz")
    private val GAIN_COLUMN_BASES = setOf("gain", "correction", "db", "decibel", "decibels")

    /** Validates raw file bytes: size, strict UTF-8, then [validate]. */
    fun validate(bytes: ByteArray, displayName: String? = null): MicCorrectionValidation {
        if (bytes.isEmpty()) {
            return MicCorrectionValidation.Invalid(MicCorrectionIssue(MicCorrectionIssueKind.EMPTY_FILE))
        }
        if (bytes.size > MAX_BYTES) {
            return MicCorrectionValidation.Invalid(MicCorrectionIssue(MicCorrectionIssueKind.FILE_TOO_LARGE))
        }
        val text = decodeStrictUtf8(bytes)
            ?: return MicCorrectionValidation.Invalid(MicCorrectionIssue(MicCorrectionIssueKind.INVALID_UTF8))
        return validate(text, displayName)
    }

    /** Validates CSV text. [preview.csvText] is [text] unchanged so the SHA-256 stays stable. */
    fun validate(text: String, displayName: String? = null): MicCorrectionValidation {
        if (text.isBlank()) {
            return MicCorrectionValidation.Invalid(MicCorrectionIssue(MicCorrectionIssueKind.EMPTY_FILE))
        }
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            return MicCorrectionValidation.Invalid(MicCorrectionIssue(MicCorrectionIssueKind.FILE_TOO_LARGE))
        }
        val first = firstContentLine(text)
            ?: return MicCorrectionValidation.Invalid(MicCorrectionIssue(MicCorrectionIssueKind.EMPTY_FILE))
        val delimiter = if (first.text.contains(';')) ';' else ','
        val fields = first.text.split(delimiter).map { it.trim() }
        var frequencyColumn: String? = null
        var gainColumn: String? = null
        val isHeader = fields.size >= 2 && !looksNumeric(fields[0]) && !looksNumeric(fields[1])
        if (isHeader) {
            if (fields.size != 2) {
                return invalid(
                    MicCorrectionIssue(
                        kind = MicCorrectionIssueKind.HEADER_COLUMN_COUNT,
                        line = first.lineNumber,
                        detail = first.text,
                        columnCount = fields.size,
                    ),
                )
            }
            validateFrequencyColumn(fields[0], first.lineNumber)?.let { return invalid(it) }
            validateGainColumn(fields[1], first.lineNumber)?.let { return invalid(it) }
            frequencyColumn = fields[0]
            gainColumn = fields[1]
        } else if (fields.size == 1 && !looksNumeric(fields[0])) {
            // The parser requires at least two columns on the first row; a lone
            // text token is almost certainly a truncated header.
            return invalid(
                MicCorrectionIssue(
                    kind = MicCorrectionIssueKind.HEADER_COLUMN_COUNT,
                    line = first.lineNumber,
                    detail = first.text,
                    columnCount = 1,
                ),
            )
        }
        val curve = try {
            MicCorrectionCurve.parseCsv(text)
        } catch (e: IllegalArgumentException) {
            return invalid(
                MicCorrectionIssue(
                    kind = MicCorrectionIssueKind.CSV_PARSE_ERROR,
                    detail = e.message ?: e.javaClass.simpleName,
                ),
            )
        }
        if (curve.minFrequencyHz < MIN_FREQUENCY_HZ || curve.maxFrequencyHz > MAX_FREQUENCY_HZ) {
            return invalid(
                MicCorrectionIssue(
                    kind = MicCorrectionIssueKind.FREQUENCY_RANGE,
                    minFrequencyHz = curve.minFrequencyHz,
                    maxFrequencyHz = curve.maxFrequencyHz,
                ),
            )
        }
        val name = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_NAME
        return MicCorrectionValidation.Valid(
            MicCorrectionCsvPreview(
                csvText = text,
                displayName = name,
                curve = curve,
                hasHeader = isHeader,
                delimiter = delimiter,
                frequencyColumn = frequencyColumn,
                gainColumn = gainColumn,
                coversAudibleLowEnd = curve.minFrequencyHz <= AUDIBLE_MIN_HZ,
                coversAudibleHighEnd = curve.maxFrequencyHz >= AUDIBLE_MAX_HZ,
            ),
        )
    }

    private fun invalid(issue: MicCorrectionIssue): MicCorrectionValidation =
        MicCorrectionValidation.Invalid(issue)

    private data class FirstContentLine(val lineNumber: Int, val text: String)

    private fun firstContentLine(text: String): FirstContentLine? {
        var lineNumber = 0
        for (rawLine in text.lineSequence()) {
            lineNumber++
            val raw = if (lineNumber == 1) rawLine.removePrefix(BOM) else rawLine
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            return FirstContentLine(lineNumber, line)
        }
        return null
    }

    private fun looksNumeric(token: String): Boolean =
        DECIMAL_NUMBER.matches(token) || NON_FINITE_TOKEN.matches(token)

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private data class HeaderToken(val base: String, val unit: String?)

    private fun parseHeaderToken(raw: String): HeaderToken? {
        val cleaned = raw.trim().lowercase()
        if (cleaned.isEmpty()) return null
        val bracket = BRACKET_UNIT.matchEntire(cleaned)
        if (bracket != null) {
            val base = normalizeName(bracket.groupValues[1])
            val unit = bracket.groupValues[2].trim()
            return HeaderToken(base, unit)
        }
        val parts = cleaned.split(SEPARATORS).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (parts.size >= 2) {
            return HeaderToken(normalizeName(parts.dropLast(1).joinToString("_")), parts.last())
        }
        return HeaderToken(normalizeName(parts[0]), null)
    }

    private fun normalizeName(raw: String): String =
        raw.trim().lowercase().split(SEPARATORS).filter { it.isNotEmpty() }.joinToString("_")

    private fun validateFrequencyColumn(raw: String, line: Int): MicCorrectionIssue? {
        val token = parseHeaderToken(raw)
            ?: return MicCorrectionIssue(
                MicCorrectionIssueKind.UNKNOWN_FREQUENCY_COLUMN,
                line = line,
                columnName = raw,
            )
        val base = token.base
        if (base == "hz" && token.unit == null) return null
        if (base in FREQUENCY_COLUMN_BASES) {
            return if (token.unit == null || token.unit == "hz") {
                null
            } else {
                MicCorrectionIssue(
                    MicCorrectionIssueKind.UNSUPPORTED_FREQUENCY_UNIT,
                    line = line,
                    columnName = raw,
                )
            }
        }
        if (base in FREQUENCY_UNIT_NAMES) {
            return MicCorrectionIssue(
                MicCorrectionIssueKind.UNSUPPORTED_FREQUENCY_UNIT,
                line = line,
                columnName = raw,
            )
        }
        return MicCorrectionIssue(
            MicCorrectionIssueKind.UNKNOWN_FREQUENCY_COLUMN,
            line = line,
            columnName = raw,
        )
    }

    private fun validateGainColumn(raw: String, line: Int): MicCorrectionIssue? {
        val token = parseHeaderToken(raw)
            ?: return MicCorrectionIssue(
                MicCorrectionIssueKind.UNKNOWN_GAIN_COLUMN,
                line = line,
                columnName = raw,
            )
        if (token.base in GAIN_COLUMN_BASES) {
            return if (token.unit == null || token.unit == "db") {
                null
            } else {
                MicCorrectionIssue(
                    MicCorrectionIssueKind.UNSUPPORTED_GAIN_UNIT,
                    line = line,
                    columnName = raw,
                )
            }
        }
        return MicCorrectionIssue(
            MicCorrectionIssueKind.UNKNOWN_GAIN_COLUMN,
            line = line,
            columnName = raw,
        )
    }

    private const val BOM = "\uFEFF"
}

/** Configuration update produced by applying a previewed correction curve. */
data class MicCorrectionUpdate(
    val micCorrectionEnabled: Boolean,
    val micCorrectionCsv: String,
    val micCorrectionName: String,
) {
    fun applyTo(config: AnalysisConfig): AnalysisConfig = config.copy(
        micCorrectionEnabled = micCorrectionEnabled,
        micCorrectionCsv = micCorrectionCsv,
        micCorrectionName = micCorrectionName,
    )
}

/** State machine for the frequency-response wizard: select file, preview, apply or cancel. */
class MicCorrectionWizardState {
    enum class Step { SELECT_FILE, PREVIEW, INVALID, APPLIED, CANCELLED }

    var step: Step = Step.SELECT_FILE
        private set
    var preview: MicCorrectionCsvPreview? = null
        private set
    var issue: MicCorrectionIssue? = null
        private set

    fun load(bytes: ByteArray, displayName: String? = null): Boolean =
        accept(MicCorrectionCsvValidator.validate(bytes, displayName))

    fun load(text: String, displayName: String? = null): Boolean =
        accept(MicCorrectionCsvValidator.validate(text, displayName))

    private fun accept(result: MicCorrectionValidation): Boolean = when (result) {
        is MicCorrectionValidation.Valid -> {
            preview = result.preview
            issue = null
            step = Step.PREVIEW
            true
        }
        is MicCorrectionValidation.Invalid -> {
            preview = null
            issue = result.issue
            step = Step.INVALID
            false
        }
    }

    fun canApply(): Boolean = step == Step.PREVIEW && preview != null

    /**
     * Commits the previewed curve. Returns null unless a valid preview is
     * awaiting confirmation; a second call does nothing.
     */
    fun apply(): MicCorrectionUpdate? {
        if (!canApply()) return null
        val current = preview ?: return null
        step = Step.APPLIED
        return MicCorrectionUpdate(
            micCorrectionEnabled = true,
            micCorrectionCsv = current.csvText,
            micCorrectionName = current.displayName,
        )
    }

    /** Convenience: applies the pending preview to [config], or returns it untouched. */
    fun applyTo(config: AnalysisConfig): AnalysisConfig =
        apply()?.applyTo(config) ?: config

    fun cancel() {
        preview = null
        issue = null
        step = Step.CANCELLED
    }
}

enum class SplReferenceSource { ACOUSTIC_CALIBRATOR, EXTERNAL_SPL_METER }

enum class SplOffsetFailure {
    INVALID_REFERENCE,
    EMPTY,
    TOO_SHORT,
    TOO_QUIET,
    UNSTABLE,
    CLIPPED,
    LOW_HEADROOM,
    NO_WEIGHTED_LEVEL,
    OFFSET_OUT_OF_RANGE,
}

/** Validated result of a reference-level measurement. */
data class SplOffsetResult(
    val referenceSplDb: Float,
    /** Level compared with the reference (unweighted for Z, weighted Leq for A/C). */
    val measuredDbfs: Float,
    val unweightedDbfs: Float,
    val peakDbfs: Float,
    val truePeakDbfs: Float?,
    val headroomDb: Float,
    val weighting: AcousticWeighting,
    val sampleRate: Int,
    /** Offset to add to dBFS readings to obtain approximate dB SPL: reference - measured. */
    val offsetDb: Float,
    val durationSeconds: Float,
    val stabilitySpreadDb: Float,
    val windowLevelsDb: List<Float>,
)

sealed interface SplOffsetEvaluation {
    data class Valid(val result: SplOffsetResult) : SplOffsetEvaluation
    data class Invalid(val failure: SplOffsetFailure) : SplOffsetEvaluation
}

/** Configuration update produced by confirming a measured SPL offset. */
data class SplOffsetUpdate(
    val showSplOffset: Boolean = true,
    val splOffsetDb: Float,
) {
    fun applyTo(config: AnalysisConfig): AnalysisConfig = config.copy(
        showSplOffset = showSplOffset,
        splOffsetDb = splOffsetDb,
    )
}

/**
 * Accumulates raw level blocks from the live analysis worker and gates a
 * reference measurement. It only sees dBFS values already computed by
 * `AnalysisSession`: [addBlock] receives the per-frame unweighted RMS/peak
 * blocks, [observeTruePeak] the cumulative true peak and [observeWeightedLeq]
 * the cumulative weighted Leq for A/C weighting.
 */
class ReferenceLevelRecorder(
    val sampleRate: Int,
    val weighting: AcousticWeighting,
    private val windowSeconds: Float = STABILITY_WINDOW_SECONDS,
) {
    private val windowSamples: Int
    private var totalEnergy = 0.0
    private var totalSamples = 0L
    private var windowEnergy = 0.0
    private var windowSamplesFilled = 0
    private val windowLevels = ArrayList<Float>()
    private var maxPeakDb = SILENCE_FLOOR_DB
    private var maxTruePeakDb = Float.NaN
    private var weightedLeqDb: Float? = null

    init {
        require(sampleRate > 0) { "sampleRate must be > 0" }
        require(windowSeconds.isFinite() && windowSeconds > 0f) { "windowSeconds must be > 0" }
        windowSamples = (sampleRate * windowSeconds).roundToInt().coerceAtLeast(1)
    }

    val elapsedSeconds: Float
        get() = if (totalSamples <= 0L) 0f else totalSamples.toFloat() / sampleRate.toFloat()

    val completedWindowLevels: List<Float> get() = windowLevels.toList()

    /** Unweighted energy-average level of everything recorded so far, or null when empty. */
    val currentLevelDbfs: Float?
        get() = if (totalSamples <= 0L) null else energyToDb(totalEnergy / totalSamples.toDouble())

    /** Highest unweighted peak seen so far. */
    val currentPeakDbfs: Float get() = maxPeakDb

    /** Adds one block of raw (unweighted dBFS) level statistics. */
    fun addBlock(rmsDb: Float, peakDb: Float, sampleCount: Long) {
        if (sampleCount <= 0L) return
        val rms = if (rmsDb.isFinite()) rmsDb.coerceIn(SILENCE_FLOOR_DB, 0f) else SILENCE_FLOOR_DB
        val peak = if (peakDb.isFinite()) peakDb.coerceIn(SILENCE_FLOOR_DB, 0f) else SILENCE_FLOOR_DB
        if (peak > maxPeakDb) maxPeakDb = peak
        val perSampleEnergy = dbToEnergy(rms)
        var remaining = sampleCount
        while (remaining > 0L) {
            val space = (windowSamples - windowSamplesFilled).toLong().coerceAtLeast(1L)
            val take = if (remaining < space) remaining else space
            val energy = perSampleEnergy * take.toDouble()
            windowEnergy += energy
            windowSamplesFilled += take.toInt()
            totalEnergy += energy
            totalSamples += take
            remaining -= take
            if (windowSamplesFilled >= windowSamples) {
                windowLevels.add(energyToDb(windowEnergy / windowSamples.toDouble()))
                windowEnergy = 0.0
                windowSamplesFilled = 0
            }
        }
    }

    fun observeTruePeak(truePeakDb: Float) {
        if (!truePeakDb.isFinite()) return
        if (maxTruePeakDb.isNaN() || truePeakDb > maxTruePeakDb) maxTruePeakDb = truePeakDb
    }

    fun observeWeightedLeq(leqDb: Float?) {
        if (leqDb != null && leqDb.isFinite()) weightedLeqDb = leqDb
    }

    /**
     * Evaluates the recorded blocks against the gating rules. The measured
     * level is the unweighted energy average for Z weighting and the latest
     * cumulative weighted Leq for A/C weighting. The offset is
     * `referenceSplDb - measuredDbfs`.
     */
    fun evaluate(referenceSplDb: Float): SplOffsetEvaluation {
        if (!SplOffsetWizardState.isValidReferenceSplDb(referenceSplDb)) {
            return SplOffsetEvaluation.Invalid(SplOffsetFailure.INVALID_REFERENCE)
        }
        if (totalSamples <= 0L) return SplOffsetEvaluation.Invalid(SplOffsetFailure.EMPTY)
        val duration = elapsedSeconds
        if (duration < MIN_DURATION_SECONDS || windowLevels.size < MIN_COMPLETE_WINDOWS) {
            return SplOffsetEvaluation.Invalid(SplOffsetFailure.TOO_SHORT)
        }
        val unweightedDb = energyToDb(totalEnergy / totalSamples.toDouble())
        val measuredDb = if (weighting == AcousticWeighting.Z) {
            unweightedDb
        } else {
            val weighted = weightedLeqDb
            if (weighted == null || !weighted.isFinite() || weighted <= SILENCE_FLOOR_DB) {
                return SplOffsetEvaluation.Invalid(SplOffsetFailure.NO_WEIGHTED_LEVEL)
            }
            weighted
        }
        val peak = effectivePeakDb()
        if (peak >= CLIP_PEAK_DBFS) return SplOffsetEvaluation.Invalid(SplOffsetFailure.CLIPPED)
        val headroomDb = -peak
        if (headroomDb < MIN_HEADROOM_DB) {
            return SplOffsetEvaluation.Invalid(SplOffsetFailure.LOW_HEADROOM)
        }
        if (!measuredDb.isFinite() || measuredDb <= SILENCE_FLOOR_DB || measuredDb < MIN_LEVEL_DBFS) {
            return SplOffsetEvaluation.Invalid(SplOffsetFailure.TOO_QUIET)
        }
        val spread = windowLevels.max() - windowLevels.min()
        if (spread > MAX_STABILITY_SPREAD_DB) {
            return SplOffsetEvaluation.Invalid(SplOffsetFailure.UNSTABLE)
        }
        val offset = referenceSplDb - measuredDb
        if (!offset.isFinite() || offset < MIN_OFFSET_DB || offset > MAX_OFFSET_DB) {
            return SplOffsetEvaluation.Invalid(SplOffsetFailure.OFFSET_OUT_OF_RANGE)
        }
        return SplOffsetEvaluation.Valid(
            SplOffsetResult(
                referenceSplDb = referenceSplDb,
                measuredDbfs = measuredDb,
                unweightedDbfs = unweightedDb,
                peakDbfs = peak,
                truePeakDbfs = if (maxTruePeakDb.isNaN()) null else maxTruePeakDb,
                headroomDb = headroomDb,
                weighting = weighting,
                sampleRate = sampleRate,
                offsetDb = offset,
                durationSeconds = duration,
                stabilitySpreadDb = spread,
                windowLevelsDb = windowLevels.toList(),
            ),
        )
    }

    private fun effectivePeakDb(): Float =
        if (maxTruePeakDb.isNaN()) maxPeakDb else maxOf(maxPeakDb, maxTruePeakDb)

    companion object {
        const val SILENCE_FLOOR_DB = -160f
        const val MIN_LEVEL_DBFS = -55f
        const val CLIP_PEAK_DBFS = -0.1f
        const val MIN_HEADROOM_DB = 6f
        const val MAX_STABILITY_SPREAD_DB = 1.5f
        const val STABILITY_WINDOW_SECONDS = 0.5f
        const val MIN_DURATION_SECONDS = 2f
        const val MIN_COMPLETE_WINDOWS = 4
        const val MEASURE_SECONDS = 3f
        const val MIN_OFFSET_DB = -200f
        const val MAX_OFFSET_DB = 200f
        const val MIN_REFERENCE_SPL_DB = 30f
        const val MAX_REFERENCE_SPL_DB = 150f

        private fun dbToEnergy(db: Float): Double = 10.0.pow(db / 10.0)

        private fun energyToDb(energy: Double): Float =
            if (energy <= 0.0) {
                SILENCE_FLOOR_DB
            } else {
                (10.0 * log10(energy)).toFloat().coerceAtLeast(SILENCE_FLOOR_DB)
            }
    }
}

enum class SplOffsetStep { CONFIGURE, MEASURING, RESULT, INVALID, APPLIED, CANCELLED }

/**
 * State machine for the SPL-offset wizard. [startMeasurement] starts a
 * measurement for a given sample rate; the caller feeds live readings through
 * [addBlock] and [observeLoudness] and finishes it once [measurementComplete].
 * [confirmApply] is the only way to obtain an update, and cancelling never
 * changes the previous offset.
 */
class SplOffsetWizardState {
    var step: SplOffsetStep = SplOffsetStep.CONFIGURE
        private set
    var referenceSource: SplReferenceSource = SplReferenceSource.ACOUSTIC_CALIBRATOR
        private set
    var referenceSplDb: Float = DEFAULT_CALIBRATOR_SPL_DB
        private set
    var weighting: AcousticWeighting = AcousticWeighting.Z
        private set
    var sampleRate: Int = 0
        private set
    var result: SplOffsetResult? = null
        private set
    var failure: SplOffsetFailure? = null
        private set
    private var recorder: ReferenceLevelRecorder? = null

    fun selectReferenceSource(source: SplReferenceSource) {
        if (step != SplOffsetStep.CONFIGURE) return
        referenceSource = source
        if (source == SplReferenceSource.ACOUSTIC_CALIBRATOR && !isCalibratorLevel(referenceSplDb)) {
            referenceSplDb = DEFAULT_CALIBRATOR_SPL_DB
        }
    }

    fun selectWeighting(value: AcousticWeighting) {
        if (step == SplOffsetStep.CONFIGURE) weighting = value
    }

    /**
     * Sets the reference level. Acoustic calibrator sources accept only the
     * standard 94/114 dB SPL levels; an external SPL meter accepts 30..150.
     * Returns false (keeping the previous value) for an invalid level.
     */
    fun setReferenceSplDb(db: Float): Boolean {
        if (step != SplOffsetStep.CONFIGURE) return false
        if (!isReferenceValidFor(referenceSource, db)) return false
        referenceSplDb = db
        return true
    }

    fun referenceIsValid(): Boolean = isReferenceValidFor(referenceSource, referenceSplDb)

    fun startMeasurement(sampleRate: Int): Boolean {
        if (step != SplOffsetStep.CONFIGURE) return false
        if (!referenceIsValid()) return false
        if (sampleRate <= 0) return false
        this.sampleRate = sampleRate
        recorder = ReferenceLevelRecorder(sampleRate, weighting)
        result = null
        failure = null
        step = SplOffsetStep.MEASURING
        return true
    }

    fun addBlock(rmsDb: Float, peakDb: Float, sampleCount: Long) {
        if (step == SplOffsetStep.MEASURING) recorder?.addBlock(rmsDb, peakDb, sampleCount)
    }

    fun observeLoudness(truePeakDb: Float, weightedLeqDb: Float?) {
        if (step != SplOffsetStep.MEASURING) return
        recorder?.observeTruePeak(truePeakDb)
        if (weighting != AcousticWeighting.Z) recorder?.observeWeightedLeq(weightedLeqDb)
    }

    fun elapsedSeconds(): Float = recorder?.elapsedSeconds ?: 0f

    fun currentLevelDbfs(): Float? = recorder?.currentLevelDbfs

    fun currentPeakDbfs(): Float? = recorder?.currentPeakDbfs

    fun measurementComplete(): Boolean =
        step == SplOffsetStep.MEASURING && elapsedSeconds() >= ReferenceLevelRecorder.MEASURE_SECONDS

    /**
     * Finishes a measurement and evaluates it. Returns null when not
     * measuring; an invalid measurement moves to [SplOffsetStep.INVALID]
     * without producing a result.
     */
    fun finishMeasurement(): SplOffsetEvaluation? {
        if (step != SplOffsetStep.MEASURING) return null
        val current = recorder ?: return null
        val evaluation = current.evaluate(referenceSplDb)
        when (evaluation) {
            is SplOffsetEvaluation.Valid -> {
                result = evaluation.result
                failure = null
                step = SplOffsetStep.RESULT
            }
            is SplOffsetEvaluation.Invalid -> {
                result = null
                failure = evaluation.failure
                step = SplOffsetStep.INVALID
            }
        }
        return evaluation
    }

    /** Aborts an interrupted measurement without evaluating; keeps the settings. */
    fun abortMeasurement() {
        if (step == SplOffsetStep.MEASURING) {
            recorder = null
            step = SplOffsetStep.CONFIGURE
        }
    }

    /** Goes back to the configuration step after a failed or unwanted result. */
    fun retry() {
        if (step != SplOffsetStep.INVALID && step != SplOffsetStep.RESULT) return
        recorder = null
        result = null
        failure = null
        step = SplOffsetStep.CONFIGURE
    }

    /** Commits a valid result. Returns null unless the wizard is showing a valid result. */
    fun confirmApply(): SplOffsetUpdate? {
        if (step != SplOffsetStep.RESULT) return null
        val current = result ?: return null
        step = SplOffsetStep.APPLIED
        return SplOffsetUpdate(showSplOffset = true, splOffsetDb = current.offsetDb)
    }

    /** Convenience: applies the confirmed result to [config], or returns it untouched. */
    fun applyTo(config: AnalysisConfig): AnalysisConfig =
        confirmApply()?.applyTo(config) ?: config

    fun cancel() {
        recorder = null
        result = null
        failure = null
        step = SplOffsetStep.CANCELLED
    }

    companion object {
        val CALIBRATOR_SPL_LEVELS: List<Float> = listOf(94f, 114f)
        const val DEFAULT_CALIBRATOR_SPL_DB = 94f

        fun isCalibratorLevel(db: Float): Boolean = CALIBRATOR_SPL_LEVELS.any { it == db }

        fun isValidReferenceSplDb(db: Float): Boolean =
            db.isFinite() &&
                db >= ReferenceLevelRecorder.MIN_REFERENCE_SPL_DB &&
                db <= ReferenceLevelRecorder.MAX_REFERENCE_SPL_DB

        fun isReferenceValidFor(source: SplReferenceSource, db: Float): Boolean =
            isValidReferenceSplDb(db) &&
                (source != SplReferenceSource.ACOUSTIC_CALIBRATOR || isCalibratorLevel(db))
    }
}
