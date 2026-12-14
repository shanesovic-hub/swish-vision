package com.houseofswish.swishvision.traj

import com.houseofswish.swishvision.core.*

/** Confirms the copied scorer reproduces RealSessions.score exactly, and lists the baseline's wrong calls. */
fun main() {
    var r1 = 0; var r2 = 0; var n = 0
    for (name in Replay.NAMES) {
        val official = RealSessions.score(name, Replay.SESSIONS)
        val mine = Replay.score(name, Replay.run(Replay.frames(name), BaselineDecider(Replay.cfgFor(name))))
        check(official.right == mine.right && official.extra == mine.extra && official.wrong == mine.wrong) { "mismatch $name" }
        r1 += official.right; r2 += mine.right; n += official.total
        println(String.format("%-30s %4d/%-4d extra %d floor %s", name, official.right, official.total, official.extra, if (mine.belowFloor) "BELOW" else "ok"))
        official.wrong.forEach { println("   $it") }
    }
    println("TOTAL official $r1 / copied $r2 of $n")
}
