# Phase 3 Plan — AR Engine and Spatial Placement

## Layers (native code is kept thin; the logic is shared and unit-tested)

| Layer | Where | Responsibility |
|---|---|---|
| `ArEngine` (interface) | `shared/commonMain/domain/spatial/ar` | The native AR contract: session lifecycle, frame info (tracking, planes, light, depth), hit tests, anchors, a per-frame camera snapshot, drawing a scene of nodes, reference-image capture and recognition, local spatial maps |
| `ArCoreEngine` + GLES 3 renderer | `shared/androidMain/platform/ar` | ARCore `Session`, camera background, planes, feature points, reticle, textured cards, lit 3D meshes, blob shadows, selection glow, Augmented Images for relocalization |
| `ArKitEngine` | `shared/iosMain/platform/ar` | ARKit + SceneKit (`ARSCNView`), raycasts, `ARAnchor`, `ARReferenceImage` detection, `ARWorldMap` save/restore |
| `ArSessionCoordinator` | `shared/commonMain` | Implements `SpatialTrackingEngine`. Keeps the live locks of this session, chooses reference targets for nearby placements, turns recognised references into anchors, times out searches, scores confidence |
| Pure maths | `shared/commonMain` | Quaternion/pose/matrix maths, ray picking, reference-patch rectification, relocalization transforms, initial orientation, mesh normals, physical sizes |
| `SpatialPlacementService` | `shared/commonMain/data` | Saves AR placements with their reference images and hint photo atomically; lock, hide, clear; cleans replaced media |
| `ArViewModel` + `ArScreen` | `sharedUi/commonMain/feature/ar` | Camera-first screen: permissions, install, tracking HUD, placement preview and confirmation, gestures, inspect/edit/delete, relocalization status, user-assisted repositioning |
| `ArViewport` (expect/actual) | `sharedUi` android/ios | Hosts the `GLSurfaceView` / `ARSCNView` |

## Relocalization strategy (offline only, no Cloud Anchors)
1. **Same session:** native anchors stay valid while the session lives (including pause/resume and short trips to other screens; the session is closed 2 minutes after the AR screen is left).
2. **Visual reference images:** at placement the surface around the object is captured from the camera background, rectified to a fronto-parallel patch of known physical size, and validated by the platform (ARCore `AugmentedImageDatabase.addImage`, ARKit `ARReferenceImage.validate`). The object's pose relative to the patch is stored. Later sessions load the patches of nearby placements as recognition targets; a sighting gives the object's pose exactly.
3. **ARKit world maps:** on iOS the `ARWorldMap` is saved locally and used as `initialWorldMap`; restored anchors become locks.
4. **User-assisted repositioning:** a hint photo of the view at placement time and an optional text hint; "Place it again here".
5. **Geographic fallback:** distance and direction only, never a guessed camera-space position.

## Schema
v2 → v3 (`2.sqm`): `placement.locked`, `placement.ar_hidden`. `RelocalizationData` gains `references`, `hintPhotoAssetId`, `tracking` (JSON, backward compatible).

## Risks
- No ARCore device or emulator is available on this machine (no USB device; 5.3 GB free, the emulator needs 7.4 GB). The GL renderer and ARCore calls compile but cannot be run here. Everything above the native layer is tested with a fake engine.
- iOS can only be compiled (no Mac).
