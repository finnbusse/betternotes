package de.finnbusse.betternotes.feature.pdf

import android.net.Uri
import androidx.room.withTransaction
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.isImported
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Imports PDF files: the file is copied into the document's assets, every PDF page becomes a
 * blank page with that PDF page as background, and the PDF text is added to the search index.
 */
class DefaultPdfImporter internal constructor(
    private val app: AppContainer,
    private val toolkit: PdfToolkit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PdfImporter {
    constructor(app: AppContainer) : this(app, NativePdfToolkit)

    private val intake = PdfIntake(app.context, toolkit, io)

    override suspend fun importAsDocument(uri: Uri, folderId: String?, onProgress: (Float) -> Unit): ImportResult {
        var docId: String? = null
        var prepared: PdfIntake.Prepared? = null
        return try {
            prepared = intake.prepare(uri, onProgress)
            val info = prepared.info
            val title = documentTitle(prepared.displayName, info.title)
            val first = info.pages.first()
            val doc = app.library.createDocument(
                type = DocumentType.PDF,
                title = title,
                folderId = folderId,
                spec = PageSpec(first.w, first.h, PaperTemplate.BLANK, WHITE),
            )
            docId = doc.id
            val created = addPdfPages(doc.id, 0, prepared, onProgress)
            ImportResult.Success(doc.id, created.size)
        } catch (e: CancellationException) {
            docId?.let { cleanupDocument(it) }
            throw e
        } catch (e: Exception) {
            docId?.let { cleanupDocument(it) }
            ImportResult.Failed(PdfIntake.reasonOf(e))
        } finally {
            prepared?.file?.let { deleteQuietly(it) }
        }
    }

    /**
     * Imports a PDF that the caller already copied into [staged] (a file in the app's cache that
     * this call takes over: it is moved into the document's assets or deleted). Used by bulk
     * imports, which stream files out of archives. [onCreated] runs right after the document row
     * exists and before its pages are added, so a caller can remember a document that a killed
     * process would leave unfinished. A failed or cancelled import removes the document again.
     */
    suspend fun importStagedFile(
        staged: File,
        title: String,
        folderId: String?,
        onCreated: suspend (docId: String) -> Unit = {},
        onProgress: (Float) -> Unit = {},
    ): ImportResult {
        var docId: String? = null
        return try {
            val info = withContext(io) { intake.inspect(staged) }
            onProgress(PdfIntake.PREPARED)
            val first = info.pages.first()
            val doc = app.library.createDocument(
                type = DocumentType.PDF,
                title = title.trim().ifEmpty { "PDF" },
                folderId = folderId,
                spec = PageSpec(first.w, first.h, PaperTemplate.BLANK, WHITE),
            )
            docId = doc.id
            onCreated(doc.id)
            val created = addPdfPages(doc.id, 0, PdfIntake.Prepared(staged, info, null), onProgress)
            ImportResult.Success(doc.id, created.size)
        } catch (e: CancellationException) {
            docId?.let { cleanupDocument(it) }
            throw e
        } catch (e: Exception) {
            docId?.let { cleanupDocument(it) }
            ImportResult.Failed(PdfIntake.reasonOf(e))
        } finally {
            deleteQuietly(staged)
        }
    }

    override suspend fun insertIntoDocument(docId: String, position: Int, uri: Uri, onProgress: (Float) -> Unit): ImportResult {
        if (app.library.getDocument(docId) == null) return ImportResult.Failed(ImportFailure.IO)
        var prepared: PdfIntake.Prepared? = null
        return try {
            prepared = intake.prepare(uri, onProgress)
            val created = addPdfPages(docId, position, prepared, onProgress)
            ImportResult.Success(docId, created.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportResult.Failed(PdfIntake.reasonOf(e))
        } finally {
            prepared?.file?.let { deleteQuietly(it) }
        }
    }

    /**
     * Moves the prepared file into the document's assets, inserts one page per PDF page at
     * [position] and indexes the text (progress 0.3 … 1). The file goes again only when no page
     * shows it, now or after the next start: a caller that is cancelled during the commit does not
     * hear that it worked, and a commit that reported an error may have reached the disk.
     */
    private suspend fun addPdfPages(docId: String, position: Int, prepared: PdfIntake.Prepared, onProgress: (Float) -> Unit): List<PageEntity> {
        val asset = "pdf-${newId()}.pdf"
        val target = app.files.assetFile(docId, asset)
        val created = withContext(NonCancellable) {
            try {
                withContext(io) {
                    if (!prepared.file.renameTo(target)) {
                        prepared.file.copyTo(target, overwrite = true)
                        prepared.file.delete()
                    }
                    // On disk before the pages that show it.
                    DurableFiles.syncTree(target)
                }
                app.pages.addPages(docId, position, pdfPages(asset, prepared.info))
            } catch (e: Exception) {
                if (withContext(io) { CommitDurability.failedCommitIsGone(app.db) } && runCatching { app.pages.getPages(docId).none { it.pdfAsset == asset } }.getOrDefault(false)) deleteQuietly(target)
                throw e
            }
        }
        onProgress(0.35f)
        indexText(docId, target, created, changes = true) { onProgress(0.35f + 0.65f * it) }
        onProgress(1f)
        return created
    }

    /**
     * Finishes the import of [docId], a document made by [importStagedFile] whose end the caller
     * did not see. Returns false when it is not complete (no pages, or their PDF is missing).
     * [changes]: whether the document counts as changed by that; one that only came back keeps its date.
     */
    suspend fun completeImport(docId: String, changes: Boolean = true): Boolean {
        val pages = app.pages.getPages(docId)
        val file = app.files.assetFile(docId, pages.firstOrNull()?.takeIf { it.isImported }?.pdfAsset ?: return false)
        if (withContext(io) { file.length() } == 0L) return false
        if (pages.all { it.pdfAsset == file.name }) indexText(docId, file, pages.sortedBy { it.pdfPageIndex }, changes) {}
        return true
    }

    /**
     * Adds the PDF text of [pages] (in PDF page order) to the search index; best effort. The
     * document counts as changed when that is done, not only when its pages came: a backup that
     * was made in between has none of the text or a part of it, and nobody reads it again. Not so
     * without [changes].
     */
    private suspend fun indexText(docId: String, file: File, pages: List<PageEntity>, changes: Boolean, onProgress: (Float) -> Unit) {
        var from = 0
        var found = false
        while (from < pages.size) {
            val to = minOf(from + TEXT_BATCH, pages.size)
            val texts = withContext(io) {
                try {
                    toolkit.extractText(file.absolutePath, from, to)
                } catch (e: Exception) {
                    emptyList()
                } catch (e: LinkageError) {
                    emptyList()
                }
            }
            // One commit for the batch: every commit waits for the disk.
            app.db.withTransaction {
                for (i in from until to) {
                    val text = texts.getOrNull(i - from).orEmpty()
                    if (text.isBlank()) continue
                    app.search.setPageText(docId, pages[i].id, SearchKind.PDF, text)
                    found = true
                }
                if (changes && found && to == pages.size) app.db.documentDao().touch(docId, System.currentTimeMillis())
            }
            from = to
            onProgress(from.toFloat() / pages.size)
        }
    }

    /**
     * Removes a half-imported document. Runs non-cancellable: after a cancelled import the
     * coroutine is already cancelled, and Room would not start the deletion otherwise.
     */
    private suspend fun cleanupDocument(docId: String) {
        withContext(NonCancellable) {
            try {
                app.library.deleteDocumentsPermanently(listOf(docId))
            } catch (e: Exception) {
                // Best effort; the document stays in the library and can be deleted by hand.
            }
        }
    }

    /** Deletes [file] even when the import was cancelled. */
    private suspend fun deleteQuietly(file: File) {
        withContext(NonCancellable + io) { file.delete() }
    }

    internal companion object {
        const val TEXT_BATCH = 16
        const val WHITE = 0xFFFFFFFF.toInt()

        /** One blank white page per PDF page, sized like the PDF page as displayed. */
        fun pdfPages(asset: String, info: PdfInfo): List<NewPage> = info.pages.mapIndexed { index, size ->
            NewPage(PageSpec(size.w, size.h, PaperTemplate.BLANK, WHITE), PdfBackground(asset, index))
        }

        /** File name without the `.pdf` extension, else the PDF's own title, else "PDF". */
        fun documentTitle(displayName: String?, pdfTitle: String?): String {
            val fromName = displayName?.substringAfterLast('/')?.let {
                if (it.endsWith(".pdf", ignoreCase = true)) it.dropLast(4) else it
            }?.trim()
            return fromName?.takeIf { it.isNotEmpty() } ?: pdfTitle?.trim()?.takeIf { it.isNotEmpty() } ?: "PDF"
        }
    }
}
