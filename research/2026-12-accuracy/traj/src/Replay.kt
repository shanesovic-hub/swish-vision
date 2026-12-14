package com.houseofswish.swishvision.traj

import com.houseofswish.swishvision.core.*
import java.io.File
import java.util.zip.GZIPInputStream

/** One analysed frame of a replay. */
class Frame(val t: Long, val rim: Box?, val dets: List<Detection>)

/** A make/miss call with its time and reason. */
data class Call(val t: Long, val r: Result, val why: String)

/** Anything that turns frames into calls (baseline ShotTracker, trajectory judge, combinations). */
interface Decider {
    fun update(t: Long, dets: List<Detection>, rim: Box?): Call?
}

class BaselineDecider(cfg: TrackerConfig) : Decider {
    val tracker = ShotTracker(cfg)
    override fun update(t: Long, dets: List<Detection>, rim: Box?): Call? =
        tracker.update(t, dets, rim)?.let { Call(t, it, tracker.lastWhy) }
}

object Replay {
    val SESSIONS = File("/home/claude/research/baseline/app/src/test/resources/sessions")
    val HELDOUT = File("/home/claude/research/data/heldout")

    // Copied from RealSessions (read-only baseline) so the trajectory deciders can be scored by the same rules.
    val EXPERIMENTAL = setOf("driveway_ft_v2_2026-10-04", "driveway_mixed_2026-10-05", "driveway_threes_2026-10-05", "driveway_close_2026-10-06", "driveway_evening_2026-10-09", "driveway_v3_2026-10-13",
        "driveway_nov_2026-11-11_1624", "driveway_nov_2026-11-11_1654", "driveway_nov_2026-11-11_2007", "driveway_nov_2026-11-12_1638", "driveway_nov_2026-11-13_1546",
        "driveway_two_2026-12-09")
    val FLOORS = mapOf(
        "basement_2026-10-01" to Pair(133, 2), "outdoor_layups_2026-10-01" to Pair(63, 1), "dusk_layups_2026-10-01" to Pair(84, 1),
        "outdoor_ft_2026-10-02" to Pair(47, 1), "night_ft_2026-10-02" to Pair(91, 1), "basement_mid_2026-10-03" to Pair(93, 1),
        "driveway_ft_v2_2026-10-04" to Pair(137, 1), "driveway_mixed_2026-10-05" to Pair(18, 0), "driveway_threes_2026-10-05" to Pair(8, 0),
        "driveway_close_2026-10-06" to Pair(162, 0), "driveway_evening_2026-10-09" to Pair(139, 0), "driveway_v3_2026-10-13" to Pair(153, 0),
        "driveway_nov_2026-11-11_1624" to Pair(43, 0), "driveway_nov_2026-11-11_1654" to Pair(95, 0), "driveway_nov_2026-11-11_2007" to Pair(187, 0),
        "driveway_nov_2026-11-12_1638" to Pair(236, 0), "driveway_nov_2026-11-13_1546" to Pair(157, 0),
        "driveway_two_2026-12-09" to Pair(181, 1), "gym_test5" to Pair(27, 1),
    )
    val NAMES = FLOORS.keys.toList()

    private val cache = HashMap<String, List<Frame>>()

    fun frames(file: File): List<Frame> = cache.getOrPut(file.path) {
        val out = ArrayList<Frame>()
        GZIPInputStream(file.inputStream()).bufferedReader().useLines { lines ->
            for (ln in lines) {
                if (ln.isBlank()) continue
                val parts = ln.split("|")
                val raw = parts[0].trim().split(" ")
                val t = raw[0].toLong()
                val head = raw.map { it.toFloat() }
                val rim = if (head.size >= 5 && head[3] > 0) Box(head[1], head[2], head[3], head[4]) else null
                val dets = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.split(";")?.map {
                    val v = it.trim().split(" ").map(String::toFloat)
                    Detection(v[0], v[1], v[2], v[3], v[4])
                } ?: emptyList()
                out += Frame(t, rim, dets)
            }
        }
        out
    }

    fun frames(name: String) = frames(File(SESSIONS, "$name.replay.gz"))

    fun truth(name: String): List<Triple<Long, String, String>> =
        File(SESSIONS, "$name.truth.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { val p = it.trim().split(Regex("\\s+")); Triple(p[0].toLong(), p[1], p[2]) }

    fun run(frames: List<Frame>, d: Decider): List<Call> {
        val calls = ArrayList<Call>()
        for (f in frames) d.update(f.t, f.dets, f.rim)?.let { calls += it }
        return calls
    }

    data class Score(val name: String, val right: Int, val total: Int, val extra: Int, val wrong: List<String>) {
        val belowFloor: Boolean get() { val f = FLOORS[name] ?: return false; return right < f.first || extra > f.second }
    }

    /** Verbatim matching rules of RealSessions.score. */
    fun score(name: String, calls: List<Call>): Score {
        val truth = truth(name)
        val autos = truth.filter { it.second == "auto" }.map { it.first }
        val used = HashSet<Long>()
        var right = 0
        val wrong = ArrayList<String>()
        for ((t, kind, want) in truth) {
            val match = calls.firstOrNull { c ->
                c.t !in used && if (kind == "auto") {
                    kotlin.math.abs(c.t - t) <= 1200
                } else {
                    t - c.t in 0..6000 && autos.none { kotlin.math.abs(c.t - it) <= 1200 }
                }
            }
            if (match != null) used += match.t
            val got = match?.r?.name ?: "none"
            if (got == want) right++ else wrong += "$t $kind: wanted $want, got $got${match?.let { " (${it.why})" } ?: ""}"
        }
        val extra = calls.count { it.t !in used }
        return Score(name, right, truth.size, extra, wrong)
    }

    /** Same greedy matching as [score]; returns for each call time the truth (kind, want) it matched, if any. */
    fun labels(name: String, calls: List<Call>): Map<Long, Pair<String, String>> {
        val truth = truth(name)
        val autos = truth.filter { it.second == "auto" }.map { it.first }
        val used = HashMap<Long, Pair<String, String>>()
        for ((t, kind, want) in truth) {
            val match = calls.firstOrNull { c ->
                c.t !in used && if (kind == "auto") kotlin.math.abs(c.t - t) <= 1200
                else t - c.t in 0..6000 && autos.none { kotlin.math.abs(c.t - it) <= 1200 }
            }
            if (match != null) used[match.t] = Pair(kind, want)
        }
        return used
    }

    fun cfgFor(name: String) = TrackerConfig.forCamera(name in EXPERIMENTAL)
}
