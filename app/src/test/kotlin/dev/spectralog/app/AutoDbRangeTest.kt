package dev.spectralog.app

import dev.spectralog.core.dsp.SpectrumFrame
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoDbRangeTest {
    private fun frame(vararg bins: Float): SpectrumFrame =
        SpectrumFrame(sampleRate = 48000, fftSize = 1024, binsDb = bins, timestampMs = 0L)

    @Test
    fun firstFrameFitsPeakAndFloorWithMargin() {
        val auto = AutoDbRange()
        val range = auto.update(frame(-100f, -40f, -70f))
        assertEquals(-34f, range.topDb, 0.001f)
        assertEquals(-106f, range.bottomDb, 0.001f)
    }

    @Test
    fun enforcesMinimumAndMaximumSpan() {
        val narrow = AutoDbRange().update(frame(-50f, -40f))
        assertEquals(45f, narrow.topDb - narrow.bottomDb, 0.001f)
        assertEquals(-34f, narrow.topDb, 0.001f)

        val wide = AutoDbRange().update(frame(-150f, 0f))
        assertEquals(120f, wide.topDb - wide.bottomDb, 0.001f)
        assertEquals(0f, wide.topDb, 0.001f)
        assertEquals(-120f, wide.bottomDb, 0.001f)
    }

    @Test
    fun subsequentFramesSmoothTowardTarget() {
        val auto = AutoDbRange()
        auto.update(frame(-100f, -40f))
        val range = auto.update(frame(-80f, -20f))
        assertEquals(-29f, range.topDb, 0.001f)
        assertEquals(-101f, range.bottomDb, 0.001f)
    }

    @Test
    fun ignoresNonFiniteBinsAndHandlesSilence() {
        val auto = AutoDbRange()
        val range = auto.update(frame(Float.NaN, Float.NEGATIVE_INFINITY))
        assertEquals(DbRange(AutoDbRange.DEFAULT_TOP_DB, AutoDbRange.DEFAULT_BOTTOM_DB), range)
    }

    @Test
    fun resetRestartsSmoothing() {
        val auto = AutoDbRange()
        auto.update(frame(-100f, -40f))
        auto.update(frame(-80f, -20f))
        auto.reset()
        val range = auto.update(frame(-80f, -20f))
        assertEquals(-14f, range.topDb, 0.001f)
        assertEquals(-86f, range.bottomDb, 0.001f)
    }
}
