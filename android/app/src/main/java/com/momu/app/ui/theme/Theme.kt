package com.momu.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgObsidian = Color(0xFF090D12)
val CardSlate = Color(0xFF111822)
val CardElevated = Color(0xFF172230)
val BorderHairline = Color(0xFF213144)
val TextPrimary = Color(0xFFEEF3F8)
val TextSecondary = Color(0xFF94A7BC)

val FitGreen = Color(0xFF22C55E)
val FitGreenBg = Color(0xFF062915)
val FitGreenBorder = Color(0xFF166534)

val FitRed = Color(0xFFEF4444)
val FitRedBg = Color(0xFF310B0E)
val FitRedBorder = Color(0xFF7F1D1D)

val ColabAmber = Color(0xFFF59E0B)
val ColabAmberBg = Color(0xFF2B1C06)

val AccentCyan = Color(0xFF38BDF8)
val HfYellow = Color(0xFFFACC15)

private val DarkScheme = darkColorScheme(
    primary = FitGreen,
    onPrimary = Color(0xFF042210),
    secondary = AccentCyan,
    onSecondary = Color(0xFF062030),
    tertiary = ColabAmber,
    background = BgObsidian,
    onBackground = TextPrimary,
    surface = CardSlate,
    onSurface = TextPrimary,
    surfaceVariant = CardElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderHairline,
    error = FitRed
)

@Composable
fun MoMuTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content
    )
}
