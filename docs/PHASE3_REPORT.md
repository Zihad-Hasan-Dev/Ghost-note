# Phase 3 Report — AR Engine and Spatial Placement

**Date:** 2026-11-30 · **Version:** 0.3.0 (3) · **Database schema:** v3 · **Status:** implemented and tested on the JVM; **not yet run on a physical AR device** (see ⚠ below).

Architecture: [`ARCHITECTURE.md` → AR engine and spatial placement](ARCHITECTURE.md#ar-engine-and-spatial-placement-phase-3). Plan: [`PHASE3_PLAN.md`](PHASE3_PLAN.md). Screenshots `26_`–`30_` in [`screenshots/`](screenshots/).

---

## Requirement-by-requirement audit

"E2E" = `ArFlowTest` (Robolectric): the real AR screen, view model, coordinator, reference capture, rectification, PNG encoding, SQLite and media files, driven through the UI. Only the AR device is scripted (`FakeArEngine`: a tracked camera over a ray-traced textured floor). "Unit" = shared tests. "⚠ device" = the native ARCore/ARKit code for it is written and compiles, but has not been executed, because no ARCore phone or emulator is available here.

### Camera and tracking — `ArCoreEngine`, `ArCoreRenderer`, `ArKitEngine`
| Requirement | Implementation | Verified |
|---|---|---|
| Live camera feed | Android: ARCore camera texture (OES) drawn full-screen in a `GLSurfaceView`. iOS: `ARSCNView` | ⚠ device |
| AR session management | Install/update flow for Google Play Services for AR; camera permission gate; resume/pause on the screen's lifecycle; session kept 2 min after leaving (anchors survive a quick edit), then closed; typed states (needs install, unsupported, failed, camera in use) | E2E (states, gates) · ⚠ device |
| Motion tracking | ARCore/ARKit world tracking; camera pose and view/projection matrices every frame (`ArSnapshot`) | ⚠ device |
| Plane detection: horizontal and vertical | `HORIZONTAL_AND_VERTICAL` / `planeDetection = horizontal + vertical`; planes drawn as a faint grid (toggle); counts in the HUD | ⚠ device |
| Depth understanding where supported | ARCore `DepthMode.AUTOMATIC` when `isDepthModeSupported` → depth hit tests on non-planar surfaces (`HitKind.DEPTH`, normal-classified); iOS `sceneDepth` on LiDAR devices; "Depth" chip | Unit (surface classification) · ⚠ device |
| Lighting estimation where supported | ARCore Environmental HDR (main light direction + intensity, spherical-harmonics ambient; falls back to ambient intensity). Drives 3D shading, shadow strength and card brightness. iOS: ARKit light estimate + SceneKit automatic lighting | ⚠ device |
| Environmental tracking | Feature points (count, optional drawing), tracking state and failure reason, planes, depth, light, recorded with each placement (`TrackingSnapshot`) | E2E (snapshot stored) |
| Tracking quality indicators | HUD pill: "Tracking well", "Too dark: turn on a light", "Moving too fast", "Too little detail", "Recognising this room…", etc.; surface/depth/light chips | E2E |

### Object placement — `ArViewModel`, `PlacementGeometry`, `SpatialEdit`
| Requirement | Implementation | Verified |
|---|---|---|
| Tap-to-place | Tap on the camera view hit-tests that pixel and places there | E2E |
| Surface-based placement | Cards stand on floors/tables (or lie flat), hang flush on walls, float in free space; 3D objects stand on their base or float in front of walls | Unit (orientations) + E2E |
| Position adjustment | One-finger drag across surfaces; Raise/Lower (2 cm) | E2E (drag saved at the new spot) |
| Rotation | Two-finger twist; Turn ⟲/⟳ (15°) about the surface normal | E2E (button) · unit |
| Scaling | Pinch; Smaller/Bigger; 0.2×–5× | E2E (pinch) |
| Dragging | One finger, follows surfaces, re-anchors on release | E2E |
| Distance adjustment | Closer/Farther (10 cm along the view direction) | Unit |
| Placement preview | Translucent ghost + reticle under the screen centre, surface type and distance in the panel | E2E |
| Placement confirmation | "Place here" (enabled only when a surface is found and the ghost is ready) | E2E |
| Object locking | Lock/Unlock: locked ghosts ignore gestures and buttons (stored) | E2E |
| Object repositioning | Drag/adjust in session; "Place again in AR" from details; "Put it back here" for lost ghosts | E2E |

### Hybrid placement — stored per placement (`Placement`, `RelocalizationData`)
| Stored | Field | Verified |
|---|---|---|
| Geographic coordinates | `geo` (+ geohash), from GPS at placement | E2E + SQLite test |
| Spatial transform | `localTransform` (pivot pose vs anchor, scale, mount) | E2E + SQLite test |
| Anchor information | `anchor` (platform, persistence, native id, session id) | E2E |
| Tracking information | `relocalization.tracking` (`TrackingSnapshot`) + `trackingAtPlacement` | E2E |
| Surface classification | `surface` | E2E |
| Relocalization metadata | `references` (asset, physical width, object-in-reference pose, quality), hint photo, user hint, world map (iOS) | E2E + SQLite test |
| Placement confidence | `ConfidenceModel` (tracking, hit kind, reference quality) | Unit + E2E (≥ 0.75 on a plane with a reference) |
GPS and AR stay separate: no conversion between them anywhere (Phase 1 rule kept).

### Persistent rediscovery — `ArSessionCoordinator`, `ReferencePatch`
| Requirement | Implementation | Verified |
|---|---|---|
| AR session relocalization | Same native session through pause/resume and a 2-minute absence; locks dropped the moment the session changes | Unit |
| Local visual reference images | Surface patch rectified from the camera image (perspective removed, known size), checked by shared heuristics and by the platform; recognised later as an ARCore Augmented Image / ARKit reference image; object = sighting ∘ objectInReference | Unit (rectification vs ground truth; recovery in an arbitrary new world frame) + E2E (real capture, new session, recognised → exact pose) |
| Saved environmental reference data where supported | ARKit `ARWorldMap` saved with the placement and restored as `initialWorldMap` (iOS). ARCore has no offline map; it says so | Unit (coordinator restore path) · ⚠ device (iOS) |
| User-assisted repositioning | "Needs your help" list → hint photo + text hint + GPS direction → "Put it back here"; editable hint; "Remember this spot" adds a reference on a detailed surface nearby | E2E |
| Geographic discovery fallback | Nearby placements by geohash + distance; shown as approximate direction/distance | E2E + Phase 1 tests |
| Never assume anchors survive restarts | Session-only anchors from another session are never used (`effectiveStatus`, resolver) | Unit + E2E |
| Indicate uncertainty, ask instead of mis-placing | Unlocked ghosts are never drawn; search times out into "needs help" after 20 s of good tracking; lost tracking → "needs help" | Unit + E2E ("nothing is drawn at a guessed position") |

### Object interaction — `ArScreen` selected panel
| Tap | Select | Move | Rotate | Resize | Hide | Show | Inspect | Edit | Delete |
|---|---|---|---|---|---|---|---|---|---|
| ray pick (unit + E2E) | halo / rim light + panel (E2E) | drag (E2E) | twist / buttons (E2E) | pinch / buttons (E2E) | stored, not drawn (E2E) | "Hidden here" → Show (E2E) | panel facts + Details screen (E2E) | opens the studio | Remove from spot / Delete permanently with confirmation (E2E) |

### Deliverable: "Real AR placement and manipulation tested on supported physical devices"
**⚠ Not met in this environment.** No phone is connected and the drive has 5.3 GB free (the emulator needs 7.4 GB). Everything above the native layer is tested; the ARCore renderer and session code, and all iOS code, compile but have not run. See "How to test on a device".

---

## 1. Completed features
Everything in the audit, plus: AR settings (show surfaces, show tracking points); AR placement section on the detail screen ("Place in AR", "Find in AR"); Explore's "Open AR camera"; schema v3 migration; moving an object by GPS or removing its location now also deletes its AR reference files.

## 2. New files
- **shared/commonMain:** `domain/spatial/SpatialMath.kt`, `domain/spatial/ar/{ArEngine,ArLogic,ArSessionCoordinator}.kt`, `domain/repository/SpatialPlacements.kt`, `data/repository/SqlSpatialPlacementService.kt`, `sqldelight/.../2.sqm`, `databases/3.db`
- **shared/androidMain:** `platform/ar/{ArCoreEngine,ArCoreRenderer}.kt`
- **shared/iosMain:** `platform/ar/ArKitEngine.kt`
- **sharedUi:** `feature/ar/{ArScreen,ArViewModel,ArViewport}.kt`, `androidMain/.../ArViewport.android.kt`, `iosMain/.../ArViewport.ios.kt`
- **Tests:** `shared/commonTest/.../{ArSpatialTest,ArCoordinatorTest}.kt`, `shared/androidHostTest/.../SpatialPlacementServiceTest.kt`, `androidApp/test/.../ArFlowTest.kt`
- **Docs:** `PHASE3_PLAN.md`, this report, screenshots `26_`–`30_`

## 3. Modified files
`Spatial.kt` (mount style, visual references, tracking snapshot, locked/hidden, `effectiveStatus`), `HybridPositioning.kt` (resolver passes engine "needs help" through with GPS distance), `Placement.sq`, `Mappers.kt`, `SqlPlacementRepository.kt` (`get`), `Repositories.kt`, `SqlGhostComposer.kt` (spatial file clean-up), `SharedModule.kt`, `AndroidPlatformModule.kt`, `IosPlatformModule.kt`, `AppSettings.kt`, `Routes.kt`, `AppShell.kt`, `UiModule.kt`, `ExploreScreen.kt`, `ObjectDetailScreen.kt`, `SettingsScreen.kt`, `Presentation.kt`, test `TestSupport.kt`, `HybridPositioningTest.kt`, `gradle.properties` (0.3.0 / 3), `ARCHITECTURE.md`, `README.md`.

## 4. Dependencies added
**None.** ARCore 1.57.0 was already a dependency (capability check since Phase 1). Rendering uses Android's OpenGL ES 3 and iOS ARKit/SceneKit.

## 5. Tests performed
| Suite | Count | Phase 3 coverage |
|---|---|---|
| `shared` (common logic + JVM SQLite) | **130** (31 new) | quaternion/pose/matrix maths; ray ↔ projection; placement orientations (upright, wall, flat), edits; **rectification of a ray-traced oblique view matches the real surface** (both row orders); plain/partial patches rejected; **an object recovered exactly from a sighting in an arbitrary new world frame**; picking of cards and 3D objects; mesh normals (smooth spheres, flat cubes, no degenerate normals); confidence; coordinator: lock → exact, new session forgets locks, reference sighting → exact pose with the user's scale, partial-tracking sightings ignored, 20 s search timeout → needs help, missing file → needs help, lost anchor → needs help, ARKit world-map restore; placement service on real SQLite (both layers stored, files attached, replace/move/delete clean up files, lock/hide/hint/clear); **v2 → v3 migration of a real Phase 2 database** |
| `sharedUi` | **10** | unchanged |
| `androidApp` Robolectric, real renderer | **12** (3 new) | `ArFlowTest`: place from the detail screen (preview, real 2D card texture, real surface capture → 360 px PNG reference + hint photo, GPS + anchor + transform + tracking + confidence stored) → rotate (button) → resize (pinch) → move (drag, re-anchored) → lock (gestures refused) → hide/show → **new session: reference installed, recognised, ghost drawn at sighting ∘ objectInReference, selectable by tapping it**; plain surface → session-only → hint → new session → "needs help", nothing drawn → "Put it back here" → tap-to-place; remove from spot keeps GPS; delete from AR. Screenshots `26_`–`30_` |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification; iOS Kotlin compile (`iosArm64`, `iosSimulatorArm64`) for `shared` and `sharedUi` including the ARKit engine |

**Total: 152 automated tests, 0 failures.**

## 6. Build status
`./gradlew clean build` then `./gradlew build` (after updating two Phase 1 tests that expected "schema v2" in Diagnostics): **BUILD SUCCESSFUL**.
- `androidApp-debug.apk` and `androidApp-release-unsigned.apk` (R8) built.
- Merged release manifest permissions: location, camera, microphone and one AndroidX-internal permission. **Still no `INTERNET`**: Ghost Notes itself sends nothing anywhere. (Installing/updating Google Play Services for AR is done by the Play Store, only when the user agrees.)
- iOS framework link tasks are skipped (they need macOS). No iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase:
1. **Degenerate triangles had no normal** (capsule poles rendered black). Found by the mesh test.
2. **"Place here" could be pressed before the ghost could be drawn.** Now enabled only when its AR texture is ready.
3. **The hidden texture renderer was visible to screen readers.** Semantics cleared.
4. **Race after a new AR session:** relocalization could be prepared before the coordinator saw the new session, wiping the recognition targets. `prepare()` now syncs the session first.
5. **The selection panel stayed open for a ghost that was no longer located** (after a new session). Only located ghosts can be selected now.
6. **Rectification ran on the UI thread** (~130k projected samples per try). Moved to a background dispatcher.
7. The hint editor was a dialog over the camera; it is now inline so the view stays visible.
8. A compass direction was shown for ghosts 0 m away; directions now appear from 2 m.
9. On iOS the "Show tracking points" setting had no effect; it now turns on ARKit's feature-point display.

## 8. Remaining limitations (honest list)
- ⚠ **Not run on a physical device or emulator** (Android or iOS). Shaders, ARCore calls and SceneKit code are compiled, not executed. First device run may reveal issues (e.g. a shader typo) that a JVM cannot catch.
- ⚠ **iOS** is compiled only (no Mac): ARKit engine, world maps and reference images untested.
- **Recognition needs a textured surface.** Blank walls and plain floors cannot be recognised later; the app says so, keeps a hint photo, and offers "Remember this spot" on a detailed surface nearby or manual re-placement.
- **ARCore has no offline map persistence**; Android relocalizes from reference images only. Cloud Anchors are deliberately not used (no cloud).
- **No occlusion** (real objects hiding ghosts) yet: Phase 10 ("visual occlusion where supported"). Depth is used for hit testing.
- **Spatial labels, radar, discovery indicators, floating animations** are Phase 4.
- Feature-point hits (no surface) are allowed but get lower confidence and no reference image.

## 9. Next phase readiness
Ready for **Phase 4 (AR exploration experience)**: `ArSessionCoordinator.locks`/`liveStatus` give the exact/approximate/needs-help state per ghost; `ScenePicker.screenPosition` projects ghosts for spatial labels; GPS bearing/distance are in `NearbyGhost` for the radar; the renderer already supports per-node opacity, glow and selection.

## How to test on a device
1. Free ~3 GB and create an ARCore-capable emulator image, or connect an ARCore-certified phone with USB debugging.
2. `./gradlew :androidApp:assembleDebug` and `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
3. Create a text note, open it, tap **Place in AR**. Allow camera and location. Move the phone slowly until the grid appears, then **Place here** (or tap a spot).
4. Select it: **Adjust** → drag, twist, pinch, Turn, Raise, Closer/Farther, Face me, Lie flat. **Lock**, **Hide** (then **Show** from the list), **Hint**, **Remember this spot**.
5. Leave the app for more than 2 minutes (or force-stop it), come back to the same spot and open the AR camera: it should be "Searching" and then lock onto the surface. On a plain surface it should ask for help instead.
6. Check logcat (`ArCoreEngine`, `ArCoreRenderer`, `ArCoordinator`, `ArScreen` tags) for shader or session errors.
