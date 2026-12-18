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
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.TonemapCurve
import android.media.Image
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.luminapro.camera.model.FlashSetting
import com.luminapro.camera.model.FocusStatus
import com.luminapro.camera.model.HardwareCapabilities
import com.luminapro.camera.model.ProManualParams
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

data class RawCaptureBundle(
    val image: Image,
    val result: TotalCaptureResult,
    val characteristics: CameraCharacteristics,
    val exifOrientation: Int
)

data class LiveHardwareTelemetry(
    val focusStatus: FocusStatus,
    val iso: Int?,
    val exposureTimeNs: Long?,
    val aeLocked: Boolean
)

class ProCamera2Controller(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var currentCharacteristics: CameraCharacteristics? = null
    private var previewSurface: Surface? = null
    private var currentPreviewSize: Size = Size(1920, 1080)

    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentVideoFile: File? = null

    private var currentZoomRatio: Float = 1.0f
    private var currentUseMaxSensor: Boolean = true
    private var currentLogToneCurve: Boolean = false
    private var currentManualParams: ProManualParams = ProManualParams()
    private var currentFlash: FlashSetting = FlashSetting.OFF
    private var isFront: Boolean = false

    // Part 1: Hardware AF/AE Lock & Exposure Swipe State
    private var currentAfRegion: MeteringRectangle? = null
    private var currentEvIndex: Int = 0
    private var isAeAfLocked: Boolean = false
    private var isSpotAfActive: Boolean = false
    private var isActivelyDraggingEv: Boolean = false
    private var pendingAeLockAfterFocus: Boolean = false
    private var lastTelemetryDispatchMs: Long = 0L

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
                onLiveTelemetry?.invoke(
                    LiveHardwareTelemetry(
                        focusStatus = status,
                        iso = iso,
                        exposureTimeNs = expNs,
                        aeLocked = aeLocked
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

    fun selectCameraId(front: Boolean): String? {
        val targetFacing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        return cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == targetFacing
        } ?: cameraManager.cameraIdList.firstOrNull()
    }

    fun inspectCapabilities(front: Boolean): HardwareCapabilities {
        val id = selectCameraId(front) ?: return HardwareCapabilities()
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
        val supportsMaxRes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)
        } else false

        val supports10Bit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val profiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
            profiles?.supportedProfiles?.contains(DynamicRangeProfiles.HLG10) == true
        } else false

        val largestJpeg = getLargestJpegSize(chars, useMaxSensor = supportsMaxRes)
        val mp = (largestJpeg.width.toLong() * largestJpeg.height.toLong()) / 1_000_000f

        val zoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 8f)
        } else {
            val maxDigital = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4f
            Range(1f, maxDigital)
        }

        val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-12, 12)
        val evStepRational = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
        val evStep = evStepRational?.toFloat()?.takeIf { it > 0f } ?: (1f / 3f)

        return HardwareCapabilities(
            hardwareLevelName = levelName,
            supportsMaxSensorMode = supportsMaxRes,
            supportsRawDng = supportsRaw,
            supports10BitLog = supports10Bit,
            maxSensorMegapixels = mp,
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
        onReady: (HardwareCapabilities, Size, Int) -> Unit,
        onError: (String) -> Unit
    ) {
        closeCamera()
        startBackgroundThread()
        isFront = front
        currentUseMaxSensor = useMaxSensor
        resetFocusLockStateInternal()

        val camId = selectCameraId(front)
        if (camId == null) {
            onError("No camera sensor detected")
            return
        }
        val chars = cameraManager.getCameraCharacteristics(camId)
        currentCharacteristics = chars

        val previewSize = choosePreviewSize(chars)
        currentPreviewSize = previewSize
        surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
        previewSurface = Surface(surfaceTexture)

        val stillSize = getLargestJpegSize(chars, useMaxSensor = useMaxSensor)
        jpegReader = ImageReader.newInstance(stillSize.width, stillSize.height, ImageFormat.JPEG, 6)

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) {
            val rawSize = getLargestRawSize(chars, useMaxSensor)
            if (rawSize != null) {
                rawReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
            }
        }

        try {
            cameraManager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    createPreviewSession(onError)
                    val sensorOri = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                    onReady(inspectCapabilities(front), previewSize, sensorOri)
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
    private fun createPreviewSession(onError: (String) -> Unit) {
        val device = cameraDevice ?: return
        val pSurface = previewSurface ?: return
        val jSurface = jpegReader?.surface ?: return

        val surfaces = mutableListOf(pSurface, jSurface)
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
                    onError("Camera2 session configuration failed")
                }
            }, bgHandler)
        } catch (e: Exception) {
            onError("Create session error: ${e.message}")
        }
    }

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
            currentManualParams = currentManualParams.copy(autoExposure = true, evCompensation = clamped)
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
        logToneCurve: Boolean = currentLogToneCurve
    ) {
        currentZoomRatio = zoomRatio
        currentManualParams = manualParams
        currentEvIndex = manualParams.evCompensation
        currentFlash = flash
        currentLogToneCurve = logToneCurve

        val builder = previewBuilder ?: return
        val session = captureSession ?: return
        applyActiveControlsToBuilder(builder, isVideo = mediaRecorder != null)
        try {
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, bgHandler)
        } catch (_: Exception) {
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
        if (region != null) {
            if (maxAf > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            if (maxAe > 0) builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
        } else if (activeArray != null) {
            val defaultReset = MeteringRectangle(0, 0, 0, 0, MeteringRectangle.METERING_WEIGHT_DONT_CARE)
            if (maxAf > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(defaultReset))
            if (maxAe > 0) builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(defaultReset))
        }

        if (currentManualParams.autoExposure) {
            val aeMode = when (currentFlash) {
                FlashSetting.OFF -> CameraMetadata.CONTROL_AE_MODE_ON
                FlashSetting.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                FlashSetting.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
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

        if (!currentManualParams.autoExposure) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_GAINS,
                kelvinToRggbGains(currentManualParams.whiteBalanceKelvin)
            )
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }

        if (currentLogToneCurve) {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
            builder.set(CaptureRequest.TONEMAP_CURVE, buildCinematicLogCurve())
        } else {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)
        }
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

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && currentUseMaxSensor) {
                    val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
                    if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)) {
                        set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                    }
                }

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
            val bmp = frameDeferred.await()
            if (bmp != null) {
                bitmaps.add(bmp)
                onFrameCaptured(i + 1, frameCount)
            }
        }
        return bitmaps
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

        val rawImg = imageDeferred.await() ?: return null
        val result = resultDeferred.await() ?: run {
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

    @Suppress("DEPRECATION")
    fun startVideoRecording(
        outputFile: File,
        bitrateMbps: Int,
        logEnabled: Boolean,
        onError: (String) -> Unit
    ): Boolean {
        val device = cameraDevice ?: return false
        val pSurface = previewSurface ?: return false
        val chars = currentCharacteristics ?: return false

        currentLogToneCurve = logEnabled
        currentVideoFile = outputFile

        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            MediaRecorder()
        }

        val videoSize = chooseVideoSize(chars)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        return try {
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outputFile.absolutePath)
                setVideoEncodingBitRate(bitrateMbps.coerceIn(15, 200) * 1_000_000)
                setVideoFrameRate(30)
                setVideoSize(videoSize.width, videoSize.height)
                setVideoEncoder(MediaRecorder.VideoEncoder.HEVC)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(192_000)
                setAudioSamplingRate(48_000)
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

            device.createCaptureSession(
                listOf(pSurface, recordSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        try {
                            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, bgHandler)
                            recorder.start()
                        } catch (e: Exception) {
                            onError("Video start failed: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        onError("Video session configuration failed")
                    }
                },
                bgHandler
            )
            true
        } catch (e: Exception) {
            onError("MediaRecorder setup failed: ${e.message}")
            recorder.release()
            mediaRecorder = null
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
        createPreviewSession(onError)
        return file
    }

    fun closeCamera() {
        cancelFocusTimers()
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            jpegReader?.close()
            jpegReader = null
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

    private fun getLargestJpegSize(chars: CameraCharacteristics, useMaxSensor: Boolean): Size {
        val maxMap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && useMaxSensor) {
            chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
        } else null
        val map = maxMap ?: chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.JPEG)
        return sizes?.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(4032, 3024)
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
