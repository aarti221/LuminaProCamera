# Lumina Pro Camera v12 (Parts 1–11 — Real Graded Video Export & Trim Studio)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 11 (`v12`)
- **Hardware-Accelerated Graded Video Export (`LuminaVideoGradeEffect.kt`, `VideoGradingExporter.kt`):**
  - Powered by **Jetpack Media3 Transformer (`1.5.1`)** with a custom OpenGL `GlEffect` / `BaseGlShaderProgram` that bakes your exact Log-to-Rec.709 conversion, all 6 Leica/Apple LUTs, exposure, contrast, highlights, shadows, white balance, saturation, vibrance, and vignette directly into a shareable MP4 saved to `DCIM/LuminaPro` (`LUMINA_GRADED_...mp4`).
  - Supports **HEVC (`H.265`)** and **`H.264`** codec switching with automatic hardware fallback to `H.264` if an encoder rejects `HEVC`, plus optional **Audio Mute** export and HDR specular headroom preservation.
- **Interactive Trim In / Out Studio (`AdaptiveGalleryScreen.kt`, `ProGpuVideoPlayerView.kt`):**
  - Dual-handle `RangeSlider` timeline with tenth-of-a-second precision (`IN` / `OUT` / clip length), one-tap **`Set In`**, **`Set Out`**, and **`Full Clip`** chips.
  - The live OpenGL video player automatically loops inside your selected trim window as you adjust handles and color sliders.
  - Real-time hardware export overlay with circular progress percentage (`0%–100%`), codec/LUT readout, and instant **`Cancel Export`** control.
  - Exported clips receive a bright Mint **`GRADED`** badge inside the Adaptive Gallery.
- Includes all **Parts 1–10** features (DSLR 9-Point Multi-Point AF, Auto-Adaptive 60/90/120Hz Display Engine, Cinema 9-Blade Launch Animation, Full Predictive Navigation, Gallery Portrait Studio with Person Detection & Brush, 10-Bit HLG10 4K60 Video, Night Mode, Ultra HDR, 8-Frame Portrait, 50MP+ Full-Sensor HDR Super-Res) and the **Signed Release APK** GitHub Actions workflow.
