package com.houseofswish.swishvision.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.houseofswish.swishvision.core.ArcTelemetry
import com.houseofswish.swishvision.core.Box as RimBox
import com.houseofswish.swishvision.core.Detection
import com.houseofswish.swishvision.core.Phase
import com.houseofswish.swishvision.core.Result
import com.houseofswish.swishvision.core.Roi
import com.houseofswish.swishvision.core.TrackPoint
import com.houseofswish.swishvision.ui.theme.SwishColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class HudFrameState(
    val frameW: Int = 1920,
    val frameH: Int = 1080,
    val balls: List<Detection> = emptyList(),
    val tracked: Detection? = null,
    val trail: List<TrackPoint> = emptyList(),
    val predictedArc: List<Pair<Float, Float>> = emptyList(),
    val phase: Phase = Phase.IDLE,
    val roi: Roi? = null,
    val people: List<Detection> = emptyList(),
)

data class FlashBanner(
    val result: Result,
    val streak: Int,
    val telemetry: ArcTelemetry?,
    val id: Long,
)

private enum class RimEditMode { NONE, DRAW, MOVE, TL, TR, BL, BR }

@Composable
fun CourtHudOverlay(
    frameState: HudFrameState,
    rim: RimBox?,
    settingRim: Boolean,
    showProLab: Boolean,
    flash: FlashBanner?,
    onRimChanged: (RimBox) -> Unit,
    modifier: Modifier = Modifier,
) {
    var viewSize by remember { mutableStateOf(IntSize(1, 1)) }
    var editMode by remember { mutableStateOf(RimEditMode.NONE) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragNow by remember { mutableStateOf<Offset?>(null) }
    var editStartRim by remember { mutableStateOf<RimBox?>(null) }
    var touchOrigin by remember { mutableStateOf(Offset.Zero) }

    val scale = min(
        viewSize.width / max(1, frameState.frameW).toFloat(),
        viewSize.height / max(1, frameState.frameH).toFloat(),
    )
    val offX = (viewSize.width - frameState.frameW * scale) / 2f
    val offY = (viewSize.height - frameState.frameH * scale) / 2f

    fun vx(fx: Float) = offX + fx * scale
    fun vy(fy: Float) = offY + fy * scale
    fun fx(vx: Float) = (vx - offX) / max(0.0001f, scale)
    fun fy(vy: Float) = (vy - offY) / max(0.0001f, scale)

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewSize = it }
                .pointerInput(rim, settingRim, viewSize, frameState.frameW, frameState.frameH) {
                    detectDragGestures(
                        onDragStart = { pos ->
                            val b = rim
                            if (b != null) {
                                val l = vx(b.x)
                                val t = vy(b.y)
                                val r = vx(b.right)
                                val bt = vy(b.bottom)
                                val grab = 44f
                                fun near(x: Float, y: Float) = abs(pos.x - x) < grab && abs(pos.y - y) < grab
                                editMode = when {
                                    near(l, t) -> RimEditMode.TL
                                    near(r, t) -> RimEditMode.TR
                                    near(l, bt) -> RimEditMode.BL
                                    near(r, bt) -> RimEditMode.BR
                                    pos.x in (l - 18f)..(r + 18f) && pos.y in (t - 18f)..(bt + 18f) -> RimEditMode.MOVE
                                    settingRim -> RimEditMode.DRAW
                                    else -> RimEditMode.NONE
                                }
                                if (editMode != RimEditMode.NONE && editMode != RimEditMode.DRAW) {
                                    editStartRim = b
                                    touchOrigin = pos
                                    return@detectDragGestures
                                }
                            } else if (settingRim) {
                                editMode = RimEditMode.DRAW
                            }
                            if (editMode == RimEditMode.DRAW) {
                                dragStart = pos
                                dragNow = pos
                            }
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val pos = change.position
                            if (editMode == RimEditMode.DRAW) {
                                dragNow = pos
                            } else if (editMode != RimEditMode.NONE) {
                                val b = editStartRim ?: return@detectDragGestures
                                val dx = (pos.x - touchOrigin.x) / max(0.0001f, scale)
                                val dy = (pos.y - touchOrigin.y) / max(0.0001f, scale)
                                val minW = 24f
                                val minH = 16f
                                val updated = when (editMode) {
                                    RimEditMode.MOVE -> RimBox(
                                        (b.x + dx).coerceIn(0f, frameState.frameW - b.w),
                                        (b.y + dy).coerceIn(0f, frameState.frameH - b.h),
                                        b.w,
                                        b.h,
                                    )
                                    RimEditMode.TL -> {
                                        val nx = min(b.x + dx, b.right - minW)
                                        val ny = min(b.y + dy, b.bottom - minH)
                                        RimBox(nx, ny, b.right - nx, b.bottom - ny)
                                    }
                                    RimEditMode.TR -> {
                                        val nr = max(b.right + dx, b.x + minW)
                                        val ny = min(b.y + dy, b.bottom - minH)
                                        RimBox(b.x, ny, nr - b.x, b.bottom - ny)
                                    }
                                    RimEditMode.BL -> {
                                        val nx = min(b.x + dx, b.right - minW)
                                        val nb = max(b.bottom + dy, b.y + minH)
                                        RimBox(nx, b.y, b.right - nx, nb - b.y)
                                    }
                                    RimEditMode.BR -> {
                                        val nr = max(b.right + dx, b.x + minW)
                                        val nb = max(b.bottom + dy, b.y + minH)
                                        RimBox(b.x, b.y, nr - b.x, nb - b.y)
                                    }
                                    else -> b
                                }
                                onRimChanged(updated)
                            }
                        },
                        onDragEnd = {
                            if (editMode == RimEditMode.DRAW) {
                                val s = dragStart
                                val n = dragNow
                                if (s != null && n != null) {
                                    val x1 = fx(min(s.x, n.x)).coerceIn(0f, frameState.frameW.toFloat())
                                    val y1 = fy(min(s.y, n.y)).coerceIn(0f, frameState.frameH.toFloat())
                                    val x2 = fx(max(s.x, n.x)).coerceIn(0f, frameState.frameW.toFloat())
                                    val y2 = fy(max(s.y, n.y)).coerceIn(0f, frameState.frameH.toFloat())
                                    if (x2 - x1 > 16f && y2 - y1 > 10f) {
                                        onRimChanged(RimBox(x1, y1, x2 - x1, y2 - y1))
                                    }
                                }
                            }
                            editMode = RimEditMode.NONE
                            dragStart = null
                            dragNow = null
                            editStartRim = null
                        },
                        onDragCancel = {
                            editMode = RimEditMode.NONE
                            dragStart = null
                            dragNow = null
                            editStartRim = null
                        },
                    )
                },
        ) {
            // 1. Pro Lab ROI & People markers
            if (showProLab) {
                frameState.roi?.let { r ->
                    drawRect(
                        color = SwishColors.TelemetryCyan.copy(alpha = 0.35f),
                        topLeft = Offset(vx(r.x.toFloat()), vy(r.y.toFloat())),
                        size = Size(r.w * scale, r.h * scale),
                        style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))),
                    )
                }
                for (p in frameState.people) {
                    val footX = vx(p.cx)
                    val footY = vy(p.cy + p.h / 2f)
                    drawCircle(
                        color = SwishColors.TelemetryCyan.copy(alpha = 0.65f),
                        radius = 7.dp.toPx(),
                        center = Offset(footX, footY),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            // 2. Broadcast Rim Reticle
            rim?.let { b ->
                val l = vx(b.x)
                val t = vy(b.y)
                val r = vx(b.right)
                val bt = vy(b.bottom)
                val ringY = vy(b.y + 0.25f * b.h)
                val cornerLen = min((r - l) * 0.25f, 18.dp.toPx())
                val reticleColor = when (frameState.phase) {
                    Phase.ARMED -> SwishColors.Amber
                    Phase.PENDING_MAKE -> SwishColors.SwishGreen
                    else -> SwishColors.Amber.copy(alpha = 0.85f)
                }

                // Subtle fill
                drawRect(
                    color = reticleColor.copy(alpha = 0.08f),
                    topLeft = Offset(l, t),
                    size = Size(r - l, bt - t),
                )

                // Ring plane line
                drawLine(
                    color = reticleColor.copy(alpha = 0.7f),
                    start = Offset(l, ringY),
                    end = Offset(r, ringY),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                )

                // Precision corner brackets
                val sw = 2.5.dp.toPx()
                // TL
                drawLine(reticleColor, Offset(l, t), Offset(l + cornerLen, t), sw, StrokeCap.Round)
                drawLine(reticleColor, Offset(l, t), Offset(l, t + cornerLen), sw, StrokeCap.Round)
                // TR
                drawLine(reticleColor, Offset(r, t), Offset(r - cornerLen, t), sw, StrokeCap.Round)
                drawLine(reticleColor, Offset(r, t), Offset(r, t + cornerLen), sw, StrokeCap.Round)
                // BL
                drawLine(reticleColor, Offset(l, bt), Offset(l + cornerLen, bt), sw, StrokeCap.Round)
                drawLine(reticleColor, Offset(l, bt), Offset(l, bt - cornerLen), sw, StrokeCap.Round)
                // BR
                drawLine(reticleColor, Offset(r, bt), Offset(r - cornerLen, bt), sw, StrokeCap.Round)
                drawLine(reticleColor, Offset(r, bt), Offset(r, bt - cornerLen), sw, StrokeCap.Round)

                // Drag handles when adjusting
                if (settingRim) {
                    val hr = 5.dp.toPx()
                    drawCircle(reticleColor, hr, Offset(l, t))
                    drawCircle(reticleColor, hr, Offset(r, t))
                    drawCircle(reticleColor, hr, Offset(l, bt))
                    drawCircle(reticleColor, hr, Offset(r, bt))
                }
            }

            // Active drag box preview
            if (dragStart != null && dragNow != null) {
                val s = dragStart!!
                val n = dragNow!!
                val l = min(s.x, n.x)
                val t = min(s.y, n.y)
                val w = abs(n.x - s.x)
                val h = abs(n.y - s.y)
                drawRect(
                    color = SwishColors.Amber.copy(alpha = 0.16f),
                    topLeft = Offset(l, t),
                    size = Size(w, h),
                )
                drawRect(
                    color = SwishColors.Amber,
                    topLeft = Offset(l, t),
                    size = Size(w, h),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            // 3. Glowing Parabolic Ball Trail
            if (frameState.trail.size >= 2) {
                val path = Path()
                frameState.trail.forEachIndexed { idx, pt ->
                    val px = vx(pt.x)
                    val py = vy(pt.y)
                    if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                val trailBrush = Brush.linearGradient(
                    colors = listOf(
                        SwishColors.TelemetryCyan.copy(alpha = 0.15f),
                        if (frameState.phase == Phase.ARMED) SwishColors.Amber else SwishColors.TelemetryCyan,
                    ),
                    start = Offset(vx(frameState.trail.first().x), vy(frameState.trail.first().y)),
                    end = Offset(vx(frameState.trail.last().x), vy(frameState.trail.last().y)),
                )
                drawPath(
                    path = path,
                    brush = trailBrush,
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // 4. Kalman Predicted Arc
            if (frameState.predictedArc.size >= 2 && frameState.phase == Phase.ARMED) {
                val predPath = Path()
                frameState.predictedArc.forEachIndexed { idx, (pxRaw, pyRaw) ->
                    val px = vx(pxRaw)
                    val py = vy(pyRaw)
                    if (idx == 0) predPath.moveTo(px, py) else predPath.lineTo(px, py)
                }
                drawPath(
                    path = predPath,
                    color = SwishColors.TelemetryCyan.copy(alpha = 0.65f),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)),
                    ),
                )
            }

            // 5. Tracked Ball Halo
            frameState.tracked?.let { b ->
                val center = Offset(vx(b.cx), vy(b.cy))
                val radius = max(10f, (b.w * scale) / 2f)
                val ringColor = when (frameState.phase) {
                    Phase.ARMED -> SwishColors.Amber
                    Phase.PENDING_MAKE -> SwishColors.SwishGreen
                    else -> SwishColors.TelemetryCyan
                }
                drawCircle(
                    color = ringColor.copy(alpha = 0.25f),
                    radius = radius * 1.35f,
                    center = center,
                )
                drawCircle(
                    color = ringColor,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 2.5.dp.toPx()),
                )
            }
        }

        // 6. Animated Callout Banner + Entry Angle Pill
        AnimatedVisibility(
            visible = flash != null,
            enter = fadeIn() + scaleIn(
                initialScale = 0.72f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
            ),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp),
        ) {
            flash?.let { f ->
                val isMake = f.result == Result.MAKE
                val accent = if (isMake) SwishColors.SwishGreen else SwishColors.MissRed
                val headline = when {
                    isMake && f.streak >= 4 -> "ON FIRE! ${f.streak}🔥"
                    isMake && f.streak == 3 -> "HEATING UP! 3🔥"
                    isMake -> "SPLASH!"
                    else -> "MISS"
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .background(SwishColors.GlassElevated, RoundedCornerShape(16.dp))
                            .border(1.5.dp, accent.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 22.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = headline,
                            color = accent,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.2.sp,
                        )
                    }
                    f.telemetry?.let { t ->
                        if (showProLab) {
                            Box(
                                modifier = Modifier
                                    .background(SwishColors.GlassBg, RoundedCornerShape(999.dp))
                                    .border(1.dp, SwishColors.GlassBorder, RoundedCornerShape(999.dp))
                                    .padding(horizontal = 12.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = "${t.entryAngleDeg.toInt()}° ENTRY · ${"%.1f".format(t.peakHeightU)}U APEX",
                                    color = SwishColors.TelemetryCyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
