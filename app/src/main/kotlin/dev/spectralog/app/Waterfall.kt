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
    fun pushFrame(frame: SpectrumFrame)
    fun clear()
    /**
     * Continues retained rows after a capture restart when no new history
     * session is intended (for example pausing and resuming monitoring).
     */
    fun continueRetainedHistory() {}
    fun onHostPause() {}
    fun onHostResume() {}

    /**
     * History rows that can be carried over to a view instance created to
     * replace this one (for example after an activity recreation), or null
     * when there is nothing to carry.
     */
    fun handOffHistory(): Any? = null

    /**
     * Adopts history exported by [handOffHistory] of another instance so a
     * recreated view keeps showing the retained rows, or installs a fresh
     * empty history when [handoff] is null (the previous history object is
     * left untouched so the caller can park it). Returns true when the
     * history was adopted.
     */
    fun adoptHistory(handoff: Any?): Boolean = false
}

private const val WF_WIDTH = 512
private const val WF_ROWS = 512
private const val REFERENCE_TOP_DB = 0f
private const val REFERENCE_BOTTOM_DB = -160f
private const val REFERENCE_SPAN_DB = REFERENCE_TOP_DB - REFERENCE_BOTTOM_DB
private const val WATERFALL_FREQUENCY_EPSILON_HZ = 0.01f
internal const val WATERFALL_GL_PALETTE_BYTES = 256 * 3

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
 * Fills [out] with the 256-entry RGB palette texture used by [WaterfallGlView],
 * remapped from the stored 0..-160 dB reference to the view dB range. Index 0
 * is the background colour. Writes absolute positions and leaves the position untouched.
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
    out.put(0, red)
    out.put(1, green)
    out.put(2, blue)
    for (i in 1 until 256) {
        val index = waterfallPaletteIndex(i, topDb, bottomDb)
        val offset = i * 3
        out.put(offset, rgb[index * 3].toByte())
        out.put(offset + 1, rgb[index * 3 + 1].toByte())
        out.put(offset + 2, rgb[index * 3 + 2].toByte())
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
 *
 * Frame timestamps are wall-clock times taken when the analysis loop handles a
 * hop, so they jitter by a few milliseconds around the nominal interval. A
 * jittery frame can land near the end of one bucket while the next lands near
 * the start of a later bucket, leaving a bucket that received no frame even
 * though no audio was lost. Such small gaps (at most
 * [WATERFALL_JITTER_MAX_GAP_INTERVAL_PERCENT] % of one analysis interval) are
 * filled with the newest valid row so the 5 s view (which draws the finest
 * bucket level) does not show false black bars. Longer gaps keep their zero
 * rows, so real missing data and pauses still show as background.
 */
internal class WaterfallHistory {
    private class Level(
        var bucketMs: Long,
        val rows: Array<ByteArray> = Array(WF_ROWS) { ByteArray(WF_WIDTH) },
    ) {
        var head = 0
        var filled = 0
        var currentIdx = -1L
        val pending = ByteArray(WF_WIDTH)
    }

    private var baseIntervalMs = 25
    private var levels = buildLevels(baseIntervalMs)
    private var lastTimestampMs = -1L
    private var timeOffsetMs = 0L
    private var continueAfterGap = false
    private var referenceMap = DisplayMap(topDb = REFERENCE_TOP_DB, bottomDb = REFERENCE_BOTTOM_DB)
    private val row = ByteArray(WF_WIDTH)
    /**
     * Caches the 512-column bin plan of [referenceMap], so pushing a frame only
     * evaluates the planned bin ranges/interpolations instead of repeating the
     * per-column log/linear frequency conversion and binary searches.
     */
    private val columnSampler = SpectrumColumnSampler()

    private fun buildLevels(baseMs: Int): Array<Level> =
        Array(LEVELS) { index -> Level(baseMs.toLong() shl index) }

    /**
     * Updates the frame interval without discarding history (TODO UX-5).
     * Stored rows stay frequency-addressed and keep their pixel values; only
     * the time bucket duration changes. The ring indices are rebased on the
     * last pushed timestamp so the next frame continues the existing history
     * instead of being treated as a clock jump that resets the level.
     */
    @Synchronized
    fun setInterval(intervalMs: Int) {
        val clean = intervalMs.coerceIn(1, 500)
        if (clean == baseIntervalMs) return
        baseIntervalMs = clean
        for (index in 0 until LEVELS) {
            val level = levels[index]
            level.bucketMs = clean.toLong() shl index
            if (level.currentIdx >= 0L && lastTimestampMs >= 0L) {
                level.currentIdx = lastTimestampMs / level.bucketMs
                // Re-align the partial bucket with the row it would merge into
                // so a push in the same bucket keeps the previous maximum.
                if (level.filled > 0) {
                    System.arraycopy(level.rows[level.head], 0, level.pending, 0, WF_WIDTH)
                } else {
                    level.pending.fill(0)
                }
            }
        }
    }

    /**
     * Marks the next pushed frame as a continuation of the retained rows.
     * A live session restarts its elapsed-time clock across a monitor pause;
     * without this, the pause would appear as a wide empty band between the
     * preserved history and the first new frame. The next push rebases its
     * timestamp directly after the last stored row.
     */
    @Synchronized
    fun continueAfterGap() {
        if (lastTimestampMs >= 0L) continueAfterGap = true
    }

    /**
     * Updates the mapping. Stored rows encode columns under the old horizontal
     * frequency mapping, so they cannot be reinterpreted under a new one; those
     * rows are dropped in O(levels) without zeroing the row storage.
     *
     * @return true when rows were actually discarded (there was history to
     *   invalidate), false for dB-only updates or an already-empty history.
     */
    @Synchronized
    fun setDisplayMap(map: DisplayMap): Boolean {
        if (waterfallFrequencyMappingChanged(referenceMap, map)) {
            val next = map.copy(topDb = REFERENCE_TOP_DB, bottomDb = REFERENCE_BOTTOM_DB)
            var invalidated = false
            for (level in levels) {
                if (level.filled > 0) invalidated = true
                level.head = 0
                level.filled = 0
                level.currentIdx = -1L
            }
            // Rows stay in the ring buffers but filled = 0 hides them; the next
            // push overwrites the head row before any snapshot can read it.
            lastTimestampMs = -1L
            timeOffsetMs = 0L
            continueAfterGap = false
            referenceMap = next
            return invalidated
        }
        // Keep the previous map instance when the frequency columns did not
        // change (for example a dB-only update) so no copy is needed and the
        // sampler's column plan stays valid; otherwise adopt the new column
        // boundaries exactly.
        if (map.logScale != referenceMap.logScale ||
            map.minHz != referenceMap.minHz ||
            map.maxHz != referenceMap.maxHz
        ) {
            referenceMap = map.copy(topDb = REFERENCE_TOP_DB, bottomDb = REFERENCE_BOTTOM_DB)
        }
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
        lastTimestampMs = -1L
        timeOffsetMs = 0L
        continueAfterGap = false
    }

    @Synchronized
    fun push(frame: SpectrumFrame) {
        val map = referenceMap
        if (frame.sampleRate / 2f < map.minHz) return
        columnSampler.prepare(map, frame, WF_WIDTH)
        for (i in 0 until WF_WIDTH) {
            // Same arithmetic as DisplayMap.normalizedLevel with the fixed
            // 0..-160 dB reference range, fed from the cached column plan.
            val db = columnSampler.columnDb(i)
            val level = ((db - REFERENCE_BOTTOM_DB) / REFERENCE_SPAN_DB).coerceIn(0f, 1f)
            // 0 is reserved for "no data" so gaps stay the background colour
            // while real samples use the full 1..255 range.
            row[i] = ((level * 254f).toInt().coerceIn(0, 254) + 1).toByte()
        }
        val rawTs = frame.timestampMs.coerceAtLeast(0L)
        if (continueAfterGap) {
            continueAfterGap = false
            if (lastTimestampMs >= 0L && rawTs > lastTimestampMs + baseIntervalMs) {
                timeOffsetMs = rawTs - (lastTimestampMs + baseIntervalMs)
            }
        }
        val ts = (rawTs - timeOffsetMs).coerceAtLeast(0L)
        val previousTimestampMs = lastTimestampMs
        lastTimestampMs = ts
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
                    // Hold the previous valid row across buckets that only a
                    // small scheduling jitter left empty. The source row stays
                    // untouched because steps < WF_ROWS never wraps back to it.
                    val previousHead = level.head
                    val fillJitter = previousTimestampMs >= 0L &&
                        ts - previousTimestampMs in 1L..jitterMaxGapMs()
                    repeat(steps - 1) {
                        level.head = (level.head + 1) % WF_ROWS
                        level.filled = (level.filled + 1).coerceAtMost(WF_ROWS)
                        if (fillJitter) {
                            System.arraycopy(level.rows[previousHead], 0, level.rows[level.head], 0, WF_WIDTH)
                        } else {
                            level.rows[level.head].fill(0)
                        }
                    }
                    // The last advanced row belongs to the new bucket and is
                    // overwritten with the incoming frame just below.
                    level.head = (level.head + 1) % WF_ROWS
                    level.filled = (level.filled + 1).coerceAtMost(WF_ROWS)
                    level.rows[level.head].fill(0)
                }
                level.currentIdx = idx
                level.pending.fill(0)
                maxInto(level.pending, row)
                System.arraycopy(level.pending, 0, level.rows[level.head], 0, WF_WIDTH)
            }
        }
    }

    private fun resetLevel(level: Level, idx: Long) {
        level.head = 0
        level.filled = 1
        level.currentIdx = idx
        level.rows[0].fill(0)
        level.pending.fill(0)
    }

    /** Jitter allowance relative to one analysis interval (150 % = 1.5x). */
    private fun jitterMaxGapMs(): Long =
        baseIntervalMs * WATERFALL_JITTER_MAX_GAP_INTERVAL_PERCENT / 100L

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
    }
}

/**
 * Gaps up to this fraction of one analysis interval are treated as timestamp
 * jitter and filled from the previous row. A genuinely dropped frame doubles
 * the interval, so real gaps stay visible.
 */
internal const val WATERFALL_JITTER_MAX_GAP_INTERVAL_PERCENT = 150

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
    private var history = WaterfallHistory()
    private val bytes = ByteArray(WF_WIDTH * WF_ROWS)
    private val pixels = IntArray(WF_WIDTH * WF_ROWS)
    private val ring = Bitmap.createBitmap(WF_WIDTH, WF_ROWS, Bitmap.Config.ARGB_8888)
    private val paint = Paint().apply { isFilterBitmap = false }
    private val src = Rect()
    private val dst = Rect()
    private val backgroundColor = UiTheme.color(context, R.color.waterfall_bg)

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

    override fun pushFrame(frame: SpectrumFrame) {
        history.push(frame)
        invalidate()
    }

    override fun clear() {
        history.clear()
        invalidate()
    }

    override fun continueRetainedHistory() {
        history.continueAfterGap()
    }

    override fun handOffHistory(): Any = history

    override fun adoptHistory(handoff: Any?): Boolean {
        if (handoff != null && handoff !is WaterfallHistory) return false
        val adopted = (handoff as WaterfallHistory?) ?: freshHistory()
        history = adopted
        invalidate()
        return true
    }

    private fun freshHistory(): WaterfallHistory = WaterfallHistory().also { it.setInterval(intervalMs) }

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
        for (row in 0 until shown) {
            val base = row * WF_WIDTH
            for (col in 0 until WF_WIDTH) {
                val level = bytes[base + col].toInt() and 0xFF
                pixels[base + col] = if (level == 0) backgroundColor else mappedPalette[level]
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
    private var history = WaterfallHistory()
    private val renderer = Renderer(history)

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        renderer.setBackground(UiTheme.color(context, R.color.waterfall_bg))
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

    override fun pushFrame(frame: SpectrumFrame) {
        history.push(frame)
        requestRender()
    }

    override fun clear() {
        history.clear()
        requestRender()
    }

    override fun continueRetainedHistory() {
        history.continueAfterGap()
    }

    override fun onHostPause() = onPause()
    override fun onHostResume() = onResume()

    override fun handOffHistory(): Any = history

    override fun adoptHistory(handoff: Any?): Boolean {
        if (handoff != null && handoff !is WaterfallHistory) return false
        val adopted = (handoff as WaterfallHistory?) ?: WaterfallHistory().also { it.setInterval(intervalMs) }
        history = adopted
        renderer.setHistory(adopted)
        requestRender()
        return true
    }

    private class Renderer(initialHistory: WaterfallHistory) : GLSurfaceView.Renderer {
        @Volatile
        private var history: WaterfallHistory = initialHistory

        fun setHistory(newHistory: WaterfallHistory) {
            history = newHistory
        }

        private var program = 0
        private var aPos = 0
        private var aUv = 0
        private var uData = 0
        private var uPalette = 0
        private val dataTex = IntArray(1)
        private val paletteTex = IntArray(1)
        private val palette = WaterfallGlPaletteState()
        @Volatile
        var timeSpanSeconds = 30f
        private val data = ByteArray(WF_WIDTH * WF_ROWS)
        private val direct = ByteBuffer.allocateDirect(WF_WIDTH * WF_ROWS).order(ByteOrder.nativeOrder())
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
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, WF_WIDTH, WF_ROWS, 0,
                GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, null,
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
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, 256, 1, 0,
                    GLES20.GL_RGB, GLES20.GL_UNSIGNED_BYTE, paletteBuffer,
                )
            }
            val activeHistory = history
            val snapshot = activeHistory.snapshot(timeSpanSeconds, data)
            val shown = snapshot.shownRows
            if (shown <= 0) return
            direct.clear()
            direct.put(data, 0, shown * WF_WIDTH)
            direct.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dataTex[0])
            GLES20.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D, 0, 0, 0, WF_WIDTH, shown,
                GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, direct,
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
                    float level = texture2D(u_data, v_uv).r;
                    vec3 color = texture2D(u_palette, vec2(clamp(level, 0.0, 1.0), 0.5)).rgb;
                    gl_FragColor = vec4(color, 1.0);
                }
            """
        }
    }
}
