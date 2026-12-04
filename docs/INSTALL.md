# Installing Ghost Notes

## Requirements
| | Android | iOS |
|---|---|---|
| System | Android 8.0 (API 26) or newer | iOS 16 or newer (iPhone, iPad) |
| AR | An [ARCore-supported device](https://developers.google.com/ar/devices) with Google Play Services for AR (installed on first use). Without it everything except the AR camera works. | Any device with an A12 chip or newer for people occlusion; AR itself works on all iOS 16 devices |
| Depth / occlusion | Devices with the ARCore Depth API (most recent mid/high-end phones; best with a depth sensor) | People occlusion: A12+; walls/furniture occlusion is not available on iOS |
| Storage | ~40 MB for the app, plus what you create | same |

## Android — from a build
1. Build the APK (see [RELEASE.md](RELEASE.md)): `./gradlew :androidApp:assembleQa` for testing, or a signed `assembleRelease`.
2. Install with a USB cable and developer options on:
   ```powershell
   adb install -r androidApp/build/outputs/apk/qa/androidApp-qa.apk
   ```
   or copy the APK to the phone and open it (allow "Install unknown apps" for the file manager when Android asks).
3. Open **Ghost Notes**. It asks for each permission only when a feature needs it.

Debug (`com.ghostnotes.app.debug`), QA (`.qa`) and release (`com.ghostnotes.app`) builds install side by side and do not share data.

## Android — from Google Play
Install from the store listing. Updates keep all data (the database migrates automatically; a copy of the old database is
kept in the app's backups folder before any migration).

## iOS
1. On a Mac: `cd iosApp && xcodegen generate && open GhostNotes.xcodeproj`.
2. Choose your team under Signing & Capabilities, connect the iPhone, select it and press Run. The first run builds the Kotlin
   framework through Gradle (a few minutes).
3. On the iPhone: Settings → General → VPN & Device Management → trust the developer certificate (for development builds).
4. For TestFlight / the App Store, see [RELEASE.md](RELEASE.md#ios).

## Moving to a new phone
Settings → Backup & restore → **Export to a file** (optionally with a password) → move the `.ghostnotes` file → on the new
phone: Backup & restore → **Import a file** → Replace everything (or Add what is missing). Android ↔ iOS works in both
directions. AR placements are kept; each ghost is found again from its saved surface picture the first time you look at it.

## Uninstalling
Uninstalling removes everything the app stored, including its local backups. Export first if you want to keep your ghosts.
