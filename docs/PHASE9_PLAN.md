# Phase 9 Plan — Security, Backup and Offline Reliability

Starting point: v0.8.0, schema v7, 311 tests green (Phase 8 report). Phase 7 already encrypts password-protected
ghosts (AES-256 + HMAC, PBKDF2 210 000) and gates locked collections; `SecureStore` wraps Android Keystore / iOS
Keychain. Android cloud backup is off. Nothing else in this phase exists yet.

## Design decisions
1. **No schema change.** Security settings live in `SecureStore` (Keystore/Keychain), backups and drafts are files,
   everything else is `app_setting` rows. Schema stays v7.
2. **One archive format** (`.ghostnotes`, "GNARC1") for backups, exports and unsaved-work drafts: chunked entries,
   SHA-256 per entry in a manifest, optional password encryption (PBKDF2 → AES-256-CBC + HMAC per 1 MiB chunk,
   entry names encrypted too).
3. **Backups copy SQLite tables generically** (`TableCopier`: `PRAGMA table_info` + foreign-key order), so every
   present and future table is included. Map tile cache tables are excluded (re-downloadable). A snapshot is taken
   inside one database transaction while media deletions are held (`MediaFileStore.holdDeletions`), so the files a
   snapshot names still exist when they are copied.
4. **Restore = one transaction.** Files are copied first; then one transaction (`defer_foreign_keys`) replaces or
   merges rows; a failure rolls back and removes only the newly copied files. A safety backup is made first.
   Older backups are migrated by opening them with the schema; newer ones are refused.
5. **Biometrics are bound to hardware keys**: Android platform `BiometricPrompt` + a Keystore AES key that requires
   user authentication and is invalidated when fingerprints/faces change; iOS LocalAuthentication + Keychain items with
   `biometryCurrentSet` access control. No new library.
6. **Automatic saving** = crash-safe drafts: studios write their in-progress draft (encrypted for protected ghosts)
   every few seconds while dirty and when the app goes to the background; drafts left by a crash are offered on the
   next start ("Unsaved work").
7. **Permanent deletion** turns on SQLite `secure_delete` (deleted rows are overwritten in the file).

## Files to create
- shared: `domain/security/{AppLock, SecurePreferences, BiometricVault}.kt`, `platform/Biometrics.kt` (+ Android/iOS),
  `platform/Connectivity.kt` (+ Android/iOS), `data/backup/{Sha256, GhostArchive, TableCopier, BackupService,
  BackupScheduler}.kt`, `data/maintenance/{IntegrityService, StorageDashboard, DataEraser, DatabaseRecovery,
  DuplicateCleanup, PrivacyService}.kt`, `data/drafts/DraftRecoveryStore.kt`, `platform/DatabaseFiles.kt` (+ Android/iOS).
- sharedUi: `feature/security/{LockScreen, SecurityScreen}.kt`, `feature/data/{BackupScreen, StorageScreen,
  IntegrityScreen, RecoveryScreen, PrivacyScreen}.kt`.
- tests: `Phase9Test` (common), `Phase9DataTest` (JVM SQLite), `Phase9FlowTest` (Robolectric).

## Files to modify
`SharedModule`, `AppInitializer` (recovery, startup jobs), `DatabaseProvider`/drivers (`secure_delete`, keep corrupt
files), `MediaFileStore` (streamed writes, held deletions), `CreativeServices` (file-based export/pick),
Android/iOS media services, `StudioBase` (autosave), `ProtectionService`/`CollectionLockService` (biometric unlock),
Settings, Diagnostics, AppShell/Routes, GhostNotesApp (lock overlay, recovery start screen), MainActivity
(biometric binding, FLAG_SECURE), manifest (`USE_BIOMETRIC`), iOS Info.plist (`NSFaceIDUsageDescription`), docs.

## Risks
- Biometric prompts, Keystore user-auth keys, `FLAG_SECURE` and the system file dialogs only run on a device; tests use
  fakes for the prompt and the platform pickers (as before). iOS is compiled, not run.
- Large backups: entries are streamed in 1 MiB chunks; media files are never loaded whole by the archive code.
- Restoring while a studio saves: restore resets navigation and runs under the data-operation lock.
