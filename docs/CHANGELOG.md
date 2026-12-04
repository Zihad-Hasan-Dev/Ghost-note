# Changelog

Versions follow `ghostnotes.versionName` / `ghostnotes.versionCode` in `gradle.properties` (iOS: `iosApp/project.yml`, kept equal by a test).

## 1.0.0 (10) — release candidate
Phase 10: premium polish, optimisation and release.
- **Battery:** the background glow no longer redraws the screen 60 times a second (≈8 steps a second, none with Reduce motion);
  battery saver / Low Power Mode stops decorative and AR animation and makes slow GPS updates use balanced accuracy;
  the AR camera pauses itself after 3 minutes without a touch; ARCore prefers 30 fps camera configurations.
- **Memory:** picture cache bounded in bytes and sized per device (it was 48 pictures whatever their size); caches shrink
  on `onTrimMemory` / iOS memory warnings; AR card textures are 512 px on low-memory devices.
- **3D:** imported models are drawn at a per-device level of detail (vertex clustering; the file keeps every triangle).
- **Database:** schema v8 adds indexes for every foreign key and for Memories (deletes no longer scan tables).
- **AR:** depth-based occlusion on ARCore devices with depth (ghosts hide behind real things), people occlusion on iOS;
  camera configuration chosen per device (depth sensor, 30 fps, image size by tier); 4× MSAA and anisotropic filtering;
  smoothed light estimation; reference-image relocalisation waits for a steady sighting and uses the average.
- **Experience:** haptic feedback for saves, placement, selection, toggles and refusals; every control named and at least
  48 dp to touch (checked by a test); About screen with credits; stale "Phase N" texts removed; battery-saver indicator.
- **Release:** version 1.0.0; release signing from `keystore.properties` or environment; `qa` build type; Android 12
  splash screen and launch window; Play Store icon and feature graphic; iOS app icon, launch screen and privacy manifest;
  privacy policy, installation and release guides, store listing, QA plan.

## 0.9.0 (9)
Phase 9: app lock and biometrics, secure preferences, local backups, encrypted export/import, restore, automatic saving,
media integrity checks, database recovery, storage dashboard, duplicate cleanup, permanent deletion, offline reliability.

## 0.8.0 (8)
Phase 8: ghost trails and treasure hunts, advanced drawing (brushes, layers, selections, effects, exports), multi-clip
audio editing, 3D model import (glTF/GLB/OBJ) and studio.

## 0.7.0 (7)
Phase 7: time capsules, visibility rules, secret and password-protected ghosts, locked collections, memories and local reminders.

## 0.6.0 (6)
Phase 6: library sections, folders, collections, labels, tags, search, sorting, filters, bulk actions, duplicates, details panel.

## 0.5.0 (5)
Phase 5: personal map (vector tiles), clusters, filters, places, groups, visits, location history, offline areas, guide.

## 0.4.0 (4)
Phase 4: AR exploration — floating labels, radar, direction hints, previews, spatial frames and canvases.

## 0.3.0 (3)
Phase 3: AR engine (ARCore/ARKit), placement and manipulation, reference-image relocalisation.

## 0.2.0 (2)
Phase 2: creation studio — text, handwriting, drawing, photo, audio, sticker and 3D objects.

## 0.1.0 (1)
Phase 1: foundation — architecture, navigation, design system, database, settings, permissions, diagnostics.
