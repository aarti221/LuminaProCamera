package com.luminapro.camera.ui.glass

import android.app.Activity
import android.content.IntentSender
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminapro.camera.model.GalleryMediaFilter
import com.luminapro.camera.model.GalleryMediaItem
import com.luminapro.camera.ui.CameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class GlassGridEntry(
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

private fun buildGlassGroupedEntries(items: List<GalleryMediaItem>): List<GlassGridEntry> {
    val out = mutableListOf<GlassGridEntry>()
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
                out.add(GlassGridEntry("burst_${cur.uri}", stack.first(), stack))
            } else {
                out.add(GlassGridEntry(cur.uri.toString(), cur))
            }
            i = j
        } else {
            out.add(GlassGridEntry(cur.uri.toString(), cur))
            i++
        }
    }
    return out
}

private fun gallerySectionLabel(dateAddedSec: Long, nowSec: Long): String {
    val daySec = 86400L
    val diffDays = (nowSec - dateAddedSec) / daySec
    return when {
        diffDays <= 0L -> "Today"
        diffDays == 1L -> "Yesterday"
        diffDays <= 7L -> "This Week"
        else -> "Older"
    }
}

private fun formatGlassDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return String.format("%d:%02d", totalSec / 60L, totalSec % 60L)
}

/** Glass gallery: filters, sticky date sections, 3-column grid, burst picker. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassGalleryScreen(
    viewModel: CameraViewModel,
    onBackToCamera: () -> Unit,
    onOpenMediaItem: (GalleryMediaItem) -> Unit
) {
    val palette = LocalGlassPalette.current
    val items by viewModel.galleryItems.collectAsState()
    var activeFilter by remember { mutableStateOf(GalleryMediaFilter.ALL) }
    var activeBurstStack by remember { mutableStateOf<List<GalleryMediaItem>?>(null) }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            activeBurstStack = null
            viewModel.refreshGallery()
            viewModel.showToast("Kept best shot & cleaned up burst extras")
        }
    }

    LaunchedEffect(Unit) { viewModel.refreshGallery() }

    val filteredItems = remember(items, activeFilter) {
        when (activeFilter) {
            GalleryMediaFilter.ALL -> items
            GalleryMediaFilter.PHOTOS -> items.filter { !it.isVideo }
            GalleryMediaFilter.VIDEOS -> items.filter { it.isVideo }
        }
    }
    val entries = remember(filteredItems) { buildGlassGroupedEntries(filteredItems) }

    val sections = remember(entries) {
        val nowSec = System.currentTimeMillis() / 1000L
        val order = listOf("Today", "Yesterday", "This Week", "Older")
        val grouped = entries.groupBy { gallerySectionLabel(it.primary.dateAddedSec, nowSec) }
        order.mapNotNull { label -> grouped[label]?.let { label to it } }
    }

    val counts = remember(items) {
        Triple(items.size, items.count { !it.isVideo }, items.count { it.isVideo })
    }

    BackHandler(enabled = activeBurstStack != null) { activeBurstStack = null }

    Box(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassIconButton(icon = Icons.Rounded.KeyboardArrowLeft, onClick = onBackToCamera)
                Column(modifier = Modifier.weight(1f)) {
                    Text("Gallery", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    GlassMono(
                        "${counts.first} ITEMS · ${counts.second} PHOTOS · ${counts.third} VIDEOS",
                        size = 9.5.sp
                    )
                }
                GlassIconButton(icon = Icons.Rounded.PhotoCamera, active = false, tone = GlassTone.GOLD, onClick = onBackToCamera)
            }

            // Filters
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                GalleryMediaFilter.entries.forEach { filter ->
                    val selected = activeFilter == filter
                    val count = when (filter) {
                        GalleryMediaFilter.ALL -> counts.first
                        GalleryMediaFilter.PHOTOS -> counts.second
                        GalleryMediaFilter.VIDEOS -> counts.third
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (selected) palette.gold else palette.glass2)
                            .border(1.dp, if (selected) palette.gold else palette.stroke, RoundedCornerShape(18.dp))
                            .clickable { activeFilter = filter }
                            .padding(horizontal = 13.dp, vertical = 7.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                filter.label,
                                color = if (selected) Color.Black else Color.White.copy(alpha = 0.74f),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "$count",
                                color = if (selected) Color.Black.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.48f),
                                fontSize = 8.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (filteredItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = palette.muted, modifier = Modifier.size(36.dp))
                        Text(
                            if (activeFilter == GalleryMediaFilter.VIDEOS) "No videos yet.\nRecord something in Cinematic mode." else "No photos yet.\nCapture something in the camera.",
                            color = palette.muted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    sections.forEach { (label, sectionEntries) ->
                        stickyHeader(key = "header_$label") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(palette.bg.copy(alpha = 0.92f))
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label.uppercase(), color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                                Text("${sectionEntries.size} ${if (sectionEntries.size == 1) "item" else "items"}", color = palette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            }
                        }
                        items(sectionEntries.chunked(3), key = { row -> row.first().key + "_" + row.size }) { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                row.forEach { entry ->
                                    Box(modifier = Modifier.weight(1f)) {
                                        GlassGalleryTile(
                                            item = entry.primary,
                                            burstCount = if (entry.isBurstStack) entry.burstItems.size else 0,
                                            viewModel = viewModel,
                                            onClick = {
                                                if (entry.isBurstStack) {
                                                    activeBurstStack = entry.burstItems
                                                } else {
                                                    onOpenMediaItem(entry.primary)
                                                }
                                            },
                                            onBurstClick = {
                                                if (entry.isBurstStack) activeBurstStack = entry.burstItems
                                            }
                                        )
                                    }
                                }
                                repeat(3 - row.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }

        activeBurstStack?.let { stack ->
            GlassBurstPickerSheet(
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
                            onNeedConsent = { sender: IntentSender ->
                                deleteConsentLauncher.launch(
                                    androidx.activity.result.IntentSenderRequest.Builder(sender).build()
                                )
                            },
                            onComplete = { delCount ->
                                activeBurstStack = null
                                viewModel.showToast("Kept best shot & deleted $delCount extra burst frames")
                            }
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun GlassGalleryTile(
    item: GalleryMediaItem,
    burstCount: Int,
    viewModel: CameraViewModel,
    onClick: () -> Unit,
    onBurstClick: () -> Unit
) {
    val palette = LocalGlassPalette.current
    var thumb by remember(item.uri) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(item.uri) {
        thumb = withContext(Dispatchers.IO) {
            if (item.isVideo) {
                viewModel.mediaExport.loadVideoThumbnailCached(item.uri, targetSize = 320)
            } else {
                viewModel.mediaExport.decodeThumbnailCached(item.uri, maxDimension = 320)
            }
        }
    }

    val isRaw = item.mimeType.contains("dng", ignoreCase = true) || item.displayName.contains("RAW", ignoreCase = true)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(5.dp))
            .background(palette.glass2)
            .clickable { onClick() }
    ) {
        val bmp = thumb
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        // Bottom shade
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(40.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))
                    )
                )
        )
        if (item.isVideo) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                    Text(formatGlassDurationMs(item.durationMs), color = Color.White, fontSize = 8.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play video", tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
        if (isRaw && !item.isVideo) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, palette.gold.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Text("RAW", color = palette.gold, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }
        }
        if (burstCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(7.dp))
                    .clickable { onBurstClick() }
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Rounded.Layers, contentDescription = "Burst frames", tint = Color.White, modifier = Modifier.size(11.dp))
                    Text("$burstCount", color = Color.White, fontSize = 8.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** Burst best-shot picker sheet with sharpness scoring. */
@Composable
private fun GlassBurstPickerSheet(
    burstItems: List<GalleryMediaItem>,
    viewModel: CameraViewModel,
    onDismiss: () -> Unit,
    onEditSelected: (GalleryMediaItem) -> Unit,
    onKeepSelectedAndDeleteOthers: (GalleryMediaItem) -> Unit
) {
    val palette = LocalGlassPalette.current
    var bestIndex by remember(burstItems) { mutableStateOf(0) }
    var pickedIndex by remember(burstItems) { mutableStateOf<Int?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(burstItems) {
        val scores = withContext(Dispatchers.Default) {
            viewModel.scoreBurstStackSharpness(burstItems)
        }
        if (scores.isNotEmpty()) {
            val bestUri = scores.maxByOrNull { it.value }?.key
            val idx = burstItems.indexOfFirst { it.uri == bestUri }
            if (idx >= 0) bestIndex = idx
        }
    }

    val picked = burstItems.getOrNull(pickedIndex ?: bestIndex) ?: burstItems.first()

    GlassSheet(title = "Burst frames", subtitle = "CHOOSE BEST COVER FRAME", onDismiss = onDismiss) {
        GlassSectionTitle(
            "${burstItems.firstOrNull()?.displayName?.substringBeforeLast('.')?.uppercase() ?: "BURST"} · ${burstItems.size} FRAMES",
            trailing = "BEST: #${bestIndex + 1}"
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            items(burstItems.withIndex().toList(), key = { it.value.uri.toString() }) { (index, frame) ->
                var bmp by remember(frame.uri) { mutableStateOf<android.graphics.Bitmap?>(null) }
                LaunchedEffect(frame.uri) {
                    bmp = withContext(Dispatchers.IO) {
                        viewModel.mediaExport.decodeThumbnailCached(frame.uri, maxDimension = 360)
                    }
                }
                val isBest = index == bestIndex
                val isPicked = index == (pickedIndex ?: bestIndex)
                Column(
                    modifier = Modifier
                        .width(108.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.card)
                        .border(2.dp, if (isPicked) palette.gold else palette.stroke, RoundedCornerShape(10.dp))
                        .clickable { pickedIndex = index }
                        .padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(7.dp)).background(palette.glass2)) {
                        val b = bmp
                        if (b != null && !b.isRecycled) {
                            Image(b.asImageBitmap(), contentDescription = "Frame ${index + 1}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        Text("#${index + 1}", color = Color.White, fontSize = 8.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart).padding(5.dp))
                        if (isBest) {
                            Box(
                                modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).clip(RoundedCornerShape(6.dp)).background(palette.gold).padding(horizontal = 5.dp, vertical = 2.dp)
                            ) {
                                Text("BEST", color = Color.Black, fontSize = 7.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                        if (isPicked) {
                            Box(
                                modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp).size(20.dp).clip(CircleShape).background(palette.gold),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Color.Black, modifier = Modifier.size(13.dp))
                            }
                        }
                    }
                    Text(
                        if (index == bestIndex) "Best shot" else "Frame ${index + 1}",
                        color = if (isPicked) palette.gold else palette.muted,
                        fontSize = 8.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        Text(
            "Frame ${(pickedIndex ?: bestIndex) + 1} of ${burstItems.size} selected. Editing opens this frame; keeping the best deletes the other burst frames.",
            color = palette.muted,
            fontSize = 9.5.sp,
            lineHeight = 14.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            GlassButton(label = "CANCEL", tone = GlassTone.NEUTRAL, modifier = Modifier.weight(1f)) { onDismiss() }
            GlassButton(label = "EDIT FRAME #${(pickedIndex ?: bestIndex) + 1}", tone = GlassTone.GOLD, modifier = Modifier.weight(1.3f)) {
                onEditSelected(picked)
            }
        }
        GlassButton(label = "KEEP BEST & DELETE OTHERS", tone = GlassTone.RED, modifier = Modifier.fillMaxWidth()) {
            showDeleteConfirm = true
        }
    }

    if (showDeleteConfirm) {
        GlassDialog(
            title = "Keep best shot?",
            text = "Frame #${bestIndex + 1} will be kept and the other ${burstItems.size - 1} burst frames will be permanently deleted. This cannot be undone.",
            confirmLabel = "Delete Others",
            onConfirm = {
                showDeleteConfirm = false
                onKeepSelectedAndDeleteOthers(burstItems[bestIndex])
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}
