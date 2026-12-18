package com.luminapro.camera.model

import android.graphics.RectF
import android.net.Uri

enum class CaptureMode(val label: String) {
    PHOTO("PHOTO"),
    SUPER_RES_8K("SUPER-RES HDR"),
    PORTRAIT_8F("PORTRAIT 8F"),
    CINEMATIC_VIDEO("CINEMATIC"),
    PRO("PRO")
}

enum class OutputFormat(val label: String) {
    JPEG("JPEG"),
    HEIC("HEIC"),
    RAW_DNG("RAW")
}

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
    val interactionId: Long = 0L
) {
    val evStops: Float
        get() = evIndex * evStep

    val evNormalized: Float
        get() = if (evMax > evMin) {
            ((evIndex - evMin).toFloat() / (evMax - evMin).toFloat()).coerceIn(0f, 1f)
        } else 0.5f
}

data class ProManualParams(
    val autoExposure: Boolean = true,
    val iso: Int = 200,
    val shutterSpeedNs: Long = 16_666_666L,
    val evCompensation: Int = 0,
    val whiteBalanceKelvin: Int = 5500,
    val manualFocusDistance: Float? = null
)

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
    val profile: ColorProfile = ColorProfile.APPLE_NATURAL
)

data class TrackedPerson(
    val trackingId: Int,
    val normalizedBox: RectF,
    val isLocked: Boolean = false
)

data class CompositionMetrics(
    val score: Int = 0,
    val horizonRollDeg: Float = 0f,
    val hint: String = "Framing scene...",
    val isOptimal: Boolean = false
)

data class GalleryMediaItem(
    val uri: Uri,
    val displayName: String,
    val dateAddedSec: Long,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val isVideo: Boolean
)

data class HardwareCapabilities(
    val hardwareLevelName: String = "Checking...",
    val supportsMaxSensorMode: Boolean = false,
    val supportsRawDng: Boolean = false,
    val supports10BitLog: Boolean = false,
    val supportsManualExposureBracket: Boolean = false,
    val supportsFocusDistanceControl: Boolean = false,
    val minFocusDistanceDiopters: Float = 0f,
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

data class CameraUiState(
    val mode: CaptureMode = CaptureMode.PHOTO,
    val outputFormat: OutputFormat = OutputFormat.JPEG,
    val colorProfile: ColorProfile = ColorProfile.LEICA_VIBRANT,
    val flash: FlashSetting = FlashSetting.OFF,
    val useMaxSensorArea: Boolean = true,
    val isFrontCamera: Boolean = false,
    val zoomRatio: Float = 1.0f,
    val superResFrameCount: Int = 8,
    val hdrBracketingEnabled: Boolean = true,
    val portraitFStop: Float = 2.0f,
    val portraitBokehStyle: BokehStyle = BokehStyle.NATURAL_OPTICAL,
    val videoBitrateMbps: Int = 100,
    val logVideoEnabled: Boolean = true,
    val isRecordingVideo: Boolean = false,
    val recordingElapsedSec: Int = 0,
    val aiCompositionEnabled: Boolean = false,
    val composition: CompositionMetrics = CompositionMetrics(),
    val showGrid: Boolean = true,
    val showProDrawer: Boolean = false,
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
    val capabilities: HardwareCapabilities = HardwareCapabilities()
)
