package dev.spectralog.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterfallPaletteTest {
    private fun legacyPalette(
        rgb: IntArray,
        backgroundColor: Int,
        topDb: Float,
        bottomDb: Float,
    ): ByteArray {
        val background = floatArrayOf(
            ((backgroundColor shr 16) and 0xFF) / 255f,
            ((backgroundColor shr 8) and 0xFF) / 255f,
            (backgroundColor and 0xFF) / 255f,
        )
        val out = ByteArray(WATERFALL_GL_PALETTE_BYTES)
        out[0] = (background[0] * 255f + 0.5f).toInt().toByte()
        out[1] = (background[1] * 255f + 0.5f).toInt().toByte()
        out[2] = (background[2] * 255f + 0.5f).toInt().toByte()
        for (i in 1 until 256) {
            val index = waterfallPaletteIndex(i, topDb, bottomDb)
            val offset = i * 3
            out[offset] = rgb[index * 3].toByte()
            out[offset + 1] = rgb[index * 3 + 1].toByte()
            out[offset + 2] = rgb[index * 3 + 2].toByte()
        }
        return out
    }

    private fun paletteBytes(buffer: ByteBuffer): ByteArray =
        ByteArray(WATERFALL_GL_PALETTE_BYTES) { buffer.get(it) }

    @Test
    fun fillRgbMatchesAllocatingRgbForEveryColormap() {
        val out = IntArray(256 * 3) { -1 }
        for (colormap in Colormap.all) {
            Palettes.fillRgb(colormap, out)
            assertArrayEquals("colormap $colormap", Palettes.rgb(colormap), out)
        }
        Palettes.fillRgb(Colormap.GRAY, out)
        for (i in 0 until 256) {
            assertEquals(i, out[i * 3])
            assertEquals(i, out[i * 3 + 1])
            assertEquals(i, out[i * 3 + 2])
        }
    }

    @Test
    fun glPaletteMatchesLegacyLayoutForEveryColormap() {
        val background = 0xFF0B0E14.toInt()
        val ranges = listOf(0f to -120f, -40f to -100f, -10f to -160f, 5f to -5f)
        val buffer = ByteBuffer.allocateDirect(WATERFALL_GL_PALETTE_BYTES)
            .order(ByteOrder.nativeOrder())
        val rgb = IntArray(256 * 3)
        for (colormap in Colormap.all) {
            Palettes.fillRgb(colormap, rgb)
            for ((topDb, bottomDb) in ranges) {
                fillWaterfallGlPalette(buffer, rgb, background, topDb, bottomDb)
                assertArrayEquals(
                    "colormap $colormap range $topDb..$bottomDb",
                    legacyPalette(rgb, background, topDb, bottomDb),
                    paletteBytes(buffer),
                )
            }
        }
    }

    @Test
    fun glPaletteLeavesBufferPositionAndOverwritesEverything() {
        val buffer = ByteBuffer.allocateDirect(WATERFALL_GL_PALETTE_BYTES)
            .order(ByteOrder.nativeOrder())
        val rgb = IntArray(256 * 3)
        Palettes.fillRgb(Colormap.ROSEUS, rgb)
        fillWaterfallGlPalette(buffer, rgb, 0xFF0B0E14.toInt(), 0f, -120f)
        buffer.position(7)
        Palettes.fillRgb(Colormap.VIRIDIS, rgb)
        fillWaterfallGlPalette(buffer, rgb, 0xFF112233.toInt(), -30f, -90f)
        assertEquals(7, buffer.position())
        assertArrayEquals(
            legacyPalette(rgb, 0xFF112233.toInt(), -30f, -90f),
            paletteBytes(buffer),
        )
    }

    @Test
    fun glPaletteBackgroundBytesMatchFloatDerivedBytesForEveryChannel() {
        val buffer = ByteBuffer.allocateDirect(WATERFALL_GL_PALETTE_BYTES)
            .order(ByteOrder.nativeOrder())
        val rgb = IntArray(256 * 3)
        Palettes.fillRgb(Colormap.ROSEUS, rgb)
        for (channel in 0 until 256) {
            val background = (channel shl 16) or (channel shl 8) or channel
            fillWaterfallGlPalette(buffer, rgb, background, 0f, -120f)
            val bytes = paletteBytes(buffer)
            assertEquals(channel.toByte(), bytes[0])
            assertEquals(channel.toByte(), bytes[1])
            assertEquals(channel.toByte(), bytes[2])
        }
    }

    @Test
    fun paletteRemapsRawLevelsForViewRange() {
        val buffer = ByteBuffer.allocateDirect(WATERFALL_GL_PALETTE_BYTES)
            .order(ByteOrder.nativeOrder())
        val rgb = IntArray(256 * 3)
        Palettes.fillRgb(Colormap.ROSEUS, rgb)
        fillWaterfallGlPalette(buffer, rgb, 0xFF0B0E14.toInt(), 0f, -120f)
        val first = paletteBytes(buffer)
        // Raw levels are mapped through the view dB range, not a difference scale.
        val topIndex = waterfallPaletteIndex(255, 0f, -120f)
        assertEquals(rgb[topIndex * 3].toByte(), first[255 * 3])
        fillWaterfallGlPalette(buffer, rgb, 0xFF0B0E14.toInt(), -10f, -90f)
        val second = paletteBytes(buffer)
        assertFalse(first.contentEquals(second))
        val highIndex = waterfallPaletteIndex(255, -10f, -90f)
        assertEquals(rgb[highIndex * 3].toByte(), second[255 * 3])
        assertEquals(WATERFALL_GL_PALETTE_BYTES, 256 * 3)
    }

    @Test
    fun paletteStateMarksDirtyOnlyWhenInputsChange() {
        val state = WaterfallGlPaletteState()
        assertTrue("initial palette must upload", state.takeDirty())
        assertFalse(state.takeDirty())

        assertFalse(state.setPalette(state.colormap))
        assertFalse("unchanged colormap must not upload", state.takeDirty())

        assertTrue(state.setPalette(Colormap.VIRIDIS))
        assertTrue("colormap change must upload", state.takeDirty())
        assertFalse(state.takeDirty())

        assertFalse(state.setLevelRange(state.topDb, state.bottomDb))
        assertFalse("unchanged dB range must not upload", state.takeDirty())

        assertTrue(state.setLevelRange(-10f, -140f))
        assertTrue("dB range change must upload", state.takeDirty())
        assertFalse(state.takeDirty())

        assertFalse(state.setBackground(state.backgroundColor))
        assertFalse("unchanged background must not upload", state.takeDirty())

        assertTrue(state.setBackground(0xFF112233.toInt()))
        assertTrue("background change must upload", state.takeDirty())
        assertFalse(state.takeDirty())

        state.invalidate()
        assertTrue("recreated context must upload the palette", state.takeDirty())
        assertFalse(state.takeDirty())
    }
}
