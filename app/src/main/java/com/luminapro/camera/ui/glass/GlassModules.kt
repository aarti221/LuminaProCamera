package com.luminapro.camera.ui.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ShutterSpeed
import androidx.compose.material.icons.rounded.Timelapse
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import com.luminapro.camera.model.AnamorphicMode
import com.luminapro.camera.model.BokehStyle
import com.luminapro.camera.model.CameraUiState
import com.luminapro.camera.model.CaptureMode
import com.luminapro.camera.model.CinemaScopeMode
import com.luminapro.camera.model.CinemaShutterAngle
import com.luminapro.camera.model.ColorProfile
import com.luminapro.camera.model.DualCamLayout
import com.luminapro.camera.model.ExposurePriorityMode
import com.luminapro.camera.model.LongExposureFrames
import com.luminapro.camera.model.LongExposureStyle
import com.luminapro.camera.model.NightProfile
import com.luminapro.camera.model.OutputFormat
import com.luminapro.camera.model.PeakingColor
import com.luminapro.camera.model.ProDialParam
import com.luminapro.camera.model.TimelapseInterval
import com.luminapro.camera.model.VideoDynamicRange
import com.luminapro.camera.model.VideoResolution
import com.luminapro.camera.ui.CameraViewModel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Contextual module catalogue, mirroring the web prototype:
 * each capture mode exposes a small set of modules (rail tiles). Tapping a
 * tile opens its contextual strip above the shutter deck; the tools drawer
 * shows every module of the active mode plus LUTs and the GPU monitor.
 * All controls drive the real [CameraViewModel] state.
 */
enum class GlassModule(val tileLabel: String, val title: String, val tone: GlassTone, val markValue: Boolean) {
    SUPERRES("SUPER RES", "SUPER RES", GlassTone.GOLD, false),
    PORTRAIT("PORTRAIT", "PORTRAIT", GlassTone.GOLD, false),
    NIGHT("NIGHT STACK", "NIGHT STACK", GlassTone.GOLD, false),
    MOTION("MOTION", "MOTION PHOTO", GlassTone.GOLD, false),
    PANO("PANORAMA", "PANORAMA", GlassTone.CYAN, false),
    LONGEXP("LONG EXP", "LONG EXP / ND", GlassTone.GOLD, false),
    RAWHDR("RAW HDR", "RAW & ULTRA HDR", GlassTone.GOLD, false),
    ASSISTS("ASSISTS", "VIEWFINDER ASSISTS", GlassTone.CYAN, false),
    CINE_RES("", "RESOLUTION", GlassTone.GOLD, true),
    CINE_FPS("", "FRAME RATE", GlassTone.GOLD, true),
    CINE_DR("", "DYNAMIC RANGE", GlassTone.GOLD, true),
    CINE_SHUTTER("", "SHUTTER ANGLE", GlassTone.CYAN, true),
    CINE_ANA("", "ANAMORPHIC", GlassTone.CYAN, true),
    CINE_PIP("", "DUAL-CAM PiP", GlassTone.CYAN, true),
    CINE_SCOPE("", "SCOPES", GlassTone.CYAN, true),
    CINE_AUDIO("", "PRO AUDIO", GlassTone.CYAN, true),
    CINE_RACK("", "FOCUS RACK", GlassTone.GOLD, true),
    CINE_BITRATE("", "BITRATE", GlassTone.GOLD, true),
    TL_INTERVAL("", "INTERVAL", GlassTone.CYAN, true),
    TL_HDR("", "HDR", GlassTone.GOLD, true),
    PRO_DIAL("", "PRO DIAL", GlassTone.GOLD, true),
    PRO_HIST("", "HISTOGRAM", GlassTone.CYAN, true)
}

fun glassModuleIcon(module: GlassModule): ImageVector = when (module) {
    GlassModule.SUPERRES -> Icons.Rounded.PhotoCamera
    GlassModule.PORTRAIT -> Icons.Rounded.PersonSearch
    GlassModule.NIGHT -> Icons.Rounded.Bedtime
    GlassModule.MOTION -> Icons.Rounded.Timelapse
    GlassModule.PANO -> Icons.Rounded.Layers
    GlassModule.LONGEXP -> Icons.Rounded.ShutterSpeed
    GlassModule.RAWHDR -> Icons.Rounded.FlashOn
    GlassModule.ASSISTS -> Icons.Rounded.Tune
    GlassModule.CINE_RES, GlassModule.CINE_FPS, GlassModule.CINE_BITRATE -> Icons.Rounded.MovieCreation
    GlassModule.TL_INTERVAL -> Icons.Rounded.Timelapse
    else -> Icons.Rounded.Tune
}

fun modulesForMode(mode: CaptureMode): List<GlassModule> = when (mode) {
    CaptureMode.PHOTO -> listOf(
        GlassModule.SUPERRES, GlassModule.PORTRAIT, GlassModule.NIGHT, GlassModule.MOTION,
        GlassModule.PANO, GlassModule.LONGEXP, GlassModule.RAWHDR, GlassModule.ASSISTS
    )
    CaptureMode.NIGHT -> listOf(GlassModule.NIGHT, GlassModule.RAWHDR, GlassModule.ASSISTS)
    CaptureMode.SUPER_RES_8K -> listOf(GlassModule.SUPERRES, GlassModule.RAWHDR, GlassModule.ASSISTS)
    CaptureMode.PORTRAIT_8F -> listOf(GlassModule.PORTRAIT, GlassModule.RAWHDR, GlassModule.ASSISTS)
    CaptureMode.CINEMATIC_VIDEO -> listOf(
        GlassModule.CINE_RES, GlassModule.CINE_FPS, GlassModule.CINE_DR, GlassModule.CINE_SHUTTER,
        GlassModule.CINE_ANA, GlassModule.CINE_PIP, GlassModule.CINE_SCOPE, GlassModule.CINE_AUDIO,
        GlassModule.CINE_RACK, GlassModule.CINE_BITRATE
    )
    CaptureMode.TIMELAPSE -> listOf(GlassModule.TL_INTERVAL, GlassModule.TL_HDR, GlassModule.ASSISTS)
    CaptureMode.LONG_EXPOSURE -> listOf(GlassModule.LONGEXP, GlassModule.RAWHDR, GlassModule.ASSISTS)
    CaptureMode.PRO -> listOf(GlassModule.PRO_DIAL, GlassModule.PRO_HIST, GlassModule.RAWHDR, GlassModule.ASSISTS)
}

fun glassModeSubtitle(mode: CaptureMode): String = when (mode) {
    CaptureMode.PHOTO -> "Leica colour · 9-blade"
    CaptureMode.NIGHT -> "Multi-frame night stack"
    CaptureMode.SUPER_RES_8K -> "8K multi-frame fusion"
    CaptureMode.PORTRAIT_8F -> "8-frame depth map"
    CaptureMode.CINEMATIC_VIDEO -> "Broadcast cinema toolset"
    CaptureMode.TIMELAPSE -> "HDR interval capture"
    CaptureMode.LONG_EXPOSURE -> "ND simulator & stacking"
    CaptureMode.PRO -> "Full manual control"
}

fun formatShort(format: OutputFormat): String = when (format) {
    OutputFormat.JPEG -> "JPG"
    OutputFormat.HEIC -> "HEIC"
    OutputFormat.RAW_DNG -> "RAW"
    OutputFormat.RAW_PLUS_JPEG -> "RAW+"
}

/** Short value shown on value-marked tiles / drawer tiles. */
fun glassModuleValue(state: CameraUiState, module: GlassModule): String = when (module) {
    GlassModule.SUPERRES -> "${state.superResFrameCount}F"
    GlassModule.PORTRAIT -> "f/${state.portraitFStop}"
    GlassModule.NIGHT -> "${state.nightProfile.frameCount}F"
    GlassModule.MOTION -> "${state.motionPhotoConfig.clipDurationSec}s"
    GlassModule.PANO -> "SWEEP"
    GlassModule.LONGEXP -> "${state.longExposureFrames.frameCount}F"
    GlassModule.RAWHDR -> formatShort(state.outputFormat)
    GlassModule.ASSISTS -> {
        val n = listOf(state.showGrid, state.focusPeakingEnabled, state.zebrasEnabled, state.dslrAf.enabled).count { it }
        "$n/4"
    }
    GlassModule.CINE_RES -> state.videoResolution.label
    GlassModule.CINE_FPS -> "${state.videoFps}"
    GlassModule.CINE_DR -> if (state.videoDynamicRange == VideoDynamicRange.HLG10) "HLG" else state.videoDynamicRange.label
    GlassModule.CINE_SHUTTER -> if (state.cinemaShutterAngle == CinemaShutterAngle.AUTO) "AUTO" else "${state.cinemaShutterAngle.degrees}°"
    GlassModule.CINE_ANA -> state.anamorphicMode.shortTag
    GlassModule.CINE_PIP -> state.dualCamLayout.shortTag
    GlassModule.CINE_SCOPE -> state.scopeMode.shortTag
    GlassModule.CINE_AUDIO -> "${if (state.audioConfig.gainDb > 0) "+" else ""}${state.audioConfig.gainDb}dB"
    GlassModule.CINE_RACK -> "A→B"
    GlassModule.CINE_BITRATE -> "${state.videoBitrateMbps}M"
    GlassModule.TL_INTERVAL -> state.timelapseInterval.label
    GlassModule.TL_HDR -> if (state.hdrBracketingEnabled) "HDR" else "SDR"
    GlassModule.PRO_DIAL -> state.manualParams.exposureMode.shortLabel
    GlassModule.PRO_HIST -> "RGB"
}

/** Whether the module is currently meaningfully "on" for its mode. */
fun glassModuleActive(state: CameraUiState, module: GlassModule): Boolean = when (module) {
    GlassModule.SUPERRES -> state.mode == CaptureMode.SUPER_RES_8K || state.superResFrameCount > 8 || state.betaUi.activeMoreFeature == com.luminapro.camera.model.BetaMoreFeature.SUPER_RES
    GlassModule.PORTRAIT -> state.mode == CaptureMode.PORTRAIT_8F || state.betaUi.activeMoreFeature == com.luminapro.camera.model.BetaMoreFeature.PORTRAIT
    GlassModule.NIGHT -> state.mode == CaptureMode.NIGHT || state.betaUi.activeMoreFeature == com.luminapro.camera.model.BetaMoreFeature.NIGHT
    GlassModule.MOTION -> state.motionPhotoConfig.enabled
    GlassModule.PANO -> state.panoramaState.isActive
    GlassModule.LONGEXP -> state.mode == CaptureMode.LONG_EXPOSURE || state.isCapturingLongExposure || state.betaUi.activeMoreFeature == com.luminapro.camera.model.BetaMoreFeature.LONG_EXP
    GlassModule.RAWHDR -> state.outputFormat == OutputFormat.RAW_DNG || state.outputFormat == OutputFormat.RAW_PLUS_JPEG || state.ultraHdrEnabled
    GlassModule.ASSISTS -> state.showGrid || state.focusPeakingEnabled || state.zebrasEnabled || state.falseColorEnabled
    GlassModule.CINE_RES -> true
    GlassModule.CINE_FPS -> true
    GlassModule.CINE_DR -> state.videoDynamicRange != VideoDynamicRange.SDR
    GlassModule.CINE_SHUTTER -> state.cinemaShutterAngle != CinemaShutterAngle.AUTO
    GlassModule.CINE_ANA -> state.anamorphicMode != AnamorphicMode.OFF
    GlassModule.CINE_PIP -> state.dualCamLayout != DualCamLayout.OFF
    GlassModule.CINE_SCOPE -> state.scopeMode != CinemaScopeMode.OFF
    GlassModule.CINE_AUDIO -> state.mode == CaptureMode.CINEMATIC_VIDEO
    GlassModule.CINE_RACK -> state.focusRack.isReady || state.focusRack.isPulling
    GlassModule.CINE_BITRATE -> true
    GlassModule.TL_INTERVAL -> true
    GlassModule.TL_HDR -> state.hdrBracketingEnabled
    GlassModule.PRO_DIAL -> state.manualParams.exposureMode != ExposurePriorityMode.AUTO
    GlassModule.PRO_HIST -> state.showHistogram || state.scopeMode != CinemaScopeMode.OFF
}

/** Rail tile: icon + (label for on/off modules | value for value modules). */
@Composable
fun GlassModuleTile(
    state: CameraUiState,
    module: GlassModule,
    inDrawer: Boolean = false,
    fillWidth: Boolean = false,
    onClick: () -> Unit
) {
    val value = glassModuleValue(state, module)
    val active = glassModuleActive(state, module)
    GlassSq(
        modifier = if (fillWidth) Modifier.aspectRatio(1f) else Modifier,
        icon = glassModuleIcon(module),
        label = if (module.markValue && !inDrawer) null else module.tileLabel.ifEmpty { shortModuleLabel(module) },
        value = if (module.markValue || inDrawer) value else null,
        active = active,
        tone = module.tone,
        size = if (fillWidth) null else 52.dp,
        showDot = active && inDrawer,
        onClick = onClick
    )
}

private fun shortModuleLabel(module: GlassModule): String = when (module) {
    GlassModule.CINE_RES -> "RES"
    GlassModule.CINE_FPS -> "FPS"
    GlassModule.CINE_DR -> "LOG / DR"
    GlassModule.CINE_SHUTTER -> "SHUTTER°"
    GlassModule.CINE_ANA -> "ANAMORPH"
    GlassModule.CINE_PIP -> "DUAL-CAM"
    GlassModule.CINE_SCOPE -> "SCOPES"
    GlassModule.CINE_AUDIO -> "AUDIO"
    GlassModule.CINE_RACK -> "FOCUS RACK"
    GlassModule.CINE_BITRATE -> "BITRATE"
    GlassModule.TL_INTERVAL -> "INTERVAL"
    GlassModule.TL_HDR -> "HDR"
    GlassModule.PRO_DIAL -> "PRO DIAL"
    GlassModule.PRO_HIST -> "HISTOGRAM"
    else -> module.tileLabel
}

private fun cycleUntil(vm: CameraViewModel, targetReached: () -> Boolean, action: () -> Unit) {
    var attempts = 0
    while (!targetReached() && attempts < 6) {
        action()
        attempts++
    }
}

/** Power toggle in the strip header. */
private fun toggleModulePower(vm: CameraViewModel, state: CameraUiState, module: GlassModule) {
    when (module) {
        GlassModule.NIGHT -> if (!state.lowLightBoostEnabled) vm.toggleLowLightBoost()
        GlassModule.MOTION -> vm.toggleMotionPhoto()
        GlassModule.RAWHDR -> vm.toggleUltraHdr()
        GlassModule.TL_HDR -> vm.toggleHdrBracketing()
        GlassModule.PRO_HIST -> vm.toggleHistogram()
        GlassModule.CINE_AUDIO -> vm.toggleAudioNoiseSuppressor()
        else -> vm.showToast("${module.title} · ${glassModuleValue(state, module)}")
    }
}

private fun modulePowerActive(state: CameraUiState, module: GlassModule): Boolean = when (module) {
    GlassModule.NIGHT -> state.lowLightBoostEnabled
    GlassModule.MOTION -> state.motionPhotoConfig.enabled
    GlassModule.RAWHDR -> state.ultraHdrEnabled
    GlassModule.TL_HDR -> state.hdrBracketingEnabled
    GlassModule.PRO_HIST -> state.showHistogram
    GlassModule.CINE_AUDIO -> state.audioConfig.noiseSuppressorEnabled
    else -> glassModuleActive(state, module)
}

/** Contextual strip shown above the shutter deck for the tapped module. */
@Composable
fun GlassModuleStrip(
    state: CameraUiState,
    viewModel: CameraViewModel,
    module: GlassModule,
    onClose: () -> Unit
) {
    val p = LocalGlassPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(p.glass)
            .border(1.dp, p.stroke, RoundedCornerShape(17.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = module.title,
                color = p.gold,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassPill(
                    text = if (modulePowerActive(state, module)) "ACTIVE" else "OFF",
                    active = modulePowerActive(state, module),
                    tone = GlassTone.MINT,
                    onClick = { toggleModulePower(viewModel, state, module) }
                )
                Spacer(Modifier.width(6.dp))
                GlassIconButton(icon = Icons.Rounded.Close, size = 24.dp, iconSize = 13.dp, onClick = onClose)
            }
        }
        GlassModuleStripBody(state, viewModel, module)
    }
}

@Composable
private fun StripNote(text: String) {
    val p = LocalGlassPalette.current
    Text(text, color = p.muted, fontSize = 9.sp, lineHeight = 13.sp)
}

@Composable
private fun GlassModuleStripBody(state: CameraUiState, vm: CameraViewModel, module: GlassModule) {
    when (module) {
        GlassModule.SUPERRES -> {
            GlassPillRow {
                listOf(8, 12, 20).forEach { f ->
                    GlassPill("${f}F", active = state.superResFrameCount == f) { vm.setSuperResFrames(f) }
                }
            }
            GlassPillRow {
                GlassPill("HDR ON", active = state.hdrBracketingEnabled, tone = GlassTone.MINT) {
                    if (!state.hdrBracketingEnabled) vm.toggleHdrBracketing()
                }
                GlassPill("HDR OFF", active = !state.hdrBracketingEnabled) {
                    if (state.hdrBracketingEnabled) vm.toggleHdrBracketing()
                }
            }
            GlassSliderRow(
                label = "Detail",
                valueText = "${(state.betaUi.superResDetailBoost * 100).roundToInt()}",
                value = state.betaUi.superResDetailBoost,
                valueRange = 0f..1f
            ) { vm.setBetaSuperResDetailBoost(it) }
            StripNote("Fusing ${state.superResFrameCount} frames → full-sensor 8K detail · ${if (state.hdrBracketingEnabled) "Ultra HDR 16-bit output" else "standard tone map"}.")
        }
        GlassModule.PORTRAIT -> {
            GlassPillRow {
                BokehStyle.entries.forEach { style ->
                    GlassPill(style.label, active = state.portraitBokehStyle == style, tone = GlassTone.GOLD) {
                        vm.setPortraitBokehStyle(style)
                    }
                }
            }
            GlassPillRow {
                val stops = listOf(1.4f, 1.8f, 2.0f, 2.8f, 4.0f, 5.6f, 8.0f, 16.0f)
                stops.forEach { stop ->
                    GearPill(stop, state.portraitFStop) { vm.setPortraitFStop(stop) }
                }
            }
            StripNote("${state.portraitBokehStyle.label} blur kernel · f/${state.portraitFStop} · depth fusion ×8 · RGB edge matte.")
        }
        GlassModule.NIGHT -> {
            GlassPillRow {
                NightProfile.entries.forEach { prof ->
                    GlassPill(prof.label, active = state.nightProfile == prof) { vm.setNightProfile(prof) }
                }
            }
            GlassPillRow {
                GlassPill("BOOST ON", active = state.lowLightBoostEnabled, tone = GlassTone.MINT) {
                    if (!state.lowLightBoostEnabled) vm.toggleLowLightBoost()
                }
                GlassPill("BOOST OFF", active = !state.lowLightBoostEnabled) {
                    if (state.lowLightBoostEnabled) vm.toggleLowLightBoost()
                }
            }
            StripNote("${state.nightProfile.frameCount} frames × up to ${state.nightProfile.maxShutterMs}ms · ${if (state.lowLightBoostEnabled) "AI denoise + astro colour boost" else "natural tone map"}.")
        }
        GlassModule.MOTION -> {
            GlassPillRow {
                listOf(1, 2, 3).forEach { sec ->
                    GlassPill("${sec}s CLIP", active = state.motionPhotoConfig.clipDurationSec == sec) {
                        cycleUntil(vm, { vm.uiState.value.motionPhotoConfig.clipDurationSec == sec }) { vm.cycleMotionPhotoDuration() }
                        if (!vm.uiState.value.motionPhotoConfig.enabled) vm.toggleMotionPhoto()
                    }
                }
            }
            StripNote(if (state.motionPhotoConfig.enabled) "Motion clip embedded in captures (${state.motionPhotoConfig.clipDurationSec}s)." else "Enable motion photo to embed a short clip in every capture.")
        }
        GlassModule.PANO -> {
            val ps = state.panoramaState
            GlassPillRow {
                if (ps.isActive) {
                    GlassPill("SWEEPING · ${ps.frameCount}/${ps.maxFrames} FRAMES", active = true, tone = GlassTone.CYAN) { vm.finishPanoramaSweep() }
                } else {
                    GlassPill("START SWEEP", active = false, tone = GlassTone.CYAN) { vm.togglePanoramaCapture() }
                }
            }
            StripNote(ps.statusText + " Tap FINISH & STITCH on the sweep guide to render the panorama.")
        }
        GlassModule.LONGEXP -> {
            GlassPillRow {
                LongExposureStyle.entries.forEach { style ->
                    GlassPill(style.shortTag, active = state.longExposureStyle == style) { vm.setLongExposureStyle(style) }
                }
            }
            GlassPillRow {
                LongExposureFrames.entries.forEach { frames ->
                    GlassPill(frames.label, active = state.longExposureFrames == frames) { vm.setLongExposureFrames(frames) }
                }
            }
            GlassSliderRow(
                label = "ND Blend",
                valueText = "${(state.betaUi.longExpNdStrength * 100).roundToInt()}%",
                value = state.betaUi.longExpNdStrength,
                valueRange = 0f..1f
            ) { vm.setBetaLongExpNdStrength(it) }
            StripNote("${state.longExposureFrames.label} · ${state.longExposureStyle.label} · ND ${(state.betaUi.longExpNdStrength * 100).roundToInt()}% motion synthesis.")
        }
        GlassModule.RAWHDR -> {
            GlassPillRow {
                GlassPill("RAW DNG", active = state.outputFormat == OutputFormat.RAW_DNG) {
                    cycleUntil(vm, { vm.uiState.value.outputFormat == OutputFormat.RAW_DNG }) { vm.cycleOutputFormat() }
                }
                GlassPill("RAW + JPG", active = state.outputFormat == OutputFormat.RAW_PLUS_JPEG) {
                    cycleUntil(vm, { vm.uiState.value.outputFormat == OutputFormat.RAW_PLUS_JPEG }) { vm.cycleOutputFormat() }
                }
                GlassPill("JPEG", active = state.outputFormat == OutputFormat.JPEG) {
                    cycleUntil(vm, { vm.uiState.value.outputFormat == OutputFormat.JPEG }) { vm.cycleOutputFormat() }
                }
                GlassPill("HEIC", active = state.outputFormat == OutputFormat.HEIC) {
                    cycleUntil(vm, { vm.uiState.value.outputFormat == OutputFormat.HEIC }) { vm.cycleOutputFormat() }
                }
            }
            GlassPillRow {
                GlassPill("ULTRA HDR ON", active = state.ultraHdrEnabled, tone = GlassTone.MINT) {
                    if (!state.ultraHdrEnabled) vm.toggleUltraHdr()
                }
                GlassPill("ULTRA HDR OFF", active = !state.ultraHdrEnabled) {
                    if (state.ultraHdrEnabled) vm.toggleUltraHdr()
                }
            }
            StripNote("16-bit linear DNG${if (state.ultraHdrEnabled) " + gain map" else " · SDR container"} · saved to gallery as editable RAW.")
        }
        GlassModule.ASSISTS -> {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                GlassSq(icon = Icons.Rounded.Layers, label = "GRID", active = state.showGrid, tone = GlassTone.CYAN, size = 52.dp) { vm.toggleGrid() }
                GlassSq(icon = Icons.Rounded.Tune, label = "PEAKING", active = state.focusPeakingEnabled, tone = GlassTone.CYAN, size = 52.dp) { vm.toggleFocusPeaking() }
                GlassSq(icon = Icons.Rounded.FlashOn, label = "ZEBRAS", active = state.zebrasEnabled, tone = GlassTone.CYAN, size = 52.dp) { vm.toggleZebras() }
                GlassSq(icon = Icons.Rounded.PhotoCamera, label = "9-PT AF", active = state.dslrAf.enabled, tone = GlassTone.CYAN, size = 52.dp) { vm.toggleDslrMultiPointAf() }
            }
            GlassPillRow {
                GlassMono("PEAKING COLOUR")
                PeakingColor.entries.forEach { color ->
                    GlassPill(color.label.uppercase(), active = state.peakingColor == color && state.focusPeakingEnabled) {
                        cycleUntil(vm, { vm.uiState.value.peakingColor == color }) { vm.cyclePeakingColor() }
                    }
                }
                GlassPill("FALSE COLOUR", active = state.falseColorEnabled, tone = GlassTone.CYAN) { vm.toggleFalseColor() }
            }
            StripNote("${if (state.showGrid) "Rule-of-thirds grid · " else ""}${if (state.focusPeakingEnabled) "${state.peakingColor.label} focus peaking · " else ""}${if (state.zebrasEnabled) "Zebra > 94 IRE · " else ""}${if (state.dslrAf.enabled) "9-point DSLR AF array" else "AF array off"}.")
        }
        GlassModule.CINE_RES -> {
            GlassPillRow {
                VideoResolution.entries.forEach { res ->
                    GlassPill(res.label, active = state.videoResolution == res) {
                        if (state.videoResolution != res) vm.toggleVideoResolution()
                    }
                }
            }
            StripNote("${state.videoResolution.label} · ${state.videoFps} fps · ${state.videoBitrateMbps} Mbps · 10-bit.")
        }
        GlassModule.CINE_FPS -> {
            GlassPillRow {
                listOf(30, 60).forEach { fps ->
                    GlassPill("$fps fps", active = state.videoFps == fps) {
                        if (state.videoFps != fps) vm.toggleVideoFps()
                    }
                }
            }
            StripNote("${state.videoFps} fps · shutter ${state.cinemaShutterAngle.label} = 1/${(state.videoFps * 360 / state.cinemaShutterAngle.degrees.coerceAtLeast(180)).coerceAtLeast(1)}s.")
        }
        GlassModule.CINE_DR -> {
            GlassPillRow {
                VideoDynamicRange.entries.forEach { dr ->
                    GlassPill(if (dr == VideoDynamicRange.HLG10) "10-BIT HLG" else dr.label, active = state.videoDynamicRange == dr, tone = GlassTone.GOLD) {
                        cycleUntil(vm, { vm.uiState.value.videoDynamicRange == dr }) { vm.cycleVideoDynamicRange() }
                    }
                }
            }
            StripNote(when (state.videoDynamicRange) {
                VideoDynamicRange.LOG -> "Flat log curve · grade in post or with LOG → REC.709 in the video editor."
                VideoDynamicRange.HLG10 -> "Hybrid Log-Gamma · broadcast ready · 10-bit pipeline."
                VideoDynamicRange.SDR -> "Standard dynamic range · Rec.709."
            })
        }
        GlassModule.CINE_SHUTTER -> {
            GlassPillRow {
                CinemaShutterAngle.entries.forEach { angle ->
                    GlassPill(angle.label, active = state.cinemaShutterAngle == angle, tone = GlassTone.CYAN) {
                        cycleUntil(vm, { vm.uiState.value.cinemaShutterAngle == angle }) { vm.cycleCinemaShutterAngle() }
                    }
                }
            }
            StripNote("${state.cinemaShutterAngle.label} at ${state.videoFps} fps.")
        }
        GlassModule.CINE_ANA -> {
            GlassPillRow {
                AnamorphicMode.entries.forEach { mode ->
                    GlassPill(mode.shortTag.uppercase().replace("X", "×"), active = state.anamorphicMode == mode, tone = GlassTone.CYAN) {
                        cycleUntil(vm, { vm.uiState.value.anamorphicMode == mode }) { vm.cycleAnamorphicMode() }
                    }
                }
            }
            StripNote(if (state.anamorphicMode != AnamorphicMode.OFF) "${state.anamorphicMode.squeezeFactor}× desqueeze preview + oval bokeh flare." else "Spherical lens · no desqueeze.")
        }
        GlassModule.CINE_PIP -> {
            GlassPillRow {
                DualCamLayout.entries.forEach { layout ->
                    GlassPill(layout.shortTag.uppercase(), active = state.dualCamLayout == layout, tone = GlassTone.CYAN) {
                        cycleUntil(vm, { vm.uiState.value.dualCamLayout == layout }) { vm.cycleDualCamLayout() }
                    }
                }
            }
            StripNote("Dual-cam vlog mode records the main + selfie streams${if (state.dualCamLayout == DualCamLayout.SPLIT_50_50) " as a 50/50 split screen" else if (state.dualCamLayout != DualCamLayout.OFF) " as a picture-in-picture overlay" else ""}.")
        }
        GlassModule.CINE_SCOPE -> {
            GlassPillRow {
                CinemaScopeMode.entries.forEach { scope ->
                    GlassPill(scope.shortTag, active = state.scopeMode == scope, tone = GlassTone.CYAN) {
                        cycleUntil(vm, { vm.uiState.value.scopeMode == scope }) { vm.cycleCinemaScopeMode() }
                    }
                }
            }
            StripNote("Live broadcast scope sampled from the viewfinder · IRE 0–100.")
        }
        GlassModule.CINE_AUDIO -> {
            GlassPillRow {
                GlassMono("GAIN")
                listOf(-6, 0, 6, 12).forEach { gain ->
                    GlassPill("${if (gain > 0) "+" else ""}$gain dB", active = state.audioConfig.gainDb == gain) {
                        cycleUntil(vm, { vm.uiState.value.audioConfig.gainDb == gain }) { vm.cycleAudioGainDb() }
                    }
                }
            }
            GlassPillRow {
                GlassPill("NOISE GATE ${if (state.audioConfig.noiseSuppressorEnabled) "ON" else "OFF"}", active = state.audioConfig.noiseSuppressorEnabled, tone = GlassTone.MINT) { vm.toggleAudioNoiseSuppressor() }
                GlassPill("WIND HPF ${if (state.audioConfig.windHighPassEnabled) "ON" else "OFF"}", active = state.audioConfig.windHighPassEnabled, tone = GlassTone.CYAN) { vm.toggleAudioWindFilter() }
                GlassPill("MIC · ${state.availableMics.firstOrNull { it.deviceId == state.selectedMicId }?.shortTag ?: "AUTO"}") { vm.cycleMicrophone() }
            }
            StripNote("Input gain ${state.audioConfig.gainDb} dB · VU meter live on the left.")
        }
        GlassModule.CINE_RACK -> {
            val rack = state.focusRack
            GlassPillRow {
                GlassPill("SET A${rack.pointADiopter?.let { " · ${formatDiopter(it)}" } ?: ""}") { vm.setFocusRackPointA() }
                GlassPill("SET B${rack.pointBDiopter?.let { " · ${formatDiopter(it)}" } ?: ""}") { vm.setFocusRackPointB() }
                GlassPill("${rack.durationSec}s") { vm.cycleFocusRackDuration() }
                GlassPill(if (rack.isPulling) "RACKING ${(rack.pullProgress * 100).roundToInt()}%" else "PULL A → B", active = rack.isPulling, tone = GlassTone.GOLD) { vm.triggerFocusRackPull(true) }
            }
            if (rack.isPulling) GlassProgressBar(rack.pullProgress)
            StripNote("Focus rack A → B over ${rack.durationSec}s. Set A and B from the live focus distance, then pull.")
        }
        GlassModule.CINE_BITRATE -> {
            GlassPillRow {
                listOf(50, 100, 200).forEach { bitrate ->
                    GlassPill("$bitrate Mbps", active = state.videoBitrateMbps == bitrate) { vm.setVideoBitrate(bitrate) }
                }
            }
            StripNote("${state.videoBitrateMbps} Mbps · ${Math.round(state.videoBitrateMbps * 60.0 / 8.0)} MB per minute at 10-bit.")
        }
        GlassModule.TL_INTERVAL -> {
            GlassPillRow {
                TimelapseInterval.entries.forEach { interval ->
                    GlassPill(interval.label, active = state.timelapseInterval == interval, tone = GlassTone.CYAN) { vm.setTimelapseInterval(interval) }
                }
            }
            StripNote("One frame every ${state.timelapseInterval.label} · 300 frames for a 10s clip at 30 fps${if (state.hdrBracketingEnabled) " · HDR tone-mapped" else ""}.")
        }
        GlassModule.TL_HDR -> {
            StripNote("Merges bracketed exposures per timelapse frame for highlight roll-off · output 10-bit HLG. Toggle ACTIVE above to switch HDR bracketing.")
        }
        GlassModule.PRO_DIAL -> {
            ProDialStrip(state, vm)
        }
        GlassModule.PRO_HIST -> {
            GlassPillRow {
                GlassPill("HISTOGRAM ${if (state.showHistogram) "ON" else "OFF"}", active = state.showHistogram, tone = GlassTone.CYAN) { vm.toggleHistogram() }
                GlassPill("SCOPE · ${state.scopeMode.shortTag}", active = state.scopeMode != CinemaScopeMode.OFF, tone = GlassTone.CYAN) { vm.cycleCinemaScopeMode() }
            }
            StripNote("Live RGB histogram from the viewfinder. Highlights clip in red, shadows in blue.")
        }
    }
}

@Composable
private fun GearPill(stop: Float, current: Float, onClick: () -> Unit) {
    GlassPill("f/$stop", active = kotlin.math.abs(current - stop) < 0.01f) { onClick() }
}

private fun formatDiopter(d: Float): String = if (d < 0.12f) "∞" else String.format("%.2fD", d)

private val PRO_SHUTTERS_NS: List<Pair<Int, Long>> = listOf(
    2000 to 500_000L,
    1000 to 1_000_000L,
    500 to 2_000_000L,
    250 to 4_000_000L,
    125 to 8_000_000L,
    60 to 16_666_666L,
    30 to 33_333_333L,
    15 to 66_666_666L
)
private val PRO_ISOS = listOf(50, 100, 200, 400, 800, 1600, 3200, 6400)

@Composable
private fun ProDialStrip(state: CameraUiState, vm: CameraViewModel) {
    var param by remember(state.manualParams.exposureMode) { mutableStateOf(proParamForMode(state)) }
    val mp = state.manualParams

    fun applyValue(raw: Float) {
        val cur = vm.uiState.value.manualParams
        val updated = when (param) {
            ProDialParam.SHUTTER -> {
                val idx = raw.roundToInt().coerceIn(0, PRO_SHUTTERS_NS.lastIndex)
                cur.copy(exposureMode = ExposurePriorityMode.SHUTTER_PRIORITY, shutterSpeedNs = PRO_SHUTTERS_NS[idx].second)
            }
            ProDialParam.ISO -> {
                val idx = raw.roundToInt().coerceIn(0, PRO_ISOS.lastIndex)
                cur.copy(exposureMode = ExposurePriorityMode.ISO_PRIORITY, iso = PRO_ISOS[idx])
            }
            ProDialParam.EV -> cur.copy(evCompensation = (raw * 3).roundToInt().coerceIn(-6, 6))
            ProDialParam.WB -> cur.copy(manualWhiteBalance = true, whiteBalanceKelvin = (raw / 100).roundToInt().coerceIn(28, 85) * 100)
            ProDialParam.FOCUS -> {
                val maxD = vm.uiState.value.capabilities.minFocusDistanceDiopters.coerceAtLeast(0.1f)
                cur.copy(manualFocusDistance = (raw / 100f) * maxD)
            }
        }
        if (param == ProDialParam.SHUTTER || param == ProDialParam.ISO) {
            vm.updateManualParams(updated)
        } else {
            vm.updateManualParams(updated)
        }
    }

    fun dialValue(): Pair<Float, String> = when (param) {
        ProDialParam.SHUTTER -> {
            val idx = PRO_SHUTTERS_NS.indexOfFirst { it.second == mp.shutterSpeedNs }
                .let { if (it < 0) PRO_SHUTTERS_NS.indexOfMinBy { kotlin.math.abs(it.second - mp.shutterSpeedNs) } else it }
            idx.toFloat() to "1/${PRO_SHUTTERS_NS[idx].first}"
        }
        ProDialParam.ISO -> {
            val idx = PRO_ISOS.indexOf(mp.iso).let { if (it < 0) 2 else it }
            idx.toFloat() to "ISO ${mp.iso}"
        }
        ProDialParam.EV -> (mp.evCompensation / 3f) to String.format("%+.1f EV", mp.evCompensation / 3f)
        ProDialParam.WB -> mp.whiteBalanceKelvin.toFloat() to "${mp.whiteBalanceKelvin}K"
        ProDialParam.FOCUS -> {
            val maxD = state.capabilities.minFocusDistanceDiopters.coerceAtLeast(0.1f)
            val pct = ((mp.manualFocusDistance ?: 0f) / maxD * 100f)
            pct to if (pct >= 99f) "∞" else "MF ${pct.roundToInt()}"
        }
    }
    val (value, valueText) = dialValue()
    val range = when (param) {
        ProDialParam.SHUTTER -> 0f..PRO_SHUTTERS_NS.lastIndex.toFloat()
        ProDialParam.ISO -> 0f..PRO_ISOS.lastIndex.toFloat()
        ProDialParam.EV -> -2f..2f
        ProDialParam.WB -> 2800f..8500f
        ProDialParam.FOCUS -> 0f..100f
    }
    val steps = when (param) {
        ProDialParam.SHUTTER -> PRO_SHUTTERS_NS.size - 2
        ProDialParam.ISO -> PRO_ISOS.size - 2
        else -> 0
    }

    GlassPillRow {
        ProDialParam.entries.forEach { p ->
            GlassPill(p.shortLabel, active = param == p) { param = p }
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        GlassIconButton(icon = Icons.Rounded.Remove, size = 32.dp, iconSize = 15.dp, onClick = {
            applyValue(value - stepFor(param))
        })
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
            Text(valueText, color = LocalGlassPalette.current.text, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
            GlassMono(param.fullLabel.uppercase() + " · DRAG TO FINE TUNE", size = 8.5.sp)
        }
        GlassIconButton(icon = Icons.Rounded.Add, size = 32.dp, iconSize = 15.dp, onClick = {
            applyValue(value + stepFor(param))
        })
    }
    GlassSliderRow(label = param.fullLabel, valueText = valueText, value = value, valueRange = range, steps = steps) { applyValue(it) }
    StripNote("Manual ${param.fullLabel.lowercase()} overrides auto exposure${if (param == ProDialParam.FOCUS) " · peaking helps find the focal plane" else ""}.")
}

private fun stepFor(param: ProDialParam): Float = when (param) {
    ProDialParam.SHUTTER, ProDialParam.ISO -> 1f
    ProDialParam.EV -> 0.5f
    ProDialParam.WB -> 100f
    ProDialParam.FOCUS -> 5f
}

private fun proParamForMode(state: CameraUiState): ProDialParam = when (state.manualParams.exposureMode) {
    ExposurePriorityMode.SHUTTER_PRIORITY -> ProDialParam.SHUTTER
    ExposurePriorityMode.ISO_PRIORITY -> ProDialParam.ISO
    else -> if (state.manualParams.manualWhiteBalance) ProDialParam.WB
        else if (state.manualParams.manualFocusDistance != null) ProDialParam.FOCUS
        else ProDialParam.SHUTTER
}

private fun List<Pair<Int, Long>>.indexOfMinBy(selector: (Pair<Int, Long>) -> Long): Int {
    var best = 0
    var bestVal = Long.MAX_VALUE
    forEachIndexed { index, pair ->
        val v = kotlin.math.abs(selector(pair))
        if (v < bestVal) { bestVal = v; best = index }
    }
    return best
}

/** Tools drawer: contextual module grid + 3D LUT row + LUT mix + GPU monitor. */
@Composable
fun GlassToolsDrawer(
    state: CameraUiState,
    viewModel: CameraViewModel,
    onClose: () -> Unit,
    onOpenModule: (GlassModule) -> Unit
) {
    val p = LocalGlassPalette.current
    val cubePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importCubeLutFromUri(uri)
    }
    var hzSamples by remember { mutableStateOf(listOf(state.activeRefreshRateHz.toFloat())) }
    LaunchedEffect(state.activeRefreshRateHz) {
        while (true) {
            delay(500L)
            hzSamples = (hzSamples + state.activeRefreshRateHz.toFloat()).takeLast(30)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(p.sheet)
            .border(1.dp, p.stroke, RoundedCornerShape(22.dp))
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                GlassSectionTitle("Tools · Contextual Modules", trailing = "β BETA")
                GlassMono("${state.mode.label} · ${glassModeSubtitle(state.mode)}", size = 9.5.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassPill("CLEAR") {
                    viewModel.clearBetaMoreFeature()
                    viewModel.showToast("Optional modules cleared")
                }
                Spacer(Modifier.width(6.dp))
                GlassIconButton(icon = Icons.Rounded.Close, size = 32.dp, iconSize = 15.dp, onClick = onClose)
            }
        }

        GlassSectionTitle("Modules · Contextual", trailing = "tap to open")
        val modules = modulesForMode(state.mode)
        modules.chunked(4).forEach { rowModules ->
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                rowModules.forEach { module ->
                    Box(modifier = Modifier.weight(1f)) {
                        GlassModuleTile(state, module, inDrawer = true, fillWidth = true) { onOpenModule(module) }
                    }
                }
                repeat(4 - rowModules.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        GlassSectionTitle("3D LUT · Film Profiles", trailing = "tap to grade")
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassPill("LUT OFF", active = state.activeCustomLut == null && !state.liveLutPreviewEnabled) {
                viewModel.selectCustomLut(null)
            }
            ColorProfile.entries.forEach { profile ->
                GlassPill(profile.label.uppercase(), active = state.colorProfile == profile && state.activeCustomLut == null) {
                    viewModel.selectCustomLut(null)
                    viewModel.setColorProfile(profile)
                }
            }
            if (state.customLuts.isNotEmpty()) {
                GlassMono("CUSTOM 3D")
                state.customLuts.forEach { lut ->
                    GlassPill("${lut.name} ${lut.size}KB", active = state.activeCustomLut?.id == lut.id) {
                        viewModel.selectCustomLut(lut)
                    }
                }
            }
            GlassPill("+ IMPORT .CUBE", tone = GlassTone.MINT) {
                cubePicker.launch(arrayOf("*/*"))
            }
        }
        if (state.activeCustomLut != null) {
            GlassSliderRow(
                label = "LUT Mix",
                valueText = "${(state.customLutStrength * 100).roundToInt()}%",
                value = state.customLutStrength,
                valueRange = 0f..1f
            ) { viewModel.setCustomLutStrength(it) }
        }

        GlassSectionTitle("GPU Monitor · Live", trailing = "ADAPTIVE")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.4f))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(52.dp)) {
                val samples = hzSamples
                if (samples.size > 1) {
                    val maxHz = maxOf(120f, samples.max())
                    val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
                    val path = Path()
                    samples.forEachIndexed { index, hz ->
                        val x = index * stepX
                        val y = size.height - (hz / maxHz) * size.height
                        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, p.cyan, style = Stroke(width = 2f))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                GlassChip("GPU · LIVE", tone = GlassTone.GOLD)
                GlassChip("${state.activeRefreshRateHz} FPS", tone = GlassTone.CYAN)
                GlassChip("${if (state.activeRefreshRateHz > 0) String.format("%.1f ms", 1000f / state.activeRefreshRateHz) else "-- ms"}")
                GlassChip("LUT · ${state.activeCustomLut?.name ?: state.colorProfile.label}", tone = GlassTone.MINT)
                GlassChip("${state.maxRefreshRateHz}Hz MAX")
            }
        }
    }
}
