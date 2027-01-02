package dev.spectralog.app

import com.sun.management.ThreadMXBean
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.DisplayMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory

class SpectrumGridCacheDrawTest {
    private val measure = TextMeasurer { text -> text.length * 6f }

    @Test
    fun gridSegmentsMatchTheCachedTickPositions() {
        val cache = SpectrumGridCache()
        cache.measureText = measure
        val w = 640
        val h = 320
        cache.update(DisplayMap(), w, h, 2f, 10f, 3f)
        assertEquals(cache.horizontalYs.size * SpectrumGridCache.SEGMENT_STRIDE, cache.horizontalSegments.size)
        for (i in cache.horizontalYs.indices) {
            val o = i * SpectrumGridCache.SEGMENT_STRIDE
            assertEquals(0f, cache.horizontalSegments[o], 0f)
            assertEquals(cache.horizontalYs[i], cache.horizontalSegments[o + 1], 0f)
            assertEquals(w.toFloat(), cache.horizontalSegments[o + 2], 0f)
            assertEquals(cache.horizontalYs[i], cache.horizontalSegments[o + 3], 0f)
        }
        assertEquals(cache.verticalXs.size * SpectrumGridCache.SEGMENT_STRIDE, cache.verticalSegments.size)
        for (i in cache.verticalXs.indices) {
            val o = i * SpectrumGridCache.SEGMENT_STRIDE
            assertEquals(cache.verticalXs[i], cache.verticalSegments[o], 0f)
            assertEquals(0f, cache.verticalSegments[o + 1], 0f)
            assertEquals(cache.verticalXs[i], cache.verticalSegments[o + 2], 0f)
            assertEquals(h.toFloat(), cache.verticalSegments[o + 3], 0f)
        }
        assertFalse(cache.hasSubLabels)
    }

    @Test
    fun dbRangeChangeReusesGeometryAndLabelStrings() {
        val cache = SpectrumGridCache()
        cache.measureText = measure
        val mapA = DisplayMap(minHz = 20f, maxHz = 24000f, topDb = 0f, bottomDb = -120f)
        cache.update(mapA, 640, 480, 2f, 10f, 3f)
        val horizontalYs = cache.horizontalYs
        val horizontalSegments = cache.horizontalSegments
        val dbTexts = cache.dbLabelTexts
        val verticalXs = cache.verticalXs
        val verticalSegments = cache.verticalSegments
        val axisTexts = cache.axisLabelTexts
        val axisSubTexts = cache.axisSubLabelTexts
        val axisXs = cache.axisLabelXs
        val labelIndex = axisTexts.indexOfFirst { it.isNotEmpty() }
        assertTrue(labelIndex >= 0)
        val axisLabelBefore = axisTexts[labelIndex]
        val dbLabel = dbTexts.first { it.isNotEmpty() }
        val obstacleLefts = cache.obstacleLefts
        val yBefore = cache.horizontalYs[0]
        assertTrue(cache.obstacleCount > 0)

        // Same tick count and labels, different vertical positions.
        val mapB = mapA.copy(bottomDb = -121f)
        cache.update(mapB, 640, 480, 2f, 10f, 3f)
        assertSame(horizontalYs, cache.horizontalYs)
        assertSame(horizontalSegments, cache.horizontalSegments)
        assertSame(dbTexts, cache.dbLabelTexts)
        assertSame(verticalXs, cache.verticalXs)
        assertSame(verticalSegments, cache.verticalSegments)
        assertSame(axisTexts, cache.axisLabelTexts)
        assertSame(axisSubTexts, cache.axisSubLabelTexts)
        assertSame(axisXs, cache.axisLabelXs)
        assertSame(axisLabelBefore, cache.axisLabelTexts[labelIndex])
        assertSame(dbLabel, cache.dbLabelTexts.first { it.isNotEmpty() })
        assertSame(obstacleLefts, cache.obstacleLefts)
        // Positions were recomputed for the new dB span.
        assertTrue("dB tick y must follow the new range", cache.horizontalYs[0] != yBefore)

        // A frequency-axis change that keeps every tick in range reuses the
        // same-capacity arrays while recomputing the x positions.
        val mapC = mapB.copy(minHz = 15f)
        cache.update(mapC, 640, 480, 2f, 10f, 3f)
        assertSame(verticalXs, cache.verticalXs)
        assertEquals(cache.verticalXs.size * SpectrumGridCache.SEGMENT_STRIDE, cache.verticalSegments.size)
    }

    @Test
    fun constantQReportsSubLabelsAndCachesTicksAcrossRebuilds() {
        val cache = SpectrumGridCache()
        cache.measureText = measure
        val map = DisplayMap(minHz = 20f, maxHz = 24000f)
        cache.update(map, 800, 300, 2f, 10f, 3f, AnalysisMode.CQT, 440f)
        assertTrue(cache.hasSubLabels)
        val label440 = cache.axisLabelTexts.first { it.isNotEmpty() }
        val sub440 = cache.axisSubLabelTexts.first { it.isNotEmpty() }

        cache.update(map.copy(bottomDb = -90f), 800, 300, 2f, 10f, 3f, AnalysisMode.CQT, 440f)
        assertSame(label440, cache.axisLabelTexts.first { it.isNotEmpty() })
        assertSame(sub440, cache.axisSubLabelTexts.first { it.isNotEmpty() })

        // A4 changes relabel the note ticks; the cache must not keep stale text.
        cache.update(map, 800, 300, 2f, 10f, 3f, AnalysisMode.CQT, 442f)
        val label442 = cache.axisLabelTexts.first { it.isNotEmpty() }
        assertTrue(label440 != label442 || sub440 != cache.axisSubLabelTexts.first { it.isNotEmpty() })

        cache.update(map, 800, 300, 2f, 10f, 3f, AnalysisMode.THIRD_OCTAVE)
        assertFalse(cache.hasSubLabels)
        assertTrue(cache.axisSubLabelTexts.all { it.isEmpty() })
        cache.update(map, 800, 300, 2f, 10f, 3f, AnalysisMode.FFT)
        assertFalse(cache.hasSubLabels)
    }

    @Test
    fun warmDbRangeRebuildsAllocateNoGeometry() {
        val cache = SpectrumGridCache()
        cache.measureText = measure
        val maps = Array(10) { i ->
            DisplayMap(minHz = 20f, maxHz = 24000f, topDb = 0f, bottomDb = -119f + i * 2f)
        }
        // Warm up long enough for JIT compilation to finish before counting.
        for (i in 0 until 5000) {
            cache.update(maps[i % maps.size], 640, 480, 2f, 10f, 3f)
        }
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val iterations = 5000
        val before = bean.currentThreadAllocatedBytes
        for (i in 0 until iterations) {
            cache.update(maps[i % maps.size], 640, 480, 2f, 10f, 3f)
        }
        val after = bean.currentThreadAllocatedBytes
        val perUpdate = (after - before).toDouble() / iterations
        println("dB-range rebuild allocation after warm-up: $perUpdate bytes/update")
        assertTrue("warm dB-range rebuilds allocated $perUpdate bytes/update", perUpdate < 128.0)
    }
}
