package com.luminapro.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminapro.camera.model.*
import com.luminapro.camera.ui.theme.*
import kotlin.math.roundToInt

@Composable
fun Part20SettingsSheet(
    state: CameraUiState,
    viewModel: CameraViewModel,
    onDismiss: () -> Unit
) {
    val mc = state.modeCustomization
    var feedDraft by remember(state.updateFeedUrl) { mutableStateOf(state.updateFeedUrl) }
    var customMinDraft by remember(state.remindAfterMinutes) { mutableStateOf(state.remindAfterMinutes.toString()) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE8040508))
            .statusBarsPadding()
            .navigationBarsPadding()
            .clickable { onDismiss() }
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .clip(RoundedCornerShape(22.dp))
                .background(ObsidianCard)
                .border(1.dp, SubtleBorder, RoundedCornerShape(22.dp))
                .clickable(enabled = false) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Settings & Update Channel",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Toggle: App Mode Deep Customisation
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(GlassSurface)
                        .border(1.dp, if (mc.deepCustomizationEnabled) AppleGold.copy(alpha = 0.55f) else SubtleBorder, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "App Mode Deep Customisation",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Customize default settings for each camera mode",
                                color = MutedText,
                                fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = mc.deepCustomizationEnabled,
                            onCheckedChange = { viewModel.toggleModeDeepCustomization(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.Black,
                                checkedTrackColor = AppleGold
                            )
                        )
                    }

                    if (mc.deepCustomizationEnabled) {
                        HorizontalDivider(color = SubtleBorder)

                        // PHOTO defaults
                        Text("PHOTO MODE", color = AppleGold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ColorProfile.entries.forEach { p ->
                                ChoiceChip(p.label, mc.defaultPhotoProfile == p, AppleGold) {
                                    viewModel.updateModeCustomization { it.copy(defaultPhotoProfile = p) }
                                }
                            }
                        }
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilmBorderStyle.entries.forEach { b ->
                                ChoiceChip(b.shortTag, mc.defaultPhotoBorder == b, Color.White) {
                                    viewModel.updateModeCustomization { it.copy(defaultPhotoBorder = b) }
                                }
                            }
                        }

                        // NIGHT defaults
                        Text("NIGHT MODE", color = AppleGold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            NightProfile.entries.forEach { np ->
                                ChoiceChip(np.label, mc.defaultNightProfile == np, AppleGold) {
                                    viewModel.updateModeCustomization { it.copy(defaultNightProfile = np) }
                                }
                            }
                            ChoiceChip("Ultra HDR", mc.defaultNightUltraHdr, MintOptimal) {
                                viewModel.updateModeCustomization { it.copy(defaultNightUltraHdr = !it.defaultNightUltraHdr) }
                            }
                        }

                        // SUPER-RES HDR defaults
                        Text("SUPER-RES HDR", color = AppleGold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(8, 12, 20).forEach { cnt ->
                                ChoiceChip("${cnt}F", mc.defaultSuperResFrames == cnt, AppleGold) {
                                    viewModel.updateModeCustomization { it.copy(defaultSuperResFrames = cnt) }
                                }
                            }
                            ChoiceChip("±2EV HDR", mc.defaultSuperResHdr, MintOptimal) {
                                viewModel.updateModeCustomization { it.copy(defaultSuperResHdr = !it.defaultSuperResHdr) }
                            }
                        }

                        // PORTRAIT 8F defaults
                        Text("PORTRAIT 8F", color = AppleGold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BokehStyle.entries.forEach { bs ->
                                ChoiceChip(bs.label, mc.defaultPortraitBokeh == bs, LeicaRed) {
                                    viewModel.updateModeCustomization { it.copy(defaultPortraitBokeh = bs) }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("f/${String.format("%.1f", mc.defaultPortraitFStop)}", color = MintOptimal, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            Slider(
                                value = mc.defaultPortraitFStop,
                                onValueChange = { f -> viewModel.updateModeCustomization { it.copy(defaultPortraitFStop = f) } },
                                valueRange = 1.4f..16.0f,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(thumbColor = MintOptimal, activeTrackColor = MintOptimal)
                            )
                        }

                        // CINEMATIC VIDEO defaults
                        Text("CINEMATIC VIDEO", color = AppleGold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            VideoResolution.entries.forEach { vr ->
                                ChoiceChip(vr.label, mc.defaultCineResolution == vr, AppleGold) {
                                    viewModel.updateModeCustomization { it.copy(defaultCineResolution = vr) }
                                }
                            }
                            listOf(30, 60).forEach { f ->
                                ChoiceChip("${f}FPS", mc.defaultCineFps == f, MintOptimal) {
                                    viewModel.updateModeCustomization { it.copy(defaultCineFps = f) }
                                }
                            }
                            VideoDynamicRange.entries.forEach { dr ->
                                ChoiceChip(dr.label, mc.defaultCineDynamicRange == dr, CyanPeak) {
                                    viewModel.updateModeCustomization { it.copy(defaultCineDynamicRange = dr) }
                                }
                            }
                        }

                        // TIMELAPSE & LONG EXP & PRO defaults
                        Text("TIMELAPSE · LONG EXP · PRO", color = AppleGold, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TimelapseInterval.entries.forEach { iv ->
                                ChoiceChip("TL ${iv.label}", mc.defaultTimelapseInterval == iv, CyanPeak) {
                                    viewModel.updateModeCustomization { it.copy(defaultTimelapseInterval = iv) }
                                }
                            }
                        }
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LongExposureStyle.entries.forEach { le ->
                                ChoiceChip(le.label, mc.defaultLongExpStyle == le, MintOptimal) {
                                    viewModel.updateModeCustomization { it.copy(defaultLongExpStyle = le) }
                                }
                            }
                            CinemaShutterAngle.entries.forEach { sa ->
                                ChoiceChip("∠ ${sa.label}", mc.defaultProShutterAngle == sa, AppleGold) {
                                    viewModel.updateModeCustomization { it.copy(defaultProShutterAngle = sa) }
                                }
                            }
                        }
                    }
                }

                // 2. In-App Update Channel (Stable vs Beta) + Direct In-App Update
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(GlassSurface)
                        .border(1.dp, CyanPeak.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "In-App Update Channel",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Install updates directly inside the app without opening GitHub.",
                        color = MutedText,
                        fontSize = 11.sp
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UpdateChannel.entries.forEach { ch ->
                            val active = state.updateChannel == ch
                            ChoiceChip(
                                label = ch.label,
                                active = active,
                                accent = if (ch == UpdateChannel.BETA) AppleGold else MintOptimal
                            ) {
                                viewModel.setUpdateChannel(ch)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = feedDraft,
                        onValueChange = {
                            feedDraft = it
                            viewModel.setUpdateFeedUrl(it)
                        },
                        singleLine = true,
                        label = { Text("Update Feed JSON URL", fontSize = 11.sp) },
                        placeholder = { Text("https://.../releases.json", fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = CyanPeak,
                            unfocusedBorderColor = SubtleBorder
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.checkForUpdatesNow(forceShowPopup = true) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CyanPeak)
                        ) {
                            Text("Check Update", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        if (state.availableUpdate != null) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    viewModel.startInAppUpdateNow()
                                },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = MintOptimal, contentColor = Color.Black)
                            ) {
                                Text("Update ${state.availableUpdate!!.versionName}", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }

                    // Remind-after X minutes timer setting (timer only)
                    Text(
                        text = "Remind Me After Timer (Minutes)",
                        color = MutedText,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf(5, 15, 30, 60).forEach { m ->
                            ChoiceChip("${m}m", state.remindAfterMinutes == m, AppleGold) {
                                customMinDraft = m.toString()
                                viewModel.setRemindAfterMinutes(m)
                            }
                        }
                        OutlinedTextField(
                            value = customMinDraft,
                            onValueChange = { raw ->
                                customMinDraft = raw.filter { it.isDigit() }
                                customMinDraft.toIntOrNull()?.let { viewModel.setRemindAfterMinutes(it) }
                            },
                            singleLine = true,
                            modifier = Modifier.width(74.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = AppleGold,
                                unfocusedBorderColor = SubtleBorder
                            )
                        )
                    }

                    // 3. Part 19: Release & Settings Hardening
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(GlassSurface)
                            .border(1.dp, AppleGold.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Release & Settings Hardening",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChoiceChip(
                                label = "Thermal Guard",
                                active = state.releaseHardening.thermalAutoThrottleEnabled,
                                accent = MintOptimal
                            ) {
                                viewModel.updateReleaseHardening {
                                    it.copy(thermalAutoThrottleEnabled = !it.thermalAutoThrottleEnabled)
                                }
                            }
                            ChoiceChip(
                                label = "Clear Locks on Start",
                                active = state.releaseHardening.resetTransientLocksOnLaunch,
                                accent = CyanPeak
                            ) {
                                viewModel.updateReleaseHardening {
                                    it.copy(resetTransientLocksOnLaunch = !it.resetTransientLocksOnLaunch)
                                }
                            }
                            ChoiceChip(
                                label = "Reset Defaults",
                                active = false,
                                accent = LeicaRed
                            ) {
                                viewModel.resetAllCameraSettingsToDefaults()
                            }
                        }
                    }

                    // 4. v1.0.3 Beta: Glass Themes (White Text), Liquid <-> Frosty Slider & Haptics
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(GlassSurface)
                            .border(1.dp, SubtleBorder, RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "UI Glass Theme & Haptics (White Text)",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            BetaGlassTheme.entries.forEach { th ->
                                ChoiceChip(
                                    label = th.label,
                                    active = state.betaUi.theme == th,
                                    accent = Color.White
                                ) { viewModel.setBetaGlassTheme(th) }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "LIQUID",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${((1f - state.betaUi.liquidFrostyBlend) * 100f).roundToInt()}% LIQ · ${(state.betaUi.liquidFrostyBlend * 100f).roundToInt()}% FROST",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "FROSTY",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Slider(
                            value = state.betaUi.liquidFrostyBlend,
                            onValueChange = { viewModel.setBetaLiquidFrostyBlend(it) },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color.White,
                                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                            )
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BetaHapticLevel.entries.forEach { hl ->
                                ChoiceChip(
                                    label = "Haptic: ${hl.label}",
                                    active = state.betaUi.hapticLevel == hl,
                                    accent = Color.White
                                ) { viewModel.setBetaHapticLevel(hl) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UpdateAvailablePopupDialog(
    release: AppUpdateReleaseInfo,
    remindAfterMinutes: Int,
    onUpdateNow: () -> Unit,
    onUpdateLater: () -> Unit,
    onRemindAfterMinutes: () -> Unit
) {
    val isBeta = release.releaseKind == ReleaseKind.BETA
    val badgeColor = if (isBeta) AppleGold else MintOptimal
    val kindSummary = if (isBeta) {
        "Beta Update · Early preview build (may contain experimental changes)"
    } else {
        "Stable Update · Tested general release build"
    }

    AlertDialog(
        onDismissRequest = onUpdateLater,
        containerColor = Color(0xFF10131C),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(badgeColor.copy(alpha = 0.2f))
                        .border(1.dp, badgeColor, RoundedCornerShape(8.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = release.releaseKind.badgeTag,
                        color = badgeColor,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Column {
                    Text("Update Available", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    Text(release.versionName, fontSize = 11.sp, color = AppleGold, fontFamily = FontFamily.Monospace)
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(kindSummary, color = badgeColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                if (release.title.isNotBlank()) {
                    Text(release.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Text(release.changelog, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                if (release.sizeLabel.isNotBlank()) {
                    Text("Package size: ${release.sizeLabel}", color = MutedText, fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onUpdateNow,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = MintOptimal, contentColor = Color.Black)
                ) {
                    Text("Update", fontWeight = FontWeight.ExtraBold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onUpdateLater,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                    ) {
                        Text("Later", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onRemindAfterMinutes,
                        modifier = Modifier.weight(1.3f),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AppleGold)
                    ) {
                        Text("Remind in ${remindAfterMinutes}m", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    )
}

@Composable
private fun ChoiceChip(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
            .border(1.dp, if (active) accent else SubtleBorder, RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (active) accent else Color.White,
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
    }
}
