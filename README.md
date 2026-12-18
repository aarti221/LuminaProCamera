# Lumina Pro Camera v8 (Parts 1–7 — Video LUT Gallery Studio, Volume Shutter, RAW+JPEG Dual Capture & Signed Release CI)

Native Android Camera2 + OpenGL ES 3.0 + Kotlin Jetpack Compose + C++17 NDK computational camera app inspired by Apple iOS & Xiaomi Leica.

## What's New in Part 7 (`v8`)
- **Unified Photo + Video Gallery (`All` / `Photos` / `Videos`) & Live GPU Video LUT Studio (`ProGpuVideoPlayerView.kt`):**
  - Loads both captured photos and Cinematic Log / 10-Bit HLG10 `.mp4` videos sorted chronologically with hardware video thumbnails and duration badges.
  - Plays videos directly inside a zero-copy **OpenGL ES 3.0 GPU Shader Player** with live **Log-to-Rec.709 conversion**, all **6 Leica & Apple LUTs**, **9 live color grading sliders** (Exposure, Contrast, Highlights, Shadows, Temperature, Tint, Saturation, Vibrance, Vignette), timeline scrubbing, mute/unmute, Before/After compare, non-destructive Video Look sidecar saving, and **Grab Graded Still Frame** export.
- **Physical Volume-Button Shutter (`MainActivity.kt`):**
  - Press **Volume Up** or **Volume Down** on your phone to fire the camera shutter or start/stop video recording with tactile haptic feedback (automatically yields back to audio volume when watching videos in the Gallery).
- **Simultaneous RAW + JPEG Dual Capture (`RAW+JPG`):**
  - Cycle the top format pill (`JPEG` -> `HEIC` -> `RAW` -> **`RAW+JPG`**) to capture a true 12-bit `.dng` and a color-profiled full-resolution `.jpg` from the **exact same single Camera2 sensor exposure**.
- **Automated Signed Release APK GitHub Actions Workflow (`.github/workflows/build-android.yml`):**
  - Builds a fast, directly installable **Signed Release APK** (`LuminaProCamera-release-signed-apk`) verified with `apksigner` on every push!
  - Uses your persistent GitHub Secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) when set, or automatically generates an ephemeral signing key in CI so you can install the optimized Release build immediately without setup friction.

## Optional: Add Persistent Signing Secrets for Seamless Updates
To update your installed Release APK over time without uninstalling, generate a keystore once and add these 4 GitHub Repository Secrets (**Settings -> Secrets and variables -> Actions**):
1. `ANDROID_KEYSTORE_BASE64` — output of `base64 -w 0 lumina-release.jks`
2. `ANDROID_KEYSTORE_PASSWORD` — your keystore password
3. `ANDROID_KEY_ALIAS` — your key alias (e.g. `luminapro`)
4. `ANDROID_KEY_PASSWORD` — your key password
