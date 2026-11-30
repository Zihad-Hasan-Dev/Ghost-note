# Phase 6 Plan — Ghost Library and Organisation

**Starting point (inspected 2026-11-30):** v0.5.0, schema v4, 228 tests. The Library tab was a flat list with a
"Phase 6" notice. `ghost_object` already had `is_favorite`, `is_archived`, `trashed_at`, but no UI used archive or
trash, and the detail screen's bin icon deleted permanently. Collections (Phase 5) had create/rename/delete and
per-ghost membership only.

## Design decisions
| Concept | Meaning in Ghost Notes | Storage |
|---|---|---|
| **Folder** | Where a ghost lives. A ghost is in at most one folder; folders nest (max depth 6). Deleting a folder moves its contents up one level. | `ghost_folder(parent_id)`, `folder_member(object_id PK)` |
| **Collection** | A hand-picked set ("Rooftop poems"). A ghost can be in many. Now with a description. | `ghost_collection` (+`description`), `collection_member` |
| **Label** | A small, coloured marker set by the user ("Important", "To revisit"), shown on cards. | `ghost_label(color)`, `label_member` |
| **Tag** | A free keyword typed on the ghost (`#poem`). Case-insensitive, renamable and mergeable across the library. | `object_tag(object_id, tag_key)` |
| **Archive** | Out of the way but kept: hidden from All, Map (unless asked) and AR. | `is_archived` |
| **Trash** | Removed but recoverable. Permanent deletion only from the trash (or Empty trash), with confirmation. | `trashed_at` |
| **Recent** | Opened or changed in the last 30 days. Opening a ghost records `last_opened_at` without changing "modified". | `ghost_object.last_opened_at` |

Schema v5 (`4.sqm`): two `ALTER TABLE … ADD COLUMN` and six new tables. Nothing existing is rewritten.

## Shared code (portable, unit-tested)
- `domain/library/Library.kt`: models, `Tags` (normalise/parse), `FolderTree` (paths, descendants, cycle and depth
  checks), repository interfaces (`FolderRepository`, `TagRepository`, `LabelRepository`, `LibraryRepository` for bulk
  actions, media facts, opened time and duplicate dismissals).
- `domain/library/LibraryQuery.kt`: `LibraryEngine` — sections and counts, filters (type, collection, folder ±
  subfolders, unfiled, tag, label, favourite, location state, saved place, created/modified date range, distance,
  include archived), sorting (modified, created, title, type, size, recent activity, nearest), and search across title,
  description, note text, tags, collections, folders, labels, type words and saved places, with "matched in" reasons.
- `domain/library/Duplicates.kt`: exact duplicates, same content (identical media files by SHA-256), same title.
- Data: `SqlLibraryRepositories.kt` (transactional bulk operations; files deleted after commit), composer duplicate
  copies organisation.

## UI (common Compose)
- Library tab: sections with counts, search, sort menu, filter sheet, list/grid, long-press multi-select with bulk bar
  (favourite, archive, collection, folder, tag, label, trash / restore, delete), undo for trash, organise shortcuts.
- Scoped library screens for a folder (breadcrumbs, subfolders), collection, tag, label.
- Organise screens: Folders (tree), Collections, Tags, Labels, Duplicates.
- Object details: favourite, archive, trash/restore, organisation editor, full information panel (title, type,
  created, modified, last opened, physical location and place, collections, folder path, tags, labels, media files
  with integrity check, spatial status, visibility, storage).

## Tests
Common unit tests for the engine, search, tags, folder tree and duplicates; JVM SQLite tests for every repository,
bulk transactions, file deletion, migration v4→v5 with data; Robolectric E2E `LibraryFlowTest` driving the real UI.

## Risks
- Large libraries: lists are lazy; filtering runs off the main thread.
- Robolectric stalls on text fields inside dialogs: pickers are inline panels, not dialog windows.
