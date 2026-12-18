package com.luminapro.camera.ui.glass

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.luminapro.camera.model.BetaGlassTheme
import com.luminapro.camera.ui.theme.AppleGold
import com.luminapro.camera.ui.theme.CyanPeak
import com.luminapro.camera.ui.theme.LeicaRed
import com.luminapro.camera.ui.theme.MintOptimal

/**
 * Glass UI design tokens.
 *
 * Mirrors the Lumina web prototype: one dark glass material per theme
 * (Obsidian / Graphite / Midnight), a gold primary accent plus mint / cyan /
 * red semantic accents, and a "frost" factor that blends the glass between
 * crystal-clear liquid and deep frost.
 */
enum class GlassTone { GOLD, MINT, CYAN, RED, NEUTRAL }

object GlassTokens {
    val Gold: Color = AppleGold
    val Red: Color = LeicaRed
    val Mint: Color = MintOptimal
    val Cyan: Color = CyanPeak
    val Text: Color = Color.White
    val Muted: Color = Color(0x99FFFFFF)
    val GoldSoft: Color = Color(0x29FFD60A)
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
    val gold: Color = GlassTokens.Gold,
    val red: Color = GlassTokens.Red,
    val mint: Color = GlassTokens.Mint,
    val cyan: Color = GlassTokens.Cyan,
    val text: Color = GlassTokens.Text,
    val muted: Color = GlassTokens.Muted,
    val frost: Float = 0.5f
) {
    /** Blur radius for glass surfaces, 6dp (liquid) .. 28dp (frosted). */
    val blurRadius: Dp get() = (6f + frost.coerceIn(0f, 1f) * 22f).dp

    val goldSoft: Color get() = gold.copy(alpha = 0.16f)

    fun accent(tone: GlassTone): Color = when (tone) {
        GlassTone.GOLD -> gold
        GlassTone.MINT -> mint
        GlassTone.CYAN -> cyan
        GlassTone.RED -> red
        GlassTone.NEUTRAL -> text
    }

    fun softAccent(tone: GlassTone): Color = when (tone) {
        GlassTone.GOLD -> gold.copy(alpha = 0.16f)
        GlassTone.MINT -> mint.copy(alpha = 0.14f)
        GlassTone.CYAN -> cyan.copy(alpha = 0.13f)
        GlassTone.RED -> red.copy(alpha = 0.18f)
        GlassTone.NEUTRAL -> Color.White.copy(alpha = 0.08f)
    }

    fun accentBorder(tone: GlassTone): Color = when (tone) {
        GlassTone.GOLD -> gold.copy(alpha = 0.62f)
        GlassTone.MINT -> mint.copy(alpha = 0.60f)
        GlassTone.CYAN -> cyan.copy(alpha = 0.60f)
        GlassTone.RED -> red.copy(alpha = 0.70f)
        GlassTone.NEUTRAL -> Color.White.copy(alpha = 0.11f)
    }
}

fun glassPaletteFor(theme: BetaGlassTheme, frost: Float): GlassPalette {
    val f = frost.coerceIn(0f, 1f)
    val base = when (theme) {
        BetaGlassTheme.BLACK_GLASS -> GlassPalette(
            bg = Color(0xFF040507),
            glass = Color(0xFF10131B).copy(alpha = 0.56f),
            glass2 = Color.White.copy(alpha = 0.075f),
            glass3 = Color.White.copy(alpha = 0.13f),
            stroke = Color.White.copy(alpha = 0.15f),
            sheet = Color(0xFF090B10).copy(alpha = 0.90f),
            card = Color(0xFF141720).copy(alpha = 0.78f)
        )
        BetaGlassTheme.GRAPHITE_GLASS -> GlassPalette(
            bg = Color(0xFF0B0C0F),
            glass = Color(0xFF26282E).copy(alpha = 0.56f),
            glass2 = Color.White.copy(alpha = 0.085f),
            glass3 = Color.White.copy(alpha = 0.15f),
            stroke = Color.White.copy(alpha = 0.18f),
            sheet = Color(0xFF141519).copy(alpha = 0.92f),
            card = Color(0xFF26282E).copy(alpha = 0.78f)
        )
        BetaGlassTheme.MIDNIGHT_GLASS -> GlassPalette(
            bg = Color(0xFF030617),
            glass = Color(0xFF0E1636).copy(alpha = 0.58f),
            glass2 = Color(0xFF8CAAFF).copy(alpha = 0.10f),
            glass3 = Color(0xFF8CAAFF).copy(alpha = 0.17f),
            stroke = Color(0xFF96AFFF).copy(alpha = 0.20f),
            sheet = Color(0xFF060A1A).copy(alpha = 0.94f),
            card = Color(0xFF10183A).copy(alpha = 0.78f)
        )
    }
    // More frost => denser, more opaque glass (mirrors --blur growing with the frost slider).
    val glassAlpha = (base.glass.alpha + f * 0.16f).coerceAtMost(0.94f)
    val sheetAlpha = (base.sheet.alpha + f * 0.06f).coerceAtMost(0.97f)
    return base.copy(
        glass = base.glass.copy(alpha = glassAlpha),
        sheet = base.sheet.copy(alpha = sheetAlpha),
        glass3 = base.glass3.copy(alpha = (base.glass3.alpha + f * 0.05f).coerceAtMost(0.30f)),
        frost = f
    )
}

val LocalGlassPalette = staticCompositionLocalOf { glassPaletteFor(BetaGlassTheme.BLACK_GLASS, 0.5f) }
