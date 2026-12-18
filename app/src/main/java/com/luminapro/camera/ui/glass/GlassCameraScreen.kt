package com.luminapro.camera.ui.glass

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ShutterSpeed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminapro.camera.model.CameraUiState
import com.luminapro.camera.model.CaptureMode
import com.luminapro.camera.model.CinemaScopeMode
import com.luminapro.camera.model.FlashSetting
import com.luminapro.camera.model.HudStyle
import com.luminapro.camera.model.OutputFormat
import com.luminapro.camera.model.SelfTimerOption
import com.luminapro.camera.model.VideoDynamicRange
import com.luminapro.camera.ui.CameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Glass camera home screen, binding the web-prototype layout (7-square top
 * capsule, telemetry chips, scopes/VU stack, module rail + contextual strip,
 * mode pills, lens zoom row, shutter deck) to the real [CameraViewModel].
 */
@Composable
fun GlassCameraScreen(
    viewModel: CameraViewModel,
    hudRevealed: Boolean = true,
    onReplayLaunch: () -> Unit = {},
    onOpenGallery: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val galleryItems by viewModel.galleryItems.collectAsState()
    val haptics = LocalHapticFeedback.current
    val palette = LocalGlassPalette.current

    var selectedModule by remember { mutableStateOf<GlassModule?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    BackHandler(enabled = showSettings || selectedModule != null) {
        when {
            showSettings -> showSettings = false
            selectedModule != null -> selectedModule = null
        }
    }

    val topHudAlpha by animateFloatAsState(if (hudRevealed) 1f else 0f, tween(420), label = "topHudAlpha")
    val topHudOffset by animateDpAsState(if (hudRevealed) 0.dp else (-18).dp, spring(stiffness = Spring.StiffnessMediumLow), label = "topHudOffset")
    val botHudAlpha by animateFloatAsState(if (hudRevealed) 1f else 0f, tween(480, delayMillis = 80), label = "botHudAlpha")
    val botHudOffset by animateDpAsState(if (hudRevealed) 0.dp else 22.dp, spring(stiffness = Spring.StiffnessMediumLow), label = "botHudOffset")

    // Live last-capture thumbnail for the gallery button.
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

    fun openModule(module: GlassModule) {
        selectedModule = module
        viewModel.closeTopToolsDrawer()
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Box(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        GlassViewfinder(viewModel = viewModel, state = state, modifier = Modifier.fillMaxSize())

        // Subtle vignette over the preview.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.28f)),
                        radius = 1200f
                    )
                )
        )

        // ---------------- Top: capsule + telemetry + badges ----------------
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .offset(y = topHudOffset)
                .graphicsLayer { alpha = topHudAlpha }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            GlassTopCapsule(
                state = state,
                viewModel = viewModel,
                onOpenSettings = { showSettings = true }
            )
            GlassTelemetryRow(state = state)
            if (state.focusExposure.isAeAfLocked) {
                GlassChip("AE/AF LOCK · TAP TO RELEASE", tone = GlassTone.MINT, onClick = { viewModel.unlockAeAfLock() })
            }
            if (state.trackedPeople.isNotEmpty()) {
                GlassChip(
                    "DEPTH SUBJECT · ${state.trackedPeople.size} PERSON${if (state.trackedPeople.size > 1) "S" else ""}",
                    tone = GlassTone.CYAN,
                    onClick = { viewModel.clearPersonLock() }
                )
            }
        }

        // Viewfinder badges (left, below capsule).
        val badges = vfBadges(state)
        if (badges.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 12.dp, top = 118.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                badges.take(4).forEach { (text, tone) -> GlassChip(text, tone = tone) }
            }
        }

        // Scope / VU stack (left).
        GlassScopeStack(
            state = state,
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 12.dp, top = 196.dp)
        )

        // Tools drawer (below top bar).
        if (state.showTopToolsDrawer) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 64.dp)
                    .fillMaxWidth()
            ) {
                GlassToolsDrawer(
                    state = state,
                    viewModel = viewModel,
                    onClose = { viewModel.closeTopToolsDrawer() },
                    onOpenModule = { module -> openModule(module) }
                )
            }
        }

        // Update downloading pill.
        if (state.isDownloadingUpdate) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 120.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.sheet)
                    .border(1.dp, palette.mint.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(220.dp)) {
                    Text(
                        "Downloading update ${(state.updateDownloadProgress * 100).roundToInt()}%",
                        color = palette.mint,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    GlassProgressBar(state.updateDownloadProgress, tone = GlassTone.MINT)
                }
            }
        }

        // Panorama HUD.
        if (state.panoramaState.isActive) {
            val ps = state.panoramaState
            val pct = (ps.frameCount.toFloat() / ps.maxFrames.coerceAtLeast(1) * 100f).roundToInt()
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 18.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xE6040C10))
                    .border(1.dp, palette.cyan.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("PANORAMA SWEEP", color = palette.cyan, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Text("$pct%", color = palette.cyan, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    }
                    GlassProgressBar(ps.frameCount.toFloat() / ps.maxFrames.coerceAtLeast(1), tone = GlassTone.CYAN)
                    Text(ps.statusText, color = Color.White.copy(alpha = 0.7f), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                    if (ps.frameCount >= 2) {
                        GlassPill("FINISH & STITCH", active = true, tone = GlassTone.GOLD) { viewModel.finishPanoramaSweep() }
                    }
                }
            }
        }

        // Processing card.
        if (state.isProcessing && !state.panoramaState.isActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 30.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xEB080A0F))
                    .border(1.dp, palette.gold.copy(alpha = 0.42f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 18.dp, vertical = 20.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                    Text(state.processingTitle.ifBlank { "PROCESSING" }, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    if (state.processingSubtitle.isNotBlank()) {
                        Text(state.processingSubtitle, color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    }
                    GlassProgressBar(state.processingProgress)
                }
            }
        }

        // Self-timer countdown.
        if (state.countdownRemainingSec > 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f))
                    .clickable { viewModel.cancelSelfTimer() },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .size(170.dp)
                        .clip(CircleShape)
                        .background(Color(0xE606080C))
                        .border(2.5.dp, palette.gold.copy(alpha = 0.55f), CircleShape)
                        .padding(12.dp)
                ) {
                    Text("${state.countdownRemainingSec}", color = Color.White, fontSize = 66.sp, fontWeight = FontWeight.ExtraBold)
                    Text("SELF-TIMER · TAP TO CANCEL", color = Color.White, fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            }
        }

        // ---------------- Bottom deck ----------------
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .offset(y = botHudOffset)
                .graphicsLayer { alpha = botHudAlpha }
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, palette.bg.copy(alpha = 0.82f), palette.bg)
                    )
                )
                .navigationBarsPadding()
                .padding(top = 14.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            selectedModule?.let { module ->
                if (modulesForMode(state.mode).contains(module)) {
                    GlassModuleStrip(
                        state = state,
                        viewModel = viewModel,
                        module = module,
                        onClose = { selectedModule = null }
                    )
                }
            }

            // Module rail.
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                modulesForMode(state.mode).forEach { module ->
                    GlassModuleTile(state, module) { openModule(module) }
                }
                GlassSq(icon = Icons.Rounded.Add, label = "MORE", active = state.showTopToolsDrawer, tone = GlassTone.CYAN) {
                    viewModel.toggleTopToolsDrawer()
                }
            }

            // Focused main mode pills (PHOTO, CINEMATIC, PORTRAIT) — other modes open from MORE
            val mainModes = listOf(CaptureMode.PHOTO, CaptureMode.CINEMATIC_VIDEO, CaptureMode.PORTRAIT_8F)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                mainModes.forEach { mode ->
                    val active = state.mode == mode
                    val recording = (mode == CaptureMode.CINEMATIC_VIDEO && state.isRecordingVideo) ||
                        (mode == CaptureMode.TIMELAPSE && state.isRecordingTimelapse)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (active) palette.gold else Color.Transparent)
                            .border(1.dp, if (active) palette.gold else Color.Transparent, RoundedCornerShape(20.dp))
                            .clickable { viewModel.setMode(mode) }
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (recording) "● REC" else glassModePillLabel(mode),
                            color = when {
                                recording -> palette.red
                                active -> Color.Black
                                else -> Color.White.copy(alpha = 0.52f)
                            },
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                    }
                }
            }

            // Zoom row.
            GlassZoomRow(state = state, viewModel = viewModel)

            // Shutter row.
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 26.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Gallery thumbnail.
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.glass2)
                        .border(1.5.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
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
                        if (latestMedia?.isVideo == true) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    } else {
                        Icon(Icons.Rounded.PhotoCamera, contentDescription = "Gallery", tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                }

                GlassShutter(state = state, viewModel = viewModel)

                // Side button: PRO dial shortcut / camera flip.
                if (state.mode == CaptureMode.PRO) {
                    GlassSq(icon = Icons.Rounded.Tune, label = "DIAL", value = state.manualParams.exposureMode.shortLabel, active = true, tone = GlassTone.GOLD) {
                        openModule(GlassModule.PRO_DIAL)
                    }
                } else {
                    GlassSq(icon = Icons.Rounded.Cameraswitch, label = "FLIP") {
                        viewModel.toggleCameraFacing()
                    }
                }
            }
        }

        // Toast above the deck.
        state.statusToast?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 252.dp, start = 20.dp, end = 20.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xEB0E1016))
                    .border(1.dp, palette.stroke, RoundedCornerShape(16.dp))
                    .padding(horizontal = 15.dp, vertical = 10.dp)
            ) {
                Text(msg, color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (showSettings) {
            GlassCompleteSettingsSheet(
                viewModel = viewModel,
                onDismiss = { showSettings = false }
            )
        }

        val upd = state.availableUpdate
        if (state.showUpdatePopup && upd != null && !state.isDownloadingUpdate) {
            GlassUpdateDialog(
                state = state,
                viewModel = viewModel,
                onDismiss = { viewModel.dismissUpdateLater() }
            )
        }
    }
}

private fun glassModePillLabel(mode: CaptureMode): String = when (mode) {
    CaptureMode.SUPER_RES_8K -> "SUPER-RES"
    CaptureMode.PORTRAIT_8F -> "PORTRAIT"
    CaptureMode.LONG_EXPOSURE -> "LONG EXP"
    else -> mode.label
}

@Composable
private fun GlassTopCapsule(state: CameraUiState, viewModel: CameraViewModel, onOpenSettings: () -> Unit) {
    val p = LocalGlassPalette.current
    val isVideo = state.mode == CaptureMode.CINEMATIC_VIDEO || state.mode == CaptureMode.TIMELAPSE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(p.glass)
            .border(1.dp, p.stroke, RoundedCornerShape(26.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left group: Format & Sensor/FPS
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassSq(
                icon = if (isVideo) Icons.Rounded.MovieCreation else Icons.Rounded.PhotoCamera,
                value = if (isVideo) state.videoDynamicRange.label else formatShort(state.outputFormat),
                active = if (isVideo) state.videoDynamicRange != VideoDynamicRange.SDR else state.outputFormat != OutputFormat.JPEG,
                size = 42.dp, radius = 13.dp, iconSize = 15.dp
            ) {
                if (isVideo) viewModel.cycleVideoDynamicRange() else viewModel.cycleOutputFormat()
            }
            GlassSq(
                icon = Icons.Rounded.ShutterSpeed,
                value = if (isVideo) "${state.videoFps}" else if (state.useMaxSensorArea) "${state.capabilities.maxSensorMegapixels.toInt()}MP" else "STD",
                active = if (isVideo) state.videoFps != 30 else state.useMaxSensorArea,
                size = 42.dp, radius = 13.dp, iconSize = 15.dp
            ) {
                if (isVideo) viewModel.toggleVideoFps() else viewModel.toggleMaxSensorArea()
            }
        }

        // Center badge: Active mode & HUD style in clean white
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                .clickable { viewModel.cycleHudStyle() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${state.mode.label} · ${state.hudStyle.label}",
                color = Color.White,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }

        // Right group: Flash, Timer, More Drawer, Settings
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassSq(
                icon = when (state.flash) {
                    FlashSetting.OFF -> Icons.Rounded.FlashOff
                    FlashSetting.AUTO -> Icons.Rounded.FlashAuto
                    FlashSetting.ON -> Icons.Rounded.FlashOn
                },
                value = state.flash.label,
                active = state.flash != FlashSetting.OFF,
                size = 42.dp, radius = 13.dp, iconSize = 15.dp
            ) { viewModel.cycleFlash() }
            GlassSq(
                icon = Icons.Rounded.Timer,
                value = if (state.selfTimer == SelfTimerOption.OFF) "OFF" else state.selfTimer.label,
                active = state.selfTimer != SelfTimerOption.OFF,
                size = 42.dp, radius = 13.dp, iconSize = 15.dp
            ) { viewModel.cycleSelfTimer() }
            GlassSq(
                icon = Icons.Rounded.Tune,
                value = "MORE",
                active = state.showTopToolsDrawer,
                size = 42.dp, radius = 13.dp, iconSize = 15.dp
            ) { viewModel.toggleTopToolsDrawer() }
            GlassSq(
                icon = Icons.Rounded.Settings,
                value = "SET",
                active = false,
                size = 42.dp, radius = 13.dp, iconSize = 15.dp
            ) { onOpenSettings() }
        }
    }
}

@Composable
private fun GlassTelemetryRow(state: CameraUiState) {
    val chips = telemetryChips(state)
    if (chips.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        chips.forEach { (text, tone, onClick) ->
            GlassChip(text, tone = tone, onClick = onClick)
        }
    }
}

private fun telemetryChips(state: CameraUiState): List<Triple<String, GlassTone, (() -> Unit)?>> {
    val out = mutableListOf<Triple<String, GlassTone, (() -> Unit)?>>()
    val lens = state.capabilities.availableLenses.firstOrNull { it.id == state.selectedLensId }
    val focal = lens?.focalLength35mm ?: state.capabilities.activeLensFocal35mm
    val fe = state.focusExposure
    val isoText = fe.liveIso?.let { "ISO $it" }
    val shutterText = fe.liveExposureNs?.let { formatShutterNs(it) }

    if (state.isRecordingVideo) {
        val mins = state.recordingElapsedSec / 60
        val secs = state.recordingElapsedSec % 60
        out.add(Triple(String.format("REC %02d:%02d", mins, secs), GlassTone.RED, null))
        out.add(Triple("${state.videoResolution.label} ${state.videoFps}fps", GlassTone.GOLD, null))
        out.add(Triple(state.videoDynamicRange.label, GlassTone.GOLD, null))
    }
    if (state.isRecordingTimelapse) {
        val mins = state.timelapseElapsedSec / 60
        val secs = state.timelapseElapsedSec % 60
        out.add(Triple(String.format("TL %02d:%02d · %df", mins, secs, state.timelapseFramesCaptured), GlassTone.CYAN, null))
    }

    when (state.mode) {
        CaptureMode.CINEMATIC_VIDEO -> {
            out.add(Triple("${state.videoResolution.label} ${state.videoFps}", GlassTone.GOLD, null))
            out.add(Triple(state.videoDynamicRange.label, if (state.videoDynamicRange == VideoDynamicRange.SDR) GlassTone.NEUTRAL else GlassTone.GOLD, null))
            out.add(Triple("SHUTTER ${state.cinemaShutterAngle.label}", GlassTone.CYAN, null))
            isoText?.let { out.add(Triple(it, GlassTone.NEUTRAL, null)) }
            out.add(Triple("${state.videoBitrateMbps} Mbps", GlassTone.NEUTRAL, null))
            out.add(Triple("${focal}mm", GlassTone.NEUTRAL, null))
        }
        CaptureMode.PRO -> {
            val mp = state.manualParams
            out.add(Triple("MANUAL", GlassTone.GOLD, null))
            if (shutterText != null) out.add(Triple("S $shutterText", GlassTone.NEUTRAL, null))
            isoText?.let { out.add(Triple(it, GlassTone.NEUTRAL, null)) }
            if (mp.manualWhiteBalance) out.add(Triple("WB ${mp.whiteBalanceKelvin}K", GlassTone.NEUTRAL, null))
            mp.manualFocusDistance?.let { out.add(Triple("MF ${String.format("%.2fD", it)}", GlassTone.NEUTRAL, null)) }
            out.add(Triple("EV ${String.format("%+.1f", fe.evStops)}", GlassTone.CYAN, null))
            out.add(Triple("${formatShort(state.outputFormat)} ${state.capabilities.maxSensorMegapixels.toInt()}MP", GlassTone.NEUTRAL, null))
            out.add(Triple("${focal}mm", GlassTone.NEUTRAL, null))
        }
        CaptureMode.NIGHT -> {
            out.add(Triple("NIGHT · ${state.nightProfile.frameCount}F", GlassTone.GOLD, null))
            isoText?.let { out.add(Triple(it, GlassTone.NEUTRAL, null)) }
            out.add(Triple(if (state.lowLightBoostEnabled) "BOOST ON" else "BOOST OFF", if (state.lowLightBoostEnabled) GlassTone.GOLD else GlassTone.NEUTRAL, null))
        }
        CaptureMode.SUPER_RES_8K -> {
            out.add(Triple("8K · ${state.superResFrameCount}F", GlassTone.GOLD, null))
            out.add(Triple(if (state.hdrBracketingEnabled) "ULTRA HDR" else "SDR", GlassTone.NEUTRAL, null))
            out.add(Triple("${focal}mm", GlassTone.NEUTRAL, null))
        }
        CaptureMode.PORTRAIT_8F -> {
            out.add(Triple("PORTRAIT · ${state.portraitBokehStyle.label.uppercase()}", GlassTone.GOLD, null))
            out.add(Triple("f/${state.portraitFStop}", GlassTone.NEUTRAL, null))
            out.add(Triple("${focal}mm", GlassTone.NEUTRAL, null))
        }
        CaptureMode.LONG_EXPOSURE -> {
            if (state.isCapturingLongExposure) {
                out.add(Triple("LONG EXP · CAPTURING", GlassTone.GOLD, null))
            } else {
                out.add(Triple(state.longExposureStyle.shortTag, GlassTone.GOLD, null))
                out.add(Triple(state.longExposureFrames.label, GlassTone.NEUTRAL, null))
                out.add(Triple("ND ${(state.betaUi.longExpNdStrength * 100).roundToInt()}%", GlassTone.NEUTRAL, null))
            }
        }
        CaptureMode.TIMELAPSE -> {
            out.add(Triple("EVERY ${state.timelapseInterval.label}", GlassTone.CYAN, null))
            out.add(Triple(if (state.hdrBracketingEnabled) "HDR" else "SDR", GlassTone.NEUTRAL, null))
        }
        CaptureMode.PHOTO -> {
            out.add(Triple("${formatShort(state.outputFormat)}", GlassTone.GOLD, null))
            out.add(Triple("${state.capabilities.maxSensorMegapixels.toInt()}MP", GlassTone.NEUTRAL, null))
            shutterText?.let { out.add(Triple(it, GlassTone.NEUTRAL, null)) }
            isoText?.let { out.add(Triple(it, GlassTone.NEUTRAL, null)) }
            out.add(Triple("EV ${String.format("%+.1f", fe.evStops)}", GlassTone.CYAN, null))
            out.add(Triple("${focal}mm", GlassTone.NEUTRAL, null))
            if (state.motionPhotoConfig.enabled) out.add(Triple("MOTION ${state.motionPhotoConfig.clipDurationSec}s", GlassTone.CYAN, null))
        }
    }

    if (state.hudStyle != HudStyle.APPLE_CLEAN || state.isRecordingVideo || fe.isAeAfLocked) {
        out.add(Triple("${state.activeRefreshRateHz}Hz", GlassTone.NEUTRAL, null))
    }
    return out
}

private fun formatShutterNs(ns: Long): String {
    val sec = ns / 1_000_000_000.0
    return if (sec >= 1.0) String.format("%.1fs", sec)
    else "1/${(1.0 / sec).roundToInt()}s"
}

private fun vfBadges(state: CameraUiState): List<Pair<String, GlassTone>> {
    val out = mutableListOf<Pair<String, GlassTone>>()
    if (state.isFrontCamera) out.add("FRONT CAM" to GlassTone.NEUTRAL)
    if (state.mode == CaptureMode.CINEMATIC_VIDEO && state.videoDynamicRange == VideoDynamicRange.LOG) {
        out.add("LOG · 10-BIT" to GlassTone.GOLD)
    }
    if (state.mode == CaptureMode.CINEMATIC_VIDEO && state.videoDynamicRange == VideoDynamicRange.HLG10) {
        out.add("HLG 10-BIT" to GlassTone.GOLD)
    }
    if (state.mode == CaptureMode.CINEMATIC_VIDEO && state.anamorphicMode != com.luminapro.camera.model.AnamorphicMode.OFF) {
        out.add("${state.anamorphicMode.squeezeFactor}× ANAMORPHIC" to GlassTone.CYAN)
    }
    if (state.mode == CaptureMode.SUPER_RES_8K) out.add("SUPER RES · ${state.superResFrameCount}F FUSION" to GlassTone.GOLD)
    if (state.mode == CaptureMode.NIGHT) out.add("NIGHT STACK · ${state.nightProfile.frameCount}F" to GlassTone.GOLD)
    if (state.mode == CaptureMode.PORTRAIT_8F) out.add("PORTRAIT · ${state.portraitBokehStyle.label.uppercase()}" to GlassTone.GOLD)
    if (state.mode == CaptureMode.LONG_EXPOSURE) out.add("LONG EXP · ${state.longExposureStyle.shortTag}" to GlassTone.GOLD)
    if (state.motionPhotoConfig.enabled) out.add("MOTION PHOTO · ${state.motionPhotoConfig.clipDurationSec}s" to GlassTone.CYAN)
    if (state.selfTimer != SelfTimerOption.OFF) out.add("TIMER ${state.selfTimer.label}" to GlassTone.GOLD)
    if (state.outputFormat == OutputFormat.RAW_PLUS_JPEG && state.ultraHdrEnabled) out.add("RAW+ · ULTRA HDR" to GlassTone.GOLD)
    return out
}

@Composable
private fun GlassScopeStack(state: CameraUiState, modifier: Modifier = Modifier) {
    val p = LocalGlassPalette.current
    val showScope = state.scopeMode != CinemaScopeMode.OFF
    val showHist = state.mode == CaptureMode.PRO && state.showHistogram
    val showVu = state.mode == CaptureMode.CINEMATIC_VIDEO
    if (!showScope && !showHist && !showVu) return

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (showScope || showHist) {
            val title = when {
                showHist && state.scopeMode == CinemaScopeMode.OFF -> "LIVE HISTOGRAM · RGB"
                else -> "SCOPE · ${state.scopeMode.shortTag}"
            }
            val value = if (state.anamorphicMode != com.luminapro.camera.model.AnamorphicMode.OFF) {
                "${state.anamorphicMode.squeezeFactor}×"
            } else "REC.709"
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xB8080A0F))
                    .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.width(140.dp)) {
                    Text(title, color = Color.White, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Text(value, color = p.text, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
                Canvas(modifier = Modifier.size(width = 140.dp, height = 78.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.4f))) {
                    val mode = if (state.scopeMode == CinemaScopeMode.OFF) CinemaScopeMode.RGB_HISTOGRAM else state.scopeMode
                    when (mode) {
                        CinemaScopeMode.RGB_HISTOGRAM -> drawRgbHistogram(state)
                        CinemaScopeMode.LUMA_WAVEFORM -> drawWaveform(state)
                        CinemaScopeMode.CHROMA_VECTORSCOPE -> drawVectorscope(state)
                        CinemaScopeMode.OFF -> drawRgbHistogram(state)
                    }
                }
            }
        }

        if (showVu) {
            val meter = state.audioMeter
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xB8080A0F))
                    .border(1.dp, p.stroke, RoundedCornerShape(14.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.width(140.dp)) {
                    Text("VU · AUDIO", color = Color.White, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Text("${if (state.audioConfig.gainDb > 0) "+" else ""}${state.audioConfig.gainDb} dB", color = p.text, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                    VuChannel("L", meter.leftNorm, meter.peakLeftNorm, p)
                    VuChannel("R", meter.rightNorm, meter.peakRightNorm, p)
                    Text("dBFS\n48k", color = p.muted, fontSize = 7.sp, fontFamily = FontFamily.Monospace, lineHeight = 9.sp)
                }
            }
        }
    }
}

@Composable
private fun VuChannel(label: String, norm: Float, peak: Float, palette: com.luminapro.camera.ui.glass.GlassPalette) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
            modifier = Modifier
                .width(22.dp)
                .height(58.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(Color.White.copy(alpha = 0.08f))
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height((58 * norm.coerceIn(0f, 1f)).dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(palette.mint, palette.gold, palette.red)
                        )
                    )
            )
            if (peak > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = (58 * peak.coerceIn(0f, 1f)).dp)
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(Color.White)
                )
            }
        }
        Text(label, color = LocalGlassPalette.current.muted, fontSize = 7.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRgbHistogram(state: CameraUiState) {
    val hist = state.histogram
    fun curve(bins: FloatArray, color: Color) {
        val maxVal = bins.maxOrNull()?.coerceAtLeast(0.001f) ?: 1f
        val path = Path()
        bins.forEachIndexed { index, value ->
            val x = index.toFloat() / (bins.size - 1).coerceAtLeast(1) * size.width
            val y = size.height - (value / maxVal) * size.height
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.lineTo(size.width, size.height)
        path.lineTo(0f, size.height)
        path.close()
        drawPath(path, color.copy(alpha = 0.35f))
        drawPath(path, color, style = Stroke(width = 1.5f))
    }
    curve(hist.red, Color(0xFFE31E24))
    curve(hist.green, Color(0xFF32D74B))
    curve(hist.blue, Color(0xFF00E5FF))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWaveform(state: CameraUiState) {
    val wave = state.waveform
    val cols = wave.columns.coerceAtLeast(1)
    val rows = wave.rows.coerceAtLeast(1)
    val cellW = size.width / cols
    val cellH = size.height / rows
    for (c in 0 until cols) {
        for (r in 0 until rows) {
            val v = wave.grid.getOrElse(r * cols + c) { 0f }
            if (v > 0.04f) {
                val x = c * cellW + cellW / 2f
                val y = size.height - (r * cellH + cellH / 2f)
                drawCircle(
                    color = Color(0xFF00E5FF).copy(alpha = (v.coerceIn(0f, 1f) * 0.9f).coerceAtLeast(0.2f)),
                    radius = (cellW * 0.32f).coerceAtLeast(0.8f),
                    center = Offset(x, y)
                )
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawVectorscope(state: CameraUiState) {
    val vec = state.vectorscope
    val bins = vec.bins.coerceAtLeast(1)
    val cellW = size.width / bins
    val cellH = size.height / bins
    for (x in 0 until bins) {
        for (y in 0 until bins) {
            val v = vec.grid.getOrElse(y * bins + x) { 0f }
            if (v > 0.04f) {
                drawRect(
                    color = Color(0xFF32D74B).copy(alpha = (v.coerceIn(0f, 1f) * 0.85f).coerceAtLeast(0.15f)),
                    topLeft = Offset(x * cellW, size.height - (y + 1) * cellH),
                    size = androidx.compose.ui.geometry.Size(cellW * 0.8f, cellH * 0.8f)
                )
            }
        }
    }
    val cx = size.width / 2f
    val cy = size.height / 2f
    drawLine(Color.White.copy(alpha = 0.3f), Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 1f)
    drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, cy), Offset(size.width, cy), strokeWidth = 1f)
}

@Composable
private fun GlassZoomRow(state: CameraUiState, viewModel: CameraViewModel) {
    val lenses = state.capabilities.availableLenses
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (lenses.isNotEmpty()) {
            lenses.forEach { lens ->
                val selected = (state.selectedLensId == lens.id) ||
                    (state.selectedLensId == null && abs(state.zoomRatio - lens.zoomRatio) < 0.25f)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(15.dp))
                        .background(if (selected) LocalGlassPalette.current.gold else Color.White.copy(alpha = 0.07f))
                        .border(1.dp, if (selected) LocalGlassPalette.current.gold else Color.White.copy(alpha = 0.12f), RoundedCornerShape(15.dp))
                        .clickable { viewModel.selectLens(lens) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        lens.lensTag,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            val selectedLens = lenses.firstOrNull { it.id == state.selectedLensId }
                ?: lenses.minByOrNull { abs(it.zoomRatio - state.zoomRatio) }
            Spacer(Modifier.width(2.dp))
            GlassChip(if (state.isFrontCamera) "FRONT" else (selectedLens?.label ?: "${state.capabilities.activeLensFocal35mm}mm"))
        } else {
            listOf(0.6f, 1f, 2f, 5f).forEach { z ->
                val selected = abs(state.zoomRatio - z) < 0.25f
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(15.dp))
                        .background(if (selected) LocalGlassPalette.current.gold else Color.White.copy(alpha = 0.07f))
                        .border(1.dp, if (selected) LocalGlassPalette.current.gold else Color.White.copy(alpha = 0.12f), RoundedCornerShape(15.dp))
                        .clickable { viewModel.setZoom(z) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        if (z == 1f) "1×" else "${z}×",
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.width(2.dp))
            GlassChip("${state.capabilities.activeLensFocal35mm}mm")
        }
    }
}

@Composable
private fun GlassShutter(state: CameraUiState, viewModel: CameraViewModel) {
    val palette = LocalGlassPalette.current
    val haptics = LocalHapticFeedback.current
    val isVideo = state.mode == CaptureMode.CINEMATIC_VIDEO
    val isTimelapse = state.mode == CaptureMode.TIMELAPSE
    val isLongExp = state.mode == CaptureMode.LONG_EXPOSURE
    val isActivelyRecording = state.isRecordingVideo || state.isRecordingTimelapse || state.isCapturingLongExposure
    val supportsHoldBurst = (state.mode == CaptureMode.PHOTO || state.mode == CaptureMode.PRO) && state.selfTimer == SelfTimerOption.OFF
    val isProcessingState = rememberUpdatedState(state.isProcessing && !state.isCapturingLongExposure)
    val supportsBurstState = rememberUpdatedState(supportsHoldBurst)

    val ringColor = when {
        state.isBurstCapturing -> palette.gold
        isVideo -> palette.red
        isTimelapse -> palette.cyan
        isLongExp -> palette.mint
        state.mode == CaptureMode.NIGHT -> palette.gold
        else -> Color.White
    }
    val coreColor = when {
        state.isBurstCapturing -> palette.gold
        isVideo -> palette.red
        isTimelapse -> palette.cyan
        isLongExp -> palette.mint
        else -> Color.White
    }

    Box(
        modifier = Modifier
            .size(78.dp)
            .clip(CircleShape)
            .border(3.dp, ringColor, CircleShape)
            .padding(6.dp)
            .clip(if (isActivelyRecording && !state.isCapturingLongExposure) RoundedCornerShape(14.dp) else CircleShape)
            .background(if (state.isProcessing && !state.isCapturingLongExposure) coreColor.copy(alpha = 0.35f) else coreColor)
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
        when {
            state.isBurstCapturing -> Text(
                "${state.burstCaptureCount}",
                color = Color.Black,
                fontSize = 22.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold
            )
            isActivelyRecording -> {
                if (state.isCapturingLongExposure) {
                    Icon(Icons.Rounded.Close, contentDescription = "Finish long exposure", tint = Color.Black, modifier = Modifier.size(28.dp))
                } else {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop recording", tint = if (isTimelapse) Color.Black else Color.White, modifier = Modifier.size(28.dp))
                }
            }
            state.countdownRemainingSec > 0 -> Icon(Icons.Rounded.Close, contentDescription = "Cancel timer", tint = Color.Black, modifier = Modifier.size(28.dp))
        }
    }
}

// MORE_MODES_SHEET_V37: Clean grid sheet for secondary & specialized capture modes
@Composable
private fun MoreModesGridSheet(
    currentMode: CaptureMode,
    starShotEnabled: Boolean,
    onSelectMode: (CaptureMode) -> Unit,
    onToggleStarShot: () -> Unit,
    onDismiss: () -> Unit
) {
    val entries = listOf(
        Triple(CaptureMode.NIGHT, "NIGHT", "Low-light stack"),
        Triple(CaptureMode.PRO, "PRO", "Manual ISO/S/WB"),
        Triple(CaptureMode.SUPER_RES_8K, "HI-RES", "Full sensor HDR"),
        Triple(CaptureMode.LONG_EXPOSURE, "LONG EXP", "Trails & ND blur"),
        Triple(CaptureMode.TIMELAPSE, "TIMELAPSE", "Interval capture"),
        Triple(CaptureMode.CINEMATIC_VIDEO, "CINE LOG", "4K & scopes")
    )
    androidx.compose.material3.Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        color = Color(0xCC121418),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
    ) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            androidx.compose.foundation.layout.Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                androidx.compose.material3.Text(
                    text = "MORE MODES",
                    style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.9f)
                )
                androidx.compose.material3.TextButton(onClick = onDismiss) {
                    androidx.compose.material3.Text("Done", color = Color(0xFFFFD60A))
                }
            }
            entries.chunked(3).forEach { rowItems ->
                androidx.compose.foundation.layout.Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    rowItems.forEach { (mode, title, subtitle) ->
                        val active = (currentMode == mode)
                        androidx.compose.material3.Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    onSelectMode(mode)
                                    onDismiss()
                                },
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                            color = if (active) Color(0x33FFD60A) else Color.White.copy(alpha = 0.08f),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (active) Color(0xFFFFD60A) else Color.White.copy(alpha = 0.14f)
                            )
                        ) {
                            androidx.compose.foundation.layout.Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                androidx.compose.material3.Text(
                                    text = title,
                                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                    color = if (active) Color(0xFFFFD60A) else Color.White
                                )
                                androidx.compose.material3.Text(
                                    text = subtitle,
                                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.65f),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
            androidx.compose.material3.Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleStarShot() },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                color = if (starShotEnabled) Color(0x33FFD60A) else Color.White.copy(alpha = 0.07f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (starShotEnabled) Color(0xFFFFD60A) else Color.White.copy(alpha = 0.14f)
                )
            ) {
                androidx.compose.foundation.layout.Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    androidx.compose.material3.Text(
                        text = "Star Shot (Up to 5m Stack)",
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    androidx.compose.material3.Text(
                        text = if (starShotEnabled) "ON" else "OFF",
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        color = if (starShotEnabled) Color(0xFFFFD60A) else Color.White.copy(alpha = 0.6f)
                    )
                }
            }
        }
    }
}
