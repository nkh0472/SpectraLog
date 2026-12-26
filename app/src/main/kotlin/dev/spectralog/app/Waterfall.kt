package dev.spectralog.app

import dev.spectralog.R

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.View
import dev.spectralog.core.dsp.DisplayMap
import dev.spectralog.core.dsp.SpectralBackground
import dev.spectralog.core.dsp.SpectrumFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Common sink for the waterfall implementations. */
interface WaterfallSink {
    var colormap: Int

    /** Visible history duration in seconds (independent of the view height). */
    var timeSpanSeconds: Float

    /** Analysis hop length; the finest time bucket in the history pyramid. */
    var intervalMs: Int
    /**
     * Updates the display mapping. Returns true when obsolete history rows
     * were discarded because the horizontal frequency mapping changed.
     */
    fun setDisplayMap(map: DisplayMap): Boolean
    fun setBackgroundSubtraction(enabled: Boolean)
    fun pushFrame(frame: SpectrumFrame)
    fun clear()
    fun onHostPause() {}
    fun onHostResume() {}
}

private const val WF_WIDTH = 512
private const val WF_ROWS = 512
private const val REFERENCE_TOP_DB = 0f
private const val REFERENCE_BOTTOM_DB = -160f
private const val DIFF_TOP_DB = 30f
private const val DIFF_BOTTOM_DB = -30f
private const val WATERFALL_FREQUENCY_EPSILON_HZ = 0.01f
internal const val WATERFALL_GL_PALETTE_BYTES = 256 * 2 * 3

/**
 * History bytes store a fixed 0..-160 dB reference scale so changing the
 * visible colour range only remaps the palette and never rewrites old rows.
 */
private fun waterfallStoredDb(byte: Int): Float =
    REFERENCE_BOTTOM_DB + (byte - 0.5f) / 255f * (REFERENCE_TOP_DB - REFERENCE_BOTTOM_DB)

internal fun waterfallPaletteIndex(byte: Int, topDb: Float, bottomDb: Float): Int {
    val span = (topDb - bottomDb).coerceAtLeast(1f)
    val t = ((waterfallStoredDb(byte) - bottomDb) / span).coerceIn(0f, 1f)
    return (t * 255f).roundToInt().coerceIn(0, 255)
}

internal fun waterfallDifferencePaletteIndex(diffDb: Float): Int {
    val span = (DIFF_TOP_DB - DIFF_BOTTOM_DB).coerceAtLeast(1f)
    val t = ((diffDb - DIFF_BOTTOM_DB) / span).coerceIn(0f, 1f)
    return (t * 255f).roundToInt().coerceIn(0, 255)
}

internal fun waterfallDifferenceStoredByte(diffDb: Float): Byte {
    val t = ((diffDb - DIFF_BOTTOM_DB) / (DIFF_TOP_DB - DIFF_BOTTOM_DB)).coerceIn(0f, 1f)
    return ((t * 254f).toInt().coerceIn(0, 254) + 1).toByte()
}

internal data class WaterfallSnapshot(val shownRows: Int, val visibleRows: Int)

/**
 * Inputs of the GL waterfall palette texture. The renderer guards every access
 * with a lock on this instance so the GL thread can snapshot a consistent set
 * of inputs without touching the setters' state.
 */
internal class WaterfallGlPaletteState {
    var colormap: Int = Colormap.ROSEUS
        private set
    var topDb: Float = 0f
        private set
    var bottomDb: Float = -120f
        private set
    var backgroundColor: Int = 0xFF0B0E14.toInt()
        private set
    private var dirty = true

    fun setPalette(model: Int): Boolean {
        if (colormap == model) return false
        colormap = model
        dirty = true
        return true
    }

    fun setLevelRange(top: Float, bottom: Float): Boolean {
        if (topDb == top && bottomDb == bottom) return false
        topDb = top
        bottomDb = bottom
        dirty = true
        return true
    }

    fun setBackground(color: Int): Boolean {
        if (backgroundColor == color) return false
        backgroundColor = color
        dirty = true
        return true
    }

    /** Clears and returns the dirty flag: true means the palette needs an upload. */
    fun takeDirty(): Boolean {
        val upload = dirty
        dirty = false
        return upload
    }

    /** Forces the next frame to upload the palette, e.g. after EGL context recreation. */
    fun invalidate() {
        dirty = true
    }
}

/**
 * Fills [out] with the two-row RGB palette texture used by [WaterfallGlView].
 * Row 0 is the base colormap for background-difference bytes; row 1 is remapped
 * to the view dB range for raw level bytes. Index 0 of both rows is the
 * background colour. Writes absolute positions and leaves the position untouched.
 */
internal fun fillWaterfallGlPalette(
    out: ByteBuffer,
    rgb: IntArray,
    backgroundColor: Int,
    topDb: Float,
    bottomDb: Float,
) {
    val red = ((backgroundColor shr 16) and 0xFF).toByte()
    val green = ((backgroundColor shr 8) and 0xFF).toByte()
    val blue = (backgroundColor and 0xFF).toByte()
    for (row in 0 until 2) {
        val rowStart = row * 256 * 3
        out.put(rowStart, red)
        out.put(rowStart + 1, green)
        out.put(rowStart + 2, blue)
        for (i in 1 until 256) {
            val index = if (row == 0) i else waterfallPaletteIndex(i, topDb, bottomDb)
            val offset = rowStart + i * 3
            out.put(offset, rgb[index * 3].toByte())
            out.put(offset + 1, rgb[index * 3 + 1].toByte())
            out.put(offset + 2, rgb[index * 3 + 2].toByte())
        }
    }
}

/**
 * True when [next] changes the horizontal frequency mapping that decides which
 * frequency each waterfall column represents. Vertical dB limits and palette
 * choices never affect the stored rows.
 */
internal fun waterfallFrequencyMappingChanged(previous: DisplayMap, next: DisplayMap): Boolean =
    previous.logScale != next.logScale ||
        abs(previous.minHz - next.minHz) > WATERFALL_FREQUENCY_EPSILON_HZ ||
        abs(previous.maxHz - next.maxHz) > WATERFALL_FREQUENCY_EPSILON_HZ

/**
 * Coalesces the "history cleared" notice while a continuous pinch or pan emits
 * many horizontal mapping updates: at most one notice per [minIntervalMs].
 */
internal class WaterfallHistoryNoticeGate(private val minIntervalMs: Long = 2000L) {
    private var lastShownMs = -1L

    fun shouldShow(nowMs: Long): Boolean {
        if (lastShownMs >= 0L && nowMs - lastShownMs < minIntervalMs) return false
        lastShownMs = nowMs
        return true
    }
}

/**
 * Bounded time pyramid for the waterfall. Every level is a ring of 512 rows;
 * level L aggregates frames into buckets of `intervalMs << L` milliseconds by
 * taking the per-column maximum. Rendering a different history duration only
 * selects another level/row count, so changing the time span never clears data
 * and memory stays at ~3 MiB regardless of capture length.
 */
internal class WaterfallHistory {
    private class Level(
        val bucketMs: Long,
        val rows: Array<ByteArray> = Array(WF_ROWS) { ByteArray(WF_WIDTH) },
    ) {
        var head = 0
        var filled = 0
        var currentIdx = -1L
        val pending = ByteArray(WF_WIDTH)
    }

    private var baseIntervalMs = 25
    private var levels = buildLevels(baseIntervalMs)
    private var referenceMap = DisplayMap(topDb = REFERENCE_TOP_DB, bottomDb = REFERENCE_BOTTOM_DB)
    private val backgroundEstimator = SpectralBackground(WF_WIDTH)
    private val observedLevels = FloatArray(WF_WIDTH)
    private val row = ByteArray(WF_WIDTH)
    private var backgroundCache: FloatArray? = null
    private var backgroundObservations = 0
    private var backgroundResetPending = false

    private fun buildLevels(baseMs: Int): Array<Level> =
        Array(LEVELS) { index -> Level(baseMs.toLong() shl index) }

    @Synchronized
    fun setInterval(intervalMs: Int) {
        val clean = intervalMs.coerceIn(1, 500)
        if (clean == baseIntervalMs) return
        baseIntervalMs = clean
        levels = buildLevels(clean)
    }

    /**
     * Updates the mapping. Stored rows encode columns under the old horizontal
     * frequency mapping, so they cannot be reinterpreted under a new one; those
     * rows are dropped in O(levels) without zeroing the row storage. The
     * background estimator is reset lazily on the next frame so a continuous
     * gesture emitting many map updates per frame only clears it once.
     *
     * @return true when rows were actually discarded (there was history to
     *   invalidate), false for dB-only updates or an already-empty history.
     */
    @Synchronized
    fun setDisplayMap(map: DisplayMap): Boolean {
        val next = map.copy(topDb = REFERENCE_TOP_DB, bottomDb = REFERENCE_BOTTOM_DB)
        if (waterfallFrequencyMappingChanged(referenceMap, next)) {
            var invalidated = false
            for (level in levels) {
                if (level.filled > 0) invalidated = true
                level.head = 0
                level.filled = 0
                level.currentIdx = -1L
            }
            // Rows stay in the ring buffers but filled = 0 hides them; the next
            // push overwrites the head row before any snapshot can read it.
            backgroundResetPending = true
            backgroundCache = null
            backgroundObservations = 0
            referenceMap = next
            return invalidated
        }
        referenceMap = next
        return false
    }

    @Synchronized
    fun clear() {
        for (level in levels) {
            level.head = 0
            level.filled = 0
            level.currentIdx = -1L
            level.pending.fill(0)
        }
        backgroundEstimator.reset()
        backgroundCache = null
        backgroundObservations = 0
        backgroundResetPending = false
    }

    @Synchronized
    fun push(frame: SpectrumFrame) {
        val map = referenceMap
        if (frame.sampleRate / 2f < map.minHz) return
        if (backgroundResetPending) {
            backgroundEstimator.reset()
            backgroundResetPending = false
        }
        for (i in 0 until WF_WIDTH) {
            val rawDb = map.dbForColumn(frame, i, WF_WIDTH)
            observedLevels[i] = if (rawDb.isFinite()) rawDb else Float.NaN
            val level = map.normalizedLevel(frame, i, WF_WIDTH, REFERENCE_BOTTOM_DB)
            // 0 is reserved for "no data" so gaps stay the background colour
            // while real samples use the full 1..255 range.
            row[i] = ((level * 254f).toInt().coerceIn(0, 254) + 1).toByte()
        }
        backgroundEstimator.observe(observedLevels)
        backgroundObservations++
        if (backgroundObservations >= BACKGROUND_UPDATE_EVERY) {
            backgroundCache = backgroundEstimator.backgroundDb()
            backgroundObservations = 0
        }
        val ts = frame.timestampMs.coerceAtLeast(0L)
        for (level in levels) {
            val idx = ts / level.bucketMs
            if (level.currentIdx < 0L || idx < level.currentIdx) {
                resetLevel(level, idx)
                level.pending.fill(0)
                maxInto(level.pending, row)
                System.arraycopy(level.pending, 0, level.rows[level.head], 0, WF_WIDTH)
            } else if (idx == level.currentIdx) {
                maxInto(level.pending, row)
                System.arraycopy(level.pending, 0, level.rows[level.head], 0, WF_WIDTH)
            } else {
                val steps = (idx - level.currentIdx).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                if (steps >= WF_ROWS) {
                    resetLevel(level, idx)
                } else {
                    repeat(steps) {
                        level.head = (level.head + 1) % WF_ROWS
                        level.filled = (level.filled + 1).coerceAtMost(WF_ROWS)
                        level.rows[level.head].fill(0)
                    }
                }
                level.currentIdx = idx
                level.pending.fill(0)
                maxInto(level.pending, row)
                System.arraycopy(level.pending, 0, level.rows[level.head], 0, WF_WIDTH)
            }
        }
    }

    @Synchronized
    fun copyBackground(out: FloatArray): Boolean {
        val cache = backgroundCache ?: return false
        val count = minOf(cache.size, out.size)
        System.arraycopy(cache, 0, out, 0, count)
        return true
    }

    private fun resetLevel(level: Level, idx: Long) {
        level.head = 0
        level.filled = 1
        level.currentIdx = idx
        level.rows[0].fill(0)
        level.pending.fill(0)
    }

    private fun maxInto(dst: ByteArray, src: ByteArray) {
        for (i in 0 until WF_WIDTH) {
            if ((src[i].toInt() and 0xFF) > (dst[i].toInt() and 0xFF)) dst[i] = src[i]
        }
    }

    /**
     * Copies the newest [rowsToDraw] rows into [out] (display order: row 0 is
     * the newest and therefore the top of the waterfall) and returns how many
     * valid rows were written. [out] must hold at least WF_ROWS * WF_WIDTH bytes.
     */
    @Synchronized
    fun snapshot(timeSpanSeconds: Float, out: ByteArray): WaterfallSnapshot {
        val spanMs = (timeSpanSeconds.coerceIn(5f, 3600f) * 1000f).toLong().coerceAtLeast(1L)
        var chosen = LEVELS - 1
        for (i in 0 until LEVELS) {
            if (levels[i].bucketMs * WF_ROWS >= spanMs) {
                chosen = i
                break
            }
        }
        val level = levels[chosen]
        val rowsToDraw = ceil(spanMs.toDouble() / level.bucketMs.toDouble())
            .toInt().coerceIn(1, WF_ROWS)
        val shown = minOf(rowsToDraw, level.filled)
        for (r in 0 until shown) {
            val src = level.rows[(level.head - r + WF_ROWS) % WF_ROWS]
            System.arraycopy(src, 0, out, r * WF_WIDTH, WF_WIDTH)
        }
        // A just-started capture has fewer rows than the full time span: draw
        // only the top shown/visible portion of the view instead of stretching
        // partial history to the full height.
        return WaterfallSnapshot(shown, rowsToDraw)
    }

    private companion object {
        const val LEVELS = 12
        const val BACKGROUND_UPDATE_EVERY = 16
    }
}

/**
 * CPU/Canvas waterfall fallback. The history bytes are converted with the
 * current palette into a bitmap each frame; newest data is at the top.
 */
class WaterfallCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs), WaterfallSink {
    override var colormap: Int = Colormap.ROSEUS
        set(value) {
            if (field != value) {
                field = value
                palette = Palettes.argb(value)
                paletteDirty = true
            }
            invalidate()
        }
    private var palette = Palettes.argb(Colormap.ROSEUS)
    private var mappedPalette = IntArray(256)
    private var paletteDirty = true
    private var colorTopDb = 0f
    private var colorBottomDb = -120f
    private var subtractBackground = false
    private val background = FloatArray(WF_WIDTH)
    private val history = WaterfallHistory()
    private val bytes = ByteArray(WF_WIDTH * WF_ROWS)
    private val pixels = IntArray(WF_WIDTH * WF_ROWS)
    private val ring = Bitmap.createBitmap(WF_WIDTH, WF_ROWS, Bitmap.Config.ARGB_8888)
    private val paint = Paint().apply { isFilterBitmap = false }
    private val src = Rect()
    private val dst = Rect()
    private val backgroundColor = context.getColor(R.color.waterfall_bg)

    override var timeSpanSeconds: Float = 30f
        set(value) {
            field = value.coerceIn(5f, 3600f)
            invalidate()
        }

    override var intervalMs: Int = 25
        set(value) {
            field = value.coerceIn(1, 500)
            history.setInterval(field)
        }

    init {
        contentDescription = context.getString(R.string.waterfall_label)
    }

    override fun setDisplayMap(map: DisplayMap): Boolean {
        val invalidated = history.setDisplayMap(map)
        if (colorTopDb != map.topDb || colorBottomDb != map.bottomDb) {
            colorTopDb = map.topDb
            colorBottomDb = map.bottomDb
            paletteDirty = true
        }
        invalidate()
        return invalidated
    }

    override fun setBackgroundSubtraction(enabled: Boolean) {
        if (subtractBackground != enabled) {
            subtractBackground = enabled
            invalidate()
        }
    }

    override fun pushFrame(frame: SpectrumFrame) {
        history.push(frame)
        invalidate()
    }

    override fun clear() {
        history.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        canvas.drawColor(backgroundColor)
        val snapshot = history.snapshot(timeSpanSeconds, bytes)
        val shown = snapshot.shownRows
        if (shown <= 0) return
        if (paletteDirty) {
            mappedPalette[0] = backgroundColor
            for (level in 1 until 256) {
                mappedPalette[level] = palette[waterfallPaletteIndex(level, colorTopDb, colorBottomDb)]
            }
            paletteDirty = false
        }
        val useBackground = subtractBackground && history.copyBackground(background)
        for (row in 0 until shown) {
            val base = row * WF_WIDTH
            for (col in 0 until WF_WIDTH) {
                val level = bytes[base + col].toInt() and 0xFF
                pixels[base + col] = when {
                    level == 0 -> backgroundColor
                    useBackground && background[col].isFinite() -> palette[
                        waterfallDifferencePaletteIndex(
                            waterfallStoredDb(level) - background[col],
                        )
                    ]
                    else -> mappedPalette[level]
                }
            }
        }
        ring.setPixels(pixels, 0, WF_WIDTH, 0, 0, WF_WIDTH, shown)
        src.set(0, 0, WF_WIDTH, shown)
        val drawHeight = (h * shown / snapshot.visibleRows.coerceAtLeast(1)).coerceAtLeast(1)
        dst.set(0, 0, w, drawHeight)
        canvas.drawBitmap(ring, src, dst, paint)
    }
}

/**
 * GLES 2.0 waterfall: a 512x512 LUMINANCE texture is refreshed from the shared
 * history and coloured through a 256-entry palette texture. Requires OpenGL ES 2.0.
 */
class WaterfallGlView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs), WaterfallSink {
    private val history = WaterfallHistory()
    private val renderer = Renderer(history)

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        renderer.setBackground(context.getColor(R.color.waterfall_bg))
    }

    override var colormap: Int = Colormap.ROSEUS
        set(value) {
            field = value
            renderer.setPalette(value)
            requestRender()
        }

    override var timeSpanSeconds: Float = 30f
        set(value) {
            field = value.coerceIn(5f, 3600f)
            renderer.timeSpanSeconds = field
            requestRender()
        }

    override var intervalMs: Int = 25
        set(value) {
            field = value.coerceIn(1, 500)
            history.setInterval(field)
            requestRender()
        }

    override fun setDisplayMap(map: DisplayMap): Boolean {
        val invalidated = history.setDisplayMap(map)
        renderer.setLevelRange(map.topDb, map.bottomDb)
        requestRender()
        return invalidated
    }

    override fun setBackgroundSubtraction(enabled: Boolean) {
        renderer.setBackgroundSubtraction(enabled)
        requestRender()
    }

    override fun pushFrame(frame: SpectrumFrame) {
        history.push(frame)
        requestRender()
    }

    override fun clear() {
        history.clear()
        requestRender()
    }

    override fun onHostPause() = onPause()
    override fun onHostResume() = onResume()

    private class Renderer(private val history: WaterfallHistory) : GLSurfaceView.Renderer {
        private var program = 0
        private var aPos = 0
        private var aUv = 0
        private var uData = 0
        private var uPalette = 0
        private val dataTex = IntArray(1)
        private val paletteTex = IntArray(1)
        private val palette = WaterfallGlPaletteState()
        @Volatile
        private var subtractBackground = false
        @Volatile
        var timeSpanSeconds = 30f
        private val data = ByteArray(WF_WIDTH * WF_ROWS)
        private val displayData = ByteArray(WF_WIDTH * WF_ROWS * 2)
        private val backgroundLevels = FloatArray(WF_WIDTH)
        private val direct = ByteBuffer.allocateDirect(WF_WIDTH * WF_ROWS * 2).order(ByteOrder.nativeOrder())
        private val paletteBuffer = ByteBuffer.allocateDirect(WATERFALL_GL_PALETTE_BYTES)
            .order(ByteOrder.nativeOrder())
        private val paletteRgb = IntArray(256 * 3)
        private var paletteRgbColormap = Int.MIN_VALUE
        private val vertex = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        fun setPalette(model: Int) {
            synchronized(palette) { palette.setPalette(model) }
        }

        fun setLevelRange(topDb: Float, bottomDb: Float) {
            synchronized(palette) { palette.setLevelRange(topDb, bottomDb) }
        }

        fun setBackgroundSubtraction(enabled: Boolean) {
            subtractBackground = enabled
        }

        fun setBackground(color: Int) {
            synchronized(palette) { palette.setBackground(color) }
        }

        private fun applyClearColor(color: Int) {
            GLES20.glClearColor(
                ((color shr 16) and 0xFF) / 255f,
                ((color shr 8) and 0xFF) / 255f,
                (color and 0xFF) / 255f,
                1f,
            )
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            val background = synchronized(palette) {
                palette.invalidate()
                palette.backgroundColor
            }
            applyClearColor(background)
            program = buildProgram()
            aPos = GLES20.glGetAttribLocation(program, "a_pos")
            aUv = GLES20.glGetAttribLocation(program, "a_uv")
            uData = GLES20.glGetUniformLocation(program, "u_data")
            uPalette = GLES20.glGetUniformLocation(program, "u_palette")
            GLES20.glGenTextures(1, dataTex, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dataTex[0])
            setTextureParams()
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, WF_WIDTH, WF_ROWS, 0,
                GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            GLES20.glGenTextures(1, paletteTex, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, paletteTex[0])
            setTextureParams()
        }

        private fun setTextureParams() {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
        }

        override fun onDrawFrame(gl: GL10?) {
            var paletteToUpload = false
            var colormap = Colormap.ROSEUS
            var topDb = 0f
            var bottomDb = 0f
            var backgroundColor = 0
            synchronized(palette) {
                backgroundColor = palette.backgroundColor
                paletteToUpload = palette.takeDirty()
                if (paletteToUpload) {
                    colormap = palette.colormap
                    topDb = palette.topDb
                    bottomDb = palette.bottomDb
                }
            }
            applyClearColor(backgroundColor)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (program == 0) return
            if (paletteToUpload) {
                if (paletteRgbColormap != colormap) {
                    Palettes.fillRgb(colormap, paletteRgb)
                    paletteRgbColormap = colormap
                }
                fillWaterfallGlPalette(paletteBuffer, paletteRgb, backgroundColor, topDb, bottomDb)
                paletteBuffer.position(0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, paletteTex[0])
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, 256, 2, 0,
                    GLES20.GL_RGB, GLES20.GL_UNSIGNED_BYTE, paletteBuffer,
                )
            }
            val snapshot = history.snapshot(timeSpanSeconds, data)
            val shown = snapshot.shownRows
            if (shown <= 0) return
            val useBackground = subtractBackground &&
                history.copyBackground(backgroundLevels)
            for (row in 0 until shown) {
                val base = row * WF_WIDTH
                for (col in 0 until WF_WIDTH) {
                    val level = data[base + col].toInt() and 0xFF
                    val out = (base + col) * 2
                    when {
                        level == 0 -> {
                            displayData[out] = 0
                            displayData[out + 1] = 0
                        }
                        useBackground && backgroundLevels[col].isFinite() -> {
                            displayData[out] = waterfallDifferenceStoredByte(
                                waterfallStoredDb(level) - backgroundLevels[col],
                            )
                            // Alpha 0 selects the base (difference) palette row.
                            displayData[out + 1] = 0
                        }
                        else -> {
                            displayData[out] = data[base + col]
                            // Alpha 1 selects the view-mapped palette row.
                            displayData[out + 1] = 255.toByte()
                        }
                    }
                }
            }
            direct.clear()
            direct.put(displayData, 0, shown * WF_WIDTH * 2)
            direct.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dataTex[0])
            GLES20.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D, 0, 0, 0, WF_WIDTH, shown,
                GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, direct,
            )
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dataTex[0])
            GLES20.glUniform1i(uData, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, paletteTex[0])
            GLES20.glUniform1i(uPalette, 1)
            drawQuad(shown, snapshot.visibleRows)
        }

        private fun drawQuad(shown: Int, visible: Int) {
            // Data row 0 is the newest row and is mapped to v=0, drawn at the top.
            val bottomY = 1f - 2f * shown / visible.coerceAtLeast(1).toFloat()
            val vBottom = shown / WF_ROWS.toFloat()
            vertex.clear()
            vertex.put(-1f).put(1f).put(0f).put(0f)
            vertex.put(-1f).put(bottomY).put(0f).put(vBottom)
            vertex.put(1f).put(1f).put(1f).put(0f)
            vertex.put(1f).put(bottomY).put(1f).put(vBottom)
            vertex.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, vertex)
            vertex.position(2)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, vertex)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aUv)
        }

        private fun buildProgram(): Int {
            val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
            if (vs == 0 || fs == 0) return 0
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            val status = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            return if (status[0] == 0) 0 else p
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                GLES20.glDeleteShader(shader)
                return 0
            }
            return shader
        }

        companion object {
            private const val VERTEX_SHADER = """
                attribute vec2 a_pos;
                attribute vec2 a_uv;
                varying vec2 v_uv;
                void main() {
                    gl_Position = vec4(a_pos, 0.0, 1.0);
                    v_uv = a_uv;
                }
            """
            private const val FRAGMENT_SHADER = """
                precision mediump float;
                uniform sampler2D u_data;
                uniform sampler2D u_palette;
                varying vec2 v_uv;
                void main() {
                    vec4 sample = texture2D(u_data, v_uv);
                    float row = sample.a > 0.5 ? 0.75 : 0.25;
                    vec3 color = texture2D(u_palette, vec2(clamp(sample.r, 0.0, 1.0), row)).rgb;
                    gl_FragColor = vec4(color, 1.0);
                }
            """
        }
    }
}
