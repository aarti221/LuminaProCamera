package com.luminapro.camera.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.luminapro.camera.gpu.ProGpuVideoPlayerView
import com.luminapro.camera.gpu.VideoPlaybackState
import com.luminapro.camera.model.*
import com.luminapro.camera.nativebridge.NativeImageEngine
import com.luminapro.camera.storage.PortraitSidecarData
import com.luminapro.camera.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format("%d:%02d", mins, secs)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveGalleryScreen(
    viewModel: CameraViewModel,
    widthSizeClass: WindowWidthSizeClass,
    onBackToCamera: () -> Unit
) {
    val items by viewModel.galleryItems.collectAsState()
    var selectedItem by remember { mutableStateOf<GalleryMediaItem?>(null) }
    var activeFilter by remember { mutableStateOf(GalleryMediaFilter.ALL) }

    LaunchedEffect(Unit) {
        viewModel.refreshGallery()
    }

    if (selectedItem != null) {
        if (selectedItem!!.isVideo) {
            VideoGradingPlayerScreen(
                item = selectedItem!!,
                viewModel = viewModel,
                isExpandedScreen = (widthSizeClass == WindowWidthSizeClass.Expanded),
                onClose = { selectedItem = null }
            )
        } else {
            ColorGradingEditorScreen(
                item = selectedItem!!,
                viewModel = viewModel,
                isExpandedScreen = (widthSizeClass == WindowWidthSizeClass.Expanded),
                onClose = { selectedItem = null }
            )
        }
        return
    }

    val filteredItems = remember(items, activeFilter) {
        when (activeFilter) {
            GalleryMediaFilter.ALL -> items
            GalleryMediaFilter.PHOTOS -> items.filter { !it.isVideo }
            GalleryMediaFilter.VIDEOS -> items.filter { it.isVideo }
        }
    }

    val columns = when (widthSizeClass) {
        WindowWidthSizeClass.Compact -> 3
        WindowWidthSizeClass.Medium -> 5
        else -> 7
    }

    Scaffold(
        containerColor = ObsidianBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianBg),
                navigationIcon = {
                    IconButton(onClick = onBackToCamera) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                title = {
                    Column {
                        Text("Lumina Studio Gallery", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("${filteredItems.size} items • Adaptive ${columns}-col", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp)
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshGallery() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = AppleGold)
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // Part 7: Unified Photo + Video Filter Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GalleryMediaFilter.entries.forEach { f ->
                    val selected = activeFilter == f
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (selected) AppleGold else Color(0xFF171A24))
                            .border(1.dp, if (selected) AppleGold else SubtleBorder, RoundedCornerShape(16.dp))
                            .clickable { activeFilter = f }
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = f.label,
                            color = if (selected) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (filteredItems.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (activeFilter == GalleryMediaFilter.VIDEOS) {
                            "No videos recorded yet. Record in CINEMATIC mode to play & LUT-grade here!"
                        } else {
                            "No media captured yet. Capture a photo or video to edit & color grade!"
                        },
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filteredItems, key = { it.uri.toString() }) { media ->
                        GalleryThumbnailTile(
                            item = media,
                            viewModel = viewModel,
                            onClick = { selectedItem = media }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryThumbnailTile(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    onClick: () -> Unit
) {
    var thumb by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    val isRefocusable = remember(item.displayName, item.isVideo) {
        !item.isVideo && viewModel.mediaExport.hasPortraitSidecar(item.displayName)
    }

    LaunchedEffect(item.uri) {
        thumb = withContext(Dispatchers.IO) {
            if (item.isVideo) {
                viewModel.mediaExport.loadVideoThumbnail(item.uri, targetSize = 360)
            } else {
                viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 360)
            }
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF151821))
            .clickable { onClick() }
    ) {
        thumb?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (item.isVideo) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xAA000000)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.PlayArrow,
                    contentDescription = "Play Video",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = formatDurationMs(item.durationMs),
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (item.displayName.contains("CINE")) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(LeicaRed.copy(alpha = 0.85f))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "CINE",
                        color = Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        } else {
            val isUhdr = item.displayName.contains("UHDR")
            val isNight = item.displayName.contains("NIGHT")
            val isDual = item.displayName.contains("DUAL")
            if (isRefocusable || isUhdr || isNight || isDual || item.displayName.contains("HDR") || item.displayName.contains("8K") || item.displayName.contains("PORTRAIT")) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    val badge = when {
                        isRefocusable -> "f/ PORTRAIT"
                        isUhdr && isNight -> "NIGHT UHDR"
                        isUhdr -> "ULTRA HDR"
                        isNight -> "NIGHT"
                        isDual -> "RAW+JPG"
                        item.displayName.contains("HDR") -> "HDR SR"
                        item.displayName.contains("8K") -> "8K SR"
                        else -> "8F PORTRAIT"
                    }
                    Text(
                        text = badge,
                        color = if (isRefocusable || isUhdr) MintOptimal else AppleGold,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

// =============================================================================
// PART 7: LIVE OPENGL ES 3.0 VIDEO PLAYER + CINEMATIC LOG/LUT GRADING STUDIO
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoGradingPlayerScreen(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    isExpandedScreen: Boolean,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var playerViewRef by remember { mutableStateOf<ProGpuVideoPlayerView?>(null) }
    var playback by remember { mutableStateOf(VideoPlaybackState()) }
    var params by remember(item.uri) { mutableStateOf(ColorGradeParams()) }
    var applyLogToRec709 by remember(item.uri) { mutableStateOf(item.displayName.contains("CINE")) }
    var showOriginal by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }

    // Load saved non-destructive video look sidecar if user graded this clip before
    LaunchedEffect(item.uri) {
        val saved = withContext(Dispatchers.IO) {
            viewModel.mediaExport.loadVideoGradePreset(item.displayName)
        }
        if (saved != null) {
            params = saved.first
            applyLogToRec709 = saved.second
        }
    }

    LaunchedEffect(playerViewRef, params, applyLogToRec709, showOriginal) {
        playerViewRef?.updateGrade(params, applyLogToRec709, showOriginal)
    }

    // NOTE: playerViewRef must NOT be a DisposableEffect key. It flips null -> view when the
    // AndroidView factory runs; keying on it would fire onDispose on the brand-new view,
    // releasing the MediaPlayer and its surfaces before playback starts (black video).
    // Reading the delegated state inside the callbacks already yields the latest view.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> playerViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> playerViewRef?.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            playerViewRef?.onPause()
            playerViewRef?.releaseAll()
        }
    }

    Scaffold(
        containerColor = ObsidianBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianBg),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                    }
                },
                title = {
                    Column {
                        Text("Video LUT Studio", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${playback.videoWidth}×${playback.videoHeight} • ${formatDurationMs(playback.durationMs.toLong())}",
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 10.sp
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showOriginal = !showOriginal }) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = "Before/After",
                            tint = if (showOriginal) AppleGold else Color.White
                        )
                    }
                    // Grab Full-Res Graded Still Frame from Video!
                    IconButton(onClick = {
                        playerViewRef?.captureGradedFrame { bmp ->
                            if (bmp != null) {
                                scope.launch(Dispatchers.IO) {
                                    viewModel.mediaExport.saveBitmap(bmp, OutputFormat.JPEG, "LUMINA_VIDFRAME")
                                    bmp.recycle()
                                    viewModel.refreshGallery()
                                    withContext(Dispatchers.Main) {
                                        viewModel.showToast("Saved Graded Video Still Frame!")
                                    }
                                }
                            }
                        }
                    }) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = "Grab Graded Frame", tint = AppleGold)
                    }
                    // Save Non-Destructive Video Look Preset!
                    IconButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            viewModel.mediaExport.saveVideoGradePreset(item.displayName, params, applyLogToRec709)
                            withContext(Dispatchers.Main) {
                                viewModel.showToast("Saved Video LUT Look!")
                            }
                        }
                    }) {
                        Icon(Icons.Rounded.Save, contentDescription = "Save Video Look", tint = MintOptimal)
                    }
                }
            )
        }
    ) { padding ->
        val playerPane: @Composable (Modifier) -> Unit = { mod ->
            Column(modifier = mod.background(Color.Black)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clickable { playerViewRef?.togglePlayPause() },
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            ProGpuVideoPlayerView(ctx).apply {
                                onPlaybackStateChanged = { st -> playback = st }
                                updateGrade(params, applyLogToRec709, showOriginal)
                                setVideoUri(item.uri)
                                playerViewRef = this
                            }
                        }
                    )

                    if (!playback.isPlaying && playback.isPrepared) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .background(Color(0xAA000000)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(36.dp))
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xBB000000))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        val badgeTxt = when {
                            showOriginal -> "RAW ORIGINAL VIDEO"
                            applyLogToRec709 -> "LOG→709 • ${params.profile.label}"
                            else -> "GPU LUT • ${params.profile.label}"
                        }
                        Text(badgeTxt, color = AppleGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Video Playback Scrubber & Controls
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0A0C12))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = { playerViewRef?.togglePlayPause() }, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = AppleGold
                        )
                    }
                    Text(
                        text = formatDurationMs(playback.positionMs.toLong()),
                        color = Color.White,
                        fontSize = 11.sp
                    )
                    Slider(
                        value = playback.positionMs.toFloat().coerceIn(0f, playback.durationMs.coerceAtLeast(1).toFloat()),
                        onValueChange = { playerViewRef?.seekToMs(it.toInt()) },
                        valueRange = 0f..playback.durationMs.coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = LeicaRed)
                    )
                    Text(
                        text = formatDurationMs(playback.durationMs.toLong()),
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 11.sp
                    )
                    IconButton(
                        onClick = {
                            isMuted = !isMuted
                            playerViewRef?.setMuted(isMuted)
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "Mute",
                            tint = Color.White
                        )
                    }
                }
            }
        }

        val gradingPane: @Composable (Modifier) -> Unit = { mod ->
            Column(
                modifier = mod
                    .background(Color(0xFF0E1016))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("CINEMATIC LOG & LUT GRADING", color = MintOptimal, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (applyLogToRec709) MintOptimal.copy(alpha = 0.25f) else Color(0xFF1A1E29))
                            .border(1.dp, if (applyLogToRec709) MintOptimal else SubtleBorder, RoundedCornerShape(12.dp))
                            .clickable { applyLogToRec709 = !applyLogToRec709 }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (applyLogToRec709) "LOG → REC.709 ON" else "LOG → REC.709 OFF",
                            color = if (applyLogToRec709) MintOptimal else Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ColorProfile.entries.forEach { preset ->
                        val active = params.profile == preset
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) LeicaRed else Color(0xFF1A1E29))
                                .clickable { params = params.copy(profile = preset) }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(preset.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                GradeSlider("Exposure", params.exposure, -1.5f..1.5f) { params = params.copy(exposure = it) }
                GradeSlider("Contrast", params.contrast, -0.5f..0.8f) { params = params.copy(contrast = it) }
                GradeSlider("Highlights", params.highlights, -1f..1f) { params = params.copy(highlights = it) }
                GradeSlider("Shadows", params.shadows, -1f..1f) { params = params.copy(shadows = it) }
                GradeSlider("Temperature", params.temperature, -1f..1f) { params = params.copy(temperature = it) }
                GradeSlider("Tint", params.tint, -1f..1f) { params = params.copy(tint = it) }
                GradeSlider("Saturation", params.saturation, -1f..1f) { params = params.copy(saturation = it) }
                GradeSlider("Vibrance", params.vibrance, -1f..1f) { params = params.copy(vibrance = it) }
                GradeSlider("Vignette", params.vignette, 0f..1f) { params = params.copy(vignette = it) }
            }
        }

        if (isExpandedScreen) {
            Row(modifier = Modifier.fillMaxSize().padding(padding)) {
                playerPane(Modifier.weight(1.4f).fillMaxHeight())
                gradingPane(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                playerPane(Modifier.weight(1.2f).fillMaxWidth())
                gradingPane(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColorGradingEditorScreen(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    isExpandedScreen: Boolean,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var originalBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var isUltraHdrSource by remember(item.uri) { mutableStateOf(false) }

    DisposableEffect(isUltraHdrSource) {
        val activity = context as? Activity
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && activity != null) {
            activity.window.colorMode = if (isUltraHdrSource) {
                ActivityInfo.COLOR_MODE_HDR
            } else {
                ActivityInfo.COLOR_MODE_DEFAULT
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && activity != null) {
                activity.window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT
            }
        }
    }
    var portraitSidecar by remember(item.uri) { mutableStateOf<PortraitSidecarData?>(null) }
    var gradedBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var params by remember { mutableStateOf(ColorGradeParams()) }
    var showOriginal by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    var portraitFStop by remember(item.uri) { mutableFloatStateOf(2.0f) }
    var portraitFocusDepth by remember(item.uri) { mutableFloatStateOf(0.04f) }
    var portraitBokehStyle by remember(item.uri) { mutableStateOf(BokehStyle.NATURAL_OPTICAL) }
    var refocusTapMarker by remember(item.uri) { mutableStateOf<Offset?>(null) }
    var showDepthMapPreview by remember(item.uri) { mutableStateOf(false) }

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(item.uri) {
        val sidecar = withContext(Dispatchers.IO) {
            viewModel.mediaExport.loadPortraitSidecar(item.displayName, maxDimension = 1400)
        }
        if (sidecar != null) {
            portraitSidecar = sidecar
            portraitFStop = sidecar.initialFStop
            portraitFocusDepth = sidecar.initialFocusDepth
            portraitBokehStyle = BokehStyle.entries.getOrElse(sidecar.initialBokehStyle) { BokehStyle.NATURAL_OPTICAL }
            originalBitmap = sidecar.cleanSharpBitmap
        } else {
            val decoded = withContext(Dispatchers.IO) {
                viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 1600)
            }
            originalBitmap = decoded
            isUltraHdrSource = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                (decoded?.hasGainmap() == true)
        }
    }

    LaunchedEffect(originalBitmap, portraitSidecar, portraitFStop, portraitFocusDepth, portraitBokehStyle, params) {
        val baseSrc = originalBitmap ?: return@LaunchedEffect
        val sidecar = portraitSidecar
        val out = withContext(Dispatchers.Default) {
            val bokehStage = if (sidecar != null) {
                val bOut = Bitmap.createBitmap(baseSrc.width, baseSrc.height, Bitmap.Config.ARGB_8888)
                NativeImageEngine.nativeRenderPortraitBokeh(
                    cleanSharpBitmap = sidecar.cleanSharpBitmap,
                    depthAlphaBitmap = sidecar.depthAlphaBitmap,
                    outputBitmap = bOut,
                    fStop = portraitFStop,
                    focusDepth = portraitFocusDepth,
                    bokehStyle = portraitBokehStyle.styleIndex
                )
                bOut
            } else {
                baseSrc
            }

            val dst = Bitmap.createBitmap(bokehStage.width, bokehStage.height, Bitmap.Config.ARGB_8888)
            NativeImageEngine.nativeApplyColorGrade(
                srcBitmap = bokehStage,
                dstBitmap = dst,
                exposure = params.exposure,
                contrast = params.contrast,
                highlights = params.highlights,
                shadows = params.shadows,
                temperature = params.temperature,
                tint = params.tint,
                saturation = params.saturation,
                vibrance = params.vibrance,
                sharpness = params.sharpness,
                vignette = params.vignette,
                lutPreset = params.profile.lutIndex
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && baseSrc.hasGainmap()) {
                dst.gainmap = baseSrc.gainmap
            }
            if (bokehStage !== baseSrc) bokehStage.recycle()
            dst
        }
        gradedBitmap = out
    }

    Scaffold(
        containerColor = ObsidianBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianBg),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                    }
                },
                title = {
                    Text(
                        text = if (portraitSidecar != null) "Portrait & Color Studio" else "Color Grading Studio",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    if (portraitSidecar != null) {
                        IconButton(onClick = { showDepthMapPreview = !showDepthMapPreview }) {
                            Icon(
                                Icons.Rounded.Layers,
                                contentDescription = "Inspect Depth/Hair Map",
                                tint = if (showDepthMapPreview) MintOptimal else Color.White
                            )
                        }
                    }
                    IconButton(onClick = { showOriginal = !showOriginal }) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = "Before/After",
                            tint = if (showOriginal) AppleGold else Color.White
                        )
                    }
                    IconButton(onClick = {
                        params = ColorGradeParams()
                        portraitSidecar?.let {
                            portraitFStop = it.initialFStop
                            portraitFocusDepth = it.initialFocusDepth
                            portraitBokehStyle = BokehStyle.entries.getOrElse(it.initialBokehStyle) { BokehStyle.NATURAL_OPTICAL }
                            refocusTapMarker = null
                        }
                    }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Reset", tint = Color.White)
                    }
                    IconButton(
                        enabled = !isSaving,
                        onClick = {
                            isSaving = true
                            scope.launch(Dispatchers.IO) {
                                val fullSidecar = if (portraitSidecar != null) {
                                    viewModel.mediaExport.loadPortraitSidecar(item.displayName, maxDimension = 3000)
                                } else null

                                val fullBase = if (fullSidecar != null) {
                                    val bOut = Bitmap.createBitmap(
                                        fullSidecar.cleanSharpBitmap.width,
                                        fullSidecar.cleanSharpBitmap.height,
                                        Bitmap.Config.ARGB_8888
                                    )
                                    NativeImageEngine.nativeRenderPortraitBokeh(
                                        cleanSharpBitmap = fullSidecar.cleanSharpBitmap,
                                        depthAlphaBitmap = fullSidecar.depthAlphaBitmap,
                                        outputBitmap = bOut,
                                        fStop = portraitFStop,
                                        focusDepth = portraitFocusDepth,
                                        bokehStyle = portraitBokehStyle.styleIndex
                                    )
                                    fullSidecar.cleanSharpBitmap.recycle()
                                    fullSidecar.depthAlphaBitmap.recycle()
                                    bOut
                                } else {
                                    viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 4096)
                                }

                                if (fullBase != null) {
                                    val fullDst = Bitmap.createBitmap(fullBase.width, fullBase.height, Bitmap.Config.ARGB_8888)
                                    NativeImageEngine.nativeApplyColorGrade(
                                        srcBitmap = fullBase,
                                        dstBitmap = fullDst,
                                        exposure = params.exposure,
                                        contrast = params.contrast,
                                        highlights = params.highlights,
                                        shadows = params.shadows,
                                        temperature = params.temperature,
                                        tint = params.tint,
                                        saturation = params.saturation,
                                        vibrance = params.vibrance,
                                        sharpness = params.sharpness,
                                        vignette = params.vignette,
                                        lutPreset = params.profile.lutIndex
                                    )
                                    viewModel.mediaExport.saveBitmap(
                                        fullDst,
                                        OutputFormat.JPEG,
                                        if (portraitSidecar != null) "LUMINA_REFOCUS" else "LUMINA_GRADED"
                                    )
                                    fullBase.recycle()
                                    fullDst.recycle()
                                    viewModel.refreshGallery()
                                    withContext(Dispatchers.Main) {
                                        viewModel.showToast("Saved Studio Export!")
                                        isSaving = false
                                    }
                                } else {
                                    withContext(Dispatchers.Main) { isSaving = false }
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = "Save Export", tint = MintOptimal)
                    }
                }
            )
        }
    ) { padding ->
        val previewBox: @Composable (Modifier) -> Unit = { mod ->
            Box(
                modifier = mod
                    .background(Color.Black)
                    .pointerInput(portraitSidecar, zoomScale) {
                        detectTapGestures { offset ->
                            val sc = portraitSidecar
                            if (sc != null && zoomScale <= 1.05f) {
                                val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                val depthBmp = sc.depthAlphaBitmap
                                val px = (nx * (depthBmp.width - 1)).toInt().coerceIn(0, depthBmp.width - 1)
                                val py = (ny * (depthBmp.height - 1)).toInt().coerceIn(0, depthBmp.height - 1)
                                val sampledPixel = depthBmp.getPixel(px, py)
                                val sampledDepth = ((sampledPixel shr 8) and 0xFF) / 255f
                                portraitFocusDepth = sampledDepth
                                refocusTapMarker = offset
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            zoomScale = (zoomScale * zoom).coerceIn(1f, 6f)
                            if (zoomScale > 1f) {
                                panX += pan.x
                                panY += pan.y
                            } else {
                                panX = 0f; panY = 0f
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val activeBmp = when {
                    showDepthMapPreview && portraitSidecar != null -> portraitSidecar!!.depthAlphaBitmap
                    showOriginal -> originalBitmap
                    else -> gradedBitmap
                }
                activeBmp?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panX,
                                translationY = panY
                            )
                    )
                } ?: CircularProgressIndicator(color = AppleGold)

                if (refocusTapMarker != null && portraitSidecar != null && zoomScale <= 1.05f) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = AppleGold,
                            radius = 36f,
                            center = refocusTapMarker!!,
                            style = Stroke(width = 3.5f)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xBB000000))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    val label = when {
                        showDepthMapPreview -> "DEPTH (G) & HAIR MATTE (R)"
                        showOriginal -> "ORIGINAL SHARP"
                        portraitSidecar != null -> "f/${String.format("%.1f", portraitFStop)} • ${portraitBokehStyle.label} • Tap to Refocus"
                        else -> "${if (isUltraHdrSource) "ULTRA HDR • " else ""}${params.profile.label} • ${String.format("%.1fx", zoomScale)}"
                    }
                    Text(
                        text = label,
                        color = if (showDepthMapPreview) MintOptimal else AppleGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        val inspectorPanel: @Composable (Modifier) -> Unit = { mod ->
            Column(
                modifier = mod
                    .background(Color(0xFF0E1016))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (portraitSidecar != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF151923))
                            .border(1.dp, MintOptimal.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "PORTRAIT DEPTH & APERTURE REFOCUS",
                            color = MintOptimal,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BokehStyle.entries.forEach { st ->
                                val active = portraitBokehStyle == st
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (active) AppleGold else Color(0xFF232836))
                                        .clickable { portraitBokehStyle = st }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = st.label,
                                        color = if (active) Color.Black else Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Aperture", color = Color.White, fontSize = 12.sp, modifier = Modifier.width(74.dp))
                            Slider(
                                value = portraitFStop,
                                onValueChange = { portraitFStop = it },
                                valueRange = 1.4f..16.0f,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(thumbColor = MintOptimal, activeTrackColor = MintOptimal)
                            )
                            Text("f/${String.format("%.1f", portraitFStop)}", color = MintOptimal, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(42.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Focus Plane", color = Color.White, fontSize = 12.sp, modifier = Modifier.width(74.dp))
                            Slider(
                                value = portraitFocusDepth,
                                onValueChange = {
                                    portraitFocusDepth = it
                                    refocusTapMarker = null
                                },
                                valueRange = 0.0f..1.0f,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                            )
                            Text(
                                text = if (portraitFocusDepth < 0.25f) "SUBJ" else "BG",
                                color = AppleGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(42.dp)
                            )
                        }
                    }
                }

                Text("LEICA & APPLE COLOR LUTS", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ColorProfile.entries.forEach { preset ->
                        val active = params.profile == preset
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) LeicaRed else Color(0xFF1A1E29))
                                .clickable { params = params.copy(profile = preset) }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(preset.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                GradeSlider("Exposure", params.exposure, -1.5f..1.5f) { params = params.copy(exposure = it) }
                GradeSlider("Contrast", params.contrast, -0.5f..0.8f) { params = params.copy(contrast = it) }
                GradeSlider("Highlights", params.highlights, -1f..1f) { params = params.copy(highlights = it) }
                GradeSlider("Shadows", params.shadows, -1f..1f) { params = params.copy(shadows = it) }
                GradeSlider("Temperature", params.temperature, -1f..1f) { params = params.copy(temperature = it) }
                GradeSlider("Tint", params.tint, -1f..1f) { params = params.copy(tint = it) }
                GradeSlider("Saturation", params.saturation, -1f..1f) { params = params.copy(saturation = it) }
                GradeSlider("Vibrance", params.vibrance, -1f..1f) { params = params.copy(vibrance = it) }
                GradeSlider("Sharpness", params.sharpness, 0f..1.5f) { params = params.copy(sharpness = it) }
                GradeSlider("Vignette", params.vignette, 0f..1f) { params = params.copy(vignette = it) }
            }
        }

        if (isExpandedScreen) {
            Row(modifier = Modifier.fillMaxSize().padding(padding)) {
                previewBox(Modifier.weight(1.4f).fillMaxHeight())
                inspectorPanel(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                previewBox(Modifier.weight(1.15f).fillMaxWidth())
                inspectorPanel(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun GradeSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, modifier = Modifier.width(86.dp))
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
        )
        Text(
            text = String.format("%+.2f", value),
            color = AppleGold,
            fontSize = 11.sp,
            modifier = Modifier.width(44.dp)
        )
    }
}
