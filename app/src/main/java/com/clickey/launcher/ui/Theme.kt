package com.clickey.launcher.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.clickey.launcher.R

val JetBrainsMono = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
)

object MinimalColors {
    val DarkBg = Color(0xFF000000)
    val DarkSurface = Color(0xFF0A0A0A)
    val DarkText = Color(0xFFF2F2F2)
    val DarkMuted = Color(0xFF8A8A8A)
    val DarkDivider = Color(0xFF262626)
    val DarkAccent = Color(0xFFFFFFFF)

    val LightBg = Color(0xFFFFFFFF)
    val LightSurface = Color(0xFFF7F7F7)
    val LightText = Color(0xFF0A0A0A)
    val LightMuted = Color(0xFF666666)
    val LightDivider = Color(0xFFE0E0E0)
}

private val DarkScheme = darkColorScheme(
    primary = MinimalColors.DarkAccent,
    onPrimary = Color.Black,
    background = MinimalColors.DarkBg,
    onBackground = MinimalColors.DarkText,
    surface = MinimalColors.DarkSurface,
    onSurface = MinimalColors.DarkText,
    surfaceVariant = MinimalColors.DarkSurface,
    onSurfaceVariant = MinimalColors.DarkMuted,
    outline = MinimalColors.DarkDivider,
    error = Color(0xFFFF6B6B)
)

private val LightScheme = lightColorScheme(
    primary = MinimalColors.LightText,
    onPrimary = Color.White,
    background = MinimalColors.LightBg,
    onBackground = MinimalColors.LightText,
    surface = MinimalColors.LightSurface,
    onSurface = MinimalColors.LightText,
    surfaceVariant = MinimalColors.LightSurface,
    onSurfaceVariant = MinimalColors.LightMuted,
    outline = MinimalColors.LightDivider,
    error = Color(0xFFB00020)
)

@Composable
fun ClicKeyTheme(lightTheme: Boolean = false, content: @Composable () -> Unit) {
    val scheme = if (lightTheme) LightScheme else DarkScheme
    MaterialTheme(
        colorScheme = scheme,
        typography = MaterialTheme.typography.copy(
            bodyLarge = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
            bodyMedium = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
            titleLarge = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp),
            labelLarge = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        ),
        content = content
    )
}
