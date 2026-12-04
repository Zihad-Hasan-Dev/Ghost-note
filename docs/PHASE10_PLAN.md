# Phase 10 Plan — Premium Polish, Optimisation and Release

Starting point: v0.9.0 (9), schema v7, 335 tests green, lint clean, iOS Kotlin compiles. Nothing has run on a phone.

## What the inspection found
| Area | Finding | Plan |
|---|---|---|
| Battery | `GhostBackground` redraws the full-screen glow at 60 fps forever, on every screen | Throttle to a few frames per second; stop it in battery saver |
| Battery | GPS always `PRIORITY_HIGH_ACCURACY`; nothing reacts to battery saver | `PowerMonitor` (Android `PowerManager`, iOS Low Power Mode); balanced accuracy for slow (non-AR) updates in saver; saver counts as "reduce motion" |
| Memory | `MediaLoader` caches 48 bitmaps by count (a 48 × 1600 px set is ~480 MB) | Byte-budget LRU sized from the device's memory class, de-duplicated in-flight decodes, cleared on memory pressure |
| Memory | (Checked, already fine) photo import: both platform pickers decode with sampling, apply EXIF orientation and re-encode a ≤ 2048 px JPEG (metadata removed) | Nothing to change |
| Memory | Nothing reacts to `onTrimMemory` / memory warnings | `MemoryPressure` registry; image, model, mesh and map caches register and trim |
| 3D | Imported models are drawn with every triangle (up to 150 000) in AR and in previews | Vertex-clustering simplifier: per-device triangle budget for AR/previews (the file is never changed) |
| Database | Foreign keys without indexes (`trail_stop.object_id/place_id`, `trail_checkin.stop_id`, `ghost_moment.place_id`) make every ghost/place/stop delete scan those tables; Memories sorts without an index | Migration `7.sqm` → schema v8 (indexes only) + `EXPLAIN QUERY PLAN` tests |
| AR | No occlusion: ghosts float in front of real objects even when depth is available | ARCore Depth API occlusion in the GLES renderer (soft edge); ARKit people occlusion; setting |
| AR | Camera config never chosen (ARCore default) | Prefer 30 fps (battery), depth sensor when present, image size by device tier |
| AR | No anti-aliasing, mipmapped cards only | 4× MSAA with fallback; anisotropic filtering when the GPU has it |
| AR | Light estimate applied raw each frame (flicker) | Temporal smoothing of the light estimate |
| UI | No haptic feedback; no automated accessibility check; untested at large font sizes and on small/tablet screens | Haptics on key actions; accessibility audit test (labels, 48 dp targets) across screens + fixes; screenshots at font scale 1.6, small phone, tablet |
| Release | Version 0.9.0; release build unsigned; no store icon, no iOS app icon, no Android 12 splash; README ends in UTF-16 garbage; no privacy policy / install guide / store metadata; no iOS privacy manifest | 1.0.0 (10); signing from `keystore.properties`/env; `qa` build type; icons + splash; docs; `PrivacyInfo.xcprivacy` |

## Files
- **New (shared):** `core/DeviceProfile.kt` (DevicePerformance tiers, PowerMonitor, MemoryPressure, MotionPolicy), `domain/model3d/MeshSimplifier.kt`,
  `domain/spatial/ar/ArRefinement.kt` (depth occlusion math, light smoothing, camera-config ranking), platform actuals in androidMain/iosMain,
  `sqldelight/.../7.sqm`.
- **New (UI):** `designsystem/Feedback.kt` (haptics).
- **New (app):** `res/values-v31/themes.xml`, splash drawable, `qa` build type; iOS `AppIcon.appiconset`, `LaunchLogo.imageset`, `PrivacyInfo.xcprivacy`.
- **Docs:** `RELEASE.md`, `PRIVACY.md`, `INSTALL.md`, `QA.md`, `CHANGELOG.md`, `store/` metadata, `PHASE10_REPORT.md`.
- **Tests:** `Phase10Test` (common), `Phase10DataTest` (JVM SQLite), `Phase10FlowTest` (Robolectric: accessibility, lifecycle, memory pressure,
  permissions denied, AR-incompatible device, screen sizes, font scale, battery saver).

## Risks
- AR shaders and camera configs cannot run here (no phone, no emulator space). The maths is shared and unit-tested; the GL path falls back to
  no occlusion when anything fails.
- Robolectric SDK variants need their jars downloaded once.
