package de.finnbusse.betternotes.core.data

import android.util.Log
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.engine.PageStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import java.io.IOException

/** Outcome of [PageHistory.restore]. */
sealed interface StateRestored {
    /** The page is that state again; [before] is what it was until now, or null when there was nothing on it. */
    data class Done(val before: EarlierState?) : StateRestored

    /** Nothing was changed: the present state could not be kept (storage full). */
    data object NoRoom : StateRestored

    /** Nothing was changed: the state or the page cannot be read. */
    data object Failed : StateRestored
}

/** A page got other content under whoever has it open: [dirty] (left, top, right, bottom in points) changed, as one undo step. */
class PageReplaced(val docId: String, val pageId: String, val dirty: FloatArray)

/** Finds the earlier states of a page and takes the page back to one of them. Main-safe. */
class PageHistory(
    private val states: EarlierStates,
    private val pageStore: PageStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _replaced = MutableSharedFlow<PageReplaced>(extraBufferCapacity = 16)

    /** For the canvases that show the page. */
    val replaced: SharedFlow<PageReplaced> = _replaced

    /** The states of a page that differ from what is on it now, newest first. */
    suspend fun of(docId: String, pageId: String): List<EarlierState> {
        // What was written a moment ago belongs to the present, not to the last save.
        pageStore.flush(pageId)
        return withContext(io) { states.of(docId, pageId) }
    }

    /**
     * Makes [state] the content of its page. The present state is kept as an earlier state first, and
     * for whoever has the page open the change is one step that undo takes back.
     */
    suspend fun restore(state: EarlierState): StateRestored = withContext(NonCancellable + io) {
        val (docId, pageId) = state
        if (NativeEngine.pageFileCheck(state.file.path, true) != NativeEngine.FILE_VALID) return@withContext StateRestored.Failed
        if (!pageStore.flush(pageId)) return@withContext StateRestored.NoRoom
        try {
            val page = pageStore.acquire(docId, pageId, allowReadOnly = true)
            try {
                val before = when {
                    page.health == PageHealth.DAMAGED -> {
                        // The unreadable file is set aside, not replaced.
                        if (!pageStore.resetDamagedPage(docId, pageId)) return@withContext StateRestored.Failed
                        null
                    }
                    page.readOnly -> return@withContext StateRestored.Failed
                    else -> try {
                        states.keepPresent(docId, pageId)
                    } catch (e: IOException) {
                        return@withContext StateRestored.NoRoom
                    }
                }
                val dirty = FloatArray(4)
                NativeEngine.pageTakeOver(page.handle, state.file.path, dirty)
                _replaced.tryEmit(PageReplaced(docId, pageId, dirty))
                pageStore.markChanged(page, 0)
                // A save that fails now is repeated by the store, like any other.
                pageStore.flush(pageId)
                StateRestored.Done(before)
            } finally {
                pageStore.release(page)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "an earlier state was not restored: ${e.javaClass.simpleName}")
            StateRestored.Failed
        }
    }

    /** The page went into another notebook under a new id. Blocking. */
    internal fun move(docId: String, pageId: String, toDocId: String, toPageId: String) = states.move(docId, pageId, toDocId, toPageId)

    private companion object {
        const val TAG = "PageHistory"
    }
}
