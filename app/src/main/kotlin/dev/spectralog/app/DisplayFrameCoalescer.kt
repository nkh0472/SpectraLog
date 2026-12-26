package dev.spectralog.app

/**
 * Latest-value, single-flight handoff for display-only work.
 *
 * A producer may submit at the analysis delivery rate while the display drains
 * at refresh cadence. Only the newest value submitted between two drains is
 * kept, and [submit] returns true only when the caller must schedule a drain.
 * That keeps one frame callback in flight per display frame no matter how many
 * deliveries arrive before it runs.
 *
 * The caller owns scheduling; this class never blocks a producer and is not
 * thread-safe (the main thread owns both submission and draining, as with
 * [android.view.Choreographer]).
 */
internal class DisplayFrameCoalescer<T : Any> {
    private var pending: T? = null
    private var hasPending = false
    private var scheduled = false

    /** Number of submissions, including those replaced before a drain. */
    var submitted: Long = 0L
        private set

    /** Number of submissions that replaced an undrained value. */
    var coalesced: Long = 0L
        private set

    /** Number of drains that returned a value. */
    var drained: Long = 0L
        private set

    val hasPendingValue: Boolean get() = hasPending

    /**
     * Stores [value] as the latest undrained value. Returns true when no drain
     * is currently scheduled, so the caller should request one.
     */
    fun submit(value: T): Boolean {
        submitted++
        if (hasPending) coalesced++
        pending = value
        hasPending = true
        if (scheduled) return false
        scheduled = true
        return true
    }

    /**
     * Clears the scheduled state and returns the newest value, or null when
     * nothing was submitted since the previous drain or [clear].
     */
    fun take(): T? {
        val value = if (hasPending) pending else null
        pending = null
        hasPending = false
        scheduled = false
        if (value != null) drained++
        return value
    }

    /** Drops any undrained value, for example when the session is cleared. */
    fun clear() {
        pending = null
        hasPending = false
        scheduled = false
    }
}
