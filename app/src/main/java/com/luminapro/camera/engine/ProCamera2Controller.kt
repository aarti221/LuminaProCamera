package com.luminapro.camera.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.media.AudioDeviceInfo
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodecInfo
import android.media.MediaRecorder
import java.util.concurrent.Executor
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.luminapro.camera.model.AudioCaptureConfig
import com.luminapro.camera.model.DslrAfGrid
import com.luminapro.camera.model.CameraLensOption
import com.luminapro.camera.model.ExposurePriorityMode
import com.luminapro.camera.model.FlashSetting
import com.luminapro.camera.model.FocusStatus
import com.luminapro.camera.model.HardwareCapabilities
import com.luminapro.camera.model.ProManualParams
import com.luminapro.camera.model.VideoDynamicRange
import com.luminapro.camera.model.VideoResolution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

data class RawCaptureBundle(
    val image: Image,
    val result: TotalCaptureResult,
    val characteristics: CameraCharacteristics,
    val exifOrientation: Int
)

data class DualRawJpegBundle(
    val rawBundle: RawCaptureBundle?,
    val jpegBitmap: Bitmap?
)

data class LiveHardwareTelemetry(
    val focusStatus: FocusStatus,
    val iso: Int?,
    val exposureTimeNs: Long?,
    val aeLocked: Boolean,
    val focusDiopter: Float? = null,
    val isLowLightBoostActive: Boolean = false,
    val activePhysicalLensId: String? = null,
    val activeFocalLength35mm: Int? = null
)

data class Portrait8FrameCaptureResult(
    val hiResFrames: List<Bitmap>,
    val depthFrames: List<Bitmap>,
    val depthDiopters: FloatArray,
    val subjectDiopter: Float,
    val usedPhysicalFocusSweep: Boolean
)

data class CapturedHdrFrame(
    val file: File,
    val rawWidth: Int,
    val rawHeight: Int,
    val sensorOrientation: Int,
    val isMirrored: Boolean,
    val targetEvOffset: Float,
    val actualIso: Int?,
    val actualExposureNs: Long?,
    val roleLabel: String
)

class ProCamera2Controller(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null

    // Part 16: Concurrent Secondary PiP Camera Device & Session
    private var pipCameraDevice: CameraDevice? = null
    private var pipCaptureSession: CameraCaptureSession? = null
    private var pipPreviewSurface: Surface? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var currentCharacteristics: CameraCharacteristics? = null
    private var currentCameraId: String = "0"
    private var currentActiveFocal35mm: Int = 24
    private val physicalFocal35mmMap = mutableMapOf<String, Int>()
    private var activeVideoFpsRange: Range<Int>? = null
    private var previewSurface: Surface? = null
    private var currentPreviewSize: Size = Size(1920, 1080)

    // Dedicated standard-res reader + optional true unbinned 50MP/64MP/108MP reader
    private var jpegReader: ImageReader? = null
    private var maxResJpegReader: ImageReader? = null
    private var activeMaxResEnabled: Boolean = false
    private var rawReader: ImageReader? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentVideoFile: File? = null

    private var currentZoomRatio: Float = 1.0f
    private var currentUseMaxSensor: Boolean = true
    private var currentLogToneCurve: Boolean = false
    private var currentLowLightBoostEnabled: Boolean = false
    private var currentManualParams: ProManualParams = ProManualParams()
    private var currentFlash: FlashSetting = FlashSetting.OFF
    private var isFront: Boolean = false

    // Part 1: Hardware AF/AE Lock & Exposure Swipe State
    private var currentAfRegion: MeteringRectangle? = null
    // Multi-point AF: keep the individual hardware metering regions instead of collapsing them into one box.
    private var currentAfRegions: Array<MeteringRectangle>? = null
    private var currentEvIndex: Int = 0
    private var isAeAfLocked: Boolean = false
    private var isSpotAfActive: Boolean = false
    private var isActivelyDraggingEv: Boolean = false
    private var pendingAeLockAfterFocus: Boolean = false
    @Volatile
    private var multiPointAfLockDeferred: CompletableDeferred<Boolean>? = null
    private var lastTelemetryDispatchMs: Long = 0L

    // Real-time metered scene exposure from repeating Camera2 preview (used for exact HDR shutter bracketing!)
    @Volatile
    private var lastMeteredIso: Int = 200
    @Volatile
    private var lastMeteredExposureNs: Long = 16_666_666L
    @Volatile
    private var lastMeteredFocusDiopter: Float = 1.2f

    private var autoReturnContinuousAfRunnable: Runnable? = null
    private var delayedAeLockRunnable: Runnable? = null

    var onLiveTelemetry: ((LiveHardwareTelemetry) -> Unit)? = null

    private val repeatingCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val aeLocked = result.get(CaptureResult.CONTROL_AE_LOCK) == true
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val focusDiopter = result.get(CaptureResult.LENS_FOCUS_DISTANCE)

            if (iso != null && iso > 0) lastMeteredIso = iso
            if (expNs != null && expNs > 0L) lastMeteredExposureNs = expNs
            if (focusDiopter != null && focusDiopter >= 0f) lastMeteredFocusDiopter = focusDiopter

            val mpDeferred = multiPointAfLockDeferred
            if (mpDeferred != null && !mpDeferred.isCompleted) {
                val mpSettled = afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                if (mpSettled) {
                    multiPointAfLockDeferred = null
                    mpDeferred.complete(afState != CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)
                }
            }

            if (pendingAeLockAfterFocus && isAeAfLocked && !isActivelyDraggingEv) {
                val settled = afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
                if (settled) {
                    pendingAeLockAfterFocus = false
                    cancelDelayedAeLock()
                    engageHardwareAeLockNow()
                }
            }

            val now = System.currentTimeMillis()
            if (now - lastTelemetryDispatchMs >= 140L) {
                lastTelemetryDispatchMs = now
                val status = when {
                    isAeAfLocked && !pendingAeLockAfterFocus -> FocusStatus.LOCKED
                    afState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN ||
                        afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> FocusStatus.FOCUSING
                    afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                        afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> FocusStatus.FOCUSED
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> FocusStatus.FAILED
                    else -> FocusStatus.IDLE
                }
                val llbActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    result.get(CaptureResult.CONTROL_LOW_LIGHT_BOOST_STATE) ==
                        CameraMetadata.CONTROL_LOW_LIGHT_BOOST_STATE_ACTIVE
                } else false

                val activePhysId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                } else null
                val activeFocal35 = activePhysId?.let { physicalFocal35mmMap[it] } ?: currentActiveFocal35mm

                onLiveTelemetry?.invoke(
                    LiveHardwareTelemetry(
                        focusStatus = status,
                        iso = iso,
                        exposureTimeNs = expNs,
                        aeLocked = aeLocked,
                        focusDiopter = focusDiopter,
                        isLowLightBoostActive = llbActive,
                        activePhysicalLensId = activePhysId ?: currentCameraId,
                        activeFocalLength35mm = activeFocal35
                    )
                )
            }
        }
    }

    fun startBackgroundThread() {
        if (bgThread == null) {
            bgThread = HandlerThread("LuminaCamera2BG").apply { start() }
            bgHandler = Handler(bgThread!!.looper)
        }
    }

    fun stopBackgroundThread() {
        cancelFocusTimers()
        bgThread?.quitSafely()
        try {
            bgThread?.join()
        } catch (_: InterruptedException) {
        }
        bgThread = null
        bgHandler = null
    }

    fun getPreviewSize(): Size = currentPreviewSize

    fun getSensorOrientation(): Int =
        currentCharacteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

    /**
     * Finds the highest-megapixel main sensor for the requested facing (back or front),
     * checking both standard and Android 12+ MAXIMUM_RESOLUTION streams.
     */
    fun selectCameraId(front: Boolean): String? {
        val targetFacing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val matchingIds = cameraManager.cameraIdList.filter { id ->
            try {
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == targetFacing
            } catch (_: Exception) {
                false
            }
        }
        if (matchingIds.isEmpty()) return cameraManager.cameraIdList.firstOrNull()

        // Prefer the main camera with the largest true sensor resolution (e.g., 50MP/64MP/108MP main lens)
        return matchingIds.maxByOrNull { id ->
            try {
                val chars = cameraManager.getCameraCharacteristics(id)
                val (maxSize, detectedMp) = getTrueSensorMegapixels(chars, useMaxSensor = true)
                val area = max(maxSize.width.toDouble() * maxSize.height.toDouble(), detectedMp.toDouble() * 1_000_000.0)
                val isPrimaryBias = if (id == matchingIds.first()) 1.03 else 1.0
                area * isPrimaryBias
            } catch (_: Exception) {
                0.0
            }
        } ?: matchingIds.first()
    }

    fun getCurrentCameraId(): String = currentCameraId

    private fun compute35mmEquivalentFocal(chars: CameraCharacteristics): Int {
        val focalMm = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()?.takeIf { it > 0.1f } ?: return 24
        val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return 24
        val diagMm = hypot(sensorSize.width.toDouble(), sensorSize.height.toDouble()).toFloat()
        if (diagMm <= 0.5f) return 24
        // 35mm full-frame diagonal is 43.2666mm
        return (focalMm * (43.2666f / diagMm)).roundToInt().coerceIn(10, 400)
    }

    /**
     * Discovers all real optical lenses (Ultrawide, Main Wide, Telephoto) for the selected facing.
     * Supports BOTH:
     *  1) Android Logical Multi-Camera devices (seamless optical handoff via CONTROL_ZOOM_RATIO)
     *  2) Devices exposing standalone physical camera IDs (switches physical Camera2 sensor directly!)
     */
    fun discoverLenses(front: Boolean): List<CameraLensOption> {
        val targetFacing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val matchingIds = cameraManager.cameraIdList.filter { id ->
            try {
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == targetFacing
            } catch (_: Exception) {
                false
            }
        }
        if (matchingIds.isEmpty()) return emptyList()

        val primaryId = selectCameraId(front) ?: matchingIds.first()
        val primaryChars = cameraManager.getCameraCharacteristics(primaryId)
        val primaryFocal35 = compute35mmEquivalentFocal(primaryChars)
        val primaryZoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            primaryChars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 8f)
        } else {
            val maxD = primaryChars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4f
            Range(1f, maxD)
        }

        val options = mutableListOf<CameraLensOption>()

        // Populate physical focal map for live active-lens telemetry
        physicalFocal35mmMap.clear()
        physicalFocal35mmMap[primaryId] = primaryFocal35

        // 1. Check logical physical sub-cameras first (for logical multi-camera phones like Pixel/Samsung/Xiaomi)
        val physSubIds = primaryChars.physicalCameraIds
        val logicalPhysicalFocals = mutableListOf<Pair<String, Int>>()
        for (pid in physSubIds) {
            try {
                val pChars = cameraManager.getCameraCharacteristics(pid)
                val eq35 = compute35mmEquivalentFocal(pChars)
                physicalFocal35mmMap[pid] = eq35
                logicalPhysicalFocals.add(pid to eq35)
            } catch (_: Exception) {
            }
        }

        // 2. Also inspect standalone camera IDs in cameraIdList (for OEMs that expose UW/Tele as separate IDs!)
        val standaloneSensors = mutableListOf<Pair<String, Int>>()
        for (cid in matchingIds) {
            try {
                val cChars = cameraManager.getCameraCharacteristics(cid)
                // Skip non-standard depth/mono-only cameras that cannot output JPEG
                val map = cChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val hasJpeg = map?.getOutputSizes(ImageFormat.JPEG)?.isNotEmpty() == true
                if (!hasJpeg) continue
                val eq35 = compute35mmEquivalentFocal(cChars)
                physicalFocal35mmMap[cid] = eq35
                standaloneSensors.add(cid to eq35)
            } catch (_: Exception) {
            }
        }

        // Helper to avoid adding duplicate zoom ratios too close to each other
        fun addUniqueOption(opt: CameraLensOption) {
            val duplicate = options.any { abs(it.zoomRatio - opt.zoomRatio) < 0.18f && it.cameraId == opt.cameraId } ||
                options.any { it.label == opt.label }
            if (!duplicate) options.add(opt)
        }

        // A) Ultrawide lens (< 20mm eq or minZoom <= 0.72)
        val standaloneUw = standaloneSensors.firstOrNull { it.first != primaryId && it.second in 10..19 }
        if (primaryZoomRange.lower <= 0.72f) {
            val uwRatio = if (primaryZoomRange.lower <= 0.56f) 0.5f else 0.6f
            val uwFocal = logicalPhysicalFocals.minByOrNull { it.second }?.second?.takeIf { it < 20 } ?: 13
            addUniqueOption(
                CameraLensOption(
                    id = "logical_${primaryId}_uw",
                    cameraId = primaryId,
                    label = if (uwRatio <= 0.55f) ".5x" else ".6x",
                    lensTag = "UW",
                    focalLength35mm = uwFocal,
                    zoomRatio = uwRatio.coerceAtLeast(primaryZoomRange.lower),
                    isPhysicalSwitch = false
                )
            )
        } else if (standaloneUw != null && !front) {
            addUniqueOption(
                CameraLensOption(
                    id = "phys_${standaloneUw.first}_uw",
                    cameraId = standaloneUw.first,
                    label = ".5x",
                    lensTag = "UW",
                    focalLength35mm = standaloneUw.second,
                    zoomRatio = 1.0f,
                    isPhysicalSwitch = true
                )
            )
        }

        // B) Primary Main Wide Lens (1x)
        addUniqueOption(
            CameraLensOption(
                id = "main_$primaryId",
                cameraId = primaryId,
                label = "1x",
                lensTag = if (front) "SELFIE" else "MAIN",
                focalLength35mm = primaryFocal35,
                zoomRatio = 1.0f,
                isPhysicalSwitch = true
            )
        )

        // C) 2x In-Sensor / Optical Portrait Crop (standard across iPhone 15/16 Pro & Xiaomi 14/15)
        if (!front && primaryZoomRange.upper >= 2.0f) {
            addUniqueOption(
                CameraLensOption(
                    id = "logical_${primaryId}_2x",
                    cameraId = primaryId,
                    label = "2x",
                    lensTag = "2X",
                    focalLength35mm = primaryFocal35 * 2,
                    zoomRatio = 2.0f,
                    isPhysicalSwitch = false
                )
            )
        }

        // D) Physical Telephoto Sensors (Standalone OR Logical Multi-Camera Telephoto)
        if (!front) {
            val standaloneTeles = standaloneSensors
                .filter { it.first != primaryId && it.second >= (primaryFocal35 * 1.9f).toInt() }
                .sortedBy { it.second }

            if (standaloneTeles.isNotEmpty()) {
                for ((teleId, teleFocal) in standaloneTeles.take(2)) {
                    val ratioInt = (teleFocal.toFloat() / primaryFocal35.toFloat().coerceAtLeast(18f)).roundToInt().coerceIn(2, 10)
                    addUniqueOption(
                        CameraLensOption(
                            id = "phys_${teleId}_${ratioInt}x",
                            cameraId = teleId,
                            label = "${ratioInt}x",
                            lensTag = "TELE",
                            focalLength35mm = teleFocal,
                            zoomRatio = 1.0f,
                            isPhysicalSwitch = true
                        )
                    )
                }
            } else {
                // Check logical physical telephoto sub-lenses or add optical zoom presets up to maxZoom
                val logicalTele = logicalPhysicalFocals
                    .filter { it.second >= (primaryFocal35 * 2.2f).toInt() }
                    .sortedBy { it.second }

                for ((_, teleFocal) in logicalTele.take(2)) {
                    val ratioFloat = (teleFocal.toFloat() / primaryFocal35.toFloat().coerceAtLeast(18f))
                    val ratioInt = ratioFloat.roundToInt().coerceIn(3, 10)
                    if (ratioInt.toFloat() <= primaryZoomRange.upper) {
                        addUniqueOption(
                            CameraLensOption(
                                id = "logical_${primaryId}_${ratioInt}x",
                                cameraId = primaryId,
                                label = "${ratioInt}x",
                                lensTag = "TELE",
                                focalLength35mm = teleFocal,
                                zoomRatio = ratioInt.toFloat(),
                                isPhysicalSwitch = false
                            )
                        )
                    }
                }
                if (options.none { it.zoomRatio >= 3.0f } && primaryZoomRange.upper >= 3.0f) {
                    addUniqueOption(
                        CameraLensOption(
                            id = "logical_${primaryId}_3x",
                            cameraId = primaryId,
                            label = "3x",
                            lensTag = "TELE",
                            focalLength35mm = primaryFocal35 * 3,
                            zoomRatio = 3.0f,
                            isPhysicalSwitch = false
                        )
                    )
                }
                if (options.none { it.zoomRatio >= 5.0f } && primaryZoomRange.upper >= 5.0f) {
                    addUniqueOption(
                        CameraLensOption(
                            id = "logical_${primaryId}_5x",
                            cameraId = primaryId,
                            label = "5x",
                            lensTag = "TELE",
                            focalLength35mm = primaryFocal35 * 5,
                            zoomRatio = 5.0f,
                            isPhysicalSwitch = false
                        )
                    )
                }
            }
        }

        return options.sortedBy { it.focalLength35mm }
    }

    private fun supportsVideoFps(chars: CameraCharacteristics, width: Int, height: Int, targetFps: Int): Boolean {
        val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return (targetFps <= 30)
        val hasFpsRange = fpsRanges.any { it.upper >= targetFps }
        if (!hasFpsRange) return false

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return (targetFps <= 30)
        val videoSizes = map.getOutputSizes(MediaRecorder::class.java) ?: return false
        val exactSize = videoSizes.firstOrNull { it.width == width && it.height == height } ?: return false
        val minDurationNs = map.getOutputMinFrameDuration(MediaRecorder::class.java, exactSize)
        if (minDurationNs <= 0L) return true
        val maxSupportedFps = 1_000_000_000.0 / minDurationNs.toDouble()
        return maxSupportedFps >= (targetFps - 2.0)
    }

    fun inspectCapabilities(front: Boolean, explicitCameraId: String? = null): HardwareCapabilities {
        val id = explicitCameraId ?: selectCameraId(front) ?: return HardwareCapabilities()
        val chars = cameraManager.getCameraCharacteristics(id)
        val hwLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
        val levelName = when (hwLevel) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3 (Pro RAW+YUV)"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL (Pro Control)"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            else -> "LEGACY"
        }

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val supportsRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val supportsManualSensor = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
            expRange != null && isoRange != null

        val supportsUltraHiResCap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)
        } else false

        val supports10Bit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val profiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
            profiles?.supportedProfiles?.contains(DynamicRangeProfiles.HLG10) == true
        } else false

        val (stdSize, stdMp) = getTrueSensorMegapixels(chars, useMaxSensor = false)
        val (maxSize, maxMp) = getTrueSensorMegapixels(chars, useMaxSensor = true)
        val hasDistinctMaxRes = supportsUltraHiResCap &&
            (maxSize.width.toLong() * maxSize.height.toLong() > stdSize.width.toLong() * stdSize.height.toLong())

        val zoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 8f)
        } else {
            val maxDigital = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4f
            Range(1f, maxDigital)
        }

        val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-12, 12)
        val evStepRational = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
        val evStep = evStepRational?.toFloat()?.takeIf { it > 0f } ?: (1f / 3f)

        val minFocusDiopters = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val supportsFocusControl = minFocusDiopters > 0.2f

        val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: intArrayOf()
        val supportsHwLowLightBoost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            aeModes.contains(CameraMetadata.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY)
        } else false
        val supportsUltraHdr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        val lenses = discoverLenses(front)
        val activeFocal35 = compute35mmEquivalentFocal(chars)

        return HardwareCapabilities(
            hardwareLevelName = levelName,
            activeCameraId = id,
            activeLensFocal35mm = activeFocal35,
            availableLenses = lenses,
            supportsMaxSensorMode = hasDistinctMaxRes || maxMp >= 24f,
            supportsRawDng = supportsRaw,
            supports10BitLog = supports10Bit,
            supports4k60Fps = supportsVideoFps(chars, 3840, 2160, 60),
            supports1080p60Fps = supportsVideoFps(chars, 1920, 1080, 60),
            supportsManualExposureBracket = supportsManualSensor,
            supportsFocusDistanceControl = supportsFocusControl,
            supportsHardwareLowLightBoost = supportsHwLowLightBoost,
            supportsUltraHdrGainmap = supportsUltraHdr,
            supportsDualCameraPip = findConcurrentPartnerCameraId(id) != null,
            minFocusDistanceDiopters = minFocusDiopters,
            isoRangeMin = isoRange?.lower ?: 50,
            isoRangeMax = isoRange?.upper ?: 3200,
            exposureRangeNsMin = expRange?.lower ?: 250_000L,
            exposureRangeNsMax = expRange?.upper ?: 500_000_000L,
            maxSensorWidth = maxSize.width,
            maxSensorHeight = maxSize.height,
            maxSensorMegapixels = maxMp,
            standardSensorWidth = stdSize.width,
            standardSensorHeight = stdSize.height,
            standardMegapixels = stdMp,
            minZoom = zoomRange.lower,
            maxZoom = zoomRange.upper,
            evMin = evRange.lower,
            evMax = evRange.upper,
            evStep = evStep
        )
    }

    @SuppressLint("MissingPermission")
    fun openCamera(
        surfaceTexture: SurfaceTexture,
        front: Boolean,
        useMaxSensor: Boolean,
        explicitCameraId: String? = null,
        initialZoomRatio: Float = 1.0f,
        onReady: (HardwareCapabilities, Size, Int) -> Unit,
        onError: (String) -> Unit
    ) {
        closeCamera()
        startBackgroundThread()
        isFront = front
        currentUseMaxSensor = useMaxSensor
        currentZoomRatio = initialZoomRatio
        resetFocusLockStateInternal()

        val camId = explicitCameraId ?: selectCameraId(front)
        if (camId == null) {
            onError("No camera sensor detected")
            return
        }
        currentCameraId = camId
        val chars = cameraManager.getCameraCharacteristics(camId)
        currentCharacteristics = chars
        currentActiveFocal35mm = compute35mmEquivalentFocal(chars)

        val previewSize = choosePreviewSize(chars)
        currentPreviewSize = previewSize
        surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
        previewSurface = Surface(surfaceTexture)

        val stdStillSize = getLargestJpegSize(chars, useMaxSensor = false)
        jpegReader = ImageReader.newInstance(stdStillSize.width, stdStillSize.height, ImageFormat.JPEG, 4)

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        activeMaxResEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            useMaxSensor &&
            caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)
        ) {
            val maxStillSize = getLargestJpegSize(chars, useMaxSensor = true)
            if (maxStillSize.width.toLong() * maxStillSize.height.toLong() >
                stdStillSize.width.toLong() * stdStillSize.height.toLong()
            ) {
                maxResJpegReader = ImageReader.newInstance(
                    maxStillSize.width,
                    maxStillSize.height,
                    ImageFormat.JPEG,
                    3
                )
                activeMaxResEnabled = true
            }
        }

        if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) {
            val rawSize = getLargestRawSize(chars, useMaxSensor = false)
            if (rawSize != null) {
                rawReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
            }
        }

        try {
            cameraManager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    createPreviewSession(includeMaxResReader = activeMaxResEnabled, onError = onError)
                    val sensorOri = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                    onReady(inspectCapabilities(front, camId), previewSize, sensorOri)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    cameraDevice = null
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    cameraDevice = null
                    onError("Camera2 hardware error ($error)")
                }
            }, bgHandler)
        } catch (e: Exception) {
            onError(e.message ?: "Failed to open camera")
        }
    }

    @Suppress("DEPRECATION")
    private fun createPreviewSession(includeMaxResReader: Boolean, onError: (String) -> Unit) {
        val device = cameraDevice ?: return
        val pSurface = previewSurface ?: return
        val jSurface = jpegReader?.surface ?: return

        val surfaces = mutableListOf(pSurface, jSurface)
        if (includeMaxResReader) {
            maxResJpegReader?.surface?.let { surfaces.add(it) }
        }
        rawReader?.surface?.let { surfaces.add(it) }

        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pSurface)
            }
            previewBuilder = builder
            applyActiveControlsToBuilder(builder, isVideo = false)

            device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice == null) return
                    captureSession = session
                    try {
                        session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, bgHandler)
                    } catch (e: Exception) {
                        onError("Preview start failed: ${e.message}")
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    // Some OEM HALs disallow preview + maxRes + RAW simultaneously;
                    // gracefully retry without RAW or without maxRes so camera ALWAYS opens!
                    if (includeMaxResReader && rawReader != null) {
                        rawReader?.close()
                        rawReader = null
                        createPreviewSession(includeMaxResReader = true, onError = onError)
                    } else if (includeMaxResReader) {
                        activeMaxResEnabled = false
                        maxResJpegReader?.close()
                        maxResJpegReader = null
                        createPreviewSession(includeMaxResReader = false, onError = onError)
                    } else {
                        onError("Camera2 session configuration failed")
                    }
                }
            }, bgHandler)
        } catch (e: Exception) {
            onError("Create session error: ${e.message}")
        }
    }

    // =========================================================================
    // PART 1: HARDWARE TAP-TO-FOCUS, TAP-HOLD AE/AF LOCK & SWIPE EXPOSURE
    // =========================================================================

    private fun mapNormalizedPointToSensorRect(nx: Float, ny: Float, boxFraction: Float = 0.16f): MeteringRectangle? {
        val chars = currentCharacteristics ?: return null
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val clampedX = nx.coerceIn(0.02f, 0.98f)
        val clampedY = ny.coerceIn(0.02f, 0.98f)

        val ux = if (isFront) 1f - clampedX else clampedX
        val uy = clampedY

        val sensorNormX: Float
        val sensorNormY: Float
        when (sensorOrientation) {
            90 -> {
                sensorNormX = uy
                sensorNormY = 1f - ux
            }
            270 -> {
                sensorNormX = 1f - uy
                sensorNormY = ux
            }
            180 -> {
                sensorNormX = 1f - ux
                sensorNormY = 1f - uy
            }
            else -> {
                sensorNormX = ux
                sensorNormY = uy
            }
        }

        val cx = (sensorNormX * activeArray.width()).toInt()
        val cy = (sensorNormY * activeArray.height()).toInt()
        val halfW = ((activeArray.width() * boxFraction) / 2f).toInt().coerceAtLeast(32)
        val halfH = ((activeArray.height() * boxFraction) / 2f).toInt().coerceAtLeast(32)

        val left = (cx - halfW).coerceIn(0, activeArray.width() - 2)
        val top = (cy - halfH).coerceIn(0, activeArray.height() - 2)
        val right = (cx + halfW).coerceIn(left + 1, activeArray.width())
        val bottom = (cy + halfH).coerceIn(top + 1, activeArray.height())

        return MeteringRectangle(Rect(left, top, right, bottom), MeteringRectangle.METERING_WEIGHT_MAX)
    }

    fun triggerTapToFocus(nx: Float, ny: Float, resetEv: Boolean = true) {
        val handler = bgHandler ?: return
        handler.post {
            val session = captureSession ?: return@post
            val builder = previewBuilder ?: return@post
            val region = mapNormalizedPointToSensorRect(nx, ny, boxFraction = 0.16f) ?: return@post

            cancelFocusTimers()
            isAeAfLocked = false
            pendingAeLockAfterFocus = false
            isSpotAfActive = true
            isActivelyDraggingEv = false
            currentAfRegion = region
            if (resetEv) {
                currentEvIndex = 0
                currentManualParams = currentManualParams.copy(evCompensation = 0, manualFocusDistance = null)
            } else {
                currentManualParams = currentManualParams.copy(manualFocusDistance = null)
            }

            try {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                session.capture(builder.build(), null, handler)

                applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)

                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                if (currentManualParams.autoExposure) {
                    builder.set(
                        CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                        CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START
                    )
                }
                session.capture(builder.build(), repeatingCaptureCallback, handler)

                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                builder.set(
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
                )

                scheduleReturnToContinuousAf(5500L)
            } catch (_: Exception) {
            }
        }
    }


    /**
     * Part 10: DSLR 9-Point Multi-Point Hardware AF Lock.
     * Targets Camera2's CONTROL_AF_REGIONS & CONTROL_AE_REGIONS onto the exact union box
     * of the winning DSLR AF points and awaits hardware AF confirmation (bounded by timeoutMs).
     */
    suspend fun triggerMultiPointAfAndAwaitLock(
        subjectUnionNormBox: RectF,
        timeoutMs: Long = 260L
    ): Boolean {
        val handler = bgHandler ?: return true
        val session = captureSession ?: return true
        val builder = previewBuilder ?: return true

        val boxFraction = max(subjectUnionNormBox.width(), subjectUnionNormBox.height()).coerceIn(0.14f, 0.36f)
        val chars = currentCharacteristics ?: return true
        val maxAfRegions = (chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0).coerceAtMost(9)
        val maxAeRegions = (chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0).coerceAtMost(9)

        // Build the real 9-point AF array. Camera2 may expose fewer than 9 hardware
        // regions, so gracefully use the maximum the device actually supports.
        val pointRegions = DslrAfGrid.POINTS.mapNotNull { point ->
            mapNormalizedPointToSensorRect(point.normX, point.normY, boxFraction = 0.075f)
        }
        val afRegions = if (maxAfRegions > 1) {
            pointRegions.take(maxAfRegions).toTypedArray()
        } else {
            val center = mapNormalizedPointToSensorRect(
                subjectUnionNormBox.centerX(), subjectUnionNormBox.centerY(),
                boxFraction = boxFraction
            ) ?: return true
            arrayOf(center)
        }

        // Keep AE centered on the detected subject union; AE and AF don't need identical regions.
        val aeRegion = mapNormalizedPointToSensorRect(
            subjectUnionNormBox.centerX(),
            subjectUnionNormBox.centerY(),
            boxFraction = boxFraction
        ) ?: return true

        val lockDeferred = CompletableDeferred<Boolean>()
        multiPointAfLockDeferred = lockDeferred

        handler.post {
            cancelFocusTimers()
            isSpotAfActive = true
            currentAfRegion = afRegions.firstOrNull()
            currentAfRegions = afRegions
            try {
                applyActiveControlsToBuilder(builder, isVideo = false)
                if (maxAfRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, afRegions)
                }
                if (maxAeRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(aeRegion))
                }
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)

                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                session.capture(builder.build(), repeatingCaptureCallback, handler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                scheduleReturnToContinuousAf(3200L)
            } catch (_: Exception) {
                multiPointAfLockDeferred = null
                lockDeferred.complete(true)
            }
        }

        val locked = withTimeoutOrNull(timeoutMs.coerceAtLeast(1000L)) { lockDeferred.await() }
        if (multiPointAfLockDeferred === lockDeferred) {
            multiPointAfLockDeferred = null
        }
        return locked ?: true
    }

    fun triggerAeAfLock(nx: Float, ny: Float) {
        val handler = bgHandler ?: return
        handler.post {
            val session = captureSession ?: return@post
            val builder = previewBuilder ?: return@post
            val region = mapNormalizedPointToSensorRect(nx, ny, boxFraction = 0.16f) ?: return@post

            cancelFocusTimers()
            isAeAfLocked = true
            isSpotAfActive = true
            pendingAeLockAfterFocus = true
            isActivelyDraggingEv = false
            currentAfRegion = region
            currentManualParams = currentManualParams.copy(manualFocusDistance = null)

            try {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                session.capture(builder.build(), null, handler)

                applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)

                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                session.capture(builder.build(), repeatingCaptureCallback, handler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)

                delayedAeLockRunnable = Runnable {
                    if (isAeAfLocked && !isActivelyDraggingEv) {
                        pendingAeLockAfterFocus = false
                        engageHardwareAeLockNow()
                    }
                }
                handler.postDelayed(delayedAeLockRunnable!!, 450L)
            } catch (_: Exception) {
            }
        }
    }

    private fun engageHardwareAeLockNow() {
        val handler = bgHandler ?: return
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        try {
            applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
        } catch (_: Exception) {
        }
    }

    fun unlockAeAfLock() {
        val handler = bgHandler ?: return
        handler.post {
            val session = captureSession ?: return@post
            val builder = previewBuilder ?: return@post

            cancelFocusTimers()
            resetFocusLockStateInternal()
            currentManualParams = currentManualParams.copy(evCompensation = 0)

            try {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                session.capture(builder.build(), null, handler)

                applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
            } catch (_: Exception) {
            }
        }
    }

    fun setExposureCompensationFromSwipe(evIndex: Int, isActivelyDragging: Boolean) {
        val handler = bgHandler ?: return
        handler.post {
            val chars = currentCharacteristics ?: return@post
            val session = captureSession ?: return@post
            val builder = previewBuilder ?: return@post

            val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-12, 12)
            val clamped = evIndex.coerceIn(evRange.lower, evRange.upper)

            currentEvIndex = clamped
            currentManualParams = currentManualParams.copy(exposureMode = ExposurePriorityMode.AUTO, evCompensation = clamped)
            isActivelyDraggingEv = isActivelyDragging
            cancelDelayedAeLock()

            if (!isAeAfLocked && isSpotAfActive) {
                cancelAutoReturnAf()
                if (!isActivelyDragging) {
                    scheduleReturnToContinuousAf(5500L)
                }
            }

            try {
                applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
                if (isActivelyDragging) {
                    builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                } else if (isAeAfLocked) {
                    builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                    delayedAeLockRunnable = Runnable {
                        if (isAeAfLocked && !isActivelyDraggingEv) {
                            engageHardwareAeLockNow()
                        }
                    }
                    handler.postDelayed(delayedAeLockRunnable!!, 350L)
                }
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
            } catch (_: Exception) {
            }
        }
    }

    private fun scheduleReturnToContinuousAf(delayMs: Long) {
        val handler = bgHandler ?: return
        cancelAutoReturnAf()
        autoReturnContinuousAfRunnable = Runnable {
            if (!isAeAfLocked && !isActivelyDraggingEv && isSpotAfActive) {
                isSpotAfActive = false
                val session = captureSession ?: return@Runnable
                val builder = previewBuilder ?: return@Runnable
                try {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                    session.capture(builder.build(), null, handler)
                    applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                    session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
                } catch (_: Exception) {
                }
            }
        }
        handler.postDelayed(autoReturnContinuousAfRunnable!!, delayMs)
    }

    private fun cancelAutoReturnAf() {
        autoReturnContinuousAfRunnable?.let { bgHandler?.removeCallbacks(it) }
        autoReturnContinuousAfRunnable = null
    }

    private fun cancelDelayedAeLock() {
        delayedAeLockRunnable?.let { bgHandler?.removeCallbacks(it) }
        delayedAeLockRunnable = null
    }

    private fun cancelFocusTimers() {
        cancelAutoReturnAf()
        cancelDelayedAeLock()
    }

    private fun resetFocusLockStateInternal() {
        currentAfRegion = null
        currentAfRegions = null
        currentEvIndex = 0
        isAeAfLocked = false
        isSpotAfActive = false
        isActivelyDraggingEv = false
        pendingAeLockAfterFocus = false
    }

    fun updateControls(
        zoomRatio: Float = currentZoomRatio,
        manualParams: ProManualParams = currentManualParams,
        flash: FlashSetting = currentFlash,
        logToneCurve: Boolean = currentLogToneCurve,
        lowLightBoostEnabled: Boolean = currentLowLightBoostEnabled
    ) {
        currentZoomRatio = zoomRatio
        currentManualParams = manualParams
        currentEvIndex = manualParams.evCompensation
        currentFlash = flash
        currentLogToneCurve = logToneCurve
        currentLowLightBoostEnabled = lowLightBoostEnabled

        val builder = previewBuilder ?: return
        val session = captureSession ?: return
        applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
        try {
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, bgHandler)
        } catch (_: Exception) {
        }
    }


    // =========================================================================
    // PART 6: HYBRID PRO EXPOSURE (SHUTTER-PRIORITY S & ISO-PRIORITY ISO)
    // Closed-loop hardware metering using live GPU FBO luminance so you can lock
    // ONLY Shutter Speed (while ISO adapts) or ONLY ISO (while Shutter adapts)!
    // =========================================================================
    fun stepHybridAutoExposure(
        measuredMeanLuma01: Float,
        evBiasStops: Float,
        onAdjusted: (newIso: Int, newShutterNs: Long) -> Unit
    ) {
        val mode = currentManualParams.exposureMode
        if (mode != ExposurePriorityMode.SHUTTER_PRIORITY && mode != ExposurePriorityMode.ISO_PRIORITY) return

        val chars = currentCharacteristics ?: return
        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return
        val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return

        // Target midtone luminance shifted smoothly by user's EV compensation
        val targetLuma = (0.44f * 2.0.pow((evBiasStops * 0.42).toDouble()).toFloat()).coerceIn(0.14f, 0.78f)
        val safeLuma = measuredMeanLuma01.coerceIn(0.03f, 0.98f)
        val errorRatio = targetLuma / safeLuma

        // Deadband (±6%) prevents visible hunting/oscillation
        if (abs(errorRatio - 1.0f) < 0.06f) return

        // Smooth proportional damping step
        val dampedFactor = 1.0 + ((errorRatio.toDouble().coerceIn(0.55, 1.85) - 1.0) * 0.44)

        var newIso = currentManualParams.iso
        var newShutterNs = currentManualParams.shutterSpeedNs

        if (mode == ExposurePriorityMode.SHUTTER_PRIORITY) {
            // Keep Shutter Speed strictly locked; adjust hardware ISO smoothly
            newIso = (newIso.toDouble() * dampedFactor).roundToInt()
                .coerceIn(isoRange.lower, minOf(isoRange.upper, 6400))
        } else {
            // Keep ISO strictly locked; adjust hardware Shutter Speed smoothly (up to 1/4s handheld ceiling)
            val maxSafeExp = minOf(expRange.upper, 250_000_000L)
            newShutterNs = (newShutterNs.toDouble() * dampedFactor).toLong()
                .coerceIn(expRange.lower, maxSafeExp)
        }

        if (newIso == currentManualParams.iso && newShutterNs == currentManualParams.shutterSpeedNs) return

        currentManualParams = currentManualParams.copy(iso = newIso, shutterSpeedNs = newShutterNs)
        onAdjusted(newIso, newShutterNs)

        val handler = bgHandler ?: return
        handler.post {
            val builder = previewBuilder ?: return@post
            val session = captureSession ?: return@post
            applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
            try {
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Part 15: Low-latency 60Hz manual focus pull for Cinema Focus Rack A -> B transitions.
     * Drives CONTROL_AF_MODE_OFF + LENS_FOCUS_DISTANCE directly on the active repeating session
     * (works live while recording 4K video!).
     */
    fun setManualFocusDistanceFast(diopter: Float) {
        val chars = currentCharacteristics ?: return
        val maxD = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: return
        if (maxD <= 0.1f) return
        val clamped = diopter.coerceIn(0f, maxD)
        currentManualParams = currentManualParams.copy(manualFocusDistance = clamped)

        val handler = bgHandler ?: return
        handler.post {
            val builder = previewBuilder ?: return@post
            val session = captureSession ?: return@post
            try {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, clamped)
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
            } catch (_: Exception) {
            }
        }
    }

    fun updatePersonFocusLock(normalizedBox: RectF?) {
        val handler = bgHandler ?: return
        handler.post {
            currentAfRegion = if (normalizedBox != null) {
                mapNormalizedPointToSensorRect(
                    normalizedBox.centerX(),
                    normalizedBox.centerY(),
                    boxFraction = max(normalizedBox.width(), normalizedBox.height()).coerceIn(0.14f, 0.35f)
                )
            } else {
                null
            }

            val builder = previewBuilder ?: return@post
            val session = captureSession ?: return@post
            applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
            try {
                session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
            } catch (_: Exception) {
            }
        }
    }

    private fun applyActiveControlsToBuilder(builder: CaptureRequest.Builder, isVideo: Boolean) {
        val chars = currentCharacteristics ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            val clamped = if (range != null) currentZoomRatio.coerceIn(range.lower, range.upper) else 1f
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped)
        } else {
            val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            if (active != null && currentZoomRatio > 1f) {
                val cropW = (active.width() / currentZoomRatio).toInt()
                val cropH = (active.height() / currentZoomRatio).toInt()
                val cx = active.centerX()
                val cy = active.centerY()
                builder.set(
                    CaptureRequest.SCALER_CROP_REGION,
                    Rect(cx - cropW / 2, cy - cropH / 2, cx + cropW / 2, cy + cropH / 2)
                )
            }
        }

        val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

        if (currentManualParams.manualFocusDistance != null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, currentManualParams.manualFocusDistance)
        } else if (isAeAfLocked || isSpotAfActive) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        } else {
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (isVideo) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }

        val region = currentAfRegion
        val regions = currentAfRegions
        if (regions != null && regions.isNotEmpty()) {
            if (maxAf > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, regions.take(maxAf).toTypedArray())
            if (maxAe > 0 && region != null) builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
        } else if (region != null) {
            if (maxAf > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            if (maxAe > 0) builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
        } else if (activeArray != null) {
            val defaultReset = MeteringRectangle(0, 0, 0, 0, MeteringRectangle.METERING_WEIGHT_DONT_CARE)
            if (maxAf > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(defaultReset))
            if (maxAe > 0) builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(defaultReset))
        }

        if (currentManualParams.autoExposure) {
            val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: intArrayOf()
            val canUseHwLlb = currentLowLightBoostEnabled &&
                !isVideo &&
                currentFlash == FlashSetting.OFF &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                aeModes.contains(CameraMetadata.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY)

            val aeMode = if (canUseHwLlb && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                CameraMetadata.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY
            } else {
                when (currentFlash) {
                    FlashSetting.OFF -> CameraMetadata.CONTROL_AE_MODE_ON
                    FlashSetting.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                    FlashSetting.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                }
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            if (evRange != null) {
                builder.set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    currentEvIndex.coerceIn(evRange.lower, evRange.upper)
                )
            }
            val shouldLockAe = isAeAfLocked && !pendingAeLockAfterFocus && !isActivelyDraggingEv
            builder.set(CaptureRequest.CONTROL_AE_LOCK, shouldLockAe)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val iso = isoRange?.let { currentManualParams.iso.coerceIn(it.lower, it.upper) }
                ?: currentManualParams.iso
            val exp = expRange?.let { currentManualParams.shutterSpeedNs.coerceIn(it.lower, it.upper) }
                ?: currentManualParams.shutterSpeedNs
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
        }

        val useManualWb = currentManualParams.manualWhiteBalance ||
            currentManualParams.exposureMode == ExposurePriorityMode.MANUAL
        if (useManualWb) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_GAINS,
                kelvinToRggbGains(currentManualParams.whiteBalanceKelvin)
            )
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }

        // Apply target FPS range during 4K60 / 1080p60 video recording
        if (isVideo && activeVideoFpsRange != null) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activeVideoFpsRange!!)
        }

        // Hardware Optical Image Stabilization (OIS) + Video Electronic Stabilization (EIS)
        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()
        val hasOis = oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
        val eisModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
        val hasPreviewEis = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            eisModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)
        val hasStandardEis = eisModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)

        if (isVideo) {
            if (hasPreviewEis && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                )
            } else if (hasStandardEis) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
            }
            if (hasOis) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }
        } else {
            if (hasOis) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }
            if (hasStandardEis || hasPreviewEis) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                )
            }
        }

        if (currentLogToneCurve) {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
            builder.set(CaptureRequest.TONEMAP_CURVE, buildCinematicLogCurve())
        } else {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)
        }
    }

    // =========================================================================
    // PART 2: TRUE FULL-SENSOR (50MP/64MP/108MP) MULTI-EXPOSURE HDR BURST CAPTURE
    // Streams raw full-sensor JPEGs directly to temp files -> ZERO Java Heap OOM!
    // =========================================================================

    private fun buildHdrBracketSchedule(frameCount: Int, hdrEnabled: Boolean): List<Pair<Float, String>> {
        if (!hdrEnabled) {
            return List(frameCount) { idx ->
                0.0f to if (idx == 0) "Anchor 0 EV" else "Detail 0 EV"
            }
        }
        return when {
            frameCount <= 8 -> listOf(
                0.0f to "Anchor (0.0 EV)",
                -2.0f to "Highlight Rescue (-2.0 EV)",
                +2.0f to "Shadow Rescue (+2.0 EV)",
                -1.0f to "Sky/Mid-High (-1.0 EV)",
                +1.0f to "Shadow Detail (+1.0 EV)",
                0.0f to "Super-Res Detail (0.0 EV)",
                -0.5f to "Crisp Highlights (-0.5 EV)",
                +0.5f to "Clean Shadows (+0.5 EV)"
            ).take(frameCount)
            frameCount <= 12 -> listOf(
                0.0f to "Anchor (0.0 EV)",
                -2.0f to "Highlight Rescue (-2.0 EV)",
                +2.0f to "Shadow Rescue (+2.0 EV)",
                -1.3f to "Highlight Blend (-1.3 EV)",
                +1.3f to "Shadow Blend (+1.3 EV)",
                -0.7f to "Mid-High (-0.7 EV)",
                +0.7f to "Mid-Shadow (+0.7 EV)",
                0.0f to "Super-Res Detail (0.0 EV)",
                -1.7f to "Deep Highlight (-1.7 EV)",
                +1.7f to "Deep Shadow (+1.7 EV)",
                -0.3f to "Fine Detail (-0.3 EV)",
                +0.3f to "Fine Detail (+0.3 EV)"
            ).take(frameCount)
            else -> {
                val pattern = listOf(
                    0.0f to "Anchor (0.0 EV)",
                    -2.0f to "Highlight Rescue (-2.0 EV)",
                    +2.0f to "Shadow Rescue (+2.0 EV)",
                    -1.3f to "Highlight Blend (-1.3 EV)",
                    +1.3f to "Shadow Blend (+1.3 EV)",
                    -0.7f to "Mid-High (-0.7 EV)",
                    +0.7f to "Mid-Shadow (+0.7 EV)",
                    0.0f to "Super-Res Detail (0.0 EV)",
                    -1.7f to "Deep Highlight (-1.7 EV)",
                    +1.7f to "Deep Shadow (+1.7 EV)"
                )
                List(frameCount) { i -> pattern[i % pattern.size] }
            }
        }
    }

    suspend fun captureFullSensorHdrBracketBurst(
        frameCount: Int,
        hdrBracketingEnabled: Boolean,
        burstTempDir: File,
        onFrameProgress: (index: Int, total: Int, roleLabel: String, width: Int, height: Int, iso: Int?, expNs: Long?) -> Unit
    ): List<CapturedHdrFrame> {
        val device = cameraDevice ?: return emptyList()
        val session = captureSession ?: return emptyList()
        val chars = currentCharacteristics ?: return emptyList()
        val handler = bgHandler ?: return emptyList()

        if (!burstTempDir.exists()) burstTempDir.mkdirs()

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val supportsManualSensor = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-12, 12)
        val evStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()?.takeIf { it > 0f } ?: (1f / 3f)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        // Use true unbinned 50MP/64MP/108MP reader whenever available and MAX MP is enabled!
        var useMaxResReader = activeMaxResEnabled && currentUseMaxSensor && maxResJpegReader != null
        val schedule = buildHdrBracketSchedule(frameCount, hdrBracketingEnabled)
        val results = mutableListOf<CapturedHdrFrame>()

        // Snapshot current scene metered ISO & Shutter as our 0.0 EV anchor
        val baseIso = lastMeteredIso.coerceAtLeast(50)
        val baseExpNs = lastMeteredExposureNs.coerceAtLeast(100_000L)
        val savedEvIndex = currentEvIndex

        try {
            for (i in schedule.indices) {
                val (evOffset, roleLabel) = schedule[i]
                val activeReader = if (useMaxResReader && maxResJpegReader != null) {
                    maxResJpegReader!!
                } else {
                    jpegReader ?: break
                }

                // If device lacks manual sensor control, converge AE compensation on preview first
                val useManualBracket = hdrBracketingEnabled && supportsManualSensor && isoRange != null && expRange != null
                if (hdrBracketingEnabled && !useManualBracket && previewBuilder != null) {
                    val targetEvIdx = (savedEvIndex + (evOffset / evStep).roundToInt())
                        .coerceIn(evRange.lower, evRange.upper)
                    try {
                        previewBuilder!!.set(CaptureRequest.CONTROL_AE_LOCK, false)
                        previewBuilder!!.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, targetEvIdx)
                        session.setRepeatingRequest(previewBuilder!!.build(), repeatingCaptureCallback, handler)
                        delay(230L)
                    } catch (_: Exception) {
                    }
                }

                val outFile = File(burstTempDir, String.format("hdr_frame_%02d.jpg", i))
                val imageSavedDeferred = CompletableDeferred<Pair<Int, Int>?>()
                val captureResultDeferred = CompletableDeferred<TotalCaptureResult?>()

                activeReader.setOnImageAvailableListener({ r ->
                    val img = r.acquireLatestImage()
                    if (img != null) {
                        try {
                            val buf = img.planes[0].buffer
                            val bytes = ByteArray(buf.remaining())
                            buf.get(bytes)
                            outFile.writeBytes(bytes)
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            imageSavedDeferred.complete(bounds.outWidth to bounds.outHeight)
                        } catch (_: Exception) {
                            imageSavedDeferred.complete(null)
                        } finally {
                            img.close()
                        }
                    }
                }, handler)

                val reqBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(activeReader.surface)
                    applyActiveControlsToBuilder(this, isVideo = false)

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && useMaxResReader) {
                        set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                        // Note: MAX_RESOLUTION captures require 1.0x uncropped active array on many HALs
                        if (currentZoomRatio <= 1.05f) {
                            set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f)
                        }
                    }

                    // Disable artificial ISP sharpening so C++ MFSR reconstructs real optical detail
                    set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
                    set(CaptureRequest.JPEG_QUALITY, 96.toByte())

                    if (useManualBracket) {
                        // Exact zero-lag hardware exposure bracketing!
                        val evMult = 2.0.pow(evOffset.toDouble())
                        val totalExposureTarget = baseIso.toDouble() * baseExpNs.toDouble() * evMult

                        var targetIso: Int
                        var targetExpNs: Long
                        if (evOffset < 0f) {
                            // Underexpose for highlight rescue: shorten shutter & lower ISO for cleanest sky!
                            targetIso = (baseIso * 0.75).roundToInt().coerceIn(isoRange!!.lower, isoRange.upper)
                            targetExpNs = (totalExposureTarget / targetIso.toDouble()).toLong()
                                .coerceIn(expRange!!.lower, expRange.upper)
                        } else if (evOffset > 0f) {
                            // Overexpose for shadow rescue: lengthen shutter up to handheld-safe 83ms (1/12s),
                            // then shift any remaining positive EV into ISO to avoid hand-shake blur!
                            val maxHandheldExpNs = minOf(expRange!!.upper, 83_333_333L)
                            val desiredExpNs = (baseExpNs.toDouble() * evMult).toLong()
                            if (desiredExpNs <= maxHandheldExpNs) {
                                targetExpNs = desiredExpNs.coerceIn(expRange.lower, expRange.upper)
                                targetIso = baseIso.coerceIn(isoRange!!.lower, isoRange.upper)
                            } else {
                                targetExpNs = maxHandheldExpNs.coerceIn(expRange.lower, expRange.upper)
                                targetIso = (totalExposureTarget / targetExpNs.toDouble()).roundToInt()
                                    .coerceIn(isoRange!!.lower, isoRange.upper)
                            }
                        } else {
                            targetIso = baseIso.coerceIn(isoRange!!.lower, isoRange.upper)
                            targetExpNs = baseExpNs.coerceIn(expRange!!.lower, expRange.upper)
                        }

                        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.CONTROL_AE_LOCK, false)
                        set(CaptureRequest.SENSOR_SENSITIVITY, targetIso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, targetExpNs)
                    } else if (hdrBracketingEnabled) {
                        val targetEvIdx = (savedEvIndex + (evOffset / evStep).roundToInt())
                            .coerceIn(evRange.lower, evRange.upper)
                        set(CaptureRequest.CONTROL_AE_LOCK, false)
                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, targetEvIdx)
                    }
                }

                try {
                    session.capture(
                        reqBuilder.build(),
                        object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                result: TotalCaptureResult
                            ) {
                                captureResultDeferred.complete(result)
                            }
                        },
                        handler
                    )
                } catch (_: Exception) {
                    if (useMaxResReader) {
                        // Graceful HAL fallback if max-res request rejected
                        useMaxResReader = false
                        continue
                    } else {
                        break
                    }
                }

                val savedDims = withTimeoutOrNull(4500L) { imageSavedDeferred.await() }
                val totalRes = withTimeoutOrNull(1500L) { captureResultDeferred.await() }

                if (savedDims == null) {
                    if (useMaxResReader && results.isEmpty()) {
                        // HAL timed out on max-res reader -> immediately fall back to standard full reader
                        useMaxResReader = false
                        continue
                    }
                    continue
                }

                val actualIso = totalRes?.get(CaptureResult.SENSOR_SENSITIVITY)
                val actualExp = totalRes?.get(CaptureResult.SENSOR_EXPOSURE_TIME)

                results.add(
                    CapturedHdrFrame(
                        file = outFile,
                        rawWidth = savedDims.first,
                        rawHeight = savedDims.second,
                        sensorOrientation = sensorOrientation,
                        isMirrored = isFront,
                        targetEvOffset = evOffset,
                        actualIso = actualIso,
                        actualExposureNs = actualExp,
                        roleLabel = roleLabel
                    )
                )

                onFrameProgress(
                    results.size,
                    schedule.size,
                    roleLabel,
                    savedDims.first,
                    savedDims.second,
                    actualIso,
                    actualExp
                )
            }
        } finally {
            // Restore normal repeating preview exposure cleanly
            currentEvIndex = savedEvIndex
            previewBuilder?.let { pb ->
                applyActiveControlsToBuilder(pb, isVideo = mediaRecorder != null)
                try {
                    session.setRepeatingRequest(pb.build(), repeatingCaptureCallback, handler)
                } catch (_: Exception) {
                }
            }
        }

        return results
    }

    // =========================================================================
    // PART 5: TRUE NIGHT MODE LONG-EXPOSURE HARDWARE BURST (12 OR 16 FRAMES)
    //   • Captures (N-2) real long-exposure night frames with extended shutter + clean ISO
    //   • Plus 2 short Highlight-Guard frames (-2.0 EV) to stop streetlamps & neon from blowing out!
    // =========================================================================
    suspend fun captureNightBurstSequence(
        frameCount: Int,
        maxShutterMs: Long,
        burstTempDir: File,
        onFrameProgress: (index: Int, total: Int, roleLabel: String, iso: Int?, expNs: Long?) -> Unit
    ): List<CapturedHdrFrame> {
        val device = cameraDevice ?: return emptyList()
        val session = captureSession ?: return emptyList()
        val reader = jpegReader ?: return emptyList()
        val chars = currentCharacteristics ?: return emptyList()
        val handler = bgHandler ?: return emptyList()

        if (!burstTempDir.exists()) burstTempDir.mkdirs()

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val supportsManual = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val baseIso = lastMeteredIso.coerceAtLeast(100)
        val baseExpNs = lastMeteredExposureNs.coerceAtLeast(1_000_000L)
        val maxShutterNs = maxShutterMs * 1_000_000L

        val results = mutableListOf<CapturedHdrFrame>()
        val savedEvIndex = currentEvIndex

        // Frame 0 = Night Anchor, Frame 1 & middle = Short -2EV Highlight Guards (for lamps/neon),
        // Remaining frames = Long-Exposure Temporal Denoise Stack!
        val guardIndices = setOf(1, frameCount / 2)

        try {
            for (i in 0 until frameCount) {
                val isGuard = guardIndices.contains(i)
                val roleLabel = when {
                    i == 0 -> "Night Anchor (Long Exp)"
                    isGuard -> "Lamp/Neon Highlight Guard (-2 EV)"
                    else -> "Low-Noise Night Stack #${i + 1}"
                }

                val outFile = File(burstTempDir, String.format("night_frame_%02d.jpg", i))
                val dimsDeferred = CompletableDeferred<Pair<Int, Int>?>()
                val resDeferred = CompletableDeferred<TotalCaptureResult?>()

                reader.setOnImageAvailableListener({ r ->
                    val img = r.acquireLatestImage()
                    if (img != null) {
                        try {
                            val buf = img.planes[0].buffer
                            val bytes = ByteArray(buf.remaining())
                            buf.get(bytes)
                            outFile.writeBytes(bytes)
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            dimsDeferred.complete(bounds.outWidth to bounds.outHeight)
                        } catch (_: Exception) {
                            dimsDeferred.complete(null)
                        } finally {
                            img.close()
                        }
                    }
                }, handler)

                val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    applyActiveControlsToBuilder(this, isVideo = false)
                    // Use high-quality ISP noise reduction & conservative edge control to suppress dark grain
                    set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                    set(CaptureRequest.JPEG_QUALITY, 96.toByte())

                    if (supportsManual && isoRange != null && expRange != null) {
                        val totalMetered = baseIso.toDouble() * baseExpNs.toDouble()
                        val targetIso: Int
                        val targetExpNs: Long

                        if (isGuard) {
                            // 1/4 exposure (-2.0 EV) to protect streetlamps, storefronts & glowing signs
                            targetIso = (baseIso * 0.5).roundToInt().coerceIn(isoRange.lower, isoRange.upper)
                            targetExpNs = ((totalMetered * 0.25) / targetIso.toDouble()).toLong()
                                .coerceIn(expRange.lower, expRange.upper)
                        } else {
                            // Extend shutter toward maxShutterNs (e.g. 125ms handheld / 450ms tripod)
                            // so we gather real photons with lower ISO noise!
                            val nightTargetTotal = totalMetered * 1.35
                            val desiredExp = minOf(maxShutterNs, expRange.upper)
                            targetExpNs = max(baseExpNs, desiredExp).coerceIn(expRange.lower, expRange.upper)
                            targetIso = (nightTargetTotal / targetExpNs.toDouble()).roundToInt()
                                .coerceIn(isoRange.lower, minOf(isoRange.upper, 3200))
                        }

                        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.CONTROL_AE_LOCK, false)
                        set(CaptureRequest.SENSOR_SENSITIVITY, targetIso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, targetExpNs)
                    } else if (isGuard) {
                        val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-12, 12)
                        val evStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()?.takeIf { it > 0f } ?: (1f / 3f)
                        val guardEv = (savedEvIndex - (2.0f / evStep).roundToInt()).coerceIn(evRange.lower, evRange.upper)
                        set(CaptureRequest.CONTROL_AE_LOCK, false)
                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, guardEv)
                    }
                }

                session.capture(
                    builder.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            resDeferred.complete(result)
                        }
                    },
                    handler
                )

                val dims = withTimeoutOrNull(4500L) { dimsDeferred.await() } ?: continue
                val res = withTimeoutOrNull(1500L) { resDeferred.await() }
                val actualIso = res?.get(CaptureResult.SENSOR_SENSITIVITY)
                val actualExp = res?.get(CaptureResult.SENSOR_EXPOSURE_TIME)

                results.add(
                    CapturedHdrFrame(
                        file = outFile,
                        rawWidth = dims.first,
                        rawHeight = dims.second,
                        sensorOrientation = sensorOrientation,
                        isMirrored = isFront,
                        targetEvOffset = if (isGuard) -2.0f else 0.0f,
                        actualIso = actualIso,
                        actualExposureNs = actualExp,
                        roleLabel = roleLabel
                    )
                )

                onFrameProgress(results.size, frameCount, roleLabel, actualIso, actualExp)
            }
        } finally {
            currentEvIndex = savedEvIndex
            previewBuilder?.let { pb ->
                applyActiveControlsToBuilder(pb, isVideo = mediaRecorder != null)
                try {
                    session.setRepeatingRequest(pb.build(), repeatingCaptureCallback, handler)
                } catch (_: Exception) {
                }
            }
        }

        return results
    }

    // =========================================================================
    // PART 3: REAL 8-FRAME PORTRAIT HARDWARE CAPTURE
    //   Phase A: 4 High-Res Detail Frames locked cleanly on the subject plane
    //   Phase B: 4 Physical Focus-Sweep Depth Frames across real lens diopters
    //            (Near -> Subject -> Mid-Background -> Infinity) with VCM settle!
    // =========================================================================
    suspend fun capturePortrait8FrameSequence(
        maxDecodeDimension: Int = 2200,
        onProgress: (stage: String, detail: String, fraction: Float) -> Unit
    ): Portrait8FrameCaptureResult {
        val device = cameraDevice ?: return Portrait8FrameCaptureResult(emptyList(), emptyList(), FloatArray(0), 1f, false)
        val session = captureSession ?: return Portrait8FrameCaptureResult(emptyList(), emptyList(), FloatArray(0), 1f, false)
        val reader = jpegReader ?: return Portrait8FrameCaptureResult(emptyList(), emptyList(), FloatArray(0), 1f, false)
        val chars = currentCharacteristics ?: return Portrait8FrameCaptureResult(emptyList(), emptyList(), FloatArray(0), 1f, false)
        val handler = bgHandler ?: return Portrait8FrameCaptureResult(emptyList(), emptyList(), FloatArray(0), 1f, false)

        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val minFocusDiopter = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val canSweepFocus = minFocusDiopter > 0.35f
        val anchorDiopter = lastMeteredFocusDiopter.coerceIn(0.15f, max(0.5f, minFocusDiopter))

        val hiResFrames = mutableListOf<Bitmap>()
        val depthFrames = mutableListOf<Bitmap>()
        val actualDiopters = mutableListOf<Float>()

        suspend fun snapOne(
            manualDiopter: Float?,
            disableSharpening: Boolean
        ): Pair<Bitmap?, Float> {
            val imgDef = CompletableDeferred<Bitmap?>()
            val resDef = CompletableDeferred<TotalCaptureResult?>()

            reader.setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage()
                if (img != null) {
                    try {
                        val buf = img.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        imgDef.complete(decodeScaledAndRotated(bytes, maxDecodeDimension, sensorOrientation, isFront))
                    } catch (_: Exception) {
                        imgDef.complete(null)
                    } finally {
                        img.close()
                    }
                }
            }, handler)

            // If sweeping physical lens diopter, drive preview actuator first so VCM settles cleanly!
            if (manualDiopter != null && previewBuilder != null) {
                try {
                    previewBuilder!!.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                    previewBuilder!!.set(CaptureRequest.LENS_FOCUS_DISTANCE, manualDiopter)
                    session.setRepeatingRequest(previewBuilder!!.build(), repeatingCaptureCallback, handler)
                    delay(85L)
                } catch (_: Exception) {
                }
            }

            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                applyActiveControlsToBuilder(this, isVideo = false)
                if (manualDiopter != null) {
                    set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, manualDiopter)
                }
                if (disableSharpening) {
                    set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
                }
                set(CaptureRequest.JPEG_QUALITY, 96.toByte())
            }

            session.capture(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        resDef.complete(result)
                    }
                },
                handler
            )

            val bmp = withTimeoutOrNull(3500L) { imgDef.await() }
            val res = withTimeoutOrNull(1200L) { resDef.await() }
            val reportedDiopter = res?.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: (manualDiopter ?: anchorDiopter)
            return bmp to reportedDiopter
        }

        try {
            // PHASE A: 4 High-Res Sharp Detail Frames right at the subject focus plane
            for (i in 0 until 4) {
                onProgress(
                    "Portrait 8F • High-Res Detail (${i + 1}/4)",
                    "Locking crisp subject & flying hair detail",
                    0.05f + i * 0.08f
                )
                val (bmp, _) = snapOne(
                    manualDiopter = if (canSweepFocus) anchorDiopter else null,
                    disableSharpening = true
                )
                if (bmp != null) hiResFrames.add(bmp)
            }

            // PHASE B: 4 Physical Focus-Sweep Depth Frames (Near -> Subject -> Mid-BG -> Infinity)
            val targetDiopters = if (canSweepFocus) {
                listOf(
                    (anchorDiopter * 1.45f).coerceIn(anchorDiopter + 0.15f, minFocusDiopter) to "Near Foreground",
                    anchorDiopter to "Subject Plane",
                    (anchorDiopter * 0.42f).coerceAtLeast(0.05f) to "Mid Background",
                    0.0f to "Far Infinity"
                )
            } else {
                List(4) { idx -> 0.0f to "Depth Sample ${idx + 1}" }
            }

            for ((idx, pair) in targetDiopters.withIndex()) {
                val (diopter, planeLabel) = pair
                onProgress(
                    "Portrait 8F • Optical Depth (${idx + 1}/4)",
                    "Focus Sweep: $planeLabel (${String.format("%.2f", diopter)}D)",
                    0.38f + idx * 0.08f
                )
                val (bmp, actualD) = snapOne(
                    manualDiopter = if (canSweepFocus) diopter else null,
                    disableSharpening = false
                )
                if (bmp != null) {
                    depthFrames.add(bmp)
                    actualDiopters.add(actualD)
                }
            }
        } finally {
            // Restore normal repeating preview AF cleanly
            previewBuilder?.let { pb ->
                applyActiveControlsToBuilder(pb, isVideo = mediaRecorder != null)
                try {
                    session.setRepeatingRequest(pb.build(), repeatingCaptureCallback, handler)
                } catch (_: Exception) {
                }
            }
        }

        return Portrait8FrameCaptureResult(
            hiResFrames = hiResFrames,
            depthFrames = depthFrames,
            depthDiopters = actualDiopters.toFloatArray(),
            subjectDiopter = anchorDiopter,
            usedPhysicalFocusSweep = canSweepFocus
        )
    }

    suspend fun captureFrameBurst(
        frameCount: Int,
        disableIspSharpening: Boolean = true,
        focusOffsetSweep: Boolean = false,
        maxDecodeDimension: Int = 2400,
        onFrameCaptured: (Int, Int) -> Unit = { _, _ -> }
    ): List<Bitmap> {
        val device = cameraDevice ?: return emptyList()
        val session = captureSession ?: return emptyList()
        val reader = jpegReader ?: return emptyList()
        val chars = currentCharacteristics ?: return emptyList()

        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val bitmaps = mutableListOf<Bitmap>()

        for (i in 0 until frameCount) {
            val frameDeferred = CompletableDeferred<Bitmap?>()
            reader.setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage()
                if (img != null) {
                    try {
                        val buffer = img.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        val decoded = decodeScaledAndRotated(bytes, maxDecodeDimension, sensorOrientation, isFront)
                        frameDeferred.complete(decoded)
                    } catch (_: Exception) {
                        frameDeferred.complete(null)
                    } finally {
                        img.close()
                    }
                }
            }, bgHandler)

            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                applyActiveControlsToBuilder(this, isVideo = false)

                if (disableIspSharpening) {
                    set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
                }

                if (focusOffsetSweep) {
                    val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                    if (minFocus > 0.5f) {
                        set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                        val bracketPos = ((i + 1).toFloat() / (frameCount + 1).toFloat()) * (minFocus * 0.35f)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, bracketPos)
                    }
                }

                set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            }

            session.capture(builder.build(), null, bgHandler)
            val bmp = withTimeoutOrNull(3500L) { frameDeferred.await() }
            if (bmp != null) {
                bitmaps.add(bmp)
                onFrameCaptured(i + 1, frameCount)
            }
        }
        return bitmaps
    }

    /**
     * Part 14: High-speed single JPEG capture optimized for Pro Hold-to-Shoot Burst.
     * Targets both previewSurface & jpegReader to minimize viewfinder stutter during rapid fire!
     */
    suspend fun captureSingleFastBurstFrame(maxDecodeDimension: Int = 2600): Bitmap? {
        val device = cameraDevice ?: return null
        val session = captureSession ?: return null
        val reader = jpegReader ?: return null
        val chars = currentCharacteristics ?: return null
        val handler = bgHandler ?: return null

        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val deferred = CompletableDeferred<Bitmap?>()
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage()
            if (img != null) {
                try {
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    deferred.complete(decodeScaledAndRotated(bytes, maxDecodeDimension, sensorOrientation, isFront))
                } catch (_: Exception) {
                    deferred.complete(null)
                } finally {
                    img.close()
                }
            }
        }, handler)

        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            previewSurface?.let { addTarget(it) }
            applyActiveControlsToBuilder(this, isVideo = false)
            set(CaptureRequest.JPEG_QUALITY, 93.toByte())
        }
        return try {
            session.capture(builder.build(), null, handler)
            withTimeoutOrNull(1800L) { deferred.await() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun captureRawDng(): RawCaptureBundle? {
        val device = cameraDevice ?: return null
        val session = captureSession ?: return null
        val reader = rawReader ?: return null
        val chars = currentCharacteristics ?: return null

        val imageDeferred = CompletableDeferred<Image?>()
        val resultDeferred = CompletableDeferred<TotalCaptureResult?>()

        reader.setOnImageAvailableListener({ r ->
            imageDeferred.complete(r.acquireLatestImage())
        }, bgHandler)

        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            applyActiveControlsToBuilder(this, isVideo = false)
            set(
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON
            )
        }

        session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult
            ) {
                resultDeferred.complete(result)
            }
        }, bgHandler)

        val rawImg = withTimeoutOrNull(4000L) { imageDeferred.await() } ?: return null
        val result = withTimeoutOrNull(2000L) { resultDeferred.await() } ?: run {
            rawImg.close()
            return null
        }

        val sensorOri = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val exifOri = when (sensorOri) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270
            else -> ExifInterface.ORIENTATION_NORMAL
        }

        return RawCaptureBundle(rawImg, result, chars, exifOri)
    }


    // =========================================================================
    // PART 7: SIMULTANEOUS RAW (12-BIT DNG) + FULL-RES JPEG DUAL CAPTURE
    // Fires a single Camera2 CaptureRequest targeting BOTH rawReader & jpegReader
    // so both files come from the exact same sensor exposure!
    // =========================================================================
    suspend fun captureRawAndJpegDual(maxJpegDim: Int = 4096): DualRawJpegBundle {
        val device = cameraDevice ?: return DualRawJpegBundle(null, null)
        val session = captureSession ?: return DualRawJpegBundle(null, null)
        val jReader = jpegReader ?: return DualRawJpegBundle(null, null)
        val rReader = rawReader
        val chars = currentCharacteristics ?: return DualRawJpegBundle(null, null)
        val handler = bgHandler ?: return DualRawJpegBundle(null, null)

        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val exifOri = when (sensorOrientation) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270
            else -> ExifInterface.ORIENTATION_NORMAL
        }

        val jpegDeferred = CompletableDeferred<Bitmap?>()
        val rawDeferred = CompletableDeferred<Image?>()
        val resultDeferred = CompletableDeferred<TotalCaptureResult?>()

        jReader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage()
            if (img != null) {
                try {
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    jpegDeferred.complete(decodeScaledAndRotated(bytes, maxJpegDim, sensorOrientation, isFront))
                } catch (_: Exception) {
                    jpegDeferred.complete(null)
                } finally {
                    img.close()
                }
            }
        }, handler)

        if (rReader != null) {
            rReader.setOnImageAvailableListener({ r ->
                rawDeferred.complete(r.acquireLatestImage())
            }, handler)
        } else {
            rawDeferred.complete(null)
        }

        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(jReader.surface)
            if (rReader != null) addTarget(rReader.surface)
            applyActiveControlsToBuilder(this, isVideo = false)
            set(CaptureRequest.JPEG_QUALITY, 96.toByte())
            if (rReader != null) {
                set(
                    CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                    CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON
                )
            }
        }

        try {
            session.capture(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        resultDeferred.complete(result)
                    }
                },
                handler
            )
        } catch (_: Exception) {
            return DualRawJpegBundle(null, null)
        }

        val jpegBmp = withTimeoutOrNull(4000L) { jpegDeferred.await() }
        val rawImg = withTimeoutOrNull(4000L) { rawDeferred.await() }
        val totalRes = withTimeoutOrNull(2000L) { resultDeferred.await() }

        val rawBundle = if (rawImg != null && totalRes != null) {
            RawCaptureBundle(rawImg, totalRes, chars, exifOri)
        } else {
            rawImg?.close()
            null
        }
        return DualRawJpegBundle(rawBundle, jpegBmp)
    }

    // =========================================================================
    // PART 6: TRUE 10-BIT HLG10 HDR + 4K 60FPS VIDEO RECORDING ENGINE
    // Uses Camera2 SessionConfiguration + OutputConfiguration.dynamicRangeProfile
    // (DynamicRangeProfiles.HLG10) & HEVC Main10 on Android 13+, with automatic
    // graceful fallback to 8-bit HEVC if an OEM HAL rejects HLG10 streams.
    // =========================================================================
    @Suppress("DEPRECATION")
    fun getRecordingMaxAmplitude(): Int {
        return try {
            mediaRecorder?.maxAmplitude ?: 0
        } catch (_: Exception) {
            0
        }
    }

    fun startVideoRecording(
        outputFile: File,
        bitrateMbps: Int,
        dynamicRange: VideoDynamicRange,
        resolution: VideoResolution,
        targetFps: Int,
        preferredAudioDevice: AudioDeviceInfo? = null,
        audioConfig: AudioCaptureConfig = AudioCaptureConfig(),
        onError: (String) -> Unit
    ): Boolean {
        val device = cameraDevice ?: return false
        val pSurface = previewSurface ?: return false
        val chars = currentCharacteristics ?: return false
        val handler = bgHandler ?: return false

        val wantsHlg10 = (dynamicRange == VideoDynamicRange.HLG10) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                ?.supportedProfiles?.contains(DynamicRangeProfiles.HLG10) == true

        // Only apply custom 8-bit flat Log tone curve when in LOG mode (NOT HLG10 native HDR!)
        currentLogToneCurve = (dynamicRange == VideoDynamicRange.LOG)
        currentVideoFile = outputFile

        val chosenSize = chooseVideoSizeForTarget(chars, resolution)
        val chosenFps = if (targetFps >= 60 && supportsVideoFps(chars, chosenSize.width, chosenSize.height, 60)) 60 else 30
        activeVideoFpsRange = chooseBestFpsRange(chars, chosenFps)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            MediaRecorder()
        }

        return try {
            recorder.apply {
                val audioSrc = when {
                    audioConfig.noiseSuppressorEnabled && audioConfig.windHighPassEnabled -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                    audioConfig.noiseSuppressorEnabled -> MediaRecorder.AudioSource.CAMCORDER
                    else -> MediaRecorder.AudioSource.UNPROCESSED
                }
                try {
                    setAudioSource(audioSrc)
                } catch (_: Exception) {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                }
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outputFile.absolutePath)
                setVideoEncodingBitRate(bitrateMbps.coerceIn(15, 200) * 1_000_000)
                setVideoFrameRate(chosenFps)
                setVideoSize(chosenSize.width, chosenSize.height)
                setVideoEncoder(MediaRecorder.VideoEncoder.HEVC)
                if (wantsHlg10) {
                    try {
                        setVideoEncodingProfileLevel(
                            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
                            MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51
                        )
                    } catch (_: Exception) {
                        try {
                            setVideoEncodingProfileLevel(
                                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
                                MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(192_000)
                setAudioSamplingRate(48_000)
                setOrientationHint(sensorOrientation)
                if (preferredAudioDevice != null) {
                    try {
                        setPreferredDevice(preferredAudioDevice)
                    } catch (_: Exception) {
                    }
                }
                prepare()
            }
            mediaRecorder = recorder

            val recordSurface = recorder.surface
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(pSurface)
                addTarget(recordSurface)
            }
            previewBuilder = builder
            applyActiveControlsToBuilder(builder, isVideo = true)

            createVideoCaptureSession(
                device = device,
                chars = chars,
                previewSurface = pSurface,
                recordSurface = recordSurface,
                useHlg10 = wantsHlg10,
                builder = builder,
                recorder = recorder,
                handler = handler,
                onError = onError
            )
            true
        } catch (e: Exception) {
            onError("MediaRecorder setup failed: ${e.message}")
            recorder.release()
            mediaRecorder = null
            activeVideoFpsRange = null
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun createVideoCaptureSession(
        device: CameraDevice,
        chars: CameraCharacteristics,
        previewSurface: Surface,
        recordSurface: Surface,
        useHlg10: Boolean,
        builder: CaptureRequest.Builder,
        recorder: MediaRecorder,
        handler: Handler,
        onError: (String) -> Unit
    ) {
        val stateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                captureSession = session
                try {
                    session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, handler)
                    recorder.start()
                } catch (e: Exception) {
                    onError("Video start failed: ${e.message}")
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (useHlg10) {
                    // Graceful fallback to standard 8-bit HEVC session if HAL refuses HLG10 combination
                    createVideoCaptureSession(
                        device = device,
                        chars = chars,
                        previewSurface = previewSurface,
                        recordSurface = recordSurface,
                        useHlg10 = false,
                        builder = builder,
                        recorder = recorder,
                        handler = handler,
                        onError = onError
                    )
                } else {
                    onError("Video session configuration failed")
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && useHlg10) {
            try {
                val previewOut = OutputConfiguration(previewSurface)
                val recordOut = OutputConfiguration(recordSurface).apply {
                    dynamicRangeProfile = DynamicRangeProfiles.HLG10
                }
                val profiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                val constraints = profiles?.getProfileCaptureRequestConstraints(DynamicRangeProfiles.HLG10)
                // If HAL doesn't allow mixing STANDARD preview + HLG10 record, set preview HLG10 too
                if (constraints != null && !constraints.contains(DynamicRangeProfiles.STANDARD)) {
                    previewOut.dynamicRangeProfile = DynamicRangeProfiles.HLG10
                }
                val executor = Executor { cmd -> handler.post(cmd) }
                val sessionConfig = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(previewOut, recordOut),
                    executor,
                    stateCallback
                )
                device.createCaptureSession(sessionConfig)
                return
            } catch (_: Exception) {
                // Fall through to standard session creation below
            }
        }

        device.createCaptureSession(listOf(previewSurface, recordSurface), stateCallback, handler)
    }

    // =========================================================================
    // PART 13: REAL 4K / 1080P HARDWARE TIMELAPSE RECORDING ENGINE
    // Uses MediaRecorder.setCaptureRate(1.0 / intervalSec) + 30fps HEVC playback!
    // =========================================================================
    @Suppress("DEPRECATION")
    fun startTimelapseRecording(
        outputFile: File,
        intervalSeconds: Float,
        resolution: VideoResolution,
        bitrateMbps: Int,
        onError: (String) -> Unit
    ): Boolean {
        val device = cameraDevice ?: return false
        val pSurface = previewSurface ?: return false
        val chars = currentCharacteristics ?: return false
        val handler = bgHandler ?: return false

        currentLogToneCurve = false
        currentVideoFile = outputFile

        val chosenSize = chooseVideoSizeForTarget(chars, resolution)
        activeVideoFpsRange = chooseBestFpsRange(chars, 30)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val captureFps = (1.0 / intervalSeconds.coerceIn(0.25f, 60f).toDouble())

        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            MediaRecorder()
        }

        return try {
            recorder.apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outputFile.absolutePath)
                setVideoEncodingBitRate(bitrateMbps.coerceIn(20, 120) * 1_000_000)
                setVideoFrameRate(30)
                setCaptureRate(captureFps)
                setVideoSize(chosenSize.width, chosenSize.height)
                setVideoEncoder(MediaRecorder.VideoEncoder.HEVC)
                setOrientationHint(sensorOrientation)
                prepare()
            }
            mediaRecorder = recorder

            val recordSurface = recorder.surface
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(pSurface)
                addTarget(recordSurface)
            }
            previewBuilder = builder
            applyActiveControlsToBuilder(builder, isVideo = true)

            createVideoCaptureSession(
                device = device,
                chars = chars,
                previewSurface = pSurface,
                recordSurface = recordSurface,
                useHlg10 = false,
                builder = builder,
                recorder = recorder,
                handler = handler,
                onError = onError
            )
            true
        } catch (e: Exception) {
            onError("Timelapse setup failed: ${e.message}")
            recorder.release()
            mediaRecorder = null
            activeVideoFpsRange = null
            false
        }
    }

    fun stopVideoRecording(onError: (String) -> Unit): File? {
        val file = currentVideoFile
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        } finally {
            mediaRecorder?.reset()
            mediaRecorder?.release()
            mediaRecorder = null
        }
        currentLogToneCurve = false
        activeVideoFpsRange = null
        createPreviewSession(includeMaxResReader = activeMaxResEnabled, onError = onError)
        return file
    }

    private fun chooseVideoSizeForTarget(chars: CameraCharacteristics, resolution: VideoResolution): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1920, 1080)
        val sizes = map.getOutputSizes(MediaRecorder::class.java) ?: return Size(1920, 1080)
        return sizes.firstOrNull { it.width == resolution.width && it.height == resolution.height }
            ?: sizes.firstOrNull { it.width == 3840 && it.height == 2160 }
            ?: sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            ?: sizes.maxByOrNull { it.width * it.height }
            ?: Size(1920, 1080)
    }

    private fun chooseBestFpsRange(chars: CameraCharacteristics, targetFps: Int): Range<Int> {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return Range(targetFps, targetFps)
        return ranges.firstOrNull { it.lower == targetFps && it.upper == targetFps }
            ?: ranges.filter { it.upper >= targetFps }.maxByOrNull { it.lower }
            ?: ranges.firstOrNull { it.upper == 30 }
            ?: Range(30, 30)
    }

    /**
     * Part 16: Finds a hardware-supported concurrent partner camera (opposite facing preferred)
     * via Android 11+ CameraManager.concurrentCameraIds.
     */
    fun findConcurrentPartnerCameraId(primaryId: String = currentCameraId): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val sets = cameraManager.concurrentCameraIds
            val primaryFacing = cameraManager.getCameraCharacteristics(primaryId)
                .get(CameraCharacteristics.LENS_FACING)
            var fallbackPartner: String? = null
            for (combo in sets) {
                if (combo.contains(primaryId) && combo.size >= 2) {
                    for (other in combo) {
                        if (other == primaryId) continue
                        val otherFacing = cameraManager.getCameraCharacteristics(other)
                            .get(CameraCharacteristics.LENS_FACING)
                        if (otherFacing != primaryFacing) return other
                        if (fallbackPartner == null) fallbackPartner = other
                    }
                }
            }
            fallbackPartner
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun openSecondaryPipCamera(
        pipSurfaceTexture: SurfaceTexture,
        onReady: () -> Unit,
        onError: (String) -> Unit
    ) {
        closeSecondaryPipCamera()
        val partnerId = findConcurrentPartnerCameraId(currentCameraId)
            ?: selectCameraId(!isFront)
        if (partnerId == null || partnerId == currentCameraId) {
            onError("Dual-Camera PiP not available on this device")
            return
        }
        startBackgroundThread()
        val handler = bgHandler ?: return
        try {
            val chars = cameraManager.getCameraCharacteristics(partnerId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java)
            // Keep secondary concurrent stream <= 720p so OEM ISPs accept dual streams cleanly!
            val pipSize = sizes?.firstOrNull { it.width == 1280 && it.height == 720 }
                ?: sizes?.filter { it.width <= 1280 && it.height <= 960 }?.maxByOrNull { it.width * it.height }
                ?: Size(960, 720)

            pipSurfaceTexture.setDefaultBufferSize(pipSize.width, pipSize.height)
            val surf = Surface(pipSurfaceTexture)
            pipPreviewSurface = surf

            cameraManager.openCamera(partnerId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    pipCameraDevice = device
                    try {
                        val b = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surf)
                            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                        }
                        device.createCaptureSession(
                            listOf(surf),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    if (pipCameraDevice == null) return
                                    pipCaptureSession = session
                                    try {
                                        session.setRepeatingRequest(b.build(), null, handler)
                                        onReady()
                                    } catch (e: Exception) {
                                        closeSecondaryPipCamera()
                                        onError("Dual-Cam stream failed: ${e.message}")
                                    }
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    closeSecondaryPipCamera()
                                    onError("Device ISP rejected concurrent Dual-Camera stream")
                                }
                            },
                            handler
                        )
                    } catch (e: Exception) {
                        closeSecondaryPipCamera()
                        onError("Dual-Cam session error: ${e.message}")
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    closeSecondaryPipCamera()
                }

                override fun onError(device: CameraDevice, error: Int) {
                    closeSecondaryPipCamera()
                    onError("Concurrent Dual-Cam not supported by hardware HAL ($error)")
                }
            }, handler)
        } catch (e: Exception) {
            closeSecondaryPipCamera()
            onError("Could not open secondary camera: ${e.message}")
        }
    }

    fun closeSecondaryPipCamera() {
        try {
            pipCaptureSession?.close()
            pipCaptureSession = null
            pipCameraDevice?.close()
            pipCameraDevice = null
            pipPreviewSurface?.release()
            pipPreviewSurface = null
        } catch (_: Exception) {
        }
    }

    fun closeCamera() {
        closeSecondaryPipCamera()
        cancelFocusTimers()
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            jpegReader?.close()
            jpegReader = null
            maxResJpegReader?.close()
            maxResJpegReader = null
            activeMaxResEnabled = false
            rawReader?.close()
            rawReader = null
            mediaRecorder?.release()
            mediaRecorder = null
        } catch (_: Exception) {
        }
    }

    private fun choosePreviewSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1920, 1080)
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1920, 1080)
        return sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            ?: sizes.filter { it.width <= 1920 && it.height <= 1440 }
                .maxByOrNull { it.width * it.height }
            ?: sizes.first()
    }

    private fun chooseVideoSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1920, 1080)
        val sizes = map.getOutputSizes(MediaRecorder::class.java) ?: return Size(1920, 1080)
        return sizes.firstOrNull { it.width == 3840 && it.height == 2160 }
            ?: sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            ?: sizes.maxByOrNull { it.width * it.height }
            ?: Size(1920, 1080)
    }

    private fun getTrueSensorMegapixels(chars: CameraCharacteristics, useMaxSensor: Boolean): Pair<Size, Float> {
        val largestJpeg = getLargestJpegSize(chars, useMaxSensor = useMaxSensor)
        val jpegMp = (largestJpeg.width.toLong() * largestJpeg.height.toLong()) / 1_000_000f

        val largestRaw = getLargestRawSize(chars, useMaxSensor = useMaxSensor)
        val rawMp = if (largestRaw != null) {
            (largestRaw.width.toLong() * largestRaw.height.toLong()) / 1_000_000f
        } else 0f

        val pixelArraySize = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        } else null
        val activeArrayRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val arrayMp = when {
            pixelArraySize != null -> (pixelArraySize.width().toLong() * pixelArraySize.height().toLong()) / 1_000_000f
            activeArrayRect != null -> (activeArrayRect.width().toLong() * activeArrayRect.height().toLong()) / 1_000_000f
            else -> 0f
        }

        // Standard quad-bayer / 50MP / 64MP / 108MP / 200MP sensors snap cleanly to nominal sensor MP when within 6%
        val rawCandidateMp = max(jpegMp, max(rawMp, arrayMp))
        val nominalCandidates = listOf(8f, 12f, 13f, 16f, 20f, 24f, 32f, 48f, 50f, 64f, 108f, 200f)
        val snappedMp = nominalCandidates.firstOrNull { nom ->
            kotlin.math.abs(rawCandidateMp - nom) <= (nom * 0.06f)
        } ?: rawCandidateMp

        val resolvedSize = if (useMaxSensor && pixelArraySize != null &&
            pixelArraySize.width().toLong() * pixelArraySize.height().toLong() >
            largestJpeg.width.toLong() * largestJpeg.height.toLong()
        ) {
            Size(pixelArraySize.width(), pixelArraySize.height())
        } else {
            largestJpeg
        }
        return resolvedSize to snappedMp
    }

    private fun getLargestJpegSize(chars: CameraCharacteristics, useMaxSensor: Boolean): Size {
        val stdMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val stdLargest = stdMap?.getOutputSizes(ImageFormat.JPEG)
            ?.maxByOrNull { it.width.toLong() * it.height.toLong() }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && useMaxSensor) {
            val maxMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            val maxLargest = maxMap?.getOutputSizes(ImageFormat.JPEG)
                ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
            if (maxLargest != null &&
                (stdLargest == null || maxLargest.width.toLong() * maxLargest.height.toLong() >=
                    stdLargest.width.toLong() * stdLargest.height.toLong())
            ) {
                return maxLargest
            }
        }
        return stdLargest ?: Size(4032, 3024)
    }

    private fun getLargestRawSize(chars: CameraCharacteristics, useMaxSensor: Boolean): Size? {
        val maxMap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && useMaxSensor) {
            chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
        } else null
        val map = maxMap ?: chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
        return sizes?.maxByOrNull { it.width.toLong() * it.height.toLong() }
    }

    private fun decodeScaledAndRotated(
        bytes: ByteArray,
        maxDim: Int,
        sensorOrientation: Int,
        mirror: Boolean
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val matrix = Matrix().apply {
            postRotate(sensorOrientation.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun buildCinematicLogCurve(): TonemapCurve {
        val pts = floatArrayOf(
            0.00f, 0.06f,
            0.05f, 0.22f,
            0.12f, 0.36f,
            0.25f, 0.52f,
            0.45f, 0.68f,
            0.70f, 0.82f,
            0.90f, 0.91f,
            1.00f, 0.95f
        )
        return TonemapCurve(pts, pts, pts)
    }

    private fun kelvinToRggbGains(kelvin: Int): RggbChannelVector {
        val t = kelvin.coerceIn(2500, 9500) / 100.0
        val r = if (t <= 66.0) 1.0 else (329.69873 * (t - 60.0).pow(-0.13320476) / 255.0)
        val g = if (t <= 66.0) {
            (99.4708 * ln(t) - 161.11957) / 255.0
        } else {
            (288.12216 * (t - 60.0).pow(-0.07551485) / 255.0)
        }
        val b = when {
            t >= 66.0 -> 1.0
            t <= 19.0 -> 0.4
            else -> (138.51773 * ln(t - 10.0) - 305.0448) / 255.0
        }
        return RggbChannelVector(
            (1.6f / max(0.35f, r.toFloat())).coerceIn(0.8f, 3.2f),
            (1.0f / max(0.5f, g.toFloat())).coerceIn(0.8f, 1.5f),
            (1.0f / max(0.5f, g.toFloat())).coerceIn(0.8f, 1.5f),
            (1.6f / max(0.35f, b.toFloat())).coerceIn(0.8f, 3.2f)
        )
    }
}
