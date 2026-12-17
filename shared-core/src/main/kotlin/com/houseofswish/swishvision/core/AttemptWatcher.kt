package com.houseofswish.swishvision.core

/**
 * Data collection only: spots "possible shots", times the tracker started on a ball (ARMED / PENDING_MAKE) and
 * then gave up without a call. Never changes a call.
 *
 * An attempt starts whenever the tracker enters ARMED or PENDING_MAKE from any other phase, including straight
 * from COOLDOWN (the cooldown can end and a new ball arm the tracker in the same frame, without passing IDLE).
 * A call closes it. Leaving ARMED/PENDING_MAKE without a call ends it as a possible shot.
 */
class AttemptWatcher {
    /** A possible shot: [t] is the last time the ball was at the rim during it (or the end, if never). */
    data class Uncalled(val t: Long, val startedAt: Long, val endedAt: Long, val nearRim: Boolean)

    private var open = false
    private var start = 0L
    private var lastAtRim = Long.MIN_VALUE / 2
    var lastCallT = Long.MIN_VALUE / 2
        private set

    fun reset() { open = false; lastAtRim = Long.MIN_VALUE / 2 }

    /**
     * One analysed frame, after the tracker update. [called]: the tracker made a call this frame.
     * [ballAtRim]: the tracked ball is right at the rim this frame.
     */
    fun update(t: Long, phase: Phase, called: Boolean, ballAtRim: Boolean): Uncalled? {
        if (ballAtRim) lastAtRim = t
        val tracking = phase == Phase.ARMED || phase == Phase.PENDING_MAKE
        if (called) {
            open = false
            lastCallT = t
            return null
        }
        if (tracking && !open) {
            open = true
            start = t
            return null
        }
        if (!tracking && open) {
            open = false
            val near = lastAtRim >= start
            return Uncalled(if (near) lastAtRim else t, start, t, near)
        }
        return null
    }
}
