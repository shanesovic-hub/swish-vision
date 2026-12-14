package swishsim

import com.houseofswish.swishvision.core.*
import java.io.File
import java.io.PrintWriter
import kotlin.math.*

/** Shrinks saved violations into minimal reproductions. */
object ShrinkAll {
    fun run(violations: File, outDir: File, perCluster: Int, kind: String? = null) {
        val rows = violations.readLines().filter { !it.startsWith("ERROR") }.map { it.split("\t") }
        val clusters = rows.groupBy { it[0] + "\t" + it[5] }
        val index = PrintWriter(File(outDir, "INDEX.tsv").also { it.parentFile.mkdirs() })
        index.println("invariant\twhy\tcases_in_cluster\tseed\tframes_full\tframes_min\tfile")
        for ((key, rs) in clusters.toSortedMap()) {
            val (inv, why) = key.split("\t")
            for (r in rs.sortedBy { it[1].toLong() }.take(perCluster)) {
                val seed = r[1].toLong()
                val scene = Cases.build(seed, kind)
                val frames = Render.render(scene, 1000, scene.lastTime() + 6000)
                val pred = { fs: List<Frame> -> Evaluate.check(scene, fs, Stats()).violations.any { it.inv == inv && it.why == why } }
                if (!pred(frames)) { index.println("$inv\t$why\t${rs.size}\t$seed\t${frames.size}\tNOT-REPRODUCED\t-"); continue }
                val t0 = System.currentTimeMillis()
                val min = Shrink.shrink(frames, 4000, pred)
                val dir = File(outDir, inv).also { it.mkdirs() }
                val f = File(dir, "seed_$seed.txt")
                PrintWriter(f).use { w ->
                    val ev = Evaluate.check(scene, frames, Stats())
                    val evm = Evaluate.check(scene, min, Stats())
                    w.println("# invariant: $inv   why: $why")
                    w.println("# seed: $seed  (reproduce: java -cp ... swishsim.Main repro $seed)")
                    w.println("# case: ${scene.kind} ${scene.detail}")
                    w.println("# camera: ${scene.cam.describe()}  rim box: ${scene.rim}")
                    w.println("# noise: ${scene.noise.describe()}")
                    for (sh in scene.shots) w.println("# shot tag=${sh.tag} group=${sh.group} ${sh.type} ${sh.outcome} truth=${sh.truth} release=${sh.tRelease} arrive=${sh.tArrive} window_end=${sh.tEnd} rimContacts=${sh.info.rimContacts} catch=${sh.info.caughtHow}")
                    for (e in scene.events) w.println("# event ${e.kind} tag=${e.tag} group=${e.group} ${e.t0}..${e.t1}")
                    for (fk in scene.fakes) if (fk.tag > 0) w.println("# fake ${fk.kind} tag=${fk.tag} ${fk.t0}..${fk.t1}")
                    ev.violations.filter { it.inv == inv }.forEach { w.println("# full run: ${it.text}") }
                    evm.violations.filter { it.inv == inv }.forEach { w.println("# minimal run: ${it.text}") }
                    w.println("# full frames: ${frames.size}, minimal frames: ${min.size} (shrunk in ${System.currentTimeMillis() - t0} ms)")
                    w.println("# format: t_ms rimX rimY rimW rimH | cx cy w h score; ...   [tags of each detection: group of the source]")
                    for (fr in min) w.println(Shrink.line(fr, scene.rim) + "   # " + fr.tags.joinToString(",") { if (it < 0) "env$it" else (scene.groupOf[it] ?: "?") + it })
                }
                index.println("$inv\t$why\t${rs.size}\t$seed\t${frames.size}\t${min.size}\t${f.relativeTo(outDir)}")
                index.flush()
            }
        }
        index.close()
    }
}

/** A two-hour session: shots, rebounds, dribbling, net swings, second balls. Watches the tracker's memory. */
object LongSession {
    fun run(seed: Long, seconds: Long, outDir: File) {
        outDir.mkdirs()
        val rng = Rng(seed)
        val s = Cases.newScene(seed, rng, rng.pick(listOf("side", "front_diag", "front")))
        s.kind = "long"
        val b = Builder(s, rng)
        var t = 2000L
        var nShots = 0
        while (t < seconds * 1000) {
            val r = rng.d()
            when {
                r < 0.75 -> { val x = b.shot("X", t); nShots++; t = max(x.tEnd, s.tracks.last().tEnd - rng.u(2000.0, 3000.0).toLong()) + rng.u(300.0, 2500.0).toLong() }
                r < 0.95 -> { val e = Cases.nonShot(b, rng.pickW(Cases.NONSHOT), "E", t); t = max(e.t1, s.lastTime()) + rng.u(500.0, 3000.0).toLong() }
                else -> { val x = b.shot("X", t); nShots++; b.loose("B", x.tArrive - 1000, rng.chance(0.5)); t = max(x.tEnd, s.lastTime()) + 1000 }
            }
        }
        Cases.environment(s, rng, t)
        val t0 = System.currentTimeMillis()
        val frames = Render.render(s, 1000, s.lastTime() + 6000)
        val st = Stats()
        val ev = Evaluate.check(s, frames, st, true)
        // memory: run again watching the internal collections
        val tr = ShotTracker(Runner.cfg)
        fun field(n: String) = ShotTracker::class.java.getDeclaredField(n).also { it.isAccessible = true }
        val fSpots = field("spots"); val fApp = field("approachW"); val fMw = field("makeWidths")
        var mTrail = 0; var mSpots = 0; var mApp = 0; var mMw = 0
        val samples = ArrayList<String>()
        for ((i, f) in frames.withIndex()) {
            tr.update(f.t, f.dets, s.rim)
            val a = tr.trail.size; val b2 = (fSpots.get(tr) as List<*>).size; val c = (fApp.get(tr) as List<*>).size; val d = (fMw.get(tr) as Collection<*>).size
            mTrail = max(mTrail, a); mSpots = max(mSpots, b2); mApp = max(mApp, c); mMw = max(mMw, d)
            if (i % (frames.size / 12) == 0) samples += "t=${f.t / 1000}s trail=$a spots=$b2 approachW=$c makeWidths=$d"
        }
        val rt = Runtime.getRuntime()
        PrintWriter(File(outDir, "long_$seed.txt")).use { w ->
            w.println("seed=$seed simulated=${(frames.last().t - frames.first().t) / 1000}s frames=${frames.size} shots=$nShots events=${s.events.size} cam=${s.cam.describe()} rim=${s.rim}")
            w.println("max sizes over the session: trail=$mTrail (cap ${Runner.cfg.trailMax}) spots=$mSpots (cap 20) approachW=$mApp (cap 12) makeWidths=$mMw (cap 15)")
            samples.forEach { w.println(it) }
            w.println("heap used after run: ${(rt.totalMemory() - rt.freeMemory()) / 1_000_000} MB; wall ${System.currentTimeMillis() - t0} ms")
            w.println("violations: " + ev.violations.groupBy { it.inv }.mapValues { it.value.size })
            st.c.toSortedMap().forEach { (k, v) -> w.println("$k\t$v") }
            ev.violations.forEach { w.println("V\t${it.inv}\t${it.why}\t${it.text}") }
        }
        println(File(outDir, "long_$seed.txt").readLines().take(16).joinToString("\n"))
    }
}
