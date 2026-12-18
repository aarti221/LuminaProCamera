package com.luminapro.camera.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.luminapro.camera.model.*
import com.luminapro.camera.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.atan2

@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    onOpenGallery: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var tapIndicator by remember { mutableStateOf<Offset?>(null) }
    var rollDegrees by remember { mutableFloatStateOf(0f) }

    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val ax = event.values[0]
                val ay = event.values[1]
                val angle = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
                rollDegrees = rollDegrees * 0.8f + angle * 0.2f
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }

    LaunchedEffect(state.mode, state.aiCompositionEnabled, state.lockedPersonId) {
        while (isActive) {
            delay(220L)
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && !state.isProcessing) {
                val bmp = tv.getBitmap(320, 240)
                if (bmp != null) {
                    viewModel.analyzeLivePreviewFrame(bmp, rollDegrees)
                }
            }
        }
    }

    LaunchedEffect(tapIndicator) {
        if (tapIndicator != null) {
            delay(1300L)
            tapIndicator = null
        }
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
                    detectTapGestures { offset ->
                        tapIndicator = offset
                        val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                        viewModel.onViewfinderTap(nx, ny)
                    }
                }
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                viewModel.onSurfaceAvailable(st)
                            }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                viewModel.onSurfaceDestroyed()
                                return true
                            }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                        }
                        textureViewRef = this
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
                    val boxColor = if (person.isLocked) AppleGold else Color.White.copy(alpha = 0.65f)
                    val strokeW = if (person.isLocked) 5f else 2.5f
                    drawRect(
                        color = boxColor,
                        topLeft = Offset(rect.left * w, rect.top * h),
                        size = Size(rect.width() * w, rect.height() * h),
                        style = Stroke(width = strokeW)
                    )
                }

                tapIndicator?.let { pt ->
                    drawRect(
                        color = AppleGold,
                        topLeft = Offset(pt.x - 64f, pt.y - 64f),
                        size = Size(128f, 128f),
                        style = Stroke(width = 3.5f)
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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PillToggle(
                    label = state.colorProfile.label,
                    active = state.colorProfile != ColorProfile.APPLE_NATURAL,
                    accent = LeicaRed,
                    onClick = { viewModel.cycleColorProfile() }
                )

                if (state.lockedPersonId != null) {
                    PillToggle(
                        label = "FOCUS LOCKED: PERSON ✕",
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
                            text = String.format("REC %02d:%02d • %dMbps", mins, secs, state.videoBitrateMbps),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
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
                    .padding(top = 124.dp)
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
                CaptureMode.SUPER_RES_8K -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("BURST FRAMES:", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
                        listOf(8, 12, 20).forEach { count ->
                            PillToggle(
                                label = "${count}F 8K",
                                active = state.superResFrameCount == count,
                                accent = AppleGold,
                                onClick = { viewModel.setSuperResFrames(count) }
                            )
                        }
                    }
                }
                CaptureMode.PORTRAIT_8F -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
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
                        Text("8F HAIR MATTE", color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp)
                    }
                }
                CaptureMode.CINEMATIC_VIDEO -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PillToggle(
                            label = if (state.logVideoEnabled) "LOG ON" else "LOG OFF",
                            active = state.logVideoEnabled,
                            accent = AppleGold,
                            onClick = { viewModel.toggleLogVideo() }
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
                else -> {}
            }

            AnimatedVisibility(visible = state.showProDrawer || state.mode == CaptureMode.PRO) {
                ProManualControlsBar(
                    params = state.manualParams,
                    onUpdate = { viewModel.updateManualParams(it) }
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0x8814171F))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val presets = listOf(0.5f, 1.0f, 2.0f, 3.0f, 5.0f).filter {
                    it >= state.capabilities.minZoom - 0.1f && it <= state.capabilities.maxZoom + 0.1f
                }.ifEmpty { listOf(1.0f, 2.0f) }

                presets.forEach { z ->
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
                            text = if (z < 1f) ".5" else "${z.toInt()}x",
                            color = if (selected) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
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
                            color = if (isVideo || state.mode == CaptureMode.SUPER_RES_8K) LeicaRed else Color.White,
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

@Composable
private fun ProManualControlsBar(
    params: ProManualParams,
    onUpdate: (ProManualParams) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xDD13161E))
            .border(1.dp, SubtleBorder, RoundedCornerShape(16.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            PillToggle(
                label = if (params.autoExposure) "AE AUTO" else "AE MANUAL",
                active = !params.autoExposure,
                accent = AppleGold,
                onClick = { onUpdate(params.copy(autoExposure = !params.autoExposure)) }
            )
            Text("ISO ${params.iso}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("WB ${params.whiteBalanceKelvin}K", color = AppleGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("EV ${if (params.evCompensation >= 0) "+" else ""}${params.evCompensation}", color = Color.White, fontSize = 11.sp)
        }

        if (params.autoExposure) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("EV", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, modifier = Modifier.width(34.dp))
                Slider(
                    value = params.evCompensation.toFloat(),
                    onValueChange = { onUpdate(params.copy(evCompensation = it.toInt())) },
                    valueRange = -6f..6f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                )
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("ISO", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, modifier = Modifier.width(34.dp))
                Slider(
                    value = params.iso.toFloat(),
                    onValueChange = { onUpdate(params.copy(iso = it.toInt())) },
                    valueRange = 50f..3200f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("WB", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, modifier = Modifier.width(34.dp))
                Slider(
                    value = params.whiteBalanceKelvin.toFloat(),
                    onValueChange = { onUpdate(params.copy(whiteBalanceKelvin = it.toInt())) },
                    valueRange = 2800f..8500f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = LeicaRed, activeTrackColor = LeicaRed)
                )
            }
        }
    }
}
