package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A graph as it is shown on a page.
 *
 * @param grid the printed lines of the page
 * @param drawn the axes the functions are added to, when they are ink already
 * @param exact its ink keeps its colours on every ground
 * @param ink what it is on the page; null for a graph that was never inserted
 */
internal class OpenGraph(
    val session: GraphSession, val canvas: PlotCanvas, val grid: PrintedGrid,
    val drawn: PlotArea? = null, val exact: Boolean = false, val ink: OpenInk? = null,
) {
    /** What the ink looks like when [session] is something else already. */
    var was: PlotSheet? = null

    /** Nobody has done anything to it: it can go without a word. */
    val isUntouched: Boolean get() = !session.isChanged && if (session.isReopened) session.canInsert else session.typedSigns == 0
}

/**
 * The graph that is open on one canvas, from "Koordinatensystem" or the tap on a finished one to
 * "Fertig" or "Abbrechen". One per canvas; main thread.
 *
 * The editor makes a [GraphSession] and gives it to [start], or for one that is ink to [ask] and [open]; while
 * [session] is not null the keyboard is there and types into it. [insert] makes ink of it, [cancel] throws it away.
 * Nothing of it reaches the page before [insert]: when the app is closed in between, the page is as it was.
 *
 * @param scope lives as long as the canvas, on the main thread without a delay (`Main.immediate`)
 * @param guests the things that lie on this canvas
 * @param pill the one that says measures on it
 * @param onDiscarded so much was done that it is worth keeping: that it was thrown away is to be said, with
 *   a "Rückgängig" that calls [bringBack]. True: only its changes were, and the graph is as before
 * @param onRefused the page did not take the graph; that is to be said, the keyboard stays. True as above
 * @param onSteps what can be taken back or done again may be something else
 */
internal class GraphBuilder(
    private val scope: CoroutineScope,
    private val guests: PageGuests,
    private val pill: MeasurePillState,
    private val onDiscarded: (Boolean) -> Unit,
    private val onRefused: (Boolean) -> Unit,
    private val onSteps: () -> Unit = {},
    private val makeGuest: (OpenGraph) -> PlotGuest = { g -> PlotGuest(g.session, g.canvas, pill, g.grid, g.drawn, g.exact, ink = g.ink, was = g.was) },
) {
    /** A finished graph that was tapped: its handles are there. */
    private class Asked(val graph: OpenGraph, val guest: PlotGuest, val instead: GraphBuilder?) {
        var callOff: () -> Unit = {}
    }

    private var build: OpenGraph? = null
    private var discarded: OpenGraph? = null
    private var asked: Asked? = null
    private var watching: Job? = null
    private var closing: (() -> Unit)? = null

    /** What the keyboard types into; null when there is none. */
    var session: GraphSession? by mutableStateOf(null)
        private set

    /** The graph on the page; null when there is none. */
    var guest: PlotGuest? by mutableStateOf(null)
        private set

    /** The page of the graph; null when there is none. */
    val pageId: String? get() = build?.canvas?.pageId

    /** What is open; null when nothing is. */
    val graph: OpenGraph? get() = build

    /** Asked at each touch of the graph: while a key is held nothing of it answers. */
    var isBlocked: () -> Boolean = { false }

    /** A graph on the page with this id is about to be shown, also instead of another one. */
    var onShow: (String) -> Unit = {}

    /** There is something [bringBack] can bring back. */
    val canBringBack: Boolean get() = discarded != null

    /** Shows the new graph [session] on the page of [canvas]. One that is there already goes as with [cancel]. */
    fun start(session: GraphSession, canvas: PlotCanvas, grid: PrintedGrid, drawn: DrawnAxes? = null, exact: Boolean = false) {
        cancel()
        show(OpenGraph(session, canvas, grid, drawn?.area, exact))
    }

    // --------------------------------------------------------------------------- one that is ink

    /**
     * The finished [graph] was tapped. Its handles come at once. It opens when no second tap has come in
     * [ms] and [may] still says so; what is open on [instead], which nobody has changed, closes then.
     */
    fun ask(graph: OpenGraph, ms: Long, instead: GraphBuilder?, may: () -> Boolean) {
        callOff()
        val g = guestOf(graph)
        val a = Asked(graph, g, instead)
        asked = a
        instead?.guest?.showHandles(false)
        g.answer()
        a.callOff = graph.canvas.later(ms) { if (asked === a) openAsked(a, may()) }
    }

    /** The tap on a finished graph was none, or something else has happened: its handles go again. */
    fun callOff() {
        closing?.invoke()
        closing = null
        val a = asked ?: return
        asked = null
        a.callOff()
        a.guest.leave()
        a.instead?.guest?.showHandles(true)
    }

    private fun openAsked(a: Asked, may: Boolean) {
        val other = a.instead?.graph
        if (!may || other?.isUntouched == false) return callOff()
        asked = null
        // a page has one open graph at most: the other one closes first
        if (other != null) a.instead.closeUntouched()
        if (a.graph.ink?.open() != FoundInk.AS_IT_WAS) {
            a.graph.ink?.close()
            a.guest.leave()
            return
        }
        show(a.graph, a.guest)
        a.guest.open()
    }

    /** Opens the finished [graph] at once; what is open goes as with [cancel]. False when it is not there any more as it was read. */
    fun open(graph: OpenGraph): Boolean {
        if (build?.isUntouched == true) closeUntouched() else cancel()
        if (graph.ink?.open() != FoundInk.AS_IT_WAS) {
            graph.ink?.close()
            return false
        }
        show(graph)
        return true
    }

    /** Opens the finished [graph] again, in which somebody had begun to work when the app ended. */
    fun resume(graph: OpenGraph) {
        cancel()
        showAgain(graph)
    }

    /** A finger has tapped beside the graph: when nobody has changed it, it closes in [ms], unless a second tap comes. */
    fun closeSoon(ms: Long) {
        val b = build?.takeIf { it.ink != null && it.isUntouched } ?: return
        closing?.invoke()
        closing = b.canvas.later(ms) {
            closing = null
            if (build === b && b.isUntouched) closeUntouched()
        }
    }

    /** The ink of the open graph is about to be changed by something else, an eraser for instance: it closes first, with what it has become. */
    fun makeWay() {
        callOff()
    /** A graph is open on the page [pageId] that is not ink yet, or not all of it, and it goes on below the height [y] (pt). */
    fun isNewOn(pageId: String, y: Float): Boolean = build?.let { it.ink == null && it.canvas.pageId == pageId && it.session.run { PlotArea.of(originX, originY, tickX, tickY, range) }.bottom > y } ?: false

        if (build?.ink != null && !insert()) cancel()
    }

    /** Its ink is open on the page [pageId]. */
    fun hasInkOn(pageId: String): Boolean = build?.ink != null && this.pageId == pageId

    /** Something has changed a page: a graph whose own ink is another one now closes, and the page is what it is. */
    fun look() {
        if (build?.ink?.hasChanged() == true) cancel()
    }

    // --------------------------------------------------------------------------- showing it

    private fun guestOf(b: OpenGraph): PlotGuest {
        val g = makeGuest(b)
        g.onGone = { guests.remove(g) }
        g.isBlocked = { isBlocked() }
        // the page is gone, and with it the place where the graph could come back to
        g.onPageLost = {
            if (asked?.guest === g) asked = null
            if (guest === g) {
                close()
                b.ink?.close()
            }
            if (discarded?.canvas?.pageId == b.canvas.pageId) discarded = null
            guests.remove(g)
        }
        g.onShown = { b.ink?.hide() }
        g.onTwoTaps = ::callOff
        guests.add(g)
        return g
    }

    private fun show(b: OpenGraph, asked: PlotGuest? = null) {
        val g = asked ?: guestOf(b)
        onShow(b.canvas.pageId)
        build = b
        guest = g
        session = b.session
        g.sync()
        watching = scope.launch {
            // the keyboard types into the session; what the hand does on the page has been shown by then
            launch { snapshotFlow { PlotSheet.of(b.session, b.drawn, b.exact) }.collect { g.sync() } }
            launch { snapshotFlow { b.session.canUndo() to b.session.canRedo() }.collect { onSteps() } }
        }
    }

    /**
     * "Fertig": the graph becomes ink in one undo step and lies exactly where its preview was. When
     * somebody has leafed on in the meantime the page comes back to it. Nothing is selected
     * afterwards. One that was ink and is the same as before only closes, and nothing is written. False when
     * something in it is wrong or the page does not take it; then it stays open and nothing has changed.
     * Whoever calls it gives the hand its Confirm.
     */
    fun insert(): Boolean {
        val b = build ?: return false
        val g = guest ?: return false
        if (!b.session.finish()) return false
        if (b.ink != null && !b.session.isChanged) {
            closeUntouched()
            return true
        }
        val sheet = PlotSheet.of(b.session, b.drawn, b.exact) ?: return false
        val spec = sheet.inkText(sheet.kept(HAS_VALUES))
        g.sync()
        val written = if (b.ink != null) b.ink.replace(spec) else b.canvas.insert(spec)?.let(::ReplacedInk)
        if (written == null) {
            onRefused(b.ink != null)
            return false
        }
        close()
        discarded = null
        g.land(if (b.ink == null) written.ink else null)
        written.ink?.let(b.canvas::goTo)
        return true
    }

    /** It is what it was, or there is nothing in it: it goes without a word, and its ink is on the page. */
    private fun closeUntouched() {
        val b = build ?: return
        val g = guest
        close()
        b.ink?.close()
        g?.leave()
    }

    /** The page [pageId] is needed: a graph is open on it. It stays open however far somebody leafs on. */
    fun holds(pageId: String): Boolean = this.pageId == pageId || asked?.graph?.canvas?.pageId == pageId

    /**
     * "Abbrechen", Back, another page, reading: the graph goes, and one that was ink is as it was. If more than
     * some steps were gone [onDiscarded] is called and it can be brought back.
     */
    fun cancel() {
        callOff()
        val b = build ?: return
        val g = guest
        closeUntouched()
        b.was = g?.firstSheet ?: b.was
        discarded = b.takeIf { it.session.isWorthKeeping }
        if (discarded != null) onDiscarded(b.ink != null)
    }

    /** "Rückgängig" after [cancel]: keyboard and graph are back as they were. False when there is nothing to come back. */
    fun bringBack(): Boolean {
        val b = discarded ?: return false
        discarded = null
        if (build != null) return false
        callOff()
        showAgain(b)
        return true
    }

    /** Opens [b] with all that was done to it, whatever its ink is by now. */
    private fun showAgain(b: OpenGraph) = when (b.ink?.open()) {
        null, FoundInk.AS_IT_WAS -> show(b)
        // what is on the page now makes way for what he has made of it
        FoundInk.CHANGED -> show(b.also { it.was = b.ink.sheet() })
        FoundInk.GONE -> show(OpenGraph(b.session, b.canvas, b.grid, b.drawn, b.exact))
    }

    /** The snackbar is gone: what was thrown away stays so. */
    fun forget() {
        discarded = null
    }

    /** The canvas closes. */
    fun dispose() {
        callOff()
        guest?.let(guests::remove)
        build?.ink?.close()
        close()
        discarded = null
    }

    private fun close() {
        closing?.invoke()
        closing = null
        watching?.cancel()
        watching = null
        build = null
        guest = null
        session = null
        onSteps()
    }

    private companion object {
        /** Whether a term has a value between two x, as `NativeEngine.plotReach` knows it. */
        val HAS_VALUES = { term: String, from: Double, to: Double -> NativeEngine.plotReach(term, from, to, DoubleArray(4)) }
    }
}
