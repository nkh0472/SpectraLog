package dev.spectralog.app

import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.WindowFunction
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/*
 * Pure (Android-free) model behind the guided frequency-response wizard
 * (TODO UX-10). Like the other calibration models in CalibrationWizard.kt,
 * nothing is persisted here: the caller asks for a MicCorrectionUpdate and
 * commits it with a single AnalysisConfig.copy() call, so cancelling or
 * aborting never changes the stored configuration.
 *
 * What this wizard can and cannot know:
 *  - The phone microphone cannot measure its own absolute response. The
 *    wizard therefore requires an external calibrated microphone and a
 *    user-supplied reference (per-band readings or a CSV reference curve)
 *    measured for the same speaker playback.
 *  - The app records one input at a time. It cannot capture the external
 *    microphone as a separate reference channel, and the selected audio
 *    source preset is only a request: Android may ignore or alter it.
 *  - The result is a relative, band-limited correction (1/3-octave bands
 *    centred at 250..8000 Hz, fewer if the sample rate is lower) for the
 *    displayed spectrum, peaks and exported statistics. Absolute level is
 *    not calibrated here; that remains the SPL-offset wizard's job.
 *  - Raw recordings and the SPLG format are never changed.
 */

/** One 1/3-octave measurement band. */
data class FrBand(
    val centerHz: Float,
    val minHz: Float,
    val maxHz: Float,
)

/** Frequency plan for the guided measurement. */
object FrequencyResponsePlan {
    /** Nominal band centres; a band is used only when its upper edge fits the sample rate. */
    val CENTERS_HZ: List<Float> = listOf(250f, 500f, 1000f, 2000f, 4000f, 8000f)

    /** Fewer bands than this are not worth applying as a correction curve. */
    const val MIN_BANDS = 3

    /** Upper band edge must stay below this fraction of the sample rate (90% of Nyquist). */
    const val NYQUIST_FRACTION = 0.45f

    /** Edge offset from the centre in octaves (one third of an octave either side). */
    const val EDGE_OCTAVES = 1f / 6f

    private const val EDGE_RATIO = 1.122462048309373f // 2^(1/6)

    /** Full-resolution band definitions, independent of the sample rate. */
    val ALL_BANDS: List<FrBand> = CENTERS_HZ.map { center ->
        FrBand(
            centerHz = center,
            minHz = center / EDGE_RATIO,
            maxHz = center * EDGE_RATIO,
        )
    }

    /**
     * Bands usable for [sampleRate], in ascending order. A band is kept only
     * when its upper edge is at or below 45% of the sample rate, so both edges
     * and the whole 1/3-octave width lie inside the FFT range.
     */
    fun bands(sampleRate: Int): List<FrBand> {
        if (sampleRate <= 0) return emptyList()
        val limit = NYQUIST_FRACTION * sampleRate
        return ALL_BANDS.filter { it.maxHz <= limit }
    }

    /** True when [sampleRate] yields enough bands and the timeline fits inside one tone. */
    fun usable(sampleRate: Int): Boolean {
        val count = bands(sampleRate).size
        return count >= MIN_BANDS && FrTimeline.forSampleRate(sampleRate, count).fits()
    }

    /** Formats a centre frequency for the CSV and the UI (dot decimal separator). */
    fun formatFrequency(centerHz: Float): String =
        if (centerHz == centerHz.toInt().toFloat()) {
            centerHz.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", centerHz).trimEnd('0').trimEnd('.')
        }
}

/**
 * Measurement timeline in seconds, relative to the moment the stimulus starts.
 *
 * The stimulus plays one second of silence (for the background-noise reading),
 * then for each band a tone of [toneSeconds] followed by a silent gap. A frame
 * is accepted for a band only between [measureStartSeconds] and
 * [measureEndSeconds]; the settle interval keeps the FFT window inside the
 * steady part of the tone. [settleSeconds] grows with the FFT window at low
 * sample rates so the window stays inside the tone there too.
 */
data class FrTimeline(
    val bandCount: Int,
    val noiseSeconds: Float = NOISE_SECONDS,
    val toneSeconds: Float = TONE_SECONDS,
    val gapSeconds: Float = GAP_SECONDS,
    val settleSeconds: Float,
    val measureSeconds: Float = MEASURE_SECONDS,
    val noiseGuardSeconds: Float = NOISE_GUARD_SECONDS,
) {
    val bandPeriodSeconds: Float get() = toneSeconds + gapSeconds
    val totalSeconds: Float get() = noiseSeconds + bandPeriodSeconds * bandCount
    val noiseWindowEndSeconds: Float get() = noiseSeconds - noiseGuardSeconds

    fun bandStartSeconds(index: Int): Float = noiseSeconds + bandPeriodSeconds * index
    fun measureStartSeconds(index: Int): Float = bandStartSeconds(index) + settleSeconds
    fun measureEndSeconds(index: Int): Float = measureStartSeconds(index) + measureSeconds

    /** The measure window (and its FFT window) must fit inside the tone. */
    fun fits(): Boolean =
        bandCount > 0 &&
            measureStartSeconds(0) >= bandStartSeconds(0) &&
            measureEndSeconds(0) <= bandStartSeconds(0) + toneSeconds - MIN_TONE_MARGIN_SECONDS

    companion object {
        const val NOISE_SECONDS = 1.0f
        const val TONE_SECONDS = 1.5f
        const val GAP_SECONDS = 0.15f
        const val BAND_PERIOD_SECONDS = TONE_SECONDS + GAP_SECONDS
        const val BASE_SETTLE_SECONDS = 0.55f
        const val SETTLE_MARGIN_SECONDS = 0.06f
        const val MEASURE_SECONDS = 0.8f
        const val NOISE_GUARD_SECONDS = 0.1f
        const val MIN_TONE_MARGIN_SECONDS = 0.1f

        /** FFT size the wizard forces for its temporary capture configuration. */
        const val FFT_SIZE = 4096

        /** Analysis window the wizard forces; BandPowerIntegrator needs the same window. */
        val WINDOW: WindowFunction = WindowFunction.VON_HANN

        fun settleFor(sampleRate: Int): Float {
            if (sampleRate <= 0) return BASE_SETTLE_SECONDS
            val fftWindow = FFT_SIZE.toFloat() / sampleRate
            return max(BASE_SETTLE_SECONDS, fftWindow + SETTLE_MARGIN_SECONDS)
        }

        fun forSampleRate(sampleRate: Int, bandCount: Int): FrTimeline = FrTimeline(
            bandCount = bandCount,
            settleSeconds = settleFor(sampleRate),
        )
    }
}

enum class FrStep { SETUP, REFERENCE, MEASURING, RESULT, INVALID, APPLIED, CANCELLED }

/** How the external reference response is supplied. */
enum class FrReferenceMode {
    /** One reference reading (dB) per band, entered by the user. */
    BAND_READINGS,

    /** A two-column CSV reference curve (frequency_hz, level_db) from the external source. */
    CSV_CURVE,
}

enum class FrFailureKind {
    /** Not enough audio frames / timeline covered. */
    TOO_SHORT,

    /** No background-noise reading was captured before the tones started. */
    NOISE_UNMEASURED,

    /** No level reading (no FFT bins or non-finite values) for a band. */
    MISSING_BAND,

    /** A band's measured level is below -55 dBFS. */
    QUIET_BAND,

    /** A band is less than 15 dB above the measured background noise. */
    NOISY_BAND,

    /** Input peak at or above -0.1 dBFS. */
    CLIPPED,

    /** Less than 6 dB of headroom below full scale. */
    LOW_HEADROOM,

    /** The two halves of a band window differ by more than 1.5 dB. */
    UNSTABLE_BAND,

    /** Reference readings/curve are incomplete or invalid. */
    NO_REFERENCE,

    /** A correction gain would exceed the supported ±12 dB range. */
    CORRECTION_OUT_OF_RANGE,

    /** The generated CSV unexpectedly failed validation. */
    CSV_GENERATION_FAILED,
}

/** A rejected measurement; [bandIndex] is -1 when the failure is not band-specific. */
data class FrFailure(
    val kind: FrFailureKind,
    val bandIndex: Int = -1,
    val valueDb: Float = Float.NaN,
)

/** One measured band; all dB values are relative to the same playback session. */
data class FrBandResult(
    val centerHz: Float,
    /** Reference level from the external source (arbitrary consistent dB units). */
    val referenceDb: Float,
    /** Unweighted band level recorded by the phone, in dBFS. */
    val measuredDbfs: Float,
    /** Background noise in the band during the leading silence, in dBFS. */
    val noiseDbfs: Float,
    val snrDb: Float,
    /** Difference between the first and second half of the measure window. */
    val spreadDb: Float,
    /** Measured phone response relative to the equal-weight band mean, in dB. */
    val responseDb: Float,
    /** Gain to add to the displayed spectrum (negative of the response), in dB. */
    val correctionDb: Float,
)

/** Validated result of a guided frequency-response measurement. */
data class FrMeasurementResult(
    val bands: List<FrBandResult>,
    val sampleRate: Int,
    val source: Int,
    val referenceMode: FrReferenceMode,
    val peakDbfs: Float,
    val headroomDb: Float,
    val minSnrDb: Float,
    val maxSpreadDb: Float,
    /** Exact generated CSV text stored in the config; the SHA-256 is over this text. */
    val csvText: String,
    val curve: MicCorrectionCurve,
    val displayName: String,
) {
    val sha256: String get() = curve.sha256
    val minCorrectionDb: Float get() = bands.minOf { it.correctionDb }
    val maxCorrectionDb: Float get() = bands.maxOf { it.correctionDb }
}

sealed interface FrEvaluation {
    data class Valid(val result: FrMeasurementResult) : FrEvaluation
    data class Invalid(val failure: FrFailure) : FrEvaluation
}

/** A validated reference CSV curve from an external calibrated source. */
data class FrReferenceCurve(
    val curve: MicCorrectionCurve,
    val csvText: String,
    val displayName: String,
)

sealed interface FrReferenceCsvValidation {
    data class Valid(val reference: FrReferenceCurve) : FrReferenceCsvValidation
    data class Invalid(val issue: MicCorrectionIssue) : FrReferenceCsvValidation
}

/**
 * Validates a reference curve CSV for the guided wizard. The format is the
 * same two-column CSV as correction curves (frequency in Hz, dB level),
 * except that the header names are not restricted and a header, if present,
 * is simply skipped by [MicCorrectionCurve.parseCsv]. Frequencies and levels
 * are parsed and validated by the shared curve parser; this object only adds
 * the size, strict UTF-8 and frequency-span checks and reuses
 * [MicCorrectionIssue] so the UI can show the same messages.
 *
 * The second column is interpreted as a reference level measured by the
 * external calibrated source, not as a correction gain.
 */
object FrReferenceCsv {
    /** Strict UTF-8 decode; returns null for malformed input. */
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

    fun validate(bytes: ByteArray, displayName: String? = null): FrReferenceCsvValidation {
        if (bytes.isEmpty()) {
            return FrReferenceCsvValidation.Invalid(
                MicCorrectionIssue(MicCorrectionIssueKind.EMPTY_FILE),
            )
        }
        if (bytes.size > MicCorrectionCsvValidator.MAX_BYTES) {
            return FrReferenceCsvValidation.Invalid(
                MicCorrectionIssue(MicCorrectionIssueKind.FILE_TOO_LARGE),
            )
        }
        val text = decodeStrictUtf8(bytes)
            ?: return FrReferenceCsvValidation.Invalid(
                MicCorrectionIssue(MicCorrectionIssueKind.INVALID_UTF8),
            )
        return validate(text, displayName)
    }

    fun validate(text: String, displayName: String? = null): FrReferenceCsvValidation {
        if (text.isBlank()) {
            return FrReferenceCsvValidation.Invalid(
                MicCorrectionIssue(MicCorrectionIssueKind.EMPTY_FILE),
            )
        }
        if (text.toByteArray(Charsets.UTF_8).size > MicCorrectionCsvValidator.MAX_BYTES) {
            return FrReferenceCsvValidation.Invalid(
                MicCorrectionIssue(MicCorrectionIssueKind.FILE_TOO_LARGE),
            )
        }
        val curve = try {
            MicCorrectionCurve.parseCsv(text)
        } catch (e: IllegalArgumentException) {
            return FrReferenceCsvValidation.Invalid(
                MicCorrectionIssue(
                    kind = MicCorrectionIssueKind.CSV_PARSE_ERROR,
                    detail = e.message ?: e.javaClass.simpleName,
                ),
            )
        }
        if (curve.minFrequencyHz < MicCorrectionCsvValidator.MIN_FREQUENCY_HZ ||
            curve.maxFrequencyHz > MicCorrectionCsvValidator.MAX_FREQUENCY_HZ
        ) {
            return FrReferenceCsvValidation.Invalid(
                MicCorrectionIssue(
                    kind = MicCorrectionIssueKind.FREQUENCY_RANGE,
                    minFrequencyHz = curve.minFrequencyHz,
                    maxFrequencyHz = curve.maxFrequencyHz,
                ),
            )
        }
        val name = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_NAME
        return FrReferenceCsvValidation.Valid(FrReferenceCurve(curve, text, name))
    }

    const val DEFAULT_NAME = "reference-response.csv"
}

/**
 * State machine for the guided acoustic frequency-response wizard.
 *
 * Flow: confirm equipment/placement ([confirmSetup]) -> supply the external
 * reference ([setReferenceReading] or [useReferenceCsv]) -> [startMeasurement],
 * feed frames with [addFrame] using the production timestamp -> [finishMeasurement]
 * -> explicitly [confirmApply]. [retry] goes back to the reference step,
 * [abortMeasurement] stops an interrupted run without evaluating, and [cancel]
 * never produces an update. [confirmApply] is single-use.
 *
 * [sampleRate] and [source] describe the configuration snapshot the wizard was
 * opened with; the wizard never changes them and the result applies only to
 * that configuration.
 */
class FrequencyResponseWizardState(
    val sampleRate: Int,
    val source: Int = 0,
) {
    var step: FrStep = FrStep.SETUP
        private set

    var referenceMode: FrReferenceMode = FrReferenceMode.BAND_READINGS
        private set

    /** Index of the band currently shown by the one-at-a-time reference editor. */
    var referenceBandIndex: Int = 0
        private set

    var externalReferenceConfirmed: Boolean = false
        private set

    var placementConfirmed: Boolean = false
        private set

    var result: FrMeasurementResult? = null
        private set

    var failure: FrFailure? = null
        private set

    /** Issue reported by the last reference CSV attempt, if any. */
    var referenceCsvIssue: MicCorrectionIssue? = null
        private set

    /** Last successfully parsed reference CSV curve, if any. */
    var referenceCurve: FrReferenceCurve? = null
        private set

    val bands: List<FrBand> = FrequencyResponsePlan.bands(sampleRate)
    val timeline: FrTimeline = FrTimeline.forSampleRate(sampleRate, bands.size)
    val planUsable: Boolean =
        bands.size >= FrequencyResponsePlan.MIN_BANDS && timeline.fits()

    private val readings = arrayOfNulls<Float>(bands.size)
    private val noiseEnergy = DoubleArray(bands.size)
    private val noiseFrames = IntArray(bands.size)
    private val bandEnergy = Array(bands.size) { DoubleArray(2) }
    private val bandFrames = Array(bands.size) { IntArray(2) }
    private val bandWindowFrames = IntArray(bands.size)
    private var noiseWindowFrames = 0
    private var startTimeMs: Long? = null
    private var lastTimestampMs: Long? = null
    private var frameCount = 0L
    private var maxPeakDb = SILENCE_FLOOR_DB

    /** Band centres not covered by the loaded reference curve (no endpoint clamping). */
    val referenceCoverageMissingHz: List<Float>
        get() {
            val curve = referenceCurve?.curve ?: return emptyList()
            return bands.map { it.centerHz }
                .filter { it < curve.minFrequencyHz || it > curve.maxFrequencyHz }
        }

    // --- Setup -------------------------------------------------------------

    /** Records the two setup checkboxes without advancing (used while the user edits them). */
    fun setSetupConfirmations(externalReferenceReady: Boolean, placementReady: Boolean) {
        if (step != FrStep.SETUP) return
        externalReferenceConfirmed = externalReferenceReady
        placementConfirmed = placementReady
    }

    /**
     * Records the two setup confirmations. Only when both are true and the
     * sample-rate plan is usable does the wizard advance to [FrStep.REFERENCE].
     */
    fun confirmSetup(externalReferenceReady: Boolean, placementReady: Boolean): Boolean {
        if (step != FrStep.SETUP) return false
        setSetupConfirmations(externalReferenceReady, placementReady)
        if (!externalReferenceReady || !placementReady || !planUsable) return false
        referenceBandIndex = 0
        step = FrStep.REFERENCE
        return true
    }

    /** Returns from the reference step to the setup step, keeping entered values. */
    fun backToSetup(): Boolean {
        if (step != FrStep.REFERENCE) return false
        referenceBandIndex = 0
        step = FrStep.SETUP
        return true
    }

    // --- Reference ---------------------------------------------------------

    fun selectReferenceMode(mode: FrReferenceMode) {
        if (step != FrStep.REFERENCE) return
        referenceMode = mode
        referenceBandIndex = 0
    }

    /**
     * Selects the band shown by the one-at-a-time reference editor.
     * Returns false outside [FrStep.REFERENCE] or for an out-of-range index.
     */
    fun selectReferenceBand(index: Int): Boolean {
        if (step != FrStep.REFERENCE) return false
        if (index !in bands.indices) return false
        referenceBandIndex = index
        return true
    }

    /** Moves to the next band; returns false when already on the last band. */
    fun nextReferenceBand(): Boolean = selectReferenceBand(referenceBandIndex + 1)

    /** Moves to the previous band; returns false when already on the first band. */
    fun previousReferenceBand(): Boolean = selectReferenceBand(referenceBandIndex - 1)

    /** True when the band at [index] has a stored reference reading. */
    fun hasReferenceReading(index: Int): Boolean = readings.getOrNull(index) != null

    /** True when every band except the one currently shown has a stored reading. */
    fun referenceBandsFilledExceptCurrent(): Boolean =
        bands.indices.all { it == referenceBandIndex || readings[it] != null }

    /**
     * Sets one per-band reference reading (arbitrary consistent dB unit).
     * Returns false and clears the slot for null, non-finite or out-of-range
     * values (-200..200 dB). The spread across all bands is checked by
     * [referenceReady].
     */
    fun setReferenceReading(index: Int, valueDb: Float?): Boolean {
        if (step != FrStep.REFERENCE) return false
        if (index !in bands.indices) return false
        if (valueDb == null || !isValidReferenceValue(valueDb)) {
            readings[index] = null
            return false
        }
        readings[index] = valueDb
        return true
    }

    fun referenceReading(index: Int): Float? = readings.getOrNull(index)

    /** Loads reference bytes; returns true only when valid and covering every band centre. */
    fun useReferenceCsv(bytes: ByteArray, displayName: String? = null): Boolean =
        acceptReference(FrReferenceCsv.validate(bytes, displayName))

    /** Loads reference CSV text; returns true only when valid and covering every band centre. */
    fun useReferenceCsv(text: String, displayName: String? = null): Boolean =
        acceptReference(FrReferenceCsv.validate(text, displayName))

    private fun acceptReference(validation: FrReferenceCsvValidation): Boolean {
        if (step != FrStep.REFERENCE) return false
        return when (validation) {
            is FrReferenceCsvValidation.Valid -> {
                referenceCurve = validation.reference
                referenceCsvIssue = null
                referenceCoverageMissingHz.isEmpty()
            }
            is FrReferenceCsvValidation.Invalid -> {
                referenceCurve = null
                referenceCsvIssue = validation.issue
                false
            }
        }
    }

    fun clearReferenceCsv() {
        referenceCurve = null
        referenceCsvIssue = null
    }

    /** True when the currently selected reference mode has usable data for every band. */
    fun referenceReady(): Boolean = when (referenceMode) {
        FrReferenceMode.BAND_READINGS -> referenceReadingsValid()
        FrReferenceMode.CSV_CURVE ->
            referenceCurve != null &&
                referenceCsvIssue == null &&
                referenceCoverageMissingHz.isEmpty()
    }

    private fun referenceReadingsValid(): Boolean {
        if (readings.any { it == null }) return false
        val values = readings.map { it!! }
        if (values.any { !isValidReferenceValue(it) }) return false
        return values.max() - values.min() <= MAX_REFERENCE_SPREAD_DB
    }

    private fun referenceValues(): FloatArray? {
        if (!referenceReady()) return null
        return when (referenceMode) {
            FrReferenceMode.BAND_READINGS -> FloatArray(bands.size) { readings[it]!! }
            FrReferenceMode.CSV_CURVE -> {
                val curve = referenceCurve?.curve ?: return null
                FloatArray(bands.size) { curve.gainDbAt(bands[it].centerHz) }
            }
        }
    }

    // --- Measurement -------------------------------------------------------

    /**
     * Starts a measurement anchored at [startTimeMs] in the same clock as the
     * frame timestamps passed to [addFrame]. Returns false unless the wizard
     * is on the reference step with a complete, usable reference.
     */
    fun startMeasurement(startTimeMs: Long): Boolean {
        if (step != FrStep.REFERENCE) return false
        if (!planUsable) return false
        if (referenceValues() == null) return false
        resetMeasurement()
        this.startTimeMs = startTimeMs
        result = null
        failure = null
        step = FrStep.MEASURING
        return true
    }

    /**
     * Feeds one analysed frame. [bandLevelsDbfs] holds one unweighted dBFS level
     * per band (NaN when the frame had no eligible bin). [timestampMs] is the
     * frame's production timestamp in the same clock as the start time, so a
     * dropped frame never shifts the timeline.
     */
    fun addFrame(bandLevelsDbfs: FloatArray, peakDb: Float, timestampMs: Long) {
        if (step != FrStep.MEASURING) return
        val start = startTimeMs ?: return
        val bandCount = bands.size
        if (bandLevelsDbfs.size != bandCount) return
        val elapsedMs = timestampMs - start
        if (elapsedMs < 0L) return
        frameCount++
        if (peakDb.isFinite()) {
            val peak = peakDb.coerceIn(SILENCE_FLOOR_DB, 0f)
            if (peak > maxPeakDb) maxPeakDb = peak
        }
        lastTimestampMs = timestampMs
        val seconds = elapsedMs / 1000f
        if (seconds <= timeline.noiseWindowEndSeconds) {
            noiseWindowFrames++
            for (i in 0 until bandCount) {
                val db = bandLevelsDbfs[i]
                if (db.isFinite()) {
                    noiseEnergy[i] += dbToEnergy(db)
                    noiseFrames[i]++
                }
            }
            return
        }
        for (i in 0 until bandCount) {
            val into = seconds - timeline.measureStartSeconds(i)
            if (into < 0f || into > timeline.measureSeconds) continue
            bandWindowFrames[i]++
            val db = bandLevelsDbfs[i]
            if (!db.isFinite()) continue
            val half = if (into < timeline.measureSeconds / 2f) 0 else 1
            bandEnergy[i][half] += dbToEnergy(db)
            bandFrames[i][half]++
        }
    }

    /** Audio time covered by the last received frame, relative to the measurement start. */
    fun elapsedSeconds(): Float = lastTimestampSeconds()

    /** Wall-clock elapsed time since [startMeasurement]'s anchor; for UI progress. */
    fun wallElapsedSeconds(nowMs: Long): Float {
        val start = startTimeMs ?: return 0f
        return ((nowMs - start).coerceAtLeast(0L)) / 1000f
    }

    private fun lastTimestampSeconds(): Float {
        val start = startTimeMs ?: return 0f
        val last = lastTimestampMs ?: return 0f
        return ((last - start).coerceAtLeast(0L)) / 1000f
    }

    fun measurementComplete(): Boolean =
        step == FrStep.MEASURING &&
            elapsedSeconds() >= timeline.totalSeconds - TIMELINE_EPSILON_SECONDS

    fun currentPeakDbfs(): Float = maxPeakDb

    /**
     * -1 during the leading silence or a gap, otherwise the band whose tone
     * should be sounding at [elapsedSeconds].
     */
    fun currentBandIndex(elapsedSeconds: Float): Int {
        if (elapsedSeconds <= timeline.noiseSeconds - timeline.noiseGuardSeconds) return -1
        for (i in bands.indices) {
            if (elapsedSeconds < timeline.bandStartSeconds(i)) return -1
            if (elapsedSeconds <= timeline.bandStartSeconds(i) + timeline.toneSeconds) return i
        }
        return -1
    }

    /**
     * Finishes a measurement and evaluates it. Returns null when not measuring;
     * an invalid measurement moves to [FrStep.INVALID] without a result.
     */
    fun finishMeasurement(): FrEvaluation? {
        if (step != FrStep.MEASURING) return null
        val evaluation = evaluate()
        when (evaluation) {
            is FrEvaluation.Valid -> {
                result = evaluation.result
                failure = null
                step = FrStep.RESULT
            }
            is FrEvaluation.Invalid -> {
                result = null
                failure = evaluation.failure
                step = FrStep.INVALID
            }
        }
        return evaluation
    }

    /** Aborts an interrupted measurement without evaluating; keeps reference inputs. */
    fun abortMeasurement() {
        if (step != FrStep.MEASURING) return
        resetMeasurement()
        step = FrStep.REFERENCE
    }

    /** Goes back to the reference step after a failed or unwanted result. */
    fun retry() {
        if (step != FrStep.INVALID && step != FrStep.RESULT) return
        resetMeasurement()
        result = null
        failure = null
        step = FrStep.REFERENCE
    }

    /**
     * Commits a valid result. Returns null unless the wizard is showing a valid
     * result; a second call does nothing (single-use).
     */
    fun confirmApply(): MicCorrectionUpdate? {
        if (step != FrStep.RESULT) return null
        val current = result ?: return null
        step = FrStep.APPLIED
        return MicCorrectionUpdate(
            micCorrectionEnabled = true,
            micCorrectionCsv = current.csvText,
            micCorrectionName = current.displayName,
        )
    }

    /** Convenience: applies the confirmed result to [config], or returns it untouched. */
    fun applyTo(config: AnalysisConfig): AnalysisConfig =
        confirmApply()?.applyTo(config) ?: config

    fun cancel() {
        resetMeasurement()
        result = null
        failure = null
        step = FrStep.CANCELLED
    }

    private fun resetMeasurement() {
        noiseEnergy.fill(0.0)
        noiseFrames.fill(0)
        for (i in bandEnergy.indices) {
            bandEnergy[i][0] = 0.0
            bandEnergy[i][1] = 0.0
            bandFrames[i][0] = 0
            bandFrames[i][1] = 0
        }
        bandWindowFrames.fill(0)
        noiseWindowFrames = 0
        startTimeMs = null
        lastTimestampMs = null
        frameCount = 0L
        maxPeakDb = SILENCE_FLOOR_DB
    }

    // --- Evaluation --------------------------------------------------------

    private fun evaluate(): FrEvaluation {
        val refs = referenceValues()
            ?: return invalid(FrFailure(FrFailureKind.NO_REFERENCE))
        val bandCount = bands.size
        if (bandCount < FrequencyResponsePlan.MIN_BANDS || !planUsable) {
            return invalid(FrFailure(FrFailureKind.TOO_SHORT, valueDb = elapsedSeconds()))
        }
        val total = timeline.totalSeconds
        if (frameCount <= 0L || elapsedSeconds() < total - TIMELINE_EPSILON_SECONDS) {
            return invalid(FrFailure(FrFailureKind.TOO_SHORT, valueDb = elapsedSeconds()))
        }
        if (noiseWindowFrames <= 0) {
            return invalid(FrFailure(FrFailureKind.NOISE_UNMEASURED))
        }
        for (i in 0 until bandCount) {
            if (noiseFrames[i] < MIN_NOISE_FRAMES) {
                return invalid(FrFailure(FrFailureKind.NOISE_UNMEASURED, bandIndex = i))
            }
            if (bandWindowFrames[i] <= 0 || bandFrames[i][0] + bandFrames[i][1] <= 0) {
                return invalid(FrFailure(FrFailureKind.MISSING_BAND, bandIndex = i))
            }
            if (bandFrames[i][0] < MIN_FRAMES_PER_HALF || bandFrames[i][1] < MIN_FRAMES_PER_HALF) {
                return invalid(FrFailure(FrFailureKind.TOO_SHORT, bandIndex = i))
            }
        }
        val peak = maxPeakDb
        if (peak >= CLIP_PEAK_DBFS) {
            return invalid(FrFailure(FrFailureKind.CLIPPED, valueDb = peak))
        }
        val headroom = -peak
        if (headroom < MIN_HEADROOM_DB) {
            return invalid(FrFailure(FrFailureKind.LOW_HEADROOM, valueDb = headroom))
        }
        val measured = FloatArray(bandCount)
        val noise = FloatArray(bandCount)
        val snr = FloatArray(bandCount)
        val spread = FloatArray(bandCount)
        for (i in 0 until bandCount) {
            val totalFrames = bandFrames[i][0] + bandFrames[i][1]
            val m = energyToDb((bandEnergy[i][0] + bandEnergy[i][1]) / totalFrames.toDouble())
            val n = energyToDb(noiseEnergy[i] / noiseFrames[i].toDouble())
            if (!m.isFinite() || m <= SILENCE_FLOOR_DB || m < MIN_LEVEL_DBFS) {
                return invalid(FrFailure(FrFailureKind.QUIET_BAND, i, m))
            }
            val s = m - n
            if (!s.isFinite() || s < MIN_SNR_DB) {
                return invalid(FrFailure(FrFailureKind.NOISY_BAND, i, s))
            }
            val h0 = energyToDb(bandEnergy[i][0] / bandFrames[i][0].toDouble())
            val h1 = energyToDb(bandEnergy[i][1] / bandFrames[i][1].toDouble())
            val d = abs(h0 - h1)
            if (!d.isFinite() || d > MAX_STABILITY_SPREAD_DB) {
                return invalid(FrFailure(FrFailureKind.UNSTABLE_BAND, i, d))
            }
            measured[i] = m
            noise[i] = n
            snr[i] = s
            spread[i] = d
        }
        val differences = FloatArray(bandCount) { measured[it] - refs[it] }
        if (differences.any { !it.isFinite() }) {
            return invalid(FrFailure(FrFailureKind.NO_REFERENCE))
        }
        val meanDifference = differences.sum() / bandCount
        val corrections = FloatArray(bandCount) { meanDifference - differences[it] }
        for (i in 0 until bandCount) {
            if (!corrections[i].isFinite() || abs(corrections[i]) > MAX_CORRECTION_DB) {
                return invalid(FrFailure(FrFailureKind.CORRECTION_OUT_OF_RANGE, i, corrections[i]))
            }
        }
        val csv = buildCsv(corrections)
        val preview = (MicCorrectionCsvValidator.validate(csv, DISPLAY_NAME) as? MicCorrectionValidation.Valid)
            ?.preview
            ?: return invalid(FrFailure(FrFailureKind.CSV_GENERATION_FAILED))
        val bandResults = bands.mapIndexed { i, band ->
            FrBandResult(
                centerHz = band.centerHz,
                referenceDb = refs[i],
                measuredDbfs = measured[i],
                noiseDbfs = noise[i],
                snrDb = snr[i],
                spreadDb = spread[i],
                responseDb = differences[i] - meanDifference,
                correctionDb = corrections[i],
            )
        }
        return FrEvaluation.Valid(
            FrMeasurementResult(
                bands = bandResults,
                sampleRate = sampleRate,
                source = source,
                referenceMode = referenceMode,
                peakDbfs = peak,
                headroomDb = headroom,
                minSnrDb = snr.min(),
                maxSpreadDb = spread.max(),
                csvText = csv,
                curve = preview.curve,
                displayName = DISPLAY_NAME,
            ),
        )
    }

    private fun buildCsv(corrections: FloatArray): String {
        val builder = StringBuilder()
        builder.append("# SpectraLog guided frequency-response calibration\n")
        builder.append("# sample_rate_hz=").append(sampleRate).append('\n')
        builder.append("# bands=").append(bands.size).append('\n')
        builder.append("# reference=").append(
            if (referenceMode == FrReferenceMode.BAND_READINGS) {
                "per-band readings"
            } else {
                "reference curve CSV"
            },
        ).append('\n')
        builder.append("frequency_hz,gain_db\n")
        for (i in bands.indices) {
            builder.append(FrequencyResponsePlan.formatFrequency(bands[i].centerHz))
                .append(',')
                .append(formatGain(corrections[i]))
                .append('\n')
        }
        return builder.toString()
    }

    private fun formatGain(value: Float): String {
        val normalized = if (abs(value) < 0.005f) 0f else value
        val text = String.format(Locale.US, "%.2f", normalized)
        return if (text == "-0.00") "0.00" else text
    }

    private fun invalid(failure: FrFailure): FrEvaluation = FrEvaluation.Invalid(failure)

    companion object {
        /** Display name stored with the generated curve in the configuration. */
        const val DISPLAY_NAME = "guided-frequency-response.csv"

        const val SILENCE_FLOOR_DB = -160f
        const val MIN_LEVEL_DBFS = -55f
        const val MIN_SNR_DB = 15f
        const val CLIP_PEAK_DBFS = -0.1f
        const val MIN_HEADROOM_DB = 6f
        const val MAX_STABILITY_SPREAD_DB = 1.5f
        const val MAX_CORRECTION_DB = 12f
        const val MIN_REFERENCE_DB = -200f
        const val MAX_REFERENCE_DB = 200f
        const val MAX_REFERENCE_SPREAD_DB = 60f
        const val MIN_NOISE_FRAMES = 3
        const val MIN_FRAMES_PER_HALF = 3
        const val TIMELINE_EPSILON_SECONDS = 0.05f

        /** FFT size and window forced for the temporary measurement capture. */
        const val MEASUREMENT_FFT_SIZE = FrTimeline.FFT_SIZE
        val MEASUREMENT_WINDOW: WindowFunction = FrTimeline.WINDOW

        fun isValidReferenceValue(db: Float): Boolean =
            db.isFinite() && db >= MIN_REFERENCE_DB && db <= MAX_REFERENCE_DB

        private fun dbToEnergy(db: Float): Double = 10.0.pow(db / 10.0)

        private fun energyToDb(energy: Double): Float =
            if (energy <= 0.0) {
                SILENCE_FLOOR_DB
            } else {
                (10.0 * log10(energy)).toFloat().coerceAtLeast(SILENCE_FLOOR_DB)
            }
    }
}

/**
 * Parses one reference dB reading typed by the user. Accepts a dot or comma
 * decimal separator plus surrounding whitespace; blank or non-numeric text
 * yields null so the wizard can flag the field instead of storing a value.
 */
fun parseFrReferenceNumber(raw: String?): Float? =
    raw?.trim()?.replace(',', '.')?.toFloatOrNull()
