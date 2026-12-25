package de.finnbusse.betternotes.core.data.safety

import android.util.Log
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.PageRepository
import de.finnbusse.betternotes.core.data.TrashStore
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lines that were on their way to another page when an earlier process ended ([ArrivalNotes]). As
 * long as one is still on the page it comes from, it has not moved: what the other page has of it is
 * a copy, and goes. A page that has nothing else goes with it.
 *
 * Nothing is taken from one page that is not on the disk on the other.
 */
internal class HalfwayLines(
    private val files: DocumentFiles,
    private val store: PageStore,
    private val pages: PageRepository,
    private val trash: TrashStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun settle() {
        for ((to, note) in withContext(io) { files.arrivals.read() }) {
            val done = try {
                settle(to, note)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // a page that cannot be read keeps nobody from having the lines on the other one
                Log.w(TAG, "lines on their way wait for the next start: ${e.javaClass.simpleName}")
                false
            }
            if (done) withContext(io) { files.arrivals.settled(to) }
        }
    }

    private suspend fun settle(to: String, note: ArrivalNotes.Note): Boolean {
        if (pages.getPage(to)?.docId != note.document || pages.getPage(note.from)?.docId != note.document) return true
        val left = store.withPage(note.document, note.from) { from ->
            // An element keeps the time it was written at wherever it goes, and so does every part of it.
            val times = note.ids.mapNotNullTo(HashSet()) { id -> NativeEngine.elementTime(from.handle, id).takeIf { it != 0L } }
            when {
                times.isEmpty() -> Left.AS_IT_IS
                !store.flush(from.pageId) -> Left.UNKNOWN
                else -> store.withPage(note.document, to) { takeBack(it, times, note.others.toSet()) }
            }
        }
        // there was never anything on it but copies: that is nothing for the trash
        if (left == Left.NOTHING) trash.deleteForever(pages.deletePages(note.document, listOf(to)).items.filter { it.folder != null })
        return left != Left.UNKNOWN && store.flush(to)
    }

    /** What there is on the page the lines were on their way to. */
    private enum class Left { AS_IT_IS, NOTHING, UNKNOWN }

    /** Takes from [page] what was written at one of [times], except for the [others]: a duplicate has the time of what it was made from. */
    private fun takeBack(page: EnginePage, times: Set<Long>, others: Set<Long>): Left {
        val copies = elementsOn(page).filter { it !in others && NativeEngine.elementTime(page.handle, it) in times }
        if (copies.isNotEmpty()) {
            NativeEngine.spreadApply(page.handle, LongArray(0), 0f, copies.toLongArray(), FloatArray(4))
            store.markChanged(page)
        }
        return if (elementsOn(page).isEmpty()) Left.NOTHING else Left.AS_IT_IS
    }

    private companion object {
        const val TAG = "HalfwayLines"
    }
}

/** The ids of everything on [page], in no order that means anything. */
internal fun elementsOn(page: EnginePage): LongArray =
    NativeEngine.spreadPlan(page.handle, Float.NaN, Float.NEGATIVE_INFINITY, FloatArray(NativeEngine.SPREAD_HEADER))
