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
- Tests with Compose use the rules of `androidx.compose.ui.test.(junit4.)v2` (coroutines of the
  composition stay on the main thread, as in the app) and wait with `compose.waitFor`.
  **Look at the PNGs** (Read tool) and iterate on the design; see `docs/DESIGN.md`.
- What the app looks like as a whole is a test as well: the classes in `app/src/test/.../feature/window/`
  start the real app with a full library and walk through it by touch, in five windows (`Windows`: the
  tablet the app is made for, the same in English with large text, a phone, a smaller tablet upright and
  lying). Every state they rest in is a picture in `app/build/outputs/roborazzi/window/<window>/<area>/`,
  with a table of all places and sizes beside it (`.tsv`) and the way there (`way.tsv`). Each picture is
  held against `WindowRule`: nothing outside, no text cut off, nothing on top of each other, everything
  large enough to touch, everything with a name. What is known not to be so stands in
  `app/src/test/resources/window/known.txt`; whoever corrects something takes its line out there, and
  a new line needs a reason. For a new state, add a step to the walk of its area.
- What the app may cost is a test: `SchoolDayTest` (`app/src/test/.../day/`) plays half a lesson of
  writing, a word with each tool, a worksheet that is marked, ten idle minutes in every state (a
  recording among them) and a whole school day with the whole app, and compares counts with budgets
  (saves, bytes, forced writes, files the app writes itself, commits, copies of the database, draws,
  compositions, pixels, tiles, lines read, PDFs read, wake-ups, archives, requests), never
  times. When one is over, the table with all of them is printed; a few have to be reached
  (`atLeast`), so that a day on which nothing happened is not a cheap one.
  A change that needs more changes the number there and says why beside it; the first line, ink on the
  disk within 200 ms, is the condition for all others and is not changed. The time of these tests is
  virtual (`VirtualTimeRunner`, `VirtualDay`): clocks, handlers, `delay`, frames and what the system
  starts go by one clock that only `VirtualDay.advance` moves, and background threads work one after
  the other (`Turns`), so the counts are the same every time, however busy the machine is.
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
| `feature/widget` | widgets on the home screen, choosing and placing them | library agent |
| `feature/share` | PDFs and pictures other apps share: taking them in, asking where to, bringing them there | library agent |
| `feature/news` | what every version brought (`News.kt`), its window and its films, the steps after an update | library agent |
| `feature/measure` | the hidden measuring page (section 6, `Meter`) | library agent |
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

- A **page** row holds geometry and paper (size in pt, template, colour, optional PDF background;
  see "Paper" below).
  Its content (ink, images, text) is an engine file `docs/<docId>/pages/<pageId>.bnp`.
- A **whiteboard** has exactly one page with width = height = 0 (infinite canvas).
- `PageEntity.thumbVersion` changes whenever a page's look changes; thumbnails key on it.
  The small pictures of the library all take their page from `AppContainer.firstPages`: one query
  for every notebook, and a notebook seen before has its picture in the first frame.
- Files: see `core/data/DocumentFiles.kt`. Next to a page file the engine keeps its previous
  generation (`.prev`), damaged files it set aside (`.damaged-<time>`) and, while the page has
  changes that are not saved yet, its log (`.log`); what is guaranteed about all of this is
  written down in `docs/DATA-SAFETY.md`.
  Folders below `docs/` whose name begins with a dot are no documents: a copy that is being made
  (`.copy-<id>`), a notebook that is being deleted (`.going-<id>`).
  Deleted pages and recordings (`trash/`), earlier states of pages (`earlier/`) and libraries that a
  restore replaced (`replaced/`) lie outside `docs/`.
- Settings: `SettingsRepository.settings` (`AppSettings`) and `.toolState` (`ToolState`) are hot
  `StateFlow`s persisted in DataStore. They hold the defaults until the file has been read (`isRead`);
  the app reads it as it starts, and `LibraryGate` shows nothing before.

### Paper

A paper is a `PageSpec`: a size, a `PaperTemplate`, a colour and a distance, everything in pt
(1/72 inch). `Lengths` is the only place that turns this into what people read and type.

- **Pattern and margin.** What a user chooses is a `PaperPattern` with or without a margin;
  `PaperPattern.template(margin)` and `PaperTemplate.pattern`/`.withMargin` lead to the stored
  template and back. The templates stay as they are, by name and as `PaperPainter` draws them: they
  are in every library and backup. A pattern has its own distance and suggestions; any other
  within `PaperLimits` (`feature/editor/render`) can be typed. The limits are not a list: the
  smallest distance is the one whose lines are apart when a phone shows the whole width, the
  largest leaves three rulings on the sheet (`PaperGeometry.rulings`).
- **Read and write** the paper of a page or a document only through `core/data/PagePaper.kt`:
  `paper()`, `withPaper`, `newPage`, and `paperAt`, the rule for a page that is added without
  being asked (the paper of the page before it). Whoever builds a `PageSpec` from the columns by
  hand drops an own paper.
- **An own paper** (`OwnSheet`) is a page of a PDF that the user keeps in a collection
  (`AppContainer.ownPapers`). A page on it has the PDF as its background, under the asset name
  `paper-<id>.pdf` (`OwnPaper.asset`), and that name is all that tells it from a page of an imported
  PDF (`PageEntity.isImported`, not `pdfAsset != null`): it can get another paper, and new pages follow
  it. The database needs nothing new for it. The PDF is copied into the notebook and is on disk
  before a row names it (`DocumentFiles.ensurePaper`), so a notebook does not need the collection.
  Where that is not possible nothing changes and an `IOException` says so. What is printed on it is
  neither indexed nor a table of contents, and a page with nothing else on it counts as empty.
- **The collection** (`PaperCollection`) is the folder `DocumentFiles.papersDir`: `<id>.pdf`, named
  by the hash of its content, and `<id>.json` with its name, the page to begin with and the sizes of
  the pages. The PDFs are the truth. It lies below the stickers and so is in every kind of backup,
  also in those that an earlier version makes after it restored one.
- **Standards.** `AppSettings.paper` (`PaperStandards`) is what everything begins with that is made
  without a question: pattern, margin, a distance for every pattern, a tone for light and one for
  dark paper, the size, an own paper, and what whiteboards have instead. `spec` and `board` give the
  paper, `with` remembers one; `standards.with(spec) != standards` is "differs from the standard".
  A new notebook asks `QuickCreate.specFor`.
- **Settings of versions before 1.5** have five separate fields and no `paper`. Without it the
  standards follow from those fields: lines with a margin for who never touched them, else exactly
  what was chosen. Everything that is stored writes `paper`, so this happens once, also with the
  settings out of a backup, and keeps the five fields in step for an earlier version that reads them.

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
   `no_backup/db-safety/v<old>-<date>/`, the last two copies of each of the last two versions are
   kept. If the copy cannot be made the database is not opened. A database SQLite reports as
   corrupt is copied the same way before the framework replaces it
   (`DatabaseSafety.OpenHelperFactory`), and the library is rebuilt (`app/LibrarySafety.kt`). So is
   one that only the app cannot read (`core/data/db/LibraryReading.kt`): a new table or a column with a
   fixed set of names belongs into the list there.
5. **Older apps and newer data.** An app never opens a database of a higher schema version, and
   `BackupManager` refuses archives with a higher `dbVersion` or `format`.
6. `BackupManager` keeps a table `restore_marker` in the same database file that is not a Room
   entity; migrations leave it alone.
7. **What is new in the tables goes into the descriptions as well.** A column the user would miss
   belongs into `NotebookDescription` or `LibraryDescription` (`core/data/safety/Descriptions.kt`,
   additive, with a default), or a rebuilt library lacks it.

## 4. Engine (Rust)

The contract is the KDoc of `core/engine/NativeEngine.kt` and `NativePdf.kt`; the Rust side must
implement every `external fun` there exactly (JNI class
`de.finnbusse.betternotes.core.engine.NativeEngine` / `NativePdf`). `bn-jni/src/contract_tests.rs`
compares names, parameter types, results and the ABI number (18) of both sides.

Principles:
- **Snapshots, not locks**: a page is an immutable snapshot (`Arc`) of a persistent element list;
  mutations build a new snapshot and swap it, the undo stack is a list of snapshots. Rendering
  clones the `Arc` and never blocks input.
- **One page lock at a time**: `pageCopyElements` takes a snapshot of the source page and only
  then locks the target (`bn-core/src/transfer.rs`), so copies in both directions at once, next to
  tile renderers and savers, cannot block each other. Code for two pages must keep it that way.
  Elements are moved by copying them to the target and then removing them from the source, both
  inside `PageStore.moveContent`, which writes the target first: a crash at any moment can double
  ink, never lose it (`bn-core/src/feature_log_tests.rs`). Undo and redo of such a step are moves
  as well, with the page that gets the elements back in front. Whoever notes in `ArrivalNotes` what
  goes where before the first copy is written has the double taken away at the next start
  (`HalfwayLines`). `RoomCommit` does all of this, for making room and for a selection that is pulled to
  another page; there is no second way.
- **Whatever changes a page is in its log**: every change is a `PageState::commit`, one undo step
  with one revision, and the log (`journal.rs`) writes the difference between two such states.
  A function that changes a page needs nothing of its own for that, only its case in
  `feature_log_tests.rs`: after a crash the page is the one before the change or the one after it.
- **One geometry for wet and dry ink**: the outline returned by `strokeAdd` is exactly what
  `renderTile` rasterises after `strokeEnd` (apart from documented snapping), so nothing jumps
  when the pen lifts.
- **CPU tiles**: `renderTile` rasterises with anti-aliasing into caller-provided RGBA buffers; the
  app composites tiles on the GPU. Rendering is pure and parallel.
- **A tile is completed, not drawn again**: `updateTile` (ABI 10) takes the old pixels of a tile and
  the number of the page state they show. The page keeps its last 128 states; what differs between
  that one and the current one is cleared in the tile and drawn again with everything that touches
  it, in order. The result is the tile `renderTile` would make, bit by bit
  (`render_tests.rs`, `an_updated_tile_is_a_new_tile_bit_by_bit`); wherever that cannot be known
  (state no longer kept, replay) it is drawn from nothing. It also says when nothing changed.
- **Changes announce what they are**: `pageBoxesRevision` stands still while only ink is added or
  erased, so the app reads texts and images again only when they can have changed. Whatever does
  not say that it touches ink alone (`PageState::only_ink`) counts as a change of the boxes.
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
  from the start. A guide with a place to begin at makes a mark: it goes from there to one side
  only, so that it starts with the word and has clean ends however the pen is lifted. Only
  projected samples are stored, an ordinary stroke for every version.
- **Catching without drift**: what catches lets go later than it catches, so nothing flickers at a threshold, and it is
  always asked for the raw place of the fingers or pen, not for the caught one. `setSquareSnap` remembers nothing: it reads
  from its `out` array what it returned last. Keep one array per gesture, separate from the input. A figure in the
  hand is remembered by the engine (`figureBegin` to `figureEnd` or `figureCancel`, `shapes/pull.rs`): the app says where
  the hand is and when, and gets back the figure and what holds it. The rules are in `bn-core/src/snapping.rs`, what
  there is to catch on in `shapes/relate.rs` and `shapes/around.rs`. What is constructed is computed in `f64` (`geom::DVec2`)
  from directions that are exact at quarter turns, so horizontal is horizontal to the last bit.
- **A stroke becomes the simplest figure that explains it** (`shapes/recognize.rs`): a path of straight lines,
  arcs and smooth curves or one ellipse, each number of it at a price, against how far the drawn line is off it in units of what a
  hand usually is (`recognize/hand.rs`, the only place with measured constants). There is no rule for any one
  shape; what is missing in the mask is refused, never replaced by the second best. A
  corner is one because the hand has made it: before an open path is taken, the smooth lines along it are weighed
  against its blunt corners and bowed sides (`recognize/curve.rs`). Writing stays ink by its size
  on the glass, by what was written near by last (`handwriting::written_near`) and by how many numbers it takes to say
  what the figure is (`recognize/writing.rs`).
- **Figures and relations** (`docs/SHAPES.md`, `bn-core/src/shapes`): `Around` is what lies near a figure, `Pull` a figure
  that follows a hand, and `relate` what holds it. A figure is a few numbers, `Form` its points, lines and rounds as
  functions of them. `collect` finds the relations it nearly has, `choose` weighs them, `solve` makes the chosen ones true
  together with the smallest change. A `Motion` only says which numbers a hand turns, so settling, following and pulling
  are one code. The figure is built from where the hand is, never from where it was shown. All constants with their reasons
  are in `relate.rs`; what a hand is off is told in mm on the glass. Which relations come out is tested with scenes that are
  drawn with the noise of a hand and placed at random (`shapes/relate/tests`).
- **Shapes glide, they do not jump**: `strokeMorph` shows a recognised stroke between the wet ink
  (`t = 0`) and the committed shape (`t = 1`), bit for bit the same geometry at both ends. Every
  vertex of either curve has a partner on the other one, corners first. It is a picture only: the
  stroke is the shape from the moment of recognition on.
- **A figure is one thing, however it is stored** (`bn-core/src/shapes/figure.rs`): a path of nodes, open or
  closed, with corners or smooth, or an ellipse. `Figure::of` reads it from a stroke and `Figure::store` writes
  it; nobody else looks at the kinds and flags of a page file (`SHAPES.md`). A straight line is asked for with
  `ShapeMeta::ends`, because a `Line` may have bends.
- **A line that becomes a figure is two steps**: `strokeEnd` puts the line on the page as the hand drew it and
  then the figure in its place, with the same id. `strokeSteps` says so before, and the canvas records as
  many steps (`CanvasInput.commit`). Both are in the page log, so it is no matter where a process ends.
- **While the pen is down nothing is final** (`shapes/onward.rs`): a rest on the way makes a figure as the one at the
  end does. The session keeps every sample, and when the hand goes on as briskly as it has drawn this line, to where the
  figure that follows it does not explain it, the stroke glides back to its line within 100 ms and is ink again;
  `CanvasInput.drawOn` lets the next rest count, which is about the whole line. Pulling is slow,
  near or to and fro, and a line that only becomes longer is the figure still. No place in it asks for a kind of shape.
- **In doubt it stays ink**: `scratchPlan` (`bn-core/src/scratch.rs`) names ink that is removed
  though nobody touched it with an eraser, so it has to be sure twice. The *shape* of the stroke keeps writing out
  (the runs of a scratch lie far closer together than the strokes of any "m"), the *ink below*
  keeps drawings out (hatching looks like a scratch, but it runs over lines or turns at an
  outline or at the lines around a field; the letters of the words next to it are none). What goes has
  to fill the scribble: whoever scratches a word out does not go far beyond it, whoever shades a country or a
  field with a label in it does. Steep
  runs as far apart as those of "www" count only when they are much taller than the letters
  below. Dots go with their letters. The price: a word that fills a cell of a table stays when
  the scratch ends before the lines on both sides, because shading the cell looks the same.
  What the app has drawn (graphs, axes, crosses, sliders) is told from handmade shapes by its even
  width and by the time all of its strokes share (`Made`): it never goes, not in part either, and a
  scribble that ends at it is shading. In doubt a piece of a shape drawn by hand stays with it.
  The tests play over 90 kinds of counter examples at random sizes, speeds, sample rates and
  zooms, and none may erase anything. They are generated strokes, not recorded ones. Whoever
  changes a limit runs `confusion_table` in release mode with a new seed as well, and adds the
  case that made the change necessary to `scratch/corpus.rs`. Drawings whose words are as large as
  the field around them (countries, cells, diagrams, leaves over branches) are in `scratch/sketches.rs`:
  of them up to 3 in 100 may lose a word, and `sketches_at_length` counts them.
- **A field may be printed**, on a PDF or an image, and the engine knows only ink. So `scratchPlan`
  also takes a small picture of what lies under the scribble, and looks in it for long thin lines the pen
  has turned at (`scratch/print.rs`). Printed words are no lines, and neither are the lines one writes on. 1.8 pixels per
  millimetre on the glass are enough. The app takes them from the preview of the PDF page, and draws them where that is too coarse or
  images lie there (`canvas/PrintBelow.kt`). A page that cannot be read says nothing, so ink stays.
- **Scratching out is decided apart from being done**: `scratchNear` says in a microsecond that a
  stroke is writing, and else how many samples of ink there are to look at, and where. `scratchPlan` takes about
  half a millisecond for 1,000 of them (30 letters) on a fast computer, changes nothing and works on a snapshot, so
  over a page full of ink it runs beside the main thread. `scratchErase` takes the strokes it is
  given, as far as they are still there, in a tenth of a millisecond.
- **Lines of ink**: `ink_lines` in `bn-core/src/handwriting.rs` is the one answer to "which strokes
  form a line"; `handwritingLines` (recognition) and everything that works by lines use it.
- **Making room**: `spreadPlan` first settles what belongs together (lines with their dots,
  exponents and highlighter, fractions, drawings with their labels, frames with their text), all
  measured in heights of the writing, and only then looks for a gap between these blocks. Where
  the place leaves it open, the order of writing decides (`spread/order.rs`): a pen that goes up
  or down right next to its last stroke is within a formula, a new line begins at the left. In
  doubt things stay together: a gap a line too far away can be corrected by hand, a torn formula
  cannot. Beside a wide gap only the pressed column moves, unless the writing order shows a list
  that grew row by row (vocabulary). `spreadApply` moves strokes by whole steps of the storage
  grid, so nothing is lost. A graph and its sliders are one block, also with what stands between them:
  on two pages a slider would be ordinary ink. When only a part of them lies below the gap, that part
  stays on the page (`keptBottom`), and the pull ends there.
- **Plots are ink**: `plotCommit` draws a coordinate system with its graphs as ordinary strokes
  (axes and ticks as shapes, numbers in a single-stroke alphabet, graphs as lines of even width)
  from a text whose format is documented at `bn-core/src/plot/mod.rs`. The page format knows
  nothing about functions, but the ink remembers: the times of the points, which nothing reads for
  lines of even width, carry a short text over and over again (`plot/memory.rs`). Older versions
  show, move and store such ink like any other. `plotAt` takes for every word of the text what most
  points say, checks it with a CRC-32, draws the plot once more where its two arrows are now and
  accepts it only when the ink lies on that drawing (`plot/ink.rs`); so it also knows what has been
  rubbed out. `plotReplace` compares the drawing before and after part by part, and what is the
  same keeps its strokes (`plot/replace.rs`). While a plot is open its strokes stay on the page
  and are only left out by tiles with `RENDER_SKIP_LIFTED`.
- **A slider is ink too**: letters in a term stand for numbers (`plot/letters.rs`), and the slider of
  a letter is a piece of number line with a filled knob, drawn as lines of even width
  (`plot/slider.rs`). It can lie anywhere on the page, so its points do not carry the text of the
  plot but 48 bits that name it: the letter, the part of the slider and the CRC-32 of that text
  (`plot/link.rs`). `plotKnobs` draws every slider of a plot once more, unseen, lays it over the
  knob on the page and takes for it what lies there (`plot/knobs.rs`), once per state of the
  strokes. A slider without its plot, turned, or torn apart is ordinary ink. Its value is never
  read from the place of the knob, but from the text; the two agree or it is no slider. A new
  value goes through `plotReplace`, in one undo step and one record of the page log.
- **What is said about a curve is true**: `plotPlaces` works out every value together with the most
  it can be off (`plot/near.rs`), and names a place only when a sign is beyond doubt on both sides.
- **Axes without a memory**: `plotReadAxes` recognises the ink again: it undoes the stretching, compares the
  numbers with the alphabet and gives a unit only when at least two numbers agree and none
  contradicts, so a graph never gets a scale the axes do not show. Following a graph has a fixed
  budget of evaluations (`plot/sample.rs`), no term can hang the preview.
- **Printed lines**: `NativePdf.textRows` shares the walk over the content stream with
  `extractText` (`Walker` and `Sink` in `bn-pdf/src/text.rs`) and works in display space only, so
  rotation, crop box and forms need no cases of their own. The file is what costs, so the pages
  around the view are read in one go and its pictures are left out (`doc::load_text`). The app asks
  for the lines of a page while it is in view, the highlighter is the tool, and pen and page are at
  rest (`PrintRows` in `canvas/PrintRowAssist.kt`), keeps those of the last pages in memory
  (`PdfTextRows`) and stores none. Which strokes are meant for a line is decided in
  `canvas/RowCatch.kt`, from the samples alone; in doubt a stroke is free.

ABI 13 was these functions up to `plotReadAxes`, `pageInkSince`, `pageCopyElements` (`bn-core/src/transfer.rs`) and
`strokeSetGuide` (`bn-core/src/session.rs`). The larger ones have files of their own, so that they
can be changed independently. ABI 14 added what a finger on a curve needs (`plotPlaces` to
`plotFit`), opening a plot again (`plotAt` to `plotReplace`) and `RENDER_SKIP_LIFTED`. ABI 15 added
letters in terms with their values in front (`a=1.5|a*x^(2)`), `plotLetters`, and sliders with
`plotKnobs`. ABI 16 split scratching out into `scratchNear`, `scratchPlan` and `scratchErase` and
added pictures of what goes (`renderTaken`) and the line of a shape (`strokeShapeLine`). ABI 17 added
what a pulled corner is drawn with (`shapeBrush`, `shapeColor`) and `pageSaveOpenText` (see the page
log below). ABI 18 added figures: `strokeSnapShape` and `strokeSetShape` know the glass, the paper and `SNAP_*`,
and `figureState` to `figureCancel` take hold of any figure; what 1.3 had for the corners of lines and triangles is gone
(`shapePoints` to `shapeSetPoints`, `CORNER_*`):

| Functions | `bn-jni/src/` | Behaviour |
|---|---|---|
| `strokeMorph`, `strokeShapeLine` | `ext_gestures.rs` | `bn-core/src/shapes/morph.rs` (called by `StrokeSession::morph`) |
| `strokeSnapShape`, `strokeSetShape`, `strokeFigure`, `strokeSteps` | `ext_figures.rs` | `bn-core/src/session.rs`, on `shapes/recognize.rs` and `pull.rs` |
| `figureState`, `figureLine`, `figureAt`, `figureBegin`, `figureMove`, `figureOutline`, `figureEnd`, `figureCancel` | `ext_figures.rs` | `bn-core/src/shapes/grip.rs`, on `pull.rs` |
| `scratchNear`, `scratchPlan`, `scratchErase` | `ext_gestures.rs` | `bn-core/src/scratch.rs` (`scratch/`: the runs, contours, print, dots) |
| `renderTaken` | `ext_gestures.rs` | the strokes the latest step has removed (`Page::taken_away`), drawn like a selection |
| `spreadPlan`, `spreadApply` | `ext_room.rs` | `bn-core/src/spread.rs` (`spread/`: lines, signs, drawings, order of writing, columns) |
| `shapeBrush`, `shapeColor` | `ext_figures.rs` | `Page::stroke_ink` |
| `setSquareCatch`, `setSquareSnap` | `ext_setsquare.rs` | `bn-core/src/setsquare.rs` (catching: `snapping.rs`) |
| `plotCheck`, `plotTangent`, `plotDerivative`, `plotReach`, `plotIsEverywhere`, `plotPreview`, `plotCommit`, `plotReadAxes` | `ext_plot.rs` | `bn-core/src/plot/` |
| `plotPlaces`, `plotRunning`, `plotNearest`, `plotFit` | `ext_plot.rs` | `plot/special.rs`, `words.rs`, `nearest.rs`, `fit.rs`, on `near.rs` |
| `plotAt`, `plotLift`, `plotDrop`, `plotReplace` | `ext_plot.rs` | `plot/ink.rs`, `replace.rs`, on `memory.rs` |
| `plotLetters`, `plotKnobs` | `ext_plot.rs` | `plot/letters.rs`; `knobs.rs`, on `slider.rs` and `link.rs` |
| `NativePdf.textRows` | `ext_rows.rs` | `bn-pdf/src/rows.rs` (`rows/`: fonts, words, lines) |

Layers the app composites per page, bottom to top:
1. paper colour + ruling (Kotlin, vector) **or** PDF page raster (Kotlin, `PdfRenderer`)
2. image elements (Kotlin)
3. text elements (Kotlin, `StaticLayout`)
4. `LAYER_HIGHLIGHT` tiles – multiply blend on light ground, normal blending at 48 % opacity on dark ground (screen would hide dark text under the highlight); the ground is that of the place, not of the page (§6, "Ink on its ground")
5. `LAYER_INK` tiles
6. overlays: wet stroke (a wet highlighter lies at 4), selection sprite + handles, eraser cursor, laser pointer, search flashes

Box elements (images, text) are stored, selected, transformed, undone and hit-tested by the
engine but drawn by Kotlin; payload formats are in `core/model/ElementPayloads.kt`.

## 5. Editor

- `EditorController` (`feature/editor/EditorController.kt`) is the contract between canvas and
  chrome. The canvas provides `rememberEditorController` + `EditorCanvas`
  (`feature/editor/canvas/EditorCanvas.kt`); the chrome builds `EditorScreen` around them.
- Engine pages are obtained through `PageStore.acquire/release`; call `PageStore.markChanged`
  after every mutation (debounced save → `PageStore.saved` → thumbnails; the search index follows
  when the page or notebook is left, see "Search index" in section 6).
- What the user asks for on a page that may still be loading (paste, text box, sticker, select
  all) goes through `PageRequests` (`canvas/PageRequests.kt`): done at once, or as soon as the page
  is open, once and at its place, and not at all when it is out of view by then. Pictures picked
  outside the app, page text and what is pulled to a page open it at once (`loadNow`); ink waits in `CanvasInput`
  and goes onto the page as soon as whoever was opening it is done, or when the app is left (`flush`).
  A jump (`scrollToPage`) before the notebook is laid out goes before the stored place.
- A save costs one page file and one commit: `DocumentDao.touchWithPage` changes the page row and
  the document row together. The open editor hears about it as new `modifiedAt`/`thumbVersion`
  values and does nothing with them: pages are laid out and drawn again only when their list, size
  or paper changed, and the place in the notebook is written only when it is another one
  (`SaveCostTest`).
- `EditorScaffold` only declares the state of controller and database; it is about a thousand lines
  and must not run while somebody writes. What changes with the pen, a selection or a save is read
  by the part that shows it (`OwnScope`), through `derived { }` when only the answer matters, or
  while laying out and drawing (the place of the selection bar, the chrome stepping back).
  `ShellCompositionTest` counts it: a stroke composes nothing at all.
- **An editor that opens composes what is seen, once.** What may float over the page and is not there makes neither
  a transition nor its content (`FloatingVisibility`). What the database answers right after the first frame (title, number of pages)
  is read by the part that shows it. The tabs come with the cross of the open one and nothing of them grows; their names
  are only measured where not all of them have room (`TabStrip`). The toolbar is composed for the room it has when the
  page panel rests: while the panel glides `ToolbarDock` only places it, and folds it anew where it has another length. `OpeningCostTest` holds the numbers: opening a
  notebook, one with 200 pages and a PDF, going to another tab, the page panel coming and going. What is made late must
  be there for whoever is quick: `FirstMomentsTest` presses buttons and writes in the first frames, and asks for another notebook in them.
- The page panel shows what a save changed on the page the pen is on (`drawnPageId`) once the pen has
  rested for two seconds or has gone on to another page, one picture for all the saves until then,
  and one every 15 s if somebody writes on and on (`pagesOnceThePenRests`); everything else, the
  other pages included, at once (`PagePanelWhileWritingTest`).
- Behind another app a screen asks for nothing: whatever comes from the database, the settings or
  the recorder is collected with `collectAsStateWithLifecycle`. Saving does not hang on it:
  `ON_STOP` writes the open pages at once (`CoveredEditorTest`).
  The library looks at the clock when the next label changes (`LibraryLogic.nextTimeLabel`), not
  in an interval, and only while it is seen (`LibraryClockTest`).
- Undo/redo is per page in the engine; the controller keeps the document-level order. Controllers
  of the same document (in both halves of the split view, or in two windows) share that history and tell each other about
  changes (`canvas/SharedPages.kt`), because `PageStore` gives them the same engine pages.
- Engine pixels reach bitmaps only through `render/EnginePixels.copy`, and come back through
  `read` (true colours on Android and on the BGRA host graphics used by JVM tests and screenshots).
- **Wet ink** (the stroke under the pen, finished strokes until their tiles are there, gestures
  waiting for their page) is drawn by `canvas/WetInk.kt` and nowhere else, onto whatever canvas it
  is given in view coordinates. A layer (pencil, highlighter, translucent or two-tone ink) is as
  large as the ink in it, never as the page (`WetInkE2ETest` counts the pixels and compares).
- **A wet highlighter lies under the ink from the start.** On top of the page it would colour marked
  ink (blue under yellow is nearly black) and be darker where it crosses another one, until the pen
  is lifted. Where the tiles show ink or highlighters, the area of the wet one is therefore drawn
  once more with all that is on it: ground, one layer for the highlighters with the wet one among
  them, ink (`CanvasRenderer.drawWithWetHighlighters`). What shows a part of the page like this is
  drawn again with every frame of the pages (`InkStage.onPagesChanged`), because the bitmaps of
  tiles are reused. Only its smoothed edge differs from the dry one (`InkSurfaceE2ETest`).
- **Finished ink changes over tile by tile.** A stroke gives only its own layer new tiles, and they
  arrive over several frames, because the uploads of a frame have a limit. Where a tile already
  shows the stroke (`TileCache.shows`: rendered from its revision of the page or a later one, even
  if there is more to come), the wet ink is left out, for ink on top of itself is darker; elsewhere
  it stays. `InkSurfaceE2ETest` checks every frame in between, for every pen. A stroke is let go when
  one zoom level has all of it, not when it is out of view: the tiles there may be older than it.
- **What a tile lacks is shown by one that has it** (`canvas/TilePieces.kt`). A tile rendered before
  something was written stays in memory when the zoom changes. Coming back to its level, the place of
  the tile is divided among the tiles of all levels, those that know more of the page first and
  never two on top of each other, until it is rendered again; `dropOtherLevels` therefore keeps
  what was on the screen and what a page still needs (`InkPresenceE2ETest`).
- **Selected ink is lifted off the tiles and put back tile by tile** (`canvas/LiftedInk.kt`,
  `SelectionState`). It floats above the page as a picture, one for the highlighters and one for the
  rest (`RENDER_ONLY_*`, ABI 10), because the tiles of the two layers do not come together. The tiles
  are drawn without it (`RENDER_SKIP_SELECTED`) only once the picture is there, and after the ink is
  let go the picture stays until every tile has it again, out of view and at other zoom levels as
  well. In between it is cut to the tiles that lack the ink. Which these are is known from the state
  of the page a tile was drawn from (`Tile.view`) against the states in which the ink was selected
  (`pageBoxesRevision`). Pictures and texts are no ink: selecting them draws no tile. Every frame of
  selecting, changing, copying and undoing is compared in `SelectionFramesE2ETest`.
- **A selection goes where it is pulled** (`canvas/SelectionTravel.kt`, one per canvas). While it hangs on
  the finger nothing is composed, published or allocated per event (`SelectionPullCostE2ETest`): the
  picture is moved, the page it would come to is looked up in the layout, and at an edge of the view the pages
  move on (`EdgeScroll`, by the time of the frame). `drop` decides: on its own page it is moved, on another one of
  the notebook `MakeRoom.carry` takes it there, into another notebook a copy is pasted, and what cannot go
  flies home. Meanwhile it is a `SelectionPicture` in a `SelectionArrival`: the same picture that was in the
  hand, handed over like all lifted ink, so no frame lacks the ink (`SelectionToPageE2ETest.itIsSeenAllTheWay`).
  Over a page on which its ink is shown in another colour it has other pictures (`SelectionLooks`): they are made
  once, off the main thread, when it comes there, and fade in; the arrival takes them along. Where no page of that
  tone lies under it there is paper (`PaperBelow`). What is selected meanwhile, there or on the page it comes from,
  stays so, and the page shows the ink at once (`SelectionMeanwhileE2ETest`).
  At the end of the pages the finger can rest at the edge without a frame. Undo and redo have no picture:
  there the tiles of both pages change in one frame, in both halves (`TilesAtOnce`, `RoomPages.passed`),
  because a page full of ink is drawn slower than one it has gone from.
- **Above both halves** lies one layer for it (`SplitAcross.kt`), because a half cuts off what reaches beyond
  it. It draws what `SelectionTravel.isAbove` says of either canvas and is drawn again with the overlay of
  that canvas (`CanvasHostView.invalidateOverlay`); it takes no touches. What asks for a frame there is seen
  only in what the display shows: tests of the split window take their pictures with `PixelCopy` (`photo()`),
  which draws again what was told to, and not everything.
- **The handles of a figure** (`canvas/ShapeHandles.kt`): `figureState` says of the one selected element whether it
  is a figure and where its handles are, however old it is; what was cut has none and keeps the frame. The app knows no kinds
  of figures, only handles and their roles (`FigureRead`). While one is pulled the page does not
  change. `figureOutline` gives the figure as wet ink, in the brush and tone `shapeBrush` and `shapeColor` name,
  and it takes the place of the picture in the same `LiftedInk`; `figureEnd` is the one undo step when it
  is let go. Moved as a whole it stays with `SelectionTravel`, which asks the figure where it catches as long as it is over
  its own page. A hand that rests sends no events; `HandRest` repeats its last place once, because what is
  slow catches and what is fast does not.
- **What a figure says** (`canvas/FigureMarks.kt`), written or pulled: `FigureMeasures` reads from the handles what there is
  to measure and rounds it so that it fits together, `MeasureLayout` finds places for it, and `FigureMarks` draws that and
  the hints of the engine with the ink that follows the pen. The first two are pure (`FigureMeasuresTest`, `MeasureLayoutTest`); no
  frame allocates while a figure is pulled, and with nothing in the hand nothing runs. While it says something the bar of the
  selection waits (`isSelectionMeasured`, `WiredCornerE2ETest`). `FigureScreenshotTest` makes pictures of it.
- **Samples per event, geometry per frame**: a pen sends several events per frame. Each gives its
  samples to the engine at once (`strokeFeed`), so nothing drawn waits for a frame; outline, tone
  and the predicted tip are worked out once per frame (`CanvasInput.updateWetInk`, before wet ink
  is drawn) and once more without a tip when the pen is lifted. The committed stroke depends on
  the samples and their order alone (`StrokeInputE2ETest`, `engine_tests.rs`).
- **A frame of ink redraws the surroundings of the pen, not the window** (`canvas/InkSurface.kt`).
  A frame costs what changed in it, and for Android all of Compose is one view: a small view inside
  of it has the whole window drawn again. Wet ink and what else follows the pen (the lasso, the
  laser, the hover cursor: `CanvasInput.drawInk`) are therefore on a view of
  their own (`InkView`) beside the Compose view and above it, in the same window, because the
  highlighter mixes with the page. That view is never laid out again, only moved and scaled by
  powers of two; another size would redraw the window as well.
- `InkStage.place` alone decides, for every frame, whether the ink is on that view or in the
  overlay: the overlay takes it as soon as its area touches chrome or the edge of the canvas, while
  the overlay shows something above it (a search hit, a selection, text, the page pull) and while the
  screen comes or goes. Ink so lies under the translucent pills as ever. **Everything drawn above
  the canvases in the editor's window has to register** with `Modifier.coversCanvas`
  (`BnFloatingSurface` does); `ChromeCoversTest` finds what does not. `InkSurfaceE2ETest` and
  `InkUnderChromeE2ETest` count the pixels of a frame and compare both ways frame by frame.
- What lies on the page and above the ink (`PageGuest`) does not send the ink to the overlay: `InkView`
  draws it once more over the ink, only where there is ink (`SRC_ATOP`). A line across the glass of
  the set square or over the axes of a graph so costs what it costs on the empty page. What goes
  along with the pen is drawn with the ink as well (`PageGuest.drawWithInk`, the millimetres of a
  line along the set square), and the growing number in the `MeasurePill` on an `InkView` of its own:
  while the pen draws nothing is composed (`SchoolDayTest.a_line_where_something_lies`).
- The overlay (flashes, selection, and ink with the lasso and the laser where the above says so) is
  drawn when something on it changed, and only then; a finished stroke changes the page and not the
  overlay. The frame loop (`CanvasInput.animate`) runs while something changes with time and
  the canvas can be seen; every age is counted in uptime against the time of the frame, so what
  fades ends even if the window went away meanwhile, and nothing runs on during a recording with
  the display off (`OverlayFramesE2ETest`). The dashes of the lasso (`canvas/LassoLine.kt`) march
  by the same clock, as fast on a 120 Hz display as at 60 Hz.
- A frame of a scroll looks for pages to open or close only when other pages are in view or the
  answer can have changed (`ensurePages`, `pagesStale`), and one coroutine stores the view once it
  has been left alone (`ScrollFramesE2ETest`).
- Tiles (`canvas/TileCache.kt`): up to three workers. `PdfRenderer` draws one tile at a time, so at
  most one worker waits for it and the others go on with the ink; a single worker does the ink
  first. `PdfRendererPageSource` keeps the page open from one tile to the next. A finished stroke
  makes only the tiles of its own layer stale (`applied(…, layer)`); undo, erasing, pasting and
  whatever else can touch both leave the layer out. A worker lets go of an engine page before it
  waits for anything else, because `dropPage` holds back the release of the page until then, for
  everyone who asked meanwhile (a page can be left, opened and left again during one PDF tile).
- What was made on a worker goes to the GPU from there (`render/GpuUploads.kt`: tiles, decoded
  images, the PDF preview, the lifted selection), at most 6 MB per frame, instead of in the frame
  that first shows it. Bitmaps for software canvases (thumbnails, exports) are never uploaded.
- Memory: the tile cache forgets the longest unused tiles beyond its bytes and beyond 2,000
  entries. What lies around the view is only prepared where it fits in beside what is in use:
  prefetched tiles that push out each other would be drawn for ever (`ScrollFramesE2ETest`). When Android asks for memory, tiles and images (`CanvasHostView.onTrimMemory`) and the
  thumbnails (`ThumbnailStore`) are given back; both come back from what is on disk.
- End-to-end tests drive the real canvas and engine with synthetic MotionEvents
  (`app/src/test/.../feature/editor/canvas/CanvasHarness.kt`); `AppSmokeTest` runs the whole app.
- Input: stylus draws; fingers pan/zoom unless finger drawing is enabled; palm rejection; stylus
  button/eraser end; hold-to-shape; two-finger tap = undo, three-finger tap = redo.
- **What the pen has written stays**, however its stroke ends (`InterruptedInputE2ETest`). When the
  system takes the pen away (`ACTION_CANCEL`, `FLAG_CANCELED`), or the canvas goes while it is down,
  the stroke is finished as if the pen had been lifted, on a page that is still loading as well;
  only a touch of less than 100 ms and 3 mm is dropped. A finger the system takes back was a gesture
  or the hand and leaves nothing (`GestureListener.onDrawCancel(written)`). Undo under the pen
  finishes the stroke and takes back that one step, so redo has it. Such a stroke is ink and no more:
  nothing follows from it that the hand has not finished (`LiveStroke.cutOff`), so a scribble the
  system calls a mistake deletes nothing.
- Audio replay: the chrome forwards `AudioController.state` to `EditorController.setReplay`; the
  canvas dims later ink via `NativeEngine.replaySet` and emits `EditorEvent.ReplaySeek` on taps.
- `PageRasterizer` (`feature/editor/render`) draws whole pages for thumbnails and
  export using the same code paths as the canvas.
- **What lies on a page** and is no ink (set square, the axes of a graph, the line of making room) is a
  `PageGuest`. `CanvasInput` asks the guests before the selection, the renderer draws them into the
  overlay, and they get frames only while something of them moves. What leads the pen is a
  `StrokeAssist` (the set square, then the printed lines, then `PenGestures`: the first one that wants
  a stroke has it). Both are in `CanvasHooks.kt`,
  one `PageGuests` and one `StrokeAssists` for each canvas. What they have to say goes into the one
  `MeasurePill` of that canvas. What the screen has to know of the three tools (rows of the menus,
  the keyboard of the graph and what it leaves of the canvas) is in `PageTools.kt`; `EditorScreen` only
  asks it.
- **What the pen does by itself** is one `StrokeAssist`, `canvas/PenGestures.kt`, behind the others: a
  stroke that one of them has led is neither a scribble nor a shape nor a loop. While the pen writes it keeps the
  way of the pen and nothing else (30 ns and no allocation per sample). `HoldDetector` tells it about two
  rests: after 450 ms the stroke becomes the clean figure it stands for, whatever that is; 600 ms later, the pen still
  resting, a closed line selects what it goes around (`CanvasInput.goesAround`). A rest that meant nothing does not end it, and
  neither does a figure the pen draws on from (`strokeFigure` is empty again then): the next rest is
  looked at again. A figure and the line it was made from are two steps of undo (`strokeSteps`). A pen that comes down on the
  line of a figure and rests there without drawing is offered it first (`FigureSign`), and takes hold of it after the longer rest
  (`CanvasInput.takeFigure`). A scribble that takes ink away becomes no shape
  (`SNAP_SCRATCHES`). `CanvasInput.encircle` then takes the stroke
  away, so there is no ink and no step, and the same pen pulls the selection until it is lifted. The tool never
  changes: the next stroke beside the selection closes it and is written from its first point on.
  `PenGesturesE2ETest`, `WiredGesturesE2ETest`; pulled among everything else that can be on a page
  `PenAndPullE2ETest`, `PenAmongOthersE2ETest`, `PenPullsGraphE2ETest`.
- **A line that has selected something can still be had.** Whoever meant a frame or a cloud presses undo, and
  that must not cost him an older word. So the stroke stays open in the engine, unseen (`CanvasInput.Loop`). Undo right
  after it closes the selection and commits the line as ink, as one step (`returnLoop`); from there on undo and redo
  are as everywhere. Every step on a page of the notebook or of an open graph, in whichever half, ends that
  (`onStepsChanged`), and so do the next catch, read mode, the page going, and a copy that has arrived in another
  notebook. It is no step of the `History`, but
  `hasPageStep` counts it. `PenGesturesTakenBackE2ETest`, `SplitPenPullE2ETest`.
- **A scribble is a step of its own.** The stroke is committed like any other, then `scratchPlan` and
  `scratchErase` take it with what lies below: undone once, the word is back and the scribble lies on it as
  ink, undone twice, the scribble is gone too. It goes through `applied` like every change of a page, so log,
  thumbnail, search and the other half need nothing of their own. Through more ink than 4,000 samples, or where a picture
  of the print has to be drawn first, it is decided
  beside the main thread and carried out on it: with what is still there by then, and not when the scribble was
  undone or the page closed meanwhile. While lines go from one page of the notebook to another it waits for them
  like undo does (`MakeRoom.defer`): until then they are not in the page they are seen on. What was selected in that moment
  is looked at again, so that no frame stays around ink that is gone. What is said about the first one has its own
  "Rückgängig" (`offerScratchedBack`): it is there while undo would come to that very step
  (`CanvasEditorController.nextUndo`; not while text is typed or a graph has gone a step since), and takes back nothing
  else (`takeBack`), whatever was only selected in between. `PenGesturesOnPrintE2ETest`, `PenMeanwhileE2ETest`.
- **What fades, closes or glides by itself is an `OverlayEffect`** (`CanvasHooks.kt`): `ScratchFade`,
  a picture of what went, made by the engine from the step (`renderTaken`), and `LoopClose`. The canvas draws it
  in the overlay, asks for frames as long as it runs, and ends it when the pen comes back
  (`CanvasEditorController.holdStill`), when its page goes and when motion is off. The picture stands in only where the tiles
  do not have the change yet, so ink is never seen twice nor gone for a frame. The glide of a shape needs no
  effect: `CanvasInput` feeds the wet stroke from `strokeMorph`, and a pen that moves on or lifts has
  the shape itself at once.
- **The formula keyboard belongs to the window**, not to a notebook: one `FormulaKeyboard` over both
  halves (`FormulasOf`), typing into the `GraphSession` of the canvas that builds a graph. The screen
  knows it by its `FormulaKeyboardState`. `covers` is the room it takes and changes in one step when it
  begins to come or to go; it is a lower inset (at the right on a phone that lies) like that of the keyboard of
  the system, and the larger one of the two counts. So a page and a panel are laid out once.
  `edge` is how far it has come and is read while drawing only: what stands above it (`Modifier.above`, the page panel) moves
  with it and nothing is laid out for that (`ShellCompositionTest`). A message rests where it always does and rises
  only when the edge comes near it. On a phone that lies the chrome that stays is laid out once beside the
  keyboard (`BesideKeyboard`, `beside`) and drawn where its edge leaves it (`Modifier.along`). Toolbar and page number
  fade as they are and keep their place: the tool that was in the hand is given back when they have gone. They stay composed
  out of sight (`FloatingVisibility`, `waits`) and become what they will be while nothing moves, so that nothing large is composed in the
  middle of the way back.
- **Both set off in one frame.** `isUp` changes in the first frame of the movement, in which nothing has moved yet. `GraphRoom.stage`
  and `untilItGoes` wait for it, so the page begins to glide with the keyboard. New axes wait until the menu has
  faded they were chosen in. *Tests:* `WiredComingE2ETest`, frame by frame.
- **Keys and Back.** Whatever was opened above the keyboard goes before it: a menu, the question for a second notebook, pages that
  are chosen in the panel, a selection, the line of making room, a text. A real keyboard types into the formula (`FormulaKeyboardState.onKey`) unless a field
  of text has it: the search, a title, a text on the page. *Tests:* `WiredCoveredE2ETest`, `EditorKeysE2ETest`.
- **The page beside it.** `GraphRoom` says what is free of the canvas (`PlotStage`), `PlotView` (pure) at which
  scale and place the graph, its sliders and a whole line above it are seen best, and `GraphDesk` takes
  the page there with one glide and back again (`PageGlide`). `InkRows` reads the lines and their words off the ink above
  the graph. No line may be cut by the pills, and no word by a pill beside it or by the side of the window;
  what is higher than a line of writing, a picture or a printed grid, may go on behind the pills. For that the page moves a
  little to the side and gets smaller, down to 45 dp a centimetre, on a phone by a tenth at most. For sliders that would
  not be seen otherwise it goes down to 28 dp, in a low window for a single one to three quarters of what the graph alone has;
  for one that is out of sight even then it does not move.
  What lies over the page at the top are the `covers` of the room: the row of the pills and, while somebody records or listens,
  the bar below it. With both of them there is seldom a place that is right for every word: the page comes to the one where
  the least is cut (`PlotView.amongRows`, `RowsUnderPills`), a fifth smaller at most and a tenth of the window aside, on a phone
  never so that more of the table is seen beside it. That is thousands of places on the main thread as the keyboard sets off, so what a line
  costs is worked out once for all of them at which it stands to the pills in the same way (`RowsUnderPillsTest`). A keyboard at the side goes down to
  the lower edge, the page beside it only to the bar of the system (`GraphRoom.stage`): no handle and no knob lies in that.
  Left and below the axes have a handle as long as there is room for four (`PlotGuest.isSmall`).
  When an axis or a slider needs room later (`makeWay`), the page moves as little as it has to, unless that would cut what was whole. Whoever moves the page in between has
  decided where it lies. After "Fertig" it goes back only so far that a new graph is still in view (`PlotView.back`). It never goes while a finger or the pen is down. Everything that gives the
  canvas another room goes through `CanvasEditorController.changeRoom`, which tells the desk before and
  after (`placing`, `placed`): a page nobody has moved is not moved by that. The place that is kept for a
  notebook is the one from before the keyboard (`viewBefore`).
- **The keyboard follows `GraphBuilder`**, whatever has opened the graph: it comes for a finished one on the same way as
  for a new one. `GraphBuilder.onShow` tells the desk of a graph that is shown instead of another one: the keyboard
  stays, and the page is led anew. A new graph is no ink and does not move with it: no room is made above one (`MakeRoom.look`),
  and the line of making room goes from every canvas of its notebook when a graph opens (`SharedPages.closeRoom`). Nobody
  pulls a page from under a graph, or a slider while its lines go (`SharedPages.dropPulls`, `movesLines`).
- **A graph that is not "Fertig"** is in no page. The offer to bring it back carries it (`EditorEvent.GraphDiscarded`, `OpenGraph`):
  nobody else has it, so nothing else can lose or change it, and two that were thrown away are two offers. One that comes back
  while another one is open goes first: that one becomes ink or is offered itself. When the page of a graph is deleted, it comes back with that.
  A notebook that is still seen as it goes takes its graph along to the shelf: for the one that comes it is no canvas of the window any more (`CanvasEditorController.isLeaving`).
  `GraphShelf` belongs to the way through the app (`EditorLayoutState`) and has graphs as text (`KeptGraph`,
  `FinishedGraphs.saved`) when their notebooks are left or the system ends the app, one for each notebook; a text goes when
  its graph is there again and not before. One that was thrown away and is still offered as its notebook goes lies there too
  (`DiscardedGraphs`), for a minute. Whoever says something in the place of what stands there calls `SnackbarHostState.makeWay`, and
  whoever offers something back `SnackbarHostState.offer`, which comes again after that. The short messages of the editor
  wait for each other, but not for such an offer (`interrupt`). See DATA-SAFETY.md. *Tests:* `WiredGoneGraphE2ETest`.
- **A touch can be meant for a guest perhaps.** Where only the way of a finger can tell, `PageGuest.isUndecided`
  says so right after `claim`. `GestureClassifier` then keeps the pointer and every event of it, and
  asks `decide` once it has gone 8 dp, 14 dp when it would draw. Not meant: the page scrolls from
  there without a jump, or a stroke begins with all points since the touch, their times and pressures
  included (`UndecidedClaimTest` compares it with the stroke of a page without a guest). As on paper, whatever
  comes down beside it later than 260 ms is the hand and no second finger. Of a rest two events are kept
  (`KeptEvents`). The pen is never asked twice, and where nothing is claimed no point is kept.
- **The sliders of finished graphs** are ink, and a finger can pull them (`graph/KnobGuest.kt`, one per
  canvas). Which a page has is asked of the engine off the main thread after every change of it
  (`refreshBoxes`, `NativeEngine.plotKnobs`); `KnobGuest` is a guest only while an open page has one, so a page
  without costs a touch nothing. A touch lets the knob grow, a way to the side pulls it, and
  `KnobPull` (`graph/SliderRange.kt`, pure) says which value that is. From then on the graph is
  open on its page (`plotLift`), the tiles are drawn without it (`skipLifted`), and the overlay shows it with the
  value of now: `PullDrawer` has the engine draw what the letter moves for every value, beside the main thread
  and only the newest one when it falls behind, and the axes when the finger rests. `LiftedPlot` draws
  it where the tiles in view do not have it, so it is never missing and never there twice on the way out and
  back (`KnobFilmTest`). `plotReplace` ends it in one step of undo.
- **A pull has one end** (`KnobGuest.over`). Whatever else happens to a page or its canvas calls
  `KnobGuest.drop` first (undo, a change of the window, read mode, replay, going away, a page that is
  closed or comes from another state), and what happens in another window goes through `SharedPages.dropPulls`. `drop`
  returns when nothing of it is on its way any more: the value is the one before, or the one that was
  let go. Only the arrival of the pen does not wait for the engine. New code that opens a graph on a
  page or replaces its ink calls `drop` too: a page has one open graph at most. So does code that selects
  something: a graph that becomes ink takes the selection of its page away.
- **An eraser and the steps of others.** While the pen erases, all of it is one step of the engine, which grows only as
  long as nothing else is done to the page. Whatever becomes a step meanwhile, or takes one back (`applied`, `KnobGuest`, undo in
  another window), calls `SharedPages.partErase` first: what was erased until then is a step of its own, and the
  next point of the pen begins another one where the last one was, so nothing of its way is left out. A value that was let go just
  before is ink before the eraser begins (`SharedPages.finishValues`). *Tests:* `EraserBesideGraphTest`.
- What a keyboard has to know of it: `KnobGuest.isHeld` (no key answers), `isBlocked` (a key is
  held, no knob answers) and `onType` (this value is to be typed).
- **A graph that is open** is a `GraphSession` (what it is), a `PlotGuest` (what of it is on the page and what
  a finger does with it) and a `GraphBuilder` (one per canvas: opens, inserts, throws away). What it
  looks like at one moment is a `PlotSheet` (`graph/PlotSpec.kt`), made of the session alone and equal when it looks the
  same; it writes the description the engine reads. `PlotGlide` moves the curves from one sheet to the next,
  `PlotDrawer` has the engine make a `PlotPicture` of every step beside the main thread, only the newest
  one when it falls behind, and `PlotPainter` draws that into the overlay without allocating. So nothing
  of it is ever composed, and a term that takes long makes the curve take larger steps, not the pen late.
  While something is pulled, on the page or in a line, the numbers of the axes stay where they are; when that has
  rested for 120 ms they give way to the curves once.
- **Ink is the only file of a graph.** A tap on a finished curve, "Graph ändern" of a selection and a tap on the
  value of a slider read it back (`FinishedGraphs`, `NativeEngine.plotAt` into `GraphInk`): functions, colours, units, letters,
  sliders, crosses, and what has been rubbed out of it (`InkLeft`), which goes back as it was unless that curve or
  axis was changed. A slider is whole again, at its place and with its value, once its letter was tapped or pulled
  in the line (`GraphSession.makeWhole`), and one undo takes that back. While the graph is open its ink stays on the
  page (`InkOnPage`, `plotLift`): only the tiles of this canvas are drawn without it, one by one, the free places and
  the lines of writing leave it out, and the overlay clips out where a tile still has it (`PlotInTiles`, as for a pull). `replace` puts all changes back in one step of undo; what is unchanged is written nowhere.
- **Undo while a graph is open** is one row: the steps of the graph and the ink written meanwhile, in the order
  in which they were done (`GraphHistory`), and then what the page had before. `CanvasEditorController.step` asks the
  session first; that new ink has come it sees at `History.latest`. A step of the page that changes the
  ink of the open graph closes it.
- **A finger on a curve** gets a point that runs along it (`PlotGuest`, `CurveRun`): it asks the engine for the places of the curve once per term
  (`plotPlaces`, `CurvePlaces`), and finds the point in every frame from what it has (`plotNearest`). `CurveCatch` holds it at a
  place while the finger goes on underneath. A tap there leaves a `GraphCross`, which belongs to its place and
  not to its x: it goes with it when a value changes, is not drawn while there is no such place, and never
  jumps to another one of the kind. What cannot be ink then is a word in the line `keep` of the description (`KeptWords`).
- **What waits for tiles waits for drawn pages** (`PageGuest.onPagesDrawn`), not for frames: a canvas
  that rests asks for no frame, whatever is open on it.
- **Screen readers** get nodes that are laid out over the canvas and draw nothing: handles, sliders and the curve of an open graph
  (`PlotHandles`), sliders and graphs that are ink (`KnobHandles`). They exist while somebody listens (`WhileSomebodyListens`);
  otherwise nobody asks for them and nothing is computed.
- What a keyboard has to know of an open graph: `FinishedGraphs.open(KnobValue)` and `change` open it with the cursor in a value
  or a line, `GraphSession.openValue` (`PlotGuest.onType`) begins to type a value, `GraphSession.held` says what a finger has.
- **Where new things lie** is one question with one answer (`FreePlace` on an `InkMap`): of all crossings
  of the printed lines the one with the least ink below, and of those the nearest. The map has the
  ink of the page, its boxes, the guests that lie there and what is printed on the page of a PDF. Print
  is what differs from the paper around it; of a filled area only the edge and what stands in it
  count, or a coloured box would leave no place (`InkMap.addPdf`). `PlotPlace` asks it for the axes, first
  for the part of the page in view with ever smaller ones, then for the whole page; `SetSquares` for
  the set square, first with 3 mm around all ink. Its cross stands above the ring, or, where that comes to lie behind the
  chrome of a low window, within it (`SetSquares.isCrossInner`); it stays where it was when the glass was laid down. The drawing and the search run on workers, some
  milliseconds once per tap.
- **Pages can glide on their own**: while making room adds a page, the layout has its new places
  already and the pages below are drawn where they are seen. Whoever needs to know what is under a
  point asks `CanvasEditorController.slotAt` and `pageTop`, never the layout.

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
into a user-chosen folder, a job of `Upkeep`, newest three kept), the editor's
bridge to the Android clipboard (`feature/editor/chrome/SystemClipboard.kt`, rule `pasteSource`)
and launcher shortcuts (`res/xml/shortcuts.xml`, handled in `MainActivity` via `QuickCreate`).

Additions in 1.2 for data safety (`docs/DATA-SAFETY.md`; additive):

- `NativeEngine` (ABI 3): `pageHealth`, `pageResetDamaged`, `pageFileCheck`, the `HEALTH_*` and
  `FILE_*` constants. A page whose file cannot be read opens empty and read-only; the engine
  ignores changes to it (`strokeBegin`/`eraseBegin` throw, `elementAdd` returns 0, `pageSave`
  writes nothing).
- `NativeEngine` (ABI 7), the page log: `pageLog` (everything that changed, appended and synced;
  never on the main thread), `pageDraft` (text that is being typed), `pageRecovery` and the
  `RECOVERY_*` constants, `pageMoveBegin` / `pageMoveEnd` / `pageMoveDone` (content that moves
  between pages). Features do not call them: `PageStore.markChanged` writes the log (`PageLogs`),
  `PageStore.draft` is for an open text editor, and whoever takes content from one page and puts it
  on another wraps that in `PageStore.moveContent` (and waits for `awaitMoved` before deleting a
  page). `pageSaveErased` (ABI 11) belongs to a save: `PageStore` calls it before `pageSave`, so that
  what was written and erased in between can be an earlier state. `PageStore.settleLogs` looks after the
  logs an earlier process left; `flushAll` does it too. `pageSaveOpenText` (ABI 17) is for whoever copies
  page files while the app is used: `PageStore.openTexts` after `flushAll` gives the pages somebody types on
  just now with that text. `LibraryMoment` (`feature/settings/backup/`) puts that together with the pages
  between which something moves (`FilesBefore`); no copy of the library reads page files past it.
- `NativeEngine.diskCounters` (ABI 12): the bytes, forced writes and names that page files and page
  logs have cost since the process started. For measuring only.
- `Meter` (`core/Meter.kt`): where the app says what it does (`Count`) and how long that kept a thread
  busy. There is one `sink`, and nobody looks unless it is set; then it costs one read of a field.
  `SchoolDayTest` sets it, and `AppContainer.measuring` (`feature/measure`) while the hidden measuring
  page is switched on: seven taps on the number of the version that is running, in Settings, "About",
  behind the version. It counts frames, the way from
  the pen to the ink, processor time, battery and `Upkeep`'s jobs in memory only, ends by itself after
  two hours or with the process, and leaves no trace in the app. What it shares holds numbers only, no
  names, titles or ids. Whoever adds something that costs power adds a `Count` for it and a line to a
  budget.
- `LeftoverRecordings` (`feature/audio`) completes recordings that ended with the process, once
  after the start. New recordings are ADTS files (`AdtsAudio`, `.aac`).
- A new file a page or a row refers to is written with `DurableFiles.write` / `copy`, never in place.
- `PageStore`: `EnginePage.health` / `.readOnly` (`PageHealth`), `acquire(…, allowReadOnly)`
  (throws `PageUnreadableException` for an unreadable page unless asked for it),
  `resetDamagedPage`, `flush`/`flushAll` returning whether everything is on disk,
  `unsavedPageCount`, `hasUnsavedChanges`, `isDocumentOpen`, `discardDocument`. Saves that fail
  are retried for as long as the process lives.
- `AppContainer.integrity` (`IntegrityEvents`: `events`, `pending`, `acknowledge`) carries
  `IntegrityEvent`s with ready sentences (`strings_safety.xml`); `AppContainer.libraryCheck`
  (`LibraryCheck.report`) holds the result of the check of database against files.
  `AppContainer.libraryVerifier` (`LibraryVerifier`) runs it once the app is on the screen, and after it
  has read every file. What it and the copies have read is in `AppContainer.libraryRecords`; whoever reads
  files of the library completely goes through `LibraryScan` with it, so that nothing is read twice.
- `LibraryRepository.deleteTrashedDocuments(ids, trashedBefore)`: deletes from the trash only
  what is still in the trash and not open.
- `DocumentFiles`: `previousPageFile`, `pageFiles`, `deletePageFiles`, `peekDocDir`, `freeBytes`,
  `ensureAsset` (an image pasted into another notebook brings its file along).
- `DatabaseSafety`, `SafetyDao`, `AppDatabase.VERSION`.
- `AppContainer.librarySafety` (`LibrarySafety`, parts in `core/data/safety/`): the library is rebuilt
  when the database misses what the files hold. `settleLeftovers()` is what `BetterNotesApp` does first
  in the background (unfinished copies and deletions, page logs, `HalfwayLines`, `TrashStore.settle`,
  `LeftoverRecordings`), `afterStart()` what follows. `ensureComplete()` says whether the library may be
  shown, `open()` shows it; otherwise `libraryState` is `BLOCKED`.
  `upkeep()` is the daily check and copy of the database, `describe()` writes the descriptions; both
  are called by `Upkeep`. `makeRoom` lets the parts give way in the one order (`StorageOrder`): whoever
  keeps copies of something puts them into that list. Four rules for code that changes the library: whoever deletes rows of
  documents or pages for good notes it first (`DocumentFiles.notes`, the repositories do); whoever
  puts files of a new document or page in place before its row adds the id to `DocumentFiles.busy`
  first; whoever replaces the whole library calls `onLibraryReplaced()`; whoever takes a file without
  a row for lost asks the trash first (`TrashIndex`).
- `AppContainer.upkeep` (`Upkeep`): the one owner of everything heavy the app does by itself. `watch()`
  from `MainActivity`. `UpkeepRules` (pure: `next(state, power, network, now)`, `waits(…)`) decides what
  is done and what the system is asked to wait for, `Upkeep.carryOut` does one job after the other,
  `UpkeepWorker` is how the system starts it (`UpkeepQueue` is that system, in tests `SystemRig`). There
  is no other worker and no timer. New heavy work is a new `UpkeepJob`: a function that does one bounded
  piece of work, stops when `undisturbed()` says so, goes on where it was the next time, and says in
  `UpkeepState` when it is due. Whoever compresses, hashes or verifies runs `inTurn { … }` and asks
  `letThePenGoFirst` before every piece. The turn is taken before `restoreLock`, never while holding it.
  Only what is short and cannot wait gets a step in `onAppLeft`.
- `CommitDurability` (`core/data/db`): every commit is synced to disk; code that deletes files
  whose rows it deleted asks `committedToDisk(db)` after the transaction and keeps them when the
  answer is no. Whoever cleans up after a transaction that failed asks `failedCommitIsGone(db)` first. `DurableFiles` (`core/data`): copy, write and sync that survive a power cut; files
  are on disk before the rows that need them.
- UI: `IntegrityNotices` (`core/ui/components/IntegrityNotices.kt`) shows pending events as
  calm snackbars: the editor takes the events of its document (with "Start over" for a damaged
  page, `EditorController.startOverOnDamagedPage`) and low storage, the library everything not
  about a single page. The canvas opens pages with `allowReadOnly = true`, draws
  `ReadOnlyPageNotice` on a read-only page and turns drawing tools on it into the notice.
  Thumbnails draw such a page as its paper (`RenderOptions.allowReadOnly`); exports refuse it
  (`pdf_export_error_damaged`). The trash (delete for ever, 30-day purge) goes through
  `deleteTrashedDocuments`.
- Backups: `BackupFiles` (`feature/settings/backup/BackupFiles.kt`) picks the files of an archive
  for the folder and the server backup alike: no temp/`.part` files, no set-aside `.damaged-<ms>`
  files, `.bnp.prev` only when the page file itself is not readable. `BackupManager.exportTo`
  returns `BackupContent`: whether everything was saved first and which notebooks had files that
  could not be read (the export dialog and the automatic backup's row say so).
  `writeArchive(onUnreadable = …)` works around such files; the server backup decides about them
  itself before it writes (`LibraryScan`), always uploads what is on disk and keeps the archive
  that still holds a page that got damaged (docs/DATA-SAFETY.md, section 13). A restore refuses an
  archive that was cut off (`ArchiveInput`, `BackupManifest.files`). A backup starts with
  `BackupManager.recoverInterruptedRestore` (`settleRestore` under the restore lock) and does
  nothing when that returns false. Until that recovery is over `AppContainer.libraryState` is not
  `READY`: `LibraryGate` (`app/LibraryGate.kt`, around `AppNavHost` in `MainActivity`) shows
  nothing of the library, and whoever works on it at the start of the process calls
  `awaitLibrary()` first. `PageStore.invalidateAll(save = false)` drops pages whose files were
  exchanged under them. `BackupManager.FORMAT` and `RemoteIndex.FORMAT` stay 1: 1.2 writes page
  files, tables and settings that 1.0 and 1.1 read (the page format is unchanged, a new stroke
  flag is kept by them, new settings and text keys are ignored by `ignoreUnknownKeys`).

Ink on its ground (1.2, ABI 5; display only, nothing stored changes). What is stored is the
colour the user chose; black, white and grey ink and text is shown readable on whatever lies
under it. The colour is a pure function of the stored colour and of the *place* on the page,
never of the whole page, the whole stroke or of time, so wet and dry ink, tiles, the lifted
selection, thumbnails, PNG and PDF agree:

- **The rule** is `InkContrast.forPaper` (`feature/editor/render/InkContrast.kt`; in the engine
  `Paper::ink` in `bn-core/src/render.rs`): a neutral with too little contrast becomes the other
  neutral, everything else stays. On plain paper that is all: the paper travels in the render
  flags (`NativeEngine.RENDER_PAPER`), and a PDF page is white paper (`InkContrast.paperOf`).
- **The backdrop** (`render/Backdrop.kt`) exists only where something else lies under the ink:
  a PDF page, images, filled text boxes. Four levels of luminance (`THRESHOLDS` in
  `bn-core/src/backdrop.rs`, `InkContrast.band`) divide grounds into five bands within which no
  black, white or grey ink changes its mind; each band has a stand-in ground, the band of the
  paper is the paper itself. The backdrop is the *flipped area* of the page per level: where the
  ground is on the other side of that level than the paper. Images and fills of at most 30 %
  opacity are no ground.
- **Finding it** (`render/BackdropSource.kt`) is a pure function of what lies on the page, in
  three steps that are remembered one by one, so a change costs only what it changes. The *look*
  of an image or PDF page is the expensive one: it is drawn small (2 pt per cell, coarser on
  large pictures), and `NativeEngine.backdropField` lets every cell vote with its surroundings of
  4 mm and drops islands below 1 cm2, so print, lines and noise do not count. It does not depend
  on where the image lies, unless one sees through it. A *piece* is a group of images and notes that touch, each cut with its
  exact outline; the backdrop of the *page* is its pieces at their places. Moving, undoing or
  recolouring needs no new look. Canvas, thumbnails and exports share one instance
  (`AppContainer.backdrops`); visible pictures are looked at first, two at a time, and what
  nobody waits for any more is dropped.
- **Drawing**: ink that lies on one kind of ground (`backdropPlace`, constant time) takes the
  path it always took. Only a stroke across a border has two colours; its coverage is computed
  once and only the colour depends on the pixel, so there is no seam and no fringe
  (`fill_two_tone` in the engine, `InkTone` for wet ink, `GroundPainter` for text and for the
  highlighter, which is multiplied on light and translucent on dark ground). What Kotlin has to
  clip is cut out once and kept while view and ground stay the same (`Cut`), not in every frame.
  Text in a filled box is seen on the fill, marked text on its marker.
- **On the canvas** `PageGrounds` keeps `PageSlot.ground` in step with paper, PDF, images and
  notes, whatever changed them, and only ink tiles where the ground differs are drawn again.
  Most changes are known at once and take effect before the next frame. While a new picture is
  looked at, no ink shows a wrong colour: on an open page the ink around it keeps its look
  (`PageSlot.groundHeld`); on a page that opens or gets another paper all ink is there at once
  except on pictures not looked at yet (`InkGround.unknown`). A PDF page counts as light until
  then. While a selection is dragged the grounds stay as they are.
- **The user has the last word**, on three levels: `AppSettings.adaptInk` (everything, at once,
  thumbnails included: `PageRasterizer.look` is part of their key), `ToolState.adaptInk` (what
  is written from now on) and per stroke or text box (`NativeEngine.STROKE_EXACT`, a flag of the
  stroke that 1.0 and 1.1 read and keep but do not know, and `TextPayload.exactColor`), set by
  the pen, for a selection (`EditorController.setSelectionAdapts`, one undo step) or in the
  colour menu of the edited text (`TextFormat.Adapt`; page text on all its pages). Such ink is
  drawn in its stored colour everywhere.

A new place that draws ink or text takes an `InkGround` (`PageSlot.ground` on the canvas,
`BackdropSource.ground` elsewhere) and draws through `InkTone`, `GroundPainter`, `BoxPainter` or
the `...Over` calls. `exportOutlines` returns stored colours. `InkOnPaperTest` and `BackdropTest`
hold engine and app together, `InkOnBackdropE2ETest`, `InkGroundE2ETest`, `InkGroundTimingE2ETest`
(what is shown while a picture is looked at) and `InkOverrideE2ETest` the behaviour on the canvas
and in exports, and `BackdropPicturesTest` draws pages to look at.

Additions in 1.2 for taking mistakes back (`docs/DATA-SAFETY.md`, "What can be taken back";
additive):

- `AppContainer.trash` (`TrashStore`, one folder of it `TrashFolder`): `deletePages`, `deleteRecording`,
  `restore`, `deleteForever`, `expire`, `items`. `PageRepository.deletePages` and the recordings sheet go
  through it. Whoever exchanges the library runs inside `exchange`; `settle` once after the start,
  before anything looks for files without rows.
- `AppContainer.earlierStates` (`EarlierStates`): asked by `PageStore` around every save. `tidy`
  is one bounded portion of work, started once after the start of the app; it has no job or timer
  of its own. `AppContainer.pageHistory` (`PageHistory`): `of`, `restore`, `replaced` (the canvas
  makes one undo step of it).
- `RetentionClock` (`TrashStore.clock`): how long something has been in the trash without
  believing the date of the device.
- `PageTransfer.ofDeletion/ofState/ofPaper` with `PageRepository.undoTransfer`, shown by
  `offerTransferUndo`: one "Rückgängig" for everything that happens to whole pages.
- `NativeEngine` (ABI 7): `pageTakeOver` (the content of a page file replaces that of an open page
  in one undo step) and `pageFilesAlike` (the same elements in two page files).

Other additions in 1.2 (all additive, with defaults):

- Page panel (`feature/editor/chrome/PagePanel.kt`): the page overview as a side panel on
  windows of 600 dp and wider; EditorScreen only needs `rememberPagePanelLayout(open,
  windowWidth).space` (added to the canvas end padding and the chrome box) and
  `PageOverviewPanel(…)`. `AppSettings.pagePanelExpanded` and `.pagePanelOpen` (how it was left),
  `ChromeState.pagePanelOpen` (how it is in this editor).
- Pages to another notebook: `PageRepository.transferPages` / `undoTransfer` (files copied first,
  one transaction, source files deleted last; refuses pages whose latest ink cannot be saved; both
  run to their end when the caller is cancelled), `NotebookPicker`
  (`feature/editor/chrome/NotebookPicker.kt`).
- Pull for a new page (`feature/editor/canvas/PagePull.kt`): the rubber band at the end of a
  notebook turns into a pull that calls `PageRepository.addPage`.
- Scan (`WorksheetScanner` / `LocalWorksheetScanner` in `feature/editor/chrome/Insert.kt`): the
  ML Kit document scanner, its PDF inserted through the PDF-pages import path. Emoji live in
  the sticker sheet.
- PDF pages into a notebook, picked or scanned, all go through `PdfInserts.of(app)`
  (`feature/editor/chrome/PdfInserts.kt`): one queue per process in `app.scope`, so another tab or
  a closed editor ends no import, and a second one waits for the first. An editor listens for the
  result; a failure nobody was there for is told to the next one.
- Files other apps share (`feature/share`, SEND and SEND_MULTIPLE for PDFs and pictures; "Open with"
  is `MainActivity` and makes a new notebook).
  - *Taking in.* `ShareActivity`, a sheet over the other app in a task of its own, hands the
    addresses to an `IncomingShare`, which belongs to the process and is found again by its id. It
    copies up to 30 files into `cache/shared/<id>/` at once, because the permission to read them ends
    with the activity, and judges each by its content (`PickedFiles.format`). Then it makes pages of
    them, a photo upright as a PDF of its own (`ImagePdf`); pictures that go on a page do not wait for
    that. Files of this app itself are refused, except exports.
  - *Where to.* `SharePlace.likely`: behind the page the notebook opened last was left at, or behind
    the whole sheet if that page is of one that was shared; one picture also on that page; pictures on
    a whiteboard if that was opened last. The rest is chosen in the `NotebookPicker`. Until then
    nothing in the library changes, and closing the sheet removes the copies. If the place is gone by
    then (deleted, or in the trash), the sheet asks again.
  - *Bringing there.* `ShareImport.put` in one transaction. The PDFs are called `pdf-<share>-<n>.pdf`,
    and a new notebook has the id of the share, so that a share that is taken up again after the
    process ended finds what has arrived (`ShareImport.find`) and brings nothing twice.
  - *Arriving.* `MainActivity.open` with the first new page. An editor that shows the notebook already
    stays and turns to it. `ShareArrivals` keeps what came until an editor shows its notebook, and
    `ShareArrivalNotices` says it there and takes the pages out again except those written on since
    (`ShareImport.takeBack`). A picture for a page is laid there by the canvas (`layPicture`), a step
    of its undo, where it covers the least (`FreePlace`). Until then `PictureNote` in the folder of
    the share says which page it goes on, so that the next process lays it there.
- Pages of today (`TodaysPages`, `ExportSheet`): those with elements created today where the device is
  (`NativeEngine.pageInkSince`), and those with text whose files changed today, since a text box only
  knows when it was made. The day begins at four in the morning. They are a choice when none were
  marked and they are not all, and never chosen by themselves. Only pages whose files changed today are
  opened. The file, the PDF in it and the print job are called `ExportRequest.name`: like the notebook,
  with the date for the pages of today. An export removes those of the day before from `cache/exports/`.
- GoodNotes import (`feature/library/goodnotes/`): `GoodNotesImportSheet(onDismiss)` (library
  create menu, first-run start screen, Settings › Data), `GoodNotesImport.of(app)` running in
  `app.scope`, `ImportLedger`, `DefaultPdfImporter.importStagedFile` / `completeImport` (is an
  import complete whose end nobody noted?); drag into folders
  (`feature/library/LibraryDrag.kt`, `LibraryDragState`).
- Split view: two documents at once inside the editor, side by side on windows of 840 dp and wider, one
  above the other on windows higher than wide from 600 x 840 dp (`splitAxis`). Narrower ones show the
  active one and the split waits. Four parts, all in `feature/editor`:
  - `SplitViewState` says what belongs where: the document beside the editor's own one, whether it
    stands first (`secondLeads`), the divider (`fraction`, share of the half that stands first), the
    active half, and the half that asks for a notebook (`choosing`). The editor's own document is what
    `EditorScreen` is given; functions that depend on it take it and return the one to show from then on
    (`put`, `pick`, `show`, `closeSide`). `MainActivity` keeps the state in its instance state, so it
    survives rotation and process death; it ends when the library is really shown again.
  - `SplitScene.next` finds for every document that is asked for the half and the controller it already
    has. A controller lives as long as its notebook is seen: changing places, another width and closing
    the other half never make it anew, and undo stays. What leaves is saved at once and released when it
    is out of sight.
  - `SplitDesk` knows where the halves lie. The divider, the side of a half and the fade of a notebook
    are numbers (`Moving`) that only layout and drawing read: opening, closing, changing places and a
    finger on the divider compose nothing per frame. A canvas whose size or padding changes puts its
    page into the new room at once and leaves tiles, new pages and saving the view for when it rests
    (`CanvasEditorController.changeRoom`, `PlaceInRoom`). A room that only gets lower or higher covers
    and uncovers the page from below; it does not move. While the pen writes everything stands still, also
    without animations: a notebook keeps its place and its controller until its last stroke is finished
    (`SplitPaper.isWrittenOn`), and a page the pen lands on is opaque at once. The desk ends
    where the page panel begins, and above the keyboard while one searches in the lower half
    (`SplitDesk.apart`, read in layout).
  - `SplitPanes` draws it, `SplitHost` is what the chrome can ask: it changes the state and ends what
    only the active half has (selection, text box, crop). The room the chrome takes comes with
    `PageRoom`: the four edges, what lies at the end of the window and is no desk, and the bar at the top,
    which covers pages but not the question of a half.
  - *A lifted tab.* `TabLiftState` (`chrome/TabLift.kt`) has the tab under the finger. While it is held
    over a half, `SplitViewState.offer` says so; it is never saved, and `SplitWish.of` turns it into what
    is to be seen: letting go only decides what lies there already, taking it back removes the offer. The
    card is drawn by `LiftedTabLayer` above the canvas. Let go it aims at where the half will be
    (`SplitDesk.goalOf`) and hands over to the canvas once that has drawn its page (`FlightPage`, as when
    a notebook opens). Whoever touches the editor meanwhile finds everything arrived. The order of
    the tabs is stored by `LibraryRepository.reorderTabs`.
  - *A tap that closes a menu* closes it and nothing else: `EditorController.onPressTaken` names the press
    to the `GestureClassifier`, which then neither taps nor commits. A stroke that begins with it counts.
  - *Another tab* is no navigation. The entry of the editor keeps which document is its own
    (`AppNavHost`), so the chrome stands still, the other half keeps its history, and one step back
    leads to the library. The page a search hit leads to is used once, by the document it was opened for.
  - *Active half.* `EditorController.onEngaged` switches it, without swallowing the touch. The
    canvas calls it once per gesture, when `GestureClassifier` commits to one (`onCommit`): pen
    down at once, a finger when it draws, taps, pans or zooms. A resting hand never commits.
    `StylusPresence` (one per `EditorScreen`, handed to both controllers) says whether the pen
    is down, hovering or was just lifted in either pane, so the hand holding it is recognised in
    the other pane too, however small its contact is. `CanvasHostView` also takes a pen that
    lands while a hand rests on the other pane, on devices that report both in one event stream.
    All of it is plain fields: nothing is allocated per event.
  - *Gestures that end without a word.* Compose passes a cancel on only to a view that got the first
    contact of the window. `EditorCanvas` therefore listens for it itself
    (`CanvasHostView.cancelGesture`), and with every event `GestureClassifier.keepOnly` forgets
    contacts that are not in it. An event that Compose hands over twice counts once.
  - *Answers* (picked pictures, scans, paper, page deletion, handwriting to text) go to the
    notebook they were asked for, whichever pane or tab is active by then: selections and dialogs
    are keyed by document (`ChromeState.closeQuestions`), pickers remember their `InsertTarget`,
    and `PageRepository.deletePages`, `setBookmarked` and `updatePaper` leave the pages of any
    other document alone.
  - *Divider.* The handle shares its input with the canvases below it: a finger pulling sideways
    moves the divider, and so does the pen where there is no page, in the gap; everything else (the pen
    on paper, a tap, a scroll) reaches the page. It consumes nothing, because Compose would keep the rest
    of the gesture, a pen included, from the canvas; what the finger began on a page is taken back instead
    (`StylusPresence.takeFingers`). A pull ends without effect as soon as the pen shows the finger to be the writing hand. TalkBack gets
    a state and the actions wider, narrower, change places, only the left and only the right one (none
    that leads nowhere); with a keyboard the arrow keys move it.
  - The same document in both panes uses the shared pages of `SharedPages`; all live canvases
    share one tile budget (`SharedPages.TILE_BUDGET`, `TileCache.budgetBytes`).
  - `EditorController.cutSelectionWithPicture` cuts exactly what was selected when asked, with
    the picture of exactly that (`Selection.revision` notices a selection that changed meanwhile).
- `HandwritingRecognizer.readyLanguage` names the language whose model is ready. `status` alone
  still describes the old model for a moment after the language changed, so the indexer goes by
  `readyLanguage`; `recognize` returns null for a language that is not ready and the page stays due.
- **Search index** (`feature/handwriting/ContentIndexer.kt`). Recognition is the most expensive
  thing the app does. It never runs beside the pen, and a search still misses nothing.
  - *When.* Never for a page on screen, and not for an open notebook written in during the last 3
    minutes. Its turn comes 30 s after the notebook was closed, or in one burst of 8 s at most when
    the app leaves the screen. In front it also needs 10 s without any input and no playback, and
    the next touch stops it after the line under way. `UserPresence` (`app/`) knows all of that:
    `MainActivity` reports input, `CanvasEditorController` the open notebook and its visible pages.
  - *Backlog.* More than 10 pages waiting from earlier (an import, a new language, a new model) are
    done 10 at a time, a minute apart, while the user is idle and the battery charges or is at least
    half full. The rest is a job of `Upkeep` on the charger (`ContentIndexer.workOff`), noted only when
    the app leaves the screen with a backlog. Typed text of those pages is indexed right away.
  - *Only what changed.* `LineMemory` keeps the recognised text of every line of a page in a small
    file in `cacheDir/handwriting`, found again by a key from the ink itself that survives moving
    the line, but not moving a stroke within it. One more line costs one line. A missing or damaged
    file means recognising again; the folder is held to 8 MB. Text that is already in the index is
    not written again. A page counts as changed when its `modifiedAt` is another one than that in
    `page_index_state`, not only a later one: clocks are set back. Copied pages are due exactly
    when the original is.
  - *Lines that cannot be read* do not hold up the others. What is known is stored, the page keeps
    the state `TEXT_ONLY`, and the next search or the next time the app leaves the screen asks for
    the missing line alone. After three refusals the page counts as done until it changes. When no
    line at all was read, the recogniser is asked for a plain stroke: if it cannot read that
    either, the line is not to blame, nothing is counted, and ML Kit is asked whether the model is
    still there.
  - *Search.* `ContentIndexer.catchUp` runs while the search or the find panel is open and indexes
    whatever is missing at once, typed text first, then handwriting, latest change first.
    `ContentIndexer.revision` grows with every page; the result lists look again then.
  - *Nothing is polled.* The worker sleeps until a save, `UserPresence.changes`, a language or a
    model wakes it. Without a model or with the switch off no ink is read.
  - *ML Kit* is started by its first use (`MlKitStarter`), not with the app; `ModelNotes` remembers
    which models are on the device so that it need not be asked. A loaded model is let go after 30 s
    without use and at once after the burst. Google's metrics transport stays in the manifest, the
    reason is written there.
    Its parts are classes that only the manifest names, made by reflection: `proguard-rules.pro`
    keeps their constructors, and `checkReleaseReflection` fails the release build when R8 removed
    one, which no test on the debug build can see. Without a network ML Kit waits instead of
    failing, so `MlKitInkBackend` looks for one, and for room, before a download (`HwrModelProblem`).
  - `LessonSimulationTest` counts what a lesson costs, `IndexerMomentsTest` covers the moments.
- `AudioController.watch()`: level, clock and position of `AudioController.state` are kept up to
  date only while somebody shows them (the audio bar, the replayed ink). Who needs neither uses
  `state.withoutTicks()`. The spring of the level meter is worked out at these ticks (`LevelSpring`):
  an animation of a value that is read ten times a second would wake the app for every frame.
- Server backup (`feature/settings/backup/`: `WebDavClient`, `ServerBackup`,
  `ServerCredentials`): `AppContainer.serverBackup`; WebDAV (IServ,
  Nextcloud), incremental per-document archives in the backup format, an index written last.
  `ServerMerge` (pure) decides what stays on the server, `LibraryScan` which files are read. An archive
  the copy on this tablet has already (`TabletCopy.archives()`) is sent as it is.
  `sync(sparing)` on battery: a large notebook that was just sent rests, one that had no room is not sent
  again at once, and everything else goes (`SyncState.leftBehind`); `need()` tells `UpkeepRules` when the
  next sync is worth it.
  `BackupManager.writeArchive` / `ArchiveSelection` are shared by both backups. What the indexer
  makes from the pages does not make a notebook a changed one; the text of a PDF does, because only
  the import reads it.
- Copy on this tablet (`feature/settings/backup/`: `TabletCopy`, `TabletCopyReader`, `SharedFolder`):
  `AppContainer.tabletCopy`; on by default, in `Documents/BetterNotes` (`MediaStoreFolder`; Android 8
  and 9 `DocumentsFolder` with permission). Same archives as the server backup: `LibraryArchives` builds
  them, `ArchiveRestore` brings them back, `ServerMerge` decides what stays. `TabletCopy.run(mayGoOn,
  sparing, guest)` is one bounded piece of work without a timer of its own; `Upkeep` is the only caller and
  tells it when the app comes and goes, `TabletCopy.dueAt` when a run is worth it.
  `TabletCopy.holds(ids)`: whether notebooks that are deleted for good can still be brought back from
  it.
- `ReplacedLibraries` keeps the library a restore replaced (`BackupManager.restoreFrom(keepReplaced)`,
  `replacedLibraries`, `restoreReplaced`, `planForReplaced`). docs/DATA-SAFETY.md, section 17.
- Widgets on the home screen (`feature/widget`, `AppContainer.widgets`): one notebook, the shelves
  (opened last, pinned, a folder) and the quick access. Plain `RemoteViews` and one
  `AppWidgetProvider` per kind; the class names are what a launcher remembers a placed widget by and
  never change.
  - *Who does what.* `WidgetContent` (pure) decides what a widget shows, `WidgetSizes` (pure) which
    layout a size gets, `WidgetPainter` turns both into `RemoteViews`, `WidgetPictures` gets the
    pages from `ThumbnailStore` at exactly the size they are shown in, `WidgetStore` remembers what
    was chosen for each widget and what it showed last (`noBackupFilesDir/widgets.json`), `Widgets`
    puts them together.
  - *They only read.* A widget can wake the process while the library is still being opened or
    repaired: everything waits with `awaitLibrary()`, for eight seconds at most inside of
    `goAsync()`, and the launcher shows the last picture until then. Whatever fails leaves the
    widget as it is.
  - *When.* `Upkeep.onAppLeft()` brings them up to date once no window of the app is in front and the
    library is saved and described: `onAppLeft()` first, since the home screen is what the user
    sees now, and `lookAgain()` a second later at the end, because the editor notes the page it was
    left at in a step of its own. Both stop when the user is back. Else only when the launcher asks
    (`onUpdate`, a new size, restored), after choosing, and when the language changes. No service,
    no worker, no alarm, `updatePeriodMillis` is 0.
    Without widgets it costs one `getAppWidgetIds` per kind in the life of the process, and nobody
    waits for the second look either (`WidgetUpdatesTest.theSecondLookIsOnlyForThoseWhoHaveSomethingToLookAt`).
  - *Signature.* Everything that can be seen of a widget goes into one string: content with page
    versions, sizes, accent, language, font size. Nothing is drawn or sent while it stays the same.
    A page that could not be drawn is marked in it: the good picture stays once, then the page is
    paper, and it is tried again each time.
  - *Old views.* A launcher applies an update to the views it has when the layout is the same. So
    `WidgetPainter` sets in every case whatever it sets in one; the tests bring one view
    (`Launcher.Host`) from every state into every other and compare it with a new one.
  - *Sizes.* From Android 12 on a widget gets one `RemoteViews` per size it can have
    (`OPTION_APPWIDGET_SIZES`), before that one for upright and one for lying. The pictures of one
    update share a budget of half of what the system allows (`WidgetPictures.budget`, by the
    resolution that is set, like the system).
  - *Pages.* A page is always drawn over the whole width beside its spine, like in the editor. Where
    it ends sooner (a slide), and under a label, its paper goes on: with its pattern in the same
    rhythm, or in the colour a print ends with.
  - *Taps.* `WidgetIntents`: explicit intents to `MainActivity`, each with a URI of its own (widget,
    action, target), so that no two are the same `PendingIntent`. `MainActivity` checks what comes
    in; an unknown notebook opens the library. A second tap right after the first makes nothing
    twice, and neither do the recent apps, which start the app with the last tap again. Of two
    notebooks side by side the one that was tapped becomes the active one (`SplitViewState.wanted`).
    Import and search arrive in the library as a `LibraryRequest`, which the launcher shortcuts use
    as well.
  - *Placing.* `WidgetChooserActivity` asks which notebook or folder; `Widgets.pin` asks the
    launcher from inside the app (menus of notebooks and folders, Settings › Widgets).
  - *The launcher's list* shows `res/layout/widget_sample_*` with the pages
    `res/drawable/widget_sample_*`, before Android 12 the pictures `widget_picture_*` made from
    them (`WidgetPicturesTest` draws these; the corners are cut out afterwards), and from Android 15
    on the user's notebooks (`Widgets.updateGallery`, looked at once a day at most).
  - *A new kind* needs an entry in `WidgetKind`, a provider with its `res/xml` file and a receiver
    in the manifest.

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

Paper is chosen in one place, `feature/paper`: `PaperSettings` (the sheet itself and all its qualities) in
the new notebook, the new whiteboard, the settings and the page sheets, and `PaperRow` with the papers one
mostly wants in front of it. Both work on `PaperStandards`, not on a single `PageSpec`: so they know what
this user has on another pattern or on the other side. `chosen()` makes the paper out of it.
