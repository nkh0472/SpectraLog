package dev.spectralog.app

/**
 * Vsync-phase-aware frame drain gate for the main-screen draw cap.
 *
 * The cap is enforced against a schedule on the display's frame clock instead
 * of the host clock, so a frame is never dropped to the next vsync merely
 * because it arrived a few milliseconds before a `1e9 / fps` boundary. The
 * first allowed frame anchors the schedule one cap interval later, and every
 * allowed frame advances the target by the nominal cap interval, not to the
 * actual frame time. A frame may drain once it is within half a display frame
 * of the target; the target then advances by nominal intervals, fast-forwarding
 * past a long stall so one vsync never drains twice.
 *
 * Examples at the schedule level: 30 fps on a 60 Hz display drains every
 * second vsync, 30 fps on 120 Hz every fourth, and 60 fps on 90 Hz alternates
 * one and two vsyncs to average the cap. Jitter within half a display frame
 * does not turn a 2-vsync cadence into a 3-vsync one. An unknown refresh rate
 * yields zero tolerance: the cap is still never exceeded, at the cost of not
 * forgiving jitter.
 */
class FrameRateGate {
    /** 0 = follow the display (unlimited); configured by [configure]. */
    var capHz: Int = 0
        private set

    /** Cached display refresh period in nanoseconds; 0 = unknown. */
    var refreshPeriodNs: Long = 0L
        private set

    private var anchored = false
    private var nextTargetNs = 0L

    /**
     * Applies the user draw cap and display refresh rate. Reconfiguring with
     * the same values keeps the current schedule; a real change (or an
     * unlimited-cap change) starts a fresh schedule at the next frame.
     */
    fun configure(capHz: Int, refreshRateHz: Float) {
        val cleanCap = if (capHz > 0) capHz else 0
        val cleanPeriod = if (refreshRateHz.isFinite() && refreshRateHz > 0f) {
            (1_000_000_000.0 / refreshRateHz).toLong()
        } else {
            0L
        }
        if (cleanCap == this.capHz && cleanPeriod == refreshPeriodNs) return
        this.capHz = cleanCap
        refreshPeriodNs = cleanPeriod
        reset()
    }

    /** Starts a fresh schedule; the next frame is allowed and anchors it. */
    fun reset() {
        anchored = false
        nextTargetNs = 0L
    }

    /**
     * True when a pending drain should run at the vsync [frameTimeNanos].
     * Unlimited caps always allow. Must be called at most once per vsync per
     * gate so the schedule advances once per displayed frame.
     */
    fun shouldDrain(frameTimeNanos: Long): Boolean {
        val cap = capHz
        if (cap <= 0) return true
        val intervalNs = FrameRateCap.minIntervalNanos(cap)
        val toleranceNs = refreshPeriodNs / 2
        if (!anchored) {
            anchored = true
            nextTargetNs = frameTimeNanos + intervalNs
            return true
        }
        if (frameTimeNanos + toleranceNs < nextTargetNs) return false
        var next = nextTargetNs + intervalNs
        val floor = frameTimeNanos + 1
        if (next <= floor) {
            // Long stall: fast-forward whole intervals so the next vsync is
            // not also allowed (no burst catch-up).
            val missed = (floor - next) / intervalNs + 1
            next += missed * intervalNs
        }
        nextTargetNs = next
        return true
    }
}
