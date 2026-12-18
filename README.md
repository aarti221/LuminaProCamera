# Lumina Pro Camera v14 (Parts 1–13 — Persistent Settings, `C1/C2/C3` Presets, Self-Timer, 4K Timelapse & Leica EXIF Film Border)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 13 (`v14`)
- **Persistent Settings & `C1 / C2 / C3` Pro Custom Preset Slots (`CameraPreferencesManager.kt`):**
  - Automatically restores your last capture mode, output format, Leica/Apple color profile, custom `.cube` 3D LUT + mix strength, HUD style, Adaptive 120Hz setting, DSLR 9-Point AF, self-timer, timelapse interval, video settings, and film border across app restarts.
  - Three customizable Pro preset slots (`C1`, `C2`, `C3` — pre-loaded with **C1 Street**, **C2 Cine 4K**, **C3 Night**) inside the Top Tools Drawer (`▾`): tap a slot to instantly recall the full camera state, or tap its green **`+`** badge to overwrite it with your current setup.
- **Self-Timer (`OFF / 3s / 5s / 10s`) with Animated Countdown & Audio/Haptic Cue:**
  - Toggle `⏱ 3s / 5s / 10s` inside the Top Tools Drawer or on the live viewfinder badge.
  - Pressing Shutter or Volume-Up/Down launches a full-screen spring-animated countdown ring with subtle audio pips + haptics and instant tap-to-cancel (or swipe-back cancel).
- **Real 4K / 1080p Hardware Timelapse Mode (`CaptureMode.TIMELAPSE`):**
  - Powered by Android's hardware `MediaRecorder.setCaptureRate(1.0 / interval)` outputting silky 30fps HEVC MP4 clips at **`0.5s`**, **`1s`**, **`2s`**, **`5s`**, **`10s`**, or **`30s`** intervals.
  - Live telemetry pill tracks real elapsed time, frames captured, and resulting 30fps playback duration, saving to `DCIM/LuminaPro/LUMINA_TL_...mp4` with a Cyan **`TIMELAPSE`** Gallery badge.
- **Leica / Xiaomi Signature EXIF Film Border (`FilmBorderRenderer.kt`):**
  - Toggle **`▣ LEICA`** (museum matte white) or **`▣ DARK`** (obsidian cinema frame) in the Top Tools Drawer for automatic stamping on capture, or add/preview borders on any photo inside the Gallery Color Studio.
  - Displays the red Leica optical emblem, `LUMINA PRO` wordmark, active LUT/Color Profile, real focal length / aperture / shutter / ISO telemetry, and capture date stamp.
- Includes Kotlin regex escape hardening (`CubeLutManager.kt`, `MediaExportManager.kt`), all **Parts 1–12** features, and the **Signed Release APK** GitHub Actions workflow.
