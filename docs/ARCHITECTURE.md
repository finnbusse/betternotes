# BetterNotes – Architecture

BetterNotes is a handwriting-first notes app for Android tablets: notebooks, infinite
whiteboards, PDF annotation, audio-synced notes and full text search.
Kotlin + Jetpack Compose (Material 3 Expressive) on top of a native Rust ink engine.

```
┌────────────────────────────── app (Kotlin, single Gradle module) ──────────────────────────────┐
│ feature/library  feature/search  feature/settings  feature/audio                               │
│ feature/editor/chrome  ──EditorController──▶  feature/editor/canvas ──▶ feature/editor/render   │
│ feature/pdf (PdfRenderer, import, export)      feature/handwriting (ML Kit, search indexing)   │
│ core/data (Room, DataStore, files)   core/engine (JNI, PageStore)   core/ui (theme, components) │
└───────────────────────────────────────────┬─────────────────────────────────────────────────────┘
                                             │ JNI (primitive arrays, direct ByteBuffers, JSON)
┌───────────────────────────────────────────▼─────────────────────────────────────────────────────┐
│ engine/ (Rust workspace)   bn-core: ink model, stroke geometry, tile renderer, erasers, lasso,  │
│ shapes, undo, storage      bn-pdf: links, text, export composition      bn-jni: JNI glue (cdylib)│
└──────────────────────────────────────────────────────────────────────────────────────────────────┘
```

## 1. Build and test

| What | Command |
| --- | --- |
| Compile app | `scripts/gw :app:compileDebugKotlin` |
| Unit + screenshot tests | `scripts/gw :app:testDebugUnitTest` (filter: `--tests '*Name*'`) |
| Debug APK | `scripts/gw :app:assembleDebug` |
| Rust tests | `cd engine && cargo test -p bn-core` (dev profile is optimised) |
| Add an icon | `scripts/icon <material_symbol_name>` → `R.drawable.ms_<name>` / `ms_<name>_fill` |

- **Always use `scripts/gw`**, never `./gradlew` directly: it sets the SDK location and
  throttles concurrent builds on the shared build machine. Builds can queue; be patient.
- Unit tests run on the JVM with Robolectric (SDK 35, native graphics). The Gradle test task
  builds the engine for the host (`cargo build -p bn-jni`) and passes it to the JVM, so tests
  can call `NativeEngine` for real.
- Screenshot tests use Roborazzi: `screenshot("name") { Composable }` from
  `app/src/test/.../testing/TestSupport.kt` writes `app/build/outputs/roborazzi/name.png`.
  **Look at the PNGs** (Read tool) and iterate on the design; see `docs/DESIGN.md`.
- Toolchain: AGP 9.5 (built-in Kotlin 2.4), Gradle 9.9, compileSdk 37.2, minSdk 26, targetSdk 36,
  Compose BOM 2026.11.01 (Compose 1.13, Material 3 **1.5.0**), Room 2.8, Rust 1.97, NDK r29.
- When unsure about a library API, read the library's sources jar instead of guessing.
  Experimental Material/Foundation APIs are opted in globally in `app/build.gradle.kts`.

## 2. Source layout and ownership

Kotlin root: `app/src/main/java/de/finnbusse/betternotes/`.

| Path | Contents | Owner |
| --- | --- | --- |
| `core/model` | enums and serialisable models (tools, settings, element payloads) | shared, frozen |
| `core/data` | Room (`db/`), repositories, `DocumentFiles`, `SettingsRepository` | shared, frozen |
| `core/engine` | `NativeEngine`, `NativePdf` (JNI contracts), `PageStore` | shared, frozen |
| `core/ui` | theme, `BnIcon`, `BnPane`, `EmptyState`, `PageThumbnail`, `ThumbnailStore` | shared, frozen |
| `app/` | `AppContainer`, `AppNavHost` | shared, frozen |
| `feature/library`, `feature/search`, `feature/settings` | shell, home, folders, tags, trash, search UI, settings, backup | library agent |
| `feature/editor/canvas`, `feature/editor/render` | drawing surface, input, tiles, selection, text editing, `CanvasPageRasterizer`, `PaperPainter` | canvas agent |
| `feature/editor/chrome`, `feature/editor/EditorScreen.kt` | floating toolbar, tool popovers, tabs, page overview, insert/sticker sheets, export dialog | chrome agent |
| `feature/pdf` + `engine/crates/bn-pdf` | PDF import, background rendering, links, export | pdf agent |
| `feature/audio` | recording service, playback, audio UI | audio agent |
| `feature/handwriting` | ML Kit recognition, content indexer | handwriting agent |
| `engine/crates/bn-core`, `engine/crates/bn-jni` | ink engine | engine agent |

"Frozen" files are contracts: do not change them unless something is impossible otherwise; if you
must, keep the change minimal and additive and list it in your final report. Placeholder
implementations (`CanvasPageRasterizer`, `PdfFeature.kt`, `AudioFeature.kt`, `Handwriting.kt`,
`LibraryShell.kt`, `EditorCanvas.kt`,
`EditorScreen.kt`) belong to their feature owner, who replaces the body but keeps the public
names and signatures other features call.

Resources: every feature keeps its strings in `res/values/strings_<feature>.xml` and
`res/values-de/strings_<feature>.xml` (English default + German, both complete). Shared words are
in `strings.xml`. Drawables are prefixed (`ms_` Material Symbols, `sticker_` stickers).

## 3. Data model

Room database `betternotes.db` (`core/data/db/Entities.kt`, `Daos.kt`): folders (nested),
documents (`NOTEBOOK`, `WHITEBOARD`, `PDF`), pages, tags, open tabs, recordings,
FTS4 search index, handwriting index state. Use the repositories
(`AppContainer.library`, `.pages`, `.search`, `.settings`) instead of DAOs where one exists;
feature-specific persistence (recordings) uses its DAO directly.

- A **page** row holds geometry and paper (size in pt, template, colour, optional PDF background).
  Its content (ink, images, text) is an engine file `docs/<docId>/pages/<pageId>.bnp`.
- A **whiteboard** has exactly one page with width = height = 0 (infinite canvas).
- `PageEntity.thumbVersion` changes whenever a page's look changes; thumbnails key on it.
- Files: see `core/data/DocumentFiles.kt`. Next to a page file the engine keeps its previous
  generation (`.prev`) and damaged files it set aside (`.damaged-<time>`); what is guaranteed
  about all of this is written down in `docs/DATA-SAFETY.md`.
- Settings: `SettingsRepository.settings` (`AppSettings`) and `.toolState` (`ToolState`) are hot
  `StateFlow`s persisted in DataStore.

### Database schema changes

The schema version is `AppDatabase.VERSION` (1 since 1.0). The user's library lives in this
database, so changing it follows fixed rules (`docs/DATA-SAFETY.md` has the reasoning):

1. **No destructive fallback, ever.** `fallbackToDestructiveMigration*` must not appear in
   `app/src/main` (`DatabaseSafetyTest.thereIsNoDestructiveFallbackInTheSources`). A database
   the app cannot migrate is left untouched and opening fails.
2. **Prefer additive changes** (a new table, a new column with a default). Adding DAO queries
   changes nothing in the schema. Queries of the data-safety code live in `SafetyDao`, so the
   other DAOs and the fakes tests keep of them stay as they are.
3. **A schema change consists of:** the new version with its exported schema
   (`app/schemas/…/<version>.json`, committed); a `Migration` from every released schema to the
   new one, registered in `AppDatabase.create`; the golden library of every released version
   passing `UpgradeTest` through that migration; and `BackupManager` restoring archives with an
   older `dbVersion` (today `validate` refuses them, so the restore half of `UpgradeTest` fails
   until that is written).
4. **A copy before every upgrade.** `AppDatabase.create` calls `DatabaseSafety.copyBeforeUpgrade`
   before Room sees a database of an older schema: the database files go to
   `no_backup/db-safety/v<old>-<date>/`, the last two copies are kept. If the copy cannot be
   made the database is not opened. A database SQLite reports as corrupt is copied the same way
   before the framework replaces it (`DatabaseSafety.OpenHelperFactory`).
5. **Older apps and newer data.** An app never opens a database of a higher schema version, and
   `BackupManager` refuses archives with a higher `dbVersion` or `format`.
6. `BackupManager` keeps a table `restore_marker` in the same database file that is not a Room
   entity; migrations leave it alone.

## 4. Engine (Rust)

The contract is the KDoc of `core/engine/NativeEngine.kt` and `NativePdf.kt`; the Rust side must
implement every `external fun` there exactly (JNI class
`de.finnbusse.betternotes.core.engine.NativeEngine` / `NativePdf`). `bn-jni/src/contract_tests.rs`
compares names, parameter types, results and the ABI number (5 since 1.3) of both sides.

Principles:
- **Snapshots, not locks**: a page is an immutable snapshot (`Arc`) of a persistent element list;
  mutations build a new snapshot and swap it, the undo stack is a list of snapshots. Rendering
  clones the `Arc` and never blocks input.
- **One page lock at a time**: `pageCopyElements` reads the source page from its snapshot and only
  locks the target (`bn-core/src/transfer.rs`), so copies in both directions at once, next to
  tile renderers and savers, cannot block each other. Code for two pages must keep it that way.
  Elements are moved by copying them, saving the target and only then removing them from the
  source: a crash in between can double ink, never lose it.
- **One geometry for wet and dry ink**: the outline returned by `strokeAdd` is exactly what
  `renderTile` rasterises after `strokeEnd` (apart from documented snapping), so nothing jumps
  when the pen lifts.
- **CPU tiles**: `renderTile` rasterises with anti-aliasing into caller-provided RGBA buffers; the
  app composites tiles on the GPU. Rendering is pure and parallel.
- **Pencil = outline x paper grain**: `BRUSH_PENCIL` strokes are filled through a procedural grain
  that is a function of the page position only (`bn-core/src/grain.rs`: 64 pt period, integer
  mip pyramid), so tiles, zoom levels and re-renders agree. The tone of a stroke (pressure) is
  one gain on that grain, stored as the alpha of the stroke colour; the app draws wet pencil with
  `strokeColor`, `pencilGain` and the `pencilGrain` tile (recipe in the `strokeColor` KDoc;
  `canvas/WetPencil.kt` implements it, `PencilE2ETest` checks wet against committed ink). Vector
  PDF export fills pencil outlines flat with the stored alpha. `PenStyle.PENCIL` maps to the
  brush; `PenStyle.defaultConfig` supplies colour and width for settings saved before a style
  existed.
- No callbacks into Java, no Android-only native libraries in `bn-core` (it must build and test
  on the Linux host).

Rules of single features:
- **Guides**: `strokeSetGuide` ties a stroke to a straight edge while the pen is down (set square,
  printed lines). Samples, real and predicted, are projected as they arrive; the raw ones are kept
  from the first guide on, so changing or clearing it rebuilds the stroke as if it had been so
  from the start. Only projected samples are stored, an ordinary stroke for every version.
- **Catching without state**: `setSquareSnap` and `shapeSnap` let go later than they catch, so
  nothing flickers at a threshold. The engine remembers nothing for that: both read from their
  `out` array what they returned last. Keep one array per gesture, separate from the input, and
  always pass the raw pose or position of the fingers or pen, not the caught one. The rules are
  in `bn-core/src/snapping.rs`. What is constructed is computed in `f64` (`geom::DVec2`) from
  directions that are exact at quarter turns, so horizontal is horizontal to the last bit.
- **Shapes glide, they do not jump**: `strokeMorph` shows a recognised stroke between the wet ink
  (`t = 0`) and the committed shape (`t = 1`), bit for bit the same geometry at both ends. Every
  vertex of either curve has a partner on the other one, corners first. It is a picture only: the
  stroke is the shape from the moment of recognition on.
- **In doubt it stays ink**: `scratchErase` (`bn-core/src/scratch.rs`) removes ink that nobody
  touched with an eraser, so it has to be sure twice. The *shape* of the stroke keeps writing out
  (the runs of a scratch lie far closer together than the strokes of any "m"), the *ink below*
  keeps drawings out (hatching looks like a scratch, but it runs over lines or turns at an
  outline; the letters of the words next to it are none). Steep runs as far apart as those of
  "www" count only when they are much taller than the letters below. Dots go with their letters.
  The tests play over 80 kinds of counter examples at random sizes, speeds, sample rates and
  zooms, and none may erase anything. They are generated strokes, not recorded ones. Whoever
  changes a limit runs `confusion_table` in release mode with a new seed as well, and adds the
  case that made the change necessary to `scratch/corpus.rs`.
- **Lines of ink**: `ink_lines` in `bn-core/src/handwriting.rs` is the one answer to "which strokes
  form a line"; `handwritingLines` (recognition) and everything that works by lines use it.
- **Making room**: `spreadPlan` first settles what belongs together (lines with their dots,
  exponents and highlighter, fractions, drawings with their labels, frames with their text), all
  measured in heights of the writing, and only then looks for a gap between these blocks. In
  doubt things stay together: a gap a line too far away can be corrected by hand, a torn formula
  cannot. Beside a wide gap only the pressed column moves, unless the writing order shows a list
  that grew row by row (vocabulary). `spreadApply` moves strokes by whole steps of the storage
  grid, so nothing is lost.
- **Plots are ink**: `plotCommit` draws a coordinate system with its graphs as ordinary strokes
  (axes and ticks as shapes, numbers in a single-stroke alphabet, graphs as lines of even width)
  from a text whose format is documented at `bn-core/src/plot/mod.rs`. Nothing about the function
  is stored. `plotReadAxes` recognises the ink again: it undoes the stretching, compares the
  numbers with the alphabet and gives a unit only when at least two numbers agree and none
  contradicts, so a graph never gets a scale the axes do not show. Following a graph has a fixed
  budget of evaluations (`plot/sample.rs`), no term can hang the preview.
- **Printed lines**: `NativePdf.textRows` shares the walk over the content stream with
  `extractText` (`Walker` and `Sink` in `bn-pdf/src/text.rs`) and works in display space only, so
  rotation, crop box and forms need no cases of their own.

Their functions have files of their own, so that they can be changed independently:

| Functions | `bn-jni/src/` | Behaviour |
|---|---|---|
| `strokeMorph`, `scratchErase` | `ext_gestures.rs` | `bn-core/src/shapes/morph.rs` (called by `StrokeSession::morph`), `scratch.rs` |
| `spreadPlan`, `spreadApply` | `ext_room.rs` | `bn-core/src/spread.rs` (`spread/`: lines, signs, drawings, columns) |
| `shapePoints`, `shapeSnap`, `shapeOutline`, `shapeSetPoints` | `ext_shapes.rs` | `bn-core/src/shapes/edit.rs` (catching: `snapping.rs`) |
| `setSquareCatch`, `setSquareSnap` | `ext_setsquare.rs` | `bn-core/src/setsquare.rs` (catching: `snapping.rs`) |
| `plotCheck`, `plotPreview`, `plotCommit`, `plotReadAxes` | `ext_plot.rs` | `bn-core/src/plot/` |
| `NativePdf.textRows` | `ext_rows.rs` | `bn-pdf/src/rows.rs` (`rows/`: fonts, words, lines) |

Layers the app composites per page, bottom to top:
1. paper colour + ruling (Kotlin, vector) **or** PDF page raster (Kotlin, `PdfRenderer`)
2. image elements (Kotlin)
3. text elements (Kotlin, `StaticLayout`)
4. `LAYER_HIGHLIGHT` tiles – multiply blend on light paper, normal blending at 48 % opacity on dark paper (screen would hide dark text under the highlight)
5. `LAYER_INK` tiles
6. overlays: wet stroke, selection sprite + handles, eraser cursor, laser pointer, search flashes

Box elements (images, text) are stored, selected, transformed, undone and hit-tested by the
engine but drawn by Kotlin; payload formats are in `core/model/ElementPayloads.kt`.

## 5. Editor

- `EditorController` (`feature/editor/EditorController.kt`) is the contract between canvas and
  chrome. The canvas provides `rememberEditorController` + `EditorCanvas`
  (`feature/editor/canvas/EditorCanvas.kt`); the chrome builds `EditorScreen` around them.
- Engine pages are obtained through `PageStore.acquire/release`; call `PageStore.markChanged`
  after every mutation (debounced save → `PageStore.saved` → thumbnails + search index refresh).
- Undo/redo is per page in the engine; the controller keeps the document-level order. Controllers
  of the same document (open in a second window) share that history and tell each other about
  changes (`canvas/SharedPages.kt`), because `PageStore` gives them the same engine pages.
- Engine pixels reach bitmaps only through `render/EnginePixels.copy` (true colours on Android and
  on the BGRA host graphics used by JVM tests and screenshots).
- End-to-end tests drive the real canvas and engine with synthetic MotionEvents
  (`app/src/test/.../feature/editor/canvas/CanvasHarness.kt`); `AppSmokeTest` runs the whole app.
- Input: stylus draws; fingers pan/zoom unless finger drawing is enabled; palm rejection; stylus
  button/eraser end; hold-to-shape; two-finger tap = undo, three-finger tap = redo.
- Audio replay: the chrome forwards `AudioController.state` to `EditorController.setReplay`; the
  canvas dims later ink via `NativeEngine.replaySet` and emits `EditorEvent.ReplaySeek` on taps.
- `PageRasterizer` (`feature/editor/render`) draws whole pages for thumbnails and
  export using the same code paths as the canvas.

## 6. Cross-feature contracts

| Contract | File | Implemented by | Used by |
| --- | --- | --- | --- |
| `NativeEngine` | `core/engine/NativeEngine.kt` | engine | canvas, handwriting |
| `NativePdf` | `core/engine/NativePdf.kt` | pdf (Rust) | pdf (Kotlin) |
| `EditorController`, `EditorCanvas` | `feature/editor/…` | canvas | chrome |
| `PageRasterizer` | `feature/editor/render/PageRasterizer.kt` | canvas | thumbnails, pdf export |
| `PdfPageSource`, `PdfImporter`, `DocumentExporter` | `feature/pdf/PdfContracts.kt` | pdf | canvas, library, chrome |
| `AudioController`, `AudioBar`, `RecordingsSheet` | `feature/audio/…` | audio | chrome |
| `HandwritingRecognizer`, `ContentIndexer` | `feature/handwriting/Handwriting.kt` | handwriting | chrome, library (settings/search) |
| `LibraryShell` | `feature/library/LibraryShell.kt` | library | nav |

Additions in 1.1 (all additive, with defaults): `PdfPageSource.outline` (cached PDF bookmarks;
`tableOfContents` in `feature/pdf/PdfOutline.kt` maps them onto page positions),
`printPdf` / `PdfPrintAdapter` (`feature/pdf/PdfPrinting.kt`), `AudioController.errors` (a
recording ended by a recorder failure), `AppContainer.autoBackup` (`AutoBackup`: daily backups
into a user-chosen folder when the app goes to the background, newest three kept), the editor's
bridge to the Android clipboard (`feature/editor/chrome/SystemClipboard.kt`, rule `pasteSource`)
and launcher shortcuts (`res/xml/shortcuts.xml`, handled in `MainActivity` via `QuickCreate`).

Additions in 1.2 for data safety (`docs/DATA-SAFETY.md`; additive):

- `NativeEngine` (ABI 3): `pageHealth`, `pageResetDamaged`, `pageFileCheck`, the `HEALTH_*` and
  `FILE_*` constants. A page whose file cannot be read opens empty and read-only; the engine
  ignores changes to it (`strokeBegin`/`eraseBegin` throw, `elementAdd` returns 0, `pageSave`
  writes nothing).
- `PageStore`: `EnginePage.health` / `.readOnly` (`PageHealth`), `acquire(…, allowReadOnly)`
  (throws `PageUnreadableException` for an unreadable page unless asked for it),
  `resetDamagedPage`, `flush`/`flushAll` returning whether everything is on disk,
  `unsavedPageCount`, `hasUnsavedChanges`, `isDocumentOpen`, `discardDocument`. Saves that fail
  are retried for as long as the process lives.
- `AppContainer.integrity` (`IntegrityEvents`: `events`, `pending`, `acknowledge`) carries
  `IntegrityEvent`s with ready sentences (`strings_safety.xml`); `AppContainer.libraryCheck`
  (`LibraryCheck.report`) holds the result of the start-up check of database against files.
- `LibraryRepository.deleteTrashedDocuments(ids, trashedBefore)`: deletes from the trash only
  what is still in the trash and not open.
- `DocumentFiles`: `previousPageFile`, `pageFiles`, `deletePageFiles`, `peekDocDir`, `freeBytes`.
- `DatabaseSafety`, `SafetyDao`, `AppDatabase.VERSION`.
- UI: `IntegrityNotices` (`core/ui/components/IntegrityNotices.kt`) shows pending events as
  calm snackbars: the editor takes the events of its document (with "Start over" for a damaged
  page, `EditorController.startOverOnDamagedPage`) and low storage, the library everything not
  about a single page. The canvas opens pages with `allowReadOnly = true`, draws
  `ReadOnlyPageNotice` on a read-only page and turns drawing tools on it into the notice.
  Thumbnails draw such a page as its paper (`RenderOptions.allowReadOnly`); exports refuse it
  (`pdf_export_error_damaged`). The trash (delete for ever, 30-day purge) goes through
  `deleteTrashedDocuments`.
- Backups: `BackupFiles` (`feature/settings/backup/BackupFiles.kt`) picks the files of an archive
  for the folder and the server backup alike: no temp/`.part` files, no set-aside
  `.damaged-<ms>` files, `.bnp.prev` only when the page file itself is not readable.
  `BackupManager.exportTo` returns whether everything was saved first (the export dialog says
  so). The server backup holds back a document whose ink is not on disk yet or that has a
  damaged page file, keeping the copy the server already has. `BackupManager.FORMAT` and
  `RemoteIndex.FORMAT` stay 1: 1.2 writes page files, tables and settings that 1.0 and 1.1 read
  (the page format is unchanged, new settings keys are ignored by `ignoreUnknownKeys`).

Ink on a paper that changed (1.2, ABI 4; display only, nothing stored changes): a page keeps the
colours it was written with, and everything that draws it applies `InkContrast.forPaper` again
for the paper it is drawn on (`InkContrast.shown`, `InkContrast.paperOf`: a PDF page is white
paper). Engine tiles take the paper in the render flags (`NativeEngine.RENDER_PAPER`,
`NativeEngine.renderPaper(color)`, `Paper::ink` in `bn-core/src/render.rs`; no flag = stored
colours), the lifted selection through `renderSelectionOn`, vector ink for PDF export in
`CanvasPageRasterizer`, text through `InkContrastSpan` (`render/RichText.kt`), which reads the
resolved colour at draw time and leaves the spans of the payload alone. `exportOutlines` returns
stored colours. The highlighter layer is never changed. A new place that draws ink or text has
to pass the paper; `InkOnPaperTest` holds engine and app rule together.

Other additions in 1.2 (all additive, with defaults):

- Page panel (`feature/editor/chrome/PagePanel.kt`): the page overview as a side panel on
  windows of 600 dp and wider; EditorScreen only needs `rememberPagePanelLayout(open,
  windowWidth).space` (added to the canvas end padding and the chrome box) and
  `PageOverviewPanel(…)`. `AppSettings.pagePanelExpanded`, `ChromeState.pagePanelOpen`.
- Pages to another notebook: `PageRepository.transferPages` / `undoTransfer` (files copied
  first, one transaction, source files deleted last; refuses pages whose latest ink cannot be
  saved), `NotebookPicker` (`feature/editor/chrome/NotebookPicker.kt`).
- Pull for a new page (`feature/editor/canvas/PagePull.kt`): the rubber band at the end of a
  notebook turns into a pull that calls `PageRepository.addPage`.
- Scan (`WorksheetScanner` / `LocalWorksheetScanner` in `feature/editor/chrome/Insert.kt`): the
  ML Kit document scanner, its PDF inserted through the PDF-pages import path. Emoji live in
  the sticker sheet.
- GoodNotes import (`feature/library/goodnotes/`): `GoodNotesImportSheet(onDismiss)` (library
  create menu, first-run start screen, Settings › Data), `GoodNotesImport.of(app)` running in
  `app.scope`, `ImportLedger`, `DefaultPdfImporter.importStagedFile`; drag into folders
  (`feature/library/LibraryDrag.kt`, `LibraryDragState`).
- Split view (`feature/editor/SplitView.kt`): two documents side by side inside the editor on
  windows of 840 dp and wider. `SplitViewState` (second document, divider fraction, active pane)
  is hoisted in `AppNavHost` with `rememberSaveable`, so it survives tab switches, rotation and
  process death, and ends when the library is shown. `EditorScreen` creates one controller per
  pane and hands `EditorScaffold` the active one (the pane touched last) plus a `SplitHost`; the
  chrome exists once and acts on the active pane. `EditorController.onTouchDown` (called by the
  canvas before it handles a down event) switches the active pane without swallowing the touch.
  The same document in both panes uses the shared pages of `SharedPages`; all live canvases share
  one tile budget (`SharedPages.TILE_BUDGET`, `TileCache.budgetBytes`).
  `EditorController.cutSelectionWithPicture` cuts exactly what was selected when asked.
- Server backup (`feature/settings/backup/`: `WebDavClient`, `ServerBackup`,
  `ServerBackupWorker`, `ServerCredentials`): `AppContainer.serverBackup`; WebDAV (IServ,
  Nextcloud), incremental per-document archives in the backup format, an index written last.
  `BackupManager.writeArchive` / `ArchiveSelection` are shared by both backups.

Everything is reachable through `AppContainer` (`LocalAppContainer.current` in Compose,
`context.appContainer` elsewhere). Feature implementations take the container as their only
constructor argument.

## 7. Conventions

- Kotlin official style, no wildcard imports in main code, KDoc on public API. Code and comments in
  English; UI strings in English + German (German addresses the user with "du").
- No placeholders, TODOs, "coming soon" or dead buttons in shipped UI. If something cannot be
  finished, leave it out cleanly and report it.
- Coroutines: main-safe suspend functions; engine calls that can take long (page open, tile
  render, export) run off the main thread; stroke input calls are cheap and stay on the main thread.
- Never block the main thread on I/O. Never hold bitmaps you do not need; recycle/pools for tiles.
- Errors the user can cause (unreadable PDF, missing permission, full disk) end in a clear,
  friendly message, never a crash.
- Tests: pure logic gets JUnit tests; screens get Roborazzi screenshots (light + dark, tablet +
  compact where layout differs); engine features get Rust unit tests.
- Git: work on your own branch/worktree, commit early and often with clear messages, never push.

The reusable `PaperPicker` composable (`feature/editor/chrome/PaperPicker.kt`, chrome agent) is
also used by the library's "new notebook" flow.
