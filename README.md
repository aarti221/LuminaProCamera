# Lumina Pro Camera (Android — Kotlin + Camera2 + C++17 NDK)

An Apple iOS + Xiaomi Leica inspired native Android computational camera app featuring real hardware-level multi-frame processing.

## Key Features
- **True 20-Frame 8K Super-Resolution (`SUPER-RES 8K`):** Captures 8, 12, or 20 real frames from Camera2 (with ISP artificial sharpening disabled), picks the sharpest reference via Laplacian variance, runs multi-scale sub-pixel alignment + Huber anti-ghosting accumulation onto a 2x super-resolution grid in C++17 NDK, and restores micro-detail via unsharp deconvolution.
- **8-Frame Pro Portrait (`PORTRAIT 8F`):** Captures **4 high-resolution detail frames** + **4 focus-bracket depth frames**, runs ML Kit person segmentation, refines stray hair strands using a C++ **Guided Edge-Aware Alpha Matting** filter, and renders physical circular disc bokeh (`f/1.4–f/16`) with specular highlight bloom.
- **Full Sensor Readout (`MAX MP`):** Enables `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION` on supported Android 12+ sensors.
- **RAW DNG, HEIC & JPEG Export:** True `DngCreator` RAW `.dng`, `HeifWriter` `.heic`, and high-quality `.jpg` saved directly to `DCIM/LuminaPro`.
- **Cinematic Video (`CINEMATIC`):** Custom bitrate (`35–200 Mbps` HEVC), flat **Log Tone Curve**, and **Tap-to-Lock Person Tracking Focus** that continuously updates Camera2 `CONTROL_AF_REGIONS` as the subject or camera moves.
- **AI Composition Auto-Shutter (`AI COMP`):** Scores live Rule-of-Thirds alignment, horizon roll angle, and exposure balance, automatically firing the shutter at peak composition.
- **Adaptive Gallery & Color Grading Studio:** Uses Material 3 `WindowWidthSizeClass` (phones, foldables, tablets) with real-time C++ color grading sliders, Leica/Apple LUTs, Before/After toggle, and 6x pinch-to-zoom inspection.

## Build Your APK Automatically on GitHub Actions (No Android Studio Needed)
1. Unzip `LuminaProCamera_Android.zip`.
2. Create a new repository on GitHub (e.g., `lumina-pro-camera`).
3. Upload all extracted files (make sure the `.github/workflows/build-android.yml` folder is included!) to the `main` branch.
4. Go to your GitHub repo -> **Actions** tab -> click **Build Lumina Pro Camera APK**.
5. Wait ~3–5 minutes for Gradle + Android NDK to compile the native C++ library and APK.
6. Under **Artifacts**, download **`LuminaProCamera-debug-apk`** and install it on your Android 10+ phone!
