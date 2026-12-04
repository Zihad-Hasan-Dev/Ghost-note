# Phase 10 Report — Premium Polish, Optimisation and Release

**Date:** 2026-12-04 · **Version:** 1.0.0 (10) · **Database schema:** v8 (indexes only) · **Status:** release candidate, implemented
and tested on the JVM (real SQLite, real files, Robolectric driving the real Android app; iOS Kotlin compiled). **Not run on a
physical device** (no phone available, the emulator cannot start for lack of disk space, iOS needs a Mac) — see the device
checklist in [`QA.md`](QA.md).

Plan: [`PHASE10_PLAN.md`](PHASE10_PLAN.md). Architecture: [`ARCHITECTURE.md` → Polish, optimisation and release](ARCHITECTURE.md#polish-optimisation-and-release-phase-10).
Release: [`RELEASE.md`](RELEASE.md), [`INSTALL.md`](INSTALL.md), [`PRIVACY.md`](PRIVACY.md), [`store/LISTING.md`](store/LISTING.md), [`CHANGELOG.md`](CHANGELOG.md).

"E2E" = `Phase10FlowTest` (Robolectric, the real app). "JVM" = `Phase10DataTest`. "Unit" = `Phase10Test` (shared, also compiled
for iOS) and the sharedUi tests `AmbientMotionTest`, `ArStatusLineTest`.

---

## Requirement-by-requirement audit

### Visual refinement — "review and improve every screen"
| Requirement | What was done | Verified |
|---|---|---|
| Layout | Every main screen re-checked at 393 × 852 dp, 320 × 568 dp (small phone), 1280 × 800 dp (tablet, navigation rail, 720 dp readable width) and at font scale 1.6; `ToggleRow` / segmented choices got a 48 dp minimum height | E2E screenshots `100_`–`109_` reviewed; tablet width asserted |
| Typography | Checked at 1.6× font scale: nothing clipped on Explore, Library, Settings, Create | E2E `largeFontsKeepTheMainScreensUsable` + screenshots |
| Spacing / colours / icons / hierarchy | One design system unchanged (palette of the prompt); new screens and texts use its tokens; Permissions now shows the Notifications permission with its icon | Review of screenshots |
| Transitions | Existing navigation and studio transitions kept; no new decorative motion | — |
| Loading / empty / error states | Existing states kept; About, Permissions and studio texts that still described earlier phases ("Phase 1 · Foundation", "Not used in this build yet", "AR placement comes in Phase 3") rewritten; the unused "Not built yet · Phase N" component removed | `grep` for phase texts in UI: none left |
| Feedback | Haptics (`GhostHaptics`): saved, placed/found (success), errors and wrong PIN (reject), switches (toggle on/off), segmented choices (tick), AR selection (pick-up); battery-saver indicator in Settings; AR status line (fps, depth, occlusion) | Compiles on Android and iOS; indicator and status line tested (E2E, Unit) |
| Accessibility | Automated audit: every clickable element on Explore, Map, Create, Library, photo details, Settings, Security, Backup, Storage, Privacy and the text studio has a name and a ≥ 48 dp touch area; repeated at font scale 1.6; toggles expose switch state (`toggleable`), choices radio state (`selectable`) | E2E `everyMainScreenPassesTheAccessibilityAudit`, `largeFonts…` |

### AR refinement
| Requirement | What was done | Verified |
|---|---|---|
| Tracking stability | Relocalisation waits for a steady sighting (3 within 3 cm / 6°) and uses the average; a jump restarts the wait | Unit (stabiliser, coordinator), E2E `ArFlowTest`/`ArExploreFlowTest` still relocalise exactly |
| Object positioning | Same averaging (the first recognition frame is the least accurate) | as above |
| Rendering quality | 4× MSAA (with a fallback chooser; off on low-tier devices); anisotropic filtering of card textures; card texture size by tier | Compiles; not run on a GPU |
| Visual occlusion where supported | ARCore Depth API: per-pixel soft occlusion of cards, halos, frames and 3D objects (GLSL mirrors the tested `DepthOcclusion`), stale depth ignored, setting "Hide behind real objects"; ARKit: people occlusion on A12+ (scene-mesh occlusion not implemented on iOS) | Unit (maths); shaders and ARKit not run |
| Lighting | Light estimate smoothed (300 ms) instead of flickering with exposure | Unit |
| Shadows | Existing contact shadows follow the smoothed light | — |
| Performance | Camera configuration chosen per device (depth sensor, ≤ 30 fps, image size by tier); 3D level of detail | Unit (chooser, simplifier) |
| Anchor recovery | Steady-sighting locking; re-offer loop for still images; session-change cleanup | Unit + E2E |
| Interaction responsiveness | Haptic confirmation on selection/placement; AR idle pause never during placement | Unit (`ArIdlePolicy`) |

### Performance
| Requirement | What was done | Verified |
|---|---|---|
| Reduce unnecessary recompositions | The ambient background used an infinite 60 fps animation on every screen; it now steps 8×/s, read only in the draw phase (no recomposition), and stops with Reduce motion or battery saver | UI `AmbientMotionTest`; E2E battery test |
| Optimise database queries | Schema v8: indexes for every foreign-key column (deletes of ghosts, places and stops scanned whole tables) and for the Memories order; partial index for open visits | JVM: every FK indexed (schema-driven), `EXPLAIN QUERY PLAN` of hot queries, v7 → v8 migration with data |
| Optimise image loading | Picture cache bounded in bytes (was 48 pictures of any size) and sized per device; concurrent requests for the same picture share one decode | E2E memory test; Unit `SizedLruCache` |
| Compress media appropriately | Checked: photos are already re-encoded by the platform pickers (≤ 2048 px JPEG, metadata removed), renders 1600 px, audio AAC 128 kbit/s, backups content-addressed. Added: AR textures 512 px on low-tier devices; 3D level of detail | Review + Unit |
| Avoid memory leaks | Caches have bounds and respond to memory pressure; the map tile cache unregisters with its screen; AR session closed 2 min after leaving; app-scope work cancelled on terminate (Phase 9) | E2E memory test |
| Optimise 3D assets | `MeshSimplifier` (vertex clustering, bisection to a per-device triangle budget: 20 k / 60 k / 120 k), colours kept, file unchanged | Unit |
| Manage AR session lifecycle | Existing pause/resume/close kept; new idle pause after 3 min without a touch (Resume AR) | Unit policy; code path = the existing viewport disposal |
| Reduce unnecessary battery usage | Battery saver → no decorative/AR animation, balanced GPS for slow requests; 30 fps camera; ambient background 8×/s; AR idle pause | E2E battery test, Unit |
| Handle low-memory devices | Device tiers (Android Go, < 3.5 GB, small heap, ≤ 4 cores → LOW): smaller caches, textures, camera images, no MSAA; `onTrimMemory` / iOS memory warnings trim every cache | Unit tiers/budgets; E2E `onTrimMemory` |

### Device compatibility
| Requirement | What was done | Verified |
|---|---|---|
| Different Android screen sizes | Small phone, standard phone, landscape, tablet | E2E (+ earlier landscape tests) |
| Different Android performance levels | Tiered budgets | Unit (no real low-end device) |
| ARCore-compatible and incompatible devices | Compatible: scripted engine E2E (AR flows). Incompatible: explanation, everything else works | E2E — **not on real devices** |
| Different camera configurations | Chooser over the configurations ARCore offers (depth sensor, fps, sizes, facing) | Unit — **not on real cameras** |
| iOS integration and device compatibility | iOS Kotlin compiles for `iosArm64` and `iosSimulatorArm64`; app icon, launch screen, privacy manifest, release config | Compile only — **no Mac, not linked or run** |

### Quality assurance — "create a comprehensive test suite"
Every item of the prompt's list is mapped to tests in [`QA.md`](QA.md) (creating, saving, editing, deleting, database recovery,
import/export, offline, location and camera permissions, AR tracking, relocalisation, lifecycle, background/foreground, battery,
media corruption), plus the manual device checklist and device performance targets.

### Release preparation
| Requirement | Delivered |
|---|---|
| Application icons | Android adaptive icon (with monochrome layer, existing); Play 512 px icon and 1024 × 500 feature graphic; iOS 1024 px `AppIcon` (no alpha); generator script `docs/store/make_artwork.py` |
| Splash screen | Android 12+ system splash (`values-v31`), Android 8–11 launch window with the mark, iOS launch screen with `LaunchLogo`; then the in-app startup screen |
| App metadata | `fastlane/metadata/android/en-US` (title, short/full description, release notes, icon, feature graphic); `docs/store/LISTING.md` (category, rating, Data safety and App Privacy answers, permission declarations); iOS `ITSAppUsesNonExemptEncryption`, `PrivacyInfo.xcprivacy` |
| Version management | 1.0.0 (10) on both platforms from one place, checked by a test with the changelog |
| Build configurations | `debug`, `qa` (minified release code, debug key, side by side, no duplicate tests), `release` (R8, shrunk resources, v2+v3 signing, native symbols, bundle splits); iOS Release config (dSYM, `-O`) |
| Release signing instructions | `RELEASE.md`: keytool, `keystore.properties` / environment variables, apksigner, Play App Signing, iOS archive |
| Privacy documentation | `PRIVACY.md` (policy), store privacy answers, iOS privacy manifest |
| Installation instructions | `INSTALL.md` (Android APK/Play, iOS, moving phones, uninstalling) |

---

## 1. Completed features
Everything in the audit above.

## 2. New files
- **shared:** `core/DeviceProfile.kt` (DeviceTraits/Profile, PerformanceBudget, PowerMonitor, MemoryPressure, MotionPolicy, SizedLruCache),
  `domain/model3d/MeshSimplifier.kt`, `domain/spatial/ar/ArRefinement.kt` (DepthOcclusion, LightSmoother, CameraConfigChooser,
  SightingStabilizer, ArIdlePolicy), `platform/AndroidDeviceProfile.kt`, `platform/IosDeviceProfile.kt`, `sqldelight/.../7.sqm`, `databases/8.db`
- **sharedUi:** `designsystem/Feedback.kt`
- **androidApp:** `res/values-v31/themes.xml`, `res/drawable/splash_window.xml`
- **iosApp:** `Assets.xcassets/AppIcon.appiconset`, `Assets.xcassets/LaunchLogo.imageset`, `PrivacyInfo.xcprivacy`
- **Tests:** `Phase10Test`, `Phase10DataTest`, `Phase10FlowTest`, `AmbientMotionTest`, `ArStatusLineTest`
- **Docs/store:** `PHASE10_PLAN.md`, this report, `CHANGELOG.md`, `RELEASE.md`, `INSTALL.md`, `PRIVACY.md`, `QA.md`, `store/` (LISTING, artwork, script), `fastlane/metadata/…`

## 3. Modified files
Engines and renderers: `ArCoreEngine` (camera config, MSAA chooser, occlusion flag, budget), `ArCoreRenderer` (depth texture, occlusion
shaders, light smoothing, anisotropy), `ArKitEngine` (people occlusion, live toggle), `ArSessionCoordinator` (stabiliser),
`ArEngine.kt` (`ArDisplayOptions.occlusion`, `ArFrameInfo.occlusionActive`); `AndroidLocationProvider` (balanced GPS in saver);
`ModelBaker` (mesh trim); `AppSettings` (`arOcclusion`); `SharedModule`, `AndroidPlatformModule`, `IosPlatformModule` (DI, memory
warnings); `GhostNotesApplication` (`onTrimMemory`); schema `.sq` files. UI: `Components` (background, toggles, segments, removed
PhaseNotice), `GhostNotesApp` (battery saver → reduced motion), `MediaLoader`, `ModelLoader`, `UiModule`, `ArScreen` (idle pause,
haptics, status), `ArOverlay` (occlusion toggle, status line), `ArViewModel`, `ArViewport` (texture tier), `MapScreen`/`MapRendering`
(tile trim), `SettingsScreen`, `SecurityScreens`, `StudioUi`, `AboutScreen`, `PermissionsScreen`. Build: `androidApp/build.gradle.kts`,
`gradle.properties`, `themes.xml`, `.gitignore`, `iosApp/project.yml`, `Info.plist`. Tests updated for v8 and the stabiliser:
`ArCoordinatorTest`, `Phase7DataTest`, `Phase8DataTest`, `AppSmokeTest`, `ScreenshotTest`. Docs: `ARCHITECTURE.md`, `README.md` (also
removed garbled UTF-16 text at its end).

## 4. Dependencies added
**None.** Haptics use Compose's `HapticFeedback`; power and memory use platform APIs; the simplifier and refinements are plain Kotlin.
The artwork script needs Pillow only when artwork is regenerated (its output is committed).

## 5. Tests performed
TEST_RESULTS

## 6. Build status
BUILD_STATUS

## 7. Known bugs
KNOWN_BUGS

## 8. Remaining limitations (honest list)
- ⚠ **No physical-device run, on any platform, for the whole project.** New in Phase 10 and never executed on hardware: the depth
  occlusion shaders, the MSAA config chooser, anisotropic filtering, ARCore camera-config selection, ARKit people occlusion, battery
  saver broadcasts on a real device, haptics. Each falls back safely (no occlusion, default config, no MSAA) if it fails, but that
  too is untested on hardware. Run the checklist in `QA.md` first.
- iOS: compiled, never linked or run; the asset catalog, launch screen and privacy manifest were written by hand and not opened in Xcode.
- iOS occludes only people (no LiDAR scene-mesh occlusion of walls and furniture).
- Performance targets in `QA.md` (start time, fps, idle CPU) are targets, not measurements.
- No baseline profile / macrobenchmark (needs a device).
- Store screenshots must still be taken (test screenshots exist, but store-quality ones need real content on a device).
- The privacy policy needs a public URL and a contact address before store submission.
- Not signed: no release keystore exists here (by design); `assembleRelease` builds unsigned until one is configured.

## 9. Next phase readiness
Phase 10 is the last phase. The project is a **release candidate pending device testing**: install the `qa` build on an ARCore
phone and a non-ARCore phone (and build on a Mac for iOS), run `QA.md`, then sign and publish following `RELEASE.md`.
