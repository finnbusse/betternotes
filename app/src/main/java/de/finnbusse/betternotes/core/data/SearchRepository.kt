package de.finnbusse.betternotes.core.data

import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.SearchKind

/** One full text match. [snippet] marks the matched terms with [HIT_START]/[HIT_END]. */
data class SearchHit(
    val document: DocumentEntity,
    /** Empty for title matches. */
    val pageId: String,
    /** Zero based page position, or -1 for title matches. */
    val pageIndex: Int,
    /** One of [SearchKind]. */
    val kind: String,
    val snippet: String,
    /** Optional JSON word boxes, see `SearchIndexEntity.regions`. */
    val regions: String?,
) {
    companion object {
        const val HIT_START = '\u0002'
        const val HIT_END = '\u0003'
    }
}

/**
 * Full text index over titles, typed text, recognised handwriting and PDF text.
 * Writers call [setPageText]; the search UI calls [search].
 */
class SearchRepository(private val db: AppDatabase) {
    private val dao = db.searchDao()

    /** Replaces the indexed text of (page, kind). Blank text removes the row. */
    suspend fun setPageText(docId: String, pageId: String, kind: String, text: String, regions: String? = null) =
        dao.replace(docId, pageId, kind, text, regions)

    /**
     * Stores what was read from a page in one step: its typed [text] and its recognised
     * [handwriting] (null = leave that as it is) and the [state] that says what was indexed.
     */
    suspend fun setPageContent(state: PageIndexStateEntity, text: String?, handwriting: String?, regions: String? = null) =
        dao.writePage(state, text, handwriting, regions)

    suspend fun getPageText(pageId: String, kind: String): String? = dao.getText(pageId, kind)
    suspend fun clearPage(pageId: String) = dao.deletePage(pageId)
    suspend fun clearDocument(docId: String) = dao.deleteDocument(docId)

    /**
     * Prefix search for all words of [query]. Hits in trashed documents are dropped; when
     * [docId] is given only that document is searched. Title hits come first.
     */
    suspend fun search(query: String, docId: String? = null, limit: Int = 200): List<SearchHit> {
        val match = buildMatchQuery(query) ?: return emptyList()
        val rows = dao.search(match, docId, limit)
        if (rows.isEmpty()) return emptyList()
        val documents = db.documentDao().getMany(rows.map { it.docId }.distinct())
            .filter { it.trashedAt == null }
            .associateBy { it.id }
        val pagePositions = db.pageDao().getMany(rows.map { it.pageId }.filter { it.isNotEmpty() }.distinct())
            .associate { it.id to it.position }
        return rows.mapNotNull { row ->
            val document = documents[row.docId] ?: return@mapNotNull null
            SearchHit(
                document = document,
                pageId = row.pageId,
                pageIndex = pagePositions[row.pageId] ?: -1,
                kind = row.kind,
                snippet = row.snippet,
                regions = row.regions,
            )
        }.sortedWith(compareBy<SearchHit> { if (it.kind == SearchKind.TITLE) 0 else 1 }.thenByDescending { it.document.modifiedAt }.thenBy { it.pageIndex })
    }

    companion object {
        /**
         * Turns user input into an FTS4 MATCH expression (`"foo*" "bar*"`), or null when empty.
         * The `*` has to sit inside the quotes: FTS4 ignores one after the closing quote, which
         * would turn the prefix search into an exact word match.
         */
        fun buildMatchQuery(query: String): String? {
            val terms = query.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
            if (terms.isEmpty()) return null
            return terms.joinToString(" ") { "\"$it*\"" }
        }
    }
}
