package dev.spectralog.core.dsp

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * One trigger criterion of [EventDetector].
 *
 * A criterion is evaluated independently on every analysis frame and only the
 * criteria in [EventDetectorConfig.enabledTriggers] can make a frame active.
 * See [EventDetector] for the exact definition and units of each feature.
 */
enum class EventTrigger {
    /**
     * ENBW-normalised RMS level of the whole analysis band in dBFS, computed
     * with [BandPowerIntegrator.integrateBand]. Fires when the level is at or
     * above [EventDetectorConfig.levelThresholdDbfs].
     *
     * This is an **absolute** gate: enabled on its own it also fires on a
     * steady loud tone or noise. Combine it with a change-sensitive criterion
     * through [EventDetectorConfig.minTriggersPerFrame] when only transients
     * should be reported.
     */
    LEVEL,

    /**
     * Relative half-wave rectified spectral flux between consecutive frames:
     *
     *     flux = ||max(0, a_t - a_{t-1})||_2 / ||a_{t-1}||_2
     *
     * with linear bin magnitudes `a = 10^(dB / 20)` over the analysis band.
     * Stationary white noise reads well below 1 (about 0.3-0.7 depending on
     * frame overlap), a stationary tone close to 0, and a broadband transient
     * that rises above the background reads well above 1 (the ratio grows with
     * the transient-to-background amplitude ratio). Fires when the flux is at or above
     * [EventDetectorConfig.fluxThreshold]. The first frame (and the first frame
     * after a skipped/invalid frame) has no flux and can never fire.
     */
    SPECTRAL_FLUX,

    /**
     * Time-domain crest factor `peak(|x|) / rms(x)` of the analysis frame block.
     * A sine reads about 1.41 and stationary Gaussian noise about 3-4.5, while
     * a click raises the peak relative to the frame RMS. Fires when the crest
     * factor is at or above [EventDetectorConfig.crestThreshold].
     *
     * Only available for sample input ([EventDetector.detect] on a sample
     * array): spectrum frames carry no time-domain samples, so this criterion
     * never fires in the frame-based entry point.
     */
    CREST_FACTOR,

    /**
     * Largest positive rise of any configured band level between consecutive
     * frames in dB per second:
     *
     *     rate_b = (level_b(t) - level_b(t - 1)) / dtSeconds
     *
     * Band levels come from [BandPowerIntegrator.integrateBand]. Only positive
     * rates are considered; a decaying event contributes 0. Fires when the
     * largest rate is at or above
     * [EventDetectorConfig.bandEnergyRateThresholdDbPerSec]. The first frame,
     * a non-increasing timestamp and bands without a finite level on both
     * frames contribute no rate.
     *
     * This criterion is disabled by default: with short frames the lowest
     * one-third-octave bands hold only one or two bins, so their level
     * fluctuates by several dB between frames and exceeds a dB-per-second
     * threshold on stationary noise. Enable it together with a suitable
     * `minHz` / [EventDetectorConfig.bandEdgesHz] / hop or combine it with
     * other criteria through [EventDetectorConfig.minTriggersPerFrame].
     */
    BAND_ENERGY_RATE,
}

/**
 * Configuration for [EventDetector.detect].
 *
 * The defaults target click / relay-like transients a few milliseconds long in
 * a quieter background. The default [enabledTriggers] deliberately excludes
 * [EventTrigger.LEVEL], because an absolute level threshold alone cannot tell
 * a transient from a steady loud signal, and [EventTrigger.BAND_ENERGY_RATE],
 * because narrow one-third-octave bands at short hops fluctuate on stationary
 * noise. Enable either explicitly, optionally with `minTriggersPerFrame = 2`,
 * to require an absolute level gate or a band-rate gate as well.
 *
 * @property fftSize FFT length used by the sample-array entry point; ignored
 *   for frame input (the frame's own `fftSize` is used). Must be greater than 1.
 * @property hopSize Hop between consecutive sample-input frames in samples;
 *   must be in `1..fftSize`. Smaller hops give finer event timing at the cost
 *   of more frames (and more overlap). Ignored for frame input.
 * @property window Window used for the sample-input FFT and for the ENBW
 *   normalisation of band levels. For frame input the caller must pass the
 *   same window that produced the frames (a [SpectrumFrame] does not record
 *   it), exactly like [BandPowerIntegrator].
 * @property subtractDc Passed to [SpectrumAnalyzer] for sample input.
 * @property minHz Lower edge of the analysis band in Hz. Level, spectral flux
 *   and band-energy rate all use this band; configured band edges are clipped
 *   to it.
 * @property maxHz Upper edge of the analysis band in Hz, or null for Nyquist.
 *   Must be greater than [minHz] when present.
 * @property bandEdgesHz Strictly ascending band edges in Hz used for band
 *   levels, band-energy rate and the reported event band. Null selects the
 *   one-third-octave bands of [BandPowerIntegrator.thirdOctaveBands] restricted
 *   to the analysis band. Edges are clipped to `[minHz, maxHz]` (and Nyquist);
 *   empty or invalid bands are dropped.
 * @property enabledTriggers Criteria allowed to fire; must not be empty.
 * @property minTriggersPerFrame A frame is active when at least this many
 *   enabled criteria fire on it. Must be in `1..enabledTriggers.size`. Use 2
 *   or more to combine criteria (for example level + spectral flux) so a
 *   single feature cannot trigger an event. In frame mode [EventTrigger.CREST_FACTOR]
 *   is never available, so an unattainable count simply produces no events.
 * @property levelThresholdDbfs Threshold for [EventTrigger.LEVEL] in dBFS using
 *   the [BandPowerIntegrator] RMS convention.
 * @property fluxThreshold Threshold for [EventTrigger.SPECTRAL_FLUX]
 *   (dimensionless relative magnitude, see [EventTrigger.SPECTRAL_FLUX]).
 *   Non-negative.
 * @property crestThreshold Threshold for [EventTrigger.CREST_FACTOR]; must be
 *   positive.
 * @property bandEnergyRateThresholdDbPerSec Threshold for the largest positive
 *   band-level rise in dB per second; non-negative.
 * @property bandSpreadDb Bands whose peak rise is within this many dB of the
 *   largest band rise are included in the reported event band span. Must be
 *   non-negative. With 0 only the strongest band is reported; a broadband
 *   transient that raises all bands almost equally reports the whole analysis
 *   band.
 * @property minTriggerFrames Minimum number of active frames in a candidate
 *   group before it becomes an event. The default of 2 rejects isolated
 *   single-frame outliers. A group with fewer active frames is still kept when
 *   the event's elevated tail (the hold region after its last active frame)
 *   shows that the transient sustained instead of being an isolated spike;
 *   those trailing frames are not counted as active. Must be at least 1.
 * @property mergeGapFrames Number of inactive frames that may separate two
 *   active frames while they are still merged into one event. 0 merges only
 *   directly adjacent active frames; non-negative.
 * @property holdMarginDb Margin in dB above the pre-onset baseline that keeps
 *   an event's trailing frames attached after the last active frame, so the
 *   reported duration covers the transient itself instead of only its rising
 *   edge. Non-negative.
 * @property holdMaxMs Maximum time in milliseconds that trailing hold frames
 *   may extend an event past its last active frame. 0 disables the hold
 *   extension. Non-negative.
 * @property minDurationMs Events whose reported duration is shorter than this
 *   are discarded. Non-negative.
 * @property baselineFrames Number of usable frames before an event's first
 *   active frame that are averaged (in the power domain) to form the baseline
 *   used for the hold test and for the per-band rise of the reported event
 *   band. Must be at least 1. When no finite baseline frame exists, the
 *   minimum finite level over the sequence is used instead.
 */
data class EventDetectorConfig(
    val fftSize: Int = 1024,
    val hopSize: Int = 256,
    val window: WindowFunction = WindowFunction.VON_HANN,
    val subtractDc: Boolean = true,
    val minHz: Float = 40f,
    val maxHz: Float? = null,
    val bandEdgesHz: List<Float>? = null,
    val enabledTriggers: Set<EventTrigger> = DEFAULT_ENABLED_TRIGGERS,
    val minTriggersPerFrame: Int = 1,
    val levelThresholdDbfs: Float = -20f,
    val fluxThreshold: Float = 1.5f,
    val crestThreshold: Float = 6f,
    val bandEnergyRateThresholdDbPerSec: Float = 2000f,
    val bandSpreadDb: Float = 6f,
    val minTriggerFrames: Int = 2,
    val mergeGapFrames: Int = 1,
    val holdMarginDb: Float = 3f,
    val holdMaxMs: Long = 200L,
    val minDurationMs: Long = 0L,
    val baselineFrames: Int = 8,
) {
    init {
        require(fftSize > 1) { "fftSize must be greater than 1, was $fftSize" }
        require(hopSize in 1..fftSize) { "hopSize must be in 1..fftSize ($fftSize), was $hopSize" }
        require(minHz.isFinite() && minHz >= 0f) {
            "minHz must be finite and non-negative, was $minHz"
        }
        require(maxHz == null || (maxHz.isFinite() && maxHz > minHz)) {
            "maxHz must be null or a finite value greater than minHz ($minHz), was $maxHz"
        }
        val edges = bandEdgesHz
        if (edges != null) {
            require(edges.size >= 2) {
                "bandEdgesHz must contain at least two edges, was ${edges.size}"
            }
            for (k in edges.indices) {
                require(edges[k].isFinite() && edges[k] >= 0f) {
                    "bandEdgesHz[$k] must be finite and non-negative, was ${edges[k]}"
                }
                if (k > 0) {
                    require(edges[k] > edges[k - 1]) {
                        "bandEdgesHz must be strictly ascending; ${edges[k]} follows ${edges[k - 1]}"
                    }
                }
            }
        }
        require(enabledTriggers.isNotEmpty()) { "enabledTriggers must not be empty" }
        require(minTriggersPerFrame in 1..enabledTriggers.size) {
            "minTriggersPerFrame must be in 1..${enabledTriggers.size}, was $minTriggersPerFrame"
        }
        require(levelThresholdDbfs.isFinite()) {
            "levelThresholdDbfs must be finite, was $levelThresholdDbfs"
        }
        require(fluxThreshold.isFinite() && fluxThreshold >= 0f) {
            "fluxThreshold must be finite and non-negative, was $fluxThreshold"
        }
        require(crestThreshold.isFinite() && crestThreshold > 0f) {
            "crestThreshold must be finite and positive, was $crestThreshold"
        }
        require(bandEnergyRateThresholdDbPerSec.isFinite() && bandEnergyRateThresholdDbPerSec >= 0f) {
            "bandEnergyRateThresholdDbPerSec must be finite and non-negative, was $bandEnergyRateThresholdDbPerSec"
        }
        require(bandSpreadDb.isFinite() && bandSpreadDb >= 0f) {
            "bandSpreadDb must be finite and non-negative, was $bandSpreadDb"
        }
        require(minTriggerFrames >= 1) {
            "minTriggerFrames must be at least 1, was $minTriggerFrames"
        }
        require(mergeGapFrames >= 0) {
            "mergeGapFrames must be non-negative, was $mergeGapFrames"
        }
        require(holdMarginDb.isFinite() && holdMarginDb >= 0f) {
            "holdMarginDb must be finite and non-negative, was $holdMarginDb"
        }
        require(holdMaxMs >= 0L) { "holdMaxMs must be non-negative, was $holdMaxMs" }
        require(minDurationMs >= 0L) { "minDurationMs must be non-negative, was $minDurationMs" }
        require(baselineFrames >= 1) { "baselineFrames must be at least 1, was $baselineFrames" }
    }

    companion object {
        /**
         * Criteria enabled by default: spectral flux and, for sample input,
         * crest factor. Absolute level and band-energy rate are opt-in (see
         * [EventTrigger.LEVEL] and [EventTrigger.BAND_ENERGY_RATE]).
         */
        val DEFAULT_ENABLED_TRIGGERS: Set<EventTrigger> = setOf(
            EventTrigger.SPECTRAL_FLUX,
            EventTrigger.CREST_FACTOR,
        )
    }
}

/**
 * One detected transient event.
 *
 * All times are on the caller's millisecond timeline. With the sample-array
 * entry point, timestamps are the **end** of each analysis window, so
 * [timeMs] is the first triggered window end (within roughly one hop of the
 * physical onset) and [durationMs] spans the triggered and held frames plus
 * one hop.
 *
 * @property timeMs Timestamp of the first active frame (event onset estimate).
 * @property durationMs Reported event duration in milliseconds: last attached
 *   frame timestamp minus first active frame timestamp plus one frame period
 *   (the hop for sample input, the median positive frame spacing for frame
 *   input, rounded). Short events are smeared by the FFT window, so a
 *   clicks reads at least about the window length.
 * @property lowHz Lower edge of the reported event band span.
 * @property highHz Upper edge of the reported event band span. The span covers
 *   every configured band whose peak rise during the event is within
 *   [EventDetectorConfig.bandSpreadDb] of the strongest band rise.
 * @property levelDbfs Peak analysis-band RMS level over the event's frames in
 *   dBFS ([BandPowerIntegrator] convention). `NaN` only when no frame in the
 *   event had a finite analysis-band level (practically unreachable, since
 *   every trigger requires a finite feature).
 * @property triggers Union of the enabled criteria that fired on at least one
 *   active frame of the event, in declaration order.
 * @property peakFlux Largest spectral flux among the active frames.
 * @property peakCrestFactor Largest crest factor among the active frames, or
 *   null when no active frame carried a time-domain crest factor (frame input
 *   or no active frame with a finite crest).
 * @property peakBandEnergyRateDbPerSec Largest positive band-level rise among
 *   the active frames, or 0 when no band rate was available.
 */
data class DetectedEvent(
    val timeMs: Long,
    val durationMs: Long,
    val lowHz: Float,
    val highHz: Float,
    val levelDbfs: Float,
    val triggers: Set<EventTrigger>,
    val peakFlux: Float = 0f,
    val peakCrestFactor: Float? = null,
    val peakBandEnergyRateDbPerSec: Float = 0f,
)

/**
 * Offline transient / event detector for spectra and sample blocks.
 *
 * This is a pure core DSP helper: it performs no recording, file I/O, UI or
 * SPLG work. The caller decides what to do with the returned [DetectedEvent]s
 * (for example write bookmarks or extended statistics). There is no automatic
 * recording and no triggered-recording wiring here; an application that wants
 * linked triggered recording must opt in explicitly.
 *
 * ## Features
 *
 * Every frame is reduced to four features, each with its own threshold:
 *
 * - **Level** ([EventTrigger.LEVEL]): the ENBW-normalised RMS level of the
 *   analysis band in dBFS, via [BandPowerIntegrator.integrateBand].
 * - **Spectral flux** ([EventTrigger.SPECTRAL_FLUX]): relative half-wave
 *   rectified L2 change of linear bin magnitudes between consecutive frames.
 * - **Crest factor** ([EventTrigger.CREST_FACTOR]): time-domain `peak / rms`
 *   of the frame block; only available for sample input.
 * - **Band-energy rate** ([EventTrigger.BAND_ENERGY_RATE]): largest positive
 *   per-band level rise in dB per second between consecutive frames.
 *
 * A criterion fires when its feature is at or above its threshold. Only
 * enabled criteria are evaluated for triggering; disabled criteria are still
 * computed for the diagnostics in [DetectedEvent]. A frame is **active** when
 * at least [EventDetectorConfig.minTriggersPerFrame] enabled criteria fire.
 *
 * ## Grouping, hold and rejection
 *
 * Active frames are merged into candidate groups: active frames separated by
 * at most [EventDetectorConfig.mergeGapFrames] inactive frames stay together.
 * The event's onset is the first active frame. Its end is extended forward
 * frame by frame while the frame's analysis-band level stays elevated by
 * [EventDetectorConfig.holdMarginDb] above the pre-onset baseline, for at most
 * [EventDetectorConfig.holdMaxMs] past the last active frame and never into
 * the next active group. "Elevated" is judged on the analysis-band level only,
 * not on individual bands: a single narrow band can fluctuate above its
 * baseline on stationary noise and would otherwise keep the hold chain alive.
 * The frame immediately after a trigger is also what separates a real
 * transient from an isolated outlier: a one-frame spike returns to baseline
 * and gets no hold frames, while a click leaves an elevated tail. A group
 * therefore becomes an event when it has at least
 * [EventDetectorConfig.minTriggerFrames] active frames, or when it has fewer
 * active frames but a non-empty hold region (the hold frames are evidence of
 * a sustained transient, not counted as active). This bounded hold gives the
 * duration of the transient instead of only its rising edge, and prevents a
 * steady signal that switched on from extending the event indefinitely.
 *
 * The baseline is the power-domain mean of up to
 * [EventDetectorConfig.baselineFrames] usable frames immediately before the
 * first active frame (the analysis-band level for the hold test, and each
 * band's level for the band-rise selection of the reported event band); when
 * no finite baseline frame exists, the minimum finite level over the sequence
 * is used.
 *
 * Because flux and band-energy rate are change-sensitive, a steady tone or
 * steady noise that is already running when analysis starts does not trigger:
 * its flux is near zero (about 0.4 for white noise), its crest factor is 1.41
 * for a sine and about 3-4.5 for noise, and its band levels do not rise. The
 * defaults therefore use spectral flux and crest factor. [EventTrigger.LEVEL]
 * is absolute and [EventTrigger.BAND_ENERGY_RATE] is unreliable on narrow
 * bands at short hops, so both are opt-in; combining them with a
 * change-sensitive criterion via [EventDetectorConfig.minTriggersPerFrame]
 * keeps the steady rejection while adding the extra gate.
 *
 * ## Event band and level
 *
 * For every configured band the detector records the band level per frame. The
 * event's band span is the union of the bands whose peak rise during the active
 * frames is within [EventDetectorConfig.bandSpreadDb] of the largest band rise;
 * a band-limited burst reports the burst's band(s), while a broadband click
 * that raises all bands almost equally reports the whole analysis band. The
 * reported level is the peak analysis-band level over the event.
 *
 * ## Input handling and assumptions
 *
 * - Frame input must be uniform FFT frames (`binFrequenciesHz == null`) with
 *   `fftSize > 1` and a positive sample rate. Other frames (third-octave, CQT,
 *   invalid FFT size) are treated as inactive and reset the previous-frame
 *   state, so no flux or rate is computed across them.
 * - Frames are assumed to be in chronological order with ascending timestamps.
 *   Non-increasing timestamps simply disable the band-energy rate for that
 *   pair; frame spacing for the duration estimate is the median positive
 *   timestamp delta of the input.
 * - Non-finite bins (NaN, +/-Infinity) are skipped by band integration and by
 *   spectral flux. When the previous frame has no finite energy at all but the
 *   current one does, flux is reported as a large finite onset value
 *   ([SILENCE_ONSET_FLUX]) so a click out of digital silence still triggers.
 * - In sample input, non-finite samples are treated as zero. A frame covers
 *   `fftSize` samples starting at `0, hopSize, 2 * hopSize, ...` while a full
 *   window fits; fewer than `fftSize` samples (or a non-positive sample rate)
 *   yields an empty list. Frame timestamps are the window end:
 *   `startTimeMs + round((startSample + fftSize) * 1000 / sampleRate)`.
 * - An event must be preceded by at least one frame to be seen by flux or
 *   rate; a transient already present in the very first frame may only be
 *   caught by [EventTrigger.LEVEL] or [EventTrigger.CREST_FACTOR].
 * - Different sample rates / FFT sizes across frames are not validated; the
 *   returned list is deterministic for a given input.
 *
 * The detector is stateless between calls and safe to reuse. It is
 * single-threaded (one call at a time per instance is irrelevant because the
 * object holds no mutable state).
 */
object EventDetector {
    /**
     * Flux reported when the previous frame has no finite energy but the
     * current frame does (onset out of digital silence). Large enough to pass
     * any sensible [EventDetectorConfig.fluxThreshold].
     */
    const val SILENCE_ONSET_FLUX = 1_000_000f

    /**
     * Detects events in a sequence of spectrum frames.
     *
     * @param frames frames in chronological order. The list is not modified.
     * @param config detection parameters.
     * @return detected events in chronological order; empty for empty input or
     *   when no usable uniform-FFT frame exists.
     */
    fun detect(
        frames: List<SpectrumFrame>,
        config: EventDetectorConfig = EventDetectorConfig(),
    ): List<DetectedEvent> {
        if (frames.isEmpty()) return emptyList()
        val inputs = frames.map { FrameInput(it, crestFactor = null) }
        return detectInternal(inputs, config, sampleHopMs = null)
    }

    /**
     * Detects events in a block of mono normalized PCM samples by running a
     * short-time FFT analysis and then the same detection pipeline as the
     * frame-based entry point.
     *
     * Frames start at `0, hopSize, 2 * hopSize, ...` (only full windows) and
     * their [SpectrumFrame.timestampMs] is the end of the window, so event
     * times are delayed by at most roughly one hop relative to the physical
     * onset. The input array is not modified.
     *
     * @param samples normalized PCM samples; non-finite values are treated as
     *   zero.
     * @param sampleRate sample rate in Hz; a non-positive rate yields an empty
     *   list.
     * @param config detection parameters; [EventDetectorConfig.fftSize],
     *   [EventDetectorConfig.hopSize], [EventDetectorConfig.window] and
     *   [EventDetectorConfig.subtractDc] apply here.
     * @param startTimeMs timestamp of sample 0 in milliseconds; added to every
     *   frame timestamp and event time.
     * @return detected events in chronological order; empty when fewer than
     *   `fftSize` samples are available.
     */
    fun detect(
        samples: FloatArray,
        sampleRate: Int,
        config: EventDetectorConfig = EventDetectorConfig(),
        startTimeMs: Long = 0L,
    ): List<DetectedEvent> {
        if (sampleRate <= 0 || samples.size < config.fftSize) return emptyList()
        val fftSize = config.fftSize
        val hopSize = config.hopSize
        val inputs = ArrayList<FrameInput>()
        val block = FloatArray(fftSize)
        SpectrumAnalyzer(
            sampleRate = sampleRate,
            fftSize = fftSize,
            window = config.window,
            subtractDc = config.subtractDc,
        ).use { analyzer ->
            var start = 0
            while (start + fftSize <= samples.size) {
                for (i in 0 until fftSize) {
                    val v = samples[start + i]
                    block[i] = if (v.isFinite()) v else 0f
                }
                val crest = crestFactor(block)
                val endSample = start + fftSize
                val timestamp = startTimeMs +
                    (endSample.toDouble() * 1000.0 / sampleRate).roundToLong()
                inputs.add(FrameInput(analyzer.analyze(block, timestamp), crest))
                start += hopSize
            }
        }
        val hopMs = hopSize.toDouble() * 1000.0 / sampleRate
        return detectInternal(inputs, config, sampleHopMs = hopMs)
    }

    private data class FrameInput(val frame: SpectrumFrame, val crestFactor: Float?)

    private data class Band(val lowHz: Float, val highHz: Float)

    private class FrameFeatures(
        val timestampMs: Long,
        val broadbandLevelDbfs: Float,
        val bandLevelsDbfs: FloatArray,
        val flux: Float,
        val crestFactor: Float?,
        val bandEnergyRateDbPerSec: Float,
        val fired: Set<EventTrigger>,
        val active: Boolean,
    )

    private fun detectInternal(
        inputs: List<FrameInput>,
        config: EventDetectorConfig,
        sampleHopMs: Double?,
    ): List<DetectedEvent> {
        if (inputs.isEmpty()) return emptyList()
        val n = inputs.size
        val firstUsable = inputs.firstOrNull { isUsable(it.frame) }?.frame ?: return emptyList()
        val bands = resolveBands(config, firstUsable)
        val bandCount = bands.size
        val firstNyquist = firstUsable.sampleRate / 2f
        val analysisLow = config.minHz
        val analysisHigh = min(config.maxHz ?: firstNyquist, firstNyquist)
        val enabled = config.enabledTriggers

        val features = arrayOfNulls<FrameFeatures>(n)
        var previousFrame: SpectrumFrame? = null
        var previousBands = FloatArray(bandCount) { Float.NaN }

        for (i in 0 until n) {
            val input = inputs[i]
            val frame = input.frame
            if (!isUsable(frame)) {
                features[i] = FrameFeatures(
                    timestampMs = frame.timestampMs,
                    broadbandLevelDbfs = Float.NaN,
                    bandLevelsDbfs = FloatArray(bandCount) { Float.NaN },
                    flux = 0f,
                    crestFactor = input.crestFactor,
                    bandEnergyRateDbPerSec = 0f,
                    fired = emptySet(),
                    active = false,
                )
                previousFrame = null
                previousBands = FloatArray(bandCount) { Float.NaN }
                continue
            }

            val nyquist = frame.sampleRate / 2f
            val frameHigh = min(config.maxHz ?: nyquist, nyquist)
            val broadbandLevel = if (frameHigh >= analysisLow) {
                BandPowerIntegrator.integrateBand(frame, config.window, analysisLow, frameHigh).dbfs
                    ?: Float.NaN
            } else {
                Float.NaN
            }
            val bandLevels = FloatArray(bandCount) { b ->
                BandPowerIntegrator.integrateBand(frame, config.window, bands[b].lowHz, bands[b].highHz).dbfs
                    ?: Float.NaN
            }

            val prev = previousFrame
            val flux: Float
            val hasFlux = prev != null
            if (prev != null) {
                flux = spectralFlux(prev, frame, analysisLow, frameHigh)
            } else {
                flux = 0f
            }

            var bandRate = 0f
            var hasRate = false
            if (prev != null) {
                val dtMs = frame.timestampMs - prev.timestampMs
                if (dtMs > 0L) {
                    for (b in 0 until bandCount) {
                        val current = bandLevels[b]
                        val before = previousBands[b]
                        if (current.isFinite() && before.isFinite()) {
                            hasRate = true
                            val rate = ((current - before).toDouble() * 1000.0 / dtMs).toFloat()
                            if (rate.isFinite() && rate > bandRate) bandRate = rate
                        }
                    }
                }
            }

            val crest = input.crestFactor?.takeIf { it.isFinite() }
            val fired = linkedSetOf<EventTrigger>()
            if (EventTrigger.LEVEL in enabled &&
                broadbandLevel.isFinite() &&
                broadbandLevel >= config.levelThresholdDbfs
            ) {
                fired.add(EventTrigger.LEVEL)
            }
            if (EventTrigger.SPECTRAL_FLUX in enabled &&
                hasFlux &&
                flux >= config.fluxThreshold
            ) {
                fired.add(EventTrigger.SPECTRAL_FLUX)
            }
            if (EventTrigger.CREST_FACTOR in enabled &&
                crest != null &&
                crest >= config.crestThreshold
            ) {
                fired.add(EventTrigger.CREST_FACTOR)
            }
            if (EventTrigger.BAND_ENERGY_RATE in enabled &&
                hasRate &&
                bandRate >= config.bandEnergyRateThresholdDbPerSec
            ) {
                fired.add(EventTrigger.BAND_ENERGY_RATE)
            }

            features[i] = FrameFeatures(
                timestampMs = frame.timestampMs,
                broadbandLevelDbfs = broadbandLevel,
                bandLevelsDbfs = bandLevels,
                flux = flux,
                crestFactor = crest,
                bandEnergyRateDbPerSec = bandRate,
                fired = fired,
                active = fired.size >= config.minTriggersPerFrame,
            )
            previousFrame = frame
            previousBands = bandLevels
        }

        // Global minima are the baseline fallback when no pre-onset frame is usable.
        var globalMinLevel = Float.POSITIVE_INFINITY
        val globalMinBand = FloatArray(bandCount) { Float.POSITIVE_INFINITY }
        for (i in 0 until n) {
            val f = features[i]!!
            if (f.broadbandLevelDbfs.isFinite() && f.broadbandLevelDbfs < globalMinLevel) {
                globalMinLevel = f.broadbandLevelDbfs
            }
            for (b in 0 until bandCount) {
                val v = f.bandLevelsDbfs[b]
                if (v.isFinite() && v < globalMinBand[b]) globalMinBand[b] = v
            }
        }

        // nextActive[k] is the first active frame index at or after k, or n.
        val nextActive = IntArray(n + 1) { n }
        for (k in n - 1 downTo 0) {
            nextActive[k] = if (features[k]!!.active) k else nextActive[k + 1]
        }

        val framePeriodMs = sampleHopMs ?: medianFramePeriodMs(inputs)
        val hopRounded = if (framePeriodMs.isFinite() && framePeriodMs > 0.0) {
            framePeriodMs.roundToLong()
        } else {
            0L
        }
        val fallbackHigh = max(analysisHigh, analysisLow)

        val events = ArrayList<DetectedEvent>()
        var i = 0
        while (i < n) {
            if (!features[i]!!.active) {
                i++
                continue
            }
            val activeIndices = ArrayList<Int>()
            activeIndices.add(i)
            var last = i
            var j = i + 1
            while (j < n) {
                if (features[j]!!.active) {
                    activeIndices.add(j)
                    last = j
                    j++
                } else if (j - last > config.mergeGapFrames) {
                    break
                } else {
                    j++
                }
            }
            val nextGroupFirst = nextActive[last + 1]

            val first = i
            val lookbackStart = max(0, first - config.baselineFrames)
            val baselineMean = lookbackMeanDb(features, lookbackStart, first) { it.broadbandLevelDbfs }
            val baselineLevel = if (baselineMean.isFinite()) baselineMean else globalMinLevel
            val baselineBands = FloatArray(bandCount) { b ->
                val mean = lookbackMeanDb(features, lookbackStart, first) { it.bandLevelsDbfs[b] }
                if (mean.isFinite()) mean else globalMinBand[b]
            }

            // Bounded hold: attach trailing frames whose analysis-band level is
            // still elevated above the pre-onset baseline, never crossing into
            // the next active group.
            var holdEnd = last
            if (config.holdMaxMs > 0L && baselineLevel.isFinite()) {
                var e = last + 1
                while (e < n && e < nextGroupFirst) {
                    val feat = features[e]!!
                    if (feat.timestampMs - features[last]!!.timestampMs > config.holdMaxMs) break
                    if (!isElevated(feat, baselineLevel, config.holdMarginDb)) break
                    holdEnd = e
                    e++
                }
            }

            // A non-empty elevated tail after the last active frame distinguishes
            // a real one-trigger transient from an isolated single-frame spike.
            val accepted = activeIndices.size >= config.minTriggerFrames || holdEnd > last
            if (accepted) {
                val startTime = features[first]!!.timestampMs
                val endTime = max(features[holdEnd]!!.timestampMs, features[last]!!.timestampMs)
                val durationMs = (endTime - startTime + hopRounded).coerceAtLeast(0L)

                if (durationMs >= config.minDurationMs) {
                    var peakLevel = Float.NaN
                    for (k in first..holdEnd) {
                        val v = features[k]!!.broadbandLevelDbfs
                        if (v.isFinite() && (!peakLevel.isFinite() || v > peakLevel)) peakLevel = v
                    }

                    val triggers = linkedSetOf<EventTrigger>()
                    var peakFlux = 0f
                    var peakCrest: Float? = null
                    var peakRate = 0f
                    for (k in activeIndices) {
                        val f = features[k]!!
                        triggers.addAll(f.fired)
                        if (f.flux > peakFlux) peakFlux = f.flux
                        val c = f.crestFactor
                        if (c != null && c.isFinite() && (peakCrest == null || c > peakCrest)) {
                            peakCrest = c
                        }
                        if (f.bandEnergyRateDbPerSec > peakRate) {
                            peakRate = f.bandEnergyRateDbPerSec
                        }
                    }

                    var eventLow = analysisLow
                    var eventHigh = fallbackHigh
                    if (bandCount > 0) {
                        var bestRise = Float.NEGATIVE_INFINITY
                        val rises = FloatArray(bandCount) { Float.NaN }
                        for (b in 0 until bandCount) {
                            val base = baselineBands[b]
                            if (!base.isFinite()) continue
                            var peak = Float.NEGATIVE_INFINITY
                            for (k in first..holdEnd) {
                                val v = features[k]!!.bandLevelsDbfs[b]
                                if (v.isFinite() && v > peak) peak = v
                            }
                            if (!peak.isFinite()) continue
                            val rise = peak - base
                            if (rise.isFinite()) {
                                rises[b] = rise
                                if (rise > bestRise) bestRise = rise
                            }
                        }
                        if (bestRise.isFinite()) {
                            var lowIndex = -1
                            var highIndex = -1
                            val threshold = bestRise - config.bandSpreadDb
                            for (b in 0 until bandCount) {
                                if (rises[b].isFinite() && rises[b] >= threshold) {
                                    if (lowIndex < 0) lowIndex = b
                                    highIndex = b
                                }
                            }
                            if (lowIndex >= 0) {
                                eventLow = bands[lowIndex].lowHz
                                eventHigh = bands[highIndex].highHz
                            }
                        }
                    }

                    events.add(
                        DetectedEvent(
                            timeMs = startTime,
                            durationMs = durationMs,
                            lowHz = eventLow,
                            highHz = eventHigh,
                            levelDbfs = peakLevel,
                            triggers = triggers.toSet(),
                            peakFlux = peakFlux,
                            peakCrestFactor = peakCrest,
                            peakBandEnergyRateDbPerSec = peakRate,
                        ),
                    )
                }
            }
            i = j
        }
        return events
    }

    private fun isUsable(frame: SpectrumFrame): Boolean =
        frame.isUniformFft && frame.fftSize > 1 && frame.sampleRate > 0

    /**
     * Bands for band levels, clipped to the analysis band. Custom edges are
     * used as given; otherwise the one-third-octave bands of
     * [BandPowerIntegrator.thirdOctaveBands] are restricted to the analysis
     * band. Bands that collapse after clipping are dropped.
     */
    private fun resolveBands(config: EventDetectorConfig, frame: SpectrumFrame): List<Band> {
        val nyquist = frame.sampleRate / 2f
        val analysisLow = config.minHz
        val analysisHigh = min(config.maxHz ?: nyquist, nyquist)
        val raw: List<Band> = config.bandEdgesHz?.let { edges ->
            edges.zipWithNext { low, high -> Band(low, high) }
        } ?: BandPowerIntegrator.thirdOctaveBands(frame, config.window)
            .filter { it.centerHz >= analysisLow && it.centerHz <= analysisHigh }
            .map { Band(it.minHz, it.maxHz) }
        return raw.map { Band(max(it.lowHz, analysisLow), min(it.highHz, analysisHigh)) }
            .filter { it.highHz > it.lowHz }
    }

    /**
     * Relative half-wave rectified L2 spectral flux over the common analysis
     * range of [previous] and [current]. Returns [SILENCE_ONSET_FLUX] when the
     * previous frame has no finite energy and the current frame does, 0 when
     * there is no common finite bin or the current frame also has no energy.
     */
    private fun spectralFlux(
        previous: SpectrumFrame,
        current: SpectrumFrame,
        minHz: Float,
        currentHighHz: Float,
    ): Float {
        val high = min(currentHighHz, previous.sampleRate / 2f)
        if (high < minHz) return 0f
        val previousRange = fftBinRangeByCentre(previous, minHz, high) ?: return 0f
        val currentRange = fftBinRangeByCentre(current, minHz, high) ?: return 0f
        val lo = max(previousRange.first, currentRange.first)
        val hi = min(previousRange.last, currentRange.last)
        if (lo > hi) return 0f
        var diffSquared = 0.0
        var previousSquared = 0.0
        for (bin in lo..hi) {
            val previousDb = previous.binsDb[bin]
            val currentDb = current.binsDb[bin]
            if (!previousDb.isFinite() || !currentDb.isFinite()) continue
            val previousAmplitude = dbToAmplitude(previousDb)
            val currentAmplitude = dbToAmplitude(currentDb)
            if (!previousAmplitude.isFinite() || !currentAmplitude.isFinite()) continue
            previousSquared += previousAmplitude * previousAmplitude
            val difference = currentAmplitude - previousAmplitude
            if (difference > 0.0) diffSquared += difference * difference
        }
        if (!(previousSquared > 0.0)) {
            return if (diffSquared > 0.0) SILENCE_ONSET_FLUX else 0f
        }
        if (!diffSquared.isFinite() || !previousSquared.isFinite()) {
            return if (diffSquared.isFinite() || diffSquared == Double.POSITIVE_INFINITY) {
                SILENCE_ONSET_FLUX
            } else {
                0f
            }
        }
        val flux = sqrt(diffSquared / previousSquared).toFloat()
        return if (flux.isFinite()) flux else SILENCE_ONSET_FLUX
    }

    private fun dbToAmplitude(db: Float): Double = 10.0.pow(db.toDouble() / 20.0)

    private fun crestFactor(block: FloatArray): Float {
        var peak = 0.0
        var sumSquares = 0.0
        var count = 0
        for (v in block) {
            if (!v.isFinite()) continue
            val magnitude = abs(v.toDouble())
            if (magnitude > peak) peak = magnitude
            sumSquares += magnitude * magnitude
            count++
        }
        if (count == 0 || !(sumSquares > 0.0)) return 0f
        val rms = sqrt(sumSquares / count)
        if (!(rms > 0.0)) return 0f
        val crest = peak / rms
        return if (crest.isFinite()) crest.toFloat() else 0f
    }

    private fun isElevated(
        feature: FrameFeatures,
        baselineLevelDbfs: Float,
        marginDb: Float,
    ): Boolean =
        feature.broadbandLevelDbfs.isFinite() &&
            baselineLevelDbfs.isFinite() &&
            feature.broadbandLevelDbfs >= baselineLevelDbfs + marginDb

    /**
     * Power-domain mean of finite dB values selected from frames in [start, end).
     * Returns NaN when no finite value is available, so callers can fall back.
     */
    private fun lookbackMeanDb(
        features: Array<FrameFeatures?>,
        start: Int,
        end: Int,
        selector: (FrameFeatures) -> Float,
    ): Float {
        var power = 0.0
        var count = 0
        for (k in start until end) {
            val value = selector(features[k]!!)
            if (!value.isFinite()) continue
            power += 10.0.pow(value.toDouble() / 10.0)
            count++
        }
        if (count == 0 || !(power > 0.0)) return Float.NaN
        val mean = 10.0 * log10(power / count)
        return if (mean.isFinite()) mean.toFloat() else Float.NaN
    }

    private fun medianFramePeriodMs(inputs: List<FrameInput>): Double {
        if (inputs.size < 2) return 0.0
        val deltas = ArrayList<Double>(inputs.size - 1)
        for (i in 1 until inputs.size) {
            val deltaMs = inputs[i].frame.timestampMs - inputs[i - 1].frame.timestampMs
            if (deltaMs > 0L) deltas.add(deltaMs.toDouble())
        }
        if (deltas.isEmpty()) return 0.0
        deltas.sort()
        return deltas[deltas.size / 2]
    }
}
