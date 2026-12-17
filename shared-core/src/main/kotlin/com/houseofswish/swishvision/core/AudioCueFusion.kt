package com.houseofswish.swishvision.core

enum class AudioCue {
    NONE,
    SWISH,
    RIM_CLANK,
}

data class ShotVerdict(
    val result: Result,
    val confidence: Float,
    val reason: String,
    val telemetry: ArcTelemetry? = null,
    val correctedByNetReview: Boolean = false,
)

/**
 * Combines 2D tracker outcome, NetReview mesh guardrails, Kalman arc physics,
 * and optional acoustic cue into a unified verdict.
 */
object AudioCueFusion {
    fun evaluate(
        trackerResult: Result,
        trackerReason: String,
        telemetry: ArcTelemetry?,
        netVote: String? = null,
        netSamples: List<NetReview.Sample> = emptyList(),
        audioCue: AudioCue = AudioCue.NONE,
        applyNetOverride: Boolean = false,
    ): ShotVerdict {
        val flaggedFalseMake = trackerResult == Result.MAKE &&
            netVote != null &&
            NetReview.flagPossibleFalseMake(trackerResult.name, netVote, netSamples)

        var finalResult = trackerResult
        var finalReason = trackerReason
        var corrected = false

        if (applyNetOverride && flaggedFalseMake) {
            finalResult = Result.MISS
            finalReason = "net mesh stayed quiet (NetReview)"
            corrected = true
        }

        // Confidence scoring
        var conf = if (finalResult == Result.MAKE) 0.92f else 0.90f
        if (corrected) conf = 0.88f
        if (finalResult == Result.MAKE && audioCue == AudioCue.SWISH) conf = 0.98f
        if (finalResult == Result.MISS && audioCue == AudioCue.RIM_CLANK) conf = 0.96f
        if (finalResult == Result.MAKE && audioCue == AudioCue.RIM_CLANK) conf = 0.72f

        return ShotVerdict(
            result = finalResult,
            confidence = conf,
            reason = finalReason,
            telemetry = telemetry,
            correctedByNetReview = corrected,
        )
    }
}
