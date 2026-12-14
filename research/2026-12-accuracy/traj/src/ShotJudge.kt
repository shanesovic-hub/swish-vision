package com.houseofswish.swishvision.traj

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Trajectory evidence about one shot, taken from the most likely ball track around a moment [tc]
 * (normally the baseline's call), using only frames up to [tNow].
 * All lengths in rim widths (U), x from the rim centre, y down from the ring line; times in seconds.
 */
object ShotJudge {
    val NAMES = listOf(
        "nA", "xPred", "xPredSd", "extrap", "fitRes", "gRatio", "wA", "xObs", "crossSeen", "bounce",
        "nCollRim", "exitX", "exitDt", "wPostRatio", "vRatio", "maxAbsXPost", "gap", "nPost", "lastY", "lastX",
        "vyCross", "vxCross", "llrWin", "nTracksNear", "wPostMaxRatio", "postRes", "dtCrossCall", "side", "rimBot", "nWin",
        "spreadOut", "vyPost", "vyPostRatio", "dwell", "exitSide", "nBelow", "baseJump", "baseY", "scoreNet", "scoreNetRatio", "aspectNet", "nNet", "wNetRatio", "firstPostX", "firstPostY",
    )
    val IDX = NAMES.withIndex().associate { it.value to it.index }
    const val N = 45

    class Approach(val pts: List<TPoint>, val crossIdx: Int)

    /** Pick the shot's track: must have been above the ring and near the rim; the best windowed score wins. */
    fun pickTrack(trk: TrajTracker, tc: Long, tNow: Long, back: Long = 2500): Pair<Track?, Int> {
        val t0 = tc - back
        var best: Track? = null
        var bestS = -Float.MAX_VALUE
        var near = 0
        for (tr in trk.tracksIn(t0, tNow)) {
            val w = tr.pts.filter { it.t in t0..tNow }
            if (w.size < 3) continue
            if (w.none { it.y < -0.1f && abs(it.x) < 3f }) continue
            if (w.none { abs(it.x) < 1.5f && it.y > -1.0f && it.y < 2.0f }) continue
            near++
            val before = tr.pts.lastOrNull { it.t < t0 }?.llr ?: 0f
            val s = w.last().llr - before
            if (s > bestS) { bestS = s; best = tr }
        }
        return Pair(best, near)
    }

    /** [base]: the baseline tracker's ball position (t, x, y in U) when it made its call, if it saw one. */
    fun features(trk: TrajTracker, tc: Long, tNow: Long, base: Triple<Long, Float, Float>? = null, g: Float = trk.cfg.gBallWidths): FloatArray {
        val (tr, near) = pickTrack(trk, tc, tNow)
        return featuresOf(tr, near, tc, tNow, base, g)
    }

    fun featuresOf(tr: Track?, near: Int, tc: Long, tNow: Long, base: Triple<Long, Float, Float>?, g: Float, back: Long = 2500): FloatArray {
        val f = FloatArray(N) { Float.NaN }
        f[IDX["nTracksNear"]!!] = near.toFloat()
        if (tr == null) return f
        val t0 = tc - back
        val pts = tr.pts.filter { it.t in t0..tNow }
        f[IDX["nWin"]!!] = pts.size.toFloat()
        if (base != null) {
            f[IDX["baseY"]!!] = base.third
            val q = pts.minByOrNull { abs(it.t - base.first) }
            if (q != null && abs(q.t - base.first) <= 100) f[IDX["baseJump"]!!] = sqrt((q.x - base.second) * (q.x - base.second) + (q.y - base.third) * (q.y - base.third))
        }
        val before = tr.pts.lastOrNull { it.t < t0 }?.llr ?: 0f
        f[IDX["llrWin"]!!] = pts.last().llr - before
        f[IDX["rimBot"]!!] = pts.last().rimBot
        f[IDX["lastY"]!!] = pts.last().y
        f[IDX["lastX"]!!] = pts.last().x

        // First observed downward ring crossing near the rim.
        var k = -1
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            if (a.y < 0f && b.y >= 0f && abs(b.x) < 2f && abs(a.x) < 3f) { k = i; break }
        }
        val lastAboveIdx = if (k >= 0) k - 1 else pts.indexOfLast { it.y < 0f }
        if (lastAboveIdx < 0) return f
        val la = pts[lastAboveIdx]
        val app = ArrayList<TPoint>()
        for (i in lastAboveIdx downTo 0) {
            val p = pts[i]
            if (p.y >= 0f || la.t - p.t > 800 || app.size >= 8) break
            if (app.isNotEmpty() && app.last().t - p.t > 300) break
            app += p
        }
        app.reverse()
        f[IDX["nA"]!!] = app.size.toFloat()
        val wA = app.map { it.w }.sorted()[app.size / 2]
        f[IDX["wA"]!!] = wA
        val side = when { app.first().x > la.x + 0.05f -> 1f; app.first().x < la.x - 0.05f -> -1f; else -> 0f } // which side it came from
        f[IDX["side"]!!] = side
        val gv = g * wA
        var tCross: Float   // seconds relative to la.t
        var xCross = Float.NaN
        if (app.size >= 2) {
            // Gravity fixed by the ball's size: y - g t^2 / 2 = y0 + vy t; x = x0 + vx t.
            val ts = app.map { (it.t - la.t) / 1000f }
            val (x0, vx, sx) = lin(ts, app.map { it.x })
            val (y0, vy, sy) = lin(ts, app.mapIndexed { i, p -> p.y - 0.5f * gv * ts[i] * ts[i] })
            val res = sqrt((sx.third * sx.third + sy.third * sy.third) / 2f)
            f[IDX["fitRes"]!!] = res / max(wA, 0.1f)
            val disc = vy * vy - 2f * gv * y0
            if (gv > 0f && disc >= 0f) {
                val tc0 = (-vy + sqrt(disc)) / gv
                if (tc0 > -0.5f && tc0 < 1.5f) {
                    xCross = x0 + vx * tc0
                    f[IDX["xPred"]!!] = xCross
                    f[IDX["extrap"]!!] = tc0
                    f[IDX["vyCross"]!!] = vy + gv * tc0
                    f[IDX["vxCross"]!!] = vx
                    val s = max(res, 0.03f)
                    f[IDX["xPredSd"]!!] = s * sqrt(max(0f, sx.first + 2 * tc0 * sx.second + tc0 * tc0 * sxVar(ts)))
                }
            }
            if (app.size >= 4 && ts.last() - ts.first() >= 0.12f) {
                val gq = quadG(ts, app.map { it.y })
                if (gv > 0f) f[IDX["gRatio"]!!] = gq / gv
            }
        }
        // Observed crossing
        var tCrossAbs: Long = Long.MIN_VALUE
        if (k >= 0) {
            val a = pts[k - 1]; val b = pts[k]
            if (b.t - a.t <= 200) {
                val fr = (0f - a.y) / (b.y - a.y)
                f[IDX["xObs"]!!] = a.x + (b.x - a.x) * fr
                f[IDX["crossSeen"]!!] = 1f
                tCrossAbs = a.t + ((b.t - a.t) * fr).toLong()
            } else f[IDX["crossSeen"]!!] = 0f
        } else f[IDX["crossSeen"]!!] = 0f
        if (tCrossAbs == Long.MIN_VALUE) {
            val e = f[IDX["extrap"]!!]
            tCrossAbs = if (!e.isNaN()) la.t + (e * 1000).toLong() else la.t
        }
        f[IDX["dtCrossCall"]!!] = (tc - tCrossAbs) / 1000f

        // After the crossing
        val post = if (k >= 0) pts.subList(k, pts.size) else emptyList()
        f[IDX["nPost"]!!] = post.size.toFloat()
        if (post.isNotEmpty()) {
            f[IDX["firstPostX"]!!] = post.first().x
            f[IDX["firstPostY"]!!] = post.first().y
            f[IDX["bounce"]!!] = post.minOf { it.y }
            val nearPost = post.filter { it.y > 0f && it.y < 1.5f }
            if (nearPost.isNotEmpty()) f[IDX["maxAbsXPost"]!!] = nearPost.maxOf { abs(it.x) }
            val ws = post.map { it.w }.sorted()
            f[IDX["wPostRatio"]!!] = ws[ws.size / 2] / wA
            f[IDX["wPostMaxRatio"]!!] = ws.last() / wA
            val bot = post.first().rimBot
            val ex = post.firstOrNull { it.y > bot }
            if (ex != null) {
                f[IDX["exitX"]!!] = abs(ex.x)
                f[IDX["exitDt"]!!] = (ex.t - tCrossAbs) / 1000f
                // Net slows a make: compare the fall from the ring line to the exit with free fall.
                val dt = max(0.02f, (ex.t - tCrossAbs) / 1000f)
                val vy0 = f[IDX["vyCross"]!!].let { if (it.isNaN()) 3f else max(it, 0f) }
                val freeFall = vy0 * dt + 0.5f * gv * dt * dt
                f[IDX["vRatio"]!!] = ex.y / max(0.05f, freeFall)
            }
            // Residual of the points after the crossing against the approach parabola continued (net/rim deceleration).
            if (!xCross.isNaN() && app.size >= 2) {
                val ts = app.map { (it.t - la.t) / 1000f }
                val (x0, vx, _) = lin(ts, app.map { it.x })
                val (y0, vy, _) = lin(ts, app.mapIndexed { i, p -> p.y - 0.5f * gv * ts[i] * ts[i] })
                var s2 = 0f; var n = 0
                for (p in post) {
                    val s = (p.t - la.t) / 1000f
                    if (s > 0.6f) break
                    val dx = p.x - (x0 + vx * s); val dy = p.y - (y0 + vy * s + 0.5f * gv * s * s)
                    s2 += dx * dx + dy * dy; n++
                }
                if (n > 0) f[IDX["postRes"]!!] = sqrt(s2 / n)
            }
        }
        // Below the ring: does the ball funnel (net) or spread outward (falling beside it)? how fast does it fall?
        val below = post.filter { it.y > 0.05f && it.y < 3.0f }
        f[IDX["nBelow"]!!] = below.size.toFloat()
        if (below.size >= 3) {
            val ys = below.map { it.y }; val ax = below.map { abs(it.x) }
            val (_, slope, _) = lin(ys, ax)
            f[IDX["spreadOut"]!!] = slope
            val ts = below.map { (it.t - below.first().t) / 1000f }
            if (ts.last() > 0.05f) {
                val (_, v, _) = lin(ts, ys)
                f[IDX["vyPost"]!!] = v
                val ym = ys.average().toFloat()
                val vy0 = f[IDX["vyCross"]!!].let { if (it.isNaN()) 0f else max(it, 0f) }
                f[IDX["vyPostRatio"]!!] = v / sqrt(vy0 * vy0 + 2f * gv * max(0.05f, ym))
            }
        }
        // In the net zone: is the ball partly hidden (net strings lower the detector's confidence, change the box shape)?
        val bot0 = pts.last().rimBot
        val netZone = post.filter { it.y > 0.1f && it.y < bot0 + 0.6f && abs(it.x) < 0.8f }
        f[IDX["nNet"]!!] = netZone.size.toFloat()
        if (netZone.isNotEmpty()) {
            val sc = netZone.map { it.score }.sorted()[netZone.size / 2]
            val scA = app.map { it.score }.sorted()[app.size / 2]
            f[IDX["scoreNet"]!!] = sc
            f[IDX["scoreNetRatio"]!!] = sc / max(0.05f, scA)
            f[IDX["aspectNet"]!!] = netZone.map { it.h / max(1e-3f, it.w) }.sorted()[netZone.size / 2]
            f[IDX["wNetRatio"]!!] = netZone.map { it.w }.sorted()[netZone.size / 2] / wA
        }
        val ex2 = post.lastOrNull { it.y > 0.3f && it.y < 3f }
        if (ex2 != null) f[IDX["exitSide"]!!] = ex2.x * (if (side == 0f) 1f else -side)
        run {
            var dw = 0L
            for (i in 1 until pts.size) {
                val a = pts[i - 1]; val b = pts[i]
                if (b.y > 0.6f && b.t > la.t) break
                if (abs(a.y) < 0.35f && abs(b.y) < 0.35f && abs(a.x) < 0.8f && b.t - a.t < 200) dw += b.t - a.t
            }
            f[IDX["dwell"]!!] = dw / 1000f
        }
        var coll = 0
        var gap = 0L
        for (i in pts.indices) {
            val p = pts[i]
            if (p.collision && abs(p.x) < 1.2f && p.y > -1f && p.y < 1f) coll++
            if (i > 0 && p.t >= tCrossAbs - 300 && pts[i - 1].t <= tCrossAbs + 600) gap = max(gap, p.t - pts[i - 1].t)
        }
        if (post.isEmpty()) gap = max(gap, tNow - la.t)
        f[IDX["nCollRim"]!!] = coll.toFloat()
        f[IDX["gap"]!!] = gap / 1000f
        return f
    }

    private fun sxVar(ts: List<Float>): Float {
        val m = ts.average().toFloat()
        val v = ts.sumOf { ((it - m) * (it - m)).toDouble() }.toFloat()
        return if (v <= 1e-6f) 100f else 1f / v
    }

    fun lin(ts: List<Float>, vs: List<Float>) = linFit(ts, vs)

    /** Least squares a + b t; returns (a, b, (var(a)/s^2 at t=0, cov/s^2, rms residual)). */
    private fun linFit(ts: List<Float>, vs: List<Float>): Triple<Float, Float, Triple<Float, Float, Float>> {
        val n = ts.size
        val mt = ts.average().toFloat(); val mv = vs.average().toFloat()
        var stt = 0f; var stv = 0f
        for (i in 0 until n) { stt += (ts[i] - mt) * (ts[i] - mt); stv += (ts[i] - mt) * (vs[i] - mv) }
        val b = if (stt > 1e-6f) stv / stt else 0f
        val a = mv - b * mt
        var r = 0f
        for (i in 0 until n) { val e = vs[i] - (a + b * ts[i]); r += e * e }
        val rms = if (n > 2) sqrt(r / (n - 2)) else 0f
        val varA = 1f / n + if (stt > 1e-6f) mt * mt / stt else 0f
        val cov = if (stt > 1e-6f) -mt / stt else 0f
        return Triple(a, b, Triple(varA, cov, rms))
    }

    /** Free quadratic fit; returns the fitted acceleration (2c). */
    private fun quadG(ts: List<Float>, ys: List<Float>): Float {
        // normal equations for [1 t t^2]
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0; var y0 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in ts.indices) {
            val t = ts[i].toDouble(); val y = ys[i].toDouble()
            s0 += 1; s1 += t; s2 += t * t; s3 += t * t * t; s4 += t * t * t * t
            y0 += y; y1 += y * t; y2 += y * t * t
        }
        val m = arrayOf(doubleArrayOf(s0, s1, s2, y0), doubleArrayOf(s1, s2, s3, y1), doubleArrayOf(s2, s3, s4, y2))
        for (c in 0 until 3) {
            var piv = c
            for (r in c + 1 until 3) if (abs(m[r][c]) > abs(m[piv][c])) piv = r
            val tmp = m[c]; m[c] = m[piv]; m[piv] = tmp
            if (abs(m[c][c]) < 1e-12) return Float.NaN
            for (r in 0 until 3) if (r != c) {
                val q = m[r][c] / m[c][c]
                for (j in c until 4) m[r][j] -= q * m[c][j]
            }
        }
        return (2 * m[2][3] / m[2][2]).toFloat()
    }
}
