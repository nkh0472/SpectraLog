package dev.spectralog.app

import dev.spectralog.core.format.WavCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** JVM coverage for the room-mode excitation signal generator and WAV writer. */
class RoomExcitationTest {

    @Test
    fun pinkNoiseIsNonSilentBoundedAndDeterministic() {
        val first = RoomExcitation.renderSamples(RoomExcitationSignal.PINK_NOISE, seconds = 2)
        val second = RoomExcitation.renderSamples(RoomExcitationSignal.PINK_NOISE, seconds = 2)
        assertEquals(2 * RoomExcitation.SAMPLE_RATE, first.size)
        assertTrue(first.contentEquals(second))
        assertEquals(0.toShort(), first.first())
        assertEquals(0.toShort(), first.last())
        var peak = 0
        var energy = 0.0
        for (s in first) {
            peak = maxOf(peak, abs(s.toInt()))
            energy += s.toDouble() * s.toDouble()
        }
        assertTrue("peak=$peak", peak in 1000..Short.MAX_VALUE)
        val rms = sqrt(energy / first.size) / Short.MAX_VALUE
        assertTrue("rms=$rms", rms in 0.05..0.5)
    }

    @Test
    fun pinkNoiseIsBandLimitedToLowFrequencies() {
        val samples = RoomExcitation.renderSamples(RoomExcitationSignal.PINK_NOISE, seconds = 2)
        val low = listOf(60f, 80f, 100f, 150f, 200f, 250f).map { goertzelPower(samples, it) }.average()
        val high = listOf(900f, 1200f, 1600f, 2200f, 3000f, 4000f).map { goertzelPower(samples, it) }.average()
        assertTrue("low=$low high=$high", low > high * 10.0)
    }

    @Test
    fun sweepFrequencyMovesLogarithmicallyAndPingPongs() {
        val sr = RoomExcitation.SAMPLE_RATE
        val up = (RoomExcitation.SWEEP_SECONDS * sr).toLong()
        assertEquals(20f, RoomExcitation.sweepFrequencyHz(0, sr), 0.05f)
        assertEquals(300f, RoomExcitation.sweepFrequencyHz(up, sr), 0.05f)
        assertEquals(20f, RoomExcitation.sweepFrequencyHz(up * 2, sr), 0.05f)
        // Exponential midpoint is the geometric mean sqrt(20 * 300) ≈ 77.46 Hz.
        assertEquals(77.46f, RoomExcitation.sweepFrequencyHz(up / 2, sr), 0.2f)
        // Returning half is symmetric with the forward half.
        assertEquals(
            RoomExcitation.sweepFrequencyHz(up / 2, sr),
            RoomExcitation.sweepFrequencyHz(up + up / 2, sr),
            0.05f,
        )
        for (i in 0..(up * 2 + 1000) step 997) {
            val f = RoomExcitation.sweepFrequencyHz(i, sr)
            assertTrue("f=$f", f >= 19.9f && f <= 300.1f)
        }
    }

    @Test
    fun sweepIsContinuousAndBounded() {
        val samples = RoomExcitation.renderSamples(RoomExcitationSignal.SWEEP, seconds = 2)
        assertEquals(2 * RoomExcitation.SAMPLE_RATE, samples.size)
        var peak = 0
        for (s in samples) peak = maxOf(peak, abs(s.toInt()))
        assertTrue("peak=$peak", peak in 5000..Short.MAX_VALUE)
        val amp = RoomExcitation.DEFAULT_GAIN * Short.MAX_VALUE
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s.toDouble()
        val rms = sqrt(sum / samples.size)
        assertTrue("rms=$rms amp=$amp", rms > amp * 0.3 && rms < amp)
    }

    @Test
    fun defaultWavDurationIsThirtySeconds() {
        assertEquals(30 * RoomExcitation.SAMPLE_RATE, RoomExcitation.renderSamples(RoomExcitationSignal.SWEEP).size)
    }

    @Test
    fun writeWavProducesMono48k16BitPcmWithExpectedLength() {
        val dir = Files.createTempDirectory("spectralog-excitation-").toFile()
        try {
            val file = File(dir, "excitation.wav")
            file.outputStream().use { out ->
                RoomExcitation.writeWav(out, RoomExcitationSignal.PINK_NOISE, seconds = 2)
            }
            val info = WavCodec.info(file, strict = true)
            assertEquals(WavCodec.FORMAT_PCM, info.formatTag)
            assertEquals(1, info.channels)
            assertEquals(48_000, info.sampleRate)
            assertEquals(16, info.bitsPerSample)
            assertEquals(2L * 48_000L, info.frames)
            // RIFF header plus one LIST/INFO chunk and the PCM payload.
            assertTrue(file.length() > 44 + 2L * 48_000L)
            val bytes = file.readBytes()
            assertTrue(bytes.drop(44).any { it.toInt() != 0 })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun wavFileNameHasTimestampAndExtension() {
        val name = RoomExcitation.wavFileName(0L)
        assertTrue(name.startsWith("spectralog-room-excitation-"))
        assertTrue(name.endsWith(".wav"))
        assertTrue(Regex("spectralog-room-excitation-\\d{8}-\\d{6}\\.wav").matches(name))
    }

    /** Power at [frequencyHz] via a single-bin DFT (Chebyshev recurrence not needed at this size). */
    private fun goertzelPower(samples: ShortArray, frequencyHz: Float): Double {
        val omega = 2.0 * PI * frequencyHz / RoomExcitation.SAMPLE_RATE
        val coeff = 2.0 * cos(omega)
        var s1 = 0.0
        var s2 = 0.0
        for (s in samples) {
            val s0 = s.toDouble() + coeff * s1 - s2
            s2 = s1
            s1 = s0
        }
        val real = s1 - s2 * cos(omega)
        val imag = s2 * sin(omega)
        return (real * real + imag * imag) / (samples.size.toDouble() * samples.size.toDouble())
    }
}
