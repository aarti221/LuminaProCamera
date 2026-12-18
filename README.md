# Lumina Pro Camera v10 (Parts 1–9 Complete — Redesigned UI, Cinema 9-Blade Launch Animation & Full Predictive Navigation)

Native Android Camera2 + OpenGL ES 3.0 + Kotlin Jetpack Compose + Navigation Compose + C++17 NDK flagship computational camera app combining Apple Camera clarity, Blackmagic Cinema telemetry, and Xiaomi Leica tactile controls.

## What's New in Part 9 (`v10`)
- **Cinema 9-Blade Mechanical Aperture Launch Animation (`LaunchSplashOverlay.kt`):**
  - 4-phase 60/120fps native Compose `Canvas` boot animation: anamorphic light filament ignition -> 9 brushed gunmetal aperture blades opening (`f/16` -> `f/2.8` -> `f/1.4`) inside a rotating engraved focusing barrel with glass sheen sweep -> `LUMINA PRO` emblem & calibration bar -> iris portal bloom straight into the live viewfinder with staggered HUD cascade (replayable anytime via the top tools drawer `▶ INTRO`).
- **Complete Jetpack Navigation Compose + System Swipe-Back Everywhere (`MainActivity.kt`):**
  - Unified `NavHost` routing across `camera` (Home), `gallery`, `photo_editor` (Color + Part 8 Portrait Studio), and `video_editor` (Part 7 GPU Video LUT Studio) with smooth animated transitions and Android 13+ Predictive Back (`enableOnBackInvokedCallback="true"`).
  - Swiping or pressing Back from any editor returns cleanly to Gallery; swiping or pressing Back from Gallery returns cleanly to Camera Home (plus one-tap Camera Home icon in editors).
  - **Double Swipe-Back Exit Guard on Main Camera Home:** First swipe-back/press closes open drawers or AE/AF lock; when clear, shows `"Swipe or press back again to exit"` with haptic feedback and exits cleanly on the second swipe-back within 2 seconds.
- **Full v10 UI Redesign (`CameraScreen.kt`, `TactileRulerDial.kt`, `Theme.kt`):**
  - **Apple Clean + Blackmagic Cine + Lumina Hybrid HUD Switcher** (`CLEAN` / `HYBRID` / `CINE`) right in the floating frosted-glass top capsule.
  - **Collapsible Top Tools Drawer (`▾`):** Houses Live GPU LUTs, Focus Peaking, Zebras, RGB Histogram, Grid, AI Comp, Volume Shutter toggle, and Launch Intro replay without cluttering the viewfinder.
  - **Xiaomi Leica Tactile Tick-Mark Ruler Wheel (`TactileRulerDial.kt`):** Drag horizontally with stepped haptic ticks across Shutter Speed (`S`), `ISO`, `EV`, White Balance (`WB`), Manual Focus (`MF`), and Portrait `f/1.4–f/16` Aperture.
  - **Live Last-Photo Thumbnail Button** on the shutter deck + precision multi-ring shutter button.
- Includes all **Parts 1–8** hardware, C++17 NDK, OpenGL ES 3.0, ML Kit, and Signed Release CI features!
