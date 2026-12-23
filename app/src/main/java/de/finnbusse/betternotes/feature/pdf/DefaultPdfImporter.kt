package de.finnbusse.betternotes.feature.pdf

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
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
import java.io.IOException
import java.io.InputStream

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

    /** A PDF copied to a temporary file and inspected. */
    private class Prepared(val file: File, val info: PdfInfo, val displayName: String?)

    private class ImportException(val reason: ImportFailure) : Exception()

    override suspend fun importAsDocument(uri: Uri, folderId: String?, onProgress: (Float) -> Unit): ImportResult {
        var docId: String? = null
        var prepared: Prepared? = null
        return try {
            prepared = prepare(uri, onProgress)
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
        } catch (e: ImportException) {
            docId?.let { cleanupDocument(it) }
            ImportResult.Failed(e.reason)
        } catch (e: CancellationException) {
            docId?.let { cleanupDocument(it) }
            throw e
        } catch (e: Exception) {
            docId?.let { cleanupDocument(it) }
            ImportResult.Failed(if (e is IOException || e is SecurityException) ImportFailure.IO else ImportFailure.UNREADABLE)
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
            val info = withContext(io) {
                try {
                    toolkit.inspect(staged.absolutePath)
                } catch (e: IllegalStateException) {
                    throw ImportException(ImportFailure.UNREADABLE)
                }
            }
            when {
                info.encrypted -> throw ImportException(ImportFailure.PASSWORD_PROTECTED)
                info.pageCount <= 0 || info.pages.size != info.pageCount -> throw ImportException(ImportFailure.UNREADABLE)
            }
            onProgress(0.3f)
            val first = info.pages.first()
            val doc = app.library.createDocument(
                type = DocumentType.PDF,
                title = title.trim().ifEmpty { "PDF" },
                folderId = folderId,
                spec = PageSpec(first.w, first.h, PaperTemplate.BLANK, WHITE),
            )
            docId = doc.id
            onCreated(doc.id)
            val created = addPdfPages(doc.id, 0, Prepared(staged, info, null), onProgress)
            ImportResult.Success(doc.id, created.size)
        } catch (e: ImportException) {
            docId?.let { cleanupDocument(it) }
            ImportResult.Failed(e.reason)
        } catch (e: CancellationException) {
            docId?.let { cleanupDocument(it) }
            throw e
        } catch (e: Exception) {
            docId?.let { cleanupDocument(it) }
            ImportResult.Failed(if (e is IOException || e is SecurityException) ImportFailure.IO else ImportFailure.UNREADABLE)
        } finally {
            deleteQuietly(staged)
        }
    }

    override suspend fun insertIntoDocument(docId: String, position: Int, uri: Uri, onProgress: (Float) -> Unit): ImportResult {
        if (app.library.getDocument(docId) == null) return ImportResult.Failed(ImportFailure.IO)
        var prepared: Prepared? = null
        return try {
            prepared = prepare(uri, onProgress)
            val created = addPdfPages(docId, position, prepared, onProgress)
            ImportResult.Success(docId, created.size)
        } catch (e: ImportException) {
            ImportResult.Failed(e.reason)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportResult.Failed(if (e is IOException || e is SecurityException) ImportFailure.IO else ImportFailure.UNREADABLE)
        } finally {
            prepared?.file?.let { deleteQuietly(it) }
        }
    }

    /** Copies [uri] to a temporary file and inspects it (progress 0 … 0.3). */
    private suspend fun prepare(uri: Uri, onProgress: (Float) -> Unit): Prepared = withContext(io) {
        val resolver = app.context.contentResolver
        val staging = File(app.context.cacheDir, "pdf-import").apply { mkdirs() }
        val temp = File(staging, "${newId()}.pdf")
        try {
            val (input, size) = openInput(resolver, uri)
            input.use { source ->
                temp.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                        copied += read
                        if (size > 0) onProgress(0.25f * (copied.toFloat() / size).coerceAtMost(1f))
                    }
                }
            }
            val info = try {
                toolkit.inspect(temp.absolutePath)
            } catch (e: IllegalStateException) {
                throw ImportException(ImportFailure.UNREADABLE)
            }
            when {
                info.encrypted -> throw ImportException(ImportFailure.PASSWORD_PROTECTED)
                info.pageCount <= 0 || info.pages.size != info.pageCount -> throw ImportException(ImportFailure.UNREADABLE)
            }
            onProgress(0.3f)
            Prepared(temp, info, displayName(resolver, uri))
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    /**
     * Moves the prepared file into the document's assets, inserts one page per PDF page at
     * [position] and indexes the text (progress 0.3 … 1). The file goes again only when no page
     * shows it, now or after the next start: a caller that is cancelled during the commit does not
     * hear that it worked, and a commit that reported an error may have reached the disk.
     */
    private suspend fun addPdfPages(docId: String, position: Int, prepared: Prepared, onProgress: (Float) -> Unit): List<PageEntity> {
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
        val file = app.files.assetFile(docId, pages.firstOrNull()?.pdfAsset ?: return false)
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

    private fun openInput(resolver: ContentResolver, uri: Uri): Pair<InputStream, Long> {
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
            val file = File(requireNotNull(uri.path) { "uri without path" }).canonicalFile
            // Never read the app's own private files on behalf of a caller.
            val private = listOfNotNull(app.context.dataDir, app.context.filesDir, app.context.cacheDir, app.context.noBackupFilesDir)
                .map { it.canonicalFile }
            if (private.any { file.startsWith(it) }) throw SecurityException("private file")
            return file.inputStream() to file.length()
        }
        val size = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        val input = resolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
        return input to size
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? {
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) return uri.lastPathSegment
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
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
