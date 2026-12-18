# Lumina Pro Camera v17 (Parts 1–16 — Pro Audio Gain & Hardware Noise Suppressor, Dual-Camera Picture-in-Picture Vlogging & EXIF/GPS Metadata Inspector)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 16 (`v17`)
- **Pro Audio Gain, Hardware Noise Suppressor & 120Hz Wind Filter (`AudioMeterAndMicManager.kt`, `ProCamera2Controller.kt`, `CameraScreen.kt`):**
  - Directly inside `CINEMATIC` mode, cycle **Mic Input Gain (`-6dB` / `0dB` / `+6dB` / `+12dB`)**, toggle hardware **`NR ON` / `RAW AUD`** (`android.media.audiofx.NoiseSuppressor` + `CAMCORDER` vs `UNPROCESSED` audio routing), and engage **`WIND`** (1st-order `120Hz` high-pass rumble cutoff + `VOICE_RECOGNITION` recording pipeline).
- **Hardware Dual-Camera Picture-in-Picture & Split-Screen Vlogging (`ProCamera2Controller.kt`, `ProGpuViewfinderView.kt`, `CameraScreen.kt`):**
  - Uses Android 11+ `CameraManager.concurrentCameraIds` to open Front + Back cameras simultaneously into a dual-sampler OpenGL ES 3.0 shader (`uCameraTex` + `uPipTex`).
  - Toggle **`DUAL PiP`** in the Top Tools Drawer to cycle **Top-Right Rounded PiP → Bottom-Right Rounded PiP → 50/50 Split-Screen → `OFF`**, and capture composited Dual-Cam photos directly to `DCIM/LuminaPro/LUMINA_DUALCAM_...jpg`.
- **On-Device EXIF Metadata Inspector & Optional GPS Geo-Tagging (`MediaExportManager.kt`, `AdaptiveGalleryScreen.kt`, `AndroidManifest.xml`):**
  - Toggle optional **`GPS TAG`** in Camera Tools (requests runtime location permission only when toggled) to write genuine latitude/longitude EXIF coordinates via `ExifInterface.setLatLong()`.
  - Tap the **`ⓘ`** Info icon in Photo Color Studio or Video LUT Studio to inspect full exposure telemetry, lens focal length, Ultra HDR / codec status, computational pipeline notes, and unredacted GPS coordinates (`MediaStore.setRequireOriginal`) with a one-tap **Open Capture Location in Maps** launcher.
