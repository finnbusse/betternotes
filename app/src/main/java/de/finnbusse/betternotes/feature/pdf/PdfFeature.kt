package de.finnbusse.betternotes.feature.pdf

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import de.finnbusse.betternotes.app.AppContainer

/** Placeholders until the PDF implementation lands. */
class PdfRendererPageSource(private val app: AppContainer) : PdfPageSource {
    override suspend fun render(docId: String, asset: String, pageIndex: Int, region: RectF, dst: Bitmap): Boolean = false
    override suspend fun links(docId: String, asset: String, pageIndex: Int): List<PdfLink> = emptyList()
    override fun release(docId: String) = Unit
}

class DefaultPdfImporter(private val app: AppContainer) : PdfImporter {
    override suspend fun importAsDocument(uri: Uri, folderId: String?, onProgress: (Float) -> Unit): ImportResult =
        ImportResult.Failed(ImportFailure.UNREADABLE)

    override suspend fun insertIntoDocument(docId: String, position: Int, uri: Uri, onProgress: (Float) -> Unit): ImportResult =
        ImportResult.Failed(ImportFailure.UNREADABLE)
}

class DefaultDocumentExporter(private val app: AppContainer) : DocumentExporter {
    override suspend fun export(request: ExportRequest, onProgress: (Float) -> Unit): ExportResult =
        ExportResult.Failed("not implemented")

    override fun shareIntent(result: ExportResult.Success): Intent = Intent(Intent.ACTION_SEND)
    override suspend fun saveTo(result: ExportResult.Success, destination: Uri): Boolean = false
}
