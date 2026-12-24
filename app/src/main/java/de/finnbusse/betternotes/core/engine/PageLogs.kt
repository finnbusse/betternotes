package de.finnbusse.betternotes.core.engine

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Puts changed pages into their logs (`<page>.bnp.log`, `NativeEngine.pageLog`) for [PageStore],
 * off the main thread.
 *
 * A request is written at once: from then on the change survives the end of the process. Forcing
 * it to the disk takes longer (a power cut), and only one thread does that at a time: whatever is
 * finished meanwhile is written at once as well and shares the next turn, so writing fast never
 * makes the disk do more than one thing after the other.
 *
 * A log that cannot be written (storage full) is not reported: saving the page fails then, too,
 * and tells the user ([PageStore]). But it is known ([changed]), so that the page file does not
 * wait for a log that does not have the ink.
 */
internal class PageLogs(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val engine: PageStore.Engine,
    /** Monotonic milliseconds. */
    private val clock: () -> Long,
) {
    private val lock = Any()
    private val waiting = LinkedHashSet<EnginePage>()
    private var syncing = false
    private var warned = false

    /** Pages whose log is being written, with the number of threads that do. */
    private val writing = HashMap<EnginePage, Int>()

    /** The pages of each [move] in the order they are to be written, oldest first. */
    private val moves = ArrayDeque<List<EnginePage>>()
    private var writingMoves = false

    /**
     * [page] has changed; [request] follows. Returns when the oldest change was made that the disk is
     * not known to have in the log.
     */
    fun changed(page: EnginePage): Long = synchronized(lock) {
        page.changes++
        page.unloggedSince ?: clock().also { page.unloggedSince = it }
    }

    /** Writes what is new on [page]. Cheap; may be called on the main thread. */
    fun request(page: EnginePage) {
        scope.launch(io) {
            write(page, sync = false)
            val mine = synchronized(lock) {
                waiting += page
                !syncing.also { syncing = true }
            }
            if (mine) syncWaiting()
        }
    }

    /**
     * Content moved between [pages] (`NativeEngine.pageMoveBegin` and `pageMoveEnd` were called for
     * each of them). Their logs are written one after the other in this order, each of them safe
     * before the next one may be touched, and before anything of a later move.
     */
    fun move(pages: List<EnginePage>) {
        val mine = synchronized(lock) {
            moves += pages
            !writingMoves.also { writingMoves = true }
        }
        if (!mine) return
        var written = false
        scope.launch(io) {
            writeMoves(sync = true)
            written = true
        }.invokeOnCompletion {
            // Without the scope nobody writes them; whoever still saves a page must get all of it.
            if (!written) writeMoves(sync = false)
        }
    }

    private fun writeMoves(sync: Boolean) {
        while (true) {
            val pages = synchronized(lock) { moves.firstOrNull().also { if (it == null) writingMoves = false } } ?: return
            for (page in pages) {
                runCatching { engine.moveDone(page.handle) }
                if (sync) write(page, sync = true)
            }
            synchronized(lock) { moves.removeFirst() }
        }
    }

    /** Returns when everything that moved is safe where it is now. */
    suspend fun awaitMoves() {
        while (synchronized(lock) { writingMoves }) delay(2)
    }

    /** True while the log of a page that was deleted or replaced is still being written. */
    fun writesDiscarded(): Boolean = synchronized(lock) { writing.keys.any { it.discarded } }

    private fun syncWaiting() {
        while (true) {
            val pages = synchronized(lock) {
                waiting.toList().also {
                    waiting.clear()
                    if (it.isEmpty()) syncing = false
                }
            }
            if (pages.isEmpty()) return
            pages.forEach { write(it, sync = true) }
        }
    }

    private fun write(page: EnginePage, sync: Boolean) {
        val started: Long
        val changes: Int
        synchronized(lock) {
            // Whoever deletes the files of a page marks it first and then asks writesDiscarded.
            if (page.discarded) return
            writing.merge(page, 1, Int::plus)
            started = clock()
            changes = page.changes
        }
        var safe = false
        try {
            safe = engine.log(page.handle, sync)
        } catch (t: Exception) {
            warn(t)
        } catch (t: LinkageError) {
            warn(t)
        } finally {
            synchronized(lock) {
                writing.computeIfPresent(page) { _, count -> (count - 1).takeIf { it > 0 } }
                // What came while it was written has its own turn.
                if (safe) page.unloggedSince = if (page.changes == changes) null else started
            }
        }
    }

    /** Also reached by a page that was saved and closed in the meantime; nothing is missing then. */
    private fun warn(t: Throwable) {
        if (synchronized(lock) { warned.also { warned = true } }) return
        Log.w("PageStore", "a page log could not be written: ${t.javaClass.simpleName}")
    }
}
