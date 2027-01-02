package dev.spectralog.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

class SpectrumAveragerTest {
    private fun frame(
        vararg db: Float,
        timestampMs: Long = 0L,
        fftSize: Int = 4096,
        binFrequenciesHz: FloatArray? = null,
        analysisMode: AnalysisMode = AnalysisMode.FFT,
        computedRange: IntRange? = null,
    ): SpectrumFrame = SpectrumFrame(
        sampleRate = 48000,
        fftSize = fftSize,
        binsDb = db.copyOf(),
        timestampMs = timestampMs,
        binFrequenciesHz = binFrequenciesHz,
        analysisMode = analysisMode,
        computedRange = computedRange,
    )

    private fun oldAveraged(
        inputs: List<SpectrumFrame>,
        mode: SpectrumAveraging,
        frames: Int,
        timeConstantMs: Float,
    ): List<SpectrumFrame> {
        var binCount = -1
        var ring: Array<FloatArray> = emptyArray()
        var ringPosition = 0
        var ringFilled = 0
        var powerSum = FloatArray(0)
        var exponentialPower = FloatArray(0)
        var lastTimestampMs = 0L
        var hasExponentialFrame = false
        val out = ArrayList<SpectrumFrame>(inputs.size)
        for (frame in inputs) {
            val n = frame.binCount
            if (n != binCount) {
                binCount = n
                ring = Array(frames) { FloatArray(n) }
                ringPosition = 0
                ringFilled = 0
                powerSum = FloatArray(n)
                exponentialPower = FloatArray(n)
                lastTimestampMs = 0L
                hasExponentialFrame = false
            }
            val power = FloatArray(n) { i -> 10.0.pow(frame.binsDb[i] / 10.0).toFloat() }
            val averaged = when (mode) {
                SpectrumAveraging.POWER_AVERAGE -> {
                    val old = ring[ringPosition]
                    ring[ringPosition] = power
                    if (ringFilled == frames) {
                        for (i in 0 until n) powerSum[i] += power[i] - old[i]
                    } else {
                        for (i in 0 until n) powerSum[i] += power[i]
                        ringFilled++
                    }
                    ringPosition = (ringPosition + 1) % frames
                    val divisor = ringFilled.toFloat()
                    FloatArray(n) { powerSum[it] / divisor }
                }
                SpectrumAveraging.EXPONENTIAL -> {
                    val alpha = if (!hasExponentialFrame) {
                        1f
                    } else {
                        val dt = (frame.timestampMs - lastTimestampMs).coerceAtLeast(0L)
                        if (dt == 0L) 0f else (1.0 - kotlin.math.exp(-dt.toDouble() / timeConstantMs.toDouble())).toFloat()
                    }
                    hasExponentialFrame = true
                    lastTimestampMs = frame.timestampMs
                    if (alpha >= 1f) {
                        for (i in 0 until n) exponentialPower[i] = power[i]
                    } else if (alpha > 0f) {
                        for (i in 0 until n) exponentialPower[i] += alpha * (power[i] - exponentialPower[i])
                    }
                    exponentialPower.copyOf()
                }
                SpectrumAveraging.NONE -> power
            }
            val db = FloatArray(n) { i -> (10.0 * log10(averaged[i].coerceAtLeast(1e-30f).toDouble())).toFloat() }
            out.add(frame.copy(binsDb = db))
        }
        return out
    }

    private fun powerAverageDb(vararg db: Float): Float =
        (10.0 * log10(db.sumOf { 10.0.pow(it / 10.0) } / db.size)).toFloat()

    private fun powerOf(db: Float): Double = 10.0.pow(db / 10.0)

    private fun dbOf(power: Double): Float = (10.0 * log10(power)).toFloat()

    @Test
    fun noneReturnsOriginalFrame() {
        val averager = SpectrumAverager(SpectrumAveraging.NONE)
        val input = frame(-12f, -30f)
        assertSame(input, averager.process(input))
    }

    @Test
    fun powerAverageUsesSlidingWindowInPowerDomain() {
        val averager = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        val first = averager.process(frame(-0f, -20f, timestampMs = 10L))
        assertEquals(0f, first.binsDb[0], 1e-3f)
        assertEquals(-20f, first.binsDb[1], 1e-3f)

        val second = averager.process(frame(-10f, -10f, timestampMs = 20L))
        assertEquals(powerAverageDb(0f, -10f), second.binsDb[0], 1e-3f)
        assertEquals(powerAverageDb(-20f, -10f), second.binsDb[1], 1e-3f)

        val third = averager.process(frame(-20f, 0f, timestampMs = 30L))
        assertEquals(powerAverageDb(-10f, -20f), third.binsDb[0], 1e-3f)
        assertEquals(powerAverageDb(-10f, 0f), third.binsDb[1], 1e-3f)
        assertEquals(30L, third.timestampMs)
        assertEquals(48000, third.sampleRate)
        assertEquals(4096, third.fftSize)
    }

    @Test
    fun exponentialUsesTimeConstant() {
        val averager = SpectrumAverager(
            SpectrumAveraging.EXPONENTIAL,
            timeConstantMs = 100f,
        )
        val first = averager.process(frame(0f, timestampMs = 0L))
        assertEquals(0f, first.binsDb[0], 1e-3f)

        val second = averager.process(frame(-10f, timestampMs = 100L))
        val alpha = 1.0 - kotlin.math.exp(-1.0)
        val expectedPower = 1.0 * (1.0 - alpha) + 0.1 * alpha
        assertEquals((10.0 * log10(expectedPower)).toFloat(), second.binsDb[0], 1e-3f)
    }

    @Test
    fun resetStartsExponentialFresh() {
        val averager = SpectrumAverager(
            SpectrumAveraging.EXPONENTIAL,
            timeConstantMs = 100f,
        )
        averager.process(frame(0f, timestampMs = 0L))
        averager.process(frame(-6f, timestampMs = 100L))
        averager.reset()
        val afterReset = averager.process(frame(-20f, timestampMs = 0L))
        assertEquals(-20f, afterReset.binsDb[0], 1e-3f)
    }

    @Test
    fun preservesNonUniformFrameMetadata() {
        val freqs = floatArrayOf(123f, 456f)
        val averager = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        val input = frame(
            -6f,
            -12f,
            fftSize = 0,
            binFrequenciesHz = freqs,
            analysisMode = AnalysisMode.CQT,
        )
        val output = averager.process(input)
        assertEquals(freqs, output.binFrequenciesHz)
        assertEquals(AnalysisMode.CQT, output.analysisMode)
        assertEquals(0, output.fftSize)
        assertEquals(123f, output.frequencyOfBin(0))
        assertEquals(456f, output.frequencyOfBin(1))
    }

    @Test
    fun partialWindowKeepsFloorAndStartsHiddenBinsFresh() {
        val averager = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        val first = averager.process(frame(-140f, -10f, -20f, -140f, -140f, computedRange = 1..2))
        assertEquals(-140f, first.binsDb[0], 0f)
        assertEquals(-10f, first.binsDb[1], 1e-3f)
        assertEquals(-20f, first.binsDb[2], 1e-3f)
        assertEquals(-140f, first.binsDb[3], 0f)
        assertEquals(-140f, first.binsDb[4], 0f)

        val second = averager.process(frame(-140f, -20f, -40f, -140f, -140f, computedRange = 1..2))
        assertEquals(powerAverageDb(-10f, -20f), second.binsDb[1], 1e-3f)
        assertEquals(powerAverageDb(-20f, -40f), second.binsDb[2], 1e-3f)
        assertEquals(-140f, second.binsDb[0], 0f)
        assertEquals(-140f, second.binsDb[3], 0f)

        val third = averager.process(frame(-140f, -30f, -50f, -6f, -140f, computedRange = 1..3))
        assertEquals(1..3, third.computedRange)
        assertEquals(powerAverageDb(-20f, -30f), third.binsDb[1], 1e-3f)
        assertEquals(powerAverageDb(-40f, -50f), third.binsDb[2], 1e-3f)
        assertEquals(-6f, third.binsDb[3], 1e-3f)

        val fourth = averager.process(frame(-120f, -40f, -60f, -16f, -120f, computedRange = 1..3))
        assertEquals(powerAverageDb(-30f, -40f), fourth.binsDb[1], 1e-3f)
        assertEquals(powerAverageDb(-50f, -60f), fourth.binsDb[2], 1e-3f)
        assertEquals(powerAverageDb(-6f, -16f), fourth.binsDb[3], 1e-3f)
        assertEquals(-120f, fourth.binsDb[0], 0f)
        assertEquals(-120f, fourth.binsDb[4], 0f)
    }

    @Test
    fun partialWindowPanKeepsOverlapContinuityAndClearsLeavingBins() {
        val averager = SpectrumAverager(SpectrumAveraging.EXPONENTIAL, timeConstantMs = 100f)
        val alpha = (1.0 - kotlin.math.exp(-1.0)).toFloat()
        val first = averager.process(
            frame(-140f, 0f, -20f, -140f, -140f, timestampMs = 0L, computedRange = 1..2),
        )
        assertEquals(0f, first.binsDb[1], 1e-3f)
        assertEquals(-20f, first.binsDb[2], 1e-3f)

        val second = averager.process(
            frame(-140f, -10f, -10f, -140f, -140f, timestampMs = 100L, computedRange = 1..2),
        )
        val bin1AfterSecond = powerOf(0f) * (1 - alpha) + powerOf(-10f) * alpha
        val bin2AfterSecond = powerOf(-20f) * (1 - alpha) + powerOf(-10f) * alpha
        assertEquals(dbOf(bin1AfterSecond), second.binsDb[1], 1e-3f)
        assertEquals(dbOf(bin2AfterSecond), second.binsDb[2], 1e-3f)

        val third = averager.process(
            frame(-140f, -140f, -10f, 0f, -140f, timestampMs = 200L, computedRange = 2..3),
        )
        val bin2AfterThird = bin2AfterSecond * (1 - alpha) + powerOf(-10f) * alpha
        assertEquals(dbOf(bin2AfterThird), third.binsDb[2], 1e-3f)
        assertEquals(0f, third.binsDb[3], 1e-3f)
        assertEquals(-140f, third.binsDb[1], 0f)

        val fourth = averager.process(
            frame(-140f, -6f, -10f, -140f, -140f, timestampMs = 300L, computedRange = 1..2),
        )
        val bin2AfterFourth = bin2AfterThird * (1 - alpha) + powerOf(-10f) * alpha
        assertEquals(-6f, fourth.binsDb[1], 1e-3f)
        assertEquals(dbOf(bin2AfterFourth), fourth.binsDb[2], 1e-3f)
        assertEquals(-140f, fourth.binsDb[3], 0f)
    }

    @Test
    fun fullFramesMatchOldImplementationWithinTolerance() {
        val n = 64
        val inputs = List(80) { h ->
            val db = FloatArray(n) { i -> -130f + ((h * 37 + i * 13) % 240) * 0.5f }
            SpectrumFrame(48000, 4096, db, h * 25L)
        }
        for (mode in listOf(SpectrumAveraging.POWER_AVERAGE, SpectrumAveraging.EXPONENTIAL)) {
            val expected = oldAveraged(inputs, mode, 8, 250f)
            val actual = SpectrumAverager(mode, frames = 8, timeConstantMs = 250f)
            for (h in inputs.indices) {
                val got = actual.process(inputs[h])
                for (i in 0 until n) {
                    assertEquals("$mode hop $h bin $i", expected[h].binsDb[i], got.binsDb[i], 0.05f)
                }
                assertEquals(inputs[h].timestampMs, got.timestampMs)
            }
        }
    }

    @Test
    fun explicitFullRangeMatchesNullRange() {
        val n = 32
        val inputs = List(30) { h ->
            val db = FloatArray(n) { i -> -120f + ((h * 11 + i * 7) % 180) * 0.5f }
            SpectrumFrame(48000, 4096, db, h * 25L)
        }
        val rangedInputs = inputs.map { it.copy(computedRange = 0 until n) }
        for (mode in listOf(SpectrumAveraging.POWER_AVERAGE, SpectrumAveraging.EXPONENTIAL)) {
            val ranged = SpectrumAverager(mode, frames = 4, timeConstantMs = 125f)
            val plain = SpectrumAverager(mode, frames = 4, timeConstantMs = 125f)
            for (h in inputs.indices) {
                val a = ranged.process(rangedInputs[h])
                val b = plain.process(inputs[h])
                assertEquals(0 until n, a.computedRange)
                for (i in 0 until n) assertEquals("$mode hop $h bin $i", b.binsDb[i], a.binsDb[i], 1e-6f)
            }
        }
    }

    @Test
    fun partialWindowMatchesReferenceInsideRangeAndPreservesFloorOutside() {
        val n = 32
        val range = 4..20
        val raw = List(50) { h ->
            val bins = FloatArray(n) { i ->
                if (i in range) -120f + ((h * 29 + i * 17) % 200) * 0.5f else -140f
            }
            SpectrumFrame(48000, 4096, bins, h * 25L, computedRange = range)
        }
        val fullTwin = raw.map { it.copy(computedRange = null) }
        for (mode in listOf(SpectrumAveraging.POWER_AVERAGE, SpectrumAveraging.EXPONENTIAL)) {
            val expected = oldAveraged(fullTwin, mode, 8, 250f)
            val actual = SpectrumAverager(mode, frames = 8, timeConstantMs = 250f)
            for (h in raw.indices) {
                val got = actual.process(raw[h])
                assertEquals(range, got.computedRange)
                for (i in 0 until n) {
                    if (i in range) {
                        assertEquals("$mode hop $h bin $i", expected[h].binsDb[i], got.binsDb[i], 0.05f)
                    } else {
                        assertEquals("$mode hop $h floor $i", -140f, got.binsDb[i], 0f)
                    }
                }
            }
        }
    }

    @Test
    fun reusingOutputBufferKeepsDefaultResultsAndValidatesOwnership() {
        val freqs = floatArrayOf(100f, 200f, 300f)
        val inputs = listOf(
            SpectrumFrame(
                48000,
                0,
                floatArrayOf(-140f, -12f, -20f),
                10L,
                binFrequenciesHz = freqs,
                analysisMode = AnalysisMode.CQT,
                computedRange = 1..2,
            ),
            SpectrumFrame(
                48000,
                0,
                floatArrayOf(-140f, -10f, -10f),
                20L,
                binFrequenciesHz = freqs,
                analysisMode = AnalysisMode.CQT,
                computedRange = 1..2,
            ),
        )
        val reference = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        val reuse = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        val out = FloatArray(3)
        for (input in inputs) {
            val expected = reference.process(input)
            val actual = reuse.process(input, outDb = out)
            assertSame(out, actual.binsDb)
            assertEquals(expected.binsDb.toList(), actual.binsDb.toList())
            assertEquals(input.binFrequenciesHz, actual.binFrequenciesHz)
            assertEquals(AnalysisMode.CQT, actual.analysisMode)
            assertEquals(input.computedRange, actual.computedRange)
            assertEquals(input.timestampMs, actual.timestampMs)
            assertEquals(-140f, actual.binsDb[0], 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            reuse.process(inputs[0], outDb = FloatArray(2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            reuse.process(inputs[0], outDb = FloatArray(4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            reuse.process(inputs[0], outDb = inputs[0].binsDb)
        }
        assertThrows(IllegalArgumentException::class.java) {
            reuse.process(inputs[0], outDb = inputs[0].binFrequenciesHz!!)
        }
    }

    @Test
    fun disabledAveragingStillReturnsOriginalFrameAndLeavesOutputBufferUntouched() {
        val input = frame(-8f, -18f)
        val out = FloatArray(2) { 42f }
        val none = SpectrumAverager(SpectrumAveraging.NONE)
        assertSame(input, none.process(input, outDb = out))
        assertEquals(listOf(42f, 42f), out.toList())

        val single = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 1)
        assertSame(input, single.process(input, outDb = out))
        assertEquals(listOf(42f, 42f), out.toList())
    }

    @Test
    fun resetClearsWindowAndModeStatesWithoutHistoryLeak() {
        val power = SpectrumAverager(SpectrumAveraging.POWER_AVERAGE, frames = 2)
        power.process(frame(-0f, -20f))
        power.process(frame(-10f, -10f))
        power.reset()
        val afterReset = power.process(frame(-40f, -50f))
        assertEquals(-40f, afterReset.binsDb[0], 1e-3f)
        assertEquals(-50f, afterReset.binsDb[1], 1e-3f)

        val exponential = SpectrumAverager(SpectrumAveraging.EXPONENTIAL, timeConstantMs = 100f)
        exponential.process(frame(-140f, 0f, -140f, computedRange = 1..1, timestampMs = 0L))
        exponential.reset()
        val reentered = exponential.process(
            frame(-140f, -6f, -140f, computedRange = 1..1, timestampMs = 1000L),
        )
        assertEquals(-6f, reentered.binsDb[1], 1e-3f)
    }
}
