package dev.spectralog.core.acoustics

import dev.spectralog.core.dsp.WindowFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class ThdAnalyzerTest {
    private val sampleRate = 48000

    /** One sine component referenced to the fundamental: frequency = [order] * f0. */
    private data class Partial(val order: Int, val amplitude: Double, val phase: Double = 0.0)

    private fun synthesize(
        n: Int,
        fundamentalHz: Double,
        parts: List<Partial>,
        dc: Double = 0.0,
    ): FloatArray {
        val out = FloatArray(n)
        for (i in 0 until n) {
            var v = dc
            for (p in parts) {
                v += p.amplitude * sin(2.0 * PI * p.order * fundamentalHz * i / sampleRate + p.phase)
            }
            out[i] = v.toFloat()
        }
        return out
    }

    private fun assertRel(expected: Double, actual: Float, relTol: Double, message: String) {
        assertEquals(message, expected, actual.toDouble(), abs(expected) * relTol)
    }

    @Test
    fun knownHarmonicRatiosMatchFormula() {
        val f0 = 1000.0
        val input = synthesize(
            24000,
            f0,
            listOf(
                Partial(1, 1.0, 0.3),
                Partial(2, 0.1, 1.1),
                Partial(3, 0.05, -0.4),
                Partial(4, 0.02, 2.0),
            ),
        )
        val result = ThdAnalyzer.analyze(input, sampleRate, f0.toFloat())

        assertEquals(10, result.harmonics.size)
        assertEquals((1..10).toList(), result.harmonics.map { it.order })
        assertEquals(9, result.measurableHarmonics)
        assertEquals(1.0, result.fundamentalAmplitude.toDouble(), 1e-3)
        assertEquals(0.0, result.fundamentalLevelDb.toDouble(), 0.01)
        assertEquals(1.0 / sqrt(2.0), result.fundamentalRms.toDouble(), 1e-3)
        assertEquals(0.1, result.harmonic(2)!!.amplitude!!.toDouble(), 1e-3)
        assertEquals(0.05, result.harmonic(3)!!.amplitude!!.toDouble(), 5e-4)
        assertEquals(0.02, result.harmonic(4)!!.amplitude!!.toDouble(), 2e-4)
        for (order in 5..10) {
            assertTrue("H$order should be negligible", result.harmonic(order)!!.amplitude!! < 1e-3f)
        }

        val expectedThd = sqrt(0.1 * 0.1 + 0.05 * 0.05 + 0.02 * 0.02) * 100.0
        assertRel(expectedThd, result.thdPercent!!, 0.002, "THD percent")
        assertEquals(20.0 * log10(expectedThd / 100.0), result.thdDb!!.toDouble(), 0.01)
        assertRel(expectedThd, result.thdPlusNoisePercent!!, 0.005, "THD+N percent of clean signal")
        assertEquals(20.0 * log10(expectedThd / 100.0), result.thdPlusNoiseDb!!.toDouble(), 0.02)
        assertTrue(result.hasFundamental)

        // The least-squares residual is orthogonal to the fitted fundamental: total^2 = fund^2 + residual^2.
        val totalSquared = result.totalRms.toDouble().pow(2)
        val parts = result.fundamentalRms.toDouble().pow(2) + result.residualRms.toDouble().pow(2)
        assertEquals(totalSquared, parts, totalSquared * 1e-4)

        assertNull("order 0 is not a harmonic", result.harmonic(0))
        assertNull("order 11 was not requested", result.harmonic(11))
    }

    @Test
    fun pureSineHasNoHarmonicsAndDcIsSeparated() {
        val input = synthesize(12000, 1000.0, listOf(Partial(1, 0.5, 0.7)), dc = 0.1)
        val result = ThdAnalyzer.analyze(input, sampleRate, 1000f)

        assertEquals(0.1, result.dcOffset.toDouble(), 1e-3)
        assertEquals(0.5, result.fundamentalAmplitude.toDouble(), 5e-4)
        assertEquals(-6.0206, result.fundamentalLevelDb.toDouble(), 0.02)
        assertTrue("THD of a pure sine should vanish", result.thdPercent!! < 1e-3f)
        assertTrue("THD+N of a pure sine should vanish", result.thdPlusNoisePercent!! < 1e-3f)
        assertTrue("THD dB of a pure sine should be below -100 dB", result.thdDb!! < -100f)
        for (order in 2..10) {
            assertTrue(
                "H$order of a pure sine should be below -120 dBFS",
                result.harmonic(order)!!.levelDb!! < -120f,
            )
        }
    }

    @Test
    fun noiseRaisesThdPlusNoiseButKeepsThdLow() {
        val clean = synthesize(24000, 1000.0, listOf(Partial(1, 0.5, 0.2)))
        val random = Random(1234)
        val noisy = FloatArray(clean.size) { (clean[it] + random.nextGaussian() * 0.01).toFloat() }
        val result = ThdAnalyzer.analyze(noisy, sampleRate, 1000f)

        val expectedThdPlusNoise = 0.01 / (0.5 / sqrt(2.0)) * 100.0
        val thdPlusNoise = requireNotNull(result.thdPlusNoisePercent)
        val thd = requireNotNull(result.thdPercent)
        assertRel(expectedThdPlusNoise, thdPlusNoise, 0.1, "THD+N with noise")
        assertTrue("noise must not dominate THD (harmonic only)", thd < 1.5f)
        assertTrue(thdPlusNoise > 5f * thd)
        assertEquals(0.5, result.fundamentalAmplitude.toDouble(), 5e-3)
        assertTrue(result.residualRms.toDouble() > 0.008)
    }

    @Test
    fun harmonicAboveMaxHarmonicIsPartOfThdPlusNoiseOnly() {
        val input = synthesize(
            24000,
            1000.0,
            listOf(Partial(1, 1.0, 0.0), Partial(12, 0.05, 0.5)),
        )
        val result = ThdAnalyzer.analyze(input, sampleRate, 1000f)

        assertRel(5.0, result.thdPlusNoisePercent!!, 0.05, "THD+N includes harmonics above H10")
        assertEquals(-26.0206, result.thdPlusNoiseDb!!.toDouble(), 0.05)
        assertTrue("THD stops at maxHarmonic=10", result.thdPercent!! < 0.01f)
        assertNotNull(result.thdPercent)
    }

    @Test
    fun harmonicsAtOrAboveNyquistAreUnavailable() {
        val input = synthesize(
            24000,
            4000.0,
            listOf(Partial(1, 1.0, 0.0), Partial(2, 0.1, 0.3), Partial(3, 0.05, 0.9)),
        )
        val result = ThdAnalyzer.analyze(input, sampleRate, 4000f)

        for (order in 2..5) {
            val harmonic = result.harmonic(order)!!
            assertTrue("H$order should be measurable", harmonic.available)
            assertEquals(order * 4000f, harmonic.frequencyHz)
            assertNotNull(harmonic.levelDb)
        }
        for (order in 6..10) {
            val harmonic = result.harmonic(order)!!
            assertFalse("H$order is at or above Nyquist", harmonic.available)
            assertNull(harmonic.amplitude)
            assertNull(harmonic.levelDb)
            assertEquals(order * 4000f, harmonic.frequencyHz)
        }
        assertEquals(4, result.measurableHarmonics)
        assertEquals(10, result.harmonics.size)
        assertEquals(0.1, result.harmonic(2)!!.amplitude!!.toDouble(), 1e-3)
        assertEquals(0.05, result.harmonic(3)!!.amplitude!!.toDouble(), 5e-4)
        val expectedThd = sqrt(0.1 * 0.1 + 0.05 * 0.05) * 100.0
        assertRel(expectedThd, result.thdPercent!!, 0.01, "THD skips harmonics above Nyquist")
    }

    @Test
    fun fundamentalWithoutMeasurableHarmonicsStillReportsThdPlusNoise() {
        val input = synthesize(24000, 15000.0, listOf(Partial(1, 0.5, 0.1)))
        val result = ThdAnalyzer.analyze(input, sampleRate, 15000f)

        assertNull("no harmonic lies below Nyquist", result.thdPercent)
        assertNull(result.thdDb)
        assertEquals(0, result.measurableHarmonics)
        assertTrue(result.thdPlusNoisePercent!! < 1e-3f)
        assertTrue(result.hasFundamental)
        assertEquals(0.5, result.fundamentalAmplitude.toDouble(), 5e-4)
        for (order in 2..10) assertFalse(result.harmonic(order)!!.available)
    }

    @Test
    fun phaseDoesNotAffectAmplitudeEstimates() {
        val phases = doubleArrayOf(0.0, 1.0, 2.5, -0.8)
        for (phase in phases) {
            val input = synthesize(
                24000,
                1000.0,
                listOf(
                    Partial(1, 0.8, 0.3),
                    Partial(2, 0.1, phase),
                    Partial(3, 0.05, phase + 0.4),
                ),
                dc = -0.2,
            )
            val result = ThdAnalyzer.analyze(input, sampleRate, 1000f)
            assertEquals("H2 at phase $phase", 0.1, result.harmonic(2)!!.amplitude!!.toDouble(), 2e-4)
            assertEquals("H3 at phase $phase", 0.05, result.harmonic(3)!!.amplitude!!.toDouble(), 1e-4)
            assertEquals("DC at phase $phase", -0.2, result.dcOffset.toDouble(), 1e-3)
            assertRel(
                sqrt(0.1 * 0.1 + 0.05 * 0.05) / 0.8 * 100.0,
                result.thdPercent!!,
                0.003,
                "THD at phase $phase",
            )
        }
    }

    @Test
    fun offBinFundamentalStillRecoversHarmonics() {
        val f0 = 1234.5 // 0.75 s at 48 kHz -> 925.875 cycles, far from an integer
        val input = synthesize(
            36000,
            f0,
            listOf(Partial(1, 1.0, 0.4), Partial(2, 0.1, 1.7), Partial(3, 0.05, -2.2)),
        )
        val result = ThdAnalyzer.analyze(input, sampleRate, f0.toFloat())

        assertEquals(0.1, result.harmonic(2)!!.amplitude!!.toDouble(), 1e-3)
        assertEquals(0.05, result.harmonic(3)!!.amplitude!!.toDouble(), 5e-4)
        assertEquals(2469f, result.harmonic(2)!!.frequencyHz)
        val expectedThd = sqrt(0.01 + 0.0025) * 100.0
        assertRel(expectedThd, result.thdPercent!!, 0.003, "THD off-bin")
        assertRel(expectedThd, result.thdPlusNoisePercent!!, 0.005, "THD+N off-bin")
    }

    @Test
    fun minimumCycleBoundaryStillRecoversHarmonics() {
        // Exactly MIN_CYCLES cycles of 1 kHz at 48 kHz: 384 samples.
        val n = (ThdAnalyzer.MIN_CYCLES * sampleRate / 1000f).toInt()
        assertEquals(384, n)
        val input = synthesize(
            n,
            1000.0,
            listOf(Partial(1, 0.5, 0.0), Partial(2, 0.05, 0.6)),
        )
        val result = ThdAnalyzer.analyze(input, sampleRate, 1000f)

        assertEquals(10.0, result.thdPercent!!.toDouble(), 0.3)
        assertEquals(0.05, result.harmonic(2)!!.amplitude!!.toDouble(), 2e-3)
        assertTrue(result.thdPlusNoisePercent!! in 9.7f..10.3f)
    }

    @Test
    fun silentRecordingHasNoRatios() {
        val silence = FloatArray(4800)
        val result = ThdAnalyzer.analyze(silence, sampleRate, 1000f)

        assertFalse(result.hasFundamental)
        assertEquals(0f, result.fundamentalAmplitude)
        assertEquals(ThdAnalyzer.FLOOR_DB, result.fundamentalLevelDb)
        assertNull(result.thdPercent)
        assertNull(result.thdDb)
        assertNull(result.thdPlusNoisePercent)
        assertNull(result.thdPlusNoiseDb)
        assertEquals(0f, result.dcOffset)
        assertEquals(0f, result.totalRms)
        assertEquals(0f, result.residualRms)
        for (order in 2..10) {
            val harmonic = result.harmonic(order)!!
            assertEquals(order * 1000f, harmonic.frequencyHz)
            assertTrue(harmonic.available)
            assertEquals(0f, harmonic.amplitude!!)
            assertEquals(ThdAnalyzer.FLOOR_DB, harmonic.levelDb!!)
        }
        assertEquals(9, result.measurableHarmonics)
    }

    @Test
    fun fundamentalBelowFloorYieldsNullRatios() {
        val input = synthesize(4800, 1000.0, listOf(Partial(1, 1e-9, 0.2)))
        val result = ThdAnalyzer.analyze(input, sampleRate, 1000f)

        assertFalse(result.hasFundamental)
        assertTrue(result.fundamentalAmplitude in 1e-10f..1e-7f)
        assertEquals(ThdAnalyzer.FLOOR_DB, result.fundamentalLevelDb)
        assertNull(result.thdPercent)
        assertNull(result.thdPlusNoisePercent)
        assertNull(result.thdDb)
        assertNull(result.thdPlusNoiseDb)
    }

    @Test
    fun rejectsInvalidArgumentsAndOptions() {
        val ok = synthesize(4800, 1000.0, listOf(Partial(1, 0.5)))
        val tooFewCycles = synthesize(3000, 10.0, listOf(Partial(1, 0.5)))
        val invalid = listOf<() -> Unit>(
            { ThdAnalyzer.analyze(ok, 0, 1000f) },
            { ThdAnalyzer.analyze(ok, -48000, 1000f) },
            { ThdAnalyzer.analyze(ok, sampleRate, 0f) },
            { ThdAnalyzer.analyze(ok, sampleRate, -100f) },
            { ThdAnalyzer.analyze(ok, sampleRate, Float.NaN) },
            { ThdAnalyzer.analyze(ok, sampleRate, Float.POSITIVE_INFINITY) },
            { ThdAnalyzer.analyze(ok, sampleRate, 24000f) },
            { ThdAnalyzer.analyze(ok, sampleRate, 30000f) },
            { ThdAnalyzer.analyze(FloatArray(0), sampleRate, 1000f) },
            { ThdAnalyzer.analyze(tooFewCycles, sampleRate, 10f) },
            { ThdOptions(maxHarmonic = 1) },
            { ThdOptions(maxHarmonic = 51) },
            { ThdOptions(maxHarmonic = 0) },
        )
        for (block in invalid) {
            try {
                block()
                fail("expected IllegalArgumentException for $block")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
        // Lowest and highest accepted harmonic counts are valid.
        assertEquals(2, ThdOptions(maxHarmonic = 2).maxHarmonic)
        assertEquals(50, ThdOptions(maxHarmonic = 50).maxHarmonic)
    }

    @Test
    fun sweepResultPreservesOrderLookupAndIsDefensivelyCopied() {
        val r500 = ThdAnalyzer.analyze(
            synthesize(24000, 500.0, listOf(Partial(1, 0.8), Partial(2, 0.08))),
            sampleRate,
            500f,
        )
        val r1000 = ThdAnalyzer.analyze(
            synthesize(12000, 1000.0, listOf(Partial(1, 0.5), Partial(2, 0.1), Partial(3, 0.05))),
            sampleRate,
            1000f,
        )
        val r15000 = ThdAnalyzer.analyze(
            synthesize(24000, 15000.0, listOf(Partial(1, 0.5))),
            sampleRate,
            15000f,
        )
        val source = mutableListOf(
            ThdSweepPoint.from(r500),
            ThdSweepPoint.from(r1000),
            ThdSweepPoint.from(r15000),
        )
        val sweep = ThdSweepResult(source)
        source.clear()

        assertEquals(3, sweep.size)
        assertEquals(listOf(500f, 1000f, 15000f), sweep.points.map { it.frequencyHz })
        assertEquals(r500.fundamentalLevelDb, sweep.points[0].fundamentalLevelDb)
        assertEquals(r1000.thdPercent!!, sweep.pointAt(1000f)!!.thdPercent!!, 0f)
        assertEquals(r1000.thdPlusNoiseDb!!, sweep.pointAt(1000.5f)!!.thdPlusNoiseDb!!, 0f)
        assertNull("no measurable harmonic above Nyquist", sweep.pointAt(15000f)!!.thdPercent)
        assertNull(sweep.pointAt(15000f)!!.thdDb)
        assertNotNull(sweep.pointAt(15000f)!!.thdPlusNoisePercent)
        assertNull(sweep.pointAt(2000f))
        assertNull(sweep.pointAt(1002f))
    }

    @Test
    fun maxHarmonicLimitsThdButNotThdPlusNoise() {
        val input = synthesize(
            24000,
            1000.0,
            listOf(
                Partial(1, 1.0, 0.0),
                Partial(2, 0.1, 0.2),
                Partial(3, 0.05, 0.7),
                Partial(8, 0.03, -0.3),
            ),
        )
        val six = ThdAnalyzer.analyze(input, sampleRate, 1000f, ThdOptions(maxHarmonic = 6))
        assertEquals(6, six.harmonics.size)
        assertEquals((1..6).toList(), six.harmonics.map { it.order })
        assertRel(sqrt(0.01 + 0.0025) * 100.0, six.thdPercent!!, 0.005, "THD to H6")
        assertRel(sqrt(0.01 + 0.0025 + 0.0009) * 100.0, six.thdPlusNoisePercent!!, 0.005, "THD+N to H6")

        val ten = ThdAnalyzer.analyze(input, sampleRate, 1000f)
        assertEquals(10, ten.harmonics.size)
        assertEquals(0.03, ten.harmonic(8)!!.amplitude!!.toDouble(), 5e-4)
        assertRel(sqrt(0.01 + 0.0025 + 0.0009) * 100.0, ten.thdPercent!!, 0.005, "THD to H10")
    }

    @Test
    fun windowOptionIsHonouredAndResultsCarryMetadata() {
        val input = synthesize(
            24000,
            1000.0,
            listOf(Partial(1, 0.7, 0.1), Partial(2, 0.07, 0.5), Partial(3, 0.035, 1.2)),
        )
        val result = ThdAnalyzer.analyze(
            input,
            sampleRate,
            1000f,
            ThdOptions(window = WindowFunction.VON_HANN),
        )

        assertEquals(WindowFunction.VON_HANN, result.window)
        assertEquals(1000f, result.fundamentalHz)
        assertEquals(sampleRate, result.sampleRate)
        assertEquals(24000, result.sampleCount)
        assertEquals(0.07, result.harmonic(2)!!.amplitude!!.toDouble(), 2e-4)
        assertEquals(0.035, result.harmonic(3)!!.amplitude!!.toDouble(), 1e-4)
        val expected = sqrt(0.01 + 0.0025) * 100.0
        assertRel(expected, result.thdPercent!!, 0.003, "THD with Hann window")
        assertRel(expected, result.thdPlusNoisePercent!!, 0.005, "THD+N with Hann window")
    }
}
