package com.luminapro.camera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminapro.camera.model.*
import com.luminapro.camera.nativebridge.NativeImageEngine
import com.luminapro.camera.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveGalleryScreen(
    viewModel: CameraViewModel,
    widthSizeClass: WindowWidthSizeClass,
    onBackToCamera: () -> Unit
) {
    val items by viewModel.galleryItems.collectAsState()
    var selectedItem by remember { mutableStateOf<GalleryMediaItem?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshGallery()
    }

    if (selectedItem != null) {
        ColorGradingEditorScreen(
            item = selectedItem!!,
            viewModel = viewModel,
            isExpandedScreen = (widthSizeClass == WindowWidthSizeClass.Expanded),
            onClose = { selectedItem = null }
        )
        return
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
                        Text("${items.size} items • Adaptive ${columns}-col", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp)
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
        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("No photos captured yet. Capture a photo to edit & color grade!", color = Color.White.copy(alpha = 0.6f))
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(items, key = { it.uri.toString() }) { media ->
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

@Composable
private fun GalleryThumbnailTile(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    onClick: () -> Unit
) {
    var thumb by remember(item.uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.uri) {
        thumb = withContext(Dispatchers.IO) {
            viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 360)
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
        if (item.displayName.contains("HDR") || item.displayName.contains("8K") || item.displayName.contains("PORTRAIT")) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                val badge = when {
                    item.displayName.contains("HDR") -> "HDR SR"
                    item.displayName.contains("8K") -> "8K SR"
                    else -> "8F PORTRAIT"
                }
                Text(
                    text = badge,
                    color = AppleGold,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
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
    var originalBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var gradedBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var params by remember { mutableStateOf(ColorGradeParams()) }
    var showOriginal by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(item.uri) {
        val decoded = withContext(Dispatchers.IO) {
            viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 1600)
        }
        originalBitmap = decoded
        gradedBitmap = decoded?.copy(Bitmap.Config.ARGB_8888, true)
    }

    LaunchedEffect(originalBitmap, params) {
        val src = originalBitmap ?: return@LaunchedEffect
        val out = withContext(Dispatchers.Default) {
            val dst = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            NativeImageEngine.nativeApplyColorGrade(
                srcBitmap = src,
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
                    Text("Color Grading Studio", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                },
                actions = {
                    IconButton(onClick = { showOriginal = !showOriginal }) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = "Before/After",
                            tint = if (showOriginal) AppleGold else Color.White
                        )
                    }
                    IconButton(onClick = { params = ColorGradeParams() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Reset", tint = Color.White)
                    }
                    IconButton(
                        enabled = !isSaving,
                        onClick = {
                            isSaving = true
                            scope.launch(Dispatchers.IO) {
                                val fullSrc = viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 4096)
                                if (fullSrc != null) {
                                    val fullDst = Bitmap.createBitmap(fullSrc.width, fullSrc.height, Bitmap.Config.ARGB_8888)
                                    NativeImageEngine.nativeApplyColorGrade(
                                        srcBitmap = fullSrc,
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
                                    viewModel.mediaExport.saveBitmap(fullDst, OutputFormat.JPEG, "LUMINA_GRADED")
                                    fullSrc.recycle()
                                    fullDst.recycle()
                                    viewModel.refreshGallery()
                                    withContext(Dispatchers.Main) {
                                        viewModel.showToast("Saved Color-Graded Export!")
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
                val activeBmp = if (showOriginal) originalBitmap else gradedBitmap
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

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xBB000000))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (showOriginal) "ORIGINAL" else "${params.profile.label} • ${String.format("%.1fx", zoomScale)}",
                        color = AppleGold,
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
