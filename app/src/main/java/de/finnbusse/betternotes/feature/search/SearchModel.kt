package de.finnbusse.betternotes.feature.search

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.SearchHit
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.handwriting.paced
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** A snippet without the hit markers, plus the character ranges that matched. */
@Immutable
data class Snippet(val text: String, val highlights: List<IntRange>)

/** One hit on a page, with the page for its thumbnail when it still exists. */
@Immutable
data class PageHit(val hit: SearchHit, val page: PageEntity?)

/** All hits inside one document. */
@Immutable
data class SearchGroup(
    val document: DocumentEntity,
    /** The title with match markers when the title itself matched. */
    val titleSnippet: String?,
    val hits: List<PageHit>,
)

@Immutable
data class SearchUiState(
    val query: String = "",
    val groups: List<SearchGroup> = emptyList(),
    /** True once [groups] belongs to [query] (false while the debounce or the query runs). */
    val settled: Boolean = true,
) {
    val hitCount: Int get() = groups.sumOf { it.hits.size + if (it.titleSnippet != null) 1 else 0 }
}

/** Pure helpers of the search screen. */
object SearchLogic {
    const val MAX_RECENTS = 8

    /**
     * Groups hits by document, keeping the order in which documents first appear (the repository
     * puts title matches first, then newest documents). Page hits are ordered by page.
     */
    fun group(hits: List<SearchHit>, pages: Map<String, PageEntity> = emptyMap()): List<SearchGroup> {
        val byDocument = LinkedHashMap<String, MutableList<SearchHit>>()
        for (hit in hits) byDocument.getOrPut(hit.document.id) { ArrayList() } += hit
        return byDocument.values.map { list ->
            val title = list.firstOrNull { it.kind == SearchKind.TITLE }
            val pageHits = list.filter { it.kind != SearchKind.TITLE }
                .sortedWith(compareBy<SearchHit> { it.pageIndex }.thenBy { kindOrder(it.kind) })
                .map { PageHit(it, pages[it.pageId]) }
            SearchGroup(list.first().document, title?.snippet, pageHits)
        }
    }

    private fun kindOrder(kind: String): Int = when (kind) {
        SearchKind.TEXT -> 0
        SearchKind.HANDWRITING -> 1
        SearchKind.PDF -> 2
        else -> 3
    }

    /** Strips the hit markers from [raw], flattens line breaks and reports what was marked. */
    fun parseSnippet(raw: String): Snippet {
        val text = StringBuilder(raw.length)
        val ranges = ArrayList<IntRange>()
        var start = -1
        for (c in raw) {
            when (c) {
                SearchHit.HIT_START -> start = text.length
                SearchHit.HIT_END -> {
                    if (start in 0 until text.length) ranges += start until text.length
                    start = -1
                }
                '\n', '\r', '\t' -> if (text.isNotEmpty() && text.last() != ' ') text.append(' ')
                else -> text.append(c)
            }
        }
        return Snippet(text.toString().trimEnd(), ranges)
    }

    /** Puts [query] at the front of the recent searches (case-insensitive, at most [MAX_RECENTS]). */
    fun addRecent(recents: List<String>, query: String): List<String> {
        val clean = query.trim()
        if (clean.isEmpty()) return recents
        return (listOf(clean) + recents.filterNot { it.equals(clean, ignoreCase = true) }).take(MAX_RECENTS)
    }
}

/** State of the search section: debounced full text search, recent queries, model status. */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class SearchViewModel(private val app: AppContainer) : ViewModel() {
    private val prefs = app.context.getSharedPreferences("search", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _recents = MutableStateFlow(loadRecents())
    val recents: StateFlow<List<String>> = _recents.asStateFlow()

    val modelStatus: StateFlow<HwrModelStatus> = app.handwriting.status
    val indexingEnabled: StateFlow<Boolean> = app.settings.settings.map { it.handwritingIndexing }
        .stateIn(viewModelScope, SharingStarted.Eagerly, app.settings.settings.value.handwritingIndexing)

    val folderNames: StateFlow<Map<String, String>> = app.library.observeFolders()
        .map { folders -> folders.associate { it.id to it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val results: StateFlow<SearchUiState> = combine(
        _query.debounce { if (it.isBlank()) 0L else DEBOUNCE_MS },
        // Re-run when documents change (renamed, trashed, restored) so results never go stale.
        app.library.observeDocuments().map { docs -> docs.size to (docs.firstOrNull()?.modifiedAt ?: 0L) },
    ) { query, _ -> query.trim() }
        .flatMapLatest { query ->
            if (query.isEmpty()) return@flatMapLatest flowOf(SearchUiState())
            // Again whenever the index caught up with pages that were not in it yet.
            app.indexer.revision.paced(REFRESH_MS).map {
                val hits = app.search.search(query)
                val pages = withContext(Dispatchers.IO) {
                    hits.map { it.pageId }.filter { it.isNotEmpty() }.distinct()
                        .mapNotNull { id -> app.pages.getPage(id) }.associateBy { it.id }
                }
                SearchUiState(query, SearchLogic.group(hits, pages))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    /** Results together with whether they already belong to what is typed right now. */
    val state: StateFlow<SearchUiState> = combine(_query, results) { typed, result ->
        result.copy(settled = typed.trim() == result.query)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    private var over = false

    fun setQuery(value: String) {
        over = false
        _query.value = value
    }

    /** This search is over. What is on screen stays as it is until it is gone; the next search starts with an empty field. */
    fun leave() {
        over = true
    }

    /** The screen comes up: a new search, or the one a result was opened from. */
    fun enter() {
        if (over) setQuery("")
    }

    /** Remembers the current query (the user acted on it: opened a hit or pressed search). */
    fun commit() {
        over = false
        saveRecents(SearchLogic.addRecent(_recents.value, _query.value))
    }

    fun removeRecent(query: String) = saveRecents(_recents.value - query)

    fun clearRecents() = saveRecents(emptyList())

    fun downloadModel() = app.handwriting.downloadModel()

    fun refreshModel() = app.handwriting.refreshStatus()

    /** While the search is open: pages that are not in the index yet are added at once, again with every query. */
    suspend fun keepComplete() {
        _query.collect { app.indexer.catchUp() }
    }

    private fun loadRecents(): List<String> =
        runCatching { json.decodeFromString<List<String>>(prefs.getString(KEY_RECENTS, null) ?: "[]") }.getOrDefault(emptyList())

    private fun saveRecents(list: List<String>) {
        _recents.value = list
        viewModelScope.launch(Dispatchers.IO) { prefs.edit().putString(KEY_RECENTS, json.encodeToString(list)).apply() }
    }

    companion object {
        private const val DEBOUNCE_MS = 160L

        /** Results that keep coming in refresh the list this often at most. */
        private const val REFRESH_MS = 250L
        private const val KEY_RECENTS = "recent_queries"

        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { SearchViewModel(app) }
        }
    }
}
