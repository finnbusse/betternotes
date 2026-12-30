package de.finnbusse.betternotes.core.data

import androidx.room.withTransaction
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.DocumentTagCrossRef
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.data.db.OpenTabEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.ScrollMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

/**
 * Folders, documents, tags and tabs of the library. All suspend functions are main-safe.
 */
class LibraryRepository(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val pageStore: PageStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val trash: TrashStore = TrashStore(db, files, pageStore, io),
) {
    private val folders = db.folderDao()
    private val documents = db.documentDao()
    private val pages = db.pageDao()
    private val tags = db.tagDao()
    private val tabs = db.tabDao()
    private val search = db.searchDao()

    // ------------------------------------------------------------------ folders

    fun observeFolders(): Flow<List<FolderEntity>> = folders.observeAll()
    fun observeFolder(id: String): Flow<FolderEntity?> = folders.observe(id)
    suspend fun getFolder(id: String): FolderEntity? = folders.get(id)

    /** Every folder, once (not observed). */
    suspend fun getFolders(): List<FolderEntity> = folders.getAll()

    /** Number of documents directly inside [folderId], trashed ones included. */
    suspend fun countDocumentsInFolder(folderId: String): Int = documents.getInFolders(listOf(folderId)).size

    /** Sets when a document was created and last changed (imports keep the source's file time). */
    suspend fun setDocumentTimes(id: String, createdAt: Long, modifiedAt: Long) = db.withTransaction {
        val doc = documents.get(id) ?: return@withTransaction
        documents.update(doc.copy(createdAt = createdAt, modifiedAt = modifiedAt))
    }

    suspend fun createFolder(name: String, parentId: String? = null, colorIndex: Int = 0): FolderEntity {
        val now = System.currentTimeMillis()
        val folder = FolderEntity(newId(), parentId, name.trim(), colorIndex, now, now)
        folders.upsert(folder)
        return folder
    }

    suspend fun updateFolder(id: String, name: String? = null, colorIndex: Int? = null) {
        val folder = folders.get(id) ?: return
        folders.upsert(
            folder.copy(
                name = name?.trim() ?: folder.name,
                colorIndex = colorIndex ?: folder.colorIndex,
                modifiedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Moves a folder below [newParentId]; ignored when that would create a cycle. */
    suspend fun moveFolder(id: String, newParentId: String?) {
        val all = folders.getAll().associateBy { it.id }
        var cursor = newParentId
        while (cursor != null) {
            if (cursor == id) return
            cursor = all[cursor]?.parentId
        }
        val folder = all[id] ?: return
        folders.upsert(folder.copy(parentId = newParentId, modifiedAt = System.currentTimeMillis()))
    }

    /** Deletes a folder with all sub folders; contained documents are moved to the trash. */
    suspend fun deleteFolder(id: String) {
        // What was written last is in the files before a document leaves the library.
        pageStore.flushAll()
        db.withTransaction {
            val all = folders.getAll()
            val doomed = mutableListOf(id)
            var index = 0
            while (index < doomed.size) {
                val parent = doomed[index++]
                all.filter { it.parentId == parent }.forEach { doomed += it.id }
            }
            val docs = documents.getInFolders(doomed)
            if (docs.isNotEmpty()) {
                documents.setTrashed(docs.map { it.id }, System.currentTimeMillis())
                documents.move(docs.map { it.id }, null)
            }
            folders.delete(doomed)
        }
    }

    // ---------------------------------------------------------------- documents

    fun observeDocuments(): Flow<List<DocumentEntity>> = documents.observeAll()
    fun observeDocumentsInFolder(folderId: String?): Flow<List<DocumentEntity>> = documents.observeInFolder(folderId)
    fun observeRecents(limit: Int = 12): Flow<List<DocumentEntity>> = documents.observeRecents(limit)
    fun observeFavorites(): Flow<List<DocumentEntity>> = documents.observeFavorites()
    fun observeTrash(): Flow<List<DocumentEntity>> = documents.observeTrash()
    fun observeDocumentsByType(type: DocumentType): Flow<List<DocumentEntity>> = documents.observeByType(type)
    fun observeDocumentsWithTag(tagId: String): Flow<List<DocumentEntity>> = documents.observeWithTag(tagId)
    fun observeDocument(id: String): Flow<DocumentEntity?> = documents.observe(id)
    suspend fun getDocument(id: String): DocumentEntity? = documents.get(id)

    /**
     * Creates a document with its first page. Whiteboards get one infinite page; PDF documents
     * start without pages (the importer adds one per PDF page). Whoever has to find the document
     * again after a process death gives it an [id] of its own ([newId]).
     *
     * @throws IOException when [spec] is an own paper whose PDF cannot be copied into the document; there is none then
     */
    suspend fun createDocument(
        type: DocumentType,
        title: String,
        folderId: String? = null,
        spec: PageSpec = PaperStandards(margin = false).spec(PaperPattern.LINED),
        coverColor: Int = 0,
        scrollMode: ScrollMode = ScrollMode.VERTICAL,
        id: String = newId(),
    ): DocumentEntity {
        // A whiteboard has no edges, and nothing that is only as large as a sheet.
        val paper = if (type == DocumentType.WHITEBOARD) spec.copy(width = 0f, height = 0f, own = null) else spec
        return withPaperOf(id, paper) { insertDocument(id, type, title, folderId, paper, coverColor, scrollMode) }
    }

    /**
     * Runs [create] with the PDF of an own paper already in the folder of the new document [id].
     * Until there is a row the folder is noted as deleted: what is left when the app ends in
     * between is cleared away at the next start and no notebook that was lost.
     */
    private suspend fun withPaperOf(id: String, spec: PageSpec, create: suspend () -> DocumentEntity): DocumentEntity {
        val own = spec.own ?: return create()
        files.busy += id
        try {
            withContext(io) {
                if (!files.notes.deleting(documents = listOf(id))) throw IOException("the new notebook could not be noted")
                files.docDir(id)
                if (!files.ensurePaper(id, own.paper)) throw IOException("the paper could not be copied into the notebook")
            }
            val document = create()
            withContext(NonCancellable + io) { files.notes.forget(documents = listOf(id)) }
            return document
        } catch (t: Throwable) {
            withContext(NonCancellable + io) {
                val none = CommitDurability.failedCommitIsGone(db) && runCatching { documents.get(id) == null }.getOrDefault(false)
                if (none) files.deleteDocument(id)
            }
            throw t
        }
    }

    private suspend fun insertDocument(
        id: String,
        type: DocumentType,
        title: String,
        folderId: String?,
        spec: PageSpec,
        coverColor: Int,
        scrollMode: ScrollMode,
    ): DocumentEntity = db.withTransaction {
        val now = System.currentTimeMillis()
        val doc = DocumentEntity(
            id = id,
            folderId = folderId,
            type = type,
            title = title.trim(),
            coverColor = coverColor,
            createdAt = now,
            modifiedAt = now,
            lastOpenedAt = null,
            scrollMode = scrollMode,
        ).withPaper(spec)
        documents.insert(doc)
        if (type == DocumentType.NOTEBOOK || type == DocumentType.WHITEBOARD) {
            pages.insert(listOf(spec.newPage(doc.id, 0, now)))
            documents.refreshPageCount(doc.id)
        }
        search.replace(doc.id, "", SearchKind.TITLE, doc.title, null)
        documents.get(doc.id) ?: doc
    }

    suspend fun renameDocument(id: String, title: String) {
        val clean = title.trim()
        documents.rename(id, clean, System.currentTimeMillis())
        search.replace(id, "", SearchKind.TITLE, clean, null)
    }

    suspend fun setFavorite(id: String, favorite: Boolean) = documents.setFavorite(id, favorite)
    suspend fun moveDocuments(ids: List<String>, folderId: String?) = documents.move(ids, folderId)
    suspend fun setCoverColor(id: String, coverColor: Int) = documents.setCoverColor(id, coverColor)
    suspend fun setScrollMode(id: String, mode: ScrollMode) = documents.setScrollMode(id, mode)
    suspend fun updateDocument(document: DocumentEntity) = documents.update(document)
    suspend fun setViewState(id: String, pageIndex: Int, viewState: String?) = documents.setViewState(id, pageIndex, viewState)

    /**
     * Moves documents to the trash. Nothing is deleted: rows and files stay as they are until
     * [deleteTrashedDocuments] or [emptyTrash] (see `docs/DATA-SAFETY.md`, "Trash").
     */
    suspend fun trashDocuments(ids: List<String>) {
        // What was written last is in the files before a document leaves the library.
        pageStore.flushAll()
        db.withTransaction {
            documents.setTrashed(ids, System.currentTimeMillis())
            ids.forEach { tabs.delete(it) }
        }
    }

    suspend fun restoreDocuments(ids: List<String>) = documents.setTrashed(ids, null)

    /**
     * Deletes documents for good, whether they are in the trash or not (used to clean up a
     * document whose import failed). For the trash use [deleteTrashedDocuments], which cannot
     * hit a document that was restored or opened in the meantime.
     */
    suspend fun deleteDocumentsPermanently(ids: List<String>) = deleting(ids) {
        // Open pages of these documents must not write their files back after the deletion.
        ids.forEach(pageStore::discardDocument)
        db.withTransaction {
            files.notes.deleting(documents = ids)
            ids.forEach {
                search.deleteDocument(it)
                search.deleteIndexStateForDocument(it)
            }
            ids.chunked(SQL_CHUNK).forEach { documents.delete(it) }
        }
        pageStore.awaitClosed()
        // Files go only when the deletion is on disk; a power cut must not bring back empty documents.
        withContext(io) { if (CommitDurability.committedToDisk(db)) ids.forEach { deleteFiles(it) } }
    }

    /** The files of a document whose rows are gone. Its deleted pages stay in the trash until their own time is over. */
    internal suspend fun deleteFiles(id: String) {
        if (trash.detach(id)) files.deleteDocument(id)
    }

    /**
     * Deletes for good those of [ids] that are in the trash at this moment, were put there at or
     * before [trashedBefore] and have no page open anywhere. Returns the ids that were deleted;
     * everything else is left exactly as it is.
     *
     * The check and the deletion of the rows are one transaction, so a document that is restored
     * at the same time is either restored (and kept) or was deleted before the restore began; it
     * is never restored and then deleted. A document that is still open in an editor window is
     * skipped: delete it again after the window was closed.
     */
    suspend fun deleteTrashedDocuments(ids: List<String>, trashedBefore: Long = Long.MAX_VALUE): List<String> = deleting(ids) {
        // A page that was let go of a moment ago is not one that is open.
        pageStore.awaitClosed()
        val doomed = db.withTransaction {
            val trashed = ids.distinct().chunked(SQL_CHUNK)
                .flatMap { db.safetyDao().getTrashedIds(it, trashedBefore) }
                .filterNot(pageStore::isDocumentOpen)
            if (trashed.isNotEmpty()) files.notes.deleting(documents = trashed)
            trashed.forEach {
                search.deleteDocument(it)
                search.deleteIndexStateForDocument(it)
            }
            trashed.chunked(SQL_CHUNK).forEach { documents.delete(it) }
            trashed
        }
        doomed.forEach(pageStore::discardDocument)
        pageStore.awaitClosed()
        // As above: never before the deletion is on disk.
        withContext(io) { if (doomed.isNotEmpty() && CommitDurability.committedToDisk(db)) doomed.forEach { deleteFiles(it) } }
        doomed
    }

    /**
     * Runs a deletion of [ids] to its end, also when the caller goes away: rows, files and the note
     * of it (`DeletionNotes`, written before either) belong together. One that failed is no
     * deletion: what is still in the library is not noted as deleted.
     */
    private suspend fun <T> deleting(ids: List<String>, block: suspend () -> T): T = withContext(NonCancellable) {
        try {
            block()
        } catch (t: Throwable) {
            runCatching {
                val alive = ids.chunked(SQL_CHUNK).flatMap { documents.getMany(it) }.map { it.id }
                withContext(io) { files.notes.forget(documents = alive) }
            }
            throw t
        }
    }

    /** Deletes for good everything that is in the trash and not open ([deleteTrashedDocuments]), deleted pages and recordings too. */
    suspend fun emptyTrash() {
        trash.empty()
        deleteTrashedDocuments(documents.getTrashed().map { it.id })
    }

    /**
     * Deep copy of a document including pages, assets and recordings files. Returns the new id,
     * or null when the document does not exist or its latest changes could not be written to its
     * files (the copy would silently miss them; `PageStore` reports the failing save).
     */
    suspend fun duplicateDocument(id: String, newTitle: String): String? {
        val source = documents.get(id) ?: return null
        pageStore.flushAll()
        if (pageStore.hasUnsavedChanges(id)) return null
        val now = System.currentTimeMillis()
        val copy = source.copy(
            id = newId(),
            title = newTitle.trim(),
            createdAt = now,
            modifiedAt = now,
            lastOpenedAt = null,
            favorite = false,
            trashedAt = null,
        )
        val sourcePages = pages.getForDocument(id)
        val pageCopies = sourcePages.map { it.copy(id = newId(), docId = copy.id, createdAt = now, modifiedAt = now, thumbVersion = 0) }
        val pageIdMap = sourcePages.zip(pageCopies).associate { (from, to) -> from.id to to.id }
        val recordings = db.recordingDao()
        val recordingCopies = recordings.getForDocument(id).map { rec ->
            rec.copy(id = newId(), docId = copy.id, pageId = rec.pageId?.let(pageIdMap::get))
        }
        val indexStates = search.getIndexStatesForDocument(id)
        files.busy += copy.id
        withContext(io) {
            try {
                val target = files.copyDir(copy.id)
                files.assetsDir(id).copyRecursively(File(target, "assets"), overwrite = true)
                files.audioDir(id).copyRecursively(File(target, "audio"), overwrite = true)
                val targetPages = File(target, "pages").apply { mkdirs() }
                sourcePages.zip(pageCopies).forEach { (from, to) ->
                    copyPageFile(files.pageFile(id, from.id), File(targetPages, to.id + DocumentFiles.PAGE_EXTENSION)) { a, b -> a.copyTo(b, overwrite = true) }
                }
                // On disk before the rows: a copy that is there has everything.
                files.finishCopy(copy.id)
            } catch (e: IOException) {
                files.dropCopy(copy.id)
                throw e
            }
        }
        try {
            db.withTransaction {
                documents.insert(copy)
                pages.insert(pageCopies)
                tags.addCrossRefs(tags.getForDocument(id).map { DocumentTagCrossRef(copy.id, it.id) })
                search.replace(copy.id, "", SearchKind.TITLE, copy.title, null)
                recordingCopies.forEach { recordings.upsert(it) }
                // PDF text is only written at import time; the content index is copied so the copy is
                // searchable at once and not recognised again.
                for ((from, to) in pageIdMap) {
                    search.copyPage(from, copy.id, to, listOf(SearchKind.TEXT, SearchKind.HANDWRITING, SearchKind.PDF))
                }
                val sourceModified = sourcePages.associate { it.id to it.modifiedAt }
                indexStates.forEach { state ->
                    val newPage = pageIdMap[state.pageId] ?: return@forEach
                    // The copy needs to be indexed exactly when the original does.
                    val behind = sourceModified.getValue(state.pageId) - state.indexedModifiedAt
                    search.upsertIndexState(state.copy(pageId = newPage, docId = copy.id, indexedModifiedAt = now - behind))
                }
            }
        } catch (t: Throwable) {
            // A commit that failed may come back with the next start, and then needs its files.
            withContext(NonCancellable + io) {
                if (CommitDurability.failedCommitIsGone(db) && documents.get(copy.id) == null) files.deleteDocument(copy.id)
            }
            throw t
        }
        return copy.id
    }

    suspend fun markOpened(id: String) = documents.markOpened(id, System.currentTimeMillis())

    // --------------------------------------------------------------------- tags

    fun observeTags(): Flow<List<TagEntity>> = tags.observeAll()
    fun observeTagsForDocument(docId: String): Flow<List<TagEntity>> = tags.observeForDocument(docId)

    /** Tags of every document, keyed by document id. */
    fun observeDocumentTags(): Flow<Map<String, List<TagEntity>>> =
        combine(tags.observeAll(), tags.observeCrossRefs()) { all, refs ->
            val byId = all.associateBy { it.id }
            refs.groupBy({ it.docId }, { byId[it.tagId] }).mapValues { (_, v) -> v.filterNotNull() }
        }

    /** Returns the existing tag with that name or creates it. */
    suspend fun createTag(name: String, colorIndex: Int = 0): TagEntity {
        val clean = name.trim()
        tags.findByName(clean)?.let { return it }
        val tag = TagEntity(newId(), clean, colorIndex, System.currentTimeMillis())
        tags.upsert(tag)
        return tag
    }

    suspend fun updateTag(tag: TagEntity) = tags.upsert(tag)
    suspend fun deleteTag(id: String) = tags.delete(id)

    suspend fun setDocumentTags(docId: String, tagIds: Collection<String>) = db.withTransaction {
        tags.clearForDocument(docId)
        tags.addCrossRefs(tagIds.map { DocumentTagCrossRef(docId, it) })
    }

    // --------------------------------------------------------------------- tabs

    fun observeTabs(): Flow<List<OpenTab>> = tabs.observe()

    /** Adds the document to the tab strip (at the end) if it is not open yet and marks it opened. */
    suspend fun openTab(docId: String) = db.withTransaction {
        val current = tabs.getAll()
        if (current.none { it.docId == docId }) {
            tabs.upsert(listOf(OpenTabEntity(docId, (current.maxOfOrNull { it.position } ?: -1) + 1, System.currentTimeMillis())))
        }
        documents.markOpened(docId, System.currentTimeMillis())
    }

    suspend fun closeTab(docId: String) = tabs.delete(docId)

    suspend fun reorderTabs(docIdsInOrder: List<String>) = db.withTransaction {
        val current = tabs.getAll().associateBy { it.docId }
        tabs.upsert(docIdsInOrder.mapIndexedNotNull { index, id -> current[id]?.copy(position = index) })
    }

    private companion object {
        /** Ids per SQL statement, below SQLite's limit of 999 bound values. */
        const val SQL_CHUNK = 500
    }
}
