package com.luminapro.camera.model

import android.graphics.RectF
import android.net.Uri
import androidx.compose.runtime.Immutable

enum class CaptureMode(val label: String) {
    PHOTO("PHOTO"),
    NIGHT("NIGHT"),
    SUPER_RES_8K("SUPER-RES HDR"),
    PORTRAIT_8F("PORTRAIT 8F"),
    CINEMATIC_VIDEO("CINEMATIC"),
    TIMELAPSE("TIMELAPSE"),
    LONG_EXPOSURE("LONG EXP"),
    PRO("PRO")
}

enum class SelfTimerOption(val seconds: Int, val label: String) {
    OFF(0, "OFF"),
    SEC_3(3, "3s"),
    SEC_5(5, "5s"),
    SEC_10(10, "10s")
}

enum class TimelapseInterval(val seconds: Float, val label: String) {
    HALF_SEC(0.5f, "0.5s"),
    ONE_SEC(1.0f, "1s"),
    TWO_SEC(2.0f, "2s"),
    FIVE_SEC(5.0f, "5s"),
    TEN_SEC(10.0f, "10s"),
    THIRTY_SEC(30.0f, "30s")
}

enum class FilmBorderStyle(val label: String, val shortTag: String) {
    OFF("Border OFF", "OFF"),
    LEICA_WHITE("Leica White", "LEICA"),
    CINE_DARK("Cine Dark", "DARK")
}

@Immutable
data class CustomPresetSummary(
    val slot: Int,
    val title: String,
    val subtitle: String,
    val isUserSaved: Boolean
)

// Part 14: Broadcast Cinema Scopes, Anamorphic Desqueeze & 180° Shutter Angle
enum class CinemaScopeMode(val label: String, val shortTag: String) {
    OFF("Scopes OFF", "OFF"),
    RGB_HISTOGRAM("RGB Histogram", "HIST"),
    LUMA_WAVEFORM("Luma Waveform", "WAVE"),
    CHROMA_VECTORSCOPE("Vectorscope", "VECT")
}

enum class AnamorphicMode(val label: String, val shortTag: String, val squeezeFactor: Float) {
    OFF("Anamorphic OFF", "1.0x", 1.0f),
    X1_33("1.33x Scope", "1.33x", 1.33f),
    X1_55("1.55x Ultra", "1.55x", 1.55f)
}

enum class CinemaShutterAngle(val label: String, val degrees: Int) {
    AUTO("AUTO", 0),
    DEG_90("90°", 90),
    DEG_180("180°", 180),
    DEG_270("270°", 270),
    DEG_360("360°", 360);

    fun shutterNsForFps(fps: Int): Long? {
        if (degrees <= 0) return null
        val safeFps = fps.coerceAtLeast(1).toDouble()
        val frac = degrees.toDouble() / 360.0
        return ((1_000_000_000.0 / safeFps) * frac).toLong().coerceAtLeast(250_000L)
    }
}

@Immutable
data class WaveformData(
    val columns: Int = 48,
    val rows: Int = 24,
    // Flattened rows*columns normalized intensity (row 0 = bottom 0 IRE, row rows-1 = top 100 IRE)
    val grid: FloatArray = FloatArray(48 * 24)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WaveformData) return false
        return columns == other.columns && rows == other.rows && grid.contentEquals(other.grid)
    }
    override fun hashCode(): Int = grid.contentHashCode()
}

// Part 15: Long-Exposure ND Simulator, Cinema Focus Rack A->B & Burst Stack Manager
enum class LongExposureStyle(val label: String, val shortTag: String, val nativeMode: Int) {
    SILKY_WATER("Silky Water ND", "SILKY", 0),
    LIGHT_TRAILS("Light Trails", "TRAILS", 1)
}

enum class LongExposureFrames(val label: String, val frameCount: Int) {
    SHORT_12("2s · 12F", 12),
    MED_20("4s · 20F", 20),
    LONG_32("8s · 32F", 32)
}

@Immutable
data class FocusRackState(
    val pointADiopter: Float? = null,
    val pointBDiopter: Float? = null,
    val durationSec: Float = 2.5f,
    val isPulling: Boolean = false,
    val pullProgress: Float = 0f,
    val pullDirectionLabel: String = ""
) {
    val isReady: Boolean
        get() = pointADiopter != null && pointBDiopter != null
}

// Part 16: Pro Audio Gain/Noise Gate, Dual-Cam PiP Vlogging & EXIF GPS Inspector
enum class DualCamLayout(val label: String, val shortTag: String, val shaderCode: Int) {
    OFF("Dual-Cam OFF", "OFF", 0),
    PIP_TOP_RIGHT("PiP Corner", "PiP", 1),
    PIP_BOTTOM_RIGHT("PiP Low", "PiP↓", 2),
    SPLIT_50_50("Split 50/50", "SPLIT", 3)
}

@Immutable
data class AudioCaptureConfig(
    val gainDb: Int = 0, // -6, 0, +6, +12 dB
    val noiseSuppressorEnabled: Boolean = true,
    val windHighPassEnabled: Boolean = false,
    val autoGainControlEnabled: Boolean = false
)

@Immutable
data class MediaExifDetails(
    val fileName: String,
    val mimeType: String,
    val resolutionText: String,
    val megapixelsText: String,
    val fileSizeText: String,
    val dateTimeText: String,
    val cameraMakeModel: String,
    val focalLengthText: String,
    val apertureText: String,
    val shutterSpeedText: String,
    val isoText: String,
    val whiteBalanceText: String,
    val flashText: String,
    val softwarePipeline: String,
    val description: String,
    val colorProfileNote: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val durationText: String? = null,
    val videoBitrateText: String? = null
) {
    val hasGps: Boolean get() = latitude != null && longitude != null
}

// Part 20: App Mode Deep Customisation & In-App Update Channel + Snooze Timer
enum class UpdateChannel(val label: String, val shortTag: String, val description: String) {
    STABLE("Stable Channel", "STABLE", "Tested production builds"),
    BETA("Beta Channel", "BETA", "Early preview & experimental builds")
}

enum class ReleaseKind(val label: String, val badgeTag: String) {
    STABLE("Stable Update", "STABLE"),
    BETA("Beta Update", "BETA")
}

@Immutable
data class AppUpdateReleaseInfo(
    val versionName: String,
    val versionCode: Int,
    val releaseKind: ReleaseKind,
    val channel: UpdateChannel,
    val title: String,
    val changelog: String,
    val apkUrl: String,
    val sizeLabel: String = ""
)

@Immutable
data class ModeCustomizationSettings(
    val deepCustomizationEnabled: Boolean = true,
    val defaultPhotoProfile: ColorProfile = ColorProfile.LEICA_VIBRANT,
    val defaultPhotoFormat: OutputFormat = OutputFormat.JPEG,
    val defaultPhotoBorder: FilmBorderStyle = FilmBorderStyle.OFF,
    val defaultNightProfile: NightProfile = NightProfile.HANDHELD_12F,
    val defaultNightUltraHdr: Boolean = true,
    val defaultSuperResFrames: Int = 8,
    val defaultSuperResHdr: Boolean = true,
    val defaultPortraitFStop: Float = 2.0f,
    val defaultPortraitBokeh: BokehStyle = BokehStyle.NATURAL_OPTICAL,
    val defaultCineResolution: VideoResolution = VideoResolution.UHD_4K,
    val defaultCineFps: Int = 30,
    val defaultCineDynamicRange: VideoDynamicRange = VideoDynamicRange.LOG,
    val defaultCineBitrateMbps: Int = 100,
    val defaultTimelapseInterval: TimelapseInterval = TimelapseInterval.ONE_SEC,
    val defaultLongExpStyle: LongExposureStyle = LongExposureStyle.SILKY_WATER,
    val defaultLongExpFrames: LongExposureFrames = LongExposureFrames.MED_20,
    val defaultProShutterAngle: CinemaShutterAngle = CinemaShutterAngle.AUTO
)

// Part 17: In-Gallery Photo Crop/Straighten/Rotate/Aspect Studio & Live Panorama Stitcher
enum class CropAspectOption(val label: String, val ratio: Float?) {
    FREE("Free", null),
    ORIGINAL("Orig", -1f),
    RATIO_1_1("1:1", 1.0f),
    RATIO_4_5("4:5", 0.8f),
    RATIO_3_4("3:4", 0.75f),
    RATIO_4_3("4:3", 4.0f / 3.0f),
    RATIO_16_9("16:9", 16.0f / 9.0f),
    RATIO_21_9("21:9", 21.0f / 9.0f)
}

@Immutable
data class PhotoCropSettings(
    val aspectOption: CropAspectOption = CropAspectOption.FREE,
    val straightenDeg: Float = 0f, // -15f..+15f
    val quarterTurnsCw: Int = 0, // 0, 1, 2, 3 (90 deg CW increments)
    val horizontalFlip: Boolean = false,
    val cropLeft: Float = 0f, // 0f..1f normalized in post-rotation frame
    val cropTop: Float = 0f,
    val cropRight: Float = 1f,
    val cropBottom: Float = 1f
) {
    val isModified: Boolean
        get() = aspectOption != CropAspectOption.FREE ||
            kotlin.math.abs(straightenDeg) > 0.05f ||
            quarterTurnsCw != 0 ||
            horizontalFlip ||
            cropLeft > 0.005f ||
            cropTop > 0.005f ||
            cropRight < 0.995f ||
            cropBottom < 0.995f
}

@Immutable
data class PanoramaCaptureState(
    val isActive: Boolean = false,
    val frameCount: Int = 0,
    val maxFrames: Int = 10,
    val accumulatedYawDeg: Float = 0f,
    val sweepDirection: Int = 0, // -1 left, +1 right, 0 undecided
    val levelOk: Boolean = true,
    val statusText: String = "Slowly pan horizontally"
)

// Part 18: Motion Photos, Ultra HDR HEIC Gainmap & On-Device RAW DNG Develop Studio
@Immutable
data class MotionPhotoConfig(
    val enabled: Boolean = false,
    val clipDurationSec: Int = 2, // 1s, 2s, or 3s motion snippet
    val includeAudio: Boolean = true
)

@Immutable
data class RawDevelopParams(
    val exposureEv: Float = 0f, // -2.0f..+2.0f linear exposure
    val wbKelvin: Int = 5500, // 2800..8500K
    val highlightRecovery: Float = 0.25f, // 0f..1f
    val shadowLift: Float = 0.15f, // 0f..1f
    val denoiseStrength: Float = 0.30f, // 0f..1f
    val clarityStrength: Float = 0.20f // 0f..1f
)

// Part 19: Release & Settings Hardening (Thermal Guard, Auto-Reset on Launch & Diagnostic Snapshot)
@Immutable
data class ReleaseHardeningConfig(
    val thermalAutoThrottleEnabled: Boolean = true,
    val resetTransientLocksOnLaunch: Boolean = true,
    val keepScreenAwakeDuringCapture: Boolean = true
)

// v1.0.3 Beta: White-text glass themes + continuous Liquid <-> Frosty blend + Haptics + MORE focus bar
enum class BetaGlassTheme(val label: String, val shortTag: String) {
    BLACK_GLASS("Black Glass", "BLACK"),
    GRAPHITE_GLASS("Graphite Glass", "GRAPHITE"),
    MIDNIGHT_GLASS("Midnight Glass", "MIDNIGHT")
}

enum class BetaHapticLevel(val label: String) {
    OFF("OFF"),
    SUBTLE("SUBTLE"),
    TACTILE("TACTILE")
}

enum class BetaMoreFeature(val tileLabel: String, val barTitle: String) {
    NONE("", ""),
    SUPER_RES("SUPER RES", "SUPER RES TUNING"),
    PORTRAIT("PORTRAIT", "PORTRAIT DEPTH & BOKEH"),
    NIGHT("NIGHT STACK", "NIGHT STACK & BOOST"),
    MOTION("MOTION PHOTO", "MOTION PHOTO CLIP"),
    PANORAMA("PANORAMA", "PANORAMA SWEEP"),
    LONG_EXP("LONG EXP / ND", "LONG EXPOSURE / ND"),
    RAW_HDR("RAW & ULTRA HDR", "RAW & ULTRA HDR"),
    ASSISTS("VIEWFINDER ASSISTS", "VIEWFINDER ASSISTS")
}

@Immutable
data class BetaUiStyleConfig(
    val theme: BetaGlassTheme = BetaGlassTheme.BLACK_GLASS,
    val liquidFrostyBlend: Float = 0.5f, // 0f = Pure Liquid Glass, 1f = Pure Frosty Glass
    val hapticLevel: BetaHapticLevel = BetaHapticLevel.TACTILE,
    val activeMoreFeature: BetaMoreFeature = BetaMoreFeature.NONE,
    val superResDetailBoost: Float = 0.65f,
    val longExpNdStrength: Float = 0.75f
)

@Immutable
data class VectorscopeData(
    val bins: Int = 32,
    // Flattened bins*bins normalized chrominance density (x = Cb 0..31, y = Cr 0..31)
    val grid: FloatArray = FloatArray(32 * 32)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VectorscopeData) return false
        return bins == other.bins && grid.contentEquals(other.grid)
    }
    override fun hashCode(): Int = grid.contentHashCode()
}

enum class NightProfile(val label: String, val frameCount: Int, val maxShutterMs: Long) {
    HANDHELD_12F("12F Handheld", 12, 125L),
    DEEP_NIGHT_16F("16F Deep Night", 16, 166L),
    TRIPOD_ASTRO("16F Tripod", 16, 450L)
}

enum class ExposurePriorityMode(val shortLabel: String, val fullLabel: String) {
    AUTO("AUTO", "Auto AE"),
    SHUTTER_PRIORITY("S", "Shutter Priority"),
    ISO_PRIORITY("ISO", "ISO Priority"),
    MANUAL("M", "Full Manual")
}

enum class VideoDynamicRange(val label: String) {
    SDR("SDR"),
    LOG("LOG"),
    HLG10("10-BIT HLG")
}

enum class VideoResolution(val label: String, val width: Int, val height: Int) {
    FHD_1080P("1080P", 1920, 1080),
    UHD_4K("4K", 3840, 2160)
}

@Immutable
data class CameraLensOption(
    val id: String,
    val cameraId: String,
    val label: String,
    val lensTag: String,
    val focalLength35mm: Int,
    val zoomRatio: Float,
    val isPhysicalSwitch: Boolean
)

enum class OutputFormat(val label: String) {
    JPEG("JPEG"),
    HEIC("HEIC"),
    RAW_DNG("RAW"),
    RAW_PLUS_JPEG("RAW+JPG")
}

enum class GalleryMediaFilter(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos")
}

enum class GalleryEditorTab(val label: String) {
    COLOR("Color Grade"),
    PORTRAIT_STUDIO("Portrait Studio")
}

enum class PortraitBrushTool(val label: String) {
    KEEP_SHARP("Keep Sharp"),
    ADD_BLUR("Add Blur"),
    PAN_ZOOM("Pan / Zoom")
}

enum class HudStyle(val label: String, val fullLabel: String) {
    APPLE_CLEAN("CLEAN", "Apple Clean"),
    LUMINA_HYBRID("HYBRID", "Lumina Hybrid"),
    BLACKMAGIC_CINE("CINE", "Blackmagic Cine")
}

enum class ProDialParam(val shortLabel: String, val fullLabel: String) {
    SHUTTER("S", "Shutter"),
    ISO("ISO", "ISO"),
    EV("EV", "Exposure"),
    WB("WB", "White Balance"),
    FOCUS("MF", "Focus")
}

// Part 10: Adaptive Display Refresh Rate Modes (Auto 60 / 90 / 120Hz vs 60Hz Battery Eco)
enum class RefreshRateMode(val label: String, val fullLabel: String) {
    AUTO_ADAPTIVE("AUTO 120Hz", "Adaptive up to 120Hz"),
    ECO_60HZ("60Hz ECO", "60Hz Battery Saver")
}

// Part 10: DSLR 9-Point Multi-Point Autofocus Array
enum class DslrAfPhase {
    STANDBY,
    SCANNING,
    LOCKED
}

@Immutable
data class DslrAfPoint(
    val index: Int,
    val normX: Float,
    val normY: Float,
    val isCenterCrossType: Boolean = false
)

/**
 * Classic Canon/Nikon 9-Point DSLR AF Diamond-Grid Geometry across the central rule-of-thirds zone.
 */
object DslrAfGrid {
    val POINTS: List<DslrAfPoint> = listOf(
        DslrAfPoint(0, 0.36f, 0.38f, false),
        DslrAfPoint(1, 0.50f, 0.35f, false),
        DslrAfPoint(2, 0.64f, 0.38f, false),
        DslrAfPoint(3, 0.33f, 0.50f, false),
        DslrAfPoint(4, 0.50f, 0.50f, true),
        DslrAfPoint(5, 0.67f, 0.50f, false),
        DslrAfPoint(6, 0.36f, 0.62f, false),
        DslrAfPoint(7, 0.50f, 0.65f, false),
        DslrAfPoint(8, 0.64f, 0.62f, false)
    )
}

@Immutable
data class DslrAfState(
    val enabled: Boolean = true,
    val phase: DslrAfPhase = DslrAfPhase.STANDBY,
    val trackedIndices: List<Int> = listOf(4),
    val lockedIndices: List<Int> = emptyList(),
    val lockPulseId: Long = 0L
)

enum class ColorProfile(val label: String, val lutIndex: Int) {
    APPLE_NATURAL("Apple Natural", 0),
    LEICA_VIBRANT("Leica Vibrant", 1),
    LEICA_AUTHENTIC("Leica Authentic", 2),
    RICH_CONTRAST("Rich Contrast", 3),
    CINEMATIC_TEAL("Cinematic", 4),
    LEICA_MONOCHROM("Monochrom", 5)
}

enum class BokehStyle(val label: String, val styleIndex: Int) {
    NATURAL_OPTICAL("Natural Optical", 0),
    LEICA_SWIRL("Leica Noctilux", 1),
    CREAMY_STUDIO("Creamy Studio", 2)
}

enum class PeakingColor(val label: String, val r: Float, val g: Float, val b: Float) {
    RED("Red", 1.0f, 0.16f, 0.18f),
    GOLD("Gold", 1.0f, 0.84f, 0.04f),
    CYAN("Cyan", 0.0f, 0.92f, 1.0f)
}

@Immutable
data class CustomLutItem(
    val id: String,
    val name: String,
    val filePath: String,
    val size: Int
)

@Immutable
data class AudioMicOption(
    val deviceId: Int,
    val label: String,
    val shortTag: String,
    val isExternal: Boolean
)

@Immutable
data class AudioMeterState(
    val leftDb: Float = -60f,
    val rightDb: Float = -60f,
    val leftNorm: Float = 0f,
    val rightNorm: Float = 0f,
    val peakLeftNorm: Float = 0f,
    val peakRightNorm: Float = 0f,
    val isClipping: Boolean = false
)

enum class FlashSetting(val label: String) {
    OFF("OFF"),
    AUTO("AUTO"),
    ON("ON")
}

enum class FocusStatus(val label: String) {
    IDLE("AUTO"),
    FOCUSING("FOCUSING"),
    FOCUSED("FOCUSED"),
    LOCKED("AE/AF LOCK"),
    FAILED("AF SEARCH")
}

@Immutable
data class HistogramData(
    val red: FloatArray = FloatArray(64),
    val green: FloatArray = FloatArray(64),
    val blue: FloatArray = FloatArray(64),
    val luma: FloatArray = FloatArray(64),
    val highlightClipPercent: Float = 0f,
    val shadowCrushPercent: Float = 0f
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HistogramData) return false
        return highlightClipPercent == other.highlightClipPercent &&
            shadowCrushPercent == other.shadowCrushPercent &&
            luma.contentEquals(other.luma)
    }

    override fun hashCode(): Int = luma.contentHashCode()
}

@Immutable
data class GpuPreviewConfig(
    val lutPreset: Int = 1,
    val logToRec709Assist: Boolean = false,
    val focusPeakingEnabled: Boolean = false,
    val peakingColor: PeakingColor = PeakingColor.RED,
    val peakingSensitivity: Float = 0.24f,
    val zebrasEnabled: Boolean = false,
    val zebraThreshold: Float = 0.94f,
    val histogramEnabled: Boolean = true,
    val liveLutEnabled: Boolean = true,
    val nightPreviewBoost: Float = 0f,
    val dslrAfScanEnabled: Boolean = true,
    val falseColorEnabled: Boolean = false,
    val customLutStrength: Float = 1.0f,
    val scopeMode: CinemaScopeMode = CinemaScopeMode.RGB_HISTOGRAM,
    val anamorphicFactor: Float = 1.0f,
    val dualCamLayout: DualCamLayout = DualCamLayout.OFF
)

@Immutable
data class FocusExposureState(
    val normalizedX: Float = 0.5f,
    val normalizedY: Float = 0.5f,
    val isVisible: Boolean = false,
    val isAeAfLocked: Boolean = false,
    val focusStatus: FocusStatus = FocusStatus.IDLE,
    val evIndex: Int = 0,
    val evMin: Int = -12,
    val evMax: Int = 12,
    val evStep: Float = 1f / 3f,
    val isDraggingExposure: Boolean = false,
    val liveIso: Int? = null,
    val liveExposureNs: Long? = null,
    val liveFocusDiopter: Float? = null,
    val isLowLightBoostActive: Boolean = false,
    val activePhysicalLensId: String? = null,
    val activeFocalLength35mm: Int? = null,
    val interactionId: Long = 0L
) {
    val evStops: Float
        get() = evIndex * evStep

    val evNormalized: Float
        get() = if (evMax > evMin) {
            ((evIndex - evMin).toFloat() / (evMax - evMin).toFloat()).coerceIn(0f, 1f)
        } else 0.5f
}

@Immutable
data class ProManualParams(
    val exposureMode: ExposurePriorityMode = ExposurePriorityMode.AUTO,
    val iso: Int = 200,
    val shutterSpeedNs: Long = 16_666_666L,
    val evCompensation: Int = 0,
    val whiteBalanceKelvin: Int = 5500,
    val manualWhiteBalance: Boolean = false,
    val manualFocusDistance: Float? = null
) {
    val autoExposure: Boolean
        get() = exposureMode == ExposurePriorityMode.AUTO
}

@Immutable
data class ColorGradeParams(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val saturation: Float = 0f,
    val vibrance: Float = 0f,
    val sharpness: Float = 0f,
    val vignette: Float = 0f,
    val profile: ColorProfile = ColorProfile.APPLE_NATURAL,
    val customLutId: String? = null,
    val customLutStrength: Float = 1.0f
)

@Immutable
data class TrackedPerson(
    val trackingId: Int,
    val normalizedBox: RectF,
    val isLocked: Boolean = false
)

@Immutable
data class CompositionMetrics(
    val score: Int = 0,
    val horizonRollDeg: Float = 0f,
    val hint: String = "Framing scene...",
    val isOptimal: Boolean = false
)

@Immutable
data class GalleryMediaItem(
    val uri: Uri,
    val displayName: String,
    val dateAddedSec: Long,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val isVideo: Boolean,
    val durationMs: Long = 0L
)

@Immutable
data class HardwareCapabilities(
    val hardwareLevelName: String = "Checking...",
    val activeCameraId: String = "0",
    val activeLensFocal35mm: Int = 24,
    val availableLenses: List<CameraLensOption> = emptyList(),
    val supportsMaxSensorMode: Boolean = false,
    val supportsRawDng: Boolean = false,
    val supports10BitLog: Boolean = false,
    val supports4k60Fps: Boolean = false,
    val supports1080p60Fps: Boolean = false,
    val supportsManualExposureBracket: Boolean = false,
    val supportsFocusDistanceControl: Boolean = false,
    val supportsHardwareLowLightBoost: Boolean = false,
    val supportsUltraHdrGainmap: Boolean = false,
    val supportsDualCameraPip: Boolean = false,
    val minFocusDistanceDiopters: Float = 0f,
    val isoRangeMin: Int = 50,
    val isoRangeMax: Int = 3200,
    val exposureRangeNsMin: Long = 250_000L,
    val exposureRangeNsMax: Long = 500_000_000L,
    val maxSensorWidth: Int = 4032,
    val maxSensorHeight: Int = 3024,
    val maxSensorMegapixels: Float = 12f,
    val standardSensorWidth: Int = 4032,
    val standardSensorHeight: Int = 3024,
    val standardMegapixels: Float = 12f,
    val minZoom: Float = 1.0f,
    val maxZoom: Float = 8.0f,
    val evMin: Int = -12,
    val evMax: Int = 12,
    val evStep: Float = 1f / 3f
)

@Immutable
data class CameraUiState(
    val mode: CaptureMode = CaptureMode.PHOTO,
    val outputFormat: OutputFormat = OutputFormat.JPEG,
    val colorProfile: ColorProfile = ColorProfile.LEICA_VIBRANT,
    val flash: FlashSetting = FlashSetting.OFF,
    val useMaxSensorArea: Boolean = true,
    val isFrontCamera: Boolean = false,
    val selectedLensId: String? = null,
    val zoomRatio: Float = 1.0f,
    val superResFrameCount: Int = 8,
    val hdrBracketingEnabled: Boolean = true,
    val ultraHdrEnabled: Boolean = true,
    val nightProfile: NightProfile = NightProfile.HANDHELD_12F,
    val lowLightBoostEnabled: Boolean = true,
    val portraitFStop: Float = 2.0f,
    val portraitBokehStyle: BokehStyle = BokehStyle.NATURAL_OPTICAL,
    val videoBitrateMbps: Int = 100,
    val videoDynamicRange: VideoDynamicRange = VideoDynamicRange.LOG,
    val videoResolution: VideoResolution = VideoResolution.UHD_4K,
    val videoFps: Int = 30,
    val logToRec709Assist: Boolean = true,
    val isRecordingVideo: Boolean = false,
    val recordingElapsedSec: Int = 0,
    val aiCompositionEnabled: Boolean = false,
    val composition: CompositionMetrics = CompositionMetrics(),
    val showGrid: Boolean = true,
    val volumeButtonShutterEnabled: Boolean = true,
    val showProDrawer: Boolean = false,
    val showTopToolsDrawer: Boolean = false,
    val hudStyle: HudStyle = HudStyle.LUMINA_HYBRID,
    val refreshRateMode: RefreshRateMode = RefreshRateMode.AUTO_ADAPTIVE,
    val activeRefreshRateHz: Int = 60,
    val maxRefreshRateHz: Int = 60,
    val dslrAf: DslrAfState = DslrAfState(),
    val showHistogram: Boolean = true,
    val focusPeakingEnabled: Boolean = false,
    val peakingColor: PeakingColor = PeakingColor.RED,
    val zebrasEnabled: Boolean = false,
    val falseColorEnabled: Boolean = false,
    val liveLutPreviewEnabled: Boolean = true,
    val customLuts: List<CustomLutItem> = emptyList(),
    val activeCustomLut: CustomLutItem? = null,
    val customLutStrength: Float = 1.0f,
    val availableMics: List<AudioMicOption> = emptyList(),
    val selectedMicId: Int = -1,
    val audioMeter: AudioMeterState = AudioMeterState(),
    // Part 13: Self-Timer, 4K Timelapse, Leica EXIF Film Border & C1/C2/C3 Custom Presets
    val selfTimer: SelfTimerOption = SelfTimerOption.OFF,
    val countdownRemainingSec: Int = 0,
    val countdownTotalSec: Int = 0,
    val timelapseInterval: TimelapseInterval = TimelapseInterval.ONE_SEC,
    val isRecordingTimelapse: Boolean = false,
    val timelapseElapsedSec: Int = 0,
    val timelapseFramesCaptured: Int = 0,
    val filmBorderStyle: FilmBorderStyle = FilmBorderStyle.OFF,
    val activePresetSlot: Int? = null,
    val customPresets: List<CustomPresetSummary> = emptyList(),
    // Part 14: Cinema Scopes, Anamorphic Desqueeze, 180° Shutter Angle & Hold-to-Shoot Burst
    val scopeMode: CinemaScopeMode = CinemaScopeMode.RGB_HISTOGRAM,
    val anamorphicMode: AnamorphicMode = AnamorphicMode.OFF,
    val cinemaShutterAngle: CinemaShutterAngle = CinemaShutterAngle.AUTO,
    val isBurstCapturing: Boolean = false,
    val burstCaptureCount: Int = 0,
    // Part 15: Cinema Focus Rack A->B & Long-Exposure ND Simulator
    val focusRack: FocusRackState = FocusRackState(),
    val longExposureStyle: LongExposureStyle = LongExposureStyle.SILKY_WATER,
    val longExposureFrames: LongExposureFrames = LongExposureFrames.MED_20,
    val isCapturingLongExposure: Boolean = false,
    // Part 16: Pro Audio Gain/NR, Dual-Camera PiP & Optional GPS Geo-Tagging
    val audioConfig: AudioCaptureConfig = AudioCaptureConfig(),
    val dualCamLayout: DualCamLayout = DualCamLayout.OFF,
    val isDualCamStreamActive: Boolean = false,
    val gpsGeoTagEnabled: Boolean = false,
    // Part 20: Mode Deep Customisation Toggle & In-App Update Channel + Snooze Timer
    val modeCustomization: ModeCustomizationSettings = ModeCustomizationSettings(),
    val updateChannel: UpdateChannel = UpdateChannel.STABLE,
    val updateFeedUrl: String = "",
    val availableUpdate: AppUpdateReleaseInfo? = null,
    val showUpdatePopup: Boolean = false,
    val remindAfterMinutes: Int = 15,
    val remindSnoozeUntilMs: Long = 0L,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: Float = 0f,
    // Part 17: Live Panorama Stitcher State
    val panoramaState: PanoramaCaptureState = PanoramaCaptureState(),
    // Part 18: Motion Photo toggle & Ultra HDR HEIC support
    val motionPhotoConfig: MotionPhotoConfig = MotionPhotoConfig(),
    // Part 19: Release & Settings Hardening
    val releaseHardening: ReleaseHardeningConfig = ReleaseHardeningConfig(),
    // v1.0.3 Beta: White-text Glass Themes, Liquid <-> Frosty Slider, Haptics & MORE Square Bar
    val betaUi: BetaUiStyleConfig = BetaUiStyleConfig(),
    val histogram: HistogramData = HistogramData(),
    val waveform: WaveformData = WaveformData(),
    val vectorscope: VectorscopeData = VectorscopeData(),
    val manualParams: ProManualParams = ProManualParams(),
    val focusExposure: FocusExposureState = FocusExposureState(),
    val trackedPeople: List<TrackedPerson> = emptyList(),
    val lockedPersonId: Int? = null,
    val isProcessing: Boolean = false,
    val processingTitle: String = "",
    val processingSubtitle: String = "",
    val processingProgress: Float = 0f,
    val statusToast: String? = null,
    val lastSavedUri: Uri? = null,
    val starShot: StarShotState = StarShotState(),
    val capabilities: HardwareCapabilities = HardwareCapabilities()
) {
    val logVideoEnabled: Boolean
        get() = videoDynamicRange == VideoDynamicRange.LOG

    fun toGpuPreviewConfig(): GpuPreviewConfig {
        val gpuBoost = if (mode == CaptureMode.NIGHT && lowLightBoostEnabled && !focusExposure.isLowLightBoostActive) {
            0.65f
        } else if (lowLightBoostEnabled && !focusExposure.isLowLightBoostActive && (focusExposure.liveIso ?: 0) >= 1600) {
            0.35f
        } else {
            0f
        }
        return GpuPreviewConfig(
            lutPreset = if (liveLutPreviewEnabled) colorProfile.lutIndex else 0,
            logToRec709Assist = (mode == CaptureMode.CINEMATIC_VIDEO && videoDynamicRange == VideoDynamicRange.LOG && logToRec709Assist),
            focusPeakingEnabled = focusPeakingEnabled,
            peakingColor = peakingColor,
            zebrasEnabled = zebrasEnabled,
            histogramEnabled = (scopeMode != CinemaScopeMode.OFF) || (manualParams.exposureMode == ExposurePriorityMode.SHUTTER_PRIORITY || manualParams.exposureMode == ExposurePriorityMode.ISO_PRIORITY),
            liveLutEnabled = liveLutPreviewEnabled,
            nightPreviewBoost = gpuBoost,
            dslrAfScanEnabled = dslrAf.enabled && mode != CaptureMode.CINEMATIC_VIDEO && mode != CaptureMode.TIMELAPSE,
            falseColorEnabled = falseColorEnabled,
            customLutStrength = customLutStrength,
            scopeMode = scopeMode,
            anamorphicFactor = anamorphicMode.squeezeFactor,
            dualCamLayout = if (isDualCamStreamActive) dualCamLayout else DualCamLayout.OFF
        )
    }
}


// Night Star Shot with user-set timer up to 5 minutes (300s)
enum class StarShotDuration(val seconds: Int, val label: String) {
    SEC_30(30, "30s"),
    MIN_1(60, "1m"),
    MIN_2(120, "2m"),
    MIN_3(180, "3m"),
    MIN_5(300, "5m")
}

@Immutable
data class StarShotState(
    val enabled: Boolean = false,
    val targetDurationSec: Int = 60,
    val isCapturing: Boolean = false,
    val elapsedSec: Int = 0,
    val remainingSec: Int = 0,
    val framesStacked: Int = 0,
    val starAlignEnabled: Boolean = true
)
