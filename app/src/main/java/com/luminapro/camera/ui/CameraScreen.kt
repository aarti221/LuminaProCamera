package com.luminapro.camera.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    hudRevealed: Boolean = true,
    onReplayLaunch: () -> Unit = {},
    onOpenGallery: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    var showPart20Settings by remember { mutableStateOf(false) }
    val galleryItems by viewModel.galleryItems.collectAsState()
    val activeCustomLutData by viewModel.activeCustomLutData.collectAsState()

    val cubePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importCubeLutFromUri(uri)
        }
    }
    val locationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) ||
            (grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
        viewModel.toggleGpsGeoTagging(hasLocationPermission = granted)
    }
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var gpuViewRef by remember { mutableStateOf<ProGpuViewfinderView?>(null) }
    var rollDegrees by remember { mutableFloatStateOf(0f) }
    val rollDegreesRef = remember { mutableFloatStateOf(0f) }
    var activeDialParam by remember { mutableStateOf(ProDialParam.SHUTTER) }

    // Live thumbnail for bottom-left Gallery button
    var latestThumb by remember { mutableStateOf<Bitmap?>(null) }
    val latestMedia = galleryItems.firstOrNull()
    LaunchedEffect(latestMedia?.uri, state.lastSavedUri) {
        val targetUri = state.lastSavedUri ?: latestMedia?.uri
        if (targetUri != null) {
            latestThumb = withContext(Dispatchers.IO) {
                if (latestMedia != null && latestMedia.uri == targetUri && latestMedia.isVideo) {
                    viewModel.mediaExport.loadVideoThumbnailCached(targetUri, targetSize = 180)
                } else {
                    viewModel.mediaExport.decodeThumbnailCached(targetUri, maxDimension = 180)
                }
            }
        }
    }

    // Staggered HUD Cascade Entrance synchronized with the 9-Blade Launch Animation
    val topHudAlpha by animateFloatAsState(
        targetValue = if (hudRevealed) 1f else 0f,
        animationSpec = tween(420),
        label = "topHudAlpha"
    )
    val topHudOffset by animateDpAsState(
        targetValue = if (hudRevealed) 0.dp else (-18).dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "topHudOffset"
    )
    val botHudAlpha by animateFloatAsState(
        targetValue = if (hudRevealed) 1f else 0f,
        animationSpec = tween(480, delayMillis = 80),
        label = "botHudAlpha"
    )
    val botHudOffset by animateDpAsState(
        targetValue = if (hudRevealed) 0.dp else 22.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "botHudOffset"
    )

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
        fe.liveIso,
        state.dslrAf.enabled,
        state.falseColorEnabled,
        state.customLutStrength,
        state.scopeMode,
        state.anamorphicMode,
        state.dualCamLayout,
        state.isDualCamStreamActive
    ) {
        state.toGpuPreviewConfig()
    }

    LaunchedEffect(gpuViewRef, gpuConfig) {
        gpuViewRef?.updatePreviewConfig(gpuConfig)
    }

    LaunchedEffect(gpuViewRef, activeCustomLutData) {
        gpuViewRef?.updateCustomLut(activeCustomLutData)
    }

    LaunchedEffect(gpuViewRef, state.isProcessing, state.aiCompositionEnabled, state.mode, state.lockedPersonId, state.dslrAf.enabled) {
        val needsAiFrames = !state.isProcessing &&
            (state.mode == CaptureMode.CINEMATIC_VIDEO || state.aiCompositionEnabled || state.lockedPersonId != null || state.dslrAf.enabled)
        gpuViewRef?.setAnalysisEnabled(needsAiFrames)
    }

    // Decouple OpenGL camera surface stream FPS from 120Hz Compose UI Choreographer
    LaunchedEffect(gpuViewRef, state.mode, state.videoFps) {
        val camHintFps = if (state.mode == CaptureMode.CINEMATIC_VIDEO && state.videoFps >= 60) 60f else 30f
        gpuViewRef?.setCameraStreamFpsHint(camHintFps)
    }

    // Crisp DSLR tactile haptic tick right when Multi-Point AF snaps to Green Lock!
    val dslrLockAnim = remember { Animatable(1f) }
    LaunchedEffect(state.burstCaptureCount) {
        if (state.isBurstCapturing && state.burstCaptureCount > 0) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    LaunchedEffect(state.dslrAf.lockPulseId) {
        if (state.dslrAf.lockPulseId > 0L) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            dslrLockAnim.snapTo(1.38f)
            dslrLockAnim.animateTo(
                targetValue = 1.0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessHigh
                )
            )
        }
    }

    // NOTE: gpuViewRef must NOT be a DisposableEffect key. It flips null -> view when the
    // AndroidView factory runs; keying on it would fire onDispose on the brand-new view,
    // closing the camera and releasing its SurfaceTexture ("Surface was abandoned").
    // Reading the delegated state inside the callbacks already yields the latest view.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    gpuViewRef?.onResume()
                    if (viewModel.uiState.value.mode == CaptureMode.CINEMATIC_VIDEO) {
                        viewModel.startAudioPreviewMeter()
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.stopAudioPreviewMeter()
                    gpuViewRef?.onPause()
                }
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
        // =====================================================================
        // 1. FULL-BLEED OPENGL ES 3.0 GPU VIEWFINDER + APPLE/XIAOMI GESTURE LAYER
        // =====================================================================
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
                                    viewModel.closeTopToolsDrawer()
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
                        renderer.onPipSurfaceTextureReady = { pipSt ->
                            viewModel.onPipSurfaceTextureAvailable(pipSt)
                        }
                        viewModel.onRequestPipSnapshot = { cb ->
                            capturePipFrameForComposite(cb)
                        }
                        renderer.onHistogramReady = { hist ->
                            viewModel.onLiveHistogramUpdated(hist)
                        }
                        renderer.onWaveformReady = { wave ->
                            viewModel.onLiveWaveformUpdated(wave)
                        }
                        renderer.onVectorscopeReady = { vec ->
                            viewModel.onLiveVectorscopeUpdated(vec)
                        }
                        renderer.onAfZoneScoresReady = { scores ->
                            viewModel.onAfZoneScoresUpdated(scores)
                        }
                        renderer.onAnalysisFrameReady = { bmp ->
                            viewModel.analyzeLivePreviewFrame(bmp, rollDegreesRef.floatValue)
                        }
                        updatePreviewConfig(gpuConfig)
                        gpuViewRef = this
                    }
                }
            )

            // Viewfinder Precision Guides: Rule-of-Thirds, Cinema Horizon Level, Person Tracker & Focus/EV Sun Reticle
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                if (state.showGrid) {
                    val gridColor = Color.White.copy(alpha = 0.19f)
                    drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.2f)
                    drawLine(gridColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = 1.2f)
                    drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.2f)
                    drawLine(gridColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = 1.2f)

                    // Precision Dual-Tick Horizon Level
                    val isLevel = abs(rollDegrees) < 2.2f
                    val lvlColor = if (isLevel) MintOptimal else AppleGold.copy(alpha = 0.85f)
                    val cx = w / 2f
                    val cy = h / 2f
                    drawLine(Color.White.copy(alpha = 0.35f), Offset(cx - 88f, cy), Offset(cx - 56f, cy), strokeWidth = 2f)
                    drawLine(Color.White.copy(alpha = 0.35f), Offset(cx + 56f, cy), Offset(cx + 88f, cy), strokeWidth = 2f)
                    drawLine(lvlColor, Offset(cx - 46f, cy), Offset(cx + 46f, cy), strokeWidth = 2.8f, cap = StrokeCap.Round)
                }

                // Part 10: DSLR 9-Point Multi-Point Autofocus Array
                val dslr = state.dslrAf
                val showDslrArray = dslr.enabled &&
                    state.mode != CaptureMode.CINEMATIC_VIDEO && state.mode != CaptureMode.TIMELAPSE &&
                    !fe.isVisible &&
                    !fe.isAeAfLocked &&
                    state.manualParams.manualFocusDistance == null &&
                    (dslr.phase != DslrAfPhase.STANDBY || state.hudStyle != HudStyle.APPLE_CLEAN)

                if (showDslrArray) {
                    val baseSquare = 38f
                    DslrAfGrid.POINTS.forEach { pt ->
                        val px = pt.normX * w
                        val py = pt.normY * h
                        val isLockedPt = (dslr.phase == DslrAfPhase.LOCKED && dslr.lockedIndices.contains(pt.index))
                        val isTrackedPt = dslr.trackedIndices.contains(pt.index)

                        // When LOCKED, highlight ONLY the locked subject squares bright Mint Green (real DSLR look!)
                        if (dslr.phase == DslrAfPhase.LOCKED && !isLockedPt) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.14f),
                                radius = 2.5f,
                                center = Offset(px, py)
                            )
                        } else {
                            val sqScale = when {
                                isLockedPt -> dslrLockAnim.value
                                dslr.phase == DslrAfPhase.SCANNING && isTrackedPt -> 1.15f
                                else -> 1.0f
                            }
                            val halfSq = (baseSquare * sqScale) * 0.5f
                            val sqColor = when {
                                isLockedPt -> MintOptimal
                                dslr.phase == DslrAfPhase.SCANNING && isTrackedPt -> AppleGold
                                dslr.phase == DslrAfPhase.SCANNING -> Color.White.copy(alpha = 0.48f)
                                isTrackedPt -> AppleGold.copy(alpha = 0.72f)
                                else -> Color.White.copy(alpha = 0.24f)
                            }
                            val sw = when {
                                isLockedPt -> 3.6f
                                isTrackedPt -> 2.4f
                                else -> 1.5f
                            }

                            if (isLockedPt) {
                                // Crisp outer green focus-lock glow halo
                                drawRect(
                                    color = MintOptimal.copy(alpha = 0.24f),
                                    topLeft = Offset(px - halfSq - 5f, py - halfSq - 5f),
                                    size = Size((halfSq + 5f) * 2f, (halfSq + 5f) * 2f),
                                    style = Stroke(width = 3f)
                                )
                            }

                            // Precision DSLR AF Point Square + tiny center cross-dot
                            drawRect(
                                color = sqColor,
                                topLeft = Offset(px - halfSq, py - halfSq),
                                size = Size(halfSq * 2f, halfSq * 2f),
                                style = Stroke(width = sw)
                            )
                            drawCircle(
                                color = sqColor,
                                radius = if (pt.isCenterCrossType || isLockedPt) 3.2f else 2.0f,
                                center = Offset(px, py)
                            )
                        }
                    }
                }

                state.trackedPeople.forEach { person ->
                    val rect = person.normalizedBox
                    val boxColor = if (person.isLocked) AppleGold else Color.White.copy(alpha = 0.65f)
                    val strokeW = if (person.isLocked) 4.5f else 2.2f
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
                    val boxSize = 144f * reticleScale.value
                    val half = boxSize / 2f

                    val reticleColor = when {
                        fe.isAeAfLocked -> AppleGold
                        fe.focusStatus == FocusStatus.FOCUSED -> AppleGold
                        fe.focusStatus == FocusStatus.FAILED -> LeicaRed
                        else -> AppleGold.copy(alpha = 0.9f)
                    }

                    if (fe.isAeAfLocked) {
                        val outerPad = 12f
                        drawRect(
                            color = AppleGold.copy(alpha = 0.50f),
                            topLeft = Offset(cx - half - outerPad, cy - half - outerPad),
                            size = Size(boxSize + outerPad * 2f, boxSize + outerPad * 2f),
                            style = Stroke(width = 2.2f)
                        )
                    }

                    drawRect(
                        color = reticleColor,
                        topLeft = Offset(cx - half, cy - half),
                        size = Size(boxSize, boxSize),
                        style = Stroke(width = if (fe.isAeAfLocked) 3.8f else 2.8f)
                    )

                    val tickLen = 14f
                    drawLine(reticleColor, Offset(cx, cy - half), Offset(cx, cy - half + tickLen), strokeWidth = 2.8f)
                    drawLine(reticleColor, Offset(cx, cy + half), Offset(cx, cy + half - tickLen), strokeWidth = 2.8f)
                    drawLine(reticleColor, Offset(cx - half, cy), Offset(cx - half + tickLen, cy), strokeWidth = 2.8f)
                    drawLine(reticleColor, Offset(cx + half, cy), Offset(cx + half - tickLen, cy), strokeWidth = 2.8f)

                    if (fe.isAeAfLocked) {
                        drawCircle(color = AppleGold, radius = 4.5f, center = Offset(cx, cy))
                    }

                    val placeOnLeft = (cx + half + 88f) > w
                    val sliderX = if (placeOnLeft) cx - half - 44f else cx + half + 44f
                    val trackHalfH = 124f
                    val trackTop = (cy - trackHalfH).coerceIn(110f, h - 260f)
                    val trackBottom = (trackTop + trackHalfH * 2f).coerceAtMost(h - 140f)
                    val sunY = trackBottom - fe.evNormalized * (trackBottom - trackTop)

                    val railAlpha = if (fe.isDraggingExposure || fe.evIndex != 0) 0.92f else 0.40f
                    val sunRadius = 14.5f
                    val gap = sunRadius + 13f

                    if (sunY - gap > trackTop) {
                        drawLine(
                            color = AppleGold.copy(alpha = railAlpha),
                            start = Offset(sliderX, trackTop),
                            end = Offset(sliderX, sunY - gap),
                            strokeWidth = 2.8f,
                            cap = StrokeCap.Round
                        )
                    }
                    if (sunY + gap < trackBottom) {
                        drawLine(
                            color = AppleGold.copy(alpha = railAlpha),
                            start = Offset(sliderX, sunY + gap),
                            end = Offset(sliderX, trackBottom),
                            strokeWidth = 2.8f,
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
                        .padding(top = 152.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassDark)
                        .border(1.dp, AppleGold.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    val evText = String.format("%+.1f EV", fe.evStops)
                    val prefix = if (fe.isAeAfLocked) "AE/AF LOCK · " else ""
                    Text(
                        text = "$prefix$evText",
                        color = AppleGold,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }

        // =====================================================================
        // 2. TOP APPLE FLOATING BAR + BLACKMAGIC TELEMETRY + COLLAPSIBLE TOOLS DRAWER
        // =====================================================================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .offset(y = topHudOffset)
                .graphicsLayer { alpha = topHudAlpha }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            // 2A. Sleek Apple-Style Floating Capsule Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(GlassSurface)
                    .border(1.dp, SubtleBorder, RoundedCornerShape(26.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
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
                        tint = if (state.flash == FlashSetting.ON) AppleGold else Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }

                PillToggle(
                    label = state.outputFormat.label,
                    active = state.outputFormat != OutputFormat.JPEG,
                    accent = AppleGold,
                    onClick = { viewModel.cycleOutputFormat() }
                )

                PillToggle(
                    label = if (state.useMaxSensorArea) "${state.capabilities.maxSensorMegapixels.toInt()}MP" else "STD",
                    active = state.useMaxSensorArea,
                    accent = LeicaRed,
                    onClick = { viewModel.toggleMaxSensorArea() }
                )

                PillToggle(
                    label = state.hudStyle.label,
                    active = state.hudStyle == HudStyle.BLACKMAGIC_CINE,
                    accent = CyanPeak,
                    onClick = { viewModel.cycleHudStyle() }
                )

                // Apple-Style Expandable Tools Drawer Chevron
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (state.showTopToolsDrawer) AppleGold else GlassPill)
                        .clickable { viewModel.toggleTopToolsDrawer() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (state.showTopToolsDrawer) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Camera Tools",
                        tint = if (state.showTopToolsDrawer) Color.Black else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // 2B. Blackmagic Cinema Monospace Telemetry Strip (in HYBRID & CINE HUD modes, or when recording/locked)
            val showTelemetry = state.hudStyle != HudStyle.APPLE_CLEAN ||
                state.isRecordingVideo ||
                fe.isAeAfLocked ||
                state.mode == CaptureMode.NIGHT ||
                state.aiCompositionEnabled

            if (showTelemetry) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.isRecordingTimelapse) {
                        val mins = state.timelapseElapsedSec / 60
                        val secs = state.timelapseElapsedSec % 60
                        val outSec = state.timelapseFramesCaptured / 30f
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(CyanPeak)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = String.format("● TL %02d:%02d · %df → %.1fs", mins, secs, state.timelapseFramesCaptured, outSec),
                                color = Color.Black,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }

                    if (state.selfTimer != SelfTimerOption.OFF && !state.isRecordingVideo && !state.isRecordingTimelapse) {
                        PillToggle(
                            label = "⏱ ${state.selfTimer.label}",
                            active = true,
                            accent = AppleGold,
                            onClick = { viewModel.cycleSelfTimer() }
                        )
                    }

                    if (state.filmBorderStyle != FilmBorderStyle.OFF && state.mode != CaptureMode.CINEMATIC_VIDEO && state.mode != CaptureMode.TIMELAPSE) {
                        PillToggle(
                            label = "▣ ${state.filmBorderStyle.shortTag}",
                            active = true,
                            accent = Color.White,
                            onClick = { viewModel.cycleFilmBorderStyle() }
                        )
                    }

                    if (state.isRecordingVideo) {
                        val mins = state.recordingElapsedSec / 60
                        val secs = state.recordingElapsedSec % 60
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(LeicaRed)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = String.format("● %02d:%02d  %s%d %s", mins, secs, state.videoResolution.label, state.videoFps, state.videoDynamicRange.label),
                                color = Color.White,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }

                    if (fe.isAeAfLocked) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(AppleGold)
                                .clickable { viewModel.unlockAeAfLock() }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "AE/AF LOCK ✕",
                                color = Color.Black,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }

                    if (state.mode == CaptureMode.NIGHT || fe.isLowLightBoostActive) {
                        val hwLlb = fe.isLowLightBoostActive
                        PillToggle(
                            label = if (hwLlb) "☾ HW NIGHT" else if (state.lowLightBoostEnabled) "☾ NIGHT BOOST" else "☾ BOOST OFF",
                            active = state.lowLightBoostEnabled || hwLlb,
                            accent = AppleGold,
                            onClick = { viewModel.toggleLowLightBoost() }
                        )
                    }

                    // Blackmagic-style Segmented Telemetry Cell
                    val focalLabel = fe.activeFocalLength35mm?.let { "${it}mm" } ?: "${state.capabilities.activeLensFocal35mm}mm"
                    val isoLabel = fe.liveIso?.toString() ?: "--"
                    val shutterLabel = fe.liveExposureNs?.let { formatShutterNs(it) } ?: "--"

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(GlassDark)
                            .border(1.dp, SubtleBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CineTelemetryCell("LENS", focalLabel, AppleGold)
                        CineTelemetryCell("ISO", isoLabel, Color.White)
                        CineTelemetryCell("SHUTTER", shutterLabel, Color.White)
                        CineTelemetryCell("EV", String.format("%+.1f", fe.evStops), if (fe.evIndex != 0) AppleGold else Color.White)
                        if (state.hudStyle == HudStyle.BLACKMAGIC_CINE) {
                            CineTelemetryCell("DISP", "${state.activeRefreshRateHz}Hz", CyanPeak)
                            CineTelemetryCell("AF", if (state.dslrAf.enabled) "9-PT" else "SPOT", MintOptimal)
                            CineTelemetryCell("LUT", state.colorProfile.label.take(6).uppercase(), LeicaRed)
                        }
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
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (comp.isOptimal) MintOptimal.copy(alpha = 0.24f) else GlassDark)
                                .border(1.dp, if (comp.isOptimal) MintOptimal else SubtleBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "AI ${comp.score}% · ${comp.hint}",
                                color = if (comp.isOptimal) MintOptimal else Color.White,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // 2C. Collapsible Apple-Style Top Tools & LUT Drawer (Keeps Viewfinder Uncluttered!)
            AnimatedVisibility(
                visible = state.showTopToolsDrawer,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(GlassDark)
                        .border(1.dp, SubtleBorder, RoundedCornerShape(18.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // v1.0.3 Beta: Compact Square Feature Tiles (Tap -> Auto-Return & Tune on Main Screen!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MORE CAMERA MODULES (TAP TO TUNE ON MAIN SCREEN)",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        if (state.betaUi.activeMoreFeature != BetaMoreFeature.NONE) {
                            Text(
                                text = "CLEAR",
                                color = Color.White,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.clickable { viewModel.clearBetaMoreFeature() }
                            )
                        }
                    }
                    val squareModules = listOf(
                        BetaMoreFeature.SUPER_RES,
                        BetaMoreFeature.PORTRAIT,
                        BetaMoreFeature.NIGHT,
                        BetaMoreFeature.MOTION,
                        BetaMoreFeature.PANORAMA,
                        BetaMoreFeature.LONG_EXP,
                        BetaMoreFeature.RAW_HDR,
                        BetaMoreFeature.ASSISTS
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        squareModules.chunked(4).forEach { rowTiles ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowTiles.forEach { mod ->
                                    val isSel = state.betaUi.activeMoreFeature == mod
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(1.15f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (isSel) Color.White.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.08f))
                                            .border(1.dp, if (isSel) Color.White else Color.White.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                                            .clickable {
                                                if (state.betaUi.hapticLevel != BetaHapticLevel.OFF) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                                viewModel.selectBetaMoreFeature(mod)
                                            }
                                            .padding(4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = mod.tileLabel,
                                            color = Color.White,
                                            fontSize = 8.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.ExtraBold,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Row 1: Real-Time GPU Color LUT Profiles
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "LIVE GPU COLOR PROFILE",
                            color = MutedText,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = state.colorProfile.label,
                            color = AppleGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        ColorProfile.entries.forEach { prof ->
                            val selected = state.colorProfile == prof
                            PillToggle(
                                label = prof.label,
                                active = selected,
                                accent = if (prof == ColorProfile.LEICA_MONOCHROM) Color.White else LeicaRed,
                                onClick = { viewModel.setColorProfile(prof) }
                            )
                        }
                    }

                    // Row 1B: Part 12 Custom .cube 3D LUT Importer & Live Strength
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "CUSTOM .CUBE 3D LUTS",
                            color = MutedText,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = state.activeCustomLut?.let { "${it.name} (${(state.customLutStrength * 100f).toInt()}%)" } ?: "NONE",
                            color = MintOptimal,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PillToggle(
                            label = "+ IMPORT .CUBE",
                            active = true,
                            accent = MintOptimal,
                            onClick = { cubePickerLauncher.launch(arrayOf("*/*")) }
                        )
                        if (state.activeCustomLut != null) {
                            PillToggle(
                                label = "LUT OFF",
                                active = false,
                                accent = Color.White,
                                onClick = { viewModel.selectCustomLut(null) }
                            )
                        }
                        state.customLuts.forEach { lut ->
                            val active = state.activeCustomLut?.id == lut.id
                            PillToggle(
                                label = "${lut.name} ${lut.size}³",
                                active = active,
                                accent = AppleGold,
                                onClick = { viewModel.selectCustomLut(if (active) null else lut) }
                            )
                        }
                    }
                    if (state.activeCustomLut != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("MIX", color = MutedText, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                            Slider(
                                value = state.customLutStrength,
                                onValueChange = { viewModel.setCustomLutStrength(it) },
                                valueRange = 0f..1f,
                                modifier = Modifier.weight(1f).height(26.dp),
                                colors = SliderDefaults.colors(thumbColor = MintOptimal, activeTrackColor = MintOptimal)
                            )
                            Text("${(state.customLutStrength * 100f).toInt()}%", color = MintOptimal, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }

                    // Row 2: GPU Monitoring Tools + Hardware Polish
                    Text(
                        text = "GPU MONITORING & ASSISTS",
                        color = MutedText,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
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
                            label = "ZEBRA 94%",
                            active = state.zebrasEnabled,
                            accent = LeicaRed,
                            onClick = { viewModel.toggleZebras() }
                        )
                        PillToggle(
                            label = "FALSE COL",
                            active = state.falseColorEnabled,
                            accent = Color(0xFFFF70B8),
                            onClick = { viewModel.toggleFalseColor() }
                        )
                        PillToggle(
                            label = if (state.scopeMode == CinemaScopeMode.OFF) "SCOPES" else "SCOPE ${state.scopeMode.shortTag}",
                            active = state.scopeMode != CinemaScopeMode.OFF,
                            accent = AppleGold,
                            onClick = { viewModel.cycleCinemaScopeMode() }
                        )
                        PillToggle(
                            label = if (state.anamorphicMode == AnamorphicMode.OFF) "ANAMORPH" else "SCOPE ${state.anamorphicMode.shortTag}",
                            active = state.anamorphicMode != AnamorphicMode.OFF,
                            accent = CyanPeak,
                            onClick = { viewModel.cycleAnamorphicMode() }
                        )
                        PillToggle(
                            label = if (state.dualCamLayout == DualCamLayout.OFF) "DUAL PiP" else "DUAL ${state.dualCamLayout.shortTag}",
                            active = state.isDualCamStreamActive && state.dualCamLayout != DualCamLayout.OFF,
                            accent = AppleGold,
                            onClick = { viewModel.cycleDualCamLayout() }
                        )
                        PillToggle(
                            label = if (state.motionPhotoConfig.enabled) "MOTION ${state.motionPhotoConfig.clipDurationSec}S" else "MOTION",
                            active = state.motionPhotoConfig.enabled,
                            accent = AppleGold,
                            onClick = { viewModel.toggleMotionPhoto() }
                        )
                        PillToggle(
                            label = if (state.panoramaState.isActive) "PANO ${state.panoramaState.frameCount}/${state.panoramaState.maxFrames}" else "PANORAMA",
                            active = state.panoramaState.isActive,
                            accent = CyanPeak,
                            onClick = {
                                viewModel.closeTopToolsDrawer()
                                viewModel.togglePanoramaCapture()
                            }
                        )
                        PillToggle(
                            label = if (state.gpsGeoTagEnabled) "GPS ON" else "GPS TAG",
                            active = state.gpsGeoTagEnabled,
                            accent = MintOptimal,
                            onClick = {
                                val hasLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                                if (hasLoc || state.gpsGeoTagEnabled) {
                                    viewModel.toggleGpsGeoTagging(hasLocationPermission = true)
                                } else {
                                    locationPermLauncher.launch(
                                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                                    )
                                }
                            }
                        )
                        PillToggle(
                            label = if (state.dslrAf.enabled) "9-PT AF" else "AF SPOT",
                            active = state.dslrAf.enabled,
                            accent = MintOptimal,
                            onClick = { viewModel.toggleDslrMultiPointAf() }
                        )
                        PillToggle(
                            label = if (state.refreshRateMode == RefreshRateMode.AUTO_ADAPTIVE) "AUTO ${state.maxRefreshRateHz}Hz" else "60Hz ECO",
                            active = state.refreshRateMode == RefreshRateMode.AUTO_ADAPTIVE,
                            accent = CyanPeak,
                            onClick = { viewModel.toggleRefreshRateMode() }
                        )
                        PillToggle(
                            label = "GRID",
                            active = state.showGrid,
                            accent = AppleGold,
                            onClick = { viewModel.toggleGrid() }
                        )
                        PillToggle(
                            label = "AI COMP",
                            active = state.aiCompositionEnabled,
                            accent = MintOptimal,
                            onClick = { viewModel.toggleAiComposition() }
                        )
                        PillToggle(
                            label = if (state.volumeButtonShutterEnabled) "VOL SHUTTER" else "VOL OFF",
                            active = state.volumeButtonShutterEnabled,
                            accent = CyanPeak,
                            onClick = { viewModel.toggleVolumeButtonShutter() }
                        )
                        PillToggle(
                            label = "⏱ ${state.selfTimer.label}",
                            active = state.selfTimer != SelfTimerOption.OFF,
                            accent = AppleGold,
                            onClick = { viewModel.cycleSelfTimer() }
                        )
                        PillToggle(
                            label = "▣ ${state.filmBorderStyle.shortTag}",
                            active = state.filmBorderStyle != FilmBorderStyle.OFF,
                            accent = Color.White,
                            onClick = { viewModel.cycleFilmBorderStyle() }
                        )
                        PillToggle(
                            label = "▶ INTRO",
                            active = false,
                            accent = AppleGold,
                            onClick = {
                                viewModel.closeTopToolsDrawer()
                                onReplayLaunch()
                            }
                        )
                        PillToggle(
                            label = "⚙ SETTINGS",
                            active = state.modeCustomization.deepCustomizationEnabled || state.availableUpdate != null,
                            accent = MintOptimal,
                            onClick = {
                                viewModel.closeTopToolsDrawer()
                                showPart20Settings = true
                            }
                        )
                    }

                    // Row 3: Part 13 Pro Custom Preset Slots (C1 / C2 / C3) — Tap to Recall, SAVE to Overwrite!
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "CUSTOM PRESETS (C1 / C2 / C3)",
                            color = MutedText,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = "TAP RECALL · + SAVE",
                            color = AppleGold.copy(alpha = 0.8f),
                            fontSize = 8.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val slots = if (state.customPresets.isNotEmpty()) state.customPresets else listOf(
                            CustomPresetSummary(1, "C1 Street", "", false),
                            CustomPresetSummary(2, "C2 Cine 4K", "", false),
                            CustomPresetSummary(3, "C3 Night", "", false)
                        )
                        slots.forEach { preset ->
                            val isActive = state.activePresetSlot == preset.slot
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isActive) AppleGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                                    .border(1.dp, if (isActive) AppleGold else SubtleBorder, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 6.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.recallCustomPreset(preset.slot)
                                        }
                                ) {
                                    Text(
                                        text = preset.title,
                                        color = if (isActive) AppleGold else Color.White,
                                        fontSize = 9.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1
                                    )
                                    if (preset.subtitle.isNotEmpty()) {
                                        Text(
                                            text = preset.subtitle,
                                            color = Color.White.copy(alpha = 0.55f),
                                            fontSize = 7.5.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(MintOptimal.copy(alpha = 0.22f))
                                        .border(1.dp, MintOptimal.copy(alpha = 0.7f), CircleShape)
                                        .clickable {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            viewModel.saveCustomPreset(preset.slot)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.Add,
                                        contentDescription = "Save to C${preset.slot}",
                                        tint = MintOptimal,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2D. Part 12: Compact IRE False Color Exposure Legend (when False Color is active)
            if (state.falseColorEnabled && !state.showTopToolsDrawer) {
                FalseColorLegendPill(onClick = { viewModel.toggleFalseColor() })
            }

            // 2E. Floating Cinema Scopes Row: Left = Stereo Audio dB VU Meter (CINEMATIC) | Right = Live RGB Histogram
            if (!state.showTopToolsDrawer && (state.scopeMode != CinemaScopeMode.OFF || state.mode == CaptureMode.CINEMATIC_VIDEO)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    if (state.mode == CaptureMode.CINEMATIC_VIDEO) {
                        val activeMic = state.availableMics.firstOrNull { it.deviceId == state.selectedMicId }
                        LiveStereoAudioVuCard(
                            meter = state.audioMeter,
                            micTag = activeMic?.shortTag ?: "INT",
                            onSwitchMic = { viewModel.cycleMicrophone() }
                        )
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }

                    when (state.scopeMode) {
                        CinemaScopeMode.RGB_HISTOGRAM -> LiveRgbHistogramCard(
                            histogram = state.histogram,
                            onClick = { viewModel.cycleCinemaScopeMode() }
                        )
                        CinemaScopeMode.LUMA_WAVEFORM -> LiveLumaWaveformCard(
                            waveform = state.waveform,
                            onClick = { viewModel.cycleCinemaScopeMode() }
                        )
                        CinemaScopeMode.CHROMA_VECTORSCOPE -> LiveChromaVectorscopeCard(
                            vectorscope = state.vectorscope,
                            onClick = { viewModel.cycleCinemaScopeMode() }
                        )
                        CinemaScopeMode.OFF -> {}
                    }
                }
            }
        }

        // =====================================================================
        // 2F. PART 13: ANIMATED SELF-TIMER COUNTDOWN OVERLAY (TAP TO CANCEL)
        // =====================================================================
        if (state.countdownRemainingSec > 0) {
            val countScale = remember { Animatable(1.55f) }
            LaunchedEffect(state.countdownRemainingSec) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                countScale.snapTo(1.55f)
                countScale.animateTo(
                    targetValue = 1.0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            }
            val frac = state.countdownRemainingSec.toFloat() / state.countdownTotalSec.coerceAtLeast(1).toFloat()
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(164.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC06080D))
                    .border(2.dp, AppleGold.copy(alpha = 0.55f), CircleShape)
                    .clickable { viewModel.cancelSelfTimer() },
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    progress = { frac.coerceIn(0.05f, 1f) },
                    color = AppleGold,
                    trackColor = Color.White.copy(alpha = 0.14f),
                    strokeWidth = 5.dp,
                    modifier = Modifier.fillMaxSize().padding(8.dp)
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "${state.countdownRemainingSec}",
                        color = Color.White,
                        fontSize = 62.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.graphicsLayer {
                            scaleX = countScale.value
                            scaleY = countScale.value
                        }
                    )
                    Text(
                        text = "TAP TO CANCEL",
                        color = AppleGold,
                        fontSize = 8.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // =====================================================================
        // 3. PROCESSING HUD & FLOATING GLASS TOAST
        // =====================================================================
        if (state.isProcessing) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xEB0A0C12))
                    .border(1.dp, AppleGold.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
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
                            fontFamily = FontFamily.Monospace,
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

        if (state.panoramaState.isActive) {
            val ps = state.panoramaState
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(GlassDark)
                    .border(1.dp, CyanPeak.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PANORAMA · ${ps.frameCount}/${ps.maxFrames} STRIPS",
                        color = CyanPeak,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = String.format("%.0f°", ps.accumulatedYawDeg),
                        color = AppleGold,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                LinearProgressIndicator(
                    progress = { (ps.frameCount.toFloat() / ps.maxFrames.toFloat()).coerceIn(0.05f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                    color = CyanPeak,
                    trackColor = Color.White.copy(alpha = 0.14f)
                )
                Text(
                    text = ps.statusText,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                if (ps.frameCount >= 2) {
                    Button(
                        onClick = { viewModel.finishPanoramaSweep() },
                        colors = ButtonDefaults.buttonColors(containerColor = MintOptimal, contentColor = Color.Black),
                        modifier = Modifier.height(34.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                    ) {
                        Text("Stitch Now", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }

        state.statusToast?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 118.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(GlassDark)
                    .border(1.dp, AppleGold.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(
                    text = msg,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // =====================================================================
        // 4. REDESIGNED BOTTOM CONTROL DECK (GRADIENT GLASS + XIAOMI DIAL + APPLE SHUTTER)
        // =====================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .offset(y = botHudOffset)
                .graphicsLayer { alpha = botHudAlpha }
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color(0xCC040507), Color(0xF5040507))
                    )
                )
                .navigationBarsPadding()
                .padding(top = 14.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // v1.0.3 Beta: Dedicated Main-Screen Adjustment Strip for Selected MORE Square
            val selMore = state.betaUi.activeMoreFeature
            if (selMore != BetaMoreFeature.NONE && !state.showTopToolsDrawer) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.12f))
                        .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = selMore.barTitle,
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Dismiss Module Bar",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp).clickable { viewModel.clearBetaMoreFeature() }
                        )
                    }
                    when (selMore) {
                        BetaMoreFeature.SUPER_RES -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                listOf(8, 12, 20).forEach { cnt ->
                                    PillToggle("${cnt}F", state.superResFrameCount == cnt, Color.White) { viewModel.setSuperResFrames(cnt) }
                                }
                                PillToggle(if (state.hdrBracketingEnabled) "HDR ON" else "HDR OFF", state.hdrBracketingEnabled, Color.White) { viewModel.toggleHdrBracketing() }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("DETAIL", color = Color.White, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                Slider(
                                    value = state.betaUi.superResDetailBoost,
                                    onValueChange = { viewModel.setBetaSuperResDetailBoost(it) },
                                    valueRange = 0f..1f,
                                    modifier = Modifier.weight(1f).height(24.dp),
                                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
                                )
                            }
                        }
                        BetaMoreFeature.PORTRAIT -> {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                BokehStyle.entries.forEach { bs ->
                                    PillToggle(bs.label, state.portraitBokehStyle == bs, Color.White) {
                                        viewModel.setPortraitFStop(state.portraitFStop)
                                        if (state.portraitBokehStyle != bs) viewModel.cyclePortraitBokehStyle()
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("f/${String.format("%.1f", state.portraitFStop)}", color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                Slider(
                                    value = state.portraitFStop,
                                    onValueChange = { viewModel.setPortraitFStop(it) },
                                    valueRange = 1.4f..16.0f,
                                    modifier = Modifier.weight(1f).height(24.dp),
                                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
                                )
                            }
                        }
                        BetaMoreFeature.NIGHT -> {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                NightProfile.entries.forEach { np ->
                                    PillToggle(np.label, state.nightProfile == np, Color.White) { viewModel.setNightProfile(np) }
                                }
                                PillToggle(if (state.lowLightBoostEnabled) "BOOST ON" else "BOOST OFF", state.lowLightBoostEnabled, Color.White) { viewModel.toggleLowLightBoost() }
                            }
                        }
                        BetaMoreFeature.MOTION -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                PillToggle(if (state.motionPhotoConfig.enabled) "MOTION ON" else "MOTION OFF", state.motionPhotoConfig.enabled, Color.White) { viewModel.toggleMotionPhoto() }
                                PillToggle("CLIP ${state.motionPhotoConfig.clipDurationSec}S", state.motionPhotoConfig.enabled, Color.White) { viewModel.cycleMotionPhotoDuration() }
                            }
                        }
                        BetaMoreFeature.PANORAMA -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                PillToggle(if (state.panoramaState.isActive) "FINISH PANO" else "START PANO", state.panoramaState.isActive, Color.White) { viewModel.togglePanoramaCapture() }
                                Text(state.panoramaState.statusText, color = Color.White, fontSize = 10.sp)
                            }
                        }
                        BetaMoreFeature.LONG_EXP -> {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                LongExposureStyle.entries.forEach { le ->
                                    PillToggle(le.label, state.longExposureStyle == le, Color.White) { viewModel.setLongExposureStyle(le) }
                                }
                                LongExposureFrames.entries.forEach { fr ->
                                    PillToggle(fr.label, state.longExposureFrames == fr, Color.White) { viewModel.setLongExposureFrames(fr) }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("ND BLEND", color = Color.White, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                Slider(
                                    value = state.betaUi.longExpNdStrength,
                                    onValueChange = { viewModel.setBetaLongExpNdStrength(it) },
                                    valueRange = 0f..1f,
                                    modifier = Modifier.weight(1f).height(24.dp),
                                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White)
                                )
                            }
                        }
                        BetaMoreFeature.RAW_HDR -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PillToggle(state.outputFormat.label, true, Color.White) { viewModel.cycleOutputFormat() }
                                PillToggle(if (state.ultraHdrEnabled) "ULTRA HDR ON" else "SDR", state.ultraHdrEnabled, Color.White) { viewModel.toggleUltraHdr() }
                            }
                        }
                        BetaMoreFeature.ASSISTS -> {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PillToggle("GRID", state.showGrid, Color.White) { viewModel.toggleGrid() }
                                PillToggle("PEAKING", state.focusPeakingEnabled, Color.White) { viewModel.toggleFocusPeaking() }
                                PillToggle("ZEBRAS", state.zebrasEnabled, Color.White) { viewModel.toggleZebras() }
                                PillToggle("9-PT AF", state.dslrAf.enabled, Color.White) { viewModel.toggleDslrMultiPointAf() }
                            }
                        }
                        BetaMoreFeature.NONE -> {}
                    }
                }
            }

            // Mode-Specific Floating Option Strip
            when (state.mode) {
                CaptureMode.NIGHT -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        val llbStatus = when {
                            fe.isLowLightBoostActive -> "HW LOW-LIGHT BOOST ACTIVE"
                            state.lowLightBoostEnabled -> "NIGHT TEMPORAL STACK · HOLD STEADY"
                            else -> "LOW-LIGHT BOOST OFF"
                        }
                        Text(
                            text = llbStatus,
                            color = AppleGold.copy(alpha = 0.92f),
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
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
                        verticalArrangement = Arrangement.spacedBy(5.dp)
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
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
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
                            Text(
                                text = if (state.capabilities.supportsFocusDistanceControl) "4 DETAIL + 4 DEPTH SWEEP" else "8F RGB HAIR MATTE",
                                color = MintOptimal,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        TactileRulerDial(
                            label = "Optical Aperture",
                            valueText = "f/${String.format("%.1f", state.portraitFStop)}",
                            normalizedValue = ((state.portraitFStop - 1.4f) / (16.0f - 1.4f)).coerceIn(0f, 1f),
                            accentColor = AppleGold,
                            tickCount = 36,
                            onNormalizedChange = { n ->
                                viewModel.setPortraitFStop(1.4f + n * (16.0f - 1.4f))
                            }
                        )
                    }
                }
                CaptureMode.CINEMATIC_VIDEO -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        // Part 15: Live Cinema Focus Rack A <-> B Follow-Focus Bar
                        if (state.capabilities.supportsFocusDistanceControl) {
                            val rack = state.focusRack
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xB8090C12))
                                    .border(1.dp, if (rack.isPulling) MintOptimal else SubtleBorder, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("RACK", color = MutedText, fontSize = 8.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                                    val aLabel = rack.pointADiopter?.let { if (it < 0.12f) "A ∞" else String.format("A %.1fD", it) } ?: "SET A"
                                    val bLabel = rack.pointBDiopter?.let { if (it < 0.12f) "B ∞" else String.format("B %.1fD", it) } ?: "SET B"
                                    PillToggle(label = aLabel, active = rack.pointADiopter != null, accent = AppleGold) { viewModel.setFocusRackPointA() }
                                    PillToggle(label = bLabel, active = rack.pointBDiopter != null, accent = CyanPeak) { viewModel.setFocusRackPointB() }
                                    PillToggle(label = String.format("%.1fs", rack.durationSec), active = false, accent = Color.White) { viewModel.cycleFocusRackDuration() }
                                    if (rack.isReady) {
                                        PillToggle(label = "A → B", active = true, accent = MintOptimal) { viewModel.triggerFocusRackPull(toPointB = true) }
                                        PillToggle(label = "B → A", active = true, accent = MintOptimal) { viewModel.triggerFocusRackPull(toPointB = false) }
                                        PillToggle(label = "✕", active = false, accent = LeicaRed) { viewModel.clearFocusRack() }
                                    }
                                }
                                if (rack.isPulling) {
                                    LinearProgressIndicator(
                                        progress = { rack.pullProgress },
                                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                                        color = MintOptimal,
                                        trackColor = Color.White.copy(alpha = 0.15f)
                                    )
                                }
                            }
                        }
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
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val activeMic = state.availableMics.firstOrNull { it.deviceId == state.selectedMicId }
                            PillToggle(
                                label = "MIC ${activeMic?.shortTag ?: "INT"}",
                                active = activeMic?.isExternal == true,
                                accent = CyanPeak,
                                onClick = { viewModel.cycleMicrophone() }
                            )
                            val gainVal = state.audioConfig.gainDb
                            PillToggle(
                                label = if (gainVal >= 0) "+${gainVal}dB" else "${gainVal}dB",
                                active = gainVal != 0,
                                accent = AppleGold,
                                onClick = { viewModel.cycleAudioGainDb() }
                            )
                            PillToggle(
                                label = if (state.audioConfig.noiseSuppressorEnabled) "NR ON" else "RAW AUD",
                                active = state.audioConfig.noiseSuppressorEnabled,
                                accent = MintOptimal,
                                onClick = { viewModel.toggleAudioNoiseSuppressor() }
                            )
                            PillToggle(
                                label = "WIND",
                                active = state.audioConfig.windHighPassEnabled,
                                accent = CyanPeak,
                                onClick = { viewModel.toggleAudioWindFilter() }
                            )
                            Text("BITRATE", color = MutedText, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                            PillToggle(
                                label = "∠ ${state.cinemaShutterAngle.label}",
                                active = state.cinemaShutterAngle != CinemaShutterAngle.AUTO,
                                accent = AppleGold,
                                onClick = { viewModel.cycleCinemaShutterAngle() }
                            )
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
                CaptureMode.TIMELAPSE -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        val speedMult = (30f * state.timelapseInterval.seconds).roundToInt()
                        Text(
                            text = "${state.videoResolution.label} TIMELAPSE · ${speedMult}x SPEED (30FPS OUTPUT)",
                            color = CyanPeak,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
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
                            TimelapseInterval.entries.forEach { iv ->
                                PillToggle(
                                    label = iv.label,
                                    active = state.timelapseInterval == iv,
                                    accent = CyanPeak,
                                    onClick = { viewModel.setTimelapseInterval(iv) }
                                )
                            }
                        }
                    }
                }
                CaptureMode.LONG_EXPOSURE -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "COMPUTATIONAL ND FILTER · ${state.longExposureStyle.label.uppercase()} (${state.longExposureFrames.label})",
                            color = MintOptimal,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LongExposureStyle.entries.forEach { st ->
                                PillToggle(
                                    label = st.label,
                                    active = state.longExposureStyle == st,
                                    accent = if (st == LongExposureStyle.LIGHT_TRAILS) AppleGold else MintOptimal,
                                    onClick = { viewModel.setLongExposureStyle(st) }
                                )
                            }
                            LongExposureFrames.entries.forEach { fr ->
                                PillToggle(
                                    label = fr.label,
                                    active = state.longExposureFrames == fr,
                                    accent = CyanPeak,
                                    onClick = { viewModel.setLongExposureFrames(fr) }
                                )
                            }
                        }
                    }
                }
                else -> {}
            }

            // Xiaomi Leica Tactile Pro Controls Drawer (Tick-Mark Ruler Dial + Hybrid Exposure S/ISO/M!)
            AnimatedVisibility(
                visible = state.showProDrawer || state.mode == CaptureMode.PRO,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
            ) {
                XiaomiTactileProDrawer(
                    params = state.manualParams,
                    caps = state.capabilities,
                    selectedDial = activeDialParam,
                    onSelectDial = { activeDialParam = it },
                    onSelectExposureMode = { mode ->
                        viewModel.setExposurePriorityMode(mode)
                        when (mode) {
                            ExposurePriorityMode.SHUTTER_PRIORITY -> activeDialParam = ProDialParam.SHUTTER
                            ExposurePriorityMode.ISO_PRIORITY -> activeDialParam = ProDialParam.ISO
                            ExposurePriorityMode.AUTO -> activeDialParam = ProDialParam.EV
                            else -> {}
                        }
                    },
                    onUpdate = { viewModel.updateManualParams(it) }
                )
            }

            // Multi-Lens Optical Selector Pill Bar
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(22.dp))
                    .background(GlassSurface)
                    .border(1.dp, SubtleBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 5.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val lenses = state.capabilities.availableLenses
                if (lenses.isNotEmpty()) {
                    lenses.forEach { lens ->
                        val selected = (state.selectedLensId == lens.id) ||
                            (state.selectedLensId == null && abs(state.zoomRatio - lens.zoomRatio) < 0.25f)
                        Box(
                            modifier = Modifier
                                .height(32.dp)
                                .widthIn(min = 36.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (selected) AppleGold else Color.Transparent)
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.selectLens(lens)
                                }
                                .padding(horizontal = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (selected) "${lens.label} · ${lens.focalLength35mm}mm" else lens.label,
                                color = if (selected) Color.Black else Color.White,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                } else {
                    listOf(1.0f, 2.0f).forEach { z ->
                        val selected = abs(state.zoomRatio - z) < 0.25f
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(if (selected) AppleGold else Color.Transparent)
                                .clickable { viewModel.setZoom(z) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${z.toInt()}x",
                                color = if (selected) Color.Black else Color.White,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Refined Apple-Style Mode Carousel with Active Indicator Dot
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally)
            ) {
                CaptureMode.entries.forEach { mode ->
                    val active = state.mode == mode
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setMode(mode)
                            }
                            .padding(vertical = 2.dp)
                    ) {
                        Text(
                            text = mode.label,
                            color = if (active) AppleGold else Color.White.copy(alpha = 0.55f),
                            fontSize = 11.5.sp,
                            fontWeight = if (active) FontWeight.ExtraBold else FontWeight.Medium,
                            letterSpacing = 0.8.sp
                        )
                        Spacer(Modifier.height(3.dp))
                        Box(
                            modifier = Modifier
                                .size(if (active) 4.dp else 0.dp)
                                .clip(CircleShape)
                                .background(AppleGold)
                        )
                    }
                }
            }

            // Precision Shutter Deck: Live Last-Photo Thumbnail | Multi-Ring Shutter | Pro & Flip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 26.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Live Last-Photo Thumbnail -> Opens Studio Gallery via Navigation
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassSurface)
                        .border(1.5.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                        .clickable { onOpenGallery() },
                    contentAlignment = Alignment.Center
                ) {
                    val thumb = latestThumb
                    if (thumb != null && !thumb.isRecycled) {
                        Image(
                            bitmap = thumb.asImageBitmap(),
                            contentDescription = "Open Gallery",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Gallery", tint = Color.White)
                    }
                }

                // Precision Multi-Ring Optical Shutter Button (Tap to Shoot | Press & Hold for High-Speed Burst!)
                val isVideo = state.mode == CaptureMode.CINEMATIC_VIDEO
                val isTimelapse = state.mode == CaptureMode.TIMELAPSE
                val isLongExp = state.mode == CaptureMode.LONG_EXPOSURE
                val isActivelyRecording = state.isRecordingVideo || state.isRecordingTimelapse || state.isCapturingLongExposure
                val supportsHoldBurst = (state.mode == CaptureMode.PHOTO || state.mode == CaptureMode.PRO) && state.selfTimer == SelfTimerOption.OFF
                val ringColor = when {
                    state.isBurstCapturing -> AppleGold
                    isVideo || state.mode == CaptureMode.SUPER_RES_8K -> LeicaRed
                    isTimelapse -> CyanPeak
                    isLongExp -> MintOptimal
                    state.mode == CaptureMode.NIGHT -> AppleGold
                    else -> Color.White
                }
                val innerBg = when {
                    state.isBurstCapturing -> AppleGold
                    isVideo -> LeicaRed
                    isTimelapse -> CyanPeak
                    isLongExp -> MintOptimal
                    else -> Color.White
                }
                val isProcessingState = rememberUpdatedState(state.isProcessing && !state.isCapturingLongExposure)
                val supportsBurstState = rememberUpdatedState(supportsHoldBurst)

                Box(
                    modifier = Modifier
                        .size(78.dp)
                        .clip(CircleShape)
                        .border(width = 3.5.dp, color = ringColor, shape = CircleShape)
                        .padding(6.dp)
                        .clip(if (isActivelyRecording) RoundedCornerShape(14.dp) else CircleShape)
                        .background(innerBg)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (isProcessingState.value) return@awaitEachGesture
                                val downTimeMs = System.currentTimeMillis()
                                var burstStarted = false

                                while (true) {
                                    val ev = withTimeoutOrNull(45L) { awaitPointerEvent() }
                                    val now = System.currentTimeMillis()
                                    if (ev == null) {
                                        if (!burstStarted && supportsBurstState.value && (now - downTimeMs) >= 340L) {
                                            burstStarted = true
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            viewModel.startHoldBurstCapture()
                                        }
                                        continue
                                    }
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) {
                                        if (burstStarted) {
                                            viewModel.stopHoldBurstCapture()
                                        } else {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            viewModel.onShutterPressed()
                                        }
                                        break
                                    }
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isBurstCapturing) {
                        Text(
                            text = "${state.burstCaptureCount}",
                            color = Color.Black,
                            fontSize = 24.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold
                        )
                    } else if (isActivelyRecording) {
                        Icon(
                            Icons.Rounded.Stop,
                            contentDescription = "Stop Recording",
                            tint = if (isTimelapse || isLongExp) Color.Black else Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    } else if (state.countdownRemainingSec > 0) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Cancel Timer",
                            tint = Color.Black,
                            modifier = Modifier.size(28.dp)
                        )
                    } else if (isTimelapse) {
                        Icon(
                            Icons.Rounded.Timelapse,
                            contentDescription = "Start Timelapse",
                            tint = Color.Black,
                            modifier = Modifier.size(28.dp)
                        )
                    } else if (isLongExp) {
                        Icon(
                            Icons.Rounded.ShutterSpeed,
                            contentDescription = "Long Exposure",
                            tint = Color.Black,
                            modifier = Modifier.size(28.dp)
                        )
                    } else if (state.mode == CaptureMode.NIGHT) {
                        Icon(
                            Icons.Rounded.Bedtime,
                            contentDescription = "Night Capture",
                            tint = Color.Black,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(
                        onClick = { viewModel.toggleProDrawer() },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (state.showProDrawer || state.mode == CaptureMode.PRO) AppleGold else GlassSurface)
                            .border(1.dp, SubtleBorder, CircleShape)
                    ) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = "Pro Dial",
                            tint = if (state.showProDrawer || state.mode == CaptureMode.PRO) Color.Black else Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { viewModel.toggleCameraFacing() },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(GlassSurface)
                            .border(1.dp, SubtleBorder, CircleShape)
                    ) {
                        Icon(
                            Icons.Rounded.Cameraswitch,
                            contentDescription = "Switch Lens",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        if (state.isDownloadingUpdate) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 156.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(GlassDark)
                    .border(1.dp, MintOptimal, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.width(220.dp)
                ) {
                    Text(
                        text = "Downloading Update ${(state.updateDownloadProgress * 100f).roundToInt()}%",
                        color = MintOptimal,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    LinearProgressIndicator(
                        progress = { state.updateDownloadProgress.coerceIn(0.02f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = MintOptimal,
                        trackColor = Color.White.copy(alpha = 0.15f)
                    )
                }
            }
        }

        if (showPart20Settings) {
            Part20SettingsSheet(
                state = state,
                viewModel = viewModel,
                onDismiss = { showPart20Settings = false }
            )
        }

        val upd = state.availableUpdate
        if (state.showUpdatePopup && upd != null && !state.isDownloadingUpdate) {
            UpdateAvailablePopupDialog(
                release = upd,
                remindAfterMinutes = state.remindAfterMinutes,
                onUpdateNow = { viewModel.startInAppUpdateNow() },
                onUpdateLater = { viewModel.dismissUpdateLater() },
                onRemindAfterMinutes = { viewModel.scheduleRemindMeAfterMinutes() }
            )
        }
    }
}

@Composable
private fun CineTelemetryCell(label: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.45f),
            fontSize = 7.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
private fun FalseColorLegendPill(onClick: () -> Unit) {
    val swatches = listOf(
        Color(0xFF730FDB) to "0%",
        Color(0xFF144CF5) to "10%",
        Color(0xFF2EDB4D) to "42% GRAY",
        Color(0xFFFF70B8) to "56% SKIN",
        Color(0xFFFFE014) to "88%",
        Color(0xFFFF1414) to "95%+"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xBF07090E))
            .border(1.dp, SubtleBorder, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        swatches.forEach { (col, txt) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(col))
                Text(txt, color = Color.White.copy(alpha = 0.85f), fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LiveStereoAudioVuCard(
    meter: AudioMeterState,
    micTag: String,
    onSwitchMic: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(136.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xB807090E))
            .border(1.dp, if (meter.isClipping) LeicaRed else SubtleBorder, RoundedCornerShape(12.dp))
            .clickable { onSwitchMic() }
            .padding(horizontal = 7.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "MIC $micTag",
                color = CyanPeak,
                fontSize = 8.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold
            )
            val peakDb = max(meter.leftDb, meter.rightDb).roundToInt()
            Text(
                text = if (meter.isClipping) "CLIP!" else "${peakDb}dB",
                color = if (meter.isClipping) LeicaRed else AppleGold,
                fontSize = 8.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }

        // Stereo L / R Segmented dB Peak Bars (Green -> Gold -> Red)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
        ) {
            val w = size.width
            val h = size.height
            val segments = 18
            val gap = 2.5f
            val labelW = 14f
            val usableW = (w - labelW).coerceAtLeast(20f)
            val segW = (usableW - gap * (segments - 1)) / segments.toFloat()
            val barH = (h - 5f) * 0.5f

            fun drawChannelBar(yTop: Float, levelNorm: Float, peakNorm: Float) {
                val litCount = (levelNorm * segments).roundToInt().coerceIn(0, segments)
                val peakIdx = (peakNorm * (segments - 1)).roundToInt().coerceIn(0, segments - 1)
                for (i in 0 until segments) {
                    val x = labelW + i * (segW + gap)
                    val segFrac = i.toFloat() / segments.toFloat()
                    val activeCol = when {
                        segFrac >= 0.85f -> LeicaRed
                        segFrac >= 0.65f -> AppleGold
                        else -> MintOptimal
                    }
                    val col = when {
                        i < litCount -> activeCol
                        i == peakIdx && peakNorm > 0.05f -> Color.White
                        else -> Color.White.copy(alpha = 0.12f)
                    }
                    drawRect(color = col, topLeft = Offset(x, yTop), size = Size(segW, barH))
                }
            }

            drawChannelBar(0f, meter.leftNorm, meter.peakLeftNorm)
            drawChannelBar(barH + 4f, meter.rightNorm, meter.peakRightNorm)
        }
    }
}

@Composable
private fun LiveLumaWaveformCard(
    waveform: WaveformData,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(134.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xC206080E))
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
            Text("WAVEFORM", color = MintOptimal, fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold)
            Text("IRE", color = MutedText, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace)
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            val w = size.width
            val h = size.height
            // 0%, 25%, 50%, 75%, 100% IRE graticule lines
            listOf(0.10f, 0.50f, 0.90f).forEach { frac ->
                val y = h * (1f - frac)
                drawLine(Color.White.copy(alpha = 0.14f), Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            }
            val cols = waveform.columns
            val rows = waveform.rows
            if (waveform.grid.size >= cols * rows) {
                val cellW = w / cols.toFloat()
                val cellH = h / rows.toFloat()
                for (r in 0 until rows) {
                    val yTop = h - (r + 1) * cellH
                    val ireFrac = r.toFloat() / rows.toFloat()
                    val baseCol = when {
                        ireFrac >= 0.92f -> LeicaRed
                        ireFrac >= 0.78f -> AppleGold
                        else -> MintOptimal
                    }
                    for (c in 0 until cols) {
                        val density = waveform.grid[r * cols + c]
                        if (density > 0.06f) {
                            drawRect(
                                color = baseCol.copy(alpha = density.coerceIn(0.15f, 0.95f)),
                                topLeft = Offset(c * cellW, yTop),
                                size = Size(cellW + 0.6f, cellH + 0.6f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveChromaVectorscopeCard(
    vectorscope: VectorscopeData,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(104.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xC206080E))
            .border(1.dp, SubtleBorder, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("VECTOR", color = CyanPeak, fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold)
            Text("SKIN", color = AppleGold, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace)
        }
        Canvas(
            modifier = Modifier
                .size(84.dp)
        ) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val rad = size.minDimension * 0.46f

            // Graticule rings & crosshairs
            drawCircle(Color.White.copy(alpha = 0.18f), radius = rad, center = Offset(cx, cy), style = Stroke(1.2f))
            drawCircle(Color.White.copy(alpha = 0.10f), radius = rad * 0.5f, center = Offset(cx, cy), style = Stroke(1f))
            drawLine(Color.White.copy(alpha = 0.14f), Offset(cx - rad, cy), Offset(cx + rad, cy), strokeWidth = 1f)
            drawLine(Color.White.copy(alpha = 0.14f), Offset(cx, cy - rad), Offset(cx, cy + rad), strokeWidth = 1f)

            // Broadcast Skin-Tone I-Line (upper-left ~123° in Cb/Cr space)
            val skinRad = Math.toRadians(-123.0)
            drawLine(
                color = AppleGold.copy(alpha = 0.72f),
                start = Offset(cx, cy),
                end = Offset(cx + cos(skinRad).toFloat() * rad, cy + sin(skinRad).toFloat() * rad),
                strokeWidth = 1.6f
            )

            // 6 Broadcast Color Target Dots (R, Mg, B, Cy, G, Yl)
            val targets = listOf(
                Triple(0.32f, -0.78f, LeicaRed),
                Triple(0.70f, -0.58f, Color(0xFFFF40D6)),
                Triple(0.74f, 0.25f, Color(0xFF3B82F6)),
                Triple(-0.32f, 0.78f, CyanPeak),
                Triple(-0.70f, 0.58f, MintOptimal),
                Triple(-0.74f, -0.25f, AppleGold)
            )
            targets.forEach { (dx, dy, col) ->
                drawCircle(col.copy(alpha = 0.75f), radius = 2.6f, center = Offset(cx + dx * rad, cy + dy * rad))
            }

            // Live Chroma Scatter Plot
            val bins = vectorscope.bins
            if (vectorscope.grid.size >= bins * bins) {
                val cell = (rad * 2f) / bins.toFloat()
                val left = cx - rad
                val top = cy - rad
                for (by in 0 until bins) {
                    for (bx in 0 until bins) {
                        val d = vectorscope.grid[by * bins + bx]
                        if (d > 0.08f) {
                            drawRect(
                                color = CyanPeak.copy(alpha = d.coerceIn(0.22f, 0.96f)),
                                topLeft = Offset(left + bx * cell, top + by * cell),
                                size = Size(cell + 0.8f, cell + 0.8f)
                            )
                        }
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
            .width(124.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xB307090E))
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
                        .background(if (lowCrush) CyanPeak else Color.White.copy(alpha = 0.25f))
                )
                Text("RGB", color = MutedText, fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (highClip) {
                    Text("CLIP", color = LeicaRed, fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold)
                }
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (highClip) LeicaRed else Color.White.copy(alpha = 0.25f))
                )
            }
        }

        val reuseFillPath = remember { Path() }
        val reuseStrokePath = remember { Path() }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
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
                reuseFillPath.reset()
                reuseFillPath.moveTo(0f, h)
                reuseStrokePath.reset()
                for (i in bins.indices) {
                    val px = i * stepX
                    val py = h - bins[i].coerceIn(0f, 1f) * h
                    reuseFillPath.lineTo(px, py)
                    if (i == 0) reuseStrokePath.moveTo(px, py) else reuseStrokePath.lineTo(px, py)
                }
                reuseFillPath.lineTo(w, h)
                reuseFillPath.close()
                drawPath(reuseFillPath, color = fillColor)
                drawPath(reuseStrokePath, color = strokeColor, style = Stroke(width = 1.3f))
            }

            drawChannelCurve(histogram.blue, Color(0x383B82F6), Color(0xCC60A5FA))
            drawChannelCurve(histogram.green, Color(0x3822C55E), Color(0xCC4ADE80))
            drawChannelCurve(histogram.red, Color(0x38EF4444), Color(0xCCF87171))
            drawChannelCurve(histogram.luma, Color(0x24FFFFFF), Color(0xE6FFFFFF))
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
            strokeWidth = 2.8f,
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
            .border(1.dp, if (active) accent else Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (active) accent else Color.White,
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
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
private fun XiaomiTactileProDrawer(
    params: ProManualParams,
    caps: HardwareCapabilities,
    selectedDial: ProDialParam,
    onSelectDial: (ProDialParam) -> Unit,
    onSelectExposureMode: (ExposurePriorityMode) -> Unit,
    onUpdate: (ProManualParams) -> Unit
) {
    val safeMinEv = caps.evMin.toFloat()
    val safeMaxEv = max(caps.evMin + 1, caps.evMax).toFloat()
    val maxDiopter = max(1.0f, caps.minFocusDistanceDiopters)
    val isoMinF = caps.isoRangeMin.toFloat()
    val isoMaxF = max(caps.isoRangeMin + 50, minOf(caps.isoRangeMax, 6400)).toFloat()

    val shutterIndex = PRO_SHUTTER_PRESETS_NS.indices.minByOrNull { idx ->
        abs(PRO_SHUTTER_PRESETS_NS[idx] - params.shutterSpeedNs)
    } ?: 6

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(GlassDark)
            .border(1.dp, SubtleBorder, RoundedCornerShape(18.dp))
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Exposure Priority Pills: AUTO | S | ISO | M | AF/MF | AWB/WB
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
                        val nextDist = if (isMf) null else (maxDiopter * 0.25f)
                        onUpdate(params.copy(manualFocusDistance = nextDist))
                        if (nextDist != null) onSelectDial(ProDialParam.FOCUS)
                    }
                )
            }
            PillToggle(
                label = if (params.manualWhiteBalance || params.exposureMode == ExposurePriorityMode.MANUAL) "${params.whiteBalanceKelvin}K" else "AWB",
                active = params.manualWhiteBalance || params.exposureMode == ExposurePriorityMode.MANUAL,
                accent = LeicaRed,
                onClick = {
                    val nextWb = !params.manualWhiteBalance
                    onUpdate(params.copy(manualWhiteBalance = nextWb))
                    if (nextWb) onSelectDial(ProDialParam.WB)
                }
            )
        }

        // Xiaomi Leica Parameter Tiles Row (Tap a parameter to attach it to the Tactile Ruler Wheel!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            val dialTabs = buildList {
                if (caps.supportsManualExposureBracket) {
                    add(Triple(ProDialParam.SHUTTER, formatShutterNs(params.shutterSpeedNs), AppleGold))
                    add(Triple(ProDialParam.ISO, "${params.iso}", AppleGold))
                }
                add(Triple(ProDialParam.EV, String.format("%+.1f", params.evCompensation * caps.evStep), Color.White))
                add(Triple(ProDialParam.WB, if (params.manualWhiteBalance || params.exposureMode == ExposurePriorityMode.MANUAL) "${params.whiteBalanceKelvin}K" else "AUTO", LeicaRed))
                if (caps.supportsFocusDistanceControl) {
                    val mfTxt = params.manualFocusDistance?.let { if (it < 0.12f) "∞" else String.format("%.1fD", it) } ?: "AF"
                    add(Triple(ProDialParam.FOCUS, mfTxt, MintOptimal))
                }
            }

            dialTabs.forEach { (param, valTxt, accent) ->
                val active = selectedDial == param
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) accent.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.05f))
                        .border(1.dp, if (active) accent else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable {
                            onSelectDial(param)
                            when (param) {
                                ProDialParam.SHUTTER -> if (params.exposureMode == ExposurePriorityMode.AUTO) onSelectExposureMode(ExposurePriorityMode.SHUTTER_PRIORITY)
                                ProDialParam.ISO -> if (params.exposureMode == ExposurePriorityMode.AUTO) onSelectExposureMode(ExposurePriorityMode.ISO_PRIORITY)
                                ProDialParam.WB -> if (!params.manualWhiteBalance) onUpdate(params.copy(manualWhiteBalance = true))
                                ProDialParam.FOCUS -> if (params.manualFocusDistance == null) onUpdate(params.copy(manualFocusDistance = maxDiopter * 0.25f))
                                else -> {}
                            }
                        }
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = param.shortLabel,
                        color = if (active) accent else MutedText,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = valTxt,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1
                    )
                }
            }
        }

        // Interactive Tactile Tick-Mark Ruler Wheel bound to the active Pro parameter
        when (selectedDial) {
            ProDialParam.SHUTTER -> {
                TactileRulerDial(
                    label = "Shutter Speed (${params.exposureMode.shortLabel})",
                    valueText = formatShutterNs(params.shutterSpeedNs),
                    normalizedValue = shutterIndex.toFloat() / PRO_SHUTTER_PRESETS_NS.lastIndex.toFloat(),
                    accentColor = AppleGold,
                    tickCount = PRO_SHUTTER_PRESETS_NS.size * 2,
                    onNormalizedChange = { n ->
                        val idx = (n * PRO_SHUTTER_PRESETS_NS.lastIndex).roundToInt().coerceIn(0, PRO_SHUTTER_PRESETS_NS.lastIndex)
                        val pickedNs = PRO_SHUTTER_PRESETS_NS[idx].coerceIn(caps.exposureRangeNsMin, caps.exposureRangeNsMax)
                        val nextMode = if (params.exposureMode == ExposurePriorityMode.AUTO) ExposurePriorityMode.SHUTTER_PRIORITY else params.exposureMode
                        onUpdate(params.copy(exposureMode = nextMode, shutterSpeedNs = pickedNs))
                    }
                )
            }
            ProDialParam.ISO -> {
                TactileRulerDial(
                    label = "ISO Sensitivity (${params.exposureMode.shortLabel})",
                    valueText = "ISO ${params.iso}",
                    normalizedValue = ((params.iso - isoMinF) / (isoMaxF - isoMinF).coerceAtLeast(1f)).coerceIn(0f, 1f),
                    accentColor = AppleGold,
                    tickCount = 40,
                    onNormalizedChange = { n ->
                        val nextIso = (isoMinF + n * (isoMaxF - isoMinF)).roundToInt()
                        val nextMode = if (params.exposureMode == ExposurePriorityMode.AUTO) ExposurePriorityMode.ISO_PRIORITY else params.exposureMode
                        onUpdate(params.copy(exposureMode = nextMode, iso = nextIso))
                    }
                )
            }
            ProDialParam.EV -> {
                TactileRulerDial(
                    label = "Exposure Bias",
                    valueText = String.format("%+.1f EV", params.evCompensation * caps.evStep),
                    normalizedValue = ((params.evCompensation - safeMinEv) / (safeMaxEv - safeMinEv).coerceAtLeast(1f)).coerceIn(0f, 1f),
                    accentColor = AppleGold,
                    tickCount = (safeMaxEv - safeMinEv).toInt().coerceIn(12, 36),
                    onNormalizedChange = { n ->
                        val nextEv = (safeMinEv + n * (safeMaxEv - safeMinEv)).roundToInt()
                        onUpdate(params.copy(evCompensation = nextEv))
                    }
                )
            }
            ProDialParam.WB -> {
                TactileRulerDial(
                    label = "White Balance Kelvin",
                    valueText = "${params.whiteBalanceKelvin}K",
                    normalizedValue = ((params.whiteBalanceKelvin - 2800f) / (8500f - 2800f)).coerceIn(0f, 1f),
                    accentColor = LeicaRed,
                    tickCount = 38,
                    onNormalizedChange = { n ->
                        val k = ((2800f + n * (8500f - 2800f)) / 50f).roundToInt() * 50
                        onUpdate(params.copy(whiteBalanceKelvin = k, manualWhiteBalance = true))
                    }
                )
            }
            ProDialParam.FOCUS -> {
                val curMf = (params.manualFocusDistance ?: (maxDiopter * 0.25f)).coerceIn(0f, maxDiopter)
                TactileRulerDial(
                    label = "Manual Focus Pull",
                    valueText = if (curMf < 0.12f) "∞ Infinity" else String.format("%.2f Diopter", curMf),
                    normalizedValue = (curMf / maxDiopter).coerceIn(0f, 1f),
                    accentColor = MintOptimal,
                    tickCount = 44,
                    onNormalizedChange = { n ->
                        onUpdate(params.copy(manualFocusDistance = n * maxDiopter))
                    }
                )
            }
        }
    }
}
