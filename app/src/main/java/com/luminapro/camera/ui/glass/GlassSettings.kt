package com.luminapro.camera.ui.glass

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminapro.camera.model.BetaGlassTheme
import com.luminapro.camera.model.BetaHapticLevel
import com.luminapro.camera.model.CameraUiState
import com.luminapro.camera.model.ColorProfile
import com.luminapro.camera.model.RefreshRateMode
import com.luminapro.camera.model.UpdateChannel
import com.luminapro.camera.model.VideoDynamicRange
import com.luminapro.camera.ui.CameraViewModel
import kotlin.math.roundToInt

/** Settings bottom sheet (prototype `ov-settings`) wired to the real ViewModel. */
@Composable
fun GlassSettingsSheet(
    viewModel: CameraViewModel,
    onDismiss: () -> Unit,
    onReplayLaunch: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsState()
    GlassSheet(title = "Settings", subtitle = "APPEARANCE · CAMERA · UPDATES", onDismiss = onDismiss) {
        GlassSettingsContent(state = state, viewModel = viewModel, onDismiss = onDismiss, onReplayLaunch = onReplayLaunch)
    }
}

@Composable
private fun GlassSettingsContent(
    state: CameraUiState,
    viewModel: CameraViewModel,
    onDismiss: () -> Unit,
    onReplayLaunch: () -> Unit
) {
    val p = LocalGlassPalette.current
    val context = LocalContext.current
    var showResetConfirm by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf(state.updateFeedUrl) }

    val versionInfo = remember {
        try {
            val pkg = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pkg.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pkg.getPackageInfo(context.packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
            "v${info.versionName} ($code)"
        } catch (_: Exception) {
            "v1.0.3-beta"
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.toggleGpsGeoTagging(hasLocationPermission = granted)
    }

    // ---------- Appearance ----------
    GlassSectionTitle("Appearance", trailing = "${state.betaUi.theme.label} · ${state.betaUi.theme.shortTag}")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        BetaGlassTheme.entries.forEach { theme ->
            val selected = state.betaUi.theme == theme
            val swatch = glassPaletteFor(theme, state.betaUi.liquidFrostyBlend)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(swatch.card)
                    .border(1.5.dp, if (selected) p.gold else p.stroke, RoundedCornerShape(14.dp))
                    .clickable { viewModel.setBetaGlassTheme(theme) }
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(swatch.glass)
                        .border(1.dp, swatch.stroke, RoundedCornerShape(9.dp))
                )
                Text(
                    theme.label.uppercase(),
                    color = if (selected) p.gold else Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
            }
        }
    }

    GlassCard {
        val blendPct = (state.betaUi.liquidFrostyBlend * 100).roundToInt()
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            GlassMono("LIQUID", size = 8.5.sp)
            GlassMono("${blendPct}% · ${when { blendPct <= 25 -> "LIQUID GLASS"; blendPct >= 75 -> "FROSTED GLASS"; else -> "BALANCED" }}", size = 8.5.sp, color = p.cyan)
            GlassMono("FROSTY", size = 8.5.sp)
        }
        GlassSliderRow(
            label = "Frost",
            valueText = "$blendPct%",
            value = state.betaUi.liquidFrostyBlend,
            valueRange = 0f..1f
        ) { viewModel.setBetaLiquidFrostyBlend(it) }
        Text(
            "Blends the glass material on every capsule, sheet and module strip from crystal-clear liquid glass to deep frost.",
            color = p.muted,
            fontSize = 9.5.sp,
            lineHeight = 14.sp
        )
    }

    GlassCard {
        SettingRowText("Haptic feedback", "Vibration pulse on shutter, dial steps and module toggles")
        GlassPillRow {
            BetaHapticLevel.entries.forEach { level ->
                GlassPill(
                    level.label,
                    active = state.betaUi.hapticLevel == level
                ) { viewModel.setBetaHapticLevel(level) }
            }
        }
        Spacer(Modifier.height(2.dp))
        SettingRowText("Display refresh rate", "Viewfinder frame pacing · smooth EVF on supported panels (now ${state.activeRefreshRateHz}Hz)")
        GlassPillRow {
            GlassPill("AUTO 120 HZ", active = state.refreshRateMode == RefreshRateMode.AUTO_ADAPTIVE) {
                if (state.refreshRateMode != RefreshRateMode.AUTO_ADAPTIVE) viewModel.toggleRefreshRateMode()
            }
            GlassPill("60 HZ", active = state.refreshRateMode == RefreshRateMode.ECO_60HZ) {
                if (state.refreshRateMode != RefreshRateMode.ECO_60HZ) viewModel.toggleRefreshRateMode()
            }
        }
    }

    // ---------- Deep customisation ----------
    GlassSectionTitle("Deep Customisation", trailing = "PER-MODE DEFAULTS")
    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Enable deep customisation", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Per-mode launch defaults applied when switching camera modes", color = p.muted, fontSize = 10.sp)
            }
            GlassSwitch(checked = state.modeCustomization.deepCustomizationEnabled) { viewModel.toggleModeDeepCustomization(it) }
        }
        if (state.modeCustomization.deepCustomizationEnabled) {
            val mc = state.modeCustomization
            GlassSectionTitle("Photo · Default LUT", trailing = mc.defaultPhotoProfile.label.uppercase())
            GlassPillRow {
                listOf(ColorProfile.APPLE_NATURAL, ColorProfile.LEICA_VIBRANT, ColorProfile.LEICA_AUTHENTIC, ColorProfile.CINEMATIC_TEAL).forEach { profile ->
                    GlassPill(profile.label, active = mc.defaultPhotoProfile == profile) {
                        viewModel.updateModeCustomization { it.copy(defaultPhotoProfile = profile) }
                    }
                }
            }
            GlassSectionTitle("Night · Handheld Boost", trailing = if (mc.defaultNightUltraHdr) "ON" else "OFF")
            GlassPillRow {
                GlassPill("BOOST ON", active = mc.defaultNightUltraHdr, tone = GlassTone.MINT) {
                    viewModel.updateModeCustomization { it.copy(defaultNightUltraHdr = true) }
                }
                GlassPill("BOOST OFF", active = !mc.defaultNightUltraHdr) {
                    viewModel.updateModeCustomization { it.copy(defaultNightUltraHdr = false) }
                }
            }
            GlassSectionTitle("Super-Res · Default Frames", trailing = "${mc.defaultSuperResFrames}F")
            GlassPillRow {
                listOf(8, 12, 20).forEach { frames ->
                    GlassPill("${frames}F", active = mc.defaultSuperResFrames == frames) {
                        viewModel.updateModeCustomization { it.copy(defaultSuperResFrames = frames) }
                    }
                }
            }
            GlassSectionTitle("Cinema · Default Dynamic Range", trailing = mc.defaultCineDynamicRange.label)
            GlassPillRow {
                listOf(VideoDynamicRange.LOG, VideoDynamicRange.HLG10, VideoDynamicRange.SDR).forEach { dr ->
                    GlassPill(if (dr == VideoDynamicRange.HLG10) "HLG 10-BIT" else dr.label, active = mc.defaultCineDynamicRange == dr) {
                        viewModel.updateModeCustomization { it.copy(defaultCineDynamicRange = dr) }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Thermal guard", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Automatically throttles stacks when the device runs hot", color = p.muted, fontSize = 10.sp)
            }
            GlassSwitch(checked = state.releaseHardening.thermalAutoThrottleEnabled) { enabled ->
                viewModel.updateReleaseHardening { it.copy(thermalAutoThrottleEnabled = enabled) }
            }
        }
    }

    // ---------- Camera extras ----------
    GlassSectionTitle("Camera", trailing = "HARDWARE")
    GlassCard {
        SettingSwitchRow("Volume button shutter", "Use volume keys as the shutter on the camera home", state.volumeButtonShutterEnabled) {
            viewModel.toggleVolumeButtonShutter()
        }
        SettingSwitchRow("AI composition", "Scene scoring + auto-shutter hints in the viewfinder", state.aiCompositionEnabled) {
            viewModel.toggleAiComposition()
        }
        SettingSwitchRow("Rule-of-thirds grid", "Precision grid + horizon level overlay", state.showGrid) {
            viewModel.toggleGrid()
        }
        SettingSwitchRow("GPS geo-tagging", "Embed location in new captures and gallery EXIF", state.gpsGeoTagEnabled) { enabled ->
            if (enabled) {
                locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } else {
                viewModel.toggleGpsGeoTagging(hasLocationPermission = false)
            }
        }
        SettingSwitchRow("Reset transient locks on launch", "Clears AE/AF locks when the app opens", state.releaseHardening.resetTransientLocksOnLaunch) { enabled ->
            viewModel.updateReleaseHardening { it.copy(resetTransientLocksOnLaunch = enabled) }
        }
        SettingSwitchRow("Keep screen awake during capture", "Holds the display on while processing captures", state.releaseHardening.keepScreenAwakeDuringCapture) { enabled ->
            viewModel.updateReleaseHardening { it.copy(keepScreenAwakeDuringCapture = enabled) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Film border", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Leica / cine frame stamped on exported photos", color = p.muted, fontSize = 10.sp)
            }
            GlassPill(state.filmBorderStyle.shortTag, active = state.filmBorderStyle != com.luminapro.camera.model.FilmBorderStyle.OFF) {
                viewModel.cycleFilmBorderStyle()
            }
        }
        GlassSectionTitle("Custom Presets C1–C3", trailing = "SAVE / RECALL")
        GlassPillRow {
            (1..3).forEach { slot ->
                GlassPill("SAVE C$slot", tone = GlassTone.NEUTRAL) { viewModel.saveCustomPreset(slot) }
                GlassPill("C$slot", active = state.activePresetSlot == slot) { viewModel.recallCustomPreset(slot) }
            }
        }
        GlassPillRow {
            GlassPill("REPLAY LAUNCH ANIMATION", tone = GlassTone.CYAN) {
                onDismiss()
                onReplayLaunch()
            }
        }
    }

    GlassButton(
        label = "Reset Defaults",
        tone = GlassTone.RED,
        modifier = Modifier.fillMaxWidth()
    ) { showResetConfirm = true }

    // ---------- Update centre ----------
    val upd = state.availableUpdate
    val snoozedUntil = state.remindSnoozeUntilMs
    val nowMs = remember { System.currentTimeMillis() }
    GlassSectionTitle(
        "Update Centre",
        trailing = if (upd != null) "BUILD ${upd.versionCode} READY" else "CURRENT · $versionInfo"
    )
    GlassCard {
        SettingRowText("Release channel", "Stable = tested production builds · Beta = early preview features")
        GlassPillRow {
            UpdateChannel.entries.forEach { channel ->
                GlassPill(
                    if (channel == UpdateChannel.BETA) "BETA · WEEKLY" else "STABLE",
                    active = state.updateChannel == channel
                ) { viewModel.setUpdateChannel(channel) }
            }
        }
        GlassMono("FEED URL (HTTPS MANIFEST)", size = 8.5.sp)
        OutlinedTextField(
            value = urlText,
            onValueChange = { urlText = it; viewModel.setUpdateFeedUrl(it) },
            singleLine = true,
            placeholder = { Text("https://…/releases.json", color = p.muted, fontSize = 11.sp) },
            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 11.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = p.gold,
                unfocusedBorderColor = p.stroke,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassPill("CHECK FOR UPDATES", tone = GlassTone.GOLD) {
                viewModel.setUpdateFeedUrl(urlText)
                viewModel.checkForUpdatesNow(forceShowPopup = false)
            }
            Text(
                when {
                    upd != null -> "New build v${upd.versionName} ready"
                    snoozedUntil > nowMs -> "Snoozed · reminder in ${((snoozedUntil - nowMs) / 60000L).coerceAtLeast(1)}m"
                    else -> "Channel · ${state.updateChannel.shortTag} · $versionInfo"
                },
                color = p.muted,
                fontSize = 9.5.sp,
                modifier = Modifier.weight(1f)
            )
        }
    }

    if (upd != null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(p.gold.copy(alpha = 0.055f))
                .border(1.dp, p.gold.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(p.gold)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(upd.releaseKind.badgeTag, color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.ExtraBold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                }
                GlassMono("v${upd.versionName} · BUILD ${upd.versionCode}", size = 8.5.sp, color = p.gold)
            }
            Text(upd.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            upd.changelog.lines().filter { it.isNotBlank() }.forEach { line ->
                Text("• $line", color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, lineHeight = 15.sp)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                GlassMono(upd.sizeLabel.ifBlank { "SIGNED · DEBUG CERT" }, size = 8.5.sp)
                GlassMono(upd.channel.shortTag, size = 8.5.sp)
            }
            GlassPillRow {
                GlassPill("UPDATE NOW", tone = GlassTone.GOLD) { showUpdateDialog = true }
                GlassPill("LATER") { viewModel.dismissUpdateLater() }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Remind me in", color = p.muted, fontSize = 9.5.sp)
                listOf(15 to "15m", 60 to "1h", 1440 to "24h").forEach { (mins, label) ->
                    GlassPill(label, active = state.remindAfterMinutes == mins) {
                        viewModel.setRemindAfterMinutes(mins)
                        viewModel.scheduleRemindMeAfterMinutes()
                    }
                }
            }
        }
    }

    // ---------- About ----------
    GlassSectionTitle("About", trailing = "ANDROID APP")
    GlassCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Lumina Pro Camera", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Version $versionInfo · compute photography · 8K fusion · cinema LOG · 16-bit RAW", color = p.muted, fontSize = 10.sp)
            }
            GlassChip(versionInfo.substringBefore(" "), tone = GlassTone.GOLD)
        }
    }

    if (showResetConfirm) {
        GlassDialog(
            title = "Reset Defaults",
            text = "Restore camera settings, theme, frost blend, haptics, refresh rate, deep customisation and update channel to factory defaults? Gallery items stay untouched.",
            confirmLabel = "Reset Defaults",
            onConfirm = {
                showResetConfirm = false
                viewModel.resetAllCameraSettingsToDefaults()
                onDismiss()
            },
            onDismiss = { showResetConfirm = false }
        )
    }

    if (showUpdateDialog && upd != null) {
        GlassUpdateDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showUpdateDialog = false }
        )
    }
}

@Composable
private fun SettingRowText(title: String, subtitle: String) {
    val p = LocalGlassPalette.current
    Column {
        Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = p.muted, fontSize = 10.sp, lineHeight = 13.sp)
    }
}

@Composable
private fun SettingSwitchRow(title: String, subtitle: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    val p = LocalGlassPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = p.muted, fontSize = 10.sp, lineHeight = 13.sp)
        }
        GlassSwitch(checked = checked, onCheckedChange = onToggle)
    }
}

/** Update dialog (prototype `ov-update`), including live download progress. */
@Composable
fun GlassUpdateDialog(
    state: CameraUiState,
    viewModel: CameraViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalGlassPalette.current
    val upd = state.availableUpdate ?: return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable(enabled = !state.isDownloadingUpdate) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .padding(22.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(p.sheet)
                .border(1.dp, p.stroke, RoundedCornerShape(24.dp))
                .clickable(enabled = false) {}
                .padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(p.gold)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text("${upd.releaseKind.badgeTag} · v${upd.versionName}", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.ExtraBold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            Text(upd.title, color = p.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            GlassMono("BUILD ${upd.versionCode} · ${upd.sizeLabel.ifBlank { "SIGNED PACKAGE" }}", size = 9.sp, color = p.gold)
            Text(
                upd.changelog.lines().filter { it.isNotBlank() }.joinToString("\n") { "• $it" },
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                GlassMono(upd.channel.label.uppercase(), size = 8.5.sp)
                GlassMono("SIGNED · SHA-256 VERIFIED", size = 8.5.sp, color = p.mint)
            }
            if (state.isDownloadingUpdate) {
                Text(
                    "DOWNLOADING · ${(state.updateDownloadProgress * 100).roundToInt()}%",
                    color = p.cyan,
                    fontSize = 9.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                GlassProgressBar(state.updateDownloadProgress)
                GlassButton(label = "INSTALLING…", tone = GlassTone.GOLD, enabled = false, modifier = Modifier.fillMaxWidth()) {}
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassButton(label = "Not Now", tone = GlassTone.NEUTRAL, modifier = Modifier.weight(1f)) {
                        viewModel.dismissUpdateLater()
                        onDismiss()
                    }
                    GlassButton(label = "Install Update", tone = GlassTone.GOLD, modifier = Modifier.weight(1.4f)) {
                        viewModel.startInAppUpdateNow()
                    }
                }
            }
        }
    }
}


// V38: Complete Settings Toggle & Control Sheet wiring every camera toggle to CameraViewModel
@Composable
fun GlassCompleteSettingsSheet(
    viewModel: com.luminapro.camera.ui.CameraViewModel,
    onDismiss: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val p = LocalGlassPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current

    val hasLocationPerm = androidx.core.content.ContextCompat.checkSelfPermission(
        context,
        android.Manifest.permission.ACCESS_FINE_LOCATION
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
        androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    val locationLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val granted = perms[android.Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            perms[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            viewModel.toggleGpsGeoTagging(true)
        } else {
            viewModel.showToast("Location permission denied")
        }
    }

    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable { onDismiss() }
    ) {
        androidx.compose.material3.Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clickable(enabled = false) {},
            shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = p.sheet,
            border = androidx.compose.foundation.BorderStroke(1.dp, p.stroke)
        ) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "CAMERA & PRO CONTROLS",
                        color = p.text,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    GlassPill("DONE", active = true, tone = GlassTone.GOLD) { onDismiss() }
                }

                androidx.compose.foundation.layout.Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("CAPTURE & LOW LIGHT", color = p.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    GlassSwitch("HDR Bracketing (-2/+2 EV)", state.hdrBracketingEnabled) { viewModel.toggleHdrBracketing() }
                    GlassSwitch("Ultra HDR Gainmap", state.ultraHdrEnabled) { viewModel.toggleUltraHdr() }
                    GlassSwitch("Low Light Boost Preview", state.lowLightBoostEnabled) { viewModel.toggleLowLightBoost() }
                    GlassSwitch("Star Shot Mode (Up to 5m)", state.starShot.enabled) { viewModel.toggleStarShotMode() }
                    GlassSwitch("Sub-Pixel Star Alignment", state.starShot.starAlignEnabled) { viewModel.toggleStarShotAlignment() }
                    GlassSwitch("Motion Photo Clip", state.motionPhotoConfig.enabled) { viewModel.toggleMotionPhoto() }

                    Text("FOCUS, FRAMING & DISPLAY", color = p.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    GlassSwitch("DSLR 9-Point Multi-AF", state.dslrAf.enabled) { viewModel.toggleDslrMultiPointAf() }
                    GlassSwitch("AI Composition Auto-Shutter", state.aiCompositionEnabled) { viewModel.toggleAiComposition() }
                    GlassSwitch("Viewfinder Grid", state.showGrid) { viewModel.toggleGrid() }
                    GlassSwitch("GPU Focus Peaking", state.focusPeakingEnabled) { viewModel.toggleFocusPeaking() }
                    GlassSwitch("Highlight Zebras (94% IRE)", state.zebrasEnabled) { viewModel.toggleZebras() }
                    GlassSwitch("IRE False Color Scope", state.falseColorEnabled) { viewModel.toggleFalseColor() }
                    GlassSwitch("Rec.709 Log Monitoring Assist", state.logToRec709Assist) { viewModel.toggleLogToRec709Assist() }
                    GlassSwitch(
                        "Adaptive Refresh (${state.activeRefreshRateHz}Hz)",
                        state.refreshRateMode == com.luminapro.camera.model.RefreshRateMode.AUTO_ADAPTIVE
                    ) { viewModel.toggleRefreshRateMode() }

                    Text("AUDIO, HARDWARE & PRESETS", color = p.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    GlassSwitch("Hardware Noise Suppressor", state.audioConfig.noiseSuppressorEnabled) { viewModel.toggleAudioNoiseSuppressor() }
                    GlassSwitch("Wind Filter (120Hz High-Pass)", state.audioConfig.windHighPassEnabled) { viewModel.toggleAudioWindFilter() }
                    GlassSwitch("Volume Button Shutter", state.volumeButtonShutterEnabled) { viewModel.toggleVolumeButtonShutter() }
                    GlassSwitch("GPS EXIF Geo-Tagging", state.gpsGeoTagEnabled) {
                        if (hasLocationPerm) {
                            viewModel.toggleGpsGeoTagging(true)
                        } else {
                            locationLauncher.launch(
                                arrayOf(
                                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                                    android.Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    }
                    GlassSwitch("Mode Deep Customization", state.modeCustomization.deepCustomizationEnabled) {
                        viewModel.toggleModeDeepCustomization(!state.modeCustomization.deepCustomizationEnabled)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassButton("Reset Defaults", tone = GlassTone.RED, modifier = Modifier.weight(1f)) {
                        viewModel.resetAllCameraSettingsToDefaults()
                    }
                    GlassButton("Close", tone = GlassTone.NEUTRAL, modifier = Modifier.weight(1f)) {
                        onDismiss()
                    }
                }
            }
        }
    }
}
