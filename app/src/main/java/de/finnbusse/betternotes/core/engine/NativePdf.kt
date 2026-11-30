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
