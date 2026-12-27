package dev.spectralog.core.dsp

/**
 * Identity of the processing configuration that produced a [SpectrumFrame].
 *
 * It is derived once when a session starts (or when a live processing input
 * such as the microphone correction changes) and attached by reference to every
 * frame, so compatibility checks never hash configuration per frame.
 *
 * FFT-only fields ([fftSize], [window], [subtractDc]) are null for band-based
 * analyses, where those parameters are inactive. [sampleRate] is the actual
 * rate used to analyse the samples, which for replay is the recorded file rate
 * rather than the microphone setting.
 */
data class ProcessingIdentity(
    val analysisMode: AnalysisMode,
    val sampleRate: Int,
    val fftSize: Int?,
    val window: WindowFunction?,
    val subtractDc: Boolean?,
    val filter: FilterPreset,
    val hopSamples: Int,
    val averagingMode: SpectrumAveraging,
    val averagingFrames: Int,
    val averagingTauMs: Int,
    val micCorrectionSha256: String?,
    /**
     * Canonical description of an editable custom filter (type, cutoff, Q),
     * or null for the fixed system presets so their identity stays [filter].
     */
    val filterDetail: String? = null,
)

/** Actual frequency grid of a produced frame: uniform FFT bins or explicit centres. */
sealed class FrequencyGrid {
    abstract val binCount: Int

    data class UniformFft(
        val sampleRate: Int,
        val fftSize: Int,
        override val binCount: Int,
    ) : FrequencyGrid()

    class BandCentres(frequenciesHz: FloatArray) : FrequencyGrid() {
        private val values = frequenciesHz.copyOf()

        override val binCount: Int get() = values.size

        fun frequenciesHz(): FloatArray = values.copyOf()

        override fun equals(other: Any?): Boolean =
            other is BandCentres && values.contentEquals(other.values)

        override fun hashCode(): Int = values.contentHashCode()
    }

    companion object {
        /** Grid described by a produced frame's own rate, size and bin centres. */
        fun of(frame: SpectrumFrame): FrequencyGrid {
            val centers = frame.binFrequenciesHz
            return if (centers == null) {
                UniformFft(frame.sampleRate, frame.fftSize, frame.binCount)
            } else {
                BandCentres(centers)
            }
        }
    }
}

/**
 * Provenance stamped by the analysis session on every frame it publishes.
 *
 * [sessionToken] identifies the worker run that produced the frame and is used
 * to reject stale deliveries. It is intentionally excluded from processing
 * compatibility: a fresh session with identical processing and grid settings
 * is compatible with a baseline captured earlier.
 */
data class FrameProvenance(
    val sessionToken: Long,
    val identity: ProcessingIdentity,
    val grid: FrequencyGrid,
)
