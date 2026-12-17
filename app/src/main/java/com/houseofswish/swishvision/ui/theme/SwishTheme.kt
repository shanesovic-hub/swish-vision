package com.houseofswish.swishvision.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object SwishColors {
    val Obsidian = Color(0xFF070A10)
    val GlassBg = Color(0xCC0D131F)
    val GlassElevated = Color(0xE6141C2B)
    val GlassBorder = Color(0x2EFFFFFF)
    val Amber = Color(0xFFF5A524)
    val AmberGlow = Color(0x66F5A524)
    val SwishGreen = Color(0xFF22C55E)
    val MissRed = Color(0xFFEF4444)
    val TelemetryCyan = Color(0xFF38BDF8)
    val NetWhite = Color(0xFFF1F5F9)
    val Muted = Color(0xFF94A3B8)
    val FlameOrange = Color(0xFFFF6B2B)
}

private val SwishDarkScheme = darkColorScheme(
    primary = SwishColors.Amber,
    secondary = SwishColors.TelemetryCyan,
    background = SwishColors.Obsidian,
    surface = SwishColors.GlassBg,
    onPrimary = SwishColors.Obsidian,
    onBackground = SwishColors.NetWhite,
    onSurface = SwishColors.NetWhite,
)

@Composable
fun SwishTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SwishDarkScheme,
        content = content,
    )
}
