package dev.spectralog.app

import dev.spectralog.core.dsp.LoudnessMeter
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.WeightingMeter

/**
 * Thread-safe bridge between 16-bit PCM microphone blocks and the core
 * [LoudnessMeter]. A scratch float buffer is reused so the steady-state capture
 * path does not allocate per block. The UI thread reads [snapshot] while the
 * capture thread calls [addPcm16]; both are synchronized on the session.
 */
class LoudnessSession(
    sampleRate: Int = DEFAULT_SAMPLE_RATE,
    weighting: AcousticWeighting = AcousticWeighting.A,
) {

    private val sampleRate = sampleRate
    private val meter = LoudnessMeter(sampleRate)
    private var weightingMeter = WeightingMeter(sampleRate, weighting)
    private var scratch = FloatArray(0)

    var totalSamples: Long = 0L
        private set

    @Synchronized
    fun reset() {
        meter.reset()
        weightingMeter.reset()
        totalSamples = 0L
    }

    @Synchronized
    fun setWeighting(weighting: AcousticWeighting) {
        if (weightingMeterWeighting == weighting) return
        weightingMeterWeighting = weighting
        weightingMeter = WeightingMeter(sampleRate, weighting)
    }

    private var weightingMeterWeighting: AcousticWeighting = weighting

    @Synchronized
    fun currentWeighting(): AcousticWeighting = weightingMeterWeighting

    /**
     * Adds [count] samples from [pcm] (clamped to the array bounds) converted as
     * [Short.MIN_VALUE]..[Short.MAX_VALUE] -> -1..1 and returns how many were added.
     */
    @Synchronized
    fun addPcm16(pcm: ShortArray, count: Int = pcm.size): Int {
        if (count <= 0) return 0
        val n = minOf(count, pcm.size)
        if (n <= 0) return 0
        if (scratch.size < n) scratch = FloatArray(n)
        for (i in 0 until n) {
            scratch[i] = pcm[i] / PCM16_SCALE
        }
        meter.add(scratch, n)
        weightingMeter.add(scratch, n)
        totalSamples += n
        return n
    }

    @Synchronized
    fun snapshot(): LoudnessSnapshot =
        meter.snapshot().copy(weighting = weightingMeter.snapshot())

    companion object {
        const val DEFAULT_SAMPLE_RATE = 48000
        private const val PCM16_SCALE = 32768f
    }
}
