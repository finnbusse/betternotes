package de.finnbusse.betternotes.core.data

import androidx.room.withTransaction
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.safety.stateOf
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Background of a new page taken from a PDF asset of the document. */
data class PdfBackground(val asset: String, val pageIndex: Int)

/** Description of a page to insert. */
data class NewPage(val spec: PageSpec, val pdf: PdfBackground? = null, val id: String = newId())

/** Pages copied or moved into another document by [PageRepository.transferPages]; enough to undo it. */
data class PageTransfer(
    val sourceDocId: String,
    val targetDocId: String,
    /** Ids of the pages in the target, in their order. */
    val pageIds: List<String>,
    /** Positions the pages had in the source, same order as [pageIds]. */
    val sourcePositions: List<Int>,
    /** Blank page added to the source because the move emptied it. */
    val placeholderPageId: String?,
    val moved: Boolean,
    /** Set when the pages did not go into another document but into the trash ([ofDeletion]). */
    val deletion: PageDeletion? = null,
    /** Set when a page went back to an earlier state: the one it had before ([ofState]). */
    val state: EarlierState? = null,
    /** Set when pages got another paper: how they were before ([ofPaper]). */
    val paper: PaperBefore? = null,
) {
    companion object {
        /** A deletion as something [PageRepository.undoTransfer] takes back, for whoever offers that. */
        fun ofDeletion(deletion: PageDeletion) =
            PageTransfer(deletion.docId, deletion.docId, deletion.items.map { it.id }, emptyList(), null, moved = false, deletion = deletion)

        /** The same for a page that went back to an earlier state; [before] is what was on it until then. */
        fun ofState(before: EarlierState) =
            PageTransfer(before.docId, before.docId, listOf(before.pageId), emptyList(), null, moved = false, state = before)

        /** The same for pages of [docId] that got another paper. */
        fun ofPaper(docId: String, before: PaperBefore) =
            PageTransfer(docId, docId, before.pages.map { it.id }, emptyList(), null, moved = false, paper = before)
    }
}

/** [pages] as they were before [PageRepository.updatePaper], and their [document] when new pages were to follow the choice. */
data class PaperBefore(val pages: List<PageEntity>, val document: DocumentEntity? = null)

/** Points of [PageRepository.transferPages] where tests inject failures. */
internal enum class TransferStep { FILES_COPIED, IN_TRANSACTION, COMMITTED }

/**
 * Order of a document after pages return to their old positions: [others] keep their order and
 * each placed page (id to old position) is inserted at its position, lowest position first.
 */
internal fun restoredOrder(others: List<String>, placed: List<Pair<String, Int>>): List<String> {
    val list = others.toMutableList()
    placed.sortedBy { it.second }.forEach { (id, position) -> list.add(position.coerceIn(0, list.size), id) }
    return list
}

/** Names of the image assets (not built-in stickers) placed on the engine page in [file]. */
internal fun imageAssetsOf(file: File): Set<String> {
    if (!file.isFile) return emptySet()
    val handle = NativeEngine.pageOpen(file.absolutePath)
    try {
        val json = NativeEngine.elementsJson(handle, NativeEngine.KIND_IMAGE)
        return ElementJson.decodeFromString(ListSerializer(BoxElement.serializer()), json).mapNotNullTo(mutableSetOf()) { element ->
            runCatching { ElementJson.decodeFromString(ImagePayload.serializer(), element.payload) }.getOrNull()
                ?.takeUnless { it.isBuiltInSticker }?.asset
        }
    } finally {
        NativeEngine.pageClose(handle)
    }
}

/**
 * Page management of paged documents: insert, delete, duplicate, reorder and re-template.
 * Positions stay dense (0..n-1). All suspend functions are main-safe.
 */
class PageRepository(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val pageStore: PageStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Where a moved page whose newest changes stayed behind is reported ([IntegrityEvent.MovedPageKeptBehind]). */
    private val integrity: IntegrityEvents? = null,
    private val trash: TrashStore = TrashStore(db, files, pageStore, io),
    private val history: PageHistory? = null,
) {
    private val pages = db.pageDao()
    private val documents = db.documentDao()
    private val search = db.searchDao()

    /** What pages that moved to another document are called there, by the name they had; since the app started. */
    private val movedTo = ConcurrentHashMap<String, String>()

    fun observePages(docId: String): Flow<List<PageEntity>> = pages.observeForDocument(docId)
    fun observePage(id: String): Flow<PageEntity?> = pages.observe(id)

    /** The first page of every document that has one, by document. */
    fun observeFirstPages(): Flow<Map<String, PageEntity>> = pages.observeFirstPages().map { all -> all.associateBy { it.docId } }

    suspend fun getPages(docId: String): List<PageEntity> = pages.getForDocument(docId)
    suspend fun getPage(id: String): PageEntity? = pages.get(id)
    suspend fun getFirstPage(docId: String): PageEntity? = pages.getFirst(docId)
    suspend fun getPageAt(docId: String, index: Int): PageEntity? = pages.getAt(docId, index)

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

    /** Inserts one page at [position] (clamped; default = append). [id] is its name if something had to be noted about it before. */
    suspend fun addPage(docId: String, position: Int = Int.MAX_VALUE, spec: PageSpec? = null, pdf: PdfBackground? = null, id: String = newId()): PageEntity {
        val count = pages.count(docId)
        val at = position.coerceIn(0, count)
        return addPages(docId, at, listOf(NewPage(spec ?: defaultSpec(docId, at), pdf, id))).first()
    }

    /** Inserts a page called [id] right behind the page [pageId], wherever that is by now, with the paper [spec] makes of it; null when there is no such page. */
    suspend fun addPageBehind(pageId: String, id: String, spec: (PageEntity) -> PageSpec): PageEntity? = db.withTransaction {
        pages.get(pageId)?.let { addPages(it.docId, it.position + 1, listOf(NewPage(spec(it), id = id))).first() }
    }

    /** What the page [id] was called when it moved to another document since the app started ([transferPages]); null when it did not. */
    fun movedTo(id: String): String? = movedTo[id]

    /** Inserts [newPages] starting at [position] (clamped). */
    suspend fun addPages(docId: String, position: Int, newPages: List<NewPage>): List<PageEntity> = db.withTransaction {
        val now = System.currentTimeMillis()
        val at = position.coerceIn(0, pages.count(docId))
        pages.shift(docId, at, newPages.size)
        val created = newPages.mapIndexed { index, page ->
            PageEntity(
                id = page.id,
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

    /**
     * Moves pages with everything that belongs to them into the trash ([TrashStore.deletePages]);
     * [restorePages] takes that back. Only pages of [docId] go: ids of another document (a
     * selection made elsewhere) are left alone. A paged document may end up empty unless
     * [leaveOne] says what the blank page in their place looks like.
     */
    suspend fun deletePages(docId: String, ids: List<String>, leaveOne: PageSpec? = null): PageDeletion =
        trash.deletePages(docId, ids, leaveOne)

    /** Puts the pages of [deletion] back exactly where they were. */
    suspend fun restorePages(deletion: PageDeletion) {
        check(trash.restore(deletion.items).failed == 0) { "the pages could not be put back" }
    }

    /**
     * A move that failed is none: pages that are still in the library are not noted as gone. Only
     * once the failed commit cannot come back; until then the note tells where the pages went.
     */
    private suspend fun forgetNotesOf(ids: List<String>) {
        runCatching {
            val alive = pages.getMany(ids).map { it.id }
            withContext(io) { files.notes.forget(pages = alive) }
        }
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
        files.busy += copy.id
        withContext(io) {
            // On disk before the row: a page that is there has its ink.
            copyPageFile(files.pageFile(source.docId, source.id), files.pageFile(copy.docId, copy.id), DurableFiles::copy)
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

    /**
     * Changes paper template/colour/size of pages; null arguments keep the current value. With
     * [docId], pages of any other document are left alone.
     */
    suspend fun updatePaper(
        ids: List<String>,
        template: PaperTemplate? = null,
        paperColor: Int? = null,
        spacing: Float? = null,
        width: Float? = null,
        height: Float? = null,
        docId: String? = null,
    ): List<PageEntity> {
        val now = System.currentTimeMillis()
        val before = ArrayList<PageEntity>()
        // Read and write in one transaction, and only the paper columns: a concurrent save
        // (thumbVersion) or move (position) is neither lost nor overwritten.
        db.withTransaction {
            for (it in pages.getMany(ids)) {
                if (docId != null && it.docId != docId) continue
                before += it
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
        return before
    }

    private suspend fun giveBackPaper(docId: String, before: PaperBefore) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            for (old in before.pages) {
                if (pages.get(old.id)?.docId == docId) pages.setPaper(old.id, old.template, old.paperColor, old.spacing, old.width, old.height, now)
            }
            val document = before.document?.let { documents.get(docId) } ?: return@withTransaction
            documents.update(
                document.copy(
                    defaultTemplate = before.document.defaultTemplate,
                    defaultPaperColor = before.document.defaultPaperColor,
                    defaultSpacing = before.document.defaultSpacing,
                    defaultWidth = before.document.defaultWidth,
                    defaultHeight = before.document.defaultHeight,
                ),
            )
        }
    }

    /** Sets the bookmark of a page. With [docId], a page of any other document is left alone. */
    suspend fun setBookmarked(id: String, bookmarked: Boolean, docId: String? = null) {
        if (docId != null && pages.get(id)?.docId != docId) return
        pages.setBookmarked(id, bookmarked)
    }

    // ------------------------------------------------------------ pages between documents

    /** Test hook: called at each [TransferStep]; throwing simulates a crash at that point. */
    internal var transferFault: ((TransferStep) -> Unit)? = null

    /**
     * Copies ([move] = false) or moves the pages [ids] of [sourceDocId] to [targetDocId], inserted
     * at [position] (clamped; default = append) in their current order, with everything on them:
     * ink, images, text, the PDF background (its asset is copied), bookmark, search index and
     * thumbnails. Whiteboards can be neither source nor target.
     *
     * Crash safety: the pages get new ids. Their files (and assets) are written to the target
     * first; one database transaction then inserts the target rows and – for a move – deletes the
     * source rows; only when that commit is on disk are the source files removed. Whatever fails,
     * even the power, every page lives in exactly one document (before the commit: the source,
     * files left in the target are removed; after it: the target, at worst with stale source
     * files on disk). A page whose newest
     * changes cannot be saved or copied right after the commit keeps them: it is not discarded from
     * the [PageStore] (which keeps retrying to write it into its source file), its source files stay,
     * and [IntegrityEvent.MovedPageKeptBehind] is reported.
     *
     * A move that empties the source leaves it one blank page. Unsaved ink is saved first.
     * Once begun it runs to its end: a caller that goes away during the commit would not hear
     * that the pages are in the target, and take their files back.
     *
     * @throws IllegalArgumentException for a transfer that is not allowed
     */
    suspend fun transferPages(
        sourceDocId: String,
        ids: List<String>,
        targetDocId: String,
        move: Boolean,
        position: Int = Int.MAX_VALUE,
    ): PageTransfer = withContext(NonCancellable) { transfer(sourceDocId, ids, targetDocId, move, position) }

    private suspend fun transfer(sourceDocId: String, ids: List<String>, targetDocId: String, move: Boolean, position: Int): PageTransfer {
        require(sourceDocId != targetDocId) { "source and target are the same document" }
        val source = documents.get(sourceDocId)
        val target = documents.get(targetDocId)
        require(source != null && target != null && target.trashedAt == null) { "document missing" }
        require(source.type != DocumentType.WHITEBOARD && target.type != DocumentType.WHITEBOARD) { "whiteboards keep their page" }
        val moving = pages.getForDocument(sourceDocId).filter { it.id in ids }
        require(moving.isNotEmpty()) { "no pages" }
        // Never copy (or, for a move, delete) pages whose latest ink is only in memory.
        check(moving.all { pageStore.flush(it.id) }) { "the latest changes could not be saved" }
        // Nor pages whose files this version cannot carry over whole: a newer app's page, or a
        // damaged page with no intact previous generation.
        withContext(io) {
            for (page in moving) check(transferable(files.pageFile(sourceDocId, page.id), files.previousPageFile(sourceDocId, page.id))) { "page ${page.id} cannot be transferred" }
        }

        val now = System.currentTimeMillis()
        val newIds = moving.associate { it.id to newId() }
        val written = mutableListOf<File>()
        var committing = false
        files.busy += newIds.keys + newIds.values
        try {
            withContext(io) { copyPageFiles(moving, targetDocId, newIds, written) }
            // Ink drawn while the files were copied is saved and copied again.
            check(moving.all { pageStore.flush(it.id) }) { "the latest changes could not be saved" }
            withContext(io) {
                moving.forEach { page ->
                    val from = files.pageFile(sourceDocId, page.id)
                    val to = files.pageFile(targetDocId, newIds.getValue(page.id))
                    if (from.exists() && (from.length() != to.length() || from.lastModified() > to.lastModified())) DurableFiles.copy(from, to)
                }
            }
            transferFault?.invoke(TransferStep.FILES_COPIED)
            val indexStates = search.getIndexStatesForDocument(sourceDocId).associateBy { it.pageId }
            // Not from [moving]: ink that was only saved above has moved the time since.
            val savedAt = pages.getForDocument(sourceDocId).associate { it.id to it.modifiedAt }
            committing = true
            val result = db.withTransaction {
                val at = position.coerceIn(0, pages.count(targetDocId))
                pages.shift(targetDocId, at, moving.size)
                val copies = moving.mapIndexed { index, page ->
                    page.copy(id = newIds.getValue(page.id), docId = targetDocId, position = at + index, createdAt = now, modifiedAt = now)
                }
                pages.insert(copies)
                for (page in moving) {
                    val newPage = newIds.getValue(page.id)
                    search.copyPage(page.id, targetDocId, newPage, listOf(SearchKind.TEXT, SearchKind.HANDWRITING, SearchKind.PDF))
                    // The copy needs to be indexed exactly when the page does.
                    indexStates[page.id]?.let {
                        val behind = (savedAt[page.id] ?: page.modifiedAt) - it.indexedModifiedAt
                        search.upsertIndexState(it.copy(pageId = newPage, docId = targetDocId, indexedModifiedAt = now - behind))
                    }
                }
                var placeholder: String? = null
                if (move) {
                    val old = moving.map { it.id }
                    files.notes.moving(sourceDocId, targetDocId, newIds) { stateOf(files.pageFile(targetDocId, it)) }
                    // before anybody can see that they are gone
                    movedTo += newIds
                    pages.delete(old)
                    old.forEach { search.deletePage(it) }
                    search.deleteIndexStateForPages(old)
                    renumber(sourceDocId)
                    if (pages.count(sourceDocId) == 0) {
                        val spec = PageSpec(source.defaultWidth, source.defaultHeight, source.defaultTemplate, source.defaultPaperColor, source.defaultSpacing)
                        placeholder = newId()
                        pages.insert(listOf(PageEntity(placeholder, sourceDocId, 0, spec.width, spec.height, spec.template, spec.paperColor, spec.spacing, createdAt = now, modifiedAt = now)))
                    }
                    documents.refreshPageCount(sourceDocId)
                    documents.touch(sourceDocId, now)
                }
                documents.refreshPageCount(targetDocId)
                documents.touch(targetDocId, now)
                transferFault?.invoke(TransferStep.IN_TRANSACTION)
                PageTransfer(sourceDocId, targetDocId, copies.map { it.id }, moving.map { it.position }, placeholder, move)
            }
            transferFault?.invoke(TransferStep.COMMITTED)
            written.clear()
            if (move) {
                // A stroke finished in the last moments still reaches the moved page. A page whose
                // newest state could not be saved or copied keeps its source files on disk.
                val keep = HashSet<String>()
                val flushed = moving.filter { pageStore.flush(it.id) }.mapTo(HashSet()) { it.id }
                withContext(io) {
                    moving.forEach { page ->
                        if (page.id !in flushed) {
                            keep += page.id
                            return@forEach
                        }
                        val from = files.pageFile(sourceDocId, page.id)
                        val to = files.pageFile(targetDocId, newIds.getValue(page.id))
                        if (from.exists() && (from.length() != to.length() || from.lastModified() > to.lastModified())) {
                            if (runCatching { DurableFiles.copy(from, to) }.isFailure) keep += page.id
                        }
                    }
                }
                // A page whose save failed keeps its content in memory: the store goes on trying to
                // write it, into its kept source file. The others are gone from the source for good.
                moving.filter { it.id in flushed }.forEach { pageStore.discard(it.id) }
                pageStore.awaitClosed()
                moving.filter { it.id in keep }.forEach { page ->
                    integrity?.report(IntegrityEvent.MovedPageKeptBehind(sourceDocId, page.id, targetDocId, newIds.getValue(page.id)))
                }
                withContext(io) {
                    // Losing the commit in a power cut would bring the pages back to the source: their
                    // files go only when it is on disk, and stay (unused) otherwise.
                    if (!CommitDurability.committedToDisk(db)) return@withContext
                    moving.filter { it.id !in keep }.forEach { page ->
                        listOf(files.pageFile(sourceDocId, page.id), files.previousPageFile(sourceDocId, page.id), files.pageLogFile(sourceDocId, page.id)).forEach(DurableFiles::delete)
                        files.thumbsDir(sourceDocId).listFiles { f -> f.name.startsWith(page.id + "_") }?.forEach { it.delete() }
                        history?.move(sourceDocId, page.id, targetDocId, newIds.getValue(page.id))
                    }
                }
            }
            return result
        } catch (t: Throwable) {
            // Not committed: the target never knew these files. A commit that reported an error is
            // asked about; without an answer they stay, and so does the note that names them.
            if (!committing || withContext(io) { CommitDurability.failedCommitIsGone(db) }) {
                if (move) {
                    forgetNotesOf(moving.map { it.id })
                    moving.forEach { movedTo.remove(it.id) }
                }
                if (written.isNotEmpty() && runCatching { pages.getMany(newIds.values.toList()).isEmpty() }.getOrDefault(false)) {
                    withContext(io) { written.forEach(DurableFiles::delete) }
                }
            }
            throw t
        }
    }

    /**
     * Takes back a move made by [transferPages]: the pages return to their old positions in the
     * source and a blank page added in their place goes again (unless something was written on
     * it). A copy is taken back by moving the copies into the trash, a deletion by [restorePages].
     * Runs to its end like the transfer.
     */
    suspend fun undoTransfer(transfer: PageTransfer) = withContext(NonCancellable) {
        when {
            transfer.deletion != null -> restorePages(transfer.deletion)
            transfer.paper != null -> giveBackPaper(transfer.sourceDocId, transfer.paper)
            transfer.state != null -> check(history?.restore(transfer.state) is StateRestored.Done) { "the page stays as it is" }
            else -> takeBack(transfer)
        }
    }

    private suspend fun takeBack(transfer: PageTransfer) {
        val present = pages.getForDocument(transfer.targetDocId).map { it.id }.toSet()
        val ids = transfer.pageIds.filter { it in present }
        if (ids.isEmpty()) return
        if (!transfer.moved) {
            val remaining = pages.count(transfer.targetDocId) - ids.size
            deletePages(transfer.targetDocId, ids)
            if (remaining <= 0) addPage(transfer.targetDocId, 0)
            return
        }
        val positions = transfer.pageIds.zip(transfer.sourcePositions).toMap()
        val back = transferPages(transfer.targetDocId, ids, transfer.sourceDocId, move = true)
        val placeholder = transfer.placeholderPageId
        if (placeholder != null && pages.get(placeholder)?.docId == transfer.sourceDocId) {
            val file = files.pageFile(transfer.sourceDocId, placeholder)
            pageStore.flush(placeholder)
            if (!withContext(io) { file.exists() } && !pageStore.isOpen(placeholder)) deletePages(transfer.sourceDocId, listOf(placeholder))
        }
        db.withTransaction {
            val current = pages.getForDocument(transfer.sourceDocId).map { it.id }
            val returned = back.pageIds.toSet()
            val placed = back.pageIds.zip(ids.map { positions.getValue(it) })
            restoredOrder(current.filter { it !in returned }, placed).forEachIndexed { index, id -> pages.setPosition(id, index) }
            documents.touch(transfer.sourceDocId, System.currentTimeMillis())
        }
    }

    /**
     * Copies page files with their previous generation (each durable on disk: temp file, sync,
     * rename, folder sync), the assets they use and their thumbnails into [targetDocId].
     */
    private fun copyPageFiles(moving: List<PageEntity>, targetDocId: String, newIds: Map<String, String>, written: MutableList<File>) {
        val assets = mutableSetOf<String>()
        for (page in moving) {
            val newId = newIds.getValue(page.id)
            // The page file first: by it a copy that was cut short is recognised (LostAndFound). The
            // previous generation travels too: when the page file is damaged it is the good copy.
            val from = files.pageFile(page.docId, page.id)
            if (from.exists()) {
                val to = files.pageFile(targetDocId, newId)
                written += to
                DurableFiles.copy(from, to)
            }
            val previous = files.previousPageFile(page.docId, page.id)
            if (previous.exists()) {
                val to = files.previousPageFile(targetDocId, newId)
                written += to
                DurableFiles.copy(previous, to)
            }
            // Images of both generations (only intact files are opened: opening a damaged one repairs it on disk).
            for (copy in listOf(files.pageFile(targetDocId, newId), files.previousPageFile(targetDocId, newId))) {
                if (copy.isFile && NativeEngine.pageFileCheck(copy.path, true) == NativeEngine.FILE_VALID) assets += imageAssetsOf(copy)
            }
            page.pdfAsset?.let { assets += it }
        }
        val sourceDocId = moving.first().docId
        for (name in assets) {
            val from = files.assetFile(sourceDocId, name)
            val to = files.assetFile(targetDocId, name)
            // Asset names are unique (random), so an existing file is the same asset.
            if (from.isFile && !to.exists()) {
                written += to
                DurableFiles.copy(from, to)
            }
        }
        for (page in moving) {
            val prefix = page.id + "_"
            files.thumbsDir(sourceDocId).listFiles { f -> f.name.startsWith(prefix) }?.forEach { thumb ->
                runCatching { thumb.copyTo(File(files.thumbsDir(targetDocId), newIds.getValue(page.id) + "_" + thumb.name.removePrefix(prefix)), overwrite = true) }
            }
        }
    }

    /** True when the page [page] (with its previous generation [previous]) can be moved or copied. */
    private fun transferable(page: File, previous: File): Boolean {
        if (!page.exists()) return true
        val result = try {
            NativeEngine.pageFileCheck(page.path, true)
        } catch (e: LinkageError) {
            return true
        }
        return when (result) {
            NativeEngine.FILE_NEWER -> false
            NativeEngine.FILE_DAMAGED, NativeEngine.FILE_UNREADABLE ->
                previous.exists() && NativeEngine.pageFileCheck(previous.path, true) == NativeEngine.FILE_VALID
            else -> true
        }
    }

    private suspend fun renumber(docId: String) {
        pages.getForDocument(docId).forEachIndexed { index, page ->
            if (page.position != index) pages.setPosition(page.id, index)
        }
    }
}
