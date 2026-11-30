# Phase 5 Plan — Personal Map and Location Engine

## Starting point (inspected)
- Map tab: a list of geotagged ghosts and a "Not built yet · Phase 5" notice. No map, no tiles, no `INTERNET` permission.
- Geographic layer: `GeoFix`, `Geohash`, `DiscoveryEngine` (indexed geohash cells), `PlacementResolver`, `HeadingProvider` (compass), `ExplorationModel`/`RadarMath`. AR hand-off: `ArRoute(placeObjectId, focusObjectId)`.
- Schema v3: `ghost_object`, `placement`, `media_asset`, `app_setting`, `style_preset`. No places, visits or collections.

## Key decision: the map renderer
| Option | Verdict |
|---|---|
| MapLibre Native (Android) + MapLibre iOS | Real and offline-capable, but a native view that cannot run on the JVM (no way to verify anything here: no phone, emulator blocked), and the iOS side needs CocoaPods/SPM on a Mac. |
| Raster tiles from tile.openstreetmap.org | OSM's tile policy forbids distributing an app on it and offline prefetching. |
| **Own Compose Multiplatform vector-tile renderer on OpenFreeMap tiles** | **Chosen.** OpenFreeMap is free, needs no key or account, and explicitly allows app offline downloads (≤ 3,000 tiles and ≤ 50 MB per user-started download, ≤ 4 parallel requests, unique User-Agent). Tiles are OpenMapTiles MVT (protobuf), max zoom 14. Decoding (protobuf) and styling are pure shared Kotlin; drawing is common Compose, so Android and iOS share it and it is testable end to end in Robolectric with real tiles (fixtures fetched once from OpenFreeMap). The style uses the Ghost Notes palette. No new dependency. |

HTTP: `HttpURLConnection` (Android) / `NSURLSession` (iOS) behind a `HttpClient` interface. The Android build gains `INTERNET` — used only for map tiles, only when the user turns on "Street map", with a clear explanation of what the tile server can see.

## Shared (commonMain)
- `domain/map/WebMercator.kt` — projection, `MapCamera`, `TileKey`, tile coverage, bounds, metres per pixel.
- `domain/map/VectorTile.kt` — MVT decoder (layers, features, tags, geometry commands).
- `domain/map/MapStyle.kt` — OpenMapTiles → draw buckets (fills, lines, dashes) and labels, per zoom.
- `domain/map/MapClustering.kt` — screen-space clustering at each zoom.
- `domain/map/MapTiles.kt` — tile source (TileJSON), `MapTileService` (memory → disk → network, dedupe, ≤ 4 parallel, back-off, network health), `OfflineRegionManager` (estimate, policy limits, download with progress, cancel, resume, delete), coverage checks.
- `domain/places/Places.kt` — `SavedLocation` (label, description, category, group, radius), `LocationGroup`, `LocationVisit`, `GhostCollection`, repositories.
- `domain/places/VisitTracker.kt` — arrive/leave state machine from the fixes screens already receive (no extra GPS, no background tracking).
- `domain/map/MapQuery.kt` — filters (distance from a centre, type, place category, collection, group, AR status, favourites), search (ghosts, places, groups, collections, offline place names, coordinates), nearby search through `DiscoveryEngine`.
- `domain/map/Guidance.kt` — distance, bearing, arrow angle from the compass, ETA, arrival.
- `GhostComposer.adjustGeoPosition` — correct the GPS position by hand without discarding AR data.
- Schema v4 (`3.sqm`): `saved_location`, `location_group`, `location_visit`, `ghost_collection`, `collection_member`, `map_tile`, `offline_region`, `offline_region_tile`, `map_place_name`, `map_source`.

## Platform
- Android: `AndroidHttpClient`, `AndroidExternalNavigator` (geo: intent, user-initiated), gzip; manifest `INTERNET`.
- iOS: `IosHttpClient` (NSURLSession), `IosExternalNavigator` (Apple Maps URL), zlib gunzip.

## UI (sharedUi)
- `feature/map/`: `GhostMapView` (tiles, labels, gestures with fling, double-tap, zoom buttons, scale bar, attribution, location dot + accuracy + heading cone, accuracy circles, saved-place rings, offline-area outlines, guide line, composable markers and clusters with semantics), `MapScreen` (search bar, layers, filters, discover panel, selection panels, long-press pin, "fix position" mode, consent card for online tiles, offline-coverage chip), `MapViewModel`.
- `feature/places/`: place editor, `LocationDetailScreen` (ghosts here, revisit history), `PlacesScreen` (places by group, groups), `LocationHistoryScreen` (visits + ghosts left, by day).
- `feature/map/OfflineMapsScreen`, `feature/guide/GuideScreen`.
- Object detail: collections, "Show on map". Settings: map section. Diagnostics: new tables.

## Risks
- Rendering performance: geometry merged into one path per style bucket per tile, paths cached; labels limited and collision-tested.
- Robolectric limits (bitmaps off the main thread): no bitmaps are used for tiles.
- No device: drawing is verified with Robolectric screenshots of real tiles; native HTTP and external navigation are compiled, the Android HTTP client is exercised against a local server in a JVM test.

## Tests
Unit (projection, MVT decode of real tiles, style, clustering, search parsing, filters, guidance, visit tracker, region limits), JVM SQLite (repositories, migration, tile store LRU + pinning, offline download with a fake server and its limits), Robolectric E2E (map with real tiles, markers, clusters, selection → details / guide / AR, filters, search, saved places, groups, visits, offline download and offline use, fix position), screenshots.
