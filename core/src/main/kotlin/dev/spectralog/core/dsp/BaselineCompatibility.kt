package dev.spectralog.core.dsp

/**
 * In-memory baseline captured from a produced frame. It stores copies of the
 * baseline's dB bins and frequency grid together with the processing identity
 * of the session that produced it, so later comparisons do not depend on the
 * current settings.
 */
data class BaselineSnapshot(
    val frame: SpectrumFrame,
    val identity: ProcessingIdentity,
    val grid: FrequencyGrid,
) {
    companion object {
        /** Snapshots [frame] with deep copies of its arrays, or null without provenance. */
        fun from(frame: SpectrumFrame): BaselineSnapshot? {
            val provenance = frame.provenance ?: return null
            return BaselineSnapshot(
                frame = frame.copy(
                    binsDb = frame.binsDb.copyOf(),
                    binFrequenciesHz = frame.binFrequenciesHz?.copyOf(),
                ),
                identity = provenance.identity,
                grid = provenance.grid,
            )
        }
    }
}

/** A concrete reason why a baseline cannot be subtracted from the current frame. */
enum class BaselineMismatch {
    STALE_FRAME,
    MISSING_CONTEXT,
    MODE,
    SAMPLE_RATE,
    FFT_SIZE,
    WINDOW,
    DC_REMOVAL,
    GRID,
    FILTER,
    HOP,
    AVERAGING,
    MIC_CORRECTION,
}

data class BaselineCheck(val mismatches: List<BaselineMismatch>) {
    val compatible: Boolean get() = mismatches.isEmpty()
}

/**
 * Pure baseline compatibility rules shared by the app and JVM tests.
 *
 * - A frame must carry provenance and, when [activeSessionToken] is supplied,
 *   must have been produced by that session run (stale deliveries are rejected).
 * - FFT baselines compare actual sample rate, actual FFT size, window and
 *   DC-removal; band baselines compare mode, actual sample rate and the centre
 *   sequence, ignoring inactive FFT parameters.
 * - Filter, effective hop, averaging and microphone-correction identity are
 *   compared in both paths.
 * - The actual frequency grid is always compared.
 */
object BaselineCompatibility {
    fun check(
        baseline: BaselineSnapshot,
        current: SpectrumFrame,
        activeSessionToken: Long? = null,
    ): BaselineCheck {
        val provenance = current.provenance
            ?: return BaselineCheck(listOf(BaselineMismatch.MISSING_CONTEXT))
        if (activeSessionToken != null && provenance.sessionToken != activeSessionToken) {
            return BaselineCheck(listOf(BaselineMismatch.STALE_FRAME))
        }
        return BaselineCheck(mismatches(baseline, provenance))
    }

    private fun mismatches(
        baseline: BaselineSnapshot,
        provenance: FrameProvenance,
    ): List<BaselineMismatch> {
        val baselineIdentity = baseline.identity
        val current = provenance.identity
        val result = ArrayList<BaselineMismatch>()
        if (baselineIdentity.analysisMode != current.analysisMode) {
            result += BaselineMismatch.MODE
        }
        if (baselineIdentity.sampleRate != current.sampleRate) {
            result += BaselineMismatch.SAMPLE_RATE
        }
        if (baselineIdentity.analysisMode == AnalysisMode.FFT &&
            current.analysisMode == AnalysisMode.FFT
        ) {
            if (baselineIdentity.fftSize != current.fftSize) {
                result += BaselineMismatch.FFT_SIZE
            }
            if (baselineIdentity.window != current.window) {
                result += BaselineMismatch.WINDOW
            }
            if (baselineIdentity.subtractDc != current.subtractDc) {
                result += BaselineMismatch.DC_REMOVAL
            }
        }
        if (baseline.grid != provenance.grid) {
            result += BaselineMismatch.GRID
        }
        if (baselineIdentity.filter != current.filter ||
            baselineIdentity.filterDetail != current.filterDetail
        ) {
            result += BaselineMismatch.FILTER
        }
        if (baselineIdentity.hopSamples != current.hopSamples) {
            result += BaselineMismatch.HOP
        }
        if (baselineIdentity.averagingMode != current.averagingMode ||
            baselineIdentity.averagingFrames != current.averagingFrames ||
            baselineIdentity.averagingTauMs != current.averagingTauMs
        ) {
            result += BaselineMismatch.AVERAGING
        }
        if (baselineIdentity.micCorrectionSha256 != current.micCorrectionSha256) {
            result += BaselineMismatch.MIC_CORRECTION
        }
        return result
    }

    /**
     * Current minus baseline bin values, or null when the baseline is not
     * compatible with [current]. Subtracting a frame from itself yields zeros.
     */
    fun difference(
        baseline: BaselineSnapshot,
        current: SpectrumFrame,
        activeSessionToken: Long? = null,
    ): SpectrumFrame? {
        if (!check(baseline, current, activeSessionToken).compatible) return null
        if (current.binCount != baseline.frame.binCount) return null
        val difference = FloatArray(current.binCount) { index ->
            current.binsDb[index] - baseline.frame.binsDb[index]
        }
        return current.copy(
            binsDb = difference,
            binFrequenciesHz = current.binFrequenciesHz?.copyOf(),
        )
    }
}
