# Lumina Pro Camera v5 (Parts 1–4 — Live OpenGL ES 3.0 GPU Viewfinder)

Native Android Camera2 + OpenGL ES 3.0 + Kotlin Jetpack Compose + C++17 NDK computational camera app inspired by Apple iOS & Xiaomi Leica.

## What's New in Part 4 (`v5`)
- **Zero-Copy OpenGL ES 3.0 Live GPU Viewfinder (`ProGpuViewfinderView.kt`):** Routes Camera2 `SurfaceTexture` directly into a `GL_TEXTURE_EXTERNAL_OES` fragment shader (with automatic ESSL 1.00 compatibility fallback) at full viewfinder frame rate.
- **Real-Time Leica & Apple Color Profile Preview:** See `Leica Vibrant`, `Leica Authentic`, `Rich Contrast`, `Cinematic`, and `Monochrom` live before pressing the shutter.
- **Log-to-Rec.709 Monitoring LUT (`709 VIEW`):** In `CINEMATIC` mode with `LOG ON`, view a natural Rec.709 color-monitored preview on screen while recording genuine flat Log video.
- **Real-Time GPU Focus Peaking (`PEAK`):** 3×3 Sobel edge detector in the GPU fragment shader highlights in-focus edges in selectable **Red / Gold / Cyan**, paired with a new **Manual Focus (`MF`) Pull Slider** inside the Xiaomi Pro drawer.
- **Animated Broadcast Highlight Zebras (`ZEBRA`):** Animated diagonal clipping stripes warn whenever highlights exceed 94% IRE so you can pull down exposure cleanly.
- **Live 64-Bin RGB + Luma Histogram (`HIST`):** Powered by a zero-stall 160×120 offscreen FBO readback with highlight-clip (`CLIP`) and shadow-crush indicators.
- Includes all **Parts 1–3 (`v2`–`v4`)** features: Hardware Tap/Hold `AE/AF LOCK` + Swipe Exposure Sun Slider, Full-Sensor 50MP/64MP/108MP Multi-Exposure HDR Super-Resolution, and Real 8-Frame Optical Portrait with Post-Capture Gallery Refocus.

## Build on GitHub Actions
1. Unzip `LuminaProCamera_Android-v5.zip` and replace all files in your GitHub repo's `main` branch.
2. Open **Actions -> Build Lumina Pro Camera APK** and download `LuminaProCamera-debug-apk`.
