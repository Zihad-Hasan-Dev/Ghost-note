# Phase 7 Plan — Time, Visibility and Special Experiences

Starting point: Phase 6 (v0.6.0, schema v5, 251 tests). Inspected: object model and rows, composer, media repository,
library engine/sections/search, map and AR visibility (`VisibilityRules`), detail screen (its visibility panel says
"Phase 7"), settings codec, platform services, permission controllers, navigation, test support.

## Architecture decisions

1. **One "special" record per ghost**, stored as versioned JSON in a new `ghost_object.special_json` column
   (`GhostSpecial`: visibility policy, time capsule, secret settings). Changing it does **not** change "modified".
2. **One pure visibility engine** (`VisibilityEngine`, shared) decides, for a given instant, time zone and distance,
   whether a ghost is visible, why not, and when that changes next. The Library, the Map, AR and the detail page all
   ask it, so they never disagree. Conditions are combined with AND; the mode decides the base:
   Permanent · Temporary (until) · Scheduled (from–until) · Manual (switch) · Hidden; conditions: dates (single,
   range, yearly), time of day (overnight allowed), days of the week, distance.
3. **Time capsules** are a state machine (`Draft → Sealed → Ready → Opened`, optional `Expired`). Sealed and expired
   capsules are concealed in every view (Library card, search, AR texture, detail page) **and** the data layer refuses
   to edit, duplicate or export them. Time comes from the device clock (offline by design; documented).
4. **Password-protected ghosts are really encrypted.** A random 256-bit content key encrypts the description,
   the content JSON and every media file (AES-256-CBC + HMAC-SHA256, encrypt-then-MAC); the key is wrapped with a key
   derived from the password (PBKDF2-HMAC-SHA256, 210 000 iterations, random salt). Native primitives:
   `javax.crypto` on Android, CommonCrypto on iOS. The stored content becomes `GhostContent.Protected`, which keeps
   only media ids in clear (by position), so the composer's atomic save/cleanup still works. Unlocked keys live in
   memory only (`VaultSession`) and are dropped when the app goes to the background or on "Lock now". Media reads
   decrypt transparently while unlocked; audio is decrypted to a private cache file that is deleted on lock.
5. **Secret ghosts** are concealed (veiled preview, content and description not searched, optional hidden title)
   until revealed by press-and-hold on their page.
6. **Locked collections**: a collection can get a password (PBKDF2 verifier). While locked, its members are left out of
   the Library, search, the Map and AR, and the collection opens only with the password. This hides and gates; it
   does not encrypt the members (password-protect a ghost for that) — stated in the UI.
7. **Memories** (`ghost_moment` table): special dates (yearly), milestones, planned visits, future reminders and
   place memories, each attached to a ghost. A Memories timeline (Today, On this day, Upcoming, Milestones, Past).
8. **Local scheduling**: `ReminderPlanner` (shared, pure) turns capsules and memories into the next local
   notifications; `LocalNotifier` schedules them natively — Android `AlarmManager` (exact when the user allows it,
   otherwise inexact) + a boot receiver; iOS `UNUserNotificationCenter` (max 64 pending). Visibility rules run only
   while the app is open; nothing else runs in the background. A Settings screen explains the Android and iOS limits.

## Files
- shared: `domain/special/{Special,VisibilityEngine,Capsules,Moments,ReminderPlanner,Vault}.kt`,
  `data/repository/SqlSpecialRepositories.kt`, `platform/LocalNotifier.kt`, crypto `expect`/`actual`,
  `AndroidLocalNotifier.kt`, `IosLocalNotifier.kt`; SQL `Moments.sq`, `5.sqm`, schema `6.db`.
- sharedUi: `feature/special/{SpecialScreen,SpecialViewModel,DateTimeControls,MemoriesScreen,MomentEditorScreen,
  ConcealedView}.kt`, `feature/settings/RemindersScreen.kt`; changes to detail, library, collections, map, AR,
  Explore, Create, navigation.
- androidApp: manifest (notification permission, exact alarm, boot), receivers, notification tap navigation.

## Risks
- Exact alarms are restricted on Android 12+ (user-granted); Doze delays inexact alarms. Explained in-app.
- Encryption cost: PBKDF2 at 210k iterations takes ~0.2–0.5 s on a phone (runs off the main thread).
- No device available (same as earlier phases); Robolectric + JVM tests only. iOS compiled, not run.

## Tests
Unit (engine, capsule rules, memory timeline, planner), JVM SQLite + real files (migration v5→v6 with data, guards,
encryption at rest, wrong password, password change, unprotect, protected edit, locked collections, memories),
Robolectric E2E (capsule seal/countdown/open, visibility modes in Library/AR filtering, secret reveal, password
lock/unlock, locked collection, memories + scheduled alarm + posted notification, reminders screen), lint, iOS compile.
