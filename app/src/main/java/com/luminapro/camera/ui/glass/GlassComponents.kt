package com.luminapro.camera.ui.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Container-level glass pieces: sheets, dialogs, backdrops and the shared
 * translucent material modifier.
 */

fun Modifier.glassBlur(radius: Dp): Modifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) this.blur(radius) else this

/** Translucent glass material with hairline stroke. */
@Composable
fun Modifier.glassSurface(
    shape: RoundedCornerShape,
    fill: Color = LocalGlassPalette.current.glass,
    stroke: Color = LocalGlassPalette.current.stroke,
    blur: Boolean = false
): Modifier {
    val palette = LocalGlassPalette.current
    var m = this
        .clip(shape)
        .background(fill)
        .border(1.dp, stroke, shape)
    if (blur) m = m.glassBlur(palette.blurRadius)
    return m
}

/** Bottom sheet frame: dimmed backdrop + grab handle + header + scroll body. */
@Composable
fun GlassSheet(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val p = LocalGlassPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.58f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .background(p.sheet)
                .border(1.dp, p.stroke, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .clickable(enabled = false) {}
                .navigationBarsPadding()
        ) {
            GlassGrabber(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .align(Alignment.CenterHorizontally)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, color = p.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    GlassMono(subtitle, size = 9.5.sp, color = p.muted, weight = FontWeight.SemiBold)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 22.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                content = content
            )
        }
    }
}

/** Centered glass dialog (`.dialog`). */
@Composable
fun GlassDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmTone: GlassTone = GlassTone.RED,
    dismissLabel: String = "Cancel",
    extraContent: @Composable ColumnScope.() -> Unit = {}
) {
    val p = LocalGlassPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .padding(22.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(p.sheet)
                .border(1.dp, p.stroke, RoundedCornerShape(24.dp))
                .clickable(enabled = false) {}
                .padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 14.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)
        ) {
            Text(title, color = p.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(text, color = Color.White.copy(alpha = 0.78f), fontSize = 12.sp, lineHeight = 18.sp)
            extraContent()
            Row(
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                GlassActionButton(dismissLabel, GlassTone.NEUTRAL, Modifier.weight(1f), onDismiss)
                GlassActionButton(confirmLabel, confirmTone, Modifier.weight(1f), onConfirm)
            }
        }
    }
}

/** Full-width action button used inside dialogs. */
@Composable
fun GlassActionButton(
    text: String,
    tone: GlassTone = GlassTone.NEUTRAL,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val p = LocalGlassPalette.current
    val shape = RoundedCornerShape(14.dp)
    val solid = tone == GlassTone.GOLD || tone == GlassTone.MINT || tone == GlassTone.RED
    val bg = when (tone) {
        GlassTone.GOLD -> p.gold
        GlassTone.MINT -> p.mint
        GlassTone.RED -> p.red
        else -> Color.White.copy(alpha = 0.09f)
    }
    val fg = when (tone) {
        GlassTone.GOLD, GlassTone.MINT -> Color.Black
        GlassTone.RED -> Color.White
        else -> Color.White
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, if (solid) bg else p.stroke, shape)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

/** Obsidian radial backdrop used behind sheets and dialogs. */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier) {
    val p = LocalGlassPalette.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(p.glass3, p.bg, Color.Black),
                    radius = 1400f
                )
            )
    )
}
