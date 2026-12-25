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
 * and tells the user ([PageStore]).
 */
internal class PageLogs(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val engine: PageStore.Engine,
    /** Called before anything of a move is written, with its pages: saved now, a page is as it was before. */
    private val beforeMove: (List<EnginePage>) -> Unit,
) {
    private val lock = Any()
    private val waiting = LinkedHashSet<EnginePage>()
    private var syncing = false
    private var warned = false

    /** Pages whose log is being written, with the number of threads that do. */
    private val writing = HashMap<EnginePage, Int>()

    private class Move(/** In the order they are to be written. */ val pages: List<EnginePage>, val first: () -> Unit)

    /** Every [move] that is not written yet, oldest first. */
    private val moves = ArrayDeque<Move>()
    private var writingMoves = false

    /** [page] has changed. Cheap; may be called on the main thread. */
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
     * before the next one may be touched, and before anything of a later move. [first] is called
     * before that.
     */
    fun move(pages: List<EnginePage>, first: () -> Unit) {
        val mine = synchronized(lock) {
            moves += Move(pages, first)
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
            val move = synchronized(lock) { moves.firstOrNull().also { if (it == null) writingMoves = false } } ?: return
            runCatching { beforeMove(move.pages) }
            runCatching(move.first)
            for (page in move.pages) {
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
        synchronized(lock) {
            // Whoever deletes the files of a page marks it first and then asks writesDiscarded.
            if (page.discarded) return
            writing.merge(page, 1, Int::plus)
        }
        try {
            engine.log(page.handle, sync)
        } catch (t: Exception) {
            warn(t)
        } catch (t: LinkageError) {
            warn(t)
        } finally {
            synchronized(lock) { writing.computeIfPresent(page) { _, count -> (count - 1).takeIf { it > 0 } } }
        }
    }

    /** Also reached by a page that was saved and closed in the meantime; nothing is missing then. */
    private fun warn(t: Throwable) {
        if (synchronized(lock) { warned.also { warned = true } }) return
        Log.w("PageStore", "a page log could not be written: ${t.javaClass.simpleName}")
    }
}
