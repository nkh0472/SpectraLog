package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkMatrixTest {

    @Test
    fun defaultPlanCoversFftCqtAndThirdOctaveAtBothRates() {
        val settings = Benchmark.Settings()
        val cases = BenchmarkMatrix.plan(settings, nativeFftAvailable = false)
        assertEquals(40, cases.size)
        assertEquals(16, cases.count { it.kind == BenchmarkMatrix.KIND_FFT_JVM })
        assertEquals(0, cases.count { it.kind == BenchmarkMatrix.KIND_FFT_NATIVE })
        assertEquals(18, cases.count { it.kind == BenchmarkMatrix.KIND_CQT })
        assertEquals(6, cases.count { it.kind == BenchmarkMatrix.KIND_THIRD_OCTAVE })
        assertEquals(setOf(48000, 96000), cases.map { it.sampleRate }.toSet())
        assertEquals(setOf(12, 24, 48), cases.filter { it.kind == BenchmarkMatrix.KIND_CQT }.map { it.cqtBinsPerOctave }.toSet())
        assertEquals(
            setOf(BenchmarkMatrix.WINDOW_FULL, BenchmarkMatrix.WINDOW_LOCAL, BenchmarkMatrix.WINDOW_NARROW),
            cases.filter { it.kind != BenchmarkMatrix.KIND_FFT_JVM }.map { it.windowLabel }.toSet(),
        )
    }

    @Test
    fun planIncludesNativeFftCasesOnlyWhenAvailable() {
        val settings = Benchmark.Settings()
        val cases = BenchmarkMatrix.plan(settings, nativeFftAvailable = true)
        assertEquals(56, cases.size)
        val native = cases.filter { it.kind == BenchmarkMatrix.KIND_FFT_NATIVE }
        assertEquals(16, native.size)
        assertEquals(Benchmark.FftBackend.NATIVE, native.first().backend)
        assertEquals(setOf(256, 512, 1024, 2048, 4096, 8192, 16384, 32768), native.map { it.fftSize }.toSet())
    }

    @Test
    fun planUsesEffectiveHopPerCaseAndVisibleWindows() {
        val settings = Benchmark.Settings(fftSize = 2048, intervalMs = 25)
        val cases = BenchmarkMatrix.plan(settings, nativeFftAvailable = false)
        for (case in cases) {
            if (case.kind == BenchmarkMatrix.KIND_FFT_JVM || case.kind == BenchmarkMatrix.KIND_FFT_NATIVE) {
                assertEquals(Benchmark.effectiveHop(case.sampleRate, case.fftSize, case.intervalMs), case.hopSamples)
                assertNull(case.window)
            } else {
                assertEquals(Benchmark.effectiveHop(case.sampleRate, settings.fftSize, case.intervalMs), case.hopSamples)
                when (case.windowLabel) {
                    BenchmarkMatrix.WINDOW_FULL -> assertNull(case.window)
                    BenchmarkMatrix.WINDOW_LOCAL -> assertEquals(8000f, case.window!!.minHz)
                    BenchmarkMatrix.WINDOW_NARROW -> assertEquals(2000f, case.window!!.maxHz)
                }
            }
        }
    }

    @Test
    fun hopStatsUsesNearestRankPercentiles() {
        val samples = LongArray(100) { (it + 1) * 1_000L }
        val stats = BenchmarkMatrix.hopStats(samples)
        assertEquals(100, stats.iterations)
        assertEquals(1.0, stats.minUs, 0.0)
        assertEquals(100.0, stats.maxUs, 0.0)
        assertEquals(50.5, stats.avgUs, 0.0)
        assertEquals(50.0, stats.p50Us, 0.0)
        assertEquals(95.0, stats.p95Us, 0.0)
        assertEquals(99.0, stats.p99Us, 0.0)
        assertEquals(100.0, BenchmarkMatrix.percentileUs(samples.copyOf().apply { sort() }, 100.0), 0.0)
    }

    @Test
    fun hopStatsCanIgnoreTrailingSamplesAndRejectsBadInput() {
        val samples = longArrayOf(5_000L, 1_000L, 3_000L, 999_000L, 1_000_000L)
        val stats = BenchmarkMatrix.hopStats(samples, count = 3)
        assertEquals(3, stats.iterations)
        assertEquals(1.0, stats.minUs, 0.0)
        assertEquals(5.0, stats.maxUs, 0.0)
        assertEquals(3.0, stats.avgUs, 0.0)
        val failure = runCatching { BenchmarkMatrix.hopStats(samples, count = 0) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        val percentileFailure = runCatching {
            BenchmarkMatrix.percentileUs(samples, 0.0)
        }.exceptionOrNull()
        assertTrue(percentileFailure is IllegalArgumentException)
    }

    @Test
    fun runExecutesExplicitCasesAndFormatsTsv() {
        val settings = Benchmark.Settings(fftSize = 1024, intervalMs = 25, cqtBinsPerOctave = 12)
        val cases = listOf(
            fftCase(1024, 48000, 1024),
            BenchmarkMatrix.MatrixCase(
                kind = BenchmarkMatrix.KIND_CQT,
                sampleRate = 48000,
                fftSize = 1024,
                intervalMs = 25,
                hopSamples = 1024,
                cqtBinsPerOctave = 12,
                windowLabel = BenchmarkMatrix.WINDOW_FULL,
                window = null,
                backend = Benchmark.FftBackend.NONE,
            ),
            BenchmarkMatrix.MatrixCase(
                kind = BenchmarkMatrix.KIND_THIRD_OCTAVE,
                sampleRate = 48000,
                fftSize = 1024,
                intervalMs = 25,
                hopSamples = 1024,
                cqtBinsPerOctave = 0,
                windowLabel = BenchmarkMatrix.WINDOW_NARROW,
                window = BenchmarkMatrix.WINDOW_SPANS[2].window,
                backend = Benchmark.FftBackend.NONE,
            ),
        )
        val meta = BenchmarkMatrix.MatrixMeta(device = "unit test", android = "15", sdkInt = 35, appVersion = "test")
        val result = BenchmarkMatrix.run(
            settings = settings,
            cases = cases,
            includeStageTimings = false,
            warmupIterations = 2,
            measureIterations = 5,
            meta = meta,
        )
        assertEquals(3, result.entries.size)
        assertEquals(0, result.stageEntries.size)
        for (entry in result.entries) {
            val stats = entry.stats
            assertNotNull("case ${entry.case.kind} failed: ${entry.error}", stats)
            assertEquals(5, stats!!.iterations)
            assertTrue(stats.avgUs >= 0.0)
            assertTrue(entry.visibleUnits in 1..entry.totalUnits)
            assertTrue(entry.visiblePercent > 0.0)
        }
        val fftEntry = result.entries.first()
        assertEquals(513, fftEntry.totalUnits)
        assertEquals(513, fftEntry.visibleUnits)
        assertTrue(result.text.startsWith("# SpectraLog vNext benchmark matrix v1\n"))
        assertTrue(result.text.contains("device=unit test"))
        assertTrue(result.text.contains("FFT_JVM\t48000\t1024\t25\t1024\t0\tfull\tJVM\t513\t513"))
        assertTrue(result.text.contains("CQT\t48000\t1024\t25\t1024\t12\tfull\tNONE"))
        assertTrue(result.text.contains("THIRD_OCTAVE\t48000\t1024\t25\t1024\t0\t1-2kHz\tNONE"))
        assertTrue(result.text.contains("unit=us_per_hop"))
        assertTrue(result.text.contains("# stages\nstage\twindow\titerations"))
    }

    @Test
    fun runWithStageTimingsReportsEveryStageAndKeepsCaseResults() {
        val settings = Benchmark.Settings(fftSize = 1024, intervalMs = 25)
        val cases = listOf(fftCase(1024, 48000, 1024))
        val withStages = BenchmarkMatrix.run(
            settings = settings,
            cases = cases,
            includeStageTimings = true,
            warmupIterations = 2,
            measureIterations = 3,
            stageIterations = 4,
        )
        val withoutStages = BenchmarkMatrix.run(
            settings = settings,
            cases = cases,
            includeStageTimings = false,
            warmupIterations = 2,
            measureIterations = 3,
            stageIterations = 4,
        )
        assertEquals(1, withStages.entries.size)
        assertEquals(1, withoutStages.entries.size)
        assertEquals(withStages.entries.first().totalUnits, withoutStages.entries.first().totalUnits)
        assertEquals(withStages.entries.first().visibleUnits, withoutStages.entries.first().visibleUnits)
        assertNotNull(withStages.entries.first().stats)
        assertNotNull(withoutStages.entries.first().stats)
        val stages = withStages.stageEntries.map { it.stage }
        assertEquals(
            listOf(
                BenchmarkMatrix.STAGE_INPUT_CONVERT,
                BenchmarkMatrix.STAGE_INPUT_FILTER,
                BenchmarkMatrix.STAGE_WINDOW_DC,
                BenchmarkMatrix.STAGE_FFT,
                BenchmarkMatrix.STAGE_DB,
                BenchmarkMatrix.STAGE_BAND_ANALYSIS,
                BenchmarkMatrix.STAGE_AVERAGE,
                BenchmarkMatrix.STAGE_LEVEL,
                BenchmarkMatrix.STAGE_LOUDNESS,
                BenchmarkMatrix.STAGE_WEIGHTING,
                BenchmarkMatrix.STAGE_PUBLISH,
                BenchmarkMatrix.STAGE_CSV_STATS,
            ),
            stages,
        )
        for (entry in withStages.stageEntries) {
            assertEquals(4, entry.stats.iterations)
            assertTrue(entry.stats.avgUs >= 0.0)
        }
        assertTrue(withStages.text.contains("input_convert\tfull\t4\t"))
        assertTrue(withStages.text.contains("csv_stats\tfull\t4\t"))
        assertFalse(withoutStages.text.contains("input_convert\tfull"))
    }

    @Test
    fun missingNativeEngineBecomesAnErrorEntryInsteadOfThrowing() {
        val settings = Benchmark.Settings(fftSize = 1024)
        val cases = listOf(
            BenchmarkMatrix.MatrixCase(
                kind = BenchmarkMatrix.KIND_FFT_NATIVE,
                sampleRate = 48000,
                fftSize = 1024,
                intervalMs = 25,
                hopSamples = 1024,
                cqtBinsPerOctave = 0,
                windowLabel = BenchmarkMatrix.WINDOW_FULL,
                window = null,
                backend = Benchmark.FftBackend.NATIVE,
            ),
        )
        val result = BenchmarkMatrix.run(
            settings = settings,
            cases = cases,
            createEngine = { null },
            includeStageTimings = false,
            warmupIterations = 0,
            measureIterations = 2,
        )
        assertEquals(1, result.entries.size)
        val entry = result.entries.first()
        assertNull(entry.stats)
        assertEquals("native FFT engine unavailable", entry.error)
        assertTrue(result.text.contains("error: native FFT engine unavailable"))
    }

    @Test
    fun cancellationBeforeTheFirstCaseStopsTheMatrix() {
        val settings = Benchmark.Settings(fftSize = 1024)
        val failure = runCatching {
            BenchmarkMatrix.run(
                settings = settings,
                cases = listOf(fftCase(1024, 48000, 1024)),
                isCancelled = { true },
                includeStageTimings = false,
            )
        }.exceptionOrNull()
        assertTrue(failure is InterruptedException)
    }

    private fun fftCase(fftSize: Int, rate: Int, hop: Int): BenchmarkMatrix.MatrixCase =
        BenchmarkMatrix.MatrixCase(
            kind = BenchmarkMatrix.KIND_FFT_JVM,
            sampleRate = rate,
            fftSize = fftSize,
            intervalMs = 25,
            hopSamples = hop,
            cqtBinsPerOctave = 0,
            windowLabel = BenchmarkMatrix.WINDOW_FULL,
            window = null,
            backend = Benchmark.FftBackend.JVM,
        )
}
