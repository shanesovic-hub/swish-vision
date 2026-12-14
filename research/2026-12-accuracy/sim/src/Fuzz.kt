package swishsim

import com.houseofswish.swishvision.core.*
import java.io.File
import java.io.PrintWriter
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream
import kotlin.math.*

class Call(val t: Long, val r: Result, val why: String, val tag: Int, val seg: Int, val fi: Int) {
    override fun toString() = "${r.name}@$t(\"$why\" tag=$tag seg=${if (seg >= 0) Seg.name(seg) else "-"})"
}

class RunOut(val calls: List<Call>, val endPhase: Phase, val maxBusyMs: Long, val idleAfterBlackout: Long, val maxTrail: Int)

object Runner {
    val cfg = TrackerConfig.forCamera(true)

    fun run(frames: List<Frame>, rim: Box, scene: Scene? = null, keep: ((Int) -> Boolean)? = null, blackoutFrom: Long = Long.MAX_VALUE): RunOut {
        val tr = ShotTracker(cfg)
        val calls = ArrayList<Call>()
        var lastTag = 0
        var busySince = -1L; var maxBusy = 0L
        var idleAfter = -1L
        var maxTrail = 0
        val tracks = scene?.tracks?.associateBy { it.tag }
        for ((fi, f) in frames.withIndex()) {
            val dets: List<Detection>; val tags: IntArray
            if (keep == null) { dets = f.dets; tags = f.tags } else {
                val d2 = ArrayList<Detection>(f.dets.size); val t2 = ArrayList<Int>(f.dets.size)
                for (i in f.dets.indices) if (keep(f.tags[i])) { d2 += f.dets[i]; t2 += f.tags[i] }
                dets = d2; tags = t2.toIntArray()
            }
            val r = tr.update(f.t, dets, rim)
            val lb = tr.lastBall
            if (lb != null) { val i = dets.indexOfFirst { it === lb }; if (i >= 0) lastTag = tags[i] }
            if (r != null) {
                val seg = tracks?.get(lastTag)?.segAt(f.t) ?: -1
                calls += Call(f.t, r, tr.lastWhy, lastTag, seg, fi)
            }
            if (tr.trail.size > maxTrail) maxTrail = tr.trail.size
            if (tr.phase != Phase.IDLE && tr.phase != Phase.COOLDOWN) { if (busySince < 0) busySince = f.t; maxBusy = max(maxBusy, f.t - busySince) } else busySince = -1
            if (f.t >= blackoutFrom && idleAfter < 0 && tr.phase == Phase.IDLE) idleAfter = f.t - blackoutFrom
        }
        return RunOut(calls, tr.phase, maxBusy, idleAfter, maxTrail)
    }
}

/** Counters keyed by strings, mergeable across threads. */
class Stats {
    val c = HashMap<String, Long>()
    fun inc(k: String, n: Long = 1) { c[k] = (c[k] ?: 0L) + n }
    fun merge(o: Stats) { for ((k, v) in o.c) inc(k, v) }
}

class Violation(val inv: String, val seed: Long, val text: String, val why: String)

class Eval(val scene: Scene, val frames: List<Frame>) {
    val violations = ArrayList<Violation>()
    val shotRows = ArrayList<String>()
}

object Evaluate {
    /** The shot a call belongs to: the tracker must have been following that shot's ball, within the shot's window. */
    fun windowOf(scene: Scene, c: Call): ShotLabel? {
        val own = scene.shots.firstOrNull { it.tag == c.tag } ?: return null
        return if (c.t >= own.tRelease - 200 && c.t <= own.tEnd) own else null
    }

    fun assign(scene: Scene, calls: List<Call>): Map<ShotLabel?, List<Call>> = calls.groupBy { windowOf(scene, it) }

    fun eventAt(scene: Scene, c: Call): String {
        val e = scene.events.filter { it.tag == c.tag && c.t >= it.t0 && c.t <= it.t1 + 1500 }.firstOrNull()
            ?: scene.events.filter { c.t >= it.t0 && c.t <= it.t1 + 1500 }.firstOrNull()
        if (e != null) return e.kind
        val f = scene.fakes.firstOrNull { it.tag == c.tag }
        if (f != null) return f.kind
        return "idle"
    }

    fun visible(scene: Scene, frames: List<Frame>, s: ShotLabel): Boolean {
        val r = scene.rim; val u = r.w
        for (f in frames) {
            if (f.t < s.tRelease || f.t > s.tEnd) continue
            for (i in f.dets.indices) if (f.tags[i] == s.tag) {
                val d = f.dets[i]
                if (abs(d.cx - r.cx) < 1.5f * u && d.cy > r.y - 1.5f * u && d.cy < r.bottom + 0.5f * u) return true
            }
        }
        return false
    }

    fun camBins(c: Cam): String {
        val az = abs(Math.toDegrees(atan2(c.px, c.py)))
        val d = hypot(c.px, c.py)
        val a = if (az < 25) "front" else if (az < 65) "diag" else "side"
        val h = if (c.pz < 0.7) "low" else "normal"
        val dd = if (d < 5.5) "close" else if (d < 9.5) "mid" else "far"
        return "$a/$h/$dd"
    }

    fun evaluate(scene: Scene, st: Stats, keepShotRows: Boolean = false): Eval {
        val tEnd = scene.lastTime() + 6000
        val frames = Render.render(scene, 1000, tEnd)
        return check(scene, frames, st, keepShotRows)
    }

    fun check(scene: Scene, frames: List<Frame>, st: Stats, keepShotRows: Boolean = false): Eval {
        val ev = Eval(scene, frames)
        val out = Runner.run(frames, scene.rim, scene, blackoutFrom = scene.blackoutFrom)
        val by = assign(scene, out.calls)
        val seed = scene.seed
        val cam = scene.cam.preset
        st.inc("cases"); st.inc("cases.kind.${scene.kind}"); st.inc("frames", frames.size.toLong())
        for (e in scene.events) st.inc("events.${scene.kind}.${e.group}.${e.kind}")
        for (s in scene.shots) s.visibleNearRim = visible(scene, frames, s)
        // ----- shots
        for (s in scene.shots) {
            val cs = by[s] ?: emptyList()
            val status = when {
                cs.isEmpty() -> "nocall"
                cs.size > 1 -> "dup"
                cs[0].r == s.truth -> "ok"
                else -> "wrong"
            }
            val vis = if (s.visibleNearRim) "vis" else "invis"
            // only the primary shot (group X) of a case counts towards accuracy; B shots in two-ball cases too, E shots in stale cases too
            for (k in listOf("all", "noise.${if (scene.noise.hard) "hard" else "normal"}", "type.${s.type.removeSuffix("_glass")}", "outcome.${s.outcome}", "cam.$cam", "bins.${camBins(scene.cam)}", "truth.${s.truth}", "case.${scene.kind}.${s.group}"))
                st.inc("shot.$vis.$k.$status")
            if (cs.size == 1) st.inc("shot.$vis.confusion.${s.truth}->${cs[0].r}")
            if (cs.size == 1 && !scene.noise.hard) st.inc("whyall.${s.truth}.${cs[0].r}.${cs[0].why}")
            if (status == "wrong" || status == "nocall") st.inc("why.$status.${s.truth}.${cs.firstOrNull()?.why ?: "-"}")
            if (cs.size > 1) {
                ev.violations += Violation("I1_one_result_per_shot", seed, "shot ${s.type}/${s.outcome} truth=${s.truth} calls=$cs", cs[1].why)
            }
            if (keepShotRows) ev.shotRows += listOf(seed, scene.kind, s.group, s.type, s.outcome, s.truth, status, cs.joinToString("|") { it.r.name + ":" + it.why }, cam, camBins(scene.cam), vis).joinToString("\t")
            // retrieval making a second call
            for (c in cs.drop(1)) if ((c.seg and 0xff) in setOf(Seg.RETRIEVE, Seg.LOOSE, Seg.PASS))
                ev.violations += Violation("I3_rebound_no_shot", seed, "second call during ${Seg.name(c.seg)} after shot ${s.type}/${s.outcome}: $cs", c.why)
            // decided by another object
            if (cs.isNotEmpty() && cs[0].tag != s.tag) st.inc("diag.decided_by_other_source.${if (cs[0].tag < 0) "fake" else scene.groupOf[cs[0].tag] ?: "?"}")
        }
        // ----- phantom calls (no shot window)
        for (c in by[null] ?: emptyList()) {
            val ek = eventAt(scene, c)
            val seg = if (c.seg >= 0) Seg.name(c.seg) else "-"
            st.inc("phantom.${scene.kind}.$ek.${c.r}"); st.inc("phantom.total"); st.inc("phantom.seg.$seg")
            st.inc("phantom_by_group.${scene.kind}.${if (c.tag < 0) "env" else scene.groupOf[c.tag] ?: "?"}.$ek")
            st.inc("phantom.why.${c.why}")
            val inv = when {
                c.tag < 0 && scene.fakes.any { it.tag == c.tag } -> "Ix_false_detection_phantom"
                scene.fakes.any { it.tag == c.tag && it.kind == "net_swing" } || ek == "net_swing" -> "I4_net_alone_no_shot"
                ek.startsWith("rebound") || (c.seg and 0xff) in setOf(Seg.RETRIEVE, Seg.LOOSE) -> "I3_rebound_no_shot"
                (c.seg and 0xff) in setOf(Seg.DRIBBLE, Seg.CARRY, Seg.PREDRIBBLE, Seg.LIFT, Seg.HOLD_HIGH, Seg.PASS) || ek.startsWith("dribble") || ek.startsWith("carry") || ek in setOf("lift_walk", "hold_high", "pass", "toss") -> "I2_dribble_carry_no_shot"
                else -> "Ix_other_phantom"
            }
            ev.violations += Violation(inv, seed, "phantom ${c} during $ek (case ${scene.kind} ${scene.detail})", c.why)
        }
        // ----- recovery
        st.inc("busy.max_s.${min(20L, out.maxBusyMs / 1000)}")
        if (out.endPhase != Phase.IDLE) ev.violations += Violation("I7_recovers_to_idle", seed, "phase at end = ${out.endPhase} (6 s after all activity)", out.endPhase.name)
        if (scene.blackoutFrom != Long.MAX_VALUE) {
            st.inc("blind.idle_after_s.${if (out.idleAfterBlackout < 0) "never" else (out.idleAfterBlackout / 1000).toString()}")
            if (out.idleAfterBlackout < 0 || out.idleAfterBlackout > 5000) ev.violations += Violation("I7_recovers_to_idle", seed, "not IDLE within 5 s of detections stopping (${out.idleAfterBlackout} ms)", "blackout")
        }
        // ----- differential checks
        if (scene.kind == "stale" || scene.kind == "twoball") {
            val x = scene.shots.first { it.group == "X" }
            val keep = { tag: Int -> tag < 0 || scene.groupOf[tag] == "X" }
            val alone = Runner.run(frames, scene.rim, scene, keep)
            // X's result = calls made during X's window, whichever ball the tracker was following (calls made while following
            // another *shot* belong to that shot); "alone" = same frames with every non-X detection removed.
            val otherShotTags = scene.shots.filter { it !== x }.map { it.tag }.toSet()
            val inWin = { c: Call -> c.t >= x.tRelease - 200 && c.t <= x.tEnd && c.tag !in otherShotTags }
            val aloneX = alone.calls.filter(inWin)
            val fullX = out.calls.filter(inWin)
            if (fullX.map { it.r } == aloneX.map { it.r } && fullX.any { it.tag != x.tag }) st.inc("diff.${scene.kind}.taken_over_same_result")
            val a = aloneX.map { it.r }; val f = fullX.map { it.r }
            val inv = if (scene.kind == "stale") "I6_no_stale_state" else if (scene.detail.endsWith("other_shot")) "I5b_second_shot_changes_result" else "I5_second_ball_no_takeover"
            st.inc("diff.${scene.kind}.${if (a == f) "same" else "changed"}")
            val sub = if (scene.kind == "stale") scene.detail.substringBefore('>') else scene.detail.substringAfter('+')
            st.inc("diff.${scene.kind}.$sub.${if (a == f) "same" else "changed"}")
            if (scene.kind == "stale") {
                val gap = scene.detail.substringAfter("gap=").toLong()
                st.inc("diff.stale.gap_${if (gap < 1000) "0.3-1s" else if (gap < 2000) "1-2s" else if (gap < 3000) "2-3s" else "3-5s"}.${if (a == f) "same" else "changed"}")
            }
            if (a != f) {
                val aOk = a == listOf(x.truth); val fOk = f == listOf(x.truth)
                st.inc("diff.${scene.kind}.changed.${if (aOk) "alone_ok" else "alone_bad"}->${if (fOk) "ok" else "bad"}")
                ev.violations += Violation(inv, seed, "X ${x.type}/${x.outcome} truth=${x.truth}: alone=$aloneX with-other=$fullX (${scene.detail})", (fullX.firstOrNull() ?: aloneX.firstOrNull())?.why ?: "")
            }
        }
        for (v in ev.violations) { st.inc("viol.${v.inv}"); st.inc("violwhy.${v.inv}.${v.why}") }
        return ev
    }
}

object Shrink {
    /** ddmin over frames, then over single detections. pred must hold for the input. */
    fun shrink(frames0: List<Frame>, budget: Int = 6000, pred: (List<Frame>) -> Boolean): List<Frame> {
        var cur = frames0.filter { true }
        var evals = 0
        fun test(c: List<Frame>): Boolean { evals++; return pred(c) }
        // frames
        var n = 2
        while (cur.size >= 2 && evals < budget) {
            val chunk = ceil(cur.size / n.toDouble()).toInt()
            var reduced = false
            var i = 0
            while (i < cur.size && evals < budget) {
                val cand = cur.subList(0, i) + cur.subList(min(cur.size, i + chunk), cur.size)
                if (cand.isNotEmpty() && test(cand)) { cur = cand; reduced = true } else i += chunk
            }
            if (!reduced) { if (chunk <= 1) break; n = min(cur.size, n * 2) } else n = max(2, n - 1)
        }
        // detections inside frames
        var changed = true
        while (changed && evals < budget) {
            changed = false
            for (fi in cur.indices) {
                val f = cur[fi]
                if (f.dets.isEmpty()) continue
                for (di in f.dets.indices.reversed()) {
                    if (evals >= budget) break
                    val g = cur[fi]
                    if (di >= g.dets.size) continue
                    val nf = Frame(g.t, g.dets.filterIndexed { k, _ -> k != di }, g.tags.filterIndexed { k, _ -> k != di }.toIntArray())
                    val cand = cur.toMutableList(); cand[fi] = nf
                    if (test(cand)) { cur = cand; changed = true }
                }
            }
            // drop frames that became empty if allowed
            val ne = cur.filter { it.dets.isNotEmpty() }
            if (ne.size < cur.size && test(ne)) cur = ne
        }
        return cur
    }

    fun line(f: Frame, rim: Box) = "${f.t} ${rim.x} ${rim.y} ${rim.w} ${rim.h} | " + f.dets.joinToString("; ") { "${it.cx} ${it.cy} ${it.w} ${it.h} ${it.score}" }
}

object Main {
    @JvmStatic
    fun main(args: Array<String>) {
        when (args.getOrNull(0)) {
            "fuzz" -> fuzz(args[1].toLong(), args[2].toLong(), args[3].toInt(), File(args[4]), args.getOrNull(5)?.toLong() ?: Long.MAX_VALUE, args.getOrNull(6))
            "repro" -> repro(args[1].toLong(), args.getOrNull(2))
            "dump" -> dump(args[1].toLong(), args[2].toInt(), File(args[3]), args.getOrNull(4))
            "long" -> LongSession.run(args[1].toLong(), args[2].toLong(), File(args[3]))
            "shrink" -> ShrinkAll.run(File(args[1]), File(args[2]), args[3].toInt(), args.getOrNull(4))
            "physics" -> physicsStats(args[1].toInt())
            "real" -> realWhys(File(args[1]))
            "classify" -> classify(File(args[1]), args[2].toInt())
            "trace2" -> trace2(args[1].toLong(), args[2].toLong(), args[3].toLong(), args.getOrNull(4))
            "trace" -> trace(args[1].toLong(), args.getOrNull(2)?.toLong() ?: 0L, args.getOrNull(3)?.toLong() ?: Long.MAX_VALUE)
            else -> println("usage: fuzz <seed0> <n> <threads> <outdir> [secondsBudget] | repro <seed> | dump <seed0> <n> <dir> | long <seed> <seconds> <outdir> | shrink <violations.tsv> <outdir> <perCluster> | physics <n>")
        }
    }

    fun physicsStats(n: Int) {
        val st = Stats()
        for (i in 0 until n) {
            val rng = Rng(9_000_000L + i)
            val s = Cases.newScene(9_000_000L + i, rng)
            val b = Builder(s, rng)
            val x = b.shot("X", 1000)
            st.inc("type.${x.type.removeSuffix("_glass")}.${x.truth}")
            st.inc("outcome.${x.outcome}")
            st.inc("all.${x.truth}")
            if (!x.info.made) {
                // where the miss comes down: horizontal distance from the rim centre when it first drops below 2.5 m
                val tr = s.tracks.first(); val pp = DoubleArray(3)
                var t = x.tArrive
                while (t < tr.tEnd && (tr.at(t, pp) < 0 || pp[2] > 2.5)) t += 5
                val d = hypot(pp[0], pp[1])
                st.inc("miss_down_dist_m.${x.outcome}.${"%.1f".format(min(3.0, floor(d * 4) / 4))}")
                st.inc("miss_time_s.${x.outcome}.${"%.1f".format(min(3.0, floor((t - x.tArrive) / 250.0) / 4))}")
            }
        }
        st.c.toSortedMap().forEach { (k, v) -> println("$k\t$v") }
    }

    /** Runs the real replays and counts the tracker's reasons for calls matched to truth (for comparing sim vs real). */
    fun realWhys(dir: File) {
        val st = Stats()
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".replay.gz") }.sorted()) {
            val name = f.name.removeSuffix(".replay.gz")
            val tr = ShotTracker(TrackerConfig.forCamera(name in RealSessions.EXPERIMENTAL))
            val calls = ArrayList<Triple<Long, Result, String>>()
            java.util.zip.GZIPInputStream(f.inputStream()).bufferedReader().useLines { lines ->
                for (ln in lines) {
                    if (ln.isBlank()) continue
                    val parts = ln.split("|"); val raw = parts[0].trim().split(" ")
                    val t = raw[0].toLong(); val head = raw.map { it.toFloat() }
                    val rim = if (head.size >= 5 && head[3] > 0) Box(head[1], head[2], head[3], head[4]) else null
                    val dets = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.split(";")?.map { val v = it.trim().split(" ").map(String::toFloat); Detection(v[0], v[1], v[2], v[3], v[4]) } ?: emptyList()
                    tr.update(t, dets, rim)?.let { calls += Triple(t, it, tr.lastWhy) }
                }
            }
            val truth = File(dir, "$name.truth.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { val p = it.trim().split(Regex("\\s+")); Triple(p[0].toLong(), p[1], p[2]) }
            for ((t, kind, want) in truth) {
                if (kind != "auto") { st.inc("real.manual.$want"); continue }
                val c = calls.firstOrNull { abs(it.first - t) <= 1200 } ?: continue
                st.inc("whyall.$want.${c.second}.${c.third}")
            }
        }
        st.c.toSortedMap().forEach { (k, v) -> println("$k\t$v") }
    }

    /** For a sample of violations per invariant: which environment noise sources were present in the scene. */
    fun classify(tsv: File, per: Int) {
        val rows = tsv.readLines().filter { !it.startsWith("ERROR") }.map { it.split("\t") }.groupBy { it[0] }
        for ((inv, rs) in rows.toSortedMap()) {
            val st = Stats()
            val sample = rs.distinctBy { it[1] }.take(per)
            for (r in sample) {
                val sc = Cases.build(r[1].toLong())
                val stAbove = sc.fakes.any { it is StaticFP && it.cyU < 0 }
                val stBelow = sc.fakes.any { it is StaticFP && it.cyU >= 0 }
                val rnd = sc.noise.pFP > 0
                val net = sc.fakes.any { it is NetSwing }
                st.inc("n")
                if (stAbove) st.inc("static_fp_above_rim"); if (stBelow) st.inc("static_fp_below_rim"); if (rnd) st.inc("random_fp")
                if (net) st.inc("net_fp"); if (sc.noise.hard) st.inc("hard_noise")
                if (!stAbove && !stBelow && !rnd && !net) st.inc("no_false_detections_at_all")
                if (!stAbove && !stBelow && !rnd && !net && !sc.noise.hard) st.inc("clean_and_normal_noise")
            }
            println("$inv\ttotal=${rs.size}\tsampled=${sample.size}\t" + st.c.toSortedMap().entries.joinToString(" ") { "${it.key}=${it.value}" })
        }
    }

    /** Differential trace: tracker with everything vs. tracker with only group-X detections. */
    fun trace2(seed: Long, from: Long, to: Long, kind: String?) {
        val s = Cases.build(seed, kind)
        val frames = Render.render(s, 1000, s.lastTime() + 6000)
        val a = ShotTracker(Runner.cfg); val b = ShotTracker(Runner.cfg)
        fun f(o: Any, n: String) = ShotTracker::class.java.getDeclaredField(n).also { it.isAccessible = true }.get(o)
        println("rim=${s.rim} ringY=${s.rim.y + 0.25f * s.rim.h} bottom=${s.rim.bottom}")
        for (fr in frames) {
            val keep = fr.dets.indices.filter { fr.tags[it] < 0 || s.groupOf[fr.tags[it]] == "X" }
            val ra = a.update(fr.t, fr.dets, s.rim)
            val rb = b.update(fr.t, keep.map { fr.dets[it] }, s.rim)
            if (fr.t < from || fr.t > to) continue
            println("${fr.t} full=${a.phase}${if (ra != null) " CALL $ra ${a.lastWhy}" else ""} aw=${f(a, "approachW")} mw=${f(a, "makeWidths")} | alone=${b.phase}${if (rb != null) " CALL $rb ${b.lastWhy}" else ""} aw=${f(b, "approachW")} mw=${f(b, "makeWidths")} | ${fr.dets.indices.joinToString("; ") { "${fr.tags[it]}:${fr.dets[it].cx},${fr.dets[it].cy},${fr.dets[it].w}" }}")
        }
    }

    fun trace(seed: Long, from: Long, to: Long) {
        val s = Cases.build(seed)
        val frames = Render.render(s, 1000, s.lastTime() + 6000)
        val tr = ShotTracker(Runner.cfg)
        val p = DoubleArray(3); val o = DoubleArray(3)
        println("rim=${s.rim} ringY=${s.rim.y + 0.25f * s.rim.h} bottom=${s.rim.bottom} cx=${s.rim.cx} roi=${s.roi}")
        for (f in frames) {
            val r = tr.update(f.t, f.dets, s.rim)
            if (f.t < from || f.t > to) continue
            val truth = s.tracks.joinToString(" ") { t -> val sg = t.at(f.t, p); if (sg < 0) "" else { s.cam.project(p[0], p[1], p[2], o); "[%d %s xyz=%.2f,%.2f,%.2f uv=%.0f,%.0f d=%.0f]".format(t.tag, Seg.name(sg), p[0], p[1], p[2], o[0], o[1], s.cam.ballPx(o[2])) } }
            println("${f.t} ${tr.phase} ${f.dets.indices.joinToString("; ") { "${f.tags[it]}:${f.dets[it].cx},${f.dets[it].cy},${f.dets[it].w}x${f.dets[it].h},${f.dets[it].score}" }}  ${if (r != null) "CALL $r ${tr.lastWhy}" else ""}  | $truth")
        }
    }

    fun repro(seed: Long, kind: String?) {
        val s = Cases.build(seed, kind)
        val st = Stats()
        val ev = Evaluate.evaluate(s, st, true)
        println("seed=$seed kind=${s.kind} detail=${s.detail} cam=${s.cam.describe()} rim=${s.rim} noise=${s.noise.describe()}")
        for (sh in s.shots) println("shot tag=${sh.tag} group=${sh.group} ${sh.type} ${sh.outcome} truth=${sh.truth} release=${sh.tRelease} arrive=${sh.tArrive} gone=${sh.info.tGone} end=${sh.tEnd} rimContacts=${sh.info.rimContacts} catch=${sh.info.caughtHow} vis=${sh.visibleNearRim}")
        for (e in s.events) println("event ${e.kind} tag=${e.tag} group=${e.group} ${e.t0}..${e.t1}")
        for (f in s.fakes) println("fake ${f.kind} tag=${f.tag} ${f.t0}..${f.t1}")
        val out = Runner.run(ev.frames, s.rim, s)
        println("calls: ${out.calls}")
        ev.violations.forEach { println("VIOLATION ${it.inv}: ${it.text}") }
        ev.shotRows.forEach { println("row: $it") }
    }

    fun dump(seed0: Long, n: Int, dir: File, kind: String?) {
        dir.mkdirs()
        for (i in 0 until n) {
            val s = Cases.build(seed0 + i, kind)
            val frames = Render.render(s, 1000, s.lastTime() + 6000)
            PrintWriter(GZIPOutputStream(File(dir, "sim_${seed0 + i}.replay.gz").outputStream())).use { w -> frames.forEach { w.println(Shrink.line(it, s.rim)) } }
        }
    }

    fun fuzz(seed0: Long, n: Long, threads: Int, out: File, budgetS: Long, kind: String? = null) {
        out.mkdirs()
        val next = AtomicLong(0)
        val start = System.currentTimeMillis()
        val all = Stats()
        val viol = PrintWriter(File(out, "violations.tsv").bufferedWriter())
        val shotsOut = PrintWriter(GZIPOutputStream(File(out, "shots.tsv.gz").outputStream()).bufferedWriter())
        val lock = Any()
        val ws = (0 until threads).map {
            Thread {
                val st = Stats()
                while (true) {
                    val i = next.getAndIncrement()
                    if (i >= n || (System.currentTimeMillis() - start) / 1000 > budgetS) break
                    val seed = seed0 + i
                    try {
                        val s = Cases.build(seed, kind)
                        val ev = Evaluate.evaluate(s, st, true)
                        synchronized(lock) {
                            for (v in ev.violations) viol.println("${v.inv}\t${v.seed}\t${s.kind}\t${s.detail}\t${s.cam.preset}\t${v.why}\t${v.text}")
                            for (r in ev.shotRows) shotsOut.println(r)
                        }
                    } catch (e: Throwable) {
                        st.inc("errors"); synchronized(lock) { viol.println("ERROR\t$seed\t\t\t\t${e}\t${e.stackTrace.take(3)}") }
                    }
                    if (i % 20000 == 0L) synchronized(lock) { println("progress $i ${(System.currentTimeMillis() - start) / 1000}s"); viol.flush() }
                }
                synchronized(lock) { all.merge(st) }
            }.also { it.start() }
        }
        ws.forEach { it.join() }
        viol.close(); shotsOut.close()
        all.inc("elapsed_s", (System.currentTimeMillis() - start) / 1000)
        PrintWriter(File(out, "stats.tsv")).use { w -> all.c.toSortedMap().forEach { (k, v) -> w.println("$k\t$v") } }
        println("done: cases=${all.c["cases"]} elapsed=${all.c["elapsed_s"]}s")
    }
}
