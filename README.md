# Lumina Pro Camera v3 (Part 2 — Full-Sensor 50MP/64MP/108MP Multi-Exposure HDR + Super-Resolution)

Native Android Camera2 + Kotlin Jetpack Compose + C++17 NDK computational camera app inspired by Apple iOS & Xiaomi Leica.

## What's New in Part 2 (`v3`)
- **True Full-Sensor Detection & Unbinned Capture (50MP / 64MP / 108MP / 200MP):** Inspects Android 12+ `SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION` and attaches a dedicated maximum-resolution `ImageReader` with `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION`. Shows your phone's real full-sensor resolution (`W×H` & MP) directly in `SUPER-RES HDR` mode.
- **Real Multi-Exposure Hardware Bracketing (`-2.0 EV` to `+2.0 EV`):** Captures 8, 12, or 20 genuine frames across exposure brackets (e.g., Frame 1 `0 EV` sharp anchor, Frame 2 `-2.0 EV` highlight rescue for blown skies/lights, Frame 3 `+2.0 EV` shadow rescue for dark indoor detail, plus mid-brackets & sub-pixel detail frames) using exact zero-lag manual `SENSOR_EXPOSURE_TIME` / `SENSOR_SENSITIVITY` bracketing on `FULL`/`LEVEL_3` sensors (with AE convergence fallback on `LIMITED` sensors).
- **C++17 Streaming Mertens HDR Exposure Fusion + Sub-Pixel Super-Resolution (Zero OOM!):**
  - Streams each full-sensor frame through temp storage and a compact `Q8` native C++ accumulator (~8.75 bytes/pixel), preventing Out-Of-Memory crashes even at 50MP/64MP.
  - Uses **Exposure-Invariant Sobel Gradient Alignment** so `-2 EV` and `+2 EV` frames align sub-pixel-accurately with `0 EV`.
  - Applies **Mertens Quality Weighting (`Well-Exposedness × Local Contrast × Saturation`) + Exposure-Normalized Anti-Ghosting** so `-EV` frames automatically fix blown highlights and `+EV` frames automatically rescue dark shadows while eliminating moving-subject ghosts.
  - Finishes with **Noise-Gated Deconvolution + Filmic Micro-Contrast** and writes real EXIF proof metadata (`Lumina Pro Camera v3 (HDR-MFSR)`).
- Includes all **Part 1 (`v2`)** upgrades: Tap-to-Focus, Tap & Hold `AE/AF LOCK`, Swipe Up/Down Sun Exposure Slider, Live Hardware Telemetry, and Center-Crop Viewfinder.

## Build on GitHub Actions
1. Unzip `LuminaProCamera_Android-v3.zip` and replace all files in your GitHub repo's `main` branch.
2. Open **Actions -> Build Lumina Pro Camera APK** and download the compiled `LuminaProCamera-debug-apk` artifact.
