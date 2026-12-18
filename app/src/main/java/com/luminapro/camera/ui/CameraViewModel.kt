package com.luminapro.camera.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.luminapro.camera.ai.AiVisionAnalyzer
import com.luminapro.camera.engine.ProCamera2Controller
import com.luminapro.camera.model.*
import com.luminapro.camera.nativebridge.NativeImageEngine
import com.luminapro.camera.storage.MediaExportManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    val cameraController = ProCamera2Controller(application)
    val mediaExport = MediaExportManager(application)
    private val aiAnalyzer = AiVisionAnalyzer()

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _galleryItems = MutableStateFlow<List<GalleryMediaItem>>(emptyList())
    val galleryItems: StateFlow<List<GalleryMediaItem>> = _galleryItems.asStateFlow()

    private var lastAutoCaptureTimeMs: Long = 0L
    private var recordingTimerJob: Job? = null
    private var activeSurfaceTexture: SurfaceTexture? = null

    init {
        refreshGallery()
    }

    fun onSurfaceAvailable(surfaceTexture: SurfaceTexture) {
        activeSurfaceTexture = surfaceTexture
        val s = _uiState.value
        cameraController.openCamera(
            surfaceTexture = surfaceTexture,
            front = s.isFrontCamera,
            useMaxSensor = s.useMaxSensorArea,
            onReady = { caps ->
                _uiState.update { it.copy(capabilities = caps) }
            },
            onError = { msg -> showToast(msg) }
        )
    }

    fun onSurfaceDestroyed() {
        cameraController.closeCamera()
        cameraController.stopBackgroundThread()
        activeSurfaceTexture = null
    }

    fun setMode(mode: CaptureMode) {
        _uiState.update {
            it.copy(
                mode = mode,
                showProDrawer = (mode == CaptureMode.PRO)
            )
        }
        val logActive = (mode == CaptureMode.CINEMATIC_VIDEO && _uiState.value.logVideoEnabled)
        cameraController.updateControls(logToneCurve = logActive)
    }

    fun cycleOutputFormat() {
        val next = when (_uiState.value.outputFormat) {
            OutputFormat.JPEG -> OutputFormat.HEIC
            OutputFormat.HEIC -> OutputFormat.RAW_DNG
            OutputFormat.RAW_DNG -> OutputFormat.JPEG
        }
        _uiState.update { it.copy(outputFormat = next) }
        showToast("Format: ${next.label}")
    }

    fun cycleColorProfile() {
        val values = ColorProfile.entries
        val next = values[(_uiState.value.colorProfile.ordinal + 1) % values.size]
        _uiState.update { it.copy(colorProfile = next) }
        showToast("Color Profile: ${next.label}")
    }

    fun cycleFlash() {
        val next = when (_uiState.value.flash) {
            FlashSetting.OFF -> FlashSetting.AUTO
            FlashSetting.AUTO -> FlashSetting.ON
            FlashSetting.ON -> FlashSetting.OFF
        }
        _uiState.update { it.copy(flash = next) }
        cameraController.updateControls(flash = next)
    }

    fun toggleMaxSensorArea() {
        val next = !_uiState.value.useMaxSensorArea
        _uiState.update { it.copy(useMaxSensorArea = next) }
        activeSurfaceTexture?.let { onSurfaceAvailable(it) }
        showToast(if (next) "Full Sensor Area Active" else "Binned Sensor Mode")
    }

    fun toggleCameraFacing() {
        val next = !_uiState.value.isFrontCamera
        _uiState.update { it.copy(isFrontCamera = next, lockedPersonId = null, zoomRatio = 1f) }
        activeSurfaceTexture?.let { onSurfaceAvailable(it) }
    }

    fun setZoom(zoom: Float) {
        val caps = _uiState.value.capabilities
        val clamped = zoom.coerceIn(caps.minZoom, caps.maxZoom)
        _uiState.update { it.copy(zoomRatio = clamped) }
        cameraController.updateControls(zoomRatio = clamped)
    }

    fun setSuperResFrames(count: Int) {
        _uiState.update { it.copy(superResFrameCount = count) }
    }

    fun setPortraitFStop(fStop: Float) {
        _uiState.update { it.copy(portraitFStop = fStop.coerceIn(1.4f, 16.0f)) }
    }

    fun setVideoBitrate(mbps: Int) {
        _uiState.update { it.copy(videoBitrateMbps = mbps.coerceIn(25, 200)) }
    }

    fun toggleLogVideo() {
        val next = !_uiState.value.logVideoEnabled
        _uiState.update { it.copy(logVideoEnabled = next) }
        if (_uiState.value.mode == CaptureMode.CINEMATIC_VIDEO) {
            cameraController.updateControls(logToneCurve = next)
        }
    }

    fun toggleAiComposition() {
        val next = !_uiState.value.aiCompositionEnabled
        _uiState.update { it.copy(aiCompositionEnabled = next) }
        showToast(if (next) "AI Composition Auto-Shutter ON" else "AI Composition OFF")
    }

    fun toggleGrid() {
        _uiState.update { it.copy(showGrid = !it.showGrid) }
    }

    fun toggleProDrawer() {
        _uiState.update { it.copy(showProDrawer = !it.showProDrawer) }
    }

    fun updateManualParams(params: ProManualParams) {
        _uiState.update { it.copy(manualParams = params) }
        cameraController.updateControls(manualParams = params)
    }

    fun onViewfinderTap(nx: Float, ny: Float) {
        val people = _uiState.value.trackedPeople
        val hitPerson = people.firstOrNull { it.normalizedBox.contains(nx, ny) }
        if (hitPerson != null) {
            val newLock = if (_uiState.value.lockedPersonId == hitPerson.trackingId) null else hitPerson.trackingId
            _uiState.update { it.copy(lockedPersonId = newLock) }
            cameraController.updatePersonFocusLock(if (newLock != null) hitPerson.normalizedBox else null)
            showToast(if (newLock != null) "Person Focus Locked (Tracking)" else "Person Focus Unlocked")
        } else {
            _uiState.update { it.copy(lockedPersonId = null) }
            cameraController.triggerTapFocus(nx, ny)
        }
    }

    fun clearPersonLock() {
        _uiState.update { it.copy(lockedPersonId = null) }
        cameraController.updatePersonFocusLock(null)
    }

    fun analyzeLivePreviewFrame(previewBitmap: Bitmap, horizonRollDeg: Float) {
        val state = _uiState.value
        if (state.isProcessing) {
            previewBitmap.recycle()
            return
        }

        viewModelScope.launch(Dispatchers.Default) {
            try {
                val people = aiAnalyzer.detectTrackedPeople(
                    bitmap = previewBitmap,
                    lockedPersonId = state.lockedPersonId,
                    isMirrored = state.isFrontCamera
                )

                val locked = people.firstOrNull { it.isLocked }
                if (locked != null) {
                    cameraController.updatePersonFocusLock(locked.normalizedBox)
                }

                val comp = if (state.aiCompositionEnabled) {
                    aiAnalyzer.evaluateComposition(people, horizonRollDeg, previewBitmap)
                } else {
                    state.composition.copy(horizonRollDeg = horizonRollDeg)
                }

                _uiState.update {
                    it.copy(
                        trackedPeople = people,
                        composition = comp
                    )
                }

                if (state.aiCompositionEnabled &&
                    comp.isOptimal &&
                    state.mode != CaptureMode.CINEMATIC_VIDEO &&
                    System.currentTimeMillis() - lastAutoCaptureTimeMs > 4500L
                ) {
                    lastAutoCaptureTimeMs = System.currentTimeMillis()
                    withContext(Dispatchers.Main) {
                        showToast("AI Composition Optimal (${comp.score}%) — Auto Capturing!")
                        onShutterPressed()
                    }
                }
            } finally {
                previewBitmap.recycle()
            }
        }
    }

    fun onShutterPressed() {
        val state = _uiState.value
        if (state.isProcessing) return

        when (state.mode) {
            CaptureMode.CINEMATIC_VIDEO -> toggleVideoRecording()
            CaptureMode.SUPER_RES_8K -> runSuperRes8KCapture()
            CaptureMode.PORTRAIT_8F -> runPortrait8FrameCapture()
            CaptureMode.PHOTO, CaptureMode.PRO -> runSingleOrRawCapture()
        }
    }

    private fun runSingleOrRawCapture() {
        val state = _uiState.value
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Capturing ${state.outputFormat.label}...",
                    processingProgress = 0.25f
                )
            }
            try {
                if (state.outputFormat == OutputFormat.RAW_DNG && state.capabilities.supportsRawDng) {
                    val bundle = cameraController.captureRawDng()
                    if (bundle != null) {
                        try {
                            val uri = mediaExport.saveRawDng(
                                bundle.characteristics,
                                bundle.result,
                                bundle.image,
                                bundle.exifOrientation
                            )
                            finishCapture(uri, "Saved True 12-bit RAW DNG")
                        } finally {
                            bundle.image.close()
                        }
                        return@launch
                    }
                }

                val frames = cameraController.captureFrameBurst(
                    frameCount = 1,
                    disableIspSharpening = false,
                    maxDecodeDimension = 4096
                )
                val base = frames.firstOrNull()
                if (base != null) {
                    _uiState.update { it.copy(processingTitle = "Applying ${state.colorProfile.label}...", processingProgress = 0.7f) }
                    val graded = applyColorProfile(base, state.colorProfile)
                    val uri = mediaExport.saveBitmap(graded, state.outputFormat, "LUMINA_PHOTO")
                    if (graded !== base) graded.recycle()
                    base.recycle()
                    finishCapture(uri, "Saved ${state.outputFormat.label}")
                } else {
                    finishCapture(null, "Capture failed")
                }
            } catch (e: Exception) {
                finishCapture(null, "Error: ${e.message}")
            }
        }
    }

    private fun runSuperRes8KCapture() {
        val state = _uiState.value
        val frameCount = state.superResFrameCount
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Capturing $frameCount RAW-detail frames (0/$frameCount)...",
                    processingProgress = 0.05f
                )
            }
            val burst = mutableListOf<Bitmap>()
            try {
                val captured = cameraController.captureFrameBurst(
                    frameCount = frameCount,
                    disableIspSharpening = true,
                    maxDecodeDimension = 2200
                ) { idx, total ->
                    _uiState.update {
                        it.copy(
                            processingTitle = "Capturing frame $idx/$total...",
                            processingProgress = 0.05f + 0.50f * (idx.toFloat() / total.toFloat())
                        )
                    }
                }
                burst.addAll(captured)
                if (burst.isEmpty()) {
                    finishCapture(null, "Burst capture returned 0 frames")
                    return@launch
                }

                val srcW = burst[0].width
                val srcH = burst[0].height
                val scale = min(2.0f, 7680f / maxOf(srcW, srcH).toFloat()).coerceAtLeast(1.5f)
                val outW = (srcW * scale).toInt()
                val outH = (srcH * scale).toInt()

                _uiState.update {
                    it.copy(
                        processingTitle = "C++ NDK Aligning ${burst.size} frames -> ${outW}x${outH} Super-Res...",
                        processingProgress = 0.65f
                    )
                }

                val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val ok = NativeImageEngine.nativeSuperResolveBurst(
                    inputBitmaps = burst.toTypedArray(),
                    outputBitmap = outBitmap,
                    detailStrength = 1.25f
                )

                _uiState.update {
                    it.copy(processingTitle = "Applying ${state.colorProfile.label} & Encoding...", processingProgress = 0.90f)
                }

                val finalBitmap = if (ok) applyColorProfile(outBitmap, state.colorProfile) else outBitmap
                val uri = mediaExport.saveBitmap(finalBitmap, state.outputFormat, "LUMINA_8K_${burst.size}F")

                if (finalBitmap !== outBitmap) finalBitmap.recycle()
                outBitmap.recycle()
                finishCapture(uri, "Saved ${burst.size}-Frame Super-Res (${outW}×${outH})")
            } catch (e: Exception) {
                finishCapture(null, "Super-Res Error: ${e.message}")
            } finally {
                burst.forEach { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun runPortrait8FrameCapture() {
        val state = _uiState.value
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Portrait 8F: Capturing 4 High-Res frames...",
                    processingProgress = 0.05f
                )
            }
            val hiResFrames = mutableListOf<Bitmap>()
            val depthFrames = mutableListOf<Bitmap>()
            try {
                hiResFrames.addAll(
                    cameraController.captureFrameBurst(
                        frameCount = 4,
                        disableIspSharpening = true,
                        focusOffsetSweep = false,
                        maxDecodeDimension = 2048
                    ) { idx, _ ->
                        _uiState.update {
                            it.copy(
                                processingTitle = "Portrait: High-Res Detail frame $idx/4...",
                                processingProgress = 0.05f + idx * 0.08f
                            )
                        }
                    }
                )

                depthFrames.addAll(
                    cameraController.captureFrameBurst(
                        frameCount = 4,
                        disableIspSharpening = false,
                        focusOffsetSweep = true,
                        maxDecodeDimension = 2048
                    ) { idx, _ ->
                        _uiState.update {
                            it.copy(
                                processingTitle = "Portrait: Depth-Field frame $idx/4...",
                                processingProgress = 0.37f + idx * 0.07f
                            )
                        }
                    }
                )

                if (hiResFrames.isEmpty()) {
                    finishCapture(null, "Portrait capture failed")
                    return@launch
                }

                val w = hiResFrames[0].width
                val h = hiResFrames[0].height

                _uiState.update {
                    it.copy(
                        processingTitle = "AI Hair-Strand Segmentation & Guided Matting...",
                        processingProgress = 0.72f
                    )
                }
                val mask = aiAnalyzer.generatePortraitMask(hiResFrames[0])

                _uiState.update {
                    it.copy(
                        processingTitle = "C++ Optical Bokeh (f/${String.format("%.1f", state.portraitFStop)})...",
                        processingProgress = 0.85f
                    )
                }

                val portraitOut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                NativeImageEngine.nativeProcessPortrait8Frame(
                    hiResFrames = hiResFrames.toTypedArray(),
                    depthFrames = depthFrames.toTypedArray(),
                    maskData = mask.confidence,
                    maskWidth = mask.width,
                    maskHeight = mask.height,
                    outputBitmap = portraitOut,
                    fStop = state.portraitFStop
                )

                val graded = applyColorProfile(portraitOut, state.colorProfile)
                val uri = mediaExport.saveBitmap(graded, state.outputFormat, "LUMINA_PORTRAIT_8F")

                if (graded !== portraitOut) graded.recycle()
                portraitOut.recycle()
                finishCapture(uri, "Saved 8-Frame Pro Portrait (f/${String.format("%.1f", state.portraitFStop)})")
            } catch (e: Exception) {
                finishCapture(null, "Portrait Error: ${e.message}")
            } finally {
                hiResFrames.forEach { if (!it.isRecycled) it.recycle() }
                depthFrames.forEach { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun toggleVideoRecording() {
        val state = _uiState.value
        if (!state.isRecordingVideo) {
            val file = mediaExport.createVideoOutputFile()
            val started = cameraController.startVideoRecording(
                outputFile = file,
                bitrateMbps = state.videoBitrateMbps,
                logEnabled = state.logVideoEnabled,
                onError = { showToast(it) }
            )
            if (started) {
                _uiState.update { it.copy(isRecordingVideo = true, recordingElapsedSec = 0) }
                recordingTimerJob?.cancel()
                recordingTimerJob = viewModelScope.launch {
                    while (isActive) {
                        delay(1000L)
                        _uiState.update { it.copy(recordingElapsedSec = it.recordingElapsedSec + 1) }
                    }
                }
            }
        } else {
            recordingTimerJob?.cancel()
            val file = cameraController.stopVideoRecording { showToast(it) }
            _uiState.update { it.copy(isRecordingVideo = false, recordingElapsedSec = 0) }
            if (file != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    val uri = mediaExport.publishVideoToMediaStore(file)
                    finishCapture(uri, "Saved Cinematic ${if (state.logVideoEnabled) "LOG " else ""}${state.videoBitrateMbps}Mbps Video")
                }
            }
        }
    }

    private fun applyColorProfile(src: Bitmap, profile: ColorProfile): Bitmap {
        if (profile == ColorProfile.APPLE_NATURAL) return src
        val dst = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        NativeImageEngine.nativeApplyColorGrade(
            srcBitmap = src,
            dstBitmap = dst,
            exposure = 0f,
            contrast = 0f,
            highlights = 0f,
            shadows = 0f,
            temperature = 0f,
            tint = 0f,
            saturation = 0f,
            vibrance = 0f,
            sharpness = 0f,
            vignette = 0f,
            lutPreset = profile.lutIndex
        )
        return dst
    }

    private fun finishCapture(uri: Uri?, message: String) {
        _uiState.update {
            it.copy(
                isProcessing = false,
                processingProgress = 0f,
                processingTitle = "",
                lastSavedUri = uri ?: it.lastSavedUri,
                statusToast = message
            )
        }
        refreshGallery()
        viewModelScope.launch {
            delay(3000L)
            _uiState.update { if (it.statusToast == message) it.copy(statusToast = null) else it }
        }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(statusToast = message) }
        viewModelScope.launch {
            delay(2800L)
            _uiState.update { if (it.statusToast == message) it.copy(statusToast = null) else it }
        }
    }

    fun refreshGallery() {
        viewModelScope.launch(Dispatchers.IO) {
            val items = mediaExport.loadGalleryMedia()
            _galleryItems.value = items
        }
    }

    override fun onCleared() {
        super.onCleared()
        cameraController.closeCamera()
        cameraController.stopBackgroundThread()
        aiAnalyzer.close()
    }
}
