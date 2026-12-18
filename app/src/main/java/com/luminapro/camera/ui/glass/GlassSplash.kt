package com.luminapro.camera.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/**
 * Prototype splash: rotating aperture over an obsidian radial, letterspaced
 * wordmark, calibration readout and a gold load bar. Tapping skips once the
 * intro has begun.
 */
@Composable
fun GlassSplashOverlay(
    replayKey: Int,
    onApertureOpening: () -> Unit,
    onAnimationFinished: () -> Unit
) {
    val palette = LocalGlassPalette.current
    val progress = remember(replayKey) { Animatable(0f) }
    val rotation = remember(replayKey) { Animatable(0f) }
    var canSkip by remember(replayKey) { mutableStateOf(false) }
    var finished by remember(replayKey) { mutableStateOf(false) }

    fun finish() {
        if (finished) return
        finished = true
        onApertureOpening()
        onAnimationFinished()
    }

    LaunchedEffect(replayKey) {
        launch {
            while (true) {
                rotation.animateTo(rotation.value + 90f, tween(1750))
            }
        }
        delay(350L)
        canSkip = true
        launch {
            // Aperture begins opening around 75% of the bar.
            progress.animateTo(0.75f, tween(1650))
            onApertureOpening()
            progress.animateTo(1f, tween(650))
            finish()
        }
    }

    val calibText = when {
        progress.value < 0.25f -> "f/16 · CALIBRATING OPTICS"
        progress.value < 0.5f -> "9-BLADE IRIS · SYNCING"
        progress.value < 0.75f -> "SENSOR · WARMING UP"
        progress.value < 0.95f -> "APERTURE · OPENING"
        else -> "READY"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF121725), palette.bg, Color.Black),
                    radius = 1100f
                )
            )
            .clickable(enabled = canSkip) { finish() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            Box(modifier = Modifier.size(118.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension / 2f
                    rotate(degrees = rotation.value, pivot = center) {
                        // 9 aperture blades
                        for (i in 0 until 9) {
                            val angle = (i * 40.0) * (Math.PI / 180.0)
                            val x1 = center.x + (radius * cos(angle)).toFloat()
                            val y1 = center.y + (radius * sin(angle)).toFloat()
                            val angle2 = angle + (Math.PI * 0.72)
                            val x2 = center.x + (radius * 0.55f * cos(angle2)).toFloat()
                            val y2 = center.y + (radius * 0.55f * sin(angle2)).toFloat()
                            drawLine(
                                color = Color.White.copy(alpha = 0.85f),
                                start = Offset(x1, y1),
                                end = Offset(x2, y2),
                                strokeWidth = 2.2f
                            )
                        }
                        drawCircle(
                            color = Color.White.copy(alpha = 0.55f),
                            radius = radius * 0.92f,
                            center = center,
                            style = Stroke(width = 1.6f)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF3A4A7A), Color(0xFF0A0D16)),
                                radius = 90f
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                )
            }

            Text(
                "LUMINA",
                color = Color.White,
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 10.sp,
                textAlign = TextAlign.Center
            )
            Text(
                "PRO CAMERA",
                color = palette.gold,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 5.sp,
                textAlign = TextAlign.Center
            )
            Text(
                "COMPUTE PHOTOGRAPHY · 8K FUSION · CINEMA LOG · 16-BIT RAW",
                color = Color.White.copy(alpha = 0.45f),
                fontSize = 8.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.4.sp,
                textAlign = TextAlign.Center
            )
            Text(
                calibText,
                color = palette.cyan,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp
            )
            Box(
                modifier = Modifier
                    .width(150.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.12f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.value.coerceIn(0f, 1f))
                        .height(2.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(palette.gold)
                )
            }
        }

        Text(
            "TAP TO SKIP · LOADING OPTICS ENGINE",
            color = Color.White.copy(alpha = 0.4f),
            fontSize = 8.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.8.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 38.dp)
        )
    }
}
