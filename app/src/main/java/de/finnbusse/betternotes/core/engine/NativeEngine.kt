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
 *   ([RENDER_PAPER]).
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
 * - **Undo**: each mutating call (or session) creates exactly one undo step of its page unless
 *   noted. Selection is not part of the undo history and is cleared by [undo]/[redo].
 * - **Time**: `timeMs` are wall clock epoch milliseconds (`System.currentTimeMillis()`); they are
 *   stored per element and drive audio-synchronised replay.
 */
object NativeEngine {
    /** Must equal the value returned by [abiVersion]. */
    const val ABI = 5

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
     * same ink is drawn in its stored colour again.
     */
    const val RENDER_PAPER = 2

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

    /** Bit for [strokeSnapShape]'s `allowedMask`: `1 shl SHAPE_*`. */
    const val SHAPE_MASK_ALL = 0x7E

    // What a corner has caught (shapeSnap, bit mask)
    /** The line runs at a multiple of 15 degrees to the page. */
    const val CORNER_ANGLE = 1

    /** The shape has a right angle at the corner. */
    const val CORNER_RIGHT_ANGLE = 2

    /** The two sides at the corner have the same length. */
    const val CORNER_EQUAL_SIDES = 4

    /** The corner lies on a point of the printed grid. */
    const val CORNER_GRID = 8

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

    // Making room (spreadPlan)
    /** Number of values before the ends of the lines in the result of [spreadPlan]. */
    const val SPREAD_HEADER = 6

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

    /** Releases one reference; the page is dropped from memory at zero. Does NOT save. */
    @JvmStatic external fun pageClose(page: Long)

    /**
     * Writes the page when it is dirty and returns true if a file was written. The new content
     * goes to a temporary file that is synced; the current page file is kept as
     * `<page>.bnp.prev`; then the temporary file is renamed over the page file. The page file is
     * therefore always the complete old or the complete new content. Throws when writing fails
     * (storage full): the page stays dirty and nothing on disk has changed. A read-only page is
     * never written (returns false).
     */
    @JvmStatic external fun pageSave(page: Long): Boolean

    @JvmStatic external fun pageIsDirty(page: Long): Boolean

    /** What [pageOpen] found on disk: one of the `HEALTH_*` constants. */
    @JvmStatic external fun pageHealth(page: Long): Int

    /**
     * The user gives up on a [HEALTH_DAMAGED] page: its unreadable files are renamed to
     * `…damaged-<unix ms>` (kept, never deleted) and the page becomes an empty writable page
     * ([HEALTH_OK]). Returns false, changing nothing, for a page in any other state.
     */
    @JvmStatic external fun pageResetDamaged(page: Long): Boolean

    /**
     * Classifies the file at [path] without opening a page: one of the `FILE_*` constants.
     * With [full] the whole file is read and verified (checksum, unpacked size); without, only
     * the 20 byte header is read and compared with the file size, which finds truncated, empty
     * and foreign files. Never throws for a file problem.
     */
    @JvmStatic external fun pageFileCheck(path: String, full: Boolean): Int

    /** Monotonic counter, incremented by every content change (including undo/redo). */
    @JvmStatic external fun pageRevision(page: Long): Long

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
     * To move elements, save [target] before removing them from [source], and only remove them
     * when as many ids came back as were asked for: a read-only [target] ([pageHealth]) takes
     * nothing.
     *
     * @param ids the elements in any order; unknown and repeated ids are skipped
     * @param outDirty dirty area of [target]
     * @return the ids of the copies in z-order (bottom first); empty when nothing was copied, and
     *   then there is no undo step. Throws, changing nothing, when [matrix] is not finite, not
     *   invertible or moves an element out of the range of numbers. Ink cannot be stored farther
     *   out than 4,194,304 pt; what the matrix moves beyond ends up at that limit.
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
     * Feeds input samples and returns the geometry delta of the wet stroke.
     *
     * @param points `n * 5` floats: `x, y, pressure (0..1), tilt (rad, 0 = perpendicular), dtMs`
     *   where `dtMs` is the time since [strokeBegin]. Use pressure 0.5 for devices without pressure.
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
     * Tries to recognise the stroke drawn so far as a geometric shape (called when the pen is
     * held still, or on pen-up by the shape tool). On success the session switches to shape
     * mode: the next [strokeAdd] returns `reset = 1` with the clean shape, and further samples
     * adjust the shape (a line's end point follows the pen with 15° snapping; other shapes scale
     * and rotate around their centre).
     * @param allowedMask bit set of `1 shl SHAPE_*`
     * @return the recognised `SHAPE_*` or [SHAPE_NONE]
     */
    @JvmStatic external fun strokeSnapShape(stroke: Long, allowedMask: Int): Int

    /**
     * Forces shape mode with a fixed shape spanned from the first sample to the latest sample
     * (drag-to-create of the shape tool).
     */
    @JvmStatic external fun strokeSetShape(stroke: Long, shape: Int)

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
     *   which then is what the hand drew. The same guide again changes nothing. Throws for
     *   values that are not finite, and the stroke stays as it was.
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

    /** Finishes the stroke and adds it to the page. Returns the new element id, or 0 when nothing was added. */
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
     * Decides whether the finished stroke [strokeId] is a scratch over older ink and, if so,
     * removes it together with the pen strokes it scratches out. Call it right after
     * [strokeEnd], and not for strokes that were tied to a straight edge ([strokeSetGuide]). The
     * removal is an undo step of its own: the first [undo] brings back the ink and the scratch,
     * the second one takes the scratch away.
     *
     * A scratch is drawn freehand with [BRUSH_FOUNTAIN], [BRUSH_BALLPOINT] or [BRUSH_FELT]; for
     * other strokes the answer is 0. It goes back and forth at least five times in runs of 4 mm
     * or more that lie close together, takes at most 2.5 s and is faster than 80 mm/s on
     * average, and it crosses writing over most of its width. Over a single letter that takes a
     * quick hand and runs well beyond the letter; words are found far more often. Up and down it
     * has to be clearly taller than the small letters, with runs closer than a fifth of their
     * length, because "www" looks the same. Out go the strokes that began 600 ms or more before
     * the scratch and lie in the scratched area with half of their length, and the dots above
     * them. Hatching, shading and filling a contour are meant to stay ink, as is everything in
     * doubt.
     * Highlighters, images and text are never removed; erased strokes leave the selection.
     *
     * @param glassMmPerPt millimetres on the screen per pt of the page at the zoom the stroke was
     *   drawn at; the gesture is measured as the hand made it. Not finite or not positive: 0
     * @param outDirty receives the area of the removed strokes, the scratch included; NaN when
     *   nothing was removed
     * @return the number of strokes scratched out, not counting the scratch; 0 when the stroke is
     *   no scratch or does not exist, and then nothing has changed
     */
    @JvmStatic external fun scratchErase(page: Long, strokeId: Long, glassMmPerPt: Float, outDirty: FloatArray): Int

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
     *   right]`:
     *   - `split`: the height of the gap, where a mark can be drawn; NaN on an empty page
     *   - `aboveBottom`, `belowTop`: the content below can move up by `belowTop - aboveBottom`
     *     until it touches what stays (zero or less when it touches already). `belowTop` is its
     *     upper end, NaN when nothing lies below; `aboveBottom` is NaN when nothing is in its way
     *   - `lineCount`: the number of lines of handwriting below; a formula counts as one
     *   - `left`, `right`: the edges of the pressed column, NaN where nothing stands beside it
     *
     *   If the array is longer, `out[SPREAD_HEADER + i]` is the lower end of the line or object
     *   the i-th returned id belongs to, as far as there is room; elements that belong together
     *   have the same value. `SPREAD_HEADER + pageElementCount(page, KIND_ALL)` is always enough.
     * @return the ids below the gap in z-order; empty when nothing lies there
     */
    @JvmStatic external fun spreadPlan(page: Long, x: Float, y: Float, out: FloatArray): LongArray

    /**
     * Moves the elements [moveIds] by [dy] pt (negative = up) and removes the elements
     * [removeIds], which were copied to another page before ([pageCopyElements]), in one undo
     * step. Ids, z-order, creation times and the selection stay. Unknown ids are skipped; an id
     * in both lists is removed.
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
    // Corners of shapes
    // ---------------------------------------------------------------------------------------

    /**
     * The corners of a finished shape as `x, y` pairs: the two ends of a line or an arrow (the
     * arrow head points to the second one), the corners of a triangle or polygon in order.
     * Null for everything else: rectangles, ellipses, freehand strokes, cut shapes, boxes and
     * unknown ids.
     */
    @JvmStatic external fun shapePoints(page: Long, id: Long): FloatArray?

    /**
     * Where a corner catches while it is dragged: lines and arrows at multiples of 15 degrees,
     * triangles and polygons at a right angle and at equal sides (each within 3 degrees), and
     * all of them at grid points within 1.5 mm of the page. Changes nothing.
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
     * @param grid the printed grid `[x0, y0, dx, dy]` as in [shapeSnap]; null without one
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

    /**
     * Checks a term in x as it is typed (`0,5x^2 - 3x + 1`, `2sin(x)`, `|x|`, `√x`, `e^(-x²)`,
     * `f(x) = 1/(x-2)`). Comma and point are decimal signs, signs of multiplication may be left
     * out, function names are German or English; the grammar is at `bn-core/src/plot/parse.rs`.
     * @return [PLOT_OK], or `code or (position shl 8)` with one of the other `PLOT_*` codes in the
     *   low 8 bits and the index of the character it is about (the length of [expr] when
     *   something is missing at the end). Never throws for a term, whatever it contains. A term
     *   that is fine may still have no value anywhere (`ln(-1)`): its graph is empty.
     */
    @JvmStatic external fun plotCheck(expr: String): Int

    /**
     * Outlines of a coordinate system with its graphs, in the layout of [exportOutlines], exactly
     * as [plotCommit] would add them. About a millisecond for usual functions. The number of
     * evaluations per graph has a fixed limit, so even the wildest one comes to an end, but with a
     * term of the greatest length that can take some tenths of a second: call it off the main
     * thread.
     *
     * @param spec position, units, terms, colours and widths as text, one line per item; the format
     *   is described at `bn-core/src/plot/mod.rs`. Throws when it cannot be read (check terms with
     *   [plotCheck] first, they must not contain a line break), when the axes would be longer than
     *   10,000 pt, or when a unit of drawn axes has more than four decimals and is no multiple of
     *   π/12.
     */
    @JvmStatic external fun plotPreview(spec: String): ByteArray

    /**
     * Adds what [plotPreview] shows as ordinary strokes in one undo step. They become the
     * selection. Returns the number of elements added, 0 on a read-only page and when there is
     * nothing to draw; then nothing changes, the selection included.
     */
    @JvmStatic external fun plotCommit(page: Long, spec: String, timeMs: Long, outDirty: FloatArray): Int

    /**
     * Recognises a coordinate system drawn by [plotCommit] in the selection by its axes, ticks and
     * numbers, also after it was moved, stretched or stored. Other ink in the selection does not
     * matter. A turned one, two at once, and axes or all ticks rubbed out count as none.
     *
     * @param out receives ten floats: origin `x, y`; distance of two ticks on the x and the y axis
     *   (pt); units per tick on the x and the y axis, NaN where the numbers cannot be read: fewer
     *   than two are left, or one of them was changed (ask, never guess); area of the axes
     *   `left, top, right, bottom`. All NaN without axes. These are the values for the lines
     *   `origin`, `ticks`, `units` and `area` of a plot without `axes`.
     * @return true when axes were found
     */
    @JvmStatic external fun plotReadAxes(page: Long, out: FloatArray): Boolean
}
