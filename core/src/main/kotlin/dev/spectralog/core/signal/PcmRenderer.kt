package dev.spectralog.core.signal

/**
 * A streaming source of 16-bit mono PCM samples.
 *
 * Implementations write into caller-provided buffers (no allocation per block)
 * and carry phase across calls so playback of consecutive blocks is continuous.
 * [renderRelease] fades the current output to zero for a click-free stop.
 */
interface PcmRenderer {
    /** Renders [count] samples into [out] starting at [offset]; returns samples written. */
    fun render(out: ShortArray, offset: Int = 0, count: Int = out.size - offset): Int

    /** Renders a short fade-out from the current phase/amplitude to zero. */
    fun renderRelease(out: ShortArray, offset: Int = 0): Int
}
