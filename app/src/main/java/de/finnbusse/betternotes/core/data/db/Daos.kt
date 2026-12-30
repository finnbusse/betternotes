package de.finnbusse.betternotes.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE id = :id")
    fun observe(id: String): Flow<FolderEntity?>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun get(id: String): FolderEntity?

    @Query("SELECT * FROM folders")
    suspend fun getAll(): List<FolderEntity>

    @Upsert
    suspend fun upsert(folder: FolderEntity)

    @Query("DELETE FROM folders WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)
}

@Dao
interface DocumentDao {
    @Query("SELECT * FROM documents WHERE trashedAt IS NULL ORDER BY modifiedAt DESC")
    fun observeAll(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE trashedAt IS NULL AND folderId IS :folderId ORDER BY modifiedAt DESC")
    fun observeInFolder(folderId: String?): Flow<List<DocumentEntity>>

    @Query(
        "SELECT * FROM documents WHERE trashedAt IS NULL AND lastOpenedAt IS NOT NULL " +
            "ORDER BY lastOpenedAt DESC LIMIT :limit",
    )
    fun observeRecents(limit: Int): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE trashedAt IS NULL AND favorite = 1 ORDER BY modifiedAt DESC")
    fun observeFavorites(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE trashedAt IS NOT NULL ORDER BY trashedAt DESC")
    fun observeTrash(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE trashedAt IS NULL AND type = :type ORDER BY modifiedAt DESC")
    fun observeByType(type: de.finnbusse.betternotes.core.model.DocumentType): Flow<List<DocumentEntity>>

    @Query(
        "SELECT d.* FROM documents d INNER JOIN document_tags t ON t.docId = d.id " +
            "WHERE t.tagId = :tagId AND d.trashedAt IS NULL ORDER BY d.modifiedAt DESC",
    )
    fun observeWithTag(tagId: String): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE id = :id")
    fun observe(id: String): Flow<DocumentEntity?>

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun get(id: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE id IN (:ids)")
    suspend fun getMany(ids: List<String>): List<DocumentEntity>

    @Query("SELECT * FROM documents WHERE folderId IN (:folderIds)")
    suspend fun getInFolders(folderIds: List<String>): List<DocumentEntity>

    @Query("SELECT * FROM documents WHERE trashedAt IS NOT NULL")
    suspend fun getTrashed(): List<DocumentEntity>

    @Insert
    suspend fun insert(document: DocumentEntity)

    @Update
    suspend fun update(document: DocumentEntity)

    @Query("DELETE FROM documents WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("UPDATE documents SET title = :title, modifiedAt = :now WHERE id = :id")
    suspend fun rename(id: String, title: String, now: Long)

    @Query("UPDATE documents SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query("UPDATE documents SET folderId = :folderId WHERE id IN (:ids)")
    suspend fun move(ids: List<String>, folderId: String?)

    @Query("UPDATE documents SET coverColor = :coverColor WHERE id = :id")
    suspend fun setCoverColor(id: String, coverColor: Int)

    @Query("UPDATE documents SET trashedAt = :trashedAt WHERE id IN (:ids)")
    suspend fun setTrashed(ids: List<String>, trashedAt: Long?)

    @Query("UPDATE documents SET lastOpenedAt = :now WHERE id = :id")
    suspend fun markOpened(id: String, now: Long)

    @Query("UPDATE documents SET modifiedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    /** [PageDao.touch] and [touch] for the page's document, as one commit: a save costs one sync of the log. */
    @Transaction
    suspend fun touchWithPage(id: String, pageId: String, pages: PageDao, now: Long) {
        pages.touch(pageId, now)
        touch(id, now)
    }

    @Query("UPDATE documents SET lastPageIndex = :pageIndex, viewState = :viewState WHERE id = :id")
    suspend fun setViewState(id: String, pageIndex: Int, viewState: String?)

    @Query("UPDATE documents SET scrollMode = :mode WHERE id = :id")
    suspend fun setScrollMode(id: String, mode: de.finnbusse.betternotes.core.model.ScrollMode)

    @Query("UPDATE documents SET pageCount = (SELECT COUNT(*) FROM pages WHERE docId = :id) WHERE id = :id")
    suspend fun refreshPageCount(id: String)
}

@Dao
interface PageDao {
    @Query("SELECT * FROM pages WHERE docId = :docId ORDER BY position")
    fun observeForDocument(docId: String): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE docId = :docId ORDER BY position")
    suspend fun getForDocument(docId: String): List<PageEntity>

    @Query("SELECT * FROM pages WHERE docId = :docId ORDER BY position LIMIT 1")
    suspend fun getFirst(docId: String): PageEntity?

    /** The page at [index], counted from 0; null when there are fewer. */
    @Query("SELECT * FROM pages WHERE docId = :docId ORDER BY position LIMIT 1 OFFSET :index")
    suspend fun getAt(docId: String, index: Int): PageEntity?

    /** The first page of every document that has one. */
    @Query("SELECT p.* FROM documents d INNER JOIN pages p ON p.id = (SELECT id FROM pages WHERE docId = d.id ORDER BY position LIMIT 1)")
    fun observeFirstPages(): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE id = :id")
    suspend fun get(id: String): PageEntity?

    @Query("SELECT * FROM pages WHERE id = :id")
    fun observe(id: String): Flow<PageEntity?>

    @Query("SELECT * FROM pages WHERE id IN (:ids)")
    suspend fun getMany(ids: List<String>): List<PageEntity>

    @Insert
    suspend fun insert(pages: List<PageEntity>)

    @Update
    suspend fun update(pages: List<PageEntity>)

    @Query("DELETE FROM pages WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("UPDATE pages SET position = position + :delta WHERE docId = :docId AND position >= :from")
    suspend fun shift(docId: String, from: Int, delta: Int)

    @Query("UPDATE pages SET position = :position WHERE id = :id")
    suspend fun setPosition(id: String, position: Int)

    @Query("UPDATE pages SET modifiedAt = :now, thumbVersion = thumbVersion + 1 WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    /** Changes only the paper columns (other columns, e.g. position, may change concurrently). */
    @Query(
        "UPDATE pages SET template = :template, paperColor = :paperColor, spacing = :spacing, width = :width, " +
            "height = :height, pdfAsset = :pdfAsset, pdfPageIndex = :pdfPageIndex, modifiedAt = :now, thumbVersion = thumbVersion + 1 WHERE id = :id",
    )
    suspend fun setPaper(
        id: String,
        template: PaperTemplate,
        paperColor: Int,
        spacing: Float,
        width: Float,
        height: Float,
        pdfAsset: String?,
        pdfPageIndex: Int,
        now: Long,
    )

    @Query("UPDATE pages SET bookmarked = :bookmarked WHERE id = :id")
    suspend fun setBookmarked(id: String, bookmarked: Boolean)

    @Query("SELECT COUNT(*) FROM pages WHERE docId = :docId")
    suspend fun count(docId: String): Int

}

@Dao
interface TagDao {
    @Query("SELECT * FROM tags ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<TagEntity>>

    @Query("SELECT t.* FROM tags t INNER JOIN document_tags d ON d.tagId = t.id WHERE d.docId = :docId ORDER BY t.name COLLATE NOCASE")
    fun observeForDocument(docId: String): Flow<List<TagEntity>>

    @Query("SELECT * FROM document_tags")
    fun observeCrossRefs(): Flow<List<DocumentTagCrossRef>>

    @Query("SELECT * FROM tags WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findByName(name: String): TagEntity?

    @Query("SELECT t.* FROM tags t INNER JOIN document_tags d ON d.tagId = t.id WHERE d.docId = :docId")
    suspend fun getForDocument(docId: String): List<TagEntity>

    @Upsert
    suspend fun upsert(tag: TagEntity)

    @Query("DELETE FROM tags WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addCrossRefs(refs: List<DocumentTagCrossRef>)

    @Delete
    suspend fun removeCrossRef(ref: DocumentTagCrossRef)

    @Query("DELETE FROM document_tags WHERE docId = :docId")
    suspend fun clearForDocument(docId: String)
}

/** A tab joined with its document. */
data class OpenTab(
    val docId: String,
    val position: Int,
    val title: String,
    val type: de.finnbusse.betternotes.core.model.DocumentType,
    val coverColor: Int,
)

@Dao
interface TabDao {
    @Query(
        "SELECT t.docId AS docId, t.position AS position, d.title AS title, d.type AS type, d.coverColor AS coverColor " +
            "FROM open_tabs t INNER JOIN documents d ON d.id = t.docId " +
            "WHERE d.trashedAt IS NULL ORDER BY t.position",
    )
    fun observe(): Flow<List<OpenTab>>

    @Query("SELECT * FROM open_tabs ORDER BY position")
    suspend fun getAll(): List<OpenTabEntity>

    @Upsert
    suspend fun upsert(tabs: List<OpenTabEntity>)

    @Query("DELETE FROM open_tabs WHERE docId = :docId")
    suspend fun delete(docId: String)

    @Query("DELETE FROM open_tabs")
    suspend fun clear()
}

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings WHERE docId = :docId ORDER BY startedAt DESC")
    fun observeForDocument(docId: String): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE docId = :docId ORDER BY startedAt")
    suspend fun getForDocument(docId: String): List<RecordingEntity>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun get(id: String): RecordingEntity?

    @Upsert
    suspend fun upsert(recording: RecordingEntity)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun delete(id: String)
}

/** Raw full text match. `snippet` marks hits with \u0002 … \u0003. */
data class SearchRow(
    val docId: String,
    val pageId: String,
    val kind: String,
    val regions: String?,
    val snippet: String,
)

@Dao
interface SearchDao {
    /**
     * Matches of [match] in documents that are not trashed, only in [docId] when given. The
     * filters run before the limit, and title hits are kept first, so a busy library cannot push
     * the hits of the wanted document out of the result.
     */
    @Query(
        "SELECT doc_id AS docId, page_id AS pageId, kind, regions, " +
            "snippet(search_index, char(2), char(3), '…', -1, 14) AS snippet " +
            "FROM search_index WHERE search_index MATCH :match " +
            "AND (:docId IS NULL OR doc_id = :docId) " +
            "AND doc_id IN (SELECT id FROM documents WHERE trashedAt IS NULL) " +
            "ORDER BY (kind = 'title') DESC LIMIT :limit",
    )
    suspend fun search(match: String, docId: String?, limit: Int): List<SearchRow>

    /** Copies the index rows of [kinds] of one page to another page (document duplication). */
    @Query(
        "INSERT INTO search_index(doc_id, page_id, kind, text, regions) " +
            "SELECT :newDocId, :newPageId, kind, text, regions FROM search_index WHERE page_id = :oldPageId AND kind IN (:kinds)",
    )
    suspend fun copyPage(oldPageId: String, newDocId: String, newPageId: String, kinds: List<String>)

    @Query("SELECT * FROM page_index_state WHERE docId = :docId")
    suspend fun getIndexStatesForDocument(docId: String): List<PageIndexStateEntity>

    @Query("DELETE FROM page_index_state WHERE pageId IN (:pageIds)")
    suspend fun deleteIndexStateForPages(pageIds: List<String>)

    @Query("SELECT text FROM search_index WHERE page_id = :pageId AND kind = :kind LIMIT 1")
    suspend fun getText(pageId: String, kind: String): String?

    @Query("INSERT INTO search_index(doc_id, page_id, kind, text, regions) VALUES(:docId, :pageId, :kind, :text, :regions)")
    suspend fun insert(docId: String, pageId: String, kind: String, text: String, regions: String?)

    @Query("DELETE FROM search_index WHERE doc_id = :docId AND page_id = :pageId AND kind = :kind")
    suspend fun delete(docId: String, pageId: String, kind: String)

    @Query("DELETE FROM search_index WHERE page_id = :pageId")
    suspend fun deletePage(pageId: String)

    @Query("DELETE FROM search_index WHERE doc_id = :docId")
    suspend fun deleteDocument(docId: String)

    @Transaction
    suspend fun replace(docId: String, pageId: String, kind: String, text: String, regions: String?) {
        delete(docId, pageId, kind)
        if (text.isNotBlank()) insert(docId, pageId, kind, text, regions)
    }

    @Query("SELECT * FROM page_index_state WHERE pageId = :pageId")
    suspend fun getIndexState(pageId: String): PageIndexStateEntity?

    @Upsert
    suspend fun upsertIndexState(state: PageIndexStateEntity)

    @Query("DELETE FROM page_index_state WHERE docId = :docId")
    suspend fun deleteIndexStateForDocument(docId: String)

    @Query("DELETE FROM page_index_state")
    suspend fun clearIndexState()

    /**
     * Writes what was found on a page together with the [state] that says so. [text] (typed) and
     * [handwriting] replace the rows of their kind; null leaves them as they are.
     */
    @Transaction
    suspend fun writePage(state: PageIndexStateEntity, text: String?, handwriting: String?, regions: String?) {
        if (text != null) replace(state.docId, state.pageId, SearchKind.TEXT, text, null)
        if (handwriting != null) replace(state.docId, state.pageId, SearchKind.HANDWRITING, handwriting, regions)
        upsertIndexState(state)
    }

    /**
     * Pages whose current content was not indexed yet, latest change first; only of [docId] when
     * given and never of [skipDocs]. A state row with language [PageIndexStateEntity.TEXT_ONLY]
     * means that handwriting was not indexed, or not all of it; with [handwriting] such pages (and
     * pages recognised in another language) are picked up again. Any other time than that of the
     * page means other content, a later one too: the clock of the tablet may have been set back.
     */
    @Query(
        "SELECT p.* FROM pages p INNER JOIN documents d ON d.id = p.docId " +
            "LEFT JOIN page_index_state s ON s.pageId = p.id " +
            "WHERE d.trashedAt IS NULL AND (:docId IS NULL OR p.docId = :docId) AND p.docId NOT IN (:skipDocs) " +
            "AND (s.pageId IS NULL OR s.indexedModifiedAt != p.modifiedAt OR (:handwriting AND s.language != :language)) " +
            "ORDER BY p.modifiedAt DESC, p.position LIMIT :limit",
    )
    suspend fun pagesNeedingIndex(
        language: String,
        handwriting: Boolean,
        limit: Int,
        docId: String? = null,
        skipDocs: List<String> = emptyList(),
    ): List<PageEntity>
}

/** A page and the files it refers to (see `LibraryCheck`). */
data class PageFileRef(val id: String, val docId: String, val pdfAsset: String?)

/**
 * The pages of one document in numbers: any change of its pages that its description has to follow
 * changes one of them. [order], [paper], [bookmarks] and [written] are what must not be lost;
 * [modified] and [versions] change with every save.
 */
data class PageSums(
    val docId: String,
    val pages: Int,
    val order: Long,
    val paper: Double,
    val bookmarks: Long,
    val written: Int,
    val modified: Long,
    val versions: Long,
)

/** A page row as far as the library's safety needs it. */
data class PagePlace(val id: String, val docId: String)

/**
 * Queries of the data-safety code (`LibraryCheck`, the trash, `LibraryDescriber`). A DAO of its own
 * so the other DAOs, and the fakes tests keep of them, stay as they are. It adds no table.
 */
@Dao
interface SafetyDao {
    @Query("SELECT id FROM documents")
    suspend fun getDocumentIds(): List<String>

    /** Those of [ids] that are in the trash now and were put there at or before [trashedBefore]. */
    @Query("SELECT id FROM documents WHERE id IN (:ids) AND trashedAt IS NOT NULL AND trashedAt <= :trashedBefore")
    suspend fun getTrashedIds(ids: List<String>, trashedBefore: Long): List<String>

    /** Every page with what the library check needs to find its files. */
    @Query("SELECT id, docId, pdfAsset FROM pages")
    suspend fun getPageFileRefs(): List<PageFileRef>

    @Query("SELECT * FROM recordings")
    suspend fun getRecordings(): List<RecordingEntity>

    /**
     * Pages somebody has typed or written on, as far as the search index knows: it holds text of
     * these kinds only for content it read from the page file.
     */
    @Query("SELECT DISTINCT page_id FROM search_index WHERE kind IN ('${SearchKind.TEXT}', '${SearchKind.HANDWRITING}')")
    suspend fun getWrittenPageIds(): List<String>

    @Query("SELECT * FROM documents")
    suspend fun getDocuments(): List<DocumentEntity>

    @Query("SELECT * FROM document_tags")
    suspend fun getDocumentTags(): List<DocumentTagCrossRef>

    @Query("SELECT * FROM tags")
    suspend fun getTags(): List<TagEntity>

    @Query(
        // A number for "this page at this place", mixed well: the sum tells any two orders apart.
        "SELECT docId, COUNT(*) AS pages, SUM(place * place % 2147483629) AS `order`, " +
            "TOTAL((position + 1) * (width + 3.0 * height + 7.0 * spacing + paperColor + unicode(template) * 11.0 + length(template) * 13.0 + pdfPageIndex)) AS paper, " +
            "SUM(bookmarked * (position + 1)) AS bookmarks, SUM(thumbVersion > 0) AS written, " +
            "SUM(modifiedAt) AS modified, SUM(thumbVersion) AS versions " +
            "FROM (SELECT *, mixed * mixed % 2147483647 AS place FROM " +
            "(SELECT *, ((rowid % 1000003) * 2039 + position % 2039 + 1) * 1103515245 % 2147483629 AS mixed FROM pages)) GROUP BY docId",
    )
    suspend fun getPageSums(): List<PageSums>

    @Query("SELECT id, docId FROM pages WHERE id IN (:ids)")
    suspend fun getPagePlaces(ids: List<String>): List<PagePlace>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFolders(folders: List<FolderEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTags(tags: List<TagEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addRecordings(recordings: List<RecordingEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTabs(tabs: List<OpenTabEntity>)

    /** What the search index knows about document [docId]. */
    @Query("SELECT rowid, * FROM search_index WHERE doc_id = :docId")
    suspend fun getSearchRows(docId: String): List<SearchIndexEntity>

    /** The search index of a page, to keep it with the page in the trash. */
    @Query("SELECT kind, text, regions FROM search_index WHERE page_id = :pageId")
    suspend fun getSearchText(pageId: String): List<PageSearchText>
}

/** One row of the search index without the page it belongs to. */
@Serializable
data class PageSearchText(val kind: String, val text: String, val regions: String?)
