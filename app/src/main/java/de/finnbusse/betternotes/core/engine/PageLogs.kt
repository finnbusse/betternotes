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
) {
    private val lock = Any()
    private val waiting = LinkedHashSet<EnginePage>()
    private var syncing = false
    private var warned = false

    /** Pages whose log is being written, with the number of threads that do. */
    private val writing = HashMap<EnginePage, Int>()

    /** Not 0 while content moves between pages: only [inOrder] writes then, the others wait in [late]. */
    private var moving = 0
    private val late = LinkedHashSet<EnginePage>()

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

    /** Nothing is written from now on until [inOrder] has done its part. */
    fun hold() = synchronized(lock) { moving++ }

    /**
     * Ends [hold]: writes the logs of [pages] one after the other, each of them safe before the
     * next one is touched, and then those of the pages that changed meanwhile.
     */
    fun inOrder(pages: List<EnginePage>) {
        // Also counts down when the scope is gone and the block never starts.
        scope.launch(io) { pages.forEach { write(it, sync = true, ordered = true) } }.invokeOnCompletion {
            val waited = synchronized(lock) { if (--moving > 0) emptyList() else late.toList().also { late.clear() } }
            waited.forEach(::request)
        }
    }

    /** Saving a page waits for this: its file must not lose what is not safe on the next page yet. */
    suspend fun awaitOrder() {
        while (synchronized(lock) { moving > 0 }) delay(2)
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

    private fun write(page: EnginePage, sync: Boolean, ordered: Boolean = false) {
        synchronized(lock) {
            if (moving > 0 && !ordered) {
                late += page
                return
            }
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
