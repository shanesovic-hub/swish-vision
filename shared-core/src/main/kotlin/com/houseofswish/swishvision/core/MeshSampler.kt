package com.houseofswish.swishvision.core

import kotlin.math.floor

/** One unrotated-in-memory ARGB frame in the same orientation as the detector's Box.
 * Freeze geometry per attempt. Returns a borrowed array, consumed synchronously by Evidence.
 * The bulk reader uses Android Bitmap.getPixels argument order. */
class MeshSampler {
    private val rgb = IntArray(384*384)
    private val luma = FloatArray(NetTexture.N)

    fun read(width: Int, height: Int, frozen: Box,
             getPixels: (IntArray, Int, Int, Int, Int, Int, Int) -> Unit): FloatArray? {
        val u = frozen.w
        if (u !in 8f..300f || frozen.h <= 0f) return null
        val step = u/48f
        val originX = frozen.cx - 30*step
        val originY = frozen.y + .25f*frozen.h - 10*step
        if (!originX.isFinite() || !originY.isFinite() || originX < 0f || originY < 0f) return null
        val x = floor(originX).toInt()
        val y = floor(originY).toInt()
        val w = floor(originX + 60*step).toInt() - x + 2
        val h = floor(originY + 57*step).toInt() - y + 2
        if (x > width - w || y > height - h || w !in 2..384 || h !in 2..384) return null
        getPixels(rgb,0,w,x,y,w,h)
        fun gray(i: Int): Float {
            val c = rgb[i]
            return (77 * ((c ushr 16) and 255) + 150 * ((c ushr 8) and 255) + 29 * (c and 255)) / 256f
        }
        for (row in 0 until NetTexture.H) {
            val yf = (originY + row*step) - y
            val iy = yf.toInt()
            val fy = yf-iy
            for (col in 0 until NetTexture.W) {
                val xf = (originX + col*step) - x
                val ix = xf.toInt()
                val fx = xf-ix
                val i = iy*w + ix
                val top = gray(i)*(1-fx) + gray(i+1)*fx
                val bottom = gray(i+w)*(1-fx) + gray(i+w+1)*fx
                luma[row*NetTexture.W+col] = top*(1-fy) + bottom*fy
            }
        }
        return luma
    }
}
