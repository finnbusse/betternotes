package de.finnbusse.betternotes.feature.pdf

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import java.io.File

/** A hyperlink of a PDF page; [rect] is in pt, display space of the page (origin top-left). */
data class PdfLink(val rect: RectF, val uri: String?, val targetPage: Int?)

/** Rasterises PDF pages that serve as page backgrounds (backed by `android.graphics.pdf.PdfRenderer`). */
interface PdfPageSource {
    /**
     * Renders [region] (pt, display space) of the PDF page scaled to fill [dst] completely, on a
     * white background. Calls for the same file are serialised internally. Returns false when the
     * page could not be rendered.
     */
    suspend fun render(docId: String, asset: String, pageIndex: Int, region: RectF, dst: Bitmap): Boolean

    /** Links of the page (cached). */
    suspend fun links(docId: String, asset: String, pageIndex: Int): List<PdfLink>

    /**
     * The table of contents (bookmarks) of the PDF [asset] of [docId], with zero-based PDF page
     * indices; empty when the PDF has none or cannot be read. Cached per asset.
     */
    suspend fun outline(docId: String, asset: String): List<PdfOutlineItem> = emptyList()

    /** Closes renderers held for [docId] (document closed or deleted). */
    fun release(docId: String)
}

enum class ImportFailure { PASSWORD_PROTECTED, UNREADABLE, IO }

sealed interface ImportResult {
    data class Success(val docId: String, val pageCount: Int) : ImportResult
    data class Failed(val reason: ImportFailure) : ImportResult
}

interface PdfImporter {
    /** Copies the PDF into a new document of type PDF (one page per PDF page) and indexes its text. */
    suspend fun importAsDocument(uri: Uri, folderId: String?, onProgress: (Float) -> Unit = {}): ImportResult

    /** Inserts all pages of the PDF into an existing document starting at [position]. */
    suspend fun insertIntoDocument(docId: String, position: Int, uri: Uri, onProgress: (Float) -> Unit = {}): ImportResult
}

enum class ExportFormat { PDF, PNG }

data class ExportRequest(
    val docId: String,
    /** Pages to export in order; null = the whole document. */
    val pageIds: List<String>? = null,
    val format: ExportFormat = ExportFormat.PDF,
    /** Include paper tint and rulings of non-PDF pages. */
    val includePaper: Boolean = true,
    /** What the file is called, and the PDF in it; null = the title of the document. */
    val name: String? = null,
)

sealed interface ExportResult {
    /** [file] lives in the shareable exports directory; PNG exports of several pages produce a ZIP. */
    data class Success(val file: File, val mimeType: String) : ExportResult
    data class Failed(val message: String) : ExportResult
}

interface DocumentExporter {
    /**
     * Exports pages. PDF export keeps ink, text and original PDF content vector, preserves the
     * hyperlinks of imported PDFs and turns URLs in text boxes into links.
     */
    suspend fun export(request: ExportRequest, onProgress: (Float) -> Unit = {}): ExportResult

    /** `ACTION_SEND` chooser intent for an exported file. */
    fun shareIntent(result: ExportResult.Success): Intent

    /** Copies an exported file to a user chosen location (Storage Access Framework). */
    suspend fun saveTo(result: ExportResult.Success, destination: Uri): Boolean
}
