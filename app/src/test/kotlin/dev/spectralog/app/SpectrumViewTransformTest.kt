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
}
