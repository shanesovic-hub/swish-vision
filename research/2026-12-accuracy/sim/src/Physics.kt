package swishsim

import kotlin.math.*

/** SplitMix64: small, fast, deterministic. */
class Rng(seed: Long) {
    private var s = seed
    fun nextLong(): Long {
        s += -7046029254386353131L
        var z = s
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }
    fun d(): Double = (nextLong() ushr 11) * (1.0 / (1L shl 53))
    fun u(a: Double, b: Double) = a + (b - a) * d()
    fun gauss(): Double {
        val u1 = max(1e-12, d()); val u2 = d()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }
    fun chance(p: Double) = d() < p
    fun int(n: Int): Int = ((nextLong() ushr 1) % n).toInt()
    fun <T> pick(xs: List<T>): T = xs[int(xs.size)]
    fun sign() = if (chance(0.5)) 1.0 else -1.0
    /** weighted choice */
    fun <T> pickW(xs: List<Pair<T, Double>>): T {
        val tot = xs.sumOf { it.second }
        var r = d() * tot
        for ((v, w) in xs) { r -= w; if (r <= 0) return v }
        return xs.last().first
    }
    companion object {
        fun mix(a: Long, b: Long): Long = Rng(a * 0x9E3779B97F4A7C15uL.toLong() + b).nextLong()
    }
}

/** World: metres. Origin on the floor under the rim centre; x along the backboard, y out onto the court, z up. */
object Court {
    const val G = 9.81
    const val RIM_Z = 3.05
    const val RIM_R = 0.2286          // inner radius (18 in diameter)
    const val TUBE = 0.008            // rim rod radius
    const val RC = RIM_R + TUBE       // tube-centre circle
    const val RIM_OUT = RIM_R + 2 * TUBE
    const val BALL_R = 0.1195         // 9.4 in diameter
    const val BOARD_Y = -0.38         // front face of the backboard (rim inner edge 0.15 m in front)
    const val BOARD_HALF_W = 0.915
    const val BOARD_BOTTOM = 2.90
    const val BOARD_TOP = 3.97
    const val NET_LEN = 0.45
    const val NET_BOTTOM_R = 0.15
    fun netR(z: Double): Double { // net radius at height z
        val f = ((RIM_Z - z) / NET_LEN).coerceIn(0.0, 1.0)
        return RIM_R + (NET_BOTTOM_R - RIM_R) * f
    }
}

/** Segment kinds stored per track sample (low byte); flags above. */
object Seg {
    const val NONE = 0; const val PREDRIBBLE = 1; const val LIFT = 2; const val FLIGHT = 3; const val LOOSE = 4
    const val RETRIEVE = 5; const val DRIBBLE = 6; const val CARRY = 7; const val REST = 8; const val PASS = 9
    const val ROLL = 10; const val BOUNCE = 11; const val HOLD_HIGH = 12
    const val HELD = 0x100; const val IN_NET = 0x200
    val names = mapOf(NONE to "none", PREDRIBBLE to "predribble", LIFT to "lift", FLIGHT to "flight", LOOSE to "loose",
        RETRIEVE to "retrieve", DRIBBLE to "dribble", CARRY to "carry", REST to "rest", PASS to "pass", ROLL to "roll",
        BOUNCE to "bounce", HOLD_HIGH to "hold_high")
    fun name(s: Int) = names[s and 0xff] ?: "?"
}

const val DT_REC = 5L

/** A ball's 3D path sampled every 5 ms. */
class Track(val tag: Int, val t0: Long) {
    private var cap = 1024
    var n = 0; private set
    var xs = FloatArray(cap); var ys = FloatArray(cap); var zs = FloatArray(cap); var seg = IntArray(cap)
    fun add(x: Double, y: Double, z: Double, s: Int) {
        if (n == cap) { cap *= 2; xs = xs.copyOf(cap); ys = ys.copyOf(cap); zs = zs.copyOf(cap); seg = seg.copyOf(cap) }
        xs[n] = x.toFloat(); ys[n] = y.toFloat(); zs[n] = z.toFloat(); seg[n] = s; n++
    }
    val tEnd get() = t0 + (n - 1) * DT_REC
    /** Ball leaves the scene at t (vanishes: occluded, out of view). */
    fun truncateAt(t: Long) { n = max(1, min(n, ((t - t0) / DT_REC).toInt())) }
    val tNext get() = t0 + n * DT_REC
    fun lastX() = xs[n - 1].toDouble(); fun lastY() = ys[n - 1].toDouble(); fun lastZ() = zs[n - 1].toDouble()
    /** Position at time t into out[0..2]; returns segment flags or -1 if absent. */
    fun at(t: Long, out: DoubleArray): Int {
        if (n == 0 || t < t0 || t > tEnd) return -1
        val k = (t - t0) / DT_REC
        val i = k.toInt()
        if (i >= n - 1) { out[0] = xs[n - 1].toDouble(); out[1] = ys[n - 1].toDouble(); out[2] = zs[n - 1].toDouble(); return seg[n - 1] }
        val f = ((t - t0) - k * DT_REC) / DT_REC.toDouble()
        out[0] = xs[i] + (xs[i + 1] - xs[i]) * f
        out[1] = ys[i] + (ys[i + 1] - ys[i]) * f
        out[2] = zs[i] + (zs[i + 1] - zs[i]) * f
        return seg[i]
    }
    fun segAt(t: Long): Int { if (n == 0 || t < t0 || t > tEnd) return -1; return seg[min(n - 1, ((t - t0) / DT_REC).toInt())] }
}

class FlightParams(
    val eRim: Double, val fRim: Double, val eBoard: Double, val fBoard: Double, val eFloor: Double,
    val netSpeed: Double,
)

enum class Catch { AIR, BOUNCE, FLOOR }

class FlightInfo {
    var tRelease = 0L
    var tArrive = -1L; var tGone = -1L; var tFloor = -1L; var tCatch = -1L; var tMade = -1L
    var made = false
    var rimContacts = 0; var firstRimT = -1L; var lastRimT = -1L; var firstRimX = 0.0; var firstRimY = 0.0
    var boardContacts = 0; var boardBeforeRim = false
    var partlyIn = false
    var stuck = false
    var minDist = 99.0
    var outcome = ""
    var caughtHow = ""
}

/**
 * Ball flight from the track's last position with initial velocity (vx,vy,vz). Integrates at 1 ms with
 * rim (torus), backboard, net (inside: drag; outside: soft push) and floor contacts, until caught per [catch]
 * or [maxMs]. Appends samples to [tr]. [shotDir] (unit, horizontal) labels front/back rim.
 */
fun fly(tr: Track, vx0: Double, vy0: Double, vz0: Double, p: FlightParams, rng: Rng, catch: Catch, catchH: Double,
        maxMs: Long, shotDx: Double, shotDy: Double, isShot: Boolean): FlightInfo {
    val info = FlightInfo()
    info.tRelease = tr.tNext
    var x = tr.lastX(); var y = tr.lastY(); var z = tr.lastZ()
    var vx = vx0; var vy = vy0; var vz = vz0
    val dt = 0.001
    var inNet = false
    var rimTouching = false; var boardTouching = false
    var restMs = 0L
    var floorRestTarget = rng.u(1200.0, 3500.0).toLong()
    var tms = 0L
    val t0 = tr.tNext
    var everNearRim = false
    var leftRimArea = false
    var stuckMs = 0L
    var wedges = 0
    while (tms < maxMs) {
        tms++
        vz -= Court.G * dt
        x += vx * dt; y += vy * dt; z += vz * dt
        val tNow = t0 + tms
        // rim
        val rho = sqrt(x * x + y * y)
        if (rho > 1e-9 && abs(z - Court.RIM_Z) < 0.2) {
            val qx = Court.RC * x / rho; val qy = Court.RC * y / rho
            val nx = x - qx; val ny = y - qy; val nz = z - Court.RIM_Z
            val dist = sqrt(nx * nx + ny * ny + nz * nz)
            val lim = Court.BALL_R + Court.TUBE
            if (dist < lim) {
                val hx = nx / dist; val hy = ny / dist; val hz = nz / dist
                val vn = vx * hx + vy * hy + vz * hz
                if (vn < 0) {
                    var tx = vx - vn * hx; var ty = vy - vn * hy; var tz = vz - vn * hz
                    tx *= p.fRim; ty *= p.fRim; tz *= p.fRim
                    val vn2 = -p.eRim * vn
                    vx = tx + vn2 * hx; vy = ty + vn2 * hy; vz = tz + vn2 * hz
                }
                x = qx + hx * lim; y = qy + hy * lim; z = Court.RIM_Z + hz * lim
                if (!rimTouching) {
                    info.rimContacts++
                    if (info.firstRimT < 0) { info.firstRimT = tNow; info.firstRimX = qx; info.firstRimY = qy; if (info.boardContacts > 0) info.boardBeforeRim = true }
                    info.lastRimT = tNow
                }
                rimTouching = true
            } else rimTouching = false
        } else rimTouching = false
        // backboard
        if (y - Court.BALL_R < Court.BOARD_Y && y > Court.BOARD_Y - 0.1 && abs(x) < Court.BOARD_HALF_W && z > Court.BOARD_BOTTOM && z < Court.BOARD_TOP) {
            if (vy < 0) { vy = -p.eBoard * vy; vx *= p.fBoard; vz *= p.fBoard }
            y = Court.BOARD_Y + Court.BALL_R
            if (!boardTouching) { info.boardContacts++; if (info.firstRimT < 0 && !info.made) info.boardBeforeRim = true }
            boardTouching = true
        } else boardTouching = false
        // net
        val rho2 = sqrt(x * x + y * y)
        if (!inNet && z < Court.RIM_Z - 0.01 && z > Court.RIM_Z - 0.12 && rho2 < Court.RIM_R && vz < 0) {
            inNet = true
        }
        if (rho2 < Court.RIM_R - 0.03 && z < Court.RIM_Z + 0.05 && z > Court.RIM_Z - 0.15) info.partlyIn = true
        if (inNet) {
            if (z > Court.RIM_Z - Court.NET_LEN - 0.08) {
                val k = min(1.0, 30.0 * dt)
                vz += (-p.netSpeed - vz) * k
                vx *= (1 - 10 * dt); vy *= (1 - 10 * dt)
                vx -= x * 25 * dt; vy -= y * 25 * dt
                if (!info.made && z < Court.RIM_Z - 0.30) { info.made = true; info.tMade = tNow }
            } else inNet = false
            if (z > Court.RIM_Z + 0.05) inNet = false
        } else if (z < Court.RIM_Z - 0.03 && z > Court.RIM_Z - Court.NET_LEN) {
            val r = Court.netR(z)
            if (rho2 < r + Court.BALL_R && rho2 > r - 0.03 && rho2 > 1e-6) {
                val hx = x / rho2; val hy = y / rho2
                val vr = vx * hx + vy * hy
                if (vr < 0) { vx -= 1.2 * vr * hx; vy -= 1.2 * vr * hy }
                vx *= (1 - 2 * dt); vy *= (1 - 2 * dt); vz *= (1 - 3 * dt)
                x = hx * (r + Court.BALL_R); y = hy * (r + Court.BALL_R)
            }
        }
        // floor
        if (z < Court.BALL_R) {
            z = Court.BALL_R
            if (vz < 0) {
                if (info.tFloor < 0) info.tFloor = tNow
                vz = -p.eFloor * vz
                vx *= 0.9; vy *= 0.9
                if (vz < 0.35) vz = 0.0
            }
        }
        if (z <= Court.BALL_R + 1e-6 && vz == 0.0) {
            val hs = sqrt(vx * vx + vy * vy)
            if (hs > 1e-6) { val ns = max(0.0, hs - 0.6 * dt); vx *= ns / hs; vy *= ns / hs }
        }
        // a ball wedged between rim and board (or balanced on the rim): rare in reality; after 1.2 s a player knocks it loose
        // (no spin in this model, so a slow ball can settle in the rim/board wedge far more often than real balls do:
        //  after 250 ms at rest it rolls off sideways; only a ball that keeps settling is labelled "stuck")
        if (z > Court.RIM_Z - 0.2 && vx * vx + vy * vy + vz * vz < 0.09) {
            stuckMs++
            if (stuckMs > 250) { wedges++; if (wedges >= 3) info.stuck = true; vx += rng.sign() * rng.u(0.5, 1.0); vy += rng.u(0.3, 0.8); vz += 0.4; stuckMs = 0 }
        } else stuckMs = 0
        // bookkeeping
        val dRim = sqrt(x * x + y * y + (z - Court.RIM_Z) * (z - Court.RIM_Z))
        if (dRim < info.minDist) info.minDist = dRim
        if (isShot && info.tArrive < 0 && dRim < 1.0) info.tArrive = tNow
        if (dRim < 1.0) everNearRim = true
        if (isShot && info.tGone < 0 && (info.tArrive >= 0 || vz < 0) && z < 1.8) { info.tGone = tNow; leftRimArea = true }
        if (tms % DT_REC == 0L) tr.add(x, y, z, (if (leftRimArea || !isShot) Seg.LOOSE else Seg.FLIGHT) or (if (inNet) Seg.IN_NET else 0))
        // catching
        val nearNet = rho2 < 0.45 && z > 2.2
        val sinceRim = info.firstRimT < 0 || tNow - info.lastRimT > 80
        when (catch) {
            Catch.AIR -> if (isShot && !inNet && !nearNet && sinceRim && vz < 0 && z < catchH && z > 1.9 && (info.tArrive >= 0 || info.boardContacts > 0) && rho2 > 0.4) {
                info.tCatch = tNow; info.caughtHow = "air"; break
            }
            Catch.BOUNCE -> if (info.tFloor >= 0 && vz < 0 && z < catchH && z > 0.5) { info.tCatch = tNow; info.caughtHow = "bounce"; break }
            Catch.FLOOR -> {}
        }
        if (info.tFloor >= 0) {
            val sp = sqrt(vx * vx + vy * vy + vz * vz)
            if (sp < 0.4 && z < Court.BALL_R + 0.02) restMs++
            if (catch != Catch.FLOOR && tNow - info.tFloor > 2500) { info.tCatch = tNow; info.caughtHow = "late"; break }
            if (catch == Catch.FLOOR && (restMs > floorRestTarget || tNow - info.tFloor > 6000)) { info.tCatch = tNow; info.caughtHow = "floor"; break }
        }
    }
    if (info.tCatch < 0) { info.tCatch = t0 + tms; info.caughtHow = "timeout" }
    if (isShot && info.tGone < 0) info.tGone = info.tCatch
    if (info.stuck) info.outcome = "stuck"
    // outcome label
    val span = if (info.firstRimT >= 0) info.lastRimT - info.firstRimT else 0
    if (!info.stuck) info.outcome = if (info.made) {
        when {
            info.rimContacts == 0 && info.boardContacts == 0 -> "swish"
            info.boardBeforeRim || (info.rimContacts == 0 && info.boardContacts > 0) -> "bank_in"
            info.rimContacts >= 3 && span > 400 -> "roll_in"
            else -> "rim_in"
        }
    } else {
        when {
            info.rimContacts == 0 && info.boardContacts == 0 -> if (info.minDist < 0.6) "airball_near" else "airball"
            info.rimContacts == 0 -> "board_miss"
            info.rimContacts >= 3 && span > 400 && info.partlyIn -> "roll_out"
            info.partlyIn -> "rim_out"
            info.firstRimX * shotDx + info.firstRimY * shotDy < 0 -> "front_rim"
            else -> "back_rim"
        }
    }
    return info
}

/** Kinematic helpers: ball moved by a player. */
object Kin {
    fun hold(tr: Track, ms: Long, seg: Int, rng: Rng, sway: Double = 0.01) {
        val x = tr.lastX(); val y = tr.lastY(); val z = tr.lastZ()
        val ph = rng.u(0.0, 6.28)
        var t = 0L
        while (t < ms) { t += DT_REC; val s = sin(ph + t / 180.0) * sway; tr.add(x + s, y, z + s * 0.5, seg) }
    }
    fun moveTo(tr: Track, ms: Long, x1: Double, y1: Double, z1: Double, seg: Int, smooth: Boolean = true) {
        val x0 = tr.lastX(); val y0 = tr.lastY(); val z0 = tr.lastZ()
        val n = max(1L, ms / DT_REC)
        for (i in 1..n) {
            var f = i / n.toDouble()
            if (smooth) f = f * f * (3 - 2 * f)
            tr.add(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, z0 + (z1 - z0) * f, seg)
        }
    }
    /** Dribble while walking from the current spot to (x1,y1). */
    fun dribble(tr: Track, ms: Long, x1: Double, y1: Double, hand: Double, period: Double, seg: Int) {
        val x0 = tr.lastX(); val y0 = tr.lastY(); val z0 = tr.lastZ()
        val n = max(1L, ms / DT_REC)
        // phase so that we start at the current height (going down)
        val c0 = ((z0 - Court.BALL_R) / (hand - Court.BALL_R)).coerceIn(0.0, 1.0)
        val phase0 = acos(c0) / PI
        for (i in 1..n) {
            val f = i / n.toDouble()
            val tt = i * DT_REC / 1000.0
            val ph = phase0 + tt / period
            var z = Court.BALL_R + (hand - Court.BALL_R) * abs(cos(PI * ph))
            // ease out of the dribble at the end so the next segment starts near hand height
            if (f > 0.97) z = max(z, hand * 0.9)
            tr.add(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, z, seg or Seg.HELD)
        }
    }
    /** Ballistic throw without collisions (passes). */
    fun toss(tr: Track, vx: Double, vy: Double, vz: Double, ms: Long, seg: Int) {
        var x = tr.lastX(); var y = tr.lastY(); var z = tr.lastZ(); var w = vz
        var t = 0L
        while (t < ms) {
            t += DT_REC
            val d = DT_REC / 1000.0
            w -= Court.G * d; x += vx * d; y += vy * d; z += w * d
            if (z < Court.BALL_R) { z = Court.BALL_R; w = -0.7 * w }
            tr.add(x, y, z, seg)
        }
    }
}
