package de.finnbusse.betternotes.core.engine

import android.util.Log
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.EarlierStates
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.IntegrityEvents
import de.finnbusse.betternotes.core.data.db.DocumentDao
import de.finnbusse.betternotes.core.data.db.PageDao
import de.finnbusse.betternotes.core.data.safety.LostPages
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.cancellation.CancellationException

/** What opening a page file found on disk (`NativeEngine.HEALTH_*`, `docs/DATA-SAFETY.md`). */
enum class PageHealth {
    /** Read as written, or a new page without a file. */
    OK,

    /** The file was damaged; the page shows its previous generation and is writable. The damaged file was kept. */
    RESTORED,

    /** The file cannot be read and there is no previous generation: empty, read-only, file kept. */
    DAMAGED,

    /** Written by a newer version of the app: empty and read-only until the app is updated. */
    NEWER_VERSION;

    /** True when nothing can be written on the page ([DAMAGED], [NEWER_VERSION]). */
    val readOnly: Boolean get() = this == DAMAGED || this == NEWER_VERSION

    internal companion object {
        fun of(code: Int): PageHealth = when (code) {
            NativeEngine.HEALTH_RESTORED -> RESTORED
            NativeEngine.HEALTH_DAMAGED -> DAMAGED
            NativeEngine.HEALTH_NEWER -> NEWER_VERSION
            else -> OK
        }
    }
}

/**
 * Thrown by [PageStore.acquire] for a page whose file cannot be read ([health] is
 * [PageHealth.DAMAGED] or [PageHealth.NEWER_VERSION]) when the caller did not ask for the
 * read-only page. Nothing was written to or removed from the file.
 */
class PageUnreadableException(val docId: String, val pageId: String, val health: PageHealth) :
    IllegalStateException("page $pageId cannot be read ($health); its file was kept")

/**
 * A page opened in the engine. Obtain through [PageStore.acquire] and give back with
 * [PageStore.release]; never call `NativeEngine.pageClose` directly.
 */
class EnginePage internal constructor(
    val handle: Long,
    val docId: String,
    val pageId: String,
    health: PageHealth = PageHealth.OK,
) {
    /**
     * What opening the page file found. [PageHealth.DAMAGED] becomes [PageHealth.OK] when the
     * user starts over on the page ([PageStore.resetDamagedPage]).
     */
    @Volatile
    var health: PageHealth = health
        internal set

    /**
     * True while nothing can be written on this page because its file could not be read: the
     * engine ignores every change and never saves it, so the file stays as it is for a repair.
     * Show the page as it is (empty) with a notice instead of accepting input.
     */
    val readOnly: Boolean get() = health.readOnly

    /** Set when the page was deleted or the store was reset: it is never written to disk again. */
    @Volatile
    internal var discarded: Boolean = false

    /** Set before the engine lets go of the page. What was on it is in its file, or [discarded]. */
    @Volatile
    internal var closed: Boolean = false

    /** One save at a time, so that [EarlierStates] sees exactly the file each of them replaces. */
    internal val saving = Mutex()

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
 * the main thread) never wait for another thread's [acquire].
 *
 * ## Nothing in memory is lost silently
 * - Every change goes into the log of its page as soon as it is made ([markChanged], [PageLogs]):
 *   from then on it survives the end of the process, and a moment later a power cut. [acquire]
 *   brings it back onto the page. Text in an open text box is kept the same way ([draft]).
 * - Every change is in the page file [SAVE_DEBOUNCE_MS] after the last [markChanged] of its page, at the
 *   latest [SAVE_MAX_WAIT_MS] after it was made, and at once on [flush]/[flushAll] (app in the
 *   background, low memory, export, duplicate, trash, backup). Whoever copies, moves or archives
 *   page files calls one of them first: a page file is complete then, and its log superfluous.
 * - Logs that an earlier process left behind are looked after once ([settleLogs]), before the
 *   first [flush] or [flushAll] returns.
 * - A save that fails keeps the page dirty in memory and is repeated with growing pauses
 *   ([retryDelaysMs], then the last value for ever) for as long as the process lives, also after
 *   the page was released. [saveFailed] and [IntegrityEvent.SaveFailing] tell the UI once per
 *   episode; [IntegrityEvent.SaveRecovered] follows when the page is safe.
 *
 * ## Damaged page files (see `NativeEngine` and `docs/DATA-SAFETY.md`)
 * - A page restored from its previous generation opens normally ([PageHealth.RESTORED]); the
 *   store reports [IntegrityEvent.PageRestored].
 * - A page that cannot be read at all never opens as an empty writable page. [acquire] throws
 *   [PageUnreadableException] for it unless the caller passes `allowReadOnly = true`; then the
 *   page comes back empty with [EnginePage.readOnly] set, and the engine ignores every change and
 *   never saves it. The store reports [IntegrityEvent.PageDamaged] or
 *   [IntegrityEvent.PageFromNewerVersion]. The file stays where it is; [resetDamagedPage] is the
 *   user's explicit way to start over on that page (the file is kept under another name).
 */
class PageStore(
    private val files: DocumentFiles,
    private val pageDao: PageDao,
    private val documentDao: DocumentDao,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Opens a page file; replaced in tests (the engine is not needed to test the bookkeeping). */
    private val engine: Engine = NativeEngineAccess,
    /** Waits before each retry of a failed save; after the last value, that value is repeated. */
    private val retryDelaysMs: List<Long> = listOf(2_000, 5_000, 15_000, 30_000, 60_000),
    /** Where damage and failing saves are reported for the user. */
    private val integrity: IntegrityEvents? = null,
    /** A change waits at most this long for its save, however many changes follow it. */
    private val maxSaveDelayMs: Long = SAVE_MAX_WAIT_MS,
    /** False while files and database may belong to two libraries (an interrupted restore). */
    private val libraryReady: () -> Boolean = { true },
    /** Keeps some of the states a save replaces. */
    private val earlier: EarlierStates? = null,
    /** A page could not be saved: whatever is not needed gives way, when storage is what is missing. Blocking. */
    private val makeRoom: () -> Unit = {},
    /** Monotonic milliseconds. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The engine calls the store makes; an interface so tests can run without the native library. */
    interface Engine {
        fun open(path: String): Long
        fun close(handle: Long)
        fun save(handle: Long): Boolean
        fun isDirty(handle: Long): Boolean

        /** `NativeEngine.pageSaveErased` and `pageRevision`. */
        fun saveErased(handle: Long, until: Long): Boolean = false
        fun revision(handle: Long): Long = 0

        /** One of `NativeEngine.HEALTH_*`. */
        fun health(handle: Long): Int = NativeEngine.HEALTH_OK
        fun resetDamaged(handle: Long): Boolean = false

        /** `NativeEngine.pageLog`, `pageDraft` and `pageRecovery`. */
        fun log(handle: Long, sync: Boolean) = Unit
        fun draft(handle: Long, id: Long, payload: String?, height: Float) = Unit
        fun recovery(handle: Long): Int = 0

        /** `NativeEngine.pageSaveOpenText`. */
        fun saveOpenText(handle: Long, path: String): Boolean = false

        /** `NativeEngine.pageMoveBegin`, `pageMoveEnd` and `pageMoveDone`. */
        fun moveBegin(handle: Long) = Unit
        fun moveEnd(handle: Long) = Unit
        fun moveDone(handle: Long) = Unit
    }

    private object NativeEngineAccess : Engine {
        override fun open(path: String): Long = NativeEngine.pageOpen(path)
        override fun close(handle: Long) = NativeEngine.pageClose(handle)
        override fun save(handle: Long): Boolean = NativeEngine.pageSave(handle)
        override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
        override fun saveErased(handle: Long, until: Long): Boolean = NativeEngine.pageSaveErased(handle, until)
        override fun revision(handle: Long): Long = NativeEngine.pageRevision(handle)
        override fun health(handle: Long): Int = NativeEngine.pageHealth(handle)
        override fun resetDamaged(handle: Long): Boolean = NativeEngine.pageResetDamaged(handle)
        override fun log(handle: Long, sync: Boolean) = NativeEngine.pageLog(handle, sync)
        override fun draft(handle: Long, id: Long, payload: String?, height: Float) = NativeEngine.pageDraft(handle, id, payload, height)
        override fun recovery(handle: Long): Int = NativeEngine.pageRecovery(handle)
        override fun saveOpenText(handle: Long, path: String): Boolean = NativeEngine.pageSaveOpenText(handle, path)
        override fun moveBegin(handle: Long) = NativeEngine.pageMoveBegin(handle)
        override fun moveEnd(handle: Long) = NativeEngine.pageMoveEnd(handle)
        override fun moveDone(handle: Long) = NativeEngine.pageMoveDone(handle)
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

    private val lostPages = LostPages(files)
    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private val logs = PageLogs(scope, io, engine, ::keepBefore)

    /** False until the logs that were there before this process are looked after ([settleLogs]). */
    @Volatile private var logsSettled = false
    private val settling = Mutex()

    /** Pages whose save kept failing when they were released; kept open so their content is not lost. */
    private val unsaved = HashMap<String, EnginePage>()

    /**
     * Pages nobody holds any more whose last save and close are still running. They are neither
     * in [entries] nor in [unsaved] yet, so [flush] and [flushAll] wait for them ([awaitClosed]).
     */
    private val closing = HashSet<EnginePage>()

    /** Page ids whose last save failed; [saveFailed] fires once per failure episode. */
    private val failing = HashSet<String>()

    /**
     * When the oldest change of a page that is not on disk yet was made (monotonic milliseconds),
     * by page id. Bounds how long changes that keep coming can put a save off.
     */
    private val unsavedSince = HashMap<String, Long>()

    /** Page ids whose damage was reported already (once per process, not once per open). */
    private val reported = HashSet<String>()

    private val _saved = MutableSharedFlow<PageSaved>(extraBufferCapacity = 64)
    val saved: SharedFlow<PageSaved> = _saved

    private val _saveFailed = MutableSharedFlow<PageSaveFailed>(extraBufferCapacity = 16)

    /** Saves that failed; the editor shows a message. The page content stays in memory and saving is retried. */
    val saveFailed: SharedFlow<PageSaveFailed> = _saveFailed

    /**
     * Opens (or shares) the page. Cheap when already open; otherwise reads the file – call off
     * the main thread for large pages.
     *
     * A page whose file cannot be read ([PageHealth.readOnly]) is only handed out with
     * [allowReadOnly]; otherwise this throws [PageUnreadableException] (an
     * `IllegalStateException`, like every other failure to open), so a caller that does not know
     * about damaged pages treats it as a page that could not be opened instead of as an empty one.
     */
    fun acquire(docId: String, pageId: String, allowReadOnly: Boolean = false): EnginePage {
        val page = acquireAny(docId, pageId)
        if (page.readOnly && !allowReadOnly) {
            val health = page.health
            release(page)
            throw PageUnreadableException(docId, pageId, health)
        }
        return page
    }

    private fun acquireAny(docId: String, pageId: String): EnginePage {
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
            val file = files.pageFile(docId, pageId)
            // A page that had something on it never opens as a new, empty one.
            if (!file.exists()) lostPages.check(docId, pageId)
            engine.open(file.absolutePath)
        } catch (t: Throwable) {
            synchronized(lock) { if (entries[pageId] === entry) entries.remove(pageId) }
            entry.failure = t
            entry.opened.countDown()
            throw t
        }
        val page = EnginePage(handle, docId, pageId, PageHealth.of(runCatching { engine.health(handle) }.getOrDefault(NativeEngine.HEALTH_OK)))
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
        reportHealth(page)
        takeRecovery(page)
        return page
    }

    /** What the log of the page had is on the page now, but not in its file. */
    private fun takeRecovery(page: EnginePage) {
        val recovery = runCatching { engine.recovery(page.handle) }.getOrDefault(0)
        if (recovery and NativeEngine.RECOVERY_RECOVERED != 0) markChanged(page, delayMs = 0)
        if (recovery and NativeEngine.RECOVERY_KEPT != 0 && synchronized(lock) { reported.add("log of ${page.pageId}") }) {
            integrity?.report(IntegrityEvent.PageChangesKept(page.docId, page.pageId))
        }
    }

    /**
     * Pages whose log an earlier process left behind (it was killed, or the battery was empty) are
     * opened and saved, so that their files, the thumbnails and the search have everything. Costs
     * one look at the page folders per process. Only pages of the library: a log nobody can say
     * anything about stays where it is.
     */
    suspend fun settleLogs() {
        if (logsSettled || !libraryReady()) return
        settling.withLock {
            if (logsSettled) return
            try {
                withContext(io) {
                    for ((docId, pageId) in files.pagesWithLog()) {
                        // Whoever has the page open has its log on the page already.
                        if (isOpen(pageId) || pageDao.get(pageId)?.docId != docId) continue
                        runCatching { release(acquireAny(docId, pageId)) }
                    }
                }
                logsSettled = true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                Log.w(TAG, "looking for page logs failed: ${t.javaClass.simpleName}")
            }
        }
    }

    private fun reportHealth(page: EnginePage) {
        val event = when (page.health) {
            PageHealth.OK -> return
            PageHealth.RESTORED -> IntegrityEvent.PageRestored(page.docId, page.pageId)
            PageHealth.DAMAGED -> IntegrityEvent.PageDamaged(page.docId, page.pageId)
            PageHealth.NEWER_VERSION -> IntegrityEvent.PageFromNewerVersion(page.docId, page.pageId)
        }
        if (synchronized(lock) { reported.add(page.pageId) }) {
            Log.w(TAG, "page file problem: ${page.health}")
            integrity?.report(event)
        }
    }

    /** True while someone holds page [pageId] (opened or being opened). */
    fun isOpen(pageId: String): Boolean = synchronized(lock) { entries.containsKey(pageId) }

    /** True while a page of [docId] is open or still holds changes that could not be saved. */
    fun isDocumentOpen(docId: String): Boolean = synchronized(lock) {
        entries.values.any { it.page?.docId == docId } || unsaved.values.any { it.docId == docId } || closing.any { it.docId == docId }
    }

    /**
     * The user gives up on a [PageHealth.DAMAGED] page and wants to write on it again: its
     * unreadable files are renamed to `<page>.bnp.damaged-<time>` (kept, never deleted) and the
     * page becomes an ordinary empty page. Returns false when the page is not damaged, was
     * written by a newer app version (only an update helps) or the files could not be renamed.
     * Holders of the page see [EnginePage.readOnly] change; nothing else has to be reopened.
     */
    suspend fun resetDamagedPage(docId: String, pageId: String): Boolean = withContext(io) {
        val page = try {
            acquireAny(docId, pageId)
        } catch (t: IllegalStateException) {
            return@withContext false
        }
        try {
            if (page.health != PageHealth.DAMAGED) return@withContext false
            val reset = try {
                engine.resetDamaged(page.handle)
            } catch (t: IllegalStateException) {
                Log.w(TAG, "setting a damaged page aside failed: ${t.javaClass.simpleName}")
                false
            }
            if (reset) {
                page.health = PageHealth.OK
                integrity?.acknowledge(IntegrityEvent.PageDamaged(docId, pageId))
                synchronized(lock) { reported.remove(pageId) }
            }
            reset
        } finally {
            release(page)
        }
    }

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
            closing += page
            true
        }
        if (close) {
            // Also runs when the scope is gone and the block never starts.
            scope.launch(io) { closeWhenSaved(page) }.invokeOnCompletion { synchronized(lock) { closing -= page } }
        }
    }

    /**
     * Waits until every page that was released has been saved and closed, or parked because its
     * save failed, and until nothing writes the log of a discarded page any more. Afterwards the
     * files on disk are what [acquire] reads next.
     */
    internal suspend fun awaitClosed() {
        val busy = { synchronized(lock) { closing.isNotEmpty() } || logs.writesDiscarded() }
        if (!busy()) return
        // Not on the thread of the caller: it is often the main thread, which has better things to do.
        withContext(io) { while (busy()) delay(2) }
    }

    /**
     * Call after every mutation of [page]. Puts it into the log of the page and schedules a save
     * [delayMs] after the last call, but no later than [SAVE_MAX_WAIT_MS] after the first change
     * that is not in the page file yet, so writing without a pause does not put the save off for
     * ever. If the save fails it is repeated with growing pauses until it succeeds.
     */
    fun markChanged(page: EnginePage, delayMs: Long = SAVE_DEBOUNCE_MS) {
        synchronized(lock) {
            val entry = entries[page.pageId] ?: return
            if (entry.page !== page || page.discarded) return
            val now = clock()
            val since = unsavedSince.getOrPut(page.pageId) { now }
            // While saving fails, every further change waits its normal time again; the upper
            // bound would otherwise turn each stroke into an immediate attempt that fails.
            val wait = if (page.pageId in failing) delayMs else minOf(delayMs, (since + maxSaveDelayMs - now).coerceAtLeast(0))
            entry.saveJob?.cancel()
            entry.saveJob = scope.launch(io) {
                delay(wait)
                var attempt = 0
                while (!saveNow(page) && stillDirty(page)) delay(retryDelay(attempt++))
            }
        }
        logs.request(page)
    }

    /**
     * Keeps what is being typed into the text element [id] of [page] safe without changing the
     * page: see `NativeEngine.pageDraft` for [payload] and [height].
     */
    fun draft(page: EnginePage, id: Long, payload: String?, height: Float = 0f) {
        if (page.discarded || page.readOnly) return
        if (runCatching { engine.draft(page.handle, id, payload, height) }.isSuccess) logs.request(page)
    }

    /**
     * Runs [change], which moves content between [pages] (the lines of page text). Every page has
     * a file and a log of its own, so they cannot change as one; and any of them may be saved at
     * any time. Until its turn comes the disk gets a page as it was before. The turns are in the
     * order [change] returns: with the page that receives something in front of the one that gives
     * it, what moves is on one of them or on both whenever the app ends, never on none. [first] is
     * called on another thread before anything of it is written: whoever has to know after such an
     * end which of the two has the copy notes it there.
     * Main thread; does not wait for the disk.
     */
    fun moveContent(pages: Collection<EnginePage>, first: () -> Unit = {}, change: () -> List<EnginePage>) {
        if (moving) {
            change()
            return
        }
        val held = pages.distinct().filter { page -> !page.discarded && runCatching { engine.moveBegin(page.handle) }.isSuccess }
        moving = true
        var order = emptyList<EnginePage>()
        try {
            order = change()
        } finally {
            moving = false
            held.forEach { page -> runCatching { engine.moveEnd(page.handle) } }
            if (held.isNotEmpty()) logs.move((order + held).distinct().filter { it in held }, first)
        }
    }

    /** A backup that is being written gets the files of [pages] as they are before something moves between them, with all that was written until then. */
    private fun keepBefore(pages: List<EnginePage>) {
        if (!files.before.isAsked) return
        runBlocking { pages.forEach { save(it) } }
        files.before.keep(pages.map { files.peekPageFile(it.docId, it.pageId) })
    }

    /** True inside [moveContent]. */
    private var moving = false

    /** Returns when what [moveContent] moved is safe where it is now: a page it left may be deleted. */
    suspend fun awaitMoved() = withContext(io) { logs.awaitMoves() }

    private fun retryDelay(attempt: Int): Long = retryDelaysMs.getOrElse(attempt) { retryDelaysMs.lastOrNull() ?: 60_000 }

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
                close(stale)
            }
            // A page that is just being closed is closed by its own job; it only must not save.
            closing.filter { it.pageId == pageId }.forEach { it.discarded = true }
            failing.remove(pageId)
            unsavedSince.remove(pageId)
        }
    }

    /**
     * Takes [discard] back: the page [pageId] is there again, or its deletion did not happen.
     * Whoever still has it open goes on with it, and what they wrote on it is saved as usual.
     */
    fun revive(pageId: String) {
        val page = synchronized(lock) { entries[pageId]?.page?.takeIf { it.discarded }?.also { it.discarded = false } } ?: return
        if (stillDirty(page)) markChanged(page, 0)
    }

    /** [discard] for every open page of [docId] (the document is being deleted for good). */
    fun discardDocument(docId: String) {
        val ids = synchronized(lock) {
            (entries.values.mapNotNull { it.page } + unsaved.values + closing).filter { it.docId == docId }.map { it.pageId }.distinct()
        }
        ids.forEach(::discard)
    }

    /**
     * Saves dirty pages, then closes every open page and forgets it (used before the library is
     * replaced by a restore). Holders of the old [EnginePage]s get errors from the engine if they
     * keep using them; their [release]/[markChanged] calls are ignored, and the next [acquire]
     * reads the files from disk again. Without [save] nothing is written: the files under the
     * open pages were exchanged, and what they hold belongs to the ones before.
     */
    suspend fun invalidateAll(save: Boolean = true) {
        if (save) flushAll()
        val pages = synchronized(lock) {
            val open = entries.values.onEach { entry ->
                entry.saveJob?.cancel()
                entry.dropped = true
            }.mapNotNull { it.page } + unsaved.values
            entries.clear()
            unsaved.clear()
            failing.clear()
            unsavedSince.clear()
            // Pages that are just being closed are closed by their own job; they only must not save.
            closing.forEach { it.discarded = true }
            open.onEach { it.discarded = true }
        }
        // Other files take the place of these ones.
        logsSettled = false
        withContext(io) { pages.forEach(::close) }
        awaitClosed()
    }

    /**
     * Saves one page immediately if it is open and dirty. Returns false when the page still has
     * changes that could not be written (it stays dirty and is retried).
     */
    suspend fun flush(pageId: String): Boolean {
        settleLogs()
        val open = synchronized(lock) { entries[pageId]?.page }
        if (open != null) return withContext(io) { saveNow(open) }
        if (synchronized(lock) { closing.any { it.pageId == pageId } }) awaitClosed()
        val parked = synchronized(lock) { unsaved[pageId] } ?: return true
        return withContext(io) { saveNow(parked) }
    }

    /**
     * Saves every dirty page now (app goes to the background, low memory, export, duplicate,
     * trash, backup) and closes released pages whose earlier saves failed. Returns true when
     * everything that was in memory is on disk afterwards, false when at least one page could
     * not be written: its content stays in memory and is retried, and whoever copies the page
     * files now (a backup) gets the state of that page's last successful save.
     */
    suspend fun flushAll(): Boolean {
        settleLogs()
        val pages = synchronized(lock) { entries.values.mapNotNull { it.page } }
        return withContext(io) {
            var complete = true
            pages.forEach { if (!saveNow(it)) complete = false }
            // Pages released a moment ago are saved by their own job; it ends closed or parked.
            awaitClosed()
            val pending = synchronized(lock) { unsaved.values.toList() }
            pending.forEach { page ->
                if (saveNow(page)) {
                    val close = synchronized(lock) { unsaved.remove(page.pageId) === page }
                    if (close) close(page)
                } else {
                    complete = false
                }
            }
            complete
        }
    }

    /**
     * The open pages into which somebody types at the moment, each written to a file of its own in
     * [dir] with that text on it, by the page file it stands for. Whoever copies the page files after
     * [flushAll] takes these instead: the page files have such a text only once it is left. [dir] is
     * the caller's and starts empty. A page of which no such file could be made goes as its file is.
     * Blocking; nothing about the pages changes.
     */
    fun openTexts(dir: File): Map<File, File> {
        dir.deleteRecursively()
        val pages = synchronized(lock) { entries.values.mapNotNull { it.page } }.filter { !it.discarded && !it.readOnly }
        if (pages.isEmpty() || !dir.mkdirs()) return emptyMap()
        return pages.mapNotNull { page ->
            val copy = File(dir, page.pageId)
            val hasText = runCatching { engine.saveOpenText(page.handle, copy.path) }.getOrDefault(false)
            if (hasText) files.pageFile(page.docId, page.pageId) to copy else null.also { copy.delete() }
        }.toMap()
    }

    /** True while a page of [docId] holds changes that are not on disk (dirty or waiting for a retry). */
    fun hasUnsavedChanges(docId: String): Boolean {
        val pages = synchronized(lock) { (entries.values.mapNotNull { it.page } + unsaved.values + closing).filter { it.docId == docId } }
        return pages.any { !it.discarded && runCatching { engine.isDirty(it.handle) }.getOrDefault(false) }
    }

    /** Number of pages that hold changes which are not on disk yet (dirty or waiting for a retry). */
    fun unsavedPageCount(): Int {
        val pages = synchronized(lock) { (entries.values.mapNotNull { it.page } + unsaved.values + closing).distinctBy { it.handle } }
        return pages.count { !it.discarded && runCatching { engine.isDirty(it.handle) }.getOrDefault(false) }
    }

    /**
     * Runs [block] with the page opened, releasing it afterwards. Throws [PageUnreadableException]
     * for a page that cannot be read unless [allowReadOnly] is set (see [acquire]).
     */
    suspend fun <T> withPage(docId: String, pageId: String, allowReadOnly: Boolean = false, block: suspend (EnginePage) -> T): T {
        // Kept outside of withContext, which drops its result when the caller was cancelled while
        // the file was read; the page would stay open for ever.
        var page: EnginePage? = null
        try {
            withContext(io) { page = acquire(docId, pageId, allowReadOnly) }
            return block(checkNotNull(page))
        } finally {
            page?.let(::release)
        }
    }

    /**
     * Saves [page] and then closes it. While saving fails the page stays open in the engine (it
     * holds the only copy of its changes) and saving is repeated with growing pauses for as long
     * as the process lives; [flushAll] tries as well.
     */
    private suspend fun closeWhenSaved(page: EnginePage) {
        val saved = try {
            saveNow(page) || !stillDirty(page)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "closing a page failed: ${t.javaClass.simpleName}")
            true
        }
        if (saved) {
            close(page)
            synchronized(lock) { closing -= page }
            return
        }
        // Never drop unsaved ink: park the handle. A page parked earlier under the same id shares
        // the engine page (same file); its reference is given back, the content stays.
        val parked = synchronized(lock) {
            closing -= page
            if (page.discarded) {
                false
            } else {
                unsaved.put(page.pageId, page)?.takeIf { it !== page }?.let { earlier -> runCatching { engine.close(earlier.handle) } }
                true
            }
        }
        if (!parked) {
            close(page)
            return
        }
        var attempt = 0
        while (true) {
            delay(retryDelay(attempt++))
            // Saved and closed by flushAll, discarded, or replaced by a later release of the page.
            if (synchronized(lock) { unsaved[page.pageId] !== page }) return
            if (saveNow(page) || !stillDirty(page)) {
                val mine = synchronized(lock) { unsaved.remove(page.pageId) === page }
                if (mine) close(page)
                return
            }
        }
    }

    /** Only for a page that has been saved or is [EnginePage.discarded]. */
    private fun close(page: EnginePage) {
        page.closed = true
        runCatching { engine.close(page.handle) }
    }

    private fun stillDirty(page: EnginePage): Boolean =
        !page.discarded && !page.closed && (try { engine.isDirty(page.handle) } catch (t: Throwable) { true })

    /**
     * Writes [page] if it is dirty. Returns false when the file could not be written; database
     * errors after a successful write only cost the thumbnail refresh and are not failures.
     *
     * A page can be given back, saved and closed between the moment somebody decides to save it and
     * this one (leaving a notebook does both at once). Then there is nothing left to do.
     */
    private suspend fun saveNow(page: EnginePage): Boolean {
        if (page.discarded) return true
        logs.awaitMoves()
        return save(page)
    }

    /** [saveNow] for the thread that writes the moves: before the turn of [page] the file gets it as it was. */
    private suspend fun save(page: EnginePage): Boolean {
        if (page.discarded) return true
        val written = try {
            page.saving.withLock {
                if (page.closed) return true
                var replaced = earlier?.before(page.docId, page.pageId)
                // Written and erased since the last save: an earlier state can only be what was in the file.
                val until = engine.revision(page.handle)
                while (earlier != null && runCatching { engine.saveErased(page.handle, until) }.getOrDefault(false)) {
                    earlier.after(page.docId, page.pageId, replaced)
                    replaced = earlier.before(page.docId, page.pageId)
                }
                Meter.spend(Count.SAVE) { engine.save(page.handle) }.also { written ->
                    if (written) {
                        Meter.sink?.add(Count.SAVE)
                        // The ink first; what it replaced is kept when it is safe.
                        earlier?.after(page.docId, page.pageId, replaced)
                        // Whoever waits for this save (leaving the app, a backup) finds the rows as new as the file.
                        touchRows(page)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Exception) {
            if (page.closed) return true
            onSaveFailed(page, t)
            return false
        } catch (t: LinkageError) {
            onSaveFailed(page, t)
            return false
        }
        val recovered = synchronized(lock) {
            unsavedSince.remove(page.pageId)
            failing.remove(page.pageId)
        }
        if (recovered) integrity?.report(IntegrityEvent.SaveRecovered(page.docId, page.pageId))
        if (written) _saved.tryEmit(PageSaved(page.docId, page.pageId))
        return true
    }

    private suspend fun touchRows(page: EnginePage) {
        try {
            documentDao.touchWithPage(page.docId, page.pageId, pageDao, System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Exception) {
            Log.w(TAG, "page saved, but updating its row failed: ${t.javaClass.simpleName}")
        }
    }

    private fun onSaveFailed(page: EnginePage, t: Throwable) {
        Log.w(TAG, "saving a page failed: ${t.javaClass.simpleName}")
        val first = synchronized(lock) { failing.add(page.pageId) }
        // Caches and old versions must not take the room the ink needs.
        runCatching { makeRoom() }
        if (first) {
            _saveFailed.tryEmit(PageSaveFailed(page.docId, page.pageId))
            // "os error 28" is ENOSPC as the engine reports it; the free space check covers the rest.
            val full = t.message?.contains("os error 28") == true || files.freeBytes() < STORAGE_FULL_BYTES
            integrity?.report(IntegrityEvent.SaveFailing(page.docId, page.pageId, storageFull = full))
        }
    }

    companion object {
        private const val TAG = "PageStore"

        /** A change is written this long after the last change of its page. */
        const val SAVE_DEBOUNCE_MS = 1200L

        /**
         * A change is in the page file at the latest this long after it was made, also while
         * further changes keep coming. Until then only the log of the page has it
         * (`docs/DATA-SAFETY.md`, "What a killed process loses"), and what is erased again before
         * then nobody but the undo: that is why it is not longer.
         */
        const val SAVE_MAX_WAIT_MS = 5_000L

        /** Below this much free space a failed save is reported as "storage full". */
        private const val STORAGE_FULL_BYTES = 2L * 1024 * 1024
    }
}
