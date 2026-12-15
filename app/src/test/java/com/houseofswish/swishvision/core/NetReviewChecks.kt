package com.houseofswish.swishvision.core

import java.io.File

/** Checks for the logging-only net review (NetReview) and the low-arc review queue (LowArcWatcher). */
object NetReviewChecks {
    fun runAll(resources: File? = null): List<String> {
        val f = ArrayList<String>()
        val root = resources ?: File("src/test/resources").takeIf { it.isDirectory }
        // Codex's Dec 14 fixture: exactly the 10 corrected false makes are flagged (in-sample, development data).
        val fixture = root?.let { File(it, "net/dec14_net_fixture.tsv") }
        if (fixture != null && fixture.exists()) {
            val hits = ArrayList<Int>()
            fixture.readLines().drop(1).forEach { line ->
                val row = line.split('\t')
                val samples = row[3].split(' ').filter { it.isNotBlank() }.map { p -> NetReview.Sample(p.substringBefore(',').toInt(), p.substringAfter(',').toFloat()) }
                val flag = NetReview.flagPossibleFalseMake(row[1], row[2], samples)
                val why = NetReview.check(row[1], row[2], samples)
                if (flag != (why == NetReview.FLAG)) f += "net review: check() and flag disagree for ${row[0]} ($why)"
                if (flag) hits += row[0].toInt()
            }
            if (hits != listOf(9, 70, 81, 84, 97, 98, 104, 124, 152, 165)) f += "net review: Dec 14 fixture flagged $hits"
        } else f += "net review: fixture missing"
        val ok = listOf(100, 150, 200, 250, 300, 350, 400).map { NetReview.Sample(it, .72f) }
        fun t(s: List<NetReview.Sample>) = NetReview.flagPossibleFalseMake("MAKE", "MISS", s)
        if (!t(ok)) f += "net review: clean steady net should flag"
        if (t(ok.drop(1))) f += "net review: late first sample should not flag"
        if (t(emptyList())) f += "net review: no samples should not flag"
        if (t(ok.reversed())) f += "net review: out-of-order samples should not flag"
        if (!t(ok.filter { it.dtMs != 250 })) f += "net review: one 100 ms gap is allowed"
        if (t(ok.map { if (it.dtMs == 250) it.copy(dtMs = 240) else if (it.dtMs == 300) it.copy(dtMs = 345) else it })) f += "net review: 105 ms gap should not flag"
        if (t(ok.map { if (it.dtMs == 100) it.copy(mesh = .22f) else it })) f += "net review: one moving-net sample must keep the MAKE"
        if (t(ok.map { it.copy(mesh = Float.NaN) })) f += "net review: invalid samples should not flag"
        if (NetReview.flagPossibleFalseMake("MISS", "MISS", ok)) f += "net review: must never act on a MISS"
        if (NetReview.flagPossibleFalseMake("MAKE", null, ok)) f += "net review: no vote should not flag"
        if (NetReview.flagPossibleFalseMake("MAKE", "MAKE", ok)) f += "net review: MAKE vote should not flag"

        // Low arcs: the moments Codex's low_arc.py finds in the recorded sessions, nothing else.
        val sessions = root?.let { File(it, "sessions") }
        if (sessions != null && sessions.isDirectory) {
            val want = mapOf(
                "driveway_dec14_2026-12-14" to listOf(1120876162L, 1121199247L),
                "driveway_nov_2026-11-12_1638" to listOf(690972393L, 691278921L),
                "driveway_nov_2026-11-13_1546" to listOf(775912448L),
                "driveway_v3_2026-10-13" to listOf(1161854188L, 1162889873L))
            for (file in sessions.listFiles()!!.filter { it.name.endsWith(".replay.gz") }.sorted()) {
                val name = file.name.removeSuffix(".replay.gz")
                val truth = File(sessions, "$name.truth.txt")
                val calls = if (truth.exists()) truth.readLines().mapNotNull { it.trim().split(Regex("\\s+"))[0].toLongOrNull() }.sorted() else emptyList()
                val w = LowArcWatcher()
                val got = ArrayList<Long>()
                var ci = 0
                ReplayFrames.forEachFrame(file) { t, rim, balls ->
                    while (ci < calls.size && calls[ci] <= t + 2200) { w.call(calls[ci]); ci++ }
                    w.update(t, rim, balls).forEach { got += it.t }
                }
                w.update(Long.MAX_VALUE / 4, null, emptyList()).forEach { got += it.t }
                val expect = want[name] ?: emptyList()
                if (got != expect) f += "low arcs: $name found $got, expected $expect"
            }
        }
        // A call within 2.2 s of the top of the arc suppresses it; a call 2.3 s away does not.
        fun arcRun(callAt: Long?): Int {
            val w = LowArcWatcher(); val rim = Box(900f, 200f, 100f, 60f); var n = 0
            if (callAt != null) w.call(callAt)
            for (i in 0..20) {
                val t = 1000L + i * 33
                val y = 0.15f + 0.012f * (i - 10) * (i - 10) // top 0.15 rim widths below the rim top at i = 10
                n += w.update(t, rim, listOf(Detection(950f, 200f + y * 100f, 50f, 50f, 0.9f))).size
            }
            n += w.update(10_000, rim, emptyList()).size
            return n
        }
        if (arcRun(null) != 1) f += "low arcs: synthetic low arc not found"
        if (arcRun(1330 + 2100) != 0) f += "low arcs: a call 2.1 s after the top should suppress it"
        if (arcRun(1330 + 2300) != 1) f += "low arcs: a call 2.3 s after the top should not suppress it"
        return f
    }
}

/** Minimal replay reader shared by checks. */
object ReplayFrames {
    fun forEachFrame(file: File, fn: (Long, Box?, List<Detection>) -> Unit) {
        java.util.zip.GZIPInputStream(file.inputStream()).bufferedReader().forEachLine { ln ->
            val p = ln.split("|"); val h = p[0].trim().split(" ").filter { it.isNotEmpty() }
            if (h.size < 5) return@forEachLine
            val r = Box(h[1].toFloat(), h[2].toFloat(), h[3].toFloat(), h[4].toFloat())
            val ds = if (p.size > 1) p[1].split(";").mapNotNull { s ->
                val v = s.trim().split(" ").filter { it.isNotEmpty() }
                if (v.size < 5) null else Detection(v[0].toFloat(), v[1].toFloat(), v[2].toFloat(), v[3].toFloat(), v[4].toFloat())
            } else emptyList()
            fn(h[0].toLong(), if (r.w > 0f) r else null, ds)
        }
    }
}
