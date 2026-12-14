package com.houseofswish.swishvision.core

/**
 * Regression checks for tracker bugs found by the physics simulator (/home/claude/research/sim).
 * Each case is a small deterministic frame sequence distilled from fuzz counterexamples (seeds in REPORT.md).
 * They document the EXPECTED behaviour and currently FAIL on the baseline tracker.
 *
 * Units: rim box 100 px wide (U = 100) with h = 0.6 w, ring line at y = 415, box bottom at y = 460.
 * Ball 50 px. Every case is run with both detector settings (TrackerConfig() and forCamera(true)).
 */
object SimRegression {
    val RIM = Box(900f, 400f, 100f, 60f)
    private const val BALL = 50f

    private class Run(cfg: TrackerConfig) {
        val tracker = ShotTracker(cfg)
        val calls = ArrayList<String>()
        var t = 10_000L
        fun frame(vararg dets: Detection, dt: Long = 33) {
            tracker.update(t, dets.toList(), RIM)?.let { calls += "${it.name} (${tracker.lastWhy})" }
            t += dt
        }
        fun empty(ms: Long, dt: Long = 33) { var left = ms; while (left > 0) { frame(dt = dt); left -= dt } }
    }

    private fun ball(x: Float, y: Float, w: Float = BALL, s: Float = 0.9f) = Detection(x, y, w, w, s)

    /** A shot coming down from above-left towards (ringX, 415) at 30 fps; [n] frames. */
    private fun approach(ringX: Float, n: Int): List<Pair<Float, Float>> =
        (0 until n).map { i -> val f = i / 10f; Pair(ringX - 60f * (1 - f), 415f - 260f * (1 - f) * (1 - f)) }

    class Case(val name: String, val expected: (List<String>) -> Boolean, val expectedText: String, val body: (TrackerConfig) -> List<String>)

    val all = listOf(
        // Bug 1: decide() links ANY sighting above the ring line to the next sighting below it, however far apart and
        // whatever object it was. One false detection above the rim + a ball held under the net = a "made shot".
        // Fuzz seeds: Ix_false_detection_phantom / I2 / I3 clusters "went through the ring", "crossed outside the ring".
        Case("one false detection above the rim, then a ball held under the net: not a shot", { it.isEmpty() }, "no call") { cfg ->
            Run(cfg).apply {
                empty(500)
                frame(Detection(950f, 300f, 30f, 28f, 0.35f))        // a single false positive 1 U above the rim (lamp, glare)
                repeat(20) { frame(ball(950f + (it % 3), 640f + 3f * it, 52f)) } // a player under the hoop, ball held at chest height, lowered a little
                empty(3000)
            }.calls
        },
        Case("one false detection above the rim, then the shooter gathering the ball far below: not a shot", { it.isEmpty() }, "no call") { cfg ->
            Run(cfg).apply {
                empty(500)
                frame(Detection(1010f, 310f, 30f, 30f, 0.4f), dt = 67)
                frame(ball(1020f, 690f), dt = 67)                    // ball being lifted from the waist, 2.7 U below the rim box
                frame(ball(1018f, 660f), dt = 67)
                empty(3000)
            }.calls
        },
        // Bug 1, as found: minimal reproduction shrunk by the simulator from seed 5000238 (-Dclean=true, no false detections).
        // Shot seen once above the ring, 67 ms later a DIFFERENT ball (a kid holding a ball up under the rim, 3.4 U lower)
        // is taken as its continuation -> MISS, and the 1.2 s cooldown then swallows the real shot (a swish).
        Case("shrunk seed 5000238: shot above the rim + another ball far below is not a miss", { it.isEmpty() }, "no call from these two frames") { cfg ->
            val rim = Box(755.3f, 330.8f, 110.3f, 66.2f)
            val tr = ShotTracker(cfg)
            val calls = ArrayList<String>()
            tr.update(4130, listOf(Detection(832.9f, 295.7f, 54.1f, 60.0f, 0.86f)), rim)?.let { calls += "${it.name} (${tr.lastWhy})" } // shot X
            tr.update(4197, listOf(Detection(924.3f, 675.2f, 60.1f, 63.6f, 0.87f)), rim)?.let { calls += "${it.name} (${tr.lastWhy})" } // ball B
            calls
        },
        // Bug 2 (same root cause as bug 1, through the tracking gate): the gate lets the tracked ball "jump" 2 U per
        // 33 ms frame (up to 6 U after a gap), so when the shot is missed for a single frame a second ball under the
        // hoop is taken as its continuation, and decide() draws a path from the shot (above the ring) to that ball.
        // A shot hitting the front of the rim becomes a MAKE. Fuzz: I5_second_ball_no_takeover.
        Case("second ball under the hoop does not take over a shot hitting the front rim", { it.none { c -> c.startsWith("MAKE") } }, "no MAKE (MISS or no call)") { cfg ->
            Run(cfg).apply {
                val other = { y: Float -> ball(1040f, y, 48f) }                  // another ball under the right side of the net (a kid holding it up)
                val d = approach(905f, 9)                                        // comes down onto the front of the rim (left edge)
                d.dropLast(1).forEach { frame(ball(it.first, it.second)) }
                frame(other(470f))                                               // shot not detected this frame (blur against the board)
                frame(ball(893f, 400f), other(474f))                             // the shot hits the front rim...
                (1..6).forEach { frame(ball(893f - 12f * it, 400f - 20f * it + 2f * it * it), other(474f + 30f * it)) } // ...and bounces out to the left
                empty(3000)
            }.calls
        },
        // Bug 3: a swinging net that the detector fires on (small boxes jittering across the ring line) arms the tracker
        // and "crosses the ring inside the rim"; when the net detections stop it is called "vanished into the net".
        // Fuzz: I4_net_alone_no_shot. Realism caveat: depends on the detector firing on the net at ring height.
        Case("net swinging with no ball is not a shot", { it.isEmpty() }, "no call") { cfg ->
            Run(cfg).apply {
                empty(500)
                val ys = listOf(408f, 420f, 409f, 424f, 412f, 426f, 410f, 428f)
                ys.forEachIndexed { i, y -> frame(Detection(950f + 12f * kotlin.math.sin(i * 1.3f), y, 36f, 22f, 0.35f)) }
                empty(3000)
            }.calls
        },
        // Bug 4: the only protection against counting one shot twice is the 1.2 s cooldown. A rebound that bounces up
        // into the arm zone (as seen by a low or nearby camera) after the cooldown and comes down beside the rim is
        // called again. Fuzz: I1_one_result_per_shot "crossed outside the ring" / "came down beside the rim".
        Case("make, then the rebound bouncing back up past the rim is not a second shot", { it.size == 1 && it[0].startsWith("MAKE") }, "exactly one MAKE") { cfg ->
            Run(cfg).apply {
                val d = approach(950f, 10)
                d.forEach { frame(ball(it.first, it.second)) }
                (1..8).forEach { frame(ball(950f, 415f + 25f * it, 46f)) }   // through the net, slowed
                (1..6).forEach { frame(ball(952f, 615f + 45f * it)) }         // falls to the floor (out of the crop)
                empty(500)
                // bounces back up close to the camera: rises past the rim on screen, then comes down beside it
                (0..9).forEach { frame(ball(1040f + 2f * it, 640f - 34f * it, 60f)) }
                (0..9).forEach { frame(ball(1060f + 2f * it, 334f + 40f * it, 60f)) }
                empty(3000)
            }.calls
        },
        // Bug 5 (stale state): a ball seen once above the rim and then lost (blocked, out of view, a pass across the top
        // of the picture) leaves the tracker ARMED for up to 3 s with that sighting's evidence. A new shot arriving in that
        // time inherits it: newShot() only runs if the new ball is > 4 U away, so the old side-of-approach (fromSide) and
        // approach widths decide the next shot. Here the same make is a MAKE alone and a MISS after the stray sighting.
        // Fuzz: I6_no_stale_state (clean run, e.g. seed 5104967 with -Dclean=true).
        Case("a stray sighting 2.9 s earlier does not change the next shot's result", { it.size == 2 && it[0] == it[1] }, "same result with and without the earlier sighting") { cfg ->
            fun shot(r: Run) {
                val path = listOf(850f to 260f, 875f to 300f, 900f to 345f, 920f to 380f, 932f to 400f)   // from the left, down into the rim
                path.forEach { r.frame(ball(it.first, it.second, 46f)) }
                r.empty(250)                                                    // hidden by the rim / net
                r.frame(ball(998f, 500f, 40f)); r.frame(ball(999f, 535f, 42f))  // drops out of the net, 0.48 U right of centre
                r.empty(3000)
            }
            val alone = Run(cfg).apply { empty(2900); shot(this) }.calls
            val after = Run(cfg).apply { frame(ball(1040f, 250f, 46f)); empty(2900); shot(this) }.calls // one sighting top right, then nothing
            listOf("alone=$alone", "after a stray sighting=$after").let { if (alone == after) listOf(it[0], it[0]) else it }
        },
        // Limitation 6: a ball held overhead near the rim (above the ring line on screen) and brought down quickly by
        // hand is called a miss: minFall (3 ball widths/s) cannot tell a hand-lowered ball from a shot coming down.
        // Fuzz: I2 / I3 clusters on hold_high / hold_near_rim. Realism caveat: depends on how fast the ball is lowered.
        Case("ball held up near the rim and lowered by hand is not a shot", { it.isEmpty() }, "no call") { cfg ->
            Run(cfg).apply {
                (0..14).forEach { frame(ball(1060f, 700f - 22f * it, 56f)) }      // raised from chest height, slowly
                repeat(15) { frame(ball(1062f + (it % 2), 392f + (it % 3), 56f)) } // held above the ring line, beside the rim, ~0.5 s
                (1..10).forEach { frame(ball(1064f, 392f + 30f * it, 56f)) }      // arms come down: ~9 U/s
                empty(3000)
            }.calls
        },
    )

    /** Returns failures as text; empty when everything passes. */
    fun runAll(verbose: Boolean = false): List<String> {
        val failures = ArrayList<String>()
        for (c in all) for ((cfgName, cfg) in listOf("default" to TrackerConfig(), "experimental" to TrackerConfig.forCamera(true))) {
            val got = c.body(cfg)
            val ok = c.expected(got)
            if (verbose) println((if (ok) "PASS  " else "FAIL  ") + "[$cfgName] " + c.name + "  expected=" + c.expectedText + " got=" + got)
            if (!ok) failures += "[$cfgName] ${c.name}: expected ${c.expectedText}, got $got"
        }
        return failures
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val f = runAll(verbose = true)
        println(if (f.isEmpty()) "all passed" else "${f.size} failing")
    }
}
