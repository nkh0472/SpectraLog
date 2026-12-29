package dev.spectralog.app

import kotlin.math.roundToInt

/**
 * Maps the device-check maximum frame rate slider to a draw cap.
 *
 * The slider spans [PROGRESS_MAX] steps. Progress 0..[LIMITED_MAX_PROGRESS]
 * (the first three quarters) maps linearly from [MIN_FPS] to the current
 * device's maximum refresh rate. Anything past [LIMITED_MAX_PROGRESS] is the
 * unlimited zone, and the right end is always unlimited. A stored cap of 0
 * means "follow the display" and is the default.
 */
object FrameRateCap {
    const val PROGRESS_MAX = 100
    const val LIMITED_MAX_PROGRESS = 75
    const val MIN_FPS = 15
    const val FALLBACK_MAX_FPS = 60

    /** Highest usable refresh rate reported by the device, rounded to whole fps. */
    fun deviceMaxFps(refreshHz: Float?, supportedHz: List<Float> = emptyList()): Int {
        val best = (listOfNotNull(refreshHz) + supportedHz)
            .filter { it.isFinite() && it > 0f }
            .maxOrNull()
        val fps = best?.roundToInt() ?: FALLBACK_MAX_FPS
        return fps.coerceAtLeast(MIN_FPS)
    }

    /** Frames per second shown at a limited slider position. */
    fun fpsForProgress(progress: Int, maxFps: Int): Int {
        val max = maxFps.coerceAtLeast(MIN_FPS)
        if (max == MIN_FPS) return MIN_FPS
        val clamped = progress.coerceIn(0, LIMITED_MAX_PROGRESS)
        return (MIN_FPS + (max - MIN_FPS) * clamped.toDouble() / LIMITED_MAX_PROGRESS)
            .roundToInt()
            .coerceIn(MIN_FPS, max)
    }

    /** Slider position closest to a frame rate; never enters the unlimited zone. */
    fun progressForFps(fps: Int, maxFps: Int): Int {
        val max = maxFps.coerceAtLeast(MIN_FPS)
        if (max == MIN_FPS) return LIMITED_MAX_PROGRESS
        val clamped = fps.coerceIn(MIN_FPS, max)
        return ((clamped - MIN_FPS) * LIMITED_MAX_PROGRESS.toDouble() / (max - MIN_FPS))
            .roundToInt()
            .coerceIn(0, LIMITED_MAX_PROGRESS)
    }

    /** Slider position for a stored cap; 0 (unlimited) sits at the right end. */
    fun progressForStored(hz: Int, maxFps: Int): Int =
        if (hz <= 0) PROGRESS_MAX else progressForFps(hz, maxFps)

    /**
     * Stored cap for a slider position. Positions above [LIMITED_MAX_PROGRESS]
     * are unlimited (0); the exact boundary still selects the device maximum.
     */
    fun capForProgress(progress: Int, maxFps: Int): Int =
        if (progress > LIMITED_MAX_PROGRESS) 0 else fpsForProgress(progress, maxFps)

    /** Minimum interval between throttled main-screen drains; 0 = unthrottled. */
    fun minIntervalNanos(hz: Int): Long =
        if (hz <= 0) 0L else 1_000_000_000L / hz
}
