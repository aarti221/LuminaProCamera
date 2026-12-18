# Lumina Pro Camera v15 (Parts 1–14 — Live Waveform & Vectorscope Scopes, Anamorphic 1.33x/1.55x Desqueeze, 180° Cinema Shutter Angle & Pro Hold-to-Shoot Burst)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 14 (`v15`)
- **Real-Time Broadcast Cinema Scopes (`ProGpuViewfinderView.kt`, `CameraScreen.kt`):**
  - Tap the live scope card (or **`SCOPE`** in the Top Tools Drawer) to cycle through **RGB Histogram (`HIST`)**, **48×24 Spatial Luma Waveform (`WAVE`)** with `IRE` graticule lines, and **32×32 Cb/Cr Chroma Vectorscope (`VECT`)** with 6 broadcast color targets and the golden **Skin-Tone I-Line**—computed directly from the 160×120 GPU FBO at zero UI stutter.
- **Anamorphic `1.33x` & `1.55x` Desqueeze Engine (`ProGpuViewfinderView.kt`, `ProGpuVideoPlayerView.kt`, `LuminaVideoGradeEffect.kt`, `CameraViewModel.kt`):**
  - Live OpenGL ES 3.0 CinemaScope widescreen desqueeze in both the camera viewfinder and Gallery Video Studio for clip-on `1.33x` / `1.55x` anamorphic lenses.
  - Automatically desqueezes captured photos on save and exports encoder-safe native `2.36:1` / `2.75:1` widescreen MP4 clips through Media3 Transformer.
- **180° Cinema Shutter Angle Mode (`CinemaShutterAngle`):**
  - Cycle **`∠ AUTO / 90° / 180° / 270° / 360°`** inside `CINEMATIC` mode to lock hardware shutter speed automatically to your chosen video FPS (e.g. `180°` @ `30fps` = `1/60s`, `180°` @ `60fps` = `1/120s`) while Hybrid Shutter-Priority ISO maintains smooth exposure.
- **Pro High-Speed Hold-to-Shoot Burst (`ProCamera2Controller.kt`, `CameraViewModel.kt`, `CameraScreen.kt`):**
  - Press and hold the Shutter button (`>= 340ms`) in `PHOTO` or `PRO` mode to fire continuous rapid-fire burst captures (up to 20 frames) with live frame counter badge and haptic feedback, saving every shot cleanly to `DCIM/LuminaPro/LUMINA_BURST_...jpg`.
- **Critical v14 Compile & Lifecycle Fixes:** Fixed misplaced `CaptureMode.TIMELAPSE` branch inside `CameraScreen.kt`'s lifecycle observer and restored clean timer teardown inside `CameraViewModel.onCleared()`.
