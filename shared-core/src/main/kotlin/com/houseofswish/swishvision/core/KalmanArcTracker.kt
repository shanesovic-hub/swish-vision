package com.houseofswish.swishvision.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

/**
 * Live physics telemetry computed for each tracked shot.
 *
 * All spatial quantities are expressed in rim-widths (U) so they remain
 * camera-distance independent.
 */
data class ArcTelemetry(
    val entryAngleDeg: Float,
    val peakHeightU: Float,
    val lateralOffsetU: Float,
    val speedAtRimU: Float,
    val predictedArc: List<Pair<Float, Float>>,
)

/**
 * 2D ballistic Kalman filter in camera-frame pixels, with a gravity prior
 * scaled to rim width (`g ~ 21.4 * rim.w` px/s^2).
 *
 * State vector: [x, y, vx, vy]
 * - Smooths noisy detector bounding boxes
 * - Predicts a live 280 ms parabolic arc for the HUD overlay
 * - Computes physical entry angle, apex height, and pass discrimination
 */
class KalmanArcTracker {
    private var initialized = false
    private var lastT = 0L

    // State [x, y, vx, vy]
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f

    // Diagonal-dominant covariance approximation for fast, allocation-free mobile execution
    private var pPos = 100f
    private var pVel = 1000f

    private var minYSeen = Float.MAX_VALUE
    private var samples = 0

    fun reset() {
        initialized = false
        lastT = 0L
        minYSeen = Float.MAX_VALUE
        samples = 0
    }

    fun update(tMs: Long, det: Detection, rim: Box?): Pair<Float, Float> {
        if (!initialized || tMs <= lastT || tMs - lastT > 450L) {
            x = det.cx
            y = det.cy
            vx = 0f
            vy = 0f
            pPos = 25f
            pVel = 900f
            minYSeen = det.cy
            lastT = tMs
            initialized = true
            samples = 1
            return x to y
        }

        val dt = ((tMs - lastT) / 1000f).coerceIn(0.005f, 0.25f)
        lastT = tMs
        val gPx = if (rim != null && rim.w > 0f) 21.4f * rim.w else 1600f

        // Predict step (constant horizontal velocity, gravitational vertical acceleration)
        val predX = x + vx * dt
        val predY = y + vy * dt + 0.5f * gPx * dt * dt
        val predVx = vx
        val predVy = vy + gPx * dt

        val qPos = 12f
        val qVel = 180f
        val rMeas = if (det.score >= 0.6f) 16f else 36f

        pPos += pVel * dt * dt + qPos
        pVel += qVel * dt

        // Update step
        val kPos = pPos / (pPos + rMeas)
        val innovX = det.cx - predX
        val innovY = det.cy - predY

        x = predX + kPos * innovX
        y = predY + kPos * innovY

        // Velocity gain damped by dt so single noisy frames don't spike velocity
        val kVel = (pVel * dt) / (pPos + rMeas + 1f)
        vx = predVx + kVel * innovX
        vy = predVy + kVel * innovY

        pPos *= (1f - kPos)
        pVel = max(25f, pVel * (1f - 0.5f * kPos))

        minYSeen = min(minYSeen, y)
        samples++
        return x to y
    }

    /**
     * Predicts the next [horizonMs] of the ball's parabolic trajectory in frame pixels
     * for rendering a live glowing arc on the HUD.
     */
    fun predictFutureArc(rim: Box?, horizonMs: Int = 280, steps: Int = 8): List<Pair<Float, Float>> {
        if (!initialized || samples < 3) return emptyList()
        val gPx = if (rim != null && rim.w > 0f) 21.4f * rim.w else 1600f
        val out = ArrayList<Pair<Float, Float>>(steps)
        val stepS = (horizonMs / 1000f) / steps
        for (i in 1..steps) {
            val s = i * stepS
            val px = x + vx * s
            val py = y + vy * s + 0.5f * gPx * s * s
            out += px to py
        }
        return out
    }

    /**
     * Computes physical shot telemetry relative to [rim] at the moment of a call.
     */
    fun telemetry(rim: Box?): ArcTelemetry? {
        if (!initialized || samples < 3 || rim == null || rim.w <= 1f) return null
        val u = rim.w
        val ringY = rim.y + 0.25f * rim.h
        // Entry angle: angle of velocity vector below horizontal (0 = flat, 90 = straight down)
        val entryAngle = (atan2(max(0f, vy).toDouble(), max(1f, abs(vx)).toDouble()) * 180.0 / PI)
            .toFloat()
            .coerceIn(5f, 89f)
        val peakHeightU = ((ringY - minYSeen) / u).coerceAtLeast(0f)
        val lateralOffsetU = (x - rim.cx) / u
        val speedU = kotlin.math.hypot(vx.toDouble(), vy.toDouble()).toFloat() / u
        return ArcTelemetry(
            entryAngleDeg = entryAngle,
            peakHeightU = peakHeightU,
            lateralOffsetU = lateralOffsetU,
            speedAtRimU = speedU,
            predictedArc = predictFutureArc(rim),
        )
    }

    /**
     * True when the tracked motion looks like a fast lateral pass rather than a shot
     * (very flat entry angle + high horizontal velocity relative to vertical drop).
     */
    fun isLikelyLateralPass(rim: Box?): Boolean {
        if (!initialized || samples < 4 || rim == null || rim.w <= 1f) return false
        val vxU = abs(vx) / rim.w
        val vyU = abs(vy) / rim.w
        return vxU > 6.5f && vyU < 0.45f * vxU
    }
}
