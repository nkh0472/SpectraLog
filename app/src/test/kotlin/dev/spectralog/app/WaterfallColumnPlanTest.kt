package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The waterfall now pushes frames through a cached 512-column bin plan
 * ([SpectrumColumnSampler]) instead of calling
 * [DisplayMap.normalizedLevel] for every column on every frame. These tests
 * pin the stored row bytes to the uncached mapping so alignment and history
 * behaviour stay bit-identical across FFT/band frames and map changes.
 */
class WaterfallColumnPlanTest {
    private val width = 512
    private val rows = 512
    private val sampleRate = 48_000
    private val fftSize = 4096
    private val referenceFloorDb = -160f

    private val defaultMap = DisplayMap(
        logScale = true,
        minHz = 20f,
        maxHz = 24_000f,
        topDb = 0f,
        bottomDb = -120f,
    )

    private fun fftFrame(timestampMs: Long, seed: Int = 0): SpectrumFrame {
        val bins = FloatArray(fftSize / 2 + 1) { i ->
            -130f + ((i * 17 + seed * 5) % 110)
        }
        val toneHz = 440f + seed * 37f
        bins[(toneHz * fftSize / sampleRate).roundToInt()] = -3f - seed
        return SpectrumFrame(sampleRate, fftSize, bins, timestampMs)
    }

    private fun bandFrame(timestampMs: Long, scale: Float = 1f, seed: Int = 0): SpectrumFrame {
        val freqs = FloatArray(180) { i ->
            (15.0 * 1.03.pow(i.toDouble()) * scale).toFloat()
        }
        val bins = FloatArray(freqs.size) { i -> -120f + ((i * 11 + seed * 3) % 95) }
        return SpectrumFrame(
            sampleRate = sampleRate,
            fftSize = 0,
            binsDb = bins,
            timestampMs = timestampMs,
            binFrequenciesHz = freqs,
        )
    }

    /** Row bytes the uncached DisplayMap path would store for [frame]. */
    private fun expectedRow(map: DisplayMap, frame: SpectrumFrame): ByteArray {
        val reference = map.copy(topDb = 0f, bottomDb = referenceFloorDb)
        return ByteArray(width) { i ->
            val level = reference.normalizedLevel(frame, i, width, referenceFloorDb)
            ((level * 254f).toInt().coerceIn(0, 254) + 1).toByte()
        }
    }

    private fun snapshotRow(history: WaterfallHistory): ByteArray {
        val out = ByteArray(width * rows)
        val snapshot = history.snapshot(5f, out)
        assertEquals(1, snapshot.shownRows)
        return out.copyOfRange(0, width)
    }

    private fun pushAndRead(map: DisplayMap, frame: SpectrumFrame): ByteArray {
        val history = WaterfallHistory()
        history.setDisplayMap(map)
        history.push(frame)
        return snapshotRow(history)
    }

    @Test
    fun fftFrameRowsMatchUncachedMappingAcrossMaps() {
        val maps = listOf(
            defaultMap,
            defaultMap.copy(logScale = false, minHz = 100f, maxHz = 8_000f),
            defaultMap.copy(minHz = 60f, maxHz = 12_000f, topDb = 20f, bottomDb = -40f),
            DisplayMap(logScale = true, minHz = 1f, maxHz = 24_000f),
        )
        for (map in maps) {
            for (seed in 0 until 3) {
                val frame = fftFrame(1_000L + seed * 25L, seed)
                assertArrayEquals("map=$map seed=$seed", expectedRow(map, frame), pushAndRead(map, frame))
            }
        }
    }

    @Test
    fun bandFrameRowsMatchUncachedMappingAcrossMaps() {
        val maps = listOf(
            defaultMap,
            defaultMap.copy(logScale = false, minHz = 200f, maxHz = 5_000f),
            defaultMap.copy(minHz = 40f, maxHz = 16_000f),
        )
        for (map in maps) {
            val frame = bandFrame(2_000L, seed = 2)
            assertArrayEquals("map=$map", expectedRow(map, frame), pushAndRead(map, frame))
        }
    }

    @Test
    fun changedBandFrequencyTableRebuildsTheColumnPlan() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        val first = bandFrame(1_000L, scale = 1f, seed = 0)
        val second = bandFrame(1_025L, scale = 1.01f, seed = 1)
        history.push(first)
        history.push(second)
        val out = ByteArray(width * rows)
        val snapshot = history.snapshot(5f, out)
        assertEquals(2, snapshot.shownRows)
        assertArrayEquals(
            "newest row uses the changed band centres",
            expectedRow(defaultMap, second),
            out.copyOfRange(0, width),
        )
        assertArrayEquals(
            "retained row keeps the bytes stored for the first frame",
            expectedRow(defaultMap, first),
            out.copyOfRange(width, 2 * width),
        )
    }

    @Test
    fun dbOnlyMapUpdatesKeepRowsAndPlanWhileFrequencyChangeInvalidates() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        val first = fftFrame(1_000L, seed = 1)
        history.push(first)
        val before = snapshotRow(history)

        // A new DisplayMap instance with the same frequency columns is a
        // dB-only update: history and stored bytes must survive.
        assertFalse(history.setDisplayMap(defaultMap.copy(topDb = 15f, bottomDb = -95f)))
        assertArrayEquals(before, snapshotRow(history))

        val second = fftFrame(1_025L, seed = 2)
        history.push(second)
        val out = ByteArray(width * rows)
        val snapshot = history.snapshot(5f, out)
        assertEquals(2, snapshot.shownRows)
        assertArrayEquals(expectedRow(defaultMap, second), out.copyOfRange(0, width))

        // A horizontal mapping change drops the old rows as before.
        val zoomed = defaultMap.copy(minHz = 100f, maxHz = 10_000f)
        assertTrue(history.setDisplayMap(zoomed))
        val fresh = fftFrame(1_050L, seed = 3)
        history.push(fresh)
        assertArrayEquals(expectedRow(zoomed, fresh), snapshotRow(history))
    }

    @Test
    fun earlyReturnFrameBelowMinHzStoresNoRowAndKeepsPlanIntact() {
        val history = WaterfallHistory()
        history.setDisplayMap(defaultMap)
        val tooLow = DisplayMap(logScale = true, minHz = 26_000f, maxHz = 48_000f)
        history.setDisplayMap(tooLow)
        val ordinary = fftFrame(1_000L, seed = 0)
        // sampleRate / 2 = 24 kHz < map.minHz: ignored.
        history.push(ordinary)
        val out = ByteArray(width * rows)
        assertEquals(0, history.snapshot(5f, out).shownRows)

        val lowMap = tooLow.copy(minHz = 20f, maxHz = 24_000f)
        history.setDisplayMap(lowMap)
        history.push(ordinary)
        assertArrayEquals(expectedRow(lowMap, ordinary), snapshotRow(history))
    }
}
