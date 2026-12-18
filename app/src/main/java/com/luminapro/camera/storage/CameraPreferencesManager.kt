package com.luminapro.camera.storage

import android.content.Context
import com.luminapro.camera.model.*

data class CameraPresetPayload(
    val slot: Int,
    val title: String,
    val isUserSaved: Boolean,
    val mode: CaptureMode,
    val outputFormat: OutputFormat,
    val colorProfile: ColorProfile,
    val customLutId: String?,
    val customLutStrength: Float,
    val hudStyle: HudStyle,
    val manualParams: ProManualParams,
    val portraitFStop: Float,
    val portraitBokehStyle: BokehStyle,
    val videoResolution: VideoResolution,
    val videoFps: Int,
    val videoDynamicRange: VideoDynamicRange,
    val videoBitrateMbps: Int,
    val focusPeakingEnabled: Boolean,
    val zebrasEnabled: Boolean,
    val falseColorEnabled: Boolean,
    val filmBorderStyle: FilmBorderStyle,
    val nightProfile: NightProfile,
    val hdrBracketingEnabled: Boolean,
    val ultraHdrEnabled: Boolean
) {
    fun toSummary(): CustomPresetSummary {
        val sub = "${mode.label} · ${colorProfile.label}"
        return CustomPresetSummary(slot = slot, title = title, subtitle = sub, isUserSaved = isUserSaved)
    }
}

class CameraPreferencesManager(context: Context) {

    private val prefs = context.getSharedPreferences("lumina_pro_camera_prefs_v14", Context.MODE_PRIVATE)

    fun savePersistentState(state: CameraUiState) {
        prefs.edit().apply {
            putString("mode", state.mode.name)
            putString("outputFormat", state.outputFormat.name)
            putString("colorProfile", state.colorProfile.name)
            putString("hudStyle", state.hudStyle.name)
            putString("refreshRateMode", state.refreshRateMode.name)
            putBoolean("showGrid", state.showGrid)
            putBoolean("showHistogram", state.showHistogram)
            putBoolean("volumeButtonShutter", state.volumeButtonShutterEnabled)
            putBoolean("useMaxSensorArea", state.useMaxSensorArea)
            putBoolean("hdrBracketing", state.hdrBracketingEnabled)
            putBoolean("ultraHdr", state.ultraHdrEnabled)
            putString("nightProfile", state.nightProfile.name)
            putBoolean("lowLightBoost", state.lowLightBoostEnabled)
            putFloat("portraitFStop", state.portraitFStop)
            putString("portraitBokehStyle", state.portraitBokehStyle.name)
            putInt("superResFrames", state.superResFrameCount)
            putString("videoResolution", state.videoResolution.name)
            putInt("videoFps", state.videoFps)
            putString("videoDynamicRange", state.videoDynamicRange.name)
            putInt("videoBitrateMbps", state.videoBitrateMbps)
            putBoolean("logToRec709Assist", state.logToRec709Assist)
            putBoolean("dslrAfEnabled", state.dslrAf.enabled)
            putBoolean("focusPeaking", state.focusPeakingEnabled)
            putString("peakingColor", state.peakingColor.name)
            putBoolean("zebras", state.zebrasEnabled)
            putString("selfTimer", state.selfTimer.name)
            putString("timelapseInterval", state.timelapseInterval.name)
            putString("filmBorderStyle", state.filmBorderStyle.name)
            putString("activeCustomLutId", state.activeCustomLut?.id ?: "")
            putFloat("customLutStrength", state.customLutStrength)
            putString("scopeMode", state.scopeMode.name)
            putString("anamorphicMode", state.anamorphicMode.name)
            putString("cinemaShutterAngle", state.cinemaShutterAngle.name)
            putInt("audioGainDb", state.audioConfig.gainDb)
            putBoolean("audioNr", state.audioConfig.noiseSuppressorEnabled)
            putBoolean("audioWind", state.audioConfig.windHighPassEnabled)
            putBoolean("audioAgc", state.audioConfig.autoGainControlEnabled)
            putBoolean("gpsGeoTag", state.gpsGeoTagEnabled)
            putBoolean("modeDeepCustomEnabled", state.modeCustomization.deepCustomizationEnabled)
            putString("mcPhotoProf", state.modeCustomization.defaultPhotoProfile.name)
            putString("mcPhotoFmt", state.modeCustomization.defaultPhotoFormat.name)
            putString("mcPhotoBorder", state.modeCustomization.defaultPhotoBorder.name)
            putString("mcNightProf", state.modeCustomization.defaultNightProfile.name)
            putBoolean("mcNightUhdr", state.modeCustomization.defaultNightUltraHdr)
            putInt("mcSrFrames", state.modeCustomization.defaultSuperResFrames)
            putBoolean("mcSrHdr", state.modeCustomization.defaultSuperResHdr)
            putFloat("mcPortFStop", state.modeCustomization.defaultPortraitFStop)
            putString("mcPortBokeh", state.modeCustomization.defaultPortraitBokeh.name)
            putString("mcCineRes", state.modeCustomization.defaultCineResolution.name)
            putInt("mcCineFps", state.modeCustomization.defaultCineFps)
            putString("mcCineDr", state.modeCustomization.defaultCineDynamicRange.name)
            putInt("mcCineBit", state.modeCustomization.defaultCineBitrateMbps)
            putString("mcTlIv", state.modeCustomization.defaultTimelapseInterval.name)
            putString("mcLeStyle", state.modeCustomization.defaultLongExpStyle.name)
            putString("mcLeFrames", state.modeCustomization.defaultLongExpFrames.name)
            putString("mcShutterAngle", state.modeCustomization.defaultProShutterAngle.name)
            putString("updateChannel", state.updateChannel.name)
            putString("updateFeedUrl", state.updateFeedUrl)
            putInt("remindAfterMinutes", state.remindAfterMinutes)
            putLong("remindSnoozeUntilMs", state.remindSnoozeUntilMs)
            putBoolean("starShotEnabled", state.starShot.enabled)
            putInt("starShotDurationSec", state.starShot.targetDurationSec.coerceIn(10, 300))
            putBoolean("starShotAlign", state.starShot.starAlignEnabled)
            putBoolean("rhThermalAuto", state.releaseHardening.thermalAutoThrottleEnabled)
            putBoolean("rhResetLocks", state.releaseHardening.resetTransientLocksOnLaunch)
            putBoolean("rhKeepAwake", state.releaseHardening.keepScreenAwakeDuringCapture)
            putString("betaGlassTheme", state.betaUi.theme.name)
            putFloat("betaLiquidFrosty", state.betaUi.liquidFrostyBlend)
            putString("betaHapticLevel", state.betaUi.hapticLevel.name)
            putFloat("betaSrDetail", state.betaUi.superResDetailBoost)
            putFloat("betaLeNd", state.betaUi.longExpNdStrength)
            apply()
        }
    }

    fun applyPersistentState(base: CameraUiState): CameraUiState {
        if (!prefs.contains("mode")) return base
        val mode = enumOrDefault(prefs.getString("mode", null), base.mode)
        val outputFormat = enumOrDefault(prefs.getString("outputFormat", null), base.outputFormat)
        val colorProfile = enumOrDefault(prefs.getString("colorProfile", null), base.colorProfile)
        val hudStyle = enumOrDefault(prefs.getString("hudStyle", null), base.hudStyle)
        val refreshRateMode = enumOrDefault(prefs.getString("refreshRateMode", null), base.refreshRateMode)
        val nightProfile = enumOrDefault(prefs.getString("nightProfile", null), base.nightProfile)
        val bokehStyle = enumOrDefault(prefs.getString("portraitBokehStyle", null), base.portraitBokehStyle)
        val videoRes = enumOrDefault(prefs.getString("videoResolution", null), base.videoResolution)
        val videoDr = enumOrDefault(prefs.getString("videoDynamicRange", null), base.videoDynamicRange)
        val peakColor = enumOrDefault(prefs.getString("peakingColor", null), base.peakingColor)
        val selfTimer = enumOrDefault(prefs.getString("selfTimer", null), base.selfTimer)
        val tlInterval = enumOrDefault(prefs.getString("timelapseInterval", null), base.timelapseInterval)
        val filmBorder = enumOrDefault(prefs.getString("filmBorderStyle", null), base.filmBorderStyle)
        val scopeMode = enumOrDefault(prefs.getString("scopeMode", null), base.scopeMode)
        val anamorphicMode = enumOrDefault(prefs.getString("anamorphicMode", null), base.anamorphicMode)
        val cinemaAngle = enumOrDefault(prefs.getString("cinemaShutterAngle", null), base.cinemaShutterAngle)

        return base.copy(
            mode = mode,
            showProDrawer = (mode == CaptureMode.PRO),
            outputFormat = outputFormat,
            colorProfile = colorProfile,
            hudStyle = hudStyle,
            refreshRateMode = refreshRateMode,
            showGrid = prefs.getBoolean("showGrid", base.showGrid),
            volumeButtonShutterEnabled = prefs.getBoolean("volumeButtonShutter", base.volumeButtonShutterEnabled),
            useMaxSensorArea = prefs.getBoolean("useMaxSensorArea", base.useMaxSensorArea),
            hdrBracketingEnabled = prefs.getBoolean("hdrBracketing", base.hdrBracketingEnabled),
            ultraHdrEnabled = prefs.getBoolean("ultraHdr", base.ultraHdrEnabled),
            nightProfile = nightProfile,
            lowLightBoostEnabled = prefs.getBoolean("lowLightBoost", base.lowLightBoostEnabled),
            portraitFStop = prefs.getFloat("portraitFStop", base.portraitFStop).coerceIn(1.4f, 16f),
            portraitBokehStyle = bokehStyle,
            superResFrameCount = prefs.getInt("superResFrames", base.superResFrameCount).coerceIn(8, 20),
            videoResolution = videoRes,
            videoFps = if (prefs.getInt("videoFps", base.videoFps) >= 60) 60 else 30,
            videoDynamicRange = videoDr,
            videoBitrateMbps = prefs.getInt("videoBitrateMbps", base.videoBitrateMbps).coerceIn(25, 200),
            logToRec709Assist = prefs.getBoolean("logToRec709Assist", base.logToRec709Assist),
            dslrAf = base.dslrAf.copy(enabled = prefs.getBoolean("dslrAfEnabled", base.dslrAf.enabled)),
            focusPeakingEnabled = prefs.getBoolean("focusPeaking", base.focusPeakingEnabled),
            peakingColor = peakColor,
            zebrasEnabled = prefs.getBoolean("zebras", base.zebrasEnabled),
            selfTimer = selfTimer,
            timelapseInterval = tlInterval,
            filmBorderStyle = filmBorder,
            scopeMode = scopeMode,
            showHistogram = (scopeMode != CinemaScopeMode.OFF),
            anamorphicMode = anamorphicMode,
            cinemaShutterAngle = cinemaAngle,
            audioConfig = AudioCaptureConfig(
                gainDb = prefs.getInt("audioGainDb", 0).coerceIn(-6, 12),
                noiseSuppressorEnabled = prefs.getBoolean("audioNr", true),
                windHighPassEnabled = prefs.getBoolean("audioWind", false),
                autoGainControlEnabled = prefs.getBoolean("audioAgc", false)
            ),
            gpsGeoTagEnabled = prefs.getBoolean("gpsGeoTag", false),
            modeCustomization = ModeCustomizationSettings(
                deepCustomizationEnabled = prefs.getBoolean("modeDeepCustomEnabled", true),
                defaultPhotoProfile = enumOrDefault(prefs.getString("mcPhotoProf", null), base.modeCustomization.defaultPhotoProfile),
                defaultPhotoFormat = enumOrDefault(prefs.getString("mcPhotoFmt", null), base.modeCustomization.defaultPhotoFormat),
                defaultPhotoBorder = enumOrDefault(prefs.getString("mcPhotoBorder", null), base.modeCustomization.defaultPhotoBorder),
                defaultNightProfile = enumOrDefault(prefs.getString("mcNightProf", null), base.modeCustomization.defaultNightProfile),
                defaultNightUltraHdr = prefs.getBoolean("mcNightUhdr", true),
                defaultSuperResFrames = prefs.getInt("mcSrFrames", 8).coerceIn(8, 20),
                defaultSuperResHdr = prefs.getBoolean("mcSrHdr", true),
                defaultPortraitFStop = prefs.getFloat("mcPortFStop", 2.0f).coerceIn(1.4f, 16f),
                defaultPortraitBokeh = enumOrDefault(prefs.getString("mcPortBokeh", null), base.modeCustomization.defaultPortraitBokeh),
                defaultCineResolution = enumOrDefault(prefs.getString("mcCineRes", null), base.modeCustomization.defaultCineResolution),
                defaultCineFps = if (prefs.getInt("mcCineFps", 30) >= 60) 60 else 30,
                defaultCineDynamicRange = enumOrDefault(prefs.getString("mcCineDr", null), base.modeCustomization.defaultCineDynamicRange),
                defaultCineBitrateMbps = prefs.getInt("mcCineBit", 100).coerceIn(25, 200),
                defaultTimelapseInterval = enumOrDefault(prefs.getString("mcTlIv", null), base.modeCustomization.defaultTimelapseInterval),
                defaultLongExpStyle = enumOrDefault(prefs.getString("mcLeStyle", null), base.modeCustomization.defaultLongExpStyle),
                defaultLongExpFrames = enumOrDefault(prefs.getString("mcLeFrames", null), base.modeCustomization.defaultLongExpFrames),
                defaultProShutterAngle = enumOrDefault(prefs.getString("mcShutterAngle", null), base.modeCustomization.defaultProShutterAngle)
            ),
            updateChannel = enumOrDefault(prefs.getString("updateChannel", null), UpdateChannel.STABLE),
            updateFeedUrl = prefs.getString("updateFeedUrl", "") ?: "",
            remindAfterMinutes = prefs.getInt("remindAfterMinutes", 15).coerceIn(1, 1440),
            remindSnoozeUntilMs = prefs.getLong("remindSnoozeUntilMs", 0L),
            starShot = StarShotState(
                enabled = prefs.getBoolean("starShotEnabled", false),
                targetDurationSec = prefs.getInt("starShotDurationSec", 60).coerceIn(10, 300),
                isCapturing = false,
                elapsedSec = 0,
                remainingSec = 0,
                framesStacked = 0,
                starAlignEnabled = prefs.getBoolean("starShotAlign", true)
            ),
            releaseHardening = ReleaseHardeningConfig(
                thermalAutoThrottleEnabled = prefs.getBoolean("rhThermalAuto", true),
                resetTransientLocksOnLaunch = prefs.getBoolean("rhResetLocks", true),
                keepScreenAwakeDuringCapture = prefs.getBoolean("rhKeepAwake", true)
            ),
            betaUi = BetaUiStyleConfig(
                theme = enumOrDefault(prefs.getString("betaGlassTheme", null), BetaGlassTheme.BLACK_GLASS),
                liquidFrostyBlend = prefs.getFloat("betaLiquidFrosty", 0.5f).coerceIn(0f, 1f),
                hapticLevel = enumOrDefault(prefs.getString("betaHapticLevel", null), BetaHapticLevel.TACTILE),
                activeMoreFeature = BetaMoreFeature.NONE,
                superResDetailBoost = prefs.getFloat("betaSrDetail", 0.65f).coerceIn(0f, 1f),
                longExpNdStrength = prefs.getFloat("betaLeNd", 0.75f).coerceIn(0f, 1f)
            ),
            customLutStrength = prefs.getFloat("customLutStrength", 1.0f).coerceIn(0f, 1f)
        )
    }

    fun getSavedCustomLutId(): String? {
        return prefs.getString("activeCustomLutId", null)?.takeIf { it.isNotBlank() }
    }

    // =========================================================================
    // C1 / C2 / C3 CUSTOM PRO PRESET SLOTS
    // =========================================================================
    fun savePresetSlot(slot: Int, state: CameraUiState, customTitle: String? = null): CameraPresetPayload {
        val p = "preset_${slot}_"
        val title = customTitle ?: "C$slot · ${state.mode.label.take(8)}"
        prefs.edit().apply {
            putBoolean("${p}saved", true)
            putString("${p}title", title)
            putString("${p}mode", state.mode.name)
            putString("${p}fmt", state.outputFormat.name)
            putString("${p}profile", state.colorProfile.name)
            putString("${p}lutId", state.activeCustomLut?.id ?: "")
            putFloat("${p}lutStr", state.customLutStrength)
            putString("${p}hud", state.hudStyle.name)
            putString("${p}expMode", state.manualParams.exposureMode.name)
            putInt("${p}iso", state.manualParams.iso)
            putLong("${p}shutter", state.manualParams.shutterSpeedNs)
            putInt("${p}ev", state.manualParams.evCompensation)
            putInt("${p}wbK", state.manualParams.whiteBalanceKelvin)
            putBoolean("${p}manWb", state.manualParams.manualWhiteBalance)
            putFloat("${p}fStop", state.portraitFStop)
            putString("${p}bokeh", state.portraitBokehStyle.name)
            putString("${p}vRes", state.videoResolution.name)
            putInt("${p}vFps", state.videoFps)
            putString("${p}vDr", state.videoDynamicRange.name)
            putInt("${p}vBit", state.videoBitrateMbps)
            putBoolean("${p}peak", state.focusPeakingEnabled)
            putBoolean("${p}zebra", state.zebrasEnabled)
            putBoolean("${p}falseCol", state.falseColorEnabled)
            putString("${p}border", state.filmBorderStyle.name)
            putString("${p}night", state.nightProfile.name)
            putBoolean("${p}hdrB", state.hdrBracketingEnabled)
            putBoolean("${p}uhdr", state.ultraHdrEnabled)
            apply()
        }
        return loadPresetSlot(slot)
    }

    fun loadPresetSlot(slot: Int): CameraPresetPayload {
        val p = "preset_${slot}_"
        if (!prefs.getBoolean("${p}saved", false)) {
            return defaultPresetForSlot(slot)
        }
        val def = defaultPresetForSlot(slot)
        val expMode = enumOrDefault(prefs.getString("${p}expMode", null), def.manualParams.exposureMode)
        val man = ProManualParams(
            exposureMode = expMode,
            iso = prefs.getInt("${p}iso", def.manualParams.iso),
            shutterSpeedNs = prefs.getLong("${p}shutter", def.manualParams.shutterSpeedNs),
            evCompensation = prefs.getInt("${p}ev", def.manualParams.evCompensation),
            whiteBalanceKelvin = prefs.getInt("${p}wbK", def.manualParams.whiteBalanceKelvin),
            manualWhiteBalance = prefs.getBoolean("${p}manWb", def.manualParams.manualWhiteBalance),
            manualFocusDistance = null
        )
        return CameraPresetPayload(
            slot = slot,
            title = prefs.getString("${p}title", def.title) ?: def.title,
            isUserSaved = true,
            mode = enumOrDefault(prefs.getString("${p}mode", null), def.mode),
            outputFormat = enumOrDefault(prefs.getString("${p}fmt", null), def.outputFormat),
            colorProfile = enumOrDefault(prefs.getString("${p}profile", null), def.colorProfile),
            customLutId = prefs.getString("${p}lutId", null)?.takeIf { it.isNotBlank() },
            customLutStrength = prefs.getFloat("${p}lutStr", 1.0f).coerceIn(0f, 1f),
            hudStyle = enumOrDefault(prefs.getString("${p}hud", null), def.hudStyle),
            manualParams = man,
            portraitFStop = prefs.getFloat("${p}fStop", def.portraitFStop).coerceIn(1.4f, 16f),
            portraitBokehStyle = enumOrDefault(prefs.getString("${p}bokeh", null), def.portraitBokehStyle),
            videoResolution = enumOrDefault(prefs.getString("${p}vRes", null), def.videoResolution),
            videoFps = if (prefs.getInt("${p}vFps", def.videoFps) >= 60) 60 else 30,
            videoDynamicRange = enumOrDefault(prefs.getString("${p}vDr", null), def.videoDynamicRange),
            videoBitrateMbps = prefs.getInt("${p}vBit", def.videoBitrateMbps).coerceIn(25, 200),
            focusPeakingEnabled = prefs.getBoolean("${p}peak", def.focusPeakingEnabled),
            zebrasEnabled = prefs.getBoolean("${p}zebra", def.zebrasEnabled),
            falseColorEnabled = prefs.getBoolean("${p}falseCol", def.falseColorEnabled),
            filmBorderStyle = enumOrDefault(prefs.getString("${p}border", null), def.filmBorderStyle),
            nightProfile = enumOrDefault(prefs.getString("${p}night", null), def.nightProfile),
            hdrBracketingEnabled = prefs.getBoolean("${p}hdrB", def.hdrBracketingEnabled),
            ultraHdrEnabled = prefs.getBoolean("${p}uhdr", def.ultraHdrEnabled)
        )
    }

    fun listPresetSummaries(): List<CustomPresetSummary> {
        return listOf(1, 2, 3).map { loadPresetSlot(it).toSummary() }
    }

    private fun defaultPresetForSlot(slot: Int): CameraPresetPayload {
        return when (slot) {
            1 -> CameraPresetPayload(
                slot = 1,
                title = "C1 Street",
                isUserSaved = false,
                mode = CaptureMode.PRO,
                outputFormat = OutputFormat.JPEG,
                colorProfile = ColorProfile.LEICA_AUTHENTIC,
                customLutId = null,
                customLutStrength = 1.0f,
                hudStyle = HudStyle.LUMINA_HYBRID,
                manualParams = ProManualParams(
                    exposureMode = ExposurePriorityMode.SHUTTER_PRIORITY,
                    iso = 200,
                    shutterSpeedNs = 4_000_000L // 1/250s street freeze
                ),
                portraitFStop = 2.0f,
                portraitBokehStyle = BokehStyle.LEICA_SWIRL,
                videoResolution = VideoResolution.UHD_4K,
                videoFps = 30,
                videoDynamicRange = VideoDynamicRange.LOG,
                videoBitrateMbps = 100,
                focusPeakingEnabled = false,
                zebrasEnabled = false,
                falseColorEnabled = false,
                filmBorderStyle = FilmBorderStyle.LEICA_WHITE,
                nightProfile = NightProfile.HANDHELD_12F,
                hdrBracketingEnabled = true,
                ultraHdrEnabled = true
            )
            2 -> CameraPresetPayload(
                slot = 2,
                title = "C2 Cine 4K",
                isUserSaved = false,
                mode = CaptureMode.CINEMATIC_VIDEO,
                outputFormat = OutputFormat.JPEG,
                colorProfile = ColorProfile.CINEMATIC_TEAL,
                customLutId = null,
                customLutStrength = 1.0f,
                hudStyle = HudStyle.BLACKMAGIC_CINE,
                manualParams = ProManualParams(exposureMode = ExposurePriorityMode.AUTO),
                portraitFStop = 1.8f,
                portraitBokehStyle = BokehStyle.NATURAL_OPTICAL,
                videoResolution = VideoResolution.UHD_4K,
                videoFps = 30,
                videoDynamicRange = VideoDynamicRange.LOG,
                videoBitrateMbps = 150,
                focusPeakingEnabled = true,
                zebrasEnabled = true,
                falseColorEnabled = false,
                filmBorderStyle = FilmBorderStyle.OFF,
                nightProfile = NightProfile.HANDHELD_12F,
                hdrBracketingEnabled = true,
                ultraHdrEnabled = true
            )
            else -> CameraPresetPayload(
                slot = 3,
                title = "C3 Night",
                isUserSaved = false,
                mode = CaptureMode.NIGHT,
                outputFormat = OutputFormat.JPEG,
                colorProfile = ColorProfile.LEICA_VIBRANT,
                customLutId = null,
                customLutStrength = 1.0f,
                hudStyle = HudStyle.LUMINA_HYBRID,
                manualParams = ProManualParams(exposureMode = ExposurePriorityMode.AUTO),
                portraitFStop = 1.6f,
                portraitBokehStyle = BokehStyle.NATURAL_OPTICAL,
                videoResolution = VideoResolution.UHD_4K,
                videoFps = 30,
                videoDynamicRange = VideoDynamicRange.SDR,
                videoBitrateMbps = 100,
                focusPeakingEnabled = false,
                zebrasEnabled = false,
                falseColorEnabled = false,
                filmBorderStyle = FilmBorderStyle.CINE_DARK,
                nightProfile = NightProfile.DEEP_NIGHT_16F,
                hdrBracketingEnabled = true,
                ultraHdrEnabled = true
            )
        }
    }

    fun resetAllPreferencesToDefaults() {
        prefs.edit().clear().apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T {
        if (name.isNullOrBlank()) return fallback
        return try {
            enumValueOf<T>(name)
        } catch (_: Exception) {
            fallback
        }
    }
}
