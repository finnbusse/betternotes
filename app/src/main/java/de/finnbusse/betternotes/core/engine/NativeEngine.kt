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
 * - **Colours**: ARGB ints (`0xAARRGGBB`), not premultiplied.
 * - **Matrices**: `FloatArray(6)` = `[a, b, c, d, tx, ty]` with `x' = a*x + c*y + tx`,
 *   `y' = b*x + d*y + ty` (same layout as `android.graphics.Matrix` values `[a c tx; b d ty]`).
 * - **Dirty rects**: every mutating call takes `outDirty: FloatArray(4)` and writes the page
 *   area `[left, top, right, bottom]` whose rendering changed. When nothing changed the array is
 *   filled with NaN and the call returns false/0.
 * - **Threads**: every function may be called from any thread. Mutations of one page are
 *   serialised internally. [renderTile]/[renderSelection]/[exportOutlines] work on immutable
 *   snapshots and never wait for a mutation; many tiles may render concurrently.
 * - **Errors**: programming errors (bad handle, short array) and I/O failures throw
 *   `IllegalStateException` with a message; a Rust panic is converted into the same exception.
 * - **Undo**: each mutating call (or session) creates exactly one undo step of its page unless
 *   noted. Selection is not part of the undo history and is cleared by [undo]/[redo].
 * - **Time**: `timeMs` are wall clock epoch milliseconds (`System.currentTimeMillis()`); they are
 *   stored per element and drive audio-synchronised replay.
 */
object NativeEngine {
    /** Must equal the value returned by [abiVersion]. */
    const val ABI = 1

    // Brushes (strokeBegin)
    const val BRUSH_FOUNTAIN = 0
    const val BRUSH_BALLPOINT = 1
    const val BRUSH_FELT = 2
    const val BRUSH_HIGHLIGHTER = 3

    /** Uniform-width geometric stroke used for recognised shapes and the shape tool. */
    const val BRUSH_SHAPE = 4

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

    init {
        // Unit tests on the build host load the host build of the engine by absolute path.
        val hostLib = System.getProperty("bn.engine.lib")
        if (hostLib != null) System.load(hostLib) else System.loadLibrary("betternotes_engine")
    }

    /** Forces the native library to be loaded (used by [NativePdf]). */
    @JvmStatic fun ensureLoaded() = Unit

    @JvmStatic external fun abiVersion(): Int

    // ---------------------------------------------------------------------------------------
    // Pages
    // ---------------------------------------------------------------------------------------

    /**
     * Opens the page stored at [path], creating an empty page when the file does not exist.
     * Opening the same path twice returns the same handle and increments a reference count.
     */
    @JvmStatic external fun pageOpen(path: String): Long

    /** Releases one reference; the page is dropped from memory at zero. Does NOT save. */
    @JvmStatic external fun pageClose(page: Long)

    /** Writes the page atomically (temp file + rename) when it is dirty. Returns true if a file was written. */
    @JvmStatic external fun pageSave(page: Long): Boolean

    @JvmStatic external fun pageIsDirty(page: Long): Boolean

    /** Monotonic counter, incremented by every content change (including undo/redo). */
    @JvmStatic external fun pageRevision(page: Long): Long

    /** Number of elements matching [kindMask]. */
    @JvmStatic external fun pageElementCount(page: Long, kindMask: Int): Int

    /** Bounding box of all content; false when the page is empty. */
    @JvmStatic external fun pageContentBounds(page: Long, out: FloatArray): Boolean

    // ---------------------------------------------------------------------------------------
    // Stroke input (wet ink)
    // ---------------------------------------------------------------------------------------

    /**
     * Starts a stroke.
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

    /** Finishes the stroke and adds it to the page. Returns the new element id, or 0 when nothing was added. */
    @JvmStatic external fun strokeEnd(stroke: Long, outDirty: FloatArray): Long

    /** Discards the stroke (palm rejection, gesture takeover). */
    @JvmStatic external fun strokeCancel(stroke: Long)

    // ---------------------------------------------------------------------------------------
    // Eraser
    // ---------------------------------------------------------------------------------------

    /**
     * Starts an erase gesture (one undo step).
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
     * or 0 when no stroke is selected or the selected strokes differ in colour.
     */
    @JvmStatic external fun selectionStrokeStyle(page: Long, out: FloatArray): Int

    /** Applies an affine transform to the selected elements (stroke widths scale with the mean scale). */
    @JvmStatic external fun selectionTransform(page: Long, matrix: FloatArray, outDirty: FloatArray): Boolean

    /** Recolours selected strokes (highlighters keep their layer). */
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

    /** Top-most element of [kindMask] at the point, or 0. Strokes are hit within their width + [tolerance]. */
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
     * Vector outlines of every stroke of [layer] in z-order for PDF export and crisp printing.
     * Little endian: `u32 strokeCount`, then per stroke `u32 argb, u32 contourCount`, per contour
     * `u32 n` followed by `n * (f32 x, f32 y)`. Fill with the non-zero winding rule.
     */
    @JvmStatic external fun exportOutlines(page: Long, layer: Int): ByteArray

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
     * first stroke of the line. Shapes and highlighters are skipped.
     */
    @JvmStatic external fun handwritingLines(page: Long, selectionOnly: Boolean): ByteArray
}
