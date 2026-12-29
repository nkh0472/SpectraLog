package dev.spectralog.app

import kotlin.math.roundToInt

object Colormap {
    const val VIRIDIS = 0
    const val MAGMA = 1
    const val INFERNO = 2
    const val PLASMA = 3
    const val ROSEUS = 4
    const val ROSEUS_REVERSED = 5
    const val GRAY = 6
    val all: IntArray = intArrayOf(VIRIDIS, MAGMA, INFERNO, PLASMA, ROSEUS, ROSEUS_REVERSED, GRAY)
}

/**
 * Level -> colour mappings for the waterfall. Viridis, Magma, Inferno and
 * Plasma are the perceptually uniform mpl-colormaps tables; Roseus and its
 * reverse come from the Roseus colormap family.
 */
object Palettes {
    /** Fills [out] (at least 256 * 3 entries) with the colormap's RGB bytes. */
    fun fillRgb(colormap: Int, out: IntArray) {
        if (colormap == Colormap.GRAY) {
            for (i in 0 until 256) {
                out[i * 3] = i
                out[i * 3 + 1] = i
                out[i * 3 + 2] = i
            }
            return
        }
        val table = when (colormap) {
            Colormap.VIRIDIS -> ColormapData.viridis
            Colormap.MAGMA -> ColormapData.magma
            Colormap.INFERNO -> ColormapData.inferno
            Colormap.PLASMA -> ColormapData.plasma
            Colormap.ROSEUS_REVERSED -> ColormapData.roseusReversed
            else -> ColormapData.roseus
        }
        for (i in 0 until 256) {
            out[i * 3] = (table[i] shr 16) and 0xff
            out[i * 3 + 1] = (table[i] shr 8) and 0xff
            out[i * 3 + 2] = table[i] and 0xff
        }
    }

    fun rgb(colormap: Int): IntArray {
        val out = IntArray(256 * 3)
        fillRgb(colormap, out)
        return out
    }

    fun argb(colormap: Int): IntArray {
        val rgb = rgb(colormap)
        return IntArray(256) { i ->
            (0xff shl 24) or (rgb[i * 3] shl 16) or (rgb[i * 3 + 1] shl 8) or rgb[i * 3 + 2]
        }
    }

    /**
     * Palette index the waterfall uses for [db] within the visible range, so
     * axis labels can reuse exactly the colour of the matching waterfall level.
     */
    fun waterfallColorIndex(db: Float, topDb: Float, bottomDb: Float): Int {
        val span = (topDb - bottomDb).coerceAtLeast(1f)
        val t = ((db - bottomDb) / span).coerceIn(0f, 1f)
        return (t * 255f).roundToInt().coerceIn(0, 255)
    }
}
