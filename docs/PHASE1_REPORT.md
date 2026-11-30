# Phase 1 Report — Foundation and Core Architecture

**Date:** 2026-11-29 · **Version:** 0.1.0 (1) · **Status:** Complete. Two items could not be
run in this environment (marked ⚠ below).

Screenshots, rendered from the real app by the test suite: [`docs/screenshots/`](screenshots/)

---

## 1. Completed features

| # | Phase 1 requirement | Where | Verified by |
|---|---|---|---|
| 1 | Cross-platform architecture | `shared` (logic) · `sharedUi` (Compose MP) · `androidApp` · `iosApp` | full build |
| 2 | Android application target | `androidApp` (minSdk 26, target/compile 37) | debug + R8 release APKs build; Robolectric E2E |
| 3 | iOS target / integration foundation | `iosArm64` + `iosSimulatorArm64` targets, `GhostNotesKit` framework, Swift app, XcodeGen spec, Info.plist with permission strings | all iOS Kotlin **compiles** (main + test) ⚠ link/run needs a Mac |
| 4 | Shared Kotlin architecture | core / domain / data / platform / app / di packages, interfaces in common, native implementations per platform | common metadata compile |
| 5 | Navigation | 5 type-safe top-level routes plus 5 detail routes; bottom bar on phones, navigation rail at ≥ 600 dp | E2E test visits every destination; portrait and landscape screenshots |
| 6 | Design system | palette tokens (exact prompt colours), typography, shapes, spacing, 26 custom line icons, 19 components (cards, pills, empty/error/loading states, phase notices, toggles…), animated atmosphere that respects Reduce motion | screenshots |
| 7 | Local database | SQLDelight: `ghost_object`, `placement`, `media_asset`, `app_setting`, indexes, foreign keys on every driver | 15 real-SQLite tests |
| 8 | Database migrations | versioned schema snapshot (`databases/1.db`), `verifyMigrations` in every build, header-based version read, automatic backup before migrating | migration check task + tests |
| 9 | Local media storage | atomic temp-file writes, SHA-256, integrity check (OK / missing / size / checksum), rollback if the DB insert fails, path-escape protection, interrupted-write cleanup, storage usage | 5 tests |
| 10 | App settings | units, discovery radius, location-tag default, reduce motion, verbose logging, onboarding; stored in DB, corrupt values fall back to defaults; Settings screen | tests + E2E |
| 11 | Permission management | `PermissionController` with Android (Activity Result, "denied permanently" detection, settings deep link, re-check on resume) and iOS (AVFoundation / AVAudioSession / Core Location) versions; Permissions screen | E2E (status display) ⚠ real prompts need a device |
| 12 | Error handling | `AppError` / `AppResult` / `appCatching` at every boundary; startup failure screen with Retry; per-screen error states; validation | tests incl. DB-open failure → Retry |
| 13 | Logging and diagnostics | Kermit → logcat/OSLog + in-memory ring buffer + rotating log file; crash recorder; Diagnostics screen (app, DB health, row counts, storage, AR capability, secure-store self-test, logs, last crash) | tests + screenshot |
| 14 | Lifecycle management | ViewModels survive configuration changes; lifecycle-aware GPS collection (stops in background); `AppLifecycleTracker` from ProcessLifecycleOwner / UIApplication; startup runs once; permission launcher registered in `onCreate` | tests |
| 15 | Dependency injection | Koin 4, one `initGhostNotes()` entry for both platforms, test override hook | E2E boots the real graph |
| 16 | Local data repositories | objects (CRUD, trash/restore, permanent delete with cascade), placements, media, settings, DB info | tests |
| 17 | Spatial data models | `Vector3`, `Quaternion`, `Pose`, `SpatialTransform`, `SpatialAnchorRef` + `AnchorPersistence`, `SurfaceKind`, `TrackingQuality`, `RelocalizationData`, `PlacementConfidence`, `PlacementStatus`, `Placement` | tests |
| 18 | Hybrid location architecture | GPS layer (`GeoFix`, geohash index, `DiscoveryEngine`) kept separate from the AR layer; `PlacementResolver` (Exact / Approximate / NeedsUserAssist / TooFar / Unavailable); `SpatialTrackingEngine` and `SpatialCapabilityChecker` interfaces; real ARCore and ARKit capability checks; Fused Location (with LocationManager fallback) and Core Location | 17 geo and hybrid tests |
| 19 | Automated testing foundation | `commonTest`, JVM SQLite tests, Robolectric E2E, screenshot tests, iOS test compilation | **70 tests, 0 failures** |

Phase 1 extras:
- The five primary destinations (Explore, Map, Create, Library, Settings) are all built.
- AR integration interfaces exist for both ARCore and ARKit.
- GPS and AR coordinates are separate types and separate columns.
- The app never pretends an AR anchor persists: a test checks that a stale session anchor is
  never reused.

**One small real feature end to end:** a *Quick note* (plain text, optional GPS tag) that is
saved to SQLite, listed in Library, discoverable in Explore by distance and direction, listed on
Map, shown in a detail screen with placement data, and permanently deletable. It exists to prove
the persistence and hybrid-location foundation works through the real UI. It is labelled as such,
and the Phase 2 studio replaces it.

Everything from later phases is **clearly labelled "Not built yet · Phase N"** in the UI and is
not imitated: the AR camera, map tiles, creation studios, organisation features and trash UI.

## 2. New files (114: 105 source/config/doc files + 9 screenshots)

The project folder was empty, so every file is new. Main ones:
- **Build:** `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, Gradle wrapper (9.6.0)
- **shared, common (22):** `core/{AppError,Infrastructure,AppLifecycle,Logging}.kt`, `domain/model/{GhostObject,MediaAsset}.kt`, `domain/spatial/{Geo,Spatial,HybridPositioning}.kt`, `domain/settings/AppSettings.kt`, `domain/repository/Repositories.kt`, `data/{Mappers}.kt`, `data/db/{DatabaseProvider,SqlDatabaseInfo}.kt`, `data/media/MediaFileStore.kt`, `data/repository/{SqlGhostObject,SqlPlacement,SqlSettings,FileMedia}Repository.kt`, `platform/PlatformServices.kt`, `app/AppInitializer.kt`, `di/SharedModule.kt`
- **SQL:** `GhostObject.sq`, `Placement.sq`, `MediaAsset.sq`, `AppSetting.sq`, `databases/1.db`
- **shared, android (6):** `AndroidPlatform.kt`, `AndroidLocationProvider.kt`, `AndroidPermissionController.kt`, `AndroidSecureStore.kt`, `ArCoreCapabilityChecker.kt`, `AndroidPlatformModule.kt`
- **shared, iOS (6):** `IosPlatform.kt`, `IosLocationProvider.kt`, `IosPermissionController.kt`, `IosSecureStore.kt`, `ArKitCapabilityChecker.kt`, `IosPlatformModule.kt`
- **sharedUi (22):** design system (`Theme`, `Components`, `GhostIcons`), navigation (`Routes`, `AppShell`), `GhostNotesApp`, `common/*`, screens and ViewModels for Explore, Map, Create, Quick note, Library, Object detail, Settings, Permissions, Diagnostics, About; `di/UiModule.kt`; iOS `MainViewController.kt`
- **androidApp:** `GhostNotesApplication.kt`, `MainActivity.kt`, manifest, theme, adaptive icon, data-extraction rules, `lint.xml`, ProGuard rules
- **iosApp:** `iOSApp.swift`, `ContentView.swift`, `Info.plist`, `Assets.xcassets`, `project.yml`
- **Tests (9 files):** `GeoTest`, `HybridPositioningTest`, `CoreTest`, `RepositoryTest`, `StartupAndStorageTest`, `TestSupport`, `PresentationTest`, `AppSmokeTest`, `ScreenshotTest`
- **Docs:** `README.md`, `docs/ARCHITECTURE.md`, `docs/PHASE1_PLAN.md`, `docs/PHASE1_REPORT.md`, `docs/screenshots/*.png`

## 3. Modified files

None. Nothing existed before Phase 1.

## 4. Dependencies (all stable releases, checked on Maven on 2026-11-29)

| Purpose | Library | Version |
|---|---|---|
| Build | Android Gradle Plugin · Kotlin · Gradle | 9.5.3 · 2.4.21 · 9.6.0 |
| UI | Compose Multiplatform · CMP Material3 | 1.12.2 · 1.9.0 |
| Navigation / lifecycle | JetBrains navigation-compose · lifecycle | 2.10.0 · 2.11.0 |
| Database | SQLDelight (runtime, coroutines, android/native/sqlite drivers) | 2.4.1 |
| DI / logging | Koin · Kermit | 4.2.2 · 2.2.0 |
| KotlinX | coroutines · serialization-json · datetime · io | 1.11.0 · 1.13.0 · 0.8.0 · 0.9.3 |
| Android | activity-compose · core-ktx · lifecycle-process · play-services-location · ARCore | 1.13.0 · 1.19.1 · 2.10.0 · 21.4.0 · 1.57.0 |
| Tests | kotlin-test · coroutines-test · JUnit · Robolectric · compose ui-test · androidx.test | 2.4.21 · 1.11.0 · 4.13.2 · 4.18.1 · 1.12.1 · 1.3.0 / 1.7.0 |

`compileSdk` and `targetSdk` are **37** because navigation-compose 2.10 and Compose 1.12 require compileSdk 37.

## 5. Tests performed

| Suite | Count | What it covers |
|---|---|---|
| `shared` common logic | 39 | haversine/bearing/destination, geohash reference vector, **covering cells never miss a point** (Dhaka, Reykjavík, Sydney, antimeridian), discovery sorting and radius, resolver (stale anchors, geo-only never Exact, unsupported device, uncertainty), confidence caps, AppResult/cancellation, content JSON incl. unknown future types, settings codec with corrupt values, distance formatting, log buffer, lifecycle tracker |
| `shared` real SQLite (JVM) | 22 | schema v1 + integrity, CRUD, validation, trash/restore, atomic object+placement transaction (forced mid-transaction failure rolls back), discovery through the real geohash index (excludes trashed objects), cascade delete of placements, media rows and files, media checksum/size/missing detection, media rollback on FK failure, path escape, temp cleanup, settings persistence, reopen persistence, startup success / **DB failure → Retry succeeds** / previous crash reported, header version read, log rotation, crash recorder, SHA-256 vectors |
| `sharedUi` | 6 | coordinate, byte and relative-time formatting, labels, the 5 destinations in order |
| `androidApp` Robolectric | 3 | **the real app** boots (Application → Koin → SQLite → startup gate), visits Explore / Map / Library / Settings / Diagnostics, creates a quick note through the UI, checks it is in SQLite, deletes it through the UI; renders 9 portrait and landscape screenshots |
| Static checks | — | Android lint: **no issues**; SQLDelight migration verification; iOS Kotlin compile for `iosArm64` and `iosSimulatorArm64` (main and test) |

## 6. Build status (`./gradlew clean build`, run 2026-11-29)

- `BUILD SUCCESSFUL`. 70 tests, 0 failures.
- `androidApp-debug.apk` (15.7 MB) and `androidApp-release-unsigned.apk` (2.6 MB, R8-minified) built.
- iOS framework **link** tasks were *skipped* (they require macOS). No iOS binary was produced.

## 7. Known bugs

No open bugs are known. Bugs found and fixed during this phase:
1. **Startup crash on database failure.** `AppInitializer` → settings repository opened the
   database during dependency injection, outside the error handling. The settings repository now
   opens the database lazily through `DatabaseProvider`. There is a regression test.
2. **Invisible text.** Titles drew in black on the dark background. The default content colour is
   now set in the theme and in cards. Found from the screenshots.
3. **iOS API mistakes** (`NSDate.timeIntervalSince1970` import, `CLAccuracyAuthorization` enum
   access, JVM-only `GlobalContext`). Found by iOS cross-compilation.
4. **Duplicate settings watcher** when Retry is pressed at startup.

## 8. Remaining limitations (honest list)

- ⚠ **Not run on a physical device or emulator.** The only emulator (`m4`) could not start: the
  drive has 6.5 GB free and the AVD needs 7.4 GB. Runtime behaviour was verified with Robolectric
  (the real app code on the JVM), not real hardware. Not yet seen on a device: real
  permission dialogs, a real GPS fix, the ARCore availability answer (faked in the JVM test,
  because Robolectric cannot bind the ARCore service), and the Keystore (use **Diagnostics →
  Run self-test** on a device).
- ⚠ **iOS has not been linked, built in Xcode or run.** All iOS Kotlin compiles. Linking the
  framework, generating the Xcode project, compiling Swift and running it need a Mac.
- No AR session, rendering or placement (Phase 3 by design). `UnavailableSpatialEngine` says so.
- No map tiles or interactive map (Phase 5). The Map tab lists geotagged ghosts.
- Schema is v1. The migration *pipeline* is in place and verified, but no real migration has run yet.
- Media storage is implemented and tested but not yet used by any screen (Phase 2 adds photos
  and audio).
- The release APK is unsigned (signing is Phase 10).

## 9. Next phase readiness

Ready for **Phase 2 (Creation Studio)**:
- `GhostContent` is a versioned sealed hierarchy: add `RichText`, `Strokes`, `Drawing`,
  `PhotoRef` and `AudioRef` subclasses with no schema change.
- `MediaRepository.store()` handles photo, audio and drawing files, with checksums and rollback.
- Microphone and camera permissions are already handled by `PermissionController`.
- `GhostObjectRepository.update()` exists for editing. `create`, `duplicate` (via create) and
  `delete` exist.
- The Create screen already lists the Phase 2 studios as clearly labelled placeholders, ready to
  be swapped for real screens.

## How to try it

1. Build: `./gradlew :androidApp:assembleDebug`, then `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. **Explore** shows a welcome card, AR support for your device (real ARCore check), camera
   permission, live GPS once allowed, and nearby ghosts.
3. **Create → Quick note**: write a title, keep "Tag with current location" on, then Save. You
   land on the detail screen with coordinates, accuracy, confidence and geohash.
4. **Library** lists it. **Map** lists it with its distance from you. Walk away and **Explore**
   shows its distance and compass direction, marked "Approximate".
5. **Settings**: change units or radius and the distances update. Turn on Reduce motion and the
   background stops drifting. Open **Diagnostics** to check DB health, row counts, storage and
   logs, and to run the secure-store self-test.
6. Rotate to landscape and the bottom bar becomes a side rail.
