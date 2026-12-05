package de.finnbusse.betternotes.core.engine

import android.util.Log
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
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.cancellation.CancellationException

/**
 * A page opened in the engine. Obtain through [PageStore.acquire] and give back with
 * [PageStore.release]; never call `NativeEngine.pageClose` directly.
 */
class EnginePage internal constructor(
    val handle: Long,
    val docId: String,
    val pageId: String,
) {
    /** Set when the page was deleted or the store was reset: it is never written to disk again. */
    @Volatile
    internal var discarded: Boolean = false

    val revision: Long get() = NativeEngine.pageRevision(handle)
    override fun toString(): String = "EnginePage($docId/$pageId)"
}

/** Emitted after a page with changed content was written to disk. */
data class PageSaved(val docId: String, val pageId: String)

/** Emitted when a page could not be written (for example: storage full). The content stays in memory and is retried. */
data class PageSaveFailed(val docId: String, val pageId: String)

/**
 * Owns the engine page handles of the process. Pages are reference counted so the editor,
 * thumbnails and a second window can share them. Changes are saved with a short debounce and
 * announced through [saved] (used to refresh thumbnails and the search index).
 *
 * Reading a page file happens outside the store's lock, so [markChanged] and [release] (called on
 * the main thread) never wait for another thread's [acquire]. A page whose save fails is never
 * closed while it still holds unsaved changes: saving is retried, and [saveFailed] tells the UI.
 */
class PageStore(
    private val files: DocumentFiles,
    private val pageDao: PageDao,
    private val documentDao: DocumentDao,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Opens a page file; replaced in tests (the engine is not needed to test the bookkeeping). */
    private val engine: Engine = NativeEngineAccess,
    /** Waits before each retry of a failed save while closing a page. */
    private val retryDelaysMs: List<Long> = listOf(2_000, 5_000, 15_000, 30_000, 60_000),
) {
    /** The engine calls the store makes; an interface so tests can run without the native library. */
    interface Engine {
        fun open(path: String): Long
        fun close(handle: Long)
        fun save(handle: Long): Boolean
        fun isDirty(handle: Long): Boolean
    }

    private object NativeEngineAccess : Engine {
        override fun open(path: String): Long = NativeEngine.pageOpen(path)
        override fun close(handle: Long) = NativeEngine.pageClose(handle)
        override fun save(handle: Long): Boolean = NativeEngine.pageSave(handle)
        override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
    }

    private class Entry(var refs: Int) {
        /** Null while the file is being read by the first acquirer. */
        @Volatile var page: EnginePage? = null
        @Volatile var failure: Throwable? = null
        val opened = CountDownLatch(1)
        var saveJob: Job? = null

        /** Set when [invalidateAll] dropped the entry while it was still being opened. */
        var dropped = false
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    /** Pages whose save kept failing when they were released; kept open so their content is not lost. */
    private val unsaved = HashMap<String, EnginePage>()

    /** Page ids whose last save failed; [saveFailed] fires once per failure episode. */
    private val failing = HashSet<String>()

    private val _saved = MutableSharedFlow<PageSaved>(extraBufferCapacity = 64)
    val saved: SharedFlow<PageSaved> = _saved

    private val _saveFailed = MutableSharedFlow<PageSaveFailed>(extraBufferCapacity = 16)

    /** Saves that failed; the editor shows a message. The page content stays in memory and saving is retried. */
    val saveFailed: SharedFlow<PageSaveFailed> = _saveFailed

    /** Opens (or shares) the page. Cheap when already open; otherwise reads the file – call off the main thread for large pages. */
    fun acquire(docId: String, pageId: String): EnginePage {
        val (entry, opener) = synchronized(lock) {
            val existing = entries[pageId]
            if (existing != null) {
                existing.refs++
                existing to false
            } else {
                Entry(1).also { entries[pageId] = it } to true
            }
        }
        if (!opener) {
            entry.page?.let { return it }
            entry.opened.await()
            entry.failure?.let { throw IllegalStateException("page could not be opened", it) }
            return entry.page ?: throw IllegalStateException("page could not be opened")
        }
        // Only this thread reads the file; others asking for the same page wait above.
        val handle = try {
            engine.open(files.pageFile(docId, pageId).absolutePath)
        } catch (t: Throwable) {
            synchronized(lock) { if (entries[pageId] === entry) entries.remove(pageId) }
            entry.failure = t
            entry.opened.countDown()
            throw t
        }
        val page = EnginePage(handle, docId, pageId)
        val dropped = synchronized(lock) {
            if (!entry.dropped) entry.page = page
            entry.dropped
        }
        if (dropped) {
            // The store was reset (restore) while the file was read: this content is stale.
            page.discarded = true
            runCatching { engine.close(handle) }
            val failure = IllegalStateException("page store was reset")
            entry.failure = failure
            entry.opened.countDown()
            throw failure
        }
        entry.opened.countDown()
        return page
    }

    /** True while someone holds page [pageId] (opened or being opened). */
    fun isOpen(pageId: String): Boolean = synchronized(lock) { entries.containsKey(pageId) }

    /** Gives a reference back. The page is saved (if dirty) and closed when no one uses it any more. */
    fun release(page: EnginePage) {
        val close = synchronized(lock) {
            val entry = entries[page.pageId] ?: return
            // A page of an earlier generation (after invalidateAll) was closed already.
            if (entry.page !== page) return
            entry.refs--
            if (entry.refs > 0) return
            entry.saveJob?.cancel()
            entries.remove(page.pageId)
            true
        }
        if (close) scope.launch(io) { closeWhenSaved(page) }
    }

    /** Call after every mutation of [page]; schedules a debounced save. */
    fun markChanged(page: EnginePage, delayMs: Long = 1200) {
        synchronized(lock) {
            val entry = entries[page.pageId] ?: return
            if (entry.page !== page || page.discarded) return
            entry.saveJob?.cancel()
            entry.saveJob = scope.launch(io) {
                delay(delayMs)
                saveNow(page)
            }
        }
    }

    /**
     * The page is being deleted: cancels its pending save and makes sure it is never written again
     * (its file would otherwise reappear after deletion). Holders may keep using it until they
     * release it.
     */
    fun discard(pageId: String) {
        synchronized(lock) {
            val entry = entries[pageId]
            entry?.saveJob?.cancel()
            entry?.page?.discarded = true
            unsaved.remove(pageId)?.let { stale ->
                stale.discarded = true
                runCatching { engine.close(stale.handle) }
            }
            failing.remove(pageId)
        }
    }

    /**
     * Saves dirty pages, then closes every open page and forgets it (used before the library is
     * replaced by a restore). Holders of the old [EnginePage]s get errors from the engine if they
     * keep using them; their [release]/[markChanged] calls are ignored, and the next [acquire]
     * reads the files from disk again.
     */
    suspend fun invalidateAll() {
        flushAll()
        val pages = synchronized(lock) {
            val open = entries.values.onEach { entry ->
                entry.saveJob?.cancel()
                entry.dropped = true
            }.mapNotNull { it.page } + unsaved.values
            entries.clear()
            unsaved.clear()
            failing.clear()
            open.onEach { it.discarded = true }
        }
        withContext(io) { pages.forEach { runCatching { engine.close(it.handle) } } }
    }

    /** Saves one page immediately if it is open and dirty. */
    suspend fun flush(pageId: String) {
        val page = synchronized(lock) { entries[pageId]?.page ?: unsaved[pageId] } ?: return
        withContext(io) { saveNow(page) }
    }

    /** Saves every dirty page (app goes to background, export, backup); closes released pages whose earlier saves failed. */
    suspend fun flushAll() {
        val (pages, pending) = synchronized(lock) { entries.values.mapNotNull { it.page } to unsaved.values.toList() }
        withContext(io) {
            pages.forEach { saveNow(it) }
            pending.forEach { page ->
                if (saveNow(page)) {
                    val close = synchronized(lock) { unsaved.remove(page.pageId) === page }
                    if (close) runCatching { engine.close(page.handle) }
                }
            }
        }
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

    /** Saves [page] (retrying while it fails) and then closes it; keeps it open if it never saves. */
    private suspend fun closeWhenSaved(page: EnginePage) {
        var keepOpen = false
        try {
            var ok = saveNow(page)
            val delays = retryDelaysMs.iterator()
            while (!ok && stillDirty(page) && delays.hasNext()) {
                delay(delays.next())
                ok = saveNow(page)
            }
            if (!ok && stillDirty(page)) {
                // Never drop unsaved ink: keep the handle; flushAll retries and closes it later.
                keepOpen = synchronized(lock) {
                    if (!page.discarded) unsaved[page.pageId] = page
                    !page.discarded
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "closing a page failed: ${t.javaClass.simpleName}")
        } finally {
            if (!keepOpen) runCatching { engine.close(page.handle) }
        }
    }

    private fun stillDirty(page: EnginePage): Boolean =
        !page.discarded && (try { engine.isDirty(page.handle) } catch (t: Throwable) { true })

    /**
     * Writes [page] if it is dirty. Returns false when the file could not be written; database
     * errors after a successful write only cost the thumbnail refresh and are not failures.
     */
    private suspend fun saveNow(page: EnginePage): Boolean {
        if (page.discarded) return true
        val written = try {
            engine.save(page.handle)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Exception) {
            onSaveFailed(page, t)
            return false
        } catch (t: LinkageError) {
            onSaveFailed(page, t)
            return false
        }
        synchronized(lock) { failing.remove(page.pageId) }
        if (written) {
            val now = System.currentTimeMillis()
            try {
                pageDao.touch(page.pageId, now)
                documentDao.touch(page.docId, now)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                Log.w(TAG, "page saved, but updating its row failed: ${t.javaClass.simpleName}")
            }
            _saved.tryEmit(PageSaved(page.docId, page.pageId))
        }
        return true
    }

    private fun onSaveFailed(page: EnginePage, t: Throwable) {
        Log.w(TAG, "saving a page failed: ${t.javaClass.simpleName}")
        val first = synchronized(lock) { failing.add(page.pageId) }
        if (first) _saveFailed.tryEmit(PageSaveFailed(page.docId, page.pageId))
    }

    private companion object {
        const val TAG = "PageStore"
    }
}
