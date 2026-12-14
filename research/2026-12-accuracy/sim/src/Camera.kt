package swishsim

import com.houseofswish.swishvision.core.Box
import kotlin.math.*

/** Pinhole camera, 1920x1080, square pixels, principal point at the centre. */
class Cam(val px: Double, val py: Double, val pz: Double, yaw: Double, pitch: Double, val f: Double, val preset: String) {
    val W = 1920.0; val H = 1080.0
    var fx = 0.0; var fy = 0.0; var fz = 0.0
    var rx = 0.0; var ry = 0.0; var rz = 0.0
    var ux = 0.0; var uy = 0.0; var uz = 0.0
    var yaw = yaw; var pitch = pitch
    init { orient() }
    fun orient() {
        fx = cos(pitch) * sin(yaw); fy = cos(pitch) * cos(yaw); fz = sin(pitch)
        // right = fwd x up(0,0,1)
        rx = fy; ry = -fx; rz = 0.0
        val rn = sqrt(rx * rx + ry * ry); rx /= rn; ry /= rn
        // camUp = right x fwd
        ux = ry * fz - rz * fy; uy = rz * fx - rx * fz; uz = rx * fy - ry * fx
    }
    /** Returns (u, v, depth) into out; false if behind the camera. */
    fun project(x: Double, y: Double, z: Double, out: DoubleArray): Boolean {
        val dx = x - px; val dy = y - py; val dz = z - pz
        val zc = dx * fx + dy * fy + dz * fz
        if (zc < 0.3) return false
        val xc = dx * rx + dy * ry + dz * rz
        val yc = dx * ux + dy * uy + dz * uz
        out[0] = W / 2 + f * xc / zc
        out[1] = H / 2 - f * yc / zc
        out[2] = zc
        return true
    }
    /** Apparent diameter (px) of a ball whose centre is at depth zc. */
    fun ballPx(zc: Double) = 2 * f * Court.BALL_R / sqrt(max(0.01, zc * zc - Court.BALL_R * Court.BALL_R))

    /** Point the camera so that the rim centre lands at (uT, vT). */
    fun aimRimAt(uT: Double, vT: Double) {
        val o = DoubleArray(3)
        val dx = 0 - px; val dy = 0 - py; val dz = Court.RIM_Z - pz
        yaw = atan2(dx, dy); pitch = atan2(dz, sqrt(dx * dx + dy * dy)); orient()
        repeat(6) {
            project(0.0, 0.0, Court.RIM_Z, o)
            yaw += atan((o[0] - uT) / f) * 0.9
            pitch -= atan((o[1] - vT) / f) * 0.9
            orient()
        }
    }

    /** The user's rim box: outer ring width, ring line 25% down, h = 0.6 w. */
    fun rimBox(): Box {
        val o = DoubleArray(3)
        var minU = 1e9; var maxU = -1e9
        for (i in 0 until 72) {
            val a = 2 * PI * i / 72
            project(Court.RIM_OUT * cos(a), Court.RIM_OUT * sin(a), Court.RIM_Z, o)
            minU = min(minU, o[0]); maxU = max(maxU, o[0])
        }
        project(0.0, 0.0, Court.RIM_Z, o)
        val w = maxU - minU
        return Box(minU.toFloat(), (o[1] - 0.15 * w).toFloat(), w.toFloat(), (0.6 * w).toFloat())
    }

    fun describe() = "%s pos=(%.2f,%.2f,%.2f) f=%.0f".format(preset, px, py, pz, f)

    companion object {
        val PRESETS = listOf("side", "front_diag", "front", "low", "far", "close")
        fun sample(rng: Rng, preset: String = rng.pick(PRESETS)): Cam {
            val az: Double; val dist: Double; val h: Double
            when (preset) {
                "side" -> { az = rng.sign() * rng.u(70.0, 92.0); dist = rng.u(5.0, 9.0); h = rng.u(1.0, 1.8) }
                "front_diag" -> { az = rng.sign() * rng.u(25.0, 65.0); dist = rng.u(5.0, 9.0); h = rng.u(1.0, 1.8) }
                "front" -> { az = rng.u(-20.0, 20.0); dist = rng.u(6.0, 10.0); h = rng.u(1.2, 1.8) }
                "low" -> { az = rng.u(-90.0, 90.0); dist = rng.u(4.0, 8.0); h = rng.u(0.25, 0.6) }
                "far" -> { az = rng.u(-90.0, 90.0); dist = rng.u(10.0, 13.0); h = rng.u(1.0, 1.8) }
                else -> { az = rng.u(-90.0, 90.0); dist = rng.u(3.8, 5.0); h = rng.u(1.0, 1.6) }
            }
            val a = Math.toRadians(az)
            val cam = Cam(dist * sin(a), dist * cos(a), h, 0.0, 0.0, rng.u(1300.0, 1600.0), preset)
            cam.aimRimAt(rng.u(600.0, 1320.0), rng.u(200.0, 430.0))
            return cam
        }
    }
}
