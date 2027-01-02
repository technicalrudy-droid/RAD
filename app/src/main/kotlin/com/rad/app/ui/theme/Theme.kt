package com.rad.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val RadDarkColorScheme = darkColorScheme(
    primary = TextWhite,
    onPrimary = TextDark,
    secondary = PrimaryYellow,
    onSecondary = TextDark,
    error = PrimaryRed,
    onError = TextWhite,
    background = BgCanvas,
    onBackground = TextPrimary,
    surface = SurfaceIdle,
    onSurface = TextPrimary,
    outline = BorderIdle,
)

@Composable
fun RadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RadDarkColorScheme,
        typography = Typography,
        content = content,
    )
}
