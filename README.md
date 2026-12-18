# Lumina Pro Camera v16 (Parts 1–15 — Cinema Focus Rack A↔B Pull, Computational Long-Exposure ND & Light Trails + Best-Shot Burst Picker)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 15 (`v16`)
- **Live Cinema Focus Rack `A ↔ B` Follow-Focus Pull (`ProCamera2Controller.kt`, `CameraViewModel.kt`, `CameraScreen.kt`):**
  - Inside `CINEMATIC` mode, save two physical lens focus points (**`SET A`** and **`SET B`**), pick rack duration (**`1.5s` / `2.5s` / `4.0s`**), and tap **`A → B`** or **`B → A`** to perform a smooth cubic ease-in-out (`60Hz`) hardware `LENS_FOCUS_DISTANCE` focus pull—even live while recording 4K video!
- **Computational Long-Exposure ND Simulator & Light Trails (`CaptureMode.LONG_EXPOSURE`, `native_image_engine.cpp`, `NativeImageEngine.kt`):**
  - New **`LONG EXP`** capture mode powered by 4 new C++17 NDK streaming stacking functions (`22` total JNI C++ methods):
    - **`Silky Water ND`:** Aligns & temporally averages 12 / 20 / 32 frames so moving waterfalls, clouds, and crowds blur silky smooth while static rocks/buildings stay sharp.
    - **`Light Trails`:** Blends temporal-denoised dark scenes with peak-luminance chromatic trails so car headlights, taillights, and sparklers draw vivid glowing ribbons.
  - Supports **Tap Shutter to Finish Early** at any time during capture.
- **Best-Shot Burst Picker & Stack Manager (`AdaptiveGalleryScreen.kt`, `MediaExportManager.kt`):**
  - Automatically groups rapid-fire burst photos into stacked **`BURST (N)`** tiles in the Adaptive Gallery.
  - Tapping a burst stack launches the **Best-Shot Burst Picker**, scoring every frame via C++17 Laplacian sharpness & exposure analysis to crown the **`★ AI BEST`** shot, scrub through all frames, jump into Studio Edit, or one-tap **Keep Selected & Clean Up Extras** via scoped Android MediaStore batch deletion (`MediaStore.createDeleteRequest`).
