package com.houseofswish.swishvision.traj

import java.io.File

/** Feature dump for every baseline call: trajectory evidence at several look-ahead delays, with its truth label. */
fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "/home/claude/research/traj/results/features.csv" })
    val looks = listOf(0L, 400L, 800L, 1200L)
    val sb = StringBuilder()
    sb.append("session,t,call,why,kind,want,look,").append(ShotJudge.NAMES.joinToString(",")).append('\n')
    for (name in Replay.NAMES) {
        val frames = Replay.frames(name)
        val base = BaselineDecider(Replay.cfgFor(name))
        val trk = TrajTracker()
        val pending = ArrayList<Pair<Call, Int>>() // call, next look index
        val basePt = HashMap<Long, Triple<Long, Float, Float>>()
        val rows = ArrayList<Triple<Call, Long, FloatArray>>()
        val calls = ArrayList<Call>()
        for (fr in frames) {
            trk.update(fr.t, fr.dets, fr.rim)
            base.update(fr.t, fr.dets, fr.rim)?.let {
                calls += it; pending += Pair(it, 0)
                val lp = base.tracker.trail.lastOrNull(); val rim = fr.rim
                if (lp != null && rim != null) basePt[it.t] = Triple(lp.t, (lp.x - rim.cx) / rim.w, (lp.y - rim.y - 0.25f * rim.h) / rim.w)
            }
            val it = pending.listIterator()
            while (it.hasNext()) {
                var (c, li) = it.next()
                while (li < looks.size && fr.t >= c.t + looks[li]) {
                    rows += Triple(c, looks[li], ShotJudge.features(trk, c.t, fr.t, basePt[c.t]))
                    li++
                }
                if (li >= looks.size) it.remove() else it.set(Pair(c, li))
            }
        }
        val lab = Replay.labels(name, calls)
        for ((c, look, f) in rows) {
            val l = lab[c.t]
            sb.append(name).append(',').append(c.t).append(',').append(c.r).append(',').append(c.why.replace(',', ';')).append(',')
                .append(l?.first ?: "extra").append(',').append(l?.second ?: "none").append(',').append(look).append(',')
                .append(f.joinToString(",") { if (it.isNaN()) "" else String.format("%.4f", it) }).append('\n')
        }
        System.err.println("$name calls=${calls.size}")
    }
    out.writeText(sb.toString())
}
