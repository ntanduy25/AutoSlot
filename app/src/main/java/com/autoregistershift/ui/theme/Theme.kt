package com.autoregistershift.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object AppPalette {
    val Canvas = Color(0xFFF6F7F9)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceSubtle = Color(0xFFF1F3F6)
    val Hairline = Color(0xFFE6E8EC)
    val Ink = Color(0xFF0F172A)
    val InkMuted = Color(0xFF64748B)
    val Emerald = Color(0xFF00B14F)
    val EmeraldSoft = Color(0xFFE8F8EE)
    val EmeraldDeep = Color(0xFF04783A)
    val Amber = Color(0xFFD97706)
    val AmberSoft = Color(0xFFFEF3C7)
    val AmberDeep = Color(0xFF92400E)
    val Rose = Color(0xFFDC2626)
    val RoseSoft = Color(0xFFFEE2E2)
    val RoseDeep = Color(0xFF991B1B)
}

private val LightColors = lightColorScheme(
    primary = AppPalette.Emerald,
    onPrimary = Color.White,
    primaryContainer = AppPalette.EmeraldSoft,
    onPrimaryContainer = AppPalette.EmeraldDeep,
    secondary = AppPalette.Amber,
    onSecondary = Color.White,
    secondaryContainer = AppPalette.AmberSoft,
    onSecondaryContainer = AppPalette.AmberDeep,
    background = AppPalette.Canvas,
    onBackground = AppPalette.Ink,
    surface = AppPalette.Surface,
    onSurface = AppPalette.Ink,
    surfaceVariant = AppPalette.SurfaceSubtle,
    onSurfaceVariant = AppPalette.InkMuted,
    outline = AppPalette.Hairline,
    outlineVariant = AppPalette.Hairline,
    error = AppPalette.Rose,
    onError = Color.White,
    errorContainer = AppPalette.RoseSoft,
    onErrorContainer = AppPalette.RoseDeep
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF22D36F),
    onPrimary = Color(0xFF003919),
    primaryContainer = Color(0xFF093B20),
    onPrimaryContainer = Color(0xFFC8F7D9),
    secondary = Color(0xFFFBBF24),
    onSecondary = Color(0xFF3E2400),
    secondaryContainer = Color(0xFF472C04),
    onSecondaryContainer = Color(0xFFFDE68A),
    background = Color(0xFF0B1014),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF131A20),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E2730),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF28323D),
    outlineVariant = Color(0xFF28323D),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF4C1116),
    onErrorContainer = Color(0xFFFECACA)
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

/** Tabular numerals style for countdowns, clock pickers, and compact booking lines. */
val TabularNumberStyle = TextStyle(
    fontFeatureSettings = "tnum",
    fontFamily = FontFamily.SansSerif
)

@Composable
fun AutoRegisterTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = AppTypography,
        content = content
    )
}
