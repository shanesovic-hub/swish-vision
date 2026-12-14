package com.houseofswish.swishvision.core

import kotlin.math.sqrt
import kotlin.math.max
import kotlin.math.min

/**
 * Experimental shadow signal. No access to tracker results, labels or Android APIs.
 * Supply four quiet reference patches, freeze, then compare live patches at the SAME
 * camera coordinates. One float luma sample per pixel (0..255), row major, 61 x 58.
 * Center the ring at column 30, row 10, scaling one rim width to 48 pixels.
 * One instance per camera thread. Buffers are reused.
 */
class NetTexture {
    companion object { const val W = 61; const val H = 58; const val N = W * H }
    private val tmp = FloatArray(N)
    private val patch = FloatArray(N)
    private val ref = FloatArray(N)
    private val base = Array(4) { FloatArray(N) }
    private var count = 0
    var hem = 0f
        private set
    var ring = 0f
        private set
    var contrast = 0f
        private set
    fun reset() { count = 0; hem = 0f; ring = 0f; contrast = 0f }

    // Separable five-tap low-pass, then remove that background.
    private fun filter(src: FloatArray, out: FloatArray) {
        require(src.size == N)
        for (y in 0 until H) for (x in 0 until W) {
            val i = y * W + x
            tmp[i] = (src[i - min(x,2)] + 4f * src[i - min(x,1)] + 6f * src[i] +
                4f * src[i + min(W-1-x,1)] + src[i + min(W-1-x,2)]) / 16f
        }
        for (y in 0 until H) for (x in 0 until W) {
            val i = y * W + x
            out[i] = src[i] - (tmp[i - min(y,2)*W] + 4f * tmp[i - min(y,1)*W] + 6f * tmp[i] +
                4f * tmp[i + min(H-1-y,1)*W] + tmp[i + min(H-1-y,2)*W]) / 16f
        }
    }

    fun reference(src: FloatArray) {
        check(count < 4)
        filter(src, base[count++])
        if (count != 4) return
        var energy = 0f
        for (i in 0 until N) {
            val a = base[0][i]; val b = base[1][i]; val c = base[2][i]; val d = base[3][i]
            ref[i] = (a + b + c + d - min(min(a,b),min(c,d)) - max(max(a,b),max(c,d))) * 0.5f
            if (i / W in 30..48 && i % W in 18..42) energy += ref[i] * ref[i]
        }
        contrast = sqrt(energy / (19 * 25))
    }

    fun compare(src: FloatArray) {
        check(count == 4)
        filter(src, patch)
        hem = bestCorrelation(30,49,18,43)
        ring = bestCorrelation(3,19,3,58)
    }

    private fun bestCorrelation(top: Int, bottom: Int, left: Int, right: Int): Float {
        var rr = 0f
        for (y in top until bottom) for (x in left until right) {
            val a = ref[y * W + x]
            rr += a * a
        }
        var best = -1f
        for (dy in -2..2) for (dx in -2..2) {
            val offset = dy * W + dx
            var dot = 0f
            var pp = 0f
            for (y in top until bottom) for (x in left until right) {
                val i = y * W + x
                val b = patch[i + offset]
                dot += b * ref[i]
                pp += b * b
            }
            best = max(best, dot / sqrt(1f + rr * pp))
        }
        return best
    }
}
