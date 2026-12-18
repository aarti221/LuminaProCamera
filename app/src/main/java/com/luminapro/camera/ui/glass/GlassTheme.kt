package com.luminapro.camera.ui.glass

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.luminapro.camera.model.BetaGlassTheme

enum class GlassTone { GOLD, MINT, CYAN, RED, NEUTRAL }

object GlassTokens {
    val Gold: Color = Color.White
    val Red: Color = Color.White
    val Mint: Color = Color.White
    val Cyan: Color = Color.White
    val Text: Color = Color.White
    val Muted: Color = Color(0xCCFFFFFF)
    val GoldSoft: Color = Color(0x26FFFFFF)
}

@Immutable
data class GlassPalette(
    val bg: Color,
    val glass: Color,
    val glass2: Color,
    val glass3: Color,
    val stroke: Color,
    val sheet: Color,
    val card: Color,
    val gold: Color = Color.White,
    val red: Color = Color.White,
    val mint: Color = Color.White,
    val cyan: Color = Color.White,
    val text: Color = Color.White,
    val muted: Color = Color(0xCCFFFFFF),
    val frost: Float = 0.5f
) {
    val blurRadius: Dp get() = (6f + frost.coerceIn(0f, 1f) * 22f).dp
    val goldSoft: Color get() = Color.White.copy(alpha = 0.16f)

    fun accent(tone: GlassTone): Color = Color.White

    fun softAccent(tone: GlassTone): Color = when (tone) {
        GlassTone.RED -> Color.White.copy(alpha = 0.22f)
        else -> Color.White.copy(alpha = 0.18f)
    }

    fun accentBorder(tone: GlassTone): Color = when (tone) {
        GlassTone.NEUTRAL -> Color.White.copy(alpha = 0.24f)
        else -> Color.White.copy(alpha = 0.52f)
    }
}

fun glassPaletteFor(theme: BetaGlassTheme, frost: Float): GlassPalette {
    val f = frost.coerceIn(0f, 1f)
    val base = when (theme) {
        BetaGlassTheme.BLACK_GLASS -> GlassPalette(
            bg = Color(0xFF040507),
            glass = Color(0xFF10131B).copy(alpha = 0.42f),
            glass2 = Color.White.copy(alpha = 0.08f),
            glass3 = Color.White.copy(alpha = 0.14f),
            stroke = Color.White.copy(alpha = 0.24f),
            sheet = Color(0xFF090B10).copy(alpha = 0.88f),
            card = Color(0xFF12151C).copy(alpha = 0.72f)
        )
        BetaGlassTheme.GRAPHITE_GLASS -> GlassPalette(
            bg = Color(0xFF0B0C0F),
            glass = Color(0xFF202228).copy(alpha = 0.44f),
            glass2 = Color.White.copy(alpha = 0.09f),
            glass3 = Color.White.copy(alpha = 0.15f),
            stroke = Color.White.copy(alpha = 0.26f),
            sheet = Color(0xFF141519).copy(alpha = 0.90f),
            card = Color(0xFF1E2026).copy(alpha = 0.74f)
        )
        BetaGlassTheme.MIDNIGHT_GLASS -> GlassPalette(
            bg = Color(0xFF030617),
            glass = Color(0xFF0B122B).copy(alpha = 0.44f),
            glass2 = Color.White.copy(alpha = 0.085f),
            glass3 = Color.White.copy(alpha = 0.15f),
            stroke = Color.White.copy(alpha = 0.25f),
            sheet = Color(0xFF060A1A).copy(alpha = 0.92f),
            card = Color(0xFF0D1530).copy(alpha = 0.74f)
        )
    }
    val glassAlpha = (base.glass.alpha + f * 0.18f).coerceAtMost(0.86f)
    val sheetAlpha = (base.sheet.alpha + f * 0.08f).coerceAtMost(0.96f)
    return base.copy(
        glass = base.glass.copy(alpha = glassAlpha),
        sheet = base.sheet.copy(alpha = sheetAlpha),
        glass3 = base.glass3.copy(alpha = (base.glass3.alpha + f * 0.06f).coerceAtMost(0.28f)),
        frost = f
    )
}

val LocalGlassPalette = staticCompositionLocalOf { glassPaletteFor(BetaGlassTheme.BLACK_GLASS, 0.5f) }
