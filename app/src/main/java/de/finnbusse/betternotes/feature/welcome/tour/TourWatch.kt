package de.finnbusse.betternotes.feature.welcome.tour

import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.FigureRead
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** What has happened on the pages, as far as the tour wants to know. */
internal enum class TourEvent {
    /** Something came to a page: a stroke, in most cases. */
    INK,

    /** A clean shape that is closed. */
    FIGURE,

    /** The pen has taken something away without the eraser. */
    SCRIBBLED,

    /** A shape has other sides or angles than before. */
    CHANGED,

    /** A function is drawn on the page. */
    GRAPH,

    /** The slider of a function stands somewhere else. */
    PULLED,

    /** The document has a page more. */
    PAGE,

    /** Something else: taken back, erased, moved. */
    OTHER,

    /** Nobody wants to do this move now. */
    PASSED,
}

/**
 * Looks at every step on the pages of [c] and says what it was. A step is looked at when it is done, never while the pen draws: what
 * is on the pages that are open tells enough. [close] it.
 */
internal class TourWatch(private val c: CanvasEditorController) {
    /** What there is on a page: how much, how the shapes on it are made, and where its sliders stand. */
    private class Seen(val count: Int, val shapes: List<FloatArray>, val knobs: List<Pair<Char, Float>>)

    private val events = Channel<TourEvent>(Channel.UNLIMITED)
    private val seen = HashMap<String, Seen>()
    private val figure = FigureRead()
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

    /** Looks at pages that have been opened since. */
    fun count() {
        for (slot in c.slots) if (slot.id !in seen) seen[slot.id] = read(slot.engine?.handle ?: continue) ?: continue
    }

    private fun read(page: Long): Seen? = c.engineCall {
        val shapes = NativeEngine.elementIds(page).takeLast(MOST).mapNotNull { sidesOf(page, it) }
        val knobs = NativeEngine.plotKnobs(page).let { all -> List(all.size / KNOB) { all[it * KNOB].toInt().toChar() to all[it * KNOB + 1] } }
        Seen(NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL), shapes, knobs)
    }

    /** How far the handles of the figure [id] are from each other: that is the same wherever it lies and however it is turned. */
    private fun sidesOf(page: Long, id: Long): FloatArray? {
        if (!figure.read(NativeEngine.figureState(page, id))) return null
        val n = figure.count
        val sides = FloatArray(n * (n - 1) / 2)
        var k = 0
        for (i in 0 until n) for (j in i + 1 until n) sides[k++] = hypot(figure.x[i] - figure.x[j], figure.y[i] - figure.y[j])
        return sides
    }

    private fun isSame(a: FloatArray, b: FloatArray) = a.size == b.size && a.indices.all { abs(a[it] - b[it]) < SAME_PT }

    private fun look() {
        var more = 0
        var isFigure = false
        var isChanged = false
        var isGraph = false
        var isPulled = false
        for (slot in c.slots) {
            val page = slot.engine?.handle ?: continue
            val now = read(page) ?: continue
            val was = seen.put(slot.id, now) ?: continue
            more += now.count - was.count
            // a curve that is moved may need more strokes or fewer
            if (now.knobs.size == was.knobs.size && now.knobs != was.knobs) isPulled = true
            if (now.count > was.count) {
                val newest = c.engineCall { NativeEngine.elementIds(page) }?.lastOrNull() ?: continue
                if (figure.read(c.engineCall { NativeEngine.figureState(page, newest) }) && figure.isClosed) isFigure = true
                // one without a letter has no slider, but comes with its axes all at once while the keyboard for it is there
                if (now.knobs.size > was.knobs.size || c.graphs.pageId == slot.id && now.count - was.count >= AXES) isGraph = true
            } else if (now.count == was.count) {
                if (now.shapes.size == was.shapes.size && now.shapes.any { s -> was.shapes.none { isSame(it, s) } }) isChanged = true
            }
        }
        val isNew = c.history.latest > latest
        latest = c.history.latest
        tell(
            when {
                !isNew -> TourEvent.OTHER
                isPulled -> TourEvent.PULLED
                isGraph -> TourEvent.GRAPH
                isFigure -> TourEvent.FIGURE
                more > 0 -> TourEvent.INK
                isChanged -> TourEvent.CHANGED
                more < 0 && c.selectionState.slot == null && c.tools.active == Tool.PEN -> TourEvent.SCRIBBLED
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

    private companion object {
        /** Only so many of the last things on a page are looked at. */
        const val MOST = 32

        /** Sides that differ by less are the same, in pt. */
        const val SAME_PT = .5f

        /** So many numbers `plotKnobs` says about each slider. */
        const val KNOB = 11

        /** Axes are at least so many strokes, and a pen writes one at a time. */
        const val AXES = 4
    }
}
