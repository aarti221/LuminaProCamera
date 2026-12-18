# Lumina Pro Camera v13 (Parts 1–12 — Custom `.cube` 3D LUT Importer, IRE False Color Scope & Stereo Audio VU Meter)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 12 (`v13`)
- **Real Adobe `.cube` 3D LUT Importer & Full-Pipeline Engine (`CubeLutManager.kt`, `ProGpuViewfinderView.kt`, `ProGpuVideoPlayerView.kt`, `LuminaVideoGradeEffect.kt`, `native_image_engine.cpp`):**
  - Import standard `17×17×17`, `33×33×33`, or `65×65×65` `.cube` LUT files directly from phone storage (`+ IMPORT .CUBE`) with persistent local library storage and live blend strength (`0%–100%`).
  - Runs natively via **OpenGL ES 3.0 `GL_TEXTURE_3D` (`sampler3D`)** hardware trilinear interpolation in both the live camera viewfinder and the Gallery Video Player.
  - Bakes imported `.cube` LUTs into full-resolution photos via multi-threaded **C++17 Trilinear Interpolation (`nativeApplyCube3dLut`)** and into exported MP4 clips via a **Media3 2D Trilinear LUT Strip Shader**.
- **Blackmagic Cinema Broadcast IRE False Color Exposure Scope (`ProGpuViewfinderView.kt`, `CameraScreen.kt`):**
  - Toggle **`FALSE COL`** inside the Top Tools Drawer (`▾`) to activate a real-time display-only IRE exposure heat map (Purple = 0–4% crushed blacks, Blue = deep shadows, Green = 38–45% middle gray, Pink = 52–60% ideal skin tone, Yellow = 84–95% hot highlights, Red = 95%+ clipped whites) paired with a compact on-screen IRE legend pill.
- **Live Stereo Audio dB VU Meter & Hardware Mic Selector (`AudioMeterAndMicManager.kt`, `ProCamera2Controller.kt`, `CameraScreen.kt`):**
  - Real-time L/R segmented dB peak bars (green → gold → red + white peak hold + `CLIP!` indicator) displayed in `CINEMATIC` mode both during preview (`AudioRecord`) and seamlessly during active recording (`MediaRecorder.maxAmplitude`).
  - Auto-discovers **Built-in (`INT`)**, **USB-C (`USB-C`)**, **Wired (`WIRED`)**, and **Bluetooth (`BT`/`BLE`)** microphones and routes recording directly through `MediaRecorder.setPreferredDevice()`.
- Includes all **Parts 1–11** features and the **Signed Release APK** GitHub Actions workflow.
