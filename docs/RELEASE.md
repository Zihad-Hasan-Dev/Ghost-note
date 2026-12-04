# Releasing Ghost Notes

## Versions
- One source of truth: `ghostnotes.versionName` and `ghostnotes.versionCode` in `gradle.properties`.
- iOS: `MARKETING_VERSION` and `CURRENT_PROJECT_VERSION` in `iosApp/project.yml` must match (`Phase10DataTest` fails otherwise).
- Every store upload needs a higher `versionCode` / build number. Add a section to [`CHANGELOG.md`](CHANGELOG.md) (the test checks it).
- Database changes: a new `N.sqm` migration, the `.sq` files updated, then `./gradlew :shared:generateCommonMainGhostDatabaseSchema`
  on its own (it writes `databases/N+1.db`, which the migration check uses).

## Build configurations (Android)
| Build type | Application id | Minified (R8) | Signed with | Use |
|---|---|---|---|---|
| `debug` | `com.ghostnotes.app.debug` | no | debug key | development, tests |
| `qa` | `com.ghostnotes.app.qa` | yes | debug key | **device testing of the release code** (R8 problems only appear in minified builds); installs next to the store app |
| `release` | `com.ghostnotes.app` | yes, resources shrunk | your upload key | Play Store / sideloading |

```powershell
./gradlew :androidApp:assembleQa          # androidApp/build/outputs/apk/qa/androidApp-qa.apk
./gradlew :androidApp:bundleRelease       # androidApp/build/outputs/bundle/release/androidApp-release.aab (Play)
./gradlew :androidApp:assembleRelease     # androidApp/build/outputs/apk/release/androidApp-release.apk (sideloading)
```
The R8 mapping file for crash reports is `androidApp/build/outputs/mapping/release/mapping.txt`; keep it with each release.

## Android signing
The keystore never goes into the repository (`*.jks`, `*.keystore`, `keystore.properties` are git-ignored).

1. Create an upload key once (keep the file and passwords in a password manager and an offline backup; losing it means you
   cannot update the app unless Play App Signing holds the app signing key):
   ```powershell
   keytool -genkeypair -v -keystore ghostnotes-upload.jks -alias ghostnotes -keyalg RSA -keysize 4096 -validity 10000
   ```
2. Tell the build where it is — either a `keystore.properties` file in the project root:
   ```properties
   storeFile=../ghostnotes-upload.jks
   storePassword=…
   keyAlias=ghostnotes
   keyPassword=…
   ```
   (`storeFile` is relative to the project root), or environment variables (CI): `GHOSTNOTES_KEYSTORE`,
   `GHOSTNOTES_KEYSTORE_PASSWORD`, `GHOSTNOTES_KEY_ALIAS`, `GHOSTNOTES_KEY_PASSWORD`.
3. Build: `./gradlew :androidApp:bundleRelease`. Without a keystore the release builds **unsigned** and Gradle prints a warning.
4. Check the signature of an APK: `apksigner verify --print-certs androidApp/build/outputs/apk/release/androidApp-release.apk`
   (APK Signature Scheme v2 and v3; v1 is off because the minimum is Android 8).
5. Google Play: enrol in **Play App Signing** and upload the `.aab`; Play re-signs it with the app signing key and serves
   device-specific APKs (language, density and ABI splits are enabled).

## iOS
On a Mac with Xcode 15+ and XcodeGen:
```bash
cd iosApp && xcodegen generate && open GhostNotes.xcodeproj
```
1. Select the GhostNotes target → Signing & Capabilities → your team; let Xcode manage signing (the bundle id is `com.ghostnotes.app`).
2. Product → Archive (Release configuration: optimised Swift, dSYM for crash reports), then Distribute App → App Store Connect.
3. The archive contains the app icon (`AppIcon`), the launch screen (`LaunchLogo` on the app background), and the privacy
   manifest `PrivacyInfo.xcprivacy` (no tracking, no collected data; disk-space and boot-time API reasons). Export compliance:
   `ITSAppUsesNonExemptEncryption = false` (only standard HTTPS and AES for the user's own data).
4. App Store privacy "nutrition label": **Data Not Collected**.

## Store listing
Texts, category and the Data safety / App Privacy answers: [`store/LISTING.md`](store/LISTING.md). Artwork: `docs/store/icon-512.png`,
`docs/store/feature-graphic.png` (regenerate with `python docs/store/make_artwork.py`). Screenshots: run
`./gradlew :androidApp:testDebugUnitTest` and take them from `androidApp/build/screenshots/` (phone and tablet sizes), or from a device.

## Release checklist
1. `./gradlew build` is green (all tests, lint, migration check, iOS Kotlin).
2. Version bumped on both platforms; CHANGELOG entry written.
3. `assembleQa` installed on at least one ARCore phone and one non-ARCore phone; run the device checklist in [`QA.md`](QA.md).
4. Signed `bundleRelease`; mapping file archived; tag the commit `v<versionName>`.
5. iOS archive built and run on an iPhone (the iOS app has never been linked on Windows).
