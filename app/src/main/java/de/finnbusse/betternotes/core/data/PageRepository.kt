package de.finnbusse.betternotes.core.data

import androidx.room.withTransaction
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Background of a new page taken from a PDF asset of the document. */
data class PdfBackground(val asset: String, val pageIndex: Int)

/** Description of a page to insert. */
data class NewPage(val spec: PageSpec, val pdf: PdfBackground? = null)

/**
 * Page management of paged documents: insert, delete, duplicate, reorder and re-template.
 * Positions stay dense (0..n-1). All suspend functions are main-safe.
 */
class PageRepository(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val pageStore: PageStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val pages = db.pageDao()
    private val documents = db.documentDao()
    private val search = db.searchDao()

    fun observePages(docId: String): Flow<List<PageEntity>> = pages.observeForDocument(docId)
    fun observePage(id: String): Flow<PageEntity?> = pages.observe(id)
    fun observeFirstPage(docId: String): Flow<PageEntity?> = pages.observeFirst(docId)
    suspend fun getPages(docId: String): List<PageEntity> = pages.getForDocument(docId)
    suspend fun getPage(id: String): PageEntity? = pages.get(id)
    suspend fun getFirstPage(docId: String): PageEntity? = pages.getFirst(docId)

    /** The spec new pages of [docId] get by default: that of the page before [position], else the document defaults. */
    suspend fun defaultSpec(docId: String, position: Int): PageSpec {
        val neighbour = pages.getForDocument(docId).getOrNull(position - 1)
        if (neighbour != null && neighbour.pdfAsset == null) {
            return PageSpec(neighbour.width, neighbour.height, neighbour.template, neighbour.paperColor, neighbour.spacing)
        }
        val doc = documents.get(docId)
        return if (doc != null) {
            val w = neighbour?.width ?: doc.defaultWidth
            val h = neighbour?.height ?: doc.defaultHeight
            PageSpec(w, h, doc.defaultTemplate, doc.defaultPaperColor, doc.defaultSpacing)
        } else {
            PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt())
        }
    }

    /** Inserts one page at [position] (clamped; default = append). */
    suspend fun addPage(docId: String, position: Int = Int.MAX_VALUE, spec: PageSpec? = null, pdf: PdfBackground? = null): PageEntity {
        val count = pages.count(docId)
        val at = position.coerceIn(0, count)
        return addPages(docId, at, listOf(NewPage(spec ?: defaultSpec(docId, at), pdf))).first()
    }

    /** Inserts [newPages] starting at [position] (clamped). */
    suspend fun addPages(docId: String, position: Int, newPages: List<NewPage>): List<PageEntity> = db.withTransaction {
        val now = System.currentTimeMillis()
        val at = position.coerceIn(0, pages.count(docId))
        pages.shift(docId, at, newPages.size)
        val created = newPages.mapIndexed { index, page ->
            PageEntity(
                id = newId(),
                docId = docId,
                position = at + index,
                width = page.spec.width,
                height = page.spec.height,
                template = page.spec.template,
                paperColor = page.spec.paperColor,
                spacing = page.spec.spacing,
                pdfAsset = page.pdf?.asset,
                pdfPageIndex = page.pdf?.pageIndex ?: 0,
                createdAt = now,
                modifiedAt = now,
            )
        }
        pages.insert(created)
        documents.refreshPageCount(docId)
        documents.touch(docId, now)
        created
    }

    /** Deletes pages and their engine files. A paged document may end up empty; callers decide whether to add a blank page. */
    suspend fun deletePages(docId: String, ids: List<String>) {
        // An open page must not write its file back after it was deleted (pending or closing save).
        ids.forEach { pageStore.discard(it) }
        db.withTransaction {
            pages.delete(ids)
            ids.forEach { search.deletePage(it) }
            search.deleteIndexStateForPages(ids)
            renumber(docId)
            documents.refreshPageCount(docId)
            documents.touch(docId, System.currentTimeMillis())
        }
        // A page that was released a moment ago has finished closing before its files go.
        pageStore.awaitClosed()
        // With the page go its previous generation and whatever else the engine kept for it.
        withContext(io) { ids.forEach { files.deletePageFiles(docId, it) } }
    }

    /**
     * Copies a page (including its ink) and inserts the copy right after it. Returns null when
     * the page does not exist or its latest changes could not be written to its file (the copy
     * would silently miss them; `PageStore` reports the failing save and keeps retrying).
     */
    suspend fun duplicatePage(id: String): PageEntity? {
        val source = pages.get(id) ?: return null
        if (!pageStore.flush(id)) return null
        val now = System.currentTimeMillis()
        val copy = source.copy(id = newId(), position = source.position + 1, createdAt = now, modifiedAt = now, thumbVersion = 0, bookmarked = false)
        withContext(io) {
            val file = files.pageFile(source.docId, source.id)
            if (file.exists()) file.copyTo(files.pageFile(copy.docId, copy.id), overwrite = true)
        }
        db.withTransaction {
            pages.shift(source.docId, copy.position, 1)
            pages.insert(listOf(copy))
            documents.refreshPageCount(source.docId)
            documents.touch(source.docId, now)
        }
        return copy
    }

    /** Moves the page at [from] to index [to]. */
    suspend fun movePage(docId: String, from: Int, to: Int) = db.withTransaction {
        val list = pages.getForDocument(docId).toMutableList()
        if (from !in list.indices) return@withTransaction
        val moved = list.removeAt(from)
        list.add(to.coerceIn(0, list.size), moved)
        list.forEachIndexed { index, page -> if (page.position != index) pages.setPosition(page.id, index) }
        documents.touch(docId, System.currentTimeMillis())
    }

    /** Changes paper template/colour/size of pages; null arguments keep the current value. */
    suspend fun updatePaper(
        ids: List<String>,
        template: PaperTemplate? = null,
        paperColor: Int? = null,
        spacing: Float? = null,
        width: Float? = null,
        height: Float? = null,
    ) {
        val now = System.currentTimeMillis()
        // Read and write in one transaction, and only the paper columns: a concurrent save
        // (thumbVersion) or move (position) is neither lost nor overwritten.
        db.withTransaction {
            for (it in pages.getMany(ids)) {
                pages.setPaper(
                    id = it.id,
                    template = template ?: it.template,
                    paperColor = paperColor ?: it.paperColor,
                    spacing = spacing ?: (if (template != null && template != it.template) template.defaultSpacing else it.spacing),
                    width = width ?: it.width,
                    height = height ?: it.height,
                    now = now,
                )
            }
        }
    }

    suspend fun setBookmarked(id: String, bookmarked: Boolean) = pages.setBookmarked(id, bookmarked)

    private suspend fun renumber(docId: String) {
        pages.getForDocument(docId).forEachIndexed { index, page ->
            if (page.position != index) pages.setPosition(page.id, index)
        }
    }
}
