package com.luminapro.camera.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared glass primitives used by every Lumina glass screen.
 * Values mirror css/base.css of the web prototype.
 */

@Composable
fun GlassMono(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 9.sp,
    color: Color = LocalGlassPalette.current.muted,
    weight: FontWeight = FontWeight.Bold,
    letterSpacing: TextUnit = 0.4.sp,
    align: TextAlign? = null,
    maxLines: Int = 1
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = size,
        fontFamily = FontFamily.Monospace,
        fontWeight = weight,
        letterSpacing = letterSpacing,
        textAlign = align,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

/** The core square control primitive (`.sq` in the prototype). */
@Composable
fun GlassSq(
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    label: String? = null,
    value: String? = null,
    active: Boolean = false,
    tone: GlassTone = GlassTone.GOLD,
    size: Dp? = 52.dp,
    radius: Dp = 15.dp,
    iconSize: Dp = 16.dp,
    showDot: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val p = LocalGlassPalette.current
    val shape = RoundedCornerShape(radius)
    val fill = if (active) p.softAccent(tone) else p.glass2
    val stroke = if (active) p.accentBorder(tone) else Color.White.copy(alpha = 0.11f)
    val content = if (active) p.accent(tone) else p.text
    Box(
        modifier = modifier
            .then(if (size != null) Modifier.size(size) else Modifier)
            .clip(shape)
            .background(fill)
            .border(1.dp, stroke, shape)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = label ?: value,
                    tint = content,
                    modifier = Modifier.size(iconSize)
                )
            }
            if (label != null) {
                Text(
                    text = label,
                    color = content.copy(alpha = if (active) 0.95f else 0.72f),
                    fontSize = 7.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (value != null) {
                Text(
                    text = value,
                    color = content.copy(alpha = 0.95f),
                    fontSize = 7.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (showDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(content)
            )
        }
    }
}

/** Pill / chip button (`.pill`). */
@Composable
fun GlassPill(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    tone: GlassTone = GlassTone.GOLD,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val p = LocalGlassPalette.current
    val shape = RoundedCornerShape(11.dp)
    val bg = if (active) p.accent(tone) else Color.White.copy(alpha = 0.07f)
    val fg = when {
        !enabled -> Color.White.copy(alpha = 0.32f)
        active -> if (tone == GlassTone.RED) Color.White else Color.Black
        else -> Color.White.copy(alpha = 0.78f)
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, if (active) bg else Color.White.copy(alpha = 0.12f), shape)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 11.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 10.sp,
            lineHeight = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.3.sp,
            maxLines = 1,
            softWrap = false
        )
    }
}

/** Small read-only telemetry chip (`.chip`). */
@Composable
fun GlassChip(
    text: String,
    modifier: Modifier = Modifier,
    tone: GlassTone = GlassTone.NEUTRAL,
    onClick: (() -> Unit)? = null
) {
    val p = LocalGlassPalette.current
    val color = if (tone == GlassTone.NEUTRAL) Color.White.copy(alpha = 0.86f) else p.accent(tone)
    val border = if (tone == GlassTone.NEUTRAL) Color.White.copy(alpha = 0.12f) else p.accent(tone).copy(alpha = 0.38f)
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (tone == GlassTone.RED) Color(0x8C280608) else Color.Black.copy(alpha = 0.46f))
            .border(1.dp, border, shape)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 7.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 8.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.3.sp,
            maxLines = 1,
            softWrap = false
        )
    }
}

/** Round icon button (`.icon-btn`). */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    tone: GlassTone = GlassTone.GOLD,
    size: Dp = 38.dp,
    iconSize: Dp = 19.dp,
    contentDescription: String? = null,
    onClick: () -> Unit
) {
    val p = LocalGlassPalette.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(if (active) p.softAccent(tone) else p.glass2)
            .border(1.dp, if (active) p.accentBorder(tone) else p.stroke, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) p.accent(tone) else Color.White,
            modifier = Modifier.size(iconSize)
        )
    }
}

/** Monospace uppercase section heading (`.sec-title` / `.ed-sec`). */
@Composable
fun GlassSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null
) {
    val p = LocalGlassPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title.uppercase(),
            color = p.gold,
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.15.sp
        )
        if (trailing != null) {
            Text(
                text = trailing,
                color = p.muted,
                fontSize = 8.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** Card container (`.card` / `.ed-card`). */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(16.dp),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    val p = LocalGlassPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.card)
            .border(1.dp, p.stroke, shape)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
        content = content
    )
}

/** Label + slider + gold output readout (`.srow`). */
@Composable
fun GlassSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    enabled: Boolean = true,
    onChange: (Float) -> Unit
) {
    val p = LocalGlassPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label.uppercase(),
            modifier = Modifier.width(88.dp),
            color = Color.White.copy(alpha = 0.78f),
            fontSize = 9.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .height(30.dp),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = p.gold,
                inactiveTrackColor = Color.White.copy(alpha = 0.17f),
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent
            )
        )
        Text(
            text = valueText,
            modifier = Modifier.width(46.dp),
            color = p.gold,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.End,
            maxLines = 1
        )
    }
}

/** 46x28 gold toggle (`.switch`). */
@Composable
fun GlassSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
    onCheckedChange: (Boolean) -> Unit
) {
    val p = LocalGlassPalette.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .size(width = 46.dp, height = 28.dp)
            .clip(shape)
            .background(if (checked) p.gold else Color.White.copy(alpha = 0.14f))
            .border(1.dp, if (checked) p.gold else p.stroke, shape)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .padding(2.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(if (checked) Color.Black else Color.White)
        )
    }
}

/** Full-width action button (`.btn`). */
@Composable
fun GlassButton(
    label: String,
    modifier: Modifier = Modifier,
    tone: GlassTone = GlassTone.GOLD,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val p = LocalGlassPalette.current
    val filled = tone != GlassTone.NEUTRAL
    val bg = when {
        !enabled -> Color.White.copy(alpha = 0.08f)
        filled -> p.accent(tone)
        else -> Color.Transparent
    }
    val fg = when {
        !enabled -> Color.White.copy(alpha = 0.35f)
        filled && tone != GlassTone.RED -> Color.Black
        else -> Color.White
    }
    val border = when {
        !enabled -> Color.White.copy(alpha = 0.12f)
        filled -> p.accent(tone)
        else -> Color.White.copy(alpha = 0.15f)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun GlassProgressBar(progress: Float, modifier: Modifier = Modifier, tone: GlassTone = GlassTone.GOLD) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color.White.copy(alpha = 0.14f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(LocalGlassPalette.current.accent(tone))
        )
    }
}

@Composable
fun GlassGrabber(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .width(38.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.25f))
    )
}

/** Horizontal scrolling pill row used by strips and the drawer. */
@Composable
fun GlassPillRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}
