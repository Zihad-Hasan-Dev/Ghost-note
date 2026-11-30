# Phase 6 Report — Ghost Library and Organisation

**Date:** 2026-11-30 · **Version:** 0.6.0 (6) · **Database schema:** v5 · **Status:** implemented and tested on the JVM
(real SQLite, real files, Robolectric driving the real app). The library is ordinary screen UI with no new
hardware, but like every phase so far it has **not been run on a physical device** (no phone or usable emulator here).

Plan: [`PHASE6_PLAN.md`](PHASE6_PLAN.md). Architecture: [`ARCHITECTURE.md` → Ghost library and organisation](ARCHITECTURE.md#ghost-library-and-organisation-phase-6).
Screenshots `47_`–`57_` in `androidApp/build/screenshots/` (copied to [`screenshots/`](screenshots/)).

---

## Requirement-by-requirement audit

"E2E" = Robolectric tests driving the real app (`LibraryFlowTest`): screens, view models, repositories, SQLite and
files. "JVM" = `Phase6DataTest` on real SQLite (JDBC) and real files. "Unit" = shared logic tests (`LibraryTest`).

### Library sections
| Requirement | Implementation | Verified |
|---|---|---|
| All objects | "All": everything not archived or in the trash, with a count | Unit + E2E |
| Text notes · Handwriting · Drawings · Photos · Audio · 3D objects | One section per type (plus Stickers, the seventh type), each with a count | Unit (counts per type) + E2E (Stickers section) |
| Favorites | Star on a ghost's page or bulk "Favourite"; archived favourites only with "Include archived" | Unit + E2E |
| Recent | Opened or changed in the last 30 days, newest activity first. Opening records `last_opened_at`, never "modified" | Unit + JVM + E2E |
| Archived | Kept but hidden from All, Map and AR; archive/unarchive with Undo | Unit + E2E |
| Trash | Restore, delete permanently (confirmed), Empty trash (confirmed); "Deleted … ago" | Unit + JVM + E2E |

### Organisation
| Requirement | Implementation | Verified |
|---|---|---|
| Custom collections | Create, rename, **description**, delete (ghosts kept), bulk add/remove, open as its own library view, "Remove from here" | JVM + E2E |
| Folders | A ghost lives in one folder; create, rename, move, delete (contents move up, never deleted) | JVM + E2E |
| Nested organisation | Folders inside folders (max 6 levels), cycle-proof moves, breadcrumbs, subfolder list, search inside a folder includes its subfolders | Unit + JVM + E2E |
| Custom labels | Named, coloured (8 colours) markers shown on cards; create, edit name/colour, delete | JVM + E2E |
| Tags | Free keywords, case-insensitive, comma entry, suggestions, rename, **merge** by renaming, delete everywhere, max 30 per ghost | Unit + JVM + E2E |
| Favorites | See sections | — |
| Bulk selection | Long-press, tap to add, Select all, Clear; selection limited to what is visible | E2E |
| Bulk actions | Favourite/unfavourite, collection, folder, tag, label, archive/unarchive (Undo), trash (Undo), restore, delete permanently; scope "Remove from here". All-or-nothing transactions | JVM (rollback on failure) + E2E |
| Sorting | Last modified (both ways), created (both ways), title A–Z / Z–A, type, largest, recent activity, nearest (last known location); remembered in settings | Unit (every order) + E2E (persisted, order on screen) |
| Filtering | Type, favourites, include archived, location state (any / has / none / placed in AR / GPS only), distance from you, saved place, created/modified within 24 h / 7 / 30 / 365 days, folder (± subfolders, or unfiled), collection, tag, label; active filters as removable chips | Unit (every dimension) + E2E |
| Search | See "Search system" | — |
| Duplicate detection | Exact / same content (files compared by SHA-256) / same title; "Keep this", "Trash the others", "Not duplicates" (remembered) | Unit + JVM (a real duplicate found by checksum) + E2E |

### Object details (information panel)
| Field | Where | Verified |
|---|---|---|
| Title, object type, creation date, last modified date | Information card (also last opened, favourite, content facts) | E2E |
| Physical location | Saved place it is inside, coordinates, GPS accuracy (or "No location") | E2E |
| Collection | Organisation card: folder path, collections, tags, labels, each with Change and Open | E2E |
| Media details | Storage card: every file (kind, format, size, checksum prefix) + content facts (dimensions, layers, length…) | E2E (no-file case) · JVM (files) |
| Spatial placement status | Spatial placement cards (Phase 3), unchanged | Earlier phases' tests |
| Visibility information | Library / Map / AR status with the reason (trash, archive, hidden at its spot, type turned off in AR settings, GPS-only marker); time-based rules marked "Phase 7" | E2E |
| Storage information | "On this device only", file count and total size, **Check files** (integrity: missing / size / checksum) | E2E (text) · existing JVM integrity tests |

### Search system
| Searches through | How | Verified |
|---|---|---|
| Titles · Descriptions | weighted; whole field > word start > inside a word | Unit + E2E |
| Tags | `#word` = tags only | Unit + E2E |
| Collections | collection names | Unit + E2E |
| Object types | type words ("photo", "voice", "sketch", "3d"…), word starts only | Unit + E2E |
| Locations | saved place the ghost is in (name and description) | Unit |
| (extra) note text, photo captions, sticker labels, folder path, labels | | Unit + E2E |
Every word must match; results show why they matched ("Matched · Tag: #monsoon").

### Deliverable: "A complete personal digital object library"
Built and usable end to end on the JVM. Not yet seen on a phone (see limitations).

---

## 1. Completed features
Everything in the audit, plus: list and grid views (remembered); scoped library screens for any folder, collection,
tag or label with the same search, sort, filter and bulk actions; organise shortcuts with counts on the Library tab;
undo for trash and archive; trashed ghosts show an "In the trash" banner with Restore / Delete permanently on their page;
the details page has favourite / archive / trash buttons in its top bar; duplicating a ghost keeps its folder, tags,
labels and collections. The details page's bin icon now moves to the trash (it used to delete permanently).

## 2. New files
- **shared/commonMain:** `domain/library/Library.kt` (models, `Tags`, `FolderTree`, repository interfaces), `LibraryQuery.kt`
  (`LibraryEngine`, `LibrarySearch`, `LibraryIndex`), `Duplicates.kt` (`DuplicateFinder`); `data/repository/SqlLibraryRepositories.kt`;
  SQL `Library.sq`, `4.sqm`; schema snapshot `databases/5.db`
- **sharedUi:** `feature/library/LibraryViewModel.kt`, `LibraryPanels.kt`, `LibraryOrganize.kt`, `LibraryText.kt`, `OrganizeScreens.kt`
  (`LibraryScreen.kt` and `ObjectDetailScreen.kt` rewritten)
- **Tests:** `shared/commonTest/.../LibraryTest.kt`, `shared/androidHostTest/.../Phase6DataTest.kt`, `sharedUi/commonTest/.../LibraryTextTest.kt`,
  `androidApp/test/.../LibraryFlowTest.kt`
- **Docs:** `PHASE6_PLAN.md`, this report

## 3. Modified files
`GhostObject.sq` (`last_opened_at`, `selectAll`, flag updates that leave "modified" alone), `Collections.sq` (`description`, bulk copy),
`MediaAsset.sq` (`selectAttachedFacts`), `GhostObject.kt` (`lastOpenedAt`, `lastActivityAt`), `Mappers.kt`, `Places.kt` +
`SqlPlacesRepositories.kt` (collection description, bulk membership), `SqlGhostComposer.kt` (duplicate keeps organisation),
`SqlDatabaseInfo.kt`, `SharedModule.kt`, `AppSettings.kt` (library sort and grid); `GhostIcons.kt` (folder, archive, tag, label,
grid, rows, sort, select), `Routes.kt`, `AppShell.kt`, `UiModule.kt`, `PlacesScreens.kt` (collections open as library views,
descriptions), `CreateScreen.kt` (stale Phase 3 notice replaced); tests `AppSmokeTest.kt` (trash then delete), `ScreenshotTest.kt`,
`SpatialPlacementServiceTest.kt` (schema v5); `gradle.properties` (0.6.0 / 6); `ARCHITECTURE.md`, `README.md`.

## 4. Dependencies added
**None.**

## 5. Tests performed
| Suite | Count | Phase 6 coverage |
|---|---|---|
| `shared` (common logic + JVM SQLite) | **213** (17 new) | `LibraryTest` (11): tag rules, folder paths/subtrees/cycles/depth/orphans, every section and count, every filter dimension and their combination, every sort order (incl. nearest without a location), search in every field (`#tag`, quotes, type words only at word starts, every word must match, ranking, snippets), the index join, duplicates (exact by checksum, same content, same title, spot distance, trash excluded, dismissal, missing files), settings round trip. `Phase6DataTest` (6): nested folders (unique sibling names, depth limit, cycle refusal, delete moves contents and subfolders up with renaming, bulk move rolled back on failure, cascade), tags (case-insensitive spelling reuse, merge by rename, counts excluding the trash, 30-tag limit with full rollback), labels and bulk collections (+ description), favourite/archive/trash/restore not changing "modified", `last_opened_at`, permanent deletion of rows **and files**, Empty trash, duplicate keeps organisation and is found as an exact duplicate by SHA-256, **migration of a v4 database with data** |
| `sharedUi` | **13** (3 new) | library labels, match reasons, scope keys |
| `androidApp` Robolectric | **25** (3 new in `LibraryFlowTest`) | sections and counts, search with reasons, type words, no-match state, sort (persisted, order on screen), filter + chip + clear, grid/list (persisted); long-press selection, bulk favourite, new collection / folder / tags / coloured label for two ghosts at once, tag and collection search, tag / collection / label scope screens, "Remove from here", archive + Undo, Archived section, trash, Trash section, restore, delete permanently with confirmation; Folders screen (top-level + nested), details Organisation → folder, favourite, archive banner, information/visibility/storage panels, `last_opened_at` without changing "modified", folder scope with breadcrumb, Duplicate → Duplicates screen → Trash the others. `AppSmokeTest` now deletes through the trash. |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification v1→v5; iOS Kotlin compile (`iosArm64`, `iosSimulatorArm64`) for `shared` and `sharedUi` |

**Total: 251 automated tests, 0 failures** in the final full build. Screenshots `47_`–`57_` were reviewed (bugs 1–2 below were found that way).

Flaky test note (honest): under full-build load `StudioFlowsTest.photoAudioStickerAnd3DObjects` (Phase 2) timed out once, as noted in earlier phases; it passed in the final build. `LibraryFlowTest` failed twice under load before bug 4 was fixed; after the fix it passed 3/3 alone and in the final build.

## 6. Build status
`./gradlew build`: **BUILD SUCCESSFUL** (final run).
- `androidApp-debug.apk` and `androidApp-release-unsigned.apk` (R8) built.
- No new permissions (still location, camera, microphone, `INTERNET` for map tiles only).
- iOS framework link tasks are skipped (need macOS). No iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase:
1. **The bulk action bar hid "Move to trash"** off the right edge on a phone (it scrolled sideways). It now wraps onto a second row
   (found in screenshot review).
2. **Duplicate rows wrapped mid-date and cut off "no location"**. Split into two lines; ghosts without files say "No files" instead of "0 B".
3. Picker buttons were all labelled "Create", the same as the Create tab behind the panel; they now say what they do
   ("Create and add", "Create and move", "Create and apply").
4. **A quick tap right after a long-press could open a ghost instead of selecting it** (and the bulk bar could appear late) on a busy
   device, because selection went through the list state that is recomputed off the main thread. Selection is now its own state,
   shown and used immediately (found by the E2E test under build load).
5. **Empty type sections were hidden** from the section row (e.g. Handwriting with no ghosts). Every section is now always shown with
   its count; an empty one explains how to fill it (found in the audit).
6. Two older tests pinned schema v4 / the old table list; updated to the current schema.

## 8. Remaining limitations (honest list)
- ⚠ **No physical-device run** (Android or iOS). iOS is compiled only (no Mac).
- **Location search** covers saved places (name and description), not street names or raw coordinates.
- **Nearest first / distance filter** use the last known location only (no GPS is started by the Library); without one they say so and
  fall back.
- **Trashed ghosts have no location in the Library** (their placements are left out of discovery by design), so location filters and
  place search do not apply in the Trash section.
- **No automatic emptying of the trash**: ghosts stay there until you restore or delete them.
- **Time capsules, scheduled and conditional visibility, locked/secret collections** are Phase 7 (the visibility panel says so).
- Very large libraries (tens of thousands of ghosts) are filtered in memory on a background thread; this has not been profiled on a device.

## 9. Next phase readiness
Ready for **Phase 7 (Time, visibility and special experiences)**: the visibility panel already lists why a ghost is or is not shown in the
Library, on the Map and in AR, so time and condition rules can be added as further reasons; collections and folders exist for "locked
collections".

## How to test on a device
1. `./gradlew :androidApp:assembleDebug`, then `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. Create a few ghosts of different types. Open **Library**: sections with counts, search (try a tag with `#`, a type word like "photo",
   a saved place's name), sort, filters, grid.
3. Long-press a ghost, tap others, try every action in the bottom bar; Undo after Archive or Move to trash.
4. **Folders**: make a folder and a subfolder, move ghosts in, open the folder (breadcrumbs), delete the parent (contents move up).
5. Open a ghost: star, archive, trash (banner → Restore), Organisation → Change, Storage → Check files.
6. Duplicate a ghost, then **Duplicates** on the Library tab: "Trash the others" or "Not duplicates".
7. Logcat tags: `Library`, `Folders`.
