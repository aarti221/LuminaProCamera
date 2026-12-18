# Lumina Pro Camera v2 (Part 1 — Pro Hardware Focus & Exposure Engine)

Native Android Camera2 + Kotlin Jetpack Compose + C++17 NDK camera app inspired by Apple iOS & Xiaomi Leica.

## What's New in Part 1 (`v2`)
- **True Hardware Tap-to-Focus & Spot Metering:** Accurately maps screen taps through sensor orientation (90°/270°/mirroring) into Camera2 `SENSOR_INFO_ACTIVE_ARRAY_SIZE`, firing real `CONTROL_AF_TRIGGER_START` + `CONTROL_AE_PRECAPTURE_TRIGGER_START`.
- **Tap & Hold for `AE/AF LOCK`:** Long-press (430ms) anywhere on the viewfinder triggers haptic feedback, an Apple-style double-pulse lock reticle, and a top `AE/AF LOCK` pill that genuinely locks physical lens focus and `CONTROL_AE_LOCK` in Camera2 hardware.
- **Swipe Up / Down Live Exposure Slider:** Slide your finger up or down right on the viewfinder (after tapping, while holding, or directly) to smoothly adjust hardware `CONTROL_AE_EXPOSURE_COMPENSATION` across your sensor's full EV range with an animated Sun Slider + live EV badge. When `AE/AF LOCK` is active, exposure smoothly settles to your chosen brightness and re-locks hardware AE automatically.
- **Aspect-Ratio-Correct Viewfinder + Live Telemetry:** Undistorted center-crop `TextureView` preview and real-time `ISO • Shutter • EV` readout directly from Camera2 `TotalCaptureResult`.

## Build on GitHub Actions
1. Unzip `LuminaProCamera_Android-v2.zip` and replace all files in your GitHub repo's `main` branch.
2. Open **Actions -> Build Lumina Pro Camera APK** and download the compiled `LuminaProCamera-debug-apk` artifact.
