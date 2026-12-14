package com.houseofswish.swishvision.traj

import com.houseofswish.swishvision.core.*
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Full replacement decision layer: shots are found and judged from the multi-hypothesis trajectory tracker alone.
 *
 * A shot event is a track that was above the ring and crosses the ring line going down near the rim, either seen
 * (a sighting above, the next one below, at most [maxCrossGapMs] apart) or predicted (the ball vanished above the
 * ring while falling toward it: the gravity fit gives where and when it reaches the ring line). The decision
 * waits [decideMs] after the crossing ([vanishDecideMs] if the crossing was only predicted) for evidence under the
 * ring, then the physics judgement ([Physics.judge]) of the most likely track makes the call.
 */
data class TrajOnlyParams(
    val judge: JudgeParams = JudgeParams(),
    val decideMs: Long = 400,
    val vanishDecideMs: Long = 600,
    val maxCrossGapMs: Long = 700,
    val nearRim: Float = 2.0f,      // crossing within this many U of the rim centre
    val minFallSpeed: Float = 2.0f, // U/s at the ring line: slower is a carried / lowered ball
    val minRise: Float = 0.3f,      // must have been at least this far above the ring
    val cooldownMs: Long = 1200,
)

class TrajOnlyDecider(val p: TrajOnlyParams = TrajOnlyParams(), val trajCfg: TrajConfig = TrajConfig()) : Decider {
    val trk = TrajTracker(trajCfg)
    private var cooldownUntil = Long.MIN_VALUE
    private var lastCross = Long.MIN_VALUE

    private class Cross(val tr: Track, val t: Long, val predicted: Boolean)

    /** Most recent downward ring crossing of a track after [after], seen or predicted. */
    private fun crossing(tr: Track, now: Long, after: Long): Cross? {
        val pts = tr.pts
        for (i in pts.size - 1 downTo 1) {
            val a = pts[i - 1]; val b = pts[i]
            if (b.t <= after) break
            if (a.y < 0f && b.y >= 0f && b.t - a.t <= p.maxCrossGapMs && abs(b.x) < p.nearRim) {
                val fr = -a.y / (b.y - a.y)
                return Cross(tr, a.t + ((b.t - a.t) * fr).toLong(), false)
            }
        }
        val l = pts.lastOrNull() ?: return null
        if (l.y >= 0f || l.fvy <= 0f || abs(l.x) > p.nearRim || now - l.t < 100) return null
        val g = trajCfg.gBallWidths * tr.w
        val disc = l.fvy * l.fvy - 2f * g * l.y
        if (disc < 0f) return null
        val dt = (-l.fvy + sqrt(disc)) / g
        val tc = l.t + (dt * 1000).toLong()
        if (tc <= after || tc > now || abs(l.x + l.fvx * dt) > p.nearRim) return null
        return Cross(tr, tc, true)
    }

    override fun update(t: Long, dets: List<Detection>, rim: Box?): Call? {
        trk.update(t, dets, rim)
        if (rim == null || t < cooldownUntil) return null
        var best: Cross? = null
        var bestS = -Float.MAX_VALUE
        for (tr in trk.tracksIn(t - 1500, t)) {
            if (tr.pts.size < 3) continue
            val c = crossing(tr, t, maxOf(lastCross, cooldownUntil)) ?: continue
            val wait = if (c.predicted) p.vanishDecideMs else p.decideMs
            if (t < c.t + wait) continue
            val above = tr.pts.filter { it.t in (c.t - 1200)..c.t && it.y < -p.minRise }
            if (above.isEmpty()) continue
            val s = tr.pts.last().llr - (tr.pts.lastOrNull { it.t < c.t - 1500 }?.llr ?: 0f)
            if (s > bestS) { bestS = s; best = c }
        }
        val c = best ?: return null
        val f = ShotJudge.featuresOf(c.tr, 1, c.t, t, null, trajCfg.gBallWidths, back = 1200)
        lastCross = c.t
        val vy = f[ShotJudge.IDX["vyCross"]!!]
        if (!vy.isNaN() && vy < p.minFallSpeed) return null
        val v = Physics.judge(f, p.judge) ?: return null
        cooldownUntil = t + p.cooldownMs
        return Call(t, v.first, v.second)
    }
}
