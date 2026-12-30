package dev.spectralog.core.acoustics

import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.WindowFunction
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import java.util.Random

private inline fun <reified T : Throwable> assertFailsWith(crossinline block: () -> Unit) {
    assertThrows(T::class.java) { block() }
}

class OrderAnalysisTest {
    private val sampleRate = 48000
    private val fftSize = 16384

    private data class Partial(val frequencyHz: Double, val amplitude: Double, val phase: Double = 0.0)

    private fun frame(
        vararg partials: Partial,
        fftSize: Int = this.fftSize,
        noiseRms: Double = 0.0,
        timestampMs: Long = 0L,
        seed: Long = 11L,
    ): SpectrumFrame {
        val block = FloatArray(fftSize)
        for (i in 0 until fftSize) {
            val t = i.toDouble() / sampleRate
            var v = 0.0
            for (p in partials) v += p.amplitude * sin(2.0 * PI * p.frequencyHz * t + p.phase)
            block[i] = v.toFloat()
        }
        if (noiseRms > 0.0) {
            val random = Random(seed)
            for (i in 0 until fftSize) block[i] = (block[i] + random.nextGaussian() * noiseRms).toFloat()
        }
        SpectrumAnalyzer(sampleRate, fftSize, WindowFunction.VON_HANN).use { analyzer ->
            return analyzer.analyze(block, timestampMs)
        }
    }

    private fun nonUniformFrame(): SpectrumFrame {
        val freqs = FloatArray(24) { 20f + it * 10f }
        val bins = FloatArray(24) { -50f - it * 0.5f }
        return SpectrumFrame(sampleRate, 0, bins, 0L, binFrequenciesHz = freqs)
    }

    private fun partialFrame(): SpectrumFrame {
        val full = frame(Partial(100.0, 0.5))
        return SpectrumFrame(
            full.sampleRate,
            full.fftSize,
            full.binsDb,
            full.timestampMs,
            computedRange = 8..(full.binCount - 9),
        )
    }

    @Test
    fun rpmAndOrderConversionsFollowDefinitions() {
        assertEquals(6000.0, requireNotNull(OrderAnalyzer.rpmFromFundamentalHz(100f)).toDouble(), 1e-3)
        assertEquals(
            3000.0,
            requireNotNull(OrderAnalyzer.rpmFromFundamentalHz(100f, engineOrder = 2)).toDouble(),
            1e-3,
        )
        assertEquals(100.0, requireNotNull(OrderAnalyzer.fundamentalHzFromRpm(6000f)).toDouble(), 1e-3)
        assertEquals(
            200.0,
            requireNotNull(OrderAnalyzer.fundamentalHzFromRpm(6000f, engineOrder = 2)).toDouble(),
            1e-3,
        )
        assertEquals(3.0, requireNotNull(OrderAnalyzer.orderOfFrequency(300f, 6000f)).toDouble(), 1e-4)
        assertEquals(4.5, requireNotNull(OrderAnalyzer.orderOfFrequency(450f, 6000f)).toDouble(), 1e-4)
        assertEquals(450.0, requireNotNull(OrderAnalyzer.frequencyOfOrder(4.5f, 6000f)).toDouble(), 1e-3)

        assertNull(OrderAnalyzer.rpmFromFundamentalHz(0f))
        assertNull(OrderAnalyzer.rpmFromFundamentalHz(-100f))
        assertNull(OrderAnalyzer.rpmFromFundamentalHz(Float.NaN))
        assertNull(OrderAnalyzer.rpmFromFundamentalHz(Float.POSITIVE_INFINITY))
        assertNull(OrderAnalyzer.rpmFromFundamentalHz(100f, engineOrder = 0))
        assertNull(OrderAnalyzer.rpmFromFundamentalHz(100f, engineOrder = -2))
        assertNull(OrderAnalyzer.fundamentalHzFromRpm(0f))
        assertNull(OrderAnalyzer.fundamentalHzFromRpm(Float.NaN))
        assertNull(OrderAnalyzer.fundamentalHzFromRpm(6000f, engineOrder = 0))
        assertNull(OrderAnalyzer.orderOfFrequency(100f, 0f))
        assertNull(OrderAnalyzer.orderOfFrequency(0f, 6000f))
        assertNull(OrderAnalyzer.orderOfFrequency(Float.NaN, 6000f))
        assertNull(OrderAnalyzer.frequencyOfOrder(0f, 6000f))
        assertNull(OrderAnalyzer.frequencyOfOrder(2f, -6000f))
        assertNull(OrderAnalyzer.frequencyOfOrder(2f, Float.NaN))
    }

    @Test
    fun estimateRpmFromFrameTracksStrongestPeakInBand() {
        val mixed = frame(Partial(100.0, 0.5), Partial(300.0, 0.12), noiseRms = 1e-4)

        assertEquals(
            6000.0,
            requireNotNull(OrderAnalyzer.estimateRpmFromFrame(mixed)).toDouble(),
            60.0,
        )
        assertEquals(
            3000.0,
            requireNotNull(OrderAnalyzer.estimateRpmFromFrame(mixed, engineOrder = 2)).toDouble(),
            30.0,
        )
        // Narrowing the band onto the 300 Hz harmonic moves the lock; the
        // harmonic's order then converts it back to the same shaft speed.
        assertEquals(
            18000.0,
            requireNotNull(
                OrderAnalyzer.estimateRpmFromFrame(mixed, minHz = 150f, maxHz = 500f),
            ).toDouble(),
            180.0,
        )
        assertEquals(
            6000.0,
            requireNotNull(
                OrderAnalyzer.estimateRpmFromFrame(mixed, minHz = 150f, maxHz = 500f, engineOrder = 3),
            ).toDouble(),
            60.0,
        )
        assertNull(OrderAnalyzer.estimateRpmFromFrame(mixed, engineOrder = 0))

        // A single high tone leaves the default 20..500 Hz band at the floor,
        // so there is no peak to lock onto.
        val clean = frame(Partial(1000.0, 0.5))
        assertNull(OrderAnalyzer.estimateRpmFromFrame(clean))
        assertNull(OrderAnalyzer.estimateRpmFromFrame(clean, maxHz = 90f))

        assertFailsWith<IllegalArgumentException> {
            OrderAnalyzer.estimateRpmFromFrame(mixed, minHz = 0f)
        }
        assertFailsWith<IllegalArgumentException> {
            OrderAnalyzer.estimateRpmFromFrame(mixed, minHz = 100f, maxHz = 100f)
        }
    }

    @Test
    fun extractsOrderLevelsFromKnownHarmonics() {
        // 3000 rpm -> 50 Hz rotation; harmonics at 50/100/150/200 Hz are orders 1..4.
        val mixed = frame(
            Partial(50.0, 0.5),
            Partial(100.0, 0.25),
            Partial(150.0, 0.125),
            Partial(200.0, 0.0625),
            noiseRms = 1e-4,
        )
        val config = OrderAnalysisConfig(firstOrder = 1f, lastOrder = 6f, bandHalfWidthOrders = 0.1f)

        val levels = requireNotNull(OrderAnalyzer.orderLevels(mixed, 3000f, config))
        assertEquals(6, levels.size)
        assertEquals(-6.0206, levels[0].toDouble(), 0.4)
        assertEquals(-12.0412, levels[1].toDouble(), 0.4)
        assertEquals(-18.0618, levels[2].toDouble(), 0.4)
        assertEquals(-24.0824, levels[3].toDouble(), 0.4)
        assertTrue("order 5 carries no signal", levels[4] < -80f)
        assertTrue("order 6 carries no signal", levels[5] < -80f)

        val peakOnly = requireNotNull(
            OrderAnalyzer.orderLevels(mixed, 3000f, config.copy(mode = OrderAmplitudeMode.PEAK)),
        )
        assertTrue("peak bin never reads above the interpolated peak", peakOnly[0] <= levels[0] + 1e-3f)
        assertTrue("Hann scalloping stays under 1.5 dB", peakOnly[0] >= -6.0206f - 1.5f)

        val bandPower = requireNotNull(
            OrderAnalyzer.orderLevels(mixed, 3000f, config.copy(mode = OrderAmplitudeMode.BAND_POWER)),
        )
        val powerOffset = bandPower[1] - levels[1]
        // Summing the von-Hann lobe adds ~10*log10(1.5) = 1.76 dB.
        assertTrue("band power offset was $powerOffset", powerOffset > 0.5f && powerOffset < 2.5f)
    }

    @Test
    fun defaultConfigCoversOrdersOneToTwentyAndFractionalSteps() {
        val defaults = OrderAnalysisConfig()
        assertEquals(20, defaults.orderCount)
        assertArrayEquals(FloatArray(20) { it + 1f }, defaults.orders(), 1e-6f)
        assertEquals((1..20).map { it.toFloat() }, OrderSpectrumAccumulator().orders)

        val fractional = defaults.copy(firstOrder = 0.5f, lastOrder = 3f, orderStep = 0.5f)
        assertEquals(6, fractional.orderCount)
        assertArrayEquals(floatArrayOf(0.5f, 1f, 1.5f, 2f, 2.5f, 3f), fractional.orders(), 1e-6f)

        assertEquals(1, defaults.copy(firstOrder = 5f, lastOrder = 5f).orderCount)
        val largeStep = defaults.copy(firstOrder = 1f, lastOrder = 20f, orderStep = 100f)
        assertEquals(1, largeStep.orderCount)
        assertArrayEquals(floatArrayOf(1f), largeStep.orders(), 1e-6f)

        // Fractional orders are evaluated at f = order * rpm / 60: at 3000 rpm
        // order 0.5 sits at 25 Hz and order 2.5 at 125 Hz.
        val mixed = frame(Partial(25.0, 0.4), Partial(125.0, 0.2), noiseRms = 1e-4)
        val config = fractional.copy(bandHalfWidthOrders = 0.1f)
        val levels = requireNotNull(OrderAnalyzer.orderLevels(mixed, 3000f, config))
        assertEquals(6, levels.size)
        assertEquals(-7.9588, levels[0].toDouble(), 0.5)
        assertEquals(-13.9794, levels[4].toDouble(), 0.5)
        assertTrue("order 1.0 is empty", levels[1] < -60f)
        assertTrue("order 1.5 is empty", levels[2] < -60f)
        assertTrue("order 2.0 is empty", levels[3] < -60f)
        assertTrue("order 3.0 is empty", levels[5] < -60f)
    }

    @Test
    fun ordersAtOrAboveNyquistAreNotMeasurable() {
        // 20000 rpm -> 333.33 Hz rotation; order 71 = 23666.7 Hz, order 72 = 24000 Hz (Nyquist).
        val low = frame(
            Partial(23666.6667, 0.25),
            noiseRms = 1e-4,
            fftSize = fftSize,
        )
        val config = OrderAnalysisConfig(firstOrder = 60f, lastOrder = 80f, bandHalfWidthOrders = 0.05f)
        val levels = requireNotNull(OrderAnalyzer.orderLevels(low, 20000f, config))
        assertEquals(21, levels.size)
        assertEquals(-12.0412, levels[11].toDouble(), 0.5)
        assertTrue(levels[10].isFinite())
        assertTrue("order 72 at Nyquist must be NaN", levels[12].isNaN())
        assertTrue("order 73 above Nyquist must be NaN", levels[13].isNaN())
        assertTrue("order 80 above Nyquist must be NaN", levels[80 - 60].isNaN())

        // 60000 rpm -> 1000 Hz rotation; order 24 = 24000 Hz.
        val high = frame(Partial(23000.0, 0.2), noiseRms = 1e-4)
        val top = OrderAnalysisConfig(firstOrder = 22f, lastOrder = 26f, maxRpm = 60000f)
        val topLevels = requireNotNull(OrderAnalyzer.orderLevels(high, 60000f, top))
        assertEquals(-13.9794, topLevels[1].toDouble(), 0.5)
        assertTrue(topLevels[0].isFinite())
        assertTrue(topLevels[2].isNaN())
        assertTrue(topLevels[3].isNaN())
        assertTrue(topLevels[4].isNaN())
    }

    @Test
    fun accumulatorRecordsRpmRampForWaterfall() {
        val config = OrderAnalysisConfig(
            firstOrder = 1f,
            lastOrder = 5f,
            orderStep = 1f,
            bandHalfWidthOrders = 0.15f,
        )
        val accumulator = OrderSpectrumAccumulator(config)
        val rpmSteps = listOf(1000f, 2000f, 3000f)
        val timestamps = listOf(0L, 100L, 200L)

        for (i in rpmSteps.indices) {
            val rpm = rpmSteps[i]
            val f1 = rpm / 60.0
            val block = frame(
                Partial(f1, 0.5),
                Partial(2.0 * f1, 0.25),
                Partial(3.0 * f1, 0.125),
                noiseRms = 1e-4,
                timestampMs = timestamps[i],
            )
            val row = requireNotNull(accumulator.addFrame(block, rpm, timestampMs = timestamps[i]))
            assertEquals(rpm, row.rpm, 1e-3f)
            assertEquals(timestamps[i], row.timestampMs)
            assertFalse(row.rpmEstimated)
            assertEquals(5, row.levelsDb.size)
            assertEquals(-6.0206, row.levelsDb[0].toDouble(), 0.6)
            assertEquals(-12.0412, row.levelsDb[1].toDouble(), 0.6)
            assertEquals(-18.0618, row.levelsDb[2].toDouble(), 0.6)
            assertTrue("order 4 at ${rpm} rpm reads ${row.levelsDb[3]}", row.levelsDb[3] < -55f)
            assertTrue("order 5 at ${rpm} rpm reads ${row.levelsDb[4]}", row.levelsDb[4] < -55f)
        }

        val result = accumulator.result()
        assertEquals(3, result.frameCount)
        assertEquals(listOf(1f, 2f, 3f, 4f, 5f), result.orders)
        assertEquals(config, result.config)
        assertEquals(2000f, result.frames[1].rpm, 1e-3f)
        assertEquals(200L, result.frames[2].timestampMs)

        val csv = accumulator.toCsv()
        assertFalse("CSV must keep LF line endings", csv.contains('\r'))
        val lines = csv.trimEnd('\n').lines()
        assertEquals(4, lines.size)
        assertEquals("timestamp_ms,rpm,rpm_estimated,order_1,order_2,order_3,order_4,order_5", lines[0])
        val second = lines[1].split(",")
        assertEquals(8, second.size)
        assertEquals("0", second[0])
        assertEquals(1000.0, second[1].toDouble(), 1e-3)
        assertEquals("false", second[2])
        assertEquals(result.frames[0].levelsDb[0].toDouble(), second[3].toDouble(), 0.01)
        assertEquals(result.frames[0].levelsDb[2].toDouble(), second[5].toDouble(), 0.01)
    }

    @Test
    fun autoRpmUsesTrackedFundamentalPeak() {
        val config = OrderAnalysisConfig(firstOrder = 1f, lastOrder = 4f, bandHalfWidthOrders = 0.1f)
        val accumulator = OrderSpectrumAccumulator(config)
        val mixed = frame(
            Partial(100.0, 0.5),
            Partial(200.0, 0.25),
            Partial(300.0, 0.1),
            noiseRms = 1e-4,
        )

        val row = requireNotNull(accumulator.addFrameFromPeak(mixed))
        assertTrue(row.rpmEstimated)
        assertEquals(6000.0, row.rpm.toDouble(), 60.0)
        assertEquals(-6.0206, row.levelsDb[0].toDouble(), 0.4)
        assertEquals(-12.0412, row.levelsDb[1].toDouble(), 0.4)
        assertEquals(-20.0, row.levelsDb[2].toDouble(), 0.4)
        assertTrue(row.levelsDb[3] < -70f)

        // With the 100 Hz component declared as order 2, the same peak gives
        // 3000 rpm and the 100/200 Hz tones move to orders 2 and 4.
        val harmonic = requireNotNull(accumulator.addFrameFromPeak(mixed, engineOrder = 2))
        assertTrue(harmonic.rpmEstimated)
        assertEquals(3000.0, harmonic.rpm.toDouble(), 30.0)
        assertTrue("order 1 (50 Hz) is empty", harmonic.levelsDb[0] < -40f)
        assertEquals(-6.0206, harmonic.levelsDb[1].toDouble(), 0.4)
        assertTrue("order 3 (150 Hz) is empty", harmonic.levelsDb[2] < -40f)
        assertEquals(-12.0412, harmonic.levelsDb[3].toDouble(), 0.4)

        // No peak in the default 20..500 Hz band.
        val clean = frame(Partial(1000.0, 0.5))
        assertNull(accumulator.addFrameFromPeak(clean))
        assertNull(accumulator.addFrameFromPeak(mixed, engineOrder = 0))
        assertEquals(2, accumulator.frameCount)

        val lines = accumulator.toCsv().trimEnd('\n').lines()
        assertEquals(3, lines.size)
        assertEquals("true", lines[1].split(",")[2])
        assertEquals("true", lines[2].split(",")[2])
        assertEquals(row.rpm.toDouble(), lines[1].split(",")[1].toDouble(), 0.05)
    }

    @Test
    fun invalidRpmIsRejectedWithoutAddingRows() {
        val config = OrderAnalysisConfig(
            firstOrder = 1f,
            lastOrder = 3f,
            minRpm = 100f,
            maxRpm = 8000f,
        )
        val accumulator = OrderSpectrumAccumulator(config)
        val mixed = frame(Partial(100.0, 0.5), noiseRms = 1e-4)

        assertNull(accumulator.addFrame(mixed, 0f))
        assertNull(accumulator.addFrame(mixed, Float.NaN))
        assertNull(accumulator.addFrame(mixed, Float.POSITIVE_INFINITY))
        assertNull(accumulator.addFrame(mixed, -500f))
        assertNull(accumulator.addFrame(mixed, 50f))
        assertNull(accumulator.addFrame(mixed, 9000f))
        assertNull(OrderAnalyzer.orderLevels(mixed, 0f))
        assertNull(OrderAnalyzer.orderLevels(mixed, 9000f, config))
        assertNull(accumulator.addFrameFromPeak(mixed, engineOrder = 0))

        assertTrue(accumulator.isEmpty)
        assertEquals(0, accumulator.frameCount)
        assertTrue(accumulator.result().frames.isEmpty())
        assertEquals(
            "timestamp_ms,rpm,rpm_estimated,order_1,order_2,order_3\n",
            accumulator.toCsv(),
        )

        // The RPM limits are inclusive.
        assertNotNull(OrderAnalyzer.orderLevels(mixed, 100f, config))
        assertNotNull(OrderAnalyzer.orderLevels(mixed, 8000f, config))
        assertNull(OrderAnalyzer.orderLevels(mixed, 99.9f, config))
        assertNull(OrderAnalyzer.orderLevels(mixed, 8000.1f, config))
        assertNotNull(accumulator.addFrame(mixed, 3000f))
        assertEquals(1, accumulator.frameCount)
    }

    @Test
    fun framesMustBeFullUniformFft() {
        val nonUniform = nonUniformFrame()
        val partial = partialFrame()
        val accumulator = OrderSpectrumAccumulator(OrderAnalysisConfig(firstOrder = 1f, lastOrder = 3f))

        assertFailsWith<IllegalArgumentException> { OrderAnalyzer.orderLevels(nonUniform, 3000f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalyzer.orderLevels(partial, 3000f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalyzer.estimateRpmFromFrame(nonUniform) }
        assertFailsWith<IllegalArgumentException> { OrderAnalyzer.estimateRpmFromFrame(partial) }
        assertFailsWith<IllegalArgumentException> { accumulator.addFrame(nonUniform, 3000f) }
        assertFailsWith<IllegalArgumentException> { accumulator.addFrame(partial, 3000f) }
        assertFailsWith<IllegalArgumentException> { accumulator.addFrameFromPeak(nonUniform) }
        assertFailsWith<IllegalArgumentException> { accumulator.addFrameFromPeak(partial) }
        assertEquals(0, accumulator.frameCount)

        // A uniform layout whose bin count is not fftSize/2 + 1 is rejected too.
        val full = frame(Partial(100.0, 0.5))
        val mismatched = SpectrumFrame(full.sampleRate, full.fftSize * 2, full.binsDb, full.timestampMs)
        assertFailsWith<IllegalArgumentException> { accumulator.addFrame(mismatched, 3000f) }

        // A computedRange that covers every bin is still a full frame.
        val fullRange = SpectrumFrame(
            full.sampleRate,
            full.fftSize,
            full.binsDb,
            full.timestampMs,
            computedRange = 0..(full.binCount - 1),
        )
        assertNotNull(accumulator.addFrame(fullRange, 3000f))
        assertEquals(1, accumulator.frameCount)
    }

    @Test
    fun narrowBandFallsBackToNearestBin() {
        // fftSize 4096 -> 11.72 Hz bins. At 1000 rpm order 3 is 50 Hz and
        // order 4 is 66.67 Hz, each falling between bins; a +-0.05 order band
        // (±0.83 Hz) contains no bin centre at all.
        val narrow = OrderAnalysisConfig(
            firstOrder = 3f,
            lastOrder = 4f,
            orderStep = 1f,
            bandHalfWidthOrders = 0.05f,
        )
        val mixed = frame(
            Partial(50.0, 0.5),
            Partial(66.666667, 0.25),
            fftSize = 4096,
            noiseRms = 1e-4,
        )
        val interpolated = requireNotNull(OrderAnalyzer.orderLevels(mixed, 1000f, narrow))
        assertEquals(-6.0206, interpolated[0].toDouble(), 1.0)
        assertEquals(-12.0412, interpolated[1].toDouble(), 1.0)

        val peakOnly = requireNotNull(
            OrderAnalyzer.orderLevels(mixed, 1000f, narrow.copy(mode = OrderAmplitudeMode.PEAK)),
        )
        // 50 Hz / 11.71875 Hz = 4.27 bins -> nearest bin 4; 66.67 Hz -> bin 6.
        assertEquals(mixed.binsDb[4].toDouble(), peakOnly[0].toDouble(), 1e-4)
        assertEquals(mixed.binsDb[6].toDouble(), peakOnly[1].toDouble(), 1e-4)

        val zeroWidth = requireNotNull(
            OrderAnalyzer.orderLevels(
                mixed,
                1000f,
                narrow.copy(bandHalfWidthOrders = 0f, mode = OrderAmplitudeMode.PEAK),
            ),
        )
        assertArrayEquals(peakOnly.toFloatArray(), zeroWidth.toFloatArray(), 1e-4f)
    }

    @Test
    fun configAndArgumentsAreValidated() {
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(firstOrder = 0f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(firstOrder = -1f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(firstOrder = Float.NaN) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(firstOrder = 5f, lastOrder = 4.9f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(lastOrder = Float.NaN) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(lastOrder = Float.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(orderStep = 0f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(orderStep = -0.5f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(orderStep = Float.NaN) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(bandHalfWidthOrders = -0.1f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(bandHalfWidthOrders = Float.NaN) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(minRpm = 0f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(minRpm = 100f, maxRpm = 50f) }
        assertFailsWith<IllegalArgumentException> { OrderAnalysisConfig(maxRpm = Float.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> {
            OrderAnalysisConfig(firstOrder = 1f, lastOrder = 1000f, orderStep = 0.1f)
        }
        assertFailsWith<IllegalArgumentException> { OrderSpectrumAccumulator(OrderAnalysisConfig(firstOrder = 0f)) }

        // Up to 500 orders are allowed; 501 are not.
        assertEquals(500, OrderAnalysisConfig(firstOrder = 1f, lastOrder = 500f).orderCount)
        assertEquals(500, OrderAnalysisConfig(firstOrder = 1f, lastOrder = 500.5f).orderCount)
        assertFailsWith<IllegalArgumentException> {
            OrderAnalysisConfig(firstOrder = 1f, lastOrder = 501f)
        }
    }

    @Test
    fun resultIsSnapshotAndResetClearsRows() {
        val config = OrderAnalysisConfig(firstOrder = 1f, lastOrder = 3f)
        val accumulator = OrderSpectrumAccumulator(config)
        val loud = frame(Partial(100.0, 0.5))
        val quiet = frame(Partial(100.0, 0.25), timestampMs = 50L)

        assertNotNull(accumulator.addFrame(loud, 6000f))
        assertNotNull(accumulator.addFrame(quiet, 6000f, timestampMs = 50L))
        val snapshot = accumulator.result()
        assertEquals(listOf(1f, 2f, 3f), snapshot.orders)
        assertEquals(2, snapshot.frameCount)
        assertEquals(config, snapshot.config)
        assertEquals(-6.0206, snapshot.frames[0].levelsDb[0].toDouble(), 0.4)
        assertEquals(-12.0412, snapshot.frames[1].levelsDb[0].toDouble(), 0.4)
        assertEquals(50L, snapshot.frames[1].timestampMs)

        assertNotNull(accumulator.addFrame(loud, 6000f, timestampMs = 100L))
        assertEquals("snapshot must not grow", 2, snapshot.frameCount)
        assertEquals(3, accumulator.result().frameCount)

        accumulator.reset()
        assertTrue(accumulator.isEmpty)
        assertEquals(0, accumulator.frameCount)
        assertEquals(0, accumulator.result().frameCount)
        assertEquals(listOf(1f, 2f, 3f), accumulator.orders)
        assertEquals("timestamp_ms,rpm,rpm_estimated,order_1,order_2,order_3\n", accumulator.toCsv())

        assertNotNull(accumulator.addFrame(quiet, 6000f))
        assertEquals(1, accumulator.frameCount)
    }
}
