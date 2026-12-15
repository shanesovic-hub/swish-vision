package com.houseofswish.swishvision.core

/**
 * Logging only (Codex, Dec 15 2026): would the net evidence turn an automatic MAKE into a MISS?
 * Never emits a shot, never promotes a miss, never plays a sound; the app only writes the answer to net.jsonl.
 *
 * Flags only when: the call was MAKE, the net reader's direct vote is MISS, there are at least 6 samples in time
 * order within 100-400 ms after the call (first by 135 ms, last at or after 350 ms, gaps of at most 100 ms, two
 * by 200 ms), and every sample's mesh similarity is 0.30..1 (one sample below 0.30 means the net moved: keep
 * the MAKE). These checks were chosen on Dec 14 2026 (in-sample); fresh sessions must validate them.
 */
object NetReview {
    data class Sample(val dtMs: Int, val mesh: Float)

    fun flagPossibleFalseMake(tracker: String, directVote: String?, samples: List<Sample>): Boolean =
        check(tracker, directVote, samples) == FLAG

    const val FLAG = "flag"

    /** [FLAG], or why the evidence was rejected. Same rules as [flagPossibleFalseMake]. */
    fun check(tracker: String, directVote: String?, samples: List<Sample>): String {
        if (tracker != "MAKE") return "call not MAKE"
        if (directVote != "MISS") return "vote ${directVote ?: "none"}"
        if (samples.size < 6) return "only ${samples.size} samples"
        if (samples.first().dtMs !in 100..135) return "first sample at ${samples.first().dtMs} ms"
        if (samples.last().dtMs !in 350..400) return "last sample at ${samples.last().dtMs} ms"
        var previous = 99
        var early = 0
        for (s in samples) {
            val gap = s.dtMs - previous
            if (gap !in 1..100) return if (gap <= 0) "samples out of order at ${s.dtMs} ms" else "gap of $gap ms before ${s.dtMs} ms"
            if (!s.mesh.isFinite()) return "invalid sample at ${s.dtMs} ms"
            if (s.mesh < .30f) return "net moved at ${s.dtMs} ms (%.2f)".format(java.util.Locale.US, s.mesh)
            if (s.mesh > 1f) return "invalid sample at ${s.dtMs} ms"
            if (s.dtMs <= 200) early++
            previous = s.dtMs
        }
        return if (early >= 2) FLAG else "only $early samples by 200 ms"
    }
}
