# Lumina Pro Camera v21 (Part 17 — In-Gallery Crop, Straighten & Rotate Studio + Live Panorama Stitcher)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 17 (`v21`)
- **In-Gallery Photo Crop, Straighten, 90° Rotate & Aspect Studio (`PhotoCropStudioHelper.kt`, `AdaptiveGalleryScreen.kt`):**
  - Crop with aspect presets (`Free`, `Orig`, `1:1`, `4:5`, `3:4`, `4:3`, `16:9`, `21:9`), rotate `90° CW`, flip horizontally, and straighten `-15°..+15°` with full-resolution export support.
- **Live Panorama Stitcher (`LivePanoramaStitcher.kt`, `CameraViewModel.kt`, `CameraScreen.kt`):**
  - Toggle **`PANORAMA`** in Camera Tools to sweep horizontally across up to 10 strips with live yaw/progress feedback and stitch into a wide panoramic image.
