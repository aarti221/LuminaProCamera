package com.luminapro.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminapro.camera.ui.theme.*
import kotlin.math.roundToInt

/**
 * Xiaomi Leica / Blackmagic-inspired Tactile Horizontal Tick-Mark Ruler Wheel.
 * Drag horizontally left/right to scrub smoothly across any Pro parameter with
 * stepped haptic ticks and a gold center needle.
 */
@Composable
fun TactileRulerDial(
    label: String,
    valueText: String,
    normalizedValue: Float, // 0f..1f
    accentColor: Color = AppleGold,
    tickCount: Int = 40,
    onNormalizedChange: (Float) -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val currentNormState = rememberUpdatedState(normalizedValue.coerceIn(0f, 1f))
    val onChangeState = rememberUpdatedState(onNormalizedChange)
    var lastHapticTick by remember { mutableIntStateOf(-1) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label.uppercase(),
                color = MutedText,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Text(
                text = valueText,
                color = accentColor,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xAA080A0F))
                .border(1.dp, SubtleBorder, RoundedCornerShape(12.dp))
                .pointerInput(tickCount) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        val sensitivity = (size.width.toFloat() * 0.85f).coerceAtLeast(180f)
                        val next = (currentNormState.value - dragAmount / sensitivity).coerceIn(0f, 1f)
                        val tickIdx = (next * tickCount).roundToInt()
                        if (tickIdx != lastHapticTick) {
                            lastHapticTick = tickIdx
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        onChangeState.value(next)
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val centerX = w * 0.5f
                val spacing = 14f
                val activeIndexFloat = normalizedValue.coerceIn(0f, 1f) * tickCount

                for (i in 0..tickCount) {
                    val dx = (i - activeIndexFloat) * spacing
                    val x = centerX + dx
                    if (x < 6f || x > w - 6f) continue

                    val distFrac = (kotlin.math.abs(dx) / (w * 0.5f)).coerceIn(0f, 1f)
                    val fade = (1f - distFrac * distFrac).coerceIn(0.12f, 1f)
                    val isMajor = (i % 5 == 0)
                    val tickH = if (isMajor) h * 0.48f else h * 0.27f
                    val topY = (h - tickH) * 0.5f

                    drawLine(
                        color = if (isMajor) Color.White.copy(alpha = 0.88f * fade) else Color.White.copy(alpha = 0.36f * fade),
                        start = Offset(x, topY),
                        end = Offset(x, topY + tickH),
                        strokeWidth = if (isMajor) 2.4f else 1.5f,
                        cap = StrokeCap.Round
                    )
                }

                // Side edge vignette fades
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color(0xE0080A0F), Color.Transparent),
                        startX = 0f,
                        endX = 48f
                    )
                )
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color(0xE0080A0F)),
                        startX = w - 48f,
                        endX = w
                    )
                )

                // Center Precision Needle Indicator
                drawLine(
                    color = accentColor,
                    start = Offset(centerX, 4f),
                    end = Offset(centerX, h - 4f),
                    strokeWidth = 3.2f,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
