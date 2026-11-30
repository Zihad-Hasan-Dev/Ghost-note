# Phase 5 Report — Personal Map and Location Engine

**Date:** 2026-11-30 · **Version:** 0.5.0 (5) · **Database schema:** v4 · **Status:** implemented and tested on the JVM (Robolectric renders the real map from real OpenFreeMap tiles); **not yet run on a physical device** (see ⚠).

Plan: [`PHASE5_PLAN.md`](PHASE5_PLAN.md). Architecture: [`ARCHITECTURE.md` → Personal map and location engine](ARCHITECTURE.md#personal-map-and-location-engine-phase-5). Screenshots `38_`–`46_` in `androidApp/build/screenshots/` (copied to [`screenshots/`](screenshots/)).

---

## Requirement-by-requirement audit

"E2E" = Robolectric tests driving the real app (`MapFlowTest`): screens, view models, tile service, SQLite, files and the renderer, with real vector tiles of west Dhaka fetched once from OpenFreeMap into test resources. Only hardware and the network are scripted (GPS, compass, AR device, tile server, the device's maps app). "JVM" = shared tests on real SQLite/files. "Unit" = shared logic tests. "⚠ device" = written and compiled, not executed on a phone.

### Map interface
| Requirement | Implementation | Verified |
|---|---|---|
| Interactive map | Own vector-tile map (common Compose): OpenMapTiles data styled in the app palette; roads, water, parks, landuse, buildings, rail, boundaries; parent tiles stand in while children load | E2E (renders real tiles; screenshots 38, 39, 45) · ⚠ device |
| Current location | Dot, GPS error circle, compass cone; grey when the fix is stale; "Centre on my location" | E2E |
| Saved object markers | Tappable composable markers by type; ring colour = placed in AR / GPS only; screen-reader text with distance | E2E |
| Location clusters | `MarkerClusterer` at half-zoom steps; tap zooms to the members, or opens the ghost if they cannot be separated | Unit + E2E (3-ghost cluster splits when tapped) |
| Zoom | Pinch around the fingers, double-tap, + / − buttons, "Show everything" | Unit (`zoomAround` keeps the focus point) + E2E (buttons) |
| Pan | Drag with fling, one gesture loop with pinch; touches stop animations | E2E (drag in "fix position") · ⚠ device (fling feel) |
| Search | Places, ghosts (title/description), groups, collections, names from stored map tiles (offline), coordinates (decimal, hemispheres, DMS); results sorted by relevance then distance | Unit + E2E (place, coordinates, Bengali suburb name from tiles) |
| Map layers | Street map, buildings, labels, ghosts, places, GPS accuracy, visit history shading, offline areas; saved in settings | E2E (ghosts off/on) + unit (settings round-trip) |
| Location details | Panels for a ghost, a place, a dropped pin; full place screen (coordinates, radius, ghosts here, visits) | E2E (screenshots 39, 44) |
| Honest offline tiles | Street map off by default, asked once; status pill only says "stored on your device" when every visible tile is in the store | E2E ("Offline map: this view is stored on your device" after download, with the network off and no requests) |

### Discovery
| Requirement | Implementation | Verified |
|---|---|---|
| Nearby object search | "Nearby" panel through `DiscoveryEngine` (geohash index), within the map's filters | E2E (100 m → 1 ghost, 1 km → all) |
| Distance filters | Nearby radius chips (100 m…5 km, any) and the "Distance from you" filter | Unit + E2E |
| Category filters | Place categories (Home, Work & study, Food & drink, Park & nature, Culture, Shopping, Sport, Transport, Travel, Other): ghosts inside places of those categories | Unit + E2E |
| Object type filters | All seven types | Unit + E2E (one type, two types) |
| Collection filters | Collections (new in this phase, minimal: create, rename, delete, add/remove from a ghost's details) | Unit + JVM + E2E |
| Location-based search | Nearby measured from me, the map centre, or the selection ("Ghosts near here" on a dropped pin); search sorted by distance | Unit + E2E |
| Navigate to a saved object | Guide screen: compass arrow with its uncertainty, distance, direction, walking time, phases (far / AR range / arrived); "Directions in maps app" hands only the destination to the device's maps app | Unit (`GuidanceModel`) + E2E (screenshot 42, maps app receives "Bench note") · ⚠ device (compass, external app) |

### Location management
| Requirement | Implementation | Verified |
|---|---|---|
| Saved locations | Long-press or a ghost's spot → place editor (name, description, category, group, radius 10 m–2 km, "use my location") | JVM + E2E |
| Location labels / descriptions | Name and description, validated (lengths) | JVM + E2E |
| Location history | Day-by-day timeline: visits and ghosts left (with their place); clear history | E2E (screenshot 46) |
| Custom location groups | Create, rename, delete (places kept); filter and search by group | JVM + E2E |
| Revisit history | `VisitTracker` (arrive/leave with hysteresis, stale visits closed, poor fixes ignored, setting); per place: count, last visit, each visit's time and length, "Here now" | Unit + JVM + E2E (walk away and back → "Arrived at Tea stall", 1 visit) |

### Hybrid map and AR integration (selecting an object on the map)
| Requirement | Implementation | Verified |
|---|---|---|
| View its details | "Details" → object screen; "Show on map" back from details | E2E |
| See its geographic position | Coordinates ± recorded accuracy, distance and direction from you, place it belongs to; accuracy layer | E2E |
| Navigate toward it | "Guide me" | E2E |
| Open AR exploration | "Find in AR" (focuses it in the AR view: exact if placed in AR, direction marker otherwise) | E2E (AR session starts) |
| Attempt spatial relocalization | "Find in AR" runs the Phase 3/4 relocalization; the panel shows the resolver's status (Approximate / Needs your help / Too far for AR) | E2E (status shown) · ⚠ device |
| Manually restore placement | "Re-place in AR" (AR placement again) and "Fix map position" (drag the map under a cross; only the GPS layer changes, AR anchor and surface images kept, ≤ 500 m) | JVM + E2E (moved by the drag, anchor and references unchanged) |

### Deliverable: "A complete personal geographic and spatial discovery system"
Built and usable end to end on the JVM. ⚠ Not yet seen on a phone: real touch feel, HttpURLConnection/NSURLSession against tiles.openfreemap.org from the app (the Android client is tested against a local HTTP server; the URL and tiles were checked with curl), the compass on the guide, and opening the maps app.

---

## 1. Completed features
Everything in the audit, plus: offline map areas (estimate, OpenFreeMap's limits enforced, 4 parallel workers shared with the live map, pause/resume, interrupted downloads marked paused at startup, delete, "Show on map"); map storage dashboard (tiles, pinned, names; clear cache keeps areas); map section in Settings; landscape layout (panels on the right, the map slides a selected item out from under the panel); arrival notices ("Back at Tea stall: your 3rd visit").

## 2. New files
- **shared/commonMain:** `domain/map/WebMercator.kt`, `VectorTile.kt`, `MapStyle.kt`, `MapClustering.kt`, `MapTiles.kt`, `MapQuery.kt`, `Guidance.kt`; `domain/places/Places.kt`, `VisitTracker.kt`; `data/repository/SqlPlacesRepositories.kt`, `SqlMapTileStore.kt`; `platform/NetworkServices.kt`; SQL `Places.sq`, `Collections.sq`, `MapTiles.sq`, `3.sqm`, schema snapshot `databases/4.db`
- **shared/androidMain:** `platform/AndroidNetwork.kt` · **shared/iosMain:** `platform/IosNetwork.kt`
- **sharedUi:** `feature/map/GhostMapView.kt`, `MapRendering.kt`, `MapPanels.kt`, `MapViewModel.kt`, `OfflineMapsScreen.kt` (and `MapScreen.kt` rewritten); `feature/guide/GuideScreen.kt`; `feature/places/PlacePresentation.kt`, `PlaceEditorScreen.kt`, `PlacesScreens.kt`
- **Tests:** `shared/commonTest/.../MapTest.kt`, `shared/androidHostTest/.../Phase5DataTest.kt`, `androidApp/test/.../MapFlowTest.kt`; fixtures `androidApp/src/test/resources/tiles/*.pbf` (22 real OpenFreeMap tiles, ODbL © OpenStreetMap contributors), `shared/src/androidHostTest/resources/tiles/14-12300-7077.pbf`
- **Docs:** `PHASE5_PLAN.md`, this report

## 3. Modified files
`AppError.kt` (`Network`), `AppSettings.kt` (street map consent, layers, last camera, record visits), `Repositories.kt` + `SqlGhostComposer.kt` (`adjustGeoPosition`), `MediaFileStore.kt` (unique temp files: bug 4), `SqlDatabaseInfo.kt`, `AppInitializer.kt` (map maintenance), `SharedModule.kt`, `AndroidPlatformModule.kt`, `IosPlatformModule.kt`; `LocationState.kt` (`onFix`), `GhostIcons.kt`, `Routes.kt`, `AppShell.kt`, `UiModule.kt`, `ObjectDetailScreen.kt` (collections, show on map, guide), `SettingsScreen.kt`; `AndroidManifest.xml` (`INTERNET`, `usesCleartextTraffic=false`); tests `TestSupport.kt` (fake tile server, maps app, movable GPS), `AppSmokeTest.kt`, `ScreenshotTest.kt`, `RepositoryTest.kt`, `SpatialPlacementServiceTest.kt` (schema v4); `gradle.properties` (0.5.0 / 5); `ARCHITECTURE.md`, `README.md`.

## 4. Dependencies added
**None.** Map rendering, protobuf decoding and styling are own code; HTTP is `HttpURLConnection` / `NSURLSession`; gzip is `java.util.zip` / Foundation. **New external service:** OpenFreeMap (no account, no key), used only while the user has the street map on, within its published rules for apps.

## 5. Tests performed
| Suite | Count | Phase 5 coverage |
|---|---|---|
| `shared` (common logic + JVM SQLite) | **196** (44 new) | projection round trips, tile for a known place, tile counts vs lists, metres per pixel, pan/zoom keeping the fingers' point fixed, visible tiles cover the screen, antimeridian, fitting; MVT decoding (layers, tags, zigzag, buffer coordinates, empty tile, broken data rejected); style buckets, order, labels owned by their tile, upright road names, building switch, widths by zoom; clustering (split by zoom, deterministic, inseparable); every filter dimension and their combination; search ranking across places, ghosts, groups, collections, map names, coordinates (7 formats, invalid ones refused); guidance (phases, arrow vs heading, ETA); visit tracker (arrive, touch, hysteresis, leave, stale visits, poor fixes, setting); map settings round-trip; tile service (map off = no request, fetch + store + name index + User-Agent, 404 = empty tile, offline back-off, ≤ 4 parallel requests, damaged tile dropped, TileJSON parsing). JVM SQLite: places/groups validation and cascade, visits, collections membership and cascade, **GPS correction keeps the AR placement**, tile store LRU with pinned areas and self-healing, offline name search with literal `%`/`_`, **a real OpenFreeMap tile decoded and styled**, gzip, **offline area download within the limits and offline use afterwards**, pause/resume/interrupted, **`AndroidHttpClient` against a local HTTP server**, **migration of a v3 database with data**, parallel atomic writes (bug 4) |
| `sharedUi` | **10** | unchanged |
| `androidApp` Robolectric | **22** (6 new in `MapFlowTest`) | street map from real tiles, cluster → split → select → guide (maps app receives the destination) → details → show on map → AR; filters (type, collection, category, group, two types), nearby by distance, search (place, coordinates, Bengali suburb name from stored tiles), layers; long-press → place editor with category and new group → place chip → walk away and back → visit → Places → place detail (1 visit, here now, ghost here) → location history; download area → Offline maps "Ready offline" → street map off + network off → "stored on your device", no requests; fix map position keeps the AR anchor and surface image; landscape panel. Phase 1–4 tests updated for the new Map tab and schema v4 |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification (v1→v4); iOS Kotlin compile (`iosArm64`, `iosSimulatorArm64`) for `shared` and `sharedUi` |

**Total: 228 automated tests, 0 failures** in the final build. Screenshots `38_`–`46_` were reviewed; bugs 1 and 7 were found that way.

Flaky test note (honest): in two of three full builds one older Robolectric test timed out under load (`StudioFlowsTest` audio save once, `ArFlowTest` waiting for a short-lived "locked" notice once). Both pass when run alone (ArFlowTest twice in a row) and in the final full build. They wait on timing, not on Phase 5 code.

## 6. Build status
`./gradlew build`: **BUILD SUCCESSFUL** (final run; earlier runs executed every task: shared + sharedUi tests, lint, migration check, R8 release, iOS compiles all passed).
- `androidApp-debug.apk` and `androidApp-release-unsigned.apk` (R8) built.
- Release APK permissions (aapt2): location (fine, coarse), camera, microphone, **`INTERNET` (new, map tiles only)**, and the AndroidX-internal receiver permission. Cleartext HTTP disabled.
- iOS framework link tasks are skipped (need macOS). No iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase:
1. **Street tiles were loaded but not drawn** until something else redrew the map (the canvas did not observe tile arrivals reliably). The map now recomposes on tile arrival; its accessibility description reports whether the street map is shown.
2. **Tiles requested just before turning the street map on stayed "missing"** (a stale answer arrived after the retry). Answers from before a retry are discarded and asked again.
3. **"Show on map" from a ghost's details reopened the details** (the Map tab's saved back stack). It now returns to the Map under it.
4. **Concurrent file writes shared one temp file** when files had the same name in different folders (`…/7.mvt` at several zooms during a download): on Windows the move hung; on a phone two tiles could have swapped contents. Temp names are now unique per write (regression test).
5. **The UI's tile loads held the shared network slots while waiting for the UI thread**, stalling downloads whenever the UI thread was busy. Tile loading now runs entirely off the UI thread.
6. **A `return` out of Compose's inline `key {}` produced invalid bytecode** (`ClassFormatError` at runtime). Rewritten without it.
7. **Portrait: the bottom panel covered the lower part of the Filters sheet** ("Clear all filters" untappable); **landscape: the side panel covered the centre of the map**; **the arrival notice blocked taps**; zoom buttons overlapped open sheets; the attribution was hidden under the panel; the search placeholder wrapped; the guide said "360°" and "± 180°" when you are within GPS error. All fixed (found by tests and screenshot review).

## 8. Remaining limitations (honest list)
- ⚠ **No physical-device run** (Android or iOS). iOS is compiled only (no Mac): `IosHttpClient`, `IosExternalNavigator`, iOS gzip are compiled, not executed.
- **No offline routing or address geocoding.** Guidance is a straight line (labelled); street directions are handed to the device's maps app. Place search covers your own data and names in tiles stored on the device; there is no online geocoder (it would send what you search for).
- **No map rotation or tilt**: the map is north-up; the compass cone shows your heading.
- **Labels**: road names are straight along one segment (not curved along the road); POI labels only at high zoom.
- **Vector data stops at zoom 14** (OpenFreeMap): closer zoom levels enlarge z14 geometry.
- **Visits are recorded only while the app is open with location on** (no background location, by design; Android and iOS restrict background location without a dedicated permission).
- **Collections are minimal** (create, rename, delete, membership, map filter); the library's organisation is Phase 6.
- **Tile style/version**: OpenFreeMap updates its data weekly; cached tiles are refreshed after 90 days when online.

## 9. Next phase readiness
Ready for **Phase 6 (Ghost library and organisation)**: collections and their membership table exist; `MapGhost`/`MapQuery` filtering and `MapSearch` scoring can back library sections and search; places give each ghost a "physical location" name for its information panel.

## How to test on a device
1. Connect a phone (or free disk space for the emulator). `./gradlew :androidApp:assembleDebug`, then `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. Open **Map**. Answer the street-map question ("Turn on street map"). Check tiles load around you, pinch/drag/fling/double-tap, labels stay upright and do not overlap.
3. Create a few ghosts nearby (Create tab, location tag on). Back on the Map: markers, clusters when zoomed out, tap one → panel → **Guide me** (turn around: the arrow follows the compass) → **Directions in maps app** (opens your maps app).
4. Long-press the map → **Save as place** with a category and a new group. Walk 100 m away and come back with the Map open: "Arrived at …"; Places → the place shows 1 visit.
5. **Download this area**, then turn on flight mode and turn the street map off: the pill says the view is stored; the map still draws. Offline maps shows size and status.
6. Select a ghost placed in AR → **Fix map position** → drag → **Save position here**; then **Find in AR** still recognises its surface.
7. Logcat tags: `MapTiles`, `TileStore`, `OfflineMaps`, `Visits`, `Http`.
