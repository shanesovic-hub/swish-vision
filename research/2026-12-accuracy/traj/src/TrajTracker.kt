package com.houseofswish.swishvision.traj

import com.houseofswish.swishvision.core.Box
import com.houseofswish.swishvision.core.Detection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Multi-hypothesis ball tracker in image space, with gravity.
 *
 * Coordinates are rim widths (U) relative to the rim: x from the rim centre, y down from the ring line
 * (ring line = top of the drawn box + ringLineFrac of its height). Every frame is converted with that
 * frame's rim box, so a slowly drifting rim box doesn't look like ball motion.
 *
 * Each track runs two independent Kalman filters: x is constant velocity, y is constant velocity plus a
 * known gravity input. Gravity in the image is gBallWidths x the ball's apparent width per s^2 (the ball's
 * size is the depth cue: a ball nearer the camera looks bigger AND falls faster in pixels). Measured on the
 * 19 sessions: 42 ball widths/s^2 median (theory 9.81 / 0.239 m = 41).
 *
 * A detection that does not fit a track's normal prediction may still fit its "collision" prediction
 * (velocity covariance inflated by a rim/backboard hit): the update is taken and flagged as a collision.
 *
 * Multi-hypothesis: when two detections both fit a track, the track branches; every detection that is
 * nobody's best fit starts a new track. Tracks are scored by their log-likelihood ratio (ball vs clutter),
 * pruned when they coast too long, duplicated or exceed the cap. Finished tracks are kept for a few seconds
 * so a decision can look back at them.
 */
class TrajConfig(
    val ringLineFrac: Float = 0.25f,
    val gBallWidths: Float = 41f,       // theory (9.81 m/s^2 over a 0.239 m ball), not fitted: 19-session median measured 42
    val sigmaPos: Float = 0.25f,       // measurement noise, in ball widths
    val sigmaPosMin: Float = 0.03f,    // ...but at least this many U
    val qAccel: Float = 4f,            // process noise (U/s^2), non-gravity accelerations (spin, drag)
    val initVel: Float = 12f,          // velocity std of a new track (U/s)
    val collisionVel: Float = 6f,      // velocity std added by a collision (U/s)
    val gate: Float = 13.8f,           // chi^2 gate, 2 dof (99.9%)
    val pDetect: Float = 0.5f,
    val clutterLogDensity: Float = -3.5f, // log of the clutter density per U^2 near the rim
    val collisionLogPenalty: Float = 3f,
    val branchMargin: Float = 3f,      // keep a second detection as a branch if within this many nats of the best
    val maxCoastMs: Long = 700,
    val maxTracks: Int = 14,
    val keepDeadMs: Long = 4000,
    val historyMs: Long = 4000,
)

class TPoint(
    val t: Long, val x: Float, val y: Float, val w: Float, val h: Float, val score: Float,
    val nis: Float, val collision: Boolean,
    val fx: Float, val fy: Float, val fvx: Float, val fvy: Float,   // filtered state after the update
    val rimW: Float, val rimBot: Float,                              // rim width (px), box bottom (U below the ring line)
    val llr: Float,                                                  // track score after this point
)

class Track(val id: Int, val born: Long) {
    // x filter: [x, vx], P = [a b; b c]
    var x = 0f; var vx = 0f; var px0 = 0f; var px1 = 0f; var px2 = 0f
    var y = 0f; var vy = 0f; var py0 = 0f; var py1 = 0f; var py2 = 0f
    var t = 0L            // time of the state
    var lastHit = 0L
    var w = 0.5f          // smoothed ball width (U)
    var llr = 0f
    var hits = 0
    var collisions = 0
    val pts = ArrayList<TPoint>()
    var parent: Int = -1

    fun copy(newId: Int): Track {
        val c = Track(newId, born)
        c.x = x; c.vx = vx; c.px0 = px0; c.px1 = px1; c.px2 = px2
        c.y = y; c.vy = vy; c.py0 = py0; c.py1 = py1; c.py2 = py2
        c.t = t; c.lastHit = lastHit; c.w = w; c.llr = llr; c.hits = hits; c.collisions = collisions
        c.pts.addAll(pts); c.parent = id
        return c
    }

    /** Net vertical displacement / movement, for "is this a ball in flight" checks. */
    fun span(): Float {
        if (pts.size < 2) return 0f
        var mnx = Float.MAX_VALUE; var mxx = -Float.MAX_VALUE; var mny = Float.MAX_VALUE; var mxy = -Float.MAX_VALUE
        for (p in pts) { mnx = min(mnx, p.x); mxx = max(mxx, p.x); mny = min(mny, p.y); mxy = max(mxy, p.y) }
        return max(mxx - mnx, mxy - mny)
    }
}

class TrajTracker(val cfg: TrajConfig = TrajConfig()) {
    val live = ArrayList<Track>()
    val dead = ArrayList<Track>()
    private var nextId = 1
    var lastRim: Box? = null
        private set

    fun reset() { live.clear(); dead.clear(); lastRim = null }

    private fun g(w: Float) = cfg.gBallWidths * w

    private class Pred(val x: Float, val y: Float, val sx: Float, val sxy0: Float, val sy: Float,
                       val px0: Float, val px1: Float, val px2: Float, val py0: Float, val py1: Float, val py2: Float,
                       val vx: Float, val vy: Float)

    private fun predict(tr: Track, t: Long, extraVel: Float): Pred {
        val dt = (t - tr.t) / 1000f
        val q = cfg.qAccel * cfg.qAccel
        val gv = g(tr.w)
        // x
        val vxe = extraVel * extraVel
        var a = tr.px0; var b = tr.px1; var c = tr.px2 + vxe
        val nx = tr.x + tr.vx * dt
        var na = a + 2 * dt * b + dt * dt * c + q * dt * dt * dt * dt / 4
        var nb = b + dt * c + q * dt * dt * dt / 2
        var nc = c + q * dt * dt
        val pxA = na; val pxB = nb; val pxC = nc
        // y
        a = tr.py0; b = tr.py1; c = tr.py2 + vxe
        val ny = tr.y + tr.vy * dt + 0.5f * gv * dt * dt
        na = a + 2 * dt * b + dt * dt * c + q * dt * dt * dt * dt / 4
        nb = b + dt * c + q * dt * dt * dt / 2
        nc = c + q * dt * dt
        return Pred(nx, ny, pxA, 0f, na, pxA, pxB, pxC, na, nb, nc, tr.vx, tr.vy + gv * dt)
    }

    private fun measVar(wU: Float): Float { val s = max(cfg.sigmaPosMin, cfg.sigmaPos * wU); return s * s }

    /** NIS and log-likelihood of detection (x,y) against a prediction. */
    private fun fit(p: Pred, mx: Float, my: Float, r: Float): Pair<Float, Float> {
        val sx = p.px0 + r; val sy = p.py0 + r
        val dx = mx - p.x; val dy = my - p.y
        val nis = dx * dx / sx + dy * dy / sy
        val ll = -0.5f * nis - 0.5f * ln((2 * PI).toFloat() * (2 * PI).toFloat() * sx * sy)
        return Pair(nis, ll)
    }

    private fun apply(tr: Track, t: Long, p: Pred, mx: Float, my: Float, d: Detection, rim: Box, nis: Float, collision: Boolean, wU: Float, r: Float, inc: Float) {
        tr.llr += inc
        // x update
        var s = p.px0 + r
        var k0 = p.px0 / s; var k1 = p.px1 / s
        var inn = mx - p.x
        tr.x = p.x + k0 * inn; tr.vx = p.vx + k1 * inn
        tr.px0 = (1 - k0) * p.px0; tr.px1 = (1 - k0) * p.px1; tr.px2 = p.px2 - k1 * p.px1
        // y update
        s = p.py0 + r
        k0 = p.py0 / s; k1 = p.py1 / s
        inn = my - p.y
        tr.y = p.y + k0 * inn; tr.vy = p.vy + k1 * inn
        tr.py0 = (1 - k0) * p.py0; tr.py1 = (1 - k0) * p.py1; tr.py2 = p.py2 - k1 * p.py1
        tr.t = t; tr.lastHit = t; tr.hits++
        if (collision) tr.collisions++
        // smoothed size (the depth cue): geometric moving average
        tr.w = if (tr.hits <= 1) wU else exp(0.7f * ln(tr.w) + 0.3f * ln(max(1e-3f, wU)))
        val u = rim.w
        val ring = rim.y + cfg.ringLineFrac * rim.h
        tr.pts += TPoint(t, mx, my, wU, d.h / u, d.score, nis, collision, tr.x, tr.y, tr.vx, tr.vy, u, (rim.bottom - ring) / u, tr.llr)
        while (tr.pts.size > 2 && t - tr.pts.first().t > cfg.historyMs) tr.pts.removeAt(0)
    }

    private fun newTrack(t: Long, mx: Float, my: Float, d: Detection, rim: Box, wU: Float): Track {
        val tr = Track(nextId++, t)
        val r = measVar(wU)
        tr.x = mx; tr.y = my; tr.vx = 0f; tr.vy = 0f
        tr.px0 = r; tr.px1 = 0f; tr.px2 = cfg.initVel * cfg.initVel
        tr.py0 = r; tr.py1 = 0f; tr.py2 = cfg.initVel * cfg.initVel
        tr.t = t; tr.lastHit = t; tr.w = wU; tr.hits = 1
        val u = rim.w
        val ring = rim.y + cfg.ringLineFrac * rim.h
        tr.pts += TPoint(t, mx, my, wU, d.h / u, d.score, 0f, false, mx, my, 0f, 0f, u, (rim.bottom - ring) / u, 0f)
        return tr
    }

    fun update(t: Long, dets: List<Detection>, rim: Box?) {
        if (rim == null) {
            // Without a rim there is no frame of reference: finish everything.
            dead.addAll(live.filter { it.hits >= 2 }); live.clear(); lastRim = null
            dead.removeAll { t - it.lastHit > cfg.keepDeadMs }
            return
        }
        lastRim = rim
        val u = rim.w
        val ring = rim.y + cfg.ringLineFrac * rim.h
        val ms = dets.map { Triple((it.cx - rim.cx) / u, (it.cy - ring) / u, it.w / u) }

        // Candidate associations per track.
        class Cand(val tr: Track, val di: Int, val p: Pred, val nis: Float, val inc: Float, val coll: Boolean)
        val byTrack = HashMap<Int, MutableList<Cand>>()
        val lpd = ln(cfg.pDetect)
        for (tr in live) {
            val pn = predict(tr, t, 0f)
            val pc = predict(tr, t, cfg.collisionVel)
            val list = ArrayList<Cand>()
            for ((i, m) in ms.withIndex()) {
                val r = measVar(m.third)
                val (nisN, llN) = fit(pn, m.first, m.second, r)
                if (nisN <= cfg.gate) { list += Cand(tr, i, pn, nisN, llN + lpd - cfg.clutterLogDensity, false); continue }
                val (nisC, llC) = fit(pc, m.first, m.second, r)
                if (nisC <= cfg.gate) list += Cand(tr, i, pc, nisC, llC + lpd - cfg.clutterLogDensity - cfg.collisionLogPenalty, true)
            }
            list.sortByDescending { it.inc }
            byTrack[tr.id] = list
        }
        val usedAsBest = HashSet<Int>()
        val spawned = ArrayList<Track>()
        val lmiss = ln(1 - cfg.pDetect)
        for (tr in ArrayList(live)) {
            val list = byTrack[tr.id] ?: emptyList()
            if (list.isEmpty()) { tr.llr += lmiss; continue }
            val best = list[0]
            val second = list.getOrNull(1)
            if (second != null && best.inc - second.inc < cfg.branchMargin) {
                val br = tr.copy(nextId++)
                val m = ms[second.di]
                apply(br, t, second.p, m.first, m.second, dets[second.di], rim, second.nis, second.coll, m.third, measVar(m.third), second.inc)
                spawned += br
            }
            val m = ms[best.di]
            apply(tr, t, best.p, m.first, m.second, dets[best.di], rim, best.nis, best.coll, m.third, measVar(m.third), best.inc)
            usedAsBest += best.di
        }
        live.addAll(spawned)
        for ((i, m) in ms.withIndex()) if (i !in usedAsBest) live += newTrack(t, m.first, m.second, dets[i], rim, m.third)

        // Prune: coasted too long, duplicates (same last two measurements), cap by score.
        val it = live.iterator()
        while (it.hasNext()) {
            val tr = it.next()
            if (t - tr.lastHit > cfg.maxCoastMs || tr.y > 12f || abs(tr.x) > 15f) {
                it.remove(); if (tr.hits >= 2) dead += tr
            }
        }
        val seen = HashMap<String, Track>()
        val drop = HashSet<Track>()
        for (tr in live) {
            val n = tr.pts.size
            val key = if (n >= 2) "${tr.pts[n - 1].t}:${tr.pts[n - 1].x}:${tr.pts[n - 2].t}:${tr.pts[n - 2].x}" else "${tr.pts[n - 1].t}:${tr.pts[n - 1].x}:single"
            val o = seen[key]
            if (o == null) seen[key] = tr else if (o.llr >= tr.llr) drop += tr else { drop += o; seen[key] = tr }
        }
        live.removeAll(drop)
        if (live.size > cfg.maxTracks) {
            live.sortByDescending { it.llr + 2f * min(it.hits, 6) }
            while (live.size > cfg.maxTracks) { val tr = live.removeAt(live.size - 1); if (tr.hits >= 2) dead += tr }
        }
        dead.removeAll { t - it.lastHit > cfg.keepDeadMs }
    }

    /** Every track (live or recently finished) with a point in [t0, t1]. */
    fun tracksIn(t0: Long, t1: Long): List<Track> =
        (live + dead).filter { tr -> tr.pts.any { it.t in t0..t1 } }
}
