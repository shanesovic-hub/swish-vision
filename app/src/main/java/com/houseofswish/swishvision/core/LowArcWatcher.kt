package com.houseofswish.swishvision.core

import kotlin.math.abs

/**
 * Data collection only (Codex's low_arc.py, run live): spots a ball that rises toward the rim and falls again
 * with its top point near the rim but no higher than the top of the rim box, with no call within 2.2 s.
 * Those can be short shots the tracker never armed on (it needs the ball above the rim). They are queued for a
 * person to review; nothing here changes a call, and many will be passes or tosses, not shots.
 *
 * Positions are in rim widths: x from the rim centre, y down from the top of the rim box.
 * Same rules as low_arc.py: frames with exactly one ball (score >= 0.5, size 0.28-0.78 rim widths, within
 * 3.5 rim widths sideways and 2.5 below) form a path; a gap over 230 ms or a jump over 1.2 sideways starts a new
 * one. A path qualifies with at least 7 points, its top point 3+ points from each end, top y in 0.10..0.50,
 * |x| <= 1.5 there, both ends at least 0.7 lower, some point within 0.7 sideways and y <= 0.6, and 250 ms long.
 */
class LowArcWatcher {
    data class Arc(val t: Long, val x: Float, val y: Float, val startT: Long, val endT: Long, val points: Int)

    private data class P(val t: Long, val x: Float, val y: Float)

    private val path = ArrayList<P>()
    private val waiting = ArrayList<Arc>()   // qualified paths, waiting until 2.2 s after the top for a call
    private val calls = ArrayDeque<Long>()   // recent call times

    fun reset() { path.clear(); waiting.clear(); calls.clear() }

    /** A call was made at [t] (any result). */
    fun call(t: Long) {
        calls.addLast(t)
        while (calls.size > 32) calls.removeFirst()
    }

    /**
     * One analysed frame, after the tracker update (so a call this frame is already reported through [call]).
     * Returns arcs whose 2.2 s wait has passed with no call nearby.
     */
    fun update(t: Long, rim: Box?, balls: List<Detection>): List<Arc> {
        if (rim != null && rim.w > 0f && balls.size == 1) {
            val b = balls[0]
            val w = rim.w
            val x = (b.cx - rim.x - w / 2f) / w
            val y = (b.cy - rim.y) / w
            val size = b.w / w
            if (abs(x) <= 3.5f && y <= 2.5f && size in 0.28f..0.78f && b.score >= 0.5f) {
                val last = path.lastOrNull()
                if (last != null && (t - last.t > 230 || abs(last.x - x) > 1.2f)) close()
                path += P(t, x, y)
            }
        }
        // A path can't continue after a 230 ms gap: close it now rather than waiting for the next ball.
        val last = path.lastOrNull()
        if (last != null && t - last.t > 230) close()
        val out = ArrayList<Arc>(0)
        val it = waiting.iterator()
        while (it.hasNext()) {
            val a = it.next()
            if (t - a.t <= 2200) continue
            it.remove()
            if (calls.none { abs(it - a.t) <= 2200 }) out += a
        }
        return out
    }

    private fun close() {
        val g = ArrayList(path)
        path.clear()
        if (g.size < 7) return
        var i = 0
        for (k in g.indices) if (g[k].y < g[i].y) i = k
        val top = g[i]
        if (i < 3 || g.size - 1 - i < 3) return
        if (top.y !in 0.10f..0.5f || abs(top.x) > 1.5f) return
        if (minOf(g.first().y, g.last().y) - top.y < 0.7f) return
        if (g.none { abs(it.x) < 0.7f && it.y <= 0.6f }) return
        if (g.last().t - g.first().t < 250) return
        waiting += Arc(top.t, top.x, top.y, g.first().t, g.last().t, g.size)
    }
}
