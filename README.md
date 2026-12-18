# Lumina Pro Camera v9 (Parts 1–8 — Gallery Portrait Studio with Selective Blur/Sharp Brush & Dedicated Person Detection)

Native Android Camera2 + OpenGL ES 3.0 + Kotlin Jetpack Compose + C++17 NDK computational camera app inspired by Apple iOS & Xiaomi Leica.

## What's New in Part 8 (`v9`)
- **Gallery Portrait Studio (Works on ANY Gallery Photo):**
  - Open any regular, imported, or captured photo in the Gallery and switch to the **`Portrait Studio`** tab.
- **Dedicated On-Device Person Detection (`AiVisionAnalyzer.kt`):**
  - Tap **`Detect Person`** to run on-device ML Kit full-body person segmentation + high-accuracy face/person detection directly on the photo, automatically keeping detected people razor-sharp while blurring the background (with person count feedback, bounding box preview, and one-tap **`Invert`**).
- **Selective Area Brush (`PortraitMaskStudioController.kt`):**
  - Paint directly on the photo with **`Keep Sharp`** (green overlay) or **`Add Blur`** (red overlay) brushes, or switch to **`Pan / Zoom`** to zoom up to 6x for precision hair/edge touch-ups.
  - Includes **Brush Size**, **Edge Softness**, toggleable **Mask Overlay**, **All Blur / All Sharp**, **16-step Undo / Redo**, and live fingertip brush ring cursor.
- **C++17 RGB Color-Guided Edge Matting + 44-Tap Optical Bokeh (`nativeBuildManualPortraitDepthMap`):**
  - Automatically snaps both person-detected and hand-painted masks to real hair strands and object boundaries using our 3-channel RGB Guided Filter (`RGB Edge Matte ON`).
  - Pairs with full **`f/1.4–f/16`** aperture and lens styles (**Natural Optical**, **Leica Noctilux**, **Creamy Studio**) and saves a full-resolution Portrait export + refocusable depth sidecar.
- Includes all **Parts 1–7 (`v2`–`v8`)** features and the **Signed Release APK** GitHub Actions workflow.
