package de.finnbusse.betternotes.core.engine

/**
 * JNI surface of the Rust PDF toolkit (`engine/crates/bn-pdf`), part of the same native library
 * as [NativeEngine]. All functions are blocking and thread-safe; call them off the main thread.
 * Failures throw `IllegalStateException` unless noted.
 *
 * Coordinates handed to the app are in *display space*: pt, origin at the top-left of the page
 * as shown by a viewer (crop box and `/Rotate` already applied) – the same space `PdfRenderer`
 * renders and the editor annotates.
 */
object NativePdf {
    init {
        NativeEngine.ensureLoaded()
    }

    /**
     * Describes a PDF file as JSON:
     * `{"pageCount":3,"encrypted":false,"title":"…","pages":[{"w":595.0,"h":842.0}],`
     * `"outline":[{"title":"Chapter 1","page":0,"level":0}]}`.
     * Page sizes are display sizes in pt.
     */
    @JvmStatic external fun inspect(path: String): String

    /**
     * Link annotations of one page as JSON:
     * `[{"l":72.0,"t":90.5,"r":200.0,"b":104.0,"uri":"https://…"},{"l":…,"page":4}]`.
     * `uri` links open externally, `page` links jump to a zero based page of the same file.
     */
    @JvmStatic external fun pageLinks(path: String, pageIndex: Int): String

    /**
     * Best-effort plain text of pages `[from, to)` as a JSON array of strings (one per page,
     * empty string when a page has no extractable text). Never throws for malformed content.
     */
    @JvmStatic external fun extractText(path: String, from: Int, to: Int): String

    /**
     * Printed lines of text of each of the [pages] as JSON, a list per page, in the order asked
     * for; the lines from top to bottom and columns apart:
     * `[[{"l":72.0,"t":90.5,"r":290.0,"b":102.0,"w":[72.0,101.3,104.1,150.8]}]]`.
     * `l, t, r, b` is the box of the line in display space: from the tops of the tall letters to
     * the ends of the descenders, without raised or lowered small print. `w` holds the left and
     * right end of each of its words from left to right; the first is `l`, the last is `r`.
     *
     * A line ends where the next column or table cell begins; list markers stay with their text,
     * numbers in the margin do not. Exponents, indices and the like belong to the line they are
     * at. Rows of dots or strokes, which are there to be written on, are left out. The invisible
     * text of scans with text recognition counts as printed. Print that does not run from left to
     * right on the page as shown (more than 2 degrees off) is left out, as is everything after the
     * first 5000 words of a page. A line that climbs or falls less has the box of its middle.
     *
     * A page has the list `[]` when it has no text, does not exist or is malformed; only a file
     * that cannot be read (missing, no PDF, password) throws. Every call reads the whole file, so
     * ask for all pages that are needed at once, off the main thread, and keep the result.
     */
    @JvmStatic external fun textRows(path: String, pages: IntArray): String

    /**
     * Builds the exported PDF.
     *
     * `planJson`:
     * ```
     * {
     *   "output": "/abs/out.pdf",
     *   "overlay": "/abs/overlay.pdf",   // written by android.graphics.pdf.PdfDocument, one page per output page
     *   "title": "My notebook",
     *   "pages": [
     *     {"source": "/abs/original.pdf", "sourcePage": 3},  // original page + overlay page drawn on top
     *     {"source": null}                                    // overlay page used as-is
     *   ],
     *   "links": [{"page": 0, "rect": [l, t, r, b], "uri": "https://…"}]  // extra links, display space
     * }
     * ```
     * Original pages keep their content, links and text; the matching overlay page is placed on
     * top as a form XObject mapped onto the page's display space.
     *
     * @return an empty string on success, otherwise a human readable error (nothing is thrown so
     *   the caller can fall back to a rasterised export).
     */
    @JvmStatic external fun compose(planJson: String): String
}
