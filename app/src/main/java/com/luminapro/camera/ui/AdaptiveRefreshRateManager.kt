package com.luminapro.camera.ui

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import com.luminapro.camera.model.RefreshRateMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Auto-Adaptive 60 / 90 / 120Hz Refresh Rate Engine.
 * - Detects the device's physical panel capabilities at active resolution (60Hz, 90Hz, 120Hz, or LTPO).
 * - Automatically boosts to max supported refresh rate (up to 120Hz) on touch, launch animation,
 *   tactile ruler dial dragging, gallery flings, and Portrait Studio brushing.
 * - Gracefully relaxes to 60Hz after idle timeout on the camera viewfinder to save battery & stay cool.
 */
class AdaptiveRefreshRateManager(
    private val activity: Activity,
    private val onRateUpdated: (activeHz: Int, maxSupportedHz: Int) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    private var highMode: Display.Mode? = null
    private var eco60Mode: Display.Mode? = null
    private var maxSupportedHz: Int = 60
    private var currentModePreference: RefreshRateMode = RefreshRateMode.AUTO_ADAPTIVE
    private var isPinnedHigh: Boolean = false
    private var isRecordingLowFpsVideo: Boolean = false
    private var lastAppliedModeId: Int = -1

    private val idleRelaxRunnable = Runnable {
        if (currentModePreference == RefreshRateMode.AUTO_ADAPTIVE && !isPinnedHigh) {
            applyTargetMode(useHigh = false)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            val d = getCurrentDisplay() ?: return
            if (d.displayId == displayId) {
                emitLiveRate(d)
            }
        }
    }

    fun start() {
        discoverDisplayModes()
        displayManager.registerDisplayListener(displayListener, mainHandler)
        if (currentModePreference == RefreshRateMode.AUTO_ADAPTIVE) {
            boostTemporarily(2600L)
        } else {
            applyTargetMode(useHigh = false)
        }
    }

    fun stop() {
        mainHandler.removeCallbacks(idleRelaxRunnable)
        try {
            displayManager.unregisterDisplayListener(displayListener)
        } catch (_: Exception) {
        }
    }

    fun setPreferenceMode(mode: RefreshRateMode) {
        currentModePreference = mode
        mainHandler.removeCallbacks(idleRelaxRunnable)
        if (mode == RefreshRateMode.ECO_60HZ) {
            applyTargetMode(useHigh = false)
        } else {
            boostTemporarily(2000L)
        }
    }

    /**
     * Pin high refresh rate (e.g., during the 9-blade launch animation or Gallery/Editor screens).
     */
    fun setPinnedHigh(pinned: Boolean) {
        isPinnedHigh = pinned
        if (currentModePreference != RefreshRateMode.AUTO_ADAPTIVE) return
        if (pinned) {
            mainHandler.removeCallbacks(idleRelaxRunnable)
            applyTargetMode(useHigh = true)
        } else {
            scheduleIdleRelax(1600L)
        }
    }

    fun setVideoRecordingState(isRecording: Boolean, videoFps: Int) {
        isRecordingLowFpsVideo = isRecording && (videoFps <= 30)
        if (isRecordingLowFpsVideo && !isPinnedHigh) {
            mainHandler.removeCallbacks(idleRelaxRunnable)
            applyTargetMode(useHigh = false)
        }
    }

    /**
     * Call on any user touch/gesture/navigation to ramp immediately to 90Hz/120Hz.
     */
    fun boostTemporarily(holdMs: Long = 1800L) {
        if (currentModePreference != RefreshRateMode.AUTO_ADAPTIVE) return
        if (maxSupportedHz <= 62) return
        if (isRecordingLowFpsVideo && !isPinnedHigh) return

        applyTargetMode(useHigh = true)
        if (!isPinnedHigh) {
            scheduleIdleRelax(holdMs)
        }
    }

    private fun scheduleIdleRelax(delayMs: Long) {
        mainHandler.removeCallbacks(idleRelaxRunnable)
        mainHandler.postDelayed(idleRelaxRunnable, delayMs)
    }

    private fun discoverDisplayModes() {
        val display = getCurrentDisplay() ?: return
        val active = display.mode
        val sameResModes = display.supportedModes.filter {
            it.physicalWidth == active.physicalWidth && it.physicalHeight == active.physicalHeight
        }.ifEmpty { display.supportedModes.toList() }

        // Select the highest smooth mode up to 120Hz (handles 60Hz, 90Hz, 120Hz, and clamps 144Hz -> 120Hz cleanly)
        val upTo120 = sameResModes.filter { it.refreshRate <= 122.0f }
        highMode = upTo120.maxByOrNull { it.refreshRate }
            ?: sameResModes.minByOrNull { abs(it.refreshRate - 120.0f) }
            ?: active

        eco60Mode = sameResModes.minByOrNull { abs(it.refreshRate - 60.0f) } ?: active
        maxSupportedHz = (highMode?.refreshRate ?: active.refreshRate).roundToInt().coerceIn(60, 120)
        emitLiveRate(display)
    }

    private fun applyTargetMode(useHigh: Boolean) {
        val target = if (useHigh && maxSupportedHz > 62) highMode else eco60Mode
        if (target == null) return
        if (target.modeId == lastAppliedModeId) return

        try {
            val window = activity.window ?: return
            val lp = window.attributes
            lp.preferredDisplayModeId = target.modeId
            lp.preferredRefreshRate = target.refreshRate
            window.attributes = lp
            lastAppliedModeId = target.modeId
            onRateUpdated(target.refreshRate.roundToInt().coerceIn(60, 120), maxSupportedHz)
        } catch (_: Exception) {
        }
    }

    private fun emitLiveRate(display: Display) {
        val liveHz = display.refreshRate.roundToInt().coerceIn(60, 144)
        onRateUpdated(liveHz, maxSupportedHz)
    }

    @Suppress("DEPRECATION")
    private fun getCurrentDisplay(): Display? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display ?: displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        } else {
            activity.windowManager.defaultDisplay
        }
    }

    companion object {
        /**
         * Decouples an OpenGL camera preview Surface from the 120Hz Compose UI Choreographer
         * so SurfaceFlinger doesn't force-cap Compose animations down to 30/60Hz!
         */
        fun setCameraSurfaceFrameRateHint(surface: Surface?, fps: Float) {
            if (surface == null || !surface.isValid) return
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    surface.setFrameRate(
                        fps,
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                }
            } catch (_: Exception) {
            }
        }
    }
}
