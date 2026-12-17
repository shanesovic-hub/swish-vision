package com.houseofswish.swishvision.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Pro-Lab Darkroom design system:
 * Matte graphite, elevated dark slate cards, crisp pure white typography,
 * laser cobalt blue primary accent, mint emerald makes/live trajectory.
 */
object SwishColors {
    val Obsidian = Color(0xFF0C0E12)
    val GlassBg = Color(0xD9161A22)
    val GlassElevated = Color(0xEB1B202A)
    val GlassBorder = Color(0xFF262D3B)
    val Amber = Color(0xFF3B82F6)         // Primary accent -> Laser Cobalt Blue
    val AmberGlow = Color(0x553B82F6)
    val SwishGreen = Color(0xFF10B981)    // Makes & live arc -> Mint Emerald
    val MissRed = Color(0xFFEF4444)       // Misses -> Crisp Coral Red
    val TelemetryCyan = Color(0xFF3B82F6) // Optical telemetry -> Laser Cobalt Blue
    val NetWhite = Color(0xFFF8FAFC)
    val Muted = Color(0xFF94A3B8)
    val FlameOrange = Color(0xFF10B981)   // Hot streak highlight -> Mint Emerald
}

private val SwishDarkScheme = darkColorScheme(
    primary = SwishColors.Amber,
    secondary = SwishColors.SwishGreen,
    background = SwishColors.Obsidian,
    surface = SwishColors.GlassBg,
    onPrimary = Color.White,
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
