package com.houseofswish.swishvision.traj

import com.houseofswish.swishvision.core.*
import java.io.File

/**
 * Experiment driver. Every variant is scored with the RealSessions matching rules (Replay.score, verified identical
 * to RealSessions.score on the baseline). Parameters are chosen by leave-one-session-out: for each held-out session,
 * the grid point with the most right calls over the other 18 sessions, among those keeping all 18 at or above
 * their floors (ties: earliest grid point; the grid starts with "no change").
 */
object Exp {
    val OUT = File("/home/claude/research/traj/results")

    class Row(val variant: String, val cvRight: Int, val cvBelow: Int, val fullRight: Int, val fullBelow: Int, val fullExtra: Int,
              val two: String, val chosenFull: String, val folds: String)

    /** per[param][session] -> Score */
    fun loso(family: String, labels: List<String>, per: List<Map<String, Replay.Score>>): Row {
        fun pick(train: List<String>): Int {
            var best = -1; var bestR = Int.MIN_VALUE
            for ((i, m) in per.withIndex()) {
                if (train.any { m[it]!!.belowFloor }) continue
                val r = train.sumOf { m[it]!!.right }
                if (r > bestR) { bestR = r; best = i }
            }
            if (best >= 0) return best
            // nothing keeps every training session at its floor: most right calls
            return per.indices.maxByOrNull { i -> train.sumOf { per[i][it]!!.right } }!!
        }
        var cv = 0; var cvBelow = 0
        val folds = StringBuilder()
        for (s in Replay.NAMES) {
            val i = pick(Replay.NAMES - s)
            val sc = per[i][s]!!
            cv += sc.right; if (sc.belowFloor) cvBelow++
            if (i != 0) folds.append("$s<-[${labels[i]}] ")
        }
        val fi = pick(Replay.NAMES)
        val full = per[fi]
        val two = full["driveway_two_2026-12-09"]!!
        return Row(family, cv, cvBelow, full.values.sumOf { it.right }, full.values.count { it.belowFloor }, full.values.sumOf { it.extra },
            "${two.right}/${two.total} x${two.extra}", labels[fi], folds.toString().ifEmpty { "all folds chose grid point 0" })
    }

    /** A single fixed variant (no tuning): its CV result equals its full result. */
    fun fixed(name: String, per: Map<String, Replay.Score>): Row {
        val two = per["driveway_two_2026-12-09"]!!
        val r = per.values.sumOf { it.right }; val b = per.values.count { it.belowFloor }
        return Row(name, r, b, r, b, per.values.sumOf { it.extra }, "${two.right}/${two.total} x${two.extra}", "(fixed)", "")
    }

    fun writeRows(file: String, rows: List<Row>) {
        val sb = StringBuilder("variant\tcv_right\tcv_below_floor\tfull_right\tfull_below_floor\tfull_extra\tdriveway_two(full)\tchosen_on_all_19\tfold_choices\n")
        for (r in rows) sb.append("${r.variant}\t${r.cvRight}\t${r.cvBelow}\t${r.fullRight}\t${r.fullBelow}\t${r.fullExtra}\t${r.two}\t${r.chosenFull}\t${r.folds}\n")
        File(OUT, file).writeText(sb.toString())
        println(sb)
    }

    // ---------- second opinion ----------

    class Rec(val c: Call, val f: FloatArray)

    /** Baseline calls with their trajectory features at look-ahead [look], per session (rules off). */
    fun record(name: String, look: Long, frames: List<Frame> = Replay.frames(name), cfg: TrackerConfig = Replay.cfgFor(name)): List<Rec> {
        val so = SecondOpinion(cfg, OverrideParams(look = look))
        val out = ArrayList<Rec>()
        var lastT = 0L
        for (fr in frames) { lastT = fr.t; so.update(fr.t, fr.dets, fr.rim)?.let { out += Rec(it, so.lastFeatures!!) } }
        val tail = so.finish(lastT)
        // finish() recomputes features; it only happens for calls in the last [look] ms of a stream
        for (c in tail) out += Rec(c, so.lastFeatures!!)
        return out
    }

    fun applyAll(recs: List<Rec>, p: OverrideParams) = recs.map { val (r, why) = Override.apply(it.c.r, it.c.why, it.f, p); Call(it.c.t, r, why) }

    val NaNf = Float.NaN

    fun families(look: Long): Map<String, List<OverrideParams>> {
        val off = OverrideParams(look = look)
        val m = LinkedHashMap<String, List<OverrideParams>>()
        m["R1 MHT wrong-ball re-judge"] = listOf(off) + listOf(0.5f, 1f, 2f).flatMap { j -> listOf(-0.25f, -0.15f, -0.05f).flatMap { tol ->
            listOf(0.3f, 0.45f).flatMap { e -> listOf(0.8f, 1.0f, 1.2f).map { v -> off.copy(r1Jump = j, judge = JudgeParams(ringTol = tol, exitMax = e, freeFall = v)) } } } }
        m["R1b MHT re-judge, positive evidence only"] = listOf(off) + listOf(1f, 2f).flatMap { j -> listOf(-0.25f, -0.15f, -0.05f).flatMap { tol ->
            listOf(0.3f, 0.45f).flatMap { e -> listOf(0.8f, 1.0f).flatMap { v -> listOf(false, true).map { om ->
                off.copy(r1Jump = j, judge = JudgeParams(ringTol = tol, exitMax = e, freeFall = v), r1NeedExit = true, r1OnlyToMake = om) } } } } }
        m["R2 net deceleration"] = listOf(off) + listOf(0.9f, 1.0f, 1.1f, 1.2f, 1.3f).map { off.copy(r2V = it) }
        m["R3 size depth cue"] = listOf(off) + listOf(1.15f, 1.2f, 1.25f, 1.3f, 1.4f, 1.5f).map { off.copy(r3W = it) }
        m["R4 crossing geometry"] = listOf(off) + listOf(NaNf, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f).flatMap { x -> listOf(NaNf, 0.1f, 0.15f, 0.2f, 0.25f).map { i -> off.copy(r4X = x, r4In = i) } }.drop(1)
        m["R5 rebound after call"] = listOf(off) + listOf(0.2f, 0.3f, 0.5f, 0.8f).map { off.copy(r5B = it) }
        return m
    }

    fun secondOpinion(looks: List<Long>) {
        val rows = ArrayList<Row>()
        val detail = StringBuilder("look\tfamily\tparams\tsession\tright\ttotal\textra\tbelow\n")
        for (look in looks) {
            val recs = Replay.NAMES.associateWith { record(it, look) }
            // sanity: with all rules off, the held calls score exactly like the baseline
            val base = Replay.NAMES.associateWith { Replay.score(it, recs[it]!!.map { r -> r.c }) }
            rows += fixed("SO look=$look, rules off (= baseline, latency only)", base)
            val fams = families(look)
            val perFam = LinkedHashMap<String, List<Map<String, Replay.Score>>>()
            for ((fam, grid) in fams) {
                val per = grid.map { p -> Replay.NAMES.associateWith { Replay.score(it, applyAll(recs[it]!!, p)) } }
                perFam[fam] = per
                for ((i, m) in per.withIndex()) for ((s, sc) in m) detail.append("$look\t$fam\t${grid[i].label()}\t$s\t${sc.right}\t${sc.total}\t${sc.extra}\t${sc.belowFloor}\n")
                rows += loso("SO look=$look $fam", grid.map { it.label() }, per)
            }
            // All families together: per fold each family's grid point is chosen on the 18 training sessions alone,
            // then the chosen rules are combined (R1 first, then R2..R5 in order) and applied to the held-out session.
            rows += combined(look, fams, perFam, recs)
        }
        File(OUT, "so_grid_detail.tsv").writeText(detail.toString())
        writeRows("so_leaderboard.tsv", rows)
    }

    private fun choose(per: List<Map<String, Replay.Score>>, train: List<String>): Int {
        var best = 0; var bestR = Int.MIN_VALUE
        for ((i, m) in per.withIndex()) {
            if (train.any { m[it]!!.belowFloor }) continue
            val r = train.sumOf { m[it]!!.right }
            if (r > bestR) { bestR = r; best = i }
        }
        return best
    }

    private fun merge(look: Long, fams: Map<String, List<OverrideParams>>, idx: Map<String, Int>): OverrideParams {
        var p = OverrideParams(look = look)
        for ((fam, grid) in fams) {
            val q = grid[idx[fam]!!]
            if (fam.startsWith("R1b") && !p.r1Jump.isNaN()) continue // R1 already chosen: R1b would override it
            p = p.copy(
                r1Jump = if (!q.r1Jump.isNaN()) q.r1Jump else p.r1Jump, judge = if (!q.r1Jump.isNaN()) q.judge else p.judge,
                r1NeedExit = if (!q.r1Jump.isNaN()) q.r1NeedExit else p.r1NeedExit, r1OnlyToMake = if (!q.r1Jump.isNaN()) q.r1OnlyToMake else p.r1OnlyToMake,
                r2V = if (!q.r2V.isNaN()) q.r2V else p.r2V, r3W = if (!q.r3W.isNaN()) q.r3W else p.r3W,
                r4X = if (!q.r4X.isNaN()) q.r4X else p.r4X, r4In = if (!q.r4In.isNaN()) q.r4In else p.r4In, r5B = if (!q.r5B.isNaN()) q.r5B else p.r5B)
        }
        return p
    }

    private fun combined(look: Long, fams: Map<String, List<OverrideParams>>, perFam: Map<String, List<Map<String, Replay.Score>>>, recs: Map<String, List<Rec>>): Row {
        var cv = 0; var cvBelow = 0
        val folds = StringBuilder()
        for (s in Replay.NAMES) {
            val train = Replay.NAMES - s
            val p = merge(look, fams, fams.keys.associateWith { choose(perFam[it]!!, train) })
            val sc = Replay.score(s, applyAll(recs[s]!!, p))
            cv += sc.right; if (sc.belowFloor) cvBelow++
            if (p.label() != "L=$look") folds.append("$s<-[${p.label()}] ")
        }
        val pf = merge(look, fams, fams.keys.associateWith { choose(perFam[it]!!, Replay.NAMES) })
        val full = Replay.NAMES.associateWith { Replay.score(it, applyAll(recs[it]!!, pf)) }
        val two = full["driveway_two_2026-12-09"]!!
        return Row("SO look=$look ALL families (per-family LOSO choice)", cv, cvBelow, full.values.sumOf { it.right }, full.values.count { it.belowFloor },
            full.values.sumOf { it.extra }, "${two.right}/${two.total} x${two.extra}", pf.label(), folds.toString().ifEmpty { "all folds: no rule" })
    }

    // ---------- full replacement ----------

    fun runDecider(frames: List<Frame>, d: Decider): List<Call> = Replay.run(frames, d)

    fun trajOnly() {
        val grid = ArrayList<TrajOnlyParams>()
        for (tol in listOf(-0.15f, -0.25f, -0.05f)) for (e in listOf(0.45f, 0.6f)) for (v in listOf(1.0f, 1.2f, 9f)) for (dm in listOf(400L, 250L))
            for (rd in listOf(Float.NaN, 1.0f)) for (gap in listOf(250L, 700L))
            grid += TrajOnlyParams(judge = JudgeParams(ringTol = tol, exitMax = e, freeFall = v, reacqDepth = rd), decideMs = dm, maxCrossGapMs = gap)
        val labels = grid.map { "tol=${it.judge.ringTol} exit=${it.judge.exitMax} ff=${it.judge.freeFall} decide=${it.decideMs} reacq=${it.judge.reacqDepth} crossGap=${it.maxCrossGapMs}" }
        val per = grid.mapIndexed { i, p ->
            val m = Replay.NAMES.associateWith { Replay.score(it, runDecider(Replay.frames(it), TrajOnlyDecider(p))) }
            System.err.println("trajOnly ${labels[i]}: ${m.values.sumOf { it.right }} extra ${m.values.sumOf { it.extra }}")
            m
        }
        val detail = StringBuilder("params\tsession\tright\ttotal\textra\tbelow\n")
        for ((i, m) in per.withIndex()) for ((s, sc) in m) detail.append("${labels[i]}\t$s\t${sc.right}\t${sc.total}\t${sc.extra}\t${sc.belowFloor}\n")
        File(OUT, "trajonly_detail.tsv").writeText(detail.toString())
        // Replacement has no "no change" grid point, so LOSO here picks the best on the 18 even if some fall below floor.
        writeRows("trajonly_leaderboard.tsv", listOf(loso("TrajOnly full replacement (MHT + physics judge)", labels, per)))
    }

    /** Baseline, plus trajectory-only calls where the baseline made no call within [gapMs]. */
    class FillIn(cfg: TrackerConfig, p: TrajOnlyParams, val gapMs: Long, val onlyMiss: Boolean) : Decider {
        val base = BaselineDecider(cfg)
        val traj = TrajOnlyDecider(p)
        private var lastBase = Long.MIN_VALUE / 2
        private val pend = ArrayList<Call>()
        override fun update(t: Long, dets: List<Detection>, rim: Box?): Call? {
            val b = base.update(t, dets, rim)
            val tc = traj.update(t, dets, rim)
            if (b != null) { lastBase = t; pend.removeAll { kotlin.math.abs(it.t - t) <= gapMs } }
            if (tc != null && t - lastBase > gapMs && (!onlyMiss || tc.r == Result.MISS)) pend += tc
            if (b != null) return b
            val due = pend.firstOrNull { t - it.t > gapMs } ?: return null
            pend.remove(due)
            return Call(due.t, due.r, "fill-in " + due.why)
        }
    }

    fun fillIn() {
        val grid = ArrayList<Triple<Long, Boolean, TrajOnlyParams>>()
        grid += Triple(-1L, false, TrajOnlyParams())
        for (gap in listOf(1500L, 2500L)) for (om in listOf(true, false)) for (tol in listOf(-0.15f, -0.05f)) grid += Triple(gap, om, TrajOnlyParams(judge = JudgeParams(ringTol = tol, freeFall = 9f, reacqDepth = 1.0f), decideMs = 250))
        val labels = grid.map { if (it.first < 0) "off" else "gap=${it.first} onlyMiss=${it.second} tol=${it.third.judge.ringTol}" }
        val per = grid.mapIndexed { i, (gap, om, p) ->
            val m = Replay.NAMES.associateWith { n ->
                val d: Decider = if (gap < 0) BaselineDecider(Replay.cfgFor(n)) else FillIn(Replay.cfgFor(n), p, gap, om)
                Replay.score(n, runDecider(Replay.frames(n), d))
            }
            System.err.println("fill ${labels[i]}: ${m.values.sumOf { it.right }} extra ${m.values.sumOf { it.extra }} below ${m.values.count { it.belowFloor }}")
            m
        }
        writeRows("fillin_leaderboard.tsv", listOf(loso("Fill-in: baseline + TrajOnly calls where baseline silent", labels, per)))
    }
}

fun main(args: Array<String>) {
    when (args.getOrElse(0) { "so" }) {
        "so" -> Exp.secondOpinion(args.drop(1).map { it.toLong() }.ifEmpty { listOf(0L, 400L, 800L, 1200L) })
        "trajonly" -> Exp.trajOnly()
        "fill" -> Exp.fillIn()
        "trajwrong" -> {
            val p = TrajOnlyParams(judge = JudgeParams(ringTol = args[1].toFloat(), exitMax = args[2].toFloat(), freeFall = args[3].toFloat(), reacqDepth = args.getOrElse(5) { "NaN" }.toFloat()), decideMs = args[4].toLong())
            val kinds = HashMap<String, Int>()
            for (n in Replay.NAMES) {
                val sc = Replay.score(n, Exp.runDecider(Replay.frames(n), TrajOnlyDecider(p)))
                for (w in sc.wrong) { val k = w.substringAfter(": "); kinds[k] = (kinds[k] ?: 0) + 1 }
                kinds["extra"] = (kinds["extra"] ?: 0) + sc.extra
                println("$n ${sc.right}/${sc.total} extra ${sc.extra}")
            }
            println(kinds)
        }
        "verify", "heldout" -> {
            // verify|heldout look r1Jump tol exit ff r2V r3W r4X r4In r5B needExit onlyToMake
            val a = args.drop(1).map { it.toFloat() }
            val p = OverrideParams(look = a[0].toLong(), r1Jump = a[1], judge = JudgeParams(ringTol = a[2], exitMax = a[3], freeFall = a[4]),
                r2V = a[5], r3W = a[6], r4X = a[7], r4In = a[8], r5B = a[9], r1NeedExit = a[10] > 0f, r1OnlyToMake = a[11] > 0f)
            println("params: ${p.label()}")
            fun runSO(frames: List<Frame>, cfg: TrackerConfig): List<Call> {
                val so = SecondOpinion(cfg, p)
                val out = ArrayList<Call>()
                var lastT = 0L
                for (fr in frames) { lastT = fr.t; so.update(fr.t, fr.dets, fr.rim)?.let { out += it } }
                out += so.finish(lastT)
                return out
            }
            if (args[0] == "verify") {
                var tot = 0; var below = 0
                for (n in Replay.NAMES) {
                    val sc = Replay.score(n, runSO(Replay.frames(n), Replay.cfgFor(n)))
                    tot += sc.right; if (sc.belowFloor) below++
                    println(String.format("%-30s %4d/%-4d extra %d %s", n, sc.right, sc.total, sc.extra, if (sc.belowFloor) "BELOW FLOOR" else ""))
                }
                println("end-to-end SecondOpinion decider: $tot right, $below below floor")
            } else {
                for (f in listOf("dec8", "dec9full")) {
                    val frames = Replay.frames(File(Replay.HELDOUT, "$f.replay.gz"))
                    val cfg = TrackerConfig.forCamera(true)
                    val b = Replay.run(frames, BaselineDecider(cfg))
                    val v = runSO(frames, cfg)
                    val bm = b.associateBy { it.t }; val vm = v.associateBy { it.t }
                    var changed = 0
                    for (c in v) { val o = bm[c.t]; if (o == null || o.r != c.r) { changed++; println("$f ${c.t} baseline=${o?.r ?: "none"} (${o?.why}) -> ${c.r} (${c.why})") } }
                    for (c in b) if (c.t !in vm) { changed++; println("$f ${c.t} baseline=${c.r} -> none") }
                    println("$f: baseline calls ${b.size} (MAKE ${b.count { it.r == Result.MAKE }}), variant calls ${v.size} (MAKE ${v.count { it.r == Result.MAKE }}), changed $changed")
                }
            }
        }
        "explain" -> {
            // explain look r1Jump tol exit ff r2V r3W r4X r4In r5B  (use NaN for off)
            val a = args.drop(1).map { it.toFloat() }
            val p = OverrideParams(look = a[0].toLong(), r1Jump = a[1], judge = JudgeParams(ringTol = a[2], exitMax = a[3], freeFall = a[4]),
                r2V = a[5], r3W = a[6], r4X = a[7], r4In = a[8], r5B = a[9], r1NeedExit = a.getOrElse(10) { 0f } > 0f, r1OnlyToMake = a.getOrElse(11) { 0f } > 0f)
            var fix = 0; var brk = 0
            for (n in Replay.NAMES) {
                val recs = Exp.record(n, p.look)
                val lab = Replay.labels(n, recs.map { it.c })
                for (r in recs) {
                    val (res, why) = Override.apply(r.c.r, r.c.why, r.f, p)
                    if (res == r.c.r) continue
                    val want = lab[r.c.t]?.second ?: "none"
                    if (want == res.name) fix++ else if (want == r.c.r.name) brk++
                    println("$n ${r.c.t} base=${r.c.r} (${r.c.why}) -> $res ($why) truth=$want")
                }
            }
            println("fix=$fix break=$brk")
        }
    }
}
