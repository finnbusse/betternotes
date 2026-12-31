package de.finnbusse.betternotes.feature.welcome.tour

import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** What has happened on the pages, as far as the tour wants to know. */
internal enum class TourEvent {
    /** Something came to a page: a stroke, in most cases. */
    INK,

    /** A shape that is clean. */
    FIGURE,

    /** The pen has taken something away without the eraser. */
    SCRIBBLED,

    /** What is selected lies somewhere else, or looks different. */
    MOVED,

    /** The document has a page more. */
    PAGE,

    /** Something else: taken back, erased. */
    OTHER,

    /** Nobody wants to do this move now. */
    PASSED,
}

/**
 * Looks at every step on the pages of [c] and says what it was. A step is looked at when it is done, never while the pen draws: the
 * number of things on the pages that are open tells enough. [close] it.
 */
internal class TourWatch(private val c: CanvasEditorController) {
    private val events = Channel<TourEvent>(Channel.UNLIMITED)
    private val counts = HashMap<String, Int>()
    private var latest = c.history.latest
    private val listener: () -> Unit = ::look

    init {
        count()
        c.history.listeners += listener
    }

    fun close() {
        c.history.listeners -= listener
        events.close()
    }

    fun tell(event: TourEvent) {
        events.trySend(event)
    }

    /** Looks at how much there is now, also on pages that have been opened since. */
    fun count() {
        for (slot in c.slots) {
            val page = slot.engine ?: continue
            counts[slot.id] = c.engineCall { NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_ALL) } ?: continue
        }
    }

    private fun look() {
        var more = 0
        var figure = false
        for (slot in c.slots) {
            val page = slot.engine ?: continue
            val n = c.engineCall { NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_ALL) } ?: continue
            val change = n - (counts.put(slot.id, n) ?: n)
            more += change
            if (change <= 0) continue
            val newest = c.engineCall { NativeEngine.elementIds(page.handle) }?.lastOrNull() ?: continue
            if (c.engineCall { NativeEngine.figureState(page.handle, newest) } != null) figure = true
        }
        val isNew = c.history.latest > latest
        latest = c.history.latest
        tell(
            when {
                !isNew -> TourEvent.OTHER
                figure -> TourEvent.FIGURE
                more > 0 -> TourEvent.INK
                c.selectionState.slot != null -> if (more == 0) TourEvent.MOVED else TourEvent.OTHER
                more < 0 && c.tools.active == Tool.PEN -> TourEvent.SCRIBBLED
                else -> TourEvent.OTHER
            },
        )
    }

    /** Forgets what nobody has asked for. */
    fun forget() {
        while (events.tryReceive().isSuccess) Unit
    }

    /** What has happened already and nobody has asked for yet; null when that is nothing. */
    fun now(): TourEvent? = events.tryReceive().getOrNull()

    /** Waits for the next thing that happens. */
    suspend fun next(): TourEvent = events.receive()

    /** The same for at most [ms]; null when nothing has. */
    suspend fun next(ms: Long): TourEvent? = withTimeoutOrNull(ms) { events.receive() }
}
