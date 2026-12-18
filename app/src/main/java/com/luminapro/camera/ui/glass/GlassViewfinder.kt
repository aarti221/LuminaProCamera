package com.luminapro.camera.ui.glass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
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
import com.luminapro.camera.model.CameraUiState
import com.luminapro.camera.model.CaptureMode
import com.luminapro.camera.model.DslrAfGrid
import com.luminapro.camera.model.DslrAfPhase
import com.luminapro.camera.model.FocusStatus
import com.luminapro.camera.ui.CameraViewModel
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Full-bleed GPU viewfinder with the Apple/Xiaomi tap-to-focus, drag-EV and
 * long-press AE/AF-lock gesture layer, plus the precision guide canvas
 * (rule-of-thirds grid, horizon level, DSLR 9-point AF array, tracked subjects,
 * focus reticle and the vertical EV rail).
 *
 * The OpenGL surface plumbing is identical to the legacy CameraScreen:
 * gpuViewRef must never become a DisposableEffect key, otherwise the
 * brand-new view's onDispose runs immediately and abandons its SurfaceTexture.
 */
@Composable
fun GlassViewfinder(
    viewModel: CameraViewModel,
    state: CameraUiState,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val activeCustomLutData by viewModel.activeCustomLutData.collectAsState()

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
            (state.mode == CaptureMode.CINEMATIC_VIDEO || state.aiCompositionEnabled ||
                state.lockedPersonId != null || state.dslrAf.enabled)
        gpuViewRef?.setAnalysisEnabled(needsAiFrames)
    }

    // Decouple the OpenGL camera stream FPS from the 120Hz Compose choreographer.
    LaunchedEffect(gpuViewRef, state.mode, state.videoFps) {
        val camHintFps = if (state.mode == CaptureMode.CINEMATIC_VIDEO && state.videoFps >= 60) 60f else 30f
        gpuViewRef?.setCameraStreamFpsHint(camHintFps)
    }

    // NOTE: gpuViewRef must NOT be a DisposableEffect key (see class doc).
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
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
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
                                viewModel.onExposureSwipeDelta(totalDy / viewH, startNx, startNy)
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
        val palette = LocalGlassPalette.current
        val gold = palette.gold
        val mint = palette.mint
        val red = palette.red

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

        // Precision guides: grid, horizon, DSLR AF array, subject tracks, reticle & EV rail.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            if (state.showGrid) {
                val gridColor = Color.White.copy(alpha = 0.19f)
                drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.2f)
                drawLine(gridColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = 1.2f)
                drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.2f)
                drawLine(gridColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = 1.2f)

                val isLevel = abs(rollDegrees) < 2.2f
                val lvlColor = if (isLevel) mint else gold.copy(alpha = 0.85f)
                val cx = w / 2f
                val cy = h / 2f
                drawLine(Color.White.copy(alpha = 0.35f), Offset(cx - 88f, cy), Offset(cx - 56f, cy), strokeWidth = 2f)
                drawLine(Color.White.copy(alpha = 0.35f), Offset(cx + 56f, cy), Offset(cx + 88f, cy), strokeWidth = 2f)
                drawLine(lvlColor, Offset(cx - 46f, cy), Offset(cx + 46f, cy), strokeWidth = 2.8f, cap = StrokeCap.Round)
            }

            // 9-point DSLR AF diamond grid
            val dslr = state.dslrAf
            val showDslrArray = dslr.enabled &&
                state.mode != CaptureMode.CINEMATIC_VIDEO && state.mode != CaptureMode.TIMELAPSE &&
                !fe.isVisible &&
                !fe.isAeAfLocked &&
                state.manualParams.manualFocusDistance == null &&
                (dslr.phase != DslrAfPhase.STANDBY || state.hudStyle != com.luminapro.camera.model.HudStyle.APPLE_CLEAN)

            if (showDslrArray) {
                val baseSquare = 38f
                DslrAfGrid.POINTS.forEach { pt ->
                    val px = pt.normX * w
                    val py = pt.normY * h
                    val isLockedPt = (dslr.phase == DslrAfPhase.LOCKED && dslr.lockedIndices.contains(pt.index))
                    val isTrackedPt = dslr.trackedIndices.contains(pt.index)

                    if (dslr.phase == DslrAfPhase.LOCKED && !isLockedPt) {
                        drawCircle(Color.White.copy(alpha = 0.14f), radius = 2.5f, center = Offset(px, py))
                    } else {
                        val sqScale = when {
                            isLockedPt -> 1.0f
                            dslr.phase == DslrAfPhase.SCANNING && isTrackedPt -> 1.15f
                            else -> 1.0f
                        }
                        val halfSq = (baseSquare * sqScale) * 0.5f
                        val sqColor = when {
                            isLockedPt -> mint
                            dslr.phase == DslrAfPhase.SCANNING && isTrackedPt -> gold
                            dslr.phase == DslrAfPhase.SCANNING -> Color.White.copy(alpha = 0.48f)
                            isTrackedPt -> gold.copy(alpha = 0.72f)
                            else -> Color.White.copy(alpha = 0.24f)
                        }
                        val sw = when {
                            isLockedPt -> 3.6f
                            isTrackedPt -> 2.4f
                            else -> 1.5f
                        }
                        if (isLockedPt) {
                            drawRect(
                                color = mint.copy(alpha = 0.24f),
                                topLeft = Offset(px - halfSq - 5f, py - halfSq - 5f),
                                size = Size((halfSq + 5f) * 2f, (halfSq + 5f) * 2f),
                                style = Stroke(width = 3f)
                            )
                        }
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
                val boxColor = if (person.isLocked) gold else Color.White.copy(alpha = 0.65f)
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
                    fe.isAeAfLocked -> gold
                    fe.focusStatus == FocusStatus.FOCUSED -> gold
                    fe.focusStatus == FocusStatus.FAILED -> red
                    else -> gold.copy(alpha = 0.9f)
                }

                if (fe.isAeAfLocked) {
                    val outerPad = 12f
                    drawRect(
                        color = gold.copy(alpha = 0.50f),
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
                    drawCircle(color = gold, radius = 4.5f, center = Offset(cx, cy))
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
                    drawLine(gold.copy(alpha = railAlpha), Offset(sliderX, trackTop), Offset(sliderX, sunY - gap), strokeWidth = 2.8f, cap = StrokeCap.Round)
                }
                if (sunY + gap < trackBottom) {
                    drawLine(gold.copy(alpha = railAlpha), Offset(sliderX, sunY + gap), Offset(sliderX, trackBottom), strokeWidth = 2.8f, cap = StrokeCap.Round)
                }
                drawExposureSunIcon(Offset(sliderX, sunY), sunRadius, gold)
            }
        }

        if (fe.isVisible && (fe.isDraggingExposure || fe.evIndex != 0 || fe.isAeAfLocked)) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 150.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(LocalGlassPalette.current.sheet)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val prefix = if (fe.isAeAfLocked) "AE/AF LOCK · " else ""
                Text(
                    text = prefix + String.format("%+.1f EV", fe.evStops),
                    color = LocalGlassPalette.current.gold,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}

private fun DrawScope.drawExposureSunIcon(center: Offset, radius: Float, color: Color) {
    drawCircle(color = color, radius = radius * 0.42f, center = center)
    val rayInner = radius * 0.60f
    val rayOuter = radius
    for (i in 0 until 8) {
        val ang = Math.PI / 4.0 * i
        val dx = kotlin.math.cos(ang).toFloat()
        val dy = kotlin.math.sin(ang).toFloat()
        drawLine(
            color = color,
            start = Offset(center.x + dx * rayInner, center.y + dy * rayInner),
            end = Offset(center.x + dx * rayOuter, center.y + dy * rayOuter),
            strokeWidth = 2.2f,
            cap = StrokeCap.Round
        )
    }
}
