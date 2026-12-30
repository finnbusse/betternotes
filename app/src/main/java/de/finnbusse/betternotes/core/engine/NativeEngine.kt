package de.finnbusse.betternotes.core.engine

import java.nio.ByteBuffer

/**
 * JNI surface of the Rust ink engine (`engine/crates/bn-jni`, library `betternotes_engine`).
 *
 * ## Conventions
 * - **Units**: all coordinates are page units (pt, 1/72 inch), origin top-left, y down. Widths
 *   and radii are pt as well. `scale` is device pixels per pt.
 * - **Handles**: `page` is the value returned by [pageOpen]; sessions (`stroke`, `erase`) are
 *   returned by the matching `*Begin`. 0 is never a valid handle.
 * - **Colours**: ARGB ints (`0xAARRGGBB`), not premultiplied. Ink is stored in the colour it was
 *   given and never rewritten by rendering; how it is *shown* can depend on the paper
 *   ([RENDER_PAPER]) and on what else lies under it (the *backdrop*, [backdropPart]).
 * - **Matrices**: `FloatArray(6)` = `[a, b, c, d, tx, ty]` with `x' = a*x + c*y + tx`,
 *   `y' = b*x + d*y + ty` (same layout as `android.graphics.Matrix` values `[a c tx; b d ty]`).
 * - **Dirty rects**: every mutating call takes `outDirty: FloatArray(4)` and writes the page
 *   area `[left, top, right, bottom]` whose rendering changed. When nothing changed the array is
 *   filled with NaN and the call returns false/0.
 * - **Threads**: every function may be called from any thread. Mutations of one page are
 *   serialised internally. [renderTile]/[renderSelection]/[exportOutlines] work on immutable
 *   snapshots and never wait for a mutation; many tiles may render concurrently. A function of
 *   two pages ([pageCopyElements]) reads a snapshot of one and only locks the other, so calls in
 *   both directions at once cannot block each other.
 * - **Errors**: programming errors (bad handle, short array) and I/O failures throw
 *   `IllegalStateException` with a message; a Rust panic is converted into the same exception.
 * - **Page files** (`docs/DATA-SAFETY.md`): a page lives in `<page>.bnp`; [pageSave] keeps the
 *   file it replaces as `<page>.bnp.prev` (the previous generation) and never overwrites or
 *   deletes a file it cannot verify, it renames it to `<page>.bnp.damaged-<unix ms>`. What
 *   [pageOpen] found on disk is the page's health ([pageHealth]). A page whose file cannot be
 *   read is **read-only**: it is empty, every mutation is ignored and [pageSave] writes nothing.
 * - **Page log** (`<page>.bnp.log`): what was finished since the page file was written. [pageLog]
 *   appends to it, [pageOpen] brings it back onto the page, [pageSave] and closing the page make
 *   it superfluous.
 * - **Undo**: each mutating call (or session) creates exactly one undo step of its page unless
 *   noted. Selection is not part of the undo history and is cleared by [undo]/[redo].
 * - **Time**: `timeMs` are wall clock epoch milliseconds (`System.currentTimeMillis()`); they are
 *   stored per element and drive audio-synchronised replay.
 */
object NativeEngine {
    /** Must equal the value returned by [abiVersion]. */
    const val ABI = 18

    // What the log did when the page was opened (pageRecovery), as bits

    /**
     * The page has something the page file does not: the app ended before it was written. The page
     * is dirty and has to be saved.
     */
    const val RECOVERY_RECOVERED = 1

    /**
     * A log held something that could not be brought onto the page (it belongs to another version
     * of the page file, or it is damaged). It was kept as `<page>.bnp.log.damaged-<unix ms>`.
     */
    const val RECOVERY_KEPT = 2

    // Page health (pageHealth)

    /** The page file was read as it was written, or there is none yet (a new, empty page). */
    const val HEALTH_OK = 0

    /**
     * The page file was damaged (or missing) and the page was restored from its previous
     * generation, the file as it was before the last save. The damaged file was kept as
     * `<page>.bnp.damaged-<unix ms>`. The page is writable.
     */
    const val HEALTH_RESTORED = 1

    /**
     * The page file is damaged and there is no readable previous generation. The page is empty
     * and read-only; the files stay untouched until [pageResetDamaged].
     */
    const val HEALTH_DAMAGED = 2

    /**
     * The page file is intact but was written by a newer version of the engine. The page is
     * empty and read-only and stays so until the app is updated.
     */
    const val HEALTH_NEWER = 3

    // Results of pageFileCheck
    const val FILE_MISSING = 0
    const val FILE_VALID = 1
    const val FILE_DAMAGED = 2
    const val FILE_NEWER = 3

    /** The file exists but could not be read (I/O error). */
    const val FILE_UNREADABLE = 4

    // Brushes (strokeBegin)
    const val BRUSH_FOUNTAIN = 0
    const val BRUSH_BALLPOINT = 1
    const val BRUSH_FELT = 2
    const val BRUSH_HIGHLIGHTER = 3

    /** Uniform-width geometric stroke used for recognised shapes and the shape tool. */
    const val BRUSH_SHAPE = 4

    /**
     * Graphite or coloured pencil. A pen of [LAYER_INK] and [KIND_STROKE] like the others (eraser,
     * selection, clipboard, undo, replay, export and handwriting recognition treat it as one),
     * with three differences:
     * - **Width** follows pressure mildly (0.7x … 1.15x of the nominal width) and tilt strongly:
     *   writing postures do not broaden the line, a pencil laid flat (tilt above about 75°) draws
     *   3x as broad. Both ends taper slightly.
     * - **Texture**: the stroke shows a fine paper grain that is fixed to the page, so it is the
     *   same in every tile, at every zoom level and after every re-render. Overlaps within one
     *   stroke do not darken; separate strokes build up like real shading.
     * - **Tone**: how much lead reaches the paper is one value per stroke, derived from the
     *   pressure along it (a flat pencil shades lighter). It is stored as the **alpha of the
     *   stroke colour**: the average opacity of the stroke, about 35 % for a light touch, 62 %
     *   for neutral pressure (0.5, devices without pressure) and 90 % for a firm stroke, times
     *   the alpha passed to [strokeBegin]. Pieces left by the pixel eraser, copies and
     *   transformed strokes keep it. See [strokeColor] for drawing the wet stroke.
     *
     * A pencil stroke that becomes a shape ([strokeSnapShape], [strokeSetShape]) stays a pencil
     * stroke: uniform width, same grain and tone.
     */
    const val BRUSH_PENCIL = 5

    /**
     * Period of the pencil grain in page units (pt): the texture of [pencilGrain] repeats every
     * 64 pt in both directions, anchored at the page origin.
     */
    const val PENCIL_GRAIN_PERIOD = 64f

    /**
     * Opacity factor of a wet pencil stroke drawn with neutral pressure: its path filled with the
     * opaque stroke colour and multiplied by the grain tile is exactly the committed stroke.
     * Strokes drawn lighter or firmer use [pencilGain] of their [strokeColor] instead.
     */
    const val PENCIL_WET_ALPHA = 1f

    // strokeBegin flags
    /** Replace a roughly straight stroke by a perfectly straight one on [strokeEnd]. */
    const val STROKE_STRAIGHTEN = 1

    /**
     * The stroke is always drawn in exactly the colour it was given, on every paper and backdrop
     * ([RENDER_PAPER] does not apply to it). Stored with the stroke and kept by everything that
     * is done to it; [selectionSetExact] changes it afterwards.
     */
    const val STROKE_EXACT = 2

    // Results of selectionInk (bit mask)
    /** Some selected neutral ink is shown readable on its ground. */
    const val INK_ADAPTS = 1

    /** Some selected neutral ink always keeps its stored colour ([STROKE_EXACT]). */
    const val INK_EXACT = 2

    // Render layers
    /** Pens and shapes; composited with normal blending. */
    const val LAYER_INK = 0

    /** Highlighter strokes, rendered opaque; composited by the app with multiply (light paper) or screen (dark paper). */
    const val LAYER_HIGHLIGHT = 1

    // Element kinds (bit mask)
    const val KIND_STROKE = 1
    const val KIND_HIGHLIGHT = 2
    const val KIND_IMAGE = 4
    const val KIND_TEXT = 8
    const val KIND_ALL = 15

    // Render flags
    /** Do not draw selected elements (they are shown in the floating selection sprite). */
    const val RENDER_SKIP_SELECTED = 1

    /**
     * The tile is composited onto the paper whose colour is in bits 8..31 of the flags
     * (`0xRRGGBB`; build the flags with [renderPaper]). Black, white and grey ink of [LAYER_INK]
     * whose luminance is too close to that paper's is then drawn in the contrasting neutral,
     * with its own alpha (pencil strokes keep their tone and grain); coloured ink, greys that
     * contrast and the whole [LAYER_HIGHLIGHT] are drawn as stored. The rule is exactly
     * `InkContrast.forPaper` of the app, so a wet stroke coloured by it does not change when it
     * becomes a tile. Nothing stored changes: without this flag, or with another paper, the
     * same ink is drawn in its stored colour again. Ink drawn with [STROKE_EXACT] is always
     * drawn as stored.
     */
    const val RENDER_PAPER = 2

    // Levels of a backdrop (backdropPart): borders between darker and lighter ground
    /** Below it, at a luminance of 0.2, light greys can be read, above it no longer. */
    const val LEVEL_BLACK = 0

    /** Separates ground on which black ink vanishes from lighter ground: a luminance of 110/255. */
    const val LEVEL_DARK = 1

    /** Separates ground on which the light default ink vanishes from darker ground: a luminance of 0.54. */
    const val LEVEL_LIGHT = 2

    /** Above it, at a luminance of 0.8, dark greys can be read, below it no longer. */
    const val LEVEL_WHITE = 3
    const val LEVELS = 4

    // Results of backdropPlace
    const val PLACE_PAPER = 0
    const val PLACE_FLIPPED = 1
    const val PLACE_BOTH = 2

    // Kinds of area in the result of backdropField
    const val AREA_NONE = 0
    const val AREA_ALL = 1
    const val AREA_OUTLINED = 2
    const val AREA_UNSEEN = 3

    // Results of updateTile
    /** Nothing is drawn on the tile: all pixels are transparent. */
    const val TILE_EMPTY = 0

    /** The tile has new pixels. */
    const val TILE_DRAWN = 1

    /** The tile shows the same as before; its pixels were not touched. */
    const val TILE_SAME = 2

    /** Of the selected strokes ([renderSelectionOver]) only those of [LAYER_INK]. */
    const val RENDER_ONLY_INK = 4

    /** Of the selected strokes ([renderSelectionOver]) only those of [LAYER_HIGHLIGHT]. */
    const val RENDER_ONLY_HIGHLIGHT = 8

    /** Do not draw the strokes of the plot that is open ([plotLift]); its preview is drawn instead. */
    const val RENDER_SKIP_LIFTED = 16

    /** Where the paper colour of [RENDER_PAPER] starts in the render flags. */
    const val RENDER_PAPER_SHIFT = 8

    // Eraser modes
    const val ERASE_STROKE = 0
    const val ERASE_PIXEL = 1

    // Shapes (strokeSnapShape / strokeSetShape)
    const val SHAPE_NONE = 0
    const val SHAPE_LINE = 1
    const val SHAPE_ARROW = 2
    const val SHAPE_RECTANGLE = 3
    const val SHAPE_ELLIPSE = 4
    const val SHAPE_TRIANGLE = 5
    const val SHAPE_POLYGON = 6

    /** An open path of straight lines with bends. Only an answer, no shape to ask [strokeSetShape] for. */
    const val SHAPE_PATH = 7

    /** A path with arcs or smooth curves, open or closed. Only an answer like [SHAPE_PATH]. */
    const val SHAPE_CURVE = 8

    /** All bits for [strokeSnapShape]'s `allowedMask`: `1 shl SHAPE_*`. */
    const val SHAPE_MASK_ALL = 0x1FE

    // Options of strokeSnapShape, strokeSetShape and figureBegin, bits
    /** The shape is asked for (the shape tool): there is no guard for handwriting. */
    const val SNAP_ALWAYS = 1

    /** Figures catch each other and the paper. Without it they stay where the hand puts them. */
    const val SNAP_CATCHES = 2

    /** [strokeSnapShape]: scribbling takes ink away here, so a scribble over ink ([scratchPlan]) becomes no shape. */
    const val SNAP_SCRATCHES = 4

    // What a corner has caught (shapeSnap, bit mask)
    /** The line runs at a multiple of 15 degrees to the page. */
    const val CORNER_ANGLE = 1

    /** The shape has a right angle at the corner. */
    const val CORNER_RIGHT_ANGLE = 2

    /** The two sides at the corner have the same length. */
    const val CORNER_EQUAL_SIDES = 4

    /** The corner lies on a point of the printed grid. */
    const val CORNER_GRID = 8

    /** The shape has a right angle at the corner before this one. */
    const val CORNER_RIGHT_BEFORE = 16

    /** The shape has a right angle at the corner after this one. */
    const val CORNER_RIGHT_AFTER = 32

    // Set square (setSquareCatch / setSquareSnap)
    /** Length of the long edge of the set square: 16 cm in pt. The tip is half of it above the edge. */
    const val SET_SQUARE_LENGTH = 453.54330f

    const val SET_SQUARE_NO_EDGE = 0

    /** The long edge with the centimetres. */
    const val SET_SQUARE_LONG_EDGE = 1

    /** The edge from the end left of the zero mark (at 0 degrees) to the tip. */
    const val SET_SQUARE_LEFT_EDGE = 2

    /** The edge from the tip to the end right of the zero mark (at 0 degrees). */
    const val SET_SQUARE_RIGHT_EDGE = 3

    // What the set square has caught (setSquareSnap, bit mask)
    /** A multiple of 15 degrees. */
    const val SET_SQUARE_SNAP_ANGLE = 1

    /** An edge is parallel or perpendicular to the last straight line on the page. */
    const val SET_SQUARE_SNAP_LINE = 2

    /** An edge lies on a printed line. */
    const val SET_SQUARE_SNAP_GRID = 4

    // What is wrong with a term (plotCheck, low 8 bits)
    const val PLOT_OK = 0

    /** Nothing but spaces. */
    const val PLOT_EMPTY = 1

    /** A number, a variable or a bracket has to follow, mostly at the end (`2x +`, `(x+)`). */
    const val PLOT_INCOMPLETE = 2

    /** A bracket or a `|` without its partner; the position is that of the lonely one. */
    const val PLOT_BRACKET = 3

    /** A character or sign that cannot stand there. */
    const val PLOT_UNEXPECTED = 4

    /** A name that is no function, constant or variable. */
    const val PLOT_NAME = 5

    /** A number that cannot be read (`1,2,3`). */
    const val PLOT_NUMBER = 6

    /** The term is nested too deeply, or longer than any term anybody would type. */
    const val PLOT_TOO_DEEP = 7

    /** More than five letters that stand for numbers; the position is that of the sixth. */
    const val PLOT_LETTERS = 8

    // What a place of a curve is (plotPlaces), as bits. The first that is set gives it its letter
    /** A high point, also at a corner. */
    const val PLOT_HIGH = 1

    /** A low point, also at a corner. */
    const val PLOT_LOW = 2

    /** A point of inflection. */
    const val PLOT_BEND = 4

    /** A point of inflection where the curve is level; [PLOT_BEND] is set as well. */
    const val PLOT_SADDLE = 8

    /** A crossing with another curve; which one is said by the bits from [PLOT_WITH] on. */
    const val PLOT_CROSSING = 16

    /** A zero, also where the curve only touches the x axis. */
    const val PLOT_ZERO = 32

    /** The point on the y axis. */
    const val PLOT_Y_AXIS = 64

    /** Crossed is the first of the other functions; `PLOT_WITH shl i` is the one with the index i. */
    const val PLOT_WITH = 256

    // Making room (spreadPlan)
    /** Number of values before the ends of the lines in the result of [spreadPlan]. */
    const val SPREAD_HEADER = 7

    init {
        // Unit tests on the build host load the host build of the engine by absolute path.
        val hostLib = System.getProperty("bn.engine.lib")
        if (hostLib != null) System.load(hostLib) else System.loadLibrary("betternotes_engine")
    }

    /** Render flags naming the paper of colour [paperColor] (its alpha is ignored), see [RENDER_PAPER]. */
    @JvmStatic fun renderPaper(paperColor: Int): Int = RENDER_PAPER or ((paperColor and 0x00FFFFFF) shl RENDER_PAPER_SHIFT)

    /** Forces the native library to be loaded (used by [NativePdf]). */
    @JvmStatic fun ensureLoaded() = Unit

    @JvmStatic external fun abiVersion(): Int

    /**
     * What page files and page logs have cost the storage since the process started: into [out] go
     * the bytes written, the forced writes and the names changed. For measuring only.
     */
    @JvmStatic external fun diskCounters(out: LongArray)

    // ---------------------------------------------------------------------------------------
    // Pages
    // ---------------------------------------------------------------------------------------

    /**
     * Opens the page stored at [path], creating an empty page when the file does not exist.
     * Opening the same path twice returns the same handle and increments a reference count.
     *
     * A damaged page file does not make this fail, and it is never replaced by an empty page:
     * the page is restored from its previous generation ([HEALTH_RESTORED]) or, when there is
     * none, opens empty and read-only ([HEALTH_DAMAGED]); a file of a newer engine opens empty
     * and read-only too ([HEALTH_NEWER]). Check [pageHealth] after opening. Only an I/O error
     * while reading the page file throws (it may be temporary; nothing on disk is touched).
     */
    @JvmStatic external fun pageOpen(path: String): Long

    /**
     * Releases one reference; the page is dropped from memory at zero. Does NOT save. The log of
     * the page is deleted then when the page file has everything, and stays when it does not.
     */
    @JvmStatic external fun pageClose(page: Long)

    /**
     * Writes the page when it is dirty and returns true if a file was written. The new content
     * goes to a temporary file that is synced; that and the page file change places, and the file
     * that was replaced is kept as `<page>.bnp.prev`. The page file is therefore always the
     * complete old or the complete new content. Throws when writing fails
     * (storage full): the page stays dirty and nothing on disk has changed. A read-only page is
     * never written (returns false).
     */
    @JvmStatic external fun pageSave(page: Long): Boolean

    /**
     * Writes the page as it was before something went from it that never was in the page file, when
     * that is more than a word, and returns true if a file was written: there may be another one to
     * write then. Only what had gone at the [pageRevision] [until] counts, so this comes to an end
     * however much is erased meanwhile. [pageSave] has to follow; what is written here becomes the previous generation,
     * where the earlier states find it. The page itself does not change and stays dirty, and its log
     * leads from this file to what it is now. Throws when writing fails; nothing has changed then.
     */
    @JvmStatic external fun pageSaveErased(page: Long, until: Long): Boolean

    @JvmStatic external fun pageIsDirty(page: Long): Boolean

    /**
     * Appends everything that changed since the last call (any mutation, undo and redo included,
     * and the text of [pageDraft]) to the log of the page: a few hundred bytes for a stroke, however
     * large the page is. When this returns it survives the end of the process, with [sync] a power
     * cut as well. Does nothing when nothing changed and on a read-only page. Never call it on the
     * main thread. Throws when it cannot be written (storage full): the page is as safe then as it
     * is without a log, and [pageSave] writes everything.
     */
    @JvmStatic external fun pageLog(page: Long, sync: Boolean)

    /**
     * Remembers what is being typed into the text element [id]: [payload] as [elementSetPayload]
     * would get it now, the empty string when the element would go, and the [height] its box would
     * need (0: as it is). Nothing on the page changes, there is no undo step and [pageSave] does
     * not write it. With the next [pageLog] it is in the log, and if the app ends before the
     * element is left it is on the page when the page is opened again. `null` forgets it; so does
     * [elementSetPayload] and [elementRemove] of the element. When [spreadApply] or
     * [selectionDelete] removes the element, undo brings it back with this text.
     */
    @JvmStatic external fun pageDraft(page: Long, id: Long, payload: String?, height: Float)

    /**
     * Writes the page to a file of its own at [path], with the text of [pageDraft] in its boxes, and
     * returns true; false, writing nothing, when no text is open or none has changed: the page file
     * has everything then after [pageSave]. For whoever copies page files while the app is used.
     * Nothing about the page changes, neither its file nor its log is touched. The folder has to be
     * there. Never call it on the main thread. Throws when writing fails; part of it may be there then.
     */
    @JvmStatic external fun pageSaveOpenText(page: Long, path: String): Boolean

    /** What the log did for the page when it was opened: the sum of the `RECOVERY_*` bits. */
    @JvmStatic external fun pageRecovery(page: Long): Int

    /**
     * Content is about to move between this page and others (call it for each of them, then change
     * them, then [pageMoveEnd] for each). Until [pageMoveDone] the page keeps changing in memory,
     * but [pageLog] and [pageSave] write it as it was before, so that nothing is gone from its file
     * and its log before it is safe with another page.
     */
    @JvmStatic external fun pageMoveBegin(page: Long)

    /** See [pageMoveBegin]. */
    @JvmStatic external fun pageMoveEnd(page: Long)

    /**
     * What this page gave away in the oldest move that is not written yet is safe with the others:
     * [pageLog] and [pageSave] write the page as it was after that move, or later. Exactly one
     * call per page and move, in the order of the moves.
     */
    @JvmStatic external fun pageMoveDone(page: Long)

    /** What [pageOpen] found on disk: one of the `HEALTH_*` constants. */
    @JvmStatic external fun pageHealth(page: Long): Int

    /**
     * The user gives up on a [HEALTH_DAMAGED] page: its unreadable files are renamed to
     * `…damaged-<unix ms>` (kept, never deleted) and the page becomes an empty writable page
     * ([HEALTH_OK]). Returns false, changing nothing, for a page in any other state.
     */
    @JvmStatic external fun pageResetDamaged(page: Long): Boolean

    /**
     * Makes what is in the page file at [path] (an earlier state of [page]) the content of the page,
     * as one undo step; the selection is cleared. The file is only read. [outDirty] receives the
     * changed area. Throws, changing nothing, when the file is missing or cannot be read whole and
     * when the page is read-only.
     */
    @JvmStatic external fun pageTakeOver(page: Long, path: String, outDirty: FloatArray): Boolean

    /** Whether two page files show the same content; false when one of them cannot be read whole. */
    @JvmStatic external fun pageFilesAlike(path: String, other: String): Boolean

    /**
     * Classifies the file at [path] without opening a page: one of the `FILE_*` constants.
     * With [full] the whole file is read and verified (checksum, unpacked size); without, only
     * the 20 byte header is read and compared with the file size, which finds truncated, empty
     * and foreign files. Never throws for a file problem.
     */
    @JvmStatic external fun pageFileCheck(path: String, full: Boolean): Int

    /** Monotonic counter, incremented by every content change (including undo/redo). */
    @JvmStatic external fun pageRevision(page: Long): Long

    /**
     * Stays the same as long as the image and text boxes ([elementsJson]) do: their content and
     * place, whether they are selected, whether the replay dims them. Ink that is written or
     * erased does not change it; opening and closing a plot ([plotLift]) does. The numbers of two
     * opened pages are never the same.
     *
     * It is the number of the first state of the page that has them so, and states are numbered
     * upwards: a tile whose `view` ([updateTile]) is this number or a greater one knows of the
     * selection, and of the open plot, as it is now.
     */
    @JvmStatic external fun pageBoxesRevision(page: Long): Long

    /** Number of elements matching [kindMask]. */
    @JvmStatic external fun pageElementCount(page: Long, kindMask: Int): Int

    /**
     * Number of elements of any kind created at or after [sinceMs] (epoch ms). Moving, recolouring
     * or copying an element to another page keeps its creation time; pasting and duplicating
     * give a new one.
     */
    @JvmStatic external fun pageInkSince(page: Long, sinceMs: Long): Int

    /** Bounding box of all content; false when the page is empty. */
    @JvmStatic external fun pageContentBounds(page: Long, out: FloatArray): Boolean

    /**
     * Copies elements of page [source] to the top of page [target], mapped through [matrix], as
     * one undo step of [target]. Both handles may be the same page. The copies keep everything
     * but their id: order among each other, creation time, brush, stored colour (ink adapts to
     * other paper when it is drawn, see [RENDER_PAPER]) and payload; stroke widths scale with the
     * matrix as in [selectionTransform]. Files a payload refers to are the caller's business.
     * [source] and the selections of both pages do not change.
     *
     * To move elements, copy them and then remove them from [source], both between
     * [pageMoveBegin] and [pageMoveEnd] of the two pages and with [target] as the first to get its
     * [pageMoveDone] (`PageStore.moveContent` does all of that): a crash may then double them, but
     * never lose them. Only remove them when as many ids came back as were asked for: a read-only
     * [target] ([pageHealth]) takes nothing.
     *
     * [undo] and [redo] of such a step move the elements as well: both pages, again inside one
     * `PageStore.moveContent`, with the page that gets the elements back as the first (undo:
     * [source], redo: [target]). Two calls without it leave a moment in which the elements are on
     * neither page on the disk.
     *
     * A text element that is being typed into is copied with that text ([pageDraft]), and an
     * emptied one as it was. Leave its editor before the copy all the same: what is typed after it
     * would find no element.
     *
     * @param ids the elements in any order; unknown and repeated ids are skipped
     * @param outDirty dirty area of [target]
     * @return the ids of the copies in z-order (bottom first); empty when nothing was copied, and
     *   then there is no undo step. Throws, changing nothing, when [matrix] is not finite, not
     *   invertible or moves an element farther out than it can be stored, which is 4,194,304 pt
     *   for ink.
     */
    @JvmStatic external fun pageCopyElements(source: Long, ids: LongArray, target: Long, matrix: FloatArray, outDirty: FloatArray): LongArray

    // ---------------------------------------------------------------------------------------
    // Stroke input (wet ink)
    // ---------------------------------------------------------------------------------------

    /**
     * Starts a stroke. Throws on a read-only page ([pageHealth]): nothing can be written there.
     * @param brush one of `BRUSH_*`
     * @param width nominal stroke width in pt
     * @param pressureSensitivity 0 (ignore pressure) … 1 (full response)
     * @param flags `STROKE_*`
     */
    @JvmStatic external fun strokeBegin(
        page: Long,
        brush: Int,
        argb: Int,
        width: Float,
        pressureSensitivity: Float,
        flags: Int,
        timeMs: Long,
    ): Long

    /**
     * Feeds input samples: call it with every event, as it comes. The stroke is complete with
     * them; what it looks like is asked for with [strokeAdd] (n = 0), once per frame. How often
     * that happens makes no difference to the ink: the committed stroke depends on the samples
     * and their order alone.
     *
     * @param points `n * 5` floats: `x, y, pressure (0..1), tilt (rad, 0 = perpendicular), dtMs`
     *   where `dtMs` is the time since [strokeBegin]. Use pressure 0.5 for devices without pressure.
     */
    @JvmStatic external fun strokeFeed(stroke: Long, points: FloatArray, n: Int)

    /**
     * Feeds input samples like [strokeFeed] and returns the geometry delta of the wet stroke since
     * the last call.
     *
     * @param points `n * 5` floats as for [strokeFeed]; `n = 0` only asks for the geometry
     * @param predicted optional `m * 5` floats of predicted samples; they only affect the returned
     *   tail geometry and are never stored.
     * @return wet geometry delta: `[reset, frozenCount, tailCount, contour…]` where each contour
     *   is `len, x0, y0, x1, y1, …` (`len` = number of vertices). Frozen contours are final and
     *   must be appended to those received earlier; tail contours replace the previous tail.
     *   `reset = 1` means all previously received frozen contours are obsolete. All contours
     *   have the same orientation and must be filled with the non-zero winding rule.
     */
    @JvmStatic external fun strokeAdd(stroke: Long, points: FloatArray, n: Int, predicted: FloatArray?, m: Int): FloatArray

    /**
     * Tries to recognise the stroke drawn so far as a figure (called when the pen is held still, or
     * on pen-up by the shape tool). On success the session switches to shape mode: the next
     * [strokeAdd] returns `reset = 1` with the clean figure, and further samples adjust it: the end
     * of an open path follows the pen, a closed figure scales and turns about its centre. What it
     * is then says [strokeFigure].
     *
     * [strokeEnd] stores such a stroke as two undo steps, see [strokeSteps].
     *
     * @param allowedMask bit set of `1 shl SHAPE_*`
     * @param glassMmPerPt how large the page is on the screen: millimetres of glass for one pt
     * @param grid the printed grid `[x0, y0, dx, dy, left, top, right, bottom]`: one of its points, the
     *   distances (pt) between its lines, 0 in a direction without lines, and the area it is printed in,
     *   infinite on a board; null without a grid
     * @param options `SNAP_*`
     * @return the recognised `SHAPE_*` or [SHAPE_NONE]
     */
    @JvmStatic external fun strokeSnapShape(stroke: Long, allowedMask: Int, glassMmPerPt: Float, grid: FloatArray?, options: Int): Int

    /**
     * Forces shape mode with a fixed shape spanned from the first sample to the latest sample
     * (drag-to-create of the shape tool). The other parameters are those of [strokeSnapShape].
     * @param shape [SHAPE_LINE] to [SHAPE_POLYGON]; throws for everything else
     */
    @JvmStatic external fun strokeSetShape(stroke: Long, shape: Int, glassMmPerPt: Float, grid: FloatArray?, options: Int)

    /** The figure the stroke has become, as [figureState] describes it; empty for a freehand stroke. */
    @JvmStatic external fun strokeFigure(stroke: Long): FloatArray

    /**
     * How many undo steps [strokeEnd] would make right now. 2 for a stroke that became a figure
     * ([strokeSnapShape]): the first [undo] gives back the line as it was drawn, with the same id,
     * the second one removes it. Otherwise 1, or 0 when there is nothing to add. Ask before
     * [strokeEnd]: with it the handle is gone.
     */
    @JvmStatic external fun strokeSteps(stroke: Long): Int

    /**
     * Ties the stroke to a straight edge: from now on every sample, real or predicted, and all
     * samples since [strokeBegin] are moved onto the nearest point between the two ends of the
     * edge. Pressure, tilt and time stay. Call it between two [strokeAdd]s, as often as needed.
     *
     * Setting, changing or clearing the guide rebuilds the stroke: the next [strokeAdd] (also
     * one with `n = 0`) returns `reset = 1` with the whole geometry. [strokeEnd] commits exactly
     * what was shown; the raw samples are not stored. While a guide is set [STROKE_STRAIGHTEN]
     * has no effect. A stroke in shape mode follows the guided pen like any other.
     *
     * @param guide `[ax, ay, bx, by, width]`: the ends of the edge and the stroke width (pt) to
     *   use meanwhile, 0 or less to keep the width of [strokeBegin]; null releases the stroke,
     *   which then is what the hand drew. With `x, y` behind them the stroke is a mark from the
     *   point of the edge nearest to that place towards `b`: where the pen goes back, the ink
     *   stays, so a mark has two straight ends however the pen is lifted. The same guide again
     *   changes nothing. Throws for values that are not finite, and the stroke stays as it was.
     */
    @JvmStatic external fun strokeSetGuide(stroke: Long, guide: FloatArray?)

    /**
     * Geometry of a recognised stroke ([strokeSnapShape]) on its way from the line as it was
     * drawn ([t] = 0, exactly the wet ink before the recognition) to its shape ([t] = 1, exactly
     * the geometry [strokeAdd] reports for the shape). Only for showing the change: the stroke
     * itself is not touched, its next [strokeAdd] is the reset it would have been anyway, and
     * [strokeEnd] commits the shape no matter how far the picture has come.
     *
     * Meant for the moment after the recognition, while the pen rests. Once it moves on, samples
     * that belong to the shape count as part of the drawn line: stop the animation then and
     * draw what [strokeAdd] returns, or call this with [t] = 1 only.
     *
     * @param t 0..1, values outside are clamped, NaN counts as 1
     * @return the layout of [strokeAdd] with `reset = 1` and everything in the tail; empty when
     *   there is nothing to show (freehand, or spanned with [strokeSetShape]), then draw what
     *   [strokeAdd] returned
     */
    @JvmStatic external fun strokeMorph(stroke: Long, t: Float): FloatArray

    /**
     * The line of the shape the stroke has become ([strokeSnapShape], [strokeSetShape]), as it is
     * with the samples so far: `x, y` (pt) for each of its points, closed shapes end where they
     * begin. Empty for a stroke that is no shape.
     */
    @JvmStatic external fun strokeShapeLine(stroke: Long): FloatArray

    /**
     * The ARGB colour the stroke would be committed with right now. For every brush except
     * [BRUSH_PENCIL] this is the colour passed to [strokeBegin]. For a pencil its alpha is the
     * tone of the stroke as drawn so far (see [BRUSH_PENCIL]); it settles within the first few
     * points and [strokeEnd] commits exactly the last value, so a wet stroke drawn with it does
     * not change on pen-up. Query it after every [strokeAdd].
     *
     * Drawing a wet pencil stroke so that it matches the committed one (per frame):
     * 1. `val color = strokeColor(stroke)`, `val gain = pencilGain(color)`.
     * 2. `saveLayer` with a paint whose colour filter multiplies alpha by `gain`
     *    (`ColorMatrix` with `scale(1, 1, 1, gain)`; values above 1 saturate, which is intended).
     *    For `gain <= 1` a plain layer alpha of `gain` is the same.
     * 3. Fill the frozen and tail contours of [strokeAdd] with the **opaque** RGB of `color`
     *    (non-zero winding, anti-aliased), as for the other pens.
     * 4. `drawPaint` with a `BitmapShader` of the `ALPHA_8` grain bitmap ([pencilGrain], `REPEAT`
     *    in both directions), blend mode `DST_IN`, the shader's local matrix scaling one tile
     *    to [PENCIL_GRAIN_PERIOD] pt with its corner at the page origin (in view space:
     *    `scale(PERIOD * viewScale / size)` then `translate(pageOriginOnScreen)`).
     * 5. `restore`.
     *
     * Every pixel then is `coverage * rgb * min(1, gain * grain)`, the formula of the tile
     * renderer (only the anti-aliased edge pixels of firm strokes can come out marginally more
     * opaque). A cheaper approximation without texture is to fill the contours with `color` as
     * it is (its alpha is the average opacity of the textured stroke).
     */
    @JvmStatic external fun strokeColor(stroke: Long): Int

    /**
     * Finishes the stroke and adds it to the page as one undo step, or as two when it has become a figure
     * ([strokeSteps]). Returns the new element id, or 0 when nothing was added.
     */
    @JvmStatic external fun strokeEnd(stroke: Long, outDirty: FloatArray): Long

    /** Discards the stroke (palm rejection, gesture takeover). */
    @JvmStatic external fun strokeCancel(stroke: Long)

    // ---------------------------------------------------------------------------------------
    // Eraser
    // ---------------------------------------------------------------------------------------

    /**
     * Starts an erase gesture (one undo step). Throws on a read-only page ([pageHealth]).
     * @param mode [ERASE_STROKE] removes whole strokes, [ERASE_PIXEL] cuts strokes at the eraser edge
     * @param radius eraser radius in pt
     * @param kindMask which strokes may be erased: [KIND_STROKE] and/or [KIND_HIGHLIGHT]
     */
    @JvmStatic external fun eraseBegin(page: Long, mode: Int, radius: Float, kindMask: Int): Long

    /** @param points `n * 2` floats `x, y`. Returns true when something was erased. */
    @JvmStatic external fun eraseMove(erase: Long, points: FloatArray, n: Int, outDirty: FloatArray): Boolean

    /** Ends the gesture. Returns true when the gesture erased anything. */
    @JvmStatic external fun eraseEnd(erase: Long): Boolean

    // ---------------------------------------------------------------------------------------
    // Selection
    // ---------------------------------------------------------------------------------------

    /** Selects elements enclosed by the closed polygon (`n * 2` floats). Returns the number selected. */
    @JvmStatic external fun selectLasso(page: Long, polygon: FloatArray, n: Int, kindMask: Int, outDirty: FloatArray): Int

    @JvmStatic external fun selectRect(page: Long, l: Float, t: Float, r: Float, b: Float, kindMask: Int, outDirty: FloatArray): Int

    /** Selects the top-most element within [tolerance] of the point. */
    @JvmStatic external fun selectAt(page: Long, x: Float, y: Float, tolerance: Float, kindMask: Int, outDirty: FloatArray): Int

    @JvmStatic external fun selectIds(page: Long, ids: LongArray, outDirty: FloatArray): Int

    @JvmStatic external fun selectAll(page: Long, kindMask: Int, outDirty: FloatArray): Int

    @JvmStatic external fun selectionClear(page: Long, outDirty: FloatArray): Boolean

    @JvmStatic external fun selectionIds(page: Long): LongArray

    /** Writes the tight bounds of the selection and returns the bit mask of selected kinds (0 = no selection). */
    @JvmStatic external fun selectionBounds(page: Long, out: FloatArray): Int

    /**
     * Style of the selected strokes (pens, shapes and highlighters): writes their mean nominal
     * width (pt) to `out[0]` (0 without selected strokes) and returns their common ARGB colour,
     * or 0 when no stroke is selected or the selected strokes differ in colour. Pencil strokes
     * count with their opaque colour: their alpha is their tone, not part of the colour.
     */
    @JvmStatic external fun selectionStrokeStyle(page: Long, out: FloatArray): Int

    /**
     * Applies an affine transform to the selected elements (stroke widths scale with the mean
     * scale). Returns false, changing nothing, when it would lose the selection: a matrix that is
     * not invertible or that moves an element out of the range of numbers.
     */
    @JvmStatic external fun selectionTransform(page: Long, matrix: FloatArray, outDirty: FloatArray): Boolean

    /** Recolours selected strokes (highlighters keep their layer; pencil strokes take the RGB of [argb] and keep their tone). */
    @JvmStatic external fun selectionSetColor(page: Long, argb: Int, outDirty: FloatArray): Boolean

    /**
     * Makes the selected ink keep its stored colour on every ground ([STROKE_EXACT]) or follow the
     * ground again. One undo step. Highlighters are not affected: they are never adapted.
     */
    @JvmStatic external fun selectionSetExact(page: Long, exact: Boolean, outDirty: FloatArray): Boolean

    /**
     * What applies to the selected black, white and grey ink: [INK_ADAPTS], [INK_EXACT], both when
     * mixed, or 0 when nothing selected could ever be shown in another colour (coloured ink and
     * highlighters do not count).
     */
    @JvmStatic external fun selectionInk(page: Long): Int

    /** Multiplies the width of selected strokes by [factor]. */
    @JvmStatic external fun selectionScaleWidth(page: Long, factor: Float, outDirty: FloatArray): Boolean

    @JvmStatic external fun selectionDelete(page: Long, outDirty: FloatArray): Boolean

    /** Duplicates the selection offset by (dx, dy); the copies become the selection. */
    @JvmStatic external fun selectionDuplicate(page: Long, dx: Float, dy: Float, outDirty: FloatArray): Int

    /** Moves the selection to the top or bottom of the z-order. */
    @JvmStatic external fun selectionReorder(page: Long, toFront: Boolean, outDirty: FloatArray): Boolean

    /** Copies the selection to the engine clipboard (shared by all pages). Returns the number of elements. */
    @JvmStatic external fun selectionCopy(page: Long): Int

    @JvmStatic external fun clipboardCount(): Int

    /** Pastes the clipboard centred on (cx, cy); the pasted elements become the selection. */
    @JvmStatic external fun clipboardPaste(page: Long, cx: Float, cy: Float, timeMs: Long, outDirty: FloatArray): Int

    // ---------------------------------------------------------------------------------------
    // Box elements (images, text)
    // ---------------------------------------------------------------------------------------

    /**
     * Adds an image or text element. The element occupies the local box `(0,0)-(w,h)` which
     * [matrix] maps to the page. [payload] is opaque to the engine (JSON owned by the app).
     * Returns the element id; 0 on a read-only page ([pageHealth]), where nothing is added.
     */
    @JvmStatic external fun elementAdd(page: Long, kind: Int, matrix: FloatArray, w: Float, h: Float, payload: String, timeMs: Long): Long

    @JvmStatic external fun elementSetPayload(page: Long, id: Long, payload: String): Boolean

    /** Changes the local box and, when [matrix] is non-null, the placement. */
    @JvmStatic external fun elementSetBox(page: Long, id: Long, w: Float, h: Float, matrix: FloatArray?): Boolean

    @JvmStatic external fun elementRemove(page: Long, id: Long, outDirty: FloatArray): Boolean

    /**
     * Box elements matching [kindMask] in z-order (bottom first) as JSON:
     * `[{"id":7,"kind":4,"m":[a,b,c,d,tx,ty],"w":120.0,"h":80.0,"payload":"…","t":1700000000000,"sel":false,"dim":false}]`.
     * `dim` is true while the element lies after the replay cursor (see [replaySet]).
     */
    @JvmStatic external fun elementsJson(page: Long, kindMask: Int): String

    /**
     * Top-most element of [kindMask] at the point, or 0. Strokes are hit within their width +
     * [tolerance] (a pencil stroke within its actual, tilt-dependent width).
     */
    @JvmStatic external fun elementHit(page: Long, x: Float, y: Float, tolerance: Float, kindMask: Int): Long

    /** Creation time of an element (epoch ms), or 0 when unknown. */
    @JvmStatic external fun elementTime(page: Long, id: Long): Long

    /** The ids of all elements in z-order. */
    @JvmStatic external fun elementIds(page: Long): LongArray

    // ---------------------------------------------------------------------------------------
    // History
    // ---------------------------------------------------------------------------------------

    @JvmStatic external fun undo(page: Long, outDirty: FloatArray): Boolean

    @JvmStatic external fun redo(page: Long, outDirty: FloatArray): Boolean

    @JvmStatic external fun canUndo(page: Long): Boolean

    @JvmStatic external fun canRedo(page: Long): Boolean

    // ---------------------------------------------------------------------------------------
    // Rendering
    // ---------------------------------------------------------------------------------------

    /**
     * Rasterises one layer of the page region starting at ([originX], [originY]) into [dst].
     *
     * @param dst direct buffer with at least `width * height * 4` bytes; receives premultiplied
     *   RGBA8888 rows (the memory layout of `Bitmap.Config.ARGB_8888`, usable with
     *   `Bitmap.copyPixelsFromBuffer`). The region is always fully written (transparent where empty).
     * @param flags `RENDER_*` bits; 0 draws every element in its stored colour
     * @return 1 when at least one element was drawn, 0 when the tile is empty
     */
    @JvmStatic external fun renderTile(
        page: Long,
        layer: Int,
        originX: Float,
        originY: Float,
        scale: Float,
        width: Int,
        height: Int,
        dst: ByteBuffer,
        flags: Int,
    ): Int

    /** Like [renderTile] but draws only the selected strokes of both layers (highlighter at 50 % alpha). */
    @JvmStatic external fun renderSelection(
        page: Long,
        originX: Float,
        originY: Float,
        scale: Float,
        width: Int,
        height: Int,
        dst: ByteBuffer,
    ): Int

    /**
     * [renderSelection] with render [flags]: with [RENDER_PAPER] the sprite shows the selected
     * ink the way the tiles of that paper do (the highlighter in it stays as stored), so lifting
     * ink off the page does not change its colour. [RENDER_SKIP_SELECTED] has no meaning here.
     */
    @JvmStatic external fun renderSelectionOn(
        page: Long,
        originX: Float,
        originY: Float,
        scale: Float,
        width: Int,
        height: Int,
        dst: ByteBuffer,
        flags: Int,
    ): Int

    /**
     * Vector outlines of every stroke of [layer] in z-order for PDF export and crisp printing.
     * Little endian: `u32 strokeCount`, then per stroke `u32 argb, u32 contourCount`, per contour
     * `u32 n` followed by `n * (f32 x, f32 y)`. Fill with the non-zero winding rule.
     *
     * `argb` is the stored colour, not premultiplied, and its alpha must be honoured. Whoever
     * fills [LAYER_INK] outlines onto a paper applies `InkContrast.forPaper` to it first (the
     * rule of [RENDER_PAPER]); highlighter outlines are filled as stored. Pencil strokes
     * ([BRUSH_PENCIL]) are exported as their outline with their stored colour, whose alpha is
     * the average opacity of the stroke (about `0x59` light … `0x9E` neutral … `0xE6` firm):
     * a flat translucent fill as dark as the textured stroke, without the grain. Fill each
     * stroke as one path so that overlaps within a stroke do not darken; separate strokes
     * blend source-over like on screen.
     */
    @JvmStatic external fun exportOutlines(page: Long, layer: Int): ByteArray

    // ---------------------------------------------------------------------------------------
    // Backdrop: what lies under the ink besides the paper
    // ---------------------------------------------------------------------------------------

    /**
     * Reduces a picture of what lies under the ink to the places where the ground is of the other
     * kind than the paper of the page (light on dark paper, dark on light paper): the *flipped
     * area*, once per level ([LEVEL_BLACK] ... [LEVEL_WHITE]). Print, lines and noise finer than
     * about 4 mm do not count, nor do islands smaller than 1 cm2; straight edges stay where they
     * are. A pure function of its arguments.
     *
     * The picture has [width] x [height] cells of [cell] pt with [oversample] x [oversample]
     * pixels each, row by row, starting at the page position ([originX], [originY]). [colors] are
     * its opaque ARGB pixels. [layers] says for every pixel what is on top, as the opaque colour
     * `0xFF000000 | layer`: 0 is the paper or PDF page, `i` the i-th box above it; transparent
     * pixels (beyond the page) have no layer. [paper] is the paper of the page (white for PDF).
     *
     * Returns, little endian, for every level from [LEVEL_BLACK] on one entry per layer:
     * `u32 kind` ([AREA_NONE], [AREA_ALL], [AREA_OUTLINED], or [AREA_UNSEEN] for a layer that is
     * covered or too thin to matter), and for [AREA_OUTLINED] `u32 n`, then n polygons of
     * `u32 count, count * (f32 x, f32 y)`: even-odd, in page coordinates, reaching a little beyond
     * the layer. The caller cuts them with the exact outline of the layer.
     */
    @JvmStatic external fun backdropField(
        colors: IntArray,
        layers: IntArray,
        layerCount: Int,
        width: Int,
        height: Int,
        oversample: Int,
        originX: Float,
        originY: Float,
        cell: Float,
        paper: Int,
    ): ByteArray

    /**
     * Encodes one part of a backdrop from the flipped area of each level, given as closed
     * polygons (even-odd, in coordinates of the part): [points] holds `x, y` of all points,
     * [counts] the number of points of each polygon, [polygons] the number of polygons of each
     * level. The result is opaque.
     *
     * The backdrop of a page is put together from parts whose polygons do not touch. Little
     * endian: `u32` [BACKDROP_MAGIC], `u32 n`, then per part `f32 dx, f32 dy` (where the origin of
     * the part lies on the page), `f32 l, f32 t, f32 r, f32 b` (bounds of its polygons on the
     * page), `u32 size`, then the n parts one after the other. Put it into a **direct**
     * `ByteBuffer` once and never write to that again; it can then be passed to any number of
     * render calls on any thread and needs no release.
     */
    @JvmStatic external fun backdropPart(points: FloatArray, counts: IntArray, polygons: IntArray): ByteArray

    const val BACKDROP_MAGIC = 0x32444B42

    /**
     * Where the page area ([l], [t], [r], [b]) lies in [backdrop] at [level]: [PLACE_PAPER] when
     * its ground is like the paper, [PLACE_FLIPPED] when it is of the other kind, [PLACE_BOTH]
     * when a border may run through it. Constant time.
     */
    @JvmStatic external fun backdropPlace(backdrop: ByteBuffer, level: Int, l: Float, t: Float, r: Float, b: Float): Int

    /**
     * [renderTile] on a page with a [backdrop] (null: none). With [RENDER_PAPER] the rule is
     * applied to the ground at each place instead of the paper alone: ink that lies on one side
     * is drawn in one colour, ink that crosses a border changes its colour there, with one
     * coverage and without a seam.
     */
    @JvmStatic external fun renderTileOver(
        page: Long,
        layer: Int,
        originX: Float,
        originY: Float,
        scale: Float,
        width: Int,
        height: Int,
        dst: ByteBuffer,
        flags: Int,
        backdrop: ByteBuffer?,
    ): Int

    /**
     * [renderTileOver] for a tile that was rendered before. [view] (one element) names the state
     * of the page the pixels in [dst] are from, as this function left it there; the other
     * arguments must be those of that call. The tile is brought to the current state, which is
     * written to [view], by drawing only what lies around the strokes that came, went or changed
     * in between; the pixels are exactly those of a new tile. With 0, or a state the engine no
     * longer knows, everything is drawn and it does not matter what [dst] holds.
     * @return one of `TILE_*`
     */
    @JvmStatic external fun updateTile(
        page: Long,
        layer: Int,
        originX: Float,
        originY: Float,
        scale: Float,
        width: Int,
        height: Int,
        dst: ByteBuffer,
        flags: Int,
        backdrop: ByteBuffer?,
        view: LongArray,
    ): Int

    /**
     * [renderSelectionOn] with the colours the ink has where it lies on its page ([renderTileOver]),
     * both layers in one picture or, with [RENDER_ONLY_INK] or [RENDER_ONLY_HIGHLIGHT], one of them.
     */
    @JvmStatic external fun renderSelectionOver(
        page: Long,
        originX: Float,
        originY: Float,
        scale: Float,
        width: Int,
        height: Int,
        dst: ByteBuffer,
        flags: Int,
        backdrop: ByteBuffer?,
    ): Int

    /**
     * [exportOutlines] in the colours the ink is shown in with [flags] and [backdrop]. Per stroke
     * `u32 argb, u32 beyond[`[LEVELS]`], u32 contourCount` instead of `u32 argb, u32 contourCount`:
     * `argb` on ground like the paper, `beyond[level]` just inside the flipped area of that level.
     * They differ only where the stroke crosses a border. No rule needs to be applied to these
     * colours.
     */
    @JvmStatic external fun exportOutlinesOver(page: Long, layer: Int, flags: Int, backdrop: ByteBuffer?): ByteArray

    // ---------------------------------------------------------------------------------------
    // Pencil
    // ---------------------------------------------------------------------------------------

    /**
     * The paper grain of pencil strokes as a seamlessly tileable texture: `size * size` bytes,
     * row-major, one alpha value per texel (the layout of `Bitmap.Config.ALPHA_8`). One tile
     * covers [PENCIL_GRAIN_PERIOD] x [PENCIL_GRAIN_PERIOD] pt of the page with its top-left
     * corner at the page origin, and repeats in both directions. A value is the share of lead
     * that point of the paper takes from a pencil drawn with neutral pressure (255 = all of it).
     *
     * The tile is exactly what the tile renderer shows at `size / PENCIL_GRAIN_PERIOD` device
     * pixels per pt, so `size = round(PENCIL_GRAIN_PERIOD * scale)` reproduces the committed
     * tiles at the current zoom. 256 (the native resolution, a quarter of a pt per texel) with
     * bilinear filtering is a good tile from about 3 px/pt upwards; request a smaller one for
     * zoomed-out views, where a minified 256 px tile would shimmer. Deterministic: the same
     * bytes on every device and in every process.
     * @param size edge length in texels, 1..2048
     */
    @JvmStatic external fun pencilGrain(size: Int): ByteArray

    /**
     * The factor on the grain with which a pencil stroke of colour [argb] is rendered:
     * `opacity = min(1, pencilGain * grain)`. 1 at neutral pressure ([PENCIL_WET_ALPHA]), about
     * 0.55 for the lightest and 1.8 for the firmest stroke. It only depends on the alpha of
     * [argb] (see [BRUSH_PENCIL]) and is the exact value the tile renderer uses.
     */
    @JvmStatic external fun pencilGain(argb: Int): Float

    // ---------------------------------------------------------------------------------------
    // Audio replay
    // ---------------------------------------------------------------------------------------

    /**
     * Enables replay dimming: elements created in `(cursorMs, endMs]` are rendered at 25 % opacity,
     * everything else normally. Call repeatedly while audio plays; only changed areas are dirty.
     */
    @JvmStatic external fun replaySet(page: Long, startMs: Long, endMs: Long, cursorMs: Long, outDirty: FloatArray): Boolean

    @JvmStatic external fun replayClear(page: Long, outDirty: FloatArray): Boolean

    // ---------------------------------------------------------------------------------------
    // Handwriting
    // ---------------------------------------------------------------------------------------

    /**
     * Pen strokes grouped into lines of handwriting (reading order) for recognition.
     * Little endian: `u32 lineCount`; per line `f32 l, t, r, b`, `u32 strokeCount`; per stroke
     * `u64 id, u32 n` followed by `n * (f32 x, f32 y, u32 tMs)` where `tMs` is relative to the
     * first stroke of the line. Shapes and highlighters are skipped; pencil strokes are
     * handwriting like the other pens.
     */
    @JvmStatic external fun handwritingLines(page: Long, selectionOnly: Boolean): ByteArray

    // ---------------------------------------------------------------------------------------
    // Scratching out
    // ---------------------------------------------------------------------------------------

    /**
     * How much there is to look at before it is decided whether the finished stroke [strokeId] is a
     * scratch: the samples of the strokes around it, or 0 when there is nothing to decide. For
     * ordinary writing the answer takes a microsecond. [scratchPlan] takes up to half a millisecond
     * for 1000 of these samples on a fast computer.
     *
     * @param outArea receives the part of the page of which [scratchPlan] wants to see what is
     *   printed there; NaN when the answer is 0
     */
    @JvmStatic external fun scratchNear(page: Long, strokeId: Long, glassMmPerPt: Float, outArea: FloatArray): Int

    /**
     * Decides whether the finished stroke [strokeId] is a scratch over older ink, and which pen
     * strokes it scratches out: their ids, without its own; empty when it is no scratch or does not
     * exist. Changes nothing, and is safe on any thread. Not for strokes that were tied to a
     * straight edge ([strokeSetGuide]).
     *
     * A scratch is drawn freehand with [BRUSH_FOUNTAIN], [BRUSH_BALLPOINT] or [BRUSH_FELT]; for
     * other strokes the answer is empty. It goes back and forth at least five times in runs of 4 mm
     * or more that lie close together, takes at most 4 s, is faster than 80 mm/s on average or
     * makes at least ten runs a second, and it crosses writing over most of its width without
     * going far beyond it. Up and down it has to be clearly taller than the letters, with runs
     * closer than a fifth of their length, because "www" looks the same; the runs may lean. Out go
     * the strokes that began 600 ms or more before the scratch and lie in the scratched area with
     * half of their length, and the dots above them. Hatching, shading a field between lines or a
     * row of a table, filling a contour, leaves over branches, a zigzag on an axis and going over a
     * line again are meant to stay ink, as is everything in doubt: a word that fills its cell in a
     * table stays when the scratch ends before the lines on both sides.
     *
     * Graphs, axes, crosses and sliders that the app has drawn never go, whole or in part, and a
     * scribble that ends at one of them is shading: then everything stays. Highlighters, images and
     * text are never among them either.
     *
     * Lines that are only printed, on a PDF or an image, are outlines like those of ink, but only
     * the app can see them. It hands over a picture of what lies under the ink, in [under]; without
     * one the answer holds for plain paper. The ruling of a paper is no print.
     *
     * @param glassMmPerPt millimetres on the screen per pt of the page at the zoom the stroke was
     *   drawn at; the gesture is measured as the hand made it. Not finite or not positive: empty
     * @param under `0xAARRGGBB`, [width] x [height] in rows from the top, of the area [scratchNear]
     *   has named; two pixels for a millimetre on the screen are enough
     * @param left the left edge of the picture on the page (pt); [top] likewise
     * @param pxPerPt pixels of the picture per pt of the page
     */
    @JvmStatic external fun scratchPlan(
        page: Long,
        strokeId: Long,
        glassMmPerPt: Float,
        under: IntArray?,
        width: Int,
        height: Int,
        left: Float,
        top: Float,
        pxPerPt: Float,
    ): LongArray

    /**
     * Removes the pen strokes [ids], a [scratchPlan] for [strokeId], together with the scratch
     * itself. The removal is an undo step of its own: the first [undo] brings back the ink and the
     * scratch, the second one takes the scratch away. Erased strokes leave the selection.
     *
     * @param outDirty receives the area of the removed strokes, the scratch included; NaN when
     *   nothing was removed
     * @return the number of strokes scratched out, not counting the scratch; 0 when the scratch or
     *   all of the others have gone since the plan, and then nothing has changed
     */
    @JvmStatic external fun scratchErase(page: Long, strokeId: Long, ids: LongArray, outDirty: FloatArray): Int

    /**
     * Draws the strokes that the latest step has taken off the page, and nothing else, for
     * showing how they go. Like [renderSelectionOver], with the look they had in the tiles.
     * Safe on any thread, and the page may be written on meanwhile.
     *
     * @param revision the [pageRevision] right after that step
     * @return 1 when something was drawn; 0, with a transparent picture, when the page has
     *   changed since then, or the step took no strokes away in this area
     */
    @JvmStatic external fun renderTaken(
        page: Long,
        revision: Long,
        originX: Float,
        originY: Float,
        scale: Float,
        width: Int,
        height: Int,
        dst: ByteBuffer,
        flags: Int,
        backdrop: ByteBuffer?,
    ): Int

    // ---------------------------------------------------------------------------------------
    // Making room
    // ---------------------------------------------------------------------------------------

    /**
     * Finds the gap between two lines next to the point ([x], [y]) and what lies below it.
     * Changes nothing. Ask once when the gesture begins; the answer holds until the page changes.
     *
     * The gap never goes through something that belongs together: a line with its dots, accents,
     * exponents and highlighter, a formula with its fraction bars, a table, a drawing with its
     * labels, a frame with the text in it. A point inside one of them gets the closest gap above
     * or below it. Images and text boxes go with where most of them lies, with everything that is
     * written on them. Lines down the page, frames around the whole page and scans of a page stay
     * unless they begin below the gap.
     *
     * When something stands beside the point in a column of its own, only the pressed column is
     * pulled apart; what follows below both columns always moves. The two sides of a list that was
     * written row by row, words and what they mean, are no columns: its rows move as a whole.
     *
     * @param x where the page is pressed; NaN pulls the page apart over its whole width even when
     *   it has columns
     * @param y infinite values stand for the ends of the page; NaN finds nothing
     * @param out receives [SPREAD_HEADER] values, `[split, aboveBottom, belowTop, lineCount, left,
     *   right, keptBottom]`:
     *   - `split`: the height of the gap, where a mark can be drawn; NaN on an empty page
     *   - `aboveBottom`, `belowTop`: the content below can move up by `belowTop - aboveBottom`
     *     until it touches what stays (zero or less when it touches already). `belowTop` is its
     *     upper end, NaN when nothing lies below; `aboveBottom` is NaN when nothing is in its way
     *   - `lineCount`: the number of lines of handwriting below; a formula counts as one, and a line
     *     beside a graph that only goes to another page together with it as none
     *   - `left`, `right`: the edges of the pressed column, NaN where nothing stands beside it
     *   - `keptBottom`: the lower end of what lies below and has to stay on this page, because the
     *     graph of a slider or a slider of a graph stays above the gap; NaN when all can go
     *
     *   If the array is longer, `out[SPREAD_HEADER + i]` is the lower end of the line or object
     *   the i-th returned id belongs to, as far as there is room; elements that belong together
     *   have the same value, a graph and its sliders with all that ends between them too: on two
     *   pages a slider would be ordinary ink. `SPREAD_HEADER + pageElementCount(page, KIND_ALL)` is always enough.
     * @return the ids below the gap in z-order; empty when nothing lies there
     */
    @JvmStatic external fun spreadPlan(page: Long, x: Float, y: Float, out: FloatArray): LongArray

    /**
     * Moves the elements [moveIds] by [dy] pt (negative = up) and removes the elements
     * [removeIds], in one undo step. Ids, z-order, creation times and the selection stay. Unknown
     * ids are skipped; an id in both lists is removed. What is removed here to lie on another
     * page moves there as described at [pageCopyElements], and so it does back again with [undo].
     * A text element that is removed while it is typed into ([pageDraft]) comes back with that
     * text; its editor has to be left before.
     *
     * [dy] is rounded to 1/256 pt, the grid of stored ink, so moving back by the same distance
     * restores handwriting exactly, up to 65,536 pt from the origin. Shapes are drawn anew from
     * their corners and may differ by 1/256 pt afterwards; only undo restores them exactly.
     * Throws, changing nothing, when [dy] is not finite or so large that a stroke could no longer
     * be stored.
     *
     * @return true when something changed; otherwise there is no undo step
     */
    @JvmStatic external fun spreadApply(page: Long, moveIds: LongArray, dy: Float, removeIds: LongArray, outDirty: FloatArray): Boolean

    // ---------------------------------------------------------------------------------------
    // Figures
    // ---------------------------------------------------------------------------------------

    /**
     * What the element [id] is as geometry, null when it is no figure: ink drawn by hand, a piece
     * the eraser has left, a graph, a box or an unknown id. Shapes of older versions are figures.
     *
     * `[code, closed, caught, handleCount, (x, y, role)…, centreX, centreY, hintCount, (x1, y1, x2, y2)…]`:
     * - `code`: `SHAPE_*`. `closed`: 1 for a figure without ends.
     * - `caught`: a number that changes whenever something new has caught, here 0.
     * - handles: every node of a path in order, for an ellipse the ends of both axes, one of each
     *   and then those opposite. `role`: 0 an end or corner, 1 a node the line goes through
     *   smoothly, 2 the end of an axis.
     * - hints: what holds the figure, strongest first: a point (`x1, y1` = `x2, y2`) or a line. None here.
     */
    @JvmStatic external fun figureState(page: Long, id: Long): FloatArray?

    /** The line of the figure [id] as it is drawn, `x, y` for each point; closed ones end where they begin. Null as for [figureState]. */
    @JvmStatic external fun figureLine(page: Long, id: Long): FloatArray?

    /** The topmost figure with its line within [reach] (pt) of ([x], [y]), 0 when there is none. */
    @JvmStatic external fun figureAt(page: Long, x: Float, y: Float, reach: Float): Long

    /**
     * Takes hold of the figure [id] with the hand at ([x], [y]). It need not be exactly at the
     * handle, nothing jumps. The page does not change before [figureEnd].
     *
     * @param handle number of the handle in [figureState], or -1 for the body: the whole figure moves
     * @param glassMmPerPt as for [strokeSnapShape], and so are [grid] and [options]
     * @return the handle of the pull, to be given to [figureEnd] or [figureCancel]; 0 when there is
     *   nothing to hold: no figure, no such handle, a read-only page
     */
    @JvmStatic external fun figureBegin(
        page: Long,
        id: Long,
        handle: Int,
        x: Float,
        y: Float,
        glassMmPerPt: Float,
        grid: FloatArray?,
        options: Int,
    ): Long

    /**
     * The hand has moved to ([x], [y]). Always its raw position: what catches is found here.
     * @param timeMs time of the event, from any beginning. NaN puts the figure exactly there and
     *   nothing catches it: with the position of [figureBegin] it is as it was (the way home)
     * @return the figure now, as [figureState] describes it
     */
    @JvmStatic external fun figureMove(pull: Long, x: Float, y: Float, timeMs: Float): FloatArray

    /**
     * The ink of the figure as it is now, exactly as [figureEnd] would commit it: the layout of
     * [strokeAdd] with `reset = 1` and everything in the tail. Brush and colour are those of
     * [shapeBrush] and [shapeColor].
     */
    @JvmStatic external fun figureOutline(pull: Long): FloatArray

    /**
     * Lets go and stores the figure as one undo step. Id, place in the z-order, selection, brush,
     * colour, width and creation time stay. Returns false, changing nothing, when nothing is
     * different or the figure on the page is not the one that was taken hold of any more.
     */
    @JvmStatic external fun figureEnd(pull: Long, outDirty: FloatArray): Boolean

    /** Lets go and leaves the page as it is. */
    @JvmStatic external fun figureCancel(pull: Long)

    // ---------------------------------------------------------------------------------------
    // Corners of shapes
    // ---------------------------------------------------------------------------------------

    /**
     * The corners of a finished shape as `x, y` pairs: the two ends of a line or an arrow (the
     * arrow head points to the second one), the corners of a triangle or polygon in order.
     * Null for everything else: rectangles, ellipses, freehand strokes, cut shapes, boxes and
     * unknown ids.
     */
    @JvmStatic external fun shapePoints(page: Long, id: Long): FloatArray?

    /** The brush (`BRUSH_*`) the shape [id] is drawn with, -1 for boxes and unknown ids. */
    @JvmStatic external fun shapeBrush(page: Long, id: Long): Int

    /**
     * The stored ARGB colour of the shape [id], 0 for boxes and unknown ids. For [BRUSH_PENCIL] its
     * alpha is the tone, as [strokeColor] gives it while a stroke is drawn: with it [shapeOutline]
     * looks as the shape does in the tiles.
     */
    @JvmStatic external fun shapeColor(page: Long, id: Long): Int

    /**
     * Where a corner catches while it is dragged: lines and arrows at multiples of 15 degrees,
     * triangles and polygons at a right angle, there or at a corner next to it, and at equal
     * sides (each within 3 degrees), and all of them at grid points within 1.5 mm of the page.
     * Where several come true at one place, that is it. Changes nothing.
     *
     * @param points the corners as [shapePoints] returns them, with the dragged one where the
     *   pen is; always its raw position, not the one that is shown
     * @param index number of the dragged corner, from 0
     * @param grid the printed grid `[x0, y0, dx, dy]`: one of its points and the distances (pt)
     *   between its lines, 0 in a direction without lines; null without a grid
     * @param out receives the position `x, y` of the dragged corner, caught or unchanged. On entry
     *   it holds what the previous call of the same gesture returned, as in [setSquareSnap]
     * @return bit set of `CORNER_*`, 0 when nothing was caught. Throws when [points] has no corner
     *   [index]
     */
    @JvmStatic external fun shapeSnap(page: Long, id: Long, points: FloatArray, index: Int, grid: FloatArray?, out: FloatArray): Int

    /**
     * Geometry of the shape [id] with other corners, for drawing it while it changes: the layout
     * of [strokeAdd] with `reset = 1` and everything in the tail, exactly as [shapeSetPoints]
     * would commit it. Changes nothing. Empty when [shapePoints] is null for [id] or the number
     * of [points] does not match.
     */
    @JvmStatic external fun shapeOutline(page: Long, id: Long, points: FloatArray): FloatArray

    /**
     * Gives the shape [id] other corners as one undo step. Id, place in the z-order, brush,
     * colour, width and creation time stay. Coordinates are limited to what a page file can store
     * (4,194,304 pt). Returns false, changing nothing, when [shapePoints] is null for [id], the
     * number of [points] does not match, one of them is not finite or nothing is different.
     */
    @JvmStatic external fun shapeSetPoints(page: Long, id: Long, points: FloatArray, outDirty: FloatArray): Boolean

    // ---------------------------------------------------------------------------------------
    // Set square
    // ---------------------------------------------------------------------------------------

    /**
     * The edge of the set square that catches a stroke starting at ([x], [y]): up to 3 mm outside
     * it or 1.5 mm inside it on the screen.
     *
     * @param pose `[x, y, degrees]`: position of the zero mark (the middle of the long edge) and
     *   clockwise rotation; at 0 degrees the long edge is horizontal with the tip above it. The
     *   size is fixed ([SET_SQUARE_LENGTH]).
     * @param glassMmPerPt millimetres on the screen per pt of the page at the current zoom
     * @param strokeWidth width of the stroke in pt
     * @param outGuide receives five floats for [strokeSetGuide]: the edge, moved outwards by half
     *   a stroke width, from corner to corner, and 0 (the stroke keeps its width); NaN when no
     *   edge catches the pen
     * @return the edge (`SET_SQUARE_*_EDGE`) or [SET_SQUARE_NO_EDGE]
     */
    @JvmStatic external fun setSquareCatch(
        pose: FloatArray,
        x: Float,
        y: Float,
        glassMmPerPt: Float,
        strokeWidth: Float,
        outGuide: FloatArray,
    ): Int

    /**
     * Where the set square catches while it is moved: within 1.5 degrees at every multiple of 15
     * degrees and where one of its edges is parallel or perpendicular to the last straight line
     * on the page (a line, an arrow or a stroke drawn along an edge), and with an edge that is
     * horizontal or vertical on a printed line within 1.2 mm of the page. Changes nothing.
     *
     * @param pose where the fingers put it, see [setSquareCatch]; always the raw pose, not the
     *   one that is shown
     * @param pivotX the point (page pt) that stays where it is when the angle is corrected: the
     *   middle between the fingers
     * @param grid the printed grid `[x0, y0, dx, dy, left, top, right, bottom]` as in [strokeSnapShape]; null without one
     * @param settle true when the fingers have left: an angle that caught nothing settles on
     *   the nearest whole degree
     * @param out receives the pose to show, degrees in `[0, 360)`. On entry it holds what the
     *   previous call of the same gesture returned, because what has caught lets go a little
     *   later than it catches; zeros or NaN when nothing is shown yet. So keep one array per
     *   gesture, and not the one of [pose].
     * @return bit set of `SET_SQUARE_SNAP_*`, 0 when nothing was caught
     */
    @JvmStatic external fun setSquareSnap(
        page: Long,
        pose: FloatArray,
        pivotX: Float,
        pivotY: Float,
        grid: FloatArray?,
        settle: Boolean,
        out: FloatArray,
    ): Int

    // ---------------------------------------------------------------------------------------
    // Graphs of functions
    // ---------------------------------------------------------------------------------------

    // The letters a b c d k m n p q r s t stand for numbers in every term, as in `a*x^(2)+b`. All functions
    // here that take a term take their values in front of it, `a=1.5|b=-2|a*x^(2)+b`: each a letter, `=`,
    // a number with a decimal point as Kotlin writes it (`5.0E-4` too) and a `|`, without spaces and in any
    // order. A letter without a value counts 1, one that is not in the term does no harm. Only in the text
    // of a plot (plotPreview, plotCommit, plotReplace) the values have lines of their own, `let a 1.5`.

    /**
     * Checks a term in x as it is typed (`0,5x^2 - 3x + 1`, `2sin(x)`, `|x|`, `√x`, `e^(-x²)`,
     * `f(x) = 1/(x-2)`). Comma and point are decimal signs, signs of multiplication may be left
     * out, function names are German or English; the grammar is at `bn-core/src/plot/parse.rs`.
     * Without brackets a function reaches as far as things stand together: `sin 2(x+1)` is
     * `sin(2(x+1))`, `sin x (x+1)` is `sin(x)·(x+1)`, and in `sin 2 (x+1)` the bracket is
     * [PLOT_UNEXPECTED], because it could mean either.
     * @return [PLOT_OK], or `code or (position shl 8)` with one of the other `PLOT_*` codes in the
     *   low 8 bits and the index of the character it is about (the length of the term when
     *   something is missing at the end). It is counted from the first character behind the values of
     *   letters. Never throws for a term, whatever it contains. A term that is fine may still have no
     *   value anywhere (`ln(-1)`): its graph is empty.
     */
    @JvmStatic external fun plotCheck(expr: String): Int

    /**
     * The letters of a term that stand for numbers, in the order of their first appearance: `ab` for
     * `a*x^(2)+b`, also with values in front of it, and empty for one that cannot be read or has none.
     * Names of functions and constants go first: there is no letter in `tan(x)`, and `a` in `a tan(x)`.
     * Microseconds, changes nothing, never throws for a term.
     */
    @JvmStatic external fun plotLetters(term: String): String

    /**
     * The tangent to the graph of [term] at the place [x0], as slope and intercept of
     * `t(x) = out[0] * x + out[1]`. The numbers are not rounded: a slope of 2 is 2.0, that of
     * `sin(x)` at 1 is 0.5403023058681398. Microseconds, so it can be asked while a point is
     * dragged along the curve. Changes nothing, never throws for a term.
     *
     * @param out receives two doubles, both NaN when there is no tangent
     * @return false when there is none: the function has no value there, it has a corner or stands
     *   upright, the term cannot be read, or [x0] is not finite
     */
    @JvmStatic external fun plotTangent(term: String, x0: Double, out: DoubleArray): Boolean

    /**
     * The derivative of [term] as a term, simplified the way it is written in a maths book: `2x` for
     * `x^(2)-3`, `-x*e^(-x)` for `(x+1)*e^(-x)`. Microseconds, changes nothing, never throws for a term.
     *
     * The text can be given to all functions that take a term, and it always uses the same few signs,
     * so that a formula can be built from it: digits with a decimal comma, `x`, `e`, `π`, `+`, `-`,
     * `*`, `/`, `(`, `)`, `sqrt(…)`, `abs(…)` and the names of functions with their brackets (`sin(…)`).
     * Letters stay what they are and lose their values: `2ax` for `a=1.5|a*x^(2)+b`. So the text needs the
     * same values in front to be drawn, and is the same whatever they are, also where it has no value
     * itself (`a^(2)*x/abs(ax)` for `a=0|abs(a*x)`): it can be asked for once and stands while a slider is
     * pulled.
     * Exponents stand in brackets (`x^(2)`, `e^(-x)`), behind a function they belong to its value
     * (`cos(x)^(2)`). Signs of multiplication are left out behind a number and before a bracket
     * where a book does so.
     *
     * @return null when the derivative would be longer than 24 signs as it is seen (exponents without
     *   `^` and their brackets, `sqrt` as one sign), when it holds a number that cannot be written
     *   exactly, or when [term] cannot be read. A line `derivative …` of a plot draws it all the same.
     */
    @JvmStatic external fun plotDerivative(term: String): String?

    /**
     * Which heights the graph of [term] reaches between the places [from] and [to], measured at 512
     * evenly spaced places. Some microseconds, changes nothing, never throws for a term.
     *
     * @param out receives four doubles: smallest and largest value, and the values that 5 % and 95 %
     *   of all values stay below, which a pole does not disturb. All NaN without values.
     * @return false when the function has no value at any of the places, when the range is empty or
     *   not finite, or when the term cannot be read
     */
    @JvmStatic external fun plotReach(term: String, from: Double, to: Double, out: DoubleArray): Boolean

    /**
     * Whether [term] has a value for every x, as far as one can tell from how it is written: x is in
     * no root, logarithm, tangent, arcsine, arccosine and divisor, not below a negative or broken
     * exponent, and in an exponent only over a positive number. The graphs of two such terms can be
     * mixed, `(1-t)*(old)+t*(new)`, without a gap or a pole on the way. A letter counts with the value it
     * has. Microseconds, changes nothing; false for a term that cannot be read.
     */
    @JvmStatic external fun plotIsEverywhere(term: String): Boolean

    /**
     * Outlines of a coordinate system with its graphs, in the layout of [exportOutlines], exactly
     * as [plotCommit] would add them: axes, ticks, numbers, names of the axes, graphs, names of the
     * graphs. Numbers give way to the graphs, so while a graph changes from frame to frame draw the
     * axes once, with a line `avoid` for the graph as it will be, and every frame the graph alone,
     * without the line `axes`. About a millisecond for usual functions. The number of
     * evaluations per graph has a fixed limit, so even the wildest one comes to an end, but with a
     * term of the greatest length that can take some tenths of a second: call it off the main
     * thread.
     *
     * Letters have lines `let` with their values, and lines `slider` draw a number line with a filled knob
     * at the value and `a = 1,5` above it. While one is pulled, draw what does not change once, and every
     * frame what the letter moves: the graphs with it, and its slider without its knob and name
     * (`without a ring`, `without a name`) when they are shown larger than their ink. A value between two
     * tenths of a tick is written as the nearer one.
     *
     * @param spec position, units, terms, colours and widths as text, one line per item; the format
     *   is described at `bn-core/src/plot/mod.rs`. Throws when it cannot be read (check terms with
     *   [plotCheck] first, they must not contain a line break), when the axes would be longer than
     *   10,000 pt, or when a unit of drawn axes has more than four decimals and is no multiple of
     *   π/12, nor at most twelve times π/5, π/7, π/8, π/9, π/10 or π/11. One with axes in which no
     *   graph has a value is fine: it shows the axes and the sliders.
     */
    @JvmStatic external fun plotPreview(spec: String): ByteArray

    /**
     * Adds what [plotPreview] shows as ordinary strokes in one undo step. Nothing is selected
     * afterwards, so that the next stroke writes beside the graph. Returns the number of elements
     * added, 0 on a read-only page and when there is nothing to draw; then nothing changes, the
     * selection included.
     *
     * A plot with axes remembers what it shows in the times of its points, which nothing else reads
     * for lines of even width: [plotAt] finds it again. Its text may have 504 bytes, enough for three
     * functions of 100 signs; a plot that needs more is drawn all the same and remembers nothing. Sliders
     * need 25 bytes each or a little more. Before a plot forgets everything it rounds places of sliders
     * and crosses and then leaves out what the line `keep` says.
     *
     * Throws also when a letter has a value that cannot stay as it is: with more than four decimals, or
     * beside the line of its slider. [plotPreview] takes them.
     */
    @JvmStatic external fun plotCommit(page: Long, spec: String, timeMs: Long, outDirty: FloatArray): Int

    /**
     * Recognises a coordinate system drawn by [plotCommit] in the selection by its axes, ticks and
     * numbers, also after it was moved, stretched or stored. Other ink in the selection does not
     * matter. A turned one, two at once, and axes or all ticks rubbed out count as none.
     *
     * @param out receives eleven floats: origin `x, y`; distance of two ticks on the x and the y axis
     *   (pt); units per tick on the x and the y axis, NaN where the numbers cannot be read: fewer
     *   than two are left, or one of them was changed (ask, never guess); area of the axes
     *   `left, top, right, bottom`; number of functions drawn in them, so that the next one can
     *   be called f, g or h (0, 1, 2; more when all letters are taken). All NaN without axes. The
     *   first ten are the values for the lines `origin`, `ticks`, `units` and `area` of a plot
     *   without `axes`.
     * @return true when axes were found
     */
    @JvmStatic external fun plotReadAxes(page: Long, out: FloatArray): Boolean

    /**
     * All that is worth knowing about the curve of [term] between [from] and [to]: high and low points,
     * points of inflection, zeros, crossings with other curves, the point on the y axis; holes; and
     * stretches where these follow each other so closely that no finger could tell them apart.
     *
     * What it names is true: every value is worked out together with the most it can be off, and a place
     * counts only when that leaves no doubt. Poles, jumps and holes are no zeros, equal functions that
     * are written differently have no crossings, flat stretches have no extremes. A place that is
     * narrower than a dot of the screen can be missed. About a millisecond, 20 for the wildest terms:
     * ask off the main thread, once per term and range. Changes nothing, never throws for a term.
     *
     * @param others the other functions, one per line, 16 at most; may be empty. One that cannot be
     *   read counts as a line, but has no crossings.
     * @param steps how many dots of the screen the axis is long; taken as 256 to 4096
     * @param dx decimals of a rounded x, [dy] of a rounded y, 4 at most
     * @param pi whether x may be written with π, because the unit of its axis is
     * @return three counts: places `n`, holes `h`, stretches `d`; then `n` times eleven numbers, sorted
     *   by x: `x, y`, what it is (`PLOT_HIGH` and so on as bits), and how x and y are written, four
     *   numbers each: the value shown, its decimals, twelfths of π (0 when it is written without), 1
     *   when it is rounded and wants an ≈; then `h` times `x, y`; then `d` times `from, to`.
     *   `[0, 0, 0]` when the term cannot be read or the range is empty.
     */
    @JvmStatic external fun plotPlaces(term: String, others: String, from: Double, to: Double, steps: Int, dx: Int, dy: Int, pi: Boolean): DoubleArray

    /**
     * How the point of the curve of [term] at [x] is written while a finger runs along it. Both numbers
     * belong together: y is the value at the x that is shown, and x gets more decimals (four at most)
     * until the function has a value there and the point is seen where the numbers say. Microseconds.
     *
     * @param dx decimals of x, [dy] of y, 4 at most
     * @param dpPerY how high one unit of y is on the screen
     * @param out receives eight doubles, for x and then for y: the value shown, its decimals, twelfths
     *   of π (always 0 here), 1 when it wants an ≈. That is only so where y reads as 0 with four
     *   decimals and is not 0; that all others are rounded goes without saying while they run. All NaN
     *   when there is no such pair.
     * @return false when there is none: keep what is shown
     */
    @JvmStatic external fun plotRunning(term: String, x: Double, dx: Int, dy: Int, dpPerY: Double, out: DoubleArray): Boolean

    /**
     * The place of the curve of [term] that is nearest to a finger. Coming down, the whole curve is looked
     * at; moving, only what the finger can have reached, so the place never jumps to another branch and
     * the point waits at a gap. Half a millisecond at most for usual functions. What a finger needs is
     * kept between two calls with the same term, so ask with the same text while it is down.
     *
     * @param view left, right, low and high end of the axes in units, then how long a unit of x and one of
     *   y is on the screen in dp
     * @param px place of the finger in units, [py] as well
     * @param last the x this function returned before, NaN when the finger comes down
     * @param way how far the finger has moved since then, in dp
     * @param out receives three doubles: `x, y` and how far the finger is from there, in dp. All NaN when
     *   there is no such place.
     * @return false when the curve is nowhere on the axes, the term cannot be read, or [last] is a place
     *   without a value
     */
    @JvmStatic external fun plotNearest(term: String, view: DoubleArray, px: Double, py: Double, last: Double, way: Double, out: DoubleArray): Boolean

    /**
     * Units and ends of the axes that show everything worth seeing of some functions, with as many ticks
     * as they have now. What shows it already stays, so asking again changes nothing. Up to 40 ms: call
     * it off the main thread.
     *
     * @param terms the functions, one per line; those that cannot be read are left out
     * @param axes six doubles: first and last tick of the x axis (whole numbers, `-5` and `5`) and what one
     *   of them stands for, then the same of the y axis. Throws when these are no axes that hold 0.
     * @param out receives the new ones in the same order, all NaN when there are none
     * @return false when no function has a value between -200 and 200
     */
    @JvmStatic external fun plotFit(terms: String, axes: DoubleArray, out: DoubleArray): Boolean

    /**
     * What the plot at a place of the page shows, as the description from which [plotPreview] draws it as
     * it is: where it has been moved to, how far it has been stretched, in the colours its ink has now. The
     * ink itself is asked, so it does not matter whether it was copied, stored or drawn by another
     * device. Selects and changes nothing; a few milliseconds on a page with 5,000 strokes.
     *
     * What has been rubbed out is in it as well: `gap` behind a graph, `without` for a number, a tick or
     * a name. A function or cross of which nothing is left is not in it. Without its lines `gap` a graph is
     * whole. When the plot was stretched there is a line `stretch`: hand it back as it is, together with
     * `origin`, `ticks` and `area`.
     *
     * Letters have their values in lines `let`, and each line `slider` says where the slider is now. When all
     * of it has been rubbed out there is still such a line, with its old place, and `without a slider`; when its
     * knob is cut or gone there is `without a ring`. Leave these lines out and the slider is whole again.
     * The line `keep` comes back letter by letter.
     *
     * @param x place in page units; NaN asks for the plot whose two axes are selected instead
     * @param reach how far the place may be from a graph or a cross or, when the plot has neither, from an
     *   axis, in pt. A slider answers only on its whole knob and in the box of its name and value, whatever
     *   [reach] is: ask with the middle of the knob or box from [plotKnobs]
     * @param out receives eleven floats as [plotReadAxes] does, the units always known; all NaN without a
     *   plot
     * @return null when there is no plot, when it is turned, one of its axes is cut or gone, one of its
     *   graphs has been moved away from them, when so much is rubbed out that its text cannot be read
     *   (a third may be), when two plots are selected, and for plots from before this version
     */
    @JvmStatic external fun plotAt(page: Long, x: Float, y: Float, reach: Float, out: FloatArray): String?

    /**
     * The sliders on a page that can be pulled or whose value can be tapped, from the lowest to the highest,
     * eleven numbers for each. Only those whose plot is on the page as well: any other one is ordinary ink,
     * and so is what an older version would show as such, a turned one, and one whose knob has been
     * moved away from its line. [plotAt] and [plotLift] find the plot of each of them at its knob or box.
     *
     * Of several copies on one page a slider and a graph belong together that lie to each other as they were
     * drawn or as others do, or that were put on the page together. A copy of a slider without a graph of its
     * own is ordinary ink.
     *
     * Kept until a stroke changes: ask as often as you like, the first time after a change off the main
     * thread (less than a millisecond on a page with 5,000 strokes and a few graphs, some more on one with
     * dozens of them; next to nothing on one without sliders). Selects and changes nothing.
     *
     * | Number | |
     * |---|---|
     * | 0 | the letter as its character code |
     * | 1 | its value |
     * | 2, 3, 4 | middle of the knob and its radius to the edge (5 unless the slider was stretched), pt |
     * | 5 | how far the knob goes for 1 more, pt |
     * | 6 to 9 | left, top, right, bottom of name and value, NaN when they are rubbed out |
     * | 10 | 1 when the knob is whole and can be pulled, else 0: then only the box can be tapped |
     */
    @JvmStatic external fun plotKnobs(page: Long): FloatArray

    /**
     * Opens the plot that [plotAt] finds: tiles drawn with [RENDER_SKIP_LIFTED] leave its strokes out until
     * [plotDrop] or [plotReplace]. The page is unchanged, also on disk, in exports and small pictures.
     * One plot of a page is open at a time, another one takes its place. Right after each of the three
     * [pageBoxesRevision] is the number of the first state in which that is so: it says which tiles
     * still have the ink.
     *
     * @param outDirty where tiles with that flag have to be drawn again; NaN when they stay as they are
     * @return false when there is no plot or the page is read-only; then what was open stays open
     */
    @JvmStatic external fun plotLift(page: Long, x: Float, y: Float, reach: Float, outDirty: FloatArray): Boolean

    /** Closes the open plot of [plotLift] without a change. Returns false when none was open. */
    @JvmStatic external fun plotDrop(page: Long, outDirty: FloatArray): Boolean

    /**
     * Closes the open plot of [plotLift] and makes it what [spec] says, in one undo step. Part by part (axis,
     * tick, number, graph, cross, name) the drawing it was is compared with the one it shall be: what is
     * the same within 0.02 pt keeps its strokes, with everything that has been rubbed out of them, and gets
     * a new colour if it has one. Everything else is drawn anew in the place of the old strokes, without
     * what `gap` and `without` leave out; so when a term, the units or the area have changed, leave out
     * these lines where the thing shall be whole again. What was written on the plot stays on top of it.
     * Nothing is selected afterwards.
     *
     * With another value of a letter that is one step as well: the graphs with it, the knob and the number
     * are drawn anew, everything else keeps its ink. A gap in a graph with letters goes on to the end of
     * the axis where it reaches the end of the graph and is a third of it or begins at the y axis, a cross
     * or a special place: then all on that side was to go.
     *
     * When the plot is not to be found any more, because an undo or an eraser was faster, the strokes that
     * were open go and it is drawn whole. Only one with letters stays away when nothing at all is left of
     * it: then this returns 0 and there is no undo step.
     *
     * @param spec the description from [plotAt] with the changes; it needs the line `axes`. When it cannot
     *   be read, when a value cannot stay as it is (see [plotCommit]), or when no plot is open, this
     *   throws, and what was open stays open.
     * @param outDirty where the page has to be drawn again, also when nothing has changed: the strokes are
     *   no longer left out
     * @return the number of strokes of the plot, or 0 when nothing is different (terms written differently
     *   are the same function, and another line `keep` alone is no difference): then there is no undo
     *   step, and what can be done again stays
     */
    @JvmStatic external fun plotReplace(page: Long, spec: String, timeMs: Long, outDirty: FloatArray): Int
}
