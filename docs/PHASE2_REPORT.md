# Phase 2 Report — Ghost Creation Studio

**Date:** 2026-11-29 · **Version:** 0.2.0 (2) · **Database schema:** v2 · **Status:** Complete.
Some items could not be run in this environment; they are marked ⚠ below.

Screenshots, rendered from the real app by the test suite: [`docs/screenshots/`](screenshots/) (files `10_`–`25_` are new in Phase 2).

---

## Requirement-by-requirement audit

Each line is a requirement from the master prompt's Phase 2 section, with where it lives and how it was checked.
"E2E" means the Robolectric test drives the real app UI and then checks SQLite and the media files.

### Text notes — `feature/studio/text/TextStudio.kt`, `render/TextRender.kt`, `domain/creative/RichTextEditing.kt`
| Requirement | Implementation | Verified |
|---|---|---|
| Rich text editor | WYSIWYG: you type into the finished card. Formatting is stored as `TextSpan` ranges that move with every edit; formats toggled at a collapsed cursor apply to the next typed text | 11 unit tests + E2E (bold span stored at the right range) |
| Titles and descriptions | Title is editable inside the card (or in Details); description in Details | E2E |
| Multiple fonts | Sans, Serif, Mono, Script, Light, Display (system families, so no font files to download) | screenshot |
| Font sizing | Note font size 10–64 pt, plus relative size spans 75–200 % on selected text | unit tests |
| Text colours | Note text colour, plus per-selection colour and highlight | unit tests |
| Background colours | Colour + opacity slider | screenshot |
| Note themes | 8 themes (Mist, Moss, Slate, Glass, Signal, Paper, Ember, Whisper) that set colours, font and frame | E2E (theme id + glow stored) |
| Formatting | Bold, italic, underline, strikethrough, colour, highlight, size, clear | unit tests |
| Alignment | Start, centre, end, justify | — |
| Custom dimensions | Width 120–800 pt, fit-to-text or fixed height, padding | — |
| Transparency | Object opacity (Style) and background opacity | unit tests (sanitising) |
| Shadows | None / soft / medium / strong, with colour | screenshot |
| Rounded corners | 0–64 pt | screenshot |

### Handwriting — `feature/studio/canvas/*`, `render/DrawingRender.kt`
| Requirement | Implementation | Verified |
|---|---|---|
| Finger-based writing | One finger writes (with pressure where the screen reports it); two fingers zoom and pan the page | E2E (swipes become strokes) |
| Multiple pen types | Pen, pencil, fountain pen (pressure + speed width), marker, highlighter, calligraphy (45° nib) | E2E (pen + fountain stored) |
| Brush sizes | 1–80 px | — |
| Colours | Swatches, recent colours, full HSV picker with opacity and hex | — |
| Eraser | Pixel eraser (removes ink only on its layer) and stroke eraser (removes whole strokes) | — |
| Undo and redo | 60 steps, whole-document snapshots | E2E |
| Clear canvas | "Clear page", undoable | — |
| Save as an object | Stroke document (JSON) + PNG render stored as media; paper style (plain/lined/grid/dots) | E2E (PNG decodes at page size), edit-and-save again E2E |

### Drawing studio — same engine, all tools enabled
| Requirement | Implementation | Verified |
|---|---|---|
| Multiple brushes | 9: pen, pencil, marker, brush (taper), airbrush, neon, calligraphy, highlighter, fountain | screenshot |
| Layers | Up to 12: add, duplicate, delete, rename, reorder, hide, opacity; each layer composited separately | E2E (2 layers stored) |
| Colour picker | HSV square, hue and opacity bars, hex entry, 24 swatches, recent colours | — |
| Shapes | Line, arrow, rectangle, ellipse, triangle, star; outline width and optional fill | E2E |
| Fill tools | Scanline flood fill with tolerance on the current layer (+ shape fills) | 4 unit tests + E2E |
| Eraser | Pixel eraser per layer | — |
| Undo and redo | As above | — |
| Image import | From library or camera; drag, pinch to resize/rotate, opacity, then place on a layer | E2E (image stored as its own asset) |
| Canvas resizing | Presets and custom 128–2048 px, scale content or keep size centred | unit test |
| Export drawings | PNG through the system "Save as" (Android) / share sheet (iOS), from the studio or the detail screen | E2E (fake exporter receives a .png) |

### Photo objects — `feature/studio/photo/PhotoStudio.kt`, `render/PhotoRender.kt`
| Requirement | Implementation | Verified |
|---|---|---|
| Camera capture | Android: system camera app via `ActivityResultContracts.TakePicture` + FileProvider (asks for the camera permission first). iOS: `UIImagePickerController` | ⚠ not run on a device (no camera on the JVM; a fake returns a real JPEG) |
| Gallery import | Android: system photo picker (no permission). iOS: `PHPickerViewController` | E2E with the fake |
| Cropping | Draggable crop rectangle, aspect presets (free, 1:1, 4:3, 3:4, 16:9, 9:16) | screenshot |
| Rotation | 90° turns, horizontal flip, straighten ±45° (auto-zoom so no empty corners) | E2E (render is 480×640 after a quarter turn of 640×480) |
| Image adjustments | Brightness, contrast, saturation, warmth (one GPU colour matrix) | unit test |
| Frames | None, thin, instant, film, glow, mat | E2E |
| Captions | Below, on photo (bottom), on photo (top) | E2E |
| Transparency | Object opacity (Style tab) | — |
| Image positioning | Pan and zoom inside the frame (drag/pinch on the preview, or sliders) | — |

Edits are **non-destructive**: the normalised original (EXIF-rotated, ≤ 2048 px JPEG) is kept and a rendered copy is stored for display and later for AR.

### Audio objects — `feature/studio/audio/AudioStudio.kt`, `AndroidAudio.kt`, `IosAudio.kt`
| Requirement | Implementation | Verified |
|---|---|---|
| Voice recording | Android `MediaRecorder`, iOS `AVAudioRecorder`; AAC .m4a, mono, 44.1 kHz; up to 10 min | ⚠ fake recorder on the JVM |
| Playback | Android `MediaPlayer`, iOS `AVAudioPlayer`; in the studio and on the detail screen | ⚠ fake player on the JVM |
| Pause and resume | Recording and playback. Recording also pauses automatically when the app leaves the screen | E2E (incl. background pause) |
| Trimming | Non-destructive: drag the handles; playback and the waveform honour the trim; the original is kept | unit tests + validation tests |
| Waveform visualisation | Live input meter while recording; saved waveform with trim window and playhead | screenshot |
| Recording duration | Live timer; durations everywhere | E2E |
| Audio thumbnails | Mini waveform + trimmed length in the library | screenshot |
| Local audio storage | Media store (checksummed, rolled back on failure) | E2E (bytes match) |

### Other objects
| Requirement | Implementation | Verified |
|---|---|---|
| Stickers | 31 built-in vector stickers and emoji in 5 categories; colour, size, rotation, glow | E2E |
| Decorative elements | Decor category: ring, orbit, halo, constellation, frame corners, divider, dashed circle, ribbon and tag with your own label | screenshot |
| 3D objects | 8 procedural meshes (cube, sphere, pyramid, cylinder, cone, torus, crystal, capsule); colour, 5 materials, wireframe, proportions, real-world size; live lit preview you can rotate | mesh unit tests + E2E |
| Custom object styles | `ObjectStyle` on every object (opacity, corners, shadow + colour, glow + strength, border) and **named saved styles** you can reuse | unit + repository tests |
| Future extensible media types | Sealed `GhostContent` with `Unsupported` fallback, `mediaIds`/`remapMedia` contract, `StudioRegistry`, `GhostObjectView`, new `MediaKind`s | unit tests |

### Every object: editable, duplicable, movable, deletable, locally saved
| | Implementation | Verified |
|---|---|---|
| Editable | Detail → Edit opens the right studio with the object loaded; Phase 1 plain notes open as rich text | E2E (handwriting, drawing), repository tests |
| Duplicable | Detail → Duplicate copies the object, **its files** and its GPS position (never AR anchors) | repository test + E2E |
| Movable | Detail → Move: move to current GPS position, add one, or remove it (AR placement is reset on move). Inside studios, content is positioned on the canvas/frame | repository test (⚠ real GPS needs a device) |
| Deletable | Permanent delete with confirmation; cascades to placement, media rows and files | repository tests + Phase 1 E2E |
| Locally saved | SQLite + private media folder; atomic save with rollback; startup clean-up of interrupted saves | 13 composer tests |

---

## 1. Completed features
Everything in the audit above. In addition:
- **Atomic saves (`SqlGhostComposer`).** Files are stored unattached, then attached in the same transaction that writes the object. Any failure removes what was written. Replaced files are deleted only after the commit.
- **Schema v2 migration** (`1.sqm`): `ghost_object.style_json` + `style_preset` table. Tested by opening Phase 1's real v1 database file (with a row in it) and checking the data, the default style and the pre-migration backup.
- **Startup clean-up** (`MediaMaintenance`): removes files from interrupted saves (> 24 h old and never attached) and orphan files. Attached and in-progress files are never touched.
- **Unsaved-changes protection:** closing a studio or pressing system Back asks before discarding.
- Library rows show real **thumbnails** of every type. The detail screen shows the object as it will look when placed, plus type-specific facts (size, layers, strokes, length…).
- The Phase 1 *Quick note* is replaced by the Text studio, as the Phase 1 report said it would be.

## 2. New files (46 source/test files, plus this report and 16 screenshots)
- **shared:** `domain/model/Content.kt`, `domain/creative/{RichTextEditing,CreativeMath}.kt`, `data/repository/{SqlGhostComposer,SqlStylePresetRepository,ObjectRows}.kt`, `data/media/MediaMaintenance.kt`, `platform/{CreativeServices,LocalFiles}.kt`, `androidMain/platform/{AndroidMediaServices,AndroidAudio}.kt`, `iosMain/platform/{IosMediaServices,IosAudio}.kt`, SQL `1.sqm`, `StylePreset.sq`, schema snapshot `databases/2.db`
- **sharedUi:** `platform/ImageCodec.kt` (+ `.android.kt`, `.ios.kt`), `media/MediaLoader.kt`, `render/{StyleRender,TextRender,DrawingRender,PhotoRender,AudioRender,StickerRender,ModelRender,GhostObjectView}.kt`, `feature/studio/{StudioBase,StudioUi,StudioRegistry}.kt`, `feature/studio/text/TextStudio.kt`, `feature/studio/canvas/{CanvasStudioViewModel,CanvasView,CanvasStudioScreen}.kt`, `feature/studio/photo/PhotoStudio.kt`, `feature/studio/audio/AudioStudio.kt`, `feature/studio/sticker/StickerStudio.kt`, `feature/studio/model/ModelStudio.kt`
- **androidApp:** `res/xml/file_paths.xml`
- **Tests:** `shared/commonTest/.../CreativeTest.kt`, `shared/androidHostTest/.../ComposerTest.kt`, `sharedUi/commonTest/.../RenderMathTest.kt`, `androidApp/test/.../{StudioFlowsTest,E2E,TestSupport}.kt`
- **Docs:** this report; screenshots `10_`–`25_`

## 3. Modified files
- **shared:** `GhostObject.kt` (style, `mediaIds`/`remapMedia`), `MediaAsset.kt` (DOCUMENT, RENDER kinds), `Repositories.kt` (`GhostComposer`, `GhostDraft`, `DraftMedia`, `StylePresetRepository`, `MediaRepository.get`), `Mappers.kt`, `SqlGhostObjectRepository.kt`, `FileMediaRepository.kt`, `SqlDatabaseInfo.kt`, `AppInitializer.kt`, `SharedModule.kt`, `GhostObject.sq`, `MediaAsset.sq`, Android and iOS platform modules
- **sharedUi:** `CreateScreen.kt`, `LibraryScreen.kt`, `ObjectDetailScreen.kt`, `Routes.kt`, `AppShell.kt`, `UiModule.kt`, `GhostIcons.kt` (+20 icons), `build.gradle.kts`
- **androidApp:** `AndroidManifest.xml` (FileProvider, camera-app query), `MainActivity.kt` (binds media launchers), tests `AppSmokeTest.kt`, `ScreenshotTest.kt`
- **iosApp:** `Info.plist` (`NSPhotoLibraryAddUsageDescription`)
- **Build:** `gradle/libs.versions.toml`, `gradle.properties` (version 0.2.0 / 2)
- **Removed:** `feature/create/QuickNoteScreen.kt` (replaced by the Text studio)

## 4. Dependencies added
| Library | Version | Why |
|---|---|---|
| `org.jetbrains.compose.ui:ui-backhandler` | 1.12.2 (same as Compose MP, already in the dependency graph) | System Back asks before discarding studio changes, on Android and iOS |

Nothing else. Camera, photo picker, audio, image codecs and export use platform APIs (Activity Result, MediaRecorder/MediaPlayer, BitmapFactory, ExifInterface, FileProvider; UIKit, PhotosUI, AVFAudio, Skia).

## 5. Tests performed
| Suite | Count | Covers |
|---|---|---|
| `shared` common + JVM SQLite | **99** (60 new) | rich-text span maths (typing, deleting, toggling, valued spans, pending formats), flood fill (walls, corners, tolerance), waveform, every 3D mesh valid, every content type round-trips with a stable stored name, media remapping, style and photo sanitising; composer: create/attach/rollback/missing files/update replaces files/foreign files rejected/type change rejected/duplicate copies files and location/move/remove/audio trim validation/photo keeps original; style presets; startup clean-up; **v1 → v2 migration of a real Phase 1 database** |
| `sharedUi` | **10** (4 new) | colour storage and hex parsing, photo geometry and colour matrix, canvas resize, sticker/theme ids unique, every type has a studio |
| `androidApp` Robolectric, real renderer | **9** | smoke test now creates a formatted, themed note in the Text studio; **every studio end to end**: handwriting (undo, redo, pen change, save, edit, save again), drawing (shape, fill, layer, stroke, imported image, export, duplicate, edit the copy and keep its image), photo (import, rotate, frame, caption, render size), audio (record, pause, resume, stop, save), sticker, 3D; background pauses a recording; discard dialog; 25 screenshots |
| Static | — | Android lint: **No issues found**; SQLDelight migration verification; iOS Kotlin compile for `iosArm64` + `iosSimulatorArm64`, main and test, both modules |

**Total: 118 automated tests, 0 failures.**

## 6. Build status (`./gradlew clean build`, run 2026-11-29)
- `BUILD SUCCESSFUL`.
- `androidApp-debug.apk` and `androidApp-release-unsigned.apk` (R8-minified) built.
- Release manifest permissions: location, camera, microphone, plus one AndroidX-internal one. **Still no `INTERNET` permission.**
- iOS framework link tasks are skipped (they need macOS). No iOS binary was produced.

## 7. Known bugs
None open. Found and fixed during this phase:
1. **Photo flip went the wrong way after a rotation.** Flip was applied before the quarter turns, so after a 90° turn "flip horizontally" mirrored vertically. Fixed by flipping after the rotation.
2. **Canvas gestures used stale zoom.** The gesture handler captured the first frame's view geometry. Fixed with a live geometry holder and a correct zoom-around-the-fingers formula.
3. **Init-order bug in the canvas studio** (a field used before its initialiser ran). Restructured.
4. **Library text thumbnails were clipped on the left.** Found in the screenshots. Replaced with a real miniature.
5. **Handwriting ink was too thin by default.** Found in the screenshots. Default raised from 5 to 8 px.
6. **iOS share sheet "Save Image" would have crashed** without `NSPhotoLibraryAddUsageDescription`. Added.
7. **A recording would silently capture nothing in the background** on Android. It now pauses when the app leaves the screen and tells the user.

## 8. Remaining limitations (honest list)
- ⚠ **Not run on a physical device or emulator.** The drive still does not have room for the emulator. Real camera capture, the photo picker UI, real microphone recording and playback, real GPS for Move, and the "Save as" dialog are implemented with platform APIs but were exercised only through fakes on the JVM. Everything after those services (decoding, editing, rendering, saving, files, database) is the real code and is tested.
- ⚠ **iOS not linked or run.** All iOS Kotlin (camera, PHPicker, share sheet, AVAudioRecorder/Player, Skia codec) compiles. Linking and running need a Mac.
- **Audio trimming is non-destructive.** The full recording is stored and the trim is applied on playback. This keeps trims adjustable, but a trimmed clip still uses the storage of the whole recording. Destructive "save trimmed copy" could be added later.
- **Fonts are system families** (6 styles). Bundling custom typefaces is not done.
- **3D objects are the 8 built-in procedural shapes.** Importing your own 3D files is the Phase 8 "3D object studio". The UI says so.
- **Studio state is not kept across process death.** Unsaved work in an open studio is lost if Android kills the app in the background. Saved objects are never affected. Rotation is fine (ViewModels).
- **Fill samples only the current layer** (like "sample current layer" in desktop editors).
- Trash/restore, collections, favourites and search are Phase 6. AR placement is Phase 3. Both are labelled in the UI.

## 9. Next phase readiness
Ready for **Phase 3 (AR engine and spatial placement)**:
- Every visual object already has a **render asset** (PNG/JPEG) to use as an AR texture: handwriting, drawings and photos. Text, audio and stickers have deterministic renderers. 3D objects have **real meshes** (`PrimitiveMeshes`) for the native renderer.
- Objects carry **real-world size hints**: note card size in points, `Model3D.sizeCm`, sticker size.
- `ObjectStyle` (opacity, glow, shadow) is ready to drive AR materials.
- `GhostComposer.moveTo` already resets spatial data when an object moves, and `Placement` is untouched by Phase 2, so Phase 3 can add anchors and relocalisation without a schema change.

## How to try it
1. Build and install: `./gradlew :androidApp:assembleDebug`, then `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. **Create → Text note:** type into the card, select text and use Bold/Italic/…, pick a theme, change width/height in *Card*, transparency/shadow/corners in *Style*, title and location in *Details*. Tap **Save**.
3. **Create → Handwriting:** write with one finger, pinch with two to zoom, try *Fountain pen*, the eraser and *Erase strokes*, Undo/Redo, *Page* for lined/grid paper.
4. **Create → Drawing:** brushes, *Shapes* (drag), *Fill* (tap inside a shape), *Layers*, the image button to import and place a photo, *Canvas* to resize, the export icon to save a PNG.
5. **Create → Photo:** take or choose a photo, then crop, rotate, adjust, frame, caption, and drag/pinch it in *Position*.
6. **Create → Audio:** record, pause, resume, stop, play, drag the trim handles.
7. **Create → Sticker & decor** and **3D object** (drag the preview to turn it).
8. Open anything from **Library**: Edit, Duplicate, Move (to your GPS position, or remove it), Export (PNG/JPEG/M4A), Delete.
9. In any studio's *Style* tab, **Save current style…**, then apply it on another ghost.
