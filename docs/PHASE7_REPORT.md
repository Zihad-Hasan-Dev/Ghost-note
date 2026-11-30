# Phase 7 Report — Time, Visibility and Special Experiences

**Date:** 2026-11-30 · **Version:** 0.7.0 (7) · **Database schema:** v6 · **Status:** implemented and tested on the JVM
(real SQLite, real files, real `javax.crypto`, Robolectric driving the real app including AlarmManager and
NotificationManager). Like every phase so far, it has **not been run on a physical device** (no phone or usable
emulator here), and the iOS code is compiled, not run (no Mac).

Plan: [`PHASE7_PLAN.md`](PHASE7_PLAN.md). Architecture: [`ARCHITECTURE.md` → Time, visibility and special experiences](ARCHITECTURE.md#time-visibility-and-special-experiences-phase-7).
Screenshots `58_`–`67_` in `androidApp/build/screenshots/`.

---

## Requirement-by-requirement audit

"E2E" = Robolectric tests driving the real app (`SpecialFlowTest`, `ArExploreFlowTest`). "JVM" = `Phase7DataTest` on
real SQLite, real files and real crypto. "Unit" = shared logic tests (`SpecialTest`).

### Time capsules
| Requirement | Implementation | Verified |
|---|---|---|
| Set an unlock date | Any ghost → Time & visibility → "Make it a time capsule": presets (1 h … 5 years) or date and time pickers; Create → Time capsule writes a note and goes straight there | Unit + JVM + E2E (preset "In a week") |
| Display countdown | Live countdown on its page (every second), on the Library card, on the covered card on the Map preview and in AR, and in Memories | Unit (`countdown`) + E2E ("Opens in 6 d 23 h") |
| Prevent premature opening | Sealed/ready/expired capsules are covered everywhere (title, kind, countdown only; text not searched). The data layer refuses to edit (re-checked inside the transaction), duplicate, export, password-protect, change, remove or open it before its date | Unit + JVM (every refusal) + E2E (no Edit/Duplicate, content hidden) |
| Allow editing before locking | A draft capsule is a normal ghost: edit the ghost and the capsule (date, expiry, message, notification) until "Seal capsule" (confirmation) | JVM (edit while draft) + E2E |
| Support optional expiration | "Expires" (never / a day / a week / a month after, or any date; at least an hour after opening). Expired = sealed for good, out of the Map and AR, can be trashed; a notification a day before | Unit + JVM |
| (extra) Opening | "Open the capsule" when its time comes; a notification when it can be opened | JVM + E2E (seeded capsule opens while viewed; alarm fires and posts the notification) |

### Visibility controls
| Requirement | Implementation | Verified |
|---|---|---|
| Permanent | Default | Unit |
| Temporary | Visible until a chosen end (1 h … 30 days or a date) | Unit + JVM (validation) |
| Scheduled | Appears at a moment, optionally disappears; shown under "Coming up" in Memories | Unit + JVM |
| Hidden | Never on the Map or in AR; listed only in Library → Hidden | Unit + E2E (Library) + E2E (AR, removed live) |
| Manual | A switch on its page and in Time & visibility | Unit |
| Date-based | Single dates, ranges, yearly (wraps the new year; 29 Feb → 28 Feb) | Unit |
| Time-based | Hours of the day, overnight windows (the hours after midnight belong to the evening) | Unit |
| Day-of-week conditions | Any set of weekdays | Unit + E2E (AR: not today → removed) |
| Distance-based | Only within 10 m … 1 km (GPS error in its favour; a ghost found in AR is "here") | Unit + E2E (AR) |
| (all) | One engine (`VisibilityEngine`) for the Map, Explore, AR and the detail page, which shows the rule, why it is hidden now and when it appears/disappears | Unit |

### Special notes
| Requirement | Implementation | Verified |
|---|---|---|
| Secret notes | Veiled in lists, the Map and AR; text not searched; optional hidden title ("Secret ghost"); revealed by press-and-hold (or 15 s button) | Unit + E2E (hold to reveal, label "Secret ghost" in AR) |
| Password-protected notes | **Encrypted at rest**: description, content and every file (AES-256-CBC + HMAC-SHA256, key wrapped with PBKDF2-HMAC-SHA256 210 000 rounds). Unlock, lock now, auto-lock 30 s after leaving the app, change password, remove password, edit while unlocked (saved encrypted) | JVM (ciphertext on disk, wrong password, tamper detection, RFC 7914 vector, edit, re-key, unprotect) + E2E |
| Hidden objects | Visibility mode Hidden + Library → Hidden | Unit + E2E |
| Locked collections | Collections → lock with a password (only a PBKDF2 verifier is stored); members hidden from the Library, search, the Map, AR, Explore and Memories until unlocked; opening the collection asks for the password; locks again with the app | JVM + E2E |
| Notes that appear only under specified conditions | The conditions above, on any ghost | Unit + E2E (AR) |

### Personal memory experiences
| Requirement | Implementation | Verified |
|---|---|---|
| Special dates | Memory "Special date" (yearly by default), notification at 09:00 or a chosen time | Unit + JVM |
| Locations | Memory "Place memory" at a saved place: shown on Explore when you are there (app open) | Unit (validation) + JVM |
| Personal milestones | Memory "Milestone"; Memories → Milestones timeline | Unit |
| Planned visits | Memory "Planned visit" (the ghost's spot or a saved place): notification on the day; Explore shows "You are at …" with "Mark visited" when you arrive | Unit |
| Future reminders | Memory "Reminder" at a date and time, notification | Unit + JVM (scheduler) + E2E (alarm scheduled) |
| (extra) | Memories timeline: Today (incl. "on this day N years ago"), Coming up, Milestones, At places, Past | Unit + E2E |

### Scheduling and background limits
| Requirement | Implementation | Verified |
|---|---|---|
| All scheduling must function locally | `ReminderPlanner` (shared) → Android `AlarmManager` / iOS `UNUserNotificationCenter`; no network | Unit + JVM + E2E (real AlarmManager shadow; the receiver posts the notification) |
| Clearly explain Android / iOS background restrictions | Settings → Reminders & background: status (permission, exact timing, scheduled count), what runs when the app is closed, Android limits (notification permission, exact alarms, Doze, OEM battery savers, reboot/force-stop) or iOS limits (64 pending, Focus, no background location), next notifications. Also in this report and the manifest | E2E |

### Deliverable: "A complete personal time and visibility engine"
Built and usable end to end on the JVM. Not yet seen on a phone (see limitations).

---

## 1. Completed features
Everything in the audit, plus: Create → **Time capsule** (write a note, then set the capsule up); a **"Right now"** card that
says whether the ghost is in the world, why not, and when that changes; capsule message and "open" moment; Library
sections **Time capsules / Hidden / Private** with countdown or rule lines on every card; Library → **Memories**
shortcut; Explore → **Memories** card (today, and memories of the place you are at); Settings → **Time & memories**;
tapping a notification opens its ghost; Diagnostics counts memories. Places, location history and the guide show
"Secret ghost" for hidden titles and leave out Hidden ghosts and closed locked collections.

## 2. New files
- **shared/commonMain:** `domain/special/Special.kt` (models, repositories), `VisibilityEngine.kt` (engine, `TimeMath`,
  `Capsules`), `Memories.kt` (`MomentTime`, `Memories`, `ReminderPlanner`, `LocalAlert`), `Vault.kt` (`VaultCrypto`,
  `VaultSession`, `ProtectionService`, `CollectionLockService`), `ReminderScheduler.kt`; `platform/LocalNotifier.kt`;
  `data/repository/SqlSpecialRepositories.kt`; SQL `Moments.sq`, `5.sqm`; schema snapshot `databases/6.db`
- **shared/androidMain:** `AndroidCrypto.kt`, `AndroidLocalNotifier.kt` (+ `GhostAlarmReceiver`, `GhostBootReceiver`)
- **shared/iosMain:** `IosCrypto.kt` (CommonCrypto, SecRandom), `IosLocalNotifier.kt` (UNUserNotificationCenter + delegate)
- **sharedUi:** `feature/special/{SpecialScreen, SpecialViewModel, SpecialText, ConcealedView, DateTimeControls, MemoriesScreen}.kt`,
  `feature/settings/RemindersScreen.kt`
- **Tests:** `shared/commonTest/.../SpecialTest.kt`, `shared/androidHostTest/.../Phase7DataTest.kt`, `androidApp/test/.../SpecialFlowTest.kt`
- **Docs:** `PHASE7_PLAN.md`, this report; screenshots `docs/screenshots/58_`–`67_`

## 3. Modified files
`GhostObject.kt` (`special`, `GhostContent.Protected`), `GhostObject.sq` / `Collections.sq` (new columns, queries), `Mappers.kt`,
`ObjectRows.kt`, `Repositories.kt` (`update(touch)`, `readRaw`), `SqlGhostComposer.kt` (capsule/protection guards, keep "modified",
duplicate keeps visibility), `FileMediaRepository.kt` (decrypt while unlocked, decrypted audio copy), `Places.kt` +
`SqlPlacesRepositories.kt` (collection lock), `LibraryQuery.kt` (sections, excluded ghosts, covered search),
`Exploration.kt` (`VisibilityRules` Phase 7 reasons, `worldBlock`), `PlatformServices.kt` (`AppPermission.NOTIFICATIONS`,
`OpenRequestBus`, `CryptoPrimitives`), both permission controllers, `AppInitializer.kt` (`onReady`), `SharedModule.kt`, both platform
modules, `SqlDatabaseInfo.kt`; UI: `GhostObjectView.kt`, `ObjectDetailScreen.kt`, `LibraryScreen.kt`, `LibraryViewModel.kt`,
`LibraryText.kt`, `MapViewModel.kt`, `ArViewModel.kt`, `ExploreScreen.kt`, `ExploreViewModel.kt`, `CreateScreen.kt`,
`SettingsScreen.kt`, `PlacesScreens.kt`, `GuideScreen.kt`, `StudioBase.kt`, `GhostIcons.kt` (hourglass, clock, calendar, bell, key,
sparkle), `Routes.kt`, `AppShell.kt`, `UiModule.kt`; Android: `AndroidManifest.xml` (notification, exact-alarm and boot permissions,
two receivers), `MainActivity.kt` (open from a notification), `GhostNotesApplication.kt` (stops app-wide work on terminate);
tests `AppSmokeTest`, `ScreenshotTest`, `LibraryFlowTest`, `ArFlowTest`, `StudioFlowsTest`, `ArExploreFlowTest`, `ArCoordinatorTest`,
`RepositoryTest`, `Phase6DataTest`, `SpatialPlacementServiceTest`, `LibraryTextTest`; `gradle.properties` (0.7.0 / 7);
`ARCHITECTURE.md`, `README.md`.

## 4. Dependencies added
**None.** Crypto uses the platforms' own libraries (`javax.crypto`, CommonCrypto); notifications use AlarmManager /
UserNotifications; dates use the existing kotlinx-datetime.

New Android permissions: `POST_NOTIFICATIONS` (asked when you seal a capsule or save a memory that notifies),
`SCHEDULE_EXACT_ALARM` (granted by the user in system settings; otherwise alarms are inexact), `RECEIVE_BOOT_COMPLETED`.

## 5. Tests performed
| Suite | Count | Phase 7 coverage |
|---|---|---|
| `shared` (common logic + JVM SQLite) | **238** (25 new) | `SpecialTest` (14): every mode, every condition, AND-combination, overnight windows and weekdays, yearly ranges and 29 Feb, `nextChange` (incl. a UTC+6 zone), validation, capsule state machine/validation/countdown, concealment, AR/Map reasons, memory occurrences and the timeline, the planner (privacy, expiry warning, 60-alert cap), Library sections and covered search. `Phase7DataTest` (11): authenticated encryption + RFC 7914 PBKDF2 vector, protection at rest (no plain text in the row or files, old files deleted, integrity check, locked reads refused, decrypted copy deleted on lock, no duplicate), change password, encrypted edit, unprotect (photo files restored byte for byte), capsule enforcement at every step, expiry, visibility/secrecy without touching "modified", locked collections, memories (validation, cascade delete), the scheduler handing alerts to a notifier, **migration of a v5 database with data** |
| `sharedUi` | **13** | section names (now 15) |
| `androidApp` Robolectric | **29** (4 new) | `SpecialFlowTest` (3): seal a capsule from its page (preset, confirmation), countdown, no Edit/Duplicate, covered content, **the real alarm is scheduled and its receiver posts the notification** (text, and the tap target opens the ghost), Library "Time capsules", a capsule opening while viewed; Hidden mode and the Hidden section, secret press-and-hold, password protect → database holds no plain text → lock → hint → wrong password → right password; lock a collection, member hidden, unlock by opening it, add a reminder (alarm scheduled), Memories and Reminders screens. `ArExploreFlowTest.visibilityRulesAndSecretsInTheCameraView`: Hidden and not-today ghosts leave the camera view live, a distance-limited ghost found in AR stays, a secret's AR label reads "Secret ghost" |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification v1→v6; iOS Kotlin compile (`iosArm64`, `iosSimulatorArm64`) for `shared` and `sharedUi` |

**Total: 280 automated tests, 0 failures** in the final `./gradlew build` (BUILD SUCCESSFUL). Screenshots `58_`–`67_` reviewed.

## 6. Build status
`./gradlew build`: **BUILD SUCCESSFUL** (final run). Debug APK and unsigned release APK (R8) built. iOS framework linking
is skipped (needs macOS); no iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase:
1. **Tests leaked app-wide background work into later tests.** Each Robolectric test's app kept its application scope
   running; with Phase 7's reminder planner (which re-reads the database whenever the app returns to the foreground), a
   finished test's app held a SQLite lock and blocked a later test's save for over a minute (three full builds failed on
   `StudioFlowsTest`). The app now cancels that work and closes its database in `onTerminate` (called by the JVM tests,
   never on a device). The timeout of that one wait was also raised to 60 s.
2. `ArFlowTest` swiped before the AR view had received the lock it had just saved; it now waits for the view.
3. Two older tests pinned schema v5 / 12 library sections; updated.
4. My first expectation for overnight windows was wrong (Saturday 03:00 is both the wrong hour and the wrong day); the engine was right.

## 8. Remaining limitations (honest list)
- ⚠ **No physical-device run** (Android or iOS). iOS (CommonCrypto, UserNotifications) is compiled only.
- **Device clock.** Capsules and rules use the device clock and time zone. Setting the clock forward opens a capsule
  early; there is no network time check, by design (offline). Stated in the app.
- **Background.** Nothing but scheduled notifications runs when the app is closed. Place memories and arrival at a planned
  visit are noticed only while the app is open with location on (no background location or geofencing). Android may delay
  inexact alarms (Doze), some manufacturers kill alarms, and Force stop clears them until the next launch; iOS keeps 64
  pending notifications (the app schedules the next 60 and refreshes on each launch).
- **Locked collections hide, they do not encrypt.** A ghost's content is encrypted only when that ghost has its own
  password (the UI says so).
- **Password protection:** no recovery of a forgotten password (by design). Old plain files are deleted normally
  (flash storage cannot be securely overwritten). The Library and Map keep a protected ghost covered even while it is
  unlocked; it is revealed on its own page and in AR.
- The Material 3 date and time picker dialogs were not driven by the E2E tests (the preset chips were); the date
  arithmetic behind them is unit-tested through `TimeMath`.
- Phase 9 (app lock, biometrics, backup) is not started.

## 9. Next phase readiness
Ready for **Phase 8 (Ghost trails and advanced creative tools)**: trails can reuse place memories, planned visits, the
visibility engine (conditions for clues), covered rendering for hidden clues, and local notifications.

## How to test on a device
1. `./gradlew :androidApp:assembleDebug`, then `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. Create a note → its page → **Time & visibility** → Make it a time capsule → "In 1 hour" (or Pick date / Pick time) → Seal it.
   Allow notifications. The page shows the countdown; Edit and Duplicate are gone. Wait for the notification, tap it, "Open the capsule".
3. Try a mode (Temporary, Scheduled, Manual, Hidden) and conditions (dates, hours, weekdays, distance); check the Map and AR,
   and the "Right now" card. Library → Hidden lists hidden ghosts.
4. Make a ghost secret (press and hold to reveal); protect another with a password (Lock now, then unlock; the hint is shown).
5. Collections → lock icon → set a password; its ghosts disappear until you open the collection.
6. Add memories (special date, milestone, planned visit, reminder, place memory). Settings → Memories; Explore → Memories card.
7. Settings → Reminders & background: allow exact timing ("Alarms & reminders") to get notifications on the minute.
8. Logcat tags: `Special`, `Vault`, `Reminders`, `Notifier`.
