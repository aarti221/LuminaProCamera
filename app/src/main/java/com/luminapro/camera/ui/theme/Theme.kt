package com.luminapro.camera.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF040507)
val ObsidianCard = Color(0xFF0E1016)
val GlassSurface = Color(0xBD12151E)
val GlassDark = Color(0xD9090B10)
val GlassPill = Color(0x26FFFFFF)
val LeicaRed = Color(0xFFE31E24)
val AppleGold = Color(0xFFFFD60A)
val MintOptimal = Color(0xFF32D74B)
val CyanPeak = Color(0xFF00E5FF)
val SubtleBorder = Color(0x2BFFFFFF)
val MutedText = Color(0x99FFFFFF)

private val LuminaDarkColorScheme = darkColorScheme(
    primary = AppleGold,
    secondary = LeicaRed,
    tertiary = MintOptimal,
    background = ObsidianBg,
    surface = ObsidianCard,
    onPrimary = Color.Black,
    onSecondary = Color.White,
    onBackground = Color.White,
    onSurface = Color.White
)

@Composable
fun LuminaProTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LuminaDarkColorScheme,
        content = content
    )
}
