# Lumina Pro Camera v20 (Part 20 — App Mode Deep Customisation Toggle & In-App Update Channel)

Native Android Camera2 + OpenGL ES 3.0 + Jetpack Media3 Transformer + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app.

## What's New in Part 20 (`v20`)
- **App Mode Deep Customisation Toggle (`Part20SettingsAndUpdateOverlay.kt`, `CameraViewModel.kt`, `CameraPreferencesManager.kt`):**
  - Toggle **App Mode Deep Customisation** ON/OFF in Settings (`⚙ SETTINGS`), and configure per-mode defaults across Photo, Night, Super-Res HDR, Portrait 8F, Cinematic Video, Timelapse, Long Exposure, and Pro modes.
- **In-App Update Channel & Pop-Up Controls (`InAppUpdateManager.kt`, `Part20SettingsAndUpdateOverlay.kt`, `AndroidManifest.xml`):**
  - Switch between **Stable Channel** and **Beta Channel**, configure an update feed URL, download/install APKs directly inside the app, and show an on-open update pop-up stating whether the release is a **Beta Update** or **Stable Update** with **Update**, **Later**, and **Remind in X min** (timer-only snooze).
