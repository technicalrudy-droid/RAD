package com.rad.app.ui.theme

import androidx.compose.ui.graphics.Color

// Nothing-inspired monochrome hardware palette
val BgCanvas = Color(0xFF0D0D0D)
val BgVoid = BgCanvas
val SurfaceIdle = Color(0xFF161616)
val SurfaceMuted = Color(0xFF101010)
val SurfacePressed = Color(0xFF222225)

val BorderIdle = Color(0xFF2F2F33)
val BorderMuted = Color(0xFF222226)
val BorderActive = Color(0xFFFFFFFF)

val TextPrimary = Color(0xFFF5F5F5)
val TextWhite = Color(0xFFFFFFFF)
val TextDark = Color(0xFF0D0D0D)
val TextDarkSub = Color(0xFF454549)
val TextMuted = Color(0xFF9E9EA4)      // >= 4.5:1 contrast on #161616
val TextMutedSub = Color(0xFF8A8A92)   // Accessible secondary label on #101010

// State-driven accent colors
val PrimaryRed = Color(0xFFD71921)
val PrimaryGreen = Color(0xFF00C853)
val PrimaryYellow = Color(0xFFF5C400)
val PrimaryBlue = Color(0xFF0057FF)

// Exact colors sampled from custom link icons
val LinkAutoColor = Color(0xFF7ED957)
val LinkWifiColor = Color(0xFFFF751F)
val LinkMeshColor = Color(0xFF8C52FF)
val LinkBleColor = Color(0xFF38B6FF)
