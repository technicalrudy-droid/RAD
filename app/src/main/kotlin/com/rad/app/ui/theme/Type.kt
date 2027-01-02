package com.rad.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.rad.app.R

/** Bundled SIL OFL pixel font (`Silkscreen`) used across Android and Desktop. */
val PixelFontFamily = FontFamily(
    Font(resId = R.font.silkscreen_regular, weight = FontWeight.Normal),
    Font(resId = R.font.silkscreen_regular, weight = FontWeight.SemiBold),
    Font(resId = R.font.silkscreen_bold, weight = FontWeight.Bold),
    Font(resId = R.font.silkscreen_bold, weight = FontWeight.ExtraBold),
)

// Retained alias for existing screen call sites
val InterFamily = PixelFontFamily

val Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = PixelFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        letterSpacing = 0.8.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = PixelFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        letterSpacing = 0.6.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = PixelFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        letterSpacing = 0.4.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = PixelFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        letterSpacing = 0.8.sp,
    ),
)
