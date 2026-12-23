package dev.spectralog.core.signal

import kotlin.math.PI
import kotlin.math.sin

/**
 * Deterministic rich test signal: 1 kHz fundamental plus harmonics and a tiny
 * amount of broadband noise. Useful on emulators and for regression tests.
 */
class TestSignalGenerator(
    private val sampleRate: Int,
    private val fundamentalHz: Float = 1000f,
) {
    private var phase = 0.0
    private var noiseState = 0x12345678L
    private val phaseStep = 2.0 * PI * fundamentalHz / sampleRate

    fun next(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        var i = offset
        val end = offset + length
        while (i < end) {
            val carrier = 0.25 * sin(phase)
            val h2 = 0.0025 * sin(2.0 * phase + 0.3)
            val h3 = 0.0015 * sin(3.0 * phase + 1.1)
            // xorshift noise, roughly -84 dB per sample
            noiseState = noiseState xor (noiseState shl 13)
            noiseState = noiseState xor (noiseState ushr 7)
            noiseState = noiseState xor (noiseState shl 17)
            val noise = ((noiseState shr 40).toInt() / 8388608.0) * 0.00005
            buffer[i] = (carrier + h2 + h3 + noise).toFloat()
            phase += phaseStep
            if (phase > 2.0 * PI) phase -= 2.0 * PI
            i++
        }
    }
}
