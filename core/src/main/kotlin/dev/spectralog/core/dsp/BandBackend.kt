package dev.spectralog.core.dsp

/**
 * Platform-independent contract for an injectable band-power analysis backend
 * (third-octave or constant-Q). Core only references Kotlin types; Android/JNI
 * implementations live outside core and are injected by the app.
 *
 * A backend is configured for one band layout ([bandCount] bands, same Q and
 * floor as the reference analyzer) and one sample-stream rate
 * ([internalSampleRate]). It owns the per-band filter state, smoothed power
 * and primed flag, and writes final dB values (including the analyzer floor)
 * for the requested band subset. A single [analyzeHop] call covers one hop so
 * a native implementation can do the whole hop without per-band JNI calls.
 *
 * Semantics mirror [BandSpectrumAnalyzer]:
 * - only the [activeBands] subset is processed on a hop; other bands keep
 *   their state and their `outDb` entries are not written;
 * - a band that was never primed or was reset starts fresh: its smoothed power
 *   is seeded with that hop's mean power instead of blending with old state;
 * - after priming, `smoothed = smoothed + alpha * (mean - smoothed)`, where
 *   [alpha] is supplied per band by the caller so the hop duration and each
 *   band's time constant stay identical to the Kotlin reference definition;
 * - final dB is `20 * log10(max(sqrt(2 * smoothed), floorAmplitude))`.
 */
interface BandBackend : AutoCloseable {
    /** Number of bands in this backend's layout; valid indices are `0 until bandCount`. */
    val bandCount: Int

    /**
     * Sampling rate of the sample stream passed to [analyzeHop]. For
     * single-rate backends this equals the analyzer sample rate; multirate
     * kernels may lower this internal rate while keeping absolute smoothing
     * time constants, which are carried by the per-hop [alpha] array.
     */
    val internalSampleRate: Int

    /** Clears filter state, smoothed power and the primed flag for every band. */
    fun reset() {
        resetBands(0 until bandCount)
    }

    /**
     * Clears filter state, smoothed power and the primed flag for the inclusive
     * [bands] range only. The analyzer calls this once when the active span
     * changes; leaving bands are cleared and re-entering bands start fresh on
     * their next hop.
     */
    fun resetBands(bands: IntRange)

    /**
     * Optional warm-up from buffered history for the inclusive [bands] range:
     * feeds [length] samples starting at [offset] through the band filters to
     * reduce the first-hop filter transient when a band re-enters the visible
     * span. Warm-up does not update smoothed power, primed flags or output; the
     * next [analyzeHop] still seeds smoothing from its own mean power.
     * Backends may keep the default no-op implementation.
     */
    fun warmup(bands: IntRange, samples: FloatArray, offset: Int, length: Int) {}

    /**
     * Processes one hop of [hopSamples] samples from [samples] starting at
     * [offset] (at [internalSampleRate]) for the inclusive [activeBands] subset.
     *
     * @param samples audio samples; must contain at least `offset + hopSamples`
     * @param offset start index of this hop in [samples]
     * @param hopSamples number of samples in this hop (the power-averaging window)
     * @param activeBands inclusive band subset to update and emit; must be within
     *   `0 until bandCount`
     * @param alpha per-band smoothing coefficient for this hop, length at least
     *   [bandCount], computed from the hop duration and each band's time constant
     * @param outDb output array of length at least [bandCount]; entries for
     *   [activeBands] are written with final dB values, entries outside are left
     *   untouched
     */
    fun analyzeHop(
        samples: FloatArray,
        offset: Int,
        hopSamples: Int,
        activeBands: IntRange,
        alpha: FloatArray,
        outDb: FloatArray,
    )

    override fun close() {}
}
