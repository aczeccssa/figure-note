package com.lestere.figurenote.core.design

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val LightScheme = lightColorScheme(
    primary = FigureColors.Teal700,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8F3EE),
    onPrimaryContainer = FigureColors.Teal900,
    secondary = FigureColors.Zinc600,
    onSecondary = Color.White,
    background = FigureColors.Zinc50,
    onBackground = FigureColors.Zinc900,
    surface = FigureColors.Zinc25,
    onSurface = FigureColors.Zinc900,
    surfaceVariant = FigureColors.Zinc100,
    onSurfaceVariant = FigureColors.Zinc600,
    outline = FigureColors.Zinc200,
    error = FigureColors.Rose,
)

private val DarkScheme = darkColorScheme(
    primary = FigureColors.Teal300,
    onPrimary = FigureColors.Teal900,
    primaryContainer = FigureColors.Teal900,
    onPrimaryContainer = Color(0xFFC9F2EA),
    secondary = FigureColors.Zinc400,
    onSecondary = FigureColors.Zinc950,
    background = FigureColors.Zinc950,
    onBackground = FigureColors.Zinc50,
    surface = FigureColors.Zinc900,
    onSurface = FigureColors.Zinc50,
    surfaceVariant = FigureColors.Zinc800,
    onSurfaceVariant = FigureColors.Zinc400,
    outline = FigureColors.Zinc600,
    error = Color(0xFFFFA2AD),
)

private val FigureTypography = Typography(
    displayLarge = TextStyle(
        fontSize = 48.sp,
        lineHeight = 52.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-1.6).sp,
    ),
    headlineLarge = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.7).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.25).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 25.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.45.sp,
    ),
)

@Composable
fun FigureTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = FigureTypography,
        content = content,
    )
}
