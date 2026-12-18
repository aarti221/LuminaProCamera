package com.luminapro.camera.ui.glass

import android.app.Activity
import android.content.IntentSender
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.luminapro.camera.ai.GalleryPersonDetectionResult
import com.luminapro.camera.gpu.CubeLutData
import com.luminapro.camera.gpu.ProGpuVideoPlayerView
import com.luminapro.camera.gpu.VideoExportCodec
import com.luminapro.camera.gpu.VideoExportRequest
import com.luminapro.camera.gpu.VideoGradingExporter
import com.luminapro.camera.gpu.VideoPlaybackState
import com.luminapro.camera.model.AnamorphicMode
import com.luminapro.camera.model.BokehStyle
import com.luminapro.camera.model.ColorGradeParams
import com.luminapro.camera.model.ColorProfile
import com.luminapro.camera.model.CropAspectOption
import com.luminapro.camera.model.CustomLutItem
import com.luminapro.camera.model.FilmBorderStyle
import com.luminapro.camera.model.GalleryMediaItem
import com.luminapro.camera.model.MediaExifDetails
import com.luminapro.camera.model.OutputFormat
import com.luminapro.camera.model.PhotoCropSettings
import com.luminapro.camera.model.PortraitBrushTool
import com.luminapro.camera.model.RawDevelopParams
import com.luminapro.camera.nativebridge.NativeImageEngine
import com.luminapro.camera.storage.FilmBorderMetadata
import com.luminapro.camera.storage.FilmBorderRenderer
import com.luminapro.camera.storage.PhotoCropStudioHelper
import com.luminapro.camera.storage.PortraitSidecarData
import com.luminapro.camera.ui.CameraViewModel
import com.luminapro.camera.ui.PortraitMaskStudioController
import com.luminapro.camera.ui.mapPreviewTouchToNormalizedImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// Shared editor pieces
// ---------------------------------------------------------------------------

@Composable
private fun GlassLutCardsRow(
    params: ColorGradeParams,
    customLuts: List<CustomLutItem>,
    onParamsChange: (ColorGradeParams) -> Unit,
    onImportClick: () -> Unit
) {
    val p = LocalGlassPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        ColorProfile.entries.forEach { profile ->
            val selected = params.customLutId == null && params.profile == profile
            GlassLutCard(
                name = profile.label,
                selected = selected,
                swatchColors = lutSwatchColors(profile)
            ) { onParamsChange(params.copy(profile = profile, customLutId = null)) }
        }
        customLuts.forEach { lut ->
            val selected = params.customLutId == lut.id
            GlassLutCard(
                name = lut.name,
                selected = selected,
                swatchColors = listOf(p.cyan, p.gold, p.red)
            ) {
                onParamsChange(params.copy(customLutId = lut.id, customLutStrength = if (params.customLutStrength <= 0.01f) 1f else params.customLutStrength))
            }
        }
        Column(
            modifier = Modifier
                .width(60.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(p.card)
                .border(1.dp, p.mint.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .clickable { onImportClick() }
                .padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(8.dp)).background(Color.Transparent),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Import .cube LUT", tint = p.mint, modifier = Modifier.size(20.dp))
            }
            Text("IMPORT .CUBE", color = p.mint, fontSize = 7.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun GlassLutCard(name: String, selected: Boolean, swatchColors: List<Color>, onClick: () -> Unit) {
    val p = LocalGlassPalette.current
    Column(
        modifier = Modifier
            .width(60.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .border(if (selected) 2.dp else 1.dp, if (selected) p.gold else p.stroke, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Brush.horizontalGradient(swatchColors))
        )
        Text(
            name.uppercase(),
            color = if (selected) p.gold else Color.White.copy(alpha = 0.78f),
            fontSize = 7.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun lutSwatchColors(profile: ColorProfile): List<Color> = when (profile) {
    ColorProfile.APPLE_NATURAL -> listOf(Color(0xFF8FA3BF), Color(0xFF5B6B84), Color(0xFF2E3A4D))
    ColorProfile.LEICA_VIBRANT -> listOf(Color(0xFFFFD60A), Color(0xFFE31E24), Color(0xFF32D74B))
    ColorProfile.LEICA_AUTHENTIC -> listOf(Color(0xFFD9B380), Color(0xFF8C6A3F), Color(0xFF4A3826))
    ColorProfile.RICH_CONTRAST -> listOf(Color(0xFF00E5FF), Color(0xFF7A4DFF), Color(0xFF11131A))
    ColorProfile.CINEMATIC_TEAL -> listOf(Color(0xFF0E7C86), Color(0xFF123B52), Color(0xFF05070D))
    ColorProfile.LEICA_MONOCHROM -> listOf(Color(0xFFFFFFFF), Color(0xFF9A9A9A), Color(0xFF1A1A1A))
}

@Composable
private fun GlassGradeSliders(params: ColorGradeParams, onChange: (ColorGradeParams) -> Unit) {
    fun fmt(v: Float): String = "${v.roundToInt()}"
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        GlassSliderRow("Exposure", fmt(params.exposure), params.exposure, -100f..100f) { onChange(params.copy(exposure = it)) }
        GlassSliderRow("Contrast", fmt(params.contrast), params.contrast, -100f..100f) { onChange(params.copy(contrast = it)) }
        GlassSliderRow("Highlights", fmt(params.highlights), params.highlights, -100f..100f) { onChange(params.copy(highlights = it)) }
        GlassSliderRow("Shadows", fmt(params.shadows), params.shadows, -100f..100f) { onChange(params.copy(shadows = it)) }
        GlassSliderRow("Saturation", fmt(params.saturation), params.saturation, -100f..100f) { onChange(params.copy(saturation = it)) }
        GlassSliderRow("Vibrance", fmt(params.vibrance), params.vibrance, -100f..100f) { onChange(params.copy(vibrance = it)) }
        GlassSliderRow("Temperature", fmt(params.temperature), params.temperature, -100f..100f) { onChange(params.copy(temperature = it)) }
        GlassSliderRow("Tint", fmt(params.tint), params.tint, -100f..100f) { onChange(params.copy(tint = it)) }
        GlassSliderRow("Vignette", fmt(params.vignette), params.vignette, 0f..100f) { onChange(params.copy(vignette = it)) }
        GlassSliderRow("Sharpness", fmt(params.sharpness), params.sharpness, -100f..100f) { onChange(params.copy(sharpness = it)) }
    }
}

@Composable
private fun GlassEditorTabs(tabs: List<String>, active: String, onSelect: (String) -> Unit) {
    val p = LocalGlassPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        tabs.forEach { tab ->
            val selected = tab == active
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (selected) p.gold else p.glass2)
                    .border(1.dp, if (selected) p.gold else p.stroke, RoundedCornerShape(13.dp))
                    .clickable { onSelect(tab) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    tab,
                    color = if (selected) Color.Black else Color.White.copy(alpha = 0.74f),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                )
            }
        }
    }
}

@Composable
private fun GlassEditorHeader(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    onReturnHome: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        GlassIconButton(icon = Icons.Rounded.KeyboardArrowLeft, onClick = onBack)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            GlassMono(subtitle, size = 8.5.sp)
        }
        GlassIconButton(icon = Icons.Rounded.PhotoCamera, onClick = onReturnHome)
    }
}

@Composable
private fun GlassExifInfo(item: GalleryMediaItem, viewModel: CameraViewModel) {
    val p = LocalGlassPalette.current
    var exif by remember(item.uri) { mutableStateOf<MediaExifDetails?>(null) }
    LaunchedEffect(item.uri) {
        exif = withContext(Dispatchers.IO) { viewModel.mediaExport.readMediaExifDetails(item) }
    }
    val e = exif
    if (e == null) {
        Text("Reading EXIF…", color = p.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        return
    }
    GlassSectionTitle(
        "EXIF Summary · ${if (item.mimeType.contains("dng", ignoreCase = true)) "RAW DNG" else if (item.isVideo) "MP4 · H.265" else "JPEG"}",
        trailing = item.displayName.substringAfterLast('.', "").uppercase()
    )
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            ExifHeroCell("FOCAL", e.focalLengthText, Modifier.weight(1f))
            ExifHeroCell("APERTURE", e.apertureText, Modifier.weight(1f))
            ExifHeroCell("SHUTTER", e.shutterSpeedText, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            ExifHeroCell("ISO", e.isoText, Modifier.weight(1f))
            ExifHeroCell(if (item.isVideo) "PIPELINE" else "RESOLUTION", if (item.isVideo) (e.videoBitrateText ?: "—") else e.megapixelsText, Modifier.weight(1f))
            ExifHeroCell("FILE SIZE", e.fileSizeText, Modifier.weight(1f))
        }
    }
    GlassCard {
        ExifRow("File name", e.fileName)
        ExifRow("Resolution", "${e.resolutionText} · ${e.megapixelsText}", gold = true)
        ExifRow("Lens", "${e.cameraMakeModel} · ${e.focalLengthText} · ${e.apertureText}")
        ExifRow("Shutter / ISO", "${e.shutterSpeedText} · ${e.isoText}")
        ExifRow("White balance", e.whiteBalanceText)
        ExifRow("Flash", e.flashText)
        ExifRow("Pipeline", e.softwarePipeline + (e.videoBitrateText?.let { " · $it" } ?: ""), mint = true)
        ExifRow("Captured", e.dateTimeText)
        ExifRow("Location", if (e.hasGps) String.format("%.4f, %.4f", e.latitude, e.longitude) else "Not recorded")
        if (e.description.isNotBlank()) ExifRow("Note", e.description)
        if (e.colorProfileNote.isNotBlank()) ExifRow("Colour profile", e.colorProfileNote)
        if (item.isVideo) ExifRow("Duration", e.durationText ?: formatClock(item.durationMs))
    }
}

@Composable
private fun ExifHeroCell(label: String, value: String, modifier: Modifier = Modifier) {
    val p = LocalGlassPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, color = p.muted, fontSize = 7.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        Text(value.ifBlank { "—" }, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ExifRow(label: String, value: String, gold: Boolean = false, mint: Boolean = false) {
    val p = LocalGlassPalette.current
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = p.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
        Text(
            value.ifBlank { "—" },
            color = when {
                gold -> p.gold
                mint -> p.mint
                else -> Color.White
            },
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(start = 14.dp)
        )
    }
}

private fun formatClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return String.format("%d:%02d", totalSec / 60L, totalSec % 60L)
}

private fun formatClockTenths(ms: Long): String {
    val clamped = ms.coerceAtLeast(0L)
    val totalSec = clamped / 1000L
    val tenths = (clamped % 1000L) / 100L
    return String.format("%d:%02d.%d", totalSec / 60L, totalSec % 60L, tenths)
}

// ---------------------------------------------------------------------------
// Photo editor
// ---------------------------------------------------------------------------

@Composable
fun GlassPhotoEditorScreen(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    onClose: () -> Unit,
    onReturnHome: () -> Unit = onClose
) {
    val palette = LocalGlassPalette.current
    val scope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsState()

    var tab by remember(item.uri) { mutableStateOf("GRADE") }
    var collapsed by remember(item.uri) { mutableStateOf(false) }
    var params by remember(item.uri) { mutableStateOf(ColorGradeParams()) }
    var selectedLutData by remember(item.uri) { mutableStateOf<CubeLutData?>(null) }
    var originalBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var portraitSidecar by remember(item.uri) { mutableStateOf<PortraitSidecarData?>(null) }
    var gradedBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var showOriginal by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var cropSettings by remember(item.uri) { mutableStateOf(PhotoCropSettings()) }
    var rawParams by remember(item.uri) { mutableStateOf(RawDevelopParams()) }
    var borderStyle by remember(item.uri) { mutableStateOf(FilmBorderStyle.OFF) }
    val isRaw = item.mimeType.contains("dng", ignoreCase = true) || item.displayName.contains("RAW", ignoreCase = true)

    // Portrait studio state
    var portraitFStop by remember(item.uri) { mutableFloatStateOf(2.0f) }
    var bokehAmount by remember(item.uri) { mutableFloatStateOf(0f) }
    var portraitBokehStyle by remember(item.uri) { mutableStateOf(BokehStyle.NATURAL_OPTICAL) }
    var manualEnabled by remember(item.uri) { mutableStateOf(false) }
    var maskController by remember(item.uri) { mutableStateOf<PortraitMaskStudioController?>(null) }
    var brushTool by remember(item.uri) { mutableStateOf(PortraitBrushTool.KEEP_SHARP) }
    var brushSizeNorm by remember(item.uri) { mutableFloatStateOf(0.065f) }
    var edgeSoftness by remember(item.uri) { mutableFloatStateOf(0.28f) }
    var showMask by remember(item.uri) { mutableStateOf(true) }
    var maskOverlayBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var maskRevision by remember(item.uri) { mutableIntStateOf(0) }
    var strokeCount by remember(item.uri) { mutableIntStateOf(0) }
    var isDetecting by remember(item.uri) { mutableStateOf(false) }
    var detectionResult by remember(item.uri) { mutableStateOf<GalleryPersonDetectionResult?>(null) }

    val cubePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importCubeLutFromUri(uri) { imported ->
                params = params.copy(customLutId = imported.id, customLutStrength = 1f)
            }
        }
    }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.refreshGallery()
            viewModel.showToast("Photo deleted")
            onClose()
        }
    }

    LaunchedEffect(item.uri) {
        val loaded = withContext(Dispatchers.IO) {
            val sidecar = viewModel.mediaExport.loadPortraitSidecar(item.displayName, maxDimension = 1400)
            val src = sidecar?.cleanSharpBitmap ?: viewModel.mediaExport.decodeBitmap(item.uri, maxDimension = 1600)
            sidecar to src
        }
        portraitSidecar = loaded.first
        originalBitmap = loaded.second
        val src = loaded.second
        if (src != null) {
            val controller = PortraitMaskStudioController(src.width, src.height)
            loaded.first?.let { controller.loadFromPortraitSidecarAlpha(it.depthAlphaBitmap) }
            maskController = controller
            if (loaded.first != null) {
                manualEnabled = true
                bokehAmount = 0.55f
            }
        }
    }

    LaunchedEffect(params.customLutId) {
        selectedLutData = withContext(Dispatchers.IO) {
            viewModel.cubeLutManager.loadLutById(params.customLutId)
        }
    }

    LaunchedEffect(maskRevision, showMask, manualEnabled) {
        maskOverlayBitmap = withContext(Dispatchers.Default) {
            if (showMask && manualEnabled) maskController?.buildOverlayBitmap() else null
        }
    }

    val effectiveFStop = (16f - (16f - portraitFStop.coerceIn(1.4f, 16f)) * bokehAmount).coerceIn(1.4f, 16f)
    val bokehEnabled = bokehAmount > 0.01f

    // Live render pipeline (real native grade + portrait bokeh + crop + RAW develop).
    LaunchedEffect(params, cropSettings, rawParams, borderStyle, portraitFStop, portraitBokehStyle, bokehAmount, manualEnabled, maskRevision, selectedLutData, originalBitmap, portraitSidecar) {
        val src = originalBitmap ?: return@LaunchedEffect
        delay(50L)
        val out = withContext(Dispatchers.Default) {
            var stage: Bitmap = src
            val controller = maskController
            if (bokehEnabled) {
                if (manualEnabled && controller != null && controller.hasAnyBlurSelected()) {
                    val depth = Bitmap.createBitmap(controller.maskWidth, controller.maskHeight, Bitmap.Config.ARGB_8888)
                    val ok = NativeImageEngine.nativeBuildManualPortraitDepthMap(src, controller.getMaskBitmap(), depth, edgeSoftness, true)
                    if (ok) {
                        val bOut = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
                        val rendered = NativeImageEngine.nativeRenderPortraitBokeh(src, depth, bOut, effectiveFStop, 0.04f, portraitBokehStyle.styleIndex)
                        stage = if (rendered) bOut else src
                    }
                    if (!depth.isRecycled) depth.recycle()
                } else if (portraitSidecar != null) {
                    val sidecar = portraitSidecar!!
                    val bOut = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
                    val rendered = NativeImageEngine.nativeRenderPortraitBokeh(
                        cleanSharpBitmap = sidecar.cleanSharpBitmap,
                        depthAlphaBitmap = sidecar.depthAlphaBitmap,
                        outputBitmap = bOut,
                        fStop = effectiveFStop,
                        focusDepth = 0.04f,
                        bokehStyle = portraitBokehStyle.styleIndex
                    )
                    stage = if (rendered) bOut else src
                }
            }
            if (cropSettings.isModified) {
                val cropped = PhotoCropStudioHelper.applyCropAndTransform(stage, cropSettings)
                stage = cropped
            }
            if (isRaw) {
                stage = viewModel.mediaExport.developPhotoWithRawControls(stage, rawParams)
            }
            val dst = Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)
            NativeImageEngine.nativeApplyColorGrade(
                srcBitmap = stage,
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
            var graded: Bitmap = dst
            val lutData = selectedLutData
            if (lutData != null && params.customLutStrength > 0.01f) {
                val lutOut = Bitmap.createBitmap(dst.width, dst.height, Bitmap.Config.ARGB_8888)
                NativeImageEngine.nativeApplyCube3dLut(dst, lutOut, lutData.rgbFloats, lutData.size, params.customLutStrength)
                graded = lutOut
            }
            if (borderStyle != FilmBorderStyle.OFF) {
                graded = FilmBorderRenderer.applyBorder(
                    source = graded,
                    style = borderStyle,
                    meta = FilmBorderMetadata(
                        focalLength35mm = uiState.capabilities.activeLensFocal35mm,
                        apertureLabel = String.format("f/%.1f", if (bokehEnabled) effectiveFStop else portraitFStop),
                        shutterLabel = "1/125s",
                        isoLabel = "ISO 100",
                        profileLabel = params.profile.label
                    )
                )
            }
            graded
        }
        gradedBitmap = out
    }

    fun detectPerson() {
        val src = originalBitmap ?: return
        val controller = maskController ?: return
        if (isDetecting) return
        isDetecting = true
        viewModel.showToast("Scanning depth map · person detection…")
        scope.launch {
            val res = withContext(Dispatchers.Default) {
                viewModel.aiAnalyzer.detectPeopleForGalleryPortrait(src)
            }
            detectionResult = res
            controller.applyPersonConfidenceMask(res.confidence, res.width, res.height, keepPersonSharp = true)
            manualEnabled = true
            if (bokehAmount < 0.35f) bokehAmount = 0.55f
            maskRevision++
            isDetecting = false
            viewModel.showToast(if (res.personDetected) "Subject detected · depth map locked" else "No person found · paint the mask manually")
        }
    }

    fun saveEditedCopy() {
        val bitmap = gradedBitmap ?: return
        if (isSaving) return
        isSaving = true
        scope.launch {
            val savedUri = withContext(Dispatchers.IO) {
                viewModel.mediaExport.saveBitmap(
                    bitmap = bitmap,
                    format = OutputFormat.JPEG,
                    prefix = "LUMINA_EDIT",
                    exifDescription = "Lumina glass grade · ${params.profile.label}",
                    embedUltraHdrGainmap = uiState.ultraHdrEnabled
                )
            }
            // Persist the portrait depth sidecar when a manual mask was used.
            if (savedUri != null && manualEnabled && maskController != null) {
                withContext(Dispatchers.IO) {
                    try {
                        val src = originalBitmap
                        val controller = maskController!!
                        if (src != null && controller.hasAnyBlurSelected()) {
                            val depth = Bitmap.createBitmap(controller.maskWidth, controller.maskHeight, Bitmap.Config.ARGB_8888)
                            val ok = NativeImageEngine.nativeBuildManualPortraitDepthMap(src, controller.getMaskBitmap(), depth, edgeSoftness, true)
                            if (ok) {
                                viewModel.mediaExport.savePortraitSidecar(
                                    savedPhotoUri = savedUri,
                                    cleanSharpBitmap = src,
                                    depthAlphaBitmap = depth,
                                    initialFStop = effectiveFStop,
                                    initialFocusDepth = 0.04f,
                                    initialBokehStyle = portraitBokehStyle.styleIndex
                                )
                            }
                            if (!depth.isRecycled) depth.recycle()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            isSaving = false
            if (savedUri != null) {
                viewModel.refreshGallery()
                viewModel.showToast("Saved edited copy · Gallery")
                onClose()
            } else {
                viewModel.showToast("Save failed · not enough storage?")
            }
        }
    }

    fun deleteCurrent() {
        viewModel.deleteMediaBatch(
            uris = listOf(item.uri),
            onNeedConsent = { sender: IntentSender ->
                deleteConsentLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
            },
            onComplete = { deleted ->
                if (deleted > 0) {
                    viewModel.refreshGallery()
                    viewModel.showToast("Photo deleted")
                    onClose()
                } else {
                    viewModel.showToast("Delete cancelled")
                }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        GlassEditorHeader(
            title = item.displayName,
            subtitle = "${item.displayName.substringAfterLast('.', "").uppercase()} · PHOTO · ${item.width}×${item.height}",
            onBack = onClose,
            onReturnHome = onReturnHome
        )

        // Stage
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color(0xFF0C0F16), Color.Black),
                            radius = 900f
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                val displayBitmap = if (showOriginal) originalBitmap else (gradedBitmap ?: originalBitmap)
                if (displayBitmap != null && !displayBitmap.isRecycled) {
                    var containerW by remember { mutableFloatStateOf(0f) }
                    var containerH by remember { mutableFloatStateOf(0f) }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { containerW = it.width.toFloat(); containerH = it.height.toFloat() }
                    ) {
                        Image(
                            bitmap = displayBitmap.asImageBitmap(),
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(9.dp))
                        )
                        val overlay = maskOverlayBitmap
                        if (!showOriginal && overlay != null && tab == "PORTRAIT" && !overlay.isRecycled) {
                            Image(
                                bitmap = overlay.asImageBitmap(),
                                contentDescription = "Depth mask overlay",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(9.dp))
                            )
                        }
                        if (tab == "PORTRAIT" && manualEnabled && brushTool != PortraitBrushTool.PAN_ZOOM && !showOriginal) {
                            val controller = maskController
                            val src = originalBitmap
                            if (controller != null && src != null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(controller, brushTool, brushSizeNorm, edgeSoftness) {
                                            var prevNorm: Offset? = null
                                            detectDragGestures(
                                                onDragStart = {
                                                    prevNorm = mapPreviewTouchToNormalizedImage(it, containerW, containerH, src.width, src.height, 1f, 0f, 0f)
                                                    controller.saveUndoSnapshot()
                                                },
                                                onDragEnd = {
                                                    strokeCount++
                                                    maskRevision++
                                                    prevNorm = null
                                                },
                                                onDrag = { change, _ ->
                                                    change.consume()
                                                    val norm = mapPreviewTouchToNormalizedImage(change.position, containerW, containerH, src.width, src.height, 1f, 0f, 0f)
                                                    val from = prevNorm ?: norm
                                                    if (norm != null && from != null) {
                                                        controller.paintStroke(
                                                            fromNorm = from,
                                                            toNorm = norm,
                                                            keepSharp = brushTool == PortraitBrushTool.KEEP_SHARP,
                                                            brushSizeNormalized = brushSizeNorm,
                                                            softness = edgeSoftness
                                                        )
                                                        prevNorm = norm
                                                    }
                                                }
                                            )
                                        }
                                )
                            }
                        }
                    }
                } else {
                    Text("Loading photo…", color = palette.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
            if (isSaving) {
                Box(
                    modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(16.dp)).background(palette.sheet).border(1.dp, palette.stroke, RoundedCornerShape(16.dp)).padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("SAVING COPY…", color = palette.gold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Panel
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (collapsed) 96.dp else 340.dp)
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .background(palette.sheet)
                .border(1.dp, palette.stroke, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .navigationBarsPadding()
        ) {
            Box(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.25f))
                        .clickable { collapsed = !collapsed }
                )
            }
            GlassEditorTabs(listOf("GRADE", "PORTRAIT", "CROP", "INFO"), tab) { selected ->
                if (selected == tab) collapsed = !collapsed else { tab = selected; collapsed = false }
            }
            if (!collapsed) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        when (tab) {
                            "GRADE" -> {
                                val hasCustom = params.customLutId != null
                                GlassSectionTitle(
                                    "3D LUT · Film Profiles",
                                    trailing = if (hasCustom) "CUSTOM · ${(params.customLutStrength * 100).roundToInt()}%" else params.profile.label.uppercase()
                                )
                                GlassLutCardsRow(params, uiState.customLuts, { params = it }) {
                                    cubePicker.launch(arrayOf("*/*"))
                                }
                                if (hasCustom) {
                                    GlassSliderRow(
                                        label = "LUT Mix",
                                        valueText = "${(params.customLutStrength * 100).roundToInt()}%",
                                        value = params.customLutStrength,
                                        valueRange = 0f..1f
                                    ) { params = params.copy(customLutStrength = it) }
                                }
                                GlassCard {
                                    GlassGradeSliders(params) { params = it }
                                }
                                GlassEditorHistogram(bitmap = if (showOriginal) originalBitmap else gradedBitmap, isRaw = isRaw)
                                if (isRaw) {
                                    GlassCard {
                                        GlassSectionTitle("RAW DNG Develop", trailing = "16-BIT LINEAR")
                                        GlassSliderRow("Exposure EV", String.format("%+.1f", rawParams.exposureEv), rawParams.exposureEv, -2f..2f) { rawParams = rawParams.copy(exposureEv = it) }
                                        GlassSliderRow("White Balance", "${rawParams.wbKelvin}K", rawParams.wbKelvin.toFloat(), 2800f..8500f) { rawParams = rawParams.copy(wbKelvin = it.roundToInt()) }
                                        GlassSliderRow("Highlights", "${(rawParams.highlightRecovery * 100).roundToInt()}%", rawParams.highlightRecovery, 0f..1f) { rawParams = rawParams.copy(highlightRecovery = it) }
                                        GlassSliderRow("Shadows", "${(rawParams.shadowLift * 100).roundToInt()}%", rawParams.shadowLift, 0f..1f) { rawParams = rawParams.copy(shadowLift = it) }
                                        GlassSliderRow("Denoise", "${(rawParams.denoiseStrength * 100).roundToInt()}%", rawParams.denoiseStrength, 0f..1f) { rawParams = rawParams.copy(denoiseStrength = it) }
                                        GlassSliderRow("Clarity", "${(rawParams.clarityStrength * 100).roundToInt()}%", rawParams.clarityStrength, 0f..1f) { rawParams = rawParams.copy(clarityStrength = it) }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GlassPill("BORDER · ${borderStyle.shortTag}", active = borderStyle != FilmBorderStyle.OFF, tone = GlassTone.CYAN) {
                                        val entries = FilmBorderStyle.entries
                                        borderStyle = entries[(borderStyle.ordinal + 1) % entries.size]
                                    }
                                    GlassButton(label = "Reset Grade", tone = GlassTone.NEUTRAL, modifier = Modifier.weight(1f)) {
                                        params = ColorGradeParams()
                                        rawParams = RawDevelopParams()
                                        borderStyle = FilmBorderStyle.OFF
                                        viewModel.showToast("Grade reset to original")
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                            "PORTRAIT" -> {
                                val detected = detectionResult?.personDetected == true || portraitSidecar != null
                                GlassSectionTitle(
                                    "Portrait Studio · Depth Map",
                                    trailing = when {
                                        isDetecting -> "SCANNING…"
                                        detected -> "SUBJECT LOCKED"
                                        else -> "NO SUBJECT"
                                    }
                                )
                                GlassCard {
                                    GlassPillRow {
                                        GlassPill(if (isDetecting) "SCANNING…" else if (detected) "DETECTED · ${detectionResult?.personCount ?: 1} PERSON" else "DETECT PERSON", active = detected, tone = GlassTone.CYAN) {
                                            detectPerson()
                                        }
                                        GlassPill(if (showMask) "MASK VISIBLE" else "SHOW MASK", active = showMask) { showMask = !showMask }
                                    }
                                    Text(
                                        if (showMask && manualEnabled) "DEPTH MATTE · SUBJECT PLANE → BACKGROUND BLUR" else "DEPTH MAP PREVIEW · ENABLE MASK TO INSPECT",
                                        color = if (manualEnabled) palette.gold else palette.muted,
                                        fontSize = 8.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    GlassSectionTitle("Lens / Bokeh Style", trailing = portraitBokehStyle.label.uppercase())
                                    GlassPillRow {
                                        BokehStyle.entries.forEach { style ->
                                            GlassPill(style.label, active = portraitBokehStyle == style, tone = GlassTone.GOLD) {
                                                portraitBokehStyle = style
                                            }
                                        }
                                    }
                                    GlassSectionTitle("Aperture Stop", trailing = "f/$portraitFStop")
                                    GlassPillRow {
                                        listOf(1.4f, 1.8f, 2.0f, 2.8f, 4.0f, 5.6f, 8.0f, 16.0f).forEach { stop ->
                                            GlassPill("f/$stop", active = kotlin.math.abs(portraitFStop - stop) < 0.01f) { portraitFStop = stop }
                                        }
                                    }
                                    GlassSliderRow(
                                        label = "Bokeh",
                                        valueText = "${(bokehAmount * 100).roundToInt()}%",
                                        value = bokehAmount,
                                        valueRange = 0f..1f
                                    ) { bokehAmount = it }
                                    Text(
                                        if (bokehEnabled) "Depth blur at f/${String.format("%.1f", effectiveFStop)} · ${portraitBokehStyle.label} bokeh · RGB edge matte." else "Turn Bokeh above 0 or Detect Person to render portrait depth blur.",
                                        color = palette.muted,
                                        fontSize = 9.5.sp,
                                        lineHeight = 14.sp
                                    )
                                }
                                GlassCard {
                                    GlassSectionTitle(
                                        "Refine Brush",
                                        trailing = "${brushTool.label.uppercase()} · ${(brushSizeNorm * 260).roundToInt()}PX"
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                        PortraitBrushTool.entries.forEach { tool ->
                                            Box(modifier = Modifier.weight(1f)) {
                                                GlassPill(tool.label, active = brushTool == tool, modifier = Modifier.fillMaxWidth()) { brushTool = tool }
                                            }
                                        }
                                    }
                                    GlassSliderRow(
                                        label = "Size",
                                        valueText = "${(brushSizeNorm * 260).roundToInt()}px",
                                        value = brushSizeNorm,
                                        valueRange = 0.02f..0.22f
                                    ) { brushSizeNorm = it }
                                    GlassSliderRow(
                                        label = "Edge Softness",
                                        valueText = "${(edgeSoftness * 100).roundToInt()}%",
                                        value = edgeSoftness,
                                        valueRange = 0f..0.85f
                                    ) { edgeSoftness = it }
                                    GlassPillRow {
                                        GlassPill(if (manualEnabled) "PAINTING ON" else "ENABLE PAINTING", active = manualEnabled, tone = GlassTone.CYAN) {
                                            manualEnabled = !manualEnabled
                                            showMask = manualEnabled
                                        }
                                        GlassPill("UNDO") {
                                            if (maskController?.undo() == true) maskRevision++ else viewModel.showToast("Nothing to undo")
                                        }
                                        GlassPill("REDO") {
                                            if (maskController?.redo() == true) maskRevision++ else viewModel.showToast("Nothing to redo")
                                        }
                                        GlassPill("CLEAR") {
                                            maskController?.fillAllSharp()
                                            strokeCount = 0
                                            maskRevision++
                                        }
                                        GlassPill("INVERT") {
                                            maskController?.invertMask()
                                            maskRevision++
                                        }
                                    }
                                    Text(
                                        "$strokeCount strokes · Keep Sharp restores the subject, Add Blur deepens background defocus. Painting works on the image while the mask is visible.",
                                        color = palette.muted,
                                        fontSize = 9.5.sp,
                                        lineHeight = 14.sp
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                            "CROP" -> {
                                GlassSectionTitle(
                                    "Crop & Straighten",
                                    trailing = "${if (cropSettings.aspectOption == CropAspectOption.ORIGINAL) "ORIGINAL" else cropSettings.aspectOption.label} · ${cropSettings.quarterTurnsCw * 90}°"
                                )
                                GlassCard {
                                    GlassSectionTitle("Aspect Ratio")
                                    GlassPillRow {
                                        listOf(CropAspectOption.FREE, CropAspectOption.ORIGINAL, CropAspectOption.RATIO_1_1, CropAspectOption.RATIO_4_5, CropAspectOption.RATIO_3_4, CropAspectOption.RATIO_4_3, CropAspectOption.RATIO_16_9, CropAspectOption.RATIO_21_9).forEach { option ->
                                            GlassPill(option.label, active = cropSettings.aspectOption == option, tone = GlassTone.GOLD) {
                                                cropSettings = cropSettings.copy(aspectOption = option)
                                            }
                                        }
                                    }
                                    GlassSliderRow(
                                        label = "Straighten",
                                        valueText = String.format("%+.1f°", cropSettings.straightenDeg),
                                        value = cropSettings.straightenDeg,
                                        valueRange = -15f..15f
                                    ) { cropSettings = cropSettings.copy(straightenDeg = it) }
                                    GlassPillRow {
                                        GlassPill("ROTATE −90°") {
                                            cropSettings = cropSettings.copy(quarterTurnsCw = (cropSettings.quarterTurnsCw + 3) % 4)
                                        }
                                        GlassPill("ROTATE +90°") {
                                            cropSettings = cropSettings.copy(quarterTurnsCw = (cropSettings.quarterTurnsCw + 1) % 4)
                                        }
                                        GlassPill("FLIP H", active = cropSettings.horizontalFlip, tone = GlassTone.CYAN) {
                                            cropSettings = cropSettings.copy(horizontalFlip = !cropSettings.horizontalFlip)
                                        }
                                    }
                                    Text(
                                        "Non-destructive crop keeps full sensor data · rotation ${cropSettings.quarterTurnsCw * 90}° · straighten ${String.format("%+.1f", cropSettings.straightenDeg)}°${if (cropSettings.horizontalFlip) " · mirrored horizontally" else ""}.",
                                        color = palette.muted,
                                        fontSize = 9.5.sp,
                                        lineHeight = 14.sp
                                    )
                                }
                                GlassButton(label = "Reset Crop", tone = GlassTone.NEUTRAL, modifier = Modifier.fillMaxWidth()) {
                                    cropSettings = PhotoCropSettings()
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                            else -> {
                                GlassExifInfo(item, viewModel)
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }
                // Actions
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Transparent)
                            .border(1.dp, palette.stroke, RoundedCornerShape(14.dp))
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        showOriginal = true
                                        tryAwaitRelease()
                                        showOriginal = false
                                    }
                                )
                            }
                            .padding(horizontal = 10.dp, vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (showOriginal) "ORIGINAL" else "Hold Original", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    GlassButton(label = if (isSaving) "SAVING…" else "Save Copy", tone = GlassTone.GOLD, enabled = !isSaving, modifier = Modifier.weight(1f)) {
                        saveEditedCopy()
                    }
                    GlassButton(label = "Delete Photo", tone = GlassTone.RED, modifier = Modifier.weight(1f)) {
                        showDeleteConfirm = true
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        GlassDialog(
            title = "Delete photo?",
            text = "“${item.displayName}” will be permanently removed from the gallery. This cannot be undone.",
            confirmLabel = "Delete",
            onConfirm = {
                showDeleteConfirm = false
                deleteCurrent()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun GlassEditorHistogram(bitmap: Bitmap?, isRaw: Boolean) {
    val palette = LocalGlassPalette.current
    var hist by remember(bitmap) { mutableStateOf<FloatArray?>(null) }
    var clipPct by remember(bitmap) { mutableFloatStateOf(0f) }
    var crushPct by remember(bitmap) { mutableFloatStateOf(0f) }
    LaunchedEffect(bitmap) {
        val bmp = bitmap ?: return@LaunchedEffect
        val result = withContext(Dispatchers.Default) {
            val scaled = Bitmap.createScaledBitmap(bmp, 96, 96, true)
            val pixels = IntArray(96 * 96)
            scaled.getPixels(pixels, 0, 96, 0, 0, 96, 96)
            val bins = FloatArray(32)
            var clip = 0
            var crush = 0
            pixels.forEach { px ->
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                val idx = (luma * 31.0).toInt().coerceIn(0, 31)
                bins[idx]++
                if (luma > 0.98) clip++
                if (luma < 0.02) crush++
            }
            if (scaled !== bmp) scaled.recycle()
            Triple(bins, clip.toFloat() / pixels.size * 100f, crush.toFloat() / pixels.size * 100f)
        }
        hist = result.first
        clipPct = result.second
        crushPct = result.third
    }
    GlassCard {
        GlassSectionTitle("Histogram · Live Preview", trailing = if (isRaw) "RAW 16-BIT" else "8-BIT")
        val bins = hist
        Canvas(modifier = Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.4f))) {
            if (bins != null) {
                val maxVal = bins.maxOrNull()?.coerceAtLeast(1f) ?: 1f
                val barW = size.width / bins.size
                bins.forEachIndexed { index, value ->
                    val h = (value / maxVal) * size.height
                    drawRect(
                        color = Color(0xFF00E5FF).copy(alpha = 0.75f),
                        topLeft = Offset(index * barW, size.height - h),
                        size = androidx.compose.ui.geometry.Size(barW * 0.8f, h)
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            GlassMono("HIGHLIGHT CLIP ${String.format("%.1f", clipPct)}%")
            GlassMono("SHADOW CRUSH ${String.format("%.1f", crushPct)}%")
        }
    }
}

// ---------------------------------------------------------------------------
// Video editor
// ---------------------------------------------------------------------------

@Composable
fun GlassVideoEditorScreen(
    item: GalleryMediaItem,
    viewModel: CameraViewModel,
    onClose: () -> Unit,
    onReturnHome: () -> Unit = onClose
) {
    val palette = LocalGlassPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exporter = remember(context) { VideoGradingExporter(context) }

    var tab by remember(item.uri) { mutableStateOf("GRADE") }
    var collapsed by remember(item.uri) { mutableStateOf(false) }
    var params by remember(item.uri) { mutableStateOf(ColorGradeParams()) }
    var selectedLutData by remember(item.uri) { mutableStateOf<CubeLutData?>(null) }
    var playerViewRef by remember { mutableStateOf<ProGpuVideoPlayerView?>(null) }
    var playback by remember(item.uri) { mutableStateOf(VideoPlaybackState()) }
    var applyLogToRec709 by remember(item.uri) { mutableStateOf(item.displayName.contains("CINE")) }
    var showOriginal by remember { mutableStateOf(false) }
    var isMuted by remember(item.uri) { mutableStateOf(false) }
    var trimStartMs by remember(item.uri) { mutableLongStateOf(0L) }
    var trimEndMs by remember(item.uri) { mutableLongStateOf(item.durationMs.coerceAtLeast(1000L)) }
    var trimInitialized by remember(item.uri) { mutableStateOf(false) }
    var exportCodec by remember(item.uri) { mutableStateOf(VideoExportCodec.HEVC) }
    var exportMuteAudio by remember(item.uri) { mutableStateOf(false) }
    var videoAnamorphic by remember(item.uri) { mutableStateOf(AnamorphicMode.OFF) }
    var isExporting by remember(item.uri) { mutableStateOf(false) }
    var exportProgress by remember(item.uri) { mutableFloatStateOf(0f) }
    var scrubFraction by remember(item.uri) { mutableFloatStateOf(-1f) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val cubePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importCubeLutFromUri(uri) { imported ->
                params = params.copy(customLutId = imported.id, customLutStrength = 1f)
            }
        }
    }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.refreshGallery()
            viewModel.showToast("Video deleted")
            onClose()
        }
    }

    LaunchedEffect(item.uri) {
        val preset = withContext(Dispatchers.IO) {
            viewModel.mediaExport.loadVideoGradePreset(item.displayName)
        }
        if (preset != null) {
            params = preset.first
            applyLogToRec709 = preset.second
        }
    }

    LaunchedEffect(params.customLutId) {
        selectedLutData = withContext(Dispatchers.IO) {
            viewModel.cubeLutManager.loadLutById(params.customLutId)
        }
    }

    LaunchedEffect(playerViewRef, params, applyLogToRec709, showOriginal) {
        playerViewRef?.updateGrade(params, applyLogToRec709, showOriginal)
    }
    LaunchedEffect(playerViewRef, selectedLutData) {
        playerViewRef?.updateCustomLut(selectedLutData)
    }
    LaunchedEffect(playerViewRef, videoAnamorphic) {
        playerViewRef?.setAnamorphicFactor(videoAnamorphic.squeezeFactor)
    }
    LaunchedEffect(playerViewRef, trimStartMs, trimEndMs) {
        playerViewRef?.setTrimRangeMs(trimStartMs.toInt(), trimEndMs.toInt())
    }
    LaunchedEffect(playerViewRef, isMuted) {
        playerViewRef?.setMuted(isMuted)
    }
    LaunchedEffect(playback.isPrepared, playback.durationMs) {
        if (playback.isPrepared && playback.durationMs > 0 && !trimInitialized) {
            trimEndMs = playback.durationMs.toLong()
            trimInitialized = true
        }
    }

    DisposableEffect(Unit) {
        onDispose { playerViewRef?.pausePlayback() }
    }

    fun deleteCurrent() {
        viewModel.deleteMediaBatch(
            uris = listOf(item.uri),
            onNeedConsent = { sender: IntentSender ->
                deleteConsentLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
            },
            onComplete = { deleted ->
                if (deleted > 0) {
                    viewModel.refreshGallery()
                    viewModel.showToast("Video deleted")
                    onClose()
                } else {
                    viewModel.showToast("Delete cancelled")
                }
            }
        )
    }

    fun startExport() {
        if (isExporting) return
        isExporting = true
        exportProgress = 0f
        val outputFile = viewModel.mediaExport.createVideoOutputFile("LUMINA_EDIT")
        val request = VideoExportRequest(
            sourceUri = item.uri,
            outputFile = outputFile,
            params = params,
            applyLogToRec709 = applyLogToRec709,
            trimStartMs = trimStartMs,
            trimEndMs = trimEndMs,
            totalDurationMs = playback.durationMs.toLong().coerceAtLeast(item.durationMs),
            codec = exportCodec,
            muteAudio = exportMuteAudio || isMuted,
            customLut = selectedLutData,
            anamorphicFactor = videoAnamorphic.squeezeFactor
        )
        exporter.startExport(
            request = request,
            onProgress = { frac -> exportProgress = frac },
            onCompleted = { file, _ ->
                scope.launch {
                    val published = withContext(Dispatchers.IO) {
                        viewModel.mediaExport.publishVideoToMediaStore(file)
                    }
                    withContext(Dispatchers.IO) {
                        viewModel.mediaExport.saveVideoGradePreset(item.displayName, params, applyLogToRec709)
                    }
                    isExporting = false
                    if (published != null) {
                        viewModel.refreshGallery()
                        viewModel.showToast("Saved graded copy · Gallery")
                        onClose()
                    } else {
                        viewModel.showToast("Export finished but publish failed")
                    }
                }
            },
            onError = { message ->
                isExporting = false
                viewModel.showToast("Export failed: $message")
            }
        )
    }

    val durationMs = playback.durationMs.toLong().coerceAtLeast(item.durationMs).coerceAtLeast(1000L)
    val positionMs = playback.positionMs.toLong()

    Column(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        GlassEditorHeader(
            title = item.displayName,
            subtitle = "VIDEO · ${formatClock(durationMs)} · ${item.width}×${item.height}",
            onBack = onClose,
            onReturnHome = onReturnHome
        )

        // Stage with GPU player
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black)
                    .border(1.dp, palette.stroke, RoundedCornerShape(18.dp))
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        ProGpuVideoPlayerView(ctx).apply {
                            onPlaybackStateChanged = { state ->
                                playback = state
                            }
                            updateGrade(params, applyLogToRec709, showOriginal)
                            setVideoUri(item.uri)
                            playerViewRef = this
                        }
                    }
                )
                if (!playback.isPlaying) {
                    Box(
                        modifier = Modifier.align(Alignment.Center).size(54.dp).clip(CircleShape).background(Color.White).clickable { playerViewRef?.togglePlayPause() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.Black, modifier = Modifier.size(28.dp))
                    }
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize().clickable { playerViewRef?.togglePlayPause() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Pause, contentDescription = "Pause", tint = Color.White.copy(alpha = 0.0f), modifier = Modifier.size(1.dp))
                    }
                }
                // HUD
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(1.dp, palette.stroke, RoundedCornerShape(12.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassPill(if (isMuted) "MUTED" else "AUDIO", active = isMuted, tone = GlassTone.CYAN) {
                        isMuted = !isMuted
                    }
                    Slider(
                        value = if (scrubFraction >= 0f) scrubFraction
                            else if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                        onValueChange = { scrubFraction = it },
                        onValueChangeFinished = {
                            if (scrubFraction >= 0f) {
                                playerViewRef?.seekToMs((scrubFraction * durationMs).toInt())
                                scrubFraction = -1f
                            }
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f).height(24.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = palette.gold,
                            inactiveTrackColor = Color.White.copy(alpha = 0.17f),
                            activeTickColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent
                        )
                    )
                    Text(
                        "${formatClock(positionMs)} / ${formatClock(durationMs)}",
                        color = Color.White,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (isExporting) {
                Box(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp).width(240.dp).clip(RoundedCornerShape(14.dp)).background(palette.sheet).border(1.dp, palette.stroke, RoundedCornerShape(14.dp)).padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("EXPORTING ${(exportProgress * 100).roundToInt()}%", color = palette.gold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        GlassProgressBar(exportProgress)
                    }
                }
            }
        }

        // Panel
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (collapsed) 96.dp else 340.dp)
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .background(palette.sheet)
                .border(1.dp, palette.stroke, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .navigationBarsPadding()
        ) {
            Box(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.25f))
                        .clickable { collapsed = !collapsed }
                )
            }
            GlassEditorTabs(listOf("GRADE", "TRIM", "INFO"), tab) { selected ->
                if (selected == tab) collapsed = !collapsed else { tab = selected; collapsed = false }
            }
            if (!collapsed) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        when (tab) {
                            "GRADE" -> {
                                val hasCustom = params.customLutId != null
                                GlassSectionTitle(
                                    "3D LUT · Film Profiles",
                                    trailing = if (hasCustom) "CUSTOM · ${(params.customLutStrength * 100).roundToInt()}%" else params.profile.label.uppercase()
                                )
                                GlassLutCardsRow(params, viewModel.uiState.value.customLuts, { params = it }) {
                                    cubePicker.launch(arrayOf("*/*"))
                                }
                                if (hasCustom) {
                                    GlassSliderRow(
                                        label = "LUT Mix",
                                        valueText = "${(params.customLutStrength * 100).roundToInt()}%",
                                        value = params.customLutStrength,
                                        valueRange = 0f..1f
                                    ) { params = params.copy(customLutStrength = it) }
                                }
                                GlassCard {
                                    GlassGradeSliders(params) { params = it }
                                }
                                GlassCard {
                                    GlassSectionTitle("Video Pipeline", trailing = "10-BIT")
                                    GlassPillRow {
                                        GlassPill("LOG → REC.709 ${if (applyLogToRec709) "ON" else "OFF"}", active = applyLogToRec709, tone = GlassTone.GOLD) {
                                            applyLogToRec709 = !applyLogToRec709
                                        }
                                        GlassPill(if (isMuted) "MUTED" else "AUDIO ON", active = isMuted, tone = GlassTone.CYAN) { isMuted = !isMuted }
                                        GlassPill("TRIM CLIP →") { tab = "TRIM" }
                                    }
                                    Text(
                                        if (applyLogToRec709) "Flat log profile is being converted to Rec.709 colour with contrast / saturation compensation." else "Flat LOG source is shown as-shot. Enable LOG → REC.709 for a broadcast-ready grade.",
                                        color = palette.muted,
                                        fontSize = 9.5.sp,
                                        lineHeight = 14.sp
                                    )
                                    GlassSectionTitle("Anamorphic", trailing = videoAnamorphic.squeezeFactor.toString() + "×")
                                    GlassPillRow {
                                        AnamorphicMode.entries.forEach { mode ->
                                            GlassPill(mode.shortTag.uppercase().replace("X", "×"), active = videoAnamorphic == mode, tone = GlassTone.CYAN) {
                                                videoAnamorphic = mode
                                            }
                                        }
                                    }
                                    GlassSectionTitle("Export Codec", trailing = exportCodec.label)
                                    GlassPillRow {
                                        VideoExportCodec.entries.forEach { codec ->
                                            GlassPill(codec.label, active = exportCodec == codec) { exportCodec = codec }
                                        }
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Mute audio on export", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            Text("Strips the audio track from the graded copy", color = palette.muted, fontSize = 9.5.sp)
                                        }
                                        GlassSwitch(checked = exportMuteAudio) { exportMuteAudio = it }
                                    }
                                }
                                GlassButton(label = "Reset Grade", tone = GlassTone.NEUTRAL, modifier = Modifier.fillMaxWidth()) {
                                    params = ColorGradeParams()
                                    applyLogToRec709 = item.displayName.contains("CINE")
                                    viewModel.mediaExport.saveVideoGradePreset(item.displayName, params, applyLogToRec709)
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                            "TRIM" -> {
                                val selSec = ((trimEndMs - trimStartMs) / 1000f).coerceAtLeast(0f)
                                GlassSectionTitle(
                                    "Trim Clip · ${formatClock(durationMs)} Source",
                                    trailing = "IN ${formatClockTenths(trimStartMs)} · OUT ${formatClockTenths(trimEndMs)} · ${String.format("%.1f", selSec)}s"
                                )
                                GlassCard {
                                    // Trim bar visual
                                    BoxWithConstraints(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(34.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF141720))
                                            .border(1.dp, palette.stroke, RoundedCornerShape(8.dp))
                                    ) {
                                        val wDp = maxWidth
                                        val fracIn = if (durationMs > 0) trimStartMs.toFloat() / durationMs else 0f
                                        val fracOut = if (durationMs > 0) trimEndMs.toFloat() / durationMs else 1f
                                        val fracHead = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .width((wDp * (fracOut - fracIn).coerceAtLeast(0.02f)))
                                                .height(28.dp)
                                                .padding(start = (wDp * fracIn))
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(palette.gold.copy(alpha = 0.18f))
                                                .border(1.5.dp, palette.gold, RoundedCornerShape(6.dp))
                                        )
                                        Box(
                                            modifier = Modifier
                                                .width(2.dp)
                                                .height(34.dp)
                                                .padding(start = (wDp * fracHead.coerceIn(0f, 1f)))
                                                .background(Color.White)
                                        )
                                    }
                                    val durSec = (durationMs / 1000f).coerceAtLeast(1f)
                                    GlassSliderRow(
                                        label = "In Point",
                                        valueText = formatClockTenths(trimStartMs),
                                        value = (trimStartMs / 1000f).coerceIn(0f, durSec),
                                        valueRange = 0f..durSec
                                    ) { sec ->
                                        val ms = (sec * 1000f).toLong()
                                        trimStartMs = ms.coerceIn(0L, (trimEndMs - 500L).coerceAtLeast(0L))
                                    }
                                    GlassSliderRow(
                                        label = "Out Point",
                                        valueText = formatClockTenths(trimEndMs),
                                        value = (trimEndMs / 1000f).coerceIn(0f, durSec),
                                        valueRange = 0f..durSec
                                    ) { sec ->
                                        val ms = (sec * 1000f).toLong()
                                        trimEndMs = ms.coerceIn(trimStartMs + 500L, durationMs)
                                    }
                                    GlassPillRow {
                                        GlassPill("SET IN AT PLAYHEAD", tone = GlassTone.CYAN) {
                                            trimStartMs = positionMs.coerceIn(0L, (trimEndMs - 500L).coerceAtLeast(0L))
                                        }
                                        GlassPill("SET OUT AT PLAYHEAD", tone = GlassTone.CYAN) {
                                            trimEndMs = positionMs.coerceIn(trimStartMs + 500L, durationMs)
                                        }
                                        GlassPill(if (isMuted) "MUTED" else "AUDIO ON", active = isMuted) { isMuted = !isMuted }
                                        GlassPill("RESET TRIM") {
                                            trimStartMs = 0L
                                            trimEndMs = durationMs
                                        }
                                    }
                                    Text(
                                        "Trimmed duration ${String.format("%.1f", selSec)}s of ${formatClock(durationMs)}. Playback and exports are constrained to the selected in/out range.",
                                        color = palette.muted,
                                        fontSize = 9.5.sp,
                                        lineHeight = 14.sp
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                            else -> {
                                GlassExifInfo(item, viewModel)
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Transparent)
                            .border(1.dp, palette.stroke, RoundedCornerShape(14.dp))
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        showOriginal = true
                                        tryAwaitRelease()
                                        showOriginal = false
                                    }
                                )
                    }
                            .padding(horizontal = 10.dp, vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (showOriginal) "ORIGINAL" else "Hold Original", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    GlassButton(label = if (isExporting) "EXPORTING…" else "Save Graded Copy", tone = GlassTone.GOLD, enabled = !isExporting, modifier = Modifier.weight(1f)) {
                        startExport()
                    }
                    GlassButton(label = "Delete Clip", tone = GlassTone.RED, modifier = Modifier.weight(1f)) {
                        showDeleteConfirm = true
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        GlassDialog(
            title = "Delete video clip?",
            text = "“${item.displayName}” will be permanently removed from the gallery. This cannot be undone.",
            confirmLabel = "Delete",
            onConfirm = {
                showDeleteConfirm = false
                deleteCurrent()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

