package de.finnbusse.betternotes.feature.pdf

import de.finnbusse.betternotes.core.engine.PageUnreadableException
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.core.content.FileProvider
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.feature.share.ShareActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/** Reads what the exporter needs from engine pages; an interface so tests can avoid the engine. */
internal interface PageContentReader {
    /** Bounding boxes (pt) and texts of the page's text boxes. */
    suspend fun textBoxes(page: PageEntity): List<Pair<RectF, String>>

    /** Bounds of all content, or null when the page is empty. */
    suspend fun contentBounds(page: PageEntity): RectF?
}

/** [PageContentReader] backed by [NativeEngine]; failures read as "no content". */
internal class EnginePageContentReader(private val app: AppContainer) : PageContentReader {
    private val boxes = ListSerializer(BoxElement.serializer())

    override suspend fun textBoxes(page: PageEntity): List<Pair<RectF, String>> = guarded(emptyList()) {
        val json = app.pageStore.withPage(page.docId, page.id) { NativeEngine.elementsJson(it.handle, NativeEngine.KIND_TEXT) }
        ElementJson.decodeFromString(boxes, json).mapNotNull { box ->
            val text = runCatching { ElementJson.decodeFromString(TextPayload.serializer(), box.payload).text }.getOrNull()
            text?.let { ExportSupport.bounds(box) to it }
        }
    }

    override suspend fun contentBounds(page: PageEntity): RectF? = guarded(null) {
        val out = FloatArray(4)
        val found = app.pageStore.withPage(page.docId, page.id) { NativeEngine.pageContentBounds(it.handle, out) }
        if (found) RectF(out[0], out[1], out[2], out[3]) else null
    }

    private suspend fun <T> guarded(fallback: T, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fallback
        } catch (e: LinkageError) {
            fallback
        }
    }
}

/**
 * Exports documents as PDF (vector ink and text on top of the original PDF pages, links kept)
 * or PNG (one image, or a ZIP for several pages).
 */
class DefaultDocumentExporter internal constructor(
    private val app: AppContainer,
    private val toolkit: PdfToolkit,
    private val content: PageContentReader,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DocumentExporter {
    constructor(app: AppContainer) : this(app, NativePdfToolkit, EnginePageContentReader(app))

    private class ExportPage(val page: PageEntity, val frame: ExportFrame, val source: File?)

    override suspend fun export(request: ExportRequest, onProgress: (Float) -> Unit): ExportResult {
        val document = app.library.getDocument(request.docId) ?: return failed(R.string.pdf_export_error_missing)
        return try {
            app.pageStore.flushAll()
            val all = app.pages.getPages(request.docId)
            val pages = request.pageIds?.let { ids ->
                val byId = all.associateBy { it.id }
                ids.mapNotNull { byId[it] }
            } ?: all
            if (pages.isEmpty()) return failed(R.string.pdf_export_error_no_pages)
            withContext(io) { sweep() }
            onProgress(0.02f)
            val exportPages = pages.map { page ->
                val bounds = if (page.isInfinite) content.contentBounds(page) else null
                val source = page.pdfAsset?.let { app.files.assetFile(page.docId, it) }?.takeIf { it.isFile }
                ExportPage(page, ExportSupport.frame(page.width, page.height, bounds), source)
            }
            val name = request.name?.trim()?.ifEmpty { null } ?: document.title
            when (request.format) {
                ExportFormat.PDF -> exportPdf(name, exportPages, request.includePaper, onProgress)
                ExportFormat.PNG -> exportPng(name, exportPages, request.includePaper, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            failed(R.string.pdf_export_error_write)
        } catch (e: PageUnreadableException) {
            // Never an empty page in place of one that cannot be read.
            failed(R.string.pdf_export_error_damaged)
        } catch (e: Exception) {
            failed(R.string.pdf_export_error_generic)
        } catch (e: OutOfMemoryError) {
            failed(R.string.pdf_export_error_memory)
        }
    }

    /** Whoever was given a file has long read it a day later. */
    private fun sweep(now: Long = System.currentTimeMillis()) {
        app.files.exportsDir.listFiles { file -> file.isFile && now - file.lastModified() !in 0 until KEPT_MS }?.forEach { it.delete() }
    }

    private suspend fun exportPdf(title: String, pages: List<ExportPage>, includePaper: Boolean, onProgress: (Float) -> Unit): ExportResult {
        val output = File(app.files.exportsDir, ExportSupport.fileName(title, "pdf"))
        val overlay = File(app.files.exportsDir, ".overlay-${System.nanoTime()}.pdf")
        try {
            writePdf(overlay, pages, rasterBackgrounds = false, includePaper) { onProgress(0.02f + 0.6f * it) }
            val links = pages.flatMapIndexed { index, export ->
                content.textBoxes(export.page).mapNotNull { (rect, text) ->
                    val url = ExportSupport.findUrls(text).firstOrNull() ?: return@mapNotNull null
                    ExportSupport.linkRect(rect, export.frame, export.source != null)?.let { ComposeLink(index, it, url) }
                }
            }
            val plan = ComposePlan(
                output = output.absolutePath,
                overlay = overlay.absolutePath,
                title = title,
                pages = pages.map { ComposePage(it.source?.absolutePath, if (it.source != null) it.page.pdfPageIndex else 0) },
                links = links,
            )
            onProgress(0.65f)
            val error = withContext(io) {
                try {
                    toolkit.compose(ExportSupport.planJson(plan))
                } catch (e: LinkageError) {
                    e.toString()
                } catch (e: IllegalStateException) {
                    e.message ?: "compose failed"
                }
            }
            if (error.isNotEmpty()) {
                withContext(io) {
                    if (pages.any { it.source != null }) {
                        // Original PDF content could not be combined: rasterise the backgrounds instead.
                        writePdf(output, pages, rasterBackgrounds = true, includePaper) { onProgress(0.65f + 0.3f * it) }
                    } else {
                        overlay.copyTo(output, overwrite = true)
                    }
                }
            }
            onProgress(1f)
            return ExportResult.Success(output, MIME_PDF)
        } finally {
            withContext(io) { overlay.delete() }
        }
    }

    /** Draws every page into a `PdfDocument` (one page per export page, whole-point sizes). */
    private suspend fun writePdf(
        file: File,
        pages: List<ExportPage>,
        rasterBackgrounds: Boolean,
        includePaper: Boolean,
        onProgress: (Float) -> Unit,
    ) {
        val pdf = PdfDocument()
        try {
            pages.forEachIndexed { index, export ->
                val frame = export.frame
                val info = PdfDocument.PageInfo.Builder(frame.overlayWidth, frame.overlayHeight, index + 1).create()
                val page = pdf.startPage(info)
                val canvas = page.canvas
                canvas.scale(frame.scaleX, frame.scaleY)
                canvas.translate(-frame.left, -frame.top)
                val options = if (rasterBackgrounds) {
                    RenderOptions(paper = includePaper && export.page.pdfAsset == null, pdfBackground = true, vectorInk = true)
                } else {
                    RenderOptions(paper = includePaper && export.source == null, pdfBackground = false, vectorInk = true)
                }
                app.rasterizer.draw(canvas, export.page, options)
                pdf.finishPage(page)
                onProgress((index + 1f) / pages.size)
            }
            withContext(io) {
                val part = File(file.parentFile, file.name + ".part")
                part.outputStream().buffered().use { pdf.writeTo(it) }
                if (!part.renameTo(file)) {
                    part.copyTo(file, overwrite = true)
                    part.delete()
                }
            }
        } finally {
            pdf.close()
        }
    }

    private suspend fun exportPng(title: String, pages: List<ExportPage>, includePaper: Boolean, onProgress: (Float) -> Unit): ExportResult {
        val options = RenderOptions(paper = includePaper, pdfBackground = true, vectorInk = false, backgroundColor = Color.WHITE)
        suspend fun renderPage(export: ExportPage): Bitmap {
            val widthPx = (export.frame.width * PNG_SCALE).roundToInt().coerceIn(1, MAX_PNG_WIDTH)
            return app.rasterizer.render(export.page, widthPx, options)
        }
        if (pages.size == 1) {
            val file = File(app.files.exportsDir, ExportSupport.fileName(title, "png"))
            val bitmap = renderPage(pages.first())
            withContext(io) {
                try {
                    file.outputStream().buffered().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    bitmap.recycle()
                }
            }
            onProgress(1f)
            return ExportResult.Success(file, MIME_PNG)
        }
        val file = File(app.files.exportsDir, ExportSupport.fileName(title, "zip"))
        val base = ExportSupport.fileName(title, "png").removeSuffix(".png")
        val digits = pages.size.toString().length
        withContext(io) {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                pages.forEachIndexed { index, export ->
                    val bitmap = renderPage(export)
                    try {
                        zip.putNextEntry(ZipEntry("$base ${(index + 1).toString().padStart(digits, '0')}.png"))
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                        zip.closeEntry()
                    } finally {
                        bitmap.recycle()
                    }
                    onProgress((index + 1f) / pages.size)
                }
            }
        }
        return ExportResult.Success(file, MIME_ZIP)
    }

    override fun shareIntent(result: ExportResult.Success): Intent {
        val context = app.context
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", result.file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = result.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, result.file.name)
            clipData = ClipData.newRawUri(result.file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, context.getString(R.string.pdf_share_title)).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // Where it comes from is no place to send it to.
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, ShareActivity::class.java)))
        }
    }

    override suspend fun saveTo(result: ExportResult.Success, destination: Uri): Boolean = withContext(io) {
        try {
            val out = app.context.contentResolver.openOutputStream(destination, "wt") ?: return@withContext false
            out.use { sink -> result.file.inputStream().use { it.copyTo(sink) } }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun failed(message: Int): ExportResult.Failed = ExportResult.Failed(app.context.getString(message))

    internal companion object {
        const val MIME_PDF = "application/pdf"
        const val MIME_PNG = "image/png"
        const val MIME_ZIP = "application/zip"

        /** PNG pixels per pt. */
        const val PNG_SCALE = 2f
        const val MAX_PNG_WIDTH = 6000
        const val KEPT_MS = 24L * 60 * 60 * 1000
    }
}
