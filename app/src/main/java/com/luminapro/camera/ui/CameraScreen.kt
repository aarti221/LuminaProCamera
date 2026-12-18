package com.luminapro.camera.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.luminapro.camera.gpu.ProGpuViewfinderView
import com.luminapro.camera.model.*
import com.luminapro.camera.ui.theme.*
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    onOpenGallery: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var gpuViewRef by remember { mutableStateOf<ProGpuViewfinderView?>(null) }
    var rollDegrees by remember { mutableFloatStateOf(0f) }
    val rollDegreesRef = remember { mutableFloatStateOf(0f) }

    val reticleScale = remember { Animatable(1f) }
    val fe = state.focusExposure
    val gpuConfig = remember(
        state.colorProfile,
        state.liveLutPreviewEnabled,
        state.mode,
        state.videoDynamicRange,
        state.logToRec709Assist,
        state.focusPeakingEnabled,
        state.peakingColor,
        state.zebrasEnabled,
        state.showHistogram,
        state.lowLightBoostEnabled,
        fe.isLowLightBoostActive,
        fe.liveIso
    ) {
        state.toGpuPreviewConfig()
    }

    LaunchedEffect(gpuViewRef, gpuConfig) {
        gpuViewRef?.updatePreviewConfig(gpuConfig)
    }

    LaunchedEffect(gpuViewRef, state.isProcessing, state.aiCompositionEnabled, state.mode, state.lockedPersonId) {
        val needsAiFrames = !state.isProcessing &&
            (state.mode == CaptureMode.CINEMATIC_VIDEO || state.aiCompositionEnabled || state.lockedPersonId != null)
        gpuViewRef?.setAnalysisEnabled(needsAiFrames)
    }

    // NOTE: gpuViewRef must NOT be a DisposableEffect key. It flips null -> view when the
    // AndroidView factory runs; keying on it would fire onDispose on the brand-new view,
    // closing the camera and releasing its SurfaceTexture ("Surface was abandoned").
    // Reading the delegated state inside the callbacks already yields the latest view.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> gpuViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> gpuViewRef?.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            gpuViewRef?.onPause()
            viewModel.onSurfaceDestroyed()
            gpuViewRef?.releaseRenderer()
        }
    }

    LaunchedEffect(fe.interactionId, fe.isAeAfLocked) {
        if (fe.isVisible) {
            reticleScale.snapTo(if (fe.isAeAfLocked) 1.48f else 1.28f)
            reticleScale.animateTo(
                targetValue = 1.0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            )
            if (fe.isAeAfLocked) {
                reticleScale.animateTo(1.14f, animationSpec = spring(stiffness = Spring.StiffnessMedium))
                reticleScale.animateTo(1.0f, animationSpec = spring(stiffness = Spring.StiffnessMedium))
            }
        }
    }

    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val ax = event.values[0]
                val ay = event.values[1]
                val angle = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
                val smoothed = rollDegrees * 0.8f + angle * 0.2f
                rollDegrees = smoothed
                rollDegreesRef.floatValue = smoothed
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downPos = down.position
                        val downTimeMs = System.currentTimeMillis()
                        val viewW = size.width.toFloat().coerceAtLeast(1f)
                        val viewH = size.height.toFloat().coerceAtLeast(1f)
                        val startNx = (downPos.x / viewW).coerceIn(0.03f, 0.97f)
                        val startNy = (downPos.y / viewH).coerceIn(0.05f, 0.95f)

                        var longPressTriggered = false
                        var isDraggingEv = false
                        var prevY = downPos.y
                        val touchSlopPx = 18f
                        val longPressThresholdMs = 430L

                        while (true) {
                            val event = withTimeoutOrNull(45L) { awaitPointerEvent() }
                            val now = System.currentTimeMillis()

                            if (event == null) {
                                if (!longPressTriggered && !isDraggingEv && (now - downTimeMs) >= longPressThresholdMs) {
                                    longPressTriggered = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    viewModel.onLongPressAeAfLock(startNx, startNy)
                                }
                                continue
                            }

                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (isDraggingEv) {
                                    viewModel.onExposureSwipeEnd()
                                } else if (!longPressTriggered) {
                                    viewModel.onTapToFocus(startNx, startNy)
                                }
                                break
                            }

                            val curPos = change.position
                            val totalDx = curPos.x - downPos.x
                            val totalDy = curPos.y - downPos.y
                            val totalDist = hypot(totalDx, totalDy)

                            if (!isDraggingEv) {
                                if (abs(totalDy) > touchSlopPx && abs(totalDy) >= abs(totalDx) * 0.85f) {
                                    isDraggingEv = true
                                    prevY = curPos.y
                                    val deltaNorm = totalDy / viewH
                                    viewModel.onExposureSwipeDelta(deltaNorm, startNx, startNy)
                                    change.consume()
                                } else if (!longPressTriggered && totalDist <= touchSlopPx && (now - downTimeMs) >= longPressThresholdMs) {
                                    longPressTriggered = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    viewModel.onLongPressAeAfLock(startNx, startNy)
                                }
                            } else {
                                val stepDy = curPos.y - prevY
                                if (abs(stepDy) > 0.5f) {
                                    prevY = curPos.y
                                    viewModel.onExposureSwipeDelta(stepDy / viewH, startNx, startNy)
                                    change.consume()
                                }
                            }
                        }
                    }
                }
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    ProGpuViewfinderView(ctx).apply {
                        renderer.onSurfaceTextureReady = { st ->
                            viewModel.onSurfaceAvailable(st, onGeometryReady = { previewSize, sensorOri ->
                                updateStreamGeometry(previewSize, sensorOri)
                            })
                        }
                        renderer.onHistogramReady = { hist ->
                            viewModel.onLiveHistogramUpdated(hist)
                        }
                        renderer.onAnalysisFrameReady = { bmp ->
                            viewModel.analyzeLivePreviewFrame(bmp, rollDegreesRef.floatValue)
                        }
                        updatePreviewConfig(gpuConfig)
                        gpuViewRef = this
                    }
                }
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                if (state.showGrid) {
                    val gridColor = Color.White.copy(alpha = 0.22f)
                    drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.5f)
                    drawLine(gridColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = 1.5f)
                    drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.5f)
                    drawLine(gridColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = 1.5f)

                    val isLevel = abs(rollDegrees) < 2.5f
                    val lvlColor = if (isLevel) MintOptimal else AppleGold.copy(alpha = 0.8f)
                    val cx = w / 2f
                    val cy = h / 2f
                    drawLine(lvlColor, Offset(cx - 55f, cy), Offset(cx + 55f, cy), strokeWidth = 3f)
                }

                state.trackedPeople.forEach { person ->
                    val rect = person.normalizedBox
                    val boxColor = if (person.isLocked) AppleGold else Color.White.copy(alpha = 0.6f)
                    val strokeW = if (person.isLocked) 5f else 2.5f
                    drawRect(
                        color = boxColor,
                        topLeft = Offset(rect.left * w, rect.top * h),
                        size = Size(rect.width() * w, rect.height() * h),
                        style = Stroke(width = strokeW)
                    )
                }

                if (fe.isVisible) {
                    val cx = fe.normalizedX * w
                    val cy = fe.normalizedY * h
                    val boxSize = 148f * reticleScale.value
                    val half = boxSize / 2f

                    val reticleColor = when {
                        fe.isAeAfLocked -> AppleGold
                        fe.focusStatus == FocusStatus.FOCUSED -> AppleGold
                        fe.focusStatus == FocusStatus.FAILED -> LeicaRed
                        else -> AppleGold.copy(alpha = 0.9f)
                    }

                    if (fe.isAeAfLocked) {
                        val outerPad = 14f
                        drawRect(
                            color = AppleGold.copy(alpha = 0.55f),
                            topLeft = Offset(cx - half - outerPad, cy - half - outerPad),
                            size = Size(boxSize + outerPad * 2f, boxSize + outerPad * 2f),
                            style = Stroke(width = 2.5f)
                        )
                    }

                    drawRect(
                        color = reticleColor,
                        topLeft = Offset(cx - half, cy - half),
                        size = Size(boxSize, boxSize),
                        style = Stroke(width = if (fe.isAeAfLocked) 4f else 3f)
                    )

                    val tickLen = 14f
                    drawLine(reticleColor, Offset(cx, cy - half), Offset(cx, cy - half + tickLen), strokeWidth = 3f)
                    drawLine(reticleColor, Offset(cx, cy + half), Offset(cx, cy + half - tickLen), strokeWidth = 3f)
                    drawLine(reticleColor, Offset(cx - half, cy), Offset(cx - half + tickLen, cy), strokeWidth = 3f)
                    drawLine(reticleColor, Offset(cx + half, cy), Offset(cx + half - tickLen, cy), strokeWidth = 3f)

                    if (fe.isAeAfLocked) {
                        drawCircle(color = AppleGold, radius = 5f, center = Offset(cx, cy))
                    }

                    val placeOnLeft = (cx + half + 90f) > w
                    val sliderX = if (placeOnLeft) cx - half - 46f else cx + half + 46f
                    val trackHalfH = 128f
                    val trackTop = (cy - trackHalfH).coerceIn(110f, h - 260f)
                    val trackBottom = (trackTop + trackHalfH * 2f).coerceAtMost(h - 140f)
                    val sunY = trackBottom - fe.evNormalized * (trackBottom - trackTop)

                    val railAlpha = if (fe.isDraggingExposure || fe.evIndex != 0) 0.92f else 0.42f
                    val sunRadius = 15f
                    val gap = sunRadius + 14f

                    if (sunY - gap > trackTop) {
                        drawLine(
                            color = AppleGold.copy(alpha = railAlpha),
                            start = Offset(sliderX, trackTop),
                            end = Offset(sliderX, sunY - gap),
                            strokeWidth = 3f,
                            cap = StrokeCap.Round
                        )
                    }
                    if (sunY + gap < trackBottom) {
                        drawLine(
                            color = AppleGold.copy(alpha = railAlpha),
                            start = Offset(sliderX, sunY + gap),
                            end = Offset(sliderX, trackBottom),
                            strokeWidth = 3f,
                            cap = StrokeCap.Round
                        )
                    }

                    drawExposureSunIcon(
                        center = Offset(sliderX, sunY),
                        radius = sunRadius,
                        color = AppleGold
                    )
                }
            }

            if (fe.isVisible && (fe.isDraggingExposure || fe.evIndex != 0 || fe.isAeAfLocked)) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 156.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xCC0D1017))
                        .border(1.dp, AppleGold.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    val evText = String.format("%+.1f EV", fe.evStops)
                    val prefix = if (fe.isAeAfLocked) "AE/AF LOCK • " else ""
                    Text(
                        text = "$prefix$evText",
                        color = AppleGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(GlassSurface)
                    .border(1.dp, SubtleBorder, RoundedCornerShape(24.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { viewModel.cycleFlash() }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = when (state.flash) {
                            FlashSetting.OFF -> Icons.Rounded.FlashOff
                            FlashSetting.AUTO -> Icons.Rounded.FlashAuto
                            FlashSetting.ON -> Icons.Rounded.FlashOn
                        },
                        contentDescription = "Flash",
                        tint = if (state.flash == FlashSetting.ON) AppleGold else Color.White
                    )
                }

                PillToggle(
                    label = state.outputFormat.label,
                    active = state.outputFormat != OutputFormat.JPEG,
                    accent = AppleGold,
                    onClick = { viewModel.cycleOutputFormat() }
                )

                PillToggle(
                    label = if (state.useMaxSensorArea) "MAX ${state.capabilities.maxSensorMegapixels.toInt()}MP" else "STD",
                    active = state.useMaxSensorArea,
                    accent = LeicaRed,
                    onClick = { viewModel.toggleMaxSensorArea() }
                )

                PillToggle(
                    label = "AI COMP",
                    active = state.aiCompositionEnabled,
                    accent = MintOptimal,
                    onClick = { viewModel.toggleAiComposition() }
                )

                IconButton(onClick = { viewModel.toggleGrid() }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Rounded.GridOn,
                        contentDescription = "Grid",
                        tint = if (state.showGrid) AppleGold else Color.White.copy(alpha = 0.55f)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (fe.isAeAfLocked) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(AppleGold)
                            .clickable { viewModel.unlockAeAfLock() }
                            .padding(horizontal = 11.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "AE/AF LOCK  ✕",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }

                if (state.mode == CaptureMode.NIGHT || fe.isLowLightBoostActive) {
                    val hwLlb = fe.isLowLightBoostActive
                    PillToggle(
                        label = if (hwLlb) "☾ HW NIGHT BOOST" else if (state.lowLightBoostEnabled) "☾ GPU NIGHT BOOST" else "☾ BOOST OFF",
                        active = state.lowLightBoostEnabled || hwLlb,
                        accent = AppleGold,
                        onClick = { viewModel.toggleLowLightBoost() }
                    )
                }

                PillToggle(
                    label = state.colorProfile.label,
                    active = state.liveLutPreviewEnabled && state.colorProfile != ColorProfile.APPLE_NATURAL,
                    accent = LeicaRed,
                    onClick = { viewModel.cycleColorProfile() }
                )

                PillToggle(
                    label = if (state.focusPeakingEnabled) "PEAK ${state.peakingColor.label.uppercase()}" else "PEAK",
                    active = state.focusPeakingEnabled,
                    accent = Color(state.peakingColor.r, state.peakingColor.g, state.peakingColor.b),
                    onClick = {
                        if (!state.focusPeakingEnabled) {
                            viewModel.toggleFocusPeaking()
                        } else if (state.peakingColor == PeakingColor.CYAN) {
                            viewModel.toggleFocusPeaking()
                        } else {
                            viewModel.cyclePeakingColor()
                        }
                    }
                )

                PillToggle(
                    label = "ZEBRA",
                    active = state.zebrasEnabled,
                    accent = LeicaRed,
                    onClick = { viewModel.toggleZebras() }
                )

                PillToggle(
                    label = "HIST",
                    active = state.showHistogram,
                    accent = AppleGold,
                    onClick = { viewModel.toggleHistogram() }
                )

                val isoLabel = fe.liveIso?.let { "ISO $it" } ?: "ISO --"
                val shutterLabel = fe.liveExposureNs?.let { ns ->
                    val denom = (1_000_000_000.0 / ns.coerceAtLeast(1L)).toInt()
                    if (denom >= 1) "1/${denom}s" else String.format("%.1fs", ns / 1e9)
                } ?: "--"
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassSurface)
                        .border(1.dp, SubtleBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    val focalLabel = fe.activeFocalLength35mm?.let { "${it}mm" } ?: "${state.capabilities.activeLensFocal35mm}mm"
                    Text(
                        text = "$focalLabel • $isoLabel • $shutterLabel • ${String.format("%+.1fEV", fe.evStops)}",
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (state.lockedPersonId != null) {
                    PillToggle(
                        label = "PERSON LOCK ✕",
                        active = true,
                        accent = AppleGold,
                        onClick = { viewModel.clearPersonLock() }
                    )
                }

                if (state.aiCompositionEnabled) {
                    val comp = state.composition
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (comp.isOptimal) MintOptimal.copy(alpha = 0.25f) else GlassSurface)
                            .border(1.dp, if (comp.isOptimal) MintOptimal else SubtleBorder, RoundedCornerShape(16.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "AI ${comp.score}% • ${comp.hint}",
                            color = if (comp.isOptimal) MintOptimal else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (state.isRecordingVideo) {
                    val mins = state.recordingElapsedSec / 60
                    val secs = state.recordingElapsedSec % 60
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(LeicaRed)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = String.format("REC %02d:%02d • %s%d %s • %dM", mins, secs, state.videoResolution.label, state.videoFps, state.videoDynamicRange.label, state.videoBitrateMbps),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (state.showHistogram) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    LiveRgbHistogramCard(
                        histogram = state.histogram,
                        onClick = { viewModel.toggleHistogram() }
                    )
                }
            }
        }

        if (state.isProcessing) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xE60D0F15))
                    .border(1.dp, AppleGold.copy(alpha = 0.5f), RoundedCornerShape(22.dp))
                    .padding(20.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(color = AppleGold, strokeWidth = 3.dp)
                    Text(
                        text = state.processingTitle,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (state.processingSubtitle.isNotEmpty()) {
                        Text(
                            text = state.processingSubtitle,
                            color = AppleGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    LinearProgressIndicator(
                        progress = { state.processingProgress },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                        color = LeicaRed,
                        trackColor = Color.White.copy(alpha = 0.15f)
                    )
                }
            }
        }

        state.statusToast?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 118.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xDD11141C))
                    .border(1.dp, AppleGold.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(text = msg, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xCC07080B))
                .navigationBarsPadding()
                .padding(top = 8.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (state.mode) {
                CaptureMode.NIGHT -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val llbStatus = when {
                            fe.isLowLightBoostActive -> "HARDWARE LOW-LIGHT BOOST ACTIVE"
                            state.lowLightBoostEnabled -> "NIGHT TEMPORAL STACK • HOLD STEADY"
                            else -> "LOW-LIGHT BOOST OFF"
                        }
                        Text(
                            text = llbStatus,
                            color = AppleGold.copy(alpha = 0.92f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            NightProfile.entries.forEach { prof ->
                                PillToggle(
                                    label = prof.label,
                                    active = state.nightProfile == prof,
                                    accent = AppleGold,
                                    onClick = { viewModel.setNightProfile(prof) }
                                )
                            }
                            if (state.capabilities.supportsUltraHdrGainmap) {
                                PillToggle(
                                    label = if (state.ultraHdrEnabled) "ULTRA HDR" else "SDR",
                                    active = state.ultraHdrEnabled,
                                    accent = MintOptimal,
                                    onClick = { viewModel.toggleUltraHdr() }
                                )
                            }
                        }
                    }
                }
                CaptureMode.SUPER_RES_8K -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val caps = state.capabilities
                        val sensorInfo = if (state.useMaxSensorArea) {
                            "FULL SENSOR ${String.format("%.0f", caps.maxSensorMegapixels)}MP (${caps.maxSensorWidth}×${caps.maxSensorHeight})"
                        } else {
                            "STD SENSOR ${String.format("%.0f", caps.standardMegapixels)}MP → SUPER-RES"
                        }
                        Text(
                            text = sensorInfo,
                            color = AppleGold.copy(alpha = 0.9f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PillToggle(
                                label = if (state.hdrBracketingEnabled) "HDR ±2EV" else "HDR OFF",
                                active = state.hdrBracketingEnabled,
                                accent = MintOptimal,
                                onClick = { viewModel.toggleHdrBracketing() }
                            )
                            if (state.capabilities.supportsUltraHdrGainmap && state.hdrBracketingEnabled) {
                                PillToggle(
                                    label = if (state.ultraHdrEnabled) "ULTRA HDR" else "SDR",
                                    active = state.ultraHdrEnabled,
                                    accent = AppleGold,
                                    onClick = { viewModel.toggleUltraHdr() }
                                )
                            }
                            listOf(8, 12, 20).forEach { count ->
                                PillToggle(
                                    label = "${count}F",
                                    active = state.superResFrameCount == count,
                                    accent = AppleGold,
                                    onClick = { viewModel.setSuperResFrames(count) }
                                )
                            }
                        }
                    }
                }
                CaptureMode.PORTRAIT_8F -> {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PillToggle(
                                label = state.portraitBokehStyle.label,
                                active = true,
                                accent = LeicaRed,
                                onClick = { viewModel.cyclePortraitBokehStyle() }
                            )
                            val focusHint = if (state.capabilities.supportsFocusDistanceControl) {
                                "4 DETAIL + 4 OPTICAL DEPTH SWEEP"
                            } else {
                                "8F RGB HAIR-STRAND MATTE"
                            }
                            Text(
                                text = focusHint,
                                color = MintOptimal.copy(alpha = 0.9f),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "f/${String.format("%.1f", state.portraitFStop)}",
                                color = AppleGold,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Slider(
                                value = state.portraitFStop,
                                onValueChange = { viewModel.setPortraitFStop(it) },
                                valueRange = 1.4f..16.0f,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                            )
                            Text("BOKEH", color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp)
                        }
                    }
                }
                CaptureMode.CINEMATIC_VIDEO -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PillToggle(
                                label = state.videoResolution.label,
                                active = state.videoResolution == VideoResolution.UHD_4K,
                                accent = AppleGold,
                                onClick = { viewModel.toggleVideoResolution() }
                            )
                            PillToggle(
                                label = "${state.videoFps}FPS",
                                active = state.videoFps == 60,
                                accent = MintOptimal,
                                onClick = { viewModel.toggleVideoFps() }
                            )
                            PillToggle(
                                label = state.videoDynamicRange.label,
                                active = state.videoDynamicRange != VideoDynamicRange.SDR,
                                accent = if (state.videoDynamicRange == VideoDynamicRange.HLG10) MintOptimal else AppleGold,
                                onClick = { viewModel.cycleVideoDynamicRange() }
                            )
                            if (state.videoDynamicRange == VideoDynamicRange.LOG) {
                                PillToggle(
                                    label = if (state.logToRec709Assist) "709 VIEW" else "FLAT LOG",
                                    active = state.logToRec709Assist,
                                    accent = MintOptimal,
                                    onClick = { viewModel.toggleLogToRec709Assist() }
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("BITRATE:", color = Color.White.copy(alpha = 0.65f), fontSize = 10.sp)
                            listOf(35, 80, 150, 200).forEach { mbps ->
                                PillToggle(
                                    label = "${mbps}M",
                                    active = state.videoBitrateMbps == mbps,
                                    accent = LeicaRed,
                                    onClick = { viewModel.setVideoBitrate(mbps) }
                                )
                            }
                        }
                    }
                }
                else -> {}
            }

            AnimatedVisibility(visible = state.showProDrawer || state.mode == CaptureMode.PRO) {
                ProManualControlsBar(
                    params = state.manualParams,
                    caps = state.capabilities,
                    onSelectExposureMode = { viewModel.setExposurePriorityMode(it) },
                    onUpdate = { viewModel.updateManualParams(it) }
                )
            }

            // Part 6: Multi-Lens Optical Selector (Switches real UW / Main / Tele sensors!)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0x9914171F))
                    .border(1.dp, SubtleBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val lenses = state.capabilities.availableLenses
                if (lenses.isNotEmpty()) {
                    lenses.forEach { lens ->
                        val selected = (state.selectedLensId == lens.id) ||
                            (state.selectedLensId == null && abs(state.zoomRatio - lens.zoomRatio) < 0.25f)
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .widthIn(min = 38.dp)
                                .clip(RoundedCornerShape(17.dp))
                                .background(if (selected) AppleGold else Color.Transparent)
                                .clickable { viewModel.selectLens(lens) }
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (selected) "${lens.label}•${lens.focalLength35mm}mm" else lens.label,
                                color = if (selected) Color.Black else Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else {
                    listOf(1.0f, 2.0f).forEach { z ->
                        val selected = abs(state.zoomRatio - z) < 0.25f
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (selected) AppleGold else Color.Transparent)
                                .clickable { viewModel.setZoom(z) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${z.toInt()}x",
                                color = if (selected) Color.Black else Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally)
            ) {
                CaptureMode.entries.forEach { mode ->
                    val active = state.mode == mode
                    Text(
                        text = mode.label,
                        color = if (active) AppleGold else Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.ExtraBold else FontWeight.Medium,
                        modifier = Modifier
                            .clickable { viewModel.setMode(mode) }
                            .padding(vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassSurface)
                        .border(1.5.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .clickable { onOpenGallery() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Gallery", tint = Color.White)
                }

                val isVideo = state.mode == CaptureMode.CINEMATIC_VIDEO
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .border(
                            width = 4.dp,
                            color = when {
                                isVideo || state.mode == CaptureMode.SUPER_RES_8K -> LeicaRed
                                state.mode == CaptureMode.NIGHT -> AppleGold
                                else -> Color.White
                            },
                            shape = CircleShape
                        )
                        .padding(6.dp)
                        .clip(if (state.isRecordingVideo) RoundedCornerShape(14.dp) else CircleShape)
                        .background(if (isVideo) LeicaRed else Color.White)
                        .clickable(enabled = !state.isProcessing) { viewModel.onShutterPressed() },
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isRecordingVideo) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = Color.White, modifier = Modifier.size(30.dp))
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(
                        onClick = { viewModel.toggleProDrawer() },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (state.showProDrawer) AppleGold else GlassSurface)
                    ) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = "Pro Controls",
                            tint = if (state.showProDrawer) Color.Black else Color.White
                        )
                    }
                    IconButton(
                        onClick = { viewModel.toggleCameraFacing() },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(GlassSurface)
                    ) {
                        Icon(Icons.Rounded.Cameraswitch, contentDescription = "Switch Lens", tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveRgbHistogramCard(
    histogram: HistogramData,
    onClick: () -> Unit
) {
    val highClip = histogram.highlightClipPercent > 2.5f
    val lowCrush = histogram.shadowCrushPercent > 8.0f

    Column(
        modifier = Modifier
            .width(126.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xA80B0D13))
            .border(1.dp, SubtleBorder, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (lowCrush) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.25f))
                )
                Text("RGB", color = Color.White.copy(alpha = 0.7f), fontSize = 8.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (highClip) {
                    Text("CLIP", color = LeicaRed, fontSize = 8.sp, fontWeight = FontWeight.ExtraBold)
                }
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (highClip) LeicaRed else Color.White.copy(alpha = 0.25f))
                )
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
        ) {
            val w = size.width
            val h = size.height

            val guide = Color.White.copy(alpha = 0.10f)
            drawLine(guide, Offset(w * 0.25f, 0f), Offset(w * 0.25f, h), strokeWidth = 1f)
            drawLine(guide, Offset(w * 0.50f, 0f), Offset(w * 0.50f, h), strokeWidth = 1f)
            drawLine(guide, Offset(w * 0.75f, 0f), Offset(w * 0.75f, h), strokeWidth = 1f)

            fun drawChannelCurve(bins: FloatArray, fillColor: Color, strokeColor: Color) {
                if (bins.size < 2) return
                val stepX = w / (bins.size - 1).toFloat()
                val fillPath = Path().apply {
                    moveTo(0f, h)
                    for (i in bins.indices) {
                        lineTo(i * stepX, h - bins[i].coerceIn(0f, 1f) * h)
                    }
                    lineTo(w, h)
                    close()
                }
                val strokePath = Path().apply {
                    for (i in bins.indices) {
                        val px = i * stepX
                        val py = h - bins[i].coerceIn(0f, 1f) * h
                        if (i == 0) moveTo(px, py) else lineTo(px, py)
                    }
                }
                drawPath(fillPath, color = fillColor)
                drawPath(strokePath, color = strokeColor, style = Stroke(width = 1.4f))
            }

            drawChannelCurve(histogram.blue, Color(0x383B82F6), Color(0xCC60A5FA))
            drawChannelCurve(histogram.green, Color(0x3822C55E), Color(0xCC4ADE80))
            drawChannelCurve(histogram.red, Color(0x38EF4444), Color(0xCCF87171))
            drawChannelCurve(histogram.luma, Color(0x28FFFFFF), Color(0xE6FFFFFF))
        }
    }
}

private fun DrawScope.drawExposureSunIcon(center: Offset, radius: Float, color: Color) {
    drawCircle(color = color, radius = radius * 0.48f, center = center)
    val innerR = radius * 0.70f
    val outerR = radius * 1.15f
    for (i in 0 until 8) {
        val angleRad = Math.toRadians((i * 45).toDouble())
        val cosA = cos(angleRad).toFloat()
        val sinA = sin(angleRad).toFloat()
        drawLine(
            color = color,
            start = Offset(center.x + cosA * innerR, center.y + sinA * innerR),
            end = Offset(center.x + cosA * outerR, center.y + sinA * outerR),
            strokeWidth = 3f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun PillToggle(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
            .border(1.dp, if (active) accent else Color.White.copy(alpha = 0.2f), RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (active) accent else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

private val PRO_SHUTTER_PRESETS_NS = longArrayOf(
    250_000L,      // 1/4000s
    500_000L,      // 1/2000s
    1_000_000L,    // 1/1000s
    2_000_000L,    // 1/500s
    4_000_000L,    // 1/250s
    8_000_000L,    // 1/125s
    16_666_666L,   // 1/60s
    33_333_333L,   // 1/30s
    66_666_666L,   // 1/15s
    125_000_000L,  // 1/8s
    250_000_000L,  // 1/4s
    500_000_000L   // 1/2s
)

private fun formatShutterNs(ns: Long): String {
    if (ns >= 450_000_000L) return String.format("%.1fs", ns / 1_000_000_000.0)
    val denom = (1_000_000_000.0 / ns.coerceAtLeast(1L)).toInt().coerceAtLeast(1)
    return "1/${denom}s"
}

@Composable
private fun ProManualControlsBar(
    params: ProManualParams,
    caps: HardwareCapabilities,
    onSelectExposureMode: (ExposurePriorityMode) -> Unit,
    onUpdate: (ProManualParams) -> Unit
) {
    val safeMinEv = caps.evMin.toFloat()
    val safeMaxEv = max(caps.evMin + 1, caps.evMax).toFloat()
    val maxDiopter = max(1.0f, caps.minFocusDistanceDiopters)
    val isoMinF = caps.isoRangeMin.toFloat()
    val isoMaxF = max(caps.isoRangeMin + 50, minOf(caps.isoRangeMax, 6400)).toFloat()

    // Find nearest shutter preset index
    val shutterIndex = PRO_SHUTTER_PRESETS_NS.indices.minByOrNull { idx ->
        abs(PRO_SHUTTER_PRESETS_NS[idx] - params.shutterSpeedNs)
    } ?: 6

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xDD13161E))
            .border(1.dp, SubtleBorder, RoundedCornerShape(16.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        // Hybrid Exposure Priority Mode Selector: AUTO | S (Shutter Priority) | ISO (ISO Priority) | M (Manual) | AF/MF | AWB/WB
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExposurePriorityMode.entries.forEach { expMode ->
                val enabled = (expMode == ExposurePriorityMode.AUTO) || caps.supportsManualExposureBracket
                if (enabled) {
                    PillToggle(
                        label = expMode.shortLabel,
                        active = params.exposureMode == expMode,
                        accent = AppleGold,
                        onClick = { onSelectExposureMode(expMode) }
                    )
                }
            }
            if (caps.supportsFocusDistanceControl) {
                val isMf = params.manualFocusDistance != null
                PillToggle(
                    label = if (isMf) "MF" else "AF",
                    active = isMf,
                    accent = MintOptimal,
                    onClick = {
                        onUpdate(
                            params.copy(
                                manualFocusDistance = if (isMf) null else (maxDiopter * 0.25f)
                            )
                        )
                    }
                )
            }
            PillToggle(
                label = if (params.manualWhiteBalance || params.exposureMode == ExposurePriorityMode.MANUAL) "${params.whiteBalanceKelvin}K" else "AWB",
                active = params.manualWhiteBalance || params.exposureMode == ExposurePriorityMode.MANUAL,
                accent = LeicaRed,
                onClick = { onUpdate(params.copy(manualWhiteBalance = !params.manualWhiteBalance)) }
            )
        }

        // Manual Focus Pull Slider
        if (caps.supportsFocusDistanceControl && params.manualFocusDistance != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("MF", color = MintOptimal, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp))
                Slider(
                    value = params.manualFocusDistance.coerceIn(0f, maxDiopter),
                    onValueChange = { onUpdate(params.copy(manualFocusDistance = it)) },
                    valueRange = 0f..maxDiopter,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = MintOptimal, activeTrackColor = MintOptimal)
                )
                val distLabel = if (params.manualFocusDistance < 0.12f) "∞" else String.format("%.1fD", params.manualFocusDistance)
                Text(distLabel, color = MintOptimal, fontSize = 10.sp, modifier = Modifier.width(44.dp))
            }
        }

        // Shutter Speed Slider (Locked in S & M modes!)
        if (params.exposureMode == ExposurePriorityMode.SHUTTER_PRIORITY ||
            params.exposureMode == ExposurePriorityMode.MANUAL
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("S", color = AppleGold, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp))
                Slider(
                    value = shutterIndex.toFloat(),
                    onValueChange = { idx ->
                        val pickedNs = PRO_SHUTTER_PRESETS_NS[idx.toInt().coerceIn(0, PRO_SHUTTER_PRESETS_NS.lastIndex)]
                            .coerceIn(caps.exposureRangeNsMin, caps.exposureRangeNsMax)
                        onUpdate(params.copy(shutterSpeedNs = pickedNs))
                    },
                    valueRange = 0f..PRO_SHUTTER_PRESETS_NS.lastIndex.toFloat(),
                    steps = PRO_SHUTTER_PRESETS_NS.size - 2,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                )
                Text(formatShutterNs(params.shutterSpeedNs), color = AppleGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
            }
        }

        // ISO Slider (Locked in ISO & M modes!)
        if (params.exposureMode == ExposurePriorityMode.ISO_PRIORITY ||
            params.exposureMode == ExposurePriorityMode.MANUAL
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("ISO", color = AppleGold, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp))
                Slider(
                    value = params.iso.toFloat().coerceIn(isoMinF, isoMaxF),
                    onValueChange = { onUpdate(params.copy(iso = it.toInt())) },
                    valueRange = isoMinF..isoMaxF,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                )
                Text("${params.iso}", color = AppleGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
            }
        }

        // EV Compensation Slider (Available in AUTO, S, and ISO hybrid modes!)
        if (params.exposureMode != ExposurePriorityMode.MANUAL) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("EV", color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp, modifier = Modifier.width(34.dp))
                Slider(
                    value = params.evCompensation.toFloat().coerceIn(safeMinEv, safeMaxEv),
                    onValueChange = { onUpdate(params.copy(evCompensation = it.toInt())) },
                    valueRange = safeMinEv..safeMaxEv,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                )
                val evTxt = String.format("%+.1f", params.evCompensation * caps.evStep)
                Text(evTxt, color = Color.White, fontSize = 10.sp, modifier = Modifier.width(44.dp))
            }
        }

        // White Balance Kelvin Slider
        if (params.manualWhiteBalance || params.exposureMode == ExposurePriorityMode.MANUAL) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("WB", color = LeicaRed, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp))
                Slider(
                    value = params.whiteBalanceKelvin.toFloat(),
                    onValueChange = { onUpdate(params.copy(whiteBalanceKelvin = it.toInt(), manualWhiteBalance = true)) },
                    valueRange = 2800f..8500f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = LeicaRed, activeTrackColor = LeicaRed)
                )
                Text("${params.whiteBalanceKelvin}K", color = LeicaRed, fontSize = 10.sp, modifier = Modifier.width(44.dp))
            }
        }
    }
}
