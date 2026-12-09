package com.duelspot.stepper.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BrandBlue = Color(0xFF1F6FEB)
val BrandBlueDark = Color(0xFF1A61D1)
val BrandBlueSoft = Color(0xFFEAF2FE)
val PageBackground = Color(0xFFEEF1F6)
val TextPrimary = Color(0xFF16233A)
val TextSecondary = Color(0xFF4A586E)
val TextMuted = Color(0xFF7A879C)
val BorderColor = Color(0xFFD7DEE8)
val FieldBackground = Color(0xFFF4F7FB)
val SuccessGreen = Color(0xFF22A45A)
val WarnOrange = Color(0xFFE8830C)
val ErrorRed = Color(0xFFD94040)

private val LightColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = BrandBlueSoft,
    onPrimaryContainer = BrandBlue,
    secondary = TextSecondary,
    onSecondary = Color.White,
    background = PageBackground,
    onBackground = TextPrimary,
    surface = Color.White,
    onSurface = TextPrimary,
    surfaceVariant = FieldBackground,
    onSurfaceVariant = TextSecondary,
    outline = BorderColor,
    error = ErrorRed,
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = Typography(),
        content = content,
    )
}
