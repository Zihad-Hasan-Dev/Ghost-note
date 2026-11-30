# Phase 4 Plan — AR Exploration Experience

Starting point: Phase 3 (v0.3.0). The AR screen places, edits and relocalizes ghosts, but discovery
scans every placement (`observeAll`), there are no spatial labels, radar, discovery indicators or
animations, and the bottom panel covers much of the camera.

## Discovery pipeline (the spec's 6 steps)
| Step | Implementation |
|---|---|
| 1. Geographic indexing | `DiscoveryEngine.nearby` (geohash cells → haversine) around the GPS fix, instead of scanning all placements. Session locks stay included without GPS. |
| 2. Visibility conditions | `VisibilityRules` (shared): trashed, archived, hidden in AR by the user, type filtered by AR settings, outside the discovery radius. Filtered ghosts are counted, never drawn. |
| 3. Spatial relocalization | `ArSessionCoordinator.prepare` for the visible ones within AR range (60 m). |
| 4. Exact when reliable | `ExplorationModel.presence`: exact only with a lock, NORMAL camera + anchor tracking and confidence ≥ 0.5. Otherwise not drawn in 3D. |
| 5. Approximate indicators | GPS bearing − compass heading → radar blip with an uncertainty arc, and a screen-edge/horizon indicator marked "approx.". New `HeadingProvider` (Android rotation-vector sensor + declination, iOS CoreMotion true-north frame). |
| 6. Manual recovery | Tapping an approximate/needs-help indicator opens the existing "Put it back here" flow. |

## New shared code (testable)
- `domain/spatial/Compass.kt`: camera heading from a device→ENU rotation matrix, circular smoothing, relative bearings, angular uncertainty.
- `domain/spatial/ar/Exploration.kt`: visibility rules, presence, per-frame overlay (labels, edge indicators, radar blips) from camera + anchors + heading.
- `domain/spatial/ar/ArMotion.kt`: hover, selection emphasis, appear animation, waveform bars, light-directed shadows; used by both renderers.

## Native changes
- `ArEngine`: camera controls (torch, focus), `resetTracking()`, `captureView()` (JPEG with ghosts). ARCore (`Config.FlashMode`, `FocusMode`), ARKit (AVCaptureDevice torch, `ARSCNView.snapshot`).
- Renderers: hover, appear and selection animations, photo frames (lit slab), drawing canvases (backing panel), animated audio waveform bars, light-directed shadows, animation off with reduce motion.

## UI
- Camera-first AR screen: compact top bar (tracking, camera controls, AR settings), floating spatial labels, edge indicators, radar, collapsible nearby tray, animated preview card (audio playback), "Found …" discovery toast, landscape layout.
- AR settings sheet + Settings screen: labels, radar, approximate indicators, animations, type filters.
- Explore: compass radar of nearby ghosts and "Find in AR" per ghost; the Phase 4 notice is removed.

## Risks
- Native renderer and compass code cannot run here (no device): compiled only, shared maths unit-tested.
- Compass accuracy is ±10–40°; indicators always show the uncertainty and say "approx.".

## Tests
Shared unit tests for all new maths/rules; settings codec; Robolectric E2E (`ArExploreFlowTest`) for labels, radar, preview + audio, filters, approximate indicators + recovery, camera controls, capture, found toast; existing AR tests updated for the new layout.
