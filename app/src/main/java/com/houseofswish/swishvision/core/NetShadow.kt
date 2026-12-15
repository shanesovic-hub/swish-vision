package com.houseofswish.swishvision.core

import java.util.Locale
import kotlin.math.abs

/**
 * Net-movement data collection, shadow mode only: it reads pixels around the net and writes numbers to the
 * review record. It never sees or changes the tracker's calls.
 *
 * - Every ~200 ms while nothing is near the rim, a "quiet" picture of the net is kept (the last 8).
 * - While a ball is near the rim, and for half a second after any marked moment, every analysed frame's net
 *   picture is kept for 2.5 s.
 * - [mark] a moment (a call, a possible shot the tracker gave up on, ...). About 0.45 s later the net in the
 *   frames 100-400 ms after that moment is compared with the 4 latest quiet pictures from before it
 *   ([NetTexture] / [Evidence]), and one JSON line comes back from [frame].
 *
 * The frozen rim box is used for all pictures; if the rim box moves, the pictures so far are thrown away.
 * Memory: at most 8 quiet + ~80 recent pictures of 61 x 58 floats (about 1.2 MB). Not thread-safe.
 */
class NetShadow {
    private class Pic(val t: Long, val luma: FloatArray)
    private class Mark(val id: Int, val kind: String, val t: Long, val call: String?)

    private val sampler = MeshSampler()
    private var frozen: Box? = null
    private val quiet = ArrayDeque<Pic>()
    private val recent = ArrayDeque<Pic>()
    private val marks = ArrayList<Mark>()
    private var lastQuietT = Long.MIN_VALUE / 2
    private var keepUntil = Long.MIN_VALUE / 2
    var resets = 0
        private set

    fun reset() {
        frozen = null
        quiet.clear(); recent.clear()
        // Marks still waiting can't be measured any more: report them as unusable.
        for (m in marks) dropped += m
        marks.clear()
    }
    private val dropped = ArrayList<Mark>()

    /** A moment to measure (call time, or when a possible shot was last seen at the rim). [call]: MAKE / MISS / null. */
    fun mark(id: Int, kind: String, t: Long, call: String? = null) {
        marks += Mark(id, kind, t, call)
        keepUntil = maxOf(keepUntil, t + 500)
    }

    /** Does this frame need reading at all? (Cheap check, so most idle frames cost nothing.) */
    fun wants(t: Long, quietNow: Boolean, busy: Boolean): Boolean =
        busy || t <= keepUntil || marks.isNotEmpty() || (quietNow && t - lastQuietT >= QUIET_EVERY_MS)

    /**
     * One analysed frame. [getPixels] reads the (rotated) frame like Bitmap.getPixels. [quietNow]: no ball near
     * the rim and the tracker idle. Returns finished measurements as JSON lines (usually none).
     */
    fun frame(
        t: Long, width: Int, height: Int, rim: Box?, quietNow: Boolean, busy: Boolean,
        getPixels: (IntArray, Int, Int, Int, Int, Int, Int) -> Unit,
    ): List<String> {
        val out = ArrayList<String>(0)
        for (m in dropped) out += json(m, null, emptyList(), "rim moved or lost")
        dropped.clear()
        if (rim == null || rim.w <= 0f) { reset(); return out + flushDropped() }
        val f = frozen
        if (f == null || abs(rim.cx - f.cx) > MOVE * f.w || abs(rim.cy - f.cy) > MOVE * f.w || abs(rim.w - f.w) > MOVE * f.w) {
            if (f != null) { resets++; reset(); out += flushDropped() }
            frozen = rim
        }
        val box = frozen!!
        val needRecent = busy || t <= keepUntil || marks.isNotEmpty()
        val needQuiet = quietNow && t - lastQuietT >= QUIET_EVERY_MS
        if (needRecent || needQuiet) {
            val luma = sampler.read(width, height, box, getPixels)?.copyOf()
            if (luma != null) {
                val pic = Pic(t, luma)
                if (needQuiet) {
                    lastQuietT = t
                    quiet.addLast(pic)
                    while (quiet.size > QUIET_KEEP) quiet.removeFirst()
                }
                if (needRecent) recent.addLast(pic)
            }
        }
        while (recent.isNotEmpty() && t - recent.first().t > RECENT_MS) recent.removeFirst()
        val done = marks.filter { t >= it.t + 450 }
        for (m in done) {
            marks.remove(m)
            out += measure(m, t)
        }
        return out
    }

    private fun flushDropped(): List<String> {
        val l = dropped.map { json(it, null, emptyList(), "rim moved or lost") }
        dropped.clear()
        return l
    }

    private fun measure(m: Mark, now: Long): String {
        // References: the 4 latest quiet pictures taken before the ball got there (0.3 s margin).
        val refs = quiet.filter { it.t < m.t - 300 }.takeLast(4)
        if (refs.size < 4) return json(m, null, emptyList(), "not enough quiet net pictures before")
        val after = recent.filter { it.t - m.t in 100..400 }.distinctBy { it.t }.sortedBy { it.t }
        val ev = Evidence()
        val tex = NetTexture()
        val series = ArrayList<Triple<Int, Float, Float>>()
        return runCatching {
            for (r in refs) { ev.reference(r.luma); tex.reference(r.luma) }
            for (p in after) {
                val dt = (p.t - m.t).toInt()
                ev.sample(dt, p.luma)
                tex.compare(p.luma)
                series += Triple(dt, tex.hem, tex.ring)
            }
            val obs = ev.finish()
            json(m, obs, series, "", m.t - refs.last().t, review(m, obs.vote.name, series, now))
        }.getOrElse { json(m, null, series, "error: " + (it.message ?: it.javaClass.simpleName)) }
    }

    /** Codex's guarded MAKE->MISS check, logged only. Mesh samples stay in time order. */
    private fun review(m: Mark, vote: String?, series: List<Triple<Int, Float, Float>>, now: Long): String {
        val why = NetReview.check(m.call ?: "none", vote, series.map { NetReview.Sample(it.first, it.second) })
        val proposal = if (why == NetReview.FLAG) "MISS" else "keep"
        return ",\"review\":{\"base\":\"${m.call ?: "none"}\",\"proposal\":\"$proposal\",\"why\":\"$why\",\"readyMs\":${now - m.t}}"
    }

    private fun json(m: Mark, o: Evidence.Observation?, series: List<Triple<Int, Float, Float>>, skip: String, refAge: Long = -1, review: String = ""): String {
        val sb = StringBuilder(160)
        sb.append("{\"id\":").append(m.id).append(",\"kind\":\"").append(m.kind).append("\",\"t\":").append(m.t)
        if (m.call != null) sb.append(",\"call\":\"").append(m.call).append('"')
        if (o != null) {
            sb.append(",\"n\":").append(o.count)
                .append(",\"mesh\":").append(num(o.mesh)).append(",\"ring\":").append(num(o.rim))
                .append(",\"contrast\":").append(num(o.contrast))
                .append(",\"vote\":\"").append(o.vote.name).append("\",\"diff\":\"").append(o.differential.name).append('"')
                .append(",\"refAgeMs\":").append(refAge)
        }
        if (series.isNotEmpty()) {
            sb.append(",\"s\":[")
            series.forEachIndexed { i, (dt, hem, ring) ->
                if (i > 0) sb.append(',')
                sb.append('[').append(dt).append(',').append(num(hem)).append(',').append(num(ring)).append(']')
            }
            sb.append(']')
        }
        sb.append(review)
        if (skip.isNotEmpty()) sb.append(",\"skip\":\"").append(skip).append('"')
        val b = frozen
        if (b != null) sb.append(",\"rim\":[").append(num(b.x)).append(',').append(num(b.y)).append(',').append(num(b.w)).append(',').append(num(b.h)).append(']')
        sb.append('}')
        return sb.toString()
    }

    private fun num(v: Float) = if (v.isFinite()) String.format(Locale.US, "%.3f", v) else "null"

    companion object {
        private const val QUIET_EVERY_MS = 200L
        private const val QUIET_KEEP = 8
        private const val RECENT_MS = 2500L
        private const val MOVE = 0.08f
    }
}
