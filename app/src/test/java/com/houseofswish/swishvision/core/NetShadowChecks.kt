package com.houseofswish.swishvision.core

import kotlin.math.sin

/** Checks for the shadow net reader: it measures, never crashes, stays bounded, and throws away moved views. */
object NetShadowChecks {
    private const val W = 640
    private const val H = 480
    private val rim = Box(280f, 150f, 80f, 40f) // rim width 80 px; net hangs below

    /** A grey picture with a diamond net pattern under the rim; [shift] moves the mesh (a make swinging it). */
    private fun picture(shift: Float, seed: Int = 0): IntArray {
        val px = IntArray(W * H)
        for (y in 0 until H) for (x in 0 until W) {
            var g = 110 + ((x * 7 + y * 13 + seed * 31) % 5) // slight noise
            val inNet = x in 270..370 && y in 160..260
            if (inNet) {
                // A make bends the mesh: each row is pushed sideways by a different amount.
                val bend = if (shift == 0f) 0.0 else 5.0 * sin(y * 0.21 + shift * 0.7)
                val v = sin((x + y + bend) * 0.55) * sin((x - y - bend) * 0.55)
                g += (70 * v).toInt()
            }
            if (y in 158..162 && x in 280..360) g = 200 // the ring
            val c = g.coerceIn(0, 255)
            px[y * W + x] = (0xFF shl 24) or (c shl 16) or (c shl 8) or c
        }
        return px
    }

    private fun reader(img: IntArray): (IntArray, Int, Int, Int, Int, Int, Int) -> Unit = { dst, off, stride, x, y, w, h ->
        for (r in 0 until h) System.arraycopy(img, (y + r) * W + x, dst, off + r * stride, w)
    }

    private fun run(moving: Boolean): List<String> {
        val ns = NetShadow()
        val still = picture(0f)
        val out = ArrayList<String>()
        var t = 1000L
        repeat(10) { ns.frame(t, W, H, rim, quietNow = true, busy = false, getPixels = reader(still)).let(out::addAll); t += 210 }
        val call = t
        ns.mark(1, "call", call, "MAKE")
        while (t < call + 700) {
            val img = if (moving && t - call in 50..450) picture(((t - call) / 15).toFloat() * 3f, (t / 33).toInt()) else still
            ns.frame(t, W, H, rim, quietNow = false, busy = true, getPixels = reader(img)).let(out::addAll)
            t += 33
        }
        return out
    }

    fun runAll(): List<String> {
        val f = ArrayList<String>()
        val moved = run(moving = true)
        val steady = run(moving = false)
        if (moved.size != 1) f += "net shadow: moving net gave ${moved.size} lines, wanted 1: $moved"
        if (steady.size != 1) f += "net shadow: steady net gave ${steady.size} lines, wanted 1: $steady"
        if (f.isNotEmpty()) return f
        fun mesh(s: String) = Regex("\"mesh\":([0-9.\\-]+)").find(s)?.groupValues?.get(1)?.toFloat()
        val mm = mesh(moved[0]); val ms = mesh(steady[0])
        if (mm == null || ms == null) f += "net shadow: no measurement: ${moved[0]} / ${steady[0]}"
        else if (mm > ms - 0.2f) f += "net shadow: a bending net should look clearly less like the quiet net (moving $mm, steady $ms)"
        if (!steady[0].contains("\"vote\":\"MISS\"")) f += "net shadow: steady net should vote MISS: ${steady[0]}"
        if (!steady[0].contains("\"review\":{\"base\":\"MAKE\",\"proposal\":\"MISS\",\"why\":\"flag\"")) f += "net shadow: steady net after a MAKE should log a MISS proposal: ${steady[0]}"
        if (!Regex("\"readyMs\":(4[5-9]\\d|5\\d\\d)").containsMatchIn(steady[0])) f += "net shadow: review should be ready ~450-600 ms after the call: ${steady[0]}"

        // Too few quiet pictures before the moment: reported, not guessed.
        run {
            val ns = NetShadow()
            val img = picture(0f)
            ns.mark(7, "call", 100)
            val lines = (0 until 30).flatMap { i -> ns.frame(100L + i * 33, W, H, rim, false, true, reader(img)) }
            if (lines.size != 1 || !lines[0].contains("not enough quiet")) f += "net shadow: missing references should be reported: $lines"
        }
        // The rim box moves while waiting: the moment is reported unusable, and it starts over.
        run {
            val ns = NetShadow()
            val img = picture(0f)
            var t = 0L
            repeat(6) { ns.frame(t, W, H, rim, true, false, reader(img)); t += 210 }
            ns.mark(3, "call", t)
            val moved2 = Box(rim.x + 30f, rim.y, rim.w, rim.h)
            val lines = ns.frame(t + 33, W, H, moved2, false, true, reader(img)) + ns.frame(t + 600, W, H, moved2, false, true, reader(img))
            if (lines.size != 1 || !lines[0].contains("rim moved")) f += "net shadow: moved rim should drop the pending moment: $lines"
            if (ns.resets != 1) f += "net shadow: expected 1 reset, got ${ns.resets}"
        }
        // Long busy session: no growth, and an edge-of-picture rim just gives no pictures.
        run {
            val ns = NetShadow()
            val img = picture(0f)
            val rt = Runtime.getRuntime()
            System.gc(); val before = rt.totalMemory() - rt.freeMemory()
            var t = 0L
            repeat(20_000) { i ->
                ns.frame(t, W, H, rim, i % 7 == 0, i % 7 != 0, reader(img))
                if (i % 90 == 0) ns.mark(i, "call", t)
                t += 33
            }
            System.gc(); val after = rt.totalMemory() - rt.freeMemory()
            if (after - before > 8_000_000) f += "net shadow: memory grew by ${(after - before) / 1_000_000} MB over 20k frames"
            val edge = Box(600f, 5f, 80f, 40f)
            val l = ns.frame(t, W, H, edge, true, true, reader(img))
            if (l.any { it.contains("error") }) f += "net shadow: edge rim caused an error: $l"
        }
        return f
    }
}
