package com.luminapro.camera.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.Manifest
import android.annotation.SuppressLint
import android.content.IntentSender
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import android.net.Uri
import android.util.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.luminapro.camera.ai.AiVisionAnalyzer
import com.luminapro.camera.engine.CapturedHdrFrame
import com.luminapro.camera.engine.AudioMeterAndMicManager
import com.luminapro.camera.engine.ProCamera2Controller
import com.luminapro.camera.gpu.CubeLutData
import com.luminapro.camera.gpu.CubeLutManager
import com.luminapro.camera.model.*
import com.luminapro.camera.nativebridge.NativeImageEngine
import android.media.AudioManager
import android.media.ToneGenerator
import com.luminapro.camera.storage.CameraPreferencesManager
import com.luminapro.camera.storage.FilmBorderMetadata
import com.luminapro.camera.storage.FilmBorderRenderer
import com.luminapro.camera.storage.InAppUpdateManager
import com.luminapro.camera.storage.LivePanoramaStitcher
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
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    val cameraController = ProCamera2Controller(application)
    val mediaExport = MediaExportManager(application)
    val aiAnalyzer = AiVisionAnalyzer()
    val cubeLutManager = CubeLutManager(application)
    val audioMeterManager = AudioMeterAndMicManager(application)
    val prefsManager = CameraPreferencesManager(application)
    val updateManager = InAppUpdateManager(application)

    private val _activeCustomLutData = MutableStateFlow<CubeLutData?>(null)
    val activeCustomLutData: StateFlow<CubeLutData?> = _activeCustomLutData.asStateFlow()

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _galleryItems = MutableStateFlow<List<GalleryMediaItem>>(emptyList())
    val galleryItems: StateFlow<List<GalleryMediaItem>> = _galleryItems.asStateFlow()

    private val _selectedGalleryItem = MutableStateFlow<GalleryMediaItem?>(null)
    val selectedGalleryItem: StateFlow<GalleryMediaItem?> = _selectedGalleryItem.asStateFlow()

    private var lastAutoCaptureTimeMs: Long = 0L
    @Volatile
    private var isRefreshingGallery: Boolean = false
    private var recordingTimerJob: Job? = null
    private var recordingVuJob: Job? = null
    private var timelapseTimerJob: Job? = null
    private var selfTimerJob: Job? = null
    private var burstCaptureJob: Job? = null
    private var panoramaJob: Job? = null
    private val panoramaStitcher = LivePanoramaStitcher(maxFrames = 10)
    private var focusRackJob: Job? = null
    @Volatile
    private var stopLongExposureEarly: Boolean = false
    private var starShotTimerJob: Job? = null
    @Volatile
    private var stopStarShotEarly: Boolean = false
    private var focusFadeJob: Job? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var pipSurfaceTexture: SurfaceTexture? = null
    var onRequestPipSnapshot: (((Bitmap?) -> Unit) -> Unit)? = null
    private var onPreviewGeometryReady: ((Size, Int) -> Unit)? = null

    private var evSwipeFloatAccumulator: Float = 0f

    init {
        // Part 13: Restore persistent camera settings & C1/C2/C3 presets immediately!
        _uiState.update { base ->
            prefsManager.applyPersistentState(base).copy(
                customPresets = prefsManager.listPresetSummaries()
            )
        }
        refreshCustomLuts(restoreSavedSelection = true)
        refreshMicrophones()
        audioMeterManager.updateAudioConfig(_uiState.value.audioConfig)
        viewModelScope.launch(Dispatchers.IO) {
            cleanupStaleTempCacheDirs()
            delay(350L)
            refreshGallery()
        }
        viewModelScope.launch {
            delay(1800L)
            checkUpdateOnAppOpen()
        }
        cameraController.onLiveTelemetry = { telemetry ->
            _uiState.update { s ->
                val fe = s.focusExposure
                val resolvedStatus = when {
                    fe.isAeAfLocked -> FocusStatus.LOCKED
                    else -> telemetry.focusStatus
                }
                s.copy(
                    focusExposure = fe.copy(
                        focusStatus = resolvedStatus,
                        liveIso = telemetry.iso,
                        liveExposureNs = telemetry.exposureTimeNs,
                        liveFocusDiopter = telemetry.focusDiopter,
                        isLowLightBoostActive = telemetry.isLowLightBoostActive,
                        activePhysicalLensId = telemetry.activePhysicalLensId,
                        activeFocalLength35mm = telemetry.activeFocalLength35mm
                    )
                )
            }
        }
    }

    fun onSurfaceAvailable(
        surfaceTexture: SurfaceTexture,
        explicitCameraId: String? = null,
        initialZoomRatio: Float = 1.0f,
        onGeometryReady: (previewSize: Size, sensorOrientation: Int) -> Unit = { _, _ -> }
    ) {
        activeSurfaceTexture = surfaceTexture
        onPreviewGeometryReady = onGeometryReady
        val s = _uiState.value
        cameraController.openCamera(
            surfaceTexture = surfaceTexture,
            front = s.isFrontCamera,
            useMaxSensor = s.useMaxSensorArea,
            explicitCameraId = explicitCameraId,
            initialZoomRatio = initialZoomRatio,
            onReady = { caps, previewSize, sensorOri ->
                evSwipeFloatAccumulator = 0f
                val defaultLens = caps.availableLenses.firstOrNull {
                    it.cameraId == caps.activeCameraId && abs(it.zoomRatio - initialZoomRatio) < 0.25f
                } ?: caps.availableLenses.firstOrNull { it.label == "1x" } ?: caps.availableLenses.firstOrNull()

                _uiState.update {
                    it.copy(
                        capabilities = caps,
                        selectedLensId = defaultLens?.id ?: it.selectedLensId,
                        zoomRatio = initialZoomRatio.coerceIn(caps.minZoom, caps.maxZoom),
                        focusExposure = it.focusExposure.copy(
                            evMin = caps.evMin,
                            evMax = caps.evMax,
                            evStep = caps.evStep,
                            evIndex = 0,
                            isAeAfLocked = false,
                            isVisible = false,
                            activePhysicalLensId = caps.activeCameraId,
                            activeFocalLength35mm = caps.activeLensFocal35mm
                        )
                    )
                }
                onGeometryReady(previewSize, sensorOri)
            },
            onError = { msg -> showToast(msg) }
        )
    }

    fun onPipSurfaceTextureAvailable(st: SurfaceTexture) {
        pipSurfaceTexture = st
    }

    fun onSurfaceDestroyed() {
        cameraController.closeCamera()
        cameraController.stopBackgroundThread()
        activeSurfaceTexture = null
        pipSurfaceTexture = null
        _uiState.update { it.copy(isDualCamStreamActive = false) }
    }

    fun setMode(mode: CaptureMode) {
        _uiState.update { s ->
            val mc = s.modeCustomization
            if (!mc.deepCustomizationEnabled) {
                return@update s.copy(mode = mode, showProDrawer = (mode == CaptureMode.PRO))
            }
            when (mode) {
                CaptureMode.PHOTO -> s.copy(
                    mode = mode,
                    showProDrawer = false,
                    colorProfile = mc.defaultPhotoProfile,
                    outputFormat = mc.defaultPhotoFormat,
                    filmBorderStyle = mc.defaultPhotoBorder
                )
                CaptureMode.NIGHT -> s.copy(
                    mode = mode,
                    showProDrawer = false,
                    nightProfile = mc.defaultNightProfile,
                    ultraHdrEnabled = mc.defaultNightUltraHdr
                )
                CaptureMode.SUPER_RES_8K -> s.copy(
                    mode = mode,
                    showProDrawer = false,
                    superResFrameCount = mc.defaultSuperResFrames,
                    hdrBracketingEnabled = mc.defaultSuperResHdr
                )
                CaptureMode.PORTRAIT_8F -> s.copy(
                    mode = mode,
                    showProDrawer = false,
                    portraitFStop = mc.defaultPortraitFStop,
                    portraitBokehStyle = mc.defaultPortraitBokeh
                )
                CaptureMode.CINEMATIC_VIDEO -> s.copy(
                    mode = mode,
                    showProDrawer = false,
                    videoResolution = mc.defaultCineResolution,
                    videoFps = mc.defaultCineFps,
                    videoDynamicRange = mc.defaultCineDynamicRange,
                    videoBitrateMbps = mc.defaultCineBitrateMbps
                )
                CaptureMode.TIMELAPSE -> s.copy(
                    mode = mode,
                    showProDrawer = false,
                    timelapseInterval = mc.defaultTimelapseInterval
                )
                CaptureMode.LONG_EXPOSURE -> s.copy(
                    mode = mode,
                    showProDrawer = false,
                    longExposureStyle = mc.defaultLongExpStyle,
                    longExposureFrames = mc.defaultLongExpFrames
                )
                CaptureMode.PRO -> s.copy(
                    mode = mode,
                    showProDrawer = true,
                    cinemaShutterAngle = mc.defaultProShutterAngle
                )
            }
        }
        val stateNow = _uiState.value
        val logActive = (mode == CaptureMode.CINEMATIC_VIDEO && stateNow.logVideoEnabled)
        val llbActive = (mode == CaptureMode.NIGHT && stateNow.lowLightBoostEnabled)
        cameraController.updateControls(logToneCurve = logActive, lowLightBoostEnabled = llbActive)
        if (mode == CaptureMode.CINEMATIC_VIDEO) {
            refreshMicrophones()
            if (!stateNow.isRecordingVideo) startAudioPreviewMeter()
            applyCinemaShutterAngleIfNeeded(stateNow.cinemaShutterAngle, stateNow.videoFps)
        } else {
            stopAudioPreviewMeter()
        }
        persistSettingsNow()
    }

    fun cycleOutputFormat() {
        val caps = _uiState.value.capabilities
        val next = when (_uiState.value.outputFormat) {
            OutputFormat.JPEG -> OutputFormat.HEIC
            OutputFormat.HEIC -> if (caps.supportsRawDng) OutputFormat.RAW_DNG else OutputFormat.JPEG
            OutputFormat.RAW_DNG -> if (caps.supportsRawDng) OutputFormat.RAW_PLUS_JPEG else OutputFormat.JPEG
            OutputFormat.RAW_PLUS_JPEG -> OutputFormat.JPEG
        }
        _uiState.update { it.copy(outputFormat = next) }
        persistSettingsNow()
        showToast("Format: ${next.label}")
    }

    fun toggleVolumeButtonShutter() {
        val next = !_uiState.value.volumeButtonShutterEnabled
        _uiState.update { it.copy(volumeButtonShutterEnabled = next) }
        persistSettingsNow()
        showToast(if (next) "Volume Button Shutter ON" else "Volume Button Shutter OFF")
    }

    fun cycleColorProfile() {
        val values = ColorProfile.entries
        val next = values[(_uiState.value.colorProfile.ordinal + 1) % values.size]
        setColorProfile(next)
    }

    fun setColorProfile(profile: ColorProfile) {
        _uiState.update { it.copy(colorProfile = profile) }
        persistSettingsNow()
        showToast("Color Profile: ${profile.label}")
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
        activeSurfaceTexture?.let { st ->
            onSurfaceAvailable(st, onGeometryReady = onPreviewGeometryReady ?: { _, _ -> })
        }
        val caps = _uiState.value.capabilities
        val label = if (next) {
            "Full Sensor ${String.format("%.0f", caps.maxSensorMegapixels)}MP (${caps.maxSensorWidth}×${caps.maxSensorHeight})"
        } else {
            "Standard ${String.format("%.0f", caps.standardMegapixels)}MP Mode"
        }
        showToast(label)
    }

    fun toggleHdrBracketing() {
        val next = !_uiState.value.hdrBracketingEnabled
        _uiState.update { it.copy(hdrBracketingEnabled = next) }
        showToast(if (next) "Multi-Exposure HDR Bracket ON (-2 to +2 EV)" else "Single-Exposure Detail Stack")
    }

    fun toggleUltraHdr() {
        val next = !_uiState.value.ultraHdrEnabled
        _uiState.update { it.copy(ultraHdrEnabled = next) }
        showToast(if (next) "Ultra HDR Gainmap ON (OLED HDR Highlights)" else "Standard 8-Bit SDR Output")
    }

    fun setNightProfile(profile: NightProfile) {
        _uiState.update { it.copy(nightProfile = profile) }
        persistSettingsNow()
        showToast("Night Mode: ${profile.label}")
    }

    fun toggleLowLightBoost() {
        val next = !_uiState.value.lowLightBoostEnabled
        _uiState.update { it.copy(lowLightBoostEnabled = next) }
        val hwApply = next && (_uiState.value.mode == CaptureMode.NIGHT)
        cameraController.updateControls(lowLightBoostEnabled = hwApply)
        showToast(if (next) "Low Light Boost Preview ON" else "Low Light Boost Preview OFF")
    }

    fun toggleCameraFacing() {
        val next = !_uiState.value.isFrontCamera
        _uiState.update {
            it.copy(
                isFrontCamera = next,
                lockedPersonId = null,
                zoomRatio = 1f,
                focusExposure = it.focusExposure.copy(isVisible = false, isAeAfLocked = false, evIndex = 0)
            )
        }
        activeSurfaceTexture?.let { st ->
            onSurfaceAvailable(st, onGeometryReady = onPreviewGeometryReady ?: { _, _ -> })
        }
    }

    fun setZoom(zoom: Float) {
        val caps = _uiState.value.capabilities
        val clamped = zoom.coerceIn(caps.minZoom, caps.maxZoom)
        _uiState.update { it.copy(zoomRatio = clamped) }
        cameraController.updateControls(zoomRatio = clamped)
    }

    // =========================================================================
    // PART 6: REAL MULTI-LENS OPTICAL SWITCHING + HYBRID PRO AE + 10-BIT 4K60 VIDEO
    // =========================================================================
    fun selectLens(lens: CameraLensOption) {
        val currentCamId = cameraController.getCurrentCameraId()
        _uiState.update {
            it.copy(
                selectedLensId = lens.id,
                zoomRatio = lens.zoomRatio
            )
        }
        if (lens.isPhysicalSwitch && lens.cameraId != currentCamId) {
            val st = activeSurfaceTexture ?: return
            onSurfaceAvailable(
                surfaceTexture = st,
                explicitCameraId = lens.cameraId,
                initialZoomRatio = lens.zoomRatio,
                onGeometryReady = onPreviewGeometryReady ?: { _, _ -> }
            )
            showToast("Optical Lens: ${lens.lensTag} (${lens.focalLength35mm}mm)")
        } else {
            setZoom(lens.zoomRatio)
            showToast("${lens.lensTag} ${lens.label} (${lens.focalLength35mm}mm)")
        }
    }

    fun setExposurePriorityMode(mode: ExposurePriorityMode) {
        val fe = _uiState.value.focusExposure
        val current = _uiState.value.manualParams
        // Seed manual ISO & Shutter from live metered values so switching AUTO -> S/ISO/M has zero brightness jump!
        val seededIso = fe.liveIso ?: current.iso
        val seededExp = fe.liveExposureNs ?: current.shutterSpeedNs
        val updated = current.copy(
            exposureMode = mode,
            iso = seededIso,
            shutterSpeedNs = seededExp
        )
        updateManualParams(updated)
        showToast("Exposure: ${mode.fullLabel}")
    }

    fun cycleVideoDynamicRange() {
        val caps = _uiState.value.capabilities
        val options = buildList {
            add(VideoDynamicRange.SDR)
            add(VideoDynamicRange.LOG)
            if (caps.supports10BitLog) add(VideoDynamicRange.HLG10)
        }
        val curIdx = options.indexOf(_uiState.value.videoDynamicRange).coerceAtLeast(0)
        val next = options[(curIdx + 1) % options.size]
        _uiState.update { it.copy(videoDynamicRange = next) }
        if (_uiState.value.mode == CaptureMode.CINEMATIC_VIDEO) {
            cameraController.updateControls(logToneCurve = (next == VideoDynamicRange.LOG))
        }
        val msg = when (next) {
            VideoDynamicRange.HLG10 -> "10-Bit HLG10 HDR Video ON (HEVC Main10)"
            VideoDynamicRange.LOG -> "Flat Log Video Curve ON"
            VideoDynamicRange.SDR -> "Standard Rec.709 Video"
        }
        showToast(msg)
    }

    fun toggleVideoResolution() {
        val next = if (_uiState.value.videoResolution == VideoResolution.UHD_4K) {
            VideoResolution.FHD_1080P
        } else {
            VideoResolution.UHD_4K
        }
        val caps = _uiState.value.capabilities
        var fps = _uiState.value.videoFps
        if (fps == 60 && next == VideoResolution.UHD_4K && !caps.supports4k60Fps) {
            fps = 30
        }
        _uiState.update { it.copy(videoResolution = next, videoFps = fps) }
        persistSettingsNow()
        showToast("Video: ${next.label} ${fps}fps")
    }

    fun toggleVideoFps() {
        val state = _uiState.value
        val caps = state.capabilities
        val wants60 = (state.videoFps != 60)
        if (wants60) {
            val supported = if (state.videoResolution == VideoResolution.UHD_4K) {
                caps.supports4k60Fps
            } else {
                caps.supports1080p60Fps
            }
            if (!supported) {
                showToast("60fps not supported at ${state.videoResolution.label} on this lens")
                return
            }
        }
        val nextFps = if (wants60) 60 else 30
        _uiState.update { it.copy(videoFps = nextFps) }
        if (_uiState.value.mode == CaptureMode.CINEMATIC_VIDEO) {
            applyCinemaShutterAngleIfNeeded(_uiState.value.cinemaShutterAngle, nextFps)
        }
        persistSettingsNow()
        showToast("Video Frame Rate: ${nextFps}fps")
    }

    fun setSuperResFrames(count: Int) {
        _uiState.update { it.copy(superResFrameCount = count) }
    }

    fun setPortraitFStop(fStop: Float) {
        _uiState.update { it.copy(portraitFStop = fStop.coerceIn(1.4f, 16.0f)) }
    }

    fun setPortraitBokehStyle(style: BokehStyle) {
        _uiState.update { it.copy(portraitBokehStyle = style) }
        persistSettingsNow()
        showToast("Portrait Lens: ${style.label}")
    }

    fun cyclePortraitBokehStyle() {
        val entries = BokehStyle.entries
        val next = entries[(_uiState.value.portraitBokehStyle.ordinal + 1) % entries.size]
        _uiState.update { it.copy(portraitBokehStyle = next) }
        showToast("Portrait Lens: ${next.label}")
    }

    fun setVideoBitrate(mbps: Int) {
        _uiState.update { it.copy(videoBitrateMbps = mbps.coerceIn(25, 200)) }
    }

    fun toggleLogVideo() {
        cycleVideoDynamicRange()
    }

    fun toggleAiComposition() {
        val next = !_uiState.value.aiCompositionEnabled
        _uiState.update { it.copy(aiCompositionEnabled = next) }
        showToast(if (next) "AI Composition Auto-Shutter ON" else "AI Composition OFF")
    }

    fun toggleGrid() {
        _uiState.update { it.copy(showGrid = !it.showGrid) }
        persistSettingsNow()
    }

    // =========================================================================
    // PART 4: LIVE GPU VIEWFINDER TOGGLES (LUT, REC.709 ASSIST, PEAKING, ZEBRAS, HISTOGRAM)
    // =========================================================================
    fun toggleFocusPeaking() {
        val next = !_uiState.value.focusPeakingEnabled
        _uiState.update { it.copy(focusPeakingEnabled = next) }
        showToast(if (next) "GPU Focus Peaking ON (${_uiState.value.peakingColor.label})" else "Focus Peaking OFF")
    }

    fun cyclePeakingColor() {
        val entries = PeakingColor.entries
        val next = entries[(_uiState.value.peakingColor.ordinal + 1) % entries.size]
        _uiState.update { it.copy(peakingColor = next, focusPeakingEnabled = true) }
        showToast("Focus Peaking: ${next.label}")
    }

    fun toggleZebras() {
        val next = !_uiState.value.zebrasEnabled
        _uiState.update { it.copy(zebrasEnabled = next) }
        showToast(if (next) "Highlight Zebras ON (94% IRE)" else "Highlight Zebras OFF")
    }

    // =========================================================================
    // PART 12: CUSTOM .CUBE 3D LUT IMPORTER + FALSE COLOR + STEREO AUDIO VU & MIC
    // =========================================================================
    fun toggleFalseColor() {
        val next = !_uiState.value.falseColorEnabled
        _uiState.update { it.copy(falseColorEnabled = next) }
        showToast(if (next) "IRE False Color Scope ON" else "False Color Scope OFF")
    }

    fun refreshCustomLuts(restoreSavedSelection: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val luts = cubeLutManager.listSavedLuts()
            val savedId = if (restoreSavedSelection) prefsManager.getSavedCustomLutId() else null
            val targetItem = _uiState.value.activeCustomLut?.let { act -> luts.firstOrNull { it.id == act.id } }
                ?: savedId?.let { id -> luts.firstOrNull { it.id == id } }

            if (targetItem != null && _activeCustomLutData.value?.id != targetItem.id) {
                _activeCustomLutData.value = cubeLutManager.loadLutData(targetItem)
            } else if (targetItem == null) {
                _activeCustomLutData.value = null
            }

            _uiState.update { s ->
                s.copy(customLuts = luts, activeCustomLut = targetItem)
            }
        }
    }

    fun importCubeLutFromUri(uri: Uri, onImported: (CustomLutItem) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = cubeLutManager.importCubeFromUri(uri)
            res.onSuccess { item ->
                val data = cubeLutManager.loadLutData(item)
                val updatedList = cubeLutManager.listSavedLuts()
                _activeCustomLutData.value = data
                _uiState.update {
                    it.copy(
                        customLuts = updatedList,
                        activeCustomLut = item,
                        liveLutPreviewEnabled = true
                    )
                }
                withContext(Dispatchers.Main) {
                    showToast("Loaded .cube 3D LUT: ${item.name} (${item.size}³)")
                    onImported(item)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    showToast("LUT Import Failed: ${err.message ?: "Invalid .cube file"}")
                }
            }
        }
    }

    fun selectCustomLut(item: CustomLutItem?) {
        if (item == null) {
            _activeCustomLutData.value = null
            _uiState.update { it.copy(activeCustomLut = null) }
            showToast("Custom 3D LUT OFF")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val data = cubeLutManager.loadLutData(item)
            if (data != null) {
                _activeCustomLutData.value = data
                _uiState.update { it.copy(activeCustomLut = item, liveLutPreviewEnabled = true) }
                withContext(Dispatchers.Main) {
                    showToast("3D LUT Active: ${item.name} (${item.size}³)")
                }
            } else {
                withContext(Dispatchers.Main) { showToast("Could not decode .cube file") }
            }
        }
    }

    fun setCustomLutStrength(strength: Float) {
        _uiState.update { it.copy(customLutStrength = strength.coerceIn(0f, 1f)) }
        persistSettingsNow()
    }

    fun deleteCustomLut(item: CustomLutItem) {
        viewModelScope.launch(Dispatchers.IO) {
            cubeLutManager.deleteLut(item)
            if (_uiState.value.activeCustomLut?.id == item.id) {
                _activeCustomLutData.value = null
            }
            refreshCustomLuts()
            withContext(Dispatchers.Main) { showToast("Removed LUT: ${item.name}") }
        }
    }

    fun refreshMicrophones() {
        val mics = audioMeterManager.discoverMicrophones()
        _uiState.update { s ->
            val validSel = mics.firstOrNull { it.deviceId == s.selectedMicId } ?: mics.firstOrNull()
            val selId = validSel?.deviceId ?: -1
            audioMeterManager.setPreferredMic(selId)
            s.copy(availableMics = mics, selectedMicId = selId)
        }
    }

    fun cycleMicrophone() {
        val mics = audioMeterManager.discoverMicrophones()
        if (mics.isEmpty()) return
        val curIdx = mics.indexOfFirst { it.deviceId == _uiState.value.selectedMicId }.coerceAtLeast(0)
        val next = mics[(curIdx + 1) % mics.size]
        audioMeterManager.setPreferredMic(next.deviceId)
        _uiState.update { it.copy(availableMics = mics, selectedMicId = next.deviceId) }
        showToast("Mic Input: ${next.label}")
    }

    fun startAudioPreviewMeter() {
        if (_uiState.value.mode != CaptureMode.CINEMATIC_VIDEO || _uiState.value.isRecordingVideo) return
        audioMeterManager.startPreviewMetering { levels ->
            _uiState.update { it.copy(audioMeter = levels) }
        }
    }

    fun stopAudioPreviewMeter() {
        audioMeterManager.stopPreviewMetering()
        _uiState.update { it.copy(audioMeter = AudioMeterState()) }
    }

    // =========================================================================
    // PART 13: PERSISTENT SETTINGS + C1/C2/C3 PRESETS + SELF-TIMER + 4K TIMELAPSE + FILM BORDER
    // =========================================================================
    private fun persistSettingsNow() {
        prefsManager.savePersistentState(_uiState.value)
    }

    fun cycleSelfTimer() {
        val entries = SelfTimerOption.entries
        val next = entries[(_uiState.value.selfTimer.ordinal + 1) % entries.size]
        _uiState.update { it.copy(selfTimer = next) }
        persistSettingsNow()
        showToast(if (next == SelfTimerOption.OFF) "Self-Timer OFF" else "Self-Timer: ${next.label}")
    }

    fun cancelSelfTimer() {
        selfTimerJob?.cancel()
        selfTimerJob = null
        _uiState.update { it.copy(countdownRemainingSec = 0, countdownTotalSec = 0) }
        showToast("Timer Cancelled")
    }

    fun setTimelapseInterval(interval: TimelapseInterval) {
        _uiState.update { it.copy(timelapseInterval = interval) }
        persistSettingsNow()
        showToast("Timelapse Interval: ${interval.label}")
    }

    fun cycleFilmBorderStyle() {
        val entries = FilmBorderStyle.entries
        val next = entries[(_uiState.value.filmBorderStyle.ordinal + 1) % entries.size]
        _uiState.update { it.copy(filmBorderStyle = next) }
        persistSettingsNow()
        showToast("Film Border: ${next.label}")
    }

    fun saveCustomPreset(slot: Int) {
        val payload = prefsManager.savePresetSlot(slot, _uiState.value)
        _uiState.update {
            it.copy(
                activePresetSlot = slot,
                customPresets = prefsManager.listPresetSummaries()
            )
        }
        showToast("Saved C$slot: ${payload.mode.label} • ${payload.colorProfile.label}")
    }

    fun recallCustomPreset(slot: Int) {
        val preset = prefsManager.loadPresetSlot(slot)
        val matchedLut = preset.customLutId?.let { id -> _uiState.value.customLuts.firstOrNull { it.id == id } }

        _uiState.update { s ->
            s.copy(
                activePresetSlot = slot,
                mode = preset.mode,
                showProDrawer = (preset.mode == CaptureMode.PRO),
                outputFormat = preset.outputFormat,
                colorProfile = preset.colorProfile,
                activeCustomLut = matchedLut,
                customLutStrength = preset.customLutStrength,
                hudStyle = preset.hudStyle,
                manualParams = preset.manualParams,
                portraitFStop = preset.portraitFStop,
                portraitBokehStyle = preset.portraitBokehStyle,
                videoResolution = preset.videoResolution,
                videoFps = preset.videoFps,
                videoDynamicRange = preset.videoDynamicRange,
                videoBitrateMbps = preset.videoBitrateMbps,
                focusPeakingEnabled = preset.focusPeakingEnabled,
                zebrasEnabled = preset.zebrasEnabled,
                falseColorEnabled = preset.falseColorEnabled,
                filmBorderStyle = preset.filmBorderStyle,
                nightProfile = preset.nightProfile,
                hdrBracketingEnabled = preset.hdrBracketingEnabled,
                ultraHdrEnabled = preset.ultraHdrEnabled,
                focusExposure = s.focusExposure.copy(evIndex = preset.manualParams.evCompensation)
            )
        }

        if (matchedLut != null) {
            viewModelScope.launch(Dispatchers.IO) {
                _activeCustomLutData.value = cubeLutManager.loadLutData(matchedLut)
            }
        } else {
            _activeCustomLutData.value = null
        }

        val logActive = (preset.mode == CaptureMode.CINEMATIC_VIDEO && preset.videoDynamicRange == VideoDynamicRange.LOG)
        val llbActive = (preset.mode == CaptureMode.NIGHT && _uiState.value.lowLightBoostEnabled)
        cameraController.updateControls(
            manualParams = preset.manualParams,
            logToneCurve = logActive,
            lowLightBoostEnabled = llbActive
        )
        if (preset.mode == CaptureMode.CINEMATIC_VIDEO) {
            refreshMicrophones()
            startAudioPreviewMeter()
        } else {
            stopAudioPreviewMeter()
        }
        persistSettingsNow()
        showToast("Recalled ${preset.title} (${preset.colorProfile.label})")
    }

    private fun playTimerBeep(finalBeep: Boolean) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_SYSTEM, 70)
            tg.startTone(
                if (finalBeep) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP,
                if (finalBeep) 130 else 75
            )
            viewModelScope.launch {
                delay(180L)
                try { tg.release() } catch (_: Exception) {}
            }
        } catch (_: Exception) {
        }
    }

    private fun toggleTimelapseRecording() {
        val state = _uiState.value
        if (!state.isRecordingTimelapse) {
            if (!hasSafeFreeStorageMb(250L)) {
                showToast("Low free storage — free at least 250MB before Timelapse")
                return
            }
            audioMeterManager.stopPreviewMetering()
            val file = mediaExport.createVideoOutputFile(prefix = "LUMINA_TL")
            val started = cameraController.startTimelapseRecording(
                outputFile = file,
                intervalSeconds = state.timelapseInterval.seconds,
                resolution = state.videoResolution,
                bitrateMbps = state.videoBitrateMbps.coerceAtMost(120),
                onError = { showToast(it) }
            )
            if (started) {
                val intervalSec = state.timelapseInterval.seconds
                val startMs = System.currentTimeMillis()
                _uiState.update {
                    it.copy(
                        isRecordingTimelapse = true,
                        timelapseElapsedSec = 0,
                        timelapseFramesCaptured = 1
                    )
                }
                timelapseTimerJob?.cancel()
                timelapseTimerJob = viewModelScope.launch {
                    while (isActive) {
                        delay(250L)
                        val elapsedSecFloat = (System.currentTimeMillis() - startMs) / 1000f
                        val frames = (elapsedSecFloat / intervalSec).toInt().coerceAtLeast(1)
                        _uiState.update {
                            it.copy(
                                timelapseElapsedSec = elapsedSecFloat.toInt(),
                                timelapseFramesCaptured = frames
                            )
                        }
                    }
                }
            }
        } else {
            timelapseTimerJob?.cancel()
            val capturedFrames = state.timelapseFramesCaptured
            val file = cameraController.stopVideoRecording { showToast(it) }
            _uiState.update {
                it.copy(
                    isRecordingTimelapse = false,
                    timelapseElapsedSec = 0,
                    timelapseFramesCaptured = 0
                )
            }
            if (file != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    val uri = mediaExport.publishVideoToMediaStore(file)
                    val outSec = capturedFrames / 30f
                    finishCapture(
                        uri,
                        String.format(
                            "Saved %s Timelapse (%d frames → %.1fs @ 30fps)",
                            state.videoResolution.label,
                            capturedFrames,
                            outSec
                        )
                    )
                }
            }
        }
    }

    fun toggleHistogram() {
        cycleCinemaScopeMode()
    }

    // =========================================================================
    // PART 14: BROADCAST SCOPES + ANAMORPHIC DESQUEEZE + 180° SHUTTER ANGLE + BURST
    // =========================================================================
    fun cycleCinemaScopeMode() {
        val entries = CinemaScopeMode.entries
        val next = entries[(_uiState.value.scopeMode.ordinal + 1) % entries.size]
        _uiState.update {
            it.copy(
                scopeMode = next,
                showHistogram = (next != CinemaScopeMode.OFF)
            )
        }
        persistSettingsNow()
        showToast("Scope: ${next.label}")
    }

    fun onLiveWaveformUpdated(wave: WaveformData) {
        _uiState.update { it.copy(waveform = wave) }
    }

    fun onLiveVectorscopeUpdated(vec: VectorscopeData) {
        _uiState.update { it.copy(vectorscope = vec) }
    }

    fun cycleAnamorphicMode() {
        val entries = AnamorphicMode.entries
        val next = entries[(_uiState.value.anamorphicMode.ordinal + 1) % entries.size]
        _uiState.update { it.copy(anamorphicMode = next) }
        persistSettingsNow()
        showToast("Anamorphic Desqueeze: ${next.label}")
    }

    fun cycleCinemaShutterAngle() {
        val entries = CinemaShutterAngle.entries
        val next = entries[(_uiState.value.cinemaShutterAngle.ordinal + 1) % entries.size]
        _uiState.update { it.copy(cinemaShutterAngle = next) }
        applyCinemaShutterAngleIfNeeded(next, _uiState.value.videoFps)
        persistSettingsNow()
        val ns = next.shutterNsForFps(_uiState.value.videoFps)
        val desc = if (ns != null) {
            val denom = (1_000_000_000.0 / ns.coerceAtLeast(1L)).roundToInt()
            "Shutter Angle: ${next.label} (1/${denom}s @ ${_uiState.value.videoFps}fps)"
        } else {
            "Cinema Shutter Angle: AUTO"
        }
        showToast(desc)
    }

    private fun applyCinemaShutterAngleIfNeeded(angle: CinemaShutterAngle, fps: Int) {
        val caps = _uiState.value.capabilities
        if (!caps.supportsManualExposureBracket) return
        val targetNs = angle.shutterNsForFps(fps)
        val current = _uiState.value.manualParams
        if (targetNs != null) {
            val clampedNs = targetNs.coerceIn(caps.exposureRangeNsMin, caps.exposureRangeNsMax)
            val seededIso = _uiState.value.focusExposure.liveIso ?: current.iso
            updateManualParams(
                current.copy(
                    exposureMode = ExposurePriorityMode.SHUTTER_PRIORITY,
                    shutterSpeedNs = clampedNs,
                    iso = seededIso
                )
            )
        } else if (current.exposureMode == ExposurePriorityMode.SHUTTER_PRIORITY) {
            updateManualParams(current.copy(exposureMode = ExposurePriorityMode.AUTO))
        }
    }

    fun startHoldBurstCapture() {
        val state = _uiState.value
        if (state.isProcessing || state.isBurstCapturing || state.isRecordingVideo || state.isRecordingTimelapse) return
        if (state.mode != CaptureMode.PHOTO && state.mode != CaptureMode.PRO) return

        _uiState.update { it.copy(isBurstCapturing = true, burstCaptureCount = 0) }
        burstCaptureJob?.cancel()
        focusRackJob?.cancel()
        val burstGroupId = (System.currentTimeMillis() / 1000L).toString().takeLast(6)
        burstCaptureJob = viewModelScope.launch(Dispatchers.Default) {
            var count = 0
            var lastUri: Uri? = null
            try {
                while (isActive && _uiState.value.isBurstCapturing && count < 20) {
                    val bmp = cameraController.captureSingleFastBurstFrame(maxDecodeDimension = 2600)
                    if (bmp != null) {
                        count++
                        _uiState.update { it.copy(burstCaptureCount = count) }
                        val graded = applyColorProfile(bmp, _uiState.value.colorProfile)
                        val saved = mediaExport.saveBitmap(
                            bitmap = graded,
                            format = OutputFormat.JPEG,
                            prefix = String.format("LUMINA_BURST_G%s_%02d", burstGroupId, count)
                        )
                        if (saved != null) lastUri = saved
                        if (graded !== bmp) graded.recycle()
                        bmp.recycle()
                    } else {
                        delay(80L)
                    }
                }
            } finally {
                val finalCount = count
                _uiState.update {
                    it.copy(
                        isBurstCapturing = false,
                        burstCaptureCount = 0,
                        lastSavedUri = lastUri ?: it.lastSavedUri
                    )
                }
                if (finalCount > 0) {
                    refreshGallery()
                    withContext(Dispatchers.Main) {
                        showToast("Saved High-Speed Burst ($finalCount photos)!")
                    }
                }
            }
        }
    }

    fun stopHoldBurstCapture() {
        if (!_uiState.value.isBurstCapturing) return
        _uiState.update { it.copy(isBurstCapturing = false) }
    }

    // =========================================================================
    // PART 15: CINEMA FOCUS RACK A <-> B PULL + LONG-EXPOSURE ND SIMULATOR + BURST PICKER
    // =========================================================================
    private fun currentLensDiopterOrDefault(): Float {
        val st = _uiState.value
        val maxD = st.capabilities.minFocusDistanceDiopters.coerceAtLeast(1.0f)
        val cur = st.manualParams.manualFocusDistance ?: st.focusExposure.liveFocusDiopter ?: (maxD * 0.25f)
        return cur.coerceIn(0f, maxD)
    }

    fun setFocusRackPointA() {
        val d = currentLensDiopterOrDefault()
        _uiState.update { it.copy(focusRack = it.focusRack.copy(pointADiopter = d)) }
        showToast(if (d < 0.12f) "Focus Point A set: ∞ Infinity" else String.format("Focus Point A set: %.2fD", d))
    }

    fun setFocusRackPointB() {
        val d = currentLensDiopterOrDefault()
        _uiState.update { it.copy(focusRack = it.focusRack.copy(pointBDiopter = d)) }
        showToast(if (d < 0.12f) "Focus Point B set: ∞ Infinity" else String.format("Focus Point B set: %.2fD", d))
    }

    fun clearFocusRack() {
        focusRackJob?.cancel()
        focusRackJob = null
        _uiState.update {
            it.copy(
                focusRack = FocusRackState(durationSec = it.focusRack.durationSec),
                manualParams = it.manualParams.copy(manualFocusDistance = null)
            )
        }
        cameraController.updateControls(manualParams = _uiState.value.manualParams)
        showToast("Focus Rack Cleared (AF Resumed)")
    }

    fun cycleFocusRackDuration() {
        val cur = _uiState.value.focusRack.durationSec
        val next = when {
            cur < 2.0f -> 2.5f
            cur < 3.5f -> 4.0f
            else -> 1.5f
        }
        _uiState.update { it.copy(focusRack = it.focusRack.copy(durationSec = next)) }
        showToast(String.format("Focus Rack Speed: %.1fs", next))
    }

    fun triggerFocusRackPull(toPointB: Boolean) {
        val st = _uiState.value
        val rack = st.focusRack
        if (!st.capabilities.supportsFocusDistanceControl) {
            showToast("Manual focus pull not supported on this lens")
            return
        }
        val ptA = rack.pointADiopter
        val ptB = rack.pointBDiopter
        if (ptA == null || ptB == null) {
            showToast("Set both Focus Point A and Point B first")
            return
        }

        val startD = if (toPointB) ptA else ptB
        val endD = if (toPointB) ptB else ptA
        val dirLabel = if (toPointB) "A → B" else "B → A"
        val durationMs = (rack.durationSec * 1000f).toLong().coerceIn(800L, 6000L)

        focusRackJob?.cancel()
        focusRackJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    focusRack = it.focusRack.copy(
                        isPulling = true,
                        pullProgress = 0f,
                        pullDirectionLabel = dirLabel
                    ),
                    manualParams = it.manualParams.copy(manualFocusDistance = startD)
                )
            }
            cameraController.setManualFocusDistanceFast(startD)
            val t0 = System.currentTimeMillis()
            try {
                while (isActive) {
                    val elapsed = System.currentTimeMillis() - t0
                    val linearT = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    // Smooth Cinema Cubic Ease-In-Out curve (gentle feather at start & landing!)
                    val easedT = if (linearT < 0.5f) {
                        4f * linearT * linearT * linearT
                    } else {
                        val f = -2f * linearT + 2f
                        1f - (f * f * f) / 2f
                    }
                    val curD = startD + (endD - startD) * easedT
                    cameraController.setManualFocusDistanceFast(curD)
                    _uiState.update {
                        it.copy(
                            focusRack = it.focusRack.copy(pullProgress = linearT),
                            manualParams = it.manualParams.copy(manualFocusDistance = curD)
                        )
                    }
                    if (linearT >= 1f) break
                    delay(16L)
                }
            } finally {
                _uiState.update {
                    it.copy(focusRack = it.focusRack.copy(isPulling = false, pullProgress = 0f))
                }
            }
        }
    }

    fun setLongExposureStyle(style: LongExposureStyle) {
        _uiState.update { it.copy(longExposureStyle = style) }
        showToast("Long Exposure: ${style.label}")
    }

    fun setLongExposureFrames(frames: LongExposureFrames) {
        _uiState.update { it.copy(longExposureFrames = frames) }
        showToast("Long Exposure: ${frames.label}")
    }

    fun stopLongExposureEarlyNow() {
        if (_uiState.value.isCapturingLongExposure) {
            stopLongExposureEarly = true
            showToast("Finishing Long Exposure...")
        }
    }

    private fun runLongExposureNdCapture() {
        if (!hasSafeFreeStorageMb(150L)) {
            showToast("Low free storage — free at least 150MB before Long Exposure")
            return
        }
        val state = _uiState.value
        val style = state.longExposureStyle
        val targetFrames = state.longExposureFrames.frameCount
        stopLongExposureEarly = false

        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    isCapturingLongExposure = true,
                    processingTitle = "${style.label} (0/$targetFrames)",
                    processingSubtitle = "Hold steady • Tap Shutter to finish early",
                    processingProgress = 0.04f
                )
            }

            var sessionHandle = 0L
            var refProxy: Bitmap? = null
            var outW = 0
            var outH = 0
            var merged = 0

            try {
                for (i in 0 until targetFrames) {
                    if (stopLongExposureEarly && merged >= 3) break
                    val frame = cameraController.captureSingleFastBurstFrame(maxDecodeDimension = 2600) ?: continue
                    try {
                        if (sessionHandle == 0L) {
                            outW = frame.width
                            outH = frame.height
                            sessionHandle = NativeImageEngine.nativeCreateLongExpSession(outW, outH, style.nativeMode)
                            if (sessionHandle == 0L) {
                                finishCapture(null, "Not enough free RAM for Long Exposure")
                                return@launch
                            }
                            refProxy = Bitmap.createScaledBitmap(frame, 480, ((480f * frame.height) / frame.width.coerceAtLeast(1)).roundToInt().coerceAtLeast(120), true)
                            NativeImageEngine.nativeAccumulateLongExpFrame(sessionHandle, frame, 0f, 0f)
                            merged++
                        } else {
                            var dx = 0f
                            var dy = 0f
                            val rp = refProxy
                            if (rp != null) {
                                val curProxy = Bitmap.createScaledBitmap(frame, rp.width, rp.height, true)
                                val outXY = FloatArray(2)
                                NativeImageEngine.nativeEstimateGradientShift(rp, curProxy, outXY)
                                curProxy.recycle()
                                dx = outXY[0] * (frame.width.toFloat() / rp.width.toFloat())
                                dy = outXY[1] * (frame.height.toFloat() / rp.height.toFloat())
                            }
                            NativeImageEngine.nativeAccumulateLongExpFrame(sessionHandle, frame, dx, dy)
                            merged++
                        }
                    } finally {
                        if (!frame.isRecycled) frame.recycle()
                    }

                    _uiState.update {
                        it.copy(
                            processingTitle = "${style.label} ($merged/$targetFrames)",
                            processingSubtitle = if (style == LongExposureStyle.LIGHT_TRAILS) "Painting light ribbons..." else "Smoothing water & motion...",
                            processingProgress = 0.08f + 0.80f * (merged.toFloat() / targetFrames.toFloat())
                        )
                    }
                    delay(if (targetFrames >= 30) 110L else 70L)
                }

                refProxy?.let { if (!it.isRecycled) it.recycle() }
                refProxy = null

                if (sessionHandle == 0L || merged == 0) {
                    finishCapture(null, "Long Exposure captured 0 frames")
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        processingTitle = "Finalizing ${style.label}...",
                        processingSubtitle = "Applying ${state.colorProfile.label}",
                        processingProgress = 0.92f
                    )
                }

                val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val ok = NativeImageEngine.nativeFinalizeLongExpSession(
                    sessionHandle = sessionHandle,
                    outputBitmap = outBmp,
                    trailGlowBoost = if (style == LongExposureStyle.LIGHT_TRAILS) (0.65f + state.betaUi.longExpNdStrength * 0.7f) else (state.betaUi.longExpNdStrength * 0.25f)
                )
                NativeImageEngine.nativeDestroyLongExpSession(sessionHandle)
                sessionHandle = 0L

                val finalBmp = if (ok) applyColorProfile(outBmp, state.colorProfile) else outBmp
                val prefix = if (style == LongExposureStyle.LIGHT_TRAILS) "LUMINA_TRAILS_${merged}F" else "LUMINA_ND_${merged}F"
                val uri = mediaExport.saveBitmap(
                    bitmap = finalBmp,
                    format = state.outputFormat,
                    prefix = prefix,
                    exifDescription = "${style.label} ($merged aligned frames)",
                    gpsLocation = resolveCurrentGpsLocationIfEnabled()
                )
                if (finalBmp !== outBmp) finalBmp.recycle()
                outBmp.recycle()

                _uiState.update { it.copy(isCapturingLongExposure = false) }
                finishCapture(uri, "Saved ${style.label} ($merged frames)!")
            } catch (e: Exception) {
                _uiState.update { it.copy(isCapturingLongExposure = false) }
                finishCapture(null, "Long Exposure Error: ${e.message}")
            } finally {
                stopLongExposureEarly = false
                refProxy?.let { if (!it.isRecycled) it.recycle() }
                if (sessionHandle != 0L) NativeImageEngine.nativeDestroyLongExpSession(sessionHandle)
                _uiState.update { it.copy(isCapturingLongExposure = false) }
            }
        }
    }

    /**
     * Part 15: Evaluates sharpness & exposure balance for every photo in a Burst Stack using C++17 NDK
     * and returns a map of URI -> composite quality score (higher = sharper & cleaner!).
     */
    suspend fun scoreBurstStackSharpness(items: List<GalleryMediaItem>): Map<Uri, Float> = withContext(Dispatchers.Default) {
        val scores = mutableMapOf<Uri, Float>()
        for (media in items) {
            val proxy = mediaExport.decodeThumbnailCached(media.uri, maxDimension = 540)
            if (proxy != null) {
                val m = FloatArray(4)
                NativeImageEngine.nativeComputeSharpnessAndExposure(proxy, m)
                val sharpness = m[0].coerceAtLeast(0f)
                val luma = m[1]
                val clip = m[2]
                val crush = m[3]
                val quality = sharpness * (1f - clip * 0.45f - crush * 0.45f) * (1f - abs(luma - 0.5f) * 0.4f)
                scores[media.uri] = quality
            } else {
                scores[media.uri] = 0f
            }
        }
        scores
    }

    fun deleteMediaBatch(
        uris: List<Uri>,
        onNeedConsent: (IntentSender) -> Unit,
        onComplete: (Int) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val (deleted, sender) = mediaExport.deleteMediaUris(uris)
            if (deleted > 0) refreshGallery()
            withContext(Dispatchers.Main) {
                if (sender != null) {
                    onNeedConsent(sender)
                } else {
                    onComplete(deleted)
                }
            }
        }
    }

    // =========================================================================
    // PART 16: PRO AUDIO GAIN/NR + DUAL-CAMERA PIP VLOGGING + GPS GEO-TAGGING
    // =========================================================================
    fun cycleAudioGainDb() {
        val steps = listOf(-6, 0, 6, 12)
        val cur = _uiState.value.audioConfig.gainDb
        val next = steps[(steps.indexOf(cur).coerceAtLeast(0) + 1) % steps.size]
        val updated = _uiState.value.audioConfig.copy(gainDb = next)
        _uiState.update { it.copy(audioConfig = updated) }
        audioMeterManager.updateAudioConfig(updated)
        persistSettingsNow()
        showToast("Mic Gain: ${if (next >= 0) "+$next" else "$next"} dB")
    }

    fun toggleAudioNoiseSuppressor() {
        val next = !_uiState.value.audioConfig.noiseSuppressorEnabled
        val updated = _uiState.value.audioConfig.copy(noiseSuppressorEnabled = next)
        _uiState.update { it.copy(audioConfig = updated) }
        audioMeterManager.updateAudioConfig(updated)
        persistSettingsNow()
        showToast(if (next) "Hardware Noise Suppressor ON" else "Raw Unprocessed Audio (NR OFF)")
    }

    fun toggleAudioWindFilter() {
        val next = !_uiState.value.audioConfig.windHighPassEnabled
        val updated = _uiState.value.audioConfig.copy(windHighPassEnabled = next)
        _uiState.update { it.copy(audioConfig = updated) }
        audioMeterManager.updateAudioConfig(updated)
        persistSettingsNow()
        showToast(if (next) "Wind High-Pass Filter (120Hz) ON" else "Wind Filter OFF")
    }

    fun cycleDualCamLayout() {
        val entries = DualCamLayout.entries
        val next = entries[(_uiState.value.dualCamLayout.ordinal + 1) % entries.size]
        if (next == DualCamLayout.OFF) {
            cameraController.closeSecondaryPipCamera()
            _uiState.update { it.copy(dualCamLayout = DualCamLayout.OFF, isDualCamStreamActive = false) }
            showToast("Dual-Camera PiP OFF")
            return
        }

        _uiState.update { it.copy(dualCamLayout = next) }
        if (_uiState.value.isDualCamStreamActive) {
            showToast("Dual-Cam Layout: ${next.label}")
            return
        }

        val st = pipSurfaceTexture
        if (st == null) {
            showToast("Dual-Cam GPU surface initializing...")
            return
        }
        cameraController.openSecondaryPipCamera(
            pipSurfaceTexture = st,
            onReady = {
                _uiState.update { it.copy(isDualCamStreamActive = true) }
                showToast("Dual-Cam Active: ${next.label}")
            },
            onError = { err ->
                _uiState.update { it.copy(dualCamLayout = DualCamLayout.OFF, isDualCamStreamActive = false) }
                showToast(err)
            }
        )
    }

    fun toggleGpsGeoTagging(hasLocationPermission: Boolean) {
        if (!hasLocationPermission) {
            _uiState.update { it.copy(gpsGeoTagEnabled = false) }
            persistSettingsNow()
            showToast("Grant Location permission to embed GPS EXIF tags")
            return
        }
        val next = !_uiState.value.gpsGeoTagEnabled
        _uiState.update { it.copy(gpsGeoTagEnabled = next) }
        persistSettingsNow()
        showToast(if (next) "EXIF GPS Geo-Tagging ON" else "EXIF GPS Geo-Tagging OFF")
    }

    @SuppressLint("MissingPermission")
    fun resolveCurrentGpsLocationIfEnabled(): Location? {
        if (!_uiState.value.gpsGeoTagEnabled) return null
        val ctx = getApplication<Application>()
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            providers.mapNotNull { p ->
                try { lm.getLastKnownLocation(p) } catch (_: Exception) { null }
            }.maxByOrNull { it.time }
        } catch (_: Exception) {
            null
        }
    }

    // =========================================================================
    // PART 20: APP MODE DEEP CUSTOMISATION + IN-APP UPDATE CHANNEL & SNOOZE TIMER
    // =========================================================================
    fun toggleModeDeepCustomization(enabled: Boolean) {
        _uiState.update {
            it.copy(modeCustomization = it.modeCustomization.copy(deepCustomizationEnabled = enabled))
        }
        persistSettingsNow()
        showToast(if (enabled) "App Mode Deep Customisation ON" else "App Mode Deep Customisation OFF")
    }

    fun updateModeCustomization(transform: (ModeCustomizationSettings) -> ModeCustomizationSettings) {
        _uiState.update { s ->
            s.copy(modeCustomization = transform(s.modeCustomization))
        }
        persistSettingsNow()
    }

    fun setUpdateChannel(channel: UpdateChannel) {
        _uiState.update { it.copy(updateChannel = channel) }
        persistSettingsNow()
        checkForUpdatesNow(forceShowPopup = false)
    }

    fun setUpdateFeedUrl(url: String) {
        _uiState.update { it.copy(updateFeedUrl = url.trim()) }
        persistSettingsNow()
    }

    fun setRemindAfterMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(1, 1440)
        _uiState.update { it.copy(remindAfterMinutes = clamped) }
        persistSettingsNow()
    }

    fun checkUpdateOnAppOpen() {
        val st = _uiState.value
        val now = System.currentTimeMillis()
        if (st.remindSnoozeUntilMs > now) return
        checkForUpdatesNow(forceShowPopup = false)
    }

    fun checkForUpdatesNow(forceShowPopup: Boolean) {
        val st = _uiState.value
        val curVerCode = try {
            val pkg = getApplication<Application>().packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                pkg.getPackageInfo(getApplication<Application>().packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pkg.getPackageInfo(getApplication<Application>().packageName, 0)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
        } catch (_: Exception) {
            1
        }

        viewModelScope.launch {
            val rel = updateManager.checkForUpdate(
                feedUrl = st.updateFeedUrl,
                channel = st.updateChannel,
                currentVersionCode = curVerCode
            )
            if (rel != null) {
                _uiState.update {
                    it.copy(
                        availableUpdate = rel,
                        showUpdatePopup = forceShowPopup || (System.currentTimeMillis() >= it.remindSnoozeUntilMs)
                    )
                }
            } else if (forceShowPopup) {
                showToast("App is up to date (${st.updateChannel.shortTag})")
            }
        }
    }

    fun dismissUpdateLater() {
        _uiState.update { it.copy(showUpdatePopup = false) }
    }

    // Timer-only snooze: sets remindSnoozeUntilMs = now + remindAfterMinutes * 60_000L
    fun scheduleRemindMeAfterMinutes() {
        val mins = _uiState.value.remindAfterMinutes.coerceIn(1, 1440)
        val untilMs = System.currentTimeMillis() + mins * 60_000L
        _uiState.update {
            it.copy(
                remindSnoozeUntilMs = untilMs,
                showUpdatePopup = false
            )
        }
        persistSettingsNow()
        showToast("Will remind in $mins min")
    }

    fun startInAppUpdateNow() {
        val rel = _uiState.value.availableUpdate ?: return
        if (_uiState.value.isDownloadingUpdate) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    showUpdatePopup = false,
                    isDownloadingUpdate = true,
                    updateDownloadProgress = 0.02f
                )
            }
            val ok = updateManager.downloadAndInstallApk(
                release = rel,
                onProgress = { frac ->
                    _uiState.update { it.copy(updateDownloadProgress = frac) }
                },
                onStatus = { msg -> showToast(msg) }
            )
            _uiState.update {
                it.copy(
                    isDownloadingUpdate = false,
                    updateDownloadProgress = 0f
                )
            }
            if (ok) {
                showToast("Installer ready for ${rel.releaseKind.label} ${rel.versionName}")
            }
        }
    }

    // =========================================================================
    // PART 17: LIVE PANORAMA STITCHER (HORIZONTAL SWEEP + OVERLAP BLENDING)
    // =========================================================================
    fun togglePanoramaCapture() {
        val cur = _uiState.value.panoramaState
        if (!cur.isActive) {
            startPanoramaSweep()
        } else {
            finishPanoramaSweep()
        }
    }

    private fun startPanoramaSweep() {
        if (_uiState.value.isProcessing || _uiState.value.isRecordingVideo || _uiState.value.isRecordingTimelapse) return
        panoramaStitcher.reset()
        _uiState.update {
            it.copy(
                panoramaState = PanoramaCaptureState(
                    isActive = true,
                    frameCount = 0,
                    maxFrames = 10,
                    accumulatedYawDeg = 0f,
                    sweepDirection = 0,
                    levelOk = true,
                    statusText = "Hold & pan slowly left or right"
                )
            )
        }
        panoramaJob?.cancel()
        panoramaJob = viewModelScope.launch(Dispatchers.Default) {
            while (isActive && _uiState.value.panoramaState.isActive && !panoramaStitcher.isFull) {
                val frame = cameraController.captureSingleFastBurstFrame(maxDecodeDimension = 1600)
                if (frame != null) {
                    val added = panoramaStitcher.addFrame(frame)
                    if (!added && !frame.isRecycled) {
                        frame.recycle()
                    }
                    val cnt = panoramaStitcher.frameCount
                    val yaw = panoramaStitcher.accumulatedYawDeg
                    val dir = panoramaStitcher.direction
                    val dirHint = when {
                        cnt == 0 -> "Hold & pan slowly left or right"
                        dir > 0 -> "Panning right (${String.format("%.0f°", yaw)}) · Tap Shutter to finish"
                        dir < 0 -> "Panning left (${String.format("%.0f°", yaw)}) · Tap Shutter to finish"
                        else -> "Keep panning smoothly..."
                    }
                    _uiState.update {
                        it.copy(
                            panoramaState = PanoramaCaptureState(
                                isActive = true,
                                frameCount = cnt,
                                maxFrames = 10,
                                accumulatedYawDeg = yaw,
                                sweepDirection = dir,
                                levelOk = true,
                                statusText = dirHint
                            )
                        )
                    }
                }
                delay(280L)
            }
            if (_uiState.value.panoramaState.isActive && panoramaStitcher.frameCount >= 2) {
                finishPanoramaSweep()
            }
        }
    }

    fun finishPanoramaSweep() {
        panoramaJob?.cancel()
        panoramaJob = null
        val cnt = panoramaStitcher.frameCount
        _uiState.update { it.copy(panoramaState = PanoramaCaptureState(isActive = false)) }
        if (cnt < 2) {
            panoramaStitcher.reset()
            showToast("Pan across at least 2 frames to stitch panorama")
            return
        }

        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Stitching Panorama ($cnt strips)...",
                    processingSubtitle = "Aligning & feather-blending horizontal frames",
                    processingProgress = 0.45f
                )
            }
            try {
                val stitched = panoramaStitcher.stitchPanoramaBitmap(maxOutputWidth = 4600)
                panoramaStitcher.reset()
                if (stitched != null) {
                    _uiState.update {
                        it.copy(
                            processingTitle = "Applying ${_uiState.value.colorProfile.label}...",
                            processingProgress = 0.85f
                        )
                    }
                    val graded = applyColorProfile(stitched, _uiState.value.colorProfile)
                    val uri = mediaExport.saveBitmap(
                        bitmap = graded,
                        format = _uiState.value.outputFormat,
                        prefix = "LUMINA_PANO_${cnt}F",
                        exifDescription = "Panorama ($cnt horizontal strips)",
                        gpsLocation = resolveCurrentGpsLocationIfEnabled()
                    )
                    if (graded !== stitched) graded.recycle()
                    stitched.recycle()
                    finishCapture(uri, "Saved Panorama (${cnt} strips)!")
                } else {
                    finishCapture(null, "Panorama stitching failed")
                }
            } catch (e: Exception) {
                panoramaStitcher.reset()
                finishCapture(null, "Panorama error: ${e.message}")
            }
        }
    }

    // =========================================================================
    // PART 18: MOTION PHOTO + ULTRA HDR HEIC + RAW DNG DEVELOP CONTROLS
    // =========================================================================
    fun toggleMotionPhoto() {
        val cur = _uiState.value.motionPhotoConfig
        val next = !cur.enabled
        _uiState.update { it.copy(motionPhotoConfig = cur.copy(enabled = next)) }
        showToast(if (next) "Motion Photo ON (${cur.clipDurationSec}s)" else "Motion Photo OFF")
    }

    // =========================================================================
    // PART 19: RELEASE & SETTINGS HARDENING
    // =========================================================================
    fun updateReleaseHardening(transform: (ReleaseHardeningConfig) -> ReleaseHardeningConfig) {
        _uiState.update { s ->
            s.copy(releaseHardening = transform(s.releaseHardening))
        }
        persistSettingsNow()
    }

    fun resetAllCameraSettingsToDefaults() {
        panoramaJob?.cancel()
        panoramaStitcher.reset()
        prefsManager.resetAllPreferencesToDefaults()
        _activeCustomLutData.value = null
        _uiState.update {
            CameraUiState(
                customLuts = _uiState.value.customLuts,
                customPresets = prefsManager.listPresetSummaries(),
                capabilities = it.capabilities,
                activeRefreshRateHz = it.activeRefreshRateHz,
                maxRefreshRateHz = it.maxRefreshRateHz
            )
        }
        showToast("Reset all camera settings to defaults")
    }

    // =========================================================================
    // V1.0.3 BETA: GLASS THEMES + LIQUID <-> FROSTY BLEND + HAPTICS + MORE TILES
    // =========================================================================
    fun setBetaGlassTheme(theme: BetaGlassTheme) {
        _uiState.update { it.copy(betaUi = it.betaUi.copy(theme = theme)) }
        persistSettingsNow()
        showToast("Theme: ${theme.label}")
    }

    fun setBetaLiquidFrostyBlend(blend: Float) {
        val clamped = blend.coerceIn(0f, 1f)
        _uiState.update { it.copy(betaUi = it.betaUi.copy(liquidFrostyBlend = clamped)) }
        persistSettingsNow()
    }

    fun setBetaHapticLevel(level: BetaHapticLevel) {
        _uiState.update { it.copy(betaUi = it.betaUi.copy(hapticLevel = level)) }
        persistSettingsNow()
        showToast("Haptics: ${level.label}")
    }

    fun selectBetaMoreFeature(feature: BetaMoreFeature) {
        _uiState.update { s ->
            val nextMode = when (feature) {
                BetaMoreFeature.SUPER_RES -> CaptureMode.SUPER_RES_8K
                BetaMoreFeature.PORTRAIT -> CaptureMode.PORTRAIT_8F
                BetaMoreFeature.NIGHT -> CaptureMode.NIGHT
                BetaMoreFeature.LONG_EXP -> CaptureMode.LONG_EXPOSURE
                else -> s.mode
            }
            s.copy(
                mode = nextMode,
                showProDrawer = (nextMode == CaptureMode.PRO),
                showTopToolsDrawer = false,
                betaUi = s.betaUi.copy(activeMoreFeature = feature)
            )
        }
        persistSettingsNow()
        if (feature != BetaMoreFeature.NONE) {
            showToast("${feature.tileLabel} ready on main screen")
        }
    }

    fun clearBetaMoreFeature() {
        _uiState.update { it.copy(betaUi = it.betaUi.copy(activeMoreFeature = BetaMoreFeature.NONE)) }
    }

    fun setBetaSuperResDetailBoost(v: Float) {
        _uiState.update { it.copy(betaUi = it.betaUi.copy(superResDetailBoost = v.coerceIn(0f, 1f))) }
        persistSettingsNow()
    }

    fun setBetaLongExpNdStrength(v: Float) {
        _uiState.update { it.copy(betaUi = it.betaUi.copy(longExpNdStrength = v.coerceIn(0f, 1f))) }
        persistSettingsNow()
    }

    fun cycleMotionPhotoDuration() {
        val cur = _uiState.value.motionPhotoConfig
        val nextSec = when (cur.clipDurationSec) {
            1 -> 2
            2 -> 3
            else -> 1
        }
        _uiState.update { it.copy(motionPhotoConfig = cur.copy(enabled = true, clipDurationSec = nextSec)) }
        showToast("Motion Clip Length: ${nextSec}s")
    }

    fun toggleLogToRec709Assist() {
        val next = !_uiState.value.logToRec709Assist
        _uiState.update { it.copy(logToRec709Assist = next) }
        showToast(if (next) "Rec.709 Monitoring LUT ON (Records Flat Log)" else "Viewing Raw Flat Log")
    }

    fun onLiveHistogramUpdated(hist: HistogramData) {
        _uiState.update { it.copy(histogram = hist) }

        val state = _uiState.value
        val expMode = state.manualParams.exposureMode
        if (!state.isProcessing &&
            (expMode == ExposurePriorityMode.SHUTTER_PRIORITY || expMode == ExposurePriorityMode.ISO_PRIORITY)
        ) {
            // Compute weighted mean luminance (0..1) from the live 64-bin histogram
            var wSum = 0.0
            var total = 0.0
            for (i in hist.luma.indices) {
                val binVal = hist.luma[i].toDouble()
                wSum += binVal * ((i + 0.5) / 64.0)
                total += binVal
            }
            if (total > 0.01) {
                val meanLuma = (wSum / total).toFloat()
                cameraController.stepHybridAutoExposure(
                    measuredMeanLuma01 = meanLuma,
                    evBiasStops = state.focusExposure.evStops
                ) { newIso, newShutterNs ->
                    _uiState.update { s ->
                        s.copy(
                            manualParams = s.manualParams.copy(iso = newIso, shutterSpeedNs = newShutterNs)
                        )
                    }
                }
            }
        }
    }

    fun toggleProDrawer() {
        _uiState.update { it.copy(showProDrawer = !it.showProDrawer, showTopToolsDrawer = false) }
    }

    fun closeProDrawer() {
        _uiState.update { it.copy(showProDrawer = false) }
    }

    fun toggleTopToolsDrawer() {
        _uiState.update { it.copy(showTopToolsDrawer = !it.showTopToolsDrawer) }
    }

    fun closeTopToolsDrawer() {
        _uiState.update { it.copy(showTopToolsDrawer = false) }
    }

    fun cycleHudStyle() {
        val entries = HudStyle.entries
        val next = entries[(_uiState.value.hudStyle.ordinal + 1) % entries.size]
        _uiState.update {
            it.copy(
                hudStyle = next,
                scopeMode = when (next) {
                    HudStyle.APPLE_CLEAN -> CinemaScopeMode.OFF
                    HudStyle.BLACKMAGIC_CINE -> if (it.scopeMode == CinemaScopeMode.OFF) CinemaScopeMode.LUMA_WAVEFORM else it.scopeMode
                    HudStyle.LUMINA_HYBRID -> it.scopeMode
                },
                showHistogram = when (next) {
                    HudStyle.APPLE_CLEAN -> false
                    HudStyle.BLACKMAGIC_CINE -> true
                    HudStyle.LUMINA_HYBRID -> it.scopeMode != CinemaScopeMode.OFF
                }
            )
        }
        persistSettingsNow()
        showToast("HUD: ${next.fullLabel}")
    }

    fun selectGalleryItem(item: GalleryMediaItem?) {
        _selectedGalleryItem.value = item
    }

    // =========================================================================
    // PART 10: ADAPTIVE 60 / 90 / 120Hz DISPLAY ENGINE + DSLR 9-POINT AF
    // =========================================================================
    fun toggleRefreshRateMode() {
        val next = if (_uiState.value.refreshRateMode == RefreshRateMode.AUTO_ADAPTIVE) {
            RefreshRateMode.ECO_60HZ
        } else {
            RefreshRateMode.AUTO_ADAPTIVE
        }
        _uiState.update { it.copy(refreshRateMode = next) }
        val maxHz = _uiState.value.maxRefreshRateHz
        showToast(
            if (next == RefreshRateMode.AUTO_ADAPTIVE) "Adaptive Display ON (Auto up to ${maxHz}Hz)"
            else "Display Locked to 60Hz Battery Eco"
        )
    }

    fun onDisplayRefreshRateChanged(activeHz: Int, maxSupportedHz: Int) {
        _uiState.update { s ->
            if (s.activeRefreshRateHz == activeHz && s.maxRefreshRateHz == maxSupportedHz) s
            else s.copy(activeRefreshRateHz = activeHz, maxRefreshRateHz = maxSupportedHz)
        }
    }

    fun toggleDslrMultiPointAf() {
        val next = !_uiState.value.dslrAf.enabled
        _uiState.update {
            it.copy(
                dslrAf = it.dslrAf.copy(
                    enabled = next,
                    phase = DslrAfPhase.STANDBY,
                    lockedIndices = emptyList()
                )
            )
        }
        persistSettingsNow()
        showToast(if (next) "DSLR 9-Point Multi-AF ON" else "DSLR 9-Point Multi-AF OFF")
    }

    /**
     * Combines live GPU 9-point edge contrast energy with ML Kit tracked people boxes
     * so DSLR AF squares dynamically track whichever subject sits inside the 9-point array!
     */
    fun onAfZoneScoresUpdated(rawEdgeScores: FloatArray) {
        val state = _uiState.value
        if (!state.dslrAf.enabled || state.isProcessing || state.dslrAf.phase != DslrAfPhase.STANDBY) return
        if (rawEdgeScores.size < 9) return

        val people = state.trackedPeople
        val weighted = FloatArray(9)
        var maxScore = 0.001f

        for (i in 0 until 9) {
            val pt = DslrAfGrid.POINTS[i]
            var s = rawEdgeScores[i]
            // Subtle center cross-type AF sensitivity bias (like a real DSLR center cross sensor)
            if (pt.isCenterCrossType) s *= 1.14f

            // Strong priority if a detected face/person overlaps this AF point!
            val hitsPerson = people.any { person ->
                val b = person.normalizedBox
                pt.normX >= (b.left - 0.04f) && pt.normX <= (b.right + 0.04f) &&
                    pt.normY >= (b.top - 0.04f) && pt.normY <= (b.bottom + 0.04f)
            }
            if (hitsPerson) {
                s = max(s * 1.9f, 45f)
            }
            weighted[i] = s
            if (s > maxScore) maxScore = s
        }

        // Select 1 to 3 winning subject points within 76% of the peak focus contrast
        val winners = if (maxScore < 4.5f) {
            listOf(4)
        } else {
            val threshold = maxScore * 0.76f
            (0 until 9)
                .filter { weighted[it] >= threshold }
                .sortedByDescending { weighted[it] }
                .take(3)
                .ifEmpty { listOf(4) }
        }

        if (winners != state.dslrAf.trackedIndices) {
            _uiState.update { it.copy(dslrAf = it.dslrAf.copy(trackedIndices = winners)) }
        }
    }

    private fun computeUnionRectForAfPoints(indices: List<Int>): RectF {
        val valid = indices.ifEmpty { listOf(4) }.mapNotNull { idx -> DslrAfGrid.POINTS.getOrNull(idx) }
        if (valid.isEmpty()) return RectF(0.42f, 0.42f, 0.58f, 0.58f)
        var minX = 1f
        var minY = 1f
        var maxX = 0f
        var maxY = 0f
        for (p in valid) {
            if (p.normX < minX) minX = p.normX
            if (p.normY < minY) minY = p.normY
            if (p.normX > maxX) maxX = p.normX
            if (p.normY > maxY) maxY = p.normY
        }
        val pad = 0.07f
        return RectF(
            (minX - pad).coerceIn(0.05f, 0.90f),
            (minY - pad).coerceIn(0.05f, 0.90f),
            (maxX + pad).coerceIn(0.10f, 0.95f),
            (maxY + pad).coerceIn(0.10f, 0.95f)
        )
    }

    fun updateManualParams(params: ProManualParams) {
        evSwipeFloatAccumulator = params.evCompensation.toFloat()
        _uiState.update {
            it.copy(
                manualParams = params,
                focusExposure = it.focusExposure.copy(evIndex = params.evCompensation)
            )
        }
        cameraController.updateControls(manualParams = params)
    }

    // =========================================================================
    // PART 1: APPLE + XIAOMI PRO FOCUS & EXPOSURE GESTURE HANDLERS
    // =========================================================================

    fun onTapToFocus(nx: Float, ny: Float) {
        val state = _uiState.value
        if (state.mode == CaptureMode.CINEMATIC_VIDEO) {
            val hitPerson = state.trackedPeople.firstOrNull { it.normalizedBox.contains(nx, ny) }
            if (hitPerson != null) {
                val newLock = if (state.lockedPersonId == hitPerson.trackingId) null else hitPerson.trackingId
                _uiState.update { it.copy(lockedPersonId = newLock) }
                cameraController.updatePersonFocusLock(if (newLock != null) hitPerson.normalizedBox else null)
                showToast(if (newLock != null) "Person Focus Locked (Tracking)" else "Person Focus Unlocked")
                return
            }
        }

        evSwipeFloatAccumulator = 0f
        _uiState.update { s ->
            s.copy(
                lockedPersonId = null,
                manualParams = s.manualParams.copy(exposureMode = ExposurePriorityMode.AUTO, evCompensation = 0, manualFocusDistance = null),
                focusExposure = s.focusExposure.copy(
                    normalizedX = nx,
                    normalizedY = ny,
                    isVisible = true,
                    isAeAfLocked = false,
                    focusStatus = FocusStatus.FOCUSING,
                    evIndex = 0,
                    isDraggingExposure = false,
                    interactionId = s.focusExposure.interactionId + 1L
                )
            )
        }
        cameraController.triggerTapToFocus(nx, ny, resetEv = true)
        scheduleFocusReticleFade()
    }

    fun onLongPressAeAfLock(nx: Float, ny: Float) {
        focusFadeJob?.cancel()
        val currentEv = _uiState.value.focusExposure.evIndex
        evSwipeFloatAccumulator = currentEv.toFloat()

        _uiState.update { s ->
            s.copy(
                lockedPersonId = null,
                manualParams = s.manualParams.copy(exposureMode = ExposurePriorityMode.AUTO, manualFocusDistance = null),
                focusExposure = s.focusExposure.copy(
                    normalizedX = nx,
                    normalizedY = ny,
                    isVisible = true,
                    isAeAfLocked = true,
                    focusStatus = FocusStatus.LOCKED,
                    isDraggingExposure = false,
                    interactionId = s.focusExposure.interactionId + 1L
                )
            )
        }
        cameraController.triggerAeAfLock(nx, ny)
        showToast("AE/AF LOCK — Drag up/down for Exposure")
    }

    fun onExposureSwipeDelta(deltaYNormalized: Float, anchorX: Float, anchorY: Float) {
        focusFadeJob?.cancel()
        val fe = _uiState.value.focusExposure
        val totalRange = (fe.evMax - fe.evMin).coerceAtLeast(1)

        val evDelta = (-deltaYNormalized / 0.48f) * totalRange.toFloat()
        evSwipeFloatAccumulator = (evSwipeFloatAccumulator + evDelta)
            .coerceIn(fe.evMin.toFloat(), fe.evMax.toFloat())

        val newEvIndex = evSwipeFloatAccumulator.roundToInt().coerceIn(fe.evMin, fe.evMax)
        val reticleX = if (fe.isVisible) fe.normalizedX else anchorX
        val reticleY = if (fe.isVisible) fe.normalizedY else anchorY

        val evChanged = (newEvIndex != fe.evIndex)
        _uiState.update { s ->
            s.copy(
                manualParams = s.manualParams.copy(evCompensation = newEvIndex),
                focusExposure = s.focusExposure.copy(
                    normalizedX = reticleX,
                    normalizedY = reticleY,
                    isVisible = true,
                    evIndex = newEvIndex,
                    isDraggingExposure = true,
                    interactionId = s.focusExposure.interactionId + 1L
                )
            )
        }

        if (evChanged || !fe.isDraggingExposure) {
            cameraController.setExposureCompensationFromSwipe(newEvIndex, isActivelyDragging = true)
        }
    }

    fun onExposureSwipeEnd() {
        val fe = _uiState.value.focusExposure
        if (!fe.isDraggingExposure) return

        _uiState.update { s ->
            s.copy(
                focusExposure = s.focusExposure.copy(
                    isDraggingExposure = false,
                    interactionId = s.focusExposure.interactionId + 1L
                )
            )
        }
        cameraController.setExposureCompensationFromSwipe(fe.evIndex, isActivelyDragging = false)
        if (!fe.isAeAfLocked) {
            scheduleFocusReticleFade()
        }
    }

    fun unlockAeAfLock() {
        focusFadeJob?.cancel()
        evSwipeFloatAccumulator = 0f
        _uiState.update { s ->
            s.copy(
                manualParams = s.manualParams.copy(evCompensation = 0),
                focusExposure = s.focusExposure.copy(
                    isVisible = false,
                    isAeAfLocked = false,
                    focusStatus = FocusStatus.IDLE,
                    evIndex = 0,
                    isDraggingExposure = false
                )
            )
        }
        cameraController.unlockAeAfLock()
        showToast("AE/AF Unlocked")
    }

    private fun scheduleFocusReticleFade() {
        focusFadeJob?.cancel()
        focusFadeJob = viewModelScope.launch {
            delay(4200L)
            _uiState.update { s ->
                val fe = s.focusExposure
                if (!fe.isAeAfLocked && !fe.isDraggingExposure) {
                    s.copy(focusExposure = fe.copy(isVisible = false))
                } else {
                    s
                }
            }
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
                    isMirrored = false
                )

                val locked = people.firstOrNull { it.isLocked }
                if (locked != null && !state.focusExposure.isAeAfLocked) {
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

    private var isDslrFocusingNow: Boolean = false

    fun onShutterPressed() {
        val state = _uiState.value
        if (state.starShot.isCapturing) {
            stopStarShotEarlyNow()
            return
        }
        if (state.isCapturingLongExposure) {
            stopLongExposureEarlyNow()
            return
        }
        if (state.isProcessing || isDslrFocusingNow) return

        // If countdown is already running, tapping shutter cancels it immediately!
        if (state.countdownRemainingSec > 0) {
            cancelSelfTimer()
            return
        }

        // Stopping active Video or Timelapse recording never waits for a self-timer!
        if (state.isRecordingVideo) {
            toggleVideoRecording()
            return
        }
        if (state.isRecordingTimelapse) {
            toggleTimelapseRecording()
            return
        }

        // Part 13: Self-Timer (3s / 5s / 10s) countdown before capture or recording start
        if (state.selfTimer != SelfTimerOption.OFF) {
            val total = state.selfTimer.seconds
            selfTimerJob?.cancel()
            selfTimerJob = viewModelScope.launch {
                for (rem in total downTo 1) {
                    _uiState.update { it.copy(countdownRemainingSec = rem, countdownTotalSec = total) }
                    playTimerBeep(finalBeep = (rem == 1))
                    delay(1000L)
                }
                _uiState.update { it.copy(countdownRemainingSec = 0, countdownTotalSec = 0) }
                executeShutterActionNow()
            }
            return
        }

        executeShutterActionNow()
    }

    private fun executeShutterActionNow() {
        val state = _uiState.value
        if (state.isProcessing || isDslrFocusingNow) return

        if (state.mode == CaptureMode.CINEMATIC_VIDEO) {
            toggleVideoRecording()
            return
        }
        if (state.mode == CaptureMode.TIMELAPSE) {
            toggleTimelapseRecording()
            return
        }

        val shouldRunDslrMultiAf = state.dslrAf.enabled &&
            !state.focusExposure.isAeAfLocked &&
            state.manualParams.manualFocusDistance == null

        if (shouldRunDslrMultiAf) {
            isDslrFocusingNow = true
            viewModelScope.launch {
                try {
                    val activePts = _uiState.value.dslrAf.trackedIndices.ifEmpty { listOf(4) }
                    _uiState.update {
                        it.copy(
                            dslrAf = it.dslrAf.copy(
                                phase = DslrAfPhase.SCANNING,
                                lockedIndices = emptyList()
                            )
                        )
                    }
                    val unionBox = computeUnionRectForAfPoints(activePts)
                    cameraController.triggerMultiPointAfAndAwaitLock(unionBox, timeoutMs = 240L)

                    // Flash ONLY the locked subject AF square(s) bright Mint Green!
                    _uiState.update {
                        it.copy(
                            dslrAf = it.dslrAf.copy(
                                phase = DslrAfPhase.LOCKED,
                                lockedIndices = activePts,
                                lockPulseId = it.dslrAf.lockPulseId + 1L
                            )
                        )
                    }
                    delay(130L)
                } finally {
                    isDslrFocusingNow = false
                }
                dispatchPhotoCapture(_uiState.value.mode)
                delay(420L)
                _uiState.update {
                    it.copy(
                        dslrAf = it.dslrAf.copy(
                            phase = DslrAfPhase.STANDBY,
                            lockedIndices = emptyList()
                        )
                    )
                }
            }
        } else {
            dispatchPhotoCapture(state.mode)
        }
    }

    private fun dispatchPhotoCapture(mode: CaptureMode) {
        when (mode) {
            CaptureMode.NIGHT -> if (_uiState.value.starShot.enabled) runNightStarShotSession() else runNightModeCapture()
            CaptureMode.SUPER_RES_8K -> runFullSensorHdrSuperResCapture()
            CaptureMode.PORTRAIT_8F -> runPortrait8FrameCapture()
            CaptureMode.PHOTO, CaptureMode.PRO -> runSingleOrRawCapture()
            CaptureMode.CINEMATIC_VIDEO -> toggleVideoRecording()
            CaptureMode.TIMELAPSE -> toggleTimelapseRecording()
            CaptureMode.LONG_EXPOSURE -> runLongExposureNdCapture()
        }
    }

    private fun runSingleOrRawCapture() {
        val state = _uiState.value
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Capturing ${state.outputFormat.label}...",
                    processingSubtitle = "",
                    processingProgress = 0.25f
                )
            }
            try {
                if (state.outputFormat == OutputFormat.RAW_PLUS_JPEG && state.capabilities.supportsRawDng) {
                    val dual = cameraController.captureRawAndJpegDual(maxJpegDim = 4096)
                    var savedJpegUri: Uri? = null
                    var savedRawOk = false
                    dual.rawBundle?.let { rb ->
                        try {
                            savedRawOk = mediaExport.saveRawDng(
                                rb.characteristics,
                                rb.result,
                                rb.image,
                                rb.exifOrientation
                            ) != null
                        } finally {
                            rb.image.close()
                        }
                    }
                    dual.jpegBitmap?.let { bmp ->
                        _uiState.update {
                            it.copy(
                                processingTitle = "Saving RAW DNG + ${state.colorProfile.label} JPEG...",
                                processingProgress = 0.78f
                            )
                        }
                        val graded = applyColorProfile(bmp, state.colorProfile)
                        savedJpegUri = mediaExport.saveBitmap(graded, OutputFormat.JPEG, "LUMINA_DUAL")
                        if (graded !== bmp) graded.recycle()
                        bmp.recycle()
                    }
                    val msg = when {
                        savedRawOk && savedJpegUri != null -> "Saved Simultaneous RAW DNG + JPEG"
                        savedJpegUri != null -> "Saved JPEG (RAW unavailable on this lens)"
                        savedRawOk -> "Saved True 12-bit RAW DNG"
                        else -> "Dual capture failed"
                    }
                    finishCapture(savedJpegUri, msg)
                    return@launch
                }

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

                val gpsLoc = resolveCurrentGpsLocationIfEnabled()
                if (state.isDualCamStreamActive && state.dualCamLayout != DualCamLayout.OFF && onRequestPipSnapshot != null) {
                    val snapDef = kotlinx.coroutines.CompletableDeferred<Bitmap?>()
                    withContext(Dispatchers.Main) {
                        onRequestPipSnapshot?.invoke { bmp -> snapDef.complete(bmp) }
                    }
                    val pipBmp = kotlinx.coroutines.withTimeoutOrNull(2500L) { snapDef.await() }
                    if (pipBmp != null) {
                        val uri = mediaExport.saveBitmap(
                            bitmap = pipBmp,
                            format = state.outputFormat,
                            prefix = "LUMINA_DUALCAM",
                            exifDescription = "Dual-Camera ${state.dualCamLayout.label} Capture",
                            gpsLocation = gpsLoc
                        )
                        pipBmp.recycle()
                        finishCapture(uri, "Saved Dual-Cam ${state.dualCamLayout.label} Photo!")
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
                    _uiState.update {
                        it.copy(
                            processingTitle = "Applying ${state.colorProfile.label}...",
                            processingProgress = 0.7f
                        )
                    }
                    val graded = applyColorProfile(base, state.colorProfile)
                    val useUhdrHeic = state.ultraHdrEnabled && state.capabilities.supportsUltraHdrGainmap && state.outputFormat == OutputFormat.HEIC
                    val uri = if (state.motionPhotoConfig.enabled) {
                        val motionClip = mediaExport.createVideoOutputFile(prefix = "LUMINA_MC_TMP")
                        val recOk = cameraController.startTimelapseRecording(
                            outputFile = motionClip,
                            intervalSeconds = 0.25f,
                            resolution = VideoResolution.FHD_1080P,
                            bitrateMbps = 45,
                            onError = {}
                        )
                        if (recOk) {
                            delay((state.motionPhotoConfig.clipDurationSec * 650L).coerceIn(500L, 2200L))
                            cameraController.stopVideoRecording {}
                        }
                        mediaExport.saveMotionPhotoWithClip(
                            stillBitmap = graded,
                            motionClipFile = if (motionClip.exists()) motionClip else null,
                            format = state.outputFormat,
                            embedUltraHdrGainmap = useUhdrHeic,
                            gpsLocation = gpsLoc
                        )
                    } else {
                        mediaExport.saveBitmap(
                            bitmap = graded,
                            format = state.outputFormat,
                            prefix = "LUMINA_PHOTO",
                            exifDescription = "Lumina Pro ${state.colorProfile.label}",
                            embedUltraHdrGainmap = useUhdrHeic,
                            maxHdrBoostRatio = 4.0f,
                            gpsLocation = gpsLoc
                        )
                    }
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

    // =========================================================================
    // PART 2: TRUE FULL-SENSOR (50MP/64MP/108MP) MULTI-EXPOSURE HDR + SUPER-RES
    // Streamed frame-by-frame through C++17 Mertens Exposure Fusion + Sub-Pixel Alignment!
    // =========================================================================

    private fun decodeFrameFromDisk(
        frame: CapturedHdrFrame,
        targetMaxDim: Int? // null = FULL NATIVE SENSOR RESOLUTION (e.g., 50MP/64MP!)
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(frame.file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        if (targetMaxDim != null) {
            while (bounds.outWidth / sample > targetMaxDim || bounds.outHeight / sample > targetMaxDim) {
                sample *= 2
            }
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(frame.file.absolutePath, opts) ?: return null
        if (frame.sensorOrientation == 0 && !frame.isMirrored) return raw

        val matrix = Matrix().apply {
            postRotate(frame.sensorOrientation.toFloat())
            if (frame.isMirrored) postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun computeSafeOutputDimensions(
        srcW: Int,
        srcH: Int,
        useMaxSensor: Boolean
    ): Pair<Int, Int> {
        val srcMp = (srcW.toLong() * srcH.toLong()) / 1_000_000.0

        // Target dimensions:
        // - If sensor is already high-MP (>= 24MP, e.g., 50MP / 64MP / 108MP): keep 1:1 true native full-sensor pixels!
        // - If sensor is standard 12MP–20MP: super-resolve onto a genuine 1.6x–2.0x 8K grid!
        val desiredScale = when {
            srcMp >= 24.0 -> 1.0
            useMaxSensor -> min(2.0, sqrt(36_000_000.0 / max(1.0, srcW.toDouble() * srcH.toDouble())))
            else -> 1.5
        }
        var targetW = (srcW * desiredScale).roundToInt()
        var targetH = (srcH * desiredScale).roundToInt()

        // Dynamically inspect real Java heap + system RAM so we NEVER crash with OOM on any phone!
        val am = getApplication<Application>().getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val javaHeapMax = Runtime.getRuntime().maxMemory()
        // An ARGB_8888 Bitmap takes 4 bytes/pixel. Keep single final output bitmap <= 48% of Java max heap.
        val maxPixelsJava = (javaHeapMax * 0.48 / 4.0).toLong().coerceAtLeast(12_000_000L)
        // Native C++ HdrMfsrSession takes ~8.75 bytes/pixel. Keep <= 42% of currently available system RAM.
        val maxPixelsNative = (memInfo.availMem * 0.42 / 8.75).toLong().coerceAtLeast(12_000_000L)
        // Absolute upper cap at 66MP (~9400x7050) for practical mobile processing speed
        val safeMaxPixels = minOf(maxPixelsJava, maxPixelsNative, 66_000_000L)

        val desiredPixels = targetW.toLong() * targetH.toLong()
        if (desiredPixels > safeMaxPixels) {
            val shrink = sqrt(safeMaxPixels.toDouble() / desiredPixels.toDouble())
            targetW = (targetW * shrink).roundToInt()
            targetH = (targetH * shrink).roundToInt()
        }

        // Keep dimensions even
        targetW = (targetW / 2) * 2
        targetH = (targetH / 2) * 2
        return targetW.coerceAtLeast(1024) to targetH.coerceAtLeast(1024)
    }

    private fun runFullSensorHdrSuperResCapture() {
        if (!hasSafeFreeStorageMb(200L)) {
            showToast("Low free storage — free at least 200MB before HDR Super-Res")
            return
        }
        val state = _uiState.value
        val frameCount = state.superResFrameCount
        val hdrEnabled = state.hdrBracketingEnabled
        val burstTempDir = File(getApplication<Application>().cacheDir, "hdr_mfsr_${System.currentTimeMillis()}")

        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Full-Sensor HDR Burst (0/$frameCount)",
                    processingSubtitle = "Initializing ${state.capabilities.maxSensorWidth}×${state.capabilities.maxSensorHeight} sensor...",
                    processingProgress = 0.04f
                )
            }

            var sessionHandle = 0L
            try {
                // PHASE 1: Capture real full-sensor exposure-bracketed frames directly to temp JPEGs
                val capturedFrames = cameraController.captureFullSensorHdrBracketBurst(
                    frameCount = frameCount,
                    hdrBracketingEnabled = hdrEnabled,
                    burstTempDir = burstTempDir
                ) { idx, total, role, rawW, rawH, iso, expNs ->
                    val mp = (rawW.toLong() * rawH.toLong()) / 1_000_000f
                    val expStr = expNs?.let { "1/${(1_000_000_000.0 / it.coerceAtLeast(1L)).toInt()}s" } ?: ""
                    val isoStr = iso?.let { "ISO $it" } ?: ""
                    _uiState.update {
                        it.copy(
                            processingTitle = "Capturing Frame $idx/$total • ${String.format("%.1f", mp)}MP",
                            processingSubtitle = "$role  $isoStr $expStr".trim(),
                            processingProgress = 0.05f + 0.35f * (idx.toFloat() / total.toFloat())
                        )
                    }
                }

                if (capturedFrames.isEmpty()) {
                    finishCapture(null, "Burst capture returned 0 frames")
                    return@launch
                }

                // PHASE 2: Fast Proxy Sharpness & Exposure Analysis -> Pick Sharpest 0-EV Anchor Frame
                _uiState.update {
                    it.copy(
                        processingTitle = "Analyzing ${capturedFrames.size} Frames...",
                        processingSubtitle = "Measuring sharpness, highlights & shadows",
                        processingProgress = 0.42f
                    )
                }

                var bestRefIdx = 0
                var bestAnchorScore = -1e18
                val proxyMetrics = Array(capturedFrames.size) { FloatArray(4) }

                for (i in capturedFrames.indices) {
                    val proxy = decodeFrameFromDisk(capturedFrames[i], targetMaxDim = 960)
                    if (proxy != null) {
                        NativeImageEngine.nativeComputeSharpnessAndExposure(proxy, proxyMetrics[i])
                        val sharpness = proxyMetrics[i][0].toDouble()
                        val meanLuma = proxyMetrics[i][1].toDouble()
                        val clipHigh = proxyMetrics[i][2].toDouble()
                        val crushLow = proxyMetrics[i][3].toDouble()
                        val evPenalty = abs(capturedFrames[i].targetEvOffset.toDouble()) * 0.65
                        // Prefer sharp, near-0-EV, well-exposed frame as reference anchor
                        val anchorScore = (sharpness / (1.0 + evPenalty)) *
                            (1.0 - clipHigh * 0.5 - crushLow * 0.5) *
                            (1.0 - abs(meanLuma - 0.48))
                        if (anchorScore > bestAnchorScore) {
                            bestAnchorScore = anchorScore
                            bestRefIdx = i
                        }
                        proxy.recycle()
                    }
                }

                // PHASE 3: Exposure-Invariant Sobel Gradient Sub-Pixel Alignment (proxy space)
                _uiState.update {
                    it.copy(
                        processingTitle = "Sub-Pixel Gradient Alignment...",
                        processingSubtitle = "Aligning highlights, shadows & micro-tremors",
                        processingProgress = 0.48f
                    )
                }

                val refProxy = decodeFrameFromDisk(capturedFrames[bestRefIdx], targetMaxDim = 960)
                val proxyW = refProxy?.width ?: 960
                val proxyH = refProxy?.height ?: 720
                val shiftProxyX = FloatArray(capturedFrames.size)
                val shiftProxyY = FloatArray(capturedFrames.size)

                if (refProxy != null) {
                    for (i in capturedFrames.indices) {
                        if (i == bestRefIdx) continue
                        val curProxy = decodeFrameFromDisk(capturedFrames[i], targetMaxDim = 960)
                        if (curProxy != null) {
                            if (curProxy.width == refProxy.width && curProxy.height == refProxy.height) {
                                val outXY = FloatArray(2)
                                NativeImageEngine.nativeEstimateGradientShift(refProxy, curProxy, outXY)
                                shiftProxyX[i] = outXY[0]
                                shiftProxyY[i] = outXY[1]
                            }
                            curProxy.recycle()
                        }
                    }
                    refProxy.recycle()
                }

                // Determine real rotated full-sensor pixel dimensions from Frame 0
                val refFrame = capturedFrames[bestRefIdx]
                val isRotated = (refFrame.sensorOrientation == 90 || refFrame.sensorOrientation == 270)
                val fullSensorW = if (isRotated) refFrame.rawHeight else refFrame.rawWidth
                val fullSensorH = if (isRotated) refFrame.rawWidth else refFrame.rawHeight

                var (outW, outH) = computeSafeOutputDimensions(fullSensorW, fullSensorH, state.useMaxSensorArea)

                // Allocate native C++ streaming HDR+MFSR accumulator (step down gracefully if low RAM)
                sessionHandle = NativeImageEngine.nativeCreateHdrMfsrSession(outW, outH)
                if (sessionHandle == 0L) {
                    outW = ((outW * 0.75f).toInt() / 2) * 2
                    outH = ((outH * 0.75f).toInt() / 2) * 2
                    sessionHandle = NativeImageEngine.nativeCreateHdrMfsrSession(outW, outH)
                }
                if (sessionHandle == 0L) {
                    finishCapture(null, "Not enough free RAM for full-sensor fusion")
                    return@launch
                }

                val refIso = refFrame.actualIso
                val refExp = refFrame.actualExposureNs
                val outMp = (outW.toLong() * outH.toLong()) / 1_000_000f

                // Decode cap for streaming each input frame: match full native sensor size (capped only to safe heap)
                val maxInputDim = max(outW, outH).coerceAtMost(9600)

                // PHASE 4: Stream Anchor Reference FIRST, then all remaining HDR/Detail frames into C++!
                val order = buildList {
                    add(bestRefIdx)
                    for (i in capturedFrames.indices) {
                        if (i != bestRefIdx) add(i)
                    }
                }

                var mergedCount = 0
                for ((stepIdx, frameIdx) in order.withIndex()) {
                    val frame = capturedFrames[frameIdx]
                    val isRef = (frameIdx == bestRefIdx)

                    _uiState.update {
                        it.copy(
                            processingTitle = "C++ HDR Fusion ${stepIdx + 1}/${order.size} • ${String.format("%.1f", outMp)}MP",
                            processingSubtitle = "Merging ${frame.roleLabel}",
                            processingProgress = 0.52f + 0.34f * ((stepIdx + 1).toFloat() / order.size.toFloat())
                        )
                    }

                    val fullBmp = decodeFrameFromDisk(frame, targetMaxDim = maxInputDim) ?: continue
                    try {
                        // Scale proxy sub-pixel shift accurately into this decoded frame's exact pixel grid
                        val sxScale = fullBmp.width.toFloat() / proxyW.toFloat().coerceAtLeast(1f)
                        val syScale = fullBmp.height.toFloat() / proxyH.toFloat().coerceAtLeast(1f)
                        val fullDx = shiftProxyX[frameIdx] * sxScale
                        val fullDy = shiftProxyY[frameIdx] * syScale

                        // Compute exact linear exposure ratio relative to the anchor frame
                        val expRatio = if (refIso != null && refExp != null &&
                            frame.actualIso != null && frame.actualExposureNs != null &&
                            refIso > 0 && refExp > 0L
                        ) {
                            ((frame.actualIso.toDouble() * frame.actualExposureNs.toDouble()) /
                                (refIso.toDouble() * refExp.toDouble())).toFloat()
                        } else {
                            2.0.pow((frame.targetEvOffset - refFrame.targetEvOffset).toDouble()).toFloat()
                        }.coerceIn(0.12f, 8.0f)

                        val ok = NativeImageEngine.nativeAccumulateHdrFrame(
                            sessionHandle = sessionHandle,
                            frameBitmap = fullBmp,
                            shiftX = fullDx,
                            shiftY = fullDy,
                            exposureRatio = expRatio,
                            isReference = isRef
                        )
                        if (ok) mergedCount++
                    } finally {
                        // Release input frame immediately -> keeps RAM flat even across 20 full-sensor frames!
                        if (!fullBmp.isRecycled) fullBmp.recycle()
                    }
                }

                // PHASE 5: Finalize Deconvolution & Filmic HDR Tone-Mapping in C++
                _uiState.update {
                    it.copy(
                        processingTitle = "Reconstructing ${outW}×${outH} Micro-Detail...",
                        processingSubtitle = "C++ Noise-Gated Deconvolution + ${state.colorProfile.label}",
                        processingProgress = 0.90f
                    )
                }

                val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val finalized = NativeImageEngine.nativeFinalizeHdrMfsrSession(
                    sessionHandle = sessionHandle,
                    outputBitmap = outBitmap,
                    detailStrength = (0.85f + state.betaUi.superResDetailBoost * 0.65f).coerceIn(0.8f, 1.6f),
                    localToneBoost = if (hdrEnabled) 0.28f else 0.16f
                )

                // Release C++ native accumulator memory BEFORE color-grading/saving to minimize peak RAM
                NativeImageEngine.nativeDestroyHdrMfsrSession(sessionHandle)
                sessionHandle = 0L

                val gradedNight = if (finalized) applyColorProfile(outBitmap, state.colorProfile) else outBitmap
                val finalBitmap = applyLowLightGrainCleanup(gradedNight, isNight = true)
                if (finalBitmap !== gradedNight && gradedNight !== outBitmap) gradedNight.recycle()
                val drSpan = if (hdrEnabled) "HDR -2.0/+2.0 EV" else "Single-EV MFSR"
                val exifDesc = "Merged $mergedCount full-sensor frames ($drSpan) | Sensor ${fullSensorW}x${fullSensorH} -> Output ${outW}x${outH} (${String.format("%.1f", outMp)}MP)"

                val useUltraHdr = state.ultraHdrEnabled && state.capabilities.supportsUltraHdrGainmap && hdrEnabled
                val uri = mediaExport.saveBitmap(
                    bitmap = finalBitmap,
                    format = state.outputFormat,
                    prefix = "LUMINA_HDR_${mergedCount}F_${outMp.roundToInt()}MP",
                    exifDescription = exifDesc,
                    embedUltraHdrGainmap = useUltraHdr,
                    maxHdrBoostRatio = 4.0f,
                    gpsLocation = resolveCurrentGpsLocationIfEnabled()
                )

                if (finalBitmap !== outBitmap) finalBitmap.recycle()
                outBitmap.recycle()

                val hdrBadge = if (useUltraHdr) "Ultra HDR " else if (hdrEnabled) "HDR " else ""
                finishCapture(
                    uri,
                    "Saved ${mergedCount}F ${hdrBadge}Super-Res • ${outW}×${outH} (${String.format("%.1f", outMp)}MP)"
                )
            } catch (e: OutOfMemoryError) {
                finishCapture(null, "Memory limit reached — try 8F or standard mode")
            } catch (e: Exception) {
                finishCapture(null, "HDR Super-Res Error: ${e.message}")
            } finally {
                if (sessionHandle != 0L) {
                    NativeImageEngine.nativeDestroyHdrMfsrSession(sessionHandle)
                }
                burstTempDir.deleteRecursively()
            }
        }
    }

    // =========================================================================
    // PART 5: TRUE NIGHT MODE (12-16 FRAME TEMPORAL NOISE REDUCTION + ULTRA HDR)
    // =========================================================================
    private fun runNightModeCapture() {
        if (!hasSafeFreeStorageMb(150L)) {
            showToast("Low free storage — free at least 150MB before Night Mode")
            return
        }
        val state = _uiState.value
        val profile = state.nightProfile
        val burstTempDir = File(getApplication<Application>().cacheDir, "night_stack_${System.currentTimeMillis()}")

        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Night Sight • Hold Steady (0/${profile.frameCount})",
                    processingSubtitle = "${profile.label} • Gathering light...",
                    processingProgress = 0.04f
                )
            }

            var sessionHandle = 0L
            try {
                // Phase 1: Capture 12 or 16 long-exposure + highlight-guard frames to temp storage
                val capturedFrames = cameraController.captureNightBurstSequence(
                    frameCount = profile.frameCount,
                    maxShutterMs = profile.maxShutterMs,
                    burstTempDir = burstTempDir
                ) { idx, total, role, iso, expNs ->
                    val expStr = expNs?.let { ns ->
                        val ms = ns / 1_000_000.0
                        if (ms >= 100.0) String.format("%.2fs", ms / 1000.0) else "1/${(1_000_000_000.0 / ns.coerceAtLeast(1L)).toInt()}s"
                    } ?: ""
                    val isoStr = iso?.let { "ISO $it" } ?: ""
                    _uiState.update {
                        it.copy(
                            processingTitle = "Night Capture $idx/$total — Hold Steady",
                            processingSubtitle = "$role • $isoStr $expStr".trim(),
                            processingProgress = 0.05f + 0.42f * (idx.toFloat() / total.toFloat())
                        )
                    }
                }

                if (capturedFrames.isEmpty()) {
                    finishCapture(null, "Night capture returned 0 frames")
                    return@launch
                }

                // Phase 2: Measure sharpness of every frame -> Pick sharpest long-exposure anchor & reject shaken frames!
                _uiState.update {
                    it.copy(
                        processingTitle = "Analyzing ${capturedFrames.size} Night Frames...",
                        processingSubtitle = "Selecting sharpest anchor & rejecting motion blur",
                        processingProgress = 0.50f
                    )
                }

                val sharpnessScores = DoubleArray(capturedFrames.size)
                var bestRefIdx = 0
                var bestScore = -1.0

                for (i in capturedFrames.indices) {
                    val proxy = decodeFrameFromDisk(capturedFrames[i], targetMaxDim = 800)
                    if (proxy != null) {
                        val metrics = FloatArray(4)
                        NativeImageEngine.nativeComputeSharpnessAndExposure(proxy, metrics)
                        sharpnessScores[i] = metrics[0].toDouble()
                        if (capturedFrames[i].targetEvOffset == 0f && sharpnessScores[i] > bestScore) {
                            bestScore = sharpnessScores[i]
                            bestRefIdx = i
                        }
                        proxy.recycle()
                    }
                }

                // Phase 3: Sobel Gradient Sub-Pixel Alignment across all frames
                val refProxy = decodeFrameFromDisk(capturedFrames[bestRefIdx], targetMaxDim = 800)
                val proxyW = refProxy?.width ?: 800
                val proxyH = refProxy?.height ?: 600
                val shiftProxyX = FloatArray(capturedFrames.size)
                val shiftProxyY = FloatArray(capturedFrames.size)

                if (refProxy != null) {
                    for (i in capturedFrames.indices) {
                        if (i == bestRefIdx) continue
                        val curProxy = decodeFrameFromDisk(capturedFrames[i], targetMaxDim = 800)
                        if (curProxy != null) {
                            if (curProxy.width == refProxy.width && curProxy.height == refProxy.height) {
                                val outXY = FloatArray(2)
                                NativeImageEngine.nativeEstimateGradientShift(refProxy, curProxy, outXY)
                                shiftProxyX[i] = outXY[0]
                                shiftProxyY[i] = outXY[1]
                            }
                            curProxy.recycle()
                        }
                    }
                    refProxy.recycle()
                }

                // Decode Night output cleanly up to 4096px (~12MP full standard sensor) for razor-clean speed & RAM safety
                val refFrame = capturedFrames[bestRefIdx]
                val refDecoded = decodeFrameFromDisk(refFrame, targetMaxDim = 4096)
                if (refDecoded == null) {
                    finishCapture(null, "Failed to decode night anchor frame")
                    return@launch
                }
                val outW = refDecoded.width
                val outH = refDecoded.height
                refDecoded.recycle()

                sessionHandle = NativeImageEngine.nativeCreateNightSession(outW, outH)
                if (sessionHandle == 0L) {
                    finishCapture(null, "Not enough free RAM for Night Stack")
                    return@launch
                }

                // Phase 4: Stream Anchor + Good-Sharpness Long-Exposure + Highlight-Guard Frames into C++ Linear Accumulator
                val order = buildList {
                    add(bestRefIdx)
                    for (i in capturedFrames.indices) {
                        if (i != bestRefIdx) add(i)
                    }
                }

                var mergedCount = 0
                val sharpnessFloor = bestScore * 0.55 // automatically drop severely hand-shaken outliers!

                for ((step, idx) in order.withIndex()) {
                    val frame = capturedFrames[idx]
                    val isRef = (idx == bestRefIdx)
                    val isGuard = (frame.targetEvOffset < -0.5f)
                    if (!isRef && !isGuard && bestScore > 20.0 && sharpnessScores[idx] < sharpnessFloor) {
                        continue
                    }

                    _uiState.update {
                        it.copy(
                            processingTitle = "C++ Temporal Denoise ${step + 1}/${order.size}...",
                            processingSubtitle = frame.roleLabel,
                            processingProgress = 0.55f + 0.32f * ((step + 1).toFloat() / order.size.toFloat())
                        )
                    }

                    val bmp = decodeFrameFromDisk(frame, targetMaxDim = 4096) ?: continue
                    try {
                        val sxScale = bmp.width.toFloat() / proxyW.toFloat().coerceAtLeast(1f)
                        val syScale = bmp.height.toFloat() / proxyH.toFloat().coerceAtLeast(1f)
                        val expRatio = if (isGuard) 0.25f else 1.0f

                        val ok = NativeImageEngine.nativeAccumulateNightFrame(
                            sessionHandle = sessionHandle,
                            frameBitmap = bmp,
                            shiftX = shiftProxyX[idx] * sxScale,
                            shiftY = shiftProxyY[idx] * syScale,
                            exposureRatio = expRatio,
                            isReference = isRef
                        )
                        if (ok) mergedCount++
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }

                // Phase 5: Adaptive Night Shadow Lift + YCbCr Chroma Denoise + Optional Ultra HDR Gainmap!
                _uiState.update {
                    it.copy(
                        processingTitle = "Finishing Night Sight & Chroma Denoise...",
                        processingSubtitle = if (state.ultraHdrEnabled) "Generating Ultra HDR City-Light Gainmap" else "Applying ${state.colorProfile.label}",
                        processingProgress = 0.90f
                    )
                }

                val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val finalized = NativeImageEngine.nativeFinalizeNightSession(
                    sessionHandle = sessionHandle,
                    outputBitmap = outBitmap,
                    shadowLift = if (profile == NightProfile.TRIPOD_ASTRO) 0.58f else 0.44f,
                    chromaDenoiseStrength = 0.95f
                )

                NativeImageEngine.nativeDestroyNightSession(sessionHandle)
                sessionHandle = 0L

                val finalBitmap = if (finalized) applyColorProfile(outBitmap, state.colorProfile) else outBitmap
                val useUltraHdr = state.ultraHdrEnabled && state.capabilities.supportsUltraHdrGainmap
                val exifDesc = "Night Mode (${profile.label} | Merged $mergedCount frames | UltraHDR=$useUltraHdr)"

                val uri = mediaExport.saveBitmap(
                    bitmap = finalBitmap,
                    format = state.outputFormat,
                    prefix = "LUMINA_NIGHT_${mergedCount}F",
                    exifDescription = exifDesc,
                    embedUltraHdrGainmap = useUltraHdr,
                    maxHdrBoostRatio = 3.5f,
                    gpsLocation = resolveCurrentGpsLocationIfEnabled()
                )

                if (finalBitmap !== outBitmap) finalBitmap.recycle()
                outBitmap.recycle()

                finishCapture(
                    uri,
                    "Saved ${mergedCount}F Night Sight${if (useUltraHdr) " (Ultra HDR)" else ""}"
                )
            } catch (e: OutOfMemoryError) {
                finishCapture(null, "Low memory during Night Stack")
            } catch (e: Exception) {
                finishCapture(null, "Night Mode Error: ${e.message}")
            } finally {
                if (sessionHandle != 0L) {
                    NativeImageEngine.nativeDestroyNightSession(sessionHandle)
                }
                burstTempDir.deleteRecursively()
            }
        }
    }

    // =========================================================================
    // PART 3: REAL HARDWARE 8-FRAME PRO PORTRAIT PIPELINE
    //   • 4 High-Res Sharp Subject Frames + 4 Physical Lens Focus-Sweep Depth Frames
    //   • ML Kit Person Mask + C++ 3-Channel RGB Color-Guided Hair-Strand Matting
    //   • Real Depth-from-Defocus (DFD) Object Isolation when no person is in frame (ZERO fake oval!)
    //   • Saves companion Depth+Clean sidecar for live Post-Capture Refocus & f-Stop in Gallery!
    // =========================================================================
    private fun runPortrait8FrameCapture() {
        if (!hasSafeFreeStorageMb(150L)) {
            showToast("Low free storage — free at least 150MB before Portrait 8F")
            return
        }
        val state = _uiState.value
        val fStop = state.portraitFStop
        val bokehStyle = state.portraitBokehStyle
        val tapX = if (state.focusExposure.isVisible) state.focusExposure.normalizedX else 0.5f
        val tapY = if (state.focusExposure.isVisible) state.focusExposure.normalizedY else 0.5f

        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Portrait 8F: Initializing Optical Focus Sweep...",
                    processingSubtitle = "4 High-Res Detail + 4 Real Diopter Depth Frames",
                    processingProgress = 0.04f
                )
            }

            var hiResFrames: List<Bitmap> = emptyList()
            var depthFrames: List<Bitmap> = emptyList()
            var cleanSharpBmp: Bitmap? = null
            var depthAlphaBmp: Bitmap? = null
            var bokehOutBmp: Bitmap? = null

            try {
                // Phase 1 & 2: Capture 4 High-Res + 4 Real Physical Focus-Sweep Depth Frames
                val capture = cameraController.capturePortrait8FrameSequence(
                    maxDecodeDimension = 2200
                ) { stage, detail, frac ->
                    _uiState.update {
                        it.copy(
                            processingTitle = stage,
                            processingSubtitle = detail,
                            processingProgress = frac
                        )
                    }
                }

                hiResFrames = capture.hiResFrames
                depthFrames = capture.depthFrames

                if (hiResFrames.isEmpty()) {
                    finishCapture(null, "Portrait capture failed")
                    return@launch
                }

                val w = hiResFrames[0].width
                val h = hiResFrames[0].height

                // Phase 3: Real Neural Person Detection (No Fake Oval Fallback!)
                _uiState.update {
                    it.copy(
                        processingTitle = "AI Subject & Hair-Strand Segmentation...",
                        processingSubtitle = "Checking person matte + optical depth plane",
                        processingProgress = 0.72f
                    )
                }
                val mask = aiAnalyzer.generatePortraitMask(hiResFrames[0])
                val modeDesc = if (mask.personDetected) {
                    "Person RGB Hair-Strand Matting"
                } else {
                    "Optical Focus-Sweep Object Depth"
                }

                // Phase 4: C++ 4-Frame Subject Merge + Real DFD Depth Map + RGB Guided Hair Alpha
                _uiState.update {
                    it.copy(
                        processingTitle = "C++ 8-Frame Depth & Hair Matting...",
                        processingSubtitle = modeDesc,
                        processingProgress = 0.80f
                    )
                }

                cleanSharpBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                depthAlphaBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

                val mapsOk = NativeImageEngine.nativeBuildPortrait8FrameMaps(
                    hiResFrames = hiResFrames.toTypedArray(),
                    depthFrames = depthFrames.toTypedArray(),
                    depthDiopters = capture.depthDiopters,
                    subjectDiopter = capture.subjectDiopter,
                    maskData = mask.confidence,
                    maskWidth = mask.width,
                    maskHeight = mask.height,
                    personDetected = mask.personDetected,
                    tapFocusNormX = tapX,
                    tapFocusNormY = tapY,
                    outCleanSharpBitmap = cleanSharpBmp,
                    outDepthAlphaBitmap = depthAlphaBmp
                )

                // Release all 8 input burst frames immediately to free RAM before optical bokeh pass
                hiResFrames.forEach { if (!it.isRecycled) it.recycle() }
                depthFrames.forEach { if (!it.isRecycled) it.recycle() }
                hiResFrames = emptyList()
                depthFrames = emptyList()

                if (!mapsOk) {
                    finishCapture(null, "Portrait depth synthesis failed")
                    return@launch
                }

                // Phase 5: Physical 44-Tap Optical Disc Bokeh + Foreground Hair Decontamination
                _uiState.update {
                    it.copy(
                        processingTitle = "Rendering Optical Bokeh (f/${String.format("%.1f", fStop)})...",
                        processingSubtitle = "${bokehStyle.label} • Hair Edge Decontamination",
                        processingProgress = 0.90f
                    )
                }

                bokehOutBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val initialFocusDepth = 0.04f
                NativeImageEngine.nativeRenderPortraitBokeh(
                    cleanSharpBitmap = cleanSharpBmp,
                    depthAlphaBitmap = depthAlphaBmp,
                    outputBitmap = bokehOutBmp,
                    fStop = fStop,
                    focusDepth = initialFocusDepth,
                    bokehStyle = bokehStyle.styleIndex
                )

                val graded = applyColorProfile(bokehOutBmp, state.colorProfile)
                val exifDesc = "8-Frame Hardware Portrait ($modeDesc | ${bokehStyle.label} f/${String.format("%.1f", fStop)} | FocusSweep=${capture.usedPhysicalFocusSweep})"

                val uri = mediaExport.saveBitmap(
                    bitmap = graded,
                    format = state.outputFormat,
                    prefix = "LUMINA_PORTRAIT_8F",
                    exifDescription = exifDesc,
                    gpsLocation = resolveCurrentGpsLocationIfEnabled()
                )

                // Save companion Clean Sharp + Lossless Depth/HairAlpha maps for Gallery Post-Capture Refocus!
                if (uri != null) {
                    mediaExport.savePortraitSidecar(
                        savedPhotoUri = uri,
                        cleanSharpBitmap = cleanSharpBmp,
                        depthAlphaBitmap = depthAlphaBmp,
                        initialFStop = fStop,
                        initialFocusDepth = initialFocusDepth,
                        initialBokehStyle = bokehStyle.styleIndex
                    )
                }

                if (graded !== bokehOutBmp) graded.recycle()
                val label = if (mask.personDetected) "Hair-Matte Portrait" else "Optical Object Portrait"
                finishCapture(uri, "Saved 8F $label (f/${String.format("%.1f", fStop)}) — Refocusable in Gallery!")
            } catch (e: OutOfMemoryError) {
                finishCapture(null, "Low memory during 8F Portrait")
            } catch (e: Exception) {
                finishCapture(null, "Portrait Error: ${e.message}")
            } finally {
                hiResFrames.forEach { if (!it.isRecycled) it.recycle() }
                depthFrames.forEach { if (!it.isRecycled) it.recycle() }
                cleanSharpBmp?.let { if (!it.isRecycled) it.recycle() }
                depthAlphaBmp?.let { if (!it.isRecycled) it.recycle() }
                bokehOutBmp?.let { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun toggleVideoRecording() {
        val state = _uiState.value
        if (!state.isRecordingVideo) {
            if (!hasSafeFreeStorageMb(300L)) {
                showToast("Low free storage — free at least 300MB before recording video")
                return
            }
            // Release preview AudioRecord BEFORE MediaRecorder claims the microphone!
            audioMeterManager.stopPreviewMetering()
            val prefMicDevice = audioMeterManager.findAudioDeviceInfo(state.selectedMicId)
            val file = mediaExport.createVideoOutputFile()
            val started = cameraController.startVideoRecording(
                outputFile = file,
                bitrateMbps = state.videoBitrateMbps,
                dynamicRange = state.videoDynamicRange,
                resolution = state.videoResolution,
                targetFps = state.videoFps,
                preferredAudioDevice = prefMicDevice,
                audioConfig = state.audioConfig,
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
                recordingVuJob?.cancel()
                recordingVuJob = viewModelScope.launch {
                    while (isActive) {
                        delay(60L)
                        val amp = cameraController.getRecordingMaxAmplitude()
                        val meter = audioMeterManager.computeStateFromRecorderAmplitude(amp)
                        _uiState.update { it.copy(audioMeter = meter) }
                    }
                }
            } else {
                startAudioPreviewMeter()
            }
        } else {
            recordingTimerJob?.cancel()
            recordingVuJob?.cancel()
            val file = cameraController.stopVideoRecording { showToast(it) }
            _uiState.update { it.copy(isRecordingVideo = false, recordingElapsedSec = 0) }
            if (_uiState.value.mode == CaptureMode.CINEMATIC_VIDEO) {
                startAudioPreviewMeter()
            }
            if (file != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    val uri = mediaExport.publishVideoToMediaStore(file)
                    finishCapture(uri, "Saved ${state.videoResolution.label} ${state.videoFps}fps ${state.videoDynamicRange.label} (${state.videoBitrateMbps}Mbps)")
                }
            }
        }
    }

    private fun applyLowLightGrainCleanup(src: Bitmap, isNight: Boolean): Bitmap {
        if (!isNight) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        NativeImageEngine.nativeApplyColorGrade(
            srcBitmap = src,
            dstBitmap = out,
            exposure = 0f,
            contrast = -0.04f,
            highlights = 0f,
            shadows = 0f,
            temperature = 0f,
            tint = 0f,
            saturation = -0.06f,
            vibrance = 0f,
            sharpness = -0.15f,
            vignette = 0f,
            lutPreset = 0
        )
        return out
    }

    private fun applyColorProfile(src: Bitmap, profile: ColorProfile): Bitmap {
        val customLut = _activeCustomLutData.value
        val customStrength = _uiState.value.customLutStrength
        val applyBuiltIn = (profile != ColorProfile.APPLE_NATURAL)
        val applyCustom = (customLut != null && customStrength > 0.01f)
        val anamorphicFactor = _uiState.value.anamorphicMode.squeezeFactor
        val applyAnamorphic = anamorphicFactor > 1.02f
        val applyBorder = (_uiState.value.filmBorderStyle != FilmBorderStyle.OFF)
        if (!applyBuiltIn && !applyCustom && !applyAnamorphic && !applyBorder) return src

        var stage = src
        if (applyBuiltIn) {
            val graded = Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)
            NativeImageEngine.nativeApplyColorGrade(
                srcBitmap = stage,
                dstBitmap = graded,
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
            stage = graded
        }
        if (applyCustom && customLut != null) {
            val lutDst = Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888)
            NativeImageEngine.nativeApplyCube3dLut(
                srcBitmap = stage,
                dstBitmap = lutDst,
                lutData = customLut.rgbFloats,
                lutSize = customLut.size,
                strength = customStrength
            )
            if (stage !== src) stage.recycle()
            stage = lutDst
        }
        if (applyAnamorphic) {
            val outW = stage.width
            val outH = ((stage.height.toFloat() / anamorphicFactor).roundToInt()).coerceAtLeast(64)
            val desqueezed = Bitmap.createScaledBitmap(stage, outW, outH, true)
            if (desqueezed !== stage && stage !== src) stage.recycle()
            stage = desqueezed
        }
        val borderStyle = _uiState.value.filmBorderStyle
        if (borderStyle != FilmBorderStyle.OFF) {
            val st = _uiState.value
            val fe = st.focusExposure
            val focal = fe.activeFocalLength35mm ?: st.capabilities.activeLensFocal35mm
            val ap = if (st.mode == CaptureMode.PORTRAIT_8F) String.format("f/%.1f", st.portraitFStop) else "f/1.8"
            val expStr = fe.liveExposureNs?.let { ns ->
                if (ns >= 450_000_000L) String.format("%.1fs", ns / 1_000_000_000.0)
                else "1/${(1_000_000_000.0 / ns.coerceAtLeast(1L)).toInt().coerceAtLeast(1)}s"
            } ?: "1/125s"
            val isoStr = "ISO ${fe.liveIso ?: st.manualParams.iso}"
            val profName = st.activeCustomLut?.name ?: profile.label
            val bordered = FilmBorderRenderer.applyBorder(
                source = stage,
                style = borderStyle,
                meta = FilmBorderMetadata(
                    focalLength35mm = focal,
                    apertureLabel = ap,
                    shutterLabel = expStr,
                    isoLabel = isoStr,
                    profileLabel = profName
                )
            )
            if (stage !== src) stage.recycle()
            stage = bordered
        }
        return stage
    }


    fun toggleStarShotMode() {
        val next = !_uiState.value.starShot.enabled
        _uiState.update { s ->
            s.copy(
                mode = if (next) CaptureMode.NIGHT else s.mode,
                starShot = s.starShot.copy(enabled = next)
            )
        }
        persistSettingsNow()
        showToast(
            if (next) "Star Shot ON (${formatStarTimerSec(_uiState.value.starShot.targetDurationSec)})"
            else "Star Shot OFF"
        )
    }

    fun setStarShotDurationSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(10, 300)
        _uiState.update { it.copy(starShot = it.starShot.copy(targetDurationSec = clamped)) }
        persistSettingsNow()
        showToast("Star Shot Timer: ${formatStarTimerSec(clamped)}")
    }

    fun toggleStarShotAlignment() {
        val next = !_uiState.value.starShot.starAlignEnabled
        _uiState.update { it.copy(starShot = it.starShot.copy(starAlignEnabled = next)) }
        persistSettingsNow()
        showToast(if (next) "Sub-Pixel Star Alignment ON" else "Fixed Tripod Stack (Alignment OFF)")
    }

    fun stopStarShotEarlyNow() {
        if (_uiState.value.starShot.isCapturing) {
            stopStarShotEarly = true
            showToast("Finishing Star Shot stack...")
        }
    }

    private fun formatStarTimerSec(sec: Int): String {
        val s = sec.coerceIn(0, 300)
        return if (s >= 60) {
            val m = s / 60
            val rem = s % 60
            if (rem == 0) "${m}m" else "${m}m ${rem}s"
        } else {
            "${s}s"
        }
    }

    private fun hasSafeFreeStorageMb(minFreeMb: Long = 150L): Boolean {
        return try {
            val usable = getApplication<Application>().cacheDir.usableSpace
            (usable / (1024L * 1024L)) >= minFreeMb
        } catch (_: Exception) {
            true
        }
    }

    fun runNightStarShotSession() {
        if (!hasSafeFreeStorageMb(150L)) {
            showToast("Low free storage — free at least 150MB before Star Shot")
            return
        }
        val initialState = _uiState.value
        val totalSec = initialState.starShot.targetDurationSec.coerceIn(10, 300)
        val alignStars = initialState.starShot.starAlignEnabled
        stopStarShotEarly = false
        starShotTimerJob?.cancel()

        viewModelScope.launch(Dispatchers.Default) {
            val startMs = System.currentTimeMillis()
            val deadlineMs = startMs + totalSec * 1000L
            val burstTempDir = File(getApplication<Application>().cacheDir, "star_shot_${startMs}")
            if (!burstTempDir.exists()) burstTempDir.mkdirs()

            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingTitle = "Star Shot · 0/${formatStarTimerSec(totalSec)}",
                    processingSubtitle = "Keep phone locked on tripod • Tap Shutter to finish early",
                    processingProgress = 0.02f,
                    starShot = it.starShot.copy(
                        isCapturing = true,
                        elapsedSec = 0,
                        remainingSec = totalSec,
                        framesStacked = 0
                    )
                )
            }

            starShotTimerJob = viewModelScope.launch {
                while (isActive && !stopStarShotEarly) {
                    val now = System.currentTimeMillis()
                    val elapsed = ((now - startMs) / 1000L).toInt().coerceIn(0, totalSec)
                    val remaining = ((deadlineMs - now + 999L) / 1000L).toInt().coerceIn(0, totalSec)
                    _uiState.update { st ->
                        st.copy(
                            processingTitle = "Star Shot · ${formatStarTimerSec(elapsed)} / ${formatStarTimerSec(totalSec)}",
                            processingProgress = 0.03f + 0.72f * (elapsed.toFloat() / totalSec.coerceAtLeast(1).toFloat()),
                            starShot = st.starShot.copy(
                                elapsedSec = elapsed,
                                remainingSec = remaining
                            )
                        )
                    }
                    if (now >= deadlineMs) break
                    delay(500L)
                }
            }

            var sessionHandle = 0L
            var refProxy: Bitmap? = null
            var outW = 0
            var outH = 0
            var stackedFrames = 0

            try {
                while (System.currentTimeMillis() < deadlineMs && !stopStarShotEarly) {
                    val frame = cameraController.captureSingleFastBurstFrame(maxDecodeDimension = 3200)
                    if (frame != null) {
                        try {
                            if (sessionHandle == 0L) {
                                outW = frame.width
                                outH = frame.height
                                sessionHandle = NativeImageEngine.nativeCreateNightSession(outW, outH)
                                if (sessionHandle == 0L) break
                                if (alignStars) {
                                    val pw = 640
                                    val ph = ((640f * frame.height) / frame.width.coerceAtLeast(1)).roundToInt().coerceAtLeast(160)
                                    refProxy = Bitmap.createScaledBitmap(frame, pw, ph, true)
                                }
                                NativeImageEngine.nativeAccumulateNightFrame(sessionHandle, frame, 0f, 0f, 1.0f, true)
                                stackedFrames++
                            } else {
                                var dx = 0f
                                var dy = 0f
                                val rp = refProxy
                                if (alignStars && rp != null) {
                                    val curProxy = Bitmap.createScaledBitmap(frame, rp.width, rp.height, true)
                                    val shiftXY = FloatArray(2)
                                    NativeImageEngine.nativeEstimateGradientShift(rp, curProxy, shiftXY)
                                    curProxy.recycle()
                                    dx = shiftXY[0] * (frame.width.toFloat() / rp.width.toFloat())
                                    dy = shiftXY[1] * (frame.height.toFloat() / rp.height.toFloat())
                                }
                                NativeImageEngine.nativeAccumulateNightFrame(sessionHandle, frame, dx, dy, 1.0f, false)
                                stackedFrames++
                            }
                            _uiState.update { st ->
                                st.copy(
                                    processingSubtitle = "$stackedFrames frames stacked • ${if (alignStars) "Star-Aligned" else "Fixed Tripod"} • Tap Shutter to finish",
                                    starShot = st.starShot.copy(framesStacked = stackedFrames)
                                )
                            }
                        } finally {
                            if (!frame.isRecycled) frame.recycle()
                        }
                    }
                    delay(350L)
                }
            } finally {
                stopStarShotEarly = false
                starShotTimerJob?.cancel()
                starShotTimerJob = null
                refProxy?.let { if (!it.isRecycled) it.recycle() }
                refProxy = null
            }

            try {
                if (sessionHandle == 0L || stackedFrames == 0) {
                    finishCapture(null, "Star Shot captured 0 frames")
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        processingTitle = "Finalizing Star Shot ($stackedFrames frames)...",
                        processingSubtitle = "Night Shadow Lift + Chroma Noise Reduction",
                        processingProgress = 0.88f
                    )
                }

                val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val finalized = NativeImageEngine.nativeFinalizeNightSession(
                    sessionHandle = sessionHandle,
                    outputBitmap = outBmp,
                    shadowLift = 0.60f,
                    chromaDenoiseStrength = 0.96f
                )
                NativeImageEngine.nativeDestroyNightSession(sessionHandle)
                sessionHandle = 0L

                val gradedStar = if (finalized) applyColorProfile(outBmp, initialState.colorProfile) else outBmp
                val finalStar = applyLowLightGrainCleanup(gradedStar, isNight = true)
                if (finalStar !== gradedStar && gradedStar !== outBmp) gradedStar.recycle()
                val actualElapsed = ((System.currentTimeMillis() - startMs) / 1000L).toInt().coerceAtLeast(1)
                val uri = mediaExport.saveBitmap(
                    bitmap = finalStar,
                    format = initialState.outputFormat,
                    prefix = "LUMINA_STAR_${stackedFrames}F_${actualElapsed}S",
                    exifDescription = "Night Star Shot (${actualElapsed}s timer, $stackedFrames stacked frames, align=$alignStars)",
                    embedUltraHdrGainmap = initialState.ultraHdrEnabled && initialState.capabilities.supportsUltraHdrGainmap,
                    maxHdrBoostRatio = 3.5f,
                    gpsLocation = resolveCurrentGpsLocationIfEnabled()
                )
                if (finalStar !== outBmp) finalStar.recycle()
                outBmp.recycle()

                _uiState.update { st ->
                    st.copy(
                        starShot = st.starShot.copy(
                            isCapturing = false,
                            elapsedSec = 0,
                            remainingSec = 0,
                            framesStacked = 0
                        )
                    )
                }
                finishCapture(uri, "Saved Star Shot ($stackedFrames frames · ${formatStarTimerSec(actualElapsed)})!")
            } catch (e: Exception) {
                _uiState.update { st ->
                    st.copy(
                        starShot = st.starShot.copy(
                            isCapturing = false,
                            elapsedSec = 0,
                            remainingSec = 0,
                            framesStacked = 0
                        )
                    )
                }
                finishCapture(null, "Star Shot Error: ${e.message}")
            } finally {
                if (sessionHandle != 0L) NativeImageEngine.nativeDestroyNightSession(sessionHandle)
                _uiState.update { st ->
                    st.copy(
                        starShot = st.starShot.copy(
                            isCapturing = false,
                            elapsedSec = 0,
                            remainingSec = 0,
                            framesStacked = 0
                        )
                    )
                }
                burstTempDir.deleteRecursively()
            }
        }
    }

    private fun finishCapture(uri: Uri?, message: String) {
        _uiState.update {
            it.copy(
                isProcessing = false,
                processingProgress = 0f,
                processingTitle = "",
                processingSubtitle = "",
                lastSavedUri = uri ?: it.lastSavedUri,
                statusToast = message
            )
        }
        refreshGallery()
        viewModelScope.launch {
            delay(3600L)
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
        if (isRefreshingGallery) return
        isRefreshingGallery = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val items = mediaExport.loadGalleryMedia()
                _galleryItems.value = items
            } finally {
                isRefreshingGallery = false
            }
        }
    }

    private fun cleanupStaleTempCacheDirs(maxAgeMs: Long = 600_000L) {
        try {
            val cache = getApplication<Application>().cacheDir
            val now = System.currentTimeMillis()
            val prefixes = listOf("star_shot_", "hdr_mfsr_", "night_stack_")
            cache.listFiles()?.filter { f ->
                f.isDirectory && prefixes.any { f.name.startsWith(it) } && (now - f.lastModified()) > maxAgeMs
            }?.forEach { stale ->
                try { stale.deleteRecursively() } catch (_: Exception) {}
            }
        } catch (_: Exception) {
        }
    }

    override fun onCleared() {
        super.onCleared()
        selfTimerJob?.cancel()
        starShotTimerJob?.cancel()
        timelapseTimerJob?.cancel()
        burstCaptureJob?.cancel()
        persistSettingsNow()
        audioMeterManager.stopPreviewMetering()
        cameraController.closeCamera()
        cameraController.stopBackgroundThread()
        aiAnalyzer.close()
    }
}
