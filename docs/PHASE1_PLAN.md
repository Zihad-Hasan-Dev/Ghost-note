# Phase 1 — Implementation Plan

Written before implementation (Workflow step 2). The as-built record is `PHASE1_REPORT.md`.

## Inspection findings

- The project folder was empty. Nothing existed to preserve.
- Toolchain on the dev machine (Windows 10):
  - Android SDK at `%LOCALAPPDATA%\Android\Sdk` (platforms 35–37.1, build-tools 34/36, emulator, system images 35/37).
  - JDK: Android Studio JBR 25 and `~/.jdks/jbr-21.0.11`.
  - Gradle 9.3.1 and 9.6.0 distributions cached; AGP 9.5.3 and Kotlin 2.4.21 cached.
- No macOS, so iOS targets cannot be compiled or run here. iOS source is written for the iOS toolchain but is unverified until it is built on a Mac.

## Module layout

| Module | Kind | Responsibility |
|---|---|---|
| `shared` | KMP library (Android + iOS) | core (errors, results, logging, lifecycle, clock, ids), domain models, spatial and geo math, repository interfaces, SQLDelight database, data repositories, media storage, platform service interfaces with Android and iOS implementations, Koin modules |
| `sharedUi` | KMP library + Compose Multiplatform | design system, navigation, screens, ViewModels, iOS `MainViewController` |
| `androidApp` | Android application | `Application`, `MainActivity`, manifest, resources, Android-only wiring |
| `iosApp` | Xcode app (XcodeGen spec) | Swift entry point that hosts the shared Compose UI |

## Dependencies (stable versions, checked against Maven on 2026-11-29)

AGP 9.5.3 · Kotlin 2.4.21 · Gradle 9.6.0 · Compose Multiplatform 1.12.2 · CMP Material3 1.9.0 · JetBrains Navigation 2.10.0 · JetBrains Lifecycle 2.11.0 · SQLDelight 2.4.1 · Koin 4.2.2 · Kermit 2.2.0 · kotlinx-coroutines 1.11.0 · kotlinx-serialization 1.13.0 · kotlinx-datetime 0.8.0 · kotlinx-io 0.9.3 · Play Services Location 21.4.0 · ARCore 1.57.0 (capability check only in Phase 1).

## Technical risks

1. **AGP 9 and KMP.** AGP 9 requires the `com.android.kotlin.multiplatform.library` plugin for KMP libraries, and it has built-in Kotlin for app modules. SQLDelight and Compose MP must work with that plugin.
2. **iOS cannot be verified on Windows.** Kotlin/Native Apple targets are disabled on non-Mac hosts.
3. **AR anchors are not persistent.** The domain model must encode this explicitly. Phase 1 only defines interfaces and a capability check.
4. **Android auto-backup** would upload app data to Google Drive, which breaks the "no automatic uploads" rule. It is disabled.

## Testing

- `commonTest`: geo math, geohash, geo index coverage, placement resolution, discovery engine, result and error mapping, content serialization, log buffer, settings codec.
- `androidHostTest` (JVM with the JDBC SQLite driver): schema creation, foreign-key cascades, repositories, media storage with atomic writes and rollback.
- Build: `:androidApp:assembleDebug`, lint, all unit tests.
- Device check: install on an emulator and check the launch and each destination.
