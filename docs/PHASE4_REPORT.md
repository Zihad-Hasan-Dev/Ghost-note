# Phase 4 Report — AR Exploration Experience

**Date:** 2026-11-30 · **Version:** 0.4.0 (4) · **Database schema:** v3 (unchanged) · **Status:** implemented and tested on the JVM; **not yet run on a physical AR device** (see ⚠).

Plan: [`PHASE4_PLAN.md`](PHASE4_PLAN.md). Architecture: [`ARCHITECTURE.md` → AR exploration experience](ARCHITECTURE.md#ar-exploration-experience-phase-4). Screenshots `31_`–`37_` in [`screenshots/`](screenshots/).

---

## Requirement-by-requirement audit

"E2E" = Robolectric tests driving the real AR screen, view models, shared exploration model, SQLite and media files (`ArExploreFlowTest`, plus the Phase 3 `ArFlowTest`, which still passes). Only hardware is scripted: AR device (`FakeArEngine`), GPS, compass. "Unit" = shared tests. "⚠ device" = native rendering/sensor code written and compiled, not executed (no ARCore phone or Mac here).

### Main AR experience
| Requirement | Implementation | Verified |
|---|---|---|
| Polished camera-first interface | Camera fills the screen; compact top bar; folded "nearby" tray (status pills + two buttons); radar bottom-left; panels only when needed; landscape: radar left, panel right, centre clear | E2E (portrait + landscape bounds), screenshots 31, 37 |
| Live camera | Phase 3 ARCore/ARKit camera | ⚠ device |
| Floating digital objects | Cards and canvases standing up or floating hover 6 mm (per-ghost phase, 4.8 s); shadow stays on the surface; things flat on tables / on walls stay still | Unit (`ArMotion`) + E2E (`NodeMotion.HOVER` on the drawn node) · ⚠ device (drawing) |
| Spatial labels | Title + type icon + distance above each exactly located ghost, scaled and faded with distance, kept on screen, hidden under panels; tap opens the ghost | Unit (projection, culling) + E2E |
| Object discovery indicators | "Found “…”" toast when a saved ghost is recognised; appear animation; edge arrows for ghosts off screen/behind; horizon markers and arrows for approximate ones; "… is within ~8 m. Look around." | Unit + E2E (toast, arrows, markers) |
| Nearby object radar | `GhostRadar` in AR (directions from tracking for exact ghosts, compass for the rest, uncertainty arcs, dashed rings when the direction is unknown) and on Explore | Unit (`RadarMath`, blips) + E2E (radar contents) |
| Distance indicators | Labels ("2.0 m"), arrows/markers ("~40 m"), radar range, nearby list | Unit + E2E |
| Object selection | Tap the ghost, its label, its arrow, or the list | E2E |
| Interactive object previews | Opened ghost shows its full content (same renderer as the library), description, Play/Pause for audio, then actions | E2E (preview, playback) |
| Smooth transitions | Panels cross-fade; an opened ghost rises and grows from the bottom; labels/markers fade in; toast slides; renderer appear and selection easing | Unit (easing) + E2E (screens reached) · ⚠ device (GL) |
| Camera controls | Torch (when the camera has one), snapshot (camera + ghosts → JPEG via "Save as"/share), autofocus on/off, restart tracking | E2E (torch on/off reaches the engine, real JPEG exported, restart → new session) · ⚠ device |
| AR settings | In-AR sheet and Settings screen: labels, radar, direction hints, animations, surfaces, tracking points, kinds shown, autofocus, compass state, restart tracking | E2E + unit (settings round-trip) |
| Visibility controls | Per-kind filters ("1 filtered" pill), hide/show per ghost (Phase 3), labels/radar/hints toggles | E2E (audio filtered out of the scene and back) |
| Placement status | Tracking pill; tray pills: here / searching / need help / not placed / hidden / filtered; per-ghost status in list and panel | E2E |

### Object discovery (the six steps)
| Step | Implementation | Verified |
|---|---|---|
| 1. Geographic indexing | `DiscoveryEngine.nearby` (geohash cells) around the fix, replacing Phase 3's scan of every placement; session locks always included | E2E (ghosts found through the index) + Phase 1 index tests |
| 2. Visibility conditions | `VisibilityRules`: trashed, archived, hidden here, kind filtered, out of range (with GPS error) | Unit + E2E |
| 3. Spatial relocalization | Coordinator prepares the visible ghosts within 60 m | E2E (reference installed → recognised) |
| 4. Exact only when tracking is reliable | `PresenceRules`: lock + NORMAL camera and anchor tracking + confidence ≥ 0.5; otherwise not drawn | Unit + E2E |
| 5. Approximate indicators | GPS bearing − compass heading → radar arc + horizon marker/edge arrow with an uncertainty band, always "approx." / "GPS only" / "needs help"; never a label or 3D position | Unit + E2E ("no label, not drawn") |
| 6. Manual recovery | Tapping an approximate marker/arrow/hint opens "Put it back here" / "Place it here" | E2E |

### Immersive interactions
| Requirement | Implementation | Verified |
|---|---|---|
| Floating notes gently animate | Hover (above) | Unit · ⚠ device |
| Selected objects receive visual emphasis | +4 % scale (220 ms ease-out), breathing accent halo / rim light, highlighted label | Unit · E2E (`selected` node) · ⚠ device |
| Notes open with smooth transitions | Preview panel transition | E2E |
| Audio waveform animations | 24 lit 3D bars above the audio card follow the recording, swell around the play head and mark the played part while playing; preview waveform shows progress | Unit (bars) + E2E (`AudioVisual.playing` while playing) · ⚠ device (GL bars) |
| Images as spatial photo frames | Lit frame with 18 mm depth behind the photo | E2E (`PHOTO_FRAME`) · ⚠ device |
| Drawings as floating canvases | Canvas board (6 mm) + soft edge light, hovering when standing | E2E-path (`CANVAS` mapping) · ⚠ device |
| 3D objects: lighting and shadows | Phase 3 HDR lighting; shadows now fall away from the estimated main light and stretch when it is low (ARCore) | Unit (`ShadowGeometry`) · ⚠ device |
| Avoid excessive animation | Millimetre hover, slow pulses, no sweeping radar; one switch (and Reduce motion) freezes all of it | Unit + E2E (`animate=false` reaches the engine) |

### Deliverable: "A polished, usable AR discovery experience"
Built, and usable end to end on the JVM. **⚠ Not yet seen on a real camera feed**: the renderers' new drawing (frames, canvases, bars, animated halos, light-directed shadows), the torch, the snapshot read-back and both compass providers have not run on hardware. See "How to test on a device".

---

## 1. Completed features
Everything in the audit, plus: Explore's hero card with a live compass radar and "Find in AR" per placed ghost (the Phase 4 notice is gone); "Find in AR" focus pulse around the ghost being looked for; AR settings also on the Settings screen.

## 2. New files
- **shared/commonMain:** `domain/spatial/Compass.kt`, `domain/spatial/ar/Exploration.kt`, `domain/spatial/ar/ArMotion.kt`, `platform/HeadingProvider.kt`
- **shared/androidMain:** `platform/AndroidHeadingProvider.kt` · **shared/iosMain:** `platform/IosHeadingProvider.kt`
- **sharedUi:** `feature/ar/ArOverlay.kt`, `ui/common/GhostRadar.kt`
- **Tests:** `shared/commonTest/.../ExplorationTest.kt` (Compass, VisibilityAndPresence, ExplorationOverlay, ArMotion), `androidApp/test/.../ArExploreFlowTest.kt`
- **Docs:** `PHASE4_PLAN.md`, this report

## 3. Modified files
`ArEngine.kt` (card backing, audio visual, node motion/focus, animate option, camera controls, reset, view capture), `ArLogic.kt` (label point, unit box mesh), `ArCoreEngine.kt`, `ArCoreRenderer.kt`, `ArKitEngine.kt`, `AppSettings.kt` (5 AR settings, `formatShort`), `AndroidPlatformModule.kt`, `IosPlatformModule.kt`, `ArViewModel.kt` (discovery pipeline, presence, found events, compass, camera controls, audio, snapshot, filters), `ArScreen.kt` (camera-first layout), `ExploreScreen.kt`, `ExploreViewModel.kt`, `SettingsScreen.kt`, `AppShell.kt`, `GhostIcons.kt`, `UiModule.kt`; tests `TestSupport.kt` (fakes for compass, capability, camera controls), `ArFlowTest.kt` (folded tray), `ArCoordinatorTest.kt` (fake engine); `gradle.properties` (0.4.0 / 4), `ARCHITECTURE.md`, `README.md`.

## 4. Dependencies added
**None.** Compass: Android `SensorManager` + `GeomagneticField` (offline model), iOS CoreMotion. Torch: ARCore `Config.FlashMode` (ARCore 1.57, already used), AVFoundation on iOS.

## 5. Tests performed
| Suite | Count | Phase 4 coverage |
|---|---|---|
| `shared` (common logic + JVM SQLite) | **152** (22 new) | compass heading from rotation matrices (upright at 6 headings, flat fallback, declination), angle wrapping, smoothing across north, direction uncertainty; visibility rules (all 5 reasons, GPS error, locked-here); presence rules (exact only with NORMAL camera + anchor tracking + confidence); prefs from settings incl. Reduce motion; settings round-trip incl. hidden kinds and unknown kinds; short distances; overlay: labels at the projected top of ghosts (anchored and free), label off/culling, unknown anchor shows nothing, edge arrows left/behind-right, approximate ghosts → horizon marker / edge arrow / "close by" and never labels, no-compass fallback, looking straight down; radar mapping and ranges; hover bounds/speed/off switches, appear and selection easing, pulses, waveform bars (shape, played part, movement), light-directed shadows, label points |
| `sharedUi` | **10** | unchanged |
| `androidApp` Robolectric | **16** (4 new) | `ArExploreFlowTest`: three ghosts placed from the AR picker → hover motion, photo frame, audio waveform data, labels with distances, radar contents, tap label → preview → Play (3D waveform playing) → Pause; AR settings: filter audio ("1 filtered", removed from the scene, back), labels off, animations off reaching the engine; torch on/off; snapshot exported as a real JPEG · GPS-only ghost 40 m NE: Explore compass radar, edge arrow on the right when facing north, horizon marker when facing it (no label, not drawn), manual recovery dialog; recognition in a new session → "Found “Bench note”"; restart tracking → new session, searching again · landscape layout (radar left, panel right, label not under the panel) · "Find in AR" from Explore → focused node. The 3 Phase 3 `ArFlowTest` tests pass on the new layout (they caught bug 1) |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification; iOS Kotlin compile (`iosArm64`, `iosSimulatorArm64`) for `shared` and `sharedUi` |

**Total: 178 automated tests, 0 failures.** Screenshots `31_`–`37_` were reviewed; bugs 2, 3, 5–8 below were found that way.

## 6. Build status
`./gradlew build`: **BUILD SUCCESSFUL** (8 min 45 s), then the iOS Kotlin compilations again after a last comment edit in `ArKitEngine.kt`: successful.
- `androidApp-debug.apk` and `androidApp-release-unsigned.apk` (R8) built.
- Merged release manifest permissions unchanged: location, camera, microphone and one AndroidX-internal permission. **Still no `INTERNET`.** The compass needs no permission.
- iOS framework link tasks are skipped (they need macOS). No iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase (all caught by tests or screenshot review):
1. **Floating labels swallowed drags/pinches** that started on them (the Phase 3 drag test failed). Chips now take no pointer input; taps are matched against their bounds, and they keep a screen-reader click action.
2. **Labels were cut off at the screen edges**; they are now shifted to stay on screen.
3. **An edge arrow pointing up overlapped the torch/snapshot buttons**; arrows and markers are kept inside the free band between the top controls and the bottom panel, and labels under a panel are not drawn.
4. **Labels lost their merged accessibility text** once they stopped being `clickable`; merged again.
5. **The horizon uncertainty band pushed its chip off-centre** when wider than the screen; band and chip are laid out separately.
6. The opened-ghost panel covered most of the camera view; actions are one scrollable row and the preview is capped at 180 dp.
7. Tracking pill was squeezed to "Tracking" by the new buttons.
8. Radar blips crowded together for ghosts within 2 m (a 5 m range was added); ghosts within the GPS error now show as a ring of that radius instead of a dot hidden under "you".

## 8. Remaining limitations (honest list)
- ⚠ **No physical-device run** (Android or iOS): GL/SceneKit drawing of the new effects, torch, view snapshot, both compass providers, and the frame-synchronised overlay are compiled, not executed. iOS is compiled only (no Mac).
- **Compass directions are approximate** (typically ±10–40°, worse near metal or magnets). Shown as bands/arcs and labelled; the AR settings sheet shows the current accuracy and how to calibrate. Without a compass, only distances are shown.
- **Looking down at the floor**, the horizon is above the view, so approximate ghosts appear as arrows at the top rather than horizon markers (by design: their direction is still shown).
- **ARKit gives no main-light direction** with its basic light estimate, so iOS contact shadows stay centred under objects (Android uses ARCore's HDR direction).
- **Labels are culled by panels with a simple horizontal band**: in landscape, a label beside the right-hand panel but below its top edge is hidden too.
- Visual occlusion, deeper AR polish and performance tuning remain Phase 10; the map is Phase 5; time/visibility schedules are Phase 7.

## 9. Next phase readiness
Ready for **Phase 5 (personal map and location engine)**: `DiscoveryEngine` + `VisibilityRules` give the filtered nearby set, `ExplorationModel`/`RadarMath` already turn GPS + compass into directions, and "Find in AR" (`ArRoute(focusObjectId)`) is the hand-off from a map marker to AR exploration and relocalization.

## How to test on a device
1. Connect an ARCore phone (or free ~3 GB for an ARCore emulator image). `./gradlew :androidApp:assembleDebug`, then `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. Create a text note, a photo, a drawing and an audio recording. On Explore, check the radar turns as you turn (compass), then **Open AR camera**.
3. Place each one (**Place a ghost here**). Check: notes and canvases hover a few millimetres; the photo has a frame with depth; the drawing has a dark board with a soft edge light; the audio card has small green bars above it.
4. Labels: titles and distances above each ghost, staying on screen. Turn away: arrows at the edges point back. Tap a label: the ghost opens; **Play** an audio ghost and watch its bars move.
5. Top bar: torch (if the phone has one), snapshot (save it and open the JPEG: ghosts included), AR settings (turn off a kind, labels, animations; restart tracking).
6. Walk 20–50 m away from a ghost tagged only by GPS: its marker should sit roughly in its direction on the horizon (hold the phone level), labelled approximate.
7. Leave for more than 2 minutes and come back: "Found “…”" when a saved surface is recognised.
8. Check logcat (`ArCoreRenderer`, `ArCoreEngine`, `ArScreen`) for shader or camera-config errors, especially for the new frame/canvas/waveform drawing.
