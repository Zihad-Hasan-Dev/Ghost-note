# Ghost Notes — Architecture

## Modules

```
┌──────────────┐   ┌──────────────────────────────┐
│  androidApp  │   │ iosApp (Swift, XcodeGen)     │
│  Application │   │ iOSApp.swift → ComposeView   │
│  MainActivity│   │ links GhostNotesKit.framework│
└──────┬───────┘   └──────────────┬───────────────┘
       │                          │
       ▼                          ▼
┌─────────────────────────────────────────────────┐
│ sharedUi (KMP + Compose Multiplatform)          │
│  designsystem · navigation · feature/* screens  │
│  ViewModels · uiModule (Koin) · MainViewController (iOS)
└──────────────────────┬──────────────────────────┘
                       ▼
┌─────────────────────────────────────────────────┐
│ shared (KMP, no UI)                             │
│  core      errors, results, logging, lifecycle, clock, ids
│  domain    models, spatial + geo math, hybrid positioning, repository interfaces, settings
│  data      SQLDelight database, repositories, media file store
│  platform  service interfaces + Android/iOS implementations
│  app       AppInitializer (startup)             │
│  di        sharedModule + platform modules      │
└─────────────────────────────────────────────────┘
```

- **commonMain** holds everything that can be portable: domain, data, UI and ViewModels.
- **androidMain / iosMain** hold only native integrations: Fused Location / Core Location,
  Activity Result / AVFoundation permissions, Keystore / Keychain, ARCore / ARKit capability
  checks, SQLite drivers, and app directories.
- Native implementations are not forced to look alike. For example, ARKit reports offline map
  persistence (ARWorldMap) and ARCore honestly does not.

## Hybrid positioning: GPS and AR are kept apart

| Layer | Type | Stored in | Used for |
|---|---|---|---|
| Geographic | `GeoCoordinate`, `GeoFix` (WGS-84, ± metres) | `placement.latitude/longitude/geohash/geo_fix_json` | **Discovery**: "which ghosts are near me?" |
| Spatial | `Pose`, `SpatialTransform`, `SpatialAnchorRef` (metres in an AR frame) | `placement.anchor_json/transform_json/relocalization_json` | **Placement**: "exactly where in the camera view?" |

The two coordinate systems are never converted into each other. The pipeline:

1. **Discovery.** The GPS fix becomes the 3×3 geohash cells covering the search radius. Each cell
   is an indexed range scan (`geohash >= p AND geohash < p || '~'`), followed by an exact
   haversine filter and a sort by distance (`DiscoveryEngine`). A test checks that no point inside
   the radius is ever missed, including at high latitudes and across the antimeridian.
2. **Resolution.** `PlacementResolver` decides how a candidate may be shown:
   `Exact` only when the AR engine reports a tracked lock. Otherwise it is `Approximate` (direction
   + distance + combined uncertainty), `NeedsUserAssist`, `TooFarForAr` or `Unavailable`.
3. **AR anchors are not treated as permanent.** `AnchorPersistence.SESSION_ONLY` anchors from an
   earlier session are never reused. Without saved reference data the result is
   `NeedsUserAssist(SESSION_EXPIRED)`. `RelocalizationData` already reserves fields for reference
   images, an ARWorldMap, compass heading, height above the floor and a user hint (Phase 3).
4. GPS alone can never reach HIGH placement confidence (it is capped at 0.6).

`SpatialTrackingEngine` is what the rest of the app asks ("where exactly is this ghost?"). Since
Phase 3 it is implemented by `ArSessionCoordinator` on top of the native ARCore / ARKit engines (below).

## Persistence

- **SQLDelight 2.4** with four tables: `ghost_object`, `placement`, `media_asset`, `app_setting`.
- Foreign keys are enforced on every platform driver. Deleting an object cascades to its
  placements and media rows, and its media files are removed after the transaction commits.
- Type-specific content is versioned JSON (`content_json` + `content_version`), using a sealed
  `GhostContent` hierarchy. Content from a newer app version decodes to `Unsupported` and is kept,
  never dropped.
- **Migrations:** schema snapshots live in `shared/src/commonMain/sqldelight/databases/<n>.db`.
  `verifyMigrations` runs in every build. Before a migration runs, `DatabaseProvider` reads
  `user_version` straight from the file header, without opening the database, and copies the
  file (and its WAL) to `backups/`. The schema is at v1. The first `1.sqm` will come with the
  first schema change.
- **Media:** files are written to `media/<kind>/<uuid>.<ext>` via a temp file and an atomic move,
  with a SHA-256 checksum. If the database insert fails, the file is deleted. Interrupted writes
  are cleaned up at startup. Paths are relative and cannot escape the media root.

## Startup, errors, logging

- `AppInitializer` creates the folders, opens or creates/migrates the database, loads settings,
  cleans temp files, starts the AR capability check and reads the last crash. Any failure becomes a
  typed `AppError` and the UI shows a Retry screen. The database is opened only inside this step:
  `SqlSettingsRepository` takes the `DatabaseProvider`, so injecting it never opens the database
  early. A test caught that early-open bug, and it has been fixed.
- `AppResult` / `AppError` / `appCatching` are used at every repository boundary. Cancellation
  is always rethrown.
- Kermit logging goes to three sinks: platform (logcat/OSLog), an in-memory ring buffer shown in
  Diagnostics, and a rotating file (`logs/ghostnotes.log`, 512 KB, plus one rotated file).
  Uncaught crashes are written to `logs/last_crash.txt` and shown on the next launch. Nothing
  leaves the device.

## Lifecycle

- ViewModels (JetBrains lifecycle 2.11) survive configuration changes. Startup runs once per
  process.
- Location updates are cold flows shared with `WhileSubscribed(5 s)` and collected with
  `collectAsStateWithLifecycle`, so GPS stops shortly after the screen leaves the foreground.
- `AppLifecycleTracker` records the process foreground/background state (from ProcessLifecycleOwner
  or UIApplication notifications) for process-level work such as the AR session and audio.
- Android permission launchers are registered in `onCreate`. Returning from system Settings
  re-reads permission state.

## Dependency injection

Koin 4. `initGhostNotes(platformModule, extraModules)` is the single entry point, called from
`GhostNotesApplication` and from `initGhostNotesIos()`. ViewModels are declared in `uiModule`.

## Privacy by construction

Until Phase 4 the Android build had **no `INTERNET` permission at all**. Since Phase 5 it has one, used only for
street-map tiles while the user has the street map turned on (see below); cleartext HTTP is disabled. The
merged release manifest is checked each phase. There are no analytics or crash-reporting SDKs and no accounts. Android `allowBackup=false` and data-extraction rules exclude every domain. iOS data is
in Application Support and excluded from iCloud backup. Keychain items are `ThisDeviceOnly`.

## Creation studio (Phase 2)

### Content model
- `GhostContent` is a sealed, versioned JSON hierarchy. Phase 2 adds `RichText`, `Handwriting`,
  `Drawing`, `Photo`, `Audio`, `Sticker` and `Model3D` (`domain/model/Content.kt`). `PlainText` from
  Phase 1 still decodes and opens in the Text studio as rich text.
- **Large payloads are files, not JSON columns.** Stroke/layer documents, renders, originals and
  recordings are media assets. Content holds only their ids, so listing objects stays cheap.
  Each content type declares `mediaIds` and `remapMedia()`. The composer uses them to attach,
  copy and clean up files without knowing about each type.
- Drawings refer to imported images by a **document-local key**. `Drawing.images` maps key →
  asset, so a document file never has to be rewritten when files are copied (duplicate) or re-stored.
- `ObjectStyle` (opacity, corners, shadow, glow, border) lives in its own column
  (`ghost_object.style_json`, schema v2) because every type shares it. `style_preset` stores named,
  reusable styles.

### Saving: `SqlGhostComposer`
Studios produce a `GhostDraft`: type, text, style, content with placeholder ids (`"new:render"`) and the
`DraftMedia` bytes for them. The composer then:
1. stores the files **unattached** (rolled back if any fails);
2. in one transaction writes the object, attaches the files, writes the placement, and removes rows
   for files the new content no longer references (any failure deletes the new files);
3. after the commit, deletes the replaced files.
Content may only reference its own new files or files the object already owns. Type and content
must match. `MediaMaintenance` removes leftovers of interrupted saves at startup.

### Rendering
One renderer per type in `sharedUi/render`, used by the studios (live), the detail screen and the
library thumbnails. All are common Compose code that runs on Android and iOS:
- `DrawingRender`: 10 brush models, shapes, flood-fill regions (computed by rasterising the layer and
  running `FloodFill` from `shared`), images and paper. Off-screen rendering uses `CanvasDrawScope`
  on an `ImageBitmap`, with each layer on its own bitmap so the eraser stays within its layer.
- `PhotoRender`: non-destructive crop, quarter turns, flip, straighten with cover-zoom, pan/zoom, and a
  colour matrix for brightness, contrast, saturation and warmth. Frames and captions are composables.
- `ModelRender`: a small software renderer (perspective, Lambert + Blinn-Phong, painter's sort) for the
  `PrimitiveMeshes` that Phase 3's native AR renderer will use too.
- Only bitmap **decode/encode** is platform-specific (`ImageCodec`: BitmapFactory/Bitmap.compress
  on Android, Skia on iOS).

### Native media services (`platform/CreativeServices.kt`)
| Service | Android | iOS |
|---|---|---|
| `MediaPicker` camera | system camera app via `TakePicture` + FileProvider (private cache file) | `UIImagePickerController` |
| `MediaPicker` library | system photo picker (`PickVisualMedia`, no permission) | `PHPickerViewController` (no permission) |
| Image normalisation | BitmapFactory + EXIF orientation + downscale ≤ 2048 + JPEG 90 | UIImage redraw + JPEG 0.9 |
| `FileExporter` | `ACTION_CREATE_DOCUMENT` ("Save as") | `UIActivityViewController` (share sheet) |
| `AudioRecorder` | `MediaRecorder`, AAC/MPEG-4, metering via `maxAmplitude` | `AVAudioRecorder` with metering |
| `AudioPlayer` | `MediaPlayer` with a trim window | `AVAudioPlayer` with a trim window |

Activity Result launchers are registered in `MainActivity.onCreate` (`AndroidMediaServices.bind`), like
the permission controller. Studios ask for camera or microphone permission only when needed.

### Studios
`StudioViewModel` gives every studio the same title, description, location tag, style, presets, load,
dirty tracking and save flow, with GPS tagging through `StudioSaver`. `StudioScaffold` is the shared
adaptive layout: preview above the tool panel on phones, side by side in landscape. Back asks before
discarding. `StudioRegistry` maps each type to its studio, so a new type needs a content class,
a renderer branch and a studio.

## AR engine and spatial placement (Phase 3)

```
 ArScreen / ArViewModel (sharedUi, common Compose)
   │  gestures, placement preview, inspect/edit, relocalization status, user-assisted re-placement
   ▼
 ArSessionCoordinator (shared, common)  ── implements SpatialTrackingEngine for Explore/Map/Details
   │  session locks · reference targets · sighting → anchor · search timeouts · confidence
   ▼
 ArEngine (interface)  ──►  ArCoreEngine + ArCoreRenderer (Android, GLES 3)
                       ──►  ArKitEngine (iOS, ARKit + SceneKit)
```

**The native engines are thin.** They run the camera session, report tracking/planes/light/depth,
answer hit tests, hold native anchors, draw the `ArNode`s they are given, capture the camera image
without virtual content, and recognise reference images. Every decision is shared code:

| Shared piece | File | Job |
|---|---|---|
| Rigid-body maths | `domain/spatial/SpatialMath.kt` | quaternions, poses (`compose`, `inverse`, `relative`), column-major matrices, rays, projection |
| `PlacementGeometry`, `SpatialEdit` | `domain/spatial/ar/ArLogic.kt` | how a card stands on a table, hangs on a wall, lies flat or floats; rotate about the surface normal, lift, push, face me, scale |
| `ReferencePatch` | same | rectifies the camera image of the surface into a fronto-parallel patch of known size; quality checks; object-in-reference maths |
| `ScenePicker` | same | ray picking of cards and 3D objects (taps), screen projection |
| `RenderMeshes` | same | GPU meshes with crease-angle normals for the procedural 3D objects |
| `ConfidenceModel` | same | placement / relocalization confidence; only ≥ 0.5 with normal tracking is "exact" |
| `ArSessionCoordinator` | `domain/spatial/ar/ArSessionCoordinator.kt` | the session's locks, relocalization, `LiveStatus` |
| `SqlSpatialPlacementService` | `data/repository/` | atomic save of the spatial layer and its files |

### What a placement stores
Geographic: `GeoFix` + geohash (discovery). Spatial, kept separate: `SpatialAnchorRef` (platform,
persistence, native id, **session id**), `SpatialTransform` (pivot pose relative to the anchor, scale,
mount style), `SurfaceKind`, `TrackingSnapshot` (tracking quality, hit kind, feature points, planes,
depth, ambient light, distance), `RelocalizationData` (visual references with `objectInReference`,
hint photo, user hint, optional ARKit world map), `PlacementConfidence`, `locked`, `hiddenInAr`.

### How a ghost is found again (all offline, no Cloud Anchors)
1. **Same session.** Native anchors are valid while the native session lives: through pause/resume
   and for 2 minutes after leaving the AR screen (ARCore re-tracks the same `Session`).
2. **Visual references.** At placement the camera image (read back before virtual content is drawn)
   is resampled onto a square of the real surface, 0.2–1 m wide, so the result is the surface seen
   straight on at a known size. Plain or partly visible patches are rejected in shared code, then the
   platform itself must accept it (`AugmentedImageDatabase.addImage` / `ARReferenceImage.validate`).
   In a later session the patches of nearby placements (by GPS) are installed as recognition targets;
   a fully tracked sighting `S` puts the object at `S ∘ objectInReference`, in that session's frame.
3. **ARKit world map** (iOS only): saved with the placement and used as `initialWorldMap`; the
   restored ARKit anchors bring our anchors back. ARCore has no equivalent and reports that.
4. **User-assisted.** If nothing is recognised within 20 s of good tracking, or nothing was saved, the
   ghost is listed as needing help, with the hint photo and the user's hint; "Put it back here"
   re-places it. It is **never drawn at a guessed position**: until locked it is only direction + distance.
5. **Geographic fallback.** Distance and compass direction from GPS.

Edits made later in the same session keep every reference valid: each reference's pose is recovered
from the old object pose (`old ∘ objectInReference⁻¹`) and re-expressed against the new pose. A move of
more than 0.5 m also captures a fresh reference at the new spot.

### Rendering
Android: one GLES 3 renderer, premultiplied alpha: camera (OES texture), detected planes (grid),
feature points, contact shadows, lit 3D meshes (Lambert + Blinn-Phong under ARCore's HDR light
estimate), cards sorted far→near with a selection/glow halo and a plain back face, the reticle.
iOS: SceneKit nodes (PBR materials, ARKit lighting). Card textures are the same Compose renderers as
the library and detail screens, recorded into an off-screen graphics layer (`ArTextureBaker`),
scaled to ≤ 1024 px; 1 pt of the 2D design = 1 mm in the world.

Kotlin/Native cannot read ARKit's SIMD matrices, so the iOS engine reads poses from SceneKit nodes
(`SCNMatrix4`) and hit-tests against ARKit's plane geometry, with ARKit's feature-point hit test
(distance along the camera ray) as a fallback.

## AR exploration experience (Phase 4)

```
 GPS fix ─► DiscoveryEngine (geohash cells)          1. geographic index
              │
              ▼
 VisibilityRules (trashed, archived, hidden here,     2. visibility conditions
   type filtered, out of range)
              │
              ▼
 ArSessionCoordinator.prepare (references, maps)      3. relocalization (visible, within 60 m)
              │
              ▼
 PresenceRules: EXACT only with a lock + NORMAL       4. exact when reliable
   camera and anchor tracking + confidence ≥ 0.5
              │
   ┌──────────┴───────────────────────────┐
 EXACT: drawn in 3D, label, radar dot     APPROXIMATE / NEEDS_HELP / NOT_PLACED:
 (direction from tracking)                radar arc, horizon marker or edge arrow from
                                          GPS bearing − compass heading, "approx."  5.
                                                   │
                                          tap → "Put it back here"                   6.
```

| Piece | File | Job |
|---|---|---|
| `CompassMath`, `HeadingSmoother`, `DeviceHeading` | `domain/spatial/Compass.kt` | back-camera heading from a device→ENU rotation (falls back to the top of the device when flat), circular smoothing across 0°/360°, angular uncertainty (compass ± GPS error at that distance; "unknown" inside the GPS error) |
| `HeadingProvider` | `platform/HeadingProvider.kt` | Android: rotation-vector sensor (accelerometer + magnetometer fallback), offline `GeomagneticField` declination. iOS: CoreMotion `XTrueNorthZVertical`. Runs only while collected |
| `VisibilityRules`, `PresenceRules`, `ExplorePrefs` | `domain/spatial/ar/Exploration.kt` | steps 2 and 4 |
| `ExplorationModel.overlay` | same | per frame: labels (projected above each exact ghost, scaled/faded by distance), edge arrows for exact ghosts off screen or behind, horizon markers / edge arrows for approximate ones (projected at eye height in the compass direction, with the uncertainty as a band), radar blips, "close by" list |
| `RadarMath` | same | square-root radial scale, automatic range (5 m…500 m) |
| `ArMotion`, `ShadowGeometry` | `domain/spatial/ar/ArMotion.kt` | hover (6 mm, 4.8 s, per-node phase), appear (520 ms ease-out), selection scale/pulse, focus pulse, waveform bars, light-directed contact shadows. Both renderers call these, so ARCore and ARKit animate the same way |

**GPS/compass are never turned into a 3D position.** An approximate ghost is a direction on the
radar and on the screen edge/horizon, always labelled "approx." and drawn with its uncertainty; only a
tracked lock puts something at a spot in the room.

**Rendering additions** (`ArNode.motion`, `focused`, `ArVisual.Card.backing`, `audio`):
photos get a lit frame with depth (`CardBacking.PHOTO_FRAME`), drawings and handwriting a floating
canvas board with an edge light (`CANVAS`), audio cards 24 lit waveform bars above the card that move
while the recording plays. A node that appears (found, or placed) fades and grows in; a node that was
out of sight for less than 2 s does not replay it. `ArDisplayOptions.animate` (AR setting, and off with
Reduce motion) freezes every ambient effect.

**Camera controls** (`ArEngine.setCameraControls`, `resetTracking`, `captureView`): torch
(ARCore `Config.FlashMode`, checked with `Session.isSupported`; ARKit `configurableCaptureDeviceForPrimaryCamera`,
iOS 16+), autofocus on/off, "Restart tracking" (a new session: every lock is dropped and searched for
again), and a snapshot of the finished frame (GL read-back after the ghosts are drawn / `ARSCNView.snapshot`)
saved through the system "Save as" dialog or share sheet.

**UI** (`feature/ar/ArScreen.kt`, `ArOverlay.kt`, `ui/common/GhostRadar.kt`): the overlay is
recomputed every display frame (`withInfiniteAnimationFrameNanos`; ~30 Hz polling where infinite frame
loops are refused, as in UI tests). Overlay chips take no pointer input: drags and pinches that start
on a label still move the ghost; taps are matched against the chips' bounds first (`OverlayHits`), and
the chips keep a semantic click action for screen readers. Labels under the top controls or the bottom
panel are not drawn; arrows are kept inside the free band. Landscape puts the radar left and the panel
right. Explore shows the same radar (GPS + compass only) and "Find in AR" per placed ghost.

## Personal map and location engine (Phase 5)

```
 OpenFreeMap (HTTPS, only while "street map" is on, ≤ 4 requests at once, app User-Agent)
        │ TileJSON → versioned {z}/{x}/{y}.pbf template (cached a week)
        ▼
 MapTileService ── memory ◄─ disk (SqlMapTileStore: files maps/<src>/<z>/<x>/<y>.mvt + map_tile index, LRU 150 MB)
        │                    ▲ pinned by offline_region_tile (downloaded areas, never evicted)
        │ VectorTile.decode (protobuf) → MapStyle.style (buckets + labels)  [shared, pure Kotlin]
        ▼
 TileRenderCache (UI thread: StyledTile + one Compose Path per style rule per tile)
        ▼
 GhostMapView: tiles (ancestor tiles scaled while children load) → labels (collision, upright)
               → places' radius → accuracy circles → guide line → you (GPS error, compass cone)
               → composable markers: places, ghosts clustered by MarkerClusterer, dropped pin
```

**Why a custom renderer.** MapLibre Native cannot run in the JVM tests (nothing could be verified
without a device), needs CocoaPods/SPM on a Mac for iOS, and raster tiles from openstreetmap.org may
not be used by distributed apps or downloaded for offline use. OpenFreeMap's vector tiles are free,
keyless and allowed offline (each download ≤ 3,000 tiles and ≤ 50 MB, ≤ 4 parallel requests,
started by the user). Decoding and styling are shared Kotlin; drawing is common Compose: the same map
on Android and iOS, tested end to end on real tiles. No dependency was added.

| Piece | File | Job |
|---|---|---|
| `WebMercator`, `MapCamera`, `TileKey`, `GeoBounds` | `domain/map/WebMercator.kt` | projection, screen ↔ geo, pan/zoom around the fingers, visible tiles (512-px vector tiles: tile zoom = web zoom − 1, max 14, over-zoomed beyond), fitting a box |
| `VectorTile` | `domain/map/VectorTile.kt` | MVT 2.1 decoder (layers, keys/values, zigzag geometry commands); rejects broken data |
| `MapStyle` | `domain/map/MapStyle.kt` | OpenMapTiles → ordered fill/line rules in the Ghost Notes palette, widths by zoom, labels (places, water, roads along their longest straight segment, POIs) owned by the tile that contains them |
| `MarkerClusterer` | `domain/map/MapClustering.kt` | deterministic greedy grid clustering at half-zoom steps |
| `MapTileService`, `OfflineRegionManager` | `domain/map/MapTiles.kt` | disk → network with back-off and network health; areas: estimate, limits, 4 workers, pause/resume, interrupted-at-startup → paused |
| `MapFilter`, `MapQuery`, `MapSearch` | `domain/map/MapQuery.kt` | filters (type, place category, collection, group, AR status, favourites, archived, distance), search (places, ghosts, groups, collections, names from stored tiles, coordinates incl. DMS) |
| `GuidanceModel` | `domain/map/Guidance.kt` | straight-line distance, bearing, arrow vs compass with its uncertainty, ETA, phases (far / near = AR range / arrived within GPS error) |
| `SavedLocation`, `LocationGroup`, `LocationVisit`, `GhostCollection` | `domain/places/Places.kt` | the user's places, groups, visits, collections (+ SQL repositories) |
| `VisitTracker` | `domain/places/VisitTracker.kt` | arrive/leave with hysteresis from the fixes screens already receive |

**Schema v4** (`3.sqm`, new tables only): `saved_location`, `location_group` (deleting a group keeps its
places), `location_visit` (cascade with the place), `ghost_collection` + `collection_member` (cascade
with either side), `map_tile`, `offline_region` + `offline_region_tile`, `map_source`, `map_place_name`.

**Honesty rules on the map.**
- The street map is **off until the user turns it on**; the question explains what the tile server sees.
  Off means no request is ever made; tiles already stored are still drawn.
- "Stored for offline use" is shown only when every visible tile is actually in the store (checked in
  the database when the camera rests), never from region metadata alone.
- A missing tile is drawn from its nearest stored ancestor, or not at all (plain base), and the map's
  accessibility description says the street map is missing for part of the view.
- Guidance is a straight line, labelled as such; turn-by-turn directions are handed (destination only)
  to the device's maps app on request.
- GPS and AR stay separate: "Fix map position" changes only the geographic layer
  (`GhostComposer.adjustGeoPosition`, ≤ 500 m, AR anchor and surface images kept); "Re-place in AR" and
  "Find in AR" go through the Phase 3/4 relocalization.

**Visits** are noticed only from the live fixes of Explore, Map, AR and Guide (`observeLocation(onFix)`),
never in the background (no background-location permission), and only for places the user saved.

## Ghost library and organisation (Phase 6)

```
 LibraryScreen / LibraryScopeScreen (sharedUi)  ── one LibraryViewModel per scope: all | folder | collection | tag | label
   │  sections · search · sort · filter panel · list/grid · long-press selection · bulk bar · organise picker · undo
   ▼
 LibraryEngine / LibrarySearch / DuplicateFinder (shared, pure)      LibraryIndex.build: objects + placements + folder,
   ▲                                                                  collection, tag, label rows + file facts + places
 Folder / Tag / Label / Collection / Library repositories (SQLDelight, transactional bulk operations)
```

**Four ways to organise, each with one job.**

| | Cardinality | Use | Table |
|---|---|---|---|
| Folder | a ghost lives in **one** folder (or none); folders nest up to 6 levels | where it belongs | `ghost_folder(parent_id)`, `folder_member(object_id PK)` |
| Collection | many per ghost | hand-picked sets, with a description | `ghost_collection`, `collection_member` |
| Label | many per ghost; 8 colours | visible markers ("Important") | `ghost_label`, `label_member` |
| Tag | many per ghost, free text, case-insensitive (`tag_key`) | keywords | `object_tag(object_id, tag_key)` |

Deleting a folder, collection, label or tag never deletes ghosts. A deleted folder's ghosts and subfolders
move up one level (a clashing subfolder name gets " (2)"). Renaming a tag onto an existing one merges them.
Duplicating a ghost copies its folder, tags, labels and collections in the same transaction.

**Archive and trash.** Archived ghosts are hidden from All, the type sections, Favourites, Recent, the Map
(unless "Include archived") and AR. Trashed ghosts are hidden everywhere except Trash and their own details
page; permanent deletion happens only from the trash (one ghost, a selection, or Empty trash), always after a
confirmation. Organising (favourite, archive, trash, restore) does not change a ghost's *modified* time;
opening it records `last_opened_at` (for Recent) without changing it either.

**Bulk actions are all-or-nothing.** Every bulk operation runs in one SQLite transaction and checks every
ghost exists first; files are deleted only after the rows are gone (an orphaned file is cleaned by storage
maintenance; a row never points at a missing file).

**Search** (`LibrarySearch`): every word must match some field (title 10, tag 8, collection / folder path /
label / saved place 6, type words 5, description 4, note text, photo caption and sticker label 3; whole field ×3,
word start ×2, inside a word ×1). `#word` searches tags only; quotes keep phrases. Results show why they
matched ("Tag: #poem · Place: Tea stall").

**Duplicates** (`DuplicateFinder`): content is compared with every file id replaced by the file's SHA-256, so a
copy with its own files still matches. *Exact* = same type, content, title (ignoring " (copy)") and spot (≤ 50 m
or both without location). *Same content* = identical content or any identical file. *Same title* = same type and
title. Groups the user marks "Not duplicates" are remembered by their exact member set (`duplicate_dismissal`).

**Schema v5** (`4.sqm`): `ghost_object.last_opened_at`, `ghost_collection.description`, and the new tables
`ghost_folder`, `folder_member`, `object_tag`, `ghost_label`, `label_member`, `duplicate_dismissal`.

## Time, visibility and special experiences (Phase 7)

```
 SpecialScreen · MemoriesScreen · MomentEditor · RemindersScreen · detail banners · covered cards (sharedUi)
   ▼
 VisibilityEngine · Capsules · Concealments · Memories · ReminderPlanner      (shared, pure, unit-tested)
   ▲                         ▲                          ▲
 SpecialRepository     ProtectionService/VaultSession   ReminderScheduler ──► LocalNotifier
 MomentRepository      CollectionLockService            (re-plans on change     Android AlarmManager + receivers
 (SQLDelight)          (CryptoPrimitives: javax.crypto   and on foreground)     iOS UNUserNotificationCenter
                        / CommonCrypto)
```

**One record, one engine.** `ghost_object.special_json` holds `GhostSpecial` (visibility policy, time capsule,
secrecy). Changing it never changes *modified*. `VisibilityEngine.evaluate(special, now, zone, distance, GPS error)`
is the only place that decides whether a ghost is in the world; `VisibilityRules.worldBlock` maps it to the AR/Map
reasons, so the Map, Explore, AR and the detail page agree. The Library always lists a ghost (Hidden ones only
in Library → Hidden) and shows why it is not in the world.

| Mode | In the world when | Conditions (all must hold) |
|---|---|---|
| Permanent | always | dates (single, range, yearly incl. wrap and 29 Feb) |
| Temporary | until `untilMs` | time of day (start–end; overnight belongs to the evening's date and weekday) |
| Scheduled | `fromMs` ≤ now < `untilMs` (open end allowed) | weekdays (ISO 1–7) |
| Manual | the user's switch is on | distance ≤ N m (GPS error in the ghost's favour; a ghost found in AR is always "here") |
| Hidden | never | — |

`nextChange` finds when the answer flips (schedule ends, expiry, local midnights, window edges) for "Appears …"
lines and the Memories timeline. Everything uses the device clock and time zone.

**Time capsules.** `Draft → Sealed → Ready → Opened`, or `Expired` once `expiresAtMs` passes (opened or not).
Sealed, ready and expired capsules are *covered* (`Concealments`): the Library card, search, the Map, the AR
texture and the detail page show only the title, the kind and the countdown. The data layer enforces it too:
`SqlGhostComposer.update` (re-checked inside the transaction), `duplicate`, export, the studio loader and
`ProtectionService` refuse a sealed capsule; `SqlSpecialRepository` refuses changing, removing or opening it
early. Opening is a deliberate action ("Open the capsule").

**Password protection = encryption at rest.** A random 64-byte content key (AES-256 + HMAC-SHA256 halves)
encrypts the description and content JSON (`GhostContent.Protected.payload`) and every media file
(encrypt-then-MAC blobs: `GNV1 | IV | AES-CBC | HMAC`). The key is wrapped with PBKDF2-HMAC-SHA256
(210 000 iterations, 16-byte salt) of the password; a wrong password fails the wrapped key's MAC. Media ids stay in
clear by position (`assetIds`, payload refers to `slot:i`), so the composer's atomic save — new files, one
transaction, delete old files after commit — protects, edits, re-keys and unprotects without special cases.
Unlocked keys live only in `VaultSession` memory; `FileMediaRepository.read` decrypts while unlocked and refuses
while locked; audio playback gets a decrypted copy in `cache/vault`, emptied on lock and at startup. Everything
locks 30 s after the app goes to the background, or on "Lock now".

**Secret ghosts** are veiled (cards, Map, AR; text not searched; optional hidden title) and revealed by
press-and-hold (or "Reveal for 15 s") on their page. **Locked collections** store a PBKDF2 verifier
(`ghost_collection.lock_json`); while closed, `CollectionLockService.hiddenMembers` takes their ghosts out of the
Library, search, the Map, AR, Explore and Memories. This hides and gates; per-ghost passwords encrypt.

**Memories** (`ghost_moment`): special dates, milestones, planned visits, reminders (ISO date + optional minute,
yearly flag) and place memories (a saved place). `Memories.timeline` builds Today (incl. "on this day N years
ago"), Coming up (capsules opening, scheduled appearances), Milestones, At places and Past.
`ReminderPlanner` turns capsules (opening, a day before expiry) and dated memories into the next 60 local
notifications (iOS allows 64 pending); private ghosts never put their title in a notification.
`ReminderScheduler` re-plans on every change and on each return to the foreground; `AndroidLocalNotifier` keeps
the list, schedules exact alarms when allowed (inexact otherwise) and reschedules after a reboot or update
(`GhostBootReceiver`). Tapping a notification opens the ghost (`OpenRequestBus`). Place memories and arrivals at
planned visits are noticed only while the app is open (no background location).

**Schema v6** (`5.sqm`): `ghost_object.special_json`, `ghost_collection.lock_json`, table `ghost_moment`.

## Ghost trails and advanced creative tools (Phase 8)

```
 TrailsScreen · TrailEditor · StopEditor · TrailPlayScreen (celebration, schematic map) · SoundsScreen · ModelLibraryScreen
   ▼
 TrailEngine · TrailAnswers                BrushEngine · SelectionGeometry · PixelEffects        AudioPrograms        ModelImport · ModelBaker · ModelPose · ModelMeshes
   ▲          (shared, pure, unit-tested)  (shared, pure)                                       (shared, pure)       (shared, pure: glTF/GLB/OBJ parsing and baking)
 TrailRepository ◄── TrailPlayService ◄── VisitTracker fixes (Explore, Map, Guide, trail play) + ArViewModel (fixes, ghosts found exactly)
 CustomBrushRepository · ModelAssetRepository (SQLDelight)          ProgramPlayer ──► AudioPlayer (setSpeed / setVolume)
```

**Trails and treasure hunts are one model.** `ghost_trail` (kind, cover, settings incl. final reward) with ordered
`trail_stop`s. A stop targets a ghost (follows its GPS position), a saved place, or a point; it keeps a coordinate
snapshot so it still works if the ghost loses its location. `StopDetails` holds the clue, instructions, a visual hint
(text, picture owned by the trail, or a hint ghost; optionally after N minutes), a challenge (riddle with salted
SHA-256 answer fingerprints, a task to confirm, or "find the ghost in AR") and a found message. A treasure hunt is a
trail with hunt defaults: ordered, locations secret (warmer/colder only, optional compass arrow), upcoming clues hidden,
location-only unlocking, a reward.

**Playing is data.** `trail_run` + `trail_checkin` (arrived/completed, method GPS/AR/manual/answer/task, distance,
hints, wrong attempts). `TrailEngine.progress` decides each stop's state (locked/open/arrived/found), clue and location
visibility, hint wait, warmth and the current stop; `TrailEngine.stats` gives completions, best time and the active run
(replays). Unlocking: within the stop's radius + half the GPS error (≤ 25 m); fixes worse than 100 m never unlock.
`TrailPlayService` turns fixes and AR sightings into check-ins and emits Arrived/Found/Completed/WrongAnswer events for
the celebration UI. It only hears fixes the location screens already receive; nothing runs in the background.

**Media owned by something else than a ghost.** `media_asset.owner_ref` = `trail:<id>` (covers, hint pictures) or
`model:<id>` (imported 3D files). Owned files are stored unattached, owned in the same transaction as the rows, and
unreferenced owned files are deleted after the commit; the startup sweep keeps owned files.

**Advanced drawing (still a vector document).**
| Feature | How |
|---|---|
| Brushes | 6 new stamp-engine brushes (watercolour, charcoal, crayon, dotted, ribbon, sparkle) and the user's own `CustomBrush` (tip, spacing, jitters, scatter, angle, follow-stroke, taper, pressure, flow, hue variation, roundness, glow) in `custom_brush`; a stroke copies its brush, so a drawing never depends on the library. `BrushEngine.stamps` is deterministic (seeded by the stroke id) |
| Layers | blend modes (12), lock, clipping to the layer below, per-layer effects, merge down / flatten (composited into an image, exactly as seen) |
| Selections | rectangle / lasso / all; `DrawOp.Lift` moves, scales, rotates, flips or duplicates the pixels of a region (computed like flood fills from the ops before it and cached), `ClearRegion`, `FillRegion`, copy to a new layer |
| Image manipulation | crop, flips, brightness / contrast / saturation / hue and 7 filters as one colour matrix; move/resize/rotate placed images |
| Canvas effects | `PixelEffects` (pure Kotlin, non-premultiplied ARGB): blur (3× box), glow, shadow, grain, pixelate, posterize, vignette, tint, mono, sepia, invert; per layer and on the whole canvas. A document that needs compositing is previewed from a background render (120 ms after a change) |
| Export | PNG / JPEG / WebP / SVG, 25–200 %, transparent background, one layer; SVG keeps pen/marker/highlighter/neon strokes and shapes as vectors and embeds other layers as PNG |

**Advanced audio is a non-destructive edit list.** `Audio.clips` (each: file, trim, cuts, gain, fades, name, voice/ambient),
`markers`, `speed`, `loop`; Phase 2 recordings read as one clip. `AudioPrograms` maps clips to segments in program time,
splits, cuts, fades, the overview waveform and validation. `ProgramPlayer` plays segments on the native player (new
`AudioPlayer.setSpeed` / `setVolume`), switching files and windows, applying fades and looping; the studio, the detail
page, AR and Sounds all use it. Ambient recording: Android `UNPROCESSED` (or `CAMCORDER`) source, stereo 48 kHz;
iOS measurement mode; up to 30 minutes.

**3D object studio.** `ModelImport` parses glTF 2.0 (.glb; .gltf with embedded data URIs) — scene/node hierarchy with
TRS/matrix transforms, indexed/strip/fan triangles, all accessor component types, `COLOR_0`, `TEXCOORD_0`, base-colour
factor and texture — and OBJ (polygons, negative indices, vertex colours, `usemtl`). Draco/meshopt are refused, limits
are 150 000 triangles and 25 MB. `ModelBaker` normalises to the unit cube and bakes a colour per triangle corner
(material × vertex colour × texture sampled at the corner's uv; textures decoded by the platform codec in `ModelLoader`).
`ModelPose` applies the orientation fix (quarter turns), pivot (base / centre on the surface) and lift in centimetres.
The preview renderer draws imported meshes with `drawVertices` (lit per corner, painter's order) under five lighting
presets with a movable key light. In AR, `RenderMesh.colors` feeds a per-vertex colour attribute (ARCore shader) or a
SceneKit colour source. `model_asset` keeps each file once; ghosts reference it by `Model3D.modelId`; deletion is refused
while any ghost (trash included, or any password-protected 3D ghost whose model cannot be read) uses it.

**Schema v7** (`6.sqm`): `media_asset.owner_ref`, tables `ghost_trail`, `trail_stop`, `trail_run`, `trail_checkin`,
`custom_brush`, `model_asset`.

## Security, backup and offline reliability (Phase 9)

```
 LockScreen/AppLockGate · SecurityScreen · BackupScreen · StorageScreen · IntegrityScreen · RecoveryScreen · PrivacyScreen
   ▼
 AppLockService · BiometricGate · ProtectedBiometrics        BackupService · BackupScheduler · DraftRecoveryStore
 SecurePreferences (SecureStore: Keystore / Keychain)          IntegrityService · DatabaseRecovery · StorageDashboard
 BiometricAuthenticator (BiometricPrompt+Keystore / LocalAuth+Keychain)   Housekeeping · DataEraser · NetworkLog
   ▲                                                            ▲
 VaultSession (Phase 7 keys)          GhostArchive (GNARC1) · TableCopier · SqlTables · Sha256 · DatabaseFileOpener
```

**Key hierarchy.** Nothing secret is in the database or in backups.
| Secret | Where | Protected by |
|---|---|---|
| App-lock PIN | never stored; `PinVerifier` (PBKDF2-HMAC-SHA256, 210 000, 16-byte salt) in `SecurePreferences` | Keystore AES-GCM / Keychain ThisDeviceOnly |
| Biometric unlock (app, collection) | a random 32-byte token sealed by a per-alias biometric key; only its SHA-256 kept | Android Keystore key with `setUserAuthenticationRequired` + `setInvalidatedByBiometricEnrollment` (BIOMETRIC_STRONG, CryptoObject) / Keychain item with `biometryCurrentSet` |
| Protected ghost content key (64 bytes) | wrapped by its password (Phase 7); optionally also sealed by `ghostnotes.vault.<id>` biometric key | password / biometric hardware |
| Exported backup | per-file key from PBKDF2(password) | AES-256-CBC + HMAC-SHA256 per 1 MiB chunk |

Changed biometrics make the sealed secret unusable (`KeyInvalidated`): the feature is switched off for that item and the
PIN/password is required. Stale biometric keys of ghosts/collections no longer protected are pruned.
Unlocked keys live only in `VaultSession` memory (references dropped on lock; the JVM/Native runtimes give no guaranteed
zeroing). **App lock:** optional; locks at start, on "Lock now" and after the app was in the background for 0 s–15 min;
wrong PINs: 4 free tries, then 30 s doubling to 15 min, persisted. The lock screen is an opaque overlay (the app below is
cleared from accessibility, gets no touches, Back is consumed), so an open studio keeps its state. Locking the app also locks
protected ghosts and collections (their own grace period is configurable). **Privacy screen:** `FLAG_SECURE` (Android:
blank in recents, no screenshots); iOS: a blur covers the window while inactive (iOS cannot block screenshots).

**Backups.** A local backup is `backups/snapshots/<id>/{database.db, manifest.json}` plus a content-addressed file store
`backups/blobs/<sha>`, shared by all snapshots (an unchanged file is stored once). The snapshot database is created with the
current schema and filled by `TableCopier` (schema-driven: `PRAGMA table_info` + foreign-key order, so new tables are
included automatically) inside one transaction on the live database, while `MediaFileStore.holdDeletions` defers file
deletions — every file the snapshot names still exists when it is copied. Map-tile tables are excluded (re-downloadable),
and so are security settings. Automatic backups (off/daily/weekly, keep N) run when the app is open and one is due;
manual and safety backups are kept until deleted (safety: the newest two).

**Export / import.** `GhostArchive` (`.ghostnotes`): magic, optional encryption header (salt, iterations, key check),
entries of length-prefixed 1 MiB chunks (encrypted headers hide names), a final manifest with each entry's size and
SHA-256. Import unpacks into a private staging folder and checks every entry and the database checksum before anything is
touched. Newer-schema backups are refused; older ones are migrated by opening them with the schema.

**Restore** (local or imported): a safety backup first; files copied (verified by SHA-256; identical existing files kept);
then one transaction with `defer_foreign_keys`: REPLACE deletes and re-inserts every backed-up table, MERGE inserts what
is new (`MergePlan`: a ghost with its placements/files/memories only if its id is new; trails with stops/runs/check-ins
only if new; owned files only if their owner is new; links united; settings kept). `foreign_key_check` must be clean
or everything rolls back and only newly copied files are removed. Listeners of every table are notified, settings
reloaded, the vault locked. A test fails if a table is added without a merge rule.

**Automatic saving.** Every studio (via `StudioViewModel`) writes its draft 2.5 s after the last change and when the app goes
to the background (`drafts/<session>/draft.json` + media files, atomic writes; sealed with the ghost's key for protected
ghosts). Saving or leaving the studio removes it; a crash leaves it, and the next start offers it ("Unsaved work"),
where it is saved through the normal composer.

**Integrity and recovery.** `IntegrityService` re-hashes every media file (streamed SHA-256), finds missing/changed files
and files nothing names, repairs from the backup blob store, runs `integrity_check` and `foreign_key_check`, compacts
(VACUUM) and salvages (copy every readable row to a fresh database, then a REPLACE restore). Startup: injecting the app no
longer opens the database (it is opened inside `AppInitializer`), so a damaged file gives the recovery screen (restore the
newest backup while closed, or start empty) instead of a crash; the damaged file is always kept in `backups/`. On Android,
SQLite's corruption handler moves the file aside instead of deleting it and the app offers the newest backup.
**Permanent deletion:** `PRAGMA secure_delete = ON` on every connection; trash auto-empty (7/30/90 days); "Delete all my
data" (typed confirmation) also clears map cache, drafts, logs, cache, security settings and biometric keys, and
optionally backups.

**Offline.** The only network code path is `MapTileService` → `LoggingHttpClient` (counted in Privacy) → platform client.
`ConnectivityMonitor` (ConnectivityManager / NWPathMonitor, no requests) makes the map skip requests while offline and show
"Offline · showing stored map". Nothing else needs the network: no accounts, sync, remote database or uploads.

## Polish, optimisation and release (Phase 10)

### Device profile, battery and memory (`shared/core/DeviceProfile.kt`)
- `DeviceProfile` (Android: `ActivityManager` memory, heap class, cores, low-RAM flag; iOS: `NSProcessInfo`) → `DevicePerformance.tier`
  (LOW / STANDARD / HIGH) → `PerformanceBudget`: picture-cache bytes (≤ ⅛ of the heap), 3D triangle budget, model-cache size,
  AR card texture size, AR camera image size, MSAA samples. Every field has one user named in its comment.
- `PowerMonitor` (Android `PowerManager` + `ACTION_POWER_SAVE_MODE_CHANGED`; iOS Low Power Mode notification). `MotionPolicy`
  turns it into behaviour: battery saver = Reduce motion (UI, AR animations); slow GPS requests (≥ 5 s: Map, Explore) use
  balanced accuracy; the ambient background steps every 125 ms instead of redrawing at 60 fps (none at all with reduced motion).
- `MemoryPressure`: `Application.onTrimMemory` / `UIApplicationDidReceiveMemoryWarning` → `TrimLevel` (BACKGROUND / MODERATE /
  CRITICAL) → registered caches: `images` (MediaLoader, a byte-bounded `SizedLruCache` with de-duplicated in-flight decodes),
  `models` (ModelLoader), `posed-meshes` (ModelMeshes), `map-tiles` (TileRenderCache, while the map is shown).
- AR idle pause (`ArIdlePolicy`): after 3 min without a touch (not while placing) the AR viewport leaves the composition, which
  pauses the session; anchors survive (the session is kept 2 min), "Resume AR" brings it back.

### 3D level of detail (`domain/model3d/MeshSimplifier.kt`)
Vertex clustering on a grid; the finest grid whose surviving triangles fit `PerformanceBudget.modelTriangles` is found by
bisection. Corner colours are copied from the original corners. Applied in `ModelLoader` after baking, so AR and every preview
draw the light mesh; the stored file is unchanged.

### Database (schema v8, `7.sqm`)
Indexes only: `trail_stop(object_id)`, `trail_stop(place_id)`, `trail_checkin(stop_id)`, `ghost_moment(place_id)`,
`ghost_moment(moment_date, time_minute)` and a partial `location_visit(left_at) WHERE left_at IS NULL`. `Phase10DataTest`
checks with `PRAGMA foreign_key_list`/`index_info` that every foreign-key column leads an index, and with `EXPLAIN QUERY PLAN`
that hot queries use theirs.

### AR refinements (`domain/spatial/ar/ArRefinement.kt` + platform engines)
- **Occlusion.** ARCore: when depth runs and the setting is on, `ArCoreRenderer.updateDepth` uploads the 16-bit depth image as
  an RG8 texture (nearest filtering); the card, halo and solid fragment shaders compute the ghost's distance from
  `gl_FragCoord.z` and the real distance under the pixel, and fade over a band of max(6 cm, 3 % of distance)
  (`DepthOcclusion`, which the GLSL mirrors). Depth older than 500 ms is ignored (ghosts shown rather than wrongly hidden).
  ARKit: `ARFrameSemanticPersonSegmentationWithDepth` (A12+) — ARSCNView hides content behind people; walls are not occluded on iOS.
- **Camera configuration** (`CameraConfigChooser`): back camera; depth sensor if present; ≤ 30 fps; largest CPU image ≤ the tier's
  limit; preview texture ≤ 1920 px. **Surface:** `MsaaConfigChooser` asks for 4× MSAA (none on LOW) with a fallback;
  anisotropic filtering (≤ 4×) when `GL_EXT_texture_filter_anisotropic` exists.
- **Light** (`LightSmoother`): exponential smoothing, 300 ms time constant; the first valid estimate is taken as is.
- **Relocalisation** (`SightingStabilizer` in `ArSessionCoordinator`): a reference-image sighting locks a ghost only after 3
  sightings within 3 cm / 6°, at their average; a jump restarts the wait; a waiting sighting is re-offered every 150 ms
  (platforms only re-report changes), and the ticker stops when nothing waits.

### Experience
- `designsystem/Feedback.kt` (`GhostHaptics`): success (saved, placed, found), reject (errors, wrong PIN), toggle, tick
  (segmented choices), pick-up (AR selection). `ToggleRow`/`SegmentedChoice` use `toggleable`/`selectable` semantics and a 48 dp
  minimum height.
- Accessibility is enforced by `Phase10FlowTest.everyMainScreenPassesTheAccessibilityAudit`: every clickable node on the main
  screens has a name and a ≥ 48 dp touch area; repeated at font scale 1.6.

### Release
- Version: `gradle.properties` (Android) = `iosApp/project.yml` (iOS), checked by a test with the CHANGELOG entry.
- Android build types `debug` / `qa` (release code, debug key, `.qa` id, no duplicate unit tests) / `release` (R8, shrunk
  resources, v2+v3 signing from `keystore.properties` or `GHOSTNOTES_*` variables, native symbol tables; bundle splits).
- Launch: Android 8–11 window background `splash_window` (mark on the app colour), Android 12+ `values-v31` splash attributes;
  iOS `UILaunchScreen` with `LaunchLogo`. Icons: adaptive icon (Android), `AppIcon.appiconset` (iOS, 1024 px, no alpha),
  Play icon and feature graphic (`docs/store`, generated by `docs/store/make_artwork.py`).
- iOS `PrivacyInfo.xcprivacy`: no tracking, no collected data; required-reason APIs actually used (disk space E174.1,
  system boot time 35F9.1), from an audit of the iOS sources.
