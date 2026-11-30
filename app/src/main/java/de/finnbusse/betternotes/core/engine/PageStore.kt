package de.finnbusse.betternotes.core.engine

import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.db.DocumentDao
import de.finnbusse.betternotes.core.data.db.PageDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A page opened in the engine. Obtain through [PageStore.acquire] and give back with
 * [PageStore.release]; never call `NativeEngine.pageClose` directly.
 */
class EnginePage internal constructor(
    val handle: Long,
    val docId: String,
    val pageId: String,
) {
    val revision: Long get() = NativeEngine.pageRevision(handle)
    override fun toString(): String = "EnginePage($docId/$pageId)"
}

/** Emitted after a page with changed content was written to disk. */
data class PageSaved(val docId: String, val pageId: String)

/**
 * Owns the engine page handles of the process. Pages are reference counted so the editor,
 * thumbnails and a second window can share them. Changes are saved with a short debounce and
 * announced through [saved] (used to refresh thumbnails and the search index).
 */
class PageStore(
    private val files: DocumentFiles,
    private val pageDao: PageDao,
    private val documentDao: DocumentDao,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Entry(val page: EnginePage, var refs: Int, var saveJob: Job? = null)

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    private val _saved = MutableSharedFlow<PageSaved>(extraBufferCapacity = 64)
    val saved: SharedFlow<PageSaved> = _saved

    /** Opens (or shares) the page. Cheap when already open; otherwise reads the file – call off the main thread for large pages. */
    fun acquire(docId: String, pageId: String): EnginePage = synchronized(lock) {
        val existing = entries[pageId]
        if (existing != null) {
            existing.refs++
            return existing.page
        }
        val handle = NativeEngine.pageOpen(files.pageFile(docId, pageId).absolutePath)
        val page = EnginePage(handle, docId, pageId)
        entries[pageId] = Entry(page, 1)
        page
    }

    /** Gives a reference back. The page is saved (if dirty) and closed when no one uses it any more. */
    fun release(page: EnginePage) {
        val close = synchronized(lock) {
            val entry = entries[page.pageId] ?: return
            entry.refs--
            if (entry.refs > 0) return
            entry.saveJob?.cancel()
            entries.remove(page.pageId)
            true
        }
        if (close) {
            scope.launch(io) {
                saveNow(page)
                NativeEngine.pageClose(page.handle)
            }
        }
    }

    /** Call after every mutation of [page]; schedules a debounced save. */
    fun markChanged(page: EnginePage, delayMs: Long = 1200) {
        synchronized(lock) {
            val entry = entries[page.pageId] ?: return
            entry.saveJob?.cancel()
            entry.saveJob = scope.launch(io) {
                delay(delayMs)
                saveNow(page)
            }
        }
    }

    /** Saves one page immediately if it is open and dirty. */
    suspend fun flush(pageId: String) {
        val page = synchronized(lock) { entries[pageId]?.page } ?: return
        withContext(io) { saveNow(page) }
    }

    /** Saves every dirty page (app goes to background, export, backup). */
    suspend fun flushAll() {
        val pages = synchronized(lock) { entries.values.map { it.page } }
        withContext(io) { pages.forEach { saveNow(it) } }
    }

    /** Runs [block] with the page opened, releasing it afterwards. */
    suspend fun <T> withPage(docId: String, pageId: String, block: suspend (EnginePage) -> T): T {
        val page = withContext(io) { acquire(docId, pageId) }
        try {
            return block(page)
        } finally {
            release(page)
        }
    }

    private suspend fun saveNow(page: EnginePage) {
        val written = try {
            NativeEngine.pageSave(page.handle)
        } catch (e: IllegalStateException) {
            false
        }
        if (written) {
            val now = System.currentTimeMillis()
            pageDao.touch(page.pageId, now)
            documentDao.touch(page.docId, now)
            _saved.tryEmit(PageSaved(page.docId, page.pageId))
        }
    }
}
