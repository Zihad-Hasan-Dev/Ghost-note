# Store listing — Ghost Notes 1.0.0

Texts for Google Play are in `fastlane/metadata/android/en-US/` (usable with `fastlane supply`; title ≤ 30, short description
≤ 80, full description ≤ 4000, release notes ≤ 500 characters). The same texts work for the App Store.

| Field | Value |
|---|---|
| App name | Ghost Notes |
| Subtitle (App Store, ≤ 30) | Notes you leave in real places |
| Category | Google Play: Lifestyle · App Store: Lifestyle (secondary: Productivity) |
| Content rating | Everyone / 4+ (no user-to-user communication, no shared content, no purchases, no ads) |
| Price | Free, no in-app purchases, no ads |
| Privacy policy | `docs/PRIVACY.md` (publish it at a public URL and give that URL to both stores) |
| Icon | `docs/store/icon-512.png` (Play), `iosApp/.../AppIcon.appiconset/AppIcon-1024.png` (App Store) |
| Feature graphic | `docs/store/feature-graphic.png` (1024 × 500) |
| Screenshots | Phone and tablet: from a device, or the test screenshots in `androidApp/build/screenshots/` |

## Google Play — Data safety form
- **Does the app collect or share any of the required user data types?** No.
  (Data processed only on the device and never sent off it is not "collected" under Play's definition.)
- **Is all user data encrypted in transit?** Yes (the only connection, map tiles, is HTTPS; no user data is sent).
- **Can users request that data be deleted?** Yes — in the app (Settings → Privacy & data → Delete all my data) and by uninstalling.
- Ads: none. Account creation: none. Data sharing with third parties: none.

## Google Play — permissions declarations
- `ACCESS_FINE_LOCATION` (foreground only; no background location).
- `SCHEDULE_EXACT_ALARM`: time capsules and reminders the user set (a "calendar/alarm"-style core feature); the app works with
  inexact alarms if the user refuses.
- `USE_BIOMETRIC`, `CAMERA`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `INTERNET` (map tiles only), `ACCESS_NETWORK_STATE`, `RECEIVE_BOOT_COMPLETED` (re-schedule the user's reminders).

## App Store — App Privacy
- **Data Not Collected.** No tracking (`NSPrivacyTracking = false`, no tracking domains).
- Export compliance: uses only exempt encryption (`ITSAppUsesNonExemptEncryption = false`).

## Review notes (both stores)
Ghost Notes has no accounts, so no demo login is needed. AR needs an ARCore/ARKit-capable device; everything else (creating,
the library, the map, trails, backups) works without AR and without location permission.
