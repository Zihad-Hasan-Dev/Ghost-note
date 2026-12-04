# Phase 9 Report — Security, Backup and Offline Reliability

**Date:** 2026-12-04 · **Version:** 0.9.0 (9) · **Database schema:** v7 (unchanged) · **Status:** implemented and tested on the
JVM (real SQLite, real files, Robolectric driving the real app). Like every phase so far it has **not been run on a physical
device**, and the iOS code is compiled, not run (no Mac).

Plan: [`PHASE9_PLAN.md`](PHASE9_PLAN.md). Architecture: [`ARCHITECTURE.md` → Security, backup and offline reliability](ARCHITECTURE.md#security-backup-and-offline-reliability-phase-9).
Screenshots `90_`–`97_` in `androidApp/build/screenshots/`.

---

## Requirement-by-requirement audit

"E2E" = `Phase9FlowTest` (Robolectric, the real app; scripted biometrics, file pickers and network only). "JVM" = `Phase9DataTest`
(real SQLite + files). "Unit" = `Phase9Test` (shared logic, also compiled for iOS).

### Security
| Requirement | Implementation | Verified |
|---|---|---|
| Optional application lock | Off until a PIN is set (Settings → Security). Locks at start, on "Lock now", and after the app was in the background for at once / 30 s / 1 / 5 / 15 min. Opaque overlay: the app underneath keeps its state but gets no touches, no Back and no accessibility. 4 free wrong PINs, then 30 s doubling to 15 min, persisted across restarts. Change PIN / turn off need the PIN | Unit (backoff, persistence, restart starts locked) + E2E (set PIN, wrong then right PIN, relock on background) |
| Biometric authentication | Android: platform `BiometricPrompt` (Android 9+) with a `CryptoObject` on a Keystore AES-GCM key that needs strong biometrics for every use and is invalidated by new enrolments. iOS: Face ID / Touch ID through a Keychain item with `biometryCurrentSet`. Used for the app lock, protected ghosts and locked collections (each optional) | Unit (sealed token, cancel, invalidated → turned off) + E2E (enrol, unlock with biometrics) — real prompt/Keystore not run (no device) |
| Secure local preferences | `SecurePreferences`: PIN verifier, lock timing, privacy screen, wrong-PIN counter, biometric enrolments, vault grace — one JSON in the Keystore/Keychain-backed `SecureStore`, never in the database or in backups | Unit (PIN never stored in clear) + JVM (erase clears it) |
| Protected collections | Phase 7 locked collections, now also: open with biometrics (optional per collection), locked again with "Lock now"/app lock, configurable grace | Unit (the same `BiometricGate` as the app lock); the collection biometric buttons are not driven by a UI test |
| Password-protected content | Phase 7 encryption (AES-256 + HMAC, PBKDF2 210 000), now also: biometric unlock seals the ghost's real content key; unsaved drafts of protected ghosts are encrypted with its key; backups and exports keep it encrypted; configurable relock | JVM (encrypted draft, protected ghost survives backup/restore and opens with its password) |
| Secure key management | Key hierarchy documented in ARCHITECTURE; hardware-bound biometric keys per alias, deleted when the feature or the item goes away (stale ones pruned), invalidated on enrolment change; per-export keys from PBKDF2; security settings separate from data | Unit + JVM |

### Data management
| Requirement | Implementation | Verified |
|---|---|---|
| Automatic saving | Every studio keeps a crash-safe draft 2.5 s after the last change and when the app goes to the background; saving/leaving removes it; drafts a crash leaves are offered ("Unsaved work" banner and screen) and saved through the composer. Setting to turn it off | JVM (draft survives "crash", saved; open sessions not offered) + E2E (typed note → draft → banner → saved with its text) |
| Local backup | Snapshots in app storage: database copied table by table in one transaction + files in a shared content-addressed store (unchanged files stored once). Manual, automatic (off/daily/weekly, keep 2/3/5/10, when the app is open), safety backups before restores/imports. Free-space check | JVM (everything restored, files shared, retention + garbage collection) + E2E |
| Full data export | One `.ghostnotes` file through the system "Save as" (Android, streamed) / share sheet (iOS); optional password encrypts names and content (AES-256-CBC + HMAC per 1 MiB chunk) | Unit (format, encryption hides names/content) + JVM + E2E (exported file has no readable title) |
| Full data import | System file picker → private staging → every entry checked against the manifest → "Add what is missing" (merge) or "Replace everything"; wrong/missing password, damaged, truncated and newer-version files refused without touching data | Unit + JVM (merge into another device, idempotent, replace) + E2E (encrypted import by merging) |
| Restore | From any local backup or file; safety backup first; files then one transaction; rollback removes only new files; settings reloaded; older backups migrated | JVM (restore + undo, v6 backup migrated) + E2E |
| Media integrity verification | Data health: every file re-hashed (streamed SHA-256) and compared; missing / wrong size / changed; files nothing uses | JVM + E2E |
| Database recovery | Full `integrity_check` + `foreign_key_check`; "Rebuild" (salvage readable rows, then replace); damaged-at-start recovery screen (restore newest backup while closed, or start empty), damaged file always kept; Android's corruption handler keeps the file instead of deleting it; startup no longer opens the database at injection (a damaged file used to crash the app) | JVM (unopenable database → recovery → data back; salvage) |
| Storage dashboard | Totals and bar (files, backups, map tiles, database, unsaved work, logs, temporary, free), files by kind and by ghost type, largest ghosts, trash; actions: empty trash, clean duplicates, clear temporary files, compact database, remove unused files | JVM (figures) + E2E (screen) |
| Duplicate cleanup | `DuplicateCleanup`: exact duplicates, keep oldest / newest / most organised, never removes every copy; to trash or deleted for good, with reclaimable size | Unit |
| Permanent deletion | SQLite `secure_delete` on every connection (deleted rows overwritten); trash auto-empty after 7/30/90 days; "Delete all my data" (typed confirmation, optionally keeps backups) clears rows, files, map cache, drafts, logs, cache, security settings and biometric keys | JVM (deleted text absent from the database file; trash retention; erase) |

### Offline reliability
| Requirement | Implementation | Verified |
|---|---|---|
| Test all major functions without internet | Offline device + street map on: map, create + save, library, back up, export, data check | E2E `everythingWorksOfflineAndNothingIsSent`; every JVM test runs with no network client at all |
| No online authentication / cloud sync / remote database | None exist (no accounts, no sync code, local SQLite only). Audit: the only network code path is `MapTileService` → `LoggingHttpClient` → platform client | Code audit + E2E (0 requests) |
| Never lose or delete content because of the network | Tile failures only mark the map offline; no user data depends on the network | E2E |
| Maps, GPS, camera and AR handle their limits | Map: `ConnectivityMonitor` (no requests while offline; "Offline · showing stored map"; downloaded areas work). GPS/Fused and Core Location work offline (slower first fix without assistance data). ARCore/ARKit run offline; installing/updating ARCore needs the Play Store (reported by the capability check) | E2E (map) + documented |

### Privacy
| Requirement | Implementation | Verified |
|---|---|---|
| Transparent permissions | Permissions screen (Phase 1) linked from Privacy; manifest documents every permission (new: `USE_BIOMETRIC`, `ACCESS_NETWORK_STATE`); iOS `NSFaceIDUsageDescription` | Review |
| No unnecessary data collection | Privacy & data: inventory of what is stored; visit retention (keep / 30 / 90 / 365 days) and "Clear location history"; clear logs; logs never contain titles or text (audited) | JVM (visit/trash retention) + E2E (screen) |
| No analytics requiring an account | None; no SDKs | Dependency review: no dependency added |
| No unnecessary tracking | Network log shows every request of the session (count, bytes, servers) | E2E (0 requests offline) |
| No automatic media uploads | Nothing uploads; exports only where the user chooses | Code audit |

### Deliverable: "A secure and reliable offline-first application"
Built and tested end to end on the JVM; not yet on a phone (see limitations).

---

## 1. Completed features
Everything in the audit, plus: lock screen with PIN pad and biometric key; privacy screen (`FLAG_SECURE` on Android, blur
cover on iOS); configurable relock of protected content; unsaved-work banner; backup list with restore/export/delete per
backup; import password handling; storage bar chart; data health screen; startup recovery screen; Diagnostics shows the real
AR engine (it still said "Not built yet (Phase 3)").

## 2. New files
- **shared/commonMain:** `data/backup/{Sha256, GhostArchive, TableCopier, BackupService, BackupScheduler}.kt`,
  `data/drafts/DraftRecoveryStore.kt`, `data/maintenance/Maintenance.kt` (IntegrityService, DatabaseRecovery, StorageDashboard,
  NetworkLog/LoggingHttpClient, Housekeeping, DataEraser), `domain/security/{AppLock, ProtectedBiometrics}.kt`, `platform/Biometrics.kt`
  (also `ConnectivityMonitor`)
- **shared/androidMain:** `platform/AndroidBiometrics.kt` (also `AndroidConnectivity`) · **shared/iosMain:** `platform/IosBiometrics.kt` (also `IosConnectivity`)
- **sharedUi:** `feature/security/SecurityScreens.kt`, `feature/data/{BackupScreen, DataScreens}.kt`
- **Tests:** `shared/commonTest/.../Phase9Test.kt`, `shared/androidHostTest/.../Phase9DataTest.kt`, `androidApp/test/.../Phase9FlowTest.kt`
- **Docs:** `PHASE9_PLAN.md`, this report

## 3. Modified files
`AppInitializer` (lazy media maintenance → no database open at injection; `databaseProblem`, damaged notice), `SharedModule`
(Phase 9 services, network log, connectivity), `MediaFileStore` (held deletions, streamed atomic writes), `MapTiles.kt`
(connectivity gate), `Vault.kt` (configurable grace, `unlockWithKey`), `Duplicates.kt` (cleanup planner), `AppSettings`
(auto backup, keep, autosave, trash and visit retention), `CreativeServices`/`LocalFiles` (file-based export and pick);
Android: `AndroidPlatform.kt` (secure_delete, corruption kept aside, file opener), `AndroidMediaServices` (streamed export/pick),
`AndroidPlatformModule`, `MainActivity` (biometric binding, `FLAG_SECURE`), manifest; iOS: `IosPlatform.kt` (secure_delete,
file opener), `IosMediaServices`, `IosPlatformModule`, `MainViewController` (privacy cover), `Info.plist`, `project.yml` version;
UI: `StudioBase` (automatic saving), `GhostNotesApp` (lock gate, recovery), `AppShell`/`Routes` (routes, banner), `SettingsScreen`,
`DiagnosticsScreen`, `AboutScreen`, `ObjectDetailScreen`, `SpecialScreen`/`SpecialViewModel`, `LibraryScreen`/`LibraryViewModel`,
`PlacesScreens` (biometric unlock), `Presentation`, `UiModule`; `shared/build.gradle.kts` (kotlinx-io as `api`); tests
`TestSupport.kt` ×2, `Phase5DataTest` (named argument); `gradle.properties` 0.9.0 / 9; `ARCHITECTURE.md`, `README.md`.

## 4. Dependencies added
**None.** Biometrics use the platform `android.hardware.biometrics.BiometricPrompt` and iOS LocalAuthentication; SHA-256 streaming
is plain Kotlin; the archive uses kotlinx-io (already used; now exposed as `api` to the UI module); encryption reuses Phase 7's
`CryptoPrimitives`.

## 5. Tests performed
| Suite | Count | Phase 9 coverage |
|---|---|---|
| `shared` (common logic + JVM SQLite) | **285** (20 new) | `Phase9Test` (7): SHA-256 against standard vectors and the platform at block boundaries, incremental hashing; archive round trip plain/encrypted over several chunks, names and content hidden when encrypted; password required / wrong password / not an archive / flipped byte / truncated / unsafe names; PIN rules and backoff; app lock (PIN never stored, restart starts locked, lockout survives restart, biometric unlock, cancel, changed biometrics turn it off, turning off needs the PIN); app lock also locks the vault; duplicate cleanup rules. `Phase9DataTest` (13): full backup → change everything → restore → every table identical, files back, settings reloaded, protected ghost still opens; undo with the safety backup; shared file store, retention, garbage collection; held deletions; encrypted export → merge into a second device (idempotent) → replace; damaged and newer-version archives refused, staging cleaned; v6 backup migrated on restore; every table has a merge rule; damaged/missing files found and repaired, unused files removed; secure delete leaves no deleted text in the file; unopenable database → recovery screen state → restore while closed → data back; salvage; drafts survive a crash, protected drafts encrypted and need unlocking; storage figures, trash retention, erase everything (keeping or deleting backups) |
| `sharedUi` | **13** | unchanged |
| `androidApp` Robolectric | **37** (4 new) | `Phase9FlowTest`: set PIN, biometrics, `FLAG_SECURE`, lock now, wrong then right PIN, relock in background, biometric unlock; back up, delete, restore, encrypted export, import by merging; typed note → automatic draft → crash leftover → banner → saved with its text; storage, data health and privacy screens; everything offline with zero network requests |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification v1→v7; iOS Kotlin compile (`iosArm64`, `iosSimulatorArm64`) for `shared` and `sharedUi` |

**Total: 335 automated tests, 0 failures** in the final `./gradlew build` (**BUILD SUCCESSFUL**). Screenshots `90_`–`97_` reviewed
(copied to `docs/screenshots/`); the review led to four fixes (a stale "Everything is locked" message, "All 0 intact", Privacy
counts showing 0 before loading, an empty files card).

## 6. Build status
`./gradlew build`: **BUILD SUCCESSFUL**. Debug APK and unsigned release APK (R8) built. iOS framework linking is skipped (needs
macOS); no iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase:
1. **A damaged database crashed the app at start** instead of showing the Retry screen: creating `AppInitializer` opened the
   database (through `MediaMaintenance`) during dependency injection. It is now created lazily inside the initializer.
2. **Android silently deleted a corrupt database** (the framework default). The file is now kept aside and a restore is offered.
3. Recovered drafts were keyed by the id inside the file, so a draft folder that was moved could not be opened; the folder
   is now the key.
4. Locking the app used to be planned as replacing the UI, which would have thrown away an open studio; the lock screen is an
   overlay instead.

## 8. Remaining limitations (honest list)
- ⚠ **No physical-device run.** The biometric prompt, Keystore user-authentication keys, iOS Keychain access control, `FLAG_SECURE`,
  the system "Save as"/document pickers and `ConnectivityManager`/`NWPathMonitor` ran only through fakes (or not at all on iOS).
- **No background work:** automatic backups and trash/visit retention run only while the app is open (when due), by design.
- **Local backups live in app storage** and are deleted with the app; the UI says to export now and then.
- **Restore while a studio is saving** in another screen is not locked against (restore is started from Settings; a save in the
  same instant could lose its files). Documented, very unlikely.
- In-memory keys are dropped on lock, not guaranteed to be zeroed (JVM/Kotlin Native give no such guarantee).
- iOS cannot block screenshots; the privacy screen only covers the app switcher snapshot.
- A wrong-PIN pause uses the device clock (changing the clock shortens it).
- Collection biometric opening and duplicate cleanup buttons are covered by unit/JVM tests, not by a UI test.

## 9. Next phase readiness
Ready for **Phase 10 (premium polish, optimisation and release)**. Release signing, icons and store metadata are still open.

## How to test on a device
1. `./gradlew :androidApp:assembleDebug`, install, create a few ghosts (a photo, a recording, a protected note).
2. **App lock:** Settings → Security → Set a PIN; turn on "Unlock with fingerprint or face"; Lock now; leave the app and return;
   enter a wrong PIN five times to see the pause; add a new fingerprint in system settings → biometric unlock turns itself off.
3. **Privacy screen:** turn it on → the app is blank in recents and screenshots are blocked.
4. **Backup:** Settings → Backup & restore → Back up now; delete a ghost; Restore. Export to a file with a password, uninstall,
   reinstall, Import a file → Replace everything.
5. **Automatic saving:** type in a studio, swipe the app away from recents, reopen → "Unsaved work was kept safe" → Review → Save.
6. **Data health:** Settings → Data health → Check now. **Storage:** Settings → Storage.
7. **Offline:** airplane mode → Map shows "Offline · showing stored map"; create, back up and export still work; Privacy shows 0 requests.
8. Logcat tags: `AppLock`, `Biometrics`, `Backup`, `BackupScheduler`, `Drafts`, `Integrity`, `Recovery`, `Erase`, `Housekeeping`.
