package com.houseofswish.swishvision.core

import kotlin.math.abs
import kotlin.math.max

/** Exploratory post-call features. Never issues or changes a shot. All times are milliseconds. */
class Evidence {
    enum class Vote { MAKE, MISS, UNCERTAIN, UNUSABLE }
    enum class Audio { RUSTLE_LIKE, IMPULSE, OTHER, UNUSABLE }
    data class Observation(val count: Int, val mesh: Float, val rim: Float, val contrast: Float,
                           val vote: Vote, val differential: Vote)

    private val net = NetTexture()
    private val mesh = FloatArray(24)
    private val rim = FloatArray(24)
    private var refs = 0
    private var n = 0
    private var last = -1
    private var consumed = false
    private var invalid = false

    fun reset() {
        net.reset()
        refs = 0
        n = 0
        last = -1
        consumed = false
        invalid = false
    }

    /** A missing patch is never replaced with zeros. */
    fun reference(patch: FloatArray?) {
        check(!consumed && refs < 4 && n == 0)
        refs++
        if (patch == null) invalid = true else if (!invalid) net.reference(patch)
    }

    fun sample(dt: Int, patch: FloatArray?) {
        check(!consumed && refs == 4)
        if (dt !in 100..400 || dt <= last || invalid || n >= mesh.size || patch == null) return
        last = dt
        net.compare(patch)
        mesh[n] = net.hem
        rim[n] = net.ring
        n++
    }

    fun finish(): Observation {
        check(!consumed)
        consumed = true
        fun median(x: FloatArray): Float {
            if (n == 0) return Float.NaN
            java.util.Arrays.sort(x, 0, n)
            return (x[n/2] + x[(n-1)/2]) / 2f
        }
        val m = median(mesh)
        val r = median(rim)
        val valid = !invalid && n >= 3 && r >= .55f && net.contrast >= 4f && m.isFinite()
        // Swish Vision's earlier texture cutoffs, applied at the replayed call timestamp.
        val direct = when {
            !valid -> Vote.UNUSABLE
            m < .30f -> Vote.MAKE
            m >= .45f -> Vote.MISS
            else -> Vote.UNCERTAIN
        }
        // Experimental: use the rim as a control for motion and changes to illumination.
        val diff = when {
            !valid -> Vote.UNUSABLE
            r - m >= .45f -> Vote.MAKE
            r - m <= .25f -> Vote.MISS
            else -> Vote.UNCERTAIN
        }
        return Observation(n, m, r, net.contrast, direct, diff)
    }

    companion object {
        /**
         * Optional, offline acoustic experiment only. Exactly 500 ms mono 16kHz linear PCM16.
         * First 100 ms is a local background estimate. Never infer a miss from rim impact.
         * Discard raw samples after analysis. Does not access the microphone or record audio.
         */
        fun sound(pcm: ShortArray?): Audio {
            if (pcm == null || pcm.size != 8000) return Audio.UNUSABLE
            var clipped = 0
            var baseline = 0.0
            var active = 0
            var broad = 0
            var peak = 0.0
            for (i in 0 until 20) {
                var energy = 0.0
                var delta = 0.0
                var prev = pcm[i * 400].toDouble()
                for (j in 0 until 400) {
                    val x = pcm[i * 400 + j].toDouble()
                    if (abs(x) >= 32760) clipped++
                    energy += x*x
                    delta += (x-prev)*(x-prev)
                    prev = x
                }
                if (i < 4) baseline += energy / 4
                else if (energy > max(400.0 * 120 * 120, 10 * baseline)) {
                    active++
                    if (delta / energy > .65) broad++
                    peak = max(peak, energy)
                }
            }
            return when {
                clipped > 8 -> Audio.UNUSABLE
                active in 1..2 && peak > 30 * baseline -> Audio.IMPULSE
                active in 3..10 && broad * 4 >= active * 3 -> Audio.RUSTLE_LIKE
                else -> Audio.OTHER
            }
        }

        /** Only propose an extra positive vote when a valid weak visual signal agrees. */
        fun assisted(observation: Observation, audio: Audio): Vote {
            if (observation.vote == Vote.UNCERTAIN && observation.differential == Vote.MAKE &&
                audio == Audio.RUSTLE_LIKE) return Vote.MAKE
            return observation.vote
        }
    }
}
