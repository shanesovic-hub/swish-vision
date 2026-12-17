package com.houseofswish.swishvision.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.houseofswish.swishvision.ShotChartView
import com.houseofswish.swishvision.core.ArcTelemetry
import com.houseofswish.swishvision.core.Result
import com.houseofswish.swishvision.core.Shot
import com.houseofswish.swishvision.core.ShotType
import com.houseofswish.swishvision.ui.theme.SwishColors

data class ArenaHudState(
    val makes: Int = 0,
    val misses: Int = 0,
    val pct: Int = 0,
    val streak: Int = 0,
    val bestStreak: Int = 0,
    val recentResults: List<Result> = emptyList(),
    val shotType: ShotType = ShotType.FT,
    val soundOn: Boolean = true,
    val announcerOn: Boolean = true,
    val autoSpots: Boolean = false,
    val showProLab: Boolean = true,
    val showShotChart: Boolean = false,
    val ftSpotSet: Boolean = false,
    val hasRim: Boolean = false,
    val statusText: String = "Draw box around rim",
    val fpsText: String = "0 fps",
    val elapsedText: String = "0:00",
    val lastTelemetry: ArcTelemetry? = null,
    val lastReason: String = "",
    val shots: List<Shot> = emptyList(),
    val cameraRight: Int = 0,
    val cameraTotal: Int = 0,
    val cameraAccuracy: Int? = null,
)

@Composable
fun ArenaHud(
    state: ArenaHudState,
    showEndDialog: Boolean,
    onToggleSound: () -> Unit,
    onToggleAnnouncer: () -> Unit,
    onToggleAutoSpots: () -> Unit,
    onToggleProLab: () -> Unit,
    onToggleShotChart: () -> Unit,
    onSelectShotType: (ShotType) -> Unit,
    onSetFtSpot: () -> Unit,
    onAddMake: () -> Unit,
    onAddMiss: () -> Unit,
    onUndo: () -> Unit,
    onFlipLast: () -> Unit,
    onResetRim: () -> Unit,
    onRequestEnd: () -> Unit,
    onDismissEnd: () -> Unit,
    onSaveAndExit: () -> Unit,
    onDiscardAndExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize().padding(12.dp)) {
        // 1. Top-Left Floating Telemetry Pill
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .background(SwishColors.GlassBg, RoundedCornerShape(999.dp))
                .border(1.dp, SwishColors.GlassBorder, RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(
                        if (state.hasRim) SwishColors.SwishGreen else SwishColors.Amber,
                        CircleShape,
                    ),
            )
            Text(
                text = "SWISH QUEST",
                color = SwishColors.Amber,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.4.sp,
            )
            Text(
                text = "·",
                color = SwishColors.Muted,
                fontSize = 12.sp,
            )
            Text(
                text = state.statusText,
                color = SwishColors.NetWhite,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.showProLab) {
                Box(
                    modifier = Modifier
                        .background(SwishColors.Obsidian.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = state.fpsText,
                        color = SwishColors.TelemetryCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Bottom-Left: Set FT Spot + Hint when rim isn't locked
        Column(
            modifier = Modifier.align(Alignment.BottomStart),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.autoSpots && !state.ftSpotSet) {
                Button(
                    onClick = onSetFtSpot,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SwishColors.GlassElevated,
                        contentColor = SwishColors.Amber,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.border(1.dp, SwishColors.Amber.copy(alpha = 0.6f), RoundedCornerShape(12.dp)),
                ) {
                    Icon(Icons.Rounded.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("SET FT SPOT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (!state.hasRim) {
                Box(
                    modifier = Modifier
                        .background(SwishColors.GlassElevated, RoundedCornerShape(12.dp))
                        .border(1.dp, SwishColors.Amber.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Drag a box snugly around the rim & top of the net",
                        color = SwishColors.NetWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // 2. Right-Hand Floating Glassmorphic Arena Scoreboard
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(246.dp)
                .fillMaxHeight()
                .background(SwishColors.GlassBg, RoundedCornerShape(20.dp))
                .border(1.dp, SwishColors.GlassBorder, RoundedCornerShape(20.dp))
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Quick Toggle Icon Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HudIconToggle(
                    icon = if (state.soundOn) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                    active = state.soundOn,
                    onClick = onToggleSound,
                )
                HudIconToggle(
                    icon = if (state.announcerOn) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                    active = state.announcerOn,
                    onClick = onToggleAnnouncer,
                )
                HudIconToggle(
                    icon = Icons.Rounded.MyLocation,
                    active = state.autoSpots,
                    onClick = onToggleAutoSpots,
                )
                HudIconToggle(
                    icon = Icons.Rounded.Analytics,
                    active = state.showProLab,
                    activeColor = SwishColors.TelemetryCyan,
                    onClick = onToggleProLab,
                )
                IconButton(
                    onClick = onRequestEnd,
                    modifier = Modifier
                        .size(32.dp)
                        .background(SwishColors.MissRed.copy(alpha = 0.18f), CircleShape),
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "End",
                        tint = SwishColors.MissRed,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Hero FG% Ring + Makes / Misses
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SwishColors.Obsidian.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .border(1.dp, SwishColors.GlassBorder, RoundedCornerShape(14.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                FgRing(pct = state.pct, hasShots = state.makes + state.misses > 0)

                Column(horizontalAlignment = Alignment.End) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatCounter(value = state.makes.toString(), label = "MAKES", color = SwishColors.SwishGreen)
                        StatCounter(value = state.misses.toString(), label = "MISSES", color = SwishColors.MissRed)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${state.elapsedText} · BEST ${state.bestStreak}",
                        color = SwishColors.Muted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // Fire Streak Meter + Last-10 Dot Strip
            val isHot = state.streak >= 3
            val streakBorder by animateColorAsState(
                if (isHot) SwishColors.FlameOrange else SwishColors.GlassBorder,
                label = "streakBorder",
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isHot) SwishColors.FlameOrange.copy(alpha = 0.14f) else SwishColors.Obsidian.copy(alpha = 0.4f),
                        RoundedCornerShape(12.dp),
                    )
                    .border(1.dp, streakBorder, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(
                            Icons.Rounded.LocalFireDepartment,
                            contentDescription = null,
                            tint = if (isHot) SwishColors.FlameOrange else SwishColors.Muted,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = when {
                                state.streak >= 6 -> "EN FUEGO · ${state.streak}"
                                state.streak >= 4 -> "ON FIRE · ${state.streak}"
                                state.streak == 3 -> "HEATING UP · 3"
                                else -> "STREAK ${state.streak}"
                            },
                            color = if (isHot) SwishColors.FlameOrange else SwishColors.NetWhite,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        text = "LAST 10",
                        color = SwishColors.Muted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val last10 = state.recentResults.takeLast(10)
                    for (i in 0 until 10) {
                        val r = last10.getOrNull(i)
                        val dotColor = when (r) {
                            Result.MAKE -> SwishColors.SwishGreen
                            Result.MISS -> SwishColors.MissRed
                            null -> SwishColors.GlassBorder
                        }
                        Box(
                            modifier = Modifier
                                .size(14.dp, 6.dp)
                                .background(dotColor, RoundedCornerShape(3.dp)),
                        )
                    }
                }
            }

            // 4-Way Shot Type Pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SwishColors.Obsidian.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                ShotType.entries.forEach { t ->
                    val selected = t == state.shotType
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) SwishColors.Amber else Color.Transparent)
                            .clickable { onSelectShotType(t) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = t.label,
                            color = if (selected) SwishColors.NetWhite else SwishColors.Muted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    }
                }
            }

            // Pro Lab Arc Telemetry & Mini Shot Chart
            if (state.showProLab) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SwishColors.Obsidian.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .border(1.dp, SwishColors.TelemetryCyan.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "PRO LAB TELEMETRY",
                            color = SwishColors.TelemetryCyan,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                        )
                        Text(
                            text = if (state.showShotChart) "HIDE MAP" else "SHOT MAP",
                            color = SwishColors.Amber,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { onToggleShotChart() },
                        )
                    }
                    state.lastTelemetry?.let { tel ->
                        Text(
                            text = "Entry ${tel.entryAngleDeg.toInt()}° · Apex ${"%.1f".format(tel.peakHeightU)}U · Offset ${"%+.2f".format(tel.lateralOffsetU)}U",
                            color = SwishColors.NetWhite,
                            fontSize = 10.sp,
                        )
                    } ?: Text(
                        text = state.lastReason.ifBlank { "Waiting for next shot arc…" },
                        color = SwishColors.Muted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (state.showShotChart) {
                        AndroidView(
                            factory = { ctx -> ShotChartView(ctx) },
                            update = { view -> view.setShots(state.shots) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f, fill = false))

            // Quick Action Dock: +Make / +Miss
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ActionPillButton(
                    label = "+ MAKE",
                    color = SwishColors.SwishGreen,
                    onClick = onAddMake,
                    modifier = Modifier.weight(1f),
                )
                ActionPillButton(
                    label = "+ MISS",
                    color = SwishColors.MissRed,
                    onClick = onAddMiss,
                    modifier = Modifier.weight(1f),
                )
            }

            // Undo / Flip / Reset Rim
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SmallUtilityButton(
                    icon = Icons.Rounded.Undo,
                    label = "Undo",
                    onClick = onUndo,
                    modifier = Modifier.weight(1f),
                )
                SmallUtilityButton(
                    icon = Icons.Rounded.SwapHoriz,
                    label = "Flip",
                    onClick = onFlipLast,
                    modifier = Modifier.weight(1f),
                )
                SmallUtilityButton(
                    icon = Icons.Rounded.CenterFocusStrong,
                    label = "Rim",
                    onClick = onResetRim,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (showEndDialog) {
        val total = state.makes + state.misses
        val accText = state.cameraAccuracy?.let { "$it% (${state.cameraRight}/${state.cameraTotal})" } ?: "—"
        AlertDialog(
            onDismissRequest = onDismissEnd,
            containerColor = SwishColors.GlassElevated,
            titleContentColor = SwishColors.NetWhite,
            textContentColor = SwishColors.NetWhite,
            title = { Text("End Session", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${state.makes}/$total (${state.pct}%) · Best streak ${state.bestStreak}")
                    Text("Camera accuracy: $accText", color = SwishColors.TelemetryCyan, fontSize = 13.sp)
                    Text("Save and send this session to Swish Quest?", color = SwishColors.Muted, fontSize = 13.sp)
                }
            },
            confirmButton = {
                Button(
                    onClick = onSaveAndExit,
                    colors = ButtonDefaults.buttonColors(containerColor = SwishColors.SwishGreen, contentColor = SwishColors.Obsidian),
                ) {
                    Text("Save Session", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = onDiscardAndExit) {
                        Text("Discard", color = SwishColors.MissRed)
                    }
                    TextButton(onClick = onDismissEnd) {
                        Text("Keep Shooting", color = SwishColors.NetWhite)
                    }
                }
            },
        )
    }
}

@Composable
private fun FgRing(pct: Int, hasShots: Boolean) {
    val sweep by animateFloatAsState(if (hasShots) (pct / 100f) * 360f else 0f, label = "fgSweep")
    Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 5.dp.toPx()
            drawArc(
                color = SwishColors.GlassBorder,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = SwishColors.SwishGreen,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (hasShots) "$pct%" else "—",
                color = SwishColors.NetWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            Text(
                text = "FG",
                color = SwishColors.Muted,
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun StatCounter(value: String, label: String, color: Color) {
    Column(horizontalAlignment = Alignment.End) {
        Text(text = value, color = color, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
        Text(text = label, color = SwishColors.Muted, fontSize = 8.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun HudIconToggle(
    icon: ImageVector,
    active: Boolean,
    activeColor: Color = SwishColors.Amber,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(32.dp)
            .background(
                if (active) activeColor.copy(alpha = 0.18f) else SwishColors.Obsidian.copy(alpha = 0.5f),
                CircleShape,
            )
            .border(1.dp, if (active) activeColor.copy(alpha = 0.6f) else SwishColors.GlassBorder, CircleShape),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) activeColor else SwishColors.Muted,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun ActionPillButton(
    label: String,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.18f))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = color, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun SmallUtilityButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(SwishColors.Obsidian.copy(alpha = 0.55f))
            .border(1.dp, SwishColors.GlassBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = label, tint = SwishColors.NetWhite, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(3.dp))
        Text(text = label, color = SwishColors.NetWhite, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}
