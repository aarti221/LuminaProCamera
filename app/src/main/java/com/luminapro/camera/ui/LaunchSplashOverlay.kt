package com.luminapro.camera.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminapro.camera.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

private val CinemaEase = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)

@Composable
fun LaunchSplashOverlay(
    replayKey: Int,
    onApertureOpening: () -> Unit,
    onAnimationFinished: () -> Unit
) {
    // Phase 0: Anamorphic Optical Filament & Pinpoint Spark
    val filamentScaleX = remember(replayKey) { Animatable(0f) }
    val filamentAlpha = remember(replayKey) { Animatable(0f) }
    val sparkScale = remember(replayKey) { Animatable(0f) }
    val sparkAlpha = remember(replayKey) { Animatable(0f) }

    // Phase 1 & 3: 9-Blade Mechanical Iris & Focusing Barrel
    val irisAlpha = remember(replayKey) { Animatable(0f) }
    val irisScale = remember(replayKey) { Animatable(0.76f) }
    val irisOffsetY = remember(replayKey) { Animatable(0f) }
    val bladeAngle = remember(replayKey) { Animatable(0f) }
    val barrelRotation = remember(replayKey) { Animatable(-38f) }
    val sheenProgress = remember(replayKey) { Animatable(-0.6f) }
    val crosshairAlpha = remember(replayKey) { Animatable(0f) }

    // Phase 2: Signature Wordmark & Telemetry
    val wordmarkAlpha = remember(replayKey) { Animatable(0f) }
    val wordmarkOffsetY = remember(replayKey) { Animatable(18f) }
    val calibSweep = remember(replayKey) { Animatable(-0.5f) }
    val overlayAlpha = remember(replayKey) { Animatable(1f) }

    var fStopStatus by remember(replayKey) { mutableStateOf("f/16 · CALIBRATING") }
    var canTapSkip by remember(replayKey) { mutableStateOf(false) }

    LaunchedEffect(replayKey) {
        // PHASE 0 (0ms - 300ms): Obsidian Sensor Ignition
        launch { filamentAlpha.animateTo(1f, tween(140)) }
        launch { filamentScaleX.animateTo(1f, tween(220, easing = CinemaEase)) }
        delay(220)
        launch { filamentScaleX.animateTo(0.02f, tween(130, easing = FastOutSlowInEasing)) }
        launch { filamentAlpha.animateTo(0f, tween(130)) }
        launch { sparkAlpha.animateTo(1f, tween(90)) }
        launch { sparkScale.animateTo(1.75f, tween(130, easing = CinemaEase)) }
        delay(100)
        launch { sparkScale.animateTo(0f, tween(160)) }
        launch { sparkAlpha.animateTo(0f, tween(160)) }

        // PHASE 1 (320ms - 1080ms): 9-Blade Mechanical Aperture & Barrel Lock
        canTapSkip = true
        launch { irisAlpha.animateTo(1f, tween(280)) }
        launch { irisScale.animateTo(1f, tween(420, easing = CinemaEase)) }
        launch { barrelRotation.animateTo(0f, tween(520, easing = CinemaEase)) }
        delay(120)
        // First click: f/16
        launch { bladeAngle.animateTo(15f, tween(260, easing = CinemaEase)) }
        delay(220)
        // Second click: f/2.8 + Optical Glass Sheen + Crosshair Lock
        fStopStatus = "f/2.8 · OPTICS LOCKED"
        launch { bladeAngle.animateTo(34f, tween(340, easing = CinemaEase)) }
        launch { sheenProgress.animateTo(1.6f, tween(620, easing = CinemaEase)) }
        launch {
            crosshairAlpha.animateTo(0.92f, tween(120))
            delay(180)
            crosshairAlpha.animateTo(0f, tween(220))
        }

        // PHASE 2 (840ms - 1540ms): Signature Emblem Lockup + Calibration Sweep
        delay(180)
        launch { irisOffsetY.animateTo(-26f, tween(380, easing = CinemaEase)) }
        launch { wordmarkAlpha.animateTo(1f, tween(360, easing = CinemaEase)) }
        launch { wordmarkOffsetY.animateTo(0f, tween(380, easing = CinemaEase)) }
        delay(140)
        launch { calibSweep.animateTo(1.5f, tween(560, easing = CinemaEase)) }
        delay(560)

        // PHASE 3 (1540ms - 2160ms): Iris Portal Bloom into Live Viewfinder
        fStopStatus = "f/1.4 · LIVE"
        onApertureOpening()
        launch { wordmarkAlpha.animateTo(0f, tween(220)) }
        launch { bladeAngle.animateTo(72f, tween(420, easing = CinemaEase)) }
        launch { irisScale.animateTo(3.4f, tween(460, easing = CinemaEase)) }
        delay(180)
        overlayAlpha.animateTo(0f, tween(360, easing = CinemaEase))
        onAnimationFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(overlayAlpha.value)
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF0E111A), Color(0xFF030406), Color(0xFF010102))
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (canTapSkip) {
                    onApertureOpening()
                    onAnimationFinished()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Phase 0: Anamorphic Optical Filament + Pinpoint Spark
        if (filamentAlpha.value > 0.01f || sparkAlpha.value > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cy = size.height * 0.46f
                val cx = size.width * 0.5f
                if (filamentAlpha.value > 0.01f) {
                    val halfW = (size.width * 0.44f) * filamentScaleX.value
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                CyanPeak.copy(alpha = 0.85f * filamentAlpha.value),
                                AppleGold.copy(alpha = filamentAlpha.value),
                                Color.White.copy(alpha = filamentAlpha.value),
                                AppleGold.copy(alpha = filamentAlpha.value),
                                LeicaRed.copy(alpha = 0.9f * filamentAlpha.value),
                                Color.Transparent
                            ),
                            startX = cx - halfW,
                            endX = cx + halfW
                        ),
                        start = Offset(cx - halfW, cy),
                        end = Offset(cx + halfW, cy),
                        strokeWidth = 4.5f,
                        cap = StrokeCap.Round
                    )
                }
                if (sparkAlpha.value > 0.01f) {
                    val rad = 26f * sparkScale.value
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = sparkAlpha.value),
                                AppleGold.copy(alpha = 0.7f * sparkAlpha.value),
                                Color.Transparent
                            ),
                            center = Offset(cx, cy),
                            radius = rad.coerceAtLeast(1f)
                        ),
                        radius = rad,
                        center = Offset(cx, cy)
                    )
                }
            }
        }

        // Phase 1, 2 & 3: Mechanical 9-Blade Iris + Signature Wordmark Lockup
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(228.dp)
                    .graphicsLayer {
                        alpha = irisAlpha.value
                        scaleX = irisScale.value
                        scaleY = irisScale.value
                        translationY = irisOffsetY.value
                    },
                contentAlignment = Alignment.Center
            ) {
                val clipCirclePath = remember { Path() }
                val bladeReusePath = remember { Path() }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.5f
                    val outerR = size.minDimension * 0.46f
                    val innerR = size.minDimension * 0.35f

                    // Rotating Knurled Focusing Barrel & Precision Tick Marks
                    rotate(degrees = barrelRotation.value, pivot = Offset(cx, cy)) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.14f),
                            radius = outerR,
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.5f)
                        )
                        drawCircle(
                            brush = Brush.sweepGradient(
                                listOf(AppleGold.copy(alpha = 0.7f), Color.White.copy(alpha = 0.35f), LeicaRed.copy(alpha = 0.75f), AppleGold.copy(alpha = 0.7f))
                            ),
                            radius = innerR + 9f,
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.2f)
                        )
                        // 36 engraved barrel knurling ticks
                        for (t in 0 until 36) {
                            val angRad = Math.toRadians((t * 10).toDouble())
                            val isMajor = (t % 3 == 0)
                            val r0 = outerR - (if (isMajor) 14f else 8f)
                            val r1 = outerR - 2f
                            drawLine(
                                color = if (isMajor) Color.White.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.22f),
                                start = Offset(cx + cos(angRad).toFloat() * r0, cy + sin(angRad).toFloat() * r0),
                                end = Offset(cx + cos(angRad).toFloat() * r1, cy + sin(angRad).toFloat() * r1),
                                strokeWidth = if (isMajor) 2.2f else 1.2f,
                                cap = StrokeCap.Round
                            )
                        }
                    }

                    // Leica Red Alignment Dot at 12 o'clock
                    val dotCenter = Offset(cx, cy - outerR - 10f)
                    drawCircle(color = LeicaRed.copy(alpha = 0.32f), radius = 11f, center = dotCenter)
                    drawCircle(color = LeicaRed, radius = 5.5f, center = dotCenter)

                    // Clip 9-Blade Mechanical Iris inside inner optical element
                    clipCirclePath.reset()
                    clipCirclePath.addOval(Rect(cx - innerR, cy - innerR, cx + innerR, cy + innerR))
                    clipPath(clipCirclePath) {
                        // Deep optical lens dark core
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color(0xFF101522), Color(0xFF030407)),
                                center = Offset(cx, cy),
                                radius = innerR
                            ),
                            radius = innerR,
                            center = Offset(cx, cy)
                        )

                        // 9 Brushed Gunmetal Aperture Blades rotating synchronously
                        val bladeBrush = Brush.linearGradient(
                            colors = listOf(Color(0xFF343B4B), Color(0xFF161A24), Color(0xFF080A0F))
                        )
                        for (i in 0 until 9) {
                            rotate(degrees = i * 40f, pivot = Offset(cx, cy)) {
                                val pivot = Offset(cx, cy - innerR * 0.86f)
                                rotate(degrees = bladeAngle.value, pivot = pivot) {
                                    bladeReusePath.reset()
                                    bladeReusePath.moveTo(cx, cy - innerR * 0.98f)
                                    bladeReusePath.lineTo(cx + innerR * 1.10f, cy - innerR * 0.42f)
                                    bladeReusePath.lineTo(cx + innerR * 0.56f, cy + innerR * 0.20f)
                                    bladeReusePath.lineTo(cx - innerR * 0.08f, cy + innerR * 0.04f)
                                    bladeReusePath.close()
                                    drawPath(bladeReusePath, brush = bladeBrush)
                                    drawPath(
                                        bladeReusePath,
                                        color = Color.White.copy(alpha = 0.24f),
                                        style = Stroke(width = 1.4f)
                                    )
                                }
                            }
                        }

                        // Multi-Coated Lens Glass Sheen Sweep
                        val sheenX = cx + (sheenProgress.value - 0.5f) * innerR * 3.2f
                        drawLine(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    MintOptimal.copy(alpha = 0.16f),
                                    Color.White.copy(alpha = 0.34f),
                                    Color(0xFFA855F7).copy(alpha = 0.18f),
                                    Color.Transparent
                                ),
                                startX = sheenX - 70f,
                                endX = sheenX + 70f
                            ),
                            start = Offset(sheenX - 45f, cy - innerR),
                            end = Offset(sheenX + 45f, cy + innerR),
                            strokeWidth = 96f
                        )
                    }

                    // Inner Optical Rim + Gold Focus-Lock Crosshair Micro-Flash
                    drawCircle(
                        color = Color.White.copy(alpha = 0.35f),
                        radius = innerR,
                        center = Offset(cx, cy),
                        style = Stroke(width = 2.2f)
                    )
                    if (crosshairAlpha.value > 0.01f) {
                        val cCol = AppleGold.copy(alpha = crosshairAlpha.value)
                        drawLine(cCol, Offset(cx, cy - 34f), Offset(cx, cy - 16f), strokeWidth = 2.6f, cap = StrokeCap.Round)
                        drawLine(cCol, Offset(cx, cy + 16f), Offset(cx, cy + 34f), strokeWidth = 2.6f, cap = StrokeCap.Round)
                        drawLine(cCol, Offset(cx - 34f, cy), Offset(cx - 16f, cy), strokeWidth = 2.6f, cap = StrokeCap.Round)
                        drawLine(cCol, Offset(cx + 16f, cy), Offset(cx + 34f, cy), strokeWidth = 2.6f, cap = StrokeCap.Round)
                    }
                }

                // Live Aperture Status Pill
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = 10.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassDark)
                        .border(1.dp, AppleGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = fStopStatus,
                        color = AppleGold,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
            }

            // Phase 2: Signature Wordmark Lockup + Telemetry + Calibration Sweep Bar
            Column(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .graphicsLayer {
                        alpha = wordmarkAlpha.value
                        translationY = wordmarkOffsetY.value
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "LUMINA",
                        color = Color.White,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 6.sp
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Brush.horizontalGradient(listOf(LeicaRed, AppleGold)))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "PRO",
                            color = Color.Black,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.5.sp
                        )
                    }
                }

                Text(
                    text = "CAMERA2 · GLES 3.0 · ULTRA HDR · C++17 NDK",
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.8.sp
                )

                // Precision Calibration Light-Bar
                Canvas(
                    modifier = Modifier
                        .width(204.dp)
                        .height(2.5.dp)
                        .clip(RoundedCornerShape(99.dp))
                ) {
                    drawRect(color = Color.White.copy(alpha = 0.14f))
                    val barW = size.width * 0.45f
                    val startX = (calibSweep.value * size.width) - barW * 0.5f
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, AppleGold, LeicaRed, Color.Transparent),
                            startX = startX,
                            endX = startX + barW
                        )
                    )
                }
            }
        }
    }
}
