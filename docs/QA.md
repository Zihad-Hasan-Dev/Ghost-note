# Quality assurance — Ghost Notes 1.0.0

`./gradlew build` runs everything automated below: shared logic tests (also compiled for iOS), real-SQLite JVM tests, Robolectric
end-to-end tests of the real Android app, the SQLDelight migration check v1→v8, Android lint and the iOS Kotlin compilation.

Legend: **Unit** = `shared/src/commonTest` · **JVM** = `shared/src/androidHostTest` (real SQLite and files) · **E2E** =
`androidApp/src/test` (Robolectric runs the real app: Activity, Compose UI, database; only hardware is faked).

## Automated coverage of the release test list
| Area (Phase 10 list) | Where | What is checked |
|---|---|---|
| Creating objects | E2E `StudioFlowsTest`, `AppSmokeTest`, `Phase8FlowTest` | every studio (text, handwriting, drawing, photo, audio, sticker, 3D) creates and saves a ghost |
| Saving objects | JVM `ComposerTest`, `RepositoryTest`; E2E studios | files and rows written in one transaction; reopening shows the same content |
| Editing objects | E2E `StudioFlowsTest`, `LibraryFlowTest` | edit → save → detail shows the change; organising does not change `updated_at` |
| Deleting objects | JVM `Phase6DataTest`, `Phase9DataTest`; E2E `LibraryFlowTest` | trash, restore, delete for good, secure delete leaves no text in the file |
| Database recovery | JVM `Phase9DataTest` | unopenable database → recovery state → restore while closed; salvage of readable rows |
| Database migrations | JVM `Phase5/6/7/8DataTest`, `Phase10DataTest` | old databases (v4…v7) migrate with data; backup taken first; migration check task |
| Database performance | JVM `Phase10DataTest` | every foreign key indexed; hot queries use their indexes (`EXPLAIN QUERY PLAN`) |
| Import and export | JVM `Phase9DataTest`; E2E `Phase9FlowTest` | encrypted export, merge into another device (idempotent), replace, damaged/newer files refused |
| Offline usage | E2E `Phase9FlowTest.everythingWorksOfflineAndNothingIsSent`; `MapFlowTest` | map, create, library, backup, export offline with zero requests |
| Location permissions | E2E `Phase10FlowTest.deviceWithoutArAndWithoutPermissions…`, `MapFlowTest`, `ArExploreFlowTest` | no permission → explanation and "Allow location"; granted → fixes used |
| Camera permissions | E2E `Phase10FlowTest` (same), `StudioFlowsTest`, `ArFlowTest` | no permission → "Allow camera"; photo studio explains refusal |
| AR tracking | Unit `ArSpatialTest`, `ExplorationTest`; E2E `ArFlowTest`, `ArExploreFlowTest` (scripted engine) | tracking states, placing, moving, locking, labels, radar, previews |
| Relocalisation | Unit `ArCoordinatorTest`, `Phase10Test` (stabiliser); E2E `ArFlowTest`, `ArExploreFlowTest` | reference sighting → steady → ghost at sighting ∘ offset; restart tracking; asking for help |
| AR refinements | Unit `Phase10Test` | occlusion visibility, depth linearisation, screen→depth mapping, light smoothing, camera-config choice |
| App lifecycle | E2E `Phase10FlowTest.backgroundForegroundAndRecreation…`, `Phase9FlowTest` | background → draft written; foreground and activity recreation keep studio state; relock after background |
| Background/foreground | same + Unit `Phase9Test` | app lock timing, AR session pause/resume through the viewport lifecycle |
| Battery behaviour | E2E `Phase10FlowTest.batterySaverStopsDecorativeMotionEverywhere`; Unit `Phase10Test`; UI `AmbientMotionTest` | battery saver → indicator, AR animations off and back on; policy for GPS and the background; AR idle pause |
| Memory | E2E `Phase10FlowTest.memoryPressure…`; Unit `Phase10Test` | `onTrimMemory` empties the caches, the app redecodes; byte-bounded LRU; tiers and budgets |
| Media corruption | E2E `Phase10FlowTest.aDamagedPhoto…`; JVM `Phase9DataTest`; Unit `Phase10Test` | truncated photo opens without a crash and Data health names it; damaged 3D files refused with a message |
| 3D optimisation | Unit `Phase10Test` | dense models simplified within budget, shape and colours kept |
| Accessibility | E2E `Phase10FlowTest.everyMainScreen…`, `largeFonts…` | named controls ≥ 48 dp on Explore, Map, Create, Library, details, Settings, Security, Backup, Storage, Privacy, text studio; again at font scale 1.6 |
| Screen sizes | E2E `Phase10FlowTest.smallPhone…` (320 × 568 dp), `tablet…` (1280 × 800 dp), landscape tests in `ScreenshotTest`, `ArFlowTest`, `MapFlowTest` | bottom bar vs navigation rail, readable width, no crash |
| AR-incompatible devices | E2E `Phase10FlowTest.deviceWithoutAr…` and every non-AR test (the fake reports "unsupported") | "AR not supported", everything else works |
| Release consistency | JVM `Phase10DataTest.theReleaseVersion…` | Android and iOS versions equal, CHANGELOG entry, iOS privacy manifest present |

## Not automated here — device checklist (run on the `qa` build before publishing)
Nothing in Ghost Notes has run on a physical device yet: no phone was available and the emulator could not start for lack
of disk space; iOS needs a Mac. These are the checks that only a device can do.

**Android — one ARCore phone with depth (e.g. a recent Pixel or Galaxy S) and one without ARCore:**
1. Install `androidApp-qa.apk`; first launch shows the splash then Explore; deny then allow each permission.
2. AR: place a note on a table and on a wall; move, rotate, resize, lock. Walk behind a chair: the ghost is hidden behind it
   (Settings → Hide behind real objects). Logcat `ArCoreEngine` shows the chosen camera config and "4× MSAA".
3. Close the app, reopen at the same place: the ghost is found again from its surface picture (it waits a moment until steady).
4. Leave AR untouched for 3 minutes → "AR paused to save battery" → Resume.
5. Battery saver on → Settings shows "Battery saver on · motion paused"; the background stops drifting; AR animations stop.
6. Photo, audio (record, play, speed), drawing, 3D model import (a large .glb) → library previews stay smooth.
7. Rotate the phone in every studio; switch apps mid-edit; force-stop and reopen → unsaved work is offered.
8. Airplane mode → map shows "Offline · showing stored map"; everything else works.
9. App lock with fingerprint; privacy screen blanks the recents thumbnail.
10. Backup → export with password → uninstall → install → import → everything back.
11. On the phone without ARCore: Explore says "AR not supported"; nothing else is missing.
12. Large font (Settings → Display → Font size max) and TalkBack: every button is announced; nothing is cut off.

**iOS (on a Mac, iPhone with A12+):** build and run; repeat 1–3 (people occlusion only), 5 (Low Power Mode), 6–10 (Face ID).

## Performance targets to measure on a device
| What | Target | How |
|---|---|---|
| Cold start to Explore | < 1.5 s mid-range phone | `adb shell am start -W com.ghostnotes.app.qa/com.ghostnotes.android.MainActivity` |
| AR frame rate | 30 fps steady | AR settings → Camera and tracking: "Now: N fps · depth … · hiding behind real objects" |
| Idle CPU on Explore | near 0 % after the first second | Android Studio profiler (the background steps 8×/s; 0 with Reduce motion) |
| Memory with 200 photos in the library grid | < budget (24/64/128 MB pictures by tier) | profiler heap; `onTrimMemory` drops it |
