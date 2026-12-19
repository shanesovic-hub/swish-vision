package com.houseofswish.swishvision.core

import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/**
 * Checks for [AttemptWatcher] (logging of possible shots the tracker never called).
 * Regression: in 0.1.50 a tracker going straight from COOLDOWN to ARMED kept the previous shot's "called" flag,
 * so an uncalled shot right after a call was never logged.
 */
object AttemptWatcherChecks {
    private fun seq(steps: List<Triple<Phase, Boolean, Boolean>>): List<AttemptWatcher.Uncalled> {
        val w = AttemptWatcher(0)
        return steps.mapIndexedNotNull { i, (ph, called, atRim) -> w.update(1000L + i * 50, ph, called, atRim) }
    }
    private val I = Phase.IDLE; private val A = Phase.ARMED; private val P = Phase.PENDING_MAKE; private val C = Phase.COOLDOWN

    fun runAll(dir: File? = null): List<String> {
        val f = ArrayList<String>()
        // Plain uncalled shot: IDLE -> ARMED (ball at the rim) -> IDLE.
        seq(listOf(Triple(I, false, false), Triple(A, false, false), Triple(A, false, true), Triple(I, false, false))).let {
            if (it.size != 1 || !it[0].nearRim || it[0].t != 1100L) f += "attempts: plain uncalled shot not logged right: $it"
        }
        // Called shot: nothing logged.
        seq(listOf(Triple(A, false, true), Triple(C, true, true), Triple(C, false, false), Triple(I, false, false))).let {
            if (it.isNotEmpty()) f += "attempts: a called shot was logged as uncalled: $it"
        }
        // THE 0.1.50 BUG: call, then straight from COOLDOWN to ARMED, then the tracker gives up: must be logged.
        seq(listOf(Triple(A, false, true), Triple(C, true, true), Triple(C, false, false), Triple(A, false, false),
            Triple(P, false, true), Triple(I, false, false))).let {
            if (it.size != 1 || it[0].startedAt != 1150L || it[0].t != 1200L)
                f += "attempts: uncalled shot straight after a cooldown was not logged (0.1.50 bug): $it"
        }
        // Armed but the ball never at the rim: logged, marked not near the rim.
        seq(listOf(Triple(A, false, false), Triple(A, false, false), Triple(I, false, false))).let {
            if (it.size != 1 || it[0].nearRim) f += "attempts: far-away arming should be logged as not at the rim: $it"
        }
        // A rim touch from the previous (called) shot must not count for the next one.
        seq(listOf(Triple(A, false, true), Triple(C, true, false), Triple(A, false, false), Triple(I, false, false))).let {
            if (it.size != 1 || it[0].nearRim) f += "attempts: an old rim touch leaked into the next attempt: $it"
        }
        // Dec 19 2026: gave up, re-armed on the same ball and called it 200 ms later: no possible shot.
        run {
            val w = AttemptWatcher(1500)
            val got = ArrayList<AttemptWatcher.Uncalled>()
            listOf(Triple(0L, A, false), Triple(50L, A, false), Triple(100L, I, false), Triple(300L, C, true),
                Triple(2000L, I, false), Triple(4000L, I, false)).forEach { (t, ph, c) -> w.update(t, ph, c, true)?.let(got::add) }
            if (got.isNotEmpty()) f += "attempts: a call 200 ms after giving up should cancel the possible shot: $got"
        }
        // ... but with no call it is reported once 1.5 s have passed, not before.
        run {
            val w = AttemptWatcher(1500)
            val at = ArrayList<Long>()
            listOf(0L to A, 50L to A, 100L to I, 1500L to I, 1650L to I, 3000L to I).forEach { (t, ph) -> if (w.update(t, ph, false, true) != null) at += t }
            if (at != listOf(1650L)) f += "attempts: uncalled shot should be reported 1.5 s after it ended, got $at"
        }
        f += realReplays(dir)
        return f
    }

    /** On the real sessions: every uncalled attempt that began straight out of a cooldown is logged. */
    private fun realReplays(dir: File?): List<String> {
        val f = ArrayList<String>()
        val root = dir ?: File("src/test/resources/sessions").takeIf { it.isDirectory } ?: return f
        var direct = 0
        var directUncalled = 0
        for (file in root.listFiles()!!.filter { it.name.endsWith(".replay.gz") }.sorted()) {
            val tr = ShotTracker(TrackerConfig.forCamera(true))
            val w = AttemptWatcher(0)
            val logged = HashSet<Long>()
            val pendingDirect = ArrayList<Long>()
            var openDirect = -1L
            GZIPInputStream(file.inputStream()).bufferedReader().forEachLine { ln ->
                val p = ln.split("|"); val h = p[0].trim().split(" ").filter { it.isNotEmpty() }
                if (h.size < 5) return@forEachLine
                val t = h[0].toLong()
                val r0 = Box(h[1].toFloat(), h[2].toFloat(), h[3].toFloat(), h[4].toFloat())
                val r = if (r0.w > 0f) r0 else null
                val ds = if (p.size > 1) p[1].split(";").mapNotNull { s ->
                    val v = s.trim().split(" ").filter { it.isNotEmpty() }
                    if (v.size < 5) null else Detection(v[0].toFloat(), v[1].toFloat(), v[2].toFloat(), v[3].toFloat(), v[4].toFloat())
                } else emptyList()
                val before = tr.phase
                val call = tr.update(t, ds, r)
                val now = tr.phase
                val tracking = now == Phase.ARMED || now == Phase.PENDING_MAKE
                if (before == Phase.COOLDOWN && tracking && call == null) { direct++; openDirect = t }
                if (openDirect >= 0 && call != null) openDirect = -1
                if (openDirect >= 0 && !tracking) { pendingDirect += openDirect; openDirect = -1 }
                val b = tr.lastBall
                val atRim = r != null && b != null && abs(b.cx - r.cx) < 1.2f * r.w && b.cy > r.y - 1.5f * r.w && b.cy < r.bottom + r.w
                w.update(t, now, call != null, atRim)?.let { logged += it.startedAt }
            }
            directUncalled += pendingDirect.size
            for (s in pendingDirect) if (s !in logged)
                f += "attempts: ${file.name} uncalled attempt starting at $s straight after a cooldown was not logged"
        }
        if (direct == 0) f += "attempts: expected some COOLDOWN -> ARMED transitions in the real sessions (found none)"
        if (directUncalled == 0) f += "attempts: expected at least one uncalled attempt straight after a cooldown in the real sessions"
        return f
    }
}
