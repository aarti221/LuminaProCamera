# Lumina Pro Camera v22 (Part 18 — Motion Photos, Ultra HDR HEIC & RAW DNG Develop Studio)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 18 (`v22`)
- **Motion Photo Capture (`MotionPhotoConfig`, `MediaExportManager.kt`, `CameraViewModel.kt`, `CameraScreen.kt`):**
  - Toggle **`MOTION`** in Camera Tools to capture a companion short motion clip alongside your photo.
- **Ultra HDR HEIC Support (`MediaExportManager.kt`):**
  - Preserves Android 14+ gainmap metadata on HDR HEIC captures with clean fallback encoding.
- **On-Device RAW / DNG Develop Studio (`RawDevelopParams`, `AdaptiveGalleryScreen.kt`, `MediaExportManager.kt`):**
  - Adjust RAW exposure EV, highlight recovery, shadow lift, denoise, and clarity directly in Photo Studio.
