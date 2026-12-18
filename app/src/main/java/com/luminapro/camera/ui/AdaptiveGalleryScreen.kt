package com.luminapro.camera.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.geometry.Size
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
import com.luminapro.camera.gpu.CubeLutData
import com.luminapro.camera.gpu.ProGpuVideoPlayerView
import com.luminapro.camera.gpu.VideoExportCodec
import com.luminapro.camera.gpu.VideoExportRequest
import com.luminapro.camera.gpu.VideoGradingExporter
import com.luminapro.camera.gpu.VideoPlaybackState
import com.luminapro.camera.model.*
import com.luminapro.camera.ai.GalleryPersonDetectionResult
import com.luminapro.camera.nativebridge.NativeImageEngine
import com.luminapro.camera.storage.FilmBorderMetadata
import com.luminapro.camera.storage.FilmBorderRenderer
import com.luminapro.camera.storage.PhotoCropStudioHelper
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

private fun formatDurationTenthsMs(ms: Long): String {
    val clamped = ms.coerceAtLeast(0L)
    val totalSec = clamped / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val tenths = (clamped % 1000L) / 100L
    return String.format("%d:%02d.%d", mins, secs, tenths)
}

private data class GalleryGridEntry(
    val key: String,
    val primary: GalleryMediaItem,
    val burstItems: List<GalleryMediaItem> = emptyList()
) {
    val isBurstStack: Boolean get() = burstItems.size > 1
}

private fun extractBurstGroupId(displayName: String): String? {
    val m = Regex("LUMINA_BURST_G([0-9]+)_").find(displayName)
    return m?.groupValues?.getOrNull(1)
}

private fun buildGroupedGalleryEntries(items: List<GalleryMediaItem>): List<GalleryGridEntry> {
    val out = mutableListOf<GalleryGridEntry>()
    var i = 0
    while (i < items.size) {
        val cur = items[i]
        if (!cur.isVideo && cur.displayName.startsWith("LUMINA_BURST_")) {
            val curGroup = extractBurstGroupId(cur.displayName)
            val stack = mutableListOf(cur)
            var j = i + 1
            while (j < items.size) {
                val nxt = items[j]
                if (!nxt.isVideo && nxt.displayName.startsWith("LUMINA_BURST_")) {
                    val nxtGroup = extractBurstGroupId(nxt.displayName)
                    val sameGroup = if (curGroup != null && nxtGroup != null) {
                        curGroup == nxtGroup
                    } else {
                        kotlin.math.abs(cur.dateAddedSec - nxt.dateAddedSec) <= 15L
                    }
                    if (sameGroup) {
                        stack.add(nxt)
                        j++
                        continue
                    }
                }
                break
            }
            if (stack.size > 1) {
                out.add(GalleryGridEntry("burst_${cur.uri}", stack.first(), stack))
            } else {
                out.add(GalleryGridEntry(cur.uri.toString(), cur))
            }
            i = j
        } else {
            out.add(GalleryGridEntry(cur.uri.toString(), cur))
            i++
        }
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveGalleryScreen(
    viewModel: CameraViewModel,
    widthSizeClass: WindowWidthSizeClass,
    onBackToCamera: () -> Unit,
    onOpenMediaItem: (GalleryMediaItem) -> Unit
) {
    val items by viewModel.galleryItems.collectAsState()
    var activeFilter by remember { mutableStateOf(GalleryMediaFilter.ALL) }
    var activeBurstStack by remember { mutableStateOf<List<GalleryMediaItem>?>(null) }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            activeBurstStack = null
            viewModel.refreshGallery()
            viewModel.showToast("Kept Best Shot & Cleaned Up Burst Extras!")
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshGallery()
    }

    val filteredItems = remember(items, activeFilter) {
        when (activeFilter) {
            GalleryMediaFilter.ALL -> items
            GalleryMediaFilter.PHOTOS -> items.filter { !it.isVideo }
            GalleryMediaFilter.VIDEOS -> items.filter { it.isVideo }
        }
    }
    val groupedEntries = remember(filteredItems) { buildGroupedGalleryEntries(filteredItems) }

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
                    items(groupedEntries, key = { it.key }) { entry ->
                        GalleryThumbnailTile(
                            item = entry.primary,
                            burstCount = if (entry.isBurstStack) entry.burstItems.size else 0,
                            viewModel = viewModel,
                            onClick = {
                                if (entry.isBurstStack) {
                                    activeBurstStack = entry.burstItems
                                } else {
                                    onOpenMediaItem(entry.primary)
                                }
                            }
                        )
                    }
                }
            }
        }

        // Part 15: Interactive Best-Shot Burst Picker & Stack Manager Overlay
        activeBurstStack?.let { stack ->
            BurstBestShotPickerOverlay(
                burstItems = stack,
                viewModel = viewModel,
                onDismiss = { activeBurstStack = null },
                onEditSelected = { picked ->
                    activeBurstStack = null
                    onOpenMediaItem(picked)
                },
                onKeepSelectedAndDeleteOthers = { kept ->
                    val extras = stack.filter { it.uri != kept.uri }.map { it.uri }
                    if (extras.isEmpty()) {
                        activeBurstStack = null
                    } else {
                        viewModel.deleteMediaBatch(
                            uris = extras,
                            onNeedConsent = { sender ->
                                deleteConsentLauncher.launch(IntentSenderRequest.Builder(sender).build())
                            },
                            onComplete = { delCount ->
                                activeBurstStack = null
                                viewModel.showToast("Kept Best Shot & Deleted $delCount extra burst frames!")
                            }
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun GalleryThumbnailTile(
    item: GalleryMediaItem,
    burstCount: Int = 0,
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
                viewModel.mediaExport.loadVideoThumbnailCached(item.uri, targetSize = 360)
            } else {
                viewModel.mediaExport.decodeThumbnailCached(item.uri, maxDimension = 360)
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
            if (item.displayName.contains("GRADED") || item.displayName.contains("CINE") || item.displayName.contains("LUMINA_TL")) {
                val isGradedClip = item.displayName.contains("GRADED")
                val isTlClip = item.displayName.contains("LUMINA_TL")
                val bgCol = when {
                    isGradedClip -> MintOptimal.copy(alpha = 0.9f)
                    isTlClip -> CyanPeak.copy(alpha = 0.92f)
                    else -> LeicaRed.copy(alpha = 0.85f)
                }
                val badgeTxt = when {
                    isGradedClip -> "GRADED"
                    isTlClip -> "TIMELAPSE"
                    else -> "CINE"
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(bgCol)
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badgeTxt,
                        color = if (isGradedClip || isTlClip) Color.Black else Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        } else {
            if (burstCount > 1) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(AppleGold)
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "BURST ($burstCount)",
                        color = Color.Black,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
            val isUhdr = item.displayName.contains("UHDR")
            val isNight = item.displayName.contains("NIGHT")
            val isDual = item.displayName.contains("DUAL")
            val isTrails = item.displayName.contains("TRAILS")
            val isNd = item.displayName.contains("LUMINA_ND_")
            if (isRefocusable || isUhdr || isNight || isDual || isTrails || isNd || item.displayName.contains("HDR") || item.displayName.contains("8K") || item.displayName.contains("PORTRAIT")) {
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
                        isTrails -> "LIGHT TRAILS"
                        isNd -> "ND SILKY"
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
                        color = if (isRefocusable || isUhdr || isNd) MintOptimal else AppleGold,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}


// =============================================================================
// PART 15: BEST-SHOT BURST PICKER & STACK MANAGER (C++17 AI SHARPNESS SCORING!)
// =============================================================================
@Composable
private fun BurstBestShotPickerOverlay(
    burstItems: List<GalleryMediaItem>,
    viewModel: CameraViewModel,
    onDismiss: () -> Unit,
    onEditSelected: (GalleryMediaItem) -> Unit,
    onKeepSelectedAndDeleteOthers: (GalleryMediaItem) -> Unit
) {
    var selectedIdx by remember(burstItems) { mutableIntStateOf(0) }
    var scores by remember(burstItems) { mutableStateOf<Map<android.net.Uri, Float>>(emptyMap()) }
    var bestIdx by remember(burstItems) { mutableIntStateOf(0) }
    var isScoring by remember(burstItems) { mutableStateOf(true) }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(burstItems) {
        isScoring = true
        val computed = viewModel.scoreBurstStackSharpness(burstItems)
        scores = computed
        val winner = burstItems.indices.maxByOrNull { idx -> computed[burstItems[idx].uri] ?: 0f } ?: 0
        bestIdx = winner
        selectedIdx = winner
        isScoring = false
    }

    val currentItem = burstItems.getOrElse(selectedIdx) { burstItems.first() }

    LaunchedEffect(currentItem.uri) {
        previewBmp = withContext(Dispatchers.IO) {
            viewModel.mediaExport.decodeBitmap(currentItem.uri, maxDimension = 1400)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xF505070B))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close Burst Picker", tint = Color.White)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Burst Best-Shot Picker (${selectedIdx + 1}/${burstItems.size})",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isScoring) "C++17 Analyzing Sharpness..." else if (selectedIdx == bestIdx) "★ AI Crowned Sharpest Frame" else "Tap ★ frame for AI Best Shot",
                        color = if (selectedIdx == bestIdx) MintOptimal else AppleGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                TextButton(onClick = { onEditSelected(currentItem) }) {
                    Text("Edit", color = AppleGold, fontWeight = FontWeight.ExtraBold)
                }
            }

            // Large Preview Stage
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                previewBmp?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = currentItem.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))
                    )
                } ?: CircularProgressIndicator(color = AppleGold)

                if (!isScoring) {
                    val sc = scores[currentItem.uri] ?: 0f
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selectedIdx == bestIdx) MintOptimal else Color(0xCC000000))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (selectedIdx == bestIdx) "★ AI BEST • Sharpness ${sc.toInt()}" else "Frame #${selectedIdx + 1} • Sharpness ${sc.toInt()}",
                            color = if (selectedIdx == bestIdx) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }

            // Filmstrip Scrubber of All Burst Frames
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                burstItems.forEachIndexed { idx, media ->
                    var thumb by remember(media.uri) { mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(media.uri) {
                        thumb = withContext(Dispatchers.IO) {
                            viewModel.mediaExport.decodeThumbnailCached(media.uri, maxDimension = 200)
                        }
                    }
                    val isSel = idx == selectedIdx
                    val isBest = !isScoring && idx == bestIdx
                    Box(
                        modifier = Modifier
                            .size(width = 68.dp, height = 84.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF151822))
                            .border(
                                width = if (isSel) 2.5.dp else 1.dp,
                                color = when {
                                    isSel -> AppleGold
                                    isBest -> MintOptimal
                                    else -> SubtleBorder
                                },
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable { selectedIdx = idx }
                    ) {
                        thumb?.let { b ->
                            Image(
                                bitmap = b.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (isBest) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                                    .clip(CircleShape)
                                    .background(MintOptimal)
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            ) {
                                Text("★", color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(3.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xCC000000))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            Text("#${idx + 1}", color = Color.White, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Bottom Action Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onEditSelected(currentItem) },
                    modifier = Modifier.weight(1f).height(44.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AppleGold)
                ) {
                    Text("Edit Selected", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Button(
                    onClick = { onKeepSelectedAndDeleteOthers(currentItem) },
                    modifier = Modifier.weight(1.35f).height(44.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MintOptimal, contentColor = Color.Black)
                ) {
                    Text("Keep #${selectedIdx + 1} & Clean Up (${burstItems.size - 1})", fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                }
            }
        }
    }
}

// =============================================================================
// PART 7 + PART 11: LIVE OPENGL ES 3.0 VIDEO LUT PLAYER, TRIM STUDIO & REAL MP4 EXPORT
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoGradingPlayerScreen(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    isExpandedScreen: Boolean,
    onClose: () -> Unit,
    onReturnHome: () -> Unit = onClose
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val exporter = remember(context) { VideoGradingExporter(context) }

    val uiState by viewModel.uiState.collectAsState()
    var playerViewRef by remember { mutableStateOf<ProGpuVideoPlayerView?>(null) }
    var playback by remember { mutableStateOf(VideoPlaybackState()) }
    var params by remember(item.uri) { mutableStateOf(ColorGradeParams()) }
    var selectedVideoLutData by remember(item.uri) { mutableStateOf<CubeLutData?>(null) }

    val videoCubePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importCubeLutFromUri(uri) { imported ->
                params = params.copy(customLutId = imported.id, customLutStrength = 1.0f)
            }
        }
    }

    LaunchedEffect(params.customLutId) {
        selectedVideoLutData = withContext(Dispatchers.IO) {
            viewModel.cubeLutManager.loadLutById(params.customLutId)
        }
    }

    LaunchedEffect(playerViewRef, selectedVideoLutData) {
        playerViewRef?.updateCustomLut(selectedVideoLutData)
    }
    var applyLogToRec709 by remember(item.uri) { mutableStateOf(item.displayName.contains("CINE")) }
    var showOriginal by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }

    // Part 11: Dual-Handle Trim In / Out + Hardware Export State
    var trimStartMs by remember(item.uri) { mutableLongStateOf(0L) }
    var trimEndMs by remember(item.uri) { mutableLongStateOf(item.durationMs.coerceAtLeast(1000L)) }
    var trimInitialized by remember(item.uri) { mutableStateOf(false) }
    var exportCodec by remember(item.uri) { mutableStateOf(VideoExportCodec.HEVC) }
    var exportMuteAudio by remember(item.uri) { mutableStateOf(false) }
    var videoAnamorphic by remember(item.uri) { mutableStateOf(AnamorphicMode.OFF) }

    LaunchedEffect(playerViewRef, videoAnamorphic) {
        playerViewRef?.setAnamorphicFactor(videoAnamorphic.squeezeFactor)
    }
    var isExporting by remember(item.uri) { mutableStateOf(false) }
    var exportProgress by remember(item.uri) { mutableFloatStateOf(0f) }
    var showExifSheet by remember(item.uri) { mutableStateOf(false) }

    // Sync exact duration once MediaPlayer prepares
    LaunchedEffect(playback.isPrepared, playback.durationMs) {
        if (playback.isPrepared && playback.durationMs > 0) {
            val dur = playback.durationMs.toLong()
            if (!trimInitialized || trimEndMs > dur || trimEndMs <= 1000L) {
                trimStartMs = 0L
                trimEndMs = dur
                trimInitialized = true
            }
        }
    }

    // Keep live player looping cleanly inside the user's selected Trim In/Out range
    LaunchedEffect(playerViewRef, trimStartMs, trimEndMs) {
        playerViewRef?.setTrimRangeMs(trimStartMs.toInt(), trimEndMs.toInt())
    }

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
            exporter.cancel()
            playerViewRef?.onPause()
            playerViewRef?.releaseAll()
        }
    }

    fun launchRealVideoExport() {
        if (isExporting) return
        val totalDur = playback.durationMs.toLong().coerceAtLeast(item.durationMs).coerceAtLeast(500L)
        val safeStart = trimStartMs.coerceIn(0L, (totalDur - 300L).coerceAtLeast(0L))
        val safeEnd = trimEndMs.coerceIn((safeStart + 250L).coerceAtMost(totalDur), totalDur)

        playerViewRef?.pausePlayback()
        isExporting = true
        exportProgress = 0.02f

        val outFile = viewModel.mediaExport.createVideoOutputFile(prefix = "LUMINA_GRADED")
        exporter.startExport(
            request = VideoExportRequest(
                sourceUri = item.uri,
                outputFile = outFile,
                params = params,
                applyLogToRec709 = applyLogToRec709,
                trimStartMs = safeStart,
                trimEndMs = safeEnd,
                totalDurationMs = totalDur,
                codec = exportCodec,
                muteAudio = exportMuteAudio,
                customLut = selectedVideoLutData,
                anamorphicFactor = videoAnamorphic.squeezeFactor
            ),
            onProgress = { frac ->
                exportProgress = frac
            },
            onCompleted = { file, usedCodec ->
                scope.launch(Dispatchers.IO) {
                    val savedUri = viewModel.mediaExport.publishVideoToMediaStore(file)
                    viewModel.refreshGallery()
                    withContext(Dispatchers.Main) {
                        isExporting = false
                        exportProgress = 0f
                        val clipSec = (safeEnd - safeStart).coerceAtLeast(100L) / 1000f
                        if (savedUri != null) {
                            viewModel.showToast(
                                String.format(
                                    "Exported Graded MP4 (%.1fs • %s • %s)!",
                                    clipSec,
                                    usedCodec.label,
                                    params.profile.label
                                )
                            )
                        } else {
                            viewModel.showToast("Export finished, but failed saving to Gallery")
                        }
                    }
                }
            },
            onError = { errMsg ->
                isExporting = false
                exportProgress = 0f
                viewModel.showToast("Export failed: $errMsg")
            }
        )
    }

    Scaffold(
        containerColor = ObsidianBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianBg),
                navigationIcon = {
                    IconButton(onClick = {
                        if (isExporting) {
                            exporter.cancel()
                            isExporting = false
                            viewModel.showToast("Video export cancelled")
                        }
                        onClose()
                    }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                    }
                },
                title = {
                    Column {
                        Text("Video LUT & Trim Studio", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${playback.videoWidth}×${playback.videoHeight} • Clip ${formatDurationTenthsMs((trimEndMs - trimStartMs).coerceAtLeast(0L))}",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 10.sp
                        )
                    }
                },
                actions = {
                    IconButton(
                        enabled = !isExporting,
                        onClick = { showExifSheet = true }
                    ) {
                        Icon(Icons.Rounded.Info, contentDescription = "EXIF & Metadata", tint = CyanPeak)
                    }
                    IconButton(
                        enabled = !isExporting,
                        onClick = onReturnHome
                    ) {
                        Icon(Icons.Rounded.PhotoCamera, contentDescription = "Camera Home", tint = Color.White.copy(alpha = 0.85f))
                    }
                    IconButton(
                        enabled = !isExporting,
                        onClick = { showOriginal = !showOriginal }
                    ) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = "Before/After",
                            tint = if (showOriginal) AppleGold else Color.White
                        )
                    }
                    // Grab Full-Res Graded Still Frame from Video
                    IconButton(
                        enabled = !isExporting,
                        onClick = {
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
                        }
                    ) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = "Grab Graded Frame", tint = AppleGold)
                    }
                    // Save Non-Destructive Look Preset
                    IconButton(
                        enabled = !isExporting,
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                viewModel.mediaExport.saveVideoGradePreset(item.displayName, params, applyLogToRec709)
                                withContext(Dispatchers.Main) {
                                    viewModel.showToast("Saved Video LUT Look Preset!")
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Rounded.BookmarkAdded, contentDescription = "Save Look Preset", tint = Color.White)
                    }
                    // Part 11: Real Hardware-Accelerated Graded + Trimmed MP4 Export!
                    IconButton(
                        enabled = !isExporting && playback.isPrepared,
                        onClick = { launchRealVideoExport() }
                    ) {
                        Icon(Icons.Rounded.MovieCreation, contentDescription = "Export Graded MP4", tint = MintOptimal)
                    }
                }
            )
        }
    ) { padding ->
        val totalDurationFloat = playback.durationMs.coerceAtLeast(1000).toFloat()

        val playerPane: @Composable (Modifier) -> Unit = { mod ->
            Column(modifier = mod.background(Color.Black)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clickable(enabled = !isExporting) { playerViewRef?.togglePlayPause() },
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

                    if (!playback.isPlaying && playback.isPrepared && !isExporting) {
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

                    // Part 11: Live Hardware Video Export Progress HUD
                    if (isExporting) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xBB040508)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(min = 240.dp, max = 300.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(Color(0xF00D1018))
                                    .border(1.dp, MintOptimal.copy(alpha = 0.6f), RoundedCornerShape(22.dp))
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(64.dp)) {
                                    CircularProgressIndicator(
                                        progress = { exportProgress.coerceIn(0.02f, 1f) },
                                        color = MintOptimal,
                                        trackColor = Color.White.copy(alpha = 0.14f),
                                        strokeWidth = 4.5.dp,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Text(
                                        text = "${(exportProgress * 100f).toInt()}%",
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                                Text(
                                    text = "Rendering Graded MP4...",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${exportCodec.label} • ${params.profile.label} • ${formatDurationTenthsMs((trimEndMs - trimStartMs).coerceAtLeast(0L))}",
                                    color = AppleGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                OutlinedButton(
                                    onClick = {
                                        exporter.cancel()
                                        isExporting = false
                                        exportProgress = 0f
                                        viewModel.showToast("Export cancelled")
                                    },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = LeicaRed),
                                    modifier = Modifier.height(34.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
                                ) {
                                    Text("Cancel Export", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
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
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        enabled = !isExporting,
                        onClick = { playerViewRef?.togglePlayPause() },
                        modifier = Modifier.size(34.dp)
                    ) {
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
                        enabled = !isExporting,
                        value = playback.positionMs.toFloat().coerceIn(0f, totalDurationFloat),
                        onValueChange = { playerViewRef?.seekToMs(it.toInt()) },
                        valueRange = 0f..totalDurationFloat,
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
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "Mute Preview",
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
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                // =============================================================
                // PART 11: TRIM IN/OUT TIMELINE + REAL MP4 EXPORT STUDIO CARD
                // =============================================================
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF151924))
                        .border(1.dp, MintOptimal.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
                        .padding(11.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("TRIM & GPU MP4 EXPORT", color = MintOptimal, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            Text(
                                text = "IN ${formatDurationTenthsMs(trimStartMs)}  •  OUT ${formatDurationTenthsMs(trimEndMs)}  (${formatDurationTenthsMs((trimEndMs - trimStartMs).coerceAtLeast(0L))})",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Button(
                            enabled = !isExporting && playback.isPrepared,
                            onClick = { launchRealVideoExport() },
                            colors = ButtonDefaults.buttonColors(containerColor = MintOptimal, contentColor = Color.Black),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Rounded.MovieCreation, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Export MP4", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }

                    // Dual-Handle In/Out Trim RangeSlider
                    val safeStartF = trimStartMs.toFloat().coerceIn(0f, (totalDurationFloat - 300f).coerceAtLeast(0f))
                    val safeEndF = trimEndMs.toFloat().coerceIn((safeStartF + 250f).coerceAtMost(totalDurationFloat), totalDurationFloat)
                    RangeSlider(
                        enabled = !isExporting && playback.durationMs > 400,
                        value = safeStartF..safeEndF,
                        onValueChange = { range ->
                            val newStart = range.start.toLong().coerceAtLeast(0L)
                            val newEnd = range.endInclusive.toLong().coerceAtLeast(newStart + 250L)
                            val movedStart = (newStart != trimStartMs)
                            trimStartMs = newStart
                            trimEndMs = newEnd
                            playerViewRef?.seekToMs(if (movedStart) newStart.toInt() else newEnd.toInt())
                        },
                        valueRange = 0f..totalDurationFloat,
                        colors = SliderDefaults.colors(
                            thumbColor = MintOptimal,
                            activeTrackColor = MintOptimal,
                            inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                        )
                    )

                    // Quick Trim & Export Option Chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StudioChip(label = "Set In", active = false, accent = AppleGold) {
                            val pos = playback.positionMs.toLong()
                            if (pos < trimEndMs - 250L) trimStartMs = pos
                        }
                        StudioChip(label = "Set Out", active = false, accent = AppleGold) {
                            val pos = playback.positionMs.toLong()
                            if (pos > trimStartMs + 250L) trimEndMs = pos
                        }
                        StudioChip(label = "Full Clip", active = false, accent = Color.White) {
                            trimStartMs = 0L
                            trimEndMs = playback.durationMs.toLong().coerceAtLeast(1000L)
                        }
                        StudioChip(
                            label = "Codec: ${exportCodec.label}",
                            active = exportCodec == VideoExportCodec.HEVC,
                            accent = MintOptimal
                        ) {
                            exportCodec = if (exportCodec == VideoExportCodec.HEVC) VideoExportCodec.H264 else VideoExportCodec.HEVC
                        }
                        StudioChip(
                            label = if (exportMuteAudio) "Audio: MUTE" else "Audio: ON",
                            active = exportMuteAudio,
                            accent = LeicaRed
                        ) {
                            exportMuteAudio = !exportMuteAudio
                        }
                        StudioChip(
                            label = "Desqueeze: ${videoAnamorphic.shortTag}",
                            active = videoAnamorphic != AnamorphicMode.OFF,
                            accent = CyanPeak
                        ) {
                            val entries = AnamorphicMode.entries
                            videoAnamorphic = entries[(videoAnamorphic.ordinal + 1) % entries.size]
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("CINEMATIC LOG & LUT GRADING", color = AppleGold, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (applyLogToRec709) MintOptimal.copy(alpha = 0.25f) else Color(0xFF1A1E29))
                            .border(1.dp, if (applyLogToRec709) MintOptimal else SubtleBorder, RoundedCornerShape(12.dp))
                            .clickable(enabled = !isExporting) { applyLogToRec709 = !applyLogToRec709 }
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
                                .clickable(enabled = !isExporting) { params = params.copy(profile = preset) }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(preset.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Part 12: Custom .cube 3D LUT Selector (Live GPU + Baked into MP4 Export!)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StudioChip(label = "+ Import .cube", active = true, accent = MintOptimal) {
                        if (!isExporting) videoCubePicker.launch(arrayOf("*/*"))
                    }
                    if (params.customLutId != null) {
                        StudioChip(label = "3D LUT Off", active = false, accent = Color.White) {
                            if (!isExporting) params = params.copy(customLutId = null)
                        }
                    }
                    uiState.customLuts.forEach { lut ->
                        val active = params.customLutId == lut.id
                        StudioChip(label = "${lut.name} ${lut.size}³", active = active, accent = AppleGold) {
                            if (!isExporting) params = params.copy(customLutId = if (active) null else lut.id)
                        }
                    }
                }
                if (params.customLutId != null) {
                    GradeSlider("3D LUT Mix", params.customLutStrength, 0f..1f) { if (!isExporting) params = params.copy(customLutStrength = it) }
                }

                GradeSlider("Exposure", params.exposure, -1.5f..1.5f) { if (!isExporting) params = params.copy(exposure = it) }
                GradeSlider("Contrast", params.contrast, -0.5f..0.8f) { if (!isExporting) params = params.copy(contrast = it) }
                GradeSlider("Highlights", params.highlights, -1f..1f) { if (!isExporting) params = params.copy(highlights = it) }
                GradeSlider("Shadows", params.shadows, -1f..1f) { if (!isExporting) params = params.copy(shadows = it) }
                GradeSlider("Temperature", params.temperature, -1f..1f) { if (!isExporting) params = params.copy(temperature = it) }
                GradeSlider("Tint", params.tint, -1f..1f) { if (!isExporting) params = params.copy(tint = it) }
                GradeSlider("Saturation", params.saturation, -1f..1f) { if (!isExporting) params = params.copy(saturation = it) }
                GradeSlider("Vibrance", params.vibrance, -1f..1f) { if (!isExporting) params = params.copy(vibrance = it) }
                GradeSlider("Vignette", params.vignette, 0f..1f) { if (!isExporting) params = params.copy(vignette = it) }
            }
        }

        if (isExpandedScreen) {
            Row(modifier = Modifier.fillMaxSize().padding(padding)) {
                playerPane(Modifier.weight(1.4f).fillMaxHeight())
                gradingPane(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                playerPane(Modifier.weight(1.15f).fillMaxWidth())
                gradingPane(Modifier.weight(1f).fillMaxWidth())
            }
        }

        if (showExifSheet) {
            ExifMetadataInspectorDialog(
                item = item,
                viewModel = viewModel,
                onDismiss = { showExifSheet = false }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColorGradingEditorScreen(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    isExpandedScreen: Boolean,
    onClose: () -> Unit,
    onReturnHome: () -> Unit = onClose
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val uiState by viewModel.uiState.collectAsState()
    var originalBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var isUltraHdrSource by remember(item.uri) { mutableStateOf(false) }
    var portraitSidecar by remember(item.uri) { mutableStateOf<PortraitSidecarData?>(null) }
    var gradedBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var params by remember(item.uri) { mutableStateOf(ColorGradeParams()) }
    var selectedPhotoLutData by remember(item.uri) { mutableStateOf<CubeLutData?>(null) }

    val photoCubePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importCubeLutFromUri(uri) { imported ->
                params = params.copy(customLutId = imported.id, customLutStrength = 1.0f)
            }
        }
    }

    LaunchedEffect(params.customLutId) {
        selectedPhotoLutData = withContext(Dispatchers.IO) {
            viewModel.cubeLutManager.loadLutById(params.customLutId)
        }
    }
    var showOriginal by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var editorBorderStyle by remember(item.uri) { mutableStateOf(FilmBorderStyle.OFF) }
    var cropSettings by remember(item.uri) { mutableStateOf(PhotoCropSettings()) }
    var showCropControls by remember(item.uri) { mutableStateOf(false) }
    var rawDevelopParams by remember(item.uri) { mutableStateOf(RawDevelopParams()) }
    var showRawDevelop by remember(item.uri) { mutableStateOf(item.mimeType.contains("dng", ignoreCase = true) || item.displayName.contains("RAW", ignoreCase = true)) }
    var showExifSheet by remember(item.uri) { mutableStateOf(false) }

    // Part 8: Dual-Tab Studio Switcher (Color Grade vs Gallery Portrait Studio)
    var activeTab by remember(item.uri) { mutableStateOf(GalleryEditorTab.COLOR) }

    // Part 3 + Part 8: Optical Bokeh Controls
    var portraitFStop by remember(item.uri) { mutableFloatStateOf(2.0f) }
    var portraitFocusDepth by remember(item.uri) { mutableFloatStateOf(0.04f) }
    var portraitBokehStyle by remember(item.uri) { mutableStateOf(BokehStyle.NATURAL_OPTICAL) }
    var refocusTapMarker by remember(item.uri) { mutableStateOf<Offset?>(null) }
    var showDepthMapPreview by remember(item.uri) { mutableStateOf(false) }

    // Part 8: Gallery Portrait Studio (Manual Selective Brush + Dedicated Person Detection)
    var maskController by remember(item.uri) { mutableStateOf<PortraitMaskStudioController?>(null) }
    var manualStudioEnabled by remember(item.uri) { mutableStateOf(false) }
    var brushTool by remember(item.uri) { mutableStateOf(PortraitBrushTool.KEEP_SHARP) }
    var brushSizeNorm by remember(item.uri) { mutableFloatStateOf(0.065f) }
    var edgeSoftness by remember(item.uri) { mutableFloatStateOf(0.28f) }
    var smartEdgeMatte by remember(item.uri) { mutableStateOf(true) }
    var showMaskOverlay by remember(item.uri) { mutableStateOf(true) }
    var maskOverlayBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var maskRevision by remember(item.uri) { mutableIntStateOf(0) }
    var brushCursorPos by remember { mutableStateOf<Offset?>(null) }
    var isPaintingNow by remember { mutableStateOf(false) }
    var isDetectingPerson by remember { mutableStateOf(false) }
    var personDetectionResult by remember(item.uri) { mutableStateOf<GalleryPersonDetectionResult?>(null) }

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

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

    DisposableEffect(item.uri) {
        onDispose {
            maskController?.release()
            maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    LaunchedEffect(item.uri) {
        val sidecar = withContext(Dispatchers.IO) {
            viewModel.mediaExport.loadPortraitSidecar(item.displayName, maxDimension = 1400)
        }
        val baseBmp = if (sidecar != null) {
            portraitSidecar = sidecar
            portraitFStop = sidecar.initialFStop
            portraitFocusDepth = sidecar.initialFocusDepth
            portraitBokehStyle = BokehStyle.entries.getOrElse(sidecar.initialBokehStyle) { BokehStyle.NATURAL_OPTICAL }
            sidecar.cleanSharpBitmap
        } else {
            val decoded = withContext(Dispatchers.IO) {
                viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 1600)
            }
            isUltraHdrSource = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                (decoded?.hasGainmap() == true)
            decoded
        }
        originalBitmap = baseBmp

        if (baseBmp != null) {
            val ctrl = PortraitMaskStudioController(baseBmp.width, baseBmp.height, maxMaskDim = 512)
            if (sidecar != null) {
                ctrl.loadFromPortraitSidecarAlpha(sidecar.depthAlphaBitmap)
            }
            maskController = ctrl
            maskOverlayBitmap = ctrl.buildOverlayBitmap()
        }
    }

    // Helper: Run Dedicated On-Device Person Detection (ML Kit Segmentation + Accurate Face Detection)
    fun runDedicatedPersonDetection(keepPersonSharp: Boolean = true) {
        val src = originalBitmap ?: return
        val ctrl = maskController ?: return
        if (isDetectingPerson) return
        isDetectingPerson = true
        scope.launch(Dispatchers.Default) {
            val res = viewModel.aiAnalyzer.detectPeopleForGalleryPortrait(src)
            withContext(Dispatchers.Main) {
                personDetectionResult = res
                if (res.personDetected) {
                    ctrl.applyPersonConfidenceMask(res.confidence, res.width, res.height, keepPersonSharp)
                    manualStudioEnabled = true
                    maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                    maskOverlayBitmap = ctrl.buildOverlayBitmap()
                    maskRevision++
                    val noun = if (res.personCount == 1) "1 person" else "${res.personCount} people"
                    viewModel.showToast("Detected $noun — refine with Keep Sharp / Add Blur brush!")
                } else {
                    viewModel.showToast("No person detected — paint areas manually with Blur/Sharp brush")
                }
                isDetectingPerson = false
            }
        }
    }

    // Live C++ Render Pipeline:
    // Priority 1: If Part 8 Manual Portrait Studio is active -> C++ RGB-Guided Mask Matte + 44-tap Optical Bokeh!
    // Priority 2: Else if Part 3 8F Portrait sidecar exists -> C++ Optical Bokeh Refocus!
    // Then -> C++ Non-Destructive Color Grading + Leica/Apple LUTs!
    LaunchedEffect(
        originalBitmap,
        portraitSidecar,
        manualStudioEnabled,
        maskRevision,
        edgeSoftness,
        smartEdgeMatte,
        portraitFStop,
        portraitFocusDepth,
        portraitBokehStyle,
        params,
        selectedPhotoLutData,
        cropSettings,
        rawDevelopParams,
        editorBorderStyle
    ) {
        val rawBase = originalBitmap ?: return@LaunchedEffect
        val sidecar = portraitSidecar
        val ctrl = maskController
        val useManualMask = manualStudioEnabled && ctrl != null

        val out = withContext(Dispatchers.Default) {
            // RAW develop is a full-frame pixel loop — keep it off the main thread
            // (it previously ran in the LaunchedEffect body, janking every slider tick).
            val baseSrc = if (rawDevelopParams != RawDevelopParams()) {
                viewModel.mediaExport.developPhotoWithRawControls(rawBase, rawDevelopParams)
            } else rawBase
            val bokehStage = when {
                useManualMask -> {
                    val depthMap = Bitmap.createBitmap(baseSrc.width, baseSrc.height, Bitmap.Config.ARGB_8888)
                    val mapOk = NativeImageEngine.nativeBuildManualPortraitDepthMap(
                        srcBitmap = baseSrc,
                        maskBitmap = ctrl!!.getMaskBitmap(),
                        outDepthAlphaBitmap = depthMap,
                        featherStrength = edgeSoftness,
                        edgeAwareMatting = smartEdgeMatte
                    )
                    if (mapOk) {
                        val bOut = Bitmap.createBitmap(baseSrc.width, baseSrc.height, Bitmap.Config.ARGB_8888)
                        NativeImageEngine.nativeRenderPortraitBokeh(
                            cleanSharpBitmap = baseSrc,
                            depthAlphaBitmap = depthMap,
                            outputBitmap = bOut,
                            fStop = portraitFStop,
                            focusDepth = 0.04f,
                            bokehStyle = portraitBokehStyle.styleIndex
                        )
                        depthMap.recycle()
                        bOut
                    } else {
                        depthMap.recycle()
                        baseSrc
                    }
                }
                sidecar != null -> {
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
                }
                else -> baseSrc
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
            val lutData = selectedPhotoLutData
            val lutStage = if (lutData != null && params.customLutStrength > 0.01f) {
                val lutOut = Bitmap.createBitmap(dst.width, dst.height, Bitmap.Config.ARGB_8888)
                NativeImageEngine.nativeApplyCube3dLut(dst, lutOut, lutData.rgbFloats, lutData.size, params.customLutStrength)
                dst.recycle()
                lutOut
            } else dst
            val finalPreviewDst = if (cropSettings.isModified) {
                val cropped = PhotoCropStudioHelper.applyCropAndTransform(lutStage, cropSettings)
                if (cropped !== lutStage && !lutStage.isRecycled) lutStage.recycle()
                cropped
            } else lutStage

            val withBorderPreview = if (editorBorderStyle != FilmBorderStyle.OFF) {
                val bBmp = FilmBorderRenderer.applyBorder(
                    source = finalPreviewDst,
                    style = editorBorderStyle,
                    meta = FilmBorderMetadata(
                        focalLength35mm = uiState.capabilities.activeLensFocal35mm,
                        apertureLabel = if (portraitSidecar != null || manualStudioEnabled) String.format("f/%.1f", portraitFStop) else "f/1.8",
                        shutterLabel = "1/125s",
                        isoLabel = "ISO 100",
                        profileLabel = params.profile.label
                    )
                )
                finalPreviewDst.recycle()
                bBmp
            } else finalPreviewDst

            if (editorBorderStyle == FilmBorderStyle.OFF && !useManualMask && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && baseSrc.hasGainmap()) {
                withBorderPreview.gainmap = baseSrc.gainmap
            }
            if (bokehStage !== baseSrc) bokehStage.recycle()
            if (baseSrc !== rawBase && !baseSrc.isRecycled) baseSrc.recycle()
            withBorderPreview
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
                        text = if (activeTab == GalleryEditorTab.PORTRAIT_STUDIO) "Portrait Studio" else "Color Studio",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    IconButton(onClick = { showExifSheet = true }) {
                        Icon(Icons.Rounded.Info, contentDescription = "EXIF & GPS Info", tint = CyanPeak)
                    }
                    IconButton(onClick = onReturnHome) {
                        Icon(Icons.Rounded.PhotoCamera, contentDescription = "Camera Home", tint = Color.White.copy(alpha = 0.85f))
                    }
                    if (activeTab == GalleryEditorTab.PORTRAIT_STUDIO) {
                        IconButton(onClick = { showMaskOverlay = !showMaskOverlay }) {
                            Icon(
                                Icons.Rounded.Layers,
                                contentDescription = "Toggle Mask Overlay",
                                tint = if (showMaskOverlay) MintOptimal else Color.White
                            )
                        }
                    } else if (portraitSidecar != null) {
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
                        editorBorderStyle = FilmBorderStyle.OFF
                        cropSettings = PhotoCropSettings()
                        rawDevelopParams = RawDevelopParams()
                        manualStudioEnabled = false
                        personDetectionResult = null
                        maskController?.let { c ->
                            c.fillAllSharp()
                            maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                            maskOverlayBitmap = c.buildOverlayBitmap()
                            maskRevision++
                        }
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
                                val useManualExport = manualStudioEnabled && maskController != null
                                val fullSidecar = if (!useManualExport && portraitSidecar != null) {
                                    viewModel.mediaExport.loadPortraitSidecar(item.displayName, maxDimension = 3000)
                                } else null

                                var builtDepthForSidecar: Bitmap? = null
                                var cleanBaseForSidecar: Bitmap? = null

                                val fullBase = when {
                                    useManualExport -> {
                                        val srcFull = if (portraitSidecar != null) {
                                            viewModel.mediaExport.loadPortraitSidecar(item.displayName, maxDimension = 2800)?.cleanSharpBitmap
                                        } else {
                                            viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 2800)
                                        }
                                        if (srcFull != null) {
                                            val dMap = Bitmap.createBitmap(srcFull.width, srcFull.height, Bitmap.Config.ARGB_8888)
                                            val ok = NativeImageEngine.nativeBuildManualPortraitDepthMap(
                                                srcBitmap = srcFull,
                                                maskBitmap = maskController!!.getMaskBitmap(),
                                                outDepthAlphaBitmap = dMap,
                                                featherStrength = edgeSoftness,
                                                edgeAwareMatting = smartEdgeMatte
                                            )
                                            if (ok) {
                                                val bOut = Bitmap.createBitmap(srcFull.width, srcFull.height, Bitmap.Config.ARGB_8888)
                                                NativeImageEngine.nativeRenderPortraitBokeh(
                                                    cleanSharpBitmap = srcFull,
                                                    depthAlphaBitmap = dMap,
                                                    outputBitmap = bOut,
                                                    fStop = portraitFStop,
                                                    focusDepth = 0.04f,
                                                    bokehStyle = portraitBokehStyle.styleIndex
                                                )
                                                cleanBaseForSidecar = srcFull
                                                builtDepthForSidecar = dMap
                                                bOut
                                            } else {
                                                dMap.recycle()
                                                srcFull
                                            }
                                        } else null
                                    }
                                    fullSidecar != null -> {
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
                                    }
                                    else -> viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 4096)
                                }

                                if (fullBase != null) {
                                    // RAW develop was preview-only: apply it to the export
                                    // source too, otherwise saved photos lose the adjustments.
                                    val gradeSrc = if (rawDevelopParams != RawDevelopParams()) {
                                        viewModel.mediaExport.developPhotoWithRawControls(fullBase, rawDevelopParams)
                                    } else fullBase
                                    val fullDst = Bitmap.createBitmap(fullBase.width, fullBase.height, Bitmap.Config.ARGB_8888)
                                    NativeImageEngine.nativeApplyColorGrade(
                                        srcBitmap = gradeSrc,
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
                                    if (gradeSrc !== fullBase && !gradeSrc.isRecycled) gradeSrc.recycle()
                                    val prefix = when {
                                        useManualExport -> "LUMINA_PORTRAIT_STUDIO"
                                        portraitSidecar != null -> "LUMINA_REFOCUS"
                                        else -> "LUMINA_GRADED"
                                    }
                                    val expLut = selectedPhotoLutData
                                    val lutFullStage = if (expLut != null && params.customLutStrength > 0.01f) {
                                        val lutFull = Bitmap.createBitmap(fullDst.width, fullDst.height, Bitmap.Config.ARGB_8888)
                                        NativeImageEngine.nativeApplyCube3dLut(fullDst, lutFull, expLut.rgbFloats, expLut.size, params.customLutStrength)
                                        fullDst.recycle()
                                        lutFull
                                    } else fullDst
                                    val exportFinalBmp = if (cropSettings.isModified) {
                                        val cBmp = PhotoCropStudioHelper.applyCropAndTransform(lutFullStage, cropSettings)
                                        if (cBmp !== lutFullStage && !lutFullStage.isRecycled) lutFullStage.recycle()
                                        cBmp
                                    } else lutFullStage
                                    val exportWithBorder = if (editorBorderStyle != FilmBorderStyle.OFF) {
                                        val bFull = FilmBorderRenderer.applyBorder(
                                            source = exportFinalBmp,
                                            style = editorBorderStyle,
                                            meta = FilmBorderMetadata(
                                                focalLength35mm = uiState.capabilities.activeLensFocal35mm,
                                                apertureLabel = if (portraitSidecar != null || manualStudioEnabled) String.format("f/%.1f", portraitFStop) else "f/1.8",
                                                shutterLabel = "1/125s",
                                                isoLabel = "ISO 100",
                                                profileLabel = params.profile.label
                                            )
                                        )
                                        exportFinalBmp.recycle()
                                        bFull
                                    } else exportFinalBmp
                                    val savedUri = viewModel.mediaExport.saveBitmap(exportWithBorder, OutputFormat.JPEG, prefix)
                                    if (savedUri != null && cleanBaseForSidecar != null && builtDepthForSidecar != null) {
                                        viewModel.mediaExport.savePortraitSidecar(
                                            savedPhotoUri = savedUri,
                                            cleanSharpBitmap = cleanBaseForSidecar!!,
                                            depthAlphaBitmap = builtDepthForSidecar!!,
                                            initialFStop = portraitFStop,
                                            initialFocusDepth = 0.04f,
                                            initialBokehStyle = portraitBokehStyle.styleIndex
                                        )
                                    }
                                    cleanBaseForSidecar?.let { if (it !== fullBase && !it.isRecycled) it.recycle() }
                                    builtDepthForSidecar?.let { if (!it.isRecycled) it.recycle() }
                                    fullBase.recycle()
                                    if (!exportWithBorder.isRecycled) exportWithBorder.recycle()
                                    viewModel.refreshGallery()
                                    withContext(Dispatchers.Main) {
                                        viewModel.showToast(
                                            if (useManualExport) "Saved Portrait Studio Photo (f/${String.format("%.1f", portraitFStop)})!"
                                            else "Saved Studio Export!"
                                        )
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
        val isBrushPaintingMode = (activeTab == GalleryEditorTab.PORTRAIT_STUDIO && brushTool != PortraitBrushTool.PAN_ZOOM)

        val previewBox: @Composable (Modifier) -> Unit = { mod ->
            Box(
                modifier = mod
                    .background(Color.Black)
                    .pointerInput(isBrushPaintingMode, brushTool, brushSizeNorm, edgeSoftness, originalBitmap, zoomScale, panX, panY) {
                        if (isBrushPaintingMode) {
                            var lastNorm: Offset? = null
                            detectDragGestures(
                                onDragStart = { startOffset ->
                                    val bmp = originalBitmap ?: return@detectDragGestures
                                    val ctrl = maskController ?: return@detectDragGestures
                                    val norm = mapPreviewTouchToNormalizedImage(
                                        touchOffset = startOffset,
                                        containerW = size.width.toFloat(),
                                        containerH = size.height.toFloat(),
                                        imageW = bmp.width,
                                        imageH = bmp.height,
                                        zoomScale = zoomScale,
                                        panX = panX,
                                        panY = panY
                                    ) ?: return@detectDragGestures

                                    ctrl.saveUndoSnapshot()
                                    manualStudioEnabled = true
                                    isPaintingNow = true
                                    brushCursorPos = startOffset
                                    lastNorm = norm
                                    ctrl.paintStroke(
                                        fromNorm = norm,
                                        toNorm = norm,
                                        keepSharp = (brushTool == PortraitBrushTool.KEEP_SHARP),
                                        brushSizeNormalized = brushSizeNorm,
                                        softness = edgeSoftness
                                    )
                                    maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                    maskOverlayBitmap = ctrl.buildOverlayBitmap()
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val bmp = originalBitmap ?: return@detectDragGestures
                                    val ctrl = maskController ?: return@detectDragGestures
                                    val pos = change.position
                                    brushCursorPos = pos
                                    val norm = mapPreviewTouchToNormalizedImage(
                                        touchOffset = pos,
                                        containerW = size.width.toFloat(),
                                        containerH = size.height.toFloat(),
                                        imageW = bmp.width,
                                        imageH = bmp.height,
                                        zoomScale = zoomScale,
                                        panX = panX,
                                        panY = panY
                                    ) ?: return@detectDragGestures

                                    val prev = lastNorm ?: norm
                                    ctrl.paintStroke(
                                        fromNorm = prev,
                                        toNorm = norm,
                                        keepSharp = (brushTool == PortraitBrushTool.KEEP_SHARP),
                                        brushSizeNormalized = brushSizeNorm,
                                        softness = edgeSoftness
                                    )
                                    lastNorm = norm
                                    maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                    maskOverlayBitmap = ctrl.buildOverlayBitmap()
                                },
                                onDragEnd = {
                                    isPaintingNow = false
                                    brushCursorPos = null
                                    lastNorm = null
                                    // Trigger high-precision C++ RGB-Guided Bokeh re-render on finger lift!
                                    maskRevision++
                                },
                                onDragCancel = {
                                    isPaintingNow = false
                                    brushCursorPos = null
                                    lastNorm = null
                                    maskRevision++
                                }
                            )
                        }
                    }
                    .pointerInput(isBrushPaintingMode, brushTool, brushSizeNorm, edgeSoftness, originalBitmap, portraitSidecar, zoomScale, panX, panY) {
                        detectTapGestures { offset ->
                            if (isBrushPaintingMode) {
                                val bmp = originalBitmap ?: return@detectTapGestures
                                val ctrl = maskController ?: return@detectTapGestures
                                val norm = mapPreviewTouchToNormalizedImage(
                                    touchOffset = offset,
                                    containerW = size.width.toFloat(),
                                    containerH = size.height.toFloat(),
                                    imageW = bmp.width,
                                    imageH = bmp.height,
                                    zoomScale = zoomScale,
                                    panX = panX,
                                    panY = panY
                                ) ?: return@detectTapGestures
                                ctrl.saveUndoSnapshot()
                                manualStudioEnabled = true
                                ctrl.paintStroke(
                                    fromNorm = norm,
                                    toNorm = norm,
                                    keepSharp = (brushTool == PortraitBrushTool.KEEP_SHARP),
                                    brushSizeNormalized = brushSizeNorm,
                                    softness = edgeSoftness
                                )
                                maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                maskOverlayBitmap = ctrl.buildOverlayBitmap()
                                maskRevision++
                            } else {
                                val sc = portraitSidecar
                                if (sc != null && !manualStudioEnabled && zoomScale <= 1.05f) {
                                    val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                    val depthBmp = sc.depthAlphaBitmap
                                    val px = (nx * (depthBmp.width - 1)).toInt().coerceIn(0, depthBmp.width - 1)
                                    val py = (ny * (depthBmp.height - 1)).toInt().coerceIn(0, depthBmp.height - 1)
                                    val sampledPixel = depthBmp.getPixel(px, py)
                                    portraitFocusDepth = ((sampledPixel shr 8) and 0xFF) / 255f
                                    refocusTapMarker = offset
                                }
                            }
                        }
                    }
                    .pointerInput(isBrushPaintingMode) {
                        if (!isBrushPaintingMode) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                zoomScale = (zoomScale * zoom).coerceIn(1f, 6f)
                                if (zoomScale > 1f) {
                                    panX += pan.x
                                    panY += pan.y
                                } else {
                                    panX = 0f; panY = 0f
                                }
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

                // Part 8: Semi-transparent Selective Blur/Sharp Mask Overlay while in Portrait Studio
                if (activeTab == GalleryEditorTab.PORTRAIT_STUDIO &&
                    (showMaskOverlay || isPaintingNow) &&
                    !showOriginal &&
                    maskOverlayBitmap != null
                ) {
                    Image(
                        bitmap = maskOverlayBitmap!!.asImageBitmap(),
                        contentDescription = "Brush Mask Overlay",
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
                }

                // Draw Brush Ring Cursor & Detected Person Outlines
                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (refocusTapMarker != null && portraitSidecar != null && !manualStudioEnabled && zoomScale <= 1.05f) {
                        drawCircle(
                            color = AppleGold,
                            radius = 36f,
                            center = refocusTapMarker!!,
                            style = Stroke(width = 3.5f)
                        )
                    }

                    // Show Detected Person boxes briefly when overlay is active in Portrait Studio
                    val pRes = personDetectionResult
                    val bmp = originalBitmap
                    if (activeTab == GalleryEditorTab.PORTRAIT_STUDIO && showMaskOverlay && pRes != null && pRes.personBoxes.isNotEmpty() && bmp != null && zoomScale <= 1.05f) {
                        val imgAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                        val boxAspect = size.width / size.height.coerceAtLeast(1f)
                        val fitW = if (imgAspect > boxAspect) size.width else size.height * imgAspect
                        val fitH = if (imgAspect > boxAspect) size.width / imgAspect else size.height
                        val offX = (size.width - fitW) * 0.5f
                        val offY = (size.height - fitH) * 0.5f
                        pRes.personBoxes.forEach { r ->
                            drawRect(
                                color = MintOptimal.copy(alpha = 0.7f),
                                topLeft = Offset(offX + r.left * fitW, offY + r.top * fitH),
                                size = Size(r.width() * fitW, r.height() * fitH),
                                style = Stroke(width = 3f)
                            )
                        }
                    }

                    // Live Brush Ring under fingertip while painting!
                    if (isPaintingNow && brushCursorPos != null && bmp != null) {
                        val imgAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                        val boxAspect = size.width / size.height.coerceAtLeast(1f)
                        val fitMax = if (imgAspect > boxAspect) size.width else size.height
                        val ringRadius = (brushSizeNorm * fitMax * zoomScale).coerceAtLeast(14f)
                        val ringColor = if (brushTool == PortraitBrushTool.KEEP_SHARP) MintOptimal else LeicaRed
                        drawCircle(
                            color = ringColor,
                            radius = ringRadius,
                            center = brushCursorPos!!,
                            style = Stroke(width = 3.5f)
                        )
                    }
                }

                if (isDetectingPerson) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xDD0B0E14))
                            .border(1.dp, MintOptimal, RoundedCornerShape(16.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(color = MintOptimal, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                            Text("Detecting Person...", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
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
                        activeTab == GalleryEditorTab.PORTRAIT_STUDIO -> {
                            val toolHint = when (brushTool) {
                                PortraitBrushTool.KEEP_SHARP -> "BRUSH: KEEP SHARP (GREEN)"
                                PortraitBrushTool.ADD_BLUR -> "BRUSH: ADD BLUR (RED)"
                                PortraitBrushTool.PAN_ZOOM -> "PAN / ZOOM (${String.format("%.1fx", zoomScale)})"
                            }
                            "f/${String.format("%.1f", portraitFStop)} • $toolHint"
                        }
                        manualStudioEnabled -> "PORTRAIT STUDIO f/${String.format("%.1f", portraitFStop)} • ${portraitBokehStyle.label}"
                        portraitSidecar != null -> "f/${String.format("%.1f", portraitFStop)} • ${portraitBokehStyle.label} • Tap to Refocus"
                        else -> "${if (isUltraHdrSource) "ULTRA HDR • " else ""}${params.profile.label} • ${String.format("%.1fx", zoomScale)}"
                    }
                    Text(
                        text = label,
                        color = if (activeTab == GalleryEditorTab.PORTRAIT_STUDIO || showDepthMapPreview) MintOptimal else AppleGold,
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
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                // Part 8 Studio Mode Tabs: Color Grade | Portrait Studio (Works on ANY Gallery Photo!)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF171B26))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GalleryEditorTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    when {
                                        selected && tab == GalleryEditorTab.PORTRAIT_STUDIO -> MintOptimal
                                        selected -> AppleGold
                                        else -> Color.Transparent
                                    }
                                )
                                .clickable { activeTab = tab }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tab.label,
                                color = if (selected) Color.Black else Color.White.copy(alpha = 0.8f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }

                if (activeTab == GalleryEditorTab.PORTRAIT_STUDIO) {
                    // =========================================================
                    // PART 8: GALLERY PORTRAIT STUDIO PANEL
                    // =========================================================

                    // 1. Dedicated On-Device Person Detection Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF151923))
                            .border(1.dp, MintOptimal.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("DEDICATED PERSON DETECTION", color = MintOptimal, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                                val detSub = when {
                                    personDetectionResult == null -> "Auto-select people on any photo"
                                    personDetectionResult!!.personDetected -> {
                                        val c = personDetectionResult!!.personCount
                                        "✓ $c ${if (c == 1) "person" else "people"} detected & masked"
                                    }
                                    else -> "No person found — paint manually below"
                                }
                                Text(detSub, color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp)
                            }
                            Button(
                                enabled = !isDetectingPerson && originalBitmap != null,
                                onClick = { runDedicatedPersonDetection(keepPersonSharp = true) },
                                colors = ButtonDefaults.buttonColors(containerColor = MintOptimal, contentColor = Color.Black),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Icon(Icons.Rounded.PersonSearch, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Detect Person", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }

                        // Quick Selection Actions: Invert | All Blur | All Sharp | Undo | Redo | Smart Edge Matte
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StudioChip(label = "Invert", active = false, accent = AppleGold) {
                                maskController?.let { c ->
                                    c.invertMask()
                                    manualStudioEnabled = true
                                    maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                    maskOverlayBitmap = c.buildOverlayBitmap()
                                    maskRevision++
                                }
                            }
                            StudioChip(label = "All Blur", active = false, accent = LeicaRed) {
                                maskController?.let { c ->
                                    c.fillAllBlur()
                                    manualStudioEnabled = true
                                    maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                    maskOverlayBitmap = c.buildOverlayBitmap()
                                    maskRevision++
                                }
                            }
                            StudioChip(label = "All Sharp", active = false, accent = MintOptimal) {
                                maskController?.let { c ->
                                    c.fillAllSharp()
                                    manualStudioEnabled = false
                                    maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                    maskOverlayBitmap = c.buildOverlayBitmap()
                                    maskRevision++
                                }
                            }
                            StudioChip(label = "Undo", active = maskController?.canUndo == true, accent = Color.White) {
                                maskController?.let { c ->
                                    if (c.undo()) {
                                        manualStudioEnabled = c.hasAnyBlurSelected()
                                        maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                        maskOverlayBitmap = c.buildOverlayBitmap()
                                        maskRevision++
                                    }
                                }
                            }
                            StudioChip(label = "Redo", active = maskController?.canRedo == true, accent = Color.White) {
                                maskController?.let { c ->
                                    if (c.redo()) {
                                        manualStudioEnabled = c.hasAnyBlurSelected()
                                        maskOverlayBitmap?.let { if (!it.isRecycled) it.recycle() }
                                        maskOverlayBitmap = c.buildOverlayBitmap()
                                        maskRevision++
                                    }
                                }
                            }
                            StudioChip(
                                label = if (smartEdgeMatte) "RGB Edge Matte ON" else "Edge Matte OFF",
                                active = smartEdgeMatte,
                                accent = MintOptimal
                            ) {
                                smartEdgeMatte = !smartEdgeMatte
                            }
                        }
                    }

                    // 2. Selective Area Brush Tools: Keep Sharp (Green) | Add Blur (Red) | Pan/Zoom
                    Text("SELECTIVE AREA BRUSH", color = Color.White.copy(alpha = 0.65f), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PortraitBrushTool.entries.forEach { tool ->
                            val selected = brushTool == tool
                            val accent = when (tool) {
                                PortraitBrushTool.KEEP_SHARP -> MintOptimal
                                PortraitBrushTool.ADD_BLUR -> LeicaRed
                                PortraitBrushTool.PAN_ZOOM -> AppleGold
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) accent.copy(alpha = 0.25f) else Color(0xFF1A1E29))
                                    .border(1.dp, if (selected) accent else SubtleBorder, RoundedCornerShape(12.dp))
                                    .clickable { brushTool = tool }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = tool.label,
                                    color = if (selected) accent else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }

                    // Brush Size & Edge Softness Sliders
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Brush Size", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, modifier = Modifier.width(86.dp))
                        Slider(
                            value = brushSizeNorm,
                            onValueChange = { brushSizeNorm = it },
                            valueRange = 0.02f..0.18f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = if (brushTool == PortraitBrushTool.ADD_BLUR) LeicaRed else MintOptimal,
                                activeTrackColor = if (brushTool == PortraitBrushTool.ADD_BLUR) LeicaRed else MintOptimal
                            )
                        )
                        Text("${(brushSizeNorm * 100f).toInt()}%", color = AppleGold, fontSize = 11.sp, modifier = Modifier.width(42.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Softness", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, modifier = Modifier.width(86.dp))
                        Slider(
                            value = edgeSoftness,
                            onValueChange = { edgeSoftness = it },
                            valueRange = 0.0f..0.85f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(thumbColor = AppleGold, activeTrackColor = AppleGold)
                        )
                        Text("${(edgeSoftness * 100f).toInt()}%", color = AppleGold, fontSize = 11.sp, modifier = Modifier.width(42.dp))
                    }

                    // 3. Full Optical Bokeh Controls (Aperture f/1.4 - f/16 + Lens Style)
                    Text("OPTICAL BOKEH LENS", color = Color.White.copy(alpha = 0.65f), fontSize = 10.sp, fontWeight = FontWeight.Bold)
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
                        Text("Aperture", color = Color.White, fontSize = 12.sp, modifier = Modifier.width(86.dp))
                        Slider(
                            value = portraitFStop,
                            onValueChange = { portraitFStop = it },
                            valueRange = 1.4f..16.0f,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(thumbColor = MintOptimal, activeTrackColor = MintOptimal)
                        )
                        Text("f/${String.format("%.1f", portraitFStop)}", color = MintOptimal, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(42.dp))
                    }
                } else {
                    // =========================================================
                    // COLOR GRADING + PART 3 8F PORTRAIT REFOCUS PANEL
                    // =========================================================
                    if (portraitSidecar != null && !manualStudioEnabled) {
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

                    // Part 12: Custom .cube 3D LUT Importer (C++17 Trilinear Full-Res Photo Engine!)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StudioChip(label = "+ Import .cube", active = true, accent = MintOptimal) {
                            photoCubePicker.launch(arrayOf("*/*"))
                        }
                        if (params.customLutId != null) {
                            StudioChip(label = "3D LUT Off", active = false, accent = Color.White) {
                                params = params.copy(customLutId = null)
                            }
                        }
                        uiState.customLuts.forEach { lut ->
                            val active = params.customLutId == lut.id
                            StudioChip(label = "${lut.name} ${lut.size}³", active = active, accent = AppleGold) {
                                params = params.copy(customLutId = if (active) null else lut.id)
                            }
                        }
                    }
                    if (params.customLutId != null) {
                        GradeSlider("3D LUT Mix", params.customLutStrength, 0f..1f) { params = params.copy(customLutStrength = it) }
                    }

                    // Part 18: On-Device RAW / DNG Develop Studio
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF151923))
                            .border(1.dp, AppleGold.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("RAW / DNG DEVELOP", color = AppleGold, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            StudioChip(
                                label = if (showRawDevelop) "HIDE RAW" else "RAW DEVELOP",
                                active = showRawDevelop || rawDevelopParams != RawDevelopParams(),
                                accent = AppleGold
                            ) { showRawDevelop = !showRawDevelop }
                        }
                        if (showRawDevelop || rawDevelopParams != RawDevelopParams()) {
                            GradeSlider("RAW Exp", rawDevelopParams.exposureEv, -2.0f..2.0f) {
                                rawDevelopParams = rawDevelopParams.copy(exposureEv = it)
                            }
                            GradeSlider("Recovery", rawDevelopParams.highlightRecovery, 0f..1f) {
                                rawDevelopParams = rawDevelopParams.copy(highlightRecovery = it)
                            }
                            GradeSlider("Lift", rawDevelopParams.shadowLift, 0f..1f) {
                                rawDevelopParams = rawDevelopParams.copy(shadowLift = it)
                            }
                            GradeSlider("Denoise", rawDevelopParams.denoiseStrength, 0f..1f) {
                                rawDevelopParams = rawDevelopParams.copy(denoiseStrength = it)
                            }
                            GradeSlider("Clarity", rawDevelopParams.clarityStrength, 0f..1f) {
                                rawDevelopParams = rawDevelopParams.copy(clarityStrength = it)
                            }
                        }
                    }

                    // Part 17: In-Gallery Photo Crop, Straighten, 90° Rotate & Aspect Ratio Studio
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF151923))
                            .border(1.dp, CyanPeak.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("CROP, STRAIGHTEN & ROTATE", color = CyanPeak, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            StudioChip(
                                label = if (showCropControls) "HIDE CROP" else "CROP STUDIO",
                                active = showCropControls || cropSettings.isModified,
                                accent = CyanPeak
                            ) { showCropControls = !showCropControls }
                        }

                        if (showCropControls || cropSettings.isModified) {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CropAspectOption.entries.forEach { opt ->
                                    val active = cropSettings.aspectOption == opt
                                    StudioChip(label = opt.label, active = active, accent = AppleGold) {
                                        val rect = PhotoCropStudioHelper.computeCenteredAspectCropRect(
                                            srcWidth = originalBitmap?.width ?: 1000,
                                            srcHeight = originalBitmap?.height ?: 1000,
                                            aspectOption = opt
                                        )
                                        cropSettings = cropSettings.copy(
                                            aspectOption = opt,
                                            cropLeft = rect[0],
                                            cropTop = rect[1],
                                            cropRight = rect[2],
                                            cropBottom = rect[3]
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StudioChip(label = "↻ 90° CW", active = false, accent = MintOptimal) {
                                    cropSettings = cropSettings.copy(quarterTurnsCw = (cropSettings.quarterTurnsCw + 1) % 4)
                                }
                                StudioChip(label = "⇄ Flip H", active = cropSettings.horizontalFlip, accent = CyanPeak) {
                                    cropSettings = cropSettings.copy(horizontalFlip = !cropSettings.horizontalFlip)
                                }
                                StudioChip(label = "Reset Crop", active = false, accent = LeicaRed) {
                                    cropSettings = PhotoCropSettings()
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Straighten", color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, modifier = Modifier.width(78.dp))
                                Slider(
                                    value = cropSettings.straightenDeg,
                                    onValueChange = { deg -> cropSettings = cropSettings.copy(straightenDeg = deg) },
                                    valueRange = -15f..15f,
                                    modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(thumbColor = CyanPeak, activeTrackColor = CyanPeak)
                                )
                                Text(
                                    text = String.format("%+.1f°", cropSettings.straightenDeg),
                                    color = CyanPeak,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.width(44.dp)
                                )
                            }
                        }
                    }

                    // Part 13: Leica / Cine EXIF Film Border Switcher
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("FRAME", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        FilmBorderStyle.entries.forEach { st ->
                            StudioChip(
                                label = st.label,
                                active = editorBorderStyle == st,
                                accent = if (st == FilmBorderStyle.LEICA_WHITE) Color.White else AppleGold
                            ) {
                                editorBorderStyle = st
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

        if (showExifSheet) {
            ExifMetadataInspectorDialog(
                item = item,
                viewModel = viewModel,
                onDismiss = { showExifSheet = false }
            )
        }
    }
}

// =============================================================================
// PART 16: ON-DEVICE EXIF METADATA & INTERACTIVE GPS MAP INSPECTOR
// =============================================================================
@Composable
private fun ExifMetadataInspectorDialog(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var details by remember(item.uri) { mutableStateOf<MediaExifDetails?>(null) }

    LaunchedEffect(item.uri) {
        details = withContext(Dispatchers.IO) {
            viewModel.mediaExport.readMediaExifDetails(item)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF10131C),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Info, contentDescription = null, tint = CyanPeak)
                Column {
                    Text("EXIF & Media Inspector", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(item.displayName, fontSize = 10.sp, color = Color.White.copy(alpha = 0.6f), maxLines = 1)
                }
            }
        },
        text = {
            val d = details
            if (d == null) {
                Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AppleGold)
                }
            } else {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Exposure Triangle Pill Summary
                    if (!item.isVideo) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF181D2B))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            ExifBadgeCol("LENS", d.focalLengthText.substringBefore(" "))
                            ExifBadgeCol("APERTURE", d.apertureText)
                            ExifBadgeCol("SHUTTER", d.shutterSpeedText)
                            ExifBadgeCol("ISO", d.isoText.removePrefix("ISO "))
                        }
                    }

                    ExifKeyValueRow("Camera", d.cameraMakeModel)
                    ExifKeyValueRow("Captured", d.dateTimeText)
                    ExifKeyValueRow("Resolution", "${d.resolutionText} (${d.megapixelsText})")
                    ExifKeyValueRow("File Size", "${d.fileSizeText} · ${d.mimeType}")
                    if (d.durationText != null) ExifKeyValueRow("Duration", d.durationText)
                    if (d.videoBitrateText != null) ExifKeyValueRow("Bitrate", d.videoBitrateText)
                    ExifKeyValueRow("Color", d.colorProfileNote)
                    if (!item.isVideo) {
                        ExifKeyValueRow("White Bal", d.whiteBalanceText)
                        ExifKeyValueRow("Flash", d.flashText)
                    }
                    ExifKeyValueRow("Engine", d.softwarePipeline)
                    ExifKeyValueRow("Pipeline", d.description)

                    if (d.hasGps && d.latitude != null && d.longitude != null) {
                        val latStr = String.format("%.5f", d.latitude)
                        val lonStr = String.format("%.5f", d.longitude)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MintOptimal.copy(alpha = 0.14f))
                                .border(1.dp, MintOptimal.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("GPS LOCATION TAG", color = MintOptimal, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            Text("$latStr, $lonStr", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Button(
                                onClick = {
                                    try {
                                        val geoUri = Uri.parse("geo:$latStr,$lonStr?q=$latStr,$lonStr(${Uri.encode(item.displayName)})")
                                        val mapIntent = Intent(Intent.ACTION_VIEW, geoUri)
                                        context.startActivity(mapIntent)
                                    } catch (_: Exception) {
                                        viewModel.showToast("No Maps app found on device")
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MintOptimal, contentColor = Color.Black),
                                modifier = Modifier.fillMaxWidth().height(36.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.LocationOn, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Open Capture Location in Maps", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    } else {
                        Text(
                            text = "No GPS location embedded (enable GPS TAG in Camera Tools to geo-tag future captures).",
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 10.5.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = AppleGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
private fun ExifBadgeCol(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = Color.White.copy(alpha = 0.5f), fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
        Text(value, color = AppleGold, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun ExifKeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(label, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp, modifier = Modifier.width(82.dp))
        Text(value, color = Color.White.copy(alpha = 0.92f), fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun StudioChip(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) accent.copy(alpha = 0.22f) else Color(0xFF232836))
            .border(1.dp, if (active) accent else SubtleBorder, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (active) accent else Color.White.copy(alpha = 0.85f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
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
