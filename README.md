# Lumina Pro Camera v4 (Complete Edition — Parts 1 + 2 + 3)

Native Android Camera2 + Kotlin Jetpack Compose + C++17 NDK computational camera app inspired by Apple iOS & Xiaomi Leica.

## Complete Feature Set (`v4`)

### Part 1 — Pro Hardware Focus & Exposure Engine
- **Tap-to-Focus & Spot Metering:** Exact orientation-aware Camera2 `SENSOR_INFO_ACTIVE_ARRAY_SIZE` focus + AE precapture trigger.
- **Tap & Hold `AE/AF LOCK`:** Haptic feedback + Apple-style double-pulse lock reticle + real `CONTROL_AE_LOCK` and locked focus.
- **Swipe Up / Down Live Exposure Slider:** Smooth vertical drag sun slider controlling hardware `CONTROL_AE_EXPOSURE_COMPENSATION` with live `ISO • Shutter • EV` telemetry.

### Part 2 — Full-Sensor (50MP/64MP/108MP+) Multi-Exposure HDR + Super-Resolution
- **True Full-Sensor Detection:** Uses Android 12+ `SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION` & `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION` with zero artificial 2200px caps.
- **Real Multi-Exposure Hardware Bracketing (`-2.0 EV` to `+2.0 EV`):** 8, 12, or 20 frames across highlight-rescue (`-2EV`), shadow-rescue (`+2EV`), and detail frames.
- **C++17 Streaming Mertens HDR + Sub-Pixel MFSR:** Sobel gradient sub-pixel alignment + Mertens quality fusion + exposure-normalized anti-ghosting + noise-gated deconvolution.

### Part 3 — Real Hardware 8-Frame Pro Portrait & Post-Capture Refocus Studio
- **4 High-Res Detail Frames + 4 Real Physical Optical Focus-Sweep Depth Frames:** Physically moves the VCM lens actuator across 4 calibrated diopter planes (Near -> Subject -> Mid-BG -> Infinity) with settle delay and diopter readback.
- **Zero Fake Oval Fallback:**
  - **People:** Combines ML Kit neural segmentation with a C++ **3-Channel RGB Color Guided Filter** (exact 3×3 covariance matrix inversion) to separate wispy flying hair strands from colored backgrounds + **Foreground Color Decontamination** to prevent halos.
  - **Objects / Pets:** When no person is in frame, automatically switches to **C++ Tenengrad Depth-from-Defocus (DFD)** to isolate whatever physical object sits at your tapped focus plane.
- **Physical 44-Tap Optical Disc Bokeh + 3 Lens Styles:** `Natural Optical`, `Leica Noctilux` (cat's-eye corner swirl), and `Creamy Studio` with realistic specular light blooms.
- **Live Post-Capture Refocus & Aperture Studio in Adaptive Gallery:** Saves lossless Depth + Hair Matte + Clean Sharp sidecar data so you can change `f/1.4–f/16`, switch lens bokeh style, **tap anywhere to refocus** foreground/background, inspect the raw Depth & Hair Matte layer, color-grade, and export at full resolution.

## Build on GitHub Actions
1. Unzip `LuminaProCamera_Android-v4.zip` and replace all files in your GitHub repo's `main` branch.
2. Open **Actions -> Build Lumina Pro Camera APK** and download the compiled `LuminaProCamera-debug-apk` artifact.
