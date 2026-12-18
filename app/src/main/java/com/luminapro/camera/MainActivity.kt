package com.luminapro.camera

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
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
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.luminapro.camera.model.CaptureMode
import com.luminapro.camera.ui.AdaptiveGalleryScreen
import com.luminapro.camera.ui.AdaptiveRefreshRateManager
import com.luminapro.camera.ui.CameraScreen
import com.luminapro.camera.ui.CameraViewModel
import com.luminapro.camera.ui.ColorGradingEditorScreen
import com.luminapro.camera.ui.LaunchSplashOverlay
import com.luminapro.camera.ui.VideoGradingPlayerScreen
import com.luminapro.camera.ui.theme.AppleGold
import com.luminapro.camera.ui.theme.LuminaProTheme
import com.luminapro.camera.ui.theme.ObsidianBg

private object LuminaRoute {
    const val CAMERA = "camera"
    const val GALLERY = "gallery"
    const val PHOTO_EDITOR = "photo_editor"
    const val VIDEO_EDITOR = "video_editor"
}

class MainActivity : ComponentActivity() {

    private val viewModel: CameraViewModel by viewModels()
    private var isOnCameraHome: Boolean = true
    private lateinit var refreshRateManager: AdaptiveRefreshRateManager

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (::refreshRateManager.isInitialized) {
            refreshRateManager.boostTemporarily(1800L)
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        if (::refreshRateManager.isInitialized) {
            refreshRateManager.stop()
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if ((code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            isOnCameraHome &&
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
        refreshRateManager = AdaptiveRefreshRateManager(this) { activeHz, maxHz ->
            viewModel.onDisplayRefreshRateChanged(activeHz, maxHz)
        }
        refreshRateManager.start()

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
                } else {
                    val navController = rememberNavController()
                    val backStackEntry by navController.currentBackStackEntryAsState()
                    val currentRoute = backStackEntry?.destination?.route ?: LuminaRoute.CAMERA
                    val selectedMedia by viewModel.selectedGalleryItem.collectAsState()
                    val uiState by viewModel.uiState.collectAsState()

                    // Track active route for Volume-Button Shutter gating & Adaptive Refresh Rate
                    LaunchedEffect(currentRoute) {
                        isOnCameraHome = (currentRoute == LuminaRoute.CAMERA)
                        refreshRateManager.boostTemporarily(2000L)
                    }

                    LaunchedEffect(uiState.refreshRateMode) {
                        refreshRateManager.setPreferenceMode(uiState.refreshRateMode)
                    }

                    LaunchedEffect(uiState.isRecordingVideo, uiState.videoFps) {
                        refreshRateManager.setVideoRecordingState(uiState.isRecordingVideo, uiState.videoFps)
                    }

                    // Cinema 9-Blade Launch Animation State (plays once on cold start + replayable from HUD!)
                    var showLaunchOverlay by remember { mutableStateOf(true) }
                    var launchReplayKey by remember { mutableIntStateOf(0) }
                    var hudRevealed by remember { mutableStateOf(false) }

                    LaunchedEffect(showLaunchOverlay, currentRoute) {
                        val pinHigh = showLaunchOverlay || (currentRoute != LuminaRoute.CAMERA)
                        refreshRateManager.setPinnedHigh(pinHigh)
                    }

                    // Double Swipe-Back / Double Back Press Exit Guard on Main Camera Home
                    var lastHomeBackMs by remember { mutableLongStateOf(0L) }

                    Box(modifier = Modifier.fillMaxSize().background(ObsidianBg)) {
                        NavHost(
                            navController = navController,
                            startDestination = LuminaRoute.CAMERA,
                            enterTransition = {
                                slideIntoContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Start,
                                    animationSpec = tween(260)
                                ) + fadeIn(tween(220))
                            },
                            exitTransition = {
                                fadeOut(tween(180))
                            },
                            popEnterTransition = {
                                fadeIn(tween(220))
                            },
                            popExitTransition = {
                                slideOutOfContainer(
                                    AnimatedContentTransitionScope.SlideDirection.End,
                                    animationSpec = tween(260)
                                ) + fadeOut(tween(200))
                            }
                        ) {
                            composable(LuminaRoute.CAMERA) {
                                // Main Camera Home Back / Edge Swipe-Back Handler:
                                // 1. Closes open drawers first cleanly
                                // 2. Otherwise requires DOUBLE swipe-back / back-press within 2.0s to exit!
                                BackHandler(enabled = true) {
                                    when {
                                        uiState.countdownRemainingSec > 0 -> viewModel.cancelSelfTimer()
                                        uiState.showTopToolsDrawer -> viewModel.closeTopToolsDrawer()
                                        uiState.showProDrawer && uiState.mode != CaptureMode.PRO -> viewModel.closeProDrawer()
                                        uiState.focusExposure.isAeAfLocked -> viewModel.unlockAeAfLock()
                                        else -> {
                                            val now = System.currentTimeMillis()
                                            if (now - lastHomeBackMs <= 2000L) {
                                                finish()
                                            } else {
                                                lastHomeBackMs = now
                                                window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                                viewModel.showToast("Swipe or press back again to exit")
                                            }
                                        }
                                    }
                                }

                                CameraScreen(
                                    viewModel = viewModel,
                                    hudRevealed = hudRevealed,
                                    onReplayLaunch = {
                                        hudRevealed = false
                                        launchReplayKey++
                                        showLaunchOverlay = true
                                    },
                                    onOpenGallery = {
                                        viewModel.closeTopToolsDrawer()
                                        navController.navigate(LuminaRoute.GALLERY) {
                                            launchSingleTop = true
                                        }
                                    }
                                )
                            }

                            composable(LuminaRoute.GALLERY) {
                                // Back / Swipe-Back returns directly to Main Camera Home!
                                BackHandler(enabled = true) {
                                    navController.popBackStack(LuminaRoute.CAMERA, inclusive = false)
                                }

                                AdaptiveGalleryScreen(
                                    viewModel = viewModel,
                                    widthSizeClass = windowSizeClass.widthSizeClass,
                                    onBackToCamera = {
                                        navController.popBackStack(LuminaRoute.CAMERA, inclusive = false)
                                    },
                                    onOpenMediaItem = { media ->
                                        viewModel.selectGalleryItem(media)
                                        val dest = if (media.isVideo) LuminaRoute.VIDEO_EDITOR else LuminaRoute.PHOTO_EDITOR
                                        navController.navigate(dest) {
                                            launchSingleTop = true
                                        }
                                    }
                                )
                            }

                            composable(LuminaRoute.PHOTO_EDITOR) {
                                // Back / Swipe-Back pops cleanly back to Gallery (or Camera Home if empty)
                                BackHandler(enabled = true) {
                                    viewModel.selectGalleryItem(null)
                                    if (!navController.popBackStack()) {
                                        navController.navigate(LuminaRoute.CAMERA) { launchSingleTop = true }
                                    }
                                }

                                val item = selectedMedia
                                if (item != null && !item.isVideo) {
                                    ColorGradingEditorScreen(
                                        item = item,
                                        viewModel = viewModel,
                                        isExpandedScreen = (windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded),
                                        onClose = {
                                            viewModel.selectGalleryItem(null)
                                            navController.popBackStack()
                                        },
                                        onReturnHome = {
                                            viewModel.selectGalleryItem(null)
                                            navController.popBackStack(LuminaRoute.CAMERA, inclusive = false)
                                        }
                                    )
                                } else {
                                    LaunchedEffect(Unit) { navController.popBackStack() }
                                }
                            }

                            composable(LuminaRoute.VIDEO_EDITOR) {
                                // Back / Swipe-Back pops cleanly back to Gallery
                                BackHandler(enabled = true) {
                                    viewModel.selectGalleryItem(null)
                                    if (!navController.popBackStack()) {
                                        navController.navigate(LuminaRoute.CAMERA) { launchSingleTop = true }
                                    }
                                }

                                val item = selectedMedia
                                if (item != null && item.isVideo) {
                                    VideoGradingPlayerScreen(
                                        item = item,
                                        viewModel = viewModel,
                                        isExpandedScreen = (windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded),
                                        onClose = {
                                            viewModel.selectGalleryItem(null)
                                            navController.popBackStack()
                                        },
                                        onReturnHome = {
                                            viewModel.selectGalleryItem(null)
                                            navController.popBackStack(LuminaRoute.CAMERA, inclusive = false)
                                        }
                                    )
                                } else {
                                    LaunchedEffect(Unit) { navController.popBackStack() }
                                }
                            }
                        }

                        // Cinema 9-Blade Mechanical Aperture Launch Overlay
                        if (showLaunchOverlay) {
                            LaunchSplashOverlay(
                                replayKey = launchReplayKey,
                                onApertureOpening = { hudRevealed = true },
                                onAnimationFinished = {
                                    hudRevealed = true
                                    showLaunchOverlay = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
