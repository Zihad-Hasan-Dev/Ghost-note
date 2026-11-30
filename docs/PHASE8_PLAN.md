# Phase 8 Plan — Ghost Trails and Advanced Creative Tools

Starting point: Phase 7 (v0.7.0, schema v6, 280 tests). Inspected: content model (`Content.kt`), composer and media
store (ownership by `object_id`, startup sweep of unattached files), canvas studio (VM, view, renderer, fill cache),
audio studio and the Android/iOS recorder and player, 3D studio and software renderer, AR meshes (`RenderMesh`,
`ArCoreRenderer` solid shader, `ArKitEngine` SceneKit geometry), guidance (`GuidanceModel`), visit tracker, navigation,
DI, test fakes (`TestSupport.kt`, `MovableGps`).

## Architecture decisions

1. **Trails and treasure hunts are one model** (`domain/trails`): a `GhostTrail` (kind TRAIL or TREASURE_HUNT, cover,
   settings, final reward) with ordered `TrailStop`s. A stop targets a ghost (its GPS position), a saved place or a
   dropped point, and carries a clue, instructions, a visual hint and an optional challenge (riddle with a hashed
   answer, task to confirm, or "find the ghost in AR").
2. **Playing is recorded** as `trail_run` + `trail_checkin` rows, so completion, progress, best times and replays
   are real data. One pure engine (`TrailEngine`) decides each stop's state from the run and the live GPS fix:
   locked / current / at the spot (challenge pending) / found. Unlocking uses the visit tracker's rule (radius + half
   the GPS error, ≤ 25 m; fixes worse than 100 m are ignored). Ordered hunts reveal a clue only after the previous
   stop is found; hunt locations are never shown, only "warmer/colder" distance (optional compass arrow).
3. **Media without a ghost.** Covers, hint images and imported 3D files are owned by a trail or a model asset:
   new column `media_asset.owner_ref` ("trail:<id>", "model:<id>"); the startup sweep keeps owned files.
4. **Advanced drawing stays a vector document.** New ops: `Lift` (move/scale/rotate/duplicate a selection),
   `ClearRegion`, `FillRegion`; image ops gain crop, flips and colour adjustments; layers gain blend modes, lock,
   clipping, effects; the document gains canvas effects. Raster effects (blur, glow, shadow, noise, pixelate,
   posterize, vignette, tint, grayscale, sepia, invert) are pure Kotlin on ARGB pixels (shared, unit-tested).
   Custom brushes are parameter sets for a stamp engine, saved in `custom_brush`, and copied into each stroke so a
   document never depends on the brush library. Export: PNG / JPEG / WebP / SVG, scale, background, one layer.
5. **Advanced audio is a non-destructive edit list.** An audio ghost holds several clips (recordings), each with
   trim, cuts, gain, fades, name and kind (voice / ambient), plus markers, playback speed and looping. A shared
   `ProgramPlayer` plays the edit list on the platform player (new `setSpeed` / `setVolume`). Ambient recording
   uses unprocessed/environment microphone settings (stereo, 48 kHz, 30 min). A Sounds screen organises every clip.
6. **3D object studio.** glTF 2.0 binary (.glb), embedded .gltf and Wavefront .obj are parsed in shared Kotlin
   (nodes, transforms, indexed meshes, materials, base-colour textures). Models are baked to a normalised mesh with
   per-vertex colours (textures sampled per corner), stored once in a local model library (`model_asset`) and
   referenced by any number of ghosts. Preview: software renderer (`drawVertices`, painter's order) with lighting
   presets and a movable light. Positioning: up axis, pivot, rest offset. AR draws the same baked mesh with vertex
   colours (ARCore shader attribute; SceneKit colour source).
7. Schema v7 (`6.sqm`): `media_asset.owner_ref`, tables `ghost_trail`, `trail_stop`, `trail_run`, `trail_checkin`,
   `custom_brush`, `model_asset`. No existing row is rewritten.

## Risks
- No device: GPS unlocking, microphone modes, speed/volume, document picker and the AR vertex-colour shader are
  platform code that can only be exercised through fakes here (same as earlier phases). iOS compiled, not run.
- Large models: CPU preview cost grows with triangles; imports are capped (150 000 triangles, 25 MB).
- Edit-list playback switches files between clips (a short gap is possible at clip boundaries).

## Tests
Unit: trail engine (ordering, unlock radius and GPS error, hidden clues, challenges, hints, completion, replay
stats), riddle hashing, pixel effects, selection geometry, custom brush stamping, audio edit list / program maths,
glTF/OBJ parsing and baking. JVM SQLite: v6→v7 migration with data, trail/stop/run repositories, owned media kept by
the sweep, model library (import, usage, delete refused while used), custom brushes. Robolectric E2E: build a hunt and
play it with a moving GPS (clue reveal, riddle, hint, reward + completion), replay; drawing with selection, effects,
custom brush, export formats; multi-clip audio with split/cut/speed/loop, ambient recording; import a GLB into the
library, make a ghost from it, lighting and positioning. Lint, iOS compile.
