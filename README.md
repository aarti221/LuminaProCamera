# Lumina Pro Camera v11 (Parts 1–10 — DSLR 9-Point Multi-Point Autofocus & Adaptive 60/90/120Hz Display Engine)

Native Android Camera2 + OpenGL ES 3.0 + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 10 (`v11`)
- **DSLR 9-Point Multi-Point Autofocus Array (`CameraModels.kt`, `ProGpuViewfinderView.kt`, `ProCamera2Controller.kt`, `CameraViewModel.kt`, `CameraScreen.kt`):**
  - Classic 9-point DSLR AF diamond-grid across the central rule-of-thirds zone.
  - Evaluates real-time edge contrast energy across all 9 points directly on the 160×120 GPU FBO readback buffer (sub-millisecond, zero extra Bitmap allocations) and prioritizes points overlapping ML Kit tracked faces/people.
  - On shutter press, routes the exact union rectangle of the winning subject AF point(s) into Camera2 `CONTROL_AF_REGIONS` + `CONTROL_AE_REGIONS`, triggers hardware `CONTROL_AF_TRIGGER_START`, flashes **only the locked subject square(s) bright Mint Green** with a crisp haptic tick, and fires the capture.
  - Toggleable anytime in the Top Tools Drawer (`9-PT AF` / `AF SPOT`).
- **Auto-Adaptive 60 / 90 / 120Hz Smooth Display Engine (`AdaptiveRefreshRateManager.kt`, `MainActivity.kt`):**
  - Automatically detects your phone's exact display panel (`60Hz`, `90Hz`, `120Hz`, or LTPO) at active physical resolution.
  - Instantly ramps up to max supported refresh rate (up to `120Hz`) on every touch, during the 9-blade launch animation, Tactile Ruler Dial scrubbing, Gallery flings, and Portrait Studio brushing—then gracefully relaxes to `60Hz` when idle or recording 30fps video to protect battery and thermals.
  - Decouples the OpenGL camera stream via `Surface.setFrameRate()` so Compose stays silky at 90/120Hz even over 30fps video or Night Mode.
  - Toggleable in Top Tools Drawer (`AUTO 120Hz` / `60Hz ECO`) with a live `DISP 120Hz` / `90Hz` / `60Hz` telemetry readout in **Blackmagic Cine** HUD mode.
- **Zero-Stutter 8.33 ms Frame Budget Polish (`MediaExportManager.kt`, `LaunchSplashOverlay.kt`, `CameraScreen.kt`):**
  - Added memory-safe `LruCache<String, Bitmap>` thumbnail caching for 120Hz Gallery scrolling.
  - Added `@Immutable` Compose state annotations and zero-allocation `Path` reuse in `LiveRgbHistogramCard` and `LaunchSplashOverlay`.
- Includes all **Parts 1–9** features and the **Signed Release APK** GitHub Actions workflow.
