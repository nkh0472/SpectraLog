package dev.spectralog.app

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
    fun rgb(colormap: Int): IntArray {
        val table = when (colormap) {
            Colormap.VIRIDIS -> ColormapData.viridis
            Colormap.MAGMA -> ColormapData.magma
            Colormap.INFERNO -> ColormapData.inferno
            Colormap.PLASMA -> ColormapData.plasma
            Colormap.ROSEUS_REVERSED -> ColormapData.roseusReversed
            Colormap.GRAY -> IntArray(256) { i -> (i shl 16) or (i shl 8) or i }
            else -> ColormapData.roseus
        }
        val out = IntArray(256 * 3)
        for (i in 0 until 256) {
            out[i * 3] = (table[i] shr 16) and 0xff
            out[i * 3 + 1] = (table[i] shr 8) and 0xff
            out[i * 3 + 2] = table[i] and 0xff
        }
        return out
    }

    fun argb(colormap: Int): IntArray {
        val rgb = rgb(colormap)
        return IntArray(256) { i ->
            (0xff shl 24) or (rgb[i * 3] shl 16) or (rgb[i * 3 + 1] shl 8) or rgb[i * 3 + 2]
        }
    }
}
