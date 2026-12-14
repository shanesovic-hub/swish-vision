package swishsim

import com.houseofswish.swishvision.core.Box
import com.houseofswish.swishvision.core.Detection
import com.houseofswish.swishvision.core.Roi
import kotlin.math.*

/** Per-session detector / camera-pipeline quality. */
/** -Dclean=true: no false detections of any kind and no "hard" detector sessions (isolates tracker logic). */
val CLEAN = System.getProperty("clean") == "true"

class Noise(rng: Rng) {
    /** 15% of sessions get a much worse detector (dusk, motion blur, old model): reported separately. */
    val hard = rng.chance(0.15) && !CLEAN
    val pBase = if (hard) rng.u(0.75, 0.92) else rng.u(0.85, 0.98)
    val pNet = if (hard) rng.u(0.15, 0.5) else rng.u(0.2, 0.8)
    val pRim = if (hard) rng.u(0.6, 0.9) else rng.u(0.8, 1.0)
    val burstEnter = if (hard) rng.u(0.01, 0.04) else rng.u(0.002, 0.015)
    val burstExit = rng.u(0.3, 0.7)
    val jitPos = rng.u(0.015, 0.05)
    val jitSize = rng.u(0.02, 0.06)
    val exposure = 1.0 / (if (hard) rng.u(50.0, 150.0) else rng.u(100.0, 500.0))
    val pFP = (if (rng.chance(0.5)) rng.u(0.0, 0.02) else 0.0).let { if (CLEAN) 0.0 else it }
    val dupP = if (CLEAN) 0.0 else 0.005
    val heldVis = rng.u(0.6, 1.0)
    val camPeriod = if (rng.chance(0.8)) 1000.0 / 30 else 1000.0 / 24
    /** The app analyses frames faster while the ball is near the rim (real replays: ~30 fps near the rim, 10-15 fps otherwise). */
    val fpsBusy = if (rng.chance(0.8)) rng.u(20.0, 30.0) else rng.u(10.0, 16.0)
    val fpsIdle = rng.u(10.0, 16.0)
    val procSigma = rng.u(0.1, 0.35)
    val stallP = rng.u(0.0, 0.008)
    val netFpAfterMake = (if (rng.chance(0.5)) rng.u(0.0, 0.6) else 0.0).let { if (CLEAN) 0.0 else it }
    fun describe() = "%spBase=%.2f pNet=%.2f pRim=%.2f burst=%.3f/%.2f jit=%.3f/%.3f fps=%.1f/%.1f fp=%.3f".format(if (hard) "HARD " else "", pBase, pNet, pRim, burstEnter, burstExit, jitPos, jitSize, fpsBusy, fpsIdle, pFP)
}

/** Image-space false detections. */
abstract class Fake(val tag: Int, val t0: Long, val t1: Long, val seed: Long, val kind: String) {
    abstract fun emit(t: Long, fi: Int, rim: Box, out: MutableList<Detection>)
}

/** The net swinging (after a make, wind, a hand): the detector fires on the net now and then. */
class NetSwing(tag: Int, t0: Long, t1: Long, seed: Long) : Fake(tag, t0, t1, seed, "net_swing") {
    private val r = Rng(seed)
    val amp = r.u(0.05, 0.35); val period = r.u(350.0, 1100.0); val p = r.u(0.2, 0.8)
    val yOff = r.u(0.25, 0.75); val wF = r.u(0.25, 0.55); val hF = r.u(0.15, 0.45); val decay = r.chance(0.6)
    override fun emit(t: Long, fi: Int, rim: Box, out: MutableList<Detection>) {
        if (t < t0 || t > t1) return
        val q = Rng(Rng.mix(seed, fi.toLong()))
        val age = (t - t0).toDouble() / max(1L, t1 - t0)
        val a = amp * (if (decay) (1 - age) else 1.0)
        if (!q.chance(p * (if (decay) (1 - 0.5 * age) else 1.0))) return
        val u = rim.w
        val cx = rim.cx + a * u * sin(2 * PI * (t - t0) / period) + q.gauss() * 0.02 * u
        val cy = rim.y + yOff * rim.h + 0.15 * u * abs(sin(PI * (t - t0) / period)) + q.gauss() * 0.03 * u
        out += Detection(cx.toFloat(), cy.toFloat(), (wF * u * (0.9 + 0.2 * q.d())).toFloat(), (hF * u * (0.9 + 0.2 * q.d())).toFloat(), q.u(0.25, 0.6).toFloat())
    }
}

/** Something round that never moves (a lamp, a ball on a shelf, a sign). */
class StaticFP(tag: Int, t0: Long, t1: Long, seed: Long, val cxU: Double, val cyU: Double, val wU: Double, val p: Double) : Fake(tag, t0, t1, seed, "static_fp") {
    override fun emit(t: Long, fi: Int, rim: Box, out: MutableList<Detection>) {
        if (t < t0 || t > t1) return
        val q = Rng(Rng.mix(seed, fi.toLong()))
        if (!q.chance(p)) return
        val u = rim.w
        out += Detection((rim.cx + cxU * u + q.gauss() * 0.01 * u).toFloat(), (rim.cy + cyU * u + q.gauss() * 0.01 * u).toFloat(),
            (wU * u * (1 + q.gauss() * 0.04)).toFloat(), (wU * u * (1 + q.gauss() * 0.04)).toFloat(), q.u(0.25, 0.55).toFloat())
    }
}

/** Random one-off false positives anywhere in the crop. */
class RandomFP(tag: Int, t0: Long, t1: Long, seed: Long, val p: Double, val roi: Roi) : Fake(tag, t0, t1, seed, "random_fp") {
    override fun emit(t: Long, fi: Int, rim: Box, out: MutableList<Detection>) {
        if (p <= 0 || t < t0 || t > t1) return
        val q = Rng(Rng.mix(seed, fi.toLong()))
        if (!q.chance(p)) return
        val u = rim.w
        val w = q.u(0.2, 0.8) * u
        out += Detection((roi.x + q.d() * roi.w).toFloat(), (roi.y + q.d() * roi.h).toFloat(), w.toFloat(), (w * q.u(0.7, 1.3)).toFloat(), q.u(0.25, 0.45).toFloat())
    }
}

class ShotLabel(val tag: Int, val type: String, val info: FlightInfo, val truth: com.houseofswish.swishvision.core.Result, val group: String) {
    val tRelease get() = info.tRelease
    val tArrive get() = if (info.tArrive >= 0) info.tArrive else info.tRelease + 600
    var tEnd = 0L
    var visibleNearRim = false
    val outcome get() = info.outcome
}

class EventLabel(val kind: String, val tag: Int, val t0: Long, var t1: Long, val group: String)

class Frame(val t: Long, val dets: List<Detection>, val tags: IntArray)

class Scene(val seed: Long, val cam: Cam, val rim: Box, val roi: Roi, val noise: Noise) {
    val tracks = ArrayList<Track>()
    val fakes = ArrayList<Fake>()
    val shots = ArrayList<ShotLabel>()
    val events = ArrayList<EventLabel>()
    val groupOf = HashMap<Int, String>()
    var kind = ""
    var detail = ""
    var blackoutFrom = Long.MAX_VALUE
    private var nextTag = 1
    fun newTag(group: String): Int { val t = nextTag++; groupOf[t] = group; return t }
    fun track(tag: Int): Track? = tracks.firstOrNull { it.tag == tag }
    fun lastTime(): Long = max(tracks.maxOfOrNull { it.tEnd } ?: 0L, fakes.filter { it.tag > 0 }.maxOfOrNull { it.t1 } ?: 0L)
}

/** Renders detector output frame by frame. */
object Render {
    private fun clipFrac(l: Double, t: Double, r: Double, b: Double, L: Double, T: Double, R: Double, B: Double, out: DoubleArray): Double {
        val l2 = max(l, L); val t2 = max(t, T); val r2 = min(r, R); val b2 = min(b, B)
        if (r2 <= l2 || b2 <= t2) return 0.0
        out[0] = l2; out[1] = t2; out[2] = r2; out[3] = b2
        return (r2 - l2) * (b2 - t2) / ((r - l) * (b - t))
    }

    fun frameTimes(scene: Scene, tStart: Long, tEnd: Long): LongArray {
        val n = scene.noise
        val r = Rng(Rng.mix(scene.seed, 777))
        val out = ArrayList<Long>()
        val rim = scene.rim; val u = rim.w
        val p = DoubleArray(3); val o = DoubleArray(3)
        var busyUntil = Long.MIN_VALUE
        var t = tStart.toDouble()
        while (t <= tEnd) {
            val tl = t.toLong()
            out += tl
            // busy = some ball near the rim (from the 3D scene, so every run of this case sees the same clock)
            for (tr in scene.tracks) {
                if (tr.at(tl, p) < 0 || !scene.cam.project(p[0], p[1], p[2], o)) continue
                if (abs(o[0] - rim.cx) < 3 * u && o[1] < rim.bottom + u && o[1] > scene.roi.y) { busyUntil = tl + 800; break }
            }
            val fps = if (tl < busyUntil) n.fpsBusy else n.fpsIdle
            val proc = 1000.0 / fps * exp(r.gauss() * n.procSigma)
            var step = max(1.0, Math.rint(proc / n.camPeriod)) * n.camPeriod
            if (r.chance(n.stallP)) step += r.u(150.0, 500.0)
            t += step + r.u(-1.0, 1.0)
        }
        return out.toLongArray()
    }

    fun render(scene: Scene, tStart: Long, tEnd: Long): List<Frame> {
        val times = frameTimes(scene, tStart, tEnd)
        val cam = scene.cam; val rim = scene.rim; val roi = scene.roi; val nz = scene.noise
        val u = rim.w.toDouble()
        val p = DoubleArray(3); val p2 = DoubleArray(3); val o = DoubleArray(3); val o2 = DoubleArray(3); val c = DoubleArray(4)
        val bad = HashMap<Int, Boolean>()
        // net region in the image (for "behind the net" occlusion)
        val netTop = DoubleArray(3); val netBot = DoubleArray(3)
        cam.project(0.0, 0.0, Court.RIM_Z, netTop); cam.project(0.0, 0.0, Court.RIM_Z - Court.NET_LEN, netBot)
        val rimDepth = netTop[2]
        val frames = ArrayList<Frame>(times.size)
        for ((fi, t) in times.withIndex()) {
            val dets = ArrayList<Detection>(4); val tags = ArrayList<Int>(4)
            if (t < scene.blackoutFrom) {
                for (tr in scene.tracks) {
                    val q = Rng(Rng.mix(tr.tag.toLong() * 1000003 + scene.seed, fi.toLong()))
                    // burst-miss state (Gilbert-Elliott), advanced every frame for every ball
                    val wasBad = bad[tr.tag] ?: false
                    val isBad = if (wasBad) !q.chance(nz.burstExit) else q.chance(nz.burstEnter)
                    bad[tr.tag] = isBad
                    val s = tr.at(t, p)
                    if (s < 0) continue
                    if (!cam.project(p[0], p[1], p[2], o)) continue
                    val d = cam.ballPx(o[2])
                    // image velocity for blur
                    var vu = 0.0; var vv = 0.0
                    if (tr.at(t - 10, p2) >= 0 && cam.project(p2[0], p2[1], p2[2], o2)) { vu = (o[0] - o2[0]) * 100; vv = (o[1] - o2[1]) * 100 }
                    val bu = abs(vu) * nz.exposure; val bv = abs(vv) * nz.exposure
                    val blur = hypot(bu, bv)
                    var w = d + 0.8 * bu; var h = d + 0.8 * bv
                    var cx = o[0]; var cy = o[1]
                    var vis = 1.0
                    var prob = nz.pBase
                    val inNet = (s and Seg.IN_NET) != 0 || (hypot(p[0], p[1]) < Court.RIM_R && p[2] < Court.RIM_Z && p[2] > Court.RIM_Z - Court.NET_LEN)
                    val held = (s and Seg.HELD) != 0
                    if (inNet) {
                        prob *= nz.pNet
                        val hf = q.u(0.4, 1.0); val wf = q.u(0.7, 1.0)
                        cy += (1 - hf) * h * q.u(-0.5, 0.5); h *= hf; w *= wf; vis = hf * wf
                    } else if (p[2] < Court.RIM_Z + 0.05 && p[2] > Court.RIM_Z - Court.NET_LEN - 0.05 && o[2] > rimDepth + 0.05 &&
                        abs(o[0] - netTop[0]) < 0.6 * u && o[1] > netTop[1] - 0.1 * u && o[1] < netBot[1] + 0.2 * u) {
                        // behind the net or the rim from the camera's point of view
                        val hf = q.u(0.6, 1.0); h *= hf; w *= q.u(0.8, 1.0); vis = hf; prob *= 0.85
                    }
                    if (held) { val hv = q.u(nz.heldVis, 1.0); vis *= hv; w *= (0.85 + 0.15 * hv); h *= (0.85 + 0.15 * hv); prob *= 0.85 + 0.15 * nz.heldVis }
                    if (abs(cx - rim.cx) < 0.8 * u && cy > rim.y - 0.6 * u && cy < rim.bottom) prob *= nz.pRim
                    prob *= 1 - min(0.5, blur / (6 * d))
                    if (isBad) prob *= 0.1
                    if (!q.chance(prob)) continue
                    // detector jitter
                    cx += q.gauss() * nz.jitPos * d; cy += q.gauss() * nz.jitPos * d
                    w *= 1 + q.gauss() * nz.jitSize; h *= 1 + q.gauss() * nz.jitSize
                    if (w < 2 || h < 2) continue
                    // crop (the app only analyses a square around the rim) and frame edges
                    val fr = clipFrac(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2,
                        max(0.0, roi.x.toDouble()), max(0.0, roi.y.toDouble()), min(1920.0, (roi.x + roi.w).toDouble()), min(1080.0, (roi.y + roi.h).toDouble()), c)
                    if (fr < 0.3) continue
                    if (fr < 0.999) { cx = (c[0] + c[2]) / 2; cy = (c[1] + c[3]) / 2; w = c[2] - c[0]; h = c[3] - c[1]; vis *= fr }
                    val score = q.u(0.7, 0.98) * (0.6 + 0.4 * vis) * (1 - min(0.3, blur / (6 * d)))
                    if (score < 0.25) continue
                    dets += det(cx, cy, w, h, score); tags += tr.tag
                    if (q.chance(nz.dupP)) { dets += det(cx + q.u(-0.35, 0.35) * w, cy + q.u(-0.35, 0.35) * h, w * 0.55, h * 0.55, score * 0.5 + 0.1); tags += tr.tag }
                }
                val tmp = ArrayList<Detection>(2)
                for (f in scene.fakes) {
                    tmp.clear(); f.emit(t, fi, rim, tmp)
                    for (d in tmp) {
                        val x0 = max(d.cx - d.w / 2, roi.x.toFloat()); val x1 = min(d.cx + d.w / 2, (roi.x + roi.w).toFloat())
                        val y0 = max(d.cy - d.h / 2, roi.y.toFloat()); val y1 = min(d.cy + d.h / 2, (roi.y + roi.h).toFloat())
                        if (x1 - x0 < 2 || y1 - y0 < 2) continue
                        dets += det(((x0 + x1) / 2).toDouble(), ((y0 + y1) / 2).toDouble(), (x1 - x0).toDouble(), (y1 - y0).toDouble(), d.score.toDouble()); tags += f.tag
                    }
                }
            }
            frames += Frame(t, dets, tags.toIntArray())
        }
        return frames
    }

    private fun r1(v: Double) = (Math.round(v * 10) / 10.0).toFloat()
    private fun det(cx: Double, cy: Double, w: Double, h: Double, s: Double) = Detection(r1(cx), r1(cy), r1(w), r1(h), (Math.round(min(0.99, s) * 100) / 100.0).toFloat())
}
