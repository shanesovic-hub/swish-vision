package com.houseofswish.swishvision.traj

import com.houseofswish.swishvision.core.*
import kotlin.math.abs

/**
 * Physics judgement of one shot from its trajectory features (see [ShotJudge]); null = no opinion.
 * Used on its own by [TrajOnlyDecider] and as rule R1 of [SecondOpinion].
 */
data class JudgeParams(
    val ringTol: Float = -0.15f,   // crossing counted inside the ring if |x| <= 0.5 + ringTol
    val exitMax: Float = 0.45f,    // ball seen below the box further than this from the centre: outside the net
    val freeFall: Float = 1.0f,    // exit no slower than this fraction of free fall: not slowed by a net
    val frontW: Float = 1.25f,     // ball this much bigger below the ring than on approach: in front of the rim
    val reacqDepth: Float = Float.NaN, // if set: use the first sighting under the ring (within this depth, U) when the crossing wasn't seen
)

object Physics {
    /** Where the ball crossed the ring line: seen (two sightings straddling it), else the gravity fit. */
    fun xc(f: FloatArray): Float {
        val o = f[ShotJudge.IDX["xObs"]!!]
        return if (!o.isNaN()) o else f[ShotJudge.IDX["xPred"]!!]
    }

    /** As [xc], but after a gap a first sighting just under the ring outranks a long extrapolation
     *  (backboard shots: the approach parabola doesn't know about the glass). */
    fun xcReacquired(f: FloatArray, maxDepth: Float): Float {
        val o = f[ShotJudge.IDX["xObs"]!!]
        if (!o.isNaN()) return o
        val fy = f[ShotJudge.IDX["firstPostY"]!!]
        if (!fy.isNaN() && fy <= maxDepth) return f[ShotJudge.IDX["firstPostX"]!!]
        return f[ShotJudge.IDX["xPred"]!!]
    }

    fun judge(f: FloatArray, p: JudgeParams): Pair<Result, String>? {
        val x = if (p.reacqDepth.isNaN()) xc(f) else xcReacquired(f, p.reacqDepth)
        if (x.isNaN()) return null
        if (abs(x) > 0.5f + p.ringTol) return Pair(Result.MISS, "traj: crossed outside the ring")
        val exitX = f[ShotJudge.IDX["exitX"]!!]
        val vRatio = f[ShotJudge.IDX["vRatio"]!!]
        val wPost = f[ShotJudge.IDX["wPostRatio"]!!]
        if (!exitX.isNaN() && exitX > p.exitMax) return Pair(Result.MISS, "traj: came down outside the net")
        if (!vRatio.isNaN() && vRatio >= p.freeFall) return Pair(Result.MISS, "traj: fell freely past the net")
        if (!wPost.isNaN() && wPost >= p.frontW) return Pair(Result.MISS, "traj: in front of the rim (size)")
        return Pair(Result.MAKE, if (exitX.isNaN()) "traj: vanished into the net" else "traj: slowed through the net")
    }
}

/**
 * Override rules for the second opinion. Each is off when its threshold is NaN.
 *  R1 (multi-hypothesis): the baseline decided on a detection that is not on the most likely ball track
 *     (jump >= r1Jump U) -> use the physics judgement of the best track instead.
 *  R2 (net deceleration): baseline MAKE, but the ball was seen below the box falling at least r2V x free fall
 *     both from the ring and through the net zone -> MISS.
 *  R3 (depth from size): baseline MAKE, but below the ring the ball is r3W x bigger than on approach -> MISS.
 *  R4 (crossing geometry): baseline MAKE, but the fitted ring crossing and the exit are both further than r4X
 *     from the centre -> MISS; baseline MISS, but both within r4In and the exit was slowed (vRatio < 0.8) -> MAKE.
 *  R5 (rebound): baseline MAKE, but the best track rises back r5B above the ring after crossing -> MISS.
 */
data class OverrideParams(
    val look: Long = 800,
    val judge: JudgeParams = JudgeParams(),
    val r1Jump: Float = Float.NaN,
    val r2V: Float = Float.NaN,
    val r3W: Float = Float.NaN,
    val r4X: Float = Float.NaN,
    val r4In: Float = Float.NaN,
    val r5B: Float = Float.NaN,
    val r1NeedExit: Boolean = false, // R1 only when the best track was seen below the box (never on a vanish)
    val r1OnlyToMake: Boolean = false,
) {
    fun label() = buildString {
        append("L=$look")
        if (!r1Jump.isNaN()) append(" R1j=$r1Jump tol=${judge.ringTol} exit=${judge.exitMax} ff=${judge.freeFall}" + (if (r1NeedExit) " needExit" else "") + (if (r1OnlyToMake) " onlyToMake" else ""))
        if (!r2V.isNaN()) append(" R2v=$r2V")
        if (!r3W.isNaN()) append(" R3w=$r3W")
        if (!r4X.isNaN()) append(" R4x=$r4X")
        if (!r4In.isNaN()) append(" R4in=$r4In")
        if (!r5B.isNaN()) append(" R5b=$r5B")
    }
}

object Override {
    private fun g(f: FloatArray, n: String) = f[ShotJudge.IDX[n]!!]

    /** The (possibly changed) call for a baseline call [r] given its features [f]. */
    fun apply(r: Result, why: String, f: FloatArray, p: OverrideParams): Pair<Result, String> {
        if (!p.r1Jump.isNaN()) {
            val j = g(f, "baseJump")
            val seenBelow = !g(f, "exitX").isNaN()
            if (!j.isNaN() && j >= p.r1Jump && (seenBelow || !p.r1NeedExit) && (r == Result.MISS || !p.r1OnlyToMake)) {
                val v = Physics.judge(f, p.judge)
                if (v != null && v.first != r) return Pair(v.first, "R1 best track: ${v.second}")
            }
        }
        if (r == Result.MAKE) {
            if (!p.r2V.isNaN()) {
                val a = g(f, "vRatio"); val b = g(f, "vyPostRatio")
                if (!a.isNaN() && !b.isNaN() && a >= p.r2V && b >= p.r2V) return Pair(Result.MISS, "R2 fell freely past the net")
            }
            if (!p.r3W.isNaN()) {
                val w = g(f, "wPostRatio")
                if (!w.isNaN() && w >= p.r3W) return Pair(Result.MISS, "R3 bigger below the ring (in front)")
            }
            if (!p.r4X.isNaN()) {
                val x = Physics.xc(f); val e = g(f, "exitX")
                if (!x.isNaN() && !e.isNaN() && abs(x) >= p.r4X && e >= p.r4X) return Pair(Result.MISS, "R4 crossed and exited outside")
            }
            if (!p.r5B.isNaN()) {
                val b = g(f, "bounce")
                if (!b.isNaN() && b <= -p.r5B) return Pair(Result.MISS, "R5 rebounded above the ring")
            }
        } else if (!p.r4In.isNaN()) {
            val x = Physics.xc(f); val e = g(f, "exitX"); val v = g(f, "vRatio")
            if (!x.isNaN() && !e.isNaN() && !v.isNaN() && abs(x) <= p.r4In && e <= p.r4In && v < 0.8f) return Pair(Result.MAKE, "R4 crossed inside, slowed under the net")
        }
        return Pair(r, why)
    }
}

/**
 * Second opinion on-device form: the baseline ShotTracker runs unchanged; the trajectory tracker runs beside it.
 * Each baseline call is held for [OverrideParams.look] ms, then announced, possibly changed by [Override].
 * The call keeps the baseline's decision time as the shot time (announcement latency = look).
 */
class SecondOpinion(cfg: TrackerConfig, val p: OverrideParams, val trajCfg: TrajConfig = TrajConfig()) : Decider {
    val base = BaselineDecider(cfg)
    val trk = TrajTracker(trajCfg)
    private class Held(val c: Call, val basePt: Triple<Long, Float, Float>?)
    private val held = ArrayList<Held>()
    var lastFeatures: FloatArray? = null
        private set

    override fun update(t: Long, dets: List<Detection>, rim: Box?): Call? {
        trk.update(t, dets, rim)
        base.update(t, dets, rim)?.let {
            val lp = base.tracker.trail.lastOrNull()
            val bp = if (lp != null && rim != null) Triple(lp.t, (lp.x - rim.cx) / rim.w, (lp.y - rim.y - trajCfg.ringLineFrac * rim.h) / rim.w) else null
            held += Held(it, bp)
        }
        val h = held.firstOrNull() ?: return null
        if (t < h.c.t + p.look) return null
        held.removeAt(0)
        return resolve(h, t)
    }

    private fun resolve(h: Held, t: Long): Call {
        val f = ShotJudge.features(trk, h.c.t, t, h.basePt)
        lastFeatures = f
        val (r, why) = Override.apply(h.c.r, h.c.why, f, p)
        return Call(h.c.t, r, why)
    }

    /** End of stream: resolve whatever is still held with the frames seen. */
    fun finish(t: Long): List<Call> = held.map { resolve(it, t) }.also { held.clear() }
}
