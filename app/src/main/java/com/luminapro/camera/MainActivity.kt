package com.luminapro.camera

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.luminapro.camera.ui.AdaptiveGalleryScreen
import com.luminapro.camera.ui.CameraScreen
import com.luminapro.camera.ui.CameraViewModel
import com.luminapro.camera.ui.theme.AppleGold
import com.luminapro.camera.ui.theme.LuminaProTheme
import com.luminapro.camera.ui.theme.ObsidianBg

class MainActivity : ComponentActivity() {

    private val viewModel: CameraViewModel by viewModels()
    private var isGalleryOpen: Boolean = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if ((code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            !isGalleryOpen &&
            viewModel.uiState.value.volumeButtonShutterEnabled
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                viewModel.onShutterPressed()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val requiredPermissions = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            LuminaProTheme {
                var hasPermissions by remember {
                    mutableStateOf(
                        requiredPermissions.all {
                            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
                        }
                    )
                }
                var showGallery by remember { mutableStateOf(false) }

                LaunchedEffect(showGallery) {
                    isGalleryOpen = showGallery
                }

                val launcher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    hasPermissions = results[Manifest.permission.CAMERA] == true
                }

                LaunchedEffect(Unit) {
                    if (!hasPermissions) launcher.launch(requiredPermissions)
                }

                if (!hasPermissions) {
                    Box(
                        modifier = Modifier.fillMaxSize().background(ObsidianBg).padding(28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Text(
                                text = "Lumina Pro Camera",
                                color = Color.White,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Camera, Microphone, and Media permissions are required for Multi-Lens Pro Capture, Super-Resolution HDR, Night Sight, and 10-Bit Video.",
                                color = Color.White.copy(alpha = 0.7f),
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Button(
                                onClick = { launcher.launch(requiredPermissions) },
                                colors = ButtonDefaults.buttonColors(containerColor = AppleGold, contentColor = Color.Black)
                            ) {
                                Text("Grant Hardware Permissions", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                } else if (showGallery) {
                    AdaptiveGalleryScreen(
                        viewModel = viewModel,
                        widthSizeClass = windowSizeClass.widthSizeClass,
                        onBackToCamera = { showGallery = false }
                    )
                } else {
                    CameraScreen(
                        viewModel = viewModel,
                        onOpenGallery = { showGallery = true }
                    )
                }
            }
        }
    }
}
