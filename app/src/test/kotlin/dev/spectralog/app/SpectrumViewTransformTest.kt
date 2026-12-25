package dev.spectralog.app

import dev.spectralog.core.dsp.DisplayMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrumViewTransformTest {
    private val maxHz = 24_000f

    private fun logMap() = DisplayMap(
        logScale = true,
        minHz = 20f,
        maxHz = maxHz,
        topDb = 0f,
        bottomDb = -120f,
    )

    @Test
    fun identityPreservesFrequencyAndLevelAtAnchor() {
        val map = logMap()
        val out = SpectrumView.transformMap(
            map = map,
            maxHzLimit = maxHz,
            scaleX = 1f,
            scaleY = 1f,
            fromX = 0.4f,
            fromY = 0.6f,
            toX = 0.4f,
            toY = 0.6f,
        )
        assertEquals(map.xToFrequency(0.4f), out.xToFrequency(0.4f), 0.5f)
        assertEquals(map.yToDb(0.6f), out.yToDb(0.6f), 0.05f)
    }

    @Test
    fun horizontalZoomKeepsAnchorFrequency() {
        val map = logMap()
        val out = SpectrumView.transformMap(
            map = map,
            maxHzLimit = maxHz,
            scaleX = 2f,
            scaleY = 1f,
            fromX = 0.5f,
            fromY = 0.5f,
            toX = 0.5f,
            toY = 0.5f,
        )
        assertEquals(map.xToFrequency(0.5f), out.xToFrequency(0.5f), 1f)
        assertTrue(out.maxHz / out.minHz < map.maxHz / map.minHz)
        assertTrue(out.minHz >= 10f)
        assertTrue(out.maxHz <= maxHz + 0.01f)
    }

    @Test
    fun verticalZoomKeepsAnchorLevel() {
        val map = logMap()
        val out = SpectrumView.transformMap(
            map = map,
            maxHzLimit = maxHz,
            scaleX = 1f,
            scaleY = 2f,
            fromX = 0.5f,
            fromY = 0.5f,
            toX = 0.5f,
            toY = 0.5f,
        )
        assertEquals(map.yToDb(0.5f), out.yToDb(0.5f), 0.1f)
        assertEquals(60f, out.topDb - out.bottomDb, 0.1f)
    }

    @Test
    fun transformClampsToDisplayLimits() {
        val map = DisplayMap(
            logScale = false,
            minHz = 100f,
            maxHz = maxHz,
            topDb = 0f,
            bottomDb = -120f,
        )
        val out = SpectrumView.transformMap(
            map = map,
            maxHzLimit = maxHz,
            scaleX = 100f,
            scaleY = 100f,
            fromX = 1f,
            fromY = 1f,
            toX = 1f,
            toY = 1f,
        )
        assertTrue(out.minHz >= 10f)
        assertTrue(out.maxHz <= maxHz + 0.01f)
        assertTrue(out.maxHz > out.minHz)
        assertTrue(out.topDb <= 20f + 0.01f)
        assertTrue(out.bottomDb >= -160f - 0.01f)
    }

    @Test
    fun repeatedExtremePinchStaysInsideDisplayLimits() {
        for (logScale in listOf(true, false)) {
            var map = DisplayMap(
                logScale = logScale,
                minHz = 20f,
                maxHz = maxHz,
                topDb = 0f,
                bottomDb = -120f,
            )
            repeat(500) {
                map = SpectrumView.transformMap(
                    map = map,
                    maxHzLimit = maxHz,
                    scaleX = 0.92f,
                    scaleY = 1f,
                    fromX = 0.9f,
                    fromY = 0.5f,
                    toX = 0.5f,
                    toY = 0.5f,
                )
                assertTrue(outBounds(map))
            }
        }
    }

    @Test
    fun linearZoomOutNearUpperEdgeStaysValid() {
        val map = DisplayMap(
            logScale = false,
            minHz = 100f,
            maxHz = maxHz,
            topDb = 0f,
            bottomDb = -120f,
        )
        val out = SpectrumView.transformMap(
            map = map,
            maxHzLimit = maxHz,
            scaleX = 0.92f,
            scaleY = 1f,
            fromX = 1f,
            fromY = 0.5f,
            toX = 1f,
            toY = 0.5f,
        )
        assertTrue(outBounds(out))
    }

    @Test
    fun invalidScaleDoesNotProduceInvalidMap() {
        val map = logMap()
        for (scale in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val out = SpectrumView.transformMap(
                map = map,
                maxHzLimit = maxHz,
                scaleX = scale,
                scaleY = scale,
                fromX = 0.5f,
                fromY = 0.5f,
                toX = 0.5f,
                toY = 0.5f,
            )
            assertTrue(outBounds(out))
        }
    }

    private fun outBounds(map: DisplayMap): Boolean =
        map.minHz >= 10f &&
            map.maxHz <= maxHz + 0.01f &&
            map.maxHz > map.minHz &&
            map.minHz.isFinite() &&
            map.maxHz.isFinite() &&
            map.topDb.isFinite() &&
            map.bottomDb.isFinite() &&
            map.topDb > map.bottomDb
}
