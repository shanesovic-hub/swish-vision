package com.houseofswish.swishvision.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class Result { MAKE, MISS }

enum class Phase { IDLE, ARMED, PENDING_MAKE, COOLDOWN }

data class TrackPoint(val t: Long, val x: Float, val y: Float, val w: Float) {
    fun cx() = x
}

/**
 * All distances are in rim widths (U), so the logic works at any camera distance.
 * The rim box is what the user draws: snug around the ring and the top of the net.
 */
data class TrackerConfig(
    val ringLineFrac: Float = 0.25f,   // the ring sits this far down the drawn box
    val armAbove: Float = -0.15f,      // ball this far above the box top arms a shot (-0.15 = level with the ring: low cameras see flat arcs)
    val pickAbove: Float = 0.10f,      // a ball this far above the box top is a new shot (takes over from the tracked ball)
    val armHalfWidth: Float = 3.0f,    // ...and within this many U of the rim centre, sideways
    val ringTolerance: Float = -0.15f, // extra width either side of the box still counted "inside" (negative: the ball's centre must
                                       // pass through the middle of the rim; a ball crossing near the edge hits the rim)
    val dropMargin: Float = 0.15f,     // below box bottom by this much = the ball has come down
    val wideExitMaxFall: Float = 5f,   // coming out 0.4-0.8 rim widths off centre is a make only if the net clearly slowed it (rim widths/s)
    val confirmSlack: Float = -0.10f,  // x slack when confirming a make below the net (negative: must come out within 0.4 rim widths of centre)
    val popUp: Float = 0.30f,          // pending make cancelled if ball pops back above ring by this
    val rollOff: Float = 0.60f,        // pending make cancelled if ball drifts this far outside the rim
    val pendingLostMs: Long = 600,     // ball vanished into the net -> make
    val openingLostMs: Long = 600,     // ball vanished right over the opening this long -> make
    val pendingMaxMs: Long = 1500,     // ball lingered in/around the net -> make
    val armedLostMs: Long = 900,       // lost near the rim while armed -> miss
    val armedTimeoutMs: Long = 3000,   // armed but nothing happened -> quietly reset
    val cooldownMs: Long = 1200,       // ignore rim bounces / net shake after a call
    val maxGapMs: Long = 400,          // longer gap starts a new track
    val trailMs: Long = 1500,
    val trailMax: Int = 45,
    val gateRimWidths: Float = 2.0f,   // how far the ball may jump per 33 ms frame
    val ballToRim: Float = 0.52f,      // ball diameter / rim diameter (9.4in / 18in)
    val depthMin: Float = 0.45f,       // sanity check on ball size at the rim
    val depthMax: Float = 1.60f,
    val reacquireMs: Long = 1200,      // ball may vanish near the rim this long and still be connected
    val reacquireWidth: Float = 4.0f,  // ...and reappear at most this many U sideways
    val staticHits: Int = 4,           // a detection seen this often in one spot...
    val staticMs: Long = 500,          // ...over at least this long is not a ball in flight
    val staticForgetMs: Long = 2000,
    val staticGapMs: Long = 300,       // "sitting still" means seen there continuously
    val confirmLostMs: Long = 500,     // a lone sighting after the ball vanished decides after this long
    val fallMin: Float = 0.08f,
    val vanishMs: Long = 150,
    val underNet: Float = 0.70f,
    val reacquireExit: Float = 0.45f,     // after vanishing at the rim, a make must reappear within this many U of the rim centre (shooter's side)
    val reacquireExitFar: Float = 0.70f,  // ...on the far side (a make carries on away from the shooter)
    val reacquireExitMid: Float = 0.60f,  // ...either side, when the shot came straight at the camera or straight away
    // Shot vs. carried ball: a shot drops fast near the rim. Measured in ball-widths per second,
    // so it doesn't matter how close the ball is to the camera.
    val minFall: Float = 3f,           // a lowered or carried ball is slower (6 missed soft shots that peak right at the rim)
    val missWindow: Float = 2.0f,      // a miss has to come down within this many U of the rim centre
    // In line with the camera, a rim-out that drops in front of the net looks like a make.
    // A ball in front of the rim (closer to the camera) looks bigger than it did on the way in.
    val frontRatio: Float = 1.25f,     // exit size vs approach size => in front of the rim => miss
    val frontAbs: Float = 1.10f,       // before calibration: in front if this many times the expected ball-at-the-rim size
    val frontCal: Float = 1.18f,       // after calibration: in front if this many times the ball's usual size coming out of the net
    val calMin: Int = 5,               // makes needed before the ball's usual size is trusted
    // The net slows a make down. A ball that keeps falling fast just under the rim went past the net, not through it.
    val netMaxFall: Float = 9f,        // faster than this (rim widths/s) just under the rim = passed outside the net
    val confirmMs: Long = 300,         // how long to wait for the next sighting before calling it a make anyway
    val confirmZone: Float = 0.5f,     // only check balls this close under the rim box (further down they fall free anyway)
    // A shot we never saw go up (e.g. a dark ball against a dark evening sky) but saw come down beside the rim.
    val unseenFall: Float = 6f,        // falling at least this fast (ball widths/s), first seen at rim height beside the net -> miss
    val frontRatioAfterRim: Float = 1.12f, // stricter if it already bounced on the rim
    // A long shot that hits the rim can fly off far to the side. If the ball got to the rim first, it's still a
    // miss when it comes down (or is lost) this many U away, well outside the usual miss window.
    val rimOutWindow: Float = 4f,
    val rimOutSpeed: Float = 4f,       // ...and only if it flew off the rim at least this fast sideways (U/s), not carried away
) {
    companion object {
        /**
         * Settings for each detector. The retrained detector (experimental camera) keeps seeing the ball through
         * the net, so a make doesn't look as slowed down, and the ball's size on the way in is measured more
         * reliably: looser net-speed and size limits, and a ball must cross a little nearer the middle of the rim.
         * Tuned on its six driveway sessions (647 shots).
         */
        fun forCamera(experimental: Boolean): TrackerConfig =
            if (experimental) TrackerConfig(netMaxFall = 11f, frontRatio = 1.3f, frontRatioAfterRim = 1.25f, ringTolerance = -0.24f,
                reacquireExitFar = 0.55f, frontCal = 1.25f) else TrackerConfig()
    }
}

/**
 * Turns a stream of ball detections into MAKE / MISS calls.
 *
 * IDLE -> ARMED when the ball is seen above the rim.
 * ARMED -> PENDING_MAKE when the ball's path crosses the ring line, going down, inside the rim.
 * PENDING_MAKE -> MAKE when the ball comes out under the net (or disappears into it).
 * PENDING_MAKE -> ARMED if it pops back up or rolls off the side (rim-out).
 * ARMED -> MISS when the ball comes down below the rim without a valid crossing.
 */
class ShotTracker(val cfg: TrackerConfig = TrackerConfig()) {
    var phase: Phase = Phase.IDLE
        private set
    val trail = ArrayDeque<TrackPoint>()
    var lastBall: Detection? = null
        private set

    private var armedAt = 0L
    private var pendingAt = 0L
    private var cooldownUntil = 0L
    private var lastSeenAt = Long.MIN_VALUE / 2

    /** Last place the ball was seen above the ring while a shot was up (survives gaps in detection). */
    private var lastAbove: TrackPoint? = null

    /** First sighting after the ball vanished near the rim; confirmed by the next sighting. */
    private var candidate: TrackPoint? = null

    /** The ball vanished while a shot was up: only a falling ball near the rim may decide it now. */
    private var reacquiring = false

    // Per-shot evidence
    private var maxFall = 0f                 // fastest drop seen (ball-widths / s)
    private val approachW = ArrayList<Float>() // ball size on the way in, above the ring
    private var crossX: Float? = null        // where it crossed the ring line going down
    private var bounced = false              // popped back up after reaching the rim
    private var fromSide = 0                 // which side of the rim the shot came from (+1 right, -1 left, 0 straight on)
    private var reachedRim = false           // the ball got to the rim (just above or level with it, over it)
    private var atRimT = 0L                  // last time it was there

    private fun newShot() {
        maxFall = 0f; approachW.clear(); crossX = null; bounced = false; fromSide = 0; reachedRim = false
    }

    /** How far from the rim a ball may come down and still be this shot's miss. */
    private fun missReach(t: Long, x: Float, rim: Box): Float {
        if (!reachedRim || cfg.rimOutWindow <= cfg.missWindow) return cfg.missWindow
        val away = abs(x - rim.cx) / rim.w - 0.6f
        val secs = max(0.033f, (t - atRimT) / 1000f)
        return if (away / secs >= cfg.rimOutSpeed) cfg.rimOutWindow else cfg.missWindow
    }

    /** How far from the rim centre a ball may reappear and still have come through the net. */
    private fun exitLimit(x: Float, rim: Box): Float {
        val side = if (x > rim.cx) 1 else -1
        return when {
            fromSide == 0 -> cfg.reacquireExitMid
            side == fromSide -> cfg.reacquireExit
            else -> cfg.reacquireExitFar
        }
    }

    private fun shotLike() = maxFall >= cfg.minFall

    // A make waiting for one more sighting: did the net slow the ball down?
    private var confirming = false
    private var confirmT = 0L
    private var confirmY = 0f
    private var confirmW = 0f
    private var confirmWhy = ""
    private var confirmMaxFall = 0f

    /** The ball came down through the rim: check it isn't in front of the rim, then (maybe) wait to see the net slow it. */
    private fun madeIt(t: Long, y: Float, w: Float, rim: Box, seenThrough: Boolean, why: String, maxFall: Float = cfg.netMaxFall, mustConfirm: Boolean = false): Result? {
        if (inFront(w, rim, seenThrough)) return fire(t, Result.MISS, "in front of the rim")
        if (mustConfirm || (cfg.netMaxFall > 0f && seenThrough && y < rim.bottom + cfg.confirmZone * rim.w)) {
            confirming = true
            confirmMaxFall = maxFall
            confirmT = t; confirmY = y; confirmW = w; confirmWhy = why
            phase = Phase.PENDING_MAKE
            pendingAt = t
            return null
        }
        return made(t, w, rim, why)
    }

    /** A ball that grows as it drifts outwards and follows gravity all the way
     * through the net region is likely passing in front. Test only visible paths. */
    private fun freeFallPastNet(t: Long, rim: Box): Boolean {
        val a = lastAbove ?: return false
        val b = trail.lastOrNull() ?: return false
        val u = rim.w
        val ring = rim.y + cfg.ringLineFrac * rim.h
        if (b.t != t || b.y - ring !in (0.60f * u)..(1.5f * u) || abs(b.x - rim.cx) < 0.25f * u) return false
        if ((a.x - rim.cx) * (b.x - a.x) <= 0f || b.w < 1.05f * a.w) return false
        val dt = (b.t - a.t) / 1000f
        if (dt !in 0.10f..0.40f || b.y - a.y < 5f * u * dt) return false
        var count = 0
        var prev = a
        for (p in trail) if (p.t > a.t) {
            if (p.t - prev.t > cfg.vanishMs || p.y <= prev.y) return false
            val s = (p.t - a.t) / 1000f
            // Constant horizontal speed, gravity about 21 rim widths per second squared.
            val px = a.x + (b.x - a.x) * (s / dt)
            val py = a.y + (b.y - a.y) * (s / dt) - 10.7f * u * s * (dt - s)
            if (abs(p.x - px) > 0.06f * u || abs(p.y - py) > 0.06f * u) return false
            prev = p
            count++
        }
        return count >= 3
    }

    // Continuous ballistic motion down one side, even without apparent
    // width growth, suggests the ball never met the mesh.
    private fun sideArc(t: Long, rim: Box): Boolean {
        val a = lastAbove ?: return false
        val b = trail.lastOrNull() ?: return false
        val u = rim.w
        val ring = rim.y + cfg.ringLineFrac * rim.h
        val side = if (b.x > rim.cx) 1 else -1
        val dt = (b.t - a.t) / 1000f
        if (b.t != t || dt !in 0.10f..0.40f || b.y - ring !in (0.6f * u)..(1.5f * u)) return false
        if ((a.x - rim.cx) * side <= 0.01f * u || abs(b.x - rim.cx) < 0.20f * u) return false
        // Observe the full mesh length or see a slow edge roll-off near
        // the rim itself. An early central exit still has time to slow down.
        if (b.y - ring < 1.0f * u && ring - a.y > 0.05f * u) return false
        var prev = a
        var n = 0
        for (p in trail) if (p.t > a.t) {
            if (p.t - prev.t > cfg.vanishMs || p.y <= prev.y || (p.x - rim.cx) * side < 0.08f * u) return false
            val s = (p.t - a.t) / 1000f
            val px = a.x + (b.x - a.x) * s / dt
            val py = a.y + (b.y - a.y) * s / dt - 10.7f * u * s * (dt - s)
            if (abs(p.x - px) > 0.06f * u || abs(p.y - py) > 0.06f * u) return false
            prev = p
            n++
        }
        return n >= 3
    }

    // A physically implausible jump can falsely manufacture a crossing.
    // Only veto on evidence *before* the jump of a deflection or wide miss.
    private fun jumpAfterDeflection(t: Long, rim: Box): Boolean {
        val a = lastAbove ?: return false
        val b = trail.lastOrNull() ?: return false
        val u = rim.w
        if (b.t != t || t - a.t !in 1..150 || abs(b.x - rim.cx) < 0.6f * u) return false
        if (b.y - a.y < 20f * u * (t - a.t) / 1000f) return false
        val dx = abs(a.x - rim.cx) / u
        if (dx >= 0.5f) return true
        val p = trail.lastOrNull { it.t < a.t } ?: return dx >= 0.35f
        if (a.t - p.t !in 1..150) return dx >= 0.35f
        if (dx >= 0.35f && abs(a.x - rim.cx) >= abs(p.x - rim.cx) - 0.03f * u) return true
        return dx > 0.25f && (a.x - p.x) * (a.x - rim.cx) > 0f &&
            (a.y <= p.y || abs(p.x - a.x) > 0.1f * u)
    }

    // Perspective cue. Two consecutive below-net detections need to
    // agree, and both must be large relative to an intact approach.
    private fun nearExit(t: Long, rim: Box): Boolean {
        val a = lastAbove ?: return false
        val b = trail.lastOrNull() ?: return false
        if (b.t != t || trail.size < 3 || a.w < 0.45f * rim.w) return false
        val p = trail[trail.size - 2]
        // A near-camera ball coming off the back of the rim can also be a make.
        // Only reject a large, fast, free-falling exit, not a slow exit.
        val cutoff = max(0.60f * rim.w, 1.15f * a.w)
        if (b.y - p.y < 8f * rim.w * (b.t - p.t) / 1000f) return false
        return p.y > rim.bottom && b.y > p.y && p.t > a.t && b.t - p.t in 1..150 &&
            min(p.w, b.w) > cutoff
    }


    private fun made(t: Long, w: Float, rim: Box, why: String): Result {
        if (sideArc(t, rim)) return fire(t, Result.MISS, "free fall along the side of the net")
        if (jumpAfterDeflection(t, rim)) return fire(t, Result.MISS, "abrupt drop after deflection")
        if (nearExit(t, rim)) return fire(t, Result.MISS, "large, fast exit in front of the rim")

        if (freeFallPastNet(t, rim)) return fire(t, Result.MISS, "expanded in free fall beside the net")
        makeWidths.addLast(w / rim.w)
        while (makeWidths.size > 15) makeWidths.removeFirst()
        return fire(t, Result.MAKE, why)
    }

    /** The ball came out under the rim: a make, unless it's in front of the rim (bounced toward the camera). */
    private fun throughOrFront(w: Float, rim: Box, seenThrough: Boolean): Result {
        if (inFront(w, rim, seenThrough)) return Result.MISS
        makeWidths.addLast(w / rim.w)
        while (makeWidths.size > 15) makeWidths.removeFirst()
        return Result.MAKE
    }

    /** Ball width (in rim widths) coming out of the net on recent makes: how big a ball at the rim looks for this camera. */
    private val makeWidths = ArrayDeque<Float>()

    /**
     * Is the ball in front of the rim (bounced toward the camera) rather than coming through the net?
     * [seenThrough]: the ball stayed in view all the way past the rim. A ball going through the net usually
     * drops out of view for a moment; one that stays in view the whole way may be falling in front of the net.
     */
    private fun inFront(w: Float, rim: Box, seenThrough: Boolean): Boolean {
        if (seenThrough) {
            val wu = w / rim.w
            if (makeWidths.size >= cfg.calMin) {
                // Bigger than the ball usually looks coming through this rim: it's closer to the camera.
                val ref = makeWidths.sorted()[makeWidths.size / 2]
                if (wu > cfg.frontCal * ref) return true
            } else if (cfg.frontAbs > 0f && wu > cfg.frontAbs * cfg.ballToRim) {
                return true
            }
        }
        // Bigger than it looked on the way in.
        if (approachW.size < 2) return false
        val ref = approachW.sorted()[approachW.size / 2]
        return w / ref > (if (bounced) cfg.frontRatioAfterRim else cfg.frontRatio)
    }

    /** Median of the last few widths, to smooth detection-box noise. */
    private fun recentW(): Float {
        val ws = trail.toList().takeLast(3).map { it.w }.sorted()
        return if (ws.isEmpty()) 0f else ws[ws.size / 2]
    }
    /** Spots where a "ball" sits still (a ball on the floor, a false detection): never the shot. */
    private class Spot(var x: Float, var y: Float, val firstT: Long, var lastT: Long, var hits: Int)
    private val spots = ArrayList<Spot>()

    fun reset() {
        deferred = null
        viewAnchor = null
        lastFrame = Long.MIN_VALUE
        lastCompetingBall = Long.MIN_VALUE / 2
        phase = Phase.IDLE
        trail.clear()
        lastBall = null
        lastAbove = null
        candidate = null
        reacquiring = false
        newShot()
        spots.clear()
        makeWidths.clear()
        confirming = false
        armedAt = 0L; pendingAt = 0L; cooldownUntil = 0L
        lastSeenAt = Long.MIN_VALUE / 2
        lastWhy = ""
    }

    private fun spotRadius(d: Detection, rim: Box?) = 0.35f * (rim?.w ?: (d.w * 2f))

    private fun observeSpots(t: Long, dets: List<Detection>, rim: Box?) {
        spots.removeAll { t - it.lastT > cfg.staticForgetMs }
        for (d in dets) {
            val r = spotRadius(d, rim)
            val s = spots.firstOrNull { abs(it.x - d.cx) < r && abs(it.y - d.cy) < r }
            if (s != null && t - s.lastT > cfg.staticGapMs) {
                // seen here before, but not continuously (e.g. every make passes the same spot): start over
                spots.remove(s)
                spots += Spot(d.cx, d.cy, t, t, 1)
            } else if (s != null) {
                s.hits++; s.lastT = t
                s.x += (d.cx - s.x) * 0.2f; s.y += (d.cy - s.y) * 0.2f
            } else if (spots.size < 20) {
                spots += Spot(d.cx, d.cy, t, t, 1)
            }
        }
    }

    private fun isStatic(d: Detection, rim: Box?): Boolean {
        val r = spotRadius(d, rim)
        return spots.any {
            abs(it.x - d.cx) < r && abs(it.y - d.cy) < r &&
                it.hits >= cfg.staticHits && it.lastT - it.firstT >= cfg.staticMs
        }
    }

    // A far-away return might be a second ball. Retain both hypotheses only until
    // the first new usable observation or a short timeout. Memory is O(1).
    private data class Deferred(val time: Long, val box: Box, val point: Detection)
    private var deferred: Deferred? = null

    // The early re-arm shortcut assumes a single moving ball. A crossing
    // pass can otherwise produce a second descent during cooldown.
    private var lastCompetingBall = Long.MIN_VALUE / 2
    private var viewAnchor: Box? = null
    private var lastFrame = Long.MIN_VALUE

    /** Feed one analysed frame. Never carry calibration across views or camera epochs. */
    fun update(t: Long, detections: List<Detection>, rim: Box?): Result? {
        // Lost calibration invalidates all coordinates and any pending exit.
        if (rim == null || rim.w <= 0f || rim.h <= 0f) {
            reset()
            return null
        }
        if (lastFrame != Long.MIN_VALUE && (t < lastFrame || t - lastFrame > cfg.armedTimeoutMs)) reset()
        val anchor = viewAnchor
        if (anchor != null && (abs(rim.cx - anchor.cx) > 0.85f * anchor.w ||
                abs(rim.cy - anchor.cy) > 0.85f * anchor.w || abs(rim.w - anchor.w) > 0.20f * anchor.w)) {
            // The camera loop resets on keeper jumps. Gradual FOLLOW updates can
            // move the hoop without that signal, invalidating apparent sizes.
            makeWidths.clear()
            spots.clear()
            viewAnchor = null
        }
        if (viewAnchor == null) viewAnchor = rim
        lastFrame = t
        if (detections.size > 1) lastCompetingBall = t
        val jump = deferred
        if (jump != null) {
            val prev = trail.lastOrNull()
            if (prev == null || t <= jump.time || t - jump.time >= cfg.cooldownMs) {
                deferred = null
            } else {
                val elapsed = t - jump.time
                if (elapsed < 130 && detections.isEmpty()) return null
                deferred = null
                val u = rim.w
                val resumed = elapsed <= 160 && detections.any { d ->
                    val radius = u * (0.2f + 11f * (t - prev.t) / 1000f)
                    abs(d.cx - prev.x) < radius && abs(d.cy - prev.y) < radius &&
                        abs(d.cy - prev.y) < abs(d.cy - jump.point.cy) &&
                        d.w > 0.2f * u && !isStatic(d, rim)
                }
                if (!resumed) {
                    val call = advance(jump.time, jump.point, jump.box)
                    if (call != null) {
                        // Preserve cooldown tracking when a call is emitted one frame late.
                        observeSpots(t, detections, rim)
                        advance(t, pick(t, detections.filterNot { isStatic(it, rim) }, rim), rim)
                        return call
                    }
                }
            }
        }
        observeSpots(t, detections, rim)
        val moving = detections.filterNot { isStatic(it, rim) }
        var ball = pick(t, moving, rim)
        // After a call, a new point far above the ring has time for a second
        // observation. Do not delay short lead-ins already near the ring.
        if (ball != null && cooldownUntil>0 && t-cooldownUntil in 0L..800L &&
            (phase == Phase.IDLE || phase == Phase.COOLDOWN) &&
            ball.cy < rim.y - cfg.armAbove * rim.w &&
            (ball.cy < rim.y - 0.35f*rim.w || abs(ball.cx-rim.cx)>1.1f*rim.w)) {
            val p=trail.lastOrNull()
            if (p==null || t-p.t !in 1L..150L || abs(p.x-ball.cx)>1.2f*rim.w ||
                abs(p.y-ball.cy)>1.2f*rim.w) {
                lastBall=ball
                trail.clear()
                trail.add(TrackPoint(t,ball.cx,ball.cy,ball.w))
                lastSeenAt=t
                phase=Phase.IDLE
                return null
            }
        }
        if (ball != null && (phase == Phase.ARMED || phase == Phase.PENDING_MAKE)) {
            val p = trail.lastOrNull()
            if (p != null && t - p.t in 1L..150L && abs(p.x - rim.cx) < rim.w &&
                abs(ball.cx - p.x) > 1.5f * rim.w && ball.w < 0.2f * rim.w && p.w > 0.35f * rim.w) {
                ball = null
            }
        }
        if (ball != null && (phase == Phase.ARMED || phase == Phase.PENDING_MAKE)) {
            val p = trail.lastOrNull()
            val u = rim.w
            if (p != null && t - p.t in 1L..120L && abs(p.x - rim.cx) < 0.9f * u &&
                abs(p.y - rim.y) < 1.1f * u && ball.cy > rim.bottom + u &&
                ball.cy - p.y > (0.25f + 23f * (t - p.t) / 1000f) * u) {
                deferred = Deferred(t, rim, ball)
                lastBall = null
                return null
            }
        }
        return advance(t, ball, rim)
    }

    private fun advance(t: Long, ball: Detection?, rim: Box): Result? {
        lastBall = ball
        if (ball != null) {
            val prev = trail.lastOrNull()
            val broken = prev == null || t - prev.t > cfg.vanishMs
            if (prev != null && t - prev.t > cfg.maxGapMs) trail.clear()
            if (broken && phase == Phase.ARMED && lastAbove != null) reacquiring = true
            trail.addLast(TrackPoint(t, ball.cx, ball.cy, ball.w))
            while (trail.size > cfg.trailMax) trail.removeFirst()
            lastSeenAt = t
        }
        while (trail.isNotEmpty() && t - trail.first().t > cfg.trailMs) trail.removeFirst()

        if (phase == Phase.COOLDOWN) {
            // Near the end of cooldown, permit an early re-arm only on a
            // coherent new descent beginning well above the ring.
            if (t < cooldownUntil) {
                if (t - lastCompetingBall <= 2 * cfg.cooldownMs ||
                    cooldownUntil - t > 500 || ball == null || trail.size < 4) return null
                val first=trail[trail.size-4]
                val a=trail[trail.size-3]
                val b=trail[trail.size-2]
                val ring=rim.y+cfg.ringLineFrac*rim.h
                val u=rim.w
                if (a.t-first.t !in 20..110 || first.y > ring-1.1f*u ||
                    first.y >= a.y || abs(first.x-a.x)>0.55f*u || abs(first.x+b.x-2*a.x)>0.20f*u ||
                    abs(first.y+b.y-2*a.y)>0.25f*u || first.w/u !in 0.32f..0.65f ||
                    b.t-a.t !in 20..110 || t-b.t !in 20..110 || ball.cy>=ring ||
                    a.y>ring-0.6f*u || a.y>=b.y || b.y>=ball.cy ||
                    abs(a.x-b.x)>0.6f*u || abs(b.x-ball.cx)>0.6f*u ||
                    abs(a.x+ball.cx-2*b.x)>0.2f*u || abs(a.y+ball.cy-2*b.y)>0.25f*u ||
                    (ball.cy-a.y)*1000f < 3f*u*(t-a.t) || minOf(a.w,b.w,ball.w)<0.3f*u) return null
            }
            phase = Phase.IDLE
        }
        return if (ball == null) onLost(t, rim) else onSeen(t, ball, rim)
    }

    // A thin sliver beside the backboard should not shrink the approach reference.
    private fun approachSize(ball: Detection, u: Float): Float =
        if (ball.w < 0.7f * cfg.ballToRim * u) max(ball.w, min(ball.h, cfg.ballToRim * u)) else ball.w

    private fun onSeen(t: Long, ball: Detection, rim: Box): Result? {
        val u = rim.w
        val x = ball.cx
        val y = ball.cy
        val ringY = rim.y + cfg.ringLineFrac * rim.h
        val p0 = if (trail.size >= 2) trail[trail.size - 2] else null
        if ((phase == Phase.ARMED || phase == Phase.PENDING_MAKE) && p0 != null && t - p0.t in 1..150) {
            val bw = max(1f, (ball.w + p0.w) / 2f)
            val fall = (y - p0.y) / bw / ((t - p0.t) / 1000f)
            if (fall > maxFall) maxFall = fall
        }
        if ((phase == Phase.ARMED || phase == Phase.PENDING_MAKE) && abs(x - rim.cx) < 0.6f * u && y > rim.y - 0.6f * u && y < rim.bottom) { reachedRim = true; atRimT = t }

        when (phase) {
            Phase.IDLE -> {
                if (y < rim.y - cfg.armAbove * u && abs(x - rim.cx) < cfg.armHalfWidth * u && depthOk(rim)) {
                    phase = Phase.ARMED
                    armedAt = t
                    newShot()
                    fromSide = if (x > rim.cx + 0.3f * u) 1 else if (x < rim.cx - 0.3f * u) -1 else 0
                    approachW += approachSize(ball, u)
                    lastAbove = TrackPoint(t, x, y, ball.w)
                } else if (y > rim.bottom && abs(x - rim.cx) < 0.35f * u && unseenNetExit(rim)) {
                    // Partial boxes from this fallback should not calibrate later shots.
                    return fire(t, Result.MAKE, "first seen falling through the net")
                } else if (cfg.unseenFall > 0f && cameDownUnseen(t, rim)) {
                    return fire(t, Result.MISS, "came down beside the rim (not seen going up)")
                }
            }
            Phase.ARMED -> {
                if (t - armedAt > cfg.armedTimeoutMs) { toIdle(); return null }
                if (y <= ringY) {
                    // A new approach after a broken track must not inherit a full
                    // buffer of widths from a previous object on the other side.
                    val old = lastAbove
                    if (old != null && t - old.t > cfg.maxGapMs && abs(x - old.x) > cfg.reacquireWidth * u) {
                        newShot()
                        armedAt = t
                        fromSide = if (x > rim.cx + 0.3f * u) 1 else if (x < rim.cx - 0.3f * u) -1 else 0
                    }
                    // Above the ring: the shot is still coming down (or bounced back up).
                    reacquiring = false
                    candidate = null
                    lastAbove = TrackPoint(t, x, y, ball.w)
                    if (!bounced && approachW.size < 12) approachW += approachSize(ball, u)
                    if (y < rim.y - cfg.armAbove * u) armedAt = t
                    return null
                }
                val a = lastAbove
                if (reacquiring) {
                    // It vanished near the rim (blur, backboard, net). Wait for a falling ball near the rim.
                    if (a == null || t - a.t > cfg.reacquireMs) { toIdle(); return null } // never came back: no call
                    val c = candidate
                    val same = c != null && p0 === c && abs(x - c.x) < 1.5f * u
                    if (same && y - c!!.y >= cfg.fallMin * u) {
                        if (approachW.size >= 5 && t-c.t in 151L..230L && abs(c.x-rim.cx)<0.35f*u &&
                            abs(x-rim.cx)<0.35f*u && abs(x-c.x)<0.2f*u &&
                            c.y in ringY..(rim.bottom+0.25f*u) && abs(a.x-rim.cx)<0.5f*u && (a.x-rim.cx)*(x-rim.cx)<0f && t-a.t <= 500L &&
                            y > rim.bottom && c.w/u in 0.30f..0.70f && ball.w/u in 0.3f..0.7f) {
                            val speed = 1000f * (y-c.y) / (t-c.t) / u
                            if (speed in 2.0f..7.0f) maxFall = max(maxFall, speed*u/max(c.w, ball.w))
                        }
                        reacquiring = false
                        candidate = null
                        return decide(t, a, x, y, rim, reacquired = true, exitX = c.x) // connect last-seen-above to here
                    }
                    if (same || abs(x - a.x) <= cfg.reacquireWidth * u) candidate = trail.last()
                    return null
                }
                if (p0 != null && p0.y <= ringY) return decide(t, p0, x, y, rim)
                if (y > rim.bottom + cfg.dropMargin * u) {
                    val where = crossX ?: x
                    if (!shotLike() || abs(where - rim.cx) > missReach(t, x, rim) * u) { toIdle(); return null }
                    // Small ring-line shifts can leave no crossing at all. Require
                    // a sustained descent inside the net before rescuing that case.
                    if (crossX == null && isNetDescent(t, rim)) {
                        return madeIt(t, y, recentW(), rim, seenThrough = true, why = "slow descent inside the net")
                    }
                    return fire(t, Result.MISS, if (abs(where - rim.cx) > cfg.missWindow * u) "bounced off the rim" else "came down beside the rim")
                }
            }
            Phase.PENDING_MAKE -> {
                if (confirming) {
                    val dt = t - confirmT
                    if (dt <= 0) return null
                    confirming = false
                    val fall = (y - confirmY) / u / (dt / 1000f)
                    if (dt <= cfg.confirmMs && fall > confirmMaxFall) return fire(t, Result.MISS, "fell past the net")
                    return made(t, confirmW, rim, confirmWhy)
                }
                val dx = abs(x - rim.cx)
                if (y > rim.bottom && dx < (0.5f + cfg.confirmSlack) * u) {
                    return madeIt(t, y, recentW(), rim, seenThrough = true, why = "came out under the net")
                }
                if (cfg.wideExitMaxFall > 0f && y > rim.bottom && dx < (0.5f + cfg.rollOff * 0.5f) * u) {
                    // Off to the side of the net: only a make if the net visibly slowed it down.
                    return madeIt(t, y, recentW(), rim, seenThrough = true, why = "came out the side of the net", maxFall = cfg.wideExitMaxFall, mustConfirm = true)
                }
                if (y < ringY - cfg.popUp * u || dx > (0.5f + cfg.rollOff) * u) {
                    bounced = true // hit the rim
                    phase = Phase.ARMED
                    armedAt = t
                    return null
                }
                if (y > rim.bottom + cfg.dropMargin * u) return fire(t, Result.MISS, "dropped outside the net")
                if (t - pendingAt > cfg.pendingMaxMs) return fire(t, Result.MAKE, "stayed in the net")
            }
            Phase.COOLDOWN -> Unit
        }
        return null
    }

    private fun isNetDescent(t: Long, rim: Box): Boolean {
        val a = lastAbove ?: return false
        val u = rim.w
        val ring = rim.y + cfg.ringLineFrac * rim.h
        if (t - a.t !in 150..600 || abs(a.y - ring) > 0.05f * u || !insideRing(a.x, rim)) return false
        var count = 0
        var prev = a
        for (p in trail) if (p.t > a.t) {
            if (abs(p.x - rim.cx) > 0.35f * u) return false
            if (p.t - prev.t > cfg.vanishMs || abs(p.x - prev.x) > 0.25f * u || p.y < prev.y - 0.05f * u) return false
            prev = p
            count++
        }
        // A roll-off can be just as slow, but tends to keep moving away.
        return abs(prev.x - rim.cx) <= 0.20f * u && count >= 3 && (trail.last().y - a.y) * 1000f <= cfg.wideExitMaxFall * u * (t - a.t)
    }

    /** The ball went from [from] (above the ring) to (x, y) (below it): did that path go through the rim? */
    private fun decide(t: Long, from: TrackPoint, x: Float, y: Float, rim: Box, reacquired: Boolean = false, exitX: Float = x): Result? {
        val ringY = rim.y + cfg.ringLineFrac * rim.h
        val xc = xAtLine(from.x, from.y, x, y, ringY)
        // After it vanished, a ball dropping out of the bottom of the net, right under the rim, went through.
        if (!shotLike()) { toIdle(); return null } // came down too slowly: carried, not shot
        crossX = xc
        val outOfNet = reacquired && y > rim.bottom && abs(x - rim.cx) < cfg.underNet * rim.w
        // After vanishing at the rim the path is a guess: a ball that reappears off to the side bounced out.
        val exitOk = !reacquired || abs(exitX - rim.cx) <= exitLimit(exitX, rim) * rim.w
        if (exitOk && (outOfNet || insideRing(xc, rim))) {
            if (!depthOk(rim)) { toIdle(); return null } // wrong size for a ball at the rim: not our shot
            // A gap isn't evidence of a swish. Two sightings wide on the same side
            // as the last approach give no evidence the ball ever entered the net.
            if (outOfNet) {
                val edge = 0.30f * rim.w
                val side = from.x.compareTo(rim.cx)
                if ((exitX - rim.cx) * side > edge && (x - rim.cx) * side > edge) {
                    return fire(t, Result.MISS, "stayed beside the net after a gap")
                }
            }
            if (y > rim.bottom) return madeIt(t, y, recentW(), rim, seenThrough = !reacquired, why = if (outOfNet) "reappeared under the net" else "went through the ring")
            phase = Phase.PENDING_MAKE
            pendingAt = t
            return null
        }
        if (y > rim.bottom + cfg.dropMargin * rim.w) {
            if (abs(xc - rim.cx) > missReach(t, x, rim) * rim.w) { toIdle(); return null } // nowhere near this rim
            return fire(t, Result.MISS, if (abs(xc - rim.cx) > cfg.missWindow * rim.w) "bounced off the rim" else "crossed outside the ring")
        }
        return null
    }

    /** A missing approach can still leave three controlled, descending sightings
     * from inside the net to below the rim box. A lone exit is insufficient. */
    private fun unseenNetExit(rim: Box): Boolean {
        if (trail.size < 3) return false
        val u = rim.w
        val ring = rim.y + cfg.ringLineFrac * rim.h
        val c = trail.last()
        val b = trail[trail.size - 2]
        val a = trail[trail.size - 3]
        if (trail.size >= 4) {
            val prev = trail[trail.size - 4]
            if (a.t - prev.t <= cfg.vanishMs && prev.y > a.y && abs(prev.x - a.x) < 0.5f * u) return false
        }
        if (a.t < cooldownUntil || b.t - a.t !in 1..cfg.vanishMs || c.t - b.t !in 1..cfg.vanishMs) return false
        if (a.y !in ring..(ring + 0.30f * u) || abs(a.x - rim.cx) > 0.20f * u || abs(b.x - rim.cx) > 0.30f * u) return false
        if (b.y - a.y < 0.05f * u || c.y - b.y < 0.05f * u) return false
        if (abs(b.x - a.x) > 0.3f * u || abs(c.x - b.x) > 0.3f * u) return false
        val speed = (c.y - a.y) * 1000f / (u * (c.t - a.t))
        // Weak vertical motion confined to the net can be a moving mesh false positive.
        // Preserve slow exits when this same recent trail also approached from outside.
        if (speed < 3.5f || c.y - a.y < .40f * u) {
            val approach = trail.any {
                it.t >= cooldownUntil && a.t - it.t in 1..450 && it.y < ring + 0.5f * u &&
                    (it.y < ring || abs(it.x - rim.cx) > 0.40f * u)
            }
            if (!approach) return false
        }
        return speed in 2f..7f && recentW() / u in 0.25f..0.65f
    }

    /**
     * The ball first turned up at rim height, beside the net, already falling fast, and kept falling: a shot came
     * down off the rim that we didn't see go up (dark ball against a dark sky, sun glare...). Under the net it
     * could be a make, so only misses are called this way.
     */
    private fun cameDownUnseen(t: Long, rim: Box): Boolean {
        val pts = trail.toList()
        if (pts.size < 3) return false
        val u = rim.w
        val ringY = rim.y + cfg.ringLineFrac * rim.h
        val first = pts.first()
        val last = pts.last()
        if (t - first.t > 600) return false                                  // a fresh sighting, not a ball that's been around
        if (first.y < ringY || first.y > rim.bottom + 1.0f * u) return false   // first seen at rim height (it came from above)
        if (abs(first.x - rim.cx) !in (0.4f * u)..(2f * u)) return false      // beside the net, not under it
        if (abs(last.x - rim.cx) !in (0.4f * u)..(2.2f * u)) return false
        if (last.y < rim.bottom + cfg.dropMargin * u) return false            // has come down below the rim
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            if (b.t - a.t > 200) return false                     // seen continuously
            if (b.y - a.y < 0.05f * u) return false               // falling every step
            if (abs(b.x - a.x) > 0.5f * u) return false           // one smooth path (not hopping between objects)
        }
        val bw = max(1f, pts.map { it.w }.sorted()[pts.size / 2])
        val fall = (last.y - first.y) / bw / ((last.t - first.t) / 1000f)
        if (fall < cfg.unseenFall) return false
        val ref = if (makeWidths.size >= cfg.calMin) makeWidths.sorted()[makeWidths.size / 2] else cfg.ballToRim
        return bw / (ref * u) in 0.6f..1.5f                                   // ball-sized for this rim, not something near the camera
    }

    private fun toIdle() {
        phase = Phase.IDLE
        confirming = false
        lastAbove = null
        candidate = null
        reacquiring = false
        newShot()
    }

    private fun onLost(t: Long, rim: Box): Result? {
        val gap = t - lastSeenAt
        val u = rim.w
        when (phase) {
            Phase.PENDING_MAKE -> {
                if (confirming) {
                    // Not seen again: it's in the net.
                    if (t - confirmT > cfg.confirmMs) { confirming = false; return made(t, confirmW, rim, confirmWhy) }
                    return null
                }
                if (gap > cfg.pendingLostMs) return fire(t, Result.MAKE, "vanished into the net")
            }
            Phase.ARMED -> {
                if (t - armedAt > cfg.armedTimeoutMs) { toIdle(); return null }
                val c = candidate
                val a = lastAbove
                if (reacquiring && c != null && a != null && t - c.t > cfg.confirmLostMs) {
                    // Only one sighting after it vanished. Count it only if it was coming out under the net.
                    candidate = null
                    val xc = xAtLine(a.x, a.y, c.x, c.y, rim.y + cfg.ringLineFrac * rim.h)
                    if (shotLike() && insideRing(xc, rim) && c.y > rim.bottom && abs(c.x - rim.cx) < 0.9f * u) {
                        return fire(t, throughOrFront(c.w, rim, seenThrough = false), "one sighting under the net")
                    }
                    return null
                }
                val last = trail.lastOrNull()
                if (!reacquiring && last != null && gap > cfg.pendingLostMs) {
                    val prev = if (trail.size >= 2) trail[trail.size - 2] else null
                    val descending = prev != null && last.y > prev.y
                    val overOpening = last.x > rim.x && last.x < rim.right &&
                        last.y > rim.y - 0.5f * u && last.y < rim.bottom
                    if (descending && overOpening && shotLike() && gap > cfg.openingLostMs) {
                        val distance = (rim.y + cfg.ringLineFrac * rim.h - last.y) / u
                        val dt = (last.t - prev.t) / 1000f
                        if (distance in 0.08f..0.65f && dt in .03f..0.15f) {
                            val vx = (last.x - prev.x) / (u * dt)
                            val vy = (last.y - prev.y) / (u * dt) + 10.7f * dt
                            val time = (kotlin.math.sqrt(vy*vy + 42.8f * distance) - vy) / 21.4f
                            val x = (last.x - rim.cx) / u + vx * time
                            if (abs(x) > .46f && abs(vx) < 9f) return fire(t, Result.MISS, "projected wide after loss")
                        }
                    }
                    // Vanished right over the opening while falling: it went into the net.
                    if (descending && overOpening && shotLike() && gap > cfg.openingLostMs) return fire(t, Result.MAKE, "vanished over the opening")
                    // Lost beside the rim at rim height (bounced off the side, out of view): a miss.
                    val besideRim = last.y > rim.y - 0.5f * u && abs(last.x - rim.cx) in (0.6f * u)..(max(2f, missReach(last.t, last.x, rim)) * u)
                    if (gap > cfg.armedLostMs && besideRim && shotLike()) return fire(t, Result.MISS, "lost beside the rim")
                }
            }
            else -> Unit
        }
        return null
    }

    /** Why the last call was made, for the review file. */
    var lastWhy = ""
        private set

    private fun fire(t: Long, r: Result, why: String): Result {
        lastWhy = why
        confirming = false
        lastAbove = null
        candidate = null
        reacquiring = false
        newShot()
        phase = Phase.COOLDOWN
        cooldownUntil = t + cfg.cooldownMs
        return r
    }

    private fun insideRing(x: Float, rim: Box): Boolean {
        val tol = cfg.ringTolerance * rim.w
        return x > rim.x - tol && x < rim.right + tol
    }

    /** Ball should look about ball-sized next to the rim; rejects a ball near the camera overlapping the rim. */
    private fun depthOk(rim: Box): Boolean {
        // Judge the size on the way in, above the ring, where the whole ball shows: coming through the net
        // it is partly hidden and looks smaller. Only the latest sightings if it wasn't seen on the way in.
        val ws = (if (approachW.size >= 2) approachW.toList() else trail.toList().takeLast(4).map { it.w }).sorted()
        if (ws.isEmpty()) return true
        val median = ws[ws.size / 2]
        val ratio = median / (cfg.ballToRim * rim.w)
        return ratio in cfg.depthMin..cfg.depthMax
    }

    private fun xAtLine(x0: Float, y0: Float, x1: Float, y1: Float, lineY: Float): Float {
        if (y1 == y0) return x1
        val f = ((lineY - y0) / (y1 - y0)).coerceIn(0f, 1f)
        return x0 + (x1 - x0) * f
    }

    /**
     * Which detection is "our" ball this frame.
     * While a shot is in flight, stick to the tracked ball. Otherwise, any ball that
     * appears above the rim takes over (a new shot), even if we were following
     * another ball rolling around on the floor.
     */
    private fun pick(t: Long, dets: List<Detection>, rim: Box?): Detection? {
        if (dets.isEmpty()) return null
        val a = lastAbove
        if (reacquiring && rim != null && a != null) {
            // The ball vanished near the rim: look where it should come out (under the net), not where
            // the last sighting was heading.
            val u = rim.w
            val ringY = rim.y + cfg.ringLineFrac * rim.h
            val plausible = dets.filter { it.cy > ringY && abs(it.cx - a.cx()) <= cfg.reacquireWidth * u }
            val exit = plausible.minByOrNull { (it.cx - rim.cx) * (it.cx - rim.cx) + (it.cy - rim.bottom) * (it.cy - rim.bottom) }
            if (exit != null) return exit
        }
        val tracked = gated(t, dets, rim)
        if (rim != null && (phase == Phase.IDLE || phase == Phase.COOLDOWN)) {
            val u = rim.w
            fun inArmZone(d: Detection) =
                d.cy < rim.y - cfg.pickAbove * u && abs(d.cx - rim.cx) < cfg.armHalfWidth * u
            if (tracked == null || !inArmZone(tracked)) {
                val shot = dets.filter { inArmZone(it) }.maxByOrNull { it.score }
                if (shot != null) {
                    if (tracked != null) trail.clear() // switching balls: old path is irrelevant
                    return shot
                }
            }
        }
        if (tracked != null) return tracked
        val trackLive = trail.lastOrNull()?.let { t - it.t <= cfg.maxGapMs } ?: false
        if (trackLive) return null // our ball is briefly hidden; don't jump to a different one
        return if (rim != null) {
            dets.minByOrNull { (it.cx - rim.cx) * (it.cx - rim.cx) + (it.cy - rim.cy) * (it.cy - rim.cy) }
        } else {
            dets.maxByOrNull { it.score }
        }
    }

    /** Nearest detection to where the tracked ball should be now, if close enough. */
    private fun gated(t: Long, dets: List<Detection>, rim: Box?): Detection? {
        val last = trail.lastOrNull() ?: return null
        if (t - last.t > cfg.maxGapMs) return null
        val prev = if (trail.size >= 2) trail[trail.size - 2] else null
        val dt = max(1L, t - last.t).toFloat()
        var px = last.x
        var py = last.y
        if (prev != null && last.t > prev.t) {
            val span = (last.t - prev.t).toFloat()
            px += (last.x - prev.x) / span * dt
            py += (last.y - prev.y) / span * dt
        }
        val unit = rim?.w ?: (last.w * 2f)
        val gate = unit * cfg.gateRimWidths * min(3f, max(1f, dt / 33f))
        var best: Detection? = null
        var bestD = Float.MAX_VALUE
        for (d in dets) {
            val dx = d.cx - px
            val dy = d.cy - py
            val dist = kotlin.math.sqrt(dx * dx + dy * dy)
            if (dist < bestD) { bestD = dist; best = d }
        }
        return if (bestD <= gate) best else null
    }
}
