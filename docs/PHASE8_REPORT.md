# Phase 8 Report — Ghost Trails and Advanced Creative Tools

**Date:** 2026-11-30 · **Version:** 0.8.0 (8) · **Database schema:** v7 · **Status:** implemented and tested on the JVM
(real SQLite, real files, Robolectric driving the real app with Android's real renderer). Like every phase so far it
has **not been run on a physical device** (no phone or usable emulator here), and the iOS code is compiled, not run (no Mac).

Plan: [`PHASE8_PLAN.md`](PHASE8_PLAN.md). Architecture: [`ARCHITECTURE.md` → Ghost trails and advanced creative tools](ARCHITECTURE.md#ghost-trails-and-advanced-creative-tools-phase-8).
Screenshots `80_`–`85_` in `androidApp/build/screenshots/` (copied to `docs/screenshots/`).

---

## Requirement-by-requirement audit

"E2E" = `Phase8FlowTest` (Robolectric, the real app, scripted GPS/microphone/file picker only). "JVM" = `Phase8DataTest`
(real SQLite, files). "Unit" = `Phase8Test` (shared logic).

### Ghost Trails
| Requirement | Implementation | Verified |
|---|---|---|
| Create trail | Create → Ghost trail / Treasure hunt; Explore and Library → Trails & hunts | E2E |
| Trail title | Editor; validated (1–100 chars) | Unit + E2E |
| Description | Editor (≤ 2 000 chars) | Unit |
| Cover artwork | Generated artwork (4 motifs × 4 palettes, shuffle), a photo (library or camera, stored as media owned by the trail), or a ghost | JVM (owned file, replaced cover deleted, sweep keeps it) + screenshot |
| Multiple locations | Each stop: a ghost (follows its GPS position), a saved place, or a point (my position or coordinates) | JVM (ghost and place positions used live) + E2E (points) |
| Ordered stops | Positions; ▲/▼ reorder; delete renumbers; "In order" setting | JVM |
| Clues | Per stop; hidden until the previous stop is found (hunts / setting) | Unit + E2E (next clue hidden) |
| Instructions | Per stop | Unit |
| Completion tracking | `trail_run` + `trail_checkin` (arrived, found, method, distance, hints, wrong answers); finishing the last stop finishes the run | JVM + E2E |
| Progress indicators | Progress bar and "n of m found · time" on the play screen and the list; stop rows (found / reached / to find / locked); schematic map | Unit + E2E |
| Replay | "Play again" starts a new run; best time, completions, history (delete entries) | Unit (stats) + JVM + E2E |
| Trail editing | Title, kind, cover, settings, reward, stops (add, edit, reorder, delete), duplicate, delete | JVM + E2E |

### Personal treasure hunts
| Requirement | Implementation | Verified |
|---|---|---|
| Hidden clues | Hunt default: a clue appears only once the previous stop is found; stop names and locations stay secret | Unit + E2E |
| Location-based unlocking | GPS within radius + ½ GPS error (≤ 25 m); fixes worse than 100 m ignored; manual "I'm here" off for hunts | Unit + JVM + E2E (moving GPS) |
| Ordered discoveries | Only the current stop can be reached, even standing at a later one | JVM |
| Visual hints | Hint text, a picture (owned by the trail) and/or a hint ghost; optionally available after N minutes; use counted | Unit (timing) + JVM + E2E |
| Custom challenges | Riddle (answers stored only as salted SHA-256 fingerprints; forgiving normalisation; help after two wrong answers), task to confirm, find the ghost in the AR camera | Unit + JVM + E2E (wrong then right) |
| Final rewards | Reward title, message and a prize ghost (can be Hidden, so only the reward reveals it) | JVM + E2E |
| Completion animations | Rings of light and sparks for each stop found, a bigger one with the reward at the end (still glow with Reduce motion) | E2E (screenshot `82_`) |

### Advanced drawing
| Requirement | Implementation | Verified |
|---|---|---|
| More brushes | Watercolour, charcoal, crayon, dotted, ribbon, sparkle (deterministic stamp engine) | Unit + E2E |
| Advanced layers | 12 blend modes, lock, clip to layer below, layer effects, merge down, flatten | E2E (blend, lock refuses drawing) |
| Selection tools | Rectangle, lasso, select all; move / scale / rotate / flip, duplicate, delete, fill, copy to new layer | Unit (geometry) + E2E (move + duplicate saved as lifts) |
| Image manipulation | Crop, flips, brightness/contrast/saturation/hue, 7 filters, move/resize/rotate placed images | — (renders through the same colour-matrix path as photos) |
| Canvas effects | Blur, glow, shadow, grain, pixelate, posterize, vignette, tint, mono, sepia, invert — per layer and on the whole canvas | Unit + E2E (glow, finished render shown) |
| Custom brushes | Brush designer with live preview; library (`custom_brush`); a stroke copies its brush | JVM + E2E |
| More export options | PNG, JPEG, WebP, SVG; 25–200 %; transparent background; one layer | E2E (WebP "RIFF", SVG with blend mode and embedded layers) |

### Advanced audio
| Requirement | Implementation | Verified |
|---|---|---|
| Multiple recordings | Up to 24 clips per audio ghost, played in order | JVM + E2E |
| Audio editing | Non-destructive: trim, split at playhead, cut out ranges (restorable), clip volume, fade in/out, duplicate, reorder | Unit + JVM (invalid edits refused) + E2E |
| Waveforms | Whole-timeline waveform with clip boundaries and markers; per-clip trim waveform with cuts; waveforms in Sounds, library, AR | Unit (overview) + screenshot |
| Playback speed | 0.5×–2× saved with the ghost; MediaPlayer `PlaybackParams` / AVAudioPlayer `rate` | E2E (player at 1.5×) |
| Looping | Saved with the ghost; the program restarts | Unit (program) |
| Audio organisation | Clip names and kinds, markers, Sounds screen (search, voice/ambient filter, sort) | E2E |
| Optional ambient sound recording | Ambient mode: Android unprocessed (else camcorder) source, stereo 48 kHz 192 kbps; iOS measurement mode; 30 min | E2E (mode passed to the recorder, clip kind) |

### 3D object studio
| Requirement | Implementation | Verified |
|---|---|---|
| 3D asset importing | glTF 2.0 (.glb, .gltf with embedded data) and OBJ, parsed in shared Kotlin; system file picker | Unit (real binary layouts, errors) + JVM + E2E |
| Object preview | Lit software renderer; imported models drawn as coloured vertices | E2E (screenshot `85_`) |
| Rotation | Drag, turn/tilt sliders, spin; orientation fix (quarter turns) | Unit (posing) + E2E |
| Scaling | Width/height/depth and real-world size | — (Phase 2 controls) |
| Material customization | Model colours on/off, tint strength and colour, 5 materials, opacity, wireframe | Unit (shading) |
| Lighting previews | 5 presets, key light direction and height, ground shadow follows the light | E2E |
| Model positioning | Rests on its base / centre on the surface; raise or lower (cm) | Unit + E2E |
| Local asset management | 3D model library: import, preview, facts, usage, rename, export, delete (refused while used) | JVM + E2E |

### Deliverable: "A rich creative and location-based exploration environment"
Built and usable end to end on the JVM. Not yet seen on a phone (see limitations).

---

## 1. Completed features
Everything in the audit, plus: trail list with "In progress" and best times; Explore and Library shortcuts (Trails, Sounds,
3D models); a schematic, tile-free trail map (revealed and found stops, you, GPS error); "Guide me" to revealed stops;
play history with deletion; trail duplication (files copied); prize ghosts may be Hidden ghosts; the detail page plays
the edited audio timeline (markers jump), exports every recording, and exports an imported 3D ghost as its original
file; Diagnostics counts trails, runs, brushes and models; AR draws imported models with their colours and completes
"find it in AR" stops when a ghost is found exactly.

## 2. New files
- **shared/commonMain:** `domain/trails/{Trails, TrailEngine, TrailPlayService}.kt`; `domain/creative/{BrushEngine, PixelEffects, AudioPrograms}.kt`;
  `domain/model3d/{ModelImport, ModelBaker, ModelAssets}.kt`; `platform/ProgramPlayer.kt`;
  `data/repository/{SqlTrailRepository, SqlCustomBrushRepository, SqlModelAssetRepository}.kt`; SQL `Trails.sq`, `CustomBrush.sq`,
  `ModelAsset.sq`, `6.sqm`; schema snapshot `databases/7.db`
- **sharedUi:** `feature/trails/{TrailsScreen, TrailEditorScreen, StopEditorScreen, TrailPlayScreen, TrailPickers, TrailVisuals}.kt`,
  `feature/sounds/SoundsScreen.kt`, `feature/models/ModelLibraryScreen.kt`, `media/ModelLoader.kt`, `render/DrawingSvg.kt`
- **Tests:** `shared/commonTest/.../Phase8Test.kt`, `shared/androidHostTest/.../Phase8DataTest.kt`, `androidApp/test/.../Phase8FlowTest.kt`
- **Docs:** `PHASE8_PLAN.md`, this report; screenshots `docs/screenshots/80_`–`85_`

## 3. Modified files
`Content.kt` (layer blend/lock/clip/effects, canvas effects, new brushes and `CustomBrush`, image edits, `Lift`/`ClearRegion`/`FillRegion`,
`AudioClip`/markers/speed/loop, `Model3D` studio fields), `ObjectRows.kt` (audio validation), `MediaAsset.sq` (`owner_ref`; the sweep keeps
owned files), `CreativeServices.kt` (`RecordingMode`, `setSpeed`/`setVolume`, `FilePicker`), `ArEngine.kt`/`ArLogic.kt` (per-corner colours),
`VisitTracker.kt` (fix listeners), `SharedModule.kt`, `SqlDatabaseInfo.kt`; Android: `AndroidAudio.kt` (ambient source, speed, volume),
`AndroidMediaServices.kt` (Open document), `ArCoreRenderer.kt` (vertex-colour attribute), `AndroidPlatformModule.kt`; iOS: `IosAudio.kt`
(measurement mode, rate, volume), `IosMediaServices.kt` (document picker), `ArKitEngine.kt` (colour source), `IosPlatformModule.kt`;
UI: `DrawingRender.kt` (rewritten: stamps, selections, image colour matrix, compositing with blend/clip/effects), canvas studio
(`CanvasStudioViewModel/Screen/View`), `AudioStudio.kt` (rewritten), `ModelStudio.kt` and `ModelRender.kt` (rewritten), `AudioRender.kt`,
`ImageCodec` (+WebP, pixels → bitmap), `ObjectDetailScreen.kt`, `ArViewModel.kt`/`ArScreen.kt`, `LibraryScreen.kt`, `CreateScreen.kt`,
`ExploreScreen.kt`, `StudioRegistry.kt`, `GhostIcons.kt` (+14 icons), `Routes.kt`, `AppShell.kt`, `UiModule.kt`; tests `TestSupport.kt`
(file picker, a player whose clock runs), `StudioFlowsTest`, `ScreenshotTest`, `AppSmokeTest`, `RepositoryTest`, `Phase7DataTest`,
`SpatialPlacementServiceTest` (schema v7); `gradle.properties` (0.8.0 / 8); `ARCHITECTURE.md`, `README.md`.

## 4. Dependencies added
**None.** glTF/OBJ parsing uses kotlinx-serialization's JSON tree (already a dependency); images use the platform codecs; audio uses
MediaPlayer `PlaybackParams` / AVAudioPlayer `rate`; the file picker uses `ACTION_OPEN_DOCUMENT` / `UIDocumentPickerViewController`
(no new permissions).

## 5. Tests performed
| Suite | Count | Phase 8 coverage |
|---|---|---|
| `shared` (common logic + JVM SQLite) | **265** (27 new) | `Phase8Test` (19): hunt clue/location secrecy, free order, unlock radius + GPS error + bad fixes, hint timing, completion/time/stats/replays, warmth and trend, play issues and validation, riddle hashing and normalisation; stamp brushes (determinism, spacing, scatter, taper, cap), hue shift, selection geometry; every pixel effect; audio edit lists (merged cuts, segments, program/clip time), fades, split, cut, validation, Phase 2 compatibility; GLB (node TRS, vertex colours, texture sampling, normalisation), embedded glTF, OBJ (quads, negative indices, materials), 8 refusal cases, posing/pivot/lift/tint/AR mesh. `Phase8DataTest` (8): owned files (sweep keeps them, replaced and deleted ones removed, foreign picture refused), stop reorder/delete, duplicate copies files, runs/arrivals/completion/abandon/replay, **the play service with real places and ghost placements** (GPS arrival, ordered lock, wrong/right riddle, task, AR find, completion event), brush library, multi-clip audio save/duplicate/refusals, model library (import, broken file stores nothing, usage incl. trash, delete refused then allowed), password-protected 3D ghost guard, **migration of a v6 database with data** |
| `sharedUi` | **13** | unchanged |
| `androidApp` Robolectric | **33** (4 new) | `Phase8FlowTest`: a treasure hunt built in the UI and played with a moving GPS (warm, arrival, wrong then right answer, hint, reward screen, replay); drawing (selection move + duplicate, sparkle and custom brushes, multiply blend, glow shown in the finished render, lock refuses drawing, WebP "RIFF" and SVG exports, all stored in the document); audio (voice + ambient clips, cut, 1.5× played on the detail page by the real edit-list player, Sounds filter); 3D (GLB imported through the file picker, used by a ghost, lighting/orientation/pivot saved, rendered, exported byte-identical, deletion refused) |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification v1→v7; iOS Kotlin compile (`iosArm64`, `iosSimulatorArm64`) for `shared` and `sharedUi` |

**Total: 311 automated tests, 0 failures** in the final `./gradlew build` (**BUILD SUCCESSFUL**). Screenshots `80_`–`85_` reviewed.

## 6. Build status
`./gradlew build`: **BUILD SUCCESSFUL**. Debug APK and unsigned release APK (R8) built. iOS framework linking is skipped
(needs macOS); no iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase:
1. **Race in the drawing studio:** tapping Deselect while "Duplicate selection" was still lifting pixels re-armed the move tool, so
   the next brush stroke moved the selection instead of painting. The lift is now dropped if the selection, layer or document
   changed meanwhile.
2. The celebration overlay let the page show through its text, and its Continue button could swallow a tap meant for the page.
   It is now modal (a tap anywhere closes it) and its words sit on a solid card.
3. The clip list squeezed clip names behind five action buttons on a phone; the actions now show under the selected clip.
4. Splitting a clip at a point inside a cut was refused; it is now allowed (the cut is shared between the two parts).
5. Four older tests pinned schema v6, the table list or the "Record again" label; updated.

## 8. Remaining limitations (honest list)
- ⚠ **No physical-device run** (Android or iOS). Real GPS unlocking outdoors, the ambient microphone source, playback speed and
  volume on real players, the system file pickers, and the AR vertex-colour shader / SceneKit colour source are platform code that ran
  only through fakes (or not at all, for GL/SceneKit). iOS is compiled only.
- **Trails see location only while the app is open** on a location screen (play screen, Explore, Map, Guide, AR). No background
  location or geofencing, by design (no background-location permission). Stated on the play screen.
- **Audio edits are not baked into a new file.** Playback switches files and windows between segments, so a short gap can be heard at a
  boundary between clips or around a cut. Export gives each original recording (edits are not applied to exported files).
- **3D:** textures become a colour per triangle corner (fine texture detail is not reproduced in the preview or AR); no animations, skins
  or morph targets; Draco/meshopt-compressed glTF and .gltf files with external .bin/texture files are refused with a message; OBJ
  materials (.mtl) are a separate file and are approximated; ≤ 150 000 triangles / 25 MB. The preview light is for previewing; AR uses the
  measured real light. A library model is not encrypted when a ghost using it is password-protected (the file is shared by ghosts);
  deleting a model is refused while any password-protected 3D ghost exists.
- **Drawing:** while a document uses blend modes, clipping or effects, the canvas shows its finished render made a moment after each
  change; the stroke being drawn is previewed without them. SVG keeps pen/marker/highlighter/neon strokes and shapes as vectors; other
  layers are embedded as pictures, and canvas-wide effects are only in raster exports. Image manipulation (crop, flips, colour, filters)
  is implemented in the shared renderer but is not driven by an end-to-end test.
- Phase 9 (app lock, biometrics, backup) is not started.

## 9. Next phase readiness
Ready for **Phase 9 (Security, backup and offline reliability)**: backup/export must include the new tables and the files owned by
trails and the model library (`media_asset.owner_ref`); protected collections can reuse the Phase 7 vault.

## How to test on a device
1. `./gradlew :androidApp:assembleDebug`, then `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. **Treasure hunt:** Create → Treasure hunt → title → Add stop (A point → "Use my current position", or a ghost or place) with a riddle;
   add a second stop about 100 m away with a hint → Play → Start. Walk: warmer/colder, then the riddle; use the hint; reach the last stop
   for the reward. "Play again" replays; Edit → Play history.
3. **Trail:** Create → Ghost trail; stops show distance, the schematic map and "Guide me".
4. **Drawing:** Select/Lasso → Move / scale (drag, pinch), duplicate, copy to layer; Brush → Watercolour, Sparkle, New brush…; Layers →
   blend modes, lock, clip, merge; Effects; Image → tap an imported image; Export → PNG/JPEG/WebP/SVG.
5. **Audio:** record voice, then "Ambient sound" and record another clip; Edit → split, cut, fades; Playback → speed, loop, markers.
   Library → Sounds.
6. **3D:** Create → 3D model library → Import 3D file (a .glb) → New 3D object → Light, Position → Save → Place in AR.
7. Logcat tags: `Trails`, `TrailPlay`, `Models`, `ProgramPlayer`, `AudioRecorder`.
