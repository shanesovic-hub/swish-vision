package com.houseofswish.swishvision.core

/**
 * Data collection only: spots "possible shots", times the tracker started on a ball (ARMED / PENDING_MAKE) and
 * then gave up without a call. Never changes a call.
 *
 * An attempt starts whenever the tracker enters ARMED or PENDING_MAKE from any other phase, including straight
 * from COOLDOWN (the cooldown can end and a new ball arm the tracker in the same frame, without passing IDLE).
 * A call closes it. Leaving ARMED/PENDING_MAKE without a call ends it; it is reported as a possible shot only if
 * no call follows within [waitMs] (Dec 19 2026: the tracker gave up and re-armed on the same ball, calling it
 * 200 ms later, which logged a false "possible shot").
 */
class AttemptWatcher(private val waitMs: Long = 1500) {
    /** A possible shot: [t] is the last time the ball was at the rim during it (or the end, if never). */
    data class Uncalled(val t: Long, val startedAt: Long, val endedAt: Long, val nearRim: Boolean)

    private var open = false
    private var start = 0L
    private var lastAtRim = Long.MIN_VALUE / 2
    private var pending: Uncalled? = null
    var lastCallT = Long.MIN_VALUE / 2
        private set

    fun reset() { open = false; pending = null; lastAtRim = Long.MIN_VALUE / 2 }

    /**
     * One analysed frame, after the tracker update. [called]: the tracker made a call this frame.
     * [ballAtRim]: the tracked ball is right at the rim this frame.
     */
    fun update(t: Long, phase: Phase, called: Boolean, ballAtRim: Boolean): Uncalled? {
        if (ballAtRim) lastAtRim = t
        var out: Uncalled? = null
        val p = pending
        if (p != null) {
            if (called) pending = null                       // the same ball got its call after all
            else if (t - p.endedAt >= waitMs) { out = p; pending = null }
        }
        val tracking = phase == Phase.ARMED || phase == Phase.PENDING_MAKE
        if (called) {
            open = false
            lastCallT = t
            return out
        }
        if (tracking && !open) {
            open = true
            start = t
        } else if (!tracking && open) {
            open = false
            val near = lastAtRim >= start
            val u = Uncalled(if (near) lastAtRim else t, start, t, near)
            if (waitMs <= 0) return u
            if (out == null) out = pending   // keep at most one waiting; an older one is reported now
            pending = u
        }
        return out
    }
}
