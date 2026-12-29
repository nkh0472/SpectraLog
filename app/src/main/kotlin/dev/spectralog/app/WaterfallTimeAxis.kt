package dev.spectralog.app

/**
 * Layout maths for the waterfall time axis (elapsed time increasing downwards
 * from "now" at the top edge of the waterfall).
 */
object WaterfallTimeAxis {
    private val NICE_STEPS = floatArrayOf(
        1f, 2f, 5f, 10f, 15f, 30f,
        60f, 120f, 300f, 600f, 900f, 1800f,
        3600f, 7200f, 14400f, 21600f, 43200f, 86400f,
    )

    /** Largest tick spacing that keeps at most four intermediate labels. */
    fun stepSeconds(spanSeconds: Float): Float {
        if (!(spanSeconds > 0f)) return 1f
        val target = spanSeconds / 4f
        for (step in NICE_STEPS) {
            if (step >= target) return step
        }
        return NICE_STEPS.last()
    }

    /**
     * Elapsed seconds of every label in the visible span: "now" (0) followed by
     * the intermediate ticks and always the bottom edge (the full span).
     */
    fun tickSeconds(spanSeconds: Float): FloatArray {
        if (!(spanSeconds > 0f)) return FloatArray(0)
        val step = stepSeconds(spanSeconds)
        val ticks = ArrayList<Float>(6)
        ticks.add(0f)
        var t = step
        while (t < spanSeconds - 1e-3f) {
            ticks.add(t)
            t += step
        }
        if (spanSeconds > 1e-3f) ticks.add(spanSeconds)
        return ticks.toFloatArray()
    }
}
