# Lumina Pro Camera v6 (Parts 1–5 — True Night Mode, Low Light Boost & Ultra HDR Gainmaps)

Native Android Camera2 + OpenGL ES 3.0 + Kotlin Jetpack Compose + C++17 NDK computational camera app inspired by Apple iOS & Xiaomi Leica.

## What's New in Part 5 (`v6`)
- **True Multi-Frame Night Mode (`NIGHT`):**
  - Choose between **`12F Handheld`** (up to `125ms` shutter), **`16F Deep Night`** (up to `166ms` shutter), or **`16F Tripod`** (up to `450ms` shutter for astrophotography & pitch-dark scenes).
  - Automatically mixes long-exposure temporal denoise frames with **2 short `-2.0 EV` Highlight-Guard frames** so streetlamps, storefronts, and neon signs retain crisp color instead of blowing out.
  - **C++17 Linear-Light Temporal Noise Reduction + YCbCr Chroma Denoise:** Rejects shaken outlier frames, aligns remaining frames sub-pixel accurately via Sobel gradients, averages in linear light to slash high-ISO grain, suppresses dark-sky color blotches without blurring architectural sharpness, and lifts shadowed details naturally.
- **Hardware & GPU Low Light Boost Preview:**
  - On supported **Android 15+** devices, engages Camera2's native **`CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY`** and monitors `CONTROL_LOW_LIGHT_BOOST_STATE_ACTIVE` live (`☾ HW NIGHT BOOST`).
  - On Android 10–14 or devices without OEM hardware LLB, automatically activates a real-time **OpenGL ES 3.0 GPU Night Viewfinder Boost** (`☾ GPU NIGHT BOOST`) so you can frame comfortably in near-darkness.
- **True Android 14+ Ultra HDR Gainmaps (`ULTRA HDR`):**
  - Generates a smooth 1/4-resolution linear luminance headroom Gainmap in C++ (`nativeGenerateUltraHdrGainmap`) and attaches it via Android 14+ `android.graphics.Gainmap` + `Bitmap.gainmap` on both **`SUPER-RES HDR`** and **`NIGHT`** captures.
  - Preserves native MPF/XMP Gainmap segments when exporting JPEGs and dynamically switches the Gallery window to `ActivityInfo.COLOR_MODE_HDR` so highlights genuinely glow on HDR OLED displays.
- Includes all **Parts 1–4 (`v2`–`v5`)** features: Hardware Tap/Hold `AE/AF LOCK` + Swipe Sun Exposure Slider, Full-Sensor 50MP/64MP/108MP Multi-Exposure HDR Super-Resolution, Real 8-Frame Optical Portrait with Post-Capture Gallery Refocus, and OpenGL ES 3.0 Live GPU Viewfinder (LUTs, Rec.709 Assist, Focus Peaking, Zebras, RGB Histogram).

## Build on GitHub Actions
1. Unzip `LuminaProCamera_Android-v6.zip` and replace all files in your GitHub repo's `main` branch.
2. Open **Actions -> Build Lumina Pro Camera APK** and download `LuminaProCamera-debug-apk`.
