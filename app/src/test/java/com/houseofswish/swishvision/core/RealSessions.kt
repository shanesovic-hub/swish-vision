package com.houseofswish.swishvision.core

import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Replays recorded ball detections from real sessions through the tracker and scores the calls
 * against what actually happened. Guards against changes that help one camera setup but hurt another.
 *
 * Each session: <name>.replay.gz (one line per analysed frame: "t rimX rimY rimW rimH | cx cy w h score; ...")
 * and <name>.truth.txt ("t kind truth": auto = the camera made a call there, manual = the player added a
 * shot the camera missed; truth MAKE, MISS or none).
 */
object RealSessions {

    data class Score(val name: String, val right: Int, val total: Int, val extra: Int, val wrong: List<String>)

    /** Floors: today's results. A change may not make any session worse than this. */
    /** Sessions recorded with the retrained (experimental) detector: replayed with its settings. */
    val EXPERIMENTAL = setOf("driveway_ft_v2_2026-10-04", "driveway_mixed_2026-10-05", "driveway_threes_2026-10-05", "driveway_close_2026-10-06", "driveway_evening_2026-10-09", "driveway_v3_2026-10-13",
        "driveway_nov_2026-11-11_1624", "driveway_nov_2026-11-11_1654", "driveway_nov_2026-11-11_2007", "driveway_nov_2026-11-12_1638", "driveway_nov_2026-11-13_1546",
        "driveway_two_2026-12-09", "driveway_dec14_2026-12-14", "driveway_dec16_2026-12-16", "driveway_dec19_2026-12-19")

    // Floors raised Dec 14 2026 to the Codex tracker's scores (2075/2153); extra-call limits unchanged.
    private val FLOORS = mapOf(
        "basement_2026-10-01" to Pair(134, 2),      // right calls of 145, extra calls allowed
        "outdoor_layups_2026-10-01" to Pair(65, 1), // of 68
        "dusk_layups_2026-10-01" to Pair(86, 1),    // of 94 (the extra one is a miss the player logged 6 s late)
        "outdoor_ft_2026-10-02" to Pair(48, 1),     // of 50
        "night_ft_2026-10-02" to Pair(94, 1),       // of 98
        "basement_mid_2026-10-03" to Pair(95, 1),   // of 104
        "driveway_ft_v2_2026-10-04" to Pair(138, 1), // of 145, recorded with the experimental camera
        "driveway_mixed_2026-10-05" to Pair(18, 0),  // of 19, experimental camera, layups/mid/free throws
        "driveway_threes_2026-10-05" to Pair(8, 0),  // of 10, experimental camera, threes (long rim bounces)
        "driveway_close_2026-10-06" to Pair(164, 0), // of 171, experimental camera, close shots, adult rebounding
        "driveway_evening_2026-10-09" to Pair(142, 0), // of 143, experimental camera, adult rebounding under the hoop
        "driveway_v3_2026-10-13" to Pair(153, 0),    // of 159, retrained (v3) camera, dusk into dark
        // November 2026: five driveway sessions, camera side-on to the hoop (732 shots, 97.7% right).
        // The misses left are mostly balls that roll off the front of the rim and drop beside the net.
        "driveway_nov_2026-11-11_1624" to Pair(43, 0),  // of 43
        "driveway_nov_2026-11-11_1654" to Pair(95, 0),  // of 95
        "driveway_nov_2026-11-11_2007" to Pair(188, 0), // of 190, night
        "driveway_nov_2026-11-12_1638" to Pair(236, 0), // of 243
        "driveway_nov_2026-11-13_1546" to Pair(157, 0), // of 161
        // Dec 9 2026: two players, two balls, camera low and front-left of the hoop. Shots 1-182 judged from the rim
        // close-ups (the app's own calls: 170/182), plus 3 makes it never called. Still wrong: balls dropping in
        // front of or just beside the rim called makes, and two layups dropping through off-centre called misses.
        "driveway_two_2026-12-09" to Pair(184, 1),      // of 185
        "driveway_dec14_2026-12-14" to Pair(204, 0),    // of 214; judged from close-ups, all 10 errors = ball beside the net
        "driveway_dec16_2026-12-16" to Pair(165, 0),    // of 172; judged from close-ups + 6 player flips
        "driveway_dec19_2026-12-19" to Pair(213, 2),    // of 223; close-ups + 9 flips; 2 extras = calls the player undid
        "gym_test5" to Pair(27, 1),                 // of 30
    )

    fun runAll(dir: File? = null, verbose: Boolean = false): List<String> {
        val failures = ArrayList<String>()
        for ((name, floor) in FLOORS) {
            val s = score(name, dir)
            if (verbose) {
                println("${s.name}: ${s.right}/${s.total} right, ${s.extra} extra")
                s.wrong.forEach { println("   $it") }
            }
            if (s.right < floor.first) failures += "${s.name}: ${s.right}/${s.total} right (needs ${floor.first})"
            if (s.extra > floor.second) failures += "${s.name}: ${s.extra} extra calls (allowed ${floor.second})"
        }
        return failures
    }

    private fun open(name: String, dir: File?): InputStream =
        if (dir != null) File(dir, name).inputStream()
        else RealSessions::class.java.getResourceAsStream("/sessions/$name") ?: error("missing test session $name")

    fun score(name: String, dir: File? = null, cfg: TrackerConfig? = null): Score {
        val calls = ArrayList<Triple<Long, Result, String>>()
        val tracker = ShotTracker(cfg ?: TrackerConfig.forCamera(name in EXPERIMENTAL))
        GZIPInputStream(open("$name.replay.gz", dir)).bufferedReader().useLines { lines ->
            for (ln in lines) {
                if (ln.isBlank()) continue
                val parts = ln.split("|")
                val raw = parts[0].trim().split(" ")
                val t = raw[0].toLong() // not via Float: camera times are too big for a Float's precision
                val head = raw.map { it.toFloat() }
                val rim = if (head.size >= 5 && head[3] > 0) Box(head[1], head[2], head[3], head[4]) else null
                val dets = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.split(";")?.map {
                    val v = it.trim().split(" ").map(String::toFloat)
                    Detection(v[0], v[1], v[2], v[3], v[4])
                } ?: emptyList()
                tracker.update(t, dets, rim)?.let { calls += Triple(t, it, tracker.lastWhy) }
            }
        }
        val truth = open("$name.truth.txt", dir).bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { val p = it.trim().split(Regex("\\s+")); Triple(p[0].toLong(), p[1], p[2]) }
        val autos = truth.filter { it.second == "auto" }.map { it.first }
        val used = HashSet<Long>()
        var right = 0
        val wrong = ArrayList<String>()
        for ((t, kind, want) in truth) {
            val match = calls.firstOrNull { c ->
                c.first !in used && if (kind == "auto") {
                    kotlin.math.abs(c.first - t) <= 1200
                } else {
                    // The camera missed this shot: a call in the 6 s before the player added it, not one of the camera's own.
                    t - c.first in 0..6000 && autos.none { kotlin.math.abs(c.first - it) <= 1200 }
                }
            }
            if (match != null) used += match.first
            val got = match?.second?.name ?: "none"
            if (got == want) right++ else wrong += "$t $kind: wanted $want, got $got${match?.let { " (${it.third})" } ?: ""}"
        }
        val extra = calls.count { it.first !in used }
        return Score(name, right, truth.size, extra, wrong)
    }
}
