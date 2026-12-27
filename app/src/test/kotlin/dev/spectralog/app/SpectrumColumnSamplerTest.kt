package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertEquals
import org.junit.Test

class SpectrumColumnSamplerTest {
    private fun fftFrame(sampleRate: Int = 48000, fftSize: Int = 512, seed: Int = 0): SpectrumFrame {
        val bins = FloatArray(fftSize / 2) { i ->
            val base = -100f + (i % 37) * 1.7f
            if (i == fftSize / 8 + seed) -8.5f else base
        }
        return SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = fftSize,
            binsDb = bins,
            timestampMs = seed.toLong(),
        )
    }

    private fun bandFrame(seed: Int = 0): SpectrumFrame {
        val freqs = FloatArray(30) { i -> (20.0 * Math.pow(1.25, i.toDouble())).toFloat() }
        val bins = FloatArray(freqs.size) { i -> -90f + ((i * 7 + seed) % 23) * 2.1f }
        return SpectrumFrame(
            sampleRate = 48000,
            fftSize = 0,
            binsDb = bins,
            timestampMs = seed.toLong(),
            binFrequenciesHz = freqs,
        )
    }

    private fun assertMatches(map: DisplayMap, frame: SpectrumFrame, columns: Int) {
        val sampler = SpectrumColumnSampler()
        sampler.prepare(map, frame, columns)
        for (column in 0 until columns) {
            assertEquals(
                "map=$map frame=${frame.timestampMs} columns=$columns column=$column",
                map.dbForColumn(frame, column, columns),
                sampler.columnDb(column),
                0f,
            )
        }
    }

    @Test
    fun uniformFftMatchesDbForColumnAcrossMapsAndWidths() {
        val maps = listOf(
            DisplayMap(),
            DisplayMap(logScale = false),
            DisplayMap(minHz = 300f, maxHz = 5000f, topDb = 10f, bottomDb = -80f),
            DisplayMap(minHz = 15f, maxHz = 24000f, topDb = 20f, bottomDb = -160f),
        )
        val frames = listOf(
            fftFrame(seed = 0),
            fftFrame(fftSize = 1024, seed = 3),
            fftFrame(sampleRate = 44100, fftSize = 4096, seed = 5),
        )
        for (map in maps) {
            for (frame in frames) {
                for (columns in intArrayOf(1, 2, 17, 120, 320, 640)) {
                    assertMatches(map, frame, columns)
                }
            }
        }
    }

    @Test
    fun bandFrameMatchesDbForColumnForRangeAndInterpolatedColumns() {
        val maps = listOf(
            DisplayMap(),
            DisplayMap(logScale = false),
            DisplayMap(minHz = 500f, maxHz = 2000f),
        )
        val frame = bandFrame(seed = 1)
        for (map in maps) {
            for (columns in intArrayOf(3, 40, 120, 320, 640)) {
                assertMatches(map, frame, columns)
            }
        }
    }

    @Test
    fun reusedPlanReadsTheNewFrameBins() {
        val map = DisplayMap()
        val columns = 320
        val sampler = SpectrumColumnSampler()
        val first = fftFrame(seed = 0)
        sampler.prepare(map, first, columns)
        val second = fftFrame(seed = 1)
        sampler.prepare(map, second, columns)
        for (column in 0 until columns) {
            assertEquals(map.dbForColumn(second, column, columns), sampler.columnDb(column), 0f)
        }
    }

    @Test
    fun changedBandFrequencyTableRebuildsThePlan() {
        val map = DisplayMap()
        val columns = 200
        val sampler = SpectrumColumnSampler()
        val base = bandFrame(seed = 0)
        sampler.prepare(map, base, columns)
        val shiftedFreqs = base.binFrequenciesHz!!.copyOf()
        for (i in shiftedFreqs.indices) shiftedFreqs[i] = shiftedFreqs[i] * 1.01f
        val changed = SpectrumFrame(
            sampleRate = base.sampleRate,
            fftSize = base.fftSize,
            binsDb = base.binsDb.copyOf(),
            timestampMs = 10L,
            binFrequenciesHz = shiftedFreqs,
        )
        sampler.prepare(map, changed, columns)
        for (column in 0 until columns) {
            assertEquals(map.dbForColumn(changed, column, columns), sampler.columnDb(column), 0f)
        }
    }

    @Test
    fun changedColumnsOrMapRebuildsThePlan() {
        val map = DisplayMap()
        val frame = fftFrame(sampleRate = 48000, fftSize = 1024, seed = 2)
        val sampler = SpectrumColumnSampler()
        sampler.prepare(map, frame, 100)
        sampler.prepare(map, frame, 200)
        val wideMap = DisplayMap(minHz = 100f, maxHz = 4000f)
        sampler.prepare(wideMap, frame, 200)
        for (column in 0 until 200) {
            assertEquals(wideMap.dbForColumn(frame, column, 200), sampler.columnDb(column), 0f)
        }
        sampler.prepare(DisplayMap(), frame, 200)
        for (column in 0 until 200) {
            assertEquals(map.dbForColumn(frame, column, 200), sampler.columnDb(column), 0f)
        }
    }
}
