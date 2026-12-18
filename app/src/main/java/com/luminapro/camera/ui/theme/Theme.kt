package com.luminapro.camera.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF07080B)
val GlassSurface = Color(0xCC14171F)
val LeicaRed = Color(0xFFE31E24)
val AppleGold = Color(0xFFFFD60A)
val MintOptimal = Color(0xFF32D74B)
val SubtleBorder = Color(0x33FFFFFF)

private val LuminaDarkColorScheme = darkColorScheme(
    primary = AppleGold,
    secondary = LeicaRed,
    background = ObsidianBg,
    surface = Color(0xFF11131A),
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
