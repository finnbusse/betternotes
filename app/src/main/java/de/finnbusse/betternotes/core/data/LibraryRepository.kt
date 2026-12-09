package de.finnbusse.betternotes.core.data

import androidx.room.withTransaction
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.DocumentTagCrossRef
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.data.db.OpenTabEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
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
    suspend fun deleteFolder(id: String) = db.withTransaction {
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
     * start without pages (the importer adds one per PDF page).
     */
    suspend fun createDocument(
        type: DocumentType,
        title: String,
        folderId: String? = null,
        spec: PageSpec = PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt()),
        coverColor: Int = 0,
        scrollMode: ScrollMode = ScrollMode.VERTICAL,
    ): DocumentEntity = db.withTransaction {
        val now = System.currentTimeMillis()
        val infinite = type == DocumentType.WHITEBOARD
        val doc = DocumentEntity(
            id = newId(),
            folderId = folderId,
            type = type,
            title = title.trim(),
            coverColor = coverColor,
            createdAt = now,
            modifiedAt = now,
            lastOpenedAt = null,
            scrollMode = scrollMode,
            defaultTemplate = spec.template,
            defaultPaperColor = spec.paperColor,
            defaultWidth = if (infinite) 0f else spec.width,
            defaultHeight = if (infinite) 0f else spec.height,
            defaultSpacing = spec.spacing,
        )
        documents.insert(doc)
        if (type == DocumentType.NOTEBOOK || type == DocumentType.WHITEBOARD) {
            pages.insert(
                listOf(
                    PageEntity(
                        id = newId(),
                        docId = doc.id,
                        position = 0,
                        width = doc.defaultWidth,
                        height = doc.defaultHeight,
                        template = spec.template,
                        paperColor = spec.paperColor,
                        spacing = spec.spacing,
                        createdAt = now,
                        modifiedAt = now,
                    ),
                ),
            )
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

    suspend fun trashDocuments(ids: List<String>) = db.withTransaction {
        documents.setTrashed(ids, System.currentTimeMillis())
        ids.forEach { tabs.delete(it) }
    }

    suspend fun restoreDocuments(ids: List<String>) = documents.setTrashed(ids, null)

    suspend fun deleteDocumentsPermanently(ids: List<String>) {
        db.withTransaction {
            ids.forEach {
                search.deleteDocument(it)
                search.deleteIndexStateForDocument(it)
            }
            documents.delete(ids)
        }
        withContext(io) { ids.forEach(files::deleteDocument) }
    }

    suspend fun emptyTrash() = deleteDocumentsPermanently(documents.getTrashed().map { it.id })

    /** Deep copy of a document including pages, assets and recordings files. Returns the new id. */
    suspend fun duplicateDocument(id: String, newTitle: String): String? {
        val source = documents.get(id) ?: return null
        pageStore.flushAll()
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
        withContext(io) {
            files.assetsDir(id).copyRecursively(files.assetsDir(copy.id), overwrite = true)
            files.audioDir(id).copyRecursively(files.audioDir(copy.id), overwrite = true)
            sourcePages.zip(pageCopies).forEach { (from, to) ->
                val file = files.pageFile(id, from.id)
                if (file.exists()) file.copyTo(files.pageFile(copy.id, to.id), overwrite = true)
            }
        }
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
                // Only an index of the page's current content is still valid for the copy.
                if (state.indexedModifiedAt < (sourceModified[state.pageId] ?: Long.MAX_VALUE)) return@forEach
                search.upsertIndexState(state.copy(pageId = newPage, docId = copy.id, indexedModifiedAt = now))
            }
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
}
