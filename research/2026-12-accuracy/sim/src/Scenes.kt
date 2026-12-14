package swishsim

import com.houseofswish.swishvision.core.Box
import com.houseofswish.swishvision.core.Result
import com.houseofswish.swishvision.core.Roi
import kotlin.math.*

/** Builds scenes: shots, retrievals, and non-shot activity, all as 3D ball paths. */
class Builder(val scene: Scene, val rng: Rng) {
    val flight = FlightParams(
        eRim = rng.u(0.30, 0.55), fRim = rng.u(0.75, 0.92), eBoard = rng.u(0.55, 0.75), fBoard = rng.u(0.8, 0.95),
        eFloor = rng.u(0.70, 0.82), netSpeed = rng.u(0.9, 2.8),
    )

    private fun courtPoint(dMin: Double, dMax: Double, yMin: Double = 0.3): Pair<Double, Double> {
        repeat(50) {
            val d = rng.u(dMin, dMax); val a = Math.toRadians(rng.u(-88.0, 88.0))
            val x = d * sin(a); val y = d * cos(a)
            if (y >= yMin) return Pair(x, y)
        }
        return Pair(0.0, dMax)
    }

    val shotTypes = listOf("ft" to 1.0, "jump" to 2.5, "three" to 1.0, "floater" to 1.0, "layup" to 1.5, "bank" to 0.7)

    /**
     * A shot: (optional) dribble, gather, lift, release, flight, rebound and retrieval. The ball's whole life goes
     * in one track. Returns the shot label; the retrieval event is added to the scene.
     */
    fun shot(group: String, tStart: Long, type: String = rng.pickW(shotTypes), retrieval: String? = null, catch: Catch? = null, endAway: Boolean = true, releaseAt: Long = -1): ShotLabel {
        val tag = scene.newTag(group)
        var tr = Track(tag, 0)
        // shooter spot
        val dist: Double; val phi: Double; var h: Double; var apexAbove: Double; var bank = false
        when (type) {
            "ft" -> { dist = 4.19; phi = rng.u(-4.0, 4.0); h = rng.u(2.0, 2.35); apexAbove = rng.u(0.9, 1.5) }
            "jump" -> { dist = rng.u(2.5, 6.0); phi = rng.u(-85.0, 85.0); h = rng.u(2.2, 2.7); apexAbove = rng.u(0.7, 1.6) }
            "three" -> { dist = rng.u(6.2, 7.4); phi = rng.u(-85.0, 85.0); h = rng.u(2.2, 2.6); apexAbove = rng.u(1.1, 1.9) }
            "floater" -> { dist = rng.u(1.2, 2.5); phi = rng.u(-85.0, 85.0); h = rng.u(2.3, 2.8); apexAbove = rng.u(0.6, 1.2) }
            "layup" -> { dist = rng.u(0.5, 1.2); phi = rng.u(-80.0, 80.0); h = rng.u(2.5, 3.0); apexAbove = rng.u(0.15, 0.5); bank = rng.chance(0.5) }
            else -> { dist = rng.u(1.8, 4.5); phi = rng.sign() * rng.u(25.0, 65.0); h = rng.u(2.2, 2.7); apexAbove = rng.u(0.6, 1.2); bank = true }
        }
        var a = Math.toRadians(phi)
        // nobody shoots from on top of the tripod: move the shooter round the arc if needed
        for (k in 0 until 30) {
            if (hypot(dist * sin(a) - scene.cam.px, dist * cos(a) - scene.cam.py) > 1.5) break
            a = Math.toRadians(rng.u(-85.0, 85.0))
        }
        val dx = -sin(a); val dy = -cos(a)              // shot direction (towards the hoop)
        val rx = dist * sin(a); val ry = max(-0.1, dist * cos(a)) // release point (horizontal)
        val fx = rx - 0.25 * dx; val fy = ry - 0.25 * dy  // feet / chest a bit behind the release point
        // pre-shot
        if (type == "layup") {
            val bx = fx - 2.5 * dx + rng.u(-0.5, 0.5); val by = max(0.3, fy - 2.5 * dy)
            tr.add(bx, by, 0.9, Seg.PREDRIBBLE or Seg.HELD)
            Kin.dribble(tr, rng.u(700.0, 1300.0).toLong(), fx, fy, rng.u(0.7, 1.0), rng.u(0.4, 0.6), Seg.PREDRIBBLE)
        } else {
            val far = rng.chance(0.5)
            val sx = if (far) fx + rng.u(-3.0, 3.0) else fx; val sy = if (far) fy + rng.u(0.5, 3.0) else fy
            tr.add(sx, sy, rng.u(0.8, 1.2), Seg.PREDRIBBLE or Seg.HELD)
            if (far || rng.chance(0.6)) Kin.dribble(tr, rng.u(400.0, 1600.0).toLong(), fx, fy, rng.u(0.7, 1.0), rng.u(0.45, 0.65), Seg.PREDRIBBLE)
        }
        Kin.moveTo(tr, rng.u(180.0, 350.0).toLong(), fx, fy, rng.u(1.05, 1.3), Seg.LIFT or Seg.HELD)
        Kin.moveTo(tr, rng.u(180.0, 350.0).toLong(), rx, ry, h, Seg.LIFT or Seg.HELD)
        run { // place the pre-shot in time: starting at tStart, or so that the release happens at releaseAt
            val pre = tr
            val start = if (releaseAt >= 0) releaseAt - pre.n * DT_REC else tStart
            tr = Track(tag, start)
            for (i in 0 until pre.n) tr.add(pre.xs[i].toDouble(), pre.ys[i].toDouble(), pre.zs[i].toDouble(), pre.seg[i])
            scene.tracks += tr
        }
        // aim
        val D = hypot(rx, ry)
        var tx: Double; var ty: Double; var tz: Double
        if (bank) {
            val yb = Court.BOARD_Y + Court.BALL_R
            val cy = 2 * yb
            val f = (ry - yb) / (ry - cy)
            tx = rx + (0 - rx) * f; ty = yb + 0.02; tz = Court.RIM_Z + rng.u(0.15, 0.40)
            val s = 0.05 + 0.01 * D
            tx += rng.gauss() * s; tz += rng.gauss() * s
        } else {
            val sl = 0.045 + 0.012 * D; val sd = 0.06 + 0.018 * D
            val el = rng.gauss() * sl; val ed = rng.gauss() * sd + rng.u(-0.03, 0.03)
            // perpendicular (lateral) = (-dy, dx)
            tx = ed * dx + el * (-dy); ty = ed * dy + el * dx; tz = Court.RIM_Z
        }
        val H = max(h, tz) + if (type == "layup") apexAbove else (Court.RIM_Z + apexAbove - max(h, tz)).coerceAtLeast(0.2)
        val vz = sqrt(2 * Court.G * (H - h))
        val tTot = vz / Court.G + sqrt(2 * max(0.0, H - tz) / Court.G)
        val vx = (tx - rx) / tTot; val vy = (ty - ry) / tTot
        val c = catch ?: rng.pickW(listOf(Catch.AIR to 0.25, Catch.BOUNCE to 0.45, Catch.FLOOR to 0.3))
        val catchH = if (c == Catch.AIR) rng.u(2.3, 3.0) else rng.u(0.8, 1.3)
        val info = fly(tr, vx, vy, vz, flight, rng, c, catchH, 9000, dx, dy, true)
        val label = ShotLabel(tag, type + (if (bank && type != "bank") "_glass" else ""), info, if (info.made) Result.MAKE else Result.MISS, group)
        label.tEnd = max(info.tGone, label.tArrive) + 1800
        scene.shots += label
        // net swinging after a make (detector fires on the net)
        if (info.made && rng.chance(scene.noise.netFpAfterMake)) {
            val t0 = info.tMade + rng.u(50.0, 300.0).toLong()
            scene.fakes += NetSwing(scene.newTag(group).also { }, t0, t0 + rng.u(600.0, 2500.0).toLong(), rng.nextLong())
        }
        // retrieval
        val rk = retrieval ?: rng.pickW(listOf("dribble_out" to 0.35, "carry_out" to 0.2, "pass_out" to 0.25, "overhead_out" to 0.1, "hold_near_rim" to 0.1))
        val r0 = tr.tNext
        if (info.caughtHow == "air") {
            val dz = max(0.0, tr.lastZ() - rng.u(1.3, 1.6))
            Kin.moveTo(tr, max(80L, (sqrt(2 * dz / Court.G) * 1000).toLong()), tr.lastX() + rng.u(-0.2, 0.2), tr.lastY() + rng.u(-0.1, 0.3), tr.lastZ() - dz, Seg.RETRIEVE or Seg.HELD, smooth = false)
        } else {
            Kin.moveTo(tr, rng.u(250.0, 600.0).toLong(), tr.lastX(), tr.lastY(), rng.u(0.9, 1.3), Seg.RETRIEVE or Seg.HELD)
        }
        Kin.hold(tr, rng.u(100.0, 600.0).toLong(), Seg.RETRIEVE or Seg.HELD, rng)
        retrieve(tr, rk, endAway)
        scene.events += EventLabel("rebound:$rk", tag, r0, tr.tEnd, group)
        return label
    }

    /** Moves the ball from wherever it is to somewhere well away from the hoop. */
    fun retrieve(tr: Track, kind: String, endAway: Boolean) {
        val (dx, dy) = courtPoint(5.0, 9.0, 1.0)
        val seg = Seg.RETRIEVE
        when (kind) {
            "dribble_out" -> { val d = hypot(dx - tr.lastX(), dy - tr.lastY()); Kin.dribble(tr, (d / rng.u(2.0, 4.0) * 1000).toLong(), dx, dy, rng.u(0.7, 1.0), rng.u(0.45, 0.65), seg) }
            "carry_out" -> { val d = hypot(dx - tr.lastX(), dy - tr.lastY()); Kin.moveTo(tr, (d / rng.u(1.2, 2.0) * 1000).toLong(), dx, dy, rng.u(1.0, 1.3), seg or Seg.HELD, smooth = false) }
            "pass_out" -> {
                val d = hypot(dx - tr.lastX(), dy - tr.lastY()); val sp = rng.u(6.0, 9.0); val tt = d / sp
                Kin.moveTo(tr, 150, tr.lastX(), tr.lastY(), rng.u(1.1, 1.4), seg or Seg.HELD)
                val vz = (rng.u(1.2, 1.6) - tr.lastZ()) / tt + 0.5 * Court.G * tt
                Kin.toss(tr, (dx - tr.lastX()) / tt, (dy - tr.lastY()) / tt, vz, (tt * 1000).toLong(), Seg.PASS)
            }
            "overhead_out" -> {
                Kin.moveTo(tr, rng.u(300.0, 600.0).toLong(), tr.lastX(), tr.lastY(), rng.u(2.0, 2.5), seg or Seg.HELD)
                Kin.hold(tr, rng.u(400.0, 1500.0).toLong(), seg or Seg.HELD, rng, 0.03)
                val d = hypot(dx - tr.lastX(), dy - tr.lastY())
                Kin.moveTo(tr, (d / rng.u(1.2, 2.0) * 1000).toLong(), dx, dy, rng.u(1.0, 1.3), seg or Seg.HELD)
            }
            else -> { // hold_near_rim: a kid holds it up under the rim briefly, then walks away
                Kin.moveTo(tr, rng.u(400.0, 800.0).toLong(), rng.u(-0.4, 0.4), rng.u(0.0, 0.7), rng.u(1.2, 1.5), seg or Seg.HELD)
                Kin.moveTo(tr, rng.u(300.0, 700.0).toLong(), tr.lastX(), tr.lastY(), rng.u(2.1, 2.6), seg or Seg.HELD)
                Kin.hold(tr, rng.u(300.0, 1500.0).toLong(), seg or Seg.HELD, rng, 0.03)
                Kin.moveTo(tr, rng.u(300.0, 800.0).toLong(), tr.lastX(), tr.lastY(), rng.u(1.0, 1.3), seg or Seg.HELD)
                val d = hypot(dx - tr.lastX(), dy - tr.lastY())
                Kin.moveTo(tr, (d / rng.u(1.2, 2.0) * 1000).toLong(), dx, dy, rng.u(1.0, 1.3), seg or Seg.HELD, smooth = false)
            }
        }
        if (endAway) {
            // walk on out of the picture
            val (ex, ey) = courtPoint(9.0, 12.0, 2.0)
            Kin.moveTo(tr, rng.u(1500.0, 2500.0).toLong(), ex, ey, rng.u(1.0, 1.3), seg or Seg.HELD, smooth = false)
        }
    }

    // ---------------- non-shot activity ----------------

    fun dribbleUnder(group: String, tStart: Long, dur: Long, kind: String = "dribble_under"): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        val (sx, sy) = courtPoint(6.0, 9.0, 1.0)
        tr.add(sx, sy, 0.9, Seg.DRIBBLE or Seg.HELD)
        val hand = rng.u(0.55, 1.0); val per = rng.u(0.4, 0.7)
        Kin.dribble(tr, rng.u(1500.0, 2500.0).toLong(), rng.u(-1.2, 1.2), rng.u(0.0, 1.5), hand, per, Seg.DRIBBLE)
        var left = dur
        while (left > 0) {
            val seg = min(left, rng.u(600.0, 1500.0).toLong())
            Kin.dribble(tr, seg, rng.u(-1.5, 1.5), rng.u(-0.1, 2.0), hand, per, Seg.DRIBBLE)
            left -= seg
            if (rng.chance(0.15)) { // pick it up, hold it high (look at the rim), keep dribbling
                Kin.moveTo(tr, 300, tr.lastX(), tr.lastY(), rng.u(1.8, 2.5), Seg.HOLD_HIGH or Seg.HELD)
                Kin.hold(tr, rng.u(200.0, 900.0).toLong(), Seg.HOLD_HIGH or Seg.HELD, rng, 0.03)
                Kin.moveTo(tr, 400, tr.lastX(), tr.lastY(), hand, Seg.DRIBBLE or Seg.HELD)
            }
        }
        val (ex, ey) = courtPoint(8.0, 11.0, 2.0)
        Kin.dribble(tr, rng.u(2000.0, 3000.0).toLong(), ex, ey, hand, per, Seg.DRIBBLE)
        return EventLabel(kind, tag, tStart, tr.tEnd, group).also { scene.events += it }
    }

    /** Dribbling between the camera and the hoop, close to the camera: big ball, may look "above the rim". */
    fun dribbleNearCam(group: String, tStart: Long, dur: Long): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        val cam = scene.cam
        val k = rng.u(0.15, 0.5)
        val bx = cam.px * (1 - k); val by = max(0.3, cam.py * (1 - k))
        val px = -cam.py; val py = cam.px; val pn = hypot(px, py)
        val off = rng.u(-1.0, 1.0)
        tr.add(bx + off * px / pn + 3, by, 0.9, Seg.DRIBBLE or Seg.HELD)
        val hand = rng.u(0.6, 1.1); val per = rng.u(0.4, 0.7)
        Kin.dribble(tr, 1500, bx + off * px / pn, by + off * py / pn, hand, per, Seg.DRIBBLE)
        var left = dur
        while (left > 0) {
            val s = min(left, 1000L)
            Kin.dribble(tr, s, bx + rng.u(-1.0, 1.0) * px / pn, max(0.2, by + rng.u(-1.0, 1.0) * py / pn), hand, per, Seg.DRIBBLE)
            left -= s
            if (rng.chance(0.25)) { Kin.moveTo(tr, 300, tr.lastX(), tr.lastY(), rng.u(1.2, 2.2), Seg.HOLD_HIGH or Seg.HELD); Kin.hold(tr, rng.u(200.0, 800.0).toLong(), Seg.HOLD_HIGH or Seg.HELD, rng, 0.03); Kin.moveTo(tr, 300, tr.lastX(), tr.lastY(), hand, Seg.DRIBBLE or Seg.HELD) }
        }
        Kin.dribble(tr, 2000, tr.lastX() + 4 * rng.sign(), tr.lastY() + 1, hand, per, Seg.DRIBBLE)
        return EventLabel("dribble_near_cam", tag, tStart, tr.tEnd, group).also { scene.events += it }
    }

    fun carry(group: String, tStart: Long): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        val cam = scene.cam
        // a straight walk across the view at a random distance from the camera
        val k = rng.u(0.1, 1.4) // 0 = at the camera, 1 = at the hoop, >1 = behind it (off court)
        val cx = cam.px * (1 - k); val cy = max(0.0, cam.py * (1 - k))
        val px = -cam.py; val py = cam.px; val pn = hypot(px, py)
        val L = rng.u(3.0, 6.0)
        val high = rng.chance(0.3)
        val z = if (high) rng.u(1.9, 2.5) else rng.u(0.9, 1.4)
        tr.add(cx - L * px / pn, max(0.0, cy - L * py / pn), z, Seg.CARRY or Seg.HELD)
        val sp = rng.u(1.0, 2.0)
        Kin.moveTo(tr, (2 * L / sp * 1000).toLong(), cx + L * px / pn, max(0.0, cy + L * py / pn), z + rng.u(-0.2, 0.2), Seg.CARRY or Seg.HELD, smooth = false)
        return EventLabel(if (high) "carry_overhead" else "carry", tag, tStart, tr.tEnd, group).also { scene.events += it }
    }

    /** Picks the ball up under the hoop, lifts it high, carries it away, lowers it (cf. TrackerScenarios). */
    fun liftWalk(group: String, tStart: Long): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        tr.add(rng.u(-0.8, 0.8), rng.u(0.0, 1.2), Court.BALL_R, Seg.REST)
        Kin.hold(tr, rng.u(800.0, 2500.0).toLong(), Seg.REST, rng, 0.0)
        Kin.moveTo(tr, rng.u(500.0, 1000.0).toLong(), tr.lastX(), tr.lastY(), rng.u(1.0, 1.3), Seg.CARRY or Seg.HELD)
        Kin.moveTo(tr, rng.u(500.0, 1200.0).toLong(), tr.lastX(), tr.lastY(), rng.u(2.0, 2.5), Seg.HOLD_HIGH or Seg.HELD)
        val (ex, ey) = courtPoint(3.0, 5.0, 1.0)
        Kin.moveTo(tr, rng.u(1000.0, 2000.0).toLong(), ex, ey, tr.lastZ(), Seg.CARRY or Seg.HELD)
        Kin.moveTo(tr, rng.u(800.0, 1500.0).toLong(), ex + rng.u(-1.0, 1.0), ey + 1, rng.u(0.9, 1.2), Seg.CARRY or Seg.HELD)
        val (fx, fy) = courtPoint(9.0, 12.0, 2.0)
        Kin.moveTo(tr, 2000, fx, fy, 1.1, Seg.CARRY or Seg.HELD, smooth = false)
        return EventLabel("lift_walk", tag, tStart, tr.tEnd, group).also { scene.events += it }
    }

    /** A kid holds the ball up under the rim (tries to touch the net), then walks off. */
    fun holdHigh(group: String, tStart: Long): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        val (sx, sy) = courtPoint(5.0, 8.0, 1.0)
        tr.add(sx, sy, 1.0, Seg.CARRY or Seg.HELD)
        Kin.moveTo(tr, rng.u(1500.0, 3000.0).toLong(), rng.u(-0.4, 0.4), rng.u(0.0, 0.8), rng.u(1.0, 1.3), Seg.CARRY or Seg.HELD, smooth = false)
        repeat(1 + rng.int(3)) {
            Kin.moveTo(tr, rng.u(250.0, 500.0).toLong(), tr.lastX() + rng.u(-0.1, 0.1), tr.lastY(), rng.u(2.2, 2.75), Seg.HOLD_HIGH or Seg.HELD)
            Kin.hold(tr, rng.u(100.0, 800.0).toLong(), Seg.HOLD_HIGH or Seg.HELD, rng, 0.03)
            Kin.moveTo(tr, rng.u(250.0, 500.0).toLong(), tr.lastX(), tr.lastY(), rng.u(1.0, 1.4), Seg.HOLD_HIGH or Seg.HELD)
        }
        val (ex, ey) = courtPoint(8.0, 11.0, 2.0)
        Kin.moveTo(tr, rng.u(2000.0, 3500.0).toLong(), ex, ey, 1.1, Seg.CARRY or Seg.HELD, smooth = false)
        return EventLabel("hold_high", tag, tStart, tr.tEnd, group).also { scene.events += it }
    }

    fun netSwing(group: String, tStart: Long): EventLabel {
        val tag = scene.newTag(group)
        val f = NetSwing(tag, tStart, tStart + rng.u(1500.0, 5000.0).toLong(), rng.nextLong())
        scene.fakes += f
        return EventLabel("net_swing", tag, tStart, f.t1, group).also { scene.events += it }
    }

    /** A ball lying still on the floor, somewhere the camera's crop can see it if possible. */
    fun floorRest(group: String, tStart: Long, dur: Long, kind: String = "floor_rest"): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        val o = DoubleArray(3)
        var bx = 0.0; var by = 0.5
        for (i in 0 until 40) {
            val x = rng.u(-6.0, 6.0); val y = rng.u(-10.0, 8.0)
            if (y > Court.BOARD_Y - 0.2 && y < Court.BOARD_Y + 0.2) continue
            bx = x; by = y
            if (scene.cam.project(x, y, Court.BALL_R, o) && o[0] > scene.roi.x && o[0] < scene.roi.x + scene.roi.w && o[1] > scene.roi.y && o[1] < scene.roi.y + scene.roi.h) break
        }
        tr.add(bx, by, Court.BALL_R, Seg.REST)
        Kin.hold(tr, dur, Seg.REST, rng, 0.0)
        Kin.moveTo(tr, 600, bx, by, 1.1, Seg.CARRY or Seg.HELD)
        Kin.moveTo(tr, 3000, bx + rng.u(-6.0, 6.0), by + rng.u(4.0, 8.0), 1.1, Seg.CARRY or Seg.HELD, smooth = false)
        return EventLabel(kind, tag, tStart, tr.tEnd, group).also { scene.events += it }
    }

    fun pass(group: String, tStart: Long): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        val (ax, ay) = courtPoint(1.0, 7.0, 0.3)
        val (bx, by) = courtPoint(1.0, 7.0, 0.3)
        val toss = rng.chance(0.3)
        val z0 = rng.u(1.0, 1.6)
        tr.add(ax, ay, z0, Seg.PASS or Seg.HELD)
        Kin.hold(tr, 300, Seg.PASS or Seg.HELD, rng)
        val d = hypot(bx - ax, by - ay)
        val tt = if (toss) rng.u(0.6, 1.0) else d / rng.u(5.0, 9.0)
        val zEnd = rng.u(1.0, 1.6)
        val vz = if (toss) min((rng.u(2.3, 2.8) - z0) * 2 / tt * 1.0, sqrt(2 * Court.G * (2.8 - z0))) else (zEnd - z0) / tt + 0.5 * Court.G * tt
        Kin.toss(tr, (bx - ax) / tt, (by - ay) / tt, vz, (tt * 1000).toLong(), Seg.PASS)
        Kin.hold(tr, 300, Seg.PASS or Seg.HELD, rng)
        val (ex, ey) = courtPoint(9.0, 12.0, 2.0)
        Kin.moveTo(tr, 2500, ex, ey, 1.1, Seg.CARRY or Seg.HELD, smooth = false)
        return EventLabel(if (toss) "toss" else "pass", tag, tStart, tr.tEnd, group).also { scene.events += it }
    }

    /** A loose ball rolling or bouncing across the floor near the hoop. */
    fun loose(group: String, tStart: Long, bounce: Boolean): EventLabel {
        val tag = scene.newTag(group)
        val tr = Track(tag, tStart); scene.tracks += tr
        val side = rng.sign()
        val sx = side * rng.u(2.0, 4.0); val sy = rng.u(0.2, 3.0)
        tr.add(sx, sy, if (bounce) rng.u(1.5, 2.8) else Court.BALL_R, if (bounce) Seg.BOUNCE else Seg.ROLL)
        val sp = rng.u(1.0, 3.0)
        val vx = -side * sp; val vy = rng.u(-0.5, 0.5)
        fly(tr, vx, vy, if (bounce) rng.u(-1.0, 1.0) else 0.0, flight, rng, Catch.FLOOR, 1.0, 5000, 0.0, 1.0, false)
        val (ex, ey) = courtPoint(9.0, 12.0, 2.0)
        Kin.moveTo(tr, 400, tr.lastX(), tr.lastY(), 1.1, Seg.CARRY or Seg.HELD)
        Kin.moveTo(tr, 2500, ex, ey, 1.1, Seg.CARRY or Seg.HELD, smooth = false)
        return EventLabel(if (bounce) "loose_bounce" else "loose_roll", tag, tStart, tr.tEnd, group).also { scene.events += it }
    }
}

object Cases {
    val NONSHOT = listOf("dribble_under" to 2.0, "dribble_near_cam" to 1.0, "carry" to 1.5, "lift_walk" to 1.0, "hold_high" to 1.0,
        "net_swing" to (if (CLEAN) 0.0 else 1.5), "floor_rest" to 1.0, "pass" to 1.0, "loose" to 1.0)
    val STALE_E = listOf("shot" to 1.5, "shot_quick" to 1.5, "shots3" to 1.0, "shot_cut" to 1.5, "dribble_under" to 1.0, "carry" to 0.5, "net_swing" to (if (CLEAN) 0.0 else 1.0), "floor_rest" to 0.5, "lift_walk" to 0.5, "hold_high" to 0.5, "pass" to 0.5)
    val TWO_B = listOf("dribble_under" to 1.5, "loose_roll" to 1.0, "loose_bounce" to 1.0, "pass" to 1.0, "rest" to 1.0, "other_shot" to 1.5, "hold_high" to 0.5)

    fun nonShot(b: Builder, kind: String, group: String, t: Long): EventLabel = when (kind) {
        "dribble_under" -> b.dribbleUnder(group, t, b.rng.u(2500.0, 8000.0).toLong())
        "dribble_near_cam" -> b.dribbleNearCam(group, t, b.rng.u(2500.0, 6000.0).toLong())
        "carry" -> b.carry(group, t)
        "lift_walk" -> b.liftWalk(group, t)
        "hold_high" -> b.holdHigh(group, t)
        "net_swing" -> b.netSwing(group, t)
        "floor_rest" -> b.floorRest(group, t, b.rng.u(4000.0, 12000.0).toLong())
        "pass" -> b.pass(group, t)
        else -> b.loose(group, t, b.rng.chance(0.5))
    }

    fun newScene(seed: Long, rng: Rng, preset: String? = null): Scene {
        val cam = if (preset != null) Cam.sample(rng, preset) else Cam.sample(rng)
        val rim0 = cam.rimBox()
        // the user's / RimKeeper's box is never exactly on the ring
        val w = rim0.w * (1 + rng.gauss() * 0.03).toFloat()
        val rim = Box(r1(rim0.x + rng.gauss() * 0.03 * rim0.w - (w - rim0.w) / 2), r1(rim0.y + rng.gauss() * 0.04 * rim0.w), r1(w.toDouble()), r1(0.6 * w))
        val roi = Roi.aroundRim(rim, 1920, 1080, 640)
        return Scene(seed, cam, rim, roi, Noise(rng))
    }
    private fun r1(v: Double) = (Math.round(v * 10) / 10.0).toFloat()
    private fun r1(v: Float) = r1(v.toDouble())

    /** Environment noise sources common to every case of a session. */
    fun environment(s: Scene, rng: Rng, tEnd: Long) {
        s.fakes += RandomFP(-1, 0, tEnd, rng.nextLong(), s.noise.pFP, s.roi)
        if (rng.chance(0.12) && !CLEAN) {
            // static false positive somewhere in the crop (lamp, sign); sometimes above the rim
            // (real replays show long-lived static detections below the rim - balls on the floor - but none above it)
            val above = rng.chance(0.3)
            s.fakes += StaticFP(-2, 0, tEnd, rng.nextLong(), rng.u(-2.8, 2.8), if (above) rng.u(-2.4, -0.5) else rng.u(0.5, 2.8), rng.u(0.25, 0.7), rng.u(0.3, 0.95))
        }
    }

    /** Builds a random fuzz case from its seed. */
    fun build(seed: Long, forceKind: String? = null): Scene {
        val rng = Rng(seed)
        val s = newScene(seed, rng)
        val b = Builder(s, rng)
        val kind = forceKind ?: rng.pickW(listOf("single" to 0.40, "nonshot" to 0.20, "stale" to 0.20, "twoball" to 0.15, "blind" to 0.05))
        s.kind = kind
        val t0 = 1000L + rng.u(500.0, 2000.0).toLong()
        when (kind) {
            "single" -> { val x = b.shot("X", t0); s.detail = x.type }
            "nonshot" -> { val k = rng.pickW(NONSHOT); val e = Cases.nonShot(b, k, "E", t0); s.detail = e.kind }
            "stale" -> {
                // E happens, its ball leaves the picture, then (after a gap) shot X. X's frames are identical with and without E.
                val ek = rng.pickW(STALE_E)
                val eEnd: Long
                when (ek) {
                    "shot" -> { b.shot("E", t0); eEnd = s.tracks.last().tEnd; s.detail = "shot>" }
                    "shot_quick" -> { b.shot("E", t0, retrieval = "pass_out", endAway = false); eEnd = s.tracks.last().tEnd; s.detail = "shot_quick>" }
                    "shot_cut" -> {
                        // the ball vanishes for good somewhere around the rim (tracker left ARMED / PENDING / reacquiring)
                        val e = b.shot("E", t0)
                        val tr = s.tracks.last()
                        tr.truncateAt(e.tArrive + rng.u(-200.0, 700.0).toLong())
                        s.events.removeIf { it.tag == e.tag && it.kind.startsWith("rebound") }
                        e.tEnd = tr.tEnd + 1800
                        eEnd = tr.tEnd; s.detail = "shot_cut>"
                    }
                    "shots3" -> {
                        var t = t0
                        repeat(3) { val e = b.shot("E", t, retrieval = "pass_out", endAway = false); t = max(e.tEnd, s.tracks.last().tEnd) + rng.u(300.0, 1500.0).toLong() }
                        eEnd = s.tracks.last().tEnd; s.detail = "shots3>"
                    }
                    else -> { val e = nonShot(b, ek, "E", t0); eEnd = max(e.t1, s.lastTime()); s.detail = e.kind + ">" }
                }
                val gap = if (ek.startsWith("shot")) rng.u(300.0, 4000.0).toLong() else rng.u(1000.0, 5000.0).toLong()
                val x = b.shot("X", eEnd + gap)
                s.detail += x.type + " gap=" + gap
            }
            "twoball" -> {
                val x = b.shot("X", t0)
                val bk = rng.pickW(TWO_B)
                // B is active around X's arrival at the rim
                val tb = x.tArrive - rng.u(0.0, 2500.0).toLong()
                when (bk) {
                    "other_shot" -> b.shot("B", 0, releaseAt = x.tRelease + rng.u(200.0, 1500.0).toLong()) // a second shooter, released 0.2-1.5 s after X
                    "rest" -> b.floorRest("B", 500L.coerceAtLeast(tb - 3000), rng.u(6000.0, 10000.0).toLong(), "rest")
                    "loose_roll" -> b.loose("B", max(500L, tb), false)
                    "loose_bounce" -> b.loose("B", max(500L, tb), true)
                    else -> nonShot(b, bk, "B", max(500L, tb))
                }
                s.detail = x.type + "+" + bk
            }
            "blind" -> {
                val x = b.shot("X", t0)
                s.blackoutFrom = x.tArrive + rng.u(-300.0, 800.0).toLong()
                s.detail = x.type
            }
        }
        environment(s, rng, s.lastTime())
        return s
    }
}
